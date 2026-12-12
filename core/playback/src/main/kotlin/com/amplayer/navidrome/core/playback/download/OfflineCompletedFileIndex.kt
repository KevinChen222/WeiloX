package com.amplayer.navidrome.core.playback.download

import androidx.media3.common.util.UnstableApi
import com.amplayer.navidrome.core.database.DownloadStatus
import com.amplayer.navidrome.core.database.OfflineDownloadRecord
import com.amplayer.navidrome.core.database.OfflineDownloadStore
import com.amplayer.navidrome.core.model.AudioFormat
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.OfflineDownloadQuality
import com.amplayer.navidrome.core.playback.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext

internal data class OfflineDownloadKey(val serverId: ServerId, val songId: String)

internal class PublishCommitFailedException(cause: Throwable) : Exception(cause)

internal fun OfflineDownloadRecord.isSourceOriginal(): Boolean? {
    if (maxBitRateKbps < 0) return null
    val requestedFormat = AudioFormat.entries.firstOrNull {
        it.apiFormatParam.isNotBlank() && it.apiFormatParam.equals(format, ignoreCase = true)
    } ?: return null
    return TranscodeProfile(requestedFormat, maxBitRateKbps).isOriginalStream
}

internal fun OfflineDownloadRecord.toTranscodeProfile(): TranscodeProfile {
    val audioFormat = AudioFormat.entries.firstOrNull {
        it.apiFormatParam.equals(format, ignoreCase = true)
    } ?: AudioFormat.RAW
    return TranscodeProfile(audioFormat, maxBitRateKbps.coerceAtLeast(0), audioFormat != AudioFormat.RAW)
}

/**
 * Maintains the active server's in-memory `< 1ms` completed offline file index, reconciles
 * pending publish/delete rows and orphan files on disk, handles atomic publish commits, and
 * performs checked local file cleanup & disk accounting.
 */
