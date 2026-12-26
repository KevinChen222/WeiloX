package com.amplayer.navidrome.ui.settings

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.BuildConfig
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListRow
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListSection
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.debug.DebugEventRecorder
import com.amplayer.navidrome.ui.SettingsNavigationRow
import com.amplayer.navidrome.ui.SettingsStorageAndCacheSection
import com.amplayer.navidrome.ui.SettingsToggleRow
import com.amplayer.navidrome.ui.common.labelRes
import com.amplayer.navidrome.update.UpdateCheckStatus
import ui.feice.mochi.list.MochiListStatusChip

@Composable
internal fun SettingsPlaybackAudioSubPage(
    playbackSettings: PlaybackSettings,
    audioActions: SettingsAudioActions,
    personalizationState: SettingsPersonalizationState,
    personalizationActions: SettingsPersonalizationActions,
    onOpenHifiDsp: () -> Unit,
    onOpenAudioOutput: () -> Unit,
    listState: LazyListState,
    onBack: () -> Unit,
    onCloseSettings: () -> Unit,
) {
    val context = LocalContext.current
    val colors = AmTheme.colors
    val tileBgAlpha = if (colors.isDark) 0.22f else 0.12f
    val dspSummary = remember(
        playbackSettings.directBypass,
        playbackSettings.dspSettings,
        playbackSettings.perDeviceProfilesEnabled,
        context,
    ) {
        summarizeHifiDspStatus(playbackSettings, context)
    }
    val backendLabel = stringResource(playbackSettings.outputBackendPreference.labelRes())
    val dsdLabel = stringResource(playbackSettings.dsdOutputMode.labelRes())
    val outputSummary = remember(backendLabel, dsdLabel) { "$backendLabel · $dsdLabel" }

    SettingsSubPageScaffold(
        title = stringResource(R.string.settings_home_playback_audio_title),
        pageId = SettingsSubPage.PLAYBACK_AUDIO.automationPageId,
        pageTestTag = "settings_playback_audio_page",
        listTestTag = "settings_playback_audio_list",
        backTestTag = "settings_playback_audio_back_button",
        doneTestTag = "settings_playback_audio_done_button",
        listState = listState,
        onBack = onBack,
        onCloseSettings = onCloseSettings,
    ) {
        item(key = "settings_network_quality") {
            NetworkQualitySection(
                settings = playbackSettings,
                onWifi = audioActions.onUpdateWifiProfile,
                onCellular = audioActions.onUpdateCellularProfile,
                onStreamingQualityCeiling = audioActions.onUpdateStreamingQualityCeiling,
            )
        }
        item(key = "settings_audio_engine") {
            PlaybackSettingsSection(
                settings = playbackSettings,
                onMode = audioActions.onUpdateReplayGainMode,
                onGain = audioActions.onUpdateReplayGainPreAmpDb,
                onCrossfade = audioActions.onUpdateCrossfadeDurationSec,
                onCrossfadeMode = audioActions.onUpdateCrossfadeMode,
                onDirectBypass = audioActions.onDirectBypass,
                onOpenHifiDsp = null,
            )
        }
        item(key = "settings_audio_advanced_entries") {
            WeiloMochiListSection(header = stringResource(R.string.settings_audio_advanced_section)) {
                SettingsCategoryEntryRow(
                    title = stringResource(R.string.hifi_dsp_entry_title),
                    value = dspSummary,
                    iconVector = AmIcons.AudioTune,
                    iconTint = Color(0xFFFF2D55),
                    iconContainerColor = Color(0xFFFF2D55).copy(alpha = tileBgAlpha),
                    testTag = "settings_open_hifi_dsp",
                    automationTargetId = "settings.hifi_dsp",
                    onClick = onOpenHifiDsp,
                )
                SettingsCategoryEntryRow(
                    title = stringResource(R.string.settings_audio_output_row_title),
                    subtitle = stringResource(R.string.settings_audio_output_subtitle),
                    value = outputSummary,
                    iconSpec = WeiloMochiIcons.Options,
                    iconTint = Color(0xFF007AFF),
                    iconContainerColor = Color(0xFF007AFF).copy(alpha = tileBgAlpha),
                    testTag = "settings_open_audio_output",
                    automationTargetId = "settings.audio_output",
                    onClick = onOpenAudioOutput,
                )
            }
        }
        item(key = "settings_cloud_queue") {
            CloudPlayQueueSettingsSection(
                cloudQueueSyncEnabled = personalizationState.cloudQueueSyncEnabled,
                cloudQueueAutoResumeEnabled = personalizationState.cloudQueueAutoResumeEnabled,
                onSetCloudQueueSyncEnabled = personalizationActions.onSetCloudQueueSyncEnabled,
                onSetCloudQueueAutoResumeEnabled = personalizationActions.onSetCloudQueueAutoResumeEnabled,
            )
        }
        item(key = "settings_scrobble_history") {
            ScrobbleHistorySettingsSection()
        }
    }
}

