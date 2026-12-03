package com.amplayer.navidrome.ui.player

import android.media.AudioDeviceInfo
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.playback.PlaybackAudioOutput
import com.amplayer.navidrome.core.playback.PlaybackAudioTelemetry
import com.amplayer.navidrome.core.playback.PlaybackOutputDevice
import com.amplayer.navidrome.core.playback.PlaybackPcmChanges
import com.amplayer.navidrome.core.playback.PlaybackUiState
import kotlinx.coroutines.flow.Flow

internal data class SignalPathText(
    @field:StringRes val resource: Int = 0,
    val literal: String = "",
    val args: List<Any> = emptyList(),
) {
    @Composable fun resolve(): String = if (resource == 0) literal else stringResource(resource, *args.toTypedArray())
}

internal typealias SignalPathRow = Pair<Int, SignalPathText>
internal infix fun Int.row(value: String): SignalPathRow = this to SignalPathText(literal = value)
internal fun Int.localized(@StringRes resource: Int, vararg args: Any): SignalPathRow =
    this to SignalPathText(resource = resource, args = args.toList())

/** Kept inside the dialog composition so dismissing it removes the AudioTrack routing listener. */
@Composable
internal fun rememberSignalPathDevice(devices: Flow<PlaybackOutputDevice?>): PlaybackOutputDevice? {
    val device by devices.collectAsStateWithLifecycle(initialValue = null)
    return device
}

internal fun PlaybackUiState.currentAudioTelemetry(): PlaybackAudioTelemetry? =
    audioTelemetry?.takeIf { it.queueItemId == queueSnapshot.currentItem?.queueItemId }

internal fun signalPathProcessingRows(
    state: PlaybackUiState,
    appliedGainDb: Double?,
    changes: PlaybackPcmChanges,
): List<SignalPathRow> = buildList {
    add(R.string.signal_direct.localized(if (state.directBypass) R.string.signal_enabled else R.string.signal_disabled))
    if (!state.directBypass) {
        appliedGainDb?.let { add(R.string.signal_gain_applied row formatGain(it)) }
        if (state.eqState.isEnabled && state.eqState.isHardwareAttached && !state.eqState.isBypassed) {
            add(R.string.signal_eq.localized(R.string.signal_enabled))
        }
        if (state.playbackSpeed != 1f) add(R.string.signal_speed row "${state.playbackSpeed}×")
    }
    val resampling = when (changes.sampleRateChanged) {
        true -> R.string.signal_rate_changed
        false -> R.string.signal_rate_same
        null -> R.string.signal_unobserved
    }
    add(R.string.signal_resampling.localized(resampling))
}

internal fun signalPathOutputRows(output: PlaybackAudioOutput?, changes: PlaybackPcmChanges): List<SignalPathRow> = buildList {
    if (output == null) {
        add(R.string.signal_write_format.localized(R.string.signal_unobserved))
    } else {
        output.pcmEncoding?.let { add(R.string.signal_write_format row it.label) }
            ?: add(R.string.signal_write_format.localized(R.string.signal_non_pcm))
        output.sampleRateHz?.let { add(R.string.signal_sample_rate row "$it Hz") }
        output.channelCount?.let { add(R.string.signal_channels row it.toString()) }
        if (changes.precisionReduced == true) add(R.string.signal_precision.localized(R.string.signal_precision_reduced))
        if (changes.channelsReduced == true) add(R.string.signal_channels_change.localized(R.string.signal_channels_reduced))
    }
}

internal fun signalPathRouteRows(device: PlaybackOutputDevice?): List<SignalPathRow> = buildList {
    val route = when (device?.type) {
        null -> R.string.signal_unobserved
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE -> R.string.signal_speaker
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> R.string.signal_earpiece
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_LINE_ANALOG, AudioDeviceInfo.TYPE_AUX_LINE -> R.string.signal_wired
        AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_USB_ACCESSORY -> R.string.signal_usb
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER,
        AudioDeviceInfo.TYPE_BLE_BROADCAST, AudioDeviceInfo.TYPE_HEARING_AID -> R.string.signal_bluetooth
        AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_HDMI_ARC,
        AudioDeviceInfo.TYPE_HDMI_EARC -> R.string.signal_hdmi
        else -> R.string.signal_other_device
    }
    add(R.string.signal_device.localized(route))
    device?.productName?.let { add(R.string.signal_device_name row it) }
    if (route == R.string.signal_bluetooth) {
        // Public Android APIs expose codec capabilities, but no active negotiated codec for this route.
        add(R.string.signal_bt_codec.localized(R.string.signal_system_unavailable))
    }
    add(R.string.signal_hardware_format.localized(R.string.signal_system_unavailable))
}
