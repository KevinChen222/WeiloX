package com.amplayer.navidrome.core.playback.download

import android.content.Context
import androidx.annotation.StringRes
import androidx.media3.common.util.UnstableApi
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.database.DownloadStatus
import com.amplayer.navidrome.core.database.OfflineDownloadRecord
import com.amplayer.navidrome.core.database.OfflineDownloadStore
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.AudioFormat
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.OfflineDownloadQuality
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlaybackSettingsRepository
import com.amplayer.navidrome.core.playback.R
import com.amplayer.navidrome.core.playback.cache.AudioCacheKeyFactory
import com.amplayer.navidrome.core.playback.network.NetworkStreamPolicy
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.PluginUninstallCleanupListener
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.StreamUrlResolver
import com.amplayer.navidrome.core.subsonic.CoverArtUrlProvider
import com.amplayer.navidrome.core.subsonic.ResolvedMediaUrl
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
import java.net.ProtocolException
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Singleton

/**
 * Offline download queue & persistence manager.
 *
 * Supports single song / album / playlist downloads, original lossless (`/rest/download`) or
 * 128 kbps Opus transcoding, zero-traffic copy from `SimpleCache`, HTTP `Range` resumable `.part`
 * transfers, max concurrency `2`, Wi-Fi-only guard, and `< 1ms` local file lookup.
 */
