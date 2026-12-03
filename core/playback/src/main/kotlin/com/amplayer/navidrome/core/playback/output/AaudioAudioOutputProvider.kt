package com.amplayer.navidrome.core.playback.output

import android.media.AudioDeviceInfo
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import com.amplayer.navidrome.core.model.AudioOutputBackendPreference
import com.amplayer.navidrome.core.model.OutputBackendKind
import com.amplayer.navidrome.core.playback.PlaybackOutputRoutes
import java.util.concurrent.CopyOnWriteArraySet

internal data class AaudioRoutingKey(
    val preference: AudioOutputBackendPreference,
    val directBypass: Boolean,
    val playbackSpeedActive: Boolean,
)

internal object AaudioOutputRoutingDecision {
    fun shouldUseAaudio(
        preference: AudioOutputBackendPreference,
        isBackendAvailable: Boolean,
        isOffload: Boolean,
        isTunneling: Boolean,
        isPlaybackSpeedActive: Boolean,
        encoding: Int,
    ): Boolean {
        if (preference == AudioOutputBackendPreference.AUDIOTRACK_STANDARD) return false
        if (!isBackendAvailable) return false
        if (isOffload || isTunneling) return false
        if (isPlaybackSpeedActive) return false
        return AaudioNativeBridge.toAaudioFormat(encoding) != null
    }

    fun resolveRequestedDeviceId(explicitPreferredDeviceId: Int?): Int =
        explicitPreferredDeviceId?.takeIf { it > 0 } ?: 0
}

