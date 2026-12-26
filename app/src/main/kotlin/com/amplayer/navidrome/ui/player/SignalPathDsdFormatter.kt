package com.amplayer.navidrome.ui.player

import androidx.compose.runtime.Immutable
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.model.AudioDeviceCategory
import com.amplayer.navidrome.core.model.DitherMode
import com.amplayer.navidrome.core.model.DsdDeliveryMode
import com.amplayer.navidrome.core.model.DsdOutputMode
import com.amplayer.navidrome.core.model.MixerNegotiationStatus
import com.amplayer.navidrome.core.model.OutputBackendKind
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.UsbExclusiveConnectionState
import com.amplayer.navidrome.core.playback.PlaybackAudioOutput
import com.amplayer.navidrome.core.playback.PlaybackAudioTelemetry
import com.amplayer.navidrome.core.playback.PlaybackOutputDevice
import com.amplayer.navidrome.core.playback.PlaybackPcmEncoding
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.playback.media.probe.AudioCodec
import java.util.Locale
import kotlin.math.abs

@Immutable
internal data class DsdSignalPathSummary(
    val deliveryMode: DsdDeliveryMode,
    val sourceFormat: SignalPathText,
    val processing: SignalPathText,
    val outputBackend: SignalPathText,
    val downstreamStatus: SignalPathText,
    val downstreamMixerUnknown: Boolean,
    val fallbackReason: SignalPathText?,
    val fallbackReasonCode: String?,
    val isServerTranscoded: Boolean,
    val downmixedFromChannels: Int?,
    val isUsbExclusive: Boolean = false,
    val showUsbQuickActions: Boolean = false,
    val currentDsdOutputMode: DsdOutputMode = DsdOutputMode.AUTO,
)

internal fun formatDsdChannelLayoutShort(channelCount: Int): String = when (channelCount) {
    1 -> "1.0"
    2 -> "2.0"
    3 -> "3.0"
    4 -> "4.0"
    5 -> "5.0"
    6 -> "5.1"
    else -> "${channelCount}ch"
}

/**
 * Formats a DSD source descriptor preserving exact 44.1 kHz (`2.8224 / 5.6448 / 11.2896 /
 * 22.5792 MHz`) and 48 kHz (`3.072 / 6.144 / 12.288 / 24.576 MHz`) family rates.
 */
internal fun formatDsdSourceSpec(
    sampleRateHz: Int?,
    bitDepth: Int? = 1,
    channelCount: Int? = null,
    fallbackLabel: String? = null,
): String {
    val tier = sampleRateHz?.let(::resolveDsdTierLabel)
    val rateMhz = sampleRateHz?.takeIf { it >= 1_000_000 }?.let { hz ->
        val formatted = String.format(Locale.ROOT, "%.4f", hz / 1_000_000.0)
            .trimEnd('0')
            .trimEnd('.')
        "$formatted MHz"
    } ?: sampleRateHz?.takeIf { it > 0 }?.let { "$it Hz" }
    val depthLabel = "${(bitDepth?.takeIf { it > 0 } ?: 1)}-bit"
    val chLabel = channelCount?.takeIf { it > 2 }?.let(::formatDsdChannelLayoutShort)
    val parts = buildList {
        when {
            tier != null -> add(tier)
            !fallbackLabel.isNullOrBlank() -> add(fallbackLabel.trim().uppercase(Locale.ROOT))
            else -> add("DSD")
        }
        rateMhz?.let(::add)
        add(depthLabel)
        chLabel?.let(::add)
    }
    return parts.joinToString(" · ")
}

internal fun resolveDsdTierLabel(sampleRateHz: Int): String? = when (sampleRateHz) {
    in 2_800_000..3_100_000 -> "DSD64"
    in 5_600_000..6_200_000 -> "DSD128"
    in 11_200_000..12_400_000 -> "DSD256"
    in 22_400_000..24_800_000 -> "DSD512"
    in 44_800_000..49_600_000 -> "DSD1024"
    else -> null
}

/**
 * Resolves the 3-stage DSD Signal Path summary (`Source Format`, `Processing / Conversion`,
 * `Output Backend`) strictly scoped to the active track so stale telemetry from an earlier track
 * or route never leaks across transitions. Returns `null` for non-DSD tracks.
 */
