package com.amplayer.navidrome.core.playback.output

import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioTrack
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioSink
import com.amplayer.navidrome.core.model.AudioDeviceCategory
import com.amplayer.navidrome.core.model.AudioOutputBackendPreference
import com.amplayer.navidrome.core.model.MixerNegotiationStatus
import com.amplayer.navidrome.core.playback.PlaybackEngine
import com.amplayer.navidrome.core.playback.dsp.DspProcessorChain
import com.amplayer.navidrome.core.playback.dsp.PcmOutputProvider
import com.amplayer.navidrome.core.playback.dsp.PlaybackPcmSink
import com.amplayer.navidrome.core.playback.dsp.WideIntegerPcmChain
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@UnstableApi
class PlaybackStallJumpFixTest {

    @Test
    fun aaudioGetOutputConfigStripsPlaybackParamsAndCapsNativeBufferCapacity() {
        val observedEnablePlaybackParams = mutableListOf<Boolean>()
        val openedCapacities = mutableListOf<Int>()
        var preference = AudioOutputBackendPreference.AAUDIO_LOW_LATENCY

        // Mirrors Media3 DefaultAudioTrackBufferSizeProvider multiplying buffer size by 8x
        // whenever enablePlaybackParameters is true.
        val speedSensitiveFallback = Proxy.newProxyInstance(
            AudioOutputProvider::class.java.classLoader,
            arrayOf(AudioOutputProvider::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getOutputConfig" -> {
                    val req = args[0] as AudioOutputProvider.FormatConfig
                    observedEnablePlaybackParams += req.enablePlaybackParameters
                    val frameBytes = 8 // stereo PCM_FLOAT
                    val baseFrames = req.format.sampleRate / 4 // 250 ms
                    val frames = if (req.enablePlaybackParameters) baseFrames * 8 else baseFrames
                    AudioOutputProvider.OutputConfig.Builder()
                        .setEncoding(req.format.pcmEncoding)
                        .setSampleRate(req.format.sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .setBufferSize(frames * frameBytes)
                        .setUsePlaybackParameters(req.enablePlaybackParameters)
                        .setAudioAttributes(musicAttributes())
                        .build()
                }
                "getAudioOutput" -> FakeTrackOutput()
                "hasPendingReleases" -> false
                else -> null
            }
        } as AudioOutputProvider

        val backend = TestAaudioBackend(
            onOpen = { _, _, _, _, _, _, _, capacity ->
                openedCapacities += capacity
                101L
            },
        )
        val provider = AaudioAudioOutputProvider(
            fallback = speedSensitiveFallback,
            nativeBackend = backend,
            routingStateProvider = { AaudioRoutingKey(preference, directBypass = false, playbackSpeedActive = false) },
            mainThreadDispatcher = { it() },
        )

        val float48kRequest = formatConfig(sampleRate = 48_000, enablePlaybackParameters = true)
        val aaudioConfig = provider.getOutputConfig(float48kRequest)
        assertEquals(listOf(false), observedEnablePlaybackParams)
        assertFalse(aaudioConfig.usePlaybackParameters)
        assertEquals(12_000 * 8, aaudioConfig.bufferSize)

        // Even if an upstream OutputConfig arrives with a 6-second bufferSize (e.g. 288,000 frames),
        // AAudio openStream must cap bufferCapacityFrames to 250 ms (12,000 frames at 48 kHz).
        val oversizedConfig = aaudioConfig.buildUpon().setBufferSize(288_000 * 8).build()
        val output = provider.getAudioOutput(oversizedConfig)
        assertEquals(listOf(12_000), openedCapacities)
        output.release()

        // High sample rates scale proportionally to 250 ms.
        assertEquals(24_000, AaudioAudioOutputProvider.capAaudioBufferCapacityFrames(1_000_000, 96_000))
        assertEquals(48_000, AaudioAudioOutputProvider.capAaudioBufferCapacityFrames(1_000_000, 192_000))
        assertEquals(4_096, AaudioAudioOutputProvider.capAaudioBufferCapacityFrames(100_000, 8_000))

        // When AAudio is bypassed (standard AudioTrack mode), playback parameters remain enabled.
        preference = AudioOutputBackendPreference.AUDIOTRACK_STANDARD
        val trackConfig = provider.getOutputConfig(float48kRequest)
        assertEquals(listOf(false, true), observedEnablePlaybackParams)
        assertTrue(trackConfig.usePlaybackParameters)
        provider.release()
    }

