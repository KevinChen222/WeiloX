package com.amplayer.navidrome.ui.downloads

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.amplayer.navidrome.backup.AmPlayerBackupPayload
import com.amplayer.navidrome.backup.BackupServerProfile
import com.amplayer.navidrome.core.database.OfflineDownloadRecord
import com.amplayer.navidrome.core.database.SyncMutationRepository
import com.amplayer.navidrome.core.database.dao.SongDao
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassTier
import com.amplayer.navidrome.core.designsystem.cover.AmImageLoaderFactory
import com.amplayer.navidrome.core.designsystem.theme.AmThemeMode
import com.amplayer.navidrome.core.lyrics.data.LyricsPreferences
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ReplayGainMode
import com.amplayer.navidrome.core.model.ServerConfig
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
import javax.inject.Inject
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableSet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Immutable
data class StorageStatsSnapshot(
    val streamCacheBytes: Long = 0L,
    val offlineDownloadsBytes: Long = 0L,
    val imageCacheBytes: Long = 0L,
)

@Immutable
data class DownloadItemUi(
    val record: OfflineDownloadRecord,
    val title: String,
    val artistName: String? = null,
    val albumTitle: String? = null,
)

/**
 * Dedicated Hilt ViewModel for M6 offline downloads, pure offline mode, storage quotas,
 * sleep timer / speed / EQ extras, status bar lyrics toggle, and backup snapshots.
 * Strictly separated from [com.amplayer.navidrome.ui.LibraryBrowseViewModel],
 * [com.amplayer.navidrome.ui.ServerSessionViewModel], and [com.amplayer.navidrome.ui.UiSettingsViewModel].
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class DownloadsViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val serverRepository: ServerRepository,
    private val playbackController: PlaybackController,
    private val playbackSettingsRepository: PlaybackSettingsRepository,
    private val uiPreferencesRepository: AppUiPreferencesRepository,
    private val syncMutationRepository: SyncMutationRepository,
    private val songDao: SongDao,
) : ViewModel() {

    val playbackSettings: StateFlow<PlaybackSettings> = playbackSettingsRepository.settings
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = PlaybackSettings(),
        )

    val sleepTimerState: StateFlow<SleepTimerState> = playbackController.sleepTimerState
    val hasActiveSleepTimer: StateFlow<Boolean> = sleepTimerState
        .map { it.isActive }
        .distinctUntilChanged()
        .stateIn(
            scope = viewModelScope,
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
                        withContext(Dispatchers.IO) {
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
                                        ?: "曲目 ${record.songId}",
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
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = persistentListOf(),
        )

    val downloadedSongIds: StateFlow<ImmutableSet<String>> = activeServerIdFlow
        .flatMapLatest { serverId ->
            if (serverId == null) flowOf(persistentSetOf())
            else playbackController.observeDownloadedSongIds(serverId).map { it.toImmutableSet() }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = persistentSetOf(),
        )

    private val _storageStats = MutableStateFlow(StorageStatsSnapshot())
    val storageStats: StateFlow<StorageStatsSnapshot> = _storageStats.asStateFlow()

    init {
        refreshStorageStats()
    }

    fun refreshStorageStats() {
        viewModelScope.launch(Dispatchers.IO) {
            _storageStats.value = StorageStatsSnapshot(
                streamCacheBytes = playbackController.getStreamCacheUsedBytes(),
                offlineDownloadsBytes = playbackController.getOfflineDownloadsUsedBytes(),
                imageCacheBytes = AmImageLoaderFactory.getDiskCacheUsedBytes(context),
            )
        }
    }

    // --- Offline Mode & Downloads (M6.1 ~ M6.3) ---

    fun setOfflineMode(enabled: Boolean) {
        playbackController.setOfflineMode(enabled)
        viewModelScope.launch { playbackSettingsRepository.updateOfflineMode(enabled) }
    }

    fun setWifiOnlyDownloads(enabled: Boolean) {
        viewModelScope.launch { playbackSettingsRepository.updateWifiOnlyDownloads(enabled) }
    }

    fun setOfflineDownloadQuality(quality: OfflineDownloadQuality) {
        viewModelScope.launch { playbackSettingsRepository.updateOfflineDownloadQuality(quality) }
    }

    fun updateStreamCacheQuotaMb(limitMb: Int) {
        playbackController.updateStreamCacheQuotaMb(limitMb)
        refreshStorageStats()
    }

    fun clearStreamCache() {
        viewModelScope.launch(Dispatchers.IO) {
            playbackController.clearStreamCache()
            refreshStorageStats()
        }
    }

    fun updateImageCacheQuotaMb(limitMb: Int) {
        viewModelScope.launch {
            uiPreferencesRepository.setImageCacheLimitMb(limitMb)
            refreshStorageStats()
        }
    }

    fun clearImageCache() {
        viewModelScope.launch(Dispatchers.IO) {
            AmImageLoaderFactory.clearDiskCache(context)
            refreshStorageStats()
        }
    }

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

    fun setPlaybackSpeed(speed: Float) {
        playbackController.setPlaybackSpeed(speed)
        viewModelScope.launch { playbackSettingsRepository.updatePlaybackSpeed(speed) }
    }

    fun setLockPitch(lockPitch: Boolean) {
        playbackController.setLockPitch(lockPitch)
        viewModelScope.launch { playbackSettingsRepository.updateLockPitch(lockPitch) }
    }

    fun setEqEnabled(enabled: Boolean) = playbackController.setEqEnabled(enabled)

    fun selectEqPreset(preset: EqPreset) = playbackController.selectEqPreset(preset)

    fun setEqBandLevel(bandIndex: Int, levelMb: Int) =
        playbackController.setEqBandLevel(bandIndex, levelMb)

    fun createSystemEqualizerIntent() = playbackController.createSystemEqualizerIntent()

    // --- Status Bar / ColorOS Fluid Cloud Lyrics (M6.12) ---

    fun setStatusBarLyricsEnabled(enabled: Boolean) {
        playbackController.setStatusBarLyricsEnabled(enabled)
        viewModelScope.launch { playbackSettingsRepository.updateStatusBarLyricsEnabled(enabled) }
    }

    // --- Backup Payload Builder & Restore (M6.13) ---

    fun buildBackupPayload(
        themeMode: AmThemeMode,
        glassTier: LiquidGlassTier,
        servers: List<ServerConfig>,
        lyricsPrefs: LyricsPreferences,
    ): AmPlayerBackupPayload {
        val settings = playbackSettings.value
        return AmPlayerBackupPayload(
            exportedAtEpochMs = System.currentTimeMillis(),
            themeModeName = themeMode.name,
            glassTierName = glassTier.name,
            wifiProfileKey = settings.wifiProfile.cacheKeySegment,
            cellularProfileKey = settings.cellularProfile.cacheKeySegment,
            replayGainModeName = settings.replayGainMode.name,
            replayGainPreAmpDb = settings.replayGainPreAmpDb,
            crossfadeDurationSec = settings.crossfadeDurationSec,
            lyricsShowTranslation = lyricsPrefs.showTranslation,
            lyricsShowRomanization = lyricsPrefs.showRomanization,
            lyricsEnableLrcLib = lyricsPrefs.enableLrcLib,
            lyricsEnableAmllTtmlDb = lyricsPrefs.enableAmllTtmlDb,
            servers = servers.map { srv ->
                BackupServerProfile(
                    name = srv.name,
                    primaryUrl = srv.primaryUrl,
                    fallbackUrl = srv.fallbackUrl,
                    username = srv.username,
                    authModeName = srv.authMode.name,
                    allowInsecureHttp = srv.allowInsecureHttp,
                )
            },
        )
    }

    fun applyImportedBackup(
        payload: AmPlayerBackupPayload,
        onApplyTheme: (AmThemeMode) -> Unit,
        onApplyGlass: (LiquidGlassTier) -> Unit,
        onApplyLyricsPrefs: (showTrans: Boolean, showRom: Boolean, enableLrcLib: Boolean, enableAmll: Boolean) -> Unit,
    ) {
        runCatching { AmThemeMode.valueOf(payload.themeModeName) }.getOrNull()?.let(onApplyTheme)
        runCatching { LiquidGlassTier.valueOf(payload.glassTierName) }.getOrNull()?.let(onApplyGlass)
        onApplyLyricsPrefs(
            payload.lyricsShowTranslation,
            payload.lyricsShowRomanization,
            payload.lyricsEnableLrcLib,
            payload.lyricsEnableAmllTtmlDb,
        )
        viewModelScope.launch {
            runCatching { ReplayGainMode.valueOf(payload.replayGainModeName) }.getOrNull()?.let {
                playbackSettingsRepository.updateReplayGainMode(it)
            }
            playbackSettingsRepository.updateReplayGainPreAmpDb(payload.replayGainPreAmpDb)
            playbackSettingsRepository.updateCrossfadeDurationSec(payload.crossfadeDurationSec)
        }
    }
}
