package com.amplayer.navidrome.core.playback.output

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioMixerAttributes
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutputProvider
import com.amplayer.navidrome.core.model.AudioDeviceCategory
import com.amplayer.navidrome.core.model.AudioOutputBackendPreference
import com.amplayer.navidrome.core.model.MixerNegotiationStatus
import com.amplayer.navidrome.core.playback.BitPerfectPcmFormat
import com.amplayer.navidrome.core.playback.categorizeAudioDeviceType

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
    val deviceId: Int? = null,
)

internal object MixerAttributeSelector {
    /**
     * Selects a preferred USB mixer candidate. By default only [AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT]
     * candidates are installed via `setPreferredMixerAttributes`; requesting `MIXER_BEHAVIOR_DEFAULT`
     * does not bypass the system mixer and can trigger OEM `hifi_playback` handle leaks / routing stalls.
     */
    fun selectPreferredCandidate(
        candidates: List<MixerCandidate>,
        targetSampleRateHz: Int,
        targetPcmEncoding: Int,
        targetChannelMask: Int,
        preferBitPerfect: Boolean = true,
        allowDefaultMixerFallback: Boolean = false,
    ): MixerNegotiationResult {
        if (candidates.isEmpty()) return MixerNegotiationResult(MixerNegotiationStatus.NOT_APPLICABLE)
        val exact = candidates.filter {
            it.sampleRateHz == targetSampleRateHz && it.encoding == targetPcmEncoding &&
                it.channelMask == targetChannelMask
        }
        val chosen = (if (preferBitPerfect) exact.firstOrNull { it.isBitPerfect } else null)
            ?: (if (allowDefaultMixerFallback) exact.firstOrNull { !it.isBitPerfect } else null)
        if (chosen == null) {
            val detail = if (candidates.none { it.isBitPerfect }) {
                "USB HAL does not expose Bit-Perfect mixer"
            } else {
                "No exact Bit-Perfect USB mixer format"
            }
            return MixerNegotiationResult(MixerNegotiationStatus.DEFAULT_MIXER, detail = detail)
        }
        val status = if (chosen.isBitPerfect) MixerNegotiationStatus.BIT_PERFECT_ACTIVE
            else MixerNegotiationStatus.NATIVE_RATE_MATCHED
        val mode = if (chosen.isBitPerfect) "Bit-Perfect" else "Native Rate"
        val encodingLabel = when (chosen.encoding) {
            AudioFormat.ENCODING_PCM_32BIT -> "32-bit"
            AudioFormat.ENCODING_PCM_FLOAT -> "32-bit Float"
            AudioFormat.ENCODING_PCM_24BIT_PACKED -> "24-bit"
            AudioFormat.ENCODING_PCM_16BIT -> "16-bit"
            else -> "PCM"
        }
        return MixerNegotiationResult(status, chosen, "$mode ${chosen.sampleRateHz} Hz · $encodingLabel")
    }
}

/**
 * AudioManager preferences are shared by the app. Only the current output may clear its lease.
 * Renewing an identical `(deviceId, candidate)` lease updates its generation in place without
 * churning `clearPreferredMixerAttributes` / `setPreferredMixerAttributes` across consecutive tracks.
 */
internal class MixerPreferenceSession {
    private data class Lease(
        val generation: Long,
        val deviceId: Int,
        val candidate: MixerCandidate,
        val clearPreference: () -> Boolean,
    )
    private var lease: Lease? = null

    fun apply(
        generation: Long,
        deviceId: Int,
        select: () -> MixerNegotiationResult,
        set: (MixerCandidate) -> Boolean,
        clearPreference: () -> Boolean,
    ): MixerNegotiationResult {
        val existing = lease
        if (existing != null && existing.deviceId != deviceId && !clear()) {
            return failed("Unable to clear the previous USB mixer preference")
        }
        val result = runCatching(select).getOrElse {
            clear()
            return failed(it.message ?: "Unable to query supported USB mixer attributes")
        }
        val candidate = result.selectedCandidate
        if (candidate == null) {
            if (!clear()) return failed("Unable to clear the previous USB mixer preference")
            return result
        }
        val current = lease
        if (current != null && current.deviceId == deviceId && current.candidate == candidate) {
            lease = current.copy(generation = generation)
            return result.copy(deviceId = deviceId)
        }
        if (!clear()) return failed("Unable to clear the previous USB mixer preference")
        lease = Lease(generation, deviceId, candidate, clearPreference)
        val applied = runCatching { set(candidate) }
        if (applied.getOrNull() == true) return result.copy(deviceId = deviceId)
        clear(generation)
        return failed(applied.exceptionOrNull()?.message ?: "USB mixer rejected the exact format")
    }

