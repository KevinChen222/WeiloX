package com.amplayer.navidrome.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NowPlayingDetailMotionMathTest {

    @Test
    fun `NowPlayingDetailSwitchMath settles cleanly at Lyrics (0f) and Queue (1f) with smooth monotonic cross-dissolve`() {
        val atLyrics = NowPlayingDetailSwitchMath.computeFrame(0f)
        assertEquals(1f, atLyrics.lyricsAlpha, 1e-4f)
        assertEquals(0f, atLyrics.lyricsOffsetDp, 1e-4f)
        assertEquals(1f, atLyrics.lyricsScale, 1e-4f)
        assertTrue(atLyrics.isLyricsMounted)
        assertEquals(0f, atLyrics.queueAlpha, 1e-4f)
        assertFalse(atLyrics.isQueueMounted)

        val atQueue = NowPlayingDetailSwitchMath.computeFrame(1f)
        assertEquals(1f, atQueue.queueAlpha, 1e-4f)
        assertEquals(0f, atQueue.queueOffsetDp, 1e-4f)
        assertEquals(1f, atQueue.queueScale, 1e-4f)
        assertTrue(atQueue.isQueueMounted)
        assertEquals(0f, atQueue.lyricsAlpha, 1e-4f)
        assertFalse(atQueue.isLyricsMounted)

        // Midpoint is symmetric, smooth, and keeps both panels mounted with opposite parallax.
        val mid = NowPlayingDetailSwitchMath.computeFrame(0.5f)
        assertTrue(mid.isLyricsMounted && mid.isQueueMounted)
        assertEquals(mid.lyricsAlpha, mid.queueAlpha, 1e-4f)
        assertTrue(mid.lyricsAlpha in 0.2f..0.6f)
        assertTrue(mid.lyricsOffsetDp < 0f)
        assertTrue(mid.queueOffsetDp > 0f)
        assertEquals(-mid.lyricsOffsetDp, mid.queueOffsetDp, 1e-4f)

        // Verify strict monotonicity across 0..1
        var prevLyricsAlpha = 1f
        var prevQueueAlpha = 0f
        for (step in 1..20) {
            val f = NowPlayingDetailSwitchMath.computeFrame(step / 20f)
            assertTrue("lyricsAlpha must be non-increasing", f.lyricsAlpha <= prevLyricsAlpha + 1e-5f)
            assertTrue("queueAlpha must be non-decreasing", f.queueAlpha >= prevQueueAlpha - 1e-5f)
            prevLyricsAlpha = f.lyricsAlpha
            prevQueueAlpha = f.queueAlpha
        }
    }

    @Test
    fun `QueueDragReorderMath swaps at neighbor midpoints with exact zero-jump layoutShiftPx and respects pinned bounds`() {
        val slots = listOf(
            QueueDragReorderMath.VisibleQueueSlot("q1", absoluteIndex = 1, topPx = 0, heightPx = 100),
            QueueDragReorderMath.VisibleQueueSlot("q2", absoluteIndex = 2, topPx = 100, heightPx = 100),
            QueueDragReorderMath.VisibleQueueSlot("q3", absoluteIndex = 3, topPx = 200, heightPx = 100),
        )

        // Small drag within own slot does not swap
        assertNull(
            QueueDragReorderMath.findSwapTarget(
                draggedItemId = "q1",
                dragOffsetY = 40f,
                visibleSlots = slots,
                minMoveIndex = 1,
                maxMoveIndex = 3,
            ),
        )

        // Crossing q2's midpoint (150px) swaps q1 -> 2 with layoutShiftPx = +100
        val downSwap = QueueDragReorderMath.findSwapTarget(
            draggedItemId = "q1",
            dragOffsetY = 110f,
            visibleSlots = slots,
            minMoveIndex = 1,
            maxMoveIndex = 3,
        )
        assertNotNull(downSwap)
        assertEquals(1, downSwap!!.fromAbsoluteIndex)
        assertEquals(2, downSwap.toAbsoluteIndex)
        assertEquals(100, downSwap.layoutShiftPx)

        // Dragging q3 upward past q2's midpoint swaps q3 -> 2 with layoutShiftPx = -100
        val upSwap = QueueDragReorderMath.findSwapTarget(
            draggedItemId = "q3",
            dragOffsetY = -110f,
            visibleSlots = slots,
            minMoveIndex = 1,
            maxMoveIndex = 3,
        )
        assertNotNull(upSwap)
        assertEquals(3, upSwap!!.fromAbsoluteIndex)
        assertEquals(2, upSwap.toAbsoluteIndex)
        assertEquals(-100, upSwap.layoutShiftPx)

        // Dragging top-most upcoming item upward beyond minMoveIndex never crosses into CURRENT/HISTORY
        assertNull(
            QueueDragReorderMath.findSwapTarget(
                draggedItemId = "q1",
                dragOffsetY = -120f,
                visibleSlots = slots,
                minMoveIndex = 1,
                maxMoveIndex = 3,
            ),
        )
    }

    @Test
    fun `QueueDragReorderMath computes smooth edge auto-scroll velocity`() {
        // Middle of viewport -> zero auto-scroll
        assertEquals(
            0f,
            QueueDragReorderMath.computeAutoScrollVelocityPxPerSec(
                draggedVisualTopPx = 300f,
                draggedVisualBottomPx = 400f,
                viewportStartPx = 0f,
                viewportEndPx = 800f,
                edgeZonePx = 120f,
                maxSpeedPxPerSec = 600f,
            ),
            1e-4f,
        )

        // Near top edge -> negative scroll velocity
        val topVel = QueueDragReorderMath.computeAutoScrollVelocityPxPerSec(
            draggedVisualTopPx = 30f,
            draggedVisualBottomPx = 130f,
            viewportStartPx = 0f,
            viewportEndPx = 800f,
            edgeZonePx = 120f,
            maxSpeedPxPerSec = 600f,
        )
        assertTrue(topVel < -100f)

        // Near bottom edge -> positive scroll velocity
        val bottomVel = QueueDragReorderMath.computeAutoScrollVelocityPxPerSec(
            draggedVisualTopPx = 680f,
            draggedVisualBottomPx = 780f,
            viewportStartPx = 0f,
            viewportEndPx = 800f,
            edgeZonePx = 120f,
            maxSpeedPxPerSec = 600f,
        )
        assertTrue(bottomVel > 100f)
    }
}