    @Test
    fun aaudioStartupWritePacingStopsFrozenPlayheadFromConsumingMultiSecondPcm() {
        var nowNanos = 1_000_000_000L
        var startFailedCount = 0
        val backend = TestAaudioBackend(sampleRate = 48_000, bufferSizeFrames = 192)
        val output = AaudioAudioOutput(
            backend = backend,
            streamHandle = 1L,
            outputConfig = stereoFloatConfig(sampleRate = 48_000, bufferSizeBytes = 12_000 * 8),
            routingSnapshot = AaudioRoutingKey(AudioOutputBackendPreference.AAUDIO_LOW_LATENCY, false, false),
            initialDeviceId = 0,
            onInfoUpdated = {},
            onReleased = {},
            onRerouteRequested = {},
            onStartFailed = { startFailedCount++ },
            nanoTime = { nowNanos },
        )

        output.play()

        // Pump 15 seconds of 100 ms PCM chunks (4,800 frames = 38,400 bytes each) while playhead stays at 0.
        val chunkBytes = 4_800 * 8
        var acceptedCalls = 0
        var rejectedCalls = 0
        repeat(150) { index ->
            val buf = ByteBuffer.allocateDirect(chunkBytes)
            val completed = output.write(buf, 1, index * 100_000L)
            if (completed) {
                acceptedCalls++
            } else {
                rejectedCalls++
            }
        }

        // At 48 kHz, startup priming ceiling is 250 ms = 12,000 frames = 96,000 bytes (2.5 chunks).
        assertEquals(96_000L, backend.totalBytesWritten)
        assertEquals(2, acceptedCalls)
        assertEquals(148, rejectedCalls)
        assertFalse(output.isStalled())

        // After 1.5s with frozen playhead, stall watchdog trips and marks start failed.
        nowNanos += 1_500_000_000L
        assertTrue(output.isStalled())
        assertEquals(1, startFailedCount)
        output.release()
    }

    @Test
    fun aaudioStartupWritePacingUnlocksWhenPlayheadAdvancesAndReengagesAfterFlush() {
        val backend = TestAaudioBackend(sampleRate = 48_000, bufferSizeFrames = 192)
        val output = AaudioAudioOutput(
            backend = backend,
            streamHandle = 1L,
            outputConfig = stereoFloatConfig(sampleRate = 48_000, bufferSizeBytes = 12_000 * 8),
            routingSnapshot = AaudioRoutingKey(AudioOutputBackendPreference.AAUDIO_LOW_LATENCY, false, false),
            initialDeviceId = 0,
            onInfoUpdated = {},
            onReleased = {},
            onRerouteRequested = {},
        )
        output.play()

        // Fill the 250 ms startup priming ceiling (96,000 bytes) with playhead frozen at 0.
        val fullPrime = ByteBuffer.allocateDirect(96_000)
        assertTrue(output.write(fullPrime, 1, 0L))
        val blockedChunk = ByteBuffer.allocateDirect(38_400)
        assertFalse(output.write(blockedChunk, 1, 250_000L))
        assertEquals(0, blockedChunk.position())

        // Once the native playhead advances past 0, writes proceed unthrottled.
        backend.positionUs = 20_000L
        assertTrue(output.write(blockedChunk, 1, 250_000L))
        assertEquals(38_400, blockedChunk.position())
        repeat(20) { idx ->
            assertTrue(output.write(ByteBuffer.allocateDirect(38_400), 1, 350_000L + idx * 100_000L))
        }

        // flush() resets both writtenFrames and observedPlayheadAdvance so the next start is protected again.
        output.flush()
        backend.positionUs = 0L
        backend.totalBytesWritten = 0L
        output.play()
        assertTrue(output.write(ByteBuffer.allocateDirect(96_000), 1, 0L))
        assertFalse(output.write(ByteBuffer.allocateDirect(38_400), 1, 250_000L))
        assertEquals(96_000L, backend.totalBytesWritten)
        output.release()
    }

