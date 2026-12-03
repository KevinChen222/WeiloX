package com.amplayer.navidrome.ui.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackSwipeActionRowTest {

    @Test
    fun `evaluateGestureLock guards left edge for back gesture, yields vertical, and locks valid horizontal swipes`() {
        val slop = 16f
        val leftGuard = 72f // 24dp @ 3x

        // Below touch slop remains undecided
        assertEquals(
            TrackSwipeActionMath.GestureLockDecision.UNDECIDED,
            TrackSwipeActionMath.evaluateGestureLock(
                downX = 200f,
                leftEdgeGuardPx = leftGuard,
                totalDxPx = 10f,
                totalDyPx = 6f,
                touchSlopPx = slop,
                enablePlayNext = true,
                enablePlayLater = true,
            ),
        )

        // Vertical drag yields to LazyColumn
        assertEquals(
            TrackSwipeActionMath.GestureLockDecision.YIELD,
            TrackSwipeActionMath.evaluateGestureLock(
                downX = 200f,
                leftEdgeGuardPx = leftGuard,
                totalDxPx = 8f,
                totalDyPx = 28f,
                touchSlopPx = slop,
                enablePlayNext = true,
                enablePlayLater = true,
            ),
        )

        // Swipe right starting inside left edge guard yields to system/parallax back navigation
        assertEquals(
            TrackSwipeActionMath.GestureLockDecision.YIELD,
            TrackSwipeActionMath.evaluateGestureLock(
                downX = 40f,
                leftEdgeGuardPx = leftGuard,
                totalDxPx = 42f,
                totalDyPx = 4f,
                touchSlopPx = slop,
                enablePlayNext = true,
                enablePlayLater = true,
            ),
        )

        // Swipe right starting past left edge guard locks horizontal for Play Next
        assertEquals(
            TrackSwipeActionMath.GestureLockDecision.LOCK_HORIZONTAL,
            TrackSwipeActionMath.evaluateGestureLock(
                downX = 120f,
                leftEdgeGuardPx = leftGuard,
                totalDxPx = 42f,
                totalDyPx = 4f,
                touchSlopPx = slop,
                enablePlayNext = true,
                enablePlayLater = true,
            ),
        )

        // Swipe left locks horizontal for Play Later even near left edge
        assertEquals(
            TrackSwipeActionMath.GestureLockDecision.LOCK_HORIZONTAL,
            TrackSwipeActionMath.evaluateGestureLock(
                downX = 40f,
                leftEdgeGuardPx = leftGuard,
                totalDxPx = -42f,
                totalDyPx = 4f,
                touchSlopPx = slop,
                enablePlayNext = true,
                enablePlayLater = true,
            ),
        )

        // Disabled directions yield
        assertEquals(
            TrackSwipeActionMath.GestureLockDecision.YIELD,
            TrackSwipeActionMath.evaluateGestureLock(
                downX = 200f,
                leftEdgeGuardPx = leftGuard,
                totalDxPx = 42f,
                totalDyPx = 2f,
                touchSlopPx = slop,
                enablePlayNext = false,
                enablePlayLater = true,
            ),
        )
        assertEquals(
            TrackSwipeActionMath.GestureLockDecision.YIELD,
            TrackSwipeActionMath.evaluateGestureLock(
                downX = 200f,
                leftEdgeGuardPx = leftGuard,
                totalDxPx = -42f,
                totalDyPx = 2f,
                touchSlopPx = slop,
                enablePlayNext = true,
                enablePlayLater = false,
            ),
        )
    }

    @Test
    fun `mapRawOffsetToVisualPx tracks 1-to-1 within threshold and rubber-bands both directions beyond threshold`() {
        val threshold = 216f
        val overswipe = 108f

        assertEquals(100f, TrackSwipeActionMath.mapRawOffsetToVisualPx(100f, threshold, overswipe, true, true), 1e-4f)
        assertEquals(-100f, TrackSwipeActionMath.mapRawOffsetToVisualPx(-100f, threshold, overswipe, true, true), 1e-4f)
        assertEquals(threshold, TrackSwipeActionMath.mapRawOffsetToVisualPx(threshold, threshold, overswipe, true, true), 1e-4f)
        assertEquals(-threshold, TrackSwipeActionMath.mapRawOffsetToVisualPx(-threshold, threshold, overswipe, true, true), 1e-4f)

        val overRight = TrackSwipeActionMath.mapRawOffsetToVisualPx(450f, threshold, overswipe, true, true)
        assertTrue(overRight > threshold && overRight < threshold + overswipe)

        val overLeft = TrackSwipeActionMath.mapRawOffsetToVisualPx(-450f, threshold, overswipe, true, true)
        assertTrue(overLeft < -threshold && overLeft > -(threshold + overswipe))

        // Disabled direction clamps at 0
        assertEquals(0f, TrackSwipeActionMath.mapRawOffsetToVisualPx(120f, threshold, overswipe, false, true), 1e-4f)
        assertEquals(0f, TrackSwipeActionMath.mapRawOffsetToVisualPx(-120f, threshold, overswipe, true, false), 1e-4f)
    }

    @Test
    fun `evaluateArmedDirection distinguishes play next, play later, and retreat cancellation`() {
        val threshold = 216f

        assertEquals(
            TrackSwipeActionMath.SwipeDirection.NONE,
            TrackSwipeActionMath.evaluateArmedDirection(0f, threshold),
        )
        assertEquals(
            TrackSwipeActionMath.SwipeDirection.NONE,
            TrackSwipeActionMath.evaluateArmedDirection(180f, threshold),
        )
        assertEquals(
            TrackSwipeActionMath.SwipeDirection.NONE,
            TrackSwipeActionMath.evaluateArmedDirection(-180f, threshold),
        )
        assertEquals(
            TrackSwipeActionMath.SwipeDirection.PLAY_NEXT,
            TrackSwipeActionMath.evaluateArmedDirection(216f, threshold),
        )
        assertEquals(
            TrackSwipeActionMath.SwipeDirection.PLAY_LATER,
            TrackSwipeActionMath.evaluateArmedDirection(-216f, threshold),
        )

        // Visuals reflect armed state cleanly
        val rightArmed = TrackSwipeActionMath.computeRevealVisuals(230f, threshold, TrackSwipeActionMath.SwipeDirection.PLAY_NEXT)
        assertTrue(rightArmed.isArmed)
        assertEquals(1f, rightArmed.iconAlpha, 1e-4f)

        val leftArmed = TrackSwipeActionMath.computeRevealVisuals(-230f, threshold, TrackSwipeActionMath.SwipeDirection.PLAY_LATER)
        assertTrue(leftArmed.isArmed)
        assertEquals(1f, leftArmed.iconAlpha, 1e-4f)

        val idleOpposite = TrackSwipeActionMath.computeRevealVisuals(230f, threshold, TrackSwipeActionMath.SwipeDirection.PLAY_LATER)
        assertFalse(idleOpposite.isArmed)
        assertEquals(0f, idleOpposite.iconAlpha, 1e-4f)
    }
}
