package com.amplayer.navidrome.ui.downloads

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.amplayer.navidrome.core.database.OfflineDownloadRecord
import com.amplayer.navidrome.core.database.OtherCacheRepository
import com.amplayer.navidrome.core.database.SyncMutationRepository
import com.amplayer.navidrome.core.database.dao.SongDao
import com.amplayer.navidrome.core.designsystem.cover.AmImageLoaderFactory
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.OtherCacheQuotaAllocation
import com.amplayer.navidrome.core.model.OtherCacheUsageBreakdown
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.OfflineDownloadQuality
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlaybackSettingsRepository
import com.amplayer.navidrome.core.playback.dsp.EqPreset
import com.amplayer.navidrome.core.playback.dsp.EqualizerState
import com.amplayer.navidrome.core.playback.timer.SleepTimerState
import com.amplayer.navidrome.core.subsonic.ServerRepository
import com.amplayer.navidrome.data.AppUiPreferencesRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableSet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Immutable
data class StorageStatsSnapshot(
    val streamCacheBytes: Long = 0L,
    val offlineDownloadsBytes: Long = 0L,
    val otherCacheBreakdown: OtherCacheUsageBreakdown = OtherCacheUsageBreakdown(),
    val isClearingStreamCache: Boolean = false,
    val isClearingOtherCache: Boolean = false,
    val lastStreamCacheFreedBytes: Long? = null,
    val lastOtherCacheFreedBytes: Long? = null,
    val statsGeneration: Long = 0L,
) {
    val otherCacheBytes: Long
        get() = otherCacheBreakdown.totalOtherCacheBytes

    val imageCacheBytes: Long
        get() = otherCacheBytes
}

@Immutable
data class DownloadItemUi(
    val record: OfflineDownloadRecord,
    val title: String,
    val artistName: String? = null,
    val albumTitle: String? = null,
)