    @Test
    fun stalledAaudioOutputReportsExactLostBufferedMsAndPreStallResumePosition() {
        var streamOffsetUs = 1_000_000_000_000L
        val stallEvents = mutableListOf<Pair<Long, Long?>>()
        val backend = TestAaudioBackend(sampleRate = 48_000, bufferSizeFrames = 192)
        val provider = AaudioAudioOutputProvider(
            fallback = staticFallbackProvider(stereoFloatConfig(sampleRate = 48_000, bufferSizeBytes = 12_000 * 8)),
            nativeBackend = backend,
            routingStateProvider = { AaudioRoutingKey(AudioOutputBackendPreference.AAUDIO_LOW_LATENCY, false, false) },
            streamOffsetUsProvider = { streamOffsetUs },
            onOutputStalledFallback = { lostMs, resumeMs -> stallEvents += lostMs to resumeMs },
            mainThreadDispatcher = { it() },
        )

        // Scenario A: Fresh track start at 0:00 -> stalls after writing 250 ms -> resume at 0 ms.
        val first = provider.getAudioOutput(stereoFloatConfig(sampleRate = 48_000, bufferSizeBytes = 12_000 * 8))
        first.play()
        assertTrue(first.write(ByteBuffer.allocateDirect(48_000), 1, streamOffsetUs + 0L))
        assertTrue(first.write(ByteBuffer.allocateDirect(48_000), 1, streamOffsetUs + 125_000L))
        backend.stalled = true
        assertTrue(first.isStalled())
        // Repeated isStalled() polls must not duplicate the fallback notification.
        assertTrue(first.isStalled())
        assertEquals(listOf(250L to 0L), stallEvents)
        first.release()

        // Scenario B: Cold-relaunch mid-track resume at 0:30 -> stalls after writing 200 ms -> resume at 30_000 ms.
        provider.onRouteChanged(deviceId = null, disconnectedIds = emptySet())
        backend.stalled = false
        streamOffsetUs = 2_000_000_000_000L
        val second = provider.getAudioOutput(stereoFloatConfig(sampleRate = 48_000, bufferSizeBytes = 12_000 * 8))
        second.play()
        // 200 ms at 48 kHz stereo float = 9,600 frames = 76,800 bytes.
        assertTrue(second.write(ByteBuffer.allocateDirect(76_800), 1, streamOffsetUs + 30_000_000L))
        backend.stalled = true
        assertTrue(second.isStalled())
        assertEquals(listOf(250L to 0L, 200L to 30_000L), stallEvents)
        second.release()
        provider.release()
    }

    @Test
    fun stalledUsbMixerOutputReportsExactLostBufferedMsAndPreStallResumePosition() {
        var nowMs = 1_000L
        val streamOffsetUs = 1_000_000_000_000L
        val stallEvents = mutableListOf<Pair<Long, Long?>>()
        val track = FakeTrackOutput()
        val negotiator = object : UsbMixerNegotiator {
            override fun isAvailable(): Boolean = true
            override fun negotiate(
                generation: Long,
                device: AudioDeviceInfo?,
                config: AudioOutputProvider.OutputConfig,
                routing: AaudioRoutingKey,
            ): MixerNegotiationResult = MixerNegotiationResult(
                status = MixerNegotiationStatus.BIT_PERFECT_ACTIVE,
                selectedCandidate = MixerCandidate(
                    sampleRateHz = 48_000,
                    encoding = C.ENCODING_PCM_FLOAT,
                    channelMask = AudioFormat.CHANNEL_OUT_STEREO,
                    isBitPerfect = true,
                ),
                deviceId = 4100,
            )

            override fun clear(generation: Long?): Boolean = true
            override fun onRouteChanged(deviceId: Int?, disconnectedIds: Set<Int>) = Unit
        }
        val provider = AaudioAudioOutputProvider(
            fallback = staticFallbackProvider(stereoFloatConfig(sampleRate = 48_000, bufferSizeBytes = 72_000 * 8), track),
            routingStateProvider = { AaudioRoutingKey(AudioOutputBackendPreference.ANDROID14_BIT_PERFECT, true, false) },
            mixerNegotiator = negotiator,
            streamOffsetUsProvider = { streamOffsetUs },
            onOutputStalledFallback = { lostMs, resumeMs -> stallEvents += lostMs to resumeMs },
            deviceCategoryResolver = { AudioDeviceCategory.USB_DAC },
            deviceIdResolver = { 4100 },
            mainThreadDispatcher = { it() },
            elapsedRealtimeMs = { nowMs },
            mixerStallTimeoutMs = 1_500L,
            deferMixerClearUntilReleased = { false },
            audioTrackPlayStateReader = { AudioTrack.PLAYSTATE_PLAYING },
        )

        val output = provider.getAudioOutput(stereoFloatConfig(sampleRate = 48_000, bufferSizeBytes = 72_000 * 8))
        output.play()
        // Write 1,500 ms starting at 12,000 ms (72,000 frames * 8 bytes = 576,000 bytes).
        assertTrue(output.write(ByteBuffer.allocateDirect(576_000), 1, streamOffsetUs + 12_000_000L))
        // Playhead advances 500 ms (to 12.5s), then freezes for 1.5s.
        track.currentPositionUs = 500_000L
        assertEquals(500_000L, output.getPositionUs())
        nowMs += 1_500L
        assertTrue(output.isStalled())
        assertTrue(output.isStalled())

        assertEquals(listOf(1_000L to 12_500L), stallEvents)
        output.release()
        provider.release()
    }

