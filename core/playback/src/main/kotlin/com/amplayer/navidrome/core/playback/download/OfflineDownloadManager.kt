package com.amplayer.navidrome.core.playback.download

import android.content.Context
import androidx.annotation.StringRes
import androidx.media3.common.util.UnstableApi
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
import com.amplayer.navidrome.core.source.PluginOutboundUrlGuard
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
import java.net.ProtocolException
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
class OfflineDownloadManager internal constructor(
    private val downloadStore: OfflineDownloadStore,
    private val coverArtUrlProvider: CoverArtUrlProvider,
    streamingOkHttpClient: OkHttpClient,
    private val streamCacheController: StreamCacheController,
    private val storageDirs: OfflineStorageDirs,
    private val settingsRepository: PlaybackSettingsRepository,
    private val networkStreamPolicy: NetworkStreamPolicy,
    private val scope: CoroutineScope,
    private val fileSystem: OfflineFileSystem,
    private val streamUrlResolver: StreamUrlResolver? = null,
    private val sourceCapabilitiesLookup: (ServerId) -> SourceCapabilities? = { null },
    private val pluginOkHttpClient: OkHttpClient? = null,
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
    private val activeJobs = ConcurrentHashMap<DownloadKey, Job>()
    private val commandTails = mutableMapOf<DownloadKey, Job>()
    private val completedFilesCache = ConcurrentHashMap<DownloadKey, CompletedFile>()
    private val pendingSongsByKey = ConcurrentHashMap<DownloadKey, Song>()
    private val completedIndexLock = Any()
    private var boundIndexServerId: ServerId? = null
    private var completedIndexJob: Job? = null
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

    /**
     * Maintains at most one active Room Flow subscription for the active server's completed-file
     * index. Rebinding the same active server is a no-op; switching servers or passing `null`
     * cancels the previous subscription and prunes its cached entries. The initial emission per
     * bind also reconciles pending publish/delete rows and orphan files on disk.
     */
    fun bindCompletedIndex(serverId: ServerId?) {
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

    internal suspend fun reconcile(serverId: ServerId) {
        val records = downloadStore.observeAll(serverId).first()
        reconcileSnapshot(serverId, records)
    }

    private fun putCompletedCacheIfBound(key: DownloadKey, completed: CompletedFile) {
        synchronized(completedIndexLock) {
            if (boundIndexServerId == key.serverId) {
                completedFilesCache[key] = completed
            }
        }
    }

    private fun reconcileCompletedCacheEmission(
        serverId: ServerId,
        ownerJob: Job,
        records: List<OfflineDownloadRecord>,
    ) {
        val activeCompleted = HashMap<DownloadKey, CompletedFile>(records.size)
        records.forEach { rec ->
            if (rec.serverId != serverId) return@forEach
            val file = rec.localFilePath.takeIf { it.isNotBlank() }?.let(::File)
            if (rec.status == DownloadStatus.COMPLETED && file != null && fileSystem.isNonEmptyFile(file)) {
                activeCompleted[DownloadKey(rec.serverId, rec.songId)] =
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

    fun resolveCompletedOfflineFile(serverId: ServerId, songId: String): File? {
        val key = DownloadKey(serverId, songId)
        val cached = completedFilesCache[key] ?: return null
        if (fileSystem.isNonEmptyFile(cached.file)) return cached.file
        completedFilesCache.remove(key, cached)
        return null
    }

    internal fun completedFileIsSourceOriginal(serverId: ServerId, songId: String, file: File): Boolean? =
        completedFilesCache[DownloadKey(serverId, songId)]?.takeIf { it.file == file }?.isSourceOriginal

    fun enqueueSong(
        song: Song,
        quality: OfflineDownloadQuality? = null,
        albumId: String? = song.albumId,
        playlistId: String? = null,
    ) {
        if (!supportsDownload(song.serverId)) return
        val key = DownloadKey(song.serverId, song.id)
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
        serverId.isPluginId -> {
            val capabilities = sourceCapabilitiesLookup(serverId)
            capabilities != null && capabilities.supportsDownload && !capabilities.isDelegatedDrm
        }
        else -> false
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
            deleteInternal(key)
        }
    }

    fun deleteAll(serverId: ServerId) {
        scope.launch {
            downloadStore.observeAll(serverId).first().forEach { delete(serverId, it.songId) }
        }
    }

    override suspend fun onPluginUninstalled(pluginId: String, serverId: ServerId) {
        if (!serverId.isPluginId) return
        val jobsToCancel = activeJobs.entries
            .filter { (key, _) -> key.serverId == serverId }
        for ((key, job) in jobsToCancel) {
            activeJobs.remove(key, job)
            runCatching { job.cancelAndJoin() }
        }
        val pendingCommands = synchronized(commandTails) {
            commandTails.entries
                .filter { (key, _) -> key.serverId == serverId }
                .map { it.value }
        }
        for (cmd in pendingCommands) {
            runCatching { cmd.cancelAndJoin() }
        }
        wifiPausedJobs.keys.removeIf { it.serverId == serverId }
        pendingSongsByKey.keys.removeIf { it.serverId == serverId }
        completedFilesCache.keys.removeIf { it.serverId == serverId }
        runCatching { downloadStore.deleteAll(serverId) }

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

    /** Commands for one song execute in submission order, including cancellation and writer cleanup. */
    private fun submit(key: DownloadKey, action: suspend () -> Unit): Job {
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

    private suspend fun deleteInternal(key: DownloadKey) {
        activeJobs[key]?.cancelAndJoin()
        wifiPausedJobs.remove(key)
        pendingSongsByKey.remove(key)
        completedFilesCache.remove(key)
        val existing = downloadStore.getDownload(key.serverId, key.songId) ?: return
        downloadStore.markStatus(key.serverId, key.songId, DownloadStatus.DELETING, errorMessage = null)
        completedFilesCache.remove(key)
        if (deleteFilesForRecord(existing)) {
            downloadStore.delete(key.serverId, key.songId)
        } else {
            downloadStore.markStatus(
                key.serverId,
                key.songId,
                DownloadStatus.DELETING,
                errorMessage = localizedMessage(R.string.playback_download_delete_failed, DELETE_FAILED_MESSAGE),
            )
        }
    }

    private fun deleteFilesForRecord(record: OfflineDownloadRecord): Boolean {
        val path = record.localFilePath.takeIf { it.isNotBlank() } ?: return true
        val target = File(path)
        val targetRemoved = deleteFileChecked(target)
        val partialsRemoved = rangeDownloader.discardPartial(target)
        val cacheStageRemoved = deleteFileChecked(File(target.parentFile, "${target.name}.cache.part"))
        return targetRemoved && partialsRemoved && cacheStageRemoved
    }

    private fun deleteFileChecked(file: File): Boolean {
        if (!fileSystem.exists(file)) return true
        val deleted = runCatching { fileSystem.delete(file) }.getOrDefault(false)
        return (deleted && !fileSystem.exists(file)) || !fileSystem.exists(file)
    }

    private suspend fun reconcileSnapshot(
        serverId: ServerId,
        records: List<OfflineDownloadRecord>,
    ) {
        records.forEach { rec ->
            if (rec.serverId != serverId) return@forEach
            val key = DownloadKey(rec.serverId, rec.songId)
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
                submit(key) { reconcileRecord(key) }.join()
            }
        }
        cleanOrphanFiles(serverId, records)
    }

    private suspend fun reconcileRecord(key: DownloadKey) {
        if (activeJobs[key]?.isCompleted == false) return
        val record = downloadStore.getDownload(key.serverId, key.songId) ?: return
        when (record.status) {
            DownloadStatus.DELETING -> {
                completedFilesCache.remove(key)
                if (deleteFilesForRecord(record)) {
                    downloadStore.delete(key.serverId, key.songId)
                } else {
                    downloadStore.markStatus(
                        key.serverId,
                        key.songId,
                        DownloadStatus.DELETING,
                        errorMessage = localizedMessage(R.string.playback_download_delete_failed, DELETE_FAILED_MESSAGE),
                    )
                }
            }

            DownloadStatus.PUBLISHING -> {
                val target = validPublishedTarget(record)
                if (target != null) {
                    rangeDownloader.discardPartial(target)
                    deleteFileChecked(File(target.parentFile, "${target.name}.cache.part"))
                    val size = fileSystem.length(target)
                    downloadStore.markCompleted(record.serverId, record.songId, target.absolutePath, size)
                    putCompletedCacheIfBound(key, CompletedFile(target, record.isSourceOriginal()))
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
                        errorMessage = localizedMessage(R.string.playback_download_publish_incomplete, PUBLISH_INCOMPLETE_MESSAGE),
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
                        errorMessage = localizedMessage(R.string.playback_download_missing_local_file, MISSING_LOCAL_FILE_MESSAGE),
                    )
                }
            }

            else -> Unit
        }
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
        val inFlightDigests = HashSet<String>()
        activeJobs.keys.forEach { key ->
            if (key.serverId == serverId) inFlightDigests += storageDirs.songDigest(key.songId)
        }
        synchronized(commandTails) {
            commandTails.keys.forEach { key ->
                if (key.serverId == serverId) inFlightDigests += storageDirs.songDigest(key.songId)
            }
        }
        fileSystem.listFiles(serverDir).forEach { file ->
            if (!file.isFile || file.name.endsWith(".part", ignoreCase = true)) return@forEach
            if (file.absolutePath in referencedPaths) return@forEach
            if (inFlightDigests.any { digest -> file.name.startsWith("$digest.") }) return@forEach
            deleteFileChecked(file)
        }
    }

    private suspend fun resumeDownload(key: DownloadKey) {
        if (activeJobs[key]?.isCompleted == false) return
        val existing = downloadStore.getDownload(key.serverId, key.songId) ?: return
        if (existing.status == DownloadStatus.DELETING) {
            deleteInternal(key)
            return
        }
        if (existing.status == DownloadStatus.PUBLISHING) {
            reconcileRecord(key)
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
        val key = DownloadKey(song.serverId, song.id)
        if (activeJobs[key]?.isCompleted == false) return
        wifiPausedJobs.remove(key)
        val existing = downloadStore.getDownload(song.serverId, song.id)
        if (existing?.status == DownloadStatus.DELETING) {
            if (!deleteFilesForRecord(existing)) {
                downloadStore.markStatus(
                    song.serverId,
                    song.id,
                    DownloadStatus.DELETING,
                    errorMessage = localizedMessage(R.string.playback_download_delete_failed, DELETE_FAILED_MESSAGE),
                )
                return
            }
            downloadStore.delete(song.serverId, song.id)
        }
        if (existing?.status == DownloadStatus.PUBLISHING) {
            reconcileRecord(key)
        }
        val refreshed = downloadStore.getDownload(song.serverId, song.id)
        if (refreshed?.status == DownloadStatus.COMPLETED &&
            refreshed.localFilePath.isNotBlank() &&
            fileSystem.isNonEmptyFile(File(refreshed.localFilePath))
        ) {
            putCompletedCacheIfBound(
                key,
                CompletedFile(File(refreshed.localFilePath), refreshed.isSourceOriginal()),
            )
            return
        }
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
            bytesDownloaded = storageDirs.tempPartFileFor(targetFile).takeIf { fileSystem.exists(it) }
                ?.let { fileSystem.length(it) } ?: 0L,
            totalBytes = song.sizeBytes.coerceAtLeast(0L),
            albumId = albumId,
            playlistId = playlistId,
            createdAtEpochMs = refreshed?.createdAtEpochMs ?: System.currentTimeMillis(),
        )
        downloadStore.upsertWithSongStub(song, record)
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
            if (record.serverId.isPluginId) {
                executePluginDownload(record, profile, targetFile, cacheStage)
                return@withContext
            }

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
                return@withContext
            }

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
                    val hasNext = index < candidates.lastIndex
                    if (!canFailoverDownload(error, candidate, hasNext)) {
                        throw error
                    }
                }
            }
            completeDownload(record, storageDirs.tempPartFileFor(targetFile), targetFile, total)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: PublishCommitFailedException) {
            // File was already atomically published under PUBLISHING; keep PUBLISHING so restart
            // reconciliation or retry can finalize Room without downgrading to FAILED.
        } catch (error: Exception) {
            ensureActive()
            downloadStore.markStatus(
                record.serverId, record.songId, DownloadStatus.FAILED,
                error.localizedMessage ?: error.javaClass.simpleName,
            )
        } finally {
            deleteFileChecked(cacheStage)
        }
    }

    private suspend fun executePluginDownload(
        record: OfflineDownloadRecord,
        profile: TranscodeProfile,
        targetFile: File,
        cacheStage: File,
    ) {
        val key = DownloadKey(record.serverId, record.songId)
        if (!supportsDownload(record.serverId)) {
            downloadStore.markStatus(
                record.serverId,
                record.songId,
                DownloadStatus.FAILED,
                localizedMessage(R.string.playback_download_unsupported, DOWNLOAD_UNSUPPORTED_MESSAGE),
            )
            return
        }
        val qualityTier = pluginDownloadQualityTier(record)
        val capabilities = sourceCapabilitiesLookup(record.serverId)
        if (capabilities?.supportsStreamCache == true) {
            val cacheKey = AudioCacheKeyFactory.createKey(record.serverId, record.songId, profile, qualityTier)
            val copied = streamCacheController.copyCompleteCachedTrackToFile(cacheKey, cacheStage)
            if (copied != null && copied > 0L) {
                completeDownload(record, cacheStage, targetFile, copied)
                pendingSongsByKey.remove(key)
                return
            }
        }

        if (!downloadsAllowedOnCurrentNetwork()) {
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
            return
        }

        val resolver = streamUrlResolver?.takeIf { it.supports(record.serverId) }
        if (resolver == null) {
            downloadStore.markStatus(
                record.serverId,
                record.songId,
                DownloadStatus.FAILED,
                localizedMessage(R.string.playback_download_url_failed, URL_GENERATION_FAILED_MESSAGE),
            )
            return
        }
        val song = pendingSongsByKey[key]
            ?: downloadStore.getSong(record.serverId, record.songId)
            ?: Song(id = record.songId, serverId = record.serverId, title = record.songId, displayArtist = "")

        val initial = resolver.resolveStream(song = song, qualityTier = qualityTier, forceRefresh = false)
        if (initial == null) {
            downloadStore.markStatus(
                record.serverId,
                record.songId,
                DownloadStatus.FAILED,
                localizedMessage(R.string.playback_download_url_failed, URL_GENERATION_FAILED_MESSAGE),
            )
            return
        }
        rejectUnsupportedPluginDownload(initial)?.let { rejectionMessage ->
            downloadStore.markStatus(record.serverId, record.songId, DownloadStatus.FAILED, rejectionMessage)
            pendingSongsByKey.remove(key)
            return
        }

        val total = try {
            rangeDownloader.downloadToPart(
                url = initial.uri,
                targetFile = targetFile,
                expectedTotalBytes = record.totalBytes,
                headers = PluginOutboundUrlGuard.attachInternalServerIdHeader(initial.headers, record.serverId),
                clientOverride = pluginOkHttpClient,
                useSubsonicTrafficTag = false,
            ) { done, size ->
                downloadStore.updateProgress(record.serverId, record.songId, done, size, DownloadStatus.DOWNLOADING)
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            kotlin.coroutines.coroutineContext.ensureActive()
            val statusCode = parseDownloadHttpStatusCode(error)
            if (statusCode != 403 && statusCode != 410) {
                throw error
            }
            resolver.invalidateCachedStream(record.serverId, record.songId)
            val refreshed = resolver.resolveStream(song = song, qualityTier = qualityTier, forceRefresh = true)
                ?: throw error
            rejectUnsupportedPluginDownload(refreshed)?.let { rejectionMessage ->
                downloadStore.markStatus(record.serverId, record.songId, DownloadStatus.FAILED, rejectionMessage)
                pendingSongsByKey.remove(key)
                return
            }
            rangeDownloader.downloadToPart(
                url = refreshed.uri,
                targetFile = targetFile,
                expectedTotalBytes = record.totalBytes,
                headers = PluginOutboundUrlGuard.attachInternalServerIdHeader(refreshed.headers, record.serverId),
                clientOverride = pluginOkHttpClient,
                useSubsonicTrafficTag = false,
            ) { done, size ->
                downloadStore.updateProgress(record.serverId, record.songId, done, size, DownloadStatus.DOWNLOADING)
            }
        }

        completeDownload(record, storageDirs.tempPartFileFor(targetFile), targetFile, total)
        pendingSongsByKey.remove(key)
    }

    private fun rejectUnsupportedPluginDownload(
        resolved: com.amplayer.navidrome.core.source.ResolvedStreamMedia,
    ): String? = when {
        resolved.isPreview -> localizedMessage(R.string.playback_download_preview_rejected, PREVIEW_STREAM_REJECTED_MESSAGE)
        resolved.drm != null -> localizedMessage(R.string.playback_download_drm_unsupported, DRM_STREAM_DOWNLOAD_UNSUPPORTED_MESSAGE)
        resolved.effectiveStreamFormat != com.amplayer.navidrome.core.source.StreamMediaFormat.PROGRESSIVE ->
            localizedMessage(R.string.playback_download_adaptive_unsupported, ADAPTIVE_STREAM_DOWNLOAD_UNSUPPORTED_MESSAGE)
        !resolved.allowDownload -> localizedMessage(R.string.playback_download_unsupported, DOWNLOAD_UNSUPPORTED_MESSAGE)
        else -> null
    }

    internal fun pluginDownloadQualityTier(record: OfflineDownloadRecord): AudioQualityTier =
        if (record.format.equals(AudioFormat.RAW.apiFormatParam, ignoreCase = true) && record.maxBitRateKbps == 0) {
            when (val ceiling = latestSettings.streamingQualityCeiling) {
                AudioQualityTier.HI_RES, AudioQualityTier.LOSSLESS -> ceiling
                else -> AudioQualityTier.HI_RES
            }
        } else if (record.maxBitRateKbps >= 256) {
            AudioQualityTier.HIGH
        } else if (record.maxBitRateKbps >= 128) {
            AudioQualityTier.STANDARD
        } else {
            AudioQualityTier.LOW
        }

    private suspend fun completeDownload(record: OfflineDownloadRecord, part: File, target: File, total: Long) {
        kotlin.coroutines.coroutineContext.ensureActive()
        // Persist PUBLISHING intent before renaming, commit COMPLETED in Room, and expose in
        // memory cache only after Room confirms the commit.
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
            putCompletedCacheIfBound(
                DownloadKey(record.serverId, record.songId),
                CompletedFile(target, record.isSourceOriginal()),
            )
        }
    }

    private class PublishCommitFailedException(cause: Throwable) : Exception(cause)

    private suspend fun resolveDownloadCandidates(
        record: OfflineDownloadRecord,
        profile: TranscodeProfile,
    ): List<ResolvedMediaUrl> =
        if (record.format.equals(AudioFormat.RAW.apiFormatParam, ignoreCase = true) && record.maxBitRateKbps == 0) {
            coverArtUrlProvider.buildDownloadCandidates(record.serverId, record.songId)
                .ifEmpty {
                    coverArtUrlProvider.buildStreamCandidates(
                        record.serverId,
                        record.songId,
                        TranscodeProfile.WiFiDefault,
                    )
                }
        } else {
            coverArtUrlProvider.buildStreamCandidates(
                record.serverId,
                record.songId,
                profile,
                estimateContentLength = true,
            )
        }

    private fun canFailoverDownload(
        error: Throwable,
        candidate: ResolvedMediaUrl,
        hasNext: Boolean,
    ): Boolean {
        if (!hasNext) return false
        if (candidate.routeMode == EndpointRouteMode.LOCK_PINNED) return false
        if (error is ProtocolException) return false
        val httpCode = parseDownloadHttpStatusCode(error)
        if (httpCode != null) {
            return httpCode in 502..504
        }
        return coverArtUrlProvider.isFailoverEligible(error)
    }

    private fun parseDownloadHttpStatusCode(error: Throwable): Int? {
        val message = error.message ?: return null
        if (!message.startsWith("HTTP ")) return null
        return message.removePrefix("HTTP ").substringBefore(':').trim().toIntOrNull()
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