/**
 * Dedicated Hilt ViewModel for M6 offline downloads, pure offline mode, storage quotas,
 * sleep timer / speed / EQ extras, and status bar lyrics toggle.
 * Strictly separated from [com.amplayer.navidrome.ui.LibraryBrowseViewModel],
 * [com.amplayer.navidrome.ui.ServerSessionViewModel], and [com.amplayer.navidrome.ui.UiSettingsViewModel].
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class DownloadsViewModel internal constructor(
    private val serverRepository: ServerRepository,
    private val playbackController: PlaybackController,
    private val playbackSettingsRepository: PlaybackSettingsRepository,
    private val uiPreferencesRepository: AppUiPreferencesRepository,
    private val otherCacheRepository: OtherCacheRepository,
    private val songDao: SongDao,
    private val remoteCoverCacheBytesProvider: () -> Long,
    private val localPreviewCacheBytesProvider: () -> Long,
    private val clearRemoteCoverCacheAction: () -> Unit,
    scopeOverride: CoroutineScope? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val streamClearSettleDelaysMs: List<Long> = DEFAULT_STREAM_CLEAR_SETTLE_DELAYS_MS,
    private val appContext: Context? = null,
) : ViewModel() {

    @Suppress("UNUSED_PARAMETER")
    @Inject
    constructor(
        @ApplicationContext context: Context,
        serverRepository: ServerRepository,
        playbackController: PlaybackController,
        playbackSettingsRepository: PlaybackSettingsRepository,
        uiPreferencesRepository: AppUiPreferencesRepository,
        syncMutationRepository: SyncMutationRepository,
        otherCacheRepository: OtherCacheRepository,
        songDao: SongDao,
    ) : this(
        serverRepository = serverRepository,
        playbackController = playbackController,
        playbackSettingsRepository = playbackSettingsRepository,
        uiPreferencesRepository = uiPreferencesRepository,
        otherCacheRepository = otherCacheRepository,
        songDao = songDao,
        remoteCoverCacheBytesProvider = { AmImageLoaderFactory.getRemoteCoverCacheUsedBytes(context) },
        localPreviewCacheBytesProvider = { AmImageLoaderFactory.getLocalPreviewCacheUsedBytes(context) },
        clearRemoteCoverCacheAction = { AmImageLoaderFactory.clearRemoteCoverCache(context) },
        appContext = context,
    )

    private val scope: CoroutineScope = scopeOverride ?: viewModelScope
    private val streamCacheClearInFlight = AtomicBoolean(false)
    private val otherCacheClearInFlight = AtomicBoolean(false)

    val playbackSettings: StateFlow<PlaybackSettings> = playbackSettingsRepository.settings
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = PlaybackSettings(),
        )

    val sleepTimerState: StateFlow<SleepTimerState> = playbackController.sleepTimerState
    val hasActiveSleepTimer: StateFlow<Boolean> = sleepTimerState
        .map { it.isActive }
        .distinctUntilChanged()
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = sleepTimerState.value.isActive,
        )
    val eqState: StateFlow<EqualizerState> = playbackController.eqState

    private val activeServerIdFlow = serverRepository.activeServer
        .map { it?.id }
        .distinctUntilChanged()

    val downloads: StateFlow<ImmutableList<DownloadItemUi>> = activeServerIdFlow
        .flatMapLatest { serverId ->
            if (serverId == null) {
                flowOf(persistentListOf())
            } else {
                playbackController.observeDownloads(serverId).mapLatest { records ->
                    if (records.isEmpty()) {
                        persistentListOf()
                    } else {
                        withContext(ioDispatcher) {
                            val songMap = records
                                .map { it.songId }
                                .distinct()
                                .chunked(500)
                                .flatMap { chunk -> songDao.getSongsByIds(serverId.value, chunk) }
                                .associateBy { it.song.id }

                            records.map { record ->
                                val songEntity = songMap[record.songId]?.song
                                DownloadItemUi(
                                    record = record,
                                    title = songEntity?.title?.takeIf { it.isNotBlank() }
                                        ?: appContext?.getString(
                                            com.amplayer.navidrome.R.string.downloads_fallback_track_title,
                                            record.songId,
                                        )
                                        ?: "Track ${record.songId}",
                                    artistName = songEntity?.displayArtist?.takeIf { it.isNotBlank() },
                                    albumTitle = songEntity?.albumTitle?.takeIf { it.isNotBlank() },
                                )
                            }.toImmutableList()
                        }
                    }
                }
            }
        }
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = persistentListOf(),
        )

    val downloadedSongIds: StateFlow<ImmutableSet<String>> = activeServerIdFlow
        .flatMapLatest { serverId ->
            if (serverId == null) flowOf(persistentSetOf())
            else playbackController.observeDownloadedSongIds(serverId).map { it.toImmutableSet() }
        }
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = persistentSetOf(),
        )

    private val _storageStats = MutableStateFlow(StorageStatsSnapshot())
    val storageStats: StateFlow<StorageStatsSnapshot> = _storageStats.asStateFlow()

    init {
        refreshStorageStats()
    }

    fun clearStorageFeedback() {
        _storageStats.update { current ->
            current.copy(
                lastStreamCacheFreedBytes = if (current.isClearingStreamCache) current.lastStreamCacheFreedBytes else null,
                lastOtherCacheFreedBytes = if (current.isClearingOtherCache) current.lastOtherCacheFreedBytes else null,
            )
        }
    }

    fun refreshStorageStats() {
        scope.launch(ioDispatcher) {
            val measured = measureStorageStats()
            _storageStats.update { current ->
                current.copy(
                    streamCacheBytes = measured.streamCacheBytes,
                    offlineDownloadsBytes = measured.offlineDownloadsBytes,
                    otherCacheBreakdown = measured.otherCacheBreakdown,
                    statsGeneration = current.statsGeneration + 1L,
                )
            }
        }
    }

    // --- Offline Mode & Downloads (M6.1 ~ M6.3) ---

    fun setOfflineMode(enabled: Boolean) {
        playbackController.setOfflineMode(enabled)
        scope.launch { playbackSettingsRepository.updateOfflineMode(enabled) }
    }

    fun setWifiOnlyDownloads(enabled: Boolean) {
        scope.launch { playbackSettingsRepository.updateWifiOnlyDownloads(enabled) }
    }

    fun setOfflineDownloadQuality(quality: OfflineDownloadQuality) {
        scope.launch { playbackSettingsRepository.updateOfflineDownloadQuality(quality) }
    }

    fun updateStreamCacheQuotaMb(limitMb: Int) {
        scope.launch(ioDispatcher) {
            val beforeBytes = playbackController.getStreamCacheUsedBytes().coerceAtLeast(0L)
            playbackController.updateStreamCacheQuotaMb(limitMb)
            val targetBytes = limitMb.coerceAtLeast(0).toLong() * OtherCacheQuotaAllocation.BYTES_PER_MB
            if (beforeBytes > targetBytes) {
                awaitStreamCacheEviction(beforeBytes)
            }
            val measured = measureStorageStats()
            _storageStats.update { current ->
                current.copy(
                    streamCacheBytes = measured.streamCacheBytes,
                    offlineDownloadsBytes = measured.offlineDownloadsBytes,
                    otherCacheBreakdown = measured.otherCacheBreakdown,
                    lastStreamCacheFreedBytes = null,
                    statsGeneration = current.statsGeneration + 1L,
                )
            }
        }
    }

    fun clearStreamCache() {
        if (!streamCacheClearInFlight.compareAndSet(false, true)) return
        scope.launch(ioDispatcher) {
            _storageStats.update {
                it.copy(
                    isClearingStreamCache = true,
                    lastStreamCacheFreedBytes = null,
                )
            }
            try {
                val beforeBytes = playbackController.getStreamCacheUsedBytes().coerceAtLeast(0L)
                playbackController.clearStreamCache()
                awaitStreamCacheEviction(beforeBytes)
                val after = measureStorageStats()
                val freedBytes = (beforeBytes - after.streamCacheBytes).coerceAtLeast(0L)
                _storageStats.update { current ->
                    current.copy(
                        streamCacheBytes = after.streamCacheBytes,
                        offlineDownloadsBytes = after.offlineDownloadsBytes,
                        otherCacheBreakdown = after.otherCacheBreakdown,
                        isClearingStreamCache = false,
                        lastStreamCacheFreedBytes = freedBytes,
                        statsGeneration = current.statsGeneration + 1L,
                    )
                }
            } finally {
                streamCacheClearInFlight.set(false)
                _storageStats.update { current ->
                    if (current.isClearingStreamCache) current.copy(isClearingStreamCache = false) else current
                }
            }
        }
    }

    fun updateOtherCacheQuotaMb(limitMb: Int) {
        val clamped = OtherCacheQuotaAllocation.clampLimitMb(limitMb)
        scope.launch(ioDispatcher) {
            uiPreferencesRepository.setOtherCacheLimitMb(clamped)
            otherCacheRepository.evictToQuota(OtherCacheQuotaAllocation.forLimitMb(clamped))
            val measured = measureStorageStats()
            _storageStats.update { current ->
                current.copy(
                    streamCacheBytes = measured.streamCacheBytes,
                    offlineDownloadsBytes = measured.offlineDownloadsBytes,
                    otherCacheBreakdown = measured.otherCacheBreakdown,
                    lastOtherCacheFreedBytes = null,
                    statsGeneration = current.statsGeneration + 1L,
                )
            }
        }
    }

    fun clearOtherCache() {
        if (!otherCacheClearInFlight.compareAndSet(false, true)) return
        scope.launch(ioDispatcher) {
            _storageStats.update {
                it.copy(
                    isClearingOtherCache = true,
                    lastOtherCacheFreedBytes = null,
                )
            }
            try {
                val beforeTotal = measureOtherCacheBreakdown().totalOtherCacheBytes
                try {
                    clearRemoteCoverCacheAction()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    // Best-effort cover cache cleanup; continue clearing DB cache and re-measure.
                }
                try {
                    otherCacheRepository.clearRemoteOtherCache(null)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    // Best-effort DB cleanup; report exact measured delta below.
                }
                val after = measureStorageStats()
                val freedBytes = (beforeTotal - after.otherCacheBreakdown.totalOtherCacheBytes).coerceAtLeast(0L)
                _storageStats.update { current ->
                    current.copy(
                        streamCacheBytes = after.streamCacheBytes,
                        offlineDownloadsBytes = after.offlineDownloadsBytes,
                        otherCacheBreakdown = after.otherCacheBreakdown,
                        isClearingOtherCache = false,
                        lastOtherCacheFreedBytes = freedBytes,
                        statsGeneration = current.statsGeneration + 1L,
                    )
                }
            } finally {
                otherCacheClearInFlight.set(false)
                _storageStats.update { current ->
                    if (current.isClearingOtherCache) current.copy(isClearingOtherCache = false) else current
                }
            }
        }
    }

    fun updateImageCacheQuotaMb(limitMb: Int) = updateOtherCacheQuotaMb(limitMb)

    fun clearImageCache() = clearOtherCache()

    fun downloadSong(song: Song) {
        playbackController.downloadSong(song)
        refreshStorageStats()
    }

    fun downloadAlbum(album: Album, songs: List<Song>) {
        if (songs.isEmpty()) return
        playbackController.downloadAlbum(album, songs)
        refreshStorageStats()
    }

    fun downloadPlaylist(playlist: Playlist, songs: List<Song>) {
        if (songs.isEmpty()) return
        playbackController.downloadPlaylist(playlist, songs)
        refreshStorageStats()
    }

    fun pauseDownload(serverId: ServerId, songId: String) =
        playbackController.pauseDownload(serverId, songId)

    fun resumeDownload(serverId: ServerId, songId: String) =
        playbackController.resumeDownload(serverId, songId)

    fun retryDownload(serverId: ServerId, songId: String) =
        playbackController.retryDownload(serverId, songId)

    fun deleteDownload(serverId: ServerId, songId: String) {
        playbackController.deleteDownload(serverId, songId)
        refreshStorageStats()
    }

    fun deleteAllDownloads(serverId: ServerId) {
        playbackController.deleteAllDownloads(serverId)
        refreshStorageStats()
    }

    // --- Sleep Timer, Speed/Pitch, EQ (M6.6 ~ M6.8) ---

    fun startSleepTimer(minutes: Int) = playbackController.startSleepTimer(minutes)

    fun startSleepTimerEndOfTrack() = playbackController.startSleepTimerEndOfTrack()

    fun cancelSleepTimer() = playbackController.cancelSleepTimer()

    fun setPlaybackSpeed(speed: Float) = playbackController.setPlaybackSpeed(speed)

    fun setPodcastOnlyPlaybackSpeedEnabled(enabled: Boolean) =
        playbackController.setPodcastOnlyPlaybackSpeedEnabled(enabled)

    fun setLockPitch(lockPitch: Boolean) {
        playbackController.setLockPitch(lockPitch)
        scope.launch { playbackSettingsRepository.updateLockPitch(lockPitch) }
    }

    fun setEqEnabled(enabled: Boolean) = playbackController.setEqEnabled(enabled)

    fun selectEqPreset(preset: EqPreset) = playbackController.selectEqPreset(preset)

    fun setEqBandLevel(bandIndex: Int, levelMb: Int) =
        playbackController.setEqBandLevel(bandIndex, levelMb)

    fun createSystemEqualizerIntent() = playbackController.createSystemEqualizerIntent()

    // --- Status Bar / ColorOS Fluid Cloud Lyrics (M6.12) ---

    fun setStatusBarLyricsEnabled(enabled: Boolean) {
        playbackController.setStatusBarLyricsEnabled(enabled)
        scope.launch { playbackSettingsRepository.updateStatusBarLyricsEnabled(enabled) }
    }

    fun setLockscreenLyricsEnabled(enabled: Boolean) {
        playbackController.setLockscreenLyricsEnabled(enabled)
    }

    private data class MeasuredStorageStats(
        val streamCacheBytes: Long,
        val offlineDownloadsBytes: Long,
        val otherCacheBreakdown: OtherCacheUsageBreakdown,
    )

    private suspend fun measureStorageStats(): MeasuredStorageStats = MeasuredStorageStats(
        streamCacheBytes = playbackController.getStreamCacheUsedBytes().coerceAtLeast(0L),
        offlineDownloadsBytes = playbackController.getOfflineDownloadsUsedBytes().coerceAtLeast(0L),
        otherCacheBreakdown = measureOtherCacheBreakdown(),
    )

    private suspend fun measureOtherCacheBreakdown(): OtherCacheUsageBreakdown {
        val remoteArtwork = remoteCoverCacheBytesProvider().coerceAtLeast(0L)
        val localPreview = localPreviewCacheBytesProvider().coerceAtLeast(0L)
        val dbBytes = otherCacheRepository.estimateDatabaseOtherCacheBytes(serverId = null)
        return OtherCacheUsageBreakdown(
            remoteArtworkBytes = remoteArtwork,
            metadataBytes = dbBytes.metadataBytes.coerceAtLeast(0L),
            lyricsBytes = dbBytes.lyricsBytes.coerceAtLeast(0L),
            probeBytes = dbBytes.probeBytes.coerceAtLeast(0L),
            localPreviewBytes = localPreview,
        )
    }

    private suspend fun awaitStreamCacheEviction(beforeBytes: Long) {
        if (beforeBytes <= 0L) return
        var lastSeen = playbackController.getStreamCacheUsedBytes().coerceAtLeast(0L)
        if (lastSeen == 0L) return
        var decreased = lastSeen < beforeBytes
        for (delayMs in streamClearSettleDelaysMs) {
            delay(delayMs)
            val current = playbackController.getStreamCacheUsedBytes().coerceAtLeast(0L)
            if (current == 0L) return
            if (decreased && current >= lastSeen) {
                return
            }
            if (current < lastSeen) {
                decreased = true
            }
            lastSeen = current
        }
    }

    private companion object {
        val DEFAULT_STREAM_CLEAR_SETTLE_DELAYS_MS: List<Long> = listOf(50L, 100L, 150L, 250L, 400L, 600L)
    }
}