    @Test
    fun resolveStallRecoveryTargetMsHandlesOrderingsAndGuardsStaleCallbacks() {
        // Ordering A: Main thread runs before ExoPlayer publishes the jumped position.
        assertEquals(
            0L,
            PlaybackEngine.resolveStallRecoveryTargetMs(
                currentPositionMs = 0L,
                lostBufferedMs = 250L,
                resumePositionMs = 0L,
                durationMs = 200_000L,
            ),
        )
        assertEquals(
            30_000L,
            PlaybackEngine.resolveStallRecoveryTargetMs(
                currentPositionMs = 30_000L,
                lostBufferedMs = 1_500L,
                resumePositionMs = 30_000L,
                durationMs = 200_000L,
            ),
        )

        // Ordering B: Main thread runs after DefaultAudioSink flushed and jumped forward.
        assertEquals(
            0L,
            PlaybackEngine.resolveStallRecoveryTargetMs(
                currentPositionMs = 1_500L,
                lostBufferedMs = 1_500L,
                resumePositionMs = 0L,
                durationMs = 200_000L,
            ),
        )
        assertEquals(
            30_000L,
            PlaybackEngine.resolveStallRecoveryTargetMs(
                currentPositionMs = 31_500L,
                lostBufferedMs = 1_500L,
                resumePositionMs = 30_000L,
                durationMs = 200_000L,
            ),
        )

        // Fallback when resumePositionMs is unavailable.
        assertEquals(
            300L,
            PlaybackEngine.resolveStallRecoveryTargetMs(
                currentPositionMs = 1_500L,
                lostBufferedMs = 1_200L,
                resumePositionMs = null,
                durationMs = 200_000L,
            ),
        )

        // Negligible buffer (< 100 ms) is ignored.
        assertNull(
            PlaybackEngine.resolveStallRecoveryTargetMs(
                currentPositionMs = 50L,
                lostBufferedMs = 50L,
                resumePositionMs = 0L,
                durationMs = 200_000L,
            ),
        )

        // Stale callback from a previous track must never seek forward.
        assertNull(
            PlaybackEngine.resolveStallRecoveryTargetMs(
                currentPositionMs = 0L,
                lostBufferedMs = 500L,
                resumePositionMs = 80_000L,
                durationMs = 200_000L,
            ),
        )

        // Stale callback far behind current playback is ignored.
        assertNull(
            PlaybackEngine.resolveStallRecoveryTargetMs(
                currentPositionMs = 60_000L,
                lostBufferedMs = 500L,
                resumePositionMs = 0L,
                durationMs = 200_000L,
            ),
        )
    }

