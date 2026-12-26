package com.amplayer.navidrome.ui

import com.amplayer.navidrome.ui.player.LYRICS_BACKDROP_CAPTURE_WINDOW_NANOS
import com.amplayer.navidrome.ui.player.LYRICS_BACKDROP_THROTTLE_PERIOD_NANOS
import com.amplayer.navidrome.ui.player.LYRICS_BACKDROP_WARMUP_NANOS
import com.amplayer.navidrome.ui.player.shouldFreezeLyricsBackdropRecording
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HighRefreshRateTest {

    @Test
    fun resolvePreferredHighRefreshModePrefers120HzOver144HzWhenCurrentDisplayIsAtOrBelow120Hz() {
        val modes = listOf(
            DisplayModeCandidate(modeId = 0, physicalWidth = 1264, physicalHeight = 2780, refreshRateHz = 60f),
            DisplayModeCandidate(modeId = 1, physicalWidth = 1264, physicalHeight = 2780, refreshRateHz = 90f),
            DisplayModeCandidate(modeId = 2, physicalWidth = 1264, physicalHeight = 2780, refreshRateHz = 120f),
            DisplayModeCandidate(modeId = 3, physicalWidth = 1264, physicalHeight = 2780, refreshRateHz = 144f),
            DisplayModeCandidate(modeId = 4, physicalWidth = 1080, physicalHeight = 2400, refreshRateHz = 120f),
        )

        val chosenFrom60 = resolvePreferredHighRefreshMode(candidates = modes, currentMode = modes[0])
        assertEquals(2, chosenFrom60?.modeId)
        assertEquals(120f, chosenFrom60?.refreshRateHz ?: 0f, 1e-4f)

        val chosenFrom120 = resolvePreferredHighRefreshMode(candidates = modes, currentMode = modes[2])
        assertEquals(2, chosenFrom120?.modeId)

        // When user explicitly enabled 144Hz mode, respect 144Hz rather than downgrading.
        val chosenFrom144 = resolvePreferredHighRefreshMode(candidates = modes, currentMode = modes[3])
        assertEquals(3, chosenFrom144?.modeId)
        assertEquals(144f, chosenFrom144?.refreshRateHz ?: 0f, 1e-4f)
    }

    @Test
    fun resolvePreferredHighRefreshModeFallsBackCleanlyOn90HzAnd60HzPanels() {
        val modes90 = listOf(
            DisplayModeCandidate(modeId = 1, physicalWidth = 1080, physicalHeight = 2400, refreshRateHz = 60f),
            DisplayModeCandidate(modeId = 2, physicalWidth = 1080, physicalHeight = 2400, refreshRateHz = 90f),
        )
        assertEquals(2, resolvePreferredHighRefreshMode(modes90, modes90[0])?.modeId)

        val modes60 = listOf(
            DisplayModeCandidate(modeId = 1, physicalWidth = 1080, physicalHeight = 2400, refreshRateHz = 60f),
        )
        assertEquals(1, resolvePreferredHighRefreshMode(modes60, modes60[0])?.modeId)
    }

    @Test
    fun shouldFreezeLyricsBackdropRecordingFreezesInFocusModeAndThrottlesAt2_5HzWhenControlsVisible() {
        // Active transition never freezes backdrop recording
        assertFalse(
            shouldFreezeLyricsBackdropRecording(
                isPortraitLyricsFocusFrozen = true,
                allowLyricsBackdropThrottleStatic = true,
                isDetailProgressRunning = true,
                detailProgressValue = 0.5f,
                elapsedNanos = 5_000_000_000L,
            ),
        )

        // Focus Mode (controls hidden, settled): stays unfrozen during warmup so song changes and
        // screen wakes re-record cleanly, then freezes completely once warmup completes.
        assertFalse(
            shouldFreezeLyricsBackdropRecording(
                isPortraitLyricsFocusFrozen = true,
                allowLyricsBackdropThrottleStatic = true,
                isDetailProgressRunning = false,
                detailProgressValue = 1f,
                elapsedNanos = 0L,
            ),
        )
        assertFalse(
            shouldFreezeLyricsBackdropRecording(
                isPortraitLyricsFocusFrozen = true,
                allowLyricsBackdropThrottleStatic = true,
                isDetailProgressRunning = false,
                detailProgressValue = 1f,
                elapsedNanos = LYRICS_BACKDROP_WARMUP_NANOS - 1L,
            ),
        )
        assertTrue(
            shouldFreezeLyricsBackdropRecording(
                isPortraitLyricsFocusFrozen = true,
                allowLyricsBackdropThrottleStatic = true,
                isDetailProgressRunning = false,
                detailProgressValue = 1f,
                elapsedNanos = LYRICS_BACKDROP_WARMUP_NANOS,
            ),
        )

        // Controls visible: unfreezes during initial warmup, then captures 34ms window every 400ms
        assertFalse(
            shouldFreezeLyricsBackdropRecording(
                isPortraitLyricsFocusFrozen = false,
                allowLyricsBackdropThrottleStatic = true,
                isDetailProgressRunning = false,
                detailProgressValue = 1f,
                elapsedNanos = LYRICS_BACKDROP_WARMUP_NANOS - 1L,
            ),
        )
        assertFalse(
            shouldFreezeLyricsBackdropRecording(
                isPortraitLyricsFocusFrozen = false,
                allowLyricsBackdropThrottleStatic = true,
                isDetailProgressRunning = false,
                detailProgressValue = 1f,
                elapsedNanos = LYRICS_BACKDROP_WARMUP_NANOS + LYRICS_BACKDROP_THROTTLE_PERIOD_NANOS + 10_000_000L,
            ),
        )
        assertTrue(
            shouldFreezeLyricsBackdropRecording(
                isPortraitLyricsFocusFrozen = false,
                allowLyricsBackdropThrottleStatic = true,
                isDetailProgressRunning = false,
                detailProgressValue = 1f,
                elapsedNanos = LYRICS_BACKDROP_WARMUP_NANOS +
                    LYRICS_BACKDROP_THROTTLE_PERIOD_NANOS +
                    LYRICS_BACKDROP_CAPTURE_WINDOW_NANOS,
            ),
        )
    }
}
