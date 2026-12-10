package com.amplayer.navidrome.core.playback.output

import android.media.AudioDeviceInfo
import android.media.AudioTrack
import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.math.min

@UnstableApi
internal class AaudioAudioOutput(
    private val backend: AaudioNativeBackend,
    private val streamHandle: Long,
    internal val outputConfig: AudioOutputProvider.OutputConfig,
    private val routingSnapshot: AaudioRoutingKey,
    initialDeviceId: Int,
    private val onInfoUpdated: (AaudioStreamInfo) -> Unit,
    private val onReleased: () -> Unit,
    private val onRerouteRequested: () -> Unit,
    private val onStartFailed: () -> Unit = {},
    private val nanoTime: () -> Long = System::nanoTime,
) : AudioOutput {

    private val listeners = CopyOnWriteArraySet<AudioOutput.Listener>()
    private val channelCount = Integer.bitCount(outputConfig.channelMask).coerceAtLeast(1)
    private val frameBytes = Util.getPcmFrameSize(outputConfig.encoding, channelCount).coerceAtLeast(1)
    private val scratchArray = ByteArray(16 * 1024)

    @Volatile
    private var released = false

    @Volatile
    private var startFailed = false

    @Volatile
    private var hasWrittenAudio = false

    @Volatile
    private var hasAttemptedWrite = false

    @Volatile
    private var isPlaying = false

    private var stallBaselinePositionUs = -1L
    private var stallWatchStartNanos = -1L
    private var writtenFrames = 0L
    private var observedPlayheadAdvance = false

    @Volatile
    private var currentDeviceId = initialDeviceId

    @Volatile
    private var playbackParameters = PlaybackParameters.DEFAULT

    private var lastTelemetrySampleNanos = nanoTime()

    @Volatile
    private var lastInfo: AaudioStreamInfo? = backend.getStreamInfo(streamHandle)?.also(onInfoUpdated)

    val currentStreamInfo: AaudioStreamInfo?
        get() = lastInfo

    override fun play() {
        if (released) return
        val result = backend.play(streamHandle)
        if (result != AaudioNativeBridge.AAUDIO_OK) {
            isPlaying = false
            markStartFailed()
        } else {
            isPlaying = true
            if (hasAttemptedWrite && stallWatchStartNanos < 0L) {
                stallBaselinePositionUs = backend.getPositionUs(streamHandle).coerceAtLeast(0L)
                stallWatchStartNanos = nanoTime()
            }
        }
        refreshTelemetry()
    }

    override fun pause() {
        if (released) return
        isPlaying = false
        resetStallWatch()
        backend.pause(streamHandle)
        refreshTelemetry()
    }

    override fun write(
        buffer: ByteBuffer,
        encodedAccessUnitCount: Int,
        presentationTimeUs: Long,
    ): Boolean {
        if (released) {
            throw AudioOutput.WriteException(AudioTrack.ERROR_INVALID_OPERATION, false)
        }
        if (startFailed) {
            throw AudioOutput.WriteException(AudioTrack.ERROR_DEAD_OBJECT, true)
        }
        val remaining = buffer.remaining()
        if (remaining == 0) return true
        // AudioOutput requires complete PCM frames. Leaving a residue makes Media3 retry the
        // same bytes indefinitely, while consuming it would count a frame we never queued.
        if (remaining % frameBytes != 0) {
            throw AudioOutput.WriteException(AudioTrack.ERROR_BAD_VALUE, false)
        }
        hasAttemptedWrite = true
        if (isPlaying && stallWatchStartNanos < 0L) {
            stallBaselinePositionUs = backend.getPositionUs(streamHandle).coerceAtLeast(0L)
            stallWatchStartNanos = nanoTime()
        }

        val writeLimitBytes = computeStartupWriteLimitBytes(remaining)
        if (writeLimitBytes <= 0) {
            return false
        }

        val written = when {
            buffer.isDirect -> backend.write(
                handle = streamHandle,
                directBuffer = buffer,
                byteArray = null,
                offsetBytes = buffer.position(),
                sizeBytes = writeLimitBytes,
            )
            buffer.hasArray() -> backend.write(
                handle = streamHandle,
                directBuffer = null,
                byteArray = buffer.array(),
                offsetBytes = buffer.arrayOffset() + buffer.position(),
                sizeBytes = writeLimitBytes,
            )
            else -> {
                val chunk = min(writeLimitBytes, scratchArray.size - (scratchArray.size % frameBytes))
                if (chunk <= 0) {
                    0
                } else {
                    val savedPos = buffer.position()
                    buffer.get(scratchArray, 0, chunk)
                    buffer.position(savedPos)
                    backend.write(
                        handle = streamHandle,
                        directBuffer = null,
                        byteArray = scratchArray,
                        offsetBytes = 0,
                        sizeBytes = chunk,
                    )
                }
            }
        }

        if (written == AaudioNativeBridge.WRITE_ERROR_DISCONNECTED) {
            if (!hasWrittenAudio) {
                markStartFailed()
            }
            refreshTelemetry()
            throw AudioOutput.WriteException(AudioTrack.ERROR_DEAD_OBJECT, true)
        }
        if (written < 0 || written > writeLimitBytes || written % frameBytes != 0) {
            throw AudioOutput.WriteException(AudioTrack.ERROR_INVALID_OPERATION, false)
        }
        if (written > 0) {
            hasWrittenAudio = true
            writtenFrames += (written / frameBytes).toLong()
            buffer.position(buffer.position() + written)
            val now = nanoTime()
            if (isPlaying && stallWatchStartNanos < 0L) {
                stallBaselinePositionUs = backend.getPositionUs(streamHandle).coerceAtLeast(0L)
                stallWatchStartNanos = now
            }
            // Use the existing playback work to sample. Backpressure retries and idle time do
            // not trigger a stats JNI call or schedule any extra work.
            if (now - lastTelemetrySampleNanos >= TELEMETRY_INTERVAL_NANOS) {
                refreshTelemetry(now)
            }
        }

        return !buffer.hasRemaining()
    }

    override fun flush() {
        if (released) return
        isPlaying = false
        hasWrittenAudio = false
        hasAttemptedWrite = false
        writtenFrames = 0L
        observedPlayheadAdvance = false
        resetStallWatch()
        val result = backend.flush(streamHandle)
        if (result != AaudioNativeBridge.AAUDIO_OK) {
            markStartFailed()
        }
        refreshTelemetry()
    }

    override fun stop() {
        if (released) return
        isPlaying = false
        resetStallWatch()
        // The native stream keeps consuming PCM until getPositionUs observes playout of the tail.
        backend.stop(streamHandle)
        refreshTelemetry()
    }

    override fun release() {
        if (released) return
        released = true
        isPlaying = false
        resetStallWatch()
        backend.close(streamHandle)
        onReleased()
        listeners.forEach { it.onReleased() }
        listeners.clear()
    }

    override fun setVolume(volume: Float) {
        if (released) return
        backend.setVolume(streamHandle, volume)
    }

    override fun isOffloadedPlayback(): Boolean = false

    override fun getAudioSessionId(): Int {
        val id = lastInfo?.sessionId ?: 0
        return if (id > 0) id else C.AUDIO_SESSION_ID_UNSET
    }

    override fun getSampleRate(): Int =
        lastInfo?.sampleRate?.takeIf { it > 0 } ?: outputConfig.sampleRate

    override fun getBufferSizeInFrames(): Long =
        (lastInfo?.bufferSizeFrames?.toLong() ?: (outputConfig.bufferSize / frameBytes).toLong())
            .coerceAtLeast(1L)

    override fun getPositionUs(): Long {
        if (released) return 0L
        val pos = backend.getPositionUs(streamHandle).coerceAtLeast(0L)
        if (pos > 0L) {
            observedPlayheadAdvance = true
        }
        if (isPlaying && hasAttemptedWrite) {
            observePositionProgress(pos)
        }
        return pos
    }

    override fun getPlaybackParameters(): PlaybackParameters = playbackParameters

    override fun isStalled(): Boolean =
        when {
            released -> false
            startFailed -> true
            backend.isStalled(streamHandle) -> true
            isPlaying && hasAttemptedWrite && checkPlayheadStalled() -> true
            else -> false
        }

    override fun addListener(listener: AudioOutput.Listener) {
        listeners.add(listener)
    }

    override fun removeListener(listener: AudioOutput.Listener) {
        listeners.remove(listener)
    }

    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {
        this.playbackParameters = playbackParameters
        if (playbackParameters != PlaybackParameters.DEFAULT) {
            // AAudio does not run Sonic time-stretching; request sink reconfiguration to AudioTrack.
            onRerouteRequested()
        }
    }

    override fun setOffloadDelayPadding(delayInFrames: Int, paddingInFrames: Int) = Unit

    override fun setOffloadEndOfStream() = Unit

    override fun attachAuxEffect(effectId: Int) = Unit

    override fun setAuxEffectSendLevel(level: Float) = Unit

    override fun setPreferredDevice(audioDeviceInfo: AudioDeviceInfo?) {
        val nextId = audioDeviceInfo?.id ?: 0
        if (nextId != currentDeviceId) {
            currentDeviceId = nextId
            onRerouteRequested()
        }
    }

    override fun canReuseAudioOutput(
        previousOutputConfig: AudioOutputProvider.OutputConfig,
        nextFormatConfig: AudioOutputProvider.FormatConfig,
        nextOutputConfig: AudioOutputProvider.OutputConfig,
    ): Boolean {
        if (released || startFailed) return false
        if (previousOutputConfig != nextOutputConfig) return false
        val nextDeviceId = nextFormatConfig.preferredDevice?.id ?: 0
        return nextDeviceId == currentDeviceId && routingSnapshot == AaudioRoutingKey(
            preference = routingSnapshot.preference,
            directBypass = routingSnapshot.directBypass,
            playbackSpeedActive = nextFormatConfig.enablePlaybackParameters && playbackParameters != PlaybackParameters.DEFAULT,
        )
    }

    fun matchesRouting(currentKey: AaudioRoutingKey): Boolean = routingSnapshot == currentKey

    private fun markStartFailed() {
        val firstFailure = synchronized(this) {
            if (startFailed) {
                false
            } else {
                startFailed = true
                true
            }
        }
        if (firstFailure) {
            onStartFailed()
            onRerouteRequested()
        }
    }

    private fun refreshTelemetry(now: Long = nanoTime()) {
        if (released) return
        lastTelemetrySampleNanos = now
        val updated = backend.getStreamInfo(streamHandle) ?: return
        val previous = lastInfo
        if (updated == previous) return
        lastInfo = updated
        onInfoUpdated(updated)
        if (updated.xRunCount > (previous?.xRunCount ?: 0)) {
            listeners.forEach { it.onUnderrun() }
        }
    }

    private fun resetStallWatch() {
        stallBaselinePositionUs = -1L
        stallWatchStartNanos = -1L
    }

    private fun observePositionProgress(positionUs: Long, now: Long = nanoTime()) {
        if (stallWatchStartNanos < 0L || positionUs != stallBaselinePositionUs) {
            stallBaselinePositionUs = positionUs
            stallWatchStartNanos = now
        }
    }

    private fun checkPlayheadStalled(): Boolean {
        val now = nanoTime()
        val pos = backend.getPositionUs(streamHandle).coerceAtLeast(0L)
        observePositionProgress(pos, now)
        val elapsed = now - stallWatchStartNanos
        if (elapsed >= STALL_TIMEOUT_NANOS && pos == stallBaselinePositionUs) {
            markStartFailed()
            return true
        }
        return false
    }

    /**
     * Bounds unplayed PCM queued before the native AAudio playhead moves so a stalled stream
     * applies backpressure early instead of draining seconds of decoded audio into the ring buffer.
     */
    private fun computeStartupWriteLimitBytes(remainingBytes: Int): Int {
        if (observedPlayheadAdvance) return remainingBytes
        val maxStartupFrames = maxStartupPrimingFrames()
        val remainingFrames = (remainingBytes / frameBytes).toLong()
        if (writtenFrames + remainingFrames <= maxStartupFrames) return remainingBytes
        val posUs = backend.getPositionUs(streamHandle).coerceAtLeast(0L)
        if (posUs > 0L) {
            observedPlayheadAdvance = true
            if (isPlaying && hasAttemptedWrite) {
                observePositionProgress(posUs)
            }
            return remainingBytes
        }
        val headroomFrames = (maxStartupFrames - writtenFrames).coerceAtLeast(0L)
        if (headroomFrames <= 0L) return 0
        return min(remainingBytes.toLong(), headroomFrames * frameBytes.toLong()).toInt()
    }

    private fun maxStartupPrimingFrames(): Long {
        val rate = getSampleRate().coerceAtLeast(1).toLong()
        val ceilingFrames = maxOf(rate * MAX_STARTUP_PRIMING_MS / 1_000L, MIN_STARTUP_PRIMING_FRAMES)
        val targetFrames = maxOf(getBufferSizeInFrames() * 2L, rate * DEFAULT_STARTUP_PRIMING_MS / 1_000L)
        return targetFrames.coerceAtMost(ceilingFrames)
    }

    private companion object {
        const val TELEMETRY_INTERVAL_NANOS = 1_000_000_000L
        const val STALL_TIMEOUT_NANOS = 1_500_000_000L
        const val DEFAULT_STARTUP_PRIMING_MS = 250L
        const val MAX_STARTUP_PRIMING_MS = 500L
        const val MIN_STARTUP_PRIMING_FRAMES = 4_096L
    }
}
