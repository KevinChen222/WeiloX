package com.amplayer.navidrome.ui.settings

import androidx.compose.runtime.Immutable
import com.amplayer.navidrome.core.designsystem.components.AmTabDestination
import com.amplayer.navidrome.data.AppLanguagePreference
import com.amplayer.navidrome.data.AppUiPrefsSnapshot
import com.amplayer.navidrome.data.ArtistPageStyle
import com.amplayer.navidrome.data.HomeSectionKey
import com.amplayer.navidrome.data.TrackSwipeAction
import com.amplayer.navidrome.debug.DebugEventRecorder
import com.amplayer.navidrome.ui.UiSettingsViewModel
import com.amplayer.navidrome.ui.plugin.PluginSourceViewModel
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentListOf

@Immutable
data class SettingsPersonalizationOverrides(
    val appLanguage: AppLanguagePreference? = null,
    val swipeRightAction: TrackSwipeAction? = null,
    val swipeLeftAction: TrackSwipeAction? = null,
    val homeSectionOrder: ImmutableList<HomeSectionKey>? = null,
    val hiddenHomeSections: ImmutableSet<HomeSectionKey>? = null,
    val cloudQueueSyncEnabled: Boolean? = null,
    val cloudQueueAutoResumeEnabled: Boolean? = null,
    val predictiveBackEnabled: Boolean? = null,
    val pinnedBottomBarTabs: ImmutableList<AmTabDestination>? = null,
    val includePrereleaseUpdates: Boolean? = null,
    val artistPageStyle: ArtistPageStyle? = null,
)

@Immutable
data class SettingsPersonalizationState(
    val appLanguage: AppLanguagePreference? = null,
    val swipeRightAction: TrackSwipeAction = TrackSwipeAction.DefaultRight,
    val swipeLeftAction: TrackSwipeAction = TrackSwipeAction.DefaultLeft,
    val homeSectionOrder: ImmutableList<HomeSectionKey> = HomeSectionKey.DefaultOrder,
    val hiddenHomeSections: ImmutableSet<HomeSectionKey> = HomeSectionKey.DefaultHidden,
    val cloudQueueSyncEnabled: Boolean = AppUiPrefsSnapshot.DEFAULT_CLOUD_QUEUE_SYNC_ENABLED,
    val cloudQueueAutoResumeEnabled: Boolean = AppUiPrefsSnapshot.DEFAULT_CLOUD_QUEUE_AUTO_RESUME_ENABLED,
    val predictiveBackEnabled: Boolean = AppUiPrefsSnapshot.DEFAULT_PREDICTIVE_BACK_ENABLED,
    val pinnedBottomBarTabs: ImmutableList<AmTabDestination> = persistentListOf(),
    val includePrereleaseUpdates: Boolean = AppUiPrefsSnapshot.DEFAULT_INCLUDE_PRERELEASE_UPDATES,
    val artistPageStyle: ArtistPageStyle = ArtistPageStyle.Default,
)

@Immutable
data class SettingsPersonalizationActions(
    val onSelectAppLanguage: ((AppLanguagePreference) -> Unit)? = null,
    val onSelectSwipeRightAction: (TrackSwipeAction) -> Unit = {},
    val onSelectSwipeLeftAction: (TrackSwipeAction) -> Unit = {},
    val onToggleHomeSection: (HomeSectionKey) -> Unit = {},
    val onSetHomeSectionOrder: (List<HomeSectionKey>) -> Unit = {},
    val onResetHomeSectionsToDefault: () -> Unit = {},
    val onSetCloudQueueSyncEnabled: (Boolean) -> Unit = {},
    val onSetCloudQueueAutoResumeEnabled: (Boolean) -> Unit = {},
    val onSetPredictiveBackEnabled: (Boolean) -> Unit = {},
    val onTogglePinnedBottomBarTab: (AmTabDestination) -> Unit = {},
    val onSetPinnedBottomBarTabs: (List<AmTabDestination>) -> Unit = {},
    val onResetPinnedBottomBarTabs: () -> Unit = {},
    val onSetIncludePrereleaseUpdates: (Boolean) -> Unit = {},
    val onSetArtistPageStyle: (ArtistPageStyle) -> Unit = {},
)

