package com.amplayer.navidrome.core.playback.timer

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SleepTimerControllerTest {

    @Test
    fun presetsMatchAppleMusicStandardDurations() {
        assertEquals(listOf(15, 30, 45, 60), SleepTimerController.PRESET_MINUTES)
    }

    @Test
    fun logarithmicFadeCurveDecreasesMonotonicallyFromOneToZero() {
        val v10 = SleepTimerController.computeLogarithmicFadeVolume(10_000L)
        val v7 = SleepTimerController.computeLogarithmicFadeVolume(7_000L)
        val v5 = SleepTimerController.computeLogarithmicFadeVolume(5_000L)
        val v2 = SleepTimerController.computeLogarithmicFadeVolume(2_000L)
        val v0 = SleepTimerController.computeLogarithmicFadeVolume(0L)

        assertEquals(1.0f, v10, 1e-4f)
        assertTrue("Expected v10 ($v10) > v7 ($v7)", v10 > v7)
        assertTrue("Expected v7 ($v7) > v5 ($v5)", v7 > v5)
        assertTrue("Expected v5 ($v5) > v2 ($v2)", v5 > v2)
        assertTrue("Expected v2 ($v2) > v0 ($v0)", v2 > v0)
        assertEquals(0.0f, v0, 1e-4f)
        // True logarithmic curve drops faster initially than linear (at t=0.5, 1 - log10(5.5) ~= 0.2596 < 0.5)
        assertTrue("Expected logarithmic midpoint < 0.4, was $v5", v5 < 0.4f)
    }

    @Test
    fun fixedDurationTimer_fadesInLast10Seconds_pausesAndImmediatelyRestoresVolume() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var nowMs = 1_000L
        val controller = SleepTimerController(
            scope = backgroundScope,
            clockMs = { nowMs },
            tickIntervalMs = 1_000L,
        )

        val volumes = mutableListOf<Float>()
        var pauseCount = 0
        controller.bindPlayerCallbacks(
            setPlayerVolume = { volumes.add(it) },
            pausePlayback = { pauseCount++ },
        )

        controller.startDurationMs(15_000L)
        // startDurationMs cancels previous and resets volume to 1.0f once
        volumes.clear()
        runCurrent()

        assertTrue(controller.state.value.isActive)
        assertEquals(SleepTimerMode.FIXED_DURATION, controller.state.value.mode)
        assertFalse(controller.state.value.isFadingOut)
        assertTrue("No fade volume mutation before last 10s", volumes.isEmpty())

        // Advance 6 seconds -> 9s remaining -> inside 10s fade window
        nowMs += 6_000L
        advanceTimeBy(6_000L)
        runCurrent()
        assertTrue(controller.state.value.isFadingOut)
        assertTrue("Fade volume should be reduced below 1.0f", volumes.any { it < 1.0f && it > 0.0f })
        assertEquals(0, pauseCount)

        // Advance remaining 9 seconds -> timer completes
        nowMs += 9_000L
        advanceTimeBy(9_000L)
        runCurrent()

        assertEquals(1, pauseCount)
        assertFalse(controller.state.value.isActive)
        assertEquals(SleepTimerMode.OFF, controller.state.value.mode)
        assertEquals(0L, controller.state.value.remainingMs)
        // Last two volume updates must hit 0f right before pause, then immediately restore 1.0f
        assertTrue(volumes.size >= 2)
        assertEquals(0.0f, volumes[volumes.size - 2], 1e-4f)
        assertEquals(1.0f, volumes.last(), 1e-4f)
    }

    @Test
    fun countdownSleepsUntilMinuteBoundaryAndUnbindingStopsTheTimer() = runTest {
        var clockReads = 0
        var pauses = 0
        val timer = SleepTimerController(backgroundScope, { clockReads++; testScheduler.currentTime })
        timer.bindPlayerCallbacks({}, { pauses++ })
        timer.startMinutes(60)
        runCurrent()
        val initialReads = clockReads
        advanceTimeBy(59_999)
        runCurrent()
        assertEquals(initialReads, clockReads)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(59, timer.state.value.remainingMinutesRoundedUp)
        timer.unbindPlayerCallbacks()
        val finalReads = clockReads
        advanceTimeBy(3_600_000)
        runCurrent()
        assertEquals(finalReads, clockReads)
        assertFalse(timer.state.value.isActive)
        assertEquals(0, pauses)
    }

    @Test
    fun endOfCurrentTrackMode_pausesOnTrackCompletionAndResets() = runTest {
        val controller = SleepTimerController(scope = backgroundScope)
        var paused = false
        val volumes = mutableListOf<Float>()
        controller.bindPlayerCallbacks(
            setPlayerVolume = { volumes.add(it) },
            pausePlayback = { paused = true },
        )

        controller.startEndOfCurrentTrack()
        assertEquals(SleepTimerMode.END_OF_CURRENT_TRACK, controller.state.value.mode)
        assertTrue(controller.state.value.isActive)

        val intercepted = controller.onCurrentTrackEnded()
        assertTrue(intercepted)
        assertTrue(paused)
        assertFalse(controller.state.value.isActive)
        assertEquals(1.0f, volumes.last(), 1e-4f)

        // Second call should be a no-op
        assertFalse(controller.onCurrentTrackEnded())
    }

    @Test
    fun cancelDuringFadeRestoresInternalVolumeImmediately() = runTest {
        var nowMs = 0L
        val controller = SleepTimerController(
            scope = backgroundScope,
            clockMs = { nowMs },
            tickIntervalMs = 500L,
        )
        val volumes = mutableListOf<Float>()
        var paused = false
        controller.bindPlayerCallbacks(
            setPlayerVolume = { volumes.add(it) },
            pausePlayback = { paused = true },
        )

        controller.startDurationMs(8_000L)
        nowMs += 4_000L
        advanceTimeBy(4_000L)
        runCurrent()
        assertTrue(volumes.last() < 1.0f)

        controller.cancel()
        assertFalse(controller.state.value.isActive)
        assertFalse(paused)
        assertEquals(1.0f, volumes.last(), 1e-4f)
    }
}