    @Test
    fun resolveStallRecoveryTargetMsHandlesUnknownAndShortDurations() {
        // Unknown durations (0, -1, C.TIME_UNSET) fall back to bounding by safeCurrentMs.
        for (unknownDuration in listOf(0L, -1L, C.TIME_UNSET)) {
            assertEquals(
                "Unknown duration $unknownDuration should preserve valid rewind target",
                12_000L,
                PlaybackEngine.resolveStallRecoveryTargetMs(
                    currentPositionMs = 13_000L,
                    lostBufferedMs = 1_000L,
                    resumePositionMs = 12_000L,
                    durationMs = unknownDuration,
                ),
            )
        }

        // Positive duration shorter than currentPositionMs clamps the resolved target to durationMs.
        assertEquals(
            10_000L,
            PlaybackEngine.resolveStallRecoveryTargetMs(
                currentPositionMs = 12_500L,
                lostBufferedMs = 1_000L,
                resumePositionMs = 11_500L,
                durationMs = 10_000L,
            ),
        )
    }

    @Test
    fun resolveStallRecoveryTargetMsRejectsCorruptedNegativeInputs() {
        // Negative currentPositionMs coerces to 0L.
        assertEquals(
            0L,
            PlaybackEngine.resolveStallRecoveryTargetMs(
                currentPositionMs = -500L,
                lostBufferedMs = 500L,
                resumePositionMs = 0L,
                durationMs = 180_000L,
            ),
        )

        // Negative resumePositionMs (including Long.MIN_VALUE and C.TIME_UNSET) must be rejected without overflow.
        for (corruptedResume in listOf(-1L, Long.MIN_VALUE, C.TIME_UNSET)) {
            assertNull(
                "Corrupted negative resumePositionMs=$corruptedResume must return null",
                PlaybackEngine.resolveStallRecoveryTargetMs(
                    currentPositionMs = 10_000L,
                    lostBufferedMs = 1_000L,
                    resumePositionMs = corruptedResume,
                    durationMs = 180_000L,
                ),
            )
        }

        // Negative lostBufferedMs is rejected.
        assertNull(
            PlaybackEngine.resolveStallRecoveryTargetMs(
                currentPositionMs = 10_000L,
                lostBufferedMs = -500L,
                resumePositionMs = 9_500L,
                durationMs = 180_000L,
            ),
        )
    }

    @Test
    fun resolveStallRecoveryTargetMsEnforcesExactThresholdBoundaries() {
        // Minimum lostBufferedMs threshold: 99ms rejected, 100ms accepted.
        assertNull(
            PlaybackEngine.resolveStallRecoveryTargetMs(
                currentPositionMs = 10_000L,
                lostBufferedMs = 99L,
                resumePositionMs = 9_901L,
                durationMs = 180_000L,
            ),
        )
        assertEquals(
            9_900L,
            PlaybackEngine.resolveStallRecoveryTargetMs(
                currentPositionMs = 10_000L,
                lostBufferedMs = 100L,
                resumePositionMs = 9_900L,
                durationMs = 180_000L,
            ),
        )

        // Backward tolerance boundary: deltaMs = -100L accepted and clamped to boundedMax; -101L rejected.
        assertEquals(
            10_000L,
            PlaybackEngine.resolveStallRecoveryTargetMs(
                currentPositionMs = 10_000L,
                lostBufferedMs = 500L,
                resumePositionMs = 10_100L,
                durationMs = 180_000L,
            ),
        )
        assertNull(
            PlaybackEngine.resolveStallRecoveryTargetMs(
                currentPositionMs = 10_000L,
                lostBufferedMs = 500L,
                resumePositionMs = 10_101L,
                durationMs = 180_000L,
            ),
        )

        // Forward drift tolerance boundary: deltaMs = lostBufferedMs + 2_000L accepted; + 2_001L rejected.
        assertEquals(
            7_500L,
            PlaybackEngine.resolveStallRecoveryTargetMs(
                currentPositionMs = 10_000L,
                lostBufferedMs = 500L,
                resumePositionMs = 7_500L,
                durationMs = 180_000L,
            ),
        )
        assertNull(
            PlaybackEngine.resolveStallRecoveryTargetMs(
                currentPositionMs = 10_000L,
                lostBufferedMs = 500L,
                resumePositionMs = 7_499L,
                durationMs = 180_000L,
            ),
        )
    }

