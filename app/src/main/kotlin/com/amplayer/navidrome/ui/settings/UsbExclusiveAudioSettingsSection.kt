package com.amplayer.navidrome.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDialog
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListRow
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListSection
import com.amplayer.navidrome.core.designsystem.mochi.weiloDialogAction
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.model.DsdOutputMode
import com.amplayer.navidrome.core.model.UsbDeviceSummary
import com.amplayer.navidrome.core.model.UsbExclusiveConnectionState
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.ui.SettingsToggleRow
import com.amplayer.navidrome.ui.common.labelRes
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.basic.Text
import ui.feice.mochi.list.MochiListStatusChip
import ui.feice.mochi.theme.MochiTheme

@Immutable
data class UsbAudioOutputUiState(
    val connectionState: UsbExclusiveConnectionState = UsbExclusiveConnectionState.DISABLED,
    val attachedDevices: List<UsbDeviceSummary> = emptyList(),
    val activeDeviceName: String? = null,
    val volumeWarningAcknowledged: Boolean = false,
    val fallbackReason: String? = null,
    val isDirectDsdOrDopActive: Boolean = false,
)

internal val LocalUsbAudioOutputUiState: ProvidableCompositionLocal<UsbAudioOutputUiState> =
    staticCompositionLocalOf { UsbAudioOutputUiState() }

/**
 * Audio Output subpage sections separating Output Device (System Output vs USB DAC Exclusive)
 * from DSD Output Policy (`Auto`, `Prefer Native DSD`, `Prefer DoP`, `Always PCM`) and
 * `Pause on Direct Output Failure`.
 */
