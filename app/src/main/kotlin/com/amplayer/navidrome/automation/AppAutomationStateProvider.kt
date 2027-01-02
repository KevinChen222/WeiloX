package com.amplayer.navidrome.automation

import android.animation.ValueAnimator
import android.content.Context
import android.provider.Settings
import com.amplayer.navidrome.automation.ui.AutomationLyricsTelemetry
import com.amplayer.navidrome.automation.ui.UiAutomationRegistry
import com.amplayer.navidrome.core.automation.spi.AutomationHostStateProvider
import com.amplayer.navidrome.core.automation.spi.AutomationHostStateSnapshot
import com.amplayer.navidrome.core.automation.spi.AutomationPlaybackStateDetails
import com.amplayer.navidrome.core.model.DsdDeliveryMode
import com.amplayer.navidrome.core.model.OutputBackendKind
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.playback.PlaybackOutputRoutes
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkDiagnosticsBridge
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkDiagnosticsSnapshot
import com.amplayer.navidrome.core.playback.cache.EncryptedSegmentCacheInspector
import com.amplayer.navidrome.core.playback.sync.ScrobbleDiagnostics
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.data.AnimatedArtworkPreferencesRepository
import com.amplayer.navidrome.data.AnimatedArtworkPrefsSnapshot
import com.amplayer.navidrome.data.AppUiPreferencesRepository
import com.amplayer.navidrome.data.AppUiPrefsSnapshot
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import com.amplayer.navidrome.ui.browse.LocalScanTelemetrySnapshot
import com.amplayer.navidrome.ui.browse.LocalScanTelemetryStore
import com.amplayer.navidrome.ui.home.HomeAutomationSnapshotStore
import com.amplayer.navidrome.ui.server.LegacyMigrationUiBridge
import com.amplayer.navidrome.update.AppUpdateAutomationState
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
import java.util.Optional
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AppAutomationStateProvider internal constructor(
    private val activeServerIdProvider: () -> ServerId?,
    private val sessionEpochProvider: () -> Long,
    private val playbackStateProvider: () -> PlaybackUiState,
    private val currentRouteProvider: () -> String?,
    private val uiRevisionProvider: () -> String? = { null },
    private val artistPageStyleProvider: () -> String? = { null },
    private val installedPluginCountProvider: () -> Int = { 0 },
    private val hasPendingLegacyMigrationProvider: () -> Boolean = { false },
    private val supportsFullCatalogSyncProvider: (ServerId?) -> Boolean = { id ->
        id != null && id.isLocalFolderId
    },
    private val activeOverlayProvider: () -> String? = { null },
    private val lyricsTelemetryProvider: () -> AutomationLyricsTelemetry = { AutomationLyricsTelemetry() },
    private val updateDialogKindProvider: () -> String = { AppUpdateAutomationState.KIND_NONE },
    private val outputBackendKindProvider: () -> OutputBackendKind? = { null },
    private val homeHeroCountProvider: () -> Int = { HomeAutomationSnapshotStore.heroCount },
    private val homeSectionCountProvider: () -> Int = { HomeAutomationSnapshotStore.sectionCount },
    private val animatedArtworkSnapshotProvider: () -> AnimatedArtworkDiagnosticsSnapshot = AnimatedArtworkDiagnosticsBridge::snapshot,
    private val scrobbleGlobalSyncEnabledProvider: () -> Boolean = { true },
    private val encryptedSegmentCacheQuotaBytesProvider: () -> Long = { 0L },
    private val encryptedSegmentCacheUsedBytesProvider: () -> Long = { 0L },
    private val themeModeProvider: () -> String = { AppUiPrefsSnapshot.DEFAULT_THEME_MODE_NAME.lowercase(Locale.ROOT) },
    private val animatedArtworkPrefsProvider: () -> AnimatedArtworkPrefsSnapshot = { AnimatedArtworkPrefsSnapshot() },
    private val effectiveReduceMotionProvider: () -> Boolean = { false },
    private val localScanTelemetryProvider: () -> LocalScanTelemetrySnapshot = LocalScanTelemetryStore::snapshot,
) : AutomationHostStateProvider {

    @Inject
    constructor(
        serverSessionCoordinator: ServerSessionCoordinator,
        playbackController: PlaybackController,
        lifecycleObserver: AppAutomationLifecycleObserver,
        uiAutomationRegistry: UiAutomationRegistry,
        optionalPluginManager: Optional<PluginManager>,
        optionalSourceRegistry: Optional<SourceRegistry>,
        optionalLegacyMigrationBridge: Optional<LegacyMigrationUiBridge>,
        appUpdateAutomationState: AppUpdateAutomationState,
        scrobbleDiagnostics: ScrobbleDiagnostics,
        encryptedSegmentCacheInspector: EncryptedSegmentCacheInspector,
        appUiPreferencesRepository: AppUiPreferencesRepository,
        animatedArtworkPreferencesRepository: AnimatedArtworkPreferencesRepository,
        @ApplicationContext context: Context,
    ) : this(
        activeServerIdProvider = serverSessionCoordinator::currentServerId,
        sessionEpochProvider = serverSessionCoordinator::currentEpoch,
        playbackStateProvider = { playbackController.playbackState.value },
        currentRouteProvider = {
            uiAutomationRegistry.currentRouteOrNull()
                ?: lifecycleObserver.currentResumedActivityName()
        },
        uiRevisionProvider = {
            if (uiAutomationRegistry.isAttached) uiAutomationRegistry.currentRevisionTag else null
        },
        artistPageStyleProvider = uiAutomationRegistry::currentArtistPageStyleOrNull,
        installedPluginCountProvider = {
            optionalPluginManager.orElse(null)?.installedPlugins?.value?.size ?: 0
        },
        hasPendingLegacyMigrationProvider = {
            (optionalLegacyMigrationBridge.orElse(null)?.pendingLegacyCount?.value ?: 0) > 0
        },
        supportsFullCatalogSyncProvider = { serverId ->
            when {
                serverId == null -> false
                serverId.isLocalFolderId -> true
                serverId.isSubsonicServerId -> false
                else -> optionalSourceRegistry.orElse(null)?.capabilitiesFor(serverId)?.supportsFullCatalogSync == true
            }
        },
        activeOverlayProvider = uiAutomationRegistry::activeOverlayOrNull,
        lyricsTelemetryProvider = { uiAutomationRegistry.lyricsTelemetry },
        updateDialogKindProvider = appUpdateAutomationState::dialogKind,
        outputBackendKindProvider = PlaybackOutputRoutes::currentOutputBackendKind,
        scrobbleGlobalSyncEnabledProvider = { scrobbleDiagnostics.globalSyncEnabled },
        encryptedSegmentCacheQuotaBytesProvider = { encryptedSegmentCacheInspector.quotaBytes },
        encryptedSegmentCacheUsedBytesProvider = { encryptedSegmentCacheInspector.getUsedBytes() },
        themeModeProvider = {
            val raw = uiAutomationRegistry.bindings?.uiSettingsViewModel?.themeMode?.value?.name
                ?: appUiPreferencesRepository.latestThemeModeName
            raw.trim().lowercase(Locale.ROOT).ifEmpty { AppUiPrefsSnapshot.DEFAULT_THEME_MODE_NAME.lowercase(Locale.ROOT) }
        },
        animatedArtworkPrefsProvider = { animatedArtworkPreferencesRepository.latestSnapshot },
        effectiveReduceMotionProvider = {
            uiAutomationRegistry.effectiveReduceMotion ?: readSystemReduceMotionFallback(context)
        },
    )

    override fun currentHostState(): AutomationHostStateSnapshot {
        val serverId = activeServerIdProvider()
        val playback = playbackStateProvider()
        val currentSong = playback.currentSong
        val activeOverlay = activeOverlayProvider()
        val lyrics = lyricsTelemetryProvider()
        val repeatModeWire = playback.repeatMode.name.lowercase(Locale.ROOT)
        val extras = buildMap {
            put(EXTRA_SESSION_EPOCH, sessionEpochProvider().toString())
            put(EXTRA_SERVER_KIND, classifyServerKind(serverId))
            put(EXTRA_INSTALLED_PLUGIN_COUNT, installedPluginCountProvider().toString())
            put(EXTRA_HAS_PENDING_LEGACY_MIGRATION, hasPendingLegacyMigrationProvider().toString())
            put(EXTRA_SUPPORTS_FULL_CATALOG_SYNC, supportsFullCatalogSyncProvider(serverId).toString())
            serverId?.pluginPackageIdOrNull?.let { put(EXTRA_PLUGIN_PACKAGE_ID, it) }
            serverId?.pluginInstanceIdOrNull?.let { put(EXTRA_PLUGIN_INSTANCE_ID, it) }
            put(EXTRA_PLAYBACK_CONNECTED, playback.isConnected.toString())
            put(EXTRA_HAS_CURRENT_SONG, (currentSong != null).toString())
            put(EXTRA_QUEUE_SIZE, playback.queueSnapshot.items.size.toString())
            put(EXTRA_OFFLINE_MODE, playback.offlineMode.toString())
            put(EXTRA_HAS_PLAYBACK_ERROR, (playback.errorMessage != null).toString())
            if (currentSong != null) {
                put(EXTRA_CURRENT_SONG_ID, currentSong.id)
            }
            uiRevisionProvider()?.let { put(EXTRA_UI_REVISION, it) }
            artistPageStyleProvider()?.let { put(EXTRA_ARTIST_PAGE_STYLE, it) }
            activeOverlay?.let { put(EXTRA_ACTIVE_OVERLAY, it) }
            put(EXTRA_UPDATE_DIALOG_KIND, updateDialogKindProvider())
            val currentItemId = playback.queueSnapshot.currentItem?.queueItemId
            val currentTelemetry = playback.audioTelemetry?.takeIf {
                currentItemId != null && it.queueItemId == currentItemId
            }
            val dsdDeliveryModeWire = when (currentTelemetry?.dsdDeliveryMode) {
                DsdDeliveryMode.DSD_TO_PCM -> DSD_DELIVERY_MODE_DSD_TO_PCM
                DsdDeliveryMode.DOP -> DSD_DELIVERY_MODE_DOP
                DsdDeliveryMode.NATIVE_DSD -> DSD_DELIVERY_MODE_NATIVE_DSD
                DsdDeliveryMode.NONE, null -> DSD_DELIVERY_MODE_NONE
            }
            put(EXTRA_DSD_DELIVERY_MODE, dsdDeliveryModeWire)
            put(EXTRA_USB_EXCLUSIVE_STATE, playback.usbExclusiveState.wireKey)
            put(EXTRA_DSD_OUTPUT_MODE_PREFERENCE, playback.dsdOutputMode.wireKey)
            put(EXTRA_PAUSE_ON_DIRECT_OUTPUT_FAILURE, playback.pauseOnDirectOutputFailure.toString())
            val dsdSampleRateHz = currentTelemetry?.takeIf { it.dsdDeliveryMode != DsdDeliveryMode.NONE }
                ?.input?.sampleRateHz?.takeIf { it > 0 }
                ?: currentSong?.takeIf { it.isDsdAudio }?.samplingRateHz?.takeIf { it > 0 }
            dsdSampleRateHz?.let { put(EXTRA_DSD_SAMPLE_RATE_HZ, it.toString()) }
            val outputBackend = currentTelemetry?.backendKind ?: outputBackendKindProvider()
            outputBackend?.let { put(EXTRA_OUTPUT_BACKEND_KIND, it.name.lowercase(Locale.ROOT)) }
            put(EXTRA_PLAY_PAUSE_FADE_ENABLED, playback.playPauseFadeEnabled.toString())
            put(EXTRA_PLAY_PAUSE_FADE_DURATION_MS, playback.playPauseFadeDurationMs.toString())
            put(EXTRA_PLAY_PAUSE_FADING, playback.isPlayPauseFading.toString())
            put(EXTRA_HOME_HERO_COUNT, homeHeroCountProvider().toString())
            put(EXTRA_HOME_SECTION_COUNT, homeSectionCountProvider().toString())
            val animatedArtwork = animatedArtworkSnapshotProvider()
            put(EXTRA_ANIMATED_ARTWORK_OWNER, animatedArtwork.owner.wireKey)
            put(EXTRA_ANIMATED_ARTWORK_STATE, animatedArtwork.phase.wireKey)
            put(EXTRA_ANIMATED_ARTWORK_ACTIVE_DECODERS, animatedArtwork.activeDecoders.coerceIn(0, 1).toString())
            put(EXTRA_ANIMATED_ARTWORK_CACHE_HIT, animatedArtwork.cacheHit.toString())
            put(EXTRA_ANIMATED_ARTWORK_VISUAL_ACTIVE, animatedArtwork.visualDynamicActive.toString())
            animatedArtwork.lastPauseReason?.let { put(EXTRA_ANIMATED_ARTWORK_PAUSE_REASON, it) }
            put(EXTRA_SCROBBLE_HISTORY_SYNC_ENABLED, scrobbleGlobalSyncEnabledProvider().toString())
            put(EXTRA_ENCRYPTED_SEGMENT_CACHE_QUOTA_BYTES, encryptedSegmentCacheQuotaBytesProvider().toString())
            put(EXTRA_ENCRYPTED_SEGMENT_CACHE_USED_BYTES, encryptedSegmentCacheUsedBytesProvider().toString())
            put(EXTRA_THEME_MODE, themeModeProvider())
            val animatedArtworkPrefs = animatedArtworkPrefsProvider()
            put(EXTRA_ANIMATED_ARTWORK_ENABLED, animatedArtworkPrefs.enabled.toString())
            put(EXTRA_ANIMATED_ARTWORK_WIFI_ONLY, animatedArtworkPrefs.wifiOnly.toString())
            put(EXTRA_ANIMATED_ARTWORK_EXTERNAL_ENABLED, animatedArtworkPrefs.externalSourceEnabled.toString())
            put(EXTRA_EFFECTIVE_REDUCE_MOTION, effectiveReduceMotionProvider().toString())
            val localScan = localScanTelemetryProvider()
            put(EXTRA_LAST_LOCAL_SCAN_MODE, localScan.mode)
            put(EXTRA_LAST_LOCAL_SCAN_DURATION_MS, localScan.durationMs.toString())
            put(EXTRA_LAST_LOCAL_SCAN_PARSED_FILES, localScan.parsedFiles.toString())
            put(EXTRA_LAST_LOCAL_SCAN_SKIPPED_FILES, localScan.skippedFiles.toString())
            put(EXTRA_LAST_LOCAL_SCAN_REMOVED_FILES, localScan.removedFiles.toString())
        }
        val details = AutomationPlaybackStateDetails(
            positionMs = playback.positionMs,
            durationMs = playback.durationMs,
            bufferedPositionMs = playback.bufferedPositionMs,
            playbackSpeed = playback.playbackSpeed,
            currentTrackTitle = currentSong?.title,
            currentTrackArtist = currentSong?.displayArtist?.takeIf { it.isNotBlank() },
            currentAlbumTitle = currentSong?.albumTitle?.takeIf { it.isNotBlank() },
            shuffleEnabled = playback.isShuffleEnabled,
            repeatMode = repeatModeWire,
            autoplayEnabled = playback.isAutoplayEnabled,
            isFavorite = playback.isCurrentSongStarred,
            activeOverlay = activeOverlay,
            lyricsOffsetMs = lyrics.offsetMs,
            lyricsBlurEnabled = lyrics.blurEnabled,
            lyricsImmersive = lyrics.immersive,
            lyricsShowTranslation = lyrics.showTranslation,
            lyricsShowRomanization = lyrics.showRomanization,
            lyricsHasTranslation = lyrics.hasTranslation,
            lyricsHasRomanization = lyrics.hasRomanization,
            lyricsHasFurigana = lyrics.hasFurigana,
            activeAudioFocus = playback.activeAudioFocus,
        )
        return AutomationHostStateSnapshot(
            currentRoute = currentRouteProvider(),
            activeServerId = serverId?.value,
            activeAccountRef = null,
            playbackState = resolvePlaybackState(playback),
            extras = extras,
            details = details,
        )
    }

    private fun classifyServerKind(serverId: ServerId?): String = when {
        serverId == null -> SERVER_KIND_NONE
        serverId.isLocalFolderId -> SERVER_KIND_LOCAL_FOLDER
        serverId.isPluginId -> SERVER_KIND_PLUGIN
        else -> SERVER_KIND_LEGACY_SUBSONIC
    }

    private fun resolvePlaybackState(playback: PlaybackUiState): String = when {
        playback.errorMessage != null -> PLAYBACK_STATE_ERROR
        playback.isBuffering -> PLAYBACK_STATE_BUFFERING
        playback.isPlaying -> PLAYBACK_STATE_PLAYING
        playback.currentSong != null || playback.hasQueue -> PLAYBACK_STATE_PAUSED
        else -> PLAYBACK_STATE_IDLE
    }

    companion object {
        const val PLAYBACK_STATE_IDLE: String = "idle"
        const val PLAYBACK_STATE_PLAYING: String = "playing"
        const val PLAYBACK_STATE_PAUSED: String = "paused"
        const val PLAYBACK_STATE_BUFFERING: String = "buffering"
        const val PLAYBACK_STATE_ERROR: String = "error"

        const val SERVER_KIND_NONE: String = "none"
        const val SERVER_KIND_LEGACY_SUBSONIC: String = "legacy_subsonic"
        const val SERVER_KIND_SUBSONIC: String = SERVER_KIND_LEGACY_SUBSONIC
        const val SERVER_KIND_LOCAL_FOLDER: String = "local_folder"
        const val SERVER_KIND_PLUGIN: String = "plugin"

        const val EXTRA_SESSION_EPOCH: String = "sessionEpoch"
        const val EXTRA_SERVER_KIND: String = "serverKind"
        const val EXTRA_PLUGIN_PACKAGE_ID: String = "pluginPackageId"
        const val EXTRA_PLUGIN_INSTANCE_ID: String = "pluginInstanceId"
        const val EXTRA_INSTALLED_PLUGIN_COUNT: String = "installedPluginCount"
        const val EXTRA_HAS_PENDING_LEGACY_MIGRATION: String = "hasPendingLegacyMigration"
        const val EXTRA_SUPPORTS_FULL_CATALOG_SYNC: String = "supportsFullCatalogSync"
        const val EXTRA_PLAYBACK_CONNECTED: String = "playbackConnected"
        const val EXTRA_HAS_CURRENT_SONG: String = "hasCurrentSong"
        const val EXTRA_QUEUE_SIZE: String = "queueSize"
        const val EXTRA_OFFLINE_MODE: String = "offlineMode"
        const val EXTRA_HAS_PLAYBACK_ERROR: String = "hasPlaybackError"
        const val EXTRA_CURRENT_SONG_ID: String = "currentSongId"
        const val EXTRA_UI_REVISION: String = "uiRevision"
        const val EXTRA_ARTIST_PAGE_STYLE: String = "artistPageStyle"
        const val EXTRA_ACTIVE_OVERLAY: String = "activeOverlay"
        const val EXTRA_UPDATE_DIALOG_KIND: String = "updateDialogKind"
        const val EXTRA_DSD_DELIVERY_MODE: String = "dsdDeliveryMode"
        const val EXTRA_DSD_SAMPLE_RATE_HZ: String = "dsdSampleRateHz"
        const val EXTRA_OUTPUT_BACKEND_KIND: String = "outputBackendKind"
        const val EXTRA_USB_EXCLUSIVE_STATE: String = "usbExclusiveState"
        const val EXTRA_DSD_OUTPUT_MODE_PREFERENCE: String = "dsdOutputModePreference"
        const val EXTRA_PAUSE_ON_DIRECT_OUTPUT_FAILURE: String = "pauseOnDirectOutputFailure"
        const val EXTRA_PLAY_PAUSE_FADE_ENABLED: String = "playPauseFadeEnabled"
        const val EXTRA_PLAY_PAUSE_FADE_DURATION_MS: String = "playPauseFadeDurationMs"
        const val EXTRA_PLAY_PAUSE_FADING: String = "playPauseFading"
        const val EXTRA_HOME_HERO_COUNT: String = "homeHeroCount"
        const val EXTRA_HOME_SECTION_COUNT: String = "homeSectionCount"
        const val EXTRA_ANIMATED_ARTWORK_OWNER: String = "animatedArtworkOwner"
        const val EXTRA_ANIMATED_ARTWORK_STATE: String = "animatedArtworkState"
        const val EXTRA_ANIMATED_ARTWORK_ACTIVE_DECODERS: String = "animatedArtworkActiveDecoders"
        const val EXTRA_ANIMATED_ARTWORK_CACHE_HIT: String = "animatedArtworkCacheHit"
        const val EXTRA_ANIMATED_ARTWORK_VISUAL_ACTIVE: String = "animatedArtworkVisualActive"
        const val EXTRA_ANIMATED_ARTWORK_PAUSE_REASON: String = "animatedArtworkPauseReason"
        const val EXTRA_SCROBBLE_HISTORY_SYNC_ENABLED: String = "scrobbleHistorySyncEnabled"
        const val EXTRA_ENCRYPTED_SEGMENT_CACHE_QUOTA_BYTES: String = "encryptedSegmentCacheQuotaBytes"
        const val EXTRA_ENCRYPTED_SEGMENT_CACHE_USED_BYTES: String = "encryptedSegmentCacheUsedBytes"
        const val EXTRA_THEME_MODE: String = "themeMode"
        const val EXTRA_ANIMATED_ARTWORK_ENABLED: String = "animatedArtworkEnabled"
        const val EXTRA_ANIMATED_ARTWORK_WIFI_ONLY: String = "animatedArtworkWifiOnly"
        const val EXTRA_ANIMATED_ARTWORK_EXTERNAL_ENABLED: String = "animatedArtworkExternalEnabled"
        const val EXTRA_EFFECTIVE_REDUCE_MOTION: String = "effectiveReduceMotion"
        const val EXTRA_LAST_LOCAL_SCAN_MODE: String = "lastLocalScanMode"
        const val EXTRA_LAST_LOCAL_SCAN_DURATION_MS: String = "lastLocalScanDurationMs"
        const val EXTRA_LAST_LOCAL_SCAN_PARSED_FILES: String = "lastLocalScanParsedFiles"
        const val EXTRA_LAST_LOCAL_SCAN_SKIPPED_FILES: String = "lastLocalScanSkippedFiles"
        const val EXTRA_LAST_LOCAL_SCAN_REMOVED_FILES: String = "lastLocalScanRemovedFiles"

        const val DSD_DELIVERY_MODE_NONE: String = "none"
        const val DSD_DELIVERY_MODE_DSD_TO_PCM: String = "dsd_to_pcm"
        const val DSD_DELIVERY_MODE_DOP: String = "dop"
        const val DSD_DELIVERY_MODE_NATIVE_DSD: String = "native_dsd"

        internal fun readSystemReduceMotionFallback(context: Context): Boolean {
            val animatorScale = runCatching {
                Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
            }.getOrDefault(1f)
            val animatorsDisabled = runCatching { !ValueAnimator.areAnimatorsEnabled() }.getOrDefault(false)
            return animatorScale == 0f || animatorsDisabled
        }
    }
}
