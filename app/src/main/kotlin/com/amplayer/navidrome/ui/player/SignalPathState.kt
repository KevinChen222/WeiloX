package com.amplayer.navidrome.ui.player

import android.media.AudioDeviceInfo
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.model.AudioDeviceCategory
import com.amplayer.navidrome.core.model.DitherMode
import com.amplayer.navidrome.core.model.DsdDeliveryMode
import com.amplayer.navidrome.core.model.MixerNegotiationStatus
import com.amplayer.navidrome.core.model.OutputBackendKind
import com.amplayer.navidrome.core.playback.PlaybackAudioOutput
import com.amplayer.navidrome.core.playback.PlaybackAudioTelemetry
import com.amplayer.navidrome.core.playback.PlaybackOutputDevice
import com.amplayer.navidrome.core.playback.PlaybackPcmChanges
import com.amplayer.navidrome.core.playback.PlaybackPcmEncoding
import com.amplayer.navidrome.core.playback.PlaybackUiState
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.Flow

@Immutable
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
    if (state.directBypass) {
        add(R.string.signal_dsp_status.localized(R.string.signal_direct_bypassed_all))
    } else {
        appliedGainDb?.let { add(R.string.signal_gain_applied row formatGain(it)) }
        val dsp = state.dspSettings
        if (dsp.parametricEq.enabled && dsp.parametricEq.bands.isNotEmpty()) {
            add(R.string.signal_peq.localized(R.string.signal_peq_active_bands, dsp.parametricEq.bands.size))
        } else if (state.eqState.isEnabled && state.eqState.isHardwareAttached && !state.eqState.isBypassed) {
            add(R.string.signal_eq.localized(R.string.signal_enabled))
        }
        if (dsp.crossfeed > 0.001f) {
            add(R.string.signal_crossfeed row "${(dsp.crossfeed * 100f).roundToInt()}%")
        }
        if (abs(dsp.balance) > 0.001f) {
            add(R.string.signal_balance row HifiDspUiReducer.formatBalance(dsp.balance))
        }
        if (dsp.mono) {
            add(R.string.signal_mono.localized(R.string.signal_enabled))
        }
        if (dsp.limiter.enabled) {
            add(
                R.string.signal_limiter.localized(
                    R.string.signal_limiter_active_db,
                    dsp.limiter.thresholdDb,
                ),
            )
        }
        if (dsp.dither == DitherMode.TPDF) {
            add(R.string.signal_dither.localized(R.string.signal_enabled))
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

internal fun signalPathOutputRows(
    output: PlaybackAudioOutput?,
    changes: PlaybackPcmChanges,
    device: PlaybackOutputDevice? = null,
    telemetry: PlaybackAudioTelemetry? = null,
): List<SignalPathRow> = buildList {
    val backendKind = device?.backendKind ?: telemetry?.backendKind
    val backendRes = when (backendKind) {
        OutputBackendKind.USB_EXCLUSIVE -> R.string.signal_backend_usb_exclusive
        OutputBackendKind.AAUDIO_MMAP_EXCLUSIVE -> R.string.signal_backend_aaudio_mmap_exclusive
        OutputBackendKind.AAUDIO_MMAP_SHARED -> R.string.signal_backend_aaudio_mmap_shared
        OutputBackendKind.AAUDIO_LEGACY_LOW_LATENCY -> R.string.signal_backend_aaudio_low_latency
        OutputBackendKind.AUDIOTRACK -> R.string.signal_backend_audiotrack
        null -> null
    }
    if (backendRes != null) {
        add(R.string.signal_output_backend.localized(backendRes))
    }
    (device?.bufferCapacityFrames ?: telemetry?.bufferCapacityFrames)?.takeIf { it > 0 }?.let { frames ->
        add(R.string.signal_buffer_frames.localized(R.string.signal_buffer_frames_value, frames))
    }
    (device?.xRunCount ?: telemetry?.xRunCount)?.let { xruns ->
        add(R.string.signal_xrun_count row xruns.toString())
    }
    when (telemetry?.dsdDeliveryMode) {
        DsdDeliveryMode.DSD_TO_PCM -> {
            add(R.string.signal_dsd_delivery.localized(R.string.signal_dsd_delivery_pcm))
            if (telemetry.dsdDownmixedToStereo) {
                add(
                    R.string.signal_dsd_downmix_row.localized(
                        R.string.signal_dsd_downmix_value,
                        formatDsdChannelLayoutShort(telemetry.input?.channelCount ?: 6),
                    ),
                )
            }
            (telemetry.dopFallbackReason ?: device?.dopFallbackReason)
                ?.takeIf { it.isNotBlank() }
                ?.let { reason -> add(R.string.signal_dsd_dop_fallback row reason) }
        }
        DsdDeliveryMode.DOP ->
            add(R.string.signal_dsd_delivery.localized(R.string.signal_dsd_delivery_dop))
        DsdDeliveryMode.NATIVE_DSD ->
            add(R.string.signal_dsd_delivery.localized(R.string.signal_dsd_delivery_native))
        DsdDeliveryMode.NONE, null -> Unit
    }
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

internal fun signalPathRouteRows(
    device: PlaybackOutputDevice?,
    telemetry: PlaybackAudioTelemetry? = null,
): List<SignalPathRow> = buildList {
    val route = when (device?.type) {
        null -> when (device?.category) {
            null -> R.string.signal_unobserved
            AudioDeviceCategory.SPEAKER -> R.string.signal_speaker
            AudioDeviceCategory.WIRED -> R.string.signal_wired
            AudioDeviceCategory.USB_DAC -> R.string.signal_usb
            AudioDeviceCategory.BLUETOOTH -> R.string.signal_bluetooth
            AudioDeviceCategory.OTHER -> R.string.signal_other_device
        }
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
    if (route == R.string.signal_usb) {
        formatSupportedRates(device?.supportedSampleRatesHz.orEmpty())?.let { rates ->
            add(R.string.signal_dac_supported_rates row rates)
        }
        formatSupportedEncodings(device?.supportedPcmEncodings.orEmpty())?.let { depths ->
            add(R.string.signal_dac_supported_depths row depths)
        }
        val bitPerfectSupport = device?.supportsBitPerfectMixer ?: telemetry?.supportsBitPerfectMixer
        if (bitPerfectSupport != null) {
            add(
                R.string.signal_dac_bit_perfect_support.localized(
                    if (bitPerfectSupport) R.string.signal_dac_bit_perfect_yes else R.string.signal_dac_bit_perfect_no,
                ),
            )
        }
    }
    val mixerStatus = device?.mixerStatus?.takeUnless {
        it == MixerNegotiationStatus.NOT_APPLICABLE && telemetry?.mixerStatus != null
    } ?: telemetry?.mixerStatus
    mixerStatus?.let { status ->
        val mixerRes = when (status) {
            MixerNegotiationStatus.BIT_PERFECT_ACTIVE -> R.string.signal_mixer_bit_perfect
            MixerNegotiationStatus.NATIVE_RATE_MATCHED -> R.string.signal_mixer_native_rate
            MixerNegotiationStatus.DEFAULT_MIXER -> R.string.signal_mixer_default
            MixerNegotiationStatus.UNSUPPORTED_API,
            MixerNegotiationStatus.NOT_APPLICABLE,
            MixerNegotiationStatus.FAILED_FALLBACK,
            -> R.string.signal_mixer_unsupported
        }
        add(R.string.signal_mixer_negotiation.localized(mixerRes))
    }
    (device?.mixerDetail ?: telemetry?.mixerDetail)?.takeIf { it.isNotBlank() }?.let { detail ->
        add(R.string.signal_mixer_detail row detail)
    }
    if (route == R.string.signal_bluetooth) {
        val btCodec = (device?.bluetoothCodecLabel ?: telemetry?.bluetoothCodecLabel)?.takeIf { it.isNotBlank() }
        if (btCodec != null) {
            add(R.string.signal_bt_codec row btCodec)
        } else {
            add(R.string.signal_bt_codec.localized(R.string.signal_system_unavailable))
        }
    }
    val hwFormat = formatObservedHardwareFormat(
        hardwareSampleRateHz = device?.hardwareSampleRateHz ?: telemetry?.hardwareSampleRateHz,
        hardwarePcmEncoding = device?.hardwarePcmEncoding ?: telemetry?.hardwarePcmEncoding,
        negotiatedSampleRateHz = device?.negotiatedSampleRateHz ?: telemetry?.negotiatedSampleRateHz,
        negotiatedPcmEncoding = device?.negotiatedPcmEncoding ?: telemetry?.negotiatedPcmEncoding,
    )
    if (hwFormat != null) {
        add(R.string.signal_hardware_format row hwFormat)
    } else {
        add(R.string.signal_hardware_format.localized(R.string.signal_system_unavailable))
    }
}

private fun formatObservedHardwareFormat(
    hardwareSampleRateHz: Int?,
    hardwarePcmEncoding: PlaybackPcmEncoding?,
    negotiatedSampleRateHz: Int?,
    negotiatedPcmEncoding: PlaybackPcmEncoding?,
): String? {
    val rate = hardwareSampleRateHz?.takeIf { it > 0 } ?: negotiatedSampleRateHz?.takeIf { it > 0 }
    val encoding = hardwarePcmEncoding ?: negotiatedPcmEncoding
    if (rate == null && encoding == null) return null
    return listOfNotNull(rate?.let { "$it Hz" }, encoding?.label).joinToString(" · ")
}

internal fun formatSupportedRates(ratesHz: List<Int>): String? {
    val valid = ratesHz.filter { it > 0 }.distinct().sorted()
    if (valid.isEmpty()) return null
    val allKhz = valid.all { it >= 1_000 }
    if (!allKhz) return valid.joinToString(" / ") { "$it Hz" }
    val labels = valid.map { hz ->
        if (hz % 1_000 == 0) {
            (hz / 1_000).toString()
        } else {
            val tenths = hz / 100
            if (hz % 100 == 0) "${tenths / 10}.${tenths % 10}" else String.format(java.util.Locale.US, "%.2f", hz / 1000.0)
        }
    }
    return "${labels.joinToString(" / ")} kHz"
}

internal fun formatSupportedEncodings(encodings: List<PlaybackPcmEncoding>): String? {
    if (encodings.isEmpty()) return null
    val integerDepths = encodings
        .filter { !it.isFloatEncoding() }
        .map { it.bitDepth }
        .distinct()
        .sorted()
    val hasFloat = encodings.any { it.isFloatEncoding() }
    val parts = buildList {
        if (integerDepths.isNotEmpty()) {
            add("${integerDepths.joinToString(" / ")}-bit")
        }
        if (hasFloat) {
            add("Float")
        }
    }
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
}

internal enum class SignalPathTone {
    BIT_PERFECT,
    ENHANCED,
    WARNING,
    NEUTRAL,
}

@Immutable
internal data class SignalPathOverallStatus(
    val label: SignalPathText,
    val tone: SignalPathTone,
    val stageTones: List<SignalPathTone>,
    val stageStatusLabels: List<SignalPathText?>,
)

internal fun resolveSignalPathOverallStatus(
    mediaInfo: PlayerMediaInfo,
    playbackState: PlaybackUiState,
    appliedGainDb: Double?,
    output: PlaybackAudioOutput?,
    changes: PlaybackPcmChanges,
    device: PlaybackOutputDevice?,
    telemetry: PlaybackAudioTelemetry?,
    previewLabel: String = "Preview",
): SignalPathOverallStatus {
    val dsp = playbackState.dspSettings
    val hasActiveDsp = !playbackState.directBypass && (
        appliedGainDb != null ||
            (dsp.parametricEq.enabled && dsp.parametricEq.bands.isNotEmpty()) ||
            (playbackState.eqState.isEnabled &&
                playbackState.eqState.isHardwareAttached &&
                !playbackState.eqState.isBypassed) ||
            dsp.crossfeed > 0.001f ||
            abs(dsp.balance) > 0.001f ||
            dsp.mono ||
            dsp.limiter.enabled ||
            dsp.dither == DitherMode.TPDF ||
            playbackState.playbackSpeed != 1f
        )

    val isPreview = telemetry?.isPreview == true
    val sourceIsLossless = !isPreview && (
        mediaInfo.isSourceLossless ||
            mediaInfo.isLosslessBadge ||
            mediaInfo.sourceRows.any { (label, value) ->
                label == R.string.signal_source_quality && value.resource == R.string.signal_hi_res
            } || mediaInfo.badgeLabel.contains("Lossless", ignoreCase = true) ||
            mediaInfo.badgeLabel.contains("FLAC", ignoreCase = true) ||
            mediaInfo.badgeLabel.contains("ALAC", ignoreCase = true) ||
            mediaInfo.badgeLabel.contains("DSD", ignoreCase = true) ||
            mediaInfo.badgeLabel.contains("WAV", ignoreCase = true)
        )
    val sourceTone = when {
        isPreview -> SignalPathTone.WARNING
        sourceIsLossless -> SignalPathTone.BIT_PERFECT
        else -> SignalPathTone.NEUTRAL
    }
    val sourceStatus: SignalPathText? = resolveSignalPathSourceStatus(
        mediaInfo = mediaInfo,
        isPreview = isPreview,
        previewLabel = previewLabel,
    )

    val decoderTone = when {
        telemetry?.isSourceOriginal == false -> SignalPathTone.WARNING
        telemetry?.decoderMode != null -> SignalPathTone.BIT_PERFECT
        else -> SignalPathTone.NEUTRAL
    }
    val decoderStatus: SignalPathText? = when {
        telemetry?.isSourceOriginal == false -> SignalPathText(resource = R.string.signal_badge_transcoded_input)
        telemetry?.decoderMode != null -> SignalPathText(resource = R.string.signal_badge_original_decode)
        else -> null
    }

    val dspTone = when {
        changes.sampleRateChanged == true -> SignalPathTone.WARNING
        playbackState.directBypass -> SignalPathTone.BIT_PERFECT
        hasActiveDsp -> SignalPathTone.ENHANCED
        else -> SignalPathTone.NEUTRAL
    }
    val dspStatus: SignalPathText = when {
        changes.sampleRateChanged == true -> SignalPathText(resource = R.string.signal_badge_resampled)
        playbackState.directBypass -> SignalPathText(resource = R.string.signal_badge_direct_bypass)
        hasActiveDsp -> SignalPathText(resource = R.string.signal_badge_dsp_active)
        else -> SignalPathText(resource = R.string.signal_badge_lossless_pass)
    }

    val hasDopFallback = telemetry?.dsdDeliveryMode == DsdDeliveryMode.DSD_TO_PCM &&
        !(telemetry.dopFallbackReason ?: device?.dopFallbackReason).isNullOrBlank()
    val hasXruns = (device?.xRunCount ?: telemetry?.xRunCount ?: 0) > 0
    val backendKind = device?.backendKind ?: telemetry?.backendKind
    val outputTone = when {
        changes.precisionReduced == true || changes.channelsReduced == true || hasDopFallback || hasXruns ->
            SignalPathTone.WARNING
        telemetry?.dsdDeliveryMode == DsdDeliveryMode.NATIVE_DSD ||
            telemetry?.dsdDeliveryMode == DsdDeliveryMode.DOP ||
            (backendKind == OutputBackendKind.USB_EXCLUSIVE && telemetry?.usbBitPerfect != false) ||
            backendKind == OutputBackendKind.AAUDIO_MMAP_EXCLUSIVE ->
            SignalPathTone.BIT_PERFECT
        output != null -> SignalPathTone.ENHANCED
        else -> SignalPathTone.NEUTRAL
    }
    val outputSampleRateHz = output?.sampleRateHz
    val outputStatus: SignalPathText? = when {
        telemetry?.dsdDeliveryMode == DsdDeliveryMode.NATIVE_DSD -> SignalPathText(resource = R.string.signal_badge_native_dsd)
        telemetry?.dsdDeliveryMode == DsdDeliveryMode.DOP -> SignalPathText(resource = R.string.signal_badge_dop_direct)
        hasDopFallback -> SignalPathText(resource = R.string.signal_badge_dop_fallback)
        changes.precisionReduced == true -> SignalPathText(resource = R.string.signal_badge_precision_reduced)
        hasXruns -> SignalPathText(resource = R.string.signal_badge_xrun_alert)
        backendKind == OutputBackendKind.USB_EXCLUSIVE -> SignalPathText(resource = R.string.signal_badge_usb_exclusive)
        backendKind == OutputBackendKind.AAUDIO_MMAP_EXCLUSIVE -> SignalPathText(resource = R.string.signal_badge_mmap_exclusive)
        outputSampleRateHz != null -> SignalPathText(literal = formatCompactSampleRate(outputSampleRateHz))
        else -> null
    }

    val mixerStatus = device?.mixerStatus?.takeUnless {
        it == MixerNegotiationStatus.NOT_APPLICABLE && telemetry?.mixerStatus != null
    } ?: telemetry?.mixerStatus
    val routeTone = when (mixerStatus) {
        MixerNegotiationStatus.BIT_PERFECT_ACTIVE -> SignalPathTone.BIT_PERFECT
        MixerNegotiationStatus.NATIVE_RATE_MATCHED -> SignalPathTone.ENHANCED
        else -> SignalPathTone.NEUTRAL
    }
    val routeStatus: SignalPathText? = when (mixerStatus) {
        MixerNegotiationStatus.BIT_PERFECT_ACTIVE -> SignalPathText(resource = R.string.signal_badge_mixer_bit_perfect)
        MixerNegotiationStatus.NATIVE_RATE_MATCHED -> SignalPathText(resource = R.string.signal_badge_mixer_native_rate)
        MixerNegotiationStatus.DEFAULT_MIXER -> SignalPathText(resource = R.string.signal_badge_mixer_default)
        else -> null
    }

    val isDsdPcmConverted = telemetry?.dsdDeliveryMode == DsdDeliveryMode.DSD_TO_PCM
    val (overallLabelRes, overallTone) = when {
        (mixerStatus == MixerNegotiationStatus.BIT_PERFECT_ACTIVE && !isDsdPcmConverted) ||
            telemetry?.dsdDeliveryMode == DsdDeliveryMode.NATIVE_DSD ||
            telemetry?.dsdDeliveryMode == DsdDeliveryMode.DOP ||
            (backendKind == OutputBackendKind.USB_EXCLUSIVE && telemetry?.usbBitPerfect == true && !isDsdPcmConverted) ->
            R.string.signal_status_bit_perfect to SignalPathTone.BIT_PERFECT
        changes.sampleRateChanged == true || changes.precisionReduced == true || hasDopFallback || isDsdPcmConverted ->
            R.string.signal_status_converted to SignalPathTone.WARNING
        playbackState.directBypass ->
            R.string.signal_status_direct to SignalPathTone.BIT_PERFECT
        hasActiveDsp ->
            R.string.signal_status_dsp_enhanced to SignalPathTone.ENHANCED
        output != null && sourceIsLossless ->
            R.string.signal_status_lossless_path to SignalPathTone.BIT_PERFECT
        output != null ->
            R.string.signal_status_lossless_dsp_path to SignalPathTone.NEUTRAL
        else ->
            R.string.signal_status_unobserved to SignalPathTone.NEUTRAL
    }

    return SignalPathOverallStatus(
        label = SignalPathText(resource = overallLabelRes),
        tone = overallTone,
        stageTones = listOf(sourceTone, decoderTone, dspTone, outputTone, routeTone),
        stageStatusLabels = listOf(sourceStatus, decoderStatus, dspStatus, outputStatus, routeStatus),
    )
}

private fun formatCompactSampleRate(sampleRateHz: Int): String = if (sampleRateHz >= 1_000) {
    if (sampleRateHz % 1_000 == 0) {
        "${sampleRateHz / 1_000} kHz"
    } else {
        val tenths = sampleRateHz / 100
        if (sampleRateHz % 100 == 0) {
            "${tenths / 10}.${tenths % 10} kHz"
        } else {
            String.format(java.util.Locale.US, "%.2f kHz", sampleRateHz / 1000.0)
        }
    }
} else {
    "$sampleRateHz Hz"
}

private fun PlaybackPcmEncoding.isFloatEncoding(): Boolean = when (this) {
    PlaybackPcmEncoding.PCM_FLOAT,
    PlaybackPcmEncoding.PCM_FLOAT_BIG_ENDIAN,
    PlaybackPcmEncoding.PCM_DOUBLE,
    PlaybackPcmEncoding.PCM_DOUBLE_BIG_ENDIAN,
    -> true
    else -> false
}

internal fun resolveSignalPathSourceStatus(
    mediaInfo: PlayerMediaInfo,
    isPreview: Boolean,
    previewLabel: String = "Preview",
): SignalPathText? {
    if (isPreview) {
        val base = mediaInfo.badgeLabel.trim()
        val literal = if (base.isEmpty() || base.equals(DEFAULT_QUALITY_BADGE_LABEL, ignoreCase = true)) {
            previewLabel
        } else if (base.contains(previewLabel, ignoreCase = true) || base.contains("Preview", ignoreCase = true)) {
            base
        } else {
            "$previewLabel · $base"
        }
        return SignalPathText(literal = literal)
    }
    return if (mediaInfo.isAtmos) {
        SignalPathText(literal = "Dolby Atmos")
    } else {
        mediaInfo.badgeLabel.takeIf { it.isNotBlank() }?.let { SignalPathText(literal = it) }
    }
}
