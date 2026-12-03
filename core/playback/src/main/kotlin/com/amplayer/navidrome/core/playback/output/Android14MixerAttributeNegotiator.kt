package com.amplayer.navidrome.core.playback.output

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioMixerAttributes
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.media3.common.C
import com.amplayer.navidrome.core.model.AudioDeviceCategory
import com.amplayer.navidrome.core.model.AudioOutputBackendPreference
import com.amplayer.navidrome.core.model.MixerNegotiationStatus
import com.amplayer.navidrome.core.playback.categorizeAudioDeviceType
import kotlin.math.abs

internal data class MixerCandidate(
    val sampleRateHz: Int,
    val encoding: Int,
    val channelMask: Int,
    val isBitPerfect: Boolean,
)

internal data class MixerNegotiationResult(
    val status: MixerNegotiationStatus,
    val selectedCandidate: MixerCandidate? = null,
    val detail: String? = null,
)

/**
 * Pure JVM negotiation logic for Android 14+ (API 34+) [AudioMixerAttributes].
 */
internal object MixerAttributeSelector {

    fun selectPreferredCandidate(
        candidates: List<MixerCandidate>,
        targetSampleRateHz: Int,
        targetPcmEncoding: Int,
        preferBitPerfect: Boolean,
    ): MixerNegotiationResult {
        if (candidates.isEmpty()) {
            return MixerNegotiationResult(status = MixerNegotiationStatus.NOT_APPLICABLE)
        }
        val safeTargetRate = targetSampleRateHz.coerceAtLeast(1)
        val targetPrecision = encodingPrecisionRank(targetPcmEncoding)

        if (preferBitPerfect) {
            val bitPerfectCandidates = candidates.filter { it.isBitPerfect }
            if (bitPerfectCandidates.isNotEmpty()) {
                val chosen = bitPerfectCandidates.minWith(
                    compareBy<MixerCandidate>(
                        { it.sampleRateHz != safeTargetRate },
                        { abs(it.sampleRateHz - safeTargetRate) },
                        { if (it.sampleRateHz < safeTargetRate) 1 else 0 },
                        { abs(encodingPrecisionRank(it.encoding) - targetPrecision) },
                        { -encodingPrecisionRank(it.encoding) },
                    ),
                )
                return MixerNegotiationResult(
                    status = MixerNegotiationStatus.BIT_PERFECT_ACTIVE,
                    selectedCandidate = chosen,
                    detail = formatCandidateDetail(chosen, bitPerfect = true),
                )
            }
        }

        val rateMatched = candidates.filter { it.sampleRateHz == safeTargetRate }
        if (rateMatched.isNotEmpty()) {
            val chosen = rateMatched.maxBy { encodingPrecisionRank(it.encoding) }
            return MixerNegotiationResult(
                status = MixerNegotiationStatus.NATIVE_RATE_MATCHED,
                selectedCandidate = chosen,
                detail = formatCandidateDetail(chosen, bitPerfect = false),
            )
        }

        return MixerNegotiationResult(
            status = MixerNegotiationStatus.DEFAULT_MIXER,
            detail = "System default mixer",
        )
    }

    internal fun encodingPrecisionRank(encoding: Int): Int = when (encoding) {
        AudioFormat.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT -> 4
        AudioFormat.ENCODING_PCM_FLOAT, C.ENCODING_PCM_FLOAT -> 3
        AudioFormat.ENCODING_PCM_24BIT_PACKED, C.ENCODING_PCM_24BIT -> 2
        AudioFormat.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT -> 1
        else -> 0
    }

    internal fun formatEncodingLabel(encoding: Int): String = when (encoding) {
        AudioFormat.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT -> "32-bit"
        AudioFormat.ENCODING_PCM_FLOAT, C.ENCODING_PCM_FLOAT -> "32-bit Float"
        AudioFormat.ENCODING_PCM_24BIT_PACKED, C.ENCODING_PCM_24BIT -> "24-bit"
        AudioFormat.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT -> "16-bit"
        else -> "PCM"
    }

    private fun formatCandidateDetail(candidate: MixerCandidate, bitPerfect: Boolean): String {
        val mode = if (bitPerfect) "Bit-Perfect" else "Native Rate"
        return "$mode ${candidate.sampleRateHz} Hz · ${formatEncodingLabel(candidate.encoding)}"
    }
}