@UnstableApi
@Singleton
class OfflineDownloadManager internal constructor(
    private val downloadStore: OfflineDownloadStore,
    private val coverArtUrlProvider: CoverArtUrlProvider,
    streamingOkHttpClient: OkHttpClient,
    private val streamCacheController: StreamCacheController,
    private val storageDirs: OfflineStorageDirs,
    private val settingsRepository: PlaybackSettingsRepository,
    private val networkStreamPolicy: NetworkStreamPolicy,
    private val scope: CoroutineScope,
    fileSystem: OfflineFileSystem,
    streamUrlResolver: StreamUrlResolver? = null,
    sourceCapabilitiesLookup: (ServerId) -> SourceCapabilities? = { null },
    pluginOkHttpClient: OkHttpClient? = null,
    private val context: Context? = null,
) : PluginUninstallCleanupListener {
    constructor(
        downloadStore: OfflineDownloadStore,
        coverArtUrlProvider: CoverArtUrlProvider,
        streamingOkHttpClient: OkHttpClient,
        streamCacheController: StreamCacheController,
        storageDirs: OfflineStorageDirs,
        settingsRepository: PlaybackSettingsRepository,
        networkStreamPolicy: NetworkStreamPolicy,
        scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        streamUrlResolver: StreamUrlResolver? = null,
        sourceCapabilitiesLookup: (ServerId) -> SourceCapabilities? = { null },
        pluginOkHttpClient: OkHttpClient? = null,
        context: Context? = null,
    ) : this(
        downloadStore = downloadStore,
        coverArtUrlProvider = coverArtUrlProvider,
        streamingOkHttpClient = streamingOkHttpClient,
        streamCacheController = streamCacheController,
        storageDirs = storageDirs,
        settingsRepository = settingsRepository,
        networkStreamPolicy = networkStreamPolicy,
        scope = scope,
        fileSystem = DefaultOfflineFileSystem,
        streamUrlResolver = streamUrlResolver,
        sourceCapabilitiesLookup = sourceCapabilitiesLookup,
        pluginOkHttpClient = pluginOkHttpClient,
        context = context,
    )

    private fun localizedMessage(@StringRes resId: Int, fallback: String): String =
        context?.getString(resId) ?: fallback

    private val rangeDownloader = OfflineRangeDownloader(streamingOkHttpClient, storageDirs, fileSystem)
    private val concurrencySemaphore = Semaphore(MAX_CONCURRENT_DOWNLOADS)
    private val activeJobs = ConcurrentHashMap<OfflineDownloadKey, Job>()
    private val commandTails = mutableMapOf<OfflineDownloadKey, Job>()
    private val pendingSongsByKey = ConcurrentHashMap<OfflineDownloadKey, Song>()
    private val wifiPausedJobs = ConcurrentHashMap<OfflineDownloadKey, Job>()

    @Volatile
    private var latestSettings: PlaybackSettings = PlaybackSettings()

    private val completedIndex = OfflineCompletedFileIndex(
        downloadStore = downloadStore,
        storageDirs = storageDirs,
        rangeDownloader = rangeDownloader,
        fileSystem = fileSystem,
        scope = scope,
        localizedMessage = ::localizedMessage,
        isJobActive = { key -> activeJobs[key]?.isCompleted == false },
        inFlightDigestsForServer = ::collectInFlightDigests,
        submitSerialized = ::submit,
    )

    private val pluginExecutor = PluginOfflineDownloadExecutor(
        downloadStore = downloadStore,
        rangeDownloader = rangeDownloader,
        streamCacheController = streamCacheController,
        storageDirs = storageDirs,
        streamUrlResolver = streamUrlResolver,
        sourceCapabilitiesLookup = sourceCapabilitiesLookup,
        pluginOkHttpClient = pluginOkHttpClient,
        localizedMessage = ::localizedMessage,
        streamingQualityCeilingProvider = { latestSettings.streamingQualityCeiling },
        lookupPendingSong = { key -> pendingSongsByKey[key] },
        consumePendingSong = { key -> pendingSongsByKey.remove(key) },
        pauseForWifiIfDisallowed = ::pauseForWifiIfDisallowed,
        completeDownload = completedIndex::publishAndCommit,
    )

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

    /**
     * Maintains at most one active Room Flow subscription for the active server's completed-file
     * index. Rebinding the same active server is a no-op; switching servers or passing `null`
     * cancels the previous subscription and prunes its cached entries. The initial emission per
     * bind also reconciles pending publish/delete rows and orphan files on disk.
     */
    fun bindCompletedIndex(serverId: ServerId?) = completedIndex.bind(serverId)

    internal suspend fun reconcile(serverId: ServerId) = completedIndex.reconcile(serverId)

    fun resolveCompletedOfflineFile(serverId: ServerId, songId: String): File? =
        completedIndex.resolveCompletedFile(serverId, songId)

    internal fun completedFileIsSourceOriginal(serverId: ServerId, songId: String, file: File): Boolean? =
        completedIndex.completedFileIsSourceOriginal(serverId, songId, file)

    fun enqueueSong(
        song: Song,
        quality: OfflineDownloadQuality? = null,
        albumId: String? = song.albumId,
        playlistId: String? = null,
    ) {
        if (!supportsDownload(song.serverId)) return
        val key = OfflineDownloadKey(song.serverId, song.id)
        pendingSongsByKey[key] = song
        submit(key) {
            enqueueSongInternal(song, quality ?: latestSettings.offlineDownloadQuality, albumId, playlistId)
        }
    }

    fun enqueueAlbum(album: Album, songs: List<Song>, quality: OfflineDownloadQuality? = null) {
        if (!supportsDownload(album.serverId)) return
        songs.forEach { enqueueSong(it, quality, albumId = album.id) }
    }

    fun enqueuePlaylist(playlist: Playlist, songs: List<Song>, quality: OfflineDownloadQuality? = null) {
        if (!supportsDownload(playlist.serverId)) return
        songs.forEach { enqueueSong(it, quality, playlistId = playlist.id) }
    }

    internal fun supportsDownload(serverId: ServerId): Boolean = when {
        serverId.isLocalFolderId -> false
        serverId.isSubsonicServerId -> true
        serverId.isPluginId -> pluginExecutor.supportsPluginDownload(serverId)
        else -> false
    }

    fun pause(serverId: ServerId, songId: String) {
        val key = OfflineDownloadKey(serverId, songId)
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
        val key = OfflineDownloadKey(serverId, songId)
        submit(key) {
            wifiPausedJobs.remove(key)
            resumeDownload(key)
        }
    }

    fun retry(serverId: ServerId, songId: String) = resume(serverId, songId)

    fun delete(serverId: ServerId, songId: String) {
        val key = OfflineDownloadKey(serverId, songId)
        submit(key) { deleteInternal(key) }
    }

    fun deleteAll(serverId: ServerId) {
        scope.launch {
            downloadStore.observeAll(serverId).first().forEach { delete(serverId, it.songId) }
        }
    }

    override suspend fun onPluginUninstalled(pluginId: String, serverId: ServerId) {
        if (!serverId.isPluginId) return
        val jobsToCancel = activeJobs.entries.filter { (key, _) -> key.serverId == serverId }
        for ((key, job) in jobsToCancel) {
            activeJobs.remove(key, job)
            runSuspendCatching { job.cancelAndJoin() }
        }
        val pendingCommands = synchronized(commandTails) {
            commandTails.entries.filter { (key, _) -> key.serverId == serverId }.map { it.value }
        }
        for (cmd in pendingCommands) runSuspendCatching { cmd.cancelAndJoin() }
        wifiPausedJobs.keys.removeIf { it.serverId == serverId }
        pendingSongsByKey.keys.removeIf { it.serverId == serverId }
        completedIndex.removeForServer(serverId)
        runSuspendCatching { downloadStore.deleteAll(serverId) }
        completedIndex.deleteServerDirectory(serverId)
    }

    internal fun pluginDownloadQualityTier(record: OfflineDownloadRecord): AudioQualityTier =
        pluginExecutor.resolveQualityTier(record)

    /** Commands for one song execute in submission order, including cancellation and writer cleanup. */
    private fun submit(key: OfflineDownloadKey, action: suspend () -> Unit): Job {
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
        return command
    }

    private fun collectInFlightDigests(serverId: ServerId): Set<String> {
        val digests = HashSet<String>()
        activeJobs.keys.forEach { key ->
            if (key.serverId == serverId) digests += storageDirs.songDigest(key.songId)
        }
        synchronized(commandTails) {
            commandTails.keys.forEach { key ->
                if (key.serverId == serverId) digests += storageDirs.songDigest(key.songId)
            }
        }
        return digests
    }

    private suspend fun deleteInternal(key: OfflineDownloadKey) {
        activeJobs[key]?.cancelAndJoin()
        wifiPausedJobs.remove(key)
        pendingSongsByKey.remove(key)
        completedIndex.remove(key)
        val existing = downloadStore.getDownload(key.serverId, key.songId) ?: return
        completedIndex.deleteStoredRecord(key, existing, markDeletingFirst = true)
    }

    private suspend fun resumeDownload(key: OfflineDownloadKey) {
        if (activeJobs[key]?.isCompleted == false) return
        val existing = downloadStore.getDownload(key.serverId, key.songId) ?: return
        if (existing.status == DownloadStatus.DELETING) {
            deleteInternal(key)
            return
        }
        if (existing.status == DownloadStatus.PUBLISHING) {
            completedIndex.reconcileRecord(key)
            val afterReconcile = downloadStore.getDownload(key.serverId, key.songId) ?: return
            if (afterReconcile.status == DownloadStatus.COMPLETED) return
        }
        val latest = downloadStore.getDownload(key.serverId, key.songId) ?: return
        if (latest.status == DownloadStatus.COMPLETED) return
        if (!supportsDownload(key.serverId)) {
            downloadStore.markStatus(
                key.serverId,
                key.songId,
                DownloadStatus.FAILED,
                localizedMessage(R.string.playback_download_unsupported, DOWNLOAD_UNSUPPORTED_MESSAGE),
            )
            return
        }
        val target = storageDirs.targetFileFor(key.serverId, key.songId, File(latest.localFilePath).extension)
        val record = latest.copy(
            localFilePath = target.absolutePath,
            status = DownloadStatus.QUEUED,
            errorMessage = null,
            bytesDownloaded = if (target.absolutePath == latest.localFilePath) latest.bytesDownloaded else 0L,
        )
        if (record.localFilePath == latest.localFilePath) {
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
        if (!supportsDownload(song.serverId)) return
        val key = OfflineDownloadKey(song.serverId, song.id)
        if (activeJobs[key]?.isCompleted == false) return
        wifiPausedJobs.remove(key)
        val existing = downloadStore.getDownload(song.serverId, song.id)
        if (existing?.status == DownloadStatus.DELETING) {
            if (!completedIndex.deleteStoredRecord(key, existing, markDeletingFirst = false)) return
        }
        if (existing?.status == DownloadStatus.PUBLISHING) {
            completedIndex.reconcileRecord(key)
        }
        val refreshed = downloadStore.getDownload(song.serverId, song.id)
        if (refreshed != null) {
            completedIndex.isCompletedFilePresent(refreshed)?.let { file ->
                completedIndex.putIfBound(key, file, refreshed.isSourceOriginal())
                return
            }
        }
        val record = completedIndex.buildQueuedRecord(
            song = song,
            quality = quality,
            albumId = albumId,
            playlistId = playlistId,
            existingCreatedAtEpochMs = refreshed?.createdAtEpochMs,
        )
        downloadStore.upsertWithSongStub(song, record)
        launchDownloadJob(record)
    }

    private fun launchDownloadJob(record: OfflineDownloadRecord) {
        val key = OfflineDownloadKey(record.serverId, record.songId)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            concurrencySemaphore.withPermit { executeDownload(record) }
        }
        activeJobs[key] = job
        job.invokeOnCompletion { activeJobs.remove(key, job) }
        job.start()
    }

    private suspend fun executeDownload(record: OfflineDownloadRecord) = withContext(Dispatchers.IO) {
        val key = OfflineDownloadKey(record.serverId, record.songId)
        val targetFile = File(record.localFilePath)
        val profile = record.toTranscodeProfile()
        val cacheStage = File(targetFile.parentFile, "${targetFile.name}.cache.part")
        try {
            if (record.serverId.isPluginId) {
                pluginExecutor.execute(record, profile, targetFile, cacheStage)
                return@withContext
            }

            // Keep the saved network prefix intact until a complete cache copy is ready.
            val cacheKey = AudioCacheKeyFactory.createKey(record.serverId, record.songId, profile)
            val copied = streamCacheController.copyCompleteCachedTrackToFile(cacheKey, cacheStage)
            if (copied != null && copied > 0L) {
                completedIndex.publishAndCommit(record, cacheStage, targetFile, copied)
                return@withContext
            }

            if (pauseForWifiIfDisallowed(key, record)) return@withContext

            val candidates = resolveDownloadCandidates(record, profile)
            if (candidates.isEmpty()) {
                downloadStore.markStatus(
                    record.serverId,
                    record.songId,
                    DownloadStatus.FAILED,
                    localizedMessage(R.string.playback_download_url_failed, URL_GENERATION_FAILED_MESSAGE),
                )
                return@withContext
            }
            var total = -1L
            for ((index, candidate) in candidates.withIndex()) {
                val startNs = System.nanoTime()
                try {
                    total = rangeDownloader.downloadToPart(candidate.url, targetFile, record.totalBytes) { done, size ->
                        downloadStore.updateProgress(record.serverId, record.songId, done, size, DownloadStatus.DOWNLOADING)
                    }
                    val latencyMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
                    coverArtUrlProvider.reportEndpointSuccess(record.serverId, candidate.endpointId, latencyMs)
                    break
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (error: Exception) {
                    ensureActive()
                    coverArtUrlProvider.reportEndpointFailure(record.serverId, candidate.endpointId, error)
                    if (!canFailoverDownload(error, candidate, index < candidates.lastIndex)) throw error
                }
            }
            completedIndex.publishAndCommit(record, storageDirs.tempPartFileFor(targetFile), targetFile, total)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: PublishCommitFailedException) {
            // File was already atomically published under PUBLISHING; keep PUBLISHING so restart
            // reconciliation or retry can finalize Room without downgrading to FAILED.
        } catch (error: Exception) {
            ensureActive()
            downloadStore.markStatus(
                record.serverId,
                record.songId,
                DownloadStatus.FAILED,
                error.localizedMessage ?: error.javaClass.simpleName,
            )
        } finally {
            completedIndex.deleteFileChecked(cacheStage)
        }
    }

    private suspend fun pauseForWifiIfDisallowed(
        key: OfflineDownloadKey,
        record: OfflineDownloadRecord,
    ): Boolean {
        if (downloadsAllowedOnCurrentNetwork()) return false
        val pausedJob = activeJobs.getValue(key)
        wifiPausedJobs[key] = pausedJob
        try {
            downloadStore.markStatus(
                record.serverId,
                record.songId,
                DownloadStatus.PAUSED,
                localizedMessage(R.string.playback_download_wifi_only_paused, WIFI_ONLY_PAUSED_MESSAGE),
            )
        } catch (error: Exception) {
            wifiPausedJobs.remove(key, pausedJob)
            throw error
        }
        if (downloadsAllowedOnCurrentNetwork()) resumeWifiPausedDownloads()
        return true
    }

    private suspend fun resolveDownloadCandidates(
        record: OfflineDownloadRecord,
        profile: TranscodeProfile,
    ): List<ResolvedMediaUrl> =
        if (record.format.equals(AudioFormat.RAW.apiFormatParam, ignoreCase = true) && record.maxBitRateKbps == 0) {
            coverArtUrlProvider.buildDownloadCandidates(record.serverId, record.songId)
                .ifEmpty {
                    coverArtUrlProvider.buildStreamCandidates(record.serverId, record.songId, TranscodeProfile.WiFiDefault)
                }
        } else {
            coverArtUrlProvider.buildStreamCandidates(record.serverId, record.songId, profile, estimateContentLength = true)
        }

    private fun canFailoverDownload(
        error: Throwable,
        candidate: ResolvedMediaUrl,
        hasNext: Boolean,
    ): Boolean {
        if (!hasNext || candidate.routeMode == EndpointRouteMode.LOCK_PINNED || error is ProtocolException) return false
        val httpCode = parseDownloadHttpStatusCode(error)
        if (httpCode != null) return httpCode in 502..504
        return coverArtUrlProvider.isFailoverEligible(error)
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

    companion object {
        const val MAX_CONCURRENT_DOWNLOADS: Int = 2
        const val OPUS_OFFLINE_BITRATE_KBPS: Int = 128
        const val URL_GENERATION_FAILED_MESSAGE: String = "Unable to generate download URL"
        const val WIFI_ONLY_PAUSED_MESSAGE: String = "Paused: waiting for Wi-Fi"
        const val DELETE_FAILED_MESSAGE: String = "Failed to delete local file. Please try again."
        const val PUBLISH_INCOMPLETE_MESSAGE: String = "Failed to save offline file. Please try again."
        const val MISSING_LOCAL_FILE_MESSAGE: String = "Local offline file is missing"
        const val DOWNLOAD_UNSUPPORTED_MESSAGE: String = "Offline downloads are not supported by this source"
        const val PREVIEW_STREAM_REJECTED_MESSAGE: String = "Preview clips cannot be downloaded offline"
        const val DRM_STREAM_DOWNLOAD_UNSUPPORTED_MESSAGE: String = "DRM-protected audio cannot be downloaded offline"
        const val ADAPTIVE_STREAM_DOWNLOAD_UNSUPPORTED_MESSAGE: String = "Adaptive segmented streams cannot be downloaded offline"
    }
}