    fun clear(generation: Long? = null): Boolean {
        val previous = lease ?: return true
        if (generation != null && previous.generation != generation) return true
        // Keep failed cleanup available for retry before a later output can install a new lease.
        if (runCatching(previous.clearPreference).getOrNull() != true) return false
        lease = null
        return true
    }

    fun onRouteChanged(deviceId: Int?, disconnectedIds: Set<Int>) {
        val previous = lease ?: return
        if (previous.deviceId != deviceId || previous.deviceId in disconnectedIds) clear()
    }

    private fun failed(detail: String) = MixerNegotiationResult(MixerNegotiationStatus.FAILED_FALLBACK, detail = detail)
}

@UnstableApi
internal interface UsbMixerNegotiator {
    fun isAvailable(): Boolean
    fun negotiate(
        generation: Long,
        device: AudioDeviceInfo?,
        config: AudioOutputProvider.OutputConfig,
        routing: AaudioRoutingKey,
    ): MixerNegotiationResult
    fun clear(generation: Long? = null): Boolean
    fun onRouteChanged(deviceId: Int?, disconnectedIds: Set<Int>)
}

@UnstableApi
internal class Android14MixerAttributeNegotiator(
    private val audioManager: AudioManager?,
    private val sdkIntProvider: () -> Int = { Build.VERSION.SDK_INT },
) : UsbMixerNegotiator {
    // Calls are serialized by the primary output provider.
    private val session = MixerPreferenceSession()

    override fun isAvailable(): Boolean = sdkIntProvider() >= 34 && audioManager != null

    override fun negotiate(
        generation: Long,
        device: AudioDeviceInfo?,
        config: AudioOutputProvider.OutputConfig,
        routing: AaudioRoutingKey,
    ): MixerNegotiationResult {
        if (sdkIntProvider() < 34) return MixerNegotiationResult(MixerNegotiationStatus.UNSUPPORTED_API)
        val manager = audioManager ?: return MixerNegotiationResult(MixerNegotiationStatus.NOT_APPLICABLE)
        if (device == null || !device.isSink ||
            !shouldRequestUsbMixer(routing, categorizeAudioDeviceType(device.type))
        ) {
            session.clear()
            return MixerNegotiationResult(MixerNegotiationStatus.NOT_APPLICABLE)
        }
        val encoding = media3ToPlatformPcmEncoding(config.encoding) ?: run {
            session.clear()
            return MixerNegotiationResult(MixerNegotiationStatus.NOT_APPLICABLE)
        }
        if (config.isOffload || config.isTunneling || routing.playbackSpeedActive ||
            config.virtualDeviceId != C.INDEX_UNSET || config.sampleRate <= 0 || config.channelMask == 0 ||
            config.audioAttributes.usage != C.USAGE_MEDIA
        ) {
            session.clear()
            return MixerNegotiationResult(MixerNegotiationStatus.NOT_APPLICABLE)
        }

        return Api34Impl.apply(manager, device, config, encoding, generation, session)
    }

    override fun clear(generation: Long?) = session.clear(generation)

    override fun onRouteChanged(deviceId: Int?, disconnectedIds: Set<Int>) = session.onRouteChanged(deviceId, disconnectedIds)

    @RequiresApi(34)
    private object Api34Impl {
        fun apply(
            manager: AudioManager,
            device: AudioDeviceInfo,
            config: AudioOutputProvider.OutputConfig,
            encoding: Int,
            generation: Long,
            session: MixerPreferenceSession,
        ): MixerNegotiationResult {
            val attrs: AudioAttributes = config.audioAttributes.platformAudioAttributes
            var supported = emptyMap<MixerCandidate, AudioMixerAttributes>()
            return session.apply(
                generation = generation,
                deviceId = device.id,
                select = {
                    supported = manager.getSupportedMixerAttributes(device).mapNotNull { item ->
                        val format = item.format
                        // AudioTrack is created with a positional mask, without an index mask.
                        if (format.channelIndexMask != 0) return@mapNotNull null
                        val isBitPerfect = when (item.mixerBehavior) {
                            AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT -> true
                            AudioMixerAttributes.MIXER_BEHAVIOR_DEFAULT -> false
                            else -> return@mapNotNull null
                        }
                        MixerCandidate(format.sampleRate, format.encoding, format.channelMask, isBitPerfect) to item
                    }.toMap()
                    MixerAttributeSelector.selectPreferredCandidate(
                        candidates = supported.keys.toList(),
                        targetSampleRateHz = config.sampleRate,
                        targetPcmEncoding = encoding,
                        targetChannelMask = config.channelMask,
                        preferBitPerfect = true,
                        allowDefaultMixerFallback = false,
                    )
                },
                set = { manager.setPreferredMixerAttributes(attrs, device, supported.getValue(it)) },
                clearPreference = { manager.clearPreferredMixerAttributes(attrs, device) },
            )
        }

        fun probeBitPerfectFormats(manager: AudioManager, device: AudioDeviceInfo): List<BitPerfectPcmFormat> =
            runCatching {
                manager.getSupportedMixerAttributes(device).mapNotNull { item ->
                    if (item.mixerBehavior != AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT) return@mapNotNull null
                    val format = item.format
                    if (format.channelIndexMask != 0 || format.sampleRate <= 0 || format.channelMask == 0) {
                        return@mapNotNull null
                    }
                    val media3Encoding = platformToMedia3PcmEncoding(format.encoding) ?: return@mapNotNull null
                    BitPerfectPcmFormat(
                        sampleRateHz = format.sampleRate,
                        pcmEncoding = media3Encoding,
                        channelMask = format.channelMask,
                    )
                }.distinct()
            }.getOrDefault(emptyList())
    }

    companion object {
        fun probeSupportedBitPerfectFormats(
            audioManager: AudioManager?,
            device: AudioDeviceInfo?,
            sdkInt: Int = Build.VERSION.SDK_INT,
        ): List<BitPerfectPcmFormat>? {
            if (sdkInt < 34 || audioManager == null || device == null || !device.isSink) return null
            return Api34Impl.probeBitPerfectFormats(audioManager, device)
        }
    }
}