internal fun resolveDsdSignalPathSummary(
    song: Song?,
    playbackState: PlaybackUiState,
    device: PlaybackOutputDevice?,
    telemetry: PlaybackAudioTelemetry?,
    output: PlaybackAudioOutput?,
): DsdSignalPathSummary? {
    val currentItemId = playbackState.queueSnapshot.currentItem?.queueItemId
    val scopedTelemetry = telemetry?.takeIf { currentItemId == null || it.queueItemId == currentItemId }
    val suffix = song?.suffix?.trim()?.lowercase(Locale.ROOT)?.removePrefix(".")
    val pluginSource = scopedTelemetry?.pluginSourceFormat?.trim()?.takeIf { it.isNotEmpty() }
    val isPluginDsdSource = pluginSource != null && (
        pluginSource.contains("dsd", ignoreCase = true) ||
            pluginSource.equals("dsf", ignoreCase = true) ||
            pluginSource.equals("dff", ignoreCase = true)
        )
    val isDsdTrack = scopedTelemetry?.dsdDeliveryMode == DsdDeliveryMode.DSD_TO_PCM ||
        scopedTelemetry?.dsdDeliveryMode == DsdDeliveryMode.DOP ||
        scopedTelemetry?.dsdDeliveryMode == DsdDeliveryMode.NATIVE_DSD ||
        song?.isDsdAudio == true ||
        suffix == "dsf" ||
        suffix == "dff" ||
        isPluginDsdSource
    if (!isDsdTrack) return null

    val deliveryMode = scopedTelemetry?.dsdDeliveryMode ?: DsdDeliveryMode.NONE
    val isServerTranscoded = scopedTelemetry?.isSourceOriginal == false && deliveryMode == DsdDeliveryMode.NONE

    val sourceRateHz = scopedTelemetry?.input?.sampleRateHz?.takeIf { it >= 2_000_000 }
        ?: song?.samplingRateHz?.takeIf { it >= 2_000_000 }
    val sourceChannels = scopedTelemetry?.input?.channelCount?.takeIf { it > 0 && !isServerTranscoded }
        ?: song?.channelCount?.takeIf { it > 0 }
    val sourceSpecLiteral = formatDsdSourceSpec(
        sampleRateHz = sourceRateHz,
        bitDepth = 1,
        channelCount = sourceChannels,
        fallbackLabel = pluginSource ?: suffix,
    )
    val sourceFormat = if (isServerTranscoded) {
        SignalPathText(resource = R.string.signal_dsd_source_transcoded_note, args = listOf(sourceSpecLiteral))
    } else {
        SignalPathText(literal = sourceSpecLiteral)
    }

    val effectivePcm = output ?: scopedTelemetry?.decodedPcm
    val isDownmixed = !isServerTranscoded && (
        scopedTelemetry?.dsdDownmixedToStereo == true ||
            ((sourceChannels ?: 0) > 2 && (effectivePcm?.channelCount == 2 || scopedTelemetry?.decodedPcm?.channelCount == 2))
        )
    val downmixedFromChannels = if (isDownmixed) sourceChannels ?: 6 else null

    val processing = when {
        isServerTranscoded -> {
            val rxSpec = formatReceivedTranscodeSpec(scopedTelemetry?.input?.mimeType, effectivePcm, scopedTelemetry?.input?.sampleRateHz)
            SignalPathText(resource = R.string.signal_dsd_processing_server_transcoded, args = listOf(rxSpec))
        }
        deliveryMode == DsdDeliveryMode.NATIVE_DSD -> {
            val rateSpec = sourceRateHz?.let(::resolveDsdTierLabel) ?: "DSD"
            SignalPathText(resource = R.string.signal_dsd_processing_native, args = listOf(rateSpec))
        }
        deliveryMode == DsdDeliveryMode.DOP -> {
            val dopCarrier = effectivePcm ?: scopedTelemetry?.negotiatedSampleRateHz?.let { rate ->
                PlaybackAudioOutput(rate, sourceChannels ?: 2, scopedTelemetry.negotiatedPcmEncoding ?: PlaybackPcmEncoding.PCM_24_BIT)
            }
            if (dopCarrier != null) {
                SignalPathText(resource = R.string.signal_dsd_processing_dop, args = listOf(formatPcmStageSpec(dopCarrier)))
            } else {
                SignalPathText(resource = R.string.signal_dsd_delivery_dop)
            }
        }
        effectivePcm != null -> {
            val pcmSpec = formatPcmStageSpec(effectivePcm)
            if (downmixedFromChannels != null) {
                SignalPathText(
                    resource = R.string.signal_dsd_processing_pcm_downmix,
                    args = listOf(pcmSpec, formatDsdChannelLayoutShort(downmixedFromChannels)),
                )
            } else {
                SignalPathText(resource = R.string.signal_dsd_processing_pcm, args = listOf(pcmSpec))
            }
        }
        else -> SignalPathText(resource = R.string.signal_dsd_processing_pending)
    }

    val mixerStatus = device?.mixerStatus?.takeUnless {
        it == MixerNegotiationStatus.NOT_APPLICABLE && scopedTelemetry?.mixerStatus != null
    } ?: scopedTelemetry?.mixerStatus
    val backendKind = device?.backendKind ?: scopedTelemetry?.backendKind
    val isUsbExclusive = backendKind == OutputBackendKind.USB_EXCLUSIVE || scopedTelemetry?.usbExclusiveActive == true
    val isBitPerfect = mixerStatus == MixerNegotiationStatus.BIT_PERFECT_ACTIVE ||
        (isUsbExclusive && (deliveryMode == DsdDeliveryMode.NATIVE_DSD || deliveryMode == DsdDeliveryMode.DOP || scopedTelemetry?.usbBitPerfect == true))

    val outputBackendRes = when {
        isUsbExclusive && deliveryMode == DsdDeliveryMode.NATIVE_DSD -> R.string.signal_dsd_backend_usb_native
        isUsbExclusive && deliveryMode == DsdDeliveryMode.DOP -> R.string.signal_dsd_backend_usb_dop
        isUsbExclusive -> R.string.signal_dsd_backend_usb_pcm
        isBitPerfect -> R.string.signal_dsd_backend_system_bit_perfect
        backendKind == OutputBackendKind.AAUDIO_MMAP_EXCLUSIVE -> R.string.signal_dsd_backend_system_aaudio_exclusive
        backendKind == OutputBackendKind.AAUDIO_MMAP_SHARED ||
            backendKind == OutputBackendKind.AAUDIO_LEGACY_LOW_LATENCY -> R.string.signal_dsd_backend_system_aaudio
        backendKind == OutputBackendKind.AUDIOTRACK -> R.string.signal_dsd_backend_system_audiotrack
        else -> R.string.signal_dsd_backend_system_default
    }

    val usbDopLockUnknown = isUsbExclusive && deliveryMode == DsdDeliveryMode.DOP && scopedTelemetry?.usbDacLockStatusKnown != true
    val downstreamMixerUnknown = !isBitPerfect || usbDopLockUnknown
    val downstreamStatusRes = when {
        isUsbExclusive && deliveryMode == DsdDeliveryMode.NATIVE_DSD -> R.string.signal_dsd_downstream_usb_native
        usbDopLockUnknown -> R.string.signal_dsd_downstream_usb_dop_unknown
        isUsbExclusive && scopedTelemetry?.usbBitPerfect == true -> R.string.signal_dsd_downstream_usb_pcm_bitperfect
        isUsbExclusive -> R.string.signal_dsd_downstream_usb_pcm
        deliveryMode == DsdDeliveryMode.DOP -> R.string.signal_dsd_downstream_dop_unknown_lock
        isBitPerfect -> R.string.signal_dsd_downstream_bit_perfect
        else -> R.string.signal_dsd_downstream_unknown
    }

    val (reasonCode, reasonText) = resolveDsdConversionReason(
        deliveryMode = deliveryMode,
        isServerTranscoded = isServerTranscoded,
        downmixedFromChannels = downmixedFromChannels,
        playbackState = playbackState,
        device = device,
        telemetry = scopedTelemetry,
        isBitPerfect = isBitPerfect,
        isUsbExclusive = isUsbExclusive,
    )
    val showUsbActions = isUsbExclusive || playbackState.usbExclusiveEnabled ||
        playbackState.usbExclusiveState == UsbExclusiveConnectionState.BUSY_BY_OTHER_APP ||
        playbackState.usbExclusiveState == UsbExclusiveConnectionState.PERMISSION_REQUIRED ||
        playbackState.usbExclusiveState == UsbExclusiveConnectionState.ERROR

    return DsdSignalPathSummary(
        deliveryMode = deliveryMode,
        sourceFormat = sourceFormat,
        processing = processing,
        outputBackend = SignalPathText(resource = outputBackendRes),
        downstreamStatus = SignalPathText(resource = downstreamStatusRes),
        downstreamMixerUnknown = downstreamMixerUnknown,
        fallbackReason = reasonText,
        fallbackReasonCode = reasonCode,
        isServerTranscoded = isServerTranscoded,
        downmixedFromChannels = downmixedFromChannels,
        isUsbExclusive = isUsbExclusive,
        showUsbQuickActions = showUsbActions,
        currentDsdOutputMode = playbackState.dsdOutputMode,
    )
}