    @Test
    fun resolveStallRecoveryTargetMsIsOverflowSafeAndNeverSeeksForwardAcrossRepeatedStalls() {
        // Extreme Long.MAX_VALUE inputs must never wrap around.
        assertEquals(
            Long.MAX_VALUE - 500L,
            PlaybackEngine.resolveStallRecoveryTargetMs(
                currentPositionMs = Long.MAX_VALUE,
                lostBufferedMs = Long.MAX_VALUE,
                resumePositionMs = Long.MAX_VALUE - 500L,
                durationMs = Long.MAX_VALUE,
            ),
        )
        assertEquals(
            0L,
            PlaybackEngine.resolveStallRecoveryTargetMs(
                currentPositionMs = 50_000L,
                lostBufferedMs = Long.MAX_VALUE,
                resumePositionMs = null,
                durationMs = 180_000L,
            ),
        )

        // Repeated stall error-recovery invariant: resolved target always stays within 0L..safeCurrentMs.
        var playheadMs = 45_000L
        val stallLostSamples = listOf(150L, 600L, 1_400L, 900L, 2_000L)
        for (lostMs in stallLostSamples) {
            val target = PlaybackEngine.resolveStallRecoveryTargetMs(
                currentPositionMs = playheadMs,
                lostBufferedMs = lostMs,
                resumePositionMs = (playheadMs - lostMs + 50L).coerceAtLeast(0L),
                durationMs = 180_000L,
            )
            assertTrue("Target must be non-null and within 0..$playheadMs, got $target", target != null && target in 0L..playheadMs)
            playheadMs = target!!
        }
    }

    @Test
    fun playbackPcmSinkForwardsOutputStreamOffsetUpdates() {
        val observedOffsets = mutableListOf<Long>()
        val delegateSink = Proxy.newProxyInstance(
            AudioSink::class.java.classLoader,
            arrayOf(AudioSink::class.java),
        ) { _, method, _ ->
            when (method.returnType) {
                Boolean::class.javaPrimitiveType -> false
                Int::class.javaPrimitiveType -> 0
                Long::class.javaPrimitiveType -> 0L
                else -> null
            }
        } as AudioSink
        val sink = PlaybackPcmSink(
            sink = delegateSink,
            outputs = PcmOutputProvider(staticFallbackProvider(stereoFloatConfig()), DspProcessorChain()),
            pcmChain = WideIntegerPcmChain(),
            onOutputStreamOffsetChanged = observedOffsets::add,
        )
        sink.setOutputStreamOffsetUs(1_000_000_000_000L)
        sink.setOutputStreamOffsetUs(1_240_000_000_000L)
        assertEquals(listOf(1_000_000_000_000L, 1_240_000_000_000L), observedOffsets)
    }

    private fun musicAttributes(): AudioAttributes = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
        .build()

    private fun formatConfig(
        sampleRate: Int = 48_000,
        enablePlaybackParameters: Boolean = false,
    ): AudioOutputProvider.FormatConfig = AudioOutputProvider.FormatConfig.Builder(
        Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setSampleRate(sampleRate)
            .setChannelCount(2)
            .setPcmEncoding(C.ENCODING_PCM_FLOAT)
            .build(),
    )
        .setAudioAttributes(musicAttributes())
        .setEnablePlaybackParameters(enablePlaybackParameters)
        .build()

    private fun stereoFloatConfig(
        sampleRate: Int = 48_000,
        bufferSizeBytes: Int = 96_000,
    ): AudioOutputProvider.OutputConfig = AudioOutputProvider.OutputConfig.Builder()
        .setEncoding(C.ENCODING_PCM_FLOAT)
        .setSampleRate(sampleRate)
        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
        .setBufferSize(bufferSizeBytes)
        .setAudioAttributes(musicAttributes())
        .build()

    private fun staticFallbackProvider(
        outputConfig: AudioOutputProvider.OutputConfig,
        output: AudioOutput = FakeTrackOutput(),
    ): AudioOutputProvider = Proxy.newProxyInstance(
        AudioOutputProvider::class.java.classLoader,
        arrayOf(AudioOutputProvider::class.java),
    ) { _, method, _ ->
        when (method.name) {
            "getOutputConfig" -> outputConfig
            "getAudioOutput" -> output
            "hasPendingReleases" -> false
            else -> null
        }
    } as AudioOutputProvider

    private class FakeTrackOutput : AudioOutput {
        private val listeners = mutableListOf<AudioOutput.Listener>()
        var currentPositionUs: Long = 0L