@UnstableApi
internal class OfflineCompletedFileIndex(
    private val downloadStore: OfflineDownloadStore,
    private val storageDirs: OfflineStorageDirs,
    private val rangeDownloader: OfflineRangeDownloader,
    private val fileSystem: OfflineFileSystem,
    private val scope: CoroutineScope,
    private val localizedMessage: (Int, String) -> String,
    private val isJobActive: (OfflineDownloadKey) -> Boolean,
    private val inFlightDigestsForServer: (ServerId) -> Set<String>,
    private val submitSerialized: (OfflineDownloadKey, suspend () -> Unit) -> Job,
) {
    private val completedFilesCache = ConcurrentHashMap<OfflineDownloadKey, CompletedFile>()
    private val completedIndexLock = Any()
    private var boundIndexServerId: ServerId? = null
    private var completedIndexJob: Job? = null

    /**
     * Maintains at most one active Room Flow subscription for the active server's completed-file
     * index. Rebinding the same active server is a no-op; switching servers or passing `null`
     * cancels the previous subscription and prunes its cached entries. The initial emission per
     * bind also reconciles pending publish/delete rows and orphan files on disk.
     */
    fun bind(serverId: ServerId?) {
        val previousJob: Job?
        val newJob: Job?
        synchronized(completedIndexLock) {
            val hasLiveJob = completedIndexJob?.let { !it.isCompleted && !it.isCancelled } == true
            if (serverId == boundIndexServerId && (serverId == null || hasLiveJob)) {
                return
            }
            previousJob = completedIndexJob
            completedIndexJob = null
            boundIndexServerId = serverId
            completedFilesCache.keys.removeIf { it.serverId != serverId }
            newJob = serverId?.let { targetServerId ->
                lateinit var launched: Job
                launched = scope.launch(start = CoroutineStart.LAZY) {
                    var reconciledOnBind = false
                    downloadStore.observeAll(targetServerId).collect { records ->
                        reconcileCompletedCacheEmission(targetServerId, launched, records)
                        if (!reconciledOnBind) {
                            reconciledOnBind = true
                            reconcileSnapshot(targetServerId, records)
                        }
                    }
                }
                completedIndexJob = launched
                launched
            }
        }
        previousJob?.cancel()
        newJob?.start()
    }

    suspend fun reconcile(serverId: ServerId) {
        val records = downloadStore.observeAll(serverId).first()
        reconcileSnapshot(serverId, records)
    }

    fun putIfBound(key: OfflineDownloadKey, file: File, isSourceOriginal: Boolean?) {
        val completed = CompletedFile(file, isSourceOriginal)
        synchronized(completedIndexLock) {
            if (boundIndexServerId == key.serverId) {
                completedFilesCache[key] = completed
            }
        }
    }

    fun remove(key: OfflineDownloadKey) {
        completedFilesCache.remove(key)
    }

    fun removeForServer(serverId: ServerId) {
        completedFilesCache.keys.removeIf { it.serverId == serverId }
    }

    fun resolveCompletedFile(serverId: ServerId, songId: String): File? {
        val key = OfflineDownloadKey(serverId, songId)
        val cached = completedFilesCache[key] ?: return null
        if (fileSystem.isNonEmptyFile(cached.file)) return cached.file
        completedFilesCache.remove(key, cached)
        return null
    }

    fun completedFileIsSourceOriginal(serverId: ServerId, songId: String, file: File): Boolean? =
        completedFilesCache[OfflineDownloadKey(serverId, songId)]
            ?.takeIf { it.file == file }
            ?.isSourceOriginal

    fun isCompletedFilePresent(record: OfflineDownloadRecord?): File? {
        if (record == null || record.status != DownloadStatus.COMPLETED || record.localFilePath.isBlank()) {
            return null
        }
        val file = File(record.localFilePath)
        return file.takeIf { fileSystem.isNonEmptyFile(it) }
    }

    fun buildQueuedRecord(
        song: Song,
        quality: OfflineDownloadQuality,
        albumId: String?,
        playlistId: String?,
        existingCreatedAtEpochMs: Long?,
    ): OfflineDownloadRecord {
        val (formatParam, maxBitRate, ext) = when (quality) {
            OfflineDownloadQuality.ORIGINAL_LOSSLESS -> {
                val resolvedExt = if (song.serverId.isPluginId && song.audioFormat == AudioFormat.UNKNOWN) {
                    song.suffix?.trim()?.lowercase()?.removePrefix(".")?.takeIf { it.isNotBlank() } ?: "audio"
                } else {
                    song.audioFormat.name.lowercase().ifBlank { "audio" }
                }
                Triple(AudioFormat.RAW.apiFormatParam, 0, resolvedExt)
            }
            OfflineDownloadQuality.OPUS_SPACE_SAVER -> Triple(
                AudioFormat.OPUS.apiFormatParam,
                OfflineDownloadManager.OPUS_OFFLINE_BITRATE_KBPS,
                "opus",
            )
        }
        val targetFile = storageDirs.targetFileFor(song.serverId, song.id, ext)
        val existingBytes = storageDirs.tempPartFileFor(targetFile)
            .takeIf { fileSystem.exists(it) }
            ?.let { fileSystem.length(it) }
            ?: 0L
        return OfflineDownloadRecord(
            serverId = song.serverId,
            songId = song.id,
            localFilePath = targetFile.absolutePath,
            format = formatParam,
            maxBitRateKbps = maxBitRate,
            status = DownloadStatus.QUEUED,
            bytesDownloaded = existingBytes,
            totalBytes = song.sizeBytes.coerceAtLeast(0L),
            albumId = albumId,
            playlistId = playlistId,
            createdAtEpochMs = existingCreatedAtEpochMs ?: System.currentTimeMillis(),
        )
    }

    /**
     * Persists PUBLISHING intent before renaming, commits COMPLETED in Room, and exposes the
     * target in memory cache only after Room confirms the commit.
     */
    suspend fun publishAndCommit(
        record: OfflineDownloadRecord,
        part: File,
        target: File,
        total: Long,
    ) {
        coroutineContext.ensureActive()
        withContext(NonCancellable) {
            downloadStore.updateProgress(
                serverId = record.serverId,
                songId = record.songId,
                bytesDownloaded = total,
                totalBytes = total,
                status = DownloadStatus.PUBLISHING,
            )
            rangeDownloader.publish(part, target)
            try {
                downloadStore.markCompleted(record.serverId, record.songId, target.absolutePath, total)
            } catch (error: Throwable) {
                throw PublishCommitFailedException(error)
            }
            putIfBound(
                OfflineDownloadKey(record.serverId, record.songId),
                target,
                record.isSourceOriginal(),
            )
        }
    }

    suspend fun deleteStoredRecord(
        key: OfflineDownloadKey,
        record: OfflineDownloadRecord,
        markDeletingFirst: Boolean,
    ): Boolean {
        if (markDeletingFirst) {
            downloadStore.markStatus(key.serverId, key.songId, DownloadStatus.DELETING, errorMessage = null)
        }
        completedFilesCache.remove(key)
        return if (deleteFilesForRecord(record)) {
            downloadStore.delete(key.serverId, key.songId)
            true
        } else {
            downloadStore.markStatus(
                key.serverId,
                key.songId,
                DownloadStatus.DELETING,
                errorMessage = localizedMessage(
                    R.string.playback_download_delete_failed,
                    OfflineDownloadManager.DELETE_FAILED_MESSAGE,
                ),
            )
            false
        }
    }

    fun deleteFilesForRecord(record: OfflineDownloadRecord): Boolean {
        val path = record.localFilePath.takeIf { it.isNotBlank() } ?: return true
        val target = File(path)
        val targetRemoved = deleteFileChecked(target)
        val partialsRemoved = rangeDownloader.discardPartial(target)
        val cacheStageRemoved = deleteFileChecked(File(target.parentFile, "${target.name}.cache.part"))
        return targetRemoved && partialsRemoved && cacheStageRemoved
    }

    fun deleteFileChecked(file: File): Boolean {
        if (!fileSystem.exists(file)) return true
        val deleted = runCatching { fileSystem.delete(file) }.getOrDefault(false)
        return (deleted && !fileSystem.exists(file)) || !fileSystem.exists(file)
    }

    fun deleteServerDirectory(serverId: ServerId) {
        val serverDir = storageDirs.serverDirFor(serverId)
        if (fileSystem.exists(serverDir)) {
            fileSystem.listFiles(serverDir).forEach { child ->
                deleteFileChecked(child)
            }
            deleteFileChecked(serverDir)
        }
        if (serverDir.exists()) {
            runCatching { serverDir.deleteRecursively() }
        }
    }

    suspend fun reconcileRecord(key: OfflineDownloadKey) {
        if (isJobActive(key)) return
        val record = downloadStore.getDownload(key.serverId, key.songId) ?: return
        when (record.status) {
            DownloadStatus.DELETING -> {
                deleteStoredRecord(key, record, markDeletingFirst = false)
            }

            DownloadStatus.PUBLISHING -> {
                val target = validPublishedTarget(record)
                if (target != null) {
                    rangeDownloader.discardPartial(target)
                    deleteFileChecked(File(target.parentFile, "${target.name}.cache.part"))
                    val size = fileSystem.length(target)
                    downloadStore.markCompleted(record.serverId, record.songId, target.absolutePath, size)
                    putIfBound(key, target, record.isSourceOriginal())
                } else {
                    completedFilesCache.remove(key)
                    record.localFilePath.takeIf { it.isNotBlank() }?.let { path ->
                        val targetFile = File(path)
                        if (fileSystem.exists(targetFile)) deleteFileChecked(targetFile)
                    }
                    downloadStore.markStatus(
                        record.serverId,
                        record.songId,
                        DownloadStatus.FAILED,
                        errorMessage = localizedMessage(
                            R.string.playback_download_publish_incomplete,
                            OfflineDownloadManager.PUBLISH_INCOMPLETE_MESSAGE,
                        ),
                    )
                }
            }

            DownloadStatus.COMPLETED -> {
                val file = record.localFilePath.takeIf { it.isNotBlank() }?.let(::File)
                if (file == null || !fileSystem.isNonEmptyFile(file)) {
                    completedFilesCache.remove(key)
                    downloadStore.markStatus(
                        record.serverId,
                        record.songId,
                        DownloadStatus.FAILED,
                        errorMessage = localizedMessage(
                            R.string.playback_download_missing_local_file,
                            OfflineDownloadManager.MISSING_LOCAL_FILE_MESSAGE,
                        ),
                    )
                }
            }

            else -> Unit
        }
    }

    private fun reconcileCompletedCacheEmission(
        serverId: ServerId,
        ownerJob: Job,
        records: List<OfflineDownloadRecord>,
    ) {
        val activeCompleted = HashMap<OfflineDownloadKey, CompletedFile>(records.size)
        records.forEach { rec ->
            if (rec.serverId != serverId) return@forEach
            val file = rec.localFilePath.takeIf { it.isNotBlank() }?.let(::File)
            if (rec.status == DownloadStatus.COMPLETED && file != null && fileSystem.isNonEmptyFile(file)) {
                activeCompleted[OfflineDownloadKey(rec.serverId, rec.songId)] =
                    CompletedFile(file, rec.isSourceOriginal())
            }
        }
        synchronized(completedIndexLock) {
            if (boundIndexServerId != serverId || completedIndexJob !== ownerJob) return
            completedFilesCache.keys.removeIf { key ->
                key.serverId == serverId && !activeCompleted.containsKey(key)
            }
            activeCompleted.forEach { (key, completed) ->
                completedFilesCache[key] = completed
            }
        }
    }

    private suspend fun reconcileSnapshot(
        serverId: ServerId,
        records: List<OfflineDownloadRecord>,
    ) {
        records.forEach { rec ->
            if (rec.serverId != serverId) return@forEach
            val key = OfflineDownloadKey(rec.serverId, rec.songId)
            val needsCheck = when (rec.status) {
                DownloadStatus.PUBLISHING,
                DownloadStatus.DELETING,
                -> true
                DownloadStatus.COMPLETED -> {
                    val file = rec.localFilePath.takeIf { it.isNotBlank() }?.let(::File)
                    file == null || !fileSystem.isNonEmptyFile(file)
                }
                else -> false
            }
            if (needsCheck) {
                submitSerialized(key) { reconcileRecord(key) }.join()
            }
        }
        cleanOrphanFiles(serverId, records)
    }

    private fun validPublishedTarget(record: OfflineDownloadRecord): File? {
        val path = record.localFilePath.takeIf { it.isNotBlank() } ?: return null
        val target = File(path)
        if (target.name.endsWith(".part", ignoreCase = true)) return null
        val expectedDir = storageDirs.serverDirFor(record.serverId)
        val expectedPrefix = "${storageDirs.songDigest(record.songId)}."
        if (target.parentFile?.absolutePath != expectedDir.absolutePath || !target.name.startsWith(expectedPrefix)) {
            return null
        }
        val isOpusSpec = record.format.equals(AudioFormat.OPUS.apiFormatParam, ignoreCase = true) &&
            record.maxBitRateKbps > 0
        if (isOpusSpec && !target.extension.equals("opus", ignoreCase = true)) return null
        if (!fileSystem.isNonEmptyFile(target)) return null
        val actualLength = fileSystem.length(target)
        if (record.totalBytes > 0L && actualLength != record.totalBytes) return null
        return target
    }

    private fun cleanOrphanFiles(serverId: ServerId, records: List<OfflineDownloadRecord>) {
        val serverDir = storageDirs.serverDirFor(serverId)
        if (!fileSystem.exists(serverDir)) return
        val referencedPaths = HashSet<String>(records.size)
        records.forEach { rec ->
            if (rec.serverId == serverId && rec.localFilePath.isNotBlank()) {
                referencedPaths += rec.localFilePath
            }
        }
        completedFilesCache.forEach { (key, completed) ->
            if (key.serverId == serverId) referencedPaths += completed.file.absolutePath
        }
        val inFlightDigests = inFlightDigestsForServer(serverId)
        fileSystem.listFiles(serverDir).forEach { file ->
            if (!file.isFile || file.name.endsWith(".part", ignoreCase = true)) return@forEach
            if (file.absolutePath in referencedPaths) return@forEach
            if (inFlightDigests.any { digest -> file.name.startsWith("$digest.") }) return@forEach
            deleteFileChecked(file)
        }
    }

    private data class CompletedFile(val file: File, val isSourceOriginal: Boolean?)
}
