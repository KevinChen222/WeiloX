package com.amplayer.navidrome.ui.player

import androidx.compose.ui.graphics.Color
import androidx.lifecycle.Lifecycle
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPalette
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NowPlayingLyricsBackdropPolicyTest {

    private fun testPalette(coverId: String, primary: Color): ArtworkPalette =
        ArtworkPalette.DefaultStandard.copy(
            coverArtId = coverId,
            fluidAnchors = persistentListOf(primary, primary, primary, primary),
        )

    private fun baseKey(
        songKey: String = "local:song-a",
        coverArtId: String = "cover-a",
        palette: ArtworkPalette = testPalette("local:cover-a", Color(0xFF8B3A2B)),
        lyricsControlsShown: Boolean = false,
        isHostStarted: Boolean = true,
        lifecycleResumeEpoch: Int = 1,
    ): LyricsBackdropRefreshKey = LyricsBackdropRefreshKey(
        songKey = songKey,
        coverArtId = coverArtId,
        palette = palette,
        bitmap = null,
        isDark = true,
        isOled = false,
        subView = NowPlayingSubView.LYRICS,
        allowThrottleStatic = true,
        lyricsControlsShown = lyricsControlsShown,
        isHostStarted = isHostStarted,
        lifecycleResumeEpoch = lifecycleResumeEpoch,
    )

    @Test
    fun focusModeTrackChangeWhileLockedUnfreezesDuringWarmupAndReturnsToFrozenIdle() {
        var nowNanos = 1_000_000_000L
        val tracker = LyricsBackdropEpochTracker(nanoTimeProvider = { nowNanos })
        var wakeState = LyricsBackdropWakeState()

        val redPalette = testPalette("local:cover-red", Color(0xFF8B3A2B))
        val bluePalette = testPalette("local:cover-blue", Color(0xFF1A4B8C))

        // Initial settled Focus Mode on reddish song A.
        wakeState = reduceLyricsBackdropWakeState(wakeState, Lifecycle.Event.ON_START)
        wakeState = reduceLyricsBackdropWakeState(wakeState, Lifecycle.Event.ON_RESUME)
        val initialEpoch = tracker.sync(
            baseKey(
                songKey = "local:song-red",
                coverArtId = "cover-red",
                palette = redPalette,
                lifecycleResumeEpoch = wakeState.resumeEpoch,
            ),
        )
        assertEquals(1, initialEpoch)

        // Advance well past warmup: Focus Mode must freeze cleanly.
        nowNanos += LYRICS_BACKDROP_WARMUP_NANOS + 5_000_000_000L
        assertTrue(
            shouldFreezeLyricsBackdropRecording(
                isPortraitLyricsFocusFrozen = true,
                allowLyricsBackdropThrottleStatic = true,
                isDetailProgressRunning = false,
                detailProgressValue = 1f,
                elapsedNanos = nowNanos - tracker.epochNanos,
            ),
        )

        // Lock phone for 60s.
        wakeState = reduceLyricsBackdropWakeState(wakeState, Lifecycle.Event.ON_PAUSE)
        wakeState = reduceLyricsBackdropWakeState(wakeState, Lifecycle.Event.ON_STOP)
        nowNanos += 60_000_000_000L

        // Wake on ON_START after auto-advancing to blue song B (cold cache miss retains red palette initially).
        wakeState = reduceLyricsBackdropWakeState(wakeState, Lifecycle.Event.ON_START)
        val wakeEpoch = tracker.sync(
            baseKey(
                songKey = "local:song-blue",
                coverArtId = "cover-blue",
                palette = redPalette,
                lifecycleResumeEpoch = wakeState.resumeEpoch,
            ),
        )
        assertEquals(2, wakeEpoch)
        assertFalse(
            shouldFreezeLyricsBackdropRecording(
                isPortraitLyricsFocusFrozen = true,
                allowLyricsBackdropThrottleStatic = true,
                isDetailProgressRunning = false,
                detailProgressValue = 1f,
                elapsedNanos = nowNanos - tracker.epochNanos,
            ),
        )

        // Blue palette arrives 400ms later after async decode: epoch resets again so the full 900ms
        // fluid ink crossfade records without early freeze.
        nowNanos += 400_000_000L
        val paletteEpoch = tracker.sync(
            baseKey(
                songKey = "local:song-blue",
                coverArtId = "cover-blue",
                palette = bluePalette,
                lifecycleResumeEpoch = wakeState.resumeEpoch,
            ),
        )
        assertEquals(3, paletteEpoch)

        // Still unfrozen 1.0s after palette arrival (during/right after 900ms crossfade).
        nowNanos += 1_000_000_000L
        assertFalse(
            shouldFreezeLyricsBackdropRecording(
                isPortraitLyricsFocusFrozen = true,
                allowLyricsBackdropThrottleStatic = true,
                isDetailProgressRunning = false,
                detailProgressValue = 1f,
                elapsedNanos = nowNanos - tracker.epochNanos,
            ),
        )

        // Once warmup completes, Focus Mode returns cleanly to frozen idle.
        nowNanos += LYRICS_BACKDROP_WARMUP_NANOS - 1_000_000_000L
        assertTrue(
            shouldFreezeLyricsBackdropRecording(
                isPortraitLyricsFocusFrozen = true,
                allowLyricsBackdropThrottleStatic = true,
                isDetailProgressRunning = false,
                detailProgressValue = 1f,
                elapsedNanos = nowNanos - tracker.epochNanos,
            ),
        )
    }

    @Test
    fun focusModeOnStartWakeOnSameSongResetsEpochUnfreezesAndRefreezesAfterWarmup() {
        var nowNanos = 10_000_000_000L
        val tracker = LyricsBackdropEpochTracker(nanoTimeProvider = { nowNanos })
        var wakeState = LyricsBackdropWakeState()
        val bluePalette = testPalette("local:cover-blue", Color(0xFF1A4B8C))

        wakeState = reduceLyricsBackdropWakeState(wakeState, Lifecycle.Event.ON_START)
        wakeState = reduceLyricsBackdropWakeState(wakeState, Lifecycle.Event.ON_RESUME)
        val firstEpoch = tracker.sync(
            baseKey(
                songKey = "local:song-blue",
                coverArtId = "cover-blue",
                palette = bluePalette,
                lifecycleResumeEpoch = wakeState.resumeEpoch,
            ),
        )

        // Settle into Focus Mode frozen idle.
        nowNanos += LYRICS_BACKDROP_WARMUP_NANOS + 10_000_000_000L
        assertTrue(
            shouldFreezeLyricsBackdropRecording(
                isPortraitLyricsFocusFrozen = true,
                allowLyricsBackdropThrottleStatic = true,
                isDetailProgressRunning = false,
                detailProgressValue = 1f,
                elapsedNanos = nowNanos - tracker.epochNanos,
            ),
        )

        // Lock and wake on the exact same song and palette.
        wakeState = reduceLyricsBackdropWakeState(wakeState, Lifecycle.Event.ON_PAUSE)
        wakeState = reduceLyricsBackdropWakeState(wakeState, Lifecycle.Event.ON_STOP)
        nowNanos += 120_000_000_000L
        wakeState = reduceLyricsBackdropWakeState(wakeState, Lifecycle.Event.ON_START)
        val wakeEpoch = tracker.sync(
            baseKey(
                songKey = "local:song-blue",
                coverArtId = "cover-blue",
                palette = bluePalette,
                lifecycleResumeEpoch = wakeState.resumeEpoch,
            ),
        )
        assertEquals(firstEpoch + 1, wakeEpoch)

        // Subsequent ON_RESUME after ON_START must NOT double-bump invalidationEpoch.
        wakeState = reduceLyricsBackdropWakeState(wakeState, Lifecycle.Event.ON_RESUME)
        val resumeEpoch = tracker.sync(
            baseKey(
                songKey = "local:song-blue",
                coverArtId = "cover-blue",
                palette = bluePalette,
                lifecycleResumeEpoch = wakeState.resumeEpoch,
            ),
        )
        assertEquals(wakeEpoch, resumeEpoch)

        // Immediately unfrozen across warmup so fresh Layer 0 & pill buffers bake cleanly.
        assertFalse(
            shouldFreezeLyricsBackdropRecording(
                isPortraitLyricsFocusFrozen = true,
                allowLyricsBackdropThrottleStatic = true,
                isDetailProgressRunning = false,
                detailProgressValue = 1f,
                elapsedNanos = nowNanos - tracker.epochNanos,
            ),
        )

        // After warmup elapses, freezes cleanly again with zero continuous idle redraws.
        nowNanos += LYRICS_BACKDROP_WARMUP_NANOS
        assertTrue(
            shouldFreezeLyricsBackdropRecording(
                isPortraitLyricsFocusFrozen = true,
                allowLyricsBackdropThrottleStatic = true,
                isDetailProgressRunning = false,
                detailProgressValue = 1f,
                elapsedNanos = nowNanos - tracker.epochNanos,
            ),
        )
    }

    @Test
    fun wakeStateReducerHandlesQuickPauseResumeWithoutStopAndAvoidsDoubleBump() {
        var state = LyricsBackdropWakeState()
        state = reduceLyricsBackdropWakeState(state, Lifecycle.Event.ON_START)
        assertEquals(1, state.resumeEpoch)
        state = reduceLyricsBackdropWakeState(state, Lifecycle.Event.ON_RESUME)
        assertEquals(1, state.resumeEpoch)

        // Brief keyguard / system overlay (ON_PAUSE -> ON_RESUME without ON_STOP).
        state = reduceLyricsBackdropWakeState(state, Lifecycle.Event.ON_PAUSE)
        assertEquals(1, state.resumeEpoch)
        state = reduceLyricsBackdropWakeState(state, Lifecycle.Event.ON_RESUME)
        assertEquals(2, state.resumeEpoch)

        // Full lock/background cycle (ON_PAUSE -> ON_STOP -> ON_START -> ON_RESUME) bumps once.
        state = reduceLyricsBackdropWakeState(state, Lifecycle.Event.ON_PAUSE)
        state = reduceLyricsBackdropWakeState(state, Lifecycle.Event.ON_STOP)
        state = reduceLyricsBackdropWakeState(state, Lifecycle.Event.ON_START)
        assertEquals(3, state.resumeEpoch)
        state = reduceLyricsBackdropWakeState(state, Lifecycle.Event.ON_RESUME)
        assertEquals(3, state.resumeEpoch)
    }

    @Test
    fun subViewTransitionFreezesFullscreenBackdropRecordingAfterWarmupAndRefreshesOnSettle() {
        // Before a recorded backdrop exists, never freeze even while detailProgress is running.
        assertFalse(
            shouldFreezeLyricsBackdropRecording(
                isPortraitLyricsFocusFrozen = false,
                allowLyricsBackdropThrottleStatic = true,
                isDetailProgressRunning = true,
                detailProgressValue = 0.25f,
                elapsedNanos = LYRICS_BACKDROP_TRANSITION_WARMUP_NANOS,
                hasRecordedBackdrop = false,
            ),
        )

        // During initial transition warmup frame (< LYRICS_BACKDROP_TRANSITION_WARMUP_NANOS), record fresh song backdrop.
        assertFalse(
            shouldFreezeLyricsBackdropRecording(
                isPortraitLyricsFocusFrozen = false,
                allowLyricsBackdropThrottleStatic = true,
                isDetailProgressRunning = true,
                detailProgressValue = 0.05f,
                elapsedNanos = LYRICS_BACKDROP_TRANSITION_WARMUP_NANOS - 1L,
                hasRecordedBackdrop = true,
            ),
        )

        // Once warmed up with a recorded backdrop, freeze full-screen recording across Lyrics and Queue flights.
        assertTrue(
            shouldFreezeLyricsBackdropRecording(
                isPortraitLyricsFocusFrozen = false,
                allowLyricsBackdropThrottleStatic = true,
                isDetailProgressRunning = true,
                detailProgressValue = 0.50f,
                elapsedNanos = LYRICS_BACKDROP_TRANSITION_WARMUP_NANOS,
                hasRecordedBackdrop = true,
            ),
        )
        assertTrue(
            shouldFreezeLyricsBackdropRecording(
                isPortraitLyricsFocusFrozen = false,
                allowLyricsBackdropThrottleStatic = false,
                isDetailProgressRunning = true,
                detailProgressValue = 0.50f,
                elapsedNanos = 120_000_000L,
                hasRecordedBackdrop = true,
            ),
        )

        // Immediately unfreezes on the settle frame (detailProgress stops at 1f before 1.4s warmup ends).
        assertFalse(
            shouldFreezeLyricsBackdropRecording(
                isPortraitLyricsFocusFrozen = false,
                allowLyricsBackdropThrottleStatic = true,
                isDetailProgressRunning = false,
                detailProgressValue = 1f,
                elapsedNanos = 400_000_000L,
                hasRecordedBackdrop = true,
            ),
        )

        // Settled Controls (detailProgress = 0f, not running) must not freeze error-banner backdrops.
        assertFalse(
            shouldFreezeLyricsBackdropRecording(
                isPortraitLyricsFocusFrozen = false,
                allowLyricsBackdropThrottleStatic = false,
                isDetailProgressRunning = false,
                detailProgressValue = 0f,
                elapsedNanos = 5_000_000_000L,
                hasRecordedBackdrop = true,
            ),
        )
    }

    @Test
    fun remainderScrimAlphaMaintainsExactSteadyStateDarkeningAcrossDetailProgressRange() {
        val sampleProgresses = listOf(0f, 0.05f, 0.15f, 0.30f, 0.50f, 0.75f, 0.90f, 0.99f, 0.9949f)
        for (p in sampleProgresses) {
            val aRem = computeLyricsBackdropRemainderScrimAlpha(
                detailProgress = p,
                isWideLayout = false,
                isTargetDetailSubView = true,
            )
            assertTrue("Expected positive remainder alpha for p=$p, got $aRem", aRem > 0f)
            assertTrue("Expected remainder alpha <= 0.25f for p=$p, got $aRem", aRem <= 0.250001f)
            val screenScrim = 0.25f * p
            val remainingLuminance = (1f - screenScrim) * (1f - aRem)
            val totalDarkening = 1f - remainingLuminance
            assertEquals("Remaining luminance invariant failed at p=$p", 0.75f, remainingLuminance, 1e-5f)
            assertEquals("Total darkening invariant failed at p=$p", 0.25f, totalDarkening, 1e-5f)
        }
    }

    @Test
    fun remainderScrimAlphaReturnsZeroWhenWideOrNonDetailOrSettled() {
        // Wide layout never applies portrait detail scrim.
        assertEquals(
            0f,
            computeLyricsBackdropRemainderScrimAlpha(
                detailProgress = 0.30f,
                isWideLayout = true,
                isTargetDetailSubView = true,
            ),
            0f,
        )
        // Non-detail target (Controls) must not apply remainder scrim.
        assertEquals(
            0f,
            computeLyricsBackdropRemainderScrimAlpha(
                detailProgress = 0.30f,
                isWideLayout = false,
                isTargetDetailSubView = false,
            ),
            0f,
        )
        // Settled threshold (>= 0.995f) returns 0f so single-pass recording takes over cleanly.
        for (settled in listOf(0.995f, 0.999f, 1f, 1.05f)) {
            assertEquals(
                "Expected 0f when settled at p=$settled",
                0f,
                computeLyricsBackdropRemainderScrimAlpha(
                    detailProgress = settled,
                    isWideLayout = false,
                    isTargetDetailSubView = true,
                ),
                0f,
            )
        }
    }

    @Test
    fun remainderScrimAlphaHandlesOutOfBoundsAndNonFiniteInputsSafely() {
        // Negative spring undershoot clamps to p = 0f -> full 0.25f remainder scrim.
        assertEquals(
            0.25f,
            computeLyricsBackdropRemainderScrimAlpha(
                detailProgress = -0.15f,
                isWideLayout = false,
                isTargetDetailSubView = true,
            ),
            1e-6f,
        )
        // Non-finite values degrade safely to 0f without NaN propagation.
        for (nonFinite in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            assertEquals(
                0f,
                computeLyricsBackdropRemainderScrimAlpha(
                    detailProgress = nonFinite,
                    isWideLayout = false,
                    isTargetDetailSubView = true,
                ),
                0f,
            )
        }
    }
}
