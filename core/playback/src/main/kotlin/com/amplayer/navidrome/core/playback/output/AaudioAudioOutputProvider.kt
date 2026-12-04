package com.amplayer.navidrome.core.playback.output

import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.ForwardingAudioOutput
import com.amplayer.navidrome.core.model.AudioDeviceCategory
import com.amplayer.navidrome.core.model.AudioOutputBackendPreference
import com.amplayer.navidrome.core.model.MixerNegotiationStatus
import com.amplayer.navidrome.core.playback.categorizeAudioDeviceType
import java.util.concurrent.CopyOnWriteArraySet

internal data class AaudioRoutingKey(
    val preference: AudioOutputBackendPreference,
    val directBypass: Boolean,
    val playbackSpeedActive: Boolean,
)

internal object AaudioOutputRoutingDecision {
    fun shouldUseAaudio(
        preference: AudioOutputBackendPreference,
        isBackendAvailable: () -> Boolean,
        isOffload: Boolean,
        isTunneling: Boolean,
        isPlaybackSpeedActive: Boolean,
        encoding: Int,
        deviceCategory: AudioDeviceCategory? = null,
        directBypass: Boolean = false,
        mixerStatus: MixerNegotiationStatus? = null,
        aaudioFallbackActive: Boolean = false,
    ): Boolean {
        if (aaudioFallbackActive || preference == AudioOutputBackendPreference.AUDIOTRACK_STANDARD) return false
        // Normal music playback can use AudioTrack's buffered writes without a low-latency callback.
        if (preference == AudioOutputBackendPreference.AUTO && !directBypass) return false
        if (isOffload || isTunneling || isPlaybackSpeedActive) return false
        if (AaudioNativeBridge.toAaudioFormat(encoding) == null) return false
        if (mixerStatus == MixerNegotiationStatus.BIT_PERFECT_ACTIVE ||
            mixerStatus == MixerNegotiationStatus.NATIVE_RATE_MATCHED
        ) return false
        if (deviceCategory == AudioDeviceCategory.USB_DAC && preference != AudioOutputBackendPreference.AAUDIO_LOW_LATENCY) {
            return false
        }
        return isBackendAvailable()
    }

    fun shouldRequestExclusive(
        preference: AudioOutputBackendPreference,
        directBypass: Boolean,
        deviceCategory: AudioDeviceCategory?,
    ): Boolean = deviceCategory != AudioDeviceCategory.USB_DAC &&
        (directBypass || preference == AudioOutputBackendPreference.ANDROID14_BIT_PERFECT)

    fun shouldRequestLowLatency(preference: AudioOutputBackendPreference, deviceCategory: AudioDeviceCategory?): Boolean =
        deviceCategory != AudioDeviceCategory.USB_DAC && preference == AudioOutputBackendPreference.AAUDIO_LOW_LATENCY

    fun resolveRequestedDeviceId(explicitPreferredDeviceId: Int?): Int = explicitPreferredDeviceId?.takeIf { it > 0 } ?: 0
}