@Composable
internal fun UsbExclusiveAudioSettingsSection(
    settings: PlaybackSettings,
    usbState: UsbAudioOutputUiState,
    audioActions: SettingsAudioActions,
) {
    val context = LocalContext.current
    val colors = AmTheme.colors
    var showDevicePicker by remember { mutableStateOf(false) }
    var showVolumeWarning by remember { mutableStateOf(false) }
    var pendingEnableExclusive by remember { mutableStateOf(false) }

    val onToggleExclusive: (Boolean) -> Unit = { enable ->
        if (enable && !usbState.volumeWarningAcknowledged) {
            pendingEnableExclusive = true
            showVolumeWarning = true
        } else {
            audioActions.onSetUsbExclusiveEnabled(enable)
        }
    }

    val statusLabel = stringResource(usbState.connectionState.labelRes())
    val (chipBg, chipFg) = usbStatusChipColors(usbState.connectionState, colors.isDark)
    val selectedDeviceName = usbState.activeDeviceName
        ?: usbState.attachedDevices.firstOrNull { it.deviceKey == settings.selectedUsbDeviceKey }?.displayName
        ?: usbState.attachedDevices.firstOrNull()?.displayName
        ?: stringResource(R.string.usb_dac_device_none)
    val canRetry = usbState.connectionState == UsbExclusiveConnectionState.BUSY_BY_OTHER_APP ||
        usbState.connectionState == UsbExclusiveConnectionState.ERROR ||
        usbState.connectionState == UsbExclusiveConnectionState.PERMISSION_REQUIRED
    val canRelease = usbState.connectionState == UsbExclusiveConnectionState.CONNECTED ||
        usbState.connectionState == UsbExclusiveConnectionState.PLAYING ||
        usbState.connectionState == UsbExclusiveConnectionState.AUTHORIZED ||
        usbState.connectionState == UsbExclusiveConnectionState.BUSY_BY_OTHER_APP

    WeiloMochiListSection(header = stringResource(R.string.usb_dac_section_title)) {
        SettingsToggleRow(
            title = stringResource(R.string.usb_dac_exclusive_toggle_title),
            subtitle = stringResource(R.string.usb_dac_exclusive_toggle_subtitle),
            checked = settings.usbExclusiveEnabled,
            testTag = "settings_usb_exclusive_toggle",
            automationTargetId = SettingsAutomationContributor.TARGET_USB_EXCLUSIVE_TOGGLE,
            onCheckedChange = onToggleExclusive,
        )

        WeiloMochiListRow(
            title = stringResource(R.string.usb_dac_status_label),
            subtitle = usbState.fallbackReason,
            trailing = {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MochiListStatusChip(
                        text = statusLabel,
                        containerColor = chipBg,
                        contentColor = chipFg,
                        modifier = Modifier.testTag("settings_usb_status_chip"),
                    )
                    if (canRetry) {
                        MochiListStatusChip(
                            text = stringResource(R.string.usb_dac_retry_action),
                            containerColor = colors.brandPrimary.copy(alpha = if (colors.isDark) 0.24f else 0.14f),
                            contentColor = colors.brandPrimary,
                            modifier = Modifier.testTag("settings_usb_retry_chip"),
                        )
                    }
                }
            },
            onClick = if (canRetry) audioActions.onRetryUsbDeviceConnection else null,
        )

        val pickerTitle = stringResource(R.string.usb_dac_device_picker_title)
        val openPicker = {
            audioActions.onRefreshUsbDevices()
            showDevicePicker = true
        }
        WeiloMochiListRow(
            title = pickerTitle,
            value = selectedDeviceName,
            chevron = true,
            onClick = openPicker,
            modifier = Modifier
                .testTag("settings_usb_device_picker")
                .automationTarget(
                    id = SettingsAutomationContributor.TARGET_USB_DEVICE_PICKER,
                    type = AutomationTargetType.BUTTON,
                    label = pickerTitle,
                    value = selectedDeviceName,
                    onClick = openPicker,
                ),
        )

        val releaseTitle = stringResource(R.string.usb_dac_release_action)
        val releaseClick = { audioActions.onReleaseUsbDevice(false) }
        WeiloMochiListRow(
            title = releaseTitle,
            subtitle = stringResource(R.string.usb_dac_release_subtitle),
            enabled = canRelease,
            onClick = if (canRelease) releaseClick else null,
            modifier = Modifier
                .testTag("settings_usb_release_device")
                .automationTarget(
                    id = SettingsAutomationContributor.TARGET_USB_RELEASE,
                    type = AutomationTargetType.BUTTON,
                    label = releaseTitle,
                    enabled = canRelease,
                    onClick = releaseClick,
                ),
        )
    }

    val dsdTitle = stringResource(R.string.hifi_dsd_output_mode_title)
    val dsdPoints = remember(context) {
        listOf(
            context.getString(R.string.model_dsd_output_auto) to context.getString(R.string.usb_dsd_mode_auto_desc),
            context.getString(R.string.model_dsd_output_prefer_native) to context.getString(R.string.usb_dsd_mode_native_desc),
            context.getString(R.string.model_dsd_output_prefer_dop) to context.getString(R.string.usb_dsd_mode_dop_desc),
            context.getString(R.string.model_dsd_output_always_pcm) to context.getString(R.string.usb_dsd_mode_pcm_desc),
        )
    }

    WeiloMochiListSection(header = stringResource(R.string.usb_dsd_section_title)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            SettingsLiquidOptionMenuRow(
                title = dsdTitle,
                options = DsdOutputMode.entries,
                current = settings.dsdOutputMode,
                label = { context.getString(it.labelRes()) },
                onSelect = audioActions.onUpdateDsdOutputMode,
                rowTestTag = "settings_dsd_output_mode",
                triggerTestTag = "settings_dsd_output_mode_trigger",
                optionTestTag = { "settings_dsd_output_mode_${it.wireKey}" },
                anchorId = "settings_dsd_output_mode",
                modifier = Modifier
                    .weight(1f)
                    .automationTarget(
                        id = SettingsAutomationContributor.TARGET_DSD_MODE,
                        type = AutomationTargetType.BUTTON,
                        label = dsdTitle,
                        value = settings.dsdOutputMode.wireKey,
                    ),
            )
            AudiophileTermPopoverButton(
                title = dsdTitle,
                summary = stringResource(R.string.settings_audio_dsd_summary),
                points = dsdPoints,
                testTag = "settings_dsd_output_mode_info",
            )
        }

        SettingsToggleRow(
            title = stringResource(R.string.usb_pause_on_direct_fail_title),
            subtitle = stringResource(R.string.usb_pause_on_direct_fail_subtitle),
            checked = settings.pauseOnDirectOutputFailure,
            testTag = "settings_pause_on_direct_fail",
            automationTargetId = SettingsAutomationContributor.TARGET_PAUSE_ON_DIRECT_FAIL,
            onCheckedChange = audioActions.onSetPauseOnDirectOutputFailure,
        )
    }

    WeiloMochiDialog(
        visible = showVolumeWarning,
        title = stringResource(R.string.usb_volume_warning_title),
        onDismissRequest = {
            showVolumeWarning = false
            pendingEnableExclusive = false
        },
        actions = listOf(
            weiloDialogAction(
                label = stringResource(R.string.usb_dac_cancel_action),
                role = MochiDialogActionRole.Cancel,
            ) {
                showVolumeWarning = false
                pendingEnableExclusive = false
            },
            weiloDialogAction(
                label = stringResource(R.string.usb_volume_warning_confirm),
                role = MochiDialogActionRole.Default,
            ) {
                showVolumeWarning = false
                audioActions.onAcknowledgeUsbVolumeWarning()
                if (pendingEnableExclusive) {
                    pendingEnableExclusive = false
                    audioActions.onSetUsbExclusiveEnabled(true)
                }
            },
        ),
    ) {
        Text(
            text = stringResource(R.string.usb_volume_warning_body),
            style = MochiTheme.textStyles.footnote,
            color = colors.labelSecondary,
        )
    }

    UsbDevicePickerDialog(
        visible = showDevicePicker,
        devices = usbState.attachedDevices,
        selectedDeviceKey = settings.selectedUsbDeviceKey,
        onRefresh = audioActions.onRefreshUsbDevices,
        onSelectAndConnect = { key ->
            showDevicePicker = false
            if (!usbState.volumeWarningAcknowledged) {
                audioActions.onAcknowledgeUsbVolumeWarning()
            }
            audioActions.onSelectAndConnectUsbDevice(key)
        },
        onDismiss = { showDevicePicker = false },
    )
}

