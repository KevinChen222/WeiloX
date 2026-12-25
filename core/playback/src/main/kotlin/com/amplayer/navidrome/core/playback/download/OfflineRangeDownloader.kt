package com.amplayer.navidrome.core.playback.download

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.network.budget.SourceTrafficPriority
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.net.ProtocolException
import java.nio.file.Files
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.ResolverStyle
import java.util.Locale
import kotlin.coroutines.coroutineContext

/** Transfers into a `.part` file. The queue publishes it only after the response is closed. */
internal class OfflineRangeDownloader(
    private val streamingOkHttpClient: OkHttpClient,
    private val storageDirs: OfflineStorageDirs,
    private val fileSystem: OfflineFileSystem = DefaultOfflineFileSystem,
) {
    suspend fun downloadToPart(
        url: String,
        targetFile: File,
        expectedTotalBytes: Long,
        headers: Map<String, String> = emptyMap(),
        clientOverride: OkHttpClient? = null,
        trafficPriority: SourceTrafficPriority = SourceTrafficPriority.DOWNLOAD,
        serverId: ServerId? = null,
        onProgress: suspend (downloadedBytes: Long, totalBytes: Long) -> Unit,
    ): Long {
        targetFile.parentFile?.mkdirs()
        val partFile = storageDirs.tempPartFileFor(targetFile)
        val resumeFile = resumeFileFor(targetFile)
        val existingBytes = partFile.length()
        // A full-length file can still have been interrupted before the final EOF check.
        val previous = ResumeInfo.load(resumeFile)?.takeIf {
            existingBytes > 0 && (it.total == null || existingBytes < it.total)
        }
        val start = if (previous == null) 0L else existingBytes
        onProgress(start, previous?.total ?: expectedTotalBytes)
        val resumed = attempt(
            url = url,
            partFile = partFile,
            resumeFile = resumeFile,
            start = start,
            previous = previous,
            expectedTotalBytes = expectedTotalBytes,
            headers = headers,
            clientOverride = clientOverride,
            trafficPriority = trafficPriority,
            serverId = serverId,
            onProgress = onProgress,
        )
        if (resumed != null) return resumed

        // A rejected Range gets one full request. A failed full request can never reuse this prefix.
        coroutineContext.ensureActive()
        Files.deleteIfExists(resumeFile.toPath())
        onProgress(0L, expectedTotalBytes)
        return checkNotNull(
            attempt(
                url = url,
                partFile = partFile,
                resumeFile = resumeFile,
                start = 0L,
                previous = null,
                expectedTotalBytes = expectedTotalBytes,
                headers = headers,
                clientOverride = clientOverride,
                trafficPriority = trafficPriority,
                serverId = serverId,
                onProgress = onProgress,
            ),
        )
    }

    /** Returns null only for a 416 on a conditional range request. */
    private suspend fun attempt(
        url: String,
        partFile: File,
        resumeFile: File,
        start: Long,
        previous: ResumeInfo?,
        expectedTotalBytes: Long,
        headers: Map<String, String>,
        clientOverride: OkHttpClient?,
        trafficPriority: SourceTrafficPriority,
        serverId: ServerId?,
        onProgress: suspend (Long, Long) -> Unit,
    ): Long? = coroutineScope {
        val request = Request.Builder().url(url)
            .apply {
                tag(SourceTrafficPriority::class.java, trafficPriority)
                if (serverId != null) {
                    tag(ServerId::class.java, serverId)
                }
                headers.forEach { (name, value) ->
                    if (name.isNotBlank() &&
                        !name.equals("Range", ignoreCase = true) &&
                        !name.equals("If-Range", ignoreCase = true) &&
                        !name.equals("Accept-Encoding", ignoreCase = true)
                    ) {
                        header(name, value)
                    }
                }
            }
            .header("Accept-Encoding", "identity")
            .apply {
                if (previous != null) {
                    header("Range", "bytes=$start-")
                    header("If-Range", previous.validator.value)
                }
            }
            .build()
        val call = (clientOverride ?: streamingOkHttpClient).newCall(request)
        val finished = CompletableDeferred<Unit>()
        // Cancel the socket immediately, even while the download coroutine is blocked in a body read.
        launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            try {
                finished.await()
            } catch (cancel: CancellationException) {
                call.cancel()
                throw cancel
            }
        }
        try {
            ensureActive()
            call.execute().use { response ->
                if (response.code == 416 && previous != null) {
                    call.cancel()
                    return@use null
                }
                try {
                    transfer(response, partFile, resumeFile, start, previous, expectedTotalBytes, onProgress)
                } catch (error: Throwable) {
                    call.cancel()
                    throw error
                }
            }
        } finally {
            finished.complete(Unit)
        }
    }

    private suspend fun transfer(
        response: Response,
        partFile: File,
        resumeFile: File,
        existingBytes: Long,
        previous: ResumeInfo?,
        estimate: Long,
        onProgress: suspend (Long, Long) -> Unit,
    ): Long {
        if (response.code != 200 && response.code != 206) {
            throw IOException("HTTP ${response.code}: ${response.message}")
        }
        val encodings = response.headers.values("Content-Encoding")
        if (encodings.isNotEmpty() && !encodings.singleOrNull().equals("identity", ignoreCase = true)) {
            invalidResponse("unexpected Content-Encoding")
        }
        val etags = response.headers.values("ETag")
        val modifiedDates = response.headers.values("Last-Modified")
        if (etags.size > 1 || modifiedDates.size > 1 || response.headers.values("Content-Length").size > 1) {
            invalidResponse("ambiguous representation headers")
        }
        val etag = etags.singleOrNull()
        val lastModified = modifiedDates.singleOrNull()
        val length = response.body.contentLength().takeIf { it >= 0L }
        val append = response.code == 206
        val start = if (append) existingBytes else 0L
        val total = if (append) {
            val range = response.headers.values("Content-Range").singleOrNull()
            val groups = range?.let(CONTENT_RANGE::matchEntire)?.groupValues
            val first = groups?.get(1)?.toLongOrNull()
            val last = groups?.get(2)?.toLongOrNull()
            val size = groups?.get(3)?.toLongOrNull()
            if (previous == null || existingBytes <= 0 || first != existingBytes || last == null || size == null ||
                last < existingBytes || last != size - 1 ||
                (length != null && length != size - existingBytes) ||
                (previous.total != null && previous.total != size)
            ) invalidResponse("inconsistent Content-Range")
            val returnedValidator = when (previous.validator) {
                is Validator.ETag -> etag
                is Validator.Date -> lastModified
            }
            if (returnedValidator != null && returnedValidator != previous.validator.value) {
                invalidResponse("changed representation validator")
            }
            size
        } else {
            if (response.header("Content-Range") != null) invalidResponse("unexpected Content-Range")
            length
        }
        val validator = if (append) {
            checkNotNull(previous).validator
        } else {
            Validator.fromHeaders(etag, lastModified, response.headers.values("Date").singleOrNull())
        }

        coroutineContext.ensureActive()
        var downloaded = start
        var lastReported = start
        try {
            // Remove old metadata before truncating a replaced representation.
            if (!append) Files.deleteIfExists(resumeFile.toPath())
            FileOutputStream(partFile, append).use { out ->
                if (validator != null) ResumeInfo(total, validator).save(resumeFile)
                val input = response.body.byteStream()
                val buffer = ByteArray(IO_BUFFER_BYTES)
                while (true) {
                    coroutineContext.ensureActive()
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (total != null && read > total - downloaded) invalidResponse("body exceeded declared length")
                    coroutineContext.ensureActive()
                    out.write(buffer, 0, read)
                    downloaded += read
                    if (downloaded - lastReported >= PROGRESS_NOTIFY_STEP_BYTES) {
                        lastReported = downloaded
                        onProgress(downloaded, (total ?: estimate).coerceAtLeast(downloaded))
                    }
                }
                if (downloaded == 0L || (total != null && downloaded != total)) {
                    invalidResponse("incomplete download body")
                }
                out.fd.sync()
            }
        } catch (error: ProtocolException) {
            // Even if pause wins the race, malformed bytes cannot contribute to the next resume.
            RandomAccessFile(partFile, "rw").use { it.setLength(start) }
            if (append && previous != null) previous.save(resumeFile) else resumeFile.delete()
            throw error
        }
        return downloaded
    }

    fun publish(partFile: File, targetFile: File) {
        if (!fileSystem.rename(partFile, targetFile)) {
            throw IOException("Failed to rename ${partFile.name} -> ${targetFile.name}")
        }
        discardPartial(targetFile)
    }

    fun discardPartial(targetFile: File): Boolean {
        val partRemoved = deleteIfExists(storageDirs.tempPartFileFor(targetFile))
        val resumeRemoved = deleteIfExists(resumeFileFor(targetFile))
        return partRemoved && resumeRemoved
    }

    private fun deleteIfExists(file: File): Boolean {
        if (!fileSystem.exists(file)) return true
        val deleted = runCatching { fileSystem.delete(file) }.getOrDefault(false)
        return deleted && !fileSystem.exists(file) || !fileSystem.exists(file)
    }

    private fun resumeFileFor(targetFile: File) = File(targetFile.parentFile, "${targetFile.name}.resume.part")

    private sealed interface Validator {
        val value: String

        data class ETag(override val value: String) : Validator
        data class Date(override val value: String) : Validator

        companion object {
            fun fromHeaders(etag: String?, lastModified: String?, date: String?): Validator? {
                // If-Range dates are allowed only without an entity-tag and with proof of strength.
                if (etag != null) return if (STRONG_ETAG.matches(etag)) ETag(etag) else null
                val modifiedAt = parseHttpDate(lastModified) ?: return null
                val servedAt = parseHttpDate(date) ?: return null
                return if (servedAt - modifiedAt >= 60) Date(checkNotNull(lastModified)) else null
            }
        }
    }

    private data class ResumeInfo(val total: Long?, val validator: Validator) {
        fun save(file: File) {
            val type = when (validator) {
                is Validator.ETag -> "etag"
                is Validator.Date -> "date"
            }
            file.writeText("if-range-v1\n${total ?: -1}\n$type\n${validator.value}\n")
        }

        companion object {
            fun load(file: File): ResumeInfo? {
                val values = try {
                    file.readLines()
                } catch (_: IOException) {
                    return null
                }
                if (values.size != 4 || values[0] != "if-range-v1") return null
                val total = values[1].toLongOrNull()?.takeIf { it == -1L || it > 0 } ?: return null
                val raw = values[3]
                val validator = when (values[2]) {
                    "etag" -> raw.takeIf(STRONG_ETAG::matches)?.let { Validator.ETag(it) }
                    "date" -> raw.takeIf { parseHttpDate(it) != null }?.let { Validator.Date(it) }
                    else -> null
                } ?: return null
                return ResumeInfo(total.takeIf { it > 0 }, validator)
            }
        }
    }

    companion object {
        private const val IO_BUFFER_BYTES: Int = 64 * 1024
        private const val PROGRESS_NOTIFY_STEP_BYTES: Long = 128 * 1024L
        private val CONTENT_RANGE = Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+)", RegexOption.IGNORE_CASE)
        private val STRONG_ETAG = Regex("\"[!#-~]*\"")
        private val HTTP_DATE = DateTimeFormatter.ofPattern("EEE, dd MMM uuuu HH:mm:ss 'GMT'", Locale.US)
            .withResolverStyle(ResolverStyle.STRICT)

        private fun parseHttpDate(value: String?): Long? {
            if (value == null) return null
            return try {
                val date = LocalDateTime.parse(value, HTTP_DATE)
                if (date.year !in 1900..9999 || HTTP_DATE.format(date) != value) return null
                date.toEpochSecond(ZoneOffset.UTC)
            } catch (_: DateTimeParseException) {
                null
            }
        }

        private fun invalidResponse(reason: String): Nothing = throw ProtocolException(reason)
    }
}
