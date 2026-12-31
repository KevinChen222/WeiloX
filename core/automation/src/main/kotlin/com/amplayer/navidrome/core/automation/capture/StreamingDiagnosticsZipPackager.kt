package com.amplayer.navidrome.core.automation.capture

import com.amplayer.navidrome.core.automation.di.DiagnosticsCacheDir
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsCaptureMode
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsFrameDeltaRecord
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsLogLine
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsManifest
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsStepEntry
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsStreamJson
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsSummary
import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.encodeToString

/**
 * Optional precomputed video asset hook (`screen.mp4` + `video-index.jsonl`) packaged with
 * `STORED` compression so MP4 bytes are never double-compressed.
 */
data class StoredVideoAsset(
    val file: File,
    val fileName: String = StreamingDiagnosticsZipPackager.FILE_SCREEN_MP4,
    val sizeBytes: Long,
    val crc32: Long,
    val videoIndexJsonl: String? = null,
)

/**
 * Complete materialized diagnostics payload persisted to disk and streamed as a ZIP archive.
 */
data class DiagnosticsBundlePayload(
    val requestId: String,
    val manifest: DiagnosticsManifest,
    val steps: List<DiagnosticsStepEntry>,
    val frames: List<DiagnosticsFrameDeltaRecord>,
    val logs: List<DiagnosticsLogLine>,
    val summary: DiagnosticsSummary,
    val shots: List<StoredShotAsset> = emptyList(),
    val video: StoredVideoAsset? = null,
)

/**
 * Metadata describing a committed bundle stored in the diagnostics cache.
 */
data class CommittedBundleInfo(
    val requestId: String,
    val totalDiskBytes: Long,
    val fileNames: List<String>,
    val createdAtElapsedMs: Long,
)

/**
 * Streaming ZIP packager and LRU disk cache backed by `context.cacheDir/adb_diag`.
 *
 * Streams ZIP entries through a 64 KiB [ZipOutputStream] directly into any caller
 * [OutputStream] with zero full-archive memory buffering, storing PNG/MP4 media via
 * `ZipEntry.STORED` using precomputed `CRC32` and exact byte lengths.
 */