@Composable
internal fun SettingsAudioOutputSubPage(
    playbackSettings: PlaybackSettings,
    audioActions: SettingsAudioActions,
    listState: LazyListState,
    onBack: () -> Unit,
    onCloseSettings: () -> Unit,
) {
    val usbState = LocalUsbAudioOutputUiState.current
    SettingsSubPageScaffold(
        title = stringResource(R.string.settings_audio_output_title),
        pageId = SettingsSubPage.AUDIO_OUTPUT.automationPageId,
        pageTestTag = "settings_audio_output_page",
        listTestTag = "settings_audio_output_list",
        backTestTag = "settings_audio_output_back_button",
        doneTestTag = "settings_audio_output_done_button",
        listState = listState,
        onBack = onBack,
        onCloseSettings = onCloseSettings,
    ) {
        item(key = "settings_audio_output_sections") {
            AudioOutputUsbAndHifiSections(
                settings = playbackSettings,
                usbState = usbState,
                audioActions = audioActions,
            )
        }
    }
}

@Composable
internal fun SettingsOfflineStorageSubPage(
    displayState: SettingsStorageDisplayState,
    clearFeedbackState: SettingsStorageClearFeedbackState,
    actions: SettingsStorageActions,
    listState: LazyListState,
    onBack: () -> Unit,
    onCloseSettings: () -> Unit,
) {
    SettingsSubPageScaffold(
        title = stringResource(R.string.settings_home_storage_title),
        pageId = SettingsSubPage.OFFLINE_STORAGE.automationPageId,
        pageTestTag = "settings_storage_page",
        listTestTag = "settings_storage_list",
        backTestTag = "settings_storage_back_button",
        doneTestTag = "settings_storage_done_button",
        listState = listState,
        onBack = onBack,
        onCloseSettings = onCloseSettings,
    ) {
        item(key = "settings_offline") {
            SettingsStorageAndCacheSection(
                displayState = displayState,
                clearFeedbackState = clearFeedbackState,
                actions = actions,
            )
        }
    }
}

@Composable
internal fun SettingsSystemCompatSubPage(
    pluginDiagnosticsAvailable: Boolean,
    allPluginLogCount: Int,
    onOpenPluginDiagnostics: () -> Unit,
    listState: LazyListState,
    onBack: () -> Unit,
    onCloseSettings: () -> Unit,
) {
    val context = LocalContext.current
    val colors = AmTheme.colors
    val toastController = LocalWeiloToastController.current

    SettingsSubPageScaffold(
        title = stringResource(R.string.settings_home_system_compat_title),
        pageId = SettingsSubPage.SYSTEM_COMPAT.automationPageId,
        pageTestTag = "settings_system_compat_page",
        listTestTag = "settings_system_compat_list",
        backTestTag = "settings_system_compat_back_button",
        doneTestTag = "settings_system_compat_done_button",
        listState = listState,
        onBack = onBack,
        onCloseSettings = onCloseSettings,
    ) {
        item(key = "settings_system_compat") {
            WeiloMochiListSection(header = stringResource(R.string.settings_section_system)) {
                SettingsNavigationRow(
                    title = stringResource(R.string.settings_system_keepalive_title),
                    titleColor = colors.labelPrimary,
                    testTag = "settings_coloros_keepalive",
                    automationTargetId = "settings.system.background_keepalive",
                    onClick = {
                        DebugEventRecorder.log("SETTINGS", "Open ColorOS keep-alive guide")
                        if (!ColorOsKeepAliveHelper.openBatteryKeepAliveSettings(context)) {
                            toastController.showInfo(
                                context.getString(R.string.settings_system_keepalive_fallback_toast),
                            )
                        }
                    },
                )
                if (pluginDiagnosticsAvailable) {
                    val exportTitle = stringResource(R.string.plugin_diag_settings_row_title)
                    val exportValue = stringResource(R.string.plugin_diag_entries_count, allPluginLogCount)
                    WeiloMochiListRow(
                        title = exportTitle,
                        subtitle = stringResource(R.string.plugin_diag_settings_row_subtitle),
                        value = exportValue,
                        chevron = true,
                        onClick = onOpenPluginDiagnostics,
                        modifier = Modifier
                            .automationTarget(
                                id = "settings.system.export_plugin_logs",
                                type = AutomationTargetType.BUTTON,
                                label = exportTitle,
                                value = exportValue,
                                onClick = onOpenPluginDiagnostics,
                            )
                            .testTag("settings_export_plugin_logs"),
                    )
                }
            }
        }
    }
}

