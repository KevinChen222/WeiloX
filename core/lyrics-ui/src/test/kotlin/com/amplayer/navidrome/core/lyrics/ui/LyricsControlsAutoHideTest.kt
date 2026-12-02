package com.amplayer.navidrome.core.lyrics.ui

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsControlsAutoHideTest {

    @Test
    fun `auto hide fires after 5000ms when active playing and unblocked`() = runBlocking {
        val state = LyricsControlsAutoHideState(initialControlsVisible = true)
        var capturedDelayMs = -1L

        val didHide = state.runAutoHideIfEligible(
            isExpanded = true,
            isLyricsActive = true,
            isPlaying = true,
            isAutoHideBlocked = false,
            animationsDisabled = false,
            delayFn = { ms -> capturedDelayMs = ms },
        )

        assertTrue("Expected auto-hide to trigger", didHide)
        assertEquals(5_000L, capturedDelayMs)
        assertFalse("Controls should be hidden after 5s auto-hide", state.controlsVisible)
    }

    @Test
    fun `auto hide is blocked when quality extras share or context menu is open`() = runBlocking {
        val blockedCases = listOf(
            LyricsControlsAutoHideMath.isAutoHideBlocked(
                showQualityDialog = true,
                showExtrasSheet = false,
                showShareSheet = false,
                isContextMenuVisible = false,
            ),
            LyricsControlsAutoHideMath.isAutoHideBlocked(
                showQualityDialog = false,
                showExtrasSheet = true,
                showShareSheet = false,
                isContextMenuVisible = false,
            ),
            LyricsControlsAutoHideMath.isAutoHideBlocked(
                showQualityDialog = false,
                showExtrasSheet = false,
                showShareSheet = true,
                isContextMenuVisible = false,
            ),
            LyricsControlsAutoHideMath.isAutoHideBlocked(
                showQualityDialog = false,
                showExtrasSheet = false,
                showShareSheet = false,
                isContextMenuVisible = true,
            ),
            LyricsControlsAutoHideMath.isAutoHideBlocked(
                showQualityDialog = false,
                showExtrasSheet = false,
                showShareSheet = false,
                isContextMenuVisible = false,
                showLyricsControlsSheet = true,
            ),
        )
        assertTrue("Every modal flag must block auto-hide", blockedCases.all { it })
        assertFalse(
            "No modal flags open must not block auto-hide",
            LyricsControlsAutoHideMath.isAutoHideBlocked(
                showQualityDialog = false,
                showExtrasSheet = false,
                showShareSheet = false,
                isContextMenuVisible = false,
            ),
        )

        val state = LyricsControlsAutoHideState(initialControlsVisible = true)
        var delayInvoked = false
        val didHide = state.runAutoHideIfEligible(
            isExpanded = true,
            isLyricsActive = true,
            isPlaying = true,
            isAutoHideBlocked = true,
            delayFn = { delayInvoked = true },
        )

        assertFalse("Blocked auto-hide must not fire", didHide)
        assertFalse("Blocked auto-hide must not schedule delay", delayInvoked)
        assertTrue("Controls must remain visible while blocked", state.controlsVisible)
    }

    @Test
    fun `auto hide does not schedule when paused leaving lyrics collapsed or animations disabled`() = runBlocking {
        val scenarios = listOf(
            // Paused
            listOf(true, true, false, false, false),
            // Left Lyrics sub-view
            listOf(true, false, true, false, false),
            // Collapsed sheet
            listOf(false, true, true, false, false),
            // Animations disabled (instrumentation test safety)
            listOf(true, true, true, false, true),
        )
        for (flags in scenarios) {
            val state = LyricsControlsAutoHideState(initialControlsVisible = true)
            var delayInvoked = false
            val didHide = state.runAutoHideIfEligible(
                isExpanded = flags[0],
                isLyricsActive = flags[1],
                isPlaying = flags[2],
                isAutoHideBlocked = flags[3],
                animationsDisabled = flags[4],
                delayFn = { delayInvoked = true },
            )
            assertFalse("Auto-hide should not fire for flags=$flags", didHide)
            assertFalse("Delay should not run for flags=$flags", delayInvoked)
            assertTrue("Controls should stay visible for flags=$flags", state.controlsVisible)
        }
    }

    @Test
    fun `pending auto hide job cancels cleanly on pause leave lyrics or collapse`() = runBlocking {
        val state = LyricsControlsAutoHideState(initialControlsVisible = true)
        val timerStarted = CompletableDeferred<Unit>()
        val timerGate = CompletableDeferred<Unit>()

        val job = launch {
            state.runAutoHideIfEligible(
                isExpanded = true,
                isLyricsActive = true,
                isPlaying = true,
                isAutoHideBlocked = false,
                delayFn = {
                    timerStarted.complete(Unit)
                    timerGate.await()
                },
            )
        }

        timerStarted.await()
        // Simulate pause / leaving Lyrics / sheet collapse cancelling the LaunchedEffect coroutine.
        job.cancel()
        job.join()

        assertTrue("Cancelled timer must leave controls visible", state.controlsVisible)
    }

    @Test
    fun `pre scroll thresholds hide below minus 10 reveal above plus 10 and ignore deadzone`() {
        val state = LyricsControlsAutoHideState(initialControlsVisible = true)

        // Small scrolls inside [-10f, 10f] are ignored.
        state.onUserVerticalPreScroll(-5f)
        assertTrue("-5f must be ignored while visible", state.controlsVisible)
        state.onUserVerticalPreScroll(-10f)
        assertTrue("Exact -10f boundary must be ignored", state.controlsVisible)

        // Strictly < -10f hides controls.
        state.onUserVerticalPreScroll(-11f)
        assertFalse("-11f must hide controls", state.controlsVisible)

        // Small upward scrolls inside [-10f, 10f] remain hidden.
        state.onUserVerticalPreScroll(5f)
        assertFalse("+5f must be ignored while hidden", state.controlsVisible)
        state.onUserVerticalPreScroll(10f)
        assertFalse("Exact +10f boundary must be ignored", state.controlsVisible)

        // Strictly > +10f reveals controls.
        state.onUserVerticalPreScroll(11f)
        assertTrue("+11f must reveal controls", state.controlsVisible)

        // Non-finite inputs are ignored safely.
        state.onUserVerticalPreScroll(Float.NaN)
        assertTrue("NaN must preserve current visibility", state.controlsVisible)
        state.onUserVerticalPreScroll(Float.NEGATIVE_INFINITY)
        assertTrue("-Infinity must preserve current visibility", state.controlsVisible)
    }

    @Test
    fun `lower half tap toggles cleanly and entering lyrics resets visible`() {
        val state = LyricsControlsAutoHideState(initialControlsVisible = true)

        state.onLowerHalfTap()
        assertFalse("First lower-half tap should hide controls", state.controlsVisible)

        state.onLowerHalfTap()
        assertTrue("Second lower-half tap should reveal controls", state.controlsVisible)

        state.hide()
        assertFalse(state.controlsVisible)
        state.onEnterLyrics()
        assertTrue("Entering Lyrics must always start with controls visible", state.controlsVisible)
    }

    @Test
    fun `controlsFadeRange moves smoothly down to viewport edge with non negative finite bounds`() {
        val viewportHeight = 1000f
        val controlsTop = 620f

        val shown = LyricsControlsAutoHideMath.appleMusicLyricsControlsFadeRange(
            viewportHeight = viewportHeight,
            shift = 0f,
            translationY = 0f,
            controlsTop = controlsTop,
        )
        assertEquals(470f, shown.start, 1e-3f)
        assertEquals(620f, shown.endInclusive, 1e-3f)

        val hidden = LyricsControlsAutoHideMath.appleMusicLyricsControlsFadeRange(
            viewportHeight = viewportHeight,
            shift = LyricsControlsAutoHideMath.CONTROLS_FADE_SHIFT_HIDDEN,
            translationY = 0f,
            controlsTop = controlsTop,
        )
        assertEquals(viewportHeight, hidden.start, 1e-3f)
        assertEquals(1150f, hidden.endInclusive, 1e-3f)

        // Verify smooth monotonic progression across shift in [0f, 0.6f] with zero negative/NaN values.
        var prevStart = -1f
        var prevEnd = -1f
        for (step in 0..60) {
            val shift = step * 0.01f
            val range = LyricsControlsAutoHideMath.appleMusicLyricsControlsFadeRange(
                viewportHeight = viewportHeight,
                shift = shift,
                translationY = 0f,
                controlsTop = controlsTop,
            )
            assertTrue("start must be finite and >= 0 at shift=$shift", range.start.isFinite() && range.start >= 0f)
            assertTrue("end must be finite and >= start at shift=$shift", range.endInclusive.isFinite() && range.endInclusive >= range.start)
            assertTrue("start must monotonically increase at shift=$shift", range.start >= prevStart - 1e-4f)
            assertTrue("end must monotonically increase at shift=$shift", range.endInclusive >= prevEnd - 1e-4f)
            prevStart = range.start
            prevEnd = range.endInclusive
        }

        // Guard extreme / malformed inputs (zero viewport, NaN, Infinity, large translationY).
        val degenerateCases = listOf(
            LyricsControlsAutoHideMath.appleMusicLyricsControlsFadeRange(0f, 0f, 0f, 0f),
            LyricsControlsAutoHideMath.appleMusicLyricsControlsFadeRange(-100f, 0.3f, 0f, 50f),
            LyricsControlsAutoHideMath.appleMusicLyricsControlsFadeRange(Float.NaN, Float.NaN, Float.NaN, Float.NaN),
            LyricsControlsAutoHideMath.appleMusicLyricsControlsFadeRange(800f, Float.POSITIVE_INFINITY, 2000f, -50f),
            LyricsControlsAutoHideMath.appleMusicLyricsControlsFadeRange(800f, -1f, 900f, 40f),
        )
        for (range in degenerateCases) {
            assertTrue("start must be finite & non-negative: $range", range.start.isFinite() && range.start >= 0f)
            assertTrue("end must be finite & >= start: $range", range.endInclusive.isFinite() && range.endInclusive >= range.start)
        }
    }

    @Test
    fun `resolveFloatingControlsAlpha maps fade shift monotonically and guards non finite values`() {
        assertEquals(1f, LyricsControlsAutoHideMath.resolveFloatingControlsAlpha(0f), 1e-4f)
        assertEquals(
            0f,
            LyricsControlsAutoHideMath.resolveFloatingControlsAlpha(
                LyricsControlsAutoHideMath.CONTROLS_FADE_SHIFT_HIDDEN,
            ),
            1e-4f,
        )
        assertEquals(
            0.5f,
            LyricsControlsAutoHideMath.resolveFloatingControlsAlpha(
                LyricsControlsAutoHideMath.CONTROLS_FADE_SHIFT_HIDDEN * 0.5f,
            ),
            1e-4f,
        )

        var prevAlpha = 1.1f
        for (step in 0..60) {
            val shift = step * 0.01f
            val alpha = LyricsControlsAutoHideMath.resolveFloatingControlsAlpha(shift)
            assertTrue("alpha must stay within [0, 1] at shift=$shift", alpha in 0f..1f)
            assertTrue("alpha must decrease monotonically as shift increases", alpha <= prevAlpha + 1e-5f)
            prevAlpha = alpha
        }

        assertEquals(1f, LyricsControlsAutoHideMath.resolveFloatingControlsAlpha(-0.5f), 1e-4f)
        assertEquals(0f, LyricsControlsAutoHideMath.resolveFloatingControlsAlpha(2.0f), 1e-4f)
        assertEquals(1f, LyricsControlsAutoHideMath.resolveFloatingControlsAlpha(Float.NaN), 1e-4f)
        assertEquals(1f, LyricsControlsAutoHideMath.resolveFloatingControlsAlpha(Float.POSITIVE_INFINITY), 1e-4f)
    }
}
