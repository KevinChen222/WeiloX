package com.amplayer.navidrome.ui.player

import com.amplayer.navidrome.core.model.PlaybackQueueItem
import com.amplayer.navidrome.core.model.QueueSection
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NowPlayingDetailMotionMathTest {

    @Test
    fun `NowPlayingDetailSwitchMath settles cleanly at Lyrics (0f) and Queue (1f) with exact mirror symmetry and smooth monotonic cross-dissolve`() {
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

        // Midpoint is symmetric, smooth, balanced in luminance (no dark dip), with opposite parallax.
        val mid = NowPlayingDetailSwitchMath.computeFrame(0.5f)
        assertTrue(mid.isLyricsMounted && mid.isQueueMounted)
        assertEquals(mid.lyricsAlpha, mid.queueAlpha, 1e-4f)
        assertTrue(mid.lyricsAlpha in 0.35f..0.65f)
        assertTrue(mid.lyricsOffsetDp < 0f)
        assertTrue(mid.queueOffsetDp > 0f)
        assertEquals(-mid.lyricsOffsetDp, mid.queueOffsetDp, 1e-4f)

        // Verify strict monotonicity AND exact mirror symmetry across 0..1
        var prevLyricsAlpha = 1f
        var prevQueueAlpha = 0f
        for (step in 0..20) {
            val p = step / 20f
            val f = NowPlayingDetailSwitchMath.computeFrame(p)
            val mirror = NowPlayingDetailSwitchMath.computeFrame(1f - p)
            assertEquals("lyricsAlpha(p) must mirror queueAlpha(1-p)", f.lyricsAlpha, mirror.queueAlpha, 1e-4f)
            assertEquals("lyricsOffsetDp(p) must mirror -queueOffsetDp(1-p)", f.lyricsOffsetDp, -mirror.queueOffsetDp, 1e-4f)
            assertEquals("lyricsScale(p) must mirror queueScale(1-p)", f.lyricsScale, mirror.queueScale, 1e-4f)
            assertTrue("lyricsAlpha must be non-increasing", f.lyricsAlpha <= prevLyricsAlpha + 1e-5f)
            assertTrue("queueAlpha must be non-decreasing", f.queueAlpha >= prevQueueAlpha - 1e-5f)
            prevLyricsAlpha = f.lyricsAlpha
            prevQueueAlpha = f.queueAlpha
        }
    }

    @Test
    fun `QueueDragReorderMath swaps by finger-anchored visualTop and applies cross-section optimistic moves`() {
        val slots = listOf(
            QueueDragReorderMath.VisibleQueueSlot("q1", absoluteIndex = 1, topPx = 30, heightPx = 100),
            // 30px section header gap between q1 (priority) and q2 (continuation)
            QueueDragReorderMath.VisibleQueueSlot("q2", absoluteIndex = 2, topPx = 160, heightPx = 100),
            QueueDragReorderMath.VisibleQueueSlot("q3", absoluteIndex = 3, topPx = 260, heightPx = 100),
        )

        // Small drag within own slot does not swap
        assertNull(
            QueueDragReorderMath.findSwapTargetByVisualTop(
                draggedItemId = "q1",
                draggedVisualTopPx = 70f,
                visibleSlots = slots,
                minMoveIndex = 1,
                maxMoveIndex = 3,
            ),
        )

        // Dragging q1 across section header past q2's midpoint (210px): visualTop = 165 -> center = 215
        val crossSectionSwap = QueueDragReorderMath.findSwapTargetByVisualTop(
            draggedItemId = "q1",
            draggedVisualTopPx = 165f,
            visibleSlots = slots,
            minMoveIndex = 1,
            maxMoveIndex = 3,
        )
        assertNotNull(crossSectionSwap)
        assertEquals(1, crossSectionSwap!!.fromAbsoluteIndex)
        assertEquals(2, crossSectionSwap.toAbsoluteIndex)

        // Optimistic move adopts destination neighbor's section cleanly
        val srv = ServerId("srv-1")
        val items = listOf(
            PlaybackQueueItem("q1", Song(id = "s1", serverId = srv, title = "A", displayArtist = "X", albumTitle = "Al"), QueueSection.UP_NEXT_PRIORITY, 0),
            PlaybackQueueItem("q2", Song(id = "s2", serverId = srv, title = "B", displayArtist = "X", albumTitle = "Al"), QueueSection.CONTINUATION, 1),
            PlaybackQueueItem("q3", Song(id = "s3", serverId = srv, title = "C", displayArtist = "X", albumTitle = "Al"), QueueSection.AUTOPLAY, 2),
        )
        val movedToCont = QueueDragReorderMath.applyOptimisticMove(items, fromLocalIndex = 0, toLocalIndex = 1)
        assertEquals(listOf("q2", "q1", "q3"), movedToCont.map { it.queueItemId })
        assertEquals(QueueSection.CONTINUATION, movedToCont[1].section)

        val movedToAuto = QueueDragReorderMath.applyOptimisticMove(movedToCont, fromLocalIndex = 1, toLocalIndex = 2)
        assertEquals(listOf("q2", "q3", "q1"), movedToAuto.map { it.queueItemId })
        assertEquals(QueueSection.AUTOPLAY, movedToAuto[2].section)

        // Dragging top-most upcoming item upward beyond minMoveIndex never crosses into CURRENT/HISTORY
        assertNull(
            QueueDragReorderMath.findSwapTargetByVisualTop(
                draggedItemId = "q1",
                draggedVisualTopPx = -90f,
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