private fun resolveDsdConversionReason(
    deliveryMode: DsdDeliveryMode,
    isServerTranscoded: Boolean,
    downmixedFromChannels: Int?,
    playbackState: PlaybackUiState,
    device: PlaybackOutputDevice?,
    telemetry: PlaybackAudioTelemetry?,
    isBitPerfect: Boolean,
    isUsbExclusive: Boolean = false,
): Pair<String?, SignalPathText?> {
    if (isServerTranscoded) {
        return "server_transcoded" to SignalPathText(resource = R.string.signal_dsd_reason_server_transcoded)
    }
    if (deliveryMode == DsdDeliveryMode.NATIVE_DSD) {
        return null to null
    }
    if (deliveryMode == DsdDeliveryMode.DOP) {
        return if (isUsbExclusive && telemetry?.usbDacLockStatusKnown != true) {
            "dop_dac_lock_unknown" to SignalPathText(resource = R.string.signal_dsd_reason_usb_dop_sent_unknown)
        } else {
            "dop_dac_lock_unknown" to SignalPathText(resource = R.string.signal_dsd_reason_dop_unverified_lock)
        }
    }
    if (playbackState.usbExclusiveState == UsbExclusiveConnectionState.BUSY_BY_OTHER_APP) {
        return "usb_interface_busy" to SignalPathText(resource = R.string.signal_dsd_reason_usb_busy)
    }
    val rawReason = telemetry?.dsdConversionReason
        ?: telemetry?.dopFallbackReason
        ?: device?.dopFallbackReason?.takeIf { deliveryMode == DsdDeliveryMode.DSD_TO_PCM }
        ?: playbackState.usbFallbackReason
    if (downmixedFromChannels != null || rawReason == "multichannel_downmix_to_stereo") {
        val layout = formatDsdChannelLayoutShort(downmixedFromChannels ?: telemetry?.input?.channelCount ?: 6)
        return "multichannel_downmix" to SignalPathText(
            resource = R.string.signal_dsd_reason_multichannel_downmix,
            args = listOf(layout),
        )
    }
    if (!rawReason.isNullOrBlank()) {
        when {
            rawReason.contains("unverified for DoP", ignoreCase = true) ||
                rawReason.contains("dac_unverified_for_dop", ignoreCase = true) ->
                return "dac_unverified_for_dop" to SignalPathText(resource = R.string.signal_dsd_reason_dac_unverified_dop)
            rawReason.contains("interface busy", ignoreCase = true) ||
                rawReason.contains("usb_interface_busy", ignoreCase = true) ->
                return "usb_interface_busy" to SignalPathText(resource = R.string.signal_dsd_reason_usb_busy)
            rawReason.contains("EQ enabled", ignoreCase = true) ||
                rawReason.contains("eq_or_dsp_enabled", ignoreCase = true) ->
                return "eq_dsp_active" to SignalPathText(resource = R.string.signal_dsd_reason_usb_eq_pcm)
            rawReason.contains("Source does not allow", ignoreCase = true) ||
                rawReason.contains("source_not_bit_perfect", ignoreCase = true) ->
                return "source_not_bit_perfect" to SignalPathText(resource = R.string.signal_dsd_reason_usb_source_restricted)
            rawReason.contains("Device does not support", ignoreCase = true) -> {
                val missingRate = rawReason.substringAfter("Device does not support", "").trim().ifEmpty { "352.8 kHz" }
                return "dac_rate_unsupported" to SignalPathText(
                    resource = R.string.signal_dsd_reason_usb_rate_unsupported,
                    args = listOf(missingRate),
                )
            }
            rawReason.contains("Direct bypass", ignoreCase = true) ->
                return "direct_bypass_off" to SignalPathText(resource = R.string.signal_dsd_reason_direct_bypass_off)
            rawReason.contains("speed", ignoreCase = true) ->
                return "playback_speed" to SignalPathText(resource = R.string.signal_dsd_reason_speed)
            rawReason.contains("volume", ignoreCase = true) ->
                return "software_volume" to SignalPathText(resource = R.string.signal_dsd_reason_volume)
            rawReason.contains("24-bit", ignoreCase = true) ->
                return "dac_depth_unsupported" to SignalPathText(resource = R.string.signal_dsd_reason_dac_depth_unsupported)
            rawReason.contains("does not report", ignoreCase = true) ||
                rawReason.contains("below minimum", ignoreCase = true) ||
                rawReason.contains("rate", ignoreCase = true) ->
                return "dac_rate_unsupported" to SignalPathText(resource = R.string.signal_dsd_reason_dac_rate_unsupported)
            rawReason.contains("Bit-Perfect mixer", ignoreCase = true) ->
                return "system_mixer" to SignalPathText(resource = R.string.signal_dsd_reason_system_mixer)
        }
    }

    val dsp = playbackState.dspSettings
    val hasActiveDsp = !playbackState.directBypass && (
        (dsp.parametricEq.enabled && dsp.parametricEq.bands.isNotEmpty()) ||
            (playbackState.eqState.isEnabled && playbackState.eqState.isHardwareAttached && !playbackState.eqState.isBypassed) ||
            dsp.crossfeed > 0.001f ||
            abs(dsp.balance) > 0.001f ||
            dsp.mono ||
            dsp.limiter.enabled ||
            dsp.dither == DitherMode.TPDF
        )
    if (hasActiveDsp) {
        return "eq_dsp_active" to SignalPathText(resource = R.string.signal_dsd_reason_eq_dsp)
    }
    if (abs(playbackState.playbackSpeed - 1.0f) > 1e-4f) {
        return "playback_speed" to SignalPathText(resource = R.string.signal_dsd_reason_speed)
    }
    when (device?.category) {
        AudioDeviceCategory.BLUETOOTH ->
            return "bluetooth_output" to SignalPathText(resource = R.string.signal_dsd_reason_bluetooth)
        AudioDeviceCategory.SPEAKER ->
            return "speaker_output" to SignalPathText(resource = R.string.signal_dsd_reason_speaker)
        AudioDeviceCategory.WIRED ->
            return "wired_output" to SignalPathText(resource = R.string.signal_dsd_reason_wired)
        else -> Unit
    }
    if (!playbackState.directBypass) {
        return "direct_bypass_off" to SignalPathText(resource = R.string.signal_dsd_reason_direct_bypass_off)
    }
    if (!isBitPerfect) {
        return "system_mixer" to SignalPathText(resource = R.string.signal_dsd_reason_system_mixer)
    }
    return "pcm_mode" to SignalPathText(resource = R.string.signal_dsd_reason_pcm_mode)
}

