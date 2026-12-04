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
    fun selectPreferredCandidate(
        candidates: List<MixerCandidate>,
        targetSampleRateHz: Int,
        targetPcmEncoding: Int,
        targetChannelMask: Int,
        preferBitPerfect: Boolean,
    ): MixerNegotiationResult {
        if (candidates.isEmpty()) return MixerNegotiationResult(MixerNegotiationStatus.NOT_APPLICABLE)
        val exact = candidates.filter {
            it.sampleRateHz == targetSampleRateHz && it.encoding == targetPcmEncoding &&
                it.channelMask == targetChannelMask
        }
        val chosen = (if (preferBitPerfect) exact.firstOrNull { it.isBitPerfect } else null)
            ?: exact.firstOrNull { !it.isBitPerfect }
            ?: return MixerNegotiationResult(MixerNegotiationStatus.DEFAULT_MIXER, detail = "No exact USB mixer format")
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

/** AudioManager preferences are shared by the app. Only the current output may clear its lease. */
internal class MixerPreferenceSession {
    private data class Lease(val generation: Long, val deviceId: Int, val clearPreference: () -> Boolean)
    private var lease: Lease? = null

    fun apply(
        generation: Long,
        deviceId: Int,
        select: () -> MixerNegotiationResult,
        set: (MixerCandidate) -> Boolean,
        clearPreference: () -> Boolean,
    ): MixerNegotiationResult {
        if (!clear()) return failed("Unable to clear the previous USB mixer preference")
        val result = runCatching(select).getOrElse {
            return failed(it.message ?: "Unable to query supported USB mixer attributes")
        }
        val candidate = result.selectedCandidate ?: return result
        lease = Lease(generation, deviceId, clearPreference)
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
internal class Android14MixerAttributeNegotiator(
    private val audioManager: AudioManager?,
    private val sdkIntProvider: () -> Int = { Build.VERSION.SDK_INT },
) {
    // Calls are serialized by the primary output provider.
    private val session = MixerPreferenceSession()

    fun isAvailable(): Boolean = sdkIntProvider() >= 34 && audioManager != null

    fun negotiate(
        generation: Long,
        device: AudioDeviceInfo?,
        config: AudioOutputProvider.OutputConfig,
        routing: AaudioRoutingKey,
    ): MixerNegotiationResult {
        if (sdkIntProvider() < 34) return MixerNegotiationResult(MixerNegotiationStatus.UNSUPPORTED_API)
        val manager = audioManager ?: return MixerNegotiationResult(MixerNegotiationStatus.NOT_APPLICABLE)
        if (device == null || !device.isSink ||
            !shouldRequestUsbMixer(routing, categorizeAudioDeviceType(device.type))
        ) return MixerNegotiationResult(MixerNegotiationStatus.NOT_APPLICABLE)
        val encoding = when (config.encoding) {
            C.ENCODING_PCM_8BIT -> AudioFormat.ENCODING_PCM_8BIT
            C.ENCODING_PCM_16BIT -> AudioFormat.ENCODING_PCM_16BIT
            C.ENCODING_PCM_24BIT -> AudioFormat.ENCODING_PCM_24BIT_PACKED
            C.ENCODING_PCM_32BIT -> AudioFormat.ENCODING_PCM_32BIT
            C.ENCODING_PCM_FLOAT -> AudioFormat.ENCODING_PCM_FLOAT
            else -> return MixerNegotiationResult(MixerNegotiationStatus.NOT_APPLICABLE)
        }
        if (config.isOffload || config.isTunneling || routing.playbackSpeedActive ||
            config.virtualDeviceId != C.INDEX_UNSET || config.sampleRate <= 0 || config.channelMask == 0 ||
            config.audioAttributes.usage != C.USAGE_MEDIA
        ) return MixerNegotiationResult(MixerNegotiationStatus.NOT_APPLICABLE)

        return Api34Impl.apply(manager, device, config, encoding, generation, session)
    }

    fun clear(generation: Long? = null) = session.clear(generation)

    fun onRouteChanged(deviceId: Int?, disconnectedIds: Set<Int>) = session.onRouteChanged(deviceId, disconnectedIds)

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
                        supported.keys.toList(), config.sampleRate, encoding, config.channelMask, preferBitPerfect = true,
                    )
                },
                set = { manager.setPreferredMixerAttributes(attrs, device, supported.getValue(it)) },
                clearPreference = { manager.clearPreferredMixerAttributes(attrs, device) },
            )
        }
    }
}

internal fun shouldRequestUsbMixer(routing: AaudioRoutingKey, category: AudioDeviceCategory?): Boolean =
    category == AudioDeviceCategory.USB_DAC &&
        (routing.directBypass || routing.preference == AudioOutputBackendPreference.ANDROID14_BIT_PERFECT)