@UnstableApi
internal class AaudioAudioOutputProvider(
    private val fallback: AudioOutputProvider,
    private val nativeBackend: AaudioNativeBackend = AaudioNativeBridge,
    private val routingStateProvider: () -> AaudioRoutingKey,
    private val mixerNegotiator: Android14MixerAttributeNegotiator? = null,
    private val routedDeviceProvider: () -> AudioDeviceInfo? = { PlaybackOutputRoutes.currentAndroidDevice() },
    private val onAaudioStreamInfo: (AaudioStreamInfo?) -> Unit = { PlaybackOutputRoutes.onAaudioInfoUpdated(it) },
    private val minAudioTrackBufferSize: (Int, Int, Int) -> Int = AudioTrack::getMinBufferSize,
) : AudioOutputProvider {

    private val listeners = CopyOnWriteArraySet<AudioOutputProvider.Listener>()
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var lastPreferredDevice: AudioDeviceInfo? = null

    override fun getFormatSupport(formatConfig: AudioOutputProvider.FormatConfig): AudioOutputProvider.FormatSupport {
        lastPreferredDevice = formatConfig.preferredDevice ?: lastPreferredDevice
        val routing = routingStateProvider()
        val format = formatConfig.format
        val useAaudio = AaudioOutputRoutingDecision.shouldUseAaudio(
            preference = routing.preference,
            isBackendAvailable = nativeBackend.isAvailable(),
            isOffload = formatConfig.enableOffload,
            isTunneling = formatConfig.enableTunneling,
            isPlaybackSpeedActive = routing.playbackSpeedActive,
            encoding = format.pcmEncoding,
        )
        if (useAaudio) {
            return AudioOutputProvider.FormatSupport.Builder()
                .setFormatSupportLevel(AudioOutputProvider.FORMAT_SUPPORTED_DIRECTLY)
                .build()
        }
        return fallback.getFormatSupport(formatConfig)
    }

    override fun getOutputConfig(formatConfig: AudioOutputProvider.FormatConfig): AudioOutputProvider.OutputConfig {
        lastPreferredDevice = formatConfig.preferredDevice ?: lastPreferredDevice
        val routing = routingStateProvider()
        val format = formatConfig.format
        val useAaudio = AaudioOutputRoutingDecision.shouldUseAaudio(
            preference = routing.preference,
            isBackendAvailable = nativeBackend.isAvailable(),
            isOffload = formatConfig.enableOffload,
            isTunneling = formatConfig.enableTunneling,
            isPlaybackSpeedActive = routing.playbackSpeedActive,
            encoding = format.pcmEncoding,
        )
        if (!useAaudio) {
            return fallback.getOutputConfig(formatConfig)
        }

        val sampleRate = format.sampleRate.takeIf { it > 0 } ?: 48_000
        val channelMask = Util.getAudioTrackChannelConfig(format)
        val encoding = format.pcmEncoding
        val channelCount = Integer.bitCount(channelMask).coerceAtLeast(1)
        val frameBytes = Util.getPcmFrameSize(encoding, channelCount).coerceAtLeast(1)
        val androidMinBytes = runCatching {
            minAudioTrackBufferSize(sampleRate, channelMask, encoding)
        }.getOrDefault(-1)
        val fallbackMinBytes = (sampleRate / 25) * frameBytes // 40 ms minimum
        val bufferSize = maxOf(
            formatConfig.preferredBufferSize,
            androidMinBytes.takeIf { it > 0 } ?: fallbackMinBytes,
            fallbackMinBytes,
        )
        return AudioOutputProvider.OutputConfig.Builder()
            .setEncoding(encoding)
            .setSampleRate(sampleRate)
            .setChannelMask(channelMask)
            .setIsTunneling(false)
            .setIsOffload(false)
            .setBufferSize(bufferSize)
            .setAudioAttributes(formatConfig.audioAttributes)
            .setAudioSessionId(formatConfig.audioSessionId)
            .setVirtualDeviceId(formatConfig.virtualDeviceId)
            .setUsePlaybackParameters(false)
            .setUseOffloadGapless(false)
            .build()
    }

    override fun getAudioOutput(config: AudioOutputProvider.OutputConfig): AudioOutput {
        val routing = routingStateProvider()
        val explicitPreferredDevice = lastPreferredDevice
        val targetDevice = explicitPreferredDevice ?: routedDeviceProvider()
        mixerNegotiator?.let { negotiator ->
            val negotiation = negotiator.negotiate(
                device = targetDevice,
                sampleRateHz = config.sampleRate,
                pcmEncoding = config.encoding,
                directBypass = routing.directBypass,
                preference = routing.preference,
            )
            PlaybackOutputRoutes.onMixerNegotiationUpdated(negotiation)
        }

        val useAaudio = AaudioOutputRoutingDecision.shouldUseAaudio(
            preference = routing.preference,
            isBackendAvailable = nativeBackend.isAvailable(),
            isOffload = config.isOffload,
            isTunneling = config.isTunneling,
            isPlaybackSpeedActive = routing.playbackSpeedActive || config.usePlaybackParameters,
            encoding = config.encoding,
        )
        if (useAaudio) {
            val channelCount = Integer.bitCount(config.channelMask).coerceAtLeast(1)
            val frameBytes = Util.getPcmFrameSize(config.encoding, channelCount).coerceAtLeast(1)
            val preferExclusive = routing.directBypass ||
                routing.preference == AudioOutputBackendPreference.ANDROID14_BIT_PERFECT
            val lowLatency = routing.preference != AudioOutputBackendPreference.AUDIOTRACK_STANDARD
            // Pass an explicit deviceId only when Media3 requested one; otherwise let AudioPolicyManager
            // route USAGE_MEDIA to the active hardware device and retry deviceId=0 if rejected.
            val deviceId = AaudioOutputRoutingDecision.resolveRequestedDeviceId(explicitPreferredDevice?.id)
            val sessionId = if (routing.directBypass) 0 else config.audioSessionId.coerceAtLeast(0)
            val capacityFrames = (config.bufferSize / frameBytes).coerceAtLeast(0)

            val handle = nativeBackend.openStream(
                sampleRate = config.sampleRate,
                channelCount = channelCount,
                pcmEncoding = config.encoding,
                preferExclusive = preferExclusive,
                lowLatency = lowLatency,
                deviceId = deviceId,
                sessionId = sessionId,
                bufferCapacityFrames = capacityFrames,
            )
            if (handle != 0L) {
                return AaudioAudioOutput(
                    backend = nativeBackend,
                    streamHandle = handle,
                    outputConfig = config,
                    routingSnapshot = routing,
                    initialDeviceId = deviceId,
                    onInfoUpdated = onAaudioStreamInfo,
                    onReleased = { onAaudioStreamInfo(null) },
                    onRerouteRequested = ::notifyFormatSupportChanged,
                )
            }
        }

        onAaudioStreamInfo(null)
        PlaybackOutputRoutes.onBackendKindUpdated(OutputBackendKind.AUDIOTRACK)
        return fallback.getAudioOutput(config)
    }

    fun notifyFormatSupportChanged() {
        mainHandler.post {
            listeners.forEach { it.onFormatSupportChanged() }
        }
    }

    override fun addListener(listener: AudioOutputProvider.Listener) {
        listeners.add(listener)
        fallback.addListener(listener)
    }

    override fun removeListener(listener: AudioOutputProvider.Listener) {
        listeners.remove(listener)
        fallback.removeListener(listener)
    }

    override fun setClock(clock: Clock) {
        fallback.setClock(clock)
    }

    override fun hasPendingReleases(): Boolean = fallback.hasPendingReleases()

    override fun release() {
        listeners.clear()
        fallback.release()
    }
}