private fun formatPcmStageSpec(output: PlaybackAudioOutput): String {
    val rate = output.sampleRateHz?.takeIf { it > 0 }?.let(::formatCompactKhz)
    val depth = output.pcmEncoding?.let(::formatCompactBitDepth)
    return listOfNotNull(rate, depth).ifEmpty { listOf("PCM") }.joinToString(" · ")
}

private fun formatReceivedTranscodeSpec(
    mimeType: String?,
    output: PlaybackAudioOutput?,
    inputRateHz: Int?,
): String {
    val codec = AudioCodec.fromMimeType(mimeType).takeUnless { it == AudioCodec.UNKNOWN }?.name
        ?: mimeType?.substringAfter('/')?.uppercase(Locale.ROOT)
        ?: "PCM"
    val rate = (output?.sampleRateHz ?: inputRateHz)?.takeIf { it > 0 }?.let(::formatCompactKhz)
    return listOfNotNull(codec, rate).joinToString(" · ")
}

private fun formatCompactKhz(sampleRateHz: Int): String = if (sampleRateHz >= 1_000) {
    if (sampleRateHz % 1_000 == 0) {
        "${sampleRateHz / 1_000} kHz"
    } else {
        val trimmed = String.format(Locale.ROOT, "%.2f", sampleRateHz / 1_000.0)
            .trimEnd('0')
            .trimEnd('.')
        "$trimmed kHz"
    }
} else {
    "$sampleRateHz Hz"
}

private fun formatCompactBitDepth(encoding: PlaybackPcmEncoding): String = when (encoding) {
    PlaybackPcmEncoding.PCM_8_BIT -> "8-bit"
    PlaybackPcmEncoding.PCM_16_BIT, PlaybackPcmEncoding.PCM_16_BIT_BIG_ENDIAN -> "16-bit"
    PlaybackPcmEncoding.PCM_24_BIT, PlaybackPcmEncoding.PCM_24_BIT_BIG_ENDIAN -> "24-bit"
    PlaybackPcmEncoding.PCM_32_BIT, PlaybackPcmEncoding.PCM_32_BIT_BIG_ENDIAN -> "32-bit"
    PlaybackPcmEncoding.PCM_FLOAT, PlaybackPcmEncoding.PCM_FLOAT_BIG_ENDIAN -> "32-bit float"
    PlaybackPcmEncoding.PCM_DOUBLE, PlaybackPcmEncoding.PCM_DOUBLE_BIG_ENDIAN -> "64-bit float"
}