@Composable
internal fun SettingsAboutUpdatesSubPage(
    updateCheckStatus: UpdateCheckStatus,
    onCheckForUpdatesManually: () -> Unit,
    includePrereleaseUpdates: Boolean,
    onSetIncludePrereleaseUpdates: (Boolean) -> Unit,
    onOpenLicenses: () -> Unit,
    listState: LazyListState,
    onBack: () -> Unit,
    onCloseSettings: () -> Unit,
) {
    val colors = AmTheme.colors
    SettingsSubPageScaffold(
        title = stringResource(R.string.settings_home_about_title),
        pageId = SettingsSubPage.ABOUT_UPDATES.automationPageId,
        pageTestTag = "settings_about_page",
        listTestTag = "settings_about_list",
        backTestTag = "settings_about_back_button",
        doneTestTag = "settings_about_done_button",
        listState = listState,
        onBack = onBack,
        onCloseSettings = onCloseSettings,
    ) {
        item(key = "settings_about_updates") {
            WeiloMochiListSection(header = stringResource(R.string.settings_about_section_updates)) {
                SettingsAboutUpdateControls(
                    checkStatus = updateCheckStatus,
                    onCheckForUpdatesManually = onCheckForUpdatesManually,
                    includePrereleaseUpdates = includePrereleaseUpdates,
                    onSetIncludePrereleaseUpdates = onSetIncludePrereleaseUpdates,
                )
            }
        }
        item(key = "settings_about_info") {
            WeiloMochiListSection(header = stringResource(R.string.settings_about_section_info)) {
                SettingsNavigationRow(
                    title = stringResource(R.string.settings_about_licenses),
                    titleColor = colors.labelPrimary,
                    testTag = "settings_open_licenses",
                    automationTargetId = "settings.about.licenses",
                    onClick = onOpenLicenses,
                )
                WeiloMochiListRow(
                    title = stringResource(R.string.settings_about_version),
                    value = "v${BuildConfig.VERSION_NAME}",
                )
            }
        }
    }
}

@Composable
private fun SettingsAboutUpdateControls(
    checkStatus: UpdateCheckStatus,
    onCheckForUpdatesManually: () -> Unit,
    includePrereleaseUpdates: Boolean,
    onSetIncludePrereleaseUpdates: (Boolean) -> Unit,
) {
    val colors = AmTheme.colors
    val isChecking = checkStatus is UpdateCheckStatus.Checking
    val valueText = when (checkStatus) {
        UpdateCheckStatus.Checking -> stringResource(R.string.update_status_checking)
        is UpdateCheckStatus.UpToDate -> stringResource(R.string.update_status_up_to_date)
        is UpdateCheckStatus.UpdateAvailable -> null
        UpdateCheckStatus.Idle,
        is UpdateCheckStatus.Failed,
        -> "v${BuildConfig.VERSION_NAME}"
    }
    val trailingContent: (@Composable () -> Unit)? = when (checkStatus) {
        UpdateCheckStatus.Checking -> {
            {
                WeiloMochiActivityIndicator(size = 16.dp, color = colors.brandPrimary)
            }
        }
        is UpdateCheckStatus.UpdateAvailable -> {
            {
                MochiListStatusChip(
                    text = "v${checkStatus.release.version.rawNormalized}",
                    containerColor = colors.brandPrimary.copy(alpha = if (colors.isDark) 0.22f else 0.12f),
                    contentColor = colors.brandPrimary,
                    modifier = Modifier.testTag("settings_update_available_badge"),
                )
            }
        }
        else -> null
    }
    val checkUpdatesTitle = stringResource(R.string.update_settings_check_title)
    val onCheckUpdatesClick = {
        DebugEventRecorder.log("SETTINGS", "Manual check for updates")
        onCheckForUpdatesManually()
    }
    WeiloMochiListRow(
        title = checkUpdatesTitle,
        value = valueText,
        trailing = trailingContent,
        chevron = !isChecking,
        enabled = !isChecking,
        onClick = onCheckUpdatesClick,
        modifier = Modifier
            .automationTarget(
                id = "settings.about.check_updates",
                type = AutomationTargetType.BUTTON,
                label = checkUpdatesTitle,
                value = valueText,
                enabled = !isChecking,
                onClick = onCheckUpdatesClick,
            )
            .testTag("settings_check_for_updates"),
    )
    SettingsToggleRow(
        title = stringResource(R.string.update_settings_receive_beta_title),
        subtitle = stringResource(R.string.update_settings_receive_beta_subtitle),
        checked = includePrereleaseUpdates,
        testTag = "settings_receive_beta_updates",
        automationTargetId = "settings.about.include_prereleases",
        onCheckedChange = { enabled ->
            DebugEventRecorder.log("SETTINGS", "IncludePrereleaseUpdates -> $enabled")
            onSetIncludePrereleaseUpdates(enabled)
        },
    )
}
