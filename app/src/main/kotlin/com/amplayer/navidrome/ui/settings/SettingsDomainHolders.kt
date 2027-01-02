package com.amplayer.navidrome.ui.settings

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.amplayer.navidrome.core.designsystem.theme.AmThemeMode
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassTier
import com.amplayer.navidrome.core.model.AudioBufferProfile
import com.amplayer.navidrome.core.model.AudioOutputBackendPreference
import com.amplayer.navidrome.core.model.CacheRefreshPreset
import com.amplayer.navidrome.core.model.CrossfadeMode
import com.amplayer.navidrome.core.model.DsdOutputMode
import com.amplayer.navidrome.core.model.DspSettings
import com.amplayer.navidrome.core.model.PerDeviceAudioProfile
import com.amplayer.navidrome.core.model.ReplayGainMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerRouteRuntimeState
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.data.AppUiPrefsSnapshot
import com.amplayer.navidrome.ui.LibraryBrowseViewModel
import com.amplayer.navidrome.ui.ServerSessionViewModel
import com.amplayer.navidrome.ui.UiSettingsViewModel
import com.amplayer.navidrome.ui.downloads.StorageStatsSnapshot

internal enum class SettingsSubPage(
    val routeId: String?,
    val parent: SettingsSubPage?,
    val protectedFromMutation: Boolean = false,
) {
    ROOT(routeId = null, parent = null),

    // Level 2 — Sources & Data
    LOCAL_SCANNER(routeId = "settings.local_scanner", parent = ROOT),
    BACKUP_RESTORE(routeId = "settings.backup", parent = ROOT),

    // Level 2 — Experience & Playback
    APPEARANCE(routeId = "settings.appearance", parent = ROOT),
    PLAYBACK_AUDIO(routeId = "settings.playback_audio", parent = ROOT),
    LYRICS(routeId = "settings.lyrics", parent = ROOT),
    OFFLINE_STORAGE(routeId = "settings.storage", parent = ROOT),

    // Level 2 — System & Automation
    SYSTEM_COMPAT(routeId = "settings.system", parent = ROOT),
    ADB_TEST_SESSION(routeId = "settings.adb_test_session", parent = ROOT, protectedFromMutation = true),

    // Level 2 — About & Updates
    ABOUT_UPDATES(routeId = "settings.about", parent = ROOT),

    // Level 3 — Under APPEARANCE
    CUSTOMIZATION(routeId = "settings.personalization", parent = APPEARANCE),
    APPEARANCE_ASSETS(routeId = "settings.appearance.assets", parent = APPEARANCE),

    // Level 3 — Under PLAYBACK_AUDIO
    HIFI_DSP(routeId = "settings.hifi_dsp", parent = PLAYBACK_AUDIO),
    AUDIO_OUTPUT(routeId = "settings.audio_output", parent = PLAYBACK_AUDIO),

    // Level 3 — Under ADB_TEST_SESSION (all read-only protected by SelfElevationGuard prefix)
    ADB_PREAUTH_PERMISSIONS(
        routeId = "settings.adb_test_session.preauth_permissions",
        parent = ADB_TEST_SESSION,
        protectedFromMutation = true,
    ),
    ADB_PLUGIN_TEST_SCOPE(
        routeId = "settings.adb_test_session.plugin_test_scope",
        parent = ADB_TEST_SESSION,
        protectedFromMutation = true,
    ),
    ADB_MCP_BRIDGE(
        routeId = "settings.adb_test_session.mcp_bridge",
        parent = ADB_TEST_SESSION,
        protectedFromMutation = true,
    ),
    ADB_PLAYLIST_GRANTS(
        routeId = "settings.adb_test_session.playlist_grants",
        parent = ADB_TEST_SESSION,
        protectedFromMutation = true,
    );

    val automationPageId: String
        get() = routeId ?: "settings"

    val subPageParam: String
        get() = routeId?.removePrefix("settings.") ?: "root"

    fun canonicalStack(): List<SettingsSubPage> {
        val reversed = ArrayList<SettingsSubPage>(3)
        var cursor: SettingsSubPage? = this
        while (cursor != null) {
            reversed.add(cursor)
            cursor = cursor.parent
        }
        return reversed.asReversed()
    }

    companion object {
        fun fromSubPageParam(raw: String): SettingsSubPage? {
            val normalized = raw.trim().lowercase(java.util.Locale.ROOT).removePrefix("settings.")
            return when (normalized) {
                "", "root" -> ROOT
                "local_scanner" -> LOCAL_SCANNER
                "backup", "backup_restore" -> BACKUP_RESTORE
                "appearance" -> APPEARANCE
                "appearance.assets", "appearance_assets" -> APPEARANCE_ASSETS
                "personalization", "customization" -> CUSTOMIZATION
                "playback_audio" -> PLAYBACK_AUDIO
                "hifi_dsp" -> HIFI_DSP
                "audio_output" -> AUDIO_OUTPUT
                "lyrics" -> LYRICS
                "storage", "offline_storage" -> OFFLINE_STORAGE
                "system", "system_compat" -> SYSTEM_COMPAT
                "adb_test_session" -> ADB_TEST_SESSION
                "adb_test_session.preauth_permissions" -> ADB_PREAUTH_PERMISSIONS
                "adb_test_session.plugin_test_scope" -> ADB_PLUGIN_TEST_SCOPE
                "adb_test_session.mcp_bridge" -> ADB_MCP_BRIDGE
                "adb_test_session.playlist_grants" -> ADB_PLAYLIST_GRANTS
                "about", "about_updates" -> ABOUT_UPDATES
                else -> null
            }
        }
    }
}

