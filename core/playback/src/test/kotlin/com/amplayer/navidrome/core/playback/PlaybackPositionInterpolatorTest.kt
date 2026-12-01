package com.amplayer.navidrome.core.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class PlaybackPositionInterpolatorTest {

    @Test
    fun interpolatesSmoothlyAt120HzBetween250msAnchorsWithZeroStaircaseJumps() {
        val interpolator = PlaybackPositionInterpolator()
        val frameStepNanos = 8_333_333L // 120Hz
        var nowNanos = 1_000_000_000L

        interpolator.updateAnchor(
            positionMs = 10_000L,
            nowNanos = nowNanos,
            isPlaying = true,
            isBuffering = false,
            playbackSpeed = 1.0f,
            durationMs = 180_000L,
            trackKey = "q1_srv_song1",
            forceSnap = true,
        )

        var prevPos = interpolator.currentPositionMs(nowNanos)
        assertEquals(10_000L, prevPos)

        // Simulate 2 seconds (240 frames at 120Hz) with anchors refreshed only every 250ms (30 frames).
        for (frame in 1..240) {
            nowNanos += frameStepNanos
            if (frame % 30 == 0) {
                val trueAnchorMs = 10_000L + (frame * frameStepNanos) / 1_000_000L
                interpolator.updateAnchor(
                    positionMs = trueAnchorMs,
                    nowNanos = nowNanos,
                    isPlaying = true,
                    isBuffering = false,
                    playbackSpeed = 1.0f,
                    durationMs = 180_000L,
                    trackKey = "q1_srv_song1",
                )
            }
            val pos = interpolator.currentPositionMs(nowNanos)
            val delta = pos - prevPos
            assertTrue("Expected strictly smooth 120Hz step in 7..10ms, got $delta at frame $frame", delta in 7L..10L)
            prevPos = pos
        }

        val expectedEndMs = 10_000L + (240L * frameStepNanos) / 1_000_000L
        assertTrue(
            "Expected clock within 3ms of true position ($expectedEndMs), got $prevPos",
            abs(prevPos - expectedEndMs) <= 3L,
        )
    }

    @Test
    fun neverStepsBackwardUnderAudioTrackDmaJitterAndPhaseLocksSmoothly() {
        val interpolator = PlaybackPositionInterpolator()
        val frameStepNanos = 8_333_333L
        val startNanos = 5_000_000_000L
        var nowNanos = startNanos

        interpolator.updateAnchor(
            positionMs = 20_000L,
            nowNanos = nowNanos,
            isPlaying = true,
            isBuffering = false,
            playbackSpeed = 1.0f,
            durationMs = 200_000L,
            trackKey = "q1_srv_song2",
            forceSnap = true,
        )

        val jitterPatternMs = longArrayOf(-24L, +18L, -19L, +22L, -15L, +12L, 0L, 0L)
        var prevPos = interpolator.currentPositionMs(nowNanos)
        var maxStep = 0L

        for (frame in 1..240) {
            nowNanos += frameStepNanos
            if (frame % 30 == 0) {
                val jitter = jitterPatternMs[(frame / 30 - 1) % jitterPatternMs.size]
                val elapsedMs = (nowNanos - startNanos) / 1_000_000L
                interpolator.updateAnchor(
                    positionMs = 20_000L + elapsedMs + jitter,
                    nowNanos = nowNanos,
                    isPlaying = true,
                    isBuffering = false,
                    playbackSpeed = 1.0f,
                    durationMs = 200_000L,
                    trackKey = "q1_srv_song2",
                )
            }
            val pos = interpolator.currentPositionMs(nowNanos)
            assertTrue("Clock must NEVER step backward under DMA jitter: prev=$prevPos curr=$pos", pos >= prevPos)
            maxStep = maxOf(maxStep, pos - prevPos)
            prevPos = pos
        }

        assertTrue("Max single-frame step should remain smooth (<= 14ms), got $maxStep", maxStep <= 14L)
        val trueEndMs = 20_000L + (nowNanos - startNanos) / 1_000_000L
        assertTrue(
            "Clock should converge close to true audio clock ($trueEndMs), got $prevPos",
            abs(prevPos - trueEndMs) <= 15L,
        )
    }

    @Test
    fun respectsPlaybackSpeedAndSnapsImmediatelyOnSeekOrTrackSwitch() {
        val interpolator = PlaybackPositionInterpolator()
        var nowNanos = 10_000_000_000L

        interpolator.updateAnchor(
            positionMs = 1_000L,
            nowNanos = nowNanos,
            isPlaying = true,
            isBuffering = false,
            playbackSpeed = 1.5f,
            durationMs = 120_000L,
            trackKey = "trackA",
            forceSnap = true,
        )

        // Advance 200ms wall-clock at 1.5x speed -> +300ms playback position
        repeat(20) {
            nowNanos += 10_000_000L
            interpolator.currentPositionMs(nowNanos)
        }
        assertEquals(1_300L, interpolator.currentPositionMs(nowNanos))

        // Explicit backward seek snaps immediately
        interpolator.updateAnchor(
            positionMs = 400L,
            nowNanos = nowNanos,
            isPlaying = true,
            isBuffering = false,
            playbackSpeed = 1.5f,
            durationMs = 120_000L,
            trackKey = "trackA",
            forceSnap = true,
        )
        assertEquals(400L, interpolator.currentPositionMs(nowNanos))

        // Large external backward discontinuity (> 350ms) snaps cleanly too
        interpolator.updateAnchor(
            positionMs = 50_000L,
            nowNanos = nowNanos,
            isPlaying = true,
            isBuffering = false,
            playbackSpeed = 1.0f,
            durationMs = 120_000L,
            trackKey = "trackA",
            forceSnap = false,
        )
        assertEquals(50_000L, interpolator.currentPositionMs(nowNanos))

        // Track switch snaps immediately even without forceSnap
        interpolator.updateAnchor(
            positionMs = 0L,
            nowNanos = nowNanos,
            isPlaying = true,
            isBuffering = false,
            playbackSpeed = 1.0f,
            durationMs = 90_000L,
            trackKey = "trackB",
            forceSnap = false,
        )
        assertEquals(0L, interpolator.currentPositionMs(nowNanos))
    }

    @Test
    fun freezesCleanlyWhenPausedOrBufferingWithZeroRunaway() {
        val interpolator = PlaybackPositionInterpolator()
        var nowNanos = 20_000_000_000L

        interpolator.updateAnchor(
            positionMs = 15_000L,
            nowNanos = nowNanos,
            isPlaying = true,
            isBuffering = false,
            playbackSpeed = 1.0f,
            durationMs = 100_000L,
            trackKey = "trackC",
            forceSnap = true,
        )
        nowNanos += 100_000_000L
        assertEquals(15_100L, interpolator.currentPositionMs(nowNanos))

        // Buffering freezes clock cleanly (no forward runaway)
        interpolator.updateAnchor(
            positionMs = 15_090L, // minor -10ms HAL delta within pause tolerance
            nowNanos = nowNanos,
            isPlaying = true,
            isBuffering = true,
            playbackSpeed = 1.0f,
            durationMs = 100_000L,
            trackKey = "trackC",
        )
        val frozenPos = interpolator.currentPositionMs(nowNanos)
        assertEquals(15_100L, frozenPos)
        nowNanos += 500_000_000L
        assertEquals(15_100L, interpolator.currentPositionMs(nowNanos))

        // Pause also freezes with zero movement
        interpolator.updateAnchor(
            positionMs = 15_100L,
            nowNanos = nowNanos,
            isPlaying = false,
            isBuffering = false,
            playbackSpeed = 1.0f,
            durationMs = 100_000L,
            trackKey = "trackC",
        )
        nowNanos += 1_000_000_000L
        assertEquals(15_100L, interpolator.currentPositionMs(nowNanos))
    }
}
