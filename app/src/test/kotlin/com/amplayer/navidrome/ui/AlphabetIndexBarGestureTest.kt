package com.amplayer.navidrome.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ui.feice.mochi.list.IndexBarGestureDecision
import ui.feice.mochi.list.IndexBarGestureSession

class AlphabetIndexBarGestureTest {

    @Test
    fun `horizontal swipe from right edge yields without engaging or triggering tap`() {
        val session = IndexBarGestureSession(downX = 50f, downY = 300f, touchSlopPx = 16f)

        // Initial sub-slop horizontal movement stays undecided (never consumes or selects)
        assertEquals(
            IndexBarGestureSession.MoveOutcome.WAIT,
            session.onMove(x = 40f, y = 301f),
        )
        assertEquals(IndexBarGestureSession.State.UNDECIDED, session.state)

        // Crossing touch slop horizontally yields cleanly to system back gesture
        assertEquals(
            IndexBarGestureSession.MoveOutcome.YIELD,
            session.onMove(x = 28f, y = 303f),
        )
        assertEquals(IndexBarGestureSession.State.YIELDED, session.state)

        // Subsequent vertical drift or release never triggers index scrub or tap
        assertEquals(
            IndexBarGestureSession.MoveOutcome.IGNORE,
            session.onMove(x = 26f, y = 420f),
        )
        assertFalse(session.onRelease(x = 26f, y = 420f, isConsumed = false))
    }

    @Test
    fun `ambiguous diagonal movement yields instead of jumping index`() {
        // 45-degree diagonal beyond touch slop
        assertEquals(
            IndexBarGestureDecision.YIELD,
            IndexBarGestureSession.evaluateDirection(totalDxPx = -16f, totalDyPx = 16f, touchSlopPx = 16f),
        )
        // Slightly vertical-biased but still ambiguous diagonal (|dy| / |dx| = 1.2 < 1.5)
        val session = IndexBarGestureSession(downX = 48f, downY = 200f, touchSlopPx = 16f)
        assertEquals(
            IndexBarGestureSession.MoveOutcome.YIELD,
            session.onMove(x = 33f, y = 218f),
        )
        assertEquals(IndexBarGestureSession.State.YIELDED, session.state)
        assertFalse(session.onRelease(x = 33f, y = 218f, isConsumed = false))
    }

    @Test
    fun `minor sub-slop jitter does not prematurely trigger drag and system cancel never taps`() {
        val session = IndexBarGestureSession(downX = 48f, downY = 250f, touchSlopPx = 16f)

        assertEquals(IndexBarGestureSession.MoveOutcome.WAIT, session.onMove(x = 45f, y = 254f))
        assertEquals(IndexBarGestureSession.MoveOutcome.WAIT, session.onMove(x = 51f, y = 246f))
        assertEquals(IndexBarGestureSession.MoveOutcome.WAIT, session.onMove(x = 42f, y = 256f))
        assertEquals(IndexBarGestureSession.State.UNDECIDED, session.state)

        // When Android system back cancels the gesture while sub-slop (consumed release), no tap fires
        assertFalse(session.onRelease(x = 42f, y = 256f, isConsumed = true))
        assertEquals(IndexBarGestureSession.State.YIELDED, session.state)
    }

    @Test
    fun `clear vertical drag engages and scrubs smoothly across multiple letters even with later horizontal drift`() {
        val session = IndexBarGestureSession(downX = 48f, downY = 120f, touchSlopPx = 16f)

        // Sub-slop wait
        assertEquals(IndexBarGestureSession.MoveOutcome.WAIT, session.onMove(x = 47f, y = 130f))

        // Exceeds slop with clear vertical dominance (dx = -4, dy = 24 -> ratio 6.0 >= 1.5)
        assertEquals(
            IndexBarGestureSession.MoveOutcome.ENGAGE_AND_SCRUB,
            session.onMove(x = 44f, y = 144f),
        )
        assertEquals(IndexBarGestureSession.State.ENGAGED, session.state)

        // Continuous scrubbing across multiple letters stays engaged even if thumb drifts horizontally
        assertEquals(IndexBarGestureSession.MoveOutcome.SCRUB, session.onMove(x = 20f, y = 220f))
        assertEquals(IndexBarGestureSession.MoveOutcome.SCRUB, session.onMove(x = 12f, y = 340f))
        assertEquals(IndexBarGestureSession.MoveOutcome.SCRUB, session.onMove(x = 30f, y = 460f))

        // Release after scrubbing does not fire an extra single-tap event
        assertFalse(session.onRelease(x = 30f, y = 460f, isConsumed = false))
    }

    @Test
    fun `normal single tap commits immediately on unconsumed release while fast single-frame horizontal flick does not`() {
        // Exact stationary tap
        val stationaryTap = IndexBarGestureSession(downX = 48f, downY = 300f, touchSlopPx = 16f)
        assertTrue(stationaryTap.onRelease(x = 48f, y = 300f, isConsumed = false))
        assertEquals(IndexBarGestureSession.State.TAPPED, stationaryTap.state)

        // Tap with tiny natural finger tremor (< touchSlop)
        val slightTremorTap = IndexBarGestureSession(downX = 48f, downY = 300f, touchSlopPx = 16f)
        assertEquals(IndexBarGestureSession.MoveOutcome.WAIT, slightTremorTap.onMove(x = 45f, y = 304f))
        assertTrue(slightTremorTap.onRelease(x = 46f, y = 303f, isConsumed = false))
        assertEquals(IndexBarGestureSession.State.TAPPED, slightTremorTap.state)

        // Single-frame horizontal flick straight from DOWN to UP without intermediate MOVE must NOT tap
        val fastHorizontalFlick = IndexBarGestureSession(downX = 48f, downY = 300f, touchSlopPx = 16f)
        assertFalse(fastHorizontalFlick.onRelease(x = 10f, y = 302f, isConsumed = false))
        assertEquals(IndexBarGestureSession.State.YIELDED, fastHorizontalFlick.state)
    }

    @Test
    fun `already consumed pointer move while undecided yields immediately`() {
        val session = IndexBarGestureSession(downX = 48f, downY = 300f, touchSlopPx = 16f)
        assertEquals(
            IndexBarGestureSession.MoveOutcome.YIELD,
            session.onMove(x = 48f, y = 302f, isConsumed = true),
        )
        assertEquals(IndexBarGestureSession.State.YIELDED, session.state)
        assertFalse(session.onRelease(x = 48f, y = 302f, isConsumed = false))
    }
}