internal data class SettingsSubPageTransition(
    val activeSubPage: SettingsSubPage,
    val isForward: Boolean,
)

internal fun openSettingsSubPage(target: SettingsSubPage): SettingsSubPageTransition =
    SettingsSubPageTransition(activeSubPage = target, isForward = true)

internal fun popSettingsSubPageToRoot(): SettingsSubPageTransition =
    SettingsSubPageTransition(activeSubPage = SettingsSubPage.ROOT, isForward = false)

internal class SettingsConfirmationDialogState {
    var isVisible by mutableStateOf(false)
        private set

    private var submissionConsumed: Boolean = false

    fun open() {
        if (isVisible) return
        submissionConsumed = false
        isVisible = true
    }

    fun dismiss() {
        isVisible = false
        submissionConsumed = false
    }

    fun confirm(onConfirm: () -> Unit): Boolean {
        if (!isVisible || submissionConsumed) return false
        submissionConsumed = true
        isVisible = false
        onConfirm()
        return true
    }
}

@Immutable
data class SettingsSourceState(
    val activeServer: ServerConfig? = null,
    val serverCount: Int = 0,
    val activeRouteRuntime: ServerRouteRuntimeState? = null,
    val isLocalScanning: Boolean = false,
    val activeServerSupportsFullCatalogSync: Boolean = activeServer != null && activeServer.isSubsonic,
)

@Immutable
data class SettingsAppearanceState(
    val themeMode: AmThemeMode = AmThemeMode.SYSTEM,
    val glassTier: LiquidGlassTier = LiquidGlassTier.ULTRA_LIQUID_GLASS,
    val glassBlurStrength: Float = AppUiPrefsSnapshot.DEFAULT_GLASS_BLUR_STRENGTH,
)

@Immutable
data class SettingsAppearanceActions(
    val onSelectThemeMode: (AmThemeMode) -> Unit = {},
    val onSelectGlassTier: (LiquidGlassTier) -> Unit = {},
    val onSetGlassBlurStrength: (Float) -> Unit = {},
)

@Immutable
data class SettingsAudioActions(
    val onUpdateWifiProfile: (TranscodeProfile) -> Unit = {},
    val onUpdateCellularProfile: (TranscodeProfile) -> Unit = {},
    val onUpdateStreamingQualityCeiling: (AudioQualityTier) -> Unit = {},
    val onUpdateReplayGainMode: (ReplayGainMode) -> Unit = {},
    val onUpdateReplayGainPreAmpDb: (Double) -> Unit = {},
    val onUpdateCrossfadeDurationSec: (Int) -> Unit = {},
    val onUpdateCrossfadeMode: (CrossfadeMode, Int?) -> Unit = { mode, sec ->
        when (mode) {
            CrossfadeMode.OFF -> onUpdateCrossfadeDurationSec(0)
            CrossfadeMode.FIXED -> onUpdateCrossfadeDurationSec((sec ?: 3).coerceAtLeast(1))
            CrossfadeMode.AUTOMIX -> Unit
        }
    },
    val onDirectBypass: (Boolean) -> Unit = {},
    val onUpdateOutputBackendPreference: (AudioOutputBackendPreference) -> Unit = {},
    val onUpdateBufferProfile: (AudioBufferProfile) -> Unit = {},
    val onUpdateDsdOutputMode: (DsdOutputMode) -> Unit = {},
    val onSetUsbExclusiveEnabled: (Boolean) -> Unit = {},
    val onSetPauseOnDirectOutputFailure: (Boolean) -> Unit = {},
    val onSelectAndConnectUsbDevice: (String?) -> Unit = {},
    val onRetryUsbDeviceConnection: () -> Unit = {},
    val onReleaseUsbDevice: (Boolean) -> Unit = {},
    val onRefreshUsbDevices: () -> Unit = {},
    val onAcknowledgeUsbVolumeWarning: () -> Unit = {},
    val onUpdateDspSettings: (DspSettings) -> Unit = {},
    val onSetPerDeviceProfilesEnabled: (Boolean) -> Unit = {},
    val onUpdatePerDeviceProfile: (PerDeviceAudioProfile) -> Unit = {},
    val onUpdatePlayPauseFadeEnabled: (Boolean) -> Unit = {},
    val onUpdatePlayPauseFadeDurationMs: (Int) -> Unit = {},
    val onResetPlayPauseFadeDurationMs: () -> Unit = { onUpdatePlayPauseFadeDurationMs(PlaybackSettings.DEFAULT_PLAY_PAUSE_FADE_MS) },
)

