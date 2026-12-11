// Copyright 2026, mochi-compose contributors
// SPDX-License-Identifier: Apache-2.0

package ui.feice.mochi.gesture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ui.feice.mochi.basic.MochiTrigger

class PressSlideGestureAntiMisfireTest {

    private val touchSlopPx = 24f

    @Test
    fun closedUnsuppressedButtonDoesNotConsumeActionDown() {
        assertFalse(
            "Closed unsuppressed menu button must not consume ACTION_DOWN so parent scrolling works cleanly",
            MochiButtonGesturePolicy.shouldConsumeDown(wasOpen = false, isReopenSuppressed = false),
        )
        assertTrue(
            "Open button consumes ACTION_DOWN for tap-to-dismiss",
            MochiButtonGesturePolicy.shouldConsumeDown(wasOpen = true, isReopenSuppressed = false),
        )
        assertTrue(
            "Reopen-suppressed button consumes ACTION_DOWN to swallow stray repeat taps",
            MochiButtonGesturePolicy.shouldConsumeDown(wasOpen = false, isReopenSuppressed = true),
        )
    }

    @Test
    fun holdDelayGuardsBothPressAndLongPressTriggersAgainstInstantOpen() {
        val pressDelay = MochiButtonGesturePolicy.resolveHoldDelayMs(
            trigger = MochiTrigger.Press,
            longPressTimeoutMs = 500L,
        )
        val longPressDelay = MochiButtonGesturePolicy.resolveHoldDelayMs(
            trigger = MochiTrigger.LongPress,
            longPressTimeoutMs = 500L,
        )
        val clampedLongPressDelay = MochiButtonGesturePolicy.resolveHoldDelayMs(
            trigger = MochiTrigger.LongPress,
            longPressTimeoutMs = 120L,
        )

        assertEquals(MochiButtonGesturePolicy.PRESS_TRIGGER_HOLD_DELAY_MS, pressDelay)
        assertEquals(500L, longPressDelay)
        assertEquals(MochiButtonGesturePolicy.PRESS_TRIGGER_HOLD_DELAY_MS, clampedLongPressDelay)
    }

    @Test
    fun preOpenMovementPastTouchSlopOrConsumedCancelsAndYieldsToScroll() {
        assertEquals(
            MochiButtonPreOpenDecision.KEEP_HOLDING,
            MochiButtonGesturePolicy.evaluatePreOpenMove(
                movedDistancePx = 0f,
                touchSlopPx = touchSlopPx,
                isConsumed = false,
            ),
        )
        assertEquals(
            MochiButtonPreOpenDecision.KEEP_HOLDING,
            MochiButtonGesturePolicy.evaluatePreOpenMove(
                movedDistancePx = touchSlopPx,
                touchSlopPx = touchSlopPx,
                isConsumed = false,
            ),
        )
        assertEquals(
            MochiButtonPreOpenDecision.CANCEL_YIELD,
            MochiButtonGesturePolicy.evaluatePreOpenMove(
                movedDistancePx = touchSlopPx + 1f,
                touchSlopPx = touchSlopPx,
                isConsumed = false,
            ),
        )
        assertEquals(
            MochiButtonPreOpenDecision.CANCEL_YIELD,
            MochiButtonGesturePolicy.evaluatePreOpenMove(
                movedDistancePx = 4f,
                touchSlopPx = touchSlopPx,
                isConsumed = true,
            ),
        )
        assertEquals(
            MochiButtonPreOpenDecision.CANCEL_YIELD,
            MochiButtonGesturePolicy.evaluatePreOpenMove(
                movedDistancePx = Float.NaN,
                touchSlopPx = touchSlopPx,
                isConsumed = false,
            ),
        )
    }

    @Test
    fun quickTapUpActivatesWhileMovedOrConsumedUpCancels() {
        assertEquals(
            MochiButtonPreOpenDecision.TAP_ACTIVATE,
            MochiButtonGesturePolicy.evaluatePreOpenUp(
                movedDistancePx = 4f,
                touchSlopPx = touchSlopPx,
                isConsumed = false,
            ),
        )
        assertEquals(
            MochiButtonPreOpenDecision.TAP_ACTIVATE,
            MochiButtonGesturePolicy.evaluatePreOpenUp(
                movedDistancePx = touchSlopPx,
                touchSlopPx = touchSlopPx,
                isConsumed = false,
            ),
        )
        assertEquals(
            MochiButtonPreOpenDecision.CANCEL_YIELD,
            MochiButtonGesturePolicy.evaluatePreOpenUp(
                movedDistancePx = touchSlopPx + 1f,
                touchSlopPx = touchSlopPx,
                isConsumed = false,
            ),
        )
        assertEquals(
            MochiButtonPreOpenDecision.CANCEL_YIELD,
            MochiButtonGesturePolicy.evaluatePreOpenUp(
                movedDistancePx = 0f,
                touchSlopPx = touchSlopPx,
                isConsumed = true,
            ),
        )
    }

    @Test
    fun stationaryHoldTimeoutOpensForSlideSelectWhileMovedOrConsumedCancels() {
        assertEquals(
            MochiButtonPreOpenDecision.HOLD_OPEN,
            MochiButtonGesturePolicy.evaluateHoldTimeout(
                movedDistancePx = 0f,
                touchSlopPx = touchSlopPx,
                isConsumed = false,
            ),
        )
        assertEquals(
            MochiButtonPreOpenDecision.HOLD_OPEN,
            MochiButtonGesturePolicy.evaluateHoldTimeout(
                movedDistancePx = touchSlopPx,
                touchSlopPx = touchSlopPx,
                isConsumed = false,
            ),
        )
        assertEquals(
            MochiButtonPreOpenDecision.CANCEL_YIELD,
            MochiButtonGesturePolicy.evaluateHoldTimeout(
                movedDistancePx = touchSlopPx + 1f,
                touchSlopPx = touchSlopPx,
                isConsumed = false,
            ),
        )
        assertEquals(
            MochiButtonPreOpenDecision.CANCEL_YIELD,
            MochiButtonGesturePolicy.evaluateHoldTimeout(
                movedDistancePx = 0f,
                touchSlopPx = touchSlopPx,
                isConsumed = true,
            ),
        )
    }
}