@Immutable
data class SettingsPluginDiagnosticsActions(
    val isAvailable: Boolean = false,
    val getDiagnosticLogCount: suspend () -> Int = { 0 },
    val suggestedDiagnosticFileName: () -> String = { "" },
    val buildDiagnosticReport: suspend () -> String = { "" },
    val clearDiagnosticLogs: suspend () -> Unit = {},
)

internal fun resolveSettingsPersonalizationState(
    explicit: SettingsPersonalizationOverrides = SettingsPersonalizationOverrides(),
    vmSnapshot: AppUiPrefsSnapshot? = null,
    localLanguageFallback: () -> AppLanguagePreference = { AppLanguagePreference.SYSTEM },
): SettingsPersonalizationState = SettingsPersonalizationState(
    appLanguage = explicit.appLanguage
        ?: vmSnapshot?.appLanguage
        ?: localLanguageFallback(),
    swipeRightAction = explicit.swipeRightAction
        ?: vmSnapshot?.swipeRightAction
        ?: TrackSwipeAction.DefaultRight,
    swipeLeftAction = explicit.swipeLeftAction
        ?: vmSnapshot?.swipeLeftAction
        ?: TrackSwipeAction.DefaultLeft,
    homeSectionOrder = explicit.homeSectionOrder
        ?: vmSnapshot?.orderedHomeSections
        ?: HomeSectionKey.DefaultOrder,
    hiddenHomeSections = explicit.hiddenHomeSections
        ?: vmSnapshot?.hiddenHomeSections
        ?: HomeSectionKey.DefaultHidden,
    cloudQueueSyncEnabled = explicit.cloudQueueSyncEnabled
        ?: vmSnapshot?.cloudQueueSyncEnabled
        ?: AppUiPrefsSnapshot.DEFAULT_CLOUD_QUEUE_SYNC_ENABLED,
    cloudQueueAutoResumeEnabled = explicit.cloudQueueAutoResumeEnabled
        ?: vmSnapshot?.cloudQueueAutoResumeEnabled
        ?: AppUiPrefsSnapshot.DEFAULT_CLOUD_QUEUE_AUTO_RESUME_ENABLED,
    predictiveBackEnabled = explicit.predictiveBackEnabled
        ?: vmSnapshot?.predictiveBackEnabled
        ?: AppUiPrefsSnapshot.DEFAULT_PREDICTIVE_BACK_ENABLED,
    pinnedBottomBarTabs = explicit.pinnedBottomBarTabs
        ?: vmSnapshot?.pinnedBottomBarTabs
        ?: persistentListOf(),
    includePrereleaseUpdates = explicit.includePrereleaseUpdates
        ?: vmSnapshot?.includePrereleaseUpdates
        ?: AppUiPrefsSnapshot.DEFAULT_INCLUDE_PRERELEASE_UPDATES,
    artistPageStyle = explicit.artistPageStyle
        ?: vmSnapshot?.artistPageStyle
        ?: ArtistPageStyle.Default,
)

internal fun resolveAppLanguageSelectionHandler(
    explicitHandler: ((AppLanguagePreference) -> Unit)?,
    vmHandler: ((AppLanguagePreference) -> Unit)?,
    localFallback: (AppLanguagePreference) -> Unit,
    logSelection: (AppLanguagePreference) -> Unit = { next ->
        DebugEventRecorder.log("SETTINGS", "AppLanguage -> ${next.wireKey}")
    },
): (AppLanguagePreference) -> Unit = explicitHandler ?: { next ->
    logSelection(next)
    if (vmHandler != null) {
        vmHandler(next)
    } else {
        localFallback(next)
    }
}

