package com.amplayer.navidrome.core.playback.output

import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioTrackAudioOutput
import androidx.media3.exoplayer.audio.ForwardingAudioOutput
import com.amplayer.navidrome.core.model.AudioDeviceCategory
import com.amplayer.navidrome.core.model.AudioOutputBackendPreference
import com.amplayer.navidrome.core.model.MixerNegotiationStatus
import com.amplayer.navidrome.core.playback.categorizeAudioDeviceType
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean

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
    private val mixerNegotiator: UsbMixerNegotiator? = null,
    private val routedDeviceProvider: () -> AudioDeviceInfo? = { null },
    private val onAaudioStreamInfo: (AaudioStreamInfo) -> Unit = {},
    private val onOutputCreated: (AudioOutput, MixerNegotiationResult) -> Unit = { _, _ -> },
    private val onOutputReleased: (AudioOutput) -> Unit = {},
    private val onMixerInvalidated: () -> Unit = {},
    private val streamOffsetUsProvider: () -> Long = { 0L },
    private val onOutputStalledFallback: (lostBufferedMs: Long, resumePositionMs: Long?) -> Unit = { _, _ -> },
    private val deviceCategoryResolver: (AudioDeviceInfo?) -> AudioDeviceCategory? = { device ->
        device?.let { categorizeAudioDeviceType(it.type) }
    },
    private val deviceIdResolver: (AudioDeviceInfo?) -> Int? = { it?.id },
    private val mainThreadDispatcher: (() -> Unit) -> Unit = { action -> Handler(Looper.getMainLooper()).post(action) },
    private val elapsedRealtimeMs: () -> Long = SystemClock::elapsedRealtime,
    private val mixerStallTimeoutMs: Long = DEFAULT_MIXER_STALL_TIMEOUT_MS,
    private val stoppedTrackGraceMs: Long = DEFAULT_STOPPED_TRACK_GRACE_MS,
    private val deferMixerClearUntilReleased: (AudioOutput) -> Boolean = { it is AudioTrackAudioOutput },
    private val audioTrackPlayStateReader: (AudioOutput) -> Int? = { output ->
        (output as? AudioTrackAudioOutput)?.audioTrack?.let { track ->
            runCatching { track.playState }.getOrNull()
        }
    },
) : AudioOutputProvider {
    private val listeners = CopyOnWriteArraySet<AudioOutputProvider.Listener>()
    private val failedAaudioDeviceKeys = mutableSetOf<Int>()
    private val failedMixerDeviceKeys = mutableSetOf<Int>()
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
        val routing = routingStateProvider()
        val targetDevice = preferredDevice ?: routedDeviceProvider()
        // At unity speed AAudio does not use AudioTrack playback parameters. Strip the speed flag
        // before querying the fallback buffer size so AudioTrack's speed multiplier does not inflate
        // AAudio's buffer capacity into a multi-second native ring buffer.
        val stripPlaybackParams = formatConfig.enablePlaybackParameters &&
            canOpenAaudioFormat(formatConfig, routing, targetDevice)
        val requestConfig = if (stripPlaybackParams) {
            formatConfig.buildUpon().setEnablePlaybackParameters(false).build()
        } else {
            formatConfig
        }
        val config = fallback.getOutputConfig(requestConfig)
        if (canOpenAaudio(config, routing, targetDevice)) {
            return config.buildUpon().setUsePlaybackParameters(false).build()
        }
        return if (stripPlaybackParams) fallback.getOutputConfig(formatConfig) else config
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
        if (!config.usePlaybackParameters && canOpenAaudio(config, routing, targetDevice)) {
            mixerNegotiator?.clear()
            val category = deviceCategoryResolver(targetDevice)
            val requestedDeviceId = AaudioOutputRoutingDecision.resolveRequestedDeviceId(explicitDevice?.id)
            val channels = Integer.bitCount(config.channelMask)
            val frameBytes = Util.getPcmFrameSize(config.encoding, channels)
            val bufferCapacityFrames = capAaudioBufferCapacityFrames(
                requestedFrames = config.bufferSize / frameBytes,
                sampleRate = config.sampleRate,
            )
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
                bufferCapacityFrames = bufferCapacityFrames,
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
                return trackGeneration(
                    output = output,
                    config = config,
                    generation = generation,
                    route = route,
                    routing = routing,
                    mixerActive = false,
                    targetDeviceId = targetDeviceId,
                )
            }
            markAaudioFailed(generation, targetDeviceId)
        }

        val mixerDeviceKey = failureKeyFor(targetDeviceId)
        var mixer = if (mixerDeviceKey in failedMixerDeviceKeys) {
            mixerNegotiator?.clear()
            MixerNegotiationResult(
                MixerNegotiationStatus.FAILED_FALLBACK,
                detail = "USB mixer bypassed after stall on this device",
            )
        } else {
            mixerNegotiator?.negotiate(generation, targetDevice, config, routing) ?: noMixerResult()
        }
        val output = try {
            try {
                fallback.getAudioOutput(config)
            } catch (error: AudioOutputProvider.InitializationException) {
                if (mixer.selectedCandidate == null || mixerNegotiator?.clear(generation) != true) throw error
                failedMixerDeviceKeys += mixerDeviceKey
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
        // Pin the negotiated USB DAC sink directly on the underlying AudioOutput so AudioPolicy
        // routes the track to the same endpoint that owns the mixer lease.
        if (targetDevice != null && mixer.selectedCandidate != null) {
            runCatching { output.setPreferredDevice(targetDevice) }
        }
        val mixerActive = mixer.selectedCandidate != null
        dispatchForOutput(generation) {
            onOutputCreated(output, if (route == routingGeneration) mixer else noMixerResult())
        }
        return trackGeneration(
            output = output,
            config = config,
            generation = generation,
            route = route,
            routing = routing,
            mixerActive = mixerActive,
            targetDeviceId = targetDeviceId,
        )
    }

    private fun canOpenAaudioFormat(
        formatConfig: AudioOutputProvider.FormatConfig,
        routing: AaudioRoutingKey,
        device: AudioDeviceInfo?,
    ): Boolean {
        val category = deviceCategoryResolver(device)
        val format = formatConfig.format
        val contentType = formatConfig.audioAttributes.contentType
        if (!formatAllowsAaudio || formatConfig.virtualDeviceId != C.INDEX_UNSET ||
            formatConfig.audioAttributes.usage != C.USAGE_MEDIA ||
            (contentType != C.AUDIO_CONTENT_TYPE_MUSIC && contentType != C.AUDIO_CONTENT_TYPE_UNKNOWN) ||
            formatConfig.audioAttributes.flags != 0 || format.sampleRate <= 0 ||
            (format.channelCount != 1 && format.channelCount != 2) ||
            mixerNegotiator?.isAvailable() == true && shouldRequestUsbMixer(routing, category)
        ) return false
        return AaudioOutputRoutingDecision.shouldUseAaudio(
            preference = routing.preference,
            isBackendAvailable = nativeBackend::isAvailable,
            isOffload = formatConfig.enableOffload,
            isTunneling = formatConfig.enableTunneling,
            isPlaybackSpeedActive = routing.playbackSpeedActive,
            encoding = format.pcmEncoding,
            deviceCategory = category,
            directBypass = routing.directBypass,
            aaudioFallbackActive = failureKeyFor(deviceIdResolver(device)) in failedAaudioDeviceKeys,
        )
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
        config: AudioOutputProvider.OutputConfig,
        generation: Long,
        route: Long,
        routing: AaudioRoutingKey,
        mixerActive: Boolean,
        targetDeviceId: Int?,
    ): AudioOutput = object : ForwardingAudioOutput(output) {
        private val leaseCleared = AtomicBoolean(false)
        private val stallFallbackReported = AtomicBoolean(false)
        private val deferClear = mixerActive && deferMixerClearUntilReleased(output)
        private val channels = Integer.bitCount(config.channelMask).coerceAtLeast(1)
        private val frameBytes = Util.getPcmFrameSize(config.encoding, channels).coerceAtLeast(1)
        private val sampleRate = config.sampleRate.coerceAtLeast(1)
        private val releaseListener = object : AudioOutput.Listener {
            override fun onPositionAdvancing(playoutStartSystemTimeMs: Long) = Unit
            override fun onOffloadDataRequest() = Unit
            override fun onOffloadPresentationEnded() = Unit
            override fun onUnderrun() = Unit
            override fun onReleased() {
                clearGenerationLease()
            }
        }

        @Volatile
        private var isPlaying = false

        @Volatile
        private var hasAttemptedWrite = false

        @Volatile
        private var mixerStallTripped = false

        private var baselinePositionUs = -1L
        private var stallWatchStartMs = -1L
        private var writtenFrames = 0L
        private var currentBufferPtsUs = C.TIME_UNSET
        private var currentBufferConsumedFrames = 0L

        init {
            if (deferClear) {
                runCatching { output.addListener(releaseListener) }
            }
        }

        private fun clearGenerationLease() {
            if (!leaseCleared.compareAndSet(false, true)) return
            synchronized(this@AaudioAudioOutputProvider) {
                mixerNegotiator?.clear(generation)
                if (generation == outputGeneration) outputGeneration++
            }
        }

        private fun resetStallWatch() {
            baselinePositionUs = -1L
            stallWatchStartMs = -1L
        }

        private fun observePosition(posUs: Long, nowMs: Long = elapsedRealtimeMs()) {
            if (stallWatchStartMs < 0L || posUs != baselinePositionUs) {
                baselinePositionUs = posUs
                stallWatchStartMs = nowMs
            }
        }

        private fun checkMixerStalled(): Boolean {
            if (mixerStallTripped) return true
            val nowMs = elapsedRealtimeMs()
            val posUs = runCatching { super.getPositionUs() }.getOrDefault(0L)
            observePosition(posUs, nowMs)
            val elapsedMs = nowMs - stallWatchStartMs
            if (elapsedMs < 0L) return false
            val playState = audioTrackPlayStateReader(output)
            val stoppedWhilePlaying = playState == AudioTrack.PLAYSTATE_STOPPED && elapsedMs >= stoppedTrackGraceMs
            val headFrozen = posUs == baselinePositionUs && elapsedMs >= mixerStallTimeoutMs
            if (!stoppedWhilePlaying && !headFrozen) return false
            mixerStallTripped = true
            onMixerOutputStalled(generation, targetDeviceId)
            return true
        }

        override fun play() {
            super.play()
            if (mixerActive && !mixerStallTripped) {
                isPlaying = true
                if (hasAttemptedWrite && stallWatchStartMs < 0L) {
                    val posUs = runCatching { super.getPositionUs() }.getOrDefault(0L)
                    observePosition(posUs)
                }
            }
        }

        override fun pause() {
            isPlaying = false
            resetStallWatch()
            super.pause()
        }

        override fun stop() {
            isPlaying = false
            resetStallWatch()
            super.stop()
        }

        override fun flush() {
            isPlaying = false
            hasAttemptedWrite = false
            writtenFrames = 0L
            currentBufferPtsUs = C.TIME_UNSET
            currentBufferConsumedFrames = 0L
            stallFallbackReported.set(false)
            resetStallWatch()
            super.flush()
        }

        override fun write(
            buffer: ByteBuffer,
            encodedAccessUnitCount: Int,
            presentationTimeUs: Long,
        ): Boolean {
            if (mixerStallTripped) {
                throw AudioOutput.WriteException(AudioTrack.ERROR_DEAD_OBJECT, true)
            }
            val before = buffer.remaining()
            if (before > 0) {
                hasAttemptedWrite = true
            }
            val complete = super.write(buffer, encodedAccessUnitCount, presentationTimeUs)
            val consumed = (before - buffer.remaining()).coerceAtLeast(0)
            if (consumed > 0) {
                val consumedFrames = (consumed / frameBytes).toLong()
                if (presentationTimeUs != currentBufferPtsUs) {
                    currentBufferPtsUs = presentationTimeUs
                    currentBufferConsumedFrames = 0L
                }
                currentBufferConsumedFrames += consumedFrames
                writtenFrames += consumedFrames
            }
            if (mixerActive && isPlaying && hasAttemptedWrite && stallWatchStartMs < 0L) {
                val posUs = runCatching { super.getPositionUs() }.getOrDefault(0L)
                observePosition(posUs)
            }
            return complete
        }

        override fun getPositionUs(): Long {
            val posUs = super.getPositionUs()
            if (mixerActive && isPlaying && hasAttemptedWrite) {
                observePosition(posUs)
            }
            return posUs
        }

        override fun isStalled(): Boolean {
            val stalled = super.isStalled() || (mixerActive && isPlaying && hasAttemptedWrite && checkMixerStalled())
            if (stalled) {
                notifyStallFallbackIfNeeded()
            }
            return stalled
        }

        private fun notifyStallFallbackIfNeeded() {
            if (!stallFallbackReported.compareAndSet(false, true)) return
            val playedUs = runCatching { super.getPositionUs() }.getOrDefault(0L).coerceAtLeast(0L)
            val writtenUs = (writtenFrames * 1_000_000L) / sampleRate
            val lostUnplayedUs = (writtenUs - playedUs).coerceAtLeast(0L)
            val lostBufferedMs = lostUnplayedUs / 1_000L
            if (lostBufferedMs <= 0L) return
            val ptsUs = currentBufferPtsUs
            val resumePositionMs = if (ptsUs != C.TIME_UNSET) {
                val lastEndPtsUs = ptsUs + (currentBufferConsumedFrames * 1_000_000L) / sampleRate
                val mediaEndUs = lastEndPtsUs - streamOffsetUsProvider()
                if (mediaEndUs >= 0L) ((mediaEndUs - lostUnplayedUs) / 1_000L).coerceAtLeast(0L) else null
            } else {
                null
            }
            mainThreadDispatcher {
                if (!released) onOutputStalledFallback(lostBufferedMs, resumePositionMs)
            }
        }

        override fun canReuseAudioOutput(
            previousOutputConfig: AudioOutputProvider.OutputConfig,
            nextFormatConfig: AudioOutputProvider.FormatConfig,
            nextOutputConfig: AudioOutputProvider.OutputConfig,
        ): Boolean = synchronized(this@AaudioAudioOutputProvider) {
            !released && !mixerStallTripped && route == routingGeneration && routing == routingStateProvider() &&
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
            isPlaying = false
            resetStallWatch()
            try {
                super.release()
            } finally {
                if (!deferClear || mixerStallTripped) {
                    clearGenerationLease()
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
        failedMixerDeviceKeys.removeAll(disconnectedIds)
        failedMixerDeviceKeys.remove(DEFAULT_DEVICE_FAILURE_KEY)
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
    fun isMixerBlockedForDevice(deviceId: Int?): Boolean =
        failureKeyFor(deviceId) in failedMixerDeviceKeys

    @Synchronized
    private fun onMixerOutputStalled(generation: Long, targetDeviceId: Int?) {
        if (released || generation != outputGeneration) return
        failedMixerDeviceKeys += failureKeyFor(targetDeviceId)
        routingGeneration++
        mixerNegotiator?.clear(generation)
        dispatchForOutput(generation, onMixerInvalidated)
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
        failedMixerDeviceKeys.clear()
        listeners.clear()
        fallback.release()
    }

    internal companion object {
        const val DEFAULT_DEVICE_FAILURE_KEY = 0
        const val DEFAULT_MIXER_STALL_TIMEOUT_MS = 1_500L
        const val DEFAULT_STOPPED_TRACK_GRACE_MS = 500L
        const val MAX_AAUDIO_BUFFER_CAPACITY_MS = 250L
        const val MIN_AAUDIO_BUFFER_CAPACITY_FRAMES = 4_096

        fun capAaudioBufferCapacityFrames(requestedFrames: Int, sampleRate: Int): Int {
            val maxFrames = maxOf(
                ((sampleRate.coerceAtLeast(1).toLong() * MAX_AAUDIO_BUFFER_CAPACITY_MS) / 1_000L).toInt(),
                MIN_AAUDIO_BUFFER_CAPACITY_FRAMES,
            )
            return requestedFrames.coerceIn(1, maxFrames)
        }
    }
}
