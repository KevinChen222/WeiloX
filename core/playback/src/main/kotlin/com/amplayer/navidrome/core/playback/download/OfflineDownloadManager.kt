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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
    private val completedFilesCache = ConcurrentHashMap<DownloadKey, CompletedFile>()
    private val wifiPausedKeys = ConcurrentHashMap.newKeySet<DownloadKey>()

    @Volatile
    private var latestSettings: PlaybackSettings = PlaybackSettings()

    init {
        storageDirs.ensureDirectoriesExist()
        scope.launch {
            settingsRepository.settings.collectLatest { updated ->
                latestSettings = updated
                if (!updated.wifiOnlyDownloads && wifiPausedKeys.isNotEmpty()) {
                    resumeWifiPausedDownloads()
                }
            }
        }
        scope.launch {
            networkStreamPolicy.isMetered.collectLatest { isMetered ->
                if (!isMetered && wifiPausedKeys.isNotEmpty()) {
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
        val serverDir = File(storageDirs.offlineDownloadsDir, sanitizeSegment(serverId.value))
        if (!serverDir.exists()) return null
        val prefix = "${sanitizeSegment(songId)}."
        val found = serverDir.listFiles()?.firstOrNull { file ->
            file.isFile && file.name.startsWith(prefix) && !file.name.endsWith(".part") && file.length() > 0L
        }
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
        scope.launch {
            enqueueSongInternal(song, quality ?: latestSettings.offlineDownloadQuality, albumId, playlistId)
        }
    }

    fun enqueueAlbum(album: Album, songs: List<Song>, quality: OfflineDownloadQuality? = null) {
        if (album.serverId.isLocalFolderId || songs.isEmpty()) return
        scope.launch {
            val resolved = quality ?: latestSettings.offlineDownloadQuality
            songs.filterNot { it.serverId.isLocalFolderId }
                .forEach { enqueueSongInternal(it, resolved, albumId = album.id, playlistId = null) }
        }
    }

    fun enqueuePlaylist(playlist: Playlist, songs: List<Song>, quality: OfflineDownloadQuality? = null) {
        if (playlist.serverId.isLocalFolderId || songs.isEmpty()) return
        scope.launch {
            val resolved = quality ?: latestSettings.offlineDownloadQuality
            songs.filterNot { it.serverId.isLocalFolderId }
                .forEach { enqueueSongInternal(it, resolved, albumId = it.albumId, playlistId = playlist.id) }
        }
    }

    fun pause(serverId: ServerId, songId: String) {
        val key = DownloadKey(serverId, songId)
        wifiPausedKeys.remove(key)
        activeJobs.remove(key)?.cancel()
        scope.launch {
            val existing = downloadStore.getDownload(serverId, songId) ?: return@launch
            if (existing.status == DownloadStatus.QUEUED || existing.status == DownloadStatus.DOWNLOADING) {
                downloadStore.markStatus(serverId, songId, DownloadStatus.PAUSED, errorMessage = null)
            }
        }
    }

    fun resume(serverId: ServerId, songId: String) {
        scope.launch {
            val existing = downloadStore.getDownload(serverId, songId) ?: return@launch
            if (existing.status == DownloadStatus.COMPLETED) return@launch
            downloadStore.markStatus(serverId, songId, DownloadStatus.QUEUED, errorMessage = null)
            launchDownloadJob(existing.copy(status = DownloadStatus.QUEUED, errorMessage = null))
        }
    }

    fun retry(serverId: ServerId, songId: String) = resume(serverId, songId)

    fun delete(serverId: ServerId, songId: String) {
        val key = DownloadKey(serverId, songId)
        wifiPausedKeys.remove(key)
        activeJobs.remove(key)?.cancel()
        completedFilesCache.remove(key)
        scope.launch {
            downloadStore.getDownload(serverId, songId)?.localFilePath?.takeIf { it.isNotBlank() }?.let { path ->
                val target = File(path)
                target.delete()
                storageDirs.tempPartFileFor(target).delete()
            }
            downloadStore.delete(serverId, songId)
        }
    }

    fun deleteAll(serverId: ServerId) {
        scope.launch {
            downloadStore.observeAll(serverId).first().forEach { rec ->
                val key = DownloadKey(serverId, rec.songId)
                wifiPausedKeys.remove(key)
                activeJobs.remove(key)?.cancel()
                completedFilesCache.remove(key)
                rec.localFilePath.takeIf { it.isNotBlank() }?.let { path ->
                    val target = File(path)
                    target.delete()
                    storageDirs.tempPartFileFor(target).delete()
                }
            }
            downloadStore.deleteAll(serverId)
        }
    }

    private suspend fun enqueueSongInternal(
        song: Song,
        quality: OfflineDownloadQuality,
        albumId: String?,
        playlistId: String?,
    ) {
        val existing = downloadStore.getDownload(song.serverId, song.id)
        if (existing?.status == DownloadStatus.COMPLETED && File(existing.localFilePath).length() > 0L) {
            completedFilesCache[DownloadKey(song.serverId, song.id)] =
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
        if (activeJobs[key]?.isActive == true) return
        activeJobs[key] = scope.launch {
            try {
                concurrencySemaphore.withPermit { executeDownload(record) }
            } catch (_: CancellationException) {
                // Handled by pause/delete caller.
            } finally {
                activeJobs.remove(key)
            }
        }
    }

    private suspend fun executeDownload(record: OfflineDownloadRecord) = withContext(Dispatchers.IO) {
        val key = DownloadKey(record.serverId, record.songId)
        val targetFile = File(record.localFilePath)
        val profile = resolveTranscodeProfile(record)

        // 1. Zero-traffic local copy if track is already completely cached in SimpleCache.
        val cacheKey = AudioCacheKeyFactory.createKey(record.serverId, record.songId, profile)
        val copied = streamCacheController.copyCompleteCachedTrackToFile(cacheKey, targetFile)
        if (copied != null && copied > 0L) {
            completedFilesCache[key] = CompletedFile(targetFile, record.isSourceOriginal())
            downloadStore.markCompleted(record.serverId, record.songId, targetFile.absolutePath, copied)
            return@withContext
        }

        // 2. Wi-Fi only guard before opening any remote HTTP connection.
        if (latestSettings.wifiOnlyDownloads && networkStreamPolicy.isMetered.value) {
            wifiPausedKeys.add(key)
            downloadStore.markStatus(record.serverId, record.songId, DownloadStatus.PAUSED, WIFI_ONLY_PAUSED_MESSAGE)
            return@withContext
        }
        wifiPausedKeys.remove(key)

        val url = resolveDownloadUrl(record, profile)
        if (url.isNullOrBlank()) {
            downloadStore.markStatus(record.serverId, record.songId, DownloadStatus.FAILED, "无法生成下载链接")
            return@withContext
        }

        try {
            val total = rangeDownloader.downloadResumable(url, targetFile, record.totalBytes) { done, size ->
                runBlocking {
                    downloadStore.updateProgress(record.serverId, record.songId, done, size, DownloadStatus.DOWNLOADING)
                }
            }
            completedFilesCache[key] = CompletedFile(targetFile, record.isSourceOriginal())
            downloadStore.markCompleted(record.serverId, record.songId, targetFile.absolutePath, total)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Throwable) {
            downloadStore.markStatus(
                record.serverId, record.songId, DownloadStatus.FAILED,
                error.localizedMessage ?: error.javaClass.simpleName,
            )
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
        val pending = wifiPausedKeys.toList()
        wifiPausedKeys.clear()
        pending.forEach { resume(it.serverId, it.songId) }
    }

    private fun resolveTranscodeProfile(record: OfflineDownloadRecord): TranscodeProfile {
        val format = AudioFormat.entries.firstOrNull {
            it.apiFormatParam.equals(record.format, ignoreCase = true)
        } ?: AudioFormat.RAW
        return TranscodeProfile(format, record.maxBitRateKbps.coerceAtLeast(0), format != AudioFormat.RAW)
    }

    private fun sanitizeSegment(raw: String): String =
        raw.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "item" }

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