        override fun write(buffer: ByteBuffer, encodedAccessUnitCount: Int, presentationTimeUs: Long): Boolean {
            buffer.position(buffer.limit())
            return true
        }

        override fun play() = Unit
        override fun pause() = Unit
        override fun flush() = Unit
        override fun stop() = Unit
        override fun release() = Unit
        override fun setVolume(volume: Float) = Unit
        override fun isOffloadedPlayback(): Boolean = false
        override fun getAudioSessionId(): Int = C.AUDIO_SESSION_ID_UNSET
        override fun getSampleRate(): Int = 48_000
        override fun getBufferSizeInFrames(): Long = 4_096L
        override fun getPositionUs(): Long = currentPositionUs
        override fun getPlaybackParameters(): PlaybackParameters = PlaybackParameters.DEFAULT
        override fun isStalled(): Boolean = false
        override fun addListener(listener: AudioOutput.Listener) { listeners += listener }
        override fun removeListener(listener: AudioOutput.Listener) { listeners -= listener }
        override fun setPlaybackParameters(playbackParameters: PlaybackParameters) = Unit
        override fun setOffloadDelayPadding(delayInFrames: Int, paddingInFrames: Int) = Unit
        override fun setOffloadEndOfStream() = Unit
        override fun attachAuxEffect(effectId: Int) = Unit
        override fun setAuxEffectSendLevel(level: Float) = Unit
        override fun setPreferredDevice(audioDeviceInfo: AudioDeviceInfo?) = Unit
    }

    private class TestAaudioBackend(
        private val sampleRate: Int = 48_000,
        private val bufferSizeFrames: Int = 192,
        private val onOpen: (Int, Int, Int, Boolean, Boolean, Int, Int, Int) -> Long = { _, _, _, _, _, _, _, _ -> 1L },
    ) : AaudioNativeBackend {
        var totalBytesWritten: Long = 0L
        var positionUs: Long = 0L
        var stalled: Boolean = false

        override fun isAvailable(): Boolean = true

        override fun openStream(
            sampleRate: Int,
            channelCount: Int,
            pcmEncoding: Int,
            preferExclusive: Boolean,
            lowLatency: Boolean,
            deviceId: Int,
            sessionId: Int,
            bufferCapacityFrames: Int,
        ): Long = onOpen(
            sampleRate,
            channelCount,
            pcmEncoding,
            preferExclusive,
            lowLatency,
            deviceId,
            sessionId,
            bufferCapacityFrames,
        )

        override fun write(
            handle: Long,
            directBuffer: ByteBuffer?,
            byteArray: ByteArray?,
            offsetBytes: Int,
            sizeBytes: Int,
        ): Int {
            totalBytesWritten += sizeBytes
            return sizeBytes
        }

        override fun play(handle: Long): Int = AaudioNativeBridge.AAUDIO_OK
        override fun pause(handle: Long): Int = AaudioNativeBridge.AAUDIO_OK
        override fun flush(handle: Long): Int = AaudioNativeBridge.AAUDIO_OK
        override fun stop(handle: Long): Int = AaudioNativeBridge.AAUDIO_OK
        override fun close(handle: Long) = Unit
        override fun setVolume(handle: Long, volume: Float) = Unit
        override fun getPositionUs(handle: Long): Long = positionUs
        override fun isStalled(handle: Long): Boolean = stalled

        override fun getStreamInfo(handle: Long): AaudioStreamInfo = AaudioStreamInfo(
            sampleRate = sampleRate,
            channelCount = 2,
            pcmEncoding = C.ENCODING_PCM_FLOAT,
            sharingMode = AaudioNativeBridge.SHARING_MODE_SHARED,
            performanceMode = AaudioNativeBridge.PERFORMANCE_MODE_LOW_LATENCY,
            framesPerBurst = 96,
            bufferCapacityFrames = 12_000,
            bufferSizeFrames = bufferSizeFrames,
            xRunCount = 0,
            isMmapUsed = true,
            sessionId = 0,
            deviceId = 0,
            hardwareSampleRate = sampleRate,
            hardwarePcmEncoding = C.ENCODING_PCM_FLOAT,
            isDisconnected = false,
        )
    }
}
