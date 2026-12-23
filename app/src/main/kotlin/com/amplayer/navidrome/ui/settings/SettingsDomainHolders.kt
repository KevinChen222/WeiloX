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
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.data.AppUiPrefsSnapshot
import com.amplayer.navidrome.ui.LibraryBrowseViewModel
import com.amplayer.navidrome.ui.ServerSessionViewModel
import com.amplayer.navidrome.ui.UiSettingsViewModel
import com.amplayer.navidrome.ui.downloads.StorageStatsSnapshot

internal enum class SettingsSubPage {
    ROOT,
    HIFI_DSP,
    CUSTOMIZATION,
    ADB_TEST_SESSION,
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
    val onUpdateDspSettings: (DspSettings) -> Unit = {},
    val onSetPerDeviceProfilesEnabled: (Boolean) -> Unit = {},
    val onUpdatePerDeviceProfile: (PerDeviceAudioProfile) -> Unit = {},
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
    onUpdateDspSettings = uiSettingsViewModel::updateDspSettings,
    onSetPerDeviceProfilesEnabled = uiSettingsViewModel::setPerDeviceProfilesEnabled,
    onUpdatePerDeviceProfile = uiSettingsViewModel::updatePerDeviceProfile,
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
    onRescanActiveLocalFolder = libraryBrowseViewModel::rescanActiveLocalFolder,
    onSignOut = serverSessionViewModel::signOutActiveServer,
)