@Immutable
data class SettingsStorageState(
    val storageStats: StorageStatsSnapshot = StorageStatsSnapshot(),
    val perSourceStorageStats: PerSourceStorageUiState = PerSourceStorageUiState(),
    val otherCacheLimitMb: Int = AppUiPrefsSnapshot.DEFAULT_OTHER_CACHE_LIMIT_MB,
    val cacheRefreshPreset: CacheRefreshPreset = CacheRefreshPreset.STANDARD,
)

@Immutable
data class SettingsNavigationActions(
    val onBack: () -> Unit = {},
    val onOpenServerManager: () -> Unit = {},
    val onOpenLicenses: () -> Unit = {},
    val onSetBackgroundCatalogSyncEnabled: (ServerId, Boolean) -> Unit = { _, _ -> },
    val onRebuildCatalogIndex: () -> Unit = {},
    val onRescanActiveLocalFolder: () -> Unit = {},
    val onFullRescanActiveLocalFolder: () -> Unit = onRescanActiveLocalFolder,
    val onSignOut: () -> Unit = {},
)

internal fun bindSettingsAppearanceActions(
    uiSettingsViewModel: UiSettingsViewModel,
): SettingsAppearanceActions = SettingsAppearanceActions(
    onSelectThemeMode = uiSettingsViewModel::setThemeMode,
    onSelectGlassTier = uiSettingsViewModel::setGlassTier,
    onSetGlassBlurStrength = uiSettingsViewModel::setGlassBlurStrength,
)

internal fun bindSettingsAudioActions(
    uiSettingsViewModel: UiSettingsViewModel,
): SettingsAudioActions = SettingsAudioActions(
    onUpdateWifiProfile = uiSettingsViewModel::updateWifiProfile,
    onUpdateCellularProfile = uiSettingsViewModel::updateCellularProfile,
    onUpdateStreamingQualityCeiling = uiSettingsViewModel::updateStreamingQualityCeiling,
    onUpdateReplayGainMode = uiSettingsViewModel::updateReplayGainMode,
    onUpdateReplayGainPreAmpDb = uiSettingsViewModel::updateReplayGainPreAmpDb,
    onUpdateCrossfadeDurationSec = uiSettingsViewModel::updateCrossfadeDurationSec,
    onUpdateCrossfadeMode = uiSettingsViewModel::updateCrossfadeMode,
    onDirectBypass = uiSettingsViewModel::setDirectBypass,
    onUpdateOutputBackendPreference = uiSettingsViewModel::updateOutputBackendPreference,
    onUpdateBufferProfile = uiSettingsViewModel::updateBufferProfile,
    onUpdateDsdOutputMode = uiSettingsViewModel::updateDsdOutputMode,
    onSetUsbExclusiveEnabled = uiSettingsViewModel::setUsbExclusiveEnabled,
    onSetPauseOnDirectOutputFailure = uiSettingsViewModel::setPauseOnDirectOutputFailure,
    onSelectAndConnectUsbDevice = uiSettingsViewModel::selectAndConnectUsbDevice,
    onRetryUsbDeviceConnection = uiSettingsViewModel::retryUsbDeviceConnection,
    onReleaseUsbDevice = uiSettingsViewModel::releaseUsbDevice,
    onRefreshUsbDevices = uiSettingsViewModel::refreshUsbDevices,
    onAcknowledgeUsbVolumeWarning = uiSettingsViewModel::acknowledgeUsbVolumeWarning,
    onUpdateDspSettings = uiSettingsViewModel::updateDspSettings,
    onSetPerDeviceProfilesEnabled = uiSettingsViewModel::setPerDeviceProfilesEnabled,
    onUpdatePerDeviceProfile = uiSettingsViewModel::updatePerDeviceProfile,
    onUpdatePlayPauseFadeEnabled = uiSettingsViewModel::updatePlayPauseFadeEnabled,
    onUpdatePlayPauseFadeDurationMs = uiSettingsViewModel::updatePlayPauseFadeDurationMs,
    onResetPlayPauseFadeDurationMs = uiSettingsViewModel::resetPlayPauseFadeDurationMs,
)

internal fun bindSettingsNavigationActions(
    serverSessionViewModel: ServerSessionViewModel,
    libraryBrowseViewModel: LibraryBrowseViewModel,
    onBack: () -> Unit,
    onOpenServerManager: () -> Unit,
    onOpenLicenses: () -> Unit,
): SettingsNavigationActions = SettingsNavigationActions(
    onBack = onBack,
    onOpenServerManager = onOpenServerManager,
    onOpenLicenses = onOpenLicenses,
    onSetBackgroundCatalogSyncEnabled = serverSessionViewModel::setBackgroundCatalogSyncEnabled,
    onRebuildCatalogIndex = libraryBrowseViewModel::rebuildActiveServerCatalogIndex,
    onRescanActiveLocalFolder = { libraryBrowseViewModel.rescanActiveLocalFolder(com.amplayer.navidrome.local.LocalScanMode.INCREMENTAL) },
    onFullRescanActiveLocalFolder = { libraryBrowseViewModel.rescanActiveLocalFolder(com.amplayer.navidrome.local.LocalScanMode.FULL) },
    onSignOut = serverSessionViewModel::signOutActiveServer,
)