@UnstableApi
internal class AaudioAudioOutputProvider(
    private val fallback: AudioOutputProvider,
    private val nativeBackend: AaudioNativeBackend = AaudioNativeBridge,
    private val routingStateProvider: () -> AaudioRoutingKey,
    private val mixerNegotiator: Android14MixerAttributeNegotiator? = null,
    private val routedDeviceProvider: () -> AudioDeviceInfo? = { null },
    private val onAaudioStreamInfo: (AaudioStreamInfo) -> Unit = {},
    private val onOutputCreated: (AudioOutput, MixerNegotiationResult) -> Unit = { _, _ -> },
    private val onOutputReleased: (AudioOutput) -> Unit = {},
    private val onMixerInvalidated: () -> Unit = {},
    private val deviceCategoryResolver: (AudioDeviceInfo?) -> AudioDeviceCategory? = { device ->
        device?.let { categorizeAudioDeviceType(it.type) }
    },
    private val deviceIdResolver: (AudioDeviceInfo?) -> Int? = { it?.id },
    private val mainThreadDispatcher: (() -> Unit) -> Unit = { action -> Handler(Looper.getMainLooper()).post(action) },
) : AudioOutputProvider {
    private val listeners = CopyOnWriteArraySet<AudioOutputProvider.Listener>()
    private val failedAaudioDeviceKeys = mutableSetOf<Int>()
    private var preferredDevice: AudioDeviceInfo? = null
    private var formatAllowsAaudio = true
    private var outputGeneration = 0L
    private var routingGeneration = 0L

    @Volatile
    private var released = false

    override fun getFormatSupport(formatConfig: AudioOutputProvider.FormatConfig): AudioOutputProvider.FormatSupport =
        fallback.getFormatSupport(formatConfig)

    @Synchronized
    override fun getOutputConfig(formatConfig: AudioOutputProvider.FormatConfig): AudioOutputProvider.OutputConfig {
        preferredDevice = formatConfig.preferredDevice
        formatAllowsAaudio = !formatConfig.enableOffload && !formatConfig.enableTunneling
        val config = fallback.getOutputConfig(formatConfig)
        // Share the AudioTrack wire format and buffer sizing. At unity speed AAudio does not
        // need output playback parameters, even when the Float sink requests them in advance.
        return if (canOpenAaudio(config, routingStateProvider(), preferredDevice ?: routedDeviceProvider())) {
            config.buildUpon().setUsePlaybackParameters(false).build()
        } else {
            config
        }
    }

    @Synchronized
    override fun getAudioOutput(config: AudioOutputProvider.OutputConfig): AudioOutput {
        val generation = ++outputGeneration
        val route = routingGeneration
        val routing = routingStateProvider()
        val explicitDevice = preferredDevice
        val targetDevice = explicitDevice ?: routedDeviceProvider()
        if (released) throw AudioOutputProvider.InitializationException()
        val targetDeviceId = deviceIdResolver(targetDevice)
        val previousMixerCleared = mixerNegotiator?.clear() != false
        if (!config.usePlaybackParameters && canOpenAaudio(config, routing, targetDevice)) {
            val category = deviceCategoryResolver(targetDevice)
            val requestedDeviceId = AaudioOutputRoutingDecision.resolveRequestedDeviceId(explicitDevice?.id)
            val channels = Integer.bitCount(config.channelMask)
            val frameBytes = Util.getPcmFrameSize(config.encoding, channels)
            val handle = nativeBackend.openStream(
                sampleRate = config.sampleRate,
                channelCount = channels,
                pcmEncoding = config.encoding,
                preferExclusive = AaudioOutputRoutingDecision.shouldRequestExclusive(
                    routing.preference, routing.directBypass, category,
                ),
                lowLatency = AaudioOutputRoutingDecision.shouldRequestLowLatency(routing.preference, category),
                deviceId = requestedDeviceId,
                sessionId = config.audioSessionId.coerceAtLeast(0),
                bufferCapacityFrames = config.bufferSize / frameBytes,
            )
            if (handle != 0L) {
                var created = false
                val output = AaudioAudioOutput(
                    backend = nativeBackend,
                    streamHandle = handle,
                    outputConfig = config,
                    routingSnapshot = routing,
                    initialDeviceId = requestedDeviceId,
                    onInfoUpdated = { info ->
                        if (created) dispatchForOutput(generation) { onAaudioStreamInfo(info) }
                    },
                    onReleased = {},
                    onRerouteRequested = { dispatchForOutput(generation, ::notifyListeners) },
                    onStartFailed = { markAaudioFailed(generation, targetDeviceId, nativeBackend.getStreamInfo(handle)?.deviceId) },
                )
                created = true
                dispatchForOutput(generation) { onOutputCreated(output, noMixerResult()) }
                return trackGeneration(output, generation, route, routing)
            }
            markAaudioFailed(generation, targetDeviceId)
        }

        var mixer = if (previousMixerCleared) {
            mixerNegotiator?.negotiate(generation, targetDevice, config, routing) ?: noMixerResult()
        } else {
            MixerNegotiationResult(MixerNegotiationStatus.FAILED_FALLBACK, detail = "Unable to clear previous USB mixer preference")
        }
        val output = try {
            try {
                fallback.getAudioOutput(config)
            } catch (error: AudioOutputProvider.InitializationException) {
                if (mixer.selectedCandidate == null || mixerNegotiator?.clear(generation) != true) throw error
                mixer = MixerNegotiationResult(
                    MixerNegotiationStatus.FAILED_FALLBACK,
                    detail = "AudioTrack could not open with USB mixer preferences",
                )
                fallback.getAudioOutput(config)
            }
        } catch (error: Exception) {
            mixerNegotiator?.clear(generation)
            dispatchForOutput(generation) { onMixerInvalidated() }
            throw error
        }
        dispatchForOutput(generation) {
            onOutputCreated(output, if (route == routingGeneration) mixer else noMixerResult())
        }
        return trackGeneration(output, generation, route, routing)
    }

    private fun canOpenAaudio(
        config: AudioOutputProvider.OutputConfig,
        routing: AaudioRoutingKey,
        device: AudioDeviceInfo?,
    ): Boolean {
        val category = deviceCategoryResolver(device)
        if (!formatAllowsAaudio || config.virtualDeviceId != C.INDEX_UNSET ||
            config.audioAttributes.usage != C.USAGE_MEDIA || config.audioAttributes.contentType != C.AUDIO_CONTENT_TYPE_MUSIC ||
            config.audioAttributes.flags != 0 || config.sampleRate <= 0 ||
            config.channelMask != AudioFormat.CHANNEL_OUT_MONO && config.channelMask != AudioFormat.CHANNEL_OUT_STEREO ||
            mixerNegotiator?.isAvailable() == true && shouldRequestUsbMixer(routing, category)
        ) return false
        return AaudioOutputRoutingDecision.shouldUseAaudio(
            preference = routing.preference,
            isBackendAvailable = nativeBackend::isAvailable,
            isOffload = config.isOffload,
            isTunneling = config.isTunneling,
            isPlaybackSpeedActive = routing.playbackSpeedActive,
            encoding = config.encoding,
            deviceCategory = category,
            directBypass = routing.directBypass,
            aaudioFallbackActive = failureKeyFor(deviceIdResolver(device)) in failedAaudioDeviceKeys,
        )
    }

    private fun trackGeneration(
        output: AudioOutput,
        generation: Long,
        route: Long,
        routing: AaudioRoutingKey,
    ): AudioOutput = object : ForwardingAudioOutput(output) {
        override fun canReuseAudioOutput(
            previousOutputConfig: AudioOutputProvider.OutputConfig,
            nextFormatConfig: AudioOutputProvider.FormatConfig,
            nextOutputConfig: AudioOutputProvider.OutputConfig,
        ): Boolean = synchronized(this@AaudioAudioOutputProvider) {
            !released && route == routingGeneration && routing == routingStateProvider() &&
                super.canReuseAudioOutput(previousOutputConfig, nextFormatConfig, nextOutputConfig)
        }

        override fun setPreferredDevice(audioDeviceInfo: AudioDeviceInfo?) {
            synchronized(this@AaudioAudioOutputProvider) {
                if (generation == outputGeneration && preferredDevice?.id != audioDeviceInfo?.id) {
                    preferredDevice = audioDeviceInfo
                    invalidateRouting()
                }
            }
            super.setPreferredDevice(audioDeviceInfo)
        }

        override fun release() {
            try {
                super.release()
            } finally {
                synchronized(this@AaudioAudioOutputProvider) {
                    mixerNegotiator?.clear(generation)
                    if (generation == outputGeneration) outputGeneration++
                }
                mainThreadDispatcher { if (!released) onOutputReleased(output) }
            }
        }
    }

    @Synchronized
    fun onRouteChanged(deviceId: Int?, disconnectedIds: Set<Int>) {
        if (released) return
        failedAaudioDeviceKeys.removeAll(disconnectedIds)
        failedAaudioDeviceKeys.remove(DEFAULT_DEVICE_FAILURE_KEY)
        if (preferredDevice?.id in disconnectedIds) preferredDevice = null
        routingGeneration++
        mixerNegotiator?.onRouteChanged(deviceId, disconnectedIds)
        notifyFormatSupportChanged()
    }

    @Synchronized
    fun invalidateRouting() {
        if (released) return
        routingGeneration++
        mixerNegotiator?.clear()
        dispatchForOutput(outputGeneration, onMixerInvalidated)
        notifyFormatSupportChanged()
    }

    @Synchronized
    private fun markAaudioFailed(generation: Long, targetDeviceId: Int?, streamDeviceId: Int? = null) {
        if (released || generation != outputGeneration) return
        failedAaudioDeviceKeys += failureKeyFor(targetDeviceId)
        if (streamDeviceId != null && streamDeviceId > 0) failedAaudioDeviceKeys += streamDeviceId
    }

    private fun dispatchForOutput(generation: Long, action: () -> Unit) {
        mainThreadDispatcher {
            synchronized(this) {
                if (!released && generation == outputGeneration) action()
            }
        }
    }

    private fun notifyFormatSupportChanged() = mainThreadDispatcher(::notifyListeners)

    private fun notifyListeners() {
        listeners.forEach { it.onFormatSupportChanged() }
    }

    private fun failureKeyFor(deviceId: Int?): Int = deviceId?.takeIf { it > 0 } ?: DEFAULT_DEVICE_FAILURE_KEY
    private fun noMixerResult() = MixerNegotiationResult(MixerNegotiationStatus.NOT_APPLICABLE)

    override fun addListener(listener: AudioOutputProvider.Listener) {
        listeners.add(listener)
        fallback.addListener(listener)
    }

    override fun removeListener(listener: AudioOutputProvider.Listener) {
        listeners.remove(listener)
        fallback.removeListener(listener)
    }

    override fun setClock(clock: Clock) = fallback.setClock(clock)
    override fun hasPendingReleases(): Boolean = fallback.hasPendingReleases()

    @Synchronized
    override fun release() {
        if (released) return
        released = true
        mixerNegotiator?.clear()
        failedAaudioDeviceKeys.clear()
        listeners.clear()
        fallback.release()
    }

    private companion object {
        const val DEFAULT_DEVICE_FAILURE_KEY = 0
    }
}
