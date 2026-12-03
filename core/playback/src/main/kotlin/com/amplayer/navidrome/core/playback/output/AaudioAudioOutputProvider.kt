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
import com.amplayer.navidrome.core.model.AudioDeviceCategory
import com.amplayer.navidrome.core.model.AudioOutputBackendPreference
import com.amplayer.navidrome.core.model.MixerNegotiationStatus
import com.amplayer.navidrome.core.model.OutputBackendKind
import com.amplayer.navidrome.core.playback.PlaybackOutputRoutes
import com.amplayer.navidrome.core.playback.categorizeAudioDeviceType
import java.util.concurrent.ConcurrentHashMap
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
        deviceCategory: AudioDeviceCategory? = null,
        mixerStatus: MixerNegotiationStatus? = null,
        aaudioFallbackActive: Boolean = false,
    ): Boolean {
        if (aaudioFallbackActive) return false
        if (preference == AudioOutputBackendPreference.AUDIOTRACK_STANDARD) return false
        if (!isBackendAvailable) return false
        if (isOffload || isTunneling) return false
        if (isPlaybackSpeedActive) return false
        if (AaudioNativeBridge.toAaudioFormat(encoding) == null) return false
        // Android 14+ AudioMixerAttributes (hifi_playback / bit-perfect) apply to AudioTrack;
        // opening AAudio MMAP bypasses the negotiated mixer and forces 48 kHz / 16-bit resampling.
        if (mixerStatus == MixerNegotiationStatus.BIT_PERFECT_ACTIVE ||
            mixerStatus == MixerNegotiationStatus.NATIVE_RATE_MATCHED
        ) {
            return false
        }
        // On USB DACs, AUTO and ANDROID14_BIT_PERFECT route via AudioTrack so hifi_playback /
        // direct_pcm and negotiated mixer attributes are used without hitting USB MMAP endpoints.
        if (deviceCategory == AudioDeviceCategory.USB_DAC &&
            preference != AudioOutputBackendPreference.AAUDIO_LOW_LATENCY
        ) {
            return false
        }
        return true
    }

    fun shouldRequestExclusive(
        preference: AudioOutputBackendPreference,
        directBypass: Boolean,
        deviceCategory: AudioDeviceCategory?,
    ): Boolean {
        if (deviceCategory == AudioDeviceCategory.USB_DAC) return false
        return directBypass || preference == AudioOutputBackendPreference.ANDROID14_BIT_PERFECT
    }

    fun shouldRequestLowLatency(
        preference: AudioOutputBackendPreference,
        deviceCategory: AudioDeviceCategory?,
    ): Boolean {
        if (deviceCategory == AudioDeviceCategory.USB_DAC) return false
        return preference != AudioOutputBackendPreference.AUDIOTRACK_STANDARD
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
    private val onFallbackBackendSelected: () -> Unit = {
        PlaybackOutputRoutes.onBackendKindUpdated(OutputBackendKind.AUDIOTRACK)
    },
    private val deviceCategoryResolver: (AudioDeviceInfo?) -> AudioDeviceCategory? = { device ->
        device?.let { categorizeAudioDeviceType(it.type) }
    },
    private val deviceIdResolver: (AudioDeviceInfo?) -> Int? = { it?.id },
    private val mainThreadDispatcher: (() -> Unit) -> Unit = { action ->
        val looper = Looper.getMainLooper()
        if (looper != null) {
            Handler(looper).post(action)
        } else {
            action()
        }
    },
) : AudioOutputProvider {

    private val listeners = CopyOnWriteArraySet<AudioOutputProvider.Listener>()
    private val failedAaudioDeviceKeys = ConcurrentHashMap.newKeySet<Int>()

    @Volatile
    private var lastPreferredDevice: AudioDeviceInfo? = null

    override fun getFormatSupport(formatConfig: AudioOutputProvider.FormatConfig): AudioOutputProvider.FormatSupport {
        lastPreferredDevice = formatConfig.preferredDevice ?: lastPreferredDevice
        val routing = routingStateProvider()
        val format = formatConfig.format
        val targetDevice = formatConfig.preferredDevice ?: lastPreferredDevice ?: routedDeviceProvider()
        val deviceCategory = deviceCategoryResolver(targetDevice)
        val useAaudio = AaudioOutputRoutingDecision.shouldUseAaudio(
            preference = routing.preference,
            isBackendAvailable = nativeBackend.isAvailable(),
            isOffload = formatConfig.enableOffload,
            isTunneling = formatConfig.enableTunneling,
            isPlaybackSpeedActive = routing.playbackSpeedActive,
            encoding = format.pcmEncoding,
            deviceCategory = deviceCategory,
            aaudioFallbackActive = isAaudioFallbackActive(deviceIdResolver(targetDevice)),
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
        val targetDevice = formatConfig.preferredDevice ?: lastPreferredDevice ?: routedDeviceProvider()
        val deviceCategory = deviceCategoryResolver(targetDevice)
        val useAaudio = AaudioOutputRoutingDecision.shouldUseAaudio(
            preference = routing.preference,
            isBackendAvailable = nativeBackend.isAvailable(),
            isOffload = formatConfig.enableOffload,
            isTunneling = formatConfig.enableTunneling,
            isPlaybackSpeedActive = routing.playbackSpeedActive,
            encoding = format.pcmEncoding,
            deviceCategory = deviceCategory,
            aaudioFallbackActive = isAaudioFallbackActive(deviceIdResolver(targetDevice)),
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
        val targetDeviceId = deviceIdResolver(targetDevice)
        val deviceCategory = deviceCategoryResolver(targetDevice)
        val negotiation = mixerNegotiator?.let { negotiator ->
            negotiator.negotiate(
                device = targetDevice,
                sampleRateHz = config.sampleRate,
                pcmEncoding = config.encoding,
                directBypass = routing.directBypass,
                preference = routing.preference,
            ).also { PlaybackOutputRoutes.onMixerNegotiationUpdated(it) }
        }

        val useAaudio = AaudioOutputRoutingDecision.shouldUseAaudio(
            preference = routing.preference,
            isBackendAvailable = nativeBackend.isAvailable(),
            isOffload = config.isOffload,
            isTunneling = config.isTunneling,
            isPlaybackSpeedActive = routing.playbackSpeedActive || config.usePlaybackParameters,
            encoding = config.encoding,
            deviceCategory = deviceCategory,
            mixerStatus = negotiation?.status,
            aaudioFallbackActive = isAaudioFallbackActive(targetDeviceId),
        )
        if (useAaudio) {
            val channelCount = Integer.bitCount(config.channelMask).coerceAtLeast(1)
            val frameBytes = Util.getPcmFrameSize(config.encoding, channelCount).coerceAtLeast(1)
            val preferExclusive = AaudioOutputRoutingDecision.shouldRequestExclusive(
                preference = routing.preference,
                directBypass = routing.directBypass,
                deviceCategory = deviceCategory,
            )
            val lowLatency = AaudioOutputRoutingDecision.shouldRequestLowLatency(
                preference = routing.preference,
                deviceCategory = deviceCategory,
            )
            // Pass an explicit deviceId only when Media3 requested one; otherwise let AudioPolicyManager
            // route USAGE_MEDIA to the active hardware device and retry deviceId=0 if rejected.
            val requestedDeviceId = AaudioOutputRoutingDecision.resolveRequestedDeviceId(
                deviceIdResolver(explicitPreferredDevice),
            )
            val sessionId = if (routing.directBypass) 0 else config.audioSessionId.coerceAtLeast(0)
            val capacityFrames = (config.bufferSize / frameBytes).coerceAtLeast(0)

            val handle = nativeBackend.openStream(
                sampleRate = config.sampleRate,
                channelCount = channelCount,
                pcmEncoding = config.encoding,
                preferExclusive = preferExclusive,
                lowLatency = lowLatency,
                deviceId = requestedDeviceId,
                sessionId = sessionId,
                bufferCapacityFrames = capacityFrames,
            )
            if (handle != 0L) {
                val failureKey = failureKeyFor(targetDeviceId)
                return AaudioAudioOutput(
                    backend = nativeBackend,
                    streamHandle = handle,
                    outputConfig = config,
                    routingSnapshot = routing,
                    initialDeviceId = requestedDeviceId,
                    onInfoUpdated = onAaudioStreamInfo,
                    onReleased = { onAaudioStreamInfo(null) },
                    onRerouteRequested = ::notifyFormatSupportChanged,
                    onStartFailed = {
                        failedAaudioDeviceKeys.add(failureKey)
                        val streamDeviceId = nativeBackend.getStreamInfo(handle)?.deviceId
                        if (streamDeviceId != null && streamDeviceId > 0) {
                            failedAaudioDeviceKeys.add(streamDeviceId)
                        }
                    },
                )
            }
        }

        onAaudioStreamInfo(null)
        onFallbackBackendSelected()
        return fallback.getAudioOutput(config)
    }

    fun notifyFormatSupportChanged() {
        mainThreadDispatcher {
            listeners.forEach { it.onFormatSupportChanged() }
        }
    }

    private fun failureKeyFor(deviceId: Int?): Int = deviceId?.takeIf { it > 0 } ?: DEFAULT_DEVICE_FAILURE_KEY

    private fun isAaudioFallbackActive(deviceId: Int?): Boolean =
        failedAaudioDeviceKeys.contains(failureKeyFor(deviceId))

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
        failedAaudioDeviceKeys.clear()
        listeners.clear()
        fallback.release()
    }

    private companion object {
        const val DEFAULT_DEVICE_FAILURE_KEY = 0
    }
}