@Composable
private fun UsbDevicePickerDialog(
    visible: Boolean,
    devices: List<UsbDeviceSummary>,
    selectedDeviceKey: String?,
    onRefresh: () -> Unit,
    onSelectAndConnect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = AmTheme.colors
    WeiloMochiDialog(
        visible = visible,
        title = stringResource(R.string.usb_dac_picker_dialog_title),
        onDismissRequest = onDismiss,
        actions = listOf(
            weiloDialogAction(
                label = stringResource(R.string.usb_dac_refresh_action),
                role = MochiDialogActionRole.Default,
                dismissOnClick = false,
                onClick = onRefresh,
            ),
            weiloDialogAction(
                label = stringResource(R.string.usb_dac_cancel_action),
                role = MochiDialogActionRole.Cancel,
                onClick = onDismiss,
            ),
        ),
    ) {
        if (devices.isEmpty()) {
            Text(
                text = stringResource(R.string.usb_dac_picker_empty_body),
                style = MochiTheme.textStyles.footnote,
                color = colors.labelSecondary,
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                devices.forEach { dev ->
                    val capLabel = when {
                        dev.supportsNativeDsd -> stringResource(R.string.usb_dac_capability_native_dsd)
                        dev.supportsVerifiedDop -> stringResource(R.string.usb_dac_capability_verified_dop)
                        else -> stringResource(R.string.usb_dac_capability_pcm_only)
                    }
                    WeiloMochiListRow(
                        title = dev.displayName,
                        subtitle = capLabel,
                        value = if (dev.deviceKey == selectedDeviceKey) stringResource(R.string.usb_state_connected) else stringResource(R.string.usb_dac_connect_action),
                        onClick = { onSelectAndConnect(dev.deviceKey) },
                        modifier = Modifier.testTag("usb_picker_device_${dev.deviceKey}"),
                    )
                }
            }
        }
    }
}

private fun usbStatusChipColors(
    state: UsbExclusiveConnectionState,
    isDark: Boolean,
): Pair<Color, Color> = when (state) {
    UsbExclusiveConnectionState.PLAYING,
    UsbExclusiveConnectionState.CONNECTED,
    UsbExclusiveConnectionState.AUTHORIZED,
    -> Color(0xFF34C759).copy(alpha = if (isDark) 0.22f else 0.14f) to Color(0xFF30D158)

    UsbExclusiveConnectionState.BUSY_BY_OTHER_APP,
    UsbExclusiveConnectionState.PERMISSION_REQUIRED,
    -> Color(0xFFFF9F0A).copy(alpha = if (isDark) 0.22f else 0.14f) to Color(0xFFFF9F0A)

    UsbExclusiveConnectionState.ERROR,
    -> Color(0xFFFF453A).copy(alpha = if (isDark) 0.22f else 0.14f) to Color(0xFFFF453A)

    UsbExclusiveConnectionState.DISABLED,
    UsbExclusiveConnectionState.RELEASED,
    -> Color(0xFF8E8E93).copy(alpha = if (isDark) 0.22f else 0.14f) to Color(0xFF8E8E93)
}