internal fun bindSettingsPersonalizationState(
    uiPrefs: AppUiPrefsSnapshot,
): SettingsPersonalizationState = SettingsPersonalizationState(
    appLanguage = uiPrefs.appLanguage,
    swipeRightAction = uiPrefs.swipeRightAction,
    swipeLeftAction = uiPrefs.swipeLeftAction,
    homeSectionOrder = uiPrefs.orderedHomeSections,
    hiddenHomeSections = uiPrefs.hiddenHomeSections,
    cloudQueueSyncEnabled = uiPrefs.cloudQueueSyncEnabled,
    cloudQueueAutoResumeEnabled = uiPrefs.cloudQueueAutoResumeEnabled,
    predictiveBackEnabled = uiPrefs.predictiveBackEnabled,
    pinnedBottomBarTabs = uiPrefs.pinnedBottomBarTabs,
    includePrereleaseUpdates = uiPrefs.includePrereleaseUpdates,
    artistPageStyle = uiPrefs.artistPageStyle,
)

internal fun bindSettingsPersonalizationActions(
    uiSettingsViewModel: UiSettingsViewModel,
    logLanguageSelection: (AppLanguagePreference) -> Unit = { next ->
        DebugEventRecorder.log("SETTINGS", "AppLanguage -> ${next.wireKey}")
    },
): SettingsPersonalizationActions = SettingsPersonalizationActions(
    onSelectAppLanguage = { next ->
        logLanguageSelection(next)
        uiSettingsViewModel.setAppLanguage(next)
    },
    onSelectSwipeRightAction = uiSettingsViewModel::setSwipeRightAction,
    onSelectSwipeLeftAction = uiSettingsViewModel::setSwipeLeftAction,
    onToggleHomeSection = uiSettingsViewModel::toggleHomeSection,
    onSetHomeSectionOrder = uiSettingsViewModel::setHomeSectionOrder,
    onResetHomeSectionsToDefault = uiSettingsViewModel::resetHomeSectionsToDefault,
    onSetCloudQueueSyncEnabled = uiSettingsViewModel::setCloudQueueSyncEnabled,
    onSetCloudQueueAutoResumeEnabled = uiSettingsViewModel::setCloudQueueAutoResumeEnabled,
    onSetPredictiveBackEnabled = uiSettingsViewModel::setPredictiveBackEnabled,
    onTogglePinnedBottomBarTab = uiSettingsViewModel::togglePinnedBottomBarTab,
    onSetPinnedBottomBarTabs = uiSettingsViewModel::setPinnedBottomBarTabs,
    onResetPinnedBottomBarTabs = uiSettingsViewModel::resetPinnedBottomBarTabs,
    onSetIncludePrereleaseUpdates = uiSettingsViewModel::setIncludePrereleaseUpdates,
    onSetArtistPageStyle = uiSettingsViewModel::setArtistPageStyle,
)

internal fun bindSettingsPluginDiagnosticsActions(
    pluginSourceViewModel: PluginSourceViewModel?,
): SettingsPluginDiagnosticsActions {
    if (pluginSourceViewModel == null || !pluginSourceViewModel.isPluginRuntimeAvailable) {
        return SettingsPluginDiagnosticsActions()
    }
    return SettingsPluginDiagnosticsActions(
        isAvailable = true,
        getDiagnosticLogCount = { pluginSourceViewModel.getDiagnosticLogCount(pluginId = null) },
        suggestedDiagnosticFileName = { pluginSourceViewModel.suggestedDiagnosticFileName(pluginId = null) },
        buildDiagnosticReport = { pluginSourceViewModel.buildDiagnosticReport(pluginId = null) },
        clearDiagnosticLogs = { pluginSourceViewModel.clearDiagnosticLogs(pluginId = null) },
    )
}