@Singleton
class StreamingDiagnosticsZipPackager private constructor(
    private val cacheRootDir: File,
    private val clock: MonotonicClock,
    private val maxBundles: Int,
    private val maxTotalBytes: Long,
    private val bundleTtlMs: Long,
    private val freeSpaceProvider: (() -> Long)? = null,
) {
    @Inject
    constructor(
        @DiagnosticsCacheDir cacheRootDir: File,
        clock: MonotonicClock,
    ) : this(
        cacheRootDir = cacheRootDir,
        clock = clock,
        maxBundles = DEFAULT_MAX_BUNDLES,
        maxTotalBytes = DEFAULT_MAX_TOTAL_BYTES,
        bundleTtlMs = DEFAULT_BUNDLE_TTL_MS,
    )

    private class StoredShotRecord(
        val entryPath: String,
        val file: File,
        val sizeBytes: Long,
        val crc32: Long,
    )

    private class StoredVideoRecord(
        val entryPath: String,
        val file: File,
        val sizeBytes: Long,
        val crc32: Long,
        val indexFile: File?,
    )

    private class BundleRecord(
        val requestId: String,
        val dir: File,
        val createdAtElapsedMs: Long,
        val totalDiskBytes: Long,
        val shots: List<StoredShotRecord>,
        val hasShotIndex: Boolean,
        val video: StoredVideoRecord?,
        var activeStreams: Int = 0,
    )

    private val lock = Any()
    private val bundles = LinkedHashMap<String, BundleRecord>(16, 0.75f, true)

    fun createTempSessionDir(requestId: String): File {
        cacheRootDir.mkdirs()
        return File(cacheRootDir, ".staging_$requestId").apply { mkdirs() }
    }

    fun cleanupTempSessionDir(dir: File) {
        if (dir.exists()) dir.deleteRecursively()
    }

    fun hasSufficientStorage(minFreeBytes: Long = DEFAULT_MIN_FREE_STORAGE_BYTES): Boolean {
        cacheRootDir.mkdirs()
        val usable = freeSpaceProvider?.invoke() ?: cacheRootDir.usableSpace
        return usable <= 0L || usable >= minFreeBytes
    }

    fun commitBundle(payload: DiagnosticsBundlePayload): CommittedBundleInfo {
        cacheRootDir.mkdirs()
        val bundleDir = File(cacheRootDir, payload.requestId)
        if (bundleDir.exists()) bundleDir.deleteRecursively()
        bundleDir.mkdirs()

        val shotRecords = mutableListOf<StoredShotRecord>()
        val includeShotIndex = payload.manifest.captureMode == DiagnosticsCaptureMode.SHOTS || payload.shots.isNotEmpty()
        if (payload.shots.isNotEmpty()) {
            val shotsDir = File(bundleDir, SHOTS_DIR_NAME).apply { mkdirs() }
            for (shot in payload.shots) {
                val dest = File(shotsDir, shot.entry.fileName)
                moveOrCopyFile(shot.file, dest)
                shotRecords += StoredShotRecord(
                    entryPath = "$SHOTS_DIR_NAME/${shot.entry.fileName}",
                    file = dest,
                    sizeBytes = shot.entry.sizeBytes,
                    crc32 = shot.entry.crc32,
                )
            }
        }
        if (includeShotIndex) {
            val shotIndexContent = buildJsonl(payload.shots.map { it.entry }) { DiagnosticsStreamJson.encodeToString(it) }
            File(bundleDir, FILE_SHOT_INDEX_JSONL).writeText(shotIndexContent, Charsets.UTF_8)
        }

        val videoRecord = payload.video?.let { video ->
            val dest = File(bundleDir, video.fileName)
            moveOrCopyFile(video.file, dest)
            val indexFile = video.videoIndexJsonl?.let { idx ->
                File(bundleDir, FILE_VIDEO_INDEX_JSONL).apply { writeText(idx, Charsets.UTF_8) }
            }
            StoredVideoRecord(
                entryPath = video.fileName,
                file = dest,
                sizeBytes = video.sizeBytes,
                crc32 = video.crc32,
                indexFile = indexFile,
            )
        }

        val fileNames = buildList {
            add(FILE_MANIFEST_JSON)
            add(FILE_STEPS_JSONL)
            add(FILE_FRAMES_JSONL)
            add(FILE_LOGS_JSONL)
            add(FILE_SUMMARY_JSON)
            for (shot in shotRecords) add(shot.entryPath)
            if (includeShotIndex) add(FILE_SHOT_INDEX_JSONL)
            if (videoRecord != null) {
                add(videoRecord.entryPath)
                if (videoRecord.indexFile != null) add(FILE_VIDEO_INDEX_JSONL)
            }
        }

        val finalizedManifest = payload.manifest.copy(
            shotCount = shotRecords.size,
            hasVideo = videoRecord != null,
            videoFile = videoRecord?.entryPath,
            videoIndexFile = if (videoRecord?.indexFile != null) FILE_VIDEO_INDEX_JSONL else null,
            files = fileNames,
        )
        File(bundleDir, FILE_MANIFEST_JSON).writeText(AutomationJson.encodeToString(finalizedManifest), Charsets.UTF_8)
        File(bundleDir, FILE_STEPS_JSONL).writeText(
            buildJsonl(payload.steps) { DiagnosticsStreamJson.encodeToString(it) },
            Charsets.UTF_8,
        )
        File(bundleDir, FILE_FRAMES_JSONL).writeText(
            buildJsonl(payload.frames) { DiagnosticsStreamJson.encodeToString(it) },
            Charsets.UTF_8,
        )
        File(bundleDir, FILE_LOGS_JSONL).writeText(
            buildJsonl(payload.logs) { DiagnosticsStreamJson.encodeToString(it) },
            Charsets.UTF_8,
        )
        File(bundleDir, FILE_SUMMARY_JSON).writeText(AutomationJson.encodeToString(payload.summary), Charsets.UTF_8)

        val totalDiskBytes = computeDirectoryBytes(bundleDir)
        val now = clock.elapsedRealtimeMillis()
        synchronized(lock) {
            bundles.remove(payload.requestId)?.let { old ->
                if (old.activeStreams == 0 && old.dir != bundleDir) old.dir.deleteRecursively()
            }
            bundles[payload.requestId] = BundleRecord(
                requestId = payload.requestId,
                dir = bundleDir,
                createdAtElapsedMs = now,
                totalDiskBytes = totalDiskBytes,
                shots = shotRecords,
                hasShotIndex = includeShotIndex,
                video = videoRecord,
            )
            evictLocked(now)
        }
        return CommittedBundleInfo(
            requestId = payload.requestId,
            totalDiskBytes = totalDiskBytes,
            fileNames = fileNames,
            createdAtElapsedMs = now,
        )
    }

    fun hasBundle(requestId: String): Boolean = synchronized(lock) {
        val now = clock.elapsedRealtimeMillis()
        evictExpiredLocked(now)
        val record = bundles[requestId] ?: return@synchronized false
        record.dir.isDirectory
    }

    fun cachedBundleIds(): List<String> = synchronized(lock) {
        evictExpiredLocked(clock.elapsedRealtimeMillis())
        bundles.keys.toList()
    }

    fun totalCachedBytes(): Long = synchronized(lock) {
        evictExpiredLocked(clock.elapsedRealtimeMillis())
        bundles.values.sumOf { it.totalDiskBytes }
    }

    fun streamBundleZip(requestId: String, outputStream: OutputStream): Boolean {
        val record = synchronized(lock) {
            val now = clock.elapsedRealtimeMillis()
            evictExpiredLocked(now)
            val found = bundles[requestId] ?: return false
            if (!found.dir.isDirectory) {
                bundles.remove(requestId)
                return false
            }
            found.activeStreams++
            found
        }

        val buffer = ByteArray(ZIP_STREAM_BUFFER_BYTES)
        try {
            val buffered = BufferedOutputStream(outputStream, ZIP_STREAM_BUFFER_BYTES)
            val zipOut = ZipOutputStream(buffered)
            writeDeflatedFile(zipOut, FILE_MANIFEST_JSON, File(record.dir, FILE_MANIFEST_JSON), buffer)
            writeDeflatedFile(zipOut, FILE_STEPS_JSONL, File(record.dir, FILE_STEPS_JSONL), buffer)
            writeDeflatedFile(zipOut, FILE_FRAMES_JSONL, File(record.dir, FILE_FRAMES_JSONL), buffer)
            writeDeflatedFile(zipOut, FILE_LOGS_JSONL, File(record.dir, FILE_LOGS_JSONL), buffer)
            writeDeflatedFile(zipOut, FILE_SUMMARY_JSON, File(record.dir, FILE_SUMMARY_JSON), buffer)

            for (shot in record.shots) {
                if (shot.file.isFile) {
                    writeStoredFile(zipOut, shot.entryPath, shot.file, shot.sizeBytes, shot.crc32, buffer)
                }
            }
            if (record.hasShotIndex) {
                val idxFile = File(record.dir, FILE_SHOT_INDEX_JSONL)
                if (idxFile.isFile) {
                    writeDeflatedFile(zipOut, FILE_SHOT_INDEX_JSONL, idxFile, buffer)
                }
            }
            record.video?.let { video ->
                if (video.file.isFile) {
                    writeStoredFile(zipOut, video.entryPath, video.file, video.sizeBytes, video.crc32, buffer)
                }
                video.indexFile?.takeIf { it.isFile }?.let { idx ->
                    writeDeflatedFile(zipOut, FILE_VIDEO_INDEX_JSONL, idx, buffer)
                }
            }
            zipOut.finish()
            buffered.flush()
            return true
        } finally {
            synchronized(lock) {
                record.activeStreams = (record.activeStreams - 1).coerceAtLeast(0)
                evictLocked(clock.elapsedRealtimeMillis())
            }
        }
    }

    /**
     * Hook for `Application.onTrimMemory` to release expired or all non-active cached bundles.
     */
    fun trimCache(aggressive: Boolean = false) {
        synchronized(lock) {
            val now = clock.elapsedRealtimeMillis()
            evictExpiredLocked(now)
            if (aggressive) {
                val iter = bundles.entries.iterator()
                while (iter.hasNext()) {
                    val rec = iter.next().value
                    if (rec.activeStreams == 0) {
                        rec.dir.deleteRecursively()
                        iter.remove()
                    }
                }
            }
        }
    }

    private fun evictLocked(now: Long) {
        evictExpiredLocked(now)
        var totalBytes = bundles.values.sumOf { it.totalDiskBytes }
        val iter = bundles.entries.iterator()
        while (iter.hasNext() && (bundles.size > maxBundles || totalBytes > maxTotalBytes)) {
            val rec = iter.next().value
            if (rec.activeStreams > 0) continue
            totalBytes -= rec.totalDiskBytes
            rec.dir.deleteRecursively()
            iter.remove()
        }
    }

    private fun evictExpiredLocked(now: Long) {
        val iter = bundles.entries.iterator()
        while (iter.hasNext()) {
            val rec = iter.next().value
            if (rec.activeStreams > 0) continue
            if (now - rec.createdAtElapsedMs >= bundleTtlMs) {
                rec.dir.deleteRecursively()
                iter.remove()
            }
        }
    }

    private fun writeDeflatedFile(
        zipOut: ZipOutputStream,
        entryName: String,
        file: File,
        buffer: ByteArray,
    ) {
        val entry = ZipEntry(entryName).apply { method = ZipEntry.DEFLATED }
        zipOut.putNextEntry(entry)
        streamFile(file, zipOut, buffer)
        zipOut.closeEntry()
    }

    private fun writeStoredFile(
        zipOut: ZipOutputStream,
        entryName: String,
        file: File,
        expectedSize: Long,
        expectedCrc32: Long,
        buffer: ByteArray,
    ) {
        val actualSize = file.length()
        val crcVal = if (actualSize == expectedSize) expectedCrc32 else computeFileCrc32(file, buffer)
        val entry = ZipEntry(entryName).apply {
            method = ZipEntry.STORED
            size = actualSize
            compressedSize = actualSize
            crc = crcVal
        }
        zipOut.putNextEntry(entry)
        streamFile(file, zipOut, buffer)
        zipOut.closeEntry()
    }

    private fun streamFile(file: File, out: OutputStream, buffer: ByteArray) {
        BufferedInputStream(FileInputStream(file), buffer.size).use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read > 0) out.write(buffer, 0, read)
            }
        }
    }

    private fun computeFileCrc32(file: File, buffer: ByteArray): Long {
        val crc = CRC32()
        BufferedInputStream(FileInputStream(file), buffer.size).use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read > 0) crc.update(buffer, 0, read)
            }
        }
        return crc.value
    }

    private fun moveOrCopyFile(source: File, dest: File) {
        if (source.canonicalFile == dest.canonicalFile) return
        if (dest.exists()) dest.delete()
        if (!source.renameTo(dest)) {
            source.copyTo(dest, overwrite = true)
            source.delete()
        }
    }

    private fun computeDirectoryBytes(dir: File): Long =
        dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    private fun <T> buildJsonl(items: List<T>, encode: (T) -> String): String {
        if (items.isEmpty()) return ""
        val sb = StringBuilder(items.size * 64)
        for (item in items) {
            sb.append(encode(item)).append('\n')
        }
        return sb.toString()
    }

    companion object {
        const val CACHE_DIR_NAME: String = "adb_diag"
        const val SHOTS_DIR_NAME: String = "shots"
        const val FILE_MANIFEST_JSON: String = "manifest.json"
        const val FILE_STEPS_JSONL: String = "steps.jsonl"
        const val FILE_FRAMES_JSONL: String = "frames.jsonl"
        const val FILE_LOGS_JSONL: String = "logs.jsonl"
        const val FILE_SUMMARY_JSON: String = "summary.json"
        const val FILE_SHOT_INDEX_JSONL: String = "shot-index.jsonl"
        const val FILE_SCREEN_MP4: String = "screen.mp4"
        const val FILE_VIDEO_INDEX_JSONL: String = "video-index.jsonl"

        const val ZIP_STREAM_BUFFER_BYTES: Int = 64 * 1024
        const val DEFAULT_MAX_BUNDLES: Int = 5
        const val DEFAULT_MAX_TOTAL_BYTES: Long = 200L * 1024L * 1024L
        const val DEFAULT_BUNDLE_TTL_MS: Long = 10L * 60_000L
        const val DEFAULT_MIN_FREE_STORAGE_BYTES: Long = 32L * 1024L * 1024L

        fun createForTesting(
            cacheRootDir: File,
            clock: MonotonicClock,
            maxBundles: Int = DEFAULT_MAX_BUNDLES,
            maxTotalBytes: Long = DEFAULT_MAX_TOTAL_BYTES,
            bundleTtlMs: Long = DEFAULT_BUNDLE_TTL_MS,
            freeSpaceProvider: (() -> Long)? = null,
        ): StreamingDiagnosticsZipPackager = StreamingDiagnosticsZipPackager(
            cacheRootDir = cacheRootDir,
            clock = clock,
            maxBundles = maxBundles,
            maxTotalBytes = maxTotalBytes,
            bundleTtlMs = bundleTtlMs,
            freeSpaceProvider = freeSpaceProvider,
        )
    }
}