internal class Android14MixerAttributeNegotiator(
    private val audioManager: AudioManager?,
    private val sdkIntProvider: () -> Int = { Build.VERSION.SDK_INT },
) {
    private var lastConfiguredDevice: AudioDeviceInfo? = null
    private var lastMediaAttributes: AudioAttributes? = null

    @Volatile
    var lastResult: MixerNegotiationResult = MixerNegotiationResult(
        status = if (sdkIntProvider() < 34) {
            MixerNegotiationStatus.UNSUPPORTED_API
        } else {
            MixerNegotiationStatus.NOT_APPLICABLE
        },
    )
        private set

    fun negotiate(
        device: AudioDeviceInfo?,
        sampleRateHz: Int,
        pcmEncoding: Int,
        directBypass: Boolean,
        preference: AudioOutputBackendPreference,
    ): MixerNegotiationResult {
        if (sdkIntProvider() < 34) {
            return MixerNegotiationResult(MixerNegotiationStatus.UNSUPPORTED_API).also {
                lastResult = it
            }
        }
        val manager = audioManager ?: return MixerNegotiationResult(MixerNegotiationStatus.NOT_APPLICABLE).also {
            lastResult = it
        }
        val shouldAttemptBitPerfect =
            directBypass || preference == AudioOutputBackendPreference.ANDROID14_BIT_PERFECT

        if (device == null || !shouldAttemptBitPerfect ||
            preference == AudioOutputBackendPreference.AUDIOTRACK_STANDARD && !directBypass
        ) {
            clearPreviousIfNeeded(manager)
            val status = if (device == null) MixerNegotiationStatus.NOT_APPLICABLE else MixerNegotiationStatus.DEFAULT_MIXER
            return MixerNegotiationResult(status).also { lastResult = it }
        }

        val category = categorizeAudioDeviceType(device.type)
        if (category != AudioDeviceCategory.USB_DAC &&
            category != AudioDeviceCategory.WIRED &&
            preference != AudioOutputBackendPreference.ANDROID14_BIT_PERFECT
        ) {
            clearPreviousIfNeeded(manager)
            return MixerNegotiationResult(MixerNegotiationStatus.NOT_APPLICABLE).also {
                lastResult = it
            }
        }

        return Api34Impl.apply(
            manager = manager,
            device = device,
            sampleRateHz = sampleRateHz,
            pcmEncoding = pcmEncoding,
            preferBitPerfect = shouldAttemptBitPerfect,
            previousDevice = lastConfiguredDevice,
            previousAttributes = lastMediaAttributes,
            onApplied = { appliedDevice, appliedAttrs ->
                lastConfiguredDevice = appliedDevice
                lastMediaAttributes = appliedAttrs
            },
            onCleared = {
                lastConfiguredDevice = null
                lastMediaAttributes = null
            },
        ).also { lastResult = it }
    }

    fun clear() {
        val manager = audioManager ?: return
        if (sdkIntProvider() >= 34) {
            clearPreviousIfNeeded(manager)
        }
    }

    private fun clearPreviousIfNeeded(manager: AudioManager) {
        if (sdkIntProvider() < 34) return
        val prevDevice = lastConfiguredDevice ?: return
        val prevAttrs = lastMediaAttributes ?: return
        Api34Impl.clear(manager, prevAttrs, prevDevice)
        lastConfiguredDevice = null
        lastMediaAttributes = null
    }

    @RequiresApi(34)
    private object Api34Impl {
        fun clear(manager: AudioManager, attrs: AudioAttributes, device: AudioDeviceInfo) {
            runCatching { manager.clearPreferredMixerAttributes(attrs, device) }
        }

        fun apply(
            manager: AudioManager,
            device: AudioDeviceInfo,
            sampleRateHz: Int,
            pcmEncoding: Int,
            preferBitPerfect: Boolean,
            previousDevice: AudioDeviceInfo?,
            previousAttributes: AudioAttributes?,
            onApplied: (AudioDeviceInfo, AudioAttributes) -> Unit,
            onCleared: () -> Unit,
        ): MixerNegotiationResult {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()

            if (previousDevice != null && previousDevice.id != device.id && previousAttributes != null) {
                clear(manager, previousAttributes, previousDevice)
                onCleared()
            }

            val supported = runCatching { manager.getSupportedMixerAttributes(device) }
                .getOrElse { error ->
                    return MixerNegotiationResult(
                        status = MixerNegotiationStatus.FAILED_FALLBACK,
                        detail = error.message ?: "Unable to query supported mixer attributes",
                    )
                }

            if (supported.isEmpty()) {
                return MixerNegotiationResult(status = MixerNegotiationStatus.NOT_APPLICABLE)
            }

            val mapped = supported.map { item ->
                val fmt = item.format
                MixerCandidate(
                    sampleRateHz = fmt.sampleRate,
                    encoding = fmt.encoding,
                    channelMask = fmt.channelMask,
                    isBitPerfect = item.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT,
                )
            }
            val selection = MixerAttributeSelector.selectPreferredCandidate(
                candidates = mapped,
                targetSampleRateHz = sampleRateHz,
                targetPcmEncoding = toAndroidAudioFormat(pcmEncoding),
                preferBitPerfect = preferBitPerfect,
            )
            val chosenCandidate = selection.selectedCandidate ?: run {
                clear(manager, attrs, device)
                onCleared()
                return selection
            }
            val chosenMixerAttr = supported.firstOrNull { item ->
                val fmt = item.format
                fmt.sampleRate == chosenCandidate.sampleRateHz &&
                    fmt.encoding == chosenCandidate.encoding &&
                    (item.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT) == chosenCandidate.isBitPerfect
            } ?: return MixerNegotiationResult(MixerNegotiationStatus.DEFAULT_MIXER)

            val applied = runCatching {
                manager.setPreferredMixerAttributes(attrs, device, chosenMixerAttr)
            }.getOrElse { error ->
                return MixerNegotiationResult(
                    status = MixerNegotiationStatus.FAILED_FALLBACK,
                    detail = error.message ?: "setPreferredMixerAttributes denied",
                )
            }

            return if (applied) {
                onApplied(device, attrs)
                selection
            } else {
                MixerNegotiationResult(
                    status = MixerNegotiationStatus.FAILED_FALLBACK,
                    detail = "Mixer rejected preferred attribute",
                )
            }
        }

        private fun toAndroidAudioFormat(media3Encoding: Int): Int = when (media3Encoding) {
            C.ENCODING_PCM_FLOAT -> AudioFormat.ENCODING_PCM_FLOAT
            C.ENCODING_PCM_24BIT -> AudioFormat.ENCODING_PCM_24BIT_PACKED
            C.ENCODING_PCM_32BIT -> AudioFormat.ENCODING_PCM_32BIT
            else -> AudioFormat.ENCODING_PCM_16BIT
        }
    }
}