internal fun media3ToPlatformPcmEncoding(media3Encoding: Int): Int? = when (media3Encoding) {
    C.ENCODING_PCM_8BIT -> AudioFormat.ENCODING_PCM_8BIT
    C.ENCODING_PCM_16BIT -> AudioFormat.ENCODING_PCM_16BIT
    C.ENCODING_PCM_24BIT -> AudioFormat.ENCODING_PCM_24BIT_PACKED
    C.ENCODING_PCM_32BIT -> AudioFormat.ENCODING_PCM_32BIT
    C.ENCODING_PCM_FLOAT -> AudioFormat.ENCODING_PCM_FLOAT
    else -> null
}

internal fun platformToMedia3PcmEncoding(platformEncoding: Int): Int? = when (platformEncoding) {
    AudioFormat.ENCODING_PCM_8BIT -> C.ENCODING_PCM_8BIT
    AudioFormat.ENCODING_PCM_16BIT -> C.ENCODING_PCM_16BIT
    AudioFormat.ENCODING_PCM_24BIT_PACKED -> C.ENCODING_PCM_24BIT
    AudioFormat.ENCODING_PCM_32BIT -> C.ENCODING_PCM_32BIT
    AudioFormat.ENCODING_PCM_FLOAT -> C.ENCODING_PCM_FLOAT
    else -> null
}

internal fun shouldRequestUsbMixer(routing: AaudioRoutingKey, category: AudioDeviceCategory?): Boolean =
    category == AudioDeviceCategory.USB_DAC &&
        (routing.directBypass || routing.preference == AudioOutputBackendPreference.ANDROID14_BIT_PERFECT)
