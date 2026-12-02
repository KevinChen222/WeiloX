package com.amplayer.navidrome.core.playback.download

import androidx.media3.common.util.UnstableApi
import com.amplayer.navidrome.core.database.DownloadStatus
import com.amplayer.navidrome.core.database.OfflineDownloadRecord
import com.amplayer.navidrome.core.database.OfflineDownloadStore
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.AudioFormat
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.OfflineDownloadQuality
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlaybackSettingsRepository
import com.amplayer.navidrome.core.playback.cache.AudioCacheKeyFactory
import com.amplayer.navidrome.core.playback.network.NetworkStreamPolicy
import com.amplayer.navidrome.core.subsonic.CoverArtUrlProvider
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Singleton

/**
 * Offline download queue & persistence manager (M6.1).
 *
 * Supports single song / album / playlist downloads, original lossless (`/rest/download`) or
 * 128 kbps Opus transcoding, zero-traffic copy from `SimpleCache`, HTTP `Range` resumable `.part`
 * transfers, max concurrency `2`, Wi-Fi-only guard, and `< 1ms` local file lookup.
 */
@UnstableApi
@Singleton
class OfflineDownloadManager(
    private val downloadStore: OfflineDownloadStore,
    private val coverArtUrlProvider: CoverArtUrlProvider,
    streamingOkHttpClient: OkHttpClient,
    private val streamCacheController: StreamCacheController,
    private val storageDirs: OfflineStorageDirs,
    private val settingsRepository: PlaybackSettingsRepository,
    private val networkStreamPolicy: NetworkStreamPolicy,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private val rangeDownloader = OfflineRangeDownloader(streamingOkHttpClient, storageDirs)
    private val concurrencySemaphore = Semaphore(MAX_CONCURRENT_DOWNLOADS)
    private val activeJobs = ConcurrentHashMap<DownloadKey, Job>()
    private val commandTails = mutableMapOf<DownloadKey, Job>()
    private val completedFilesCache = ConcurrentHashMap<DownloadKey, CompletedFile>()
    private val wifiPausedJobs = ConcurrentHashMap<DownloadKey, Job>()

    @Volatile
    private var latestSettings: PlaybackSettings = PlaybackSettings()

    init {
        storageDirs.ensureDirectoriesExist()
        scope.launch {
            settingsRepository.settings.collectLatest { updated ->
                latestSettings = updated
                if (!updated.wifiOnlyDownloads && wifiPausedJobs.isNotEmpty()) {
                    resumeWifiPausedDownloads()
                }
            }
        }
        scope.launch {
            networkStreamPolicy.isMetered.collectLatest { isMetered ->
                if (!isMetered && wifiPausedJobs.isNotEmpty()) {
                    resumeWifiPausedDownloads()
                }
            }
        }
    }

    fun observeDownloads(serverId: ServerId): Flow<ImmutableList<OfflineDownloadRecord>> =
        downloadStore.observeAll(serverId)

    fun observeCompletedSongIds(serverId: ServerId): Flow<Set<String>> =
        downloadStore.observeCompletedSongIds(serverId)

    fun bindCompletedIndex(serverId: ServerId) {
        scope.launch {
            downloadStore.observeAll(serverId).collectLatest { records ->
                records.forEach { rec ->
                    val key = DownloadKey(rec.serverId, rec.songId)
                    val file = rec.localFilePath.takeIf { it.isNotBlank() }?.let(::File)
                    if (rec.status == DownloadStatus.COMPLETED && file != null && file.isFile && file.length() > 0L) {
                        completedFilesCache[key] = CompletedFile(file, rec.isSourceOriginal())
                    } else {
                        completedFilesCache.remove(key)
                    }
                }
            }
        }
    }

    fun resolveCompletedOfflineFile(serverId: ServerId, songId: String): File? {
        val key = DownloadKey(serverId, songId)
        completedFilesCache[key]?.let { cached ->
            if (cached.file.isFile && cached.file.length() > 0L) return cached.file
            completedFilesCache.remove(key, cached)
        }
        // Legacy paths are identified by the persisted index because their names can collide.
        val found = storageDirs.findCompletedTarget(serverId, songId)
        if (found != null) completedFilesCache.putIfAbsent(key, CompletedFile(found, null))
        return found
    }

    internal fun completedFileIsSourceOriginal(serverId: ServerId, songId: String, file: File): Boolean? =
        completedFilesCache[DownloadKey(serverId, songId)]?.takeIf { it.file == file }?.isSourceOriginal

    fun enqueueSong(
        song: Song,
        quality: OfflineDownloadQuality? = null,
        albumId: String? = song.albumId,
        playlistId: String? = null,
    ) {
        if (song.serverId.isLocalFolderId) return
        submit(DownloadKey(song.serverId, song.id)) {
            enqueueSongInternal(song, quality ?: latestSettings.offlineDownloadQuality, albumId, playlistId)
        }
    }

    fun enqueueAlbum(album: Album, songs: List<Song>, quality: OfflineDownloadQuality? = null) {
        if (album.serverId.isLocalFolderId) return
        songs.forEach { enqueueSong(it, quality, albumId = album.id) }
    }

    fun enqueuePlaylist(playlist: Playlist, songs: List<Song>, quality: OfflineDownloadQuality? = null) {
        if (playlist.serverId.isLocalFolderId) return
        songs.forEach { enqueueSong(it, quality, playlistId = playlist.id) }
    }

    fun pause(serverId: ServerId, songId: String) {
        val key = DownloadKey(serverId, songId)
        submit(key) {
            activeJobs[key]?.cancelAndJoin()
            wifiPausedJobs.remove(key)
            val existing = downloadStore.getDownload(serverId, songId) ?: return@submit
            if (existing.status == DownloadStatus.QUEUED || existing.status == DownloadStatus.DOWNLOADING ||
                existing.status == DownloadStatus.PAUSED
            ) {
                downloadStore.markStatus(serverId, songId, DownloadStatus.PAUSED, errorMessage = null)
            }
        }
    }

    fun resume(serverId: ServerId, songId: String) {
        val key = DownloadKey(serverId, songId)
        submit(key) {
            wifiPausedJobs.remove(key)
            resumeDownload(key)
        }
    }

    fun retry(serverId: ServerId, songId: String) = resume(serverId, songId)

    fun delete(serverId: ServerId, songId: String) {
        val key = DownloadKey(serverId, songId)
        submit(key) {
            activeJobs[key]?.cancelAndJoin()
            wifiPausedJobs.remove(key)
            completedFilesCache.remove(key)
            downloadStore.getDownload(serverId, songId)?.localFilePath?.takeIf { it.isNotBlank() }?.let { path ->
                val target = File(path)
                target.delete()
                rangeDownloader.discardPartial(target)
            }
            downloadStore.delete(serverId, songId)
        }
    }

    fun deleteAll(serverId: ServerId) {
        scope.launch {
            downloadStore.observeAll(serverId).first().forEach { delete(serverId, it.songId) }
        }
    }

    /** Commands for one song execute in submission order, including cancellation and writer cleanup. */
    private fun submit(key: DownloadKey, action: suspend () -> Unit) {
        val command = synchronized(commandTails) {
            val previous = commandTails[key]
            scope.launch(start = CoroutineStart.LAZY) {
                previous?.join()
                action()
            }.also { next -> commandTails[key] = next }
        }
        command.invokeOnCompletion {
            synchronized(commandTails) { commandTails.remove(key, command) }
        }
        command.start()
    }

    private suspend fun resumeDownload(key: DownloadKey) {
        if (activeJobs[key]?.isCompleted == false) return
        val existing = downloadStore.getDownload(key.serverId, key.songId) ?: return
        if (existing.status == DownloadStatus.COMPLETED) return
        val target = storageDirs.targetFileFor(key.serverId, key.songId, File(existing.localFilePath).extension)
        val record = existing.copy(
            localFilePath = target.absolutePath,
            status = DownloadStatus.QUEUED,
            errorMessage = null,
            bytesDownloaded = if (target.absolutePath == existing.localFilePath) existing.bytesDownloaded else 0L,
        )
        if (record.localFilePath == existing.localFilePath) {
            downloadStore.markStatus(key.serverId, key.songId, DownloadStatus.QUEUED, errorMessage = null)
        } else {
            // Historical filenames are not safe write targets. Retain the existing file and start fresh.
            downloadStore.upsert(record)
        }
        launchDownloadJob(record)
    }

    private suspend fun enqueueSongInternal(
        song: Song,
        quality: OfflineDownloadQuality,
        albumId: String?,
        playlistId: String?,
    ) {
        val key = DownloadKey(song.serverId, song.id)
        if (activeJobs[key]?.isCompleted == false) return
        wifiPausedJobs.remove(key)
        val existing = downloadStore.getDownload(song.serverId, song.id)
        if (existing?.status == DownloadStatus.COMPLETED && File(existing.localFilePath).length() > 0L) {
            completedFilesCache[key] =
                CompletedFile(File(existing.localFilePath), existing.isSourceOriginal())
            return
        }
        val (formatParam, maxBitRate, ext) = when (quality) {
            OfflineDownloadQuality.ORIGINAL_LOSSLESS -> Triple(
                AudioFormat.RAW.apiFormatParam, 0, song.audioFormat.name.lowercase().ifBlank { "audio" },
            )
            OfflineDownloadQuality.OPUS_SPACE_SAVER -> Triple(
                AudioFormat.OPUS.apiFormatParam, OPUS_OFFLINE_BITRATE_KBPS, "opus",
            )
        }
        val targetFile = storageDirs.targetFileFor(song.serverId, song.id, ext)
        val record = OfflineDownloadRecord(
            serverId = song.serverId,
            songId = song.id,
            localFilePath = targetFile.absolutePath,
            format = formatParam,
            maxBitRateKbps = maxBitRate,
            status = DownloadStatus.QUEUED,
            bytesDownloaded = storageDirs.tempPartFileFor(targetFile).takeIf { it.exists() }?.length() ?: 0L,
            totalBytes = song.sizeBytes.coerceAtLeast(0L),
            albumId = albumId,
            playlistId = playlistId,
            createdAtEpochMs = existing?.createdAtEpochMs ?: System.currentTimeMillis(),
        )
        downloadStore.upsert(record)
        launchDownloadJob(record)
    }

    private fun launchDownloadJob(record: OfflineDownloadRecord) {
        val key = DownloadKey(record.serverId, record.songId)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            concurrencySemaphore.withPermit { executeDownload(record) }
        }
        activeJobs[key] = job
        job.invokeOnCompletion { activeJobs.remove(key, job) }
        job.start()
    }

    private suspend fun executeDownload(record: OfflineDownloadRecord) = withContext(Dispatchers.IO) {
        val key = DownloadKey(record.serverId, record.songId)
        val targetFile = File(record.localFilePath)
        val profile = resolveTranscodeProfile(record)
        val cacheStage = File(targetFile.parentFile, "${targetFile.name}.cache.part")
        try {
            // Keep the saved network prefix intact until a complete cache copy is ready.
            val cacheKey = AudioCacheKeyFactory.createKey(record.serverId, record.songId, profile)
            val copied = streamCacheController.copyCompleteCachedTrackToFile(cacheKey, cacheStage)
            if (copied != null && copied > 0L) {
                completeDownload(record, cacheStage, targetFile, copied)
                return@withContext
            }

            if (!downloadsAllowedOnCurrentNetwork()) {
                val pausedJob = activeJobs.getValue(key)
                wifiPausedJobs[key] = pausedJob
                try {
                    downloadStore.markStatus(record.serverId, record.songId, DownloadStatus.PAUSED, WIFI_ONLY_PAUSED_MESSAGE)
                } catch (error: Exception) {
                    wifiPausedJobs.remove(key, pausedJob)
                    throw error
                }
                if (downloadsAllowedOnCurrentNetwork()) resumeWifiPausedDownloads()
                return@withContext
            }

            val url = resolveDownloadUrl(record, profile)
            if (url.isNullOrBlank()) {
                downloadStore.markStatus(record.serverId, record.songId, DownloadStatus.FAILED, "无法生成下载链接")
                return@withContext
            }
            val total = rangeDownloader.downloadToPart(url, targetFile, record.totalBytes) { done, size ->
                downloadStore.updateProgress(record.serverId, record.songId, done, size, DownloadStatus.DOWNLOADING)
            }
            completeDownload(record, storageDirs.tempPartFileFor(targetFile), targetFile, total)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            ensureActive()
            downloadStore.markStatus(
                record.serverId, record.songId, DownloadStatus.FAILED,
                error.localizedMessage ?: error.javaClass.simpleName,
            )
        } finally {
            cacheStage.delete()
        }
    }

    private suspend fun completeDownload(record: OfflineDownloadRecord, part: File, target: File, total: Long) {
        kotlin.coroutines.coroutineContext.ensureActive()
        // Once publication starts, pause/delete must wait for the file and database state to agree.
        withContext(NonCancellable) {
            rangeDownloader.publish(part, target)
            completedFilesCache[DownloadKey(record.serverId, record.songId)] = CompletedFile(target, record.isSourceOriginal())
            downloadStore.markCompleted(record.serverId, record.songId, target.absolutePath, total)
        }
    }

    private suspend fun resolveDownloadUrl(record: OfflineDownloadRecord, profile: TranscodeProfile): String? =
        if (record.format.equals(AudioFormat.RAW.apiFormatParam, ignoreCase = true) && record.maxBitRateKbps == 0) {
            coverArtUrlProvider.buildDownloadUrl(record.serverId, record.songId)
                ?: coverArtUrlProvider.buildStreamUrl(record.serverId, record.songId, TranscodeProfile.WiFiDefault)
        } else {
            coverArtUrlProvider.buildStreamUrl(record.serverId, record.songId, profile, estimateContentLength = true)
        }

    private fun resumeWifiPausedDownloads() {
        wifiPausedJobs.entries.toList().forEach { (key, pausedJob) ->
            submit(key) {
                if (!downloadsAllowedOnCurrentNetwork() || wifiPausedJobs[key] !== pausedJob) return@submit
                pausedJob.join()
                if (downloadsAllowedOnCurrentNetwork() && wifiPausedJobs.remove(key, pausedJob)) resumeDownload(key)
            }
        }
    }

    private fun downloadsAllowedOnCurrentNetwork(): Boolean =
        !latestSettings.wifiOnlyDownloads || !networkStreamPolicy.isMetered.value

    private fun resolveTranscodeProfile(record: OfflineDownloadRecord): TranscodeProfile {
        val format = AudioFormat.entries.firstOrNull {
            it.apiFormatParam.equals(record.format, ignoreCase = true)
        } ?: AudioFormat.RAW
        return TranscodeProfile(format, record.maxBitRateKbps.coerceAtLeast(0), format != AudioFormat.RAW)
    }

    private fun OfflineDownloadRecord.isSourceOriginal(): Boolean? {
        if (maxBitRateKbps < 0) return null
        val requestedFormat = AudioFormat.entries.firstOrNull {
            it.apiFormatParam.isNotBlank() && it.apiFormatParam.equals(format, ignoreCase = true)
        } ?: return null
        return TranscodeProfile(requestedFormat, maxBitRateKbps).isOriginalStream
    }

    private data class CompletedFile(val file: File, val isSourceOriginal: Boolean?)
    private data class DownloadKey(val serverId: ServerId, val songId: String)

    companion object {
        const val MAX_CONCURRENT_DOWNLOADS: Int = 2
        const val OPUS_OFFLINE_BITRATE_KBPS: Int = 128
        const val WIFI_ONLY_PAUSED_MESSAGE: String = "已暂停：等待 Wi-Fi 网络"
    }
}
