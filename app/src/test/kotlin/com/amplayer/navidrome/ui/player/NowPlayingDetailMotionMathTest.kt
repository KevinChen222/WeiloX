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
    fun `NowPlayingDetailSwitchMath mount thresholds enforce exact boundaries and clamp out-of-range progress`() {
        assertEquals(0.004f, NowPlayingDetailSwitchMath.QUEUE_MOUNT_THRESHOLD, 1e-6f)
        assertEquals(0.996f, NowPlayingDetailSwitchMath.LYRICS_UNMOUNT_THRESHOLD, 1e-6f)
        assertEquals(0f, NowPlayingDetailSwitchMath.targetProgressFor(NowPlayingDetailSwitchMath.Panel.LYRICS), 1e-6f)
        assertEquals(1f, NowPlayingDetailSwitchMath.targetProgressFor(NowPlayingDetailSwitchMath.Panel.QUEUE), 1e-6f)

        // Exact endpoints and out-of-range clamping
        for (p in listOf(-0.25f, 0f)) {
            assertTrue("Lyrics must be mounted at p=$p", NowPlayingDetailSwitchMath.isLyricsMounted(p))
            assertFalse("Queue must be unmounted at p=$p", NowPlayingDetailSwitchMath.isQueueMounted(p))
            val frame = NowPlayingDetailSwitchMath.computeFrame(p)
            assertTrue(frame.isLyricsMounted)
            assertFalse(frame.isQueueMounted)
        }
        for (p in listOf(1f, 1.25f)) {
            assertFalse("Lyrics must be unmounted at p=$p", NowPlayingDetailSwitchMath.isLyricsMounted(p))
            assertTrue("Queue must be mounted at p=$p", NowPlayingDetailSwitchMath.isQueueMounted(p))
            val frame = NowPlayingDetailSwitchMath.computeFrame(p)
            assertFalse(frame.isLyricsMounted)
            assertTrue(frame.isQueueMounted)
        }

        // Exact queue mount boundary (0.004f exclusive -> 0.0041f mounted)
        assertFalse(NowPlayingDetailSwitchMath.isQueueMounted(0.004f))
        assertTrue(NowPlayingDetailSwitchMath.isLyricsMounted(0.004f))
        assertFalse(NowPlayingDetailSwitchMath.computeFrame(0.004f).isQueueMounted)
        assertTrue(NowPlayingDetailSwitchMath.computeFrame(0.004f).isLyricsMounted)

        assertTrue(NowPlayingDetailSwitchMath.isQueueMounted(0.0041f))
        assertTrue(NowPlayingDetailSwitchMath.isLyricsMounted(0.0041f))
        assertTrue(NowPlayingDetailSwitchMath.computeFrame(0.0041f).isQueueMounted)
        assertTrue(NowPlayingDetailSwitchMath.computeFrame(0.0041f).isLyricsMounted)

        // Exact lyrics unmount boundary (0.9959f mounted -> 0.996f unmounted)
        assertTrue(NowPlayingDetailSwitchMath.isLyricsMounted(0.9959f))
        assertTrue(NowPlayingDetailSwitchMath.isQueueMounted(0.9959f))
        assertTrue(NowPlayingDetailSwitchMath.computeFrame(0.9959f).isLyricsMounted)
        assertTrue(NowPlayingDetailSwitchMath.computeFrame(0.9959f).isQueueMounted)

        assertFalse(NowPlayingDetailSwitchMath.isLyricsMounted(0.996f))
        assertTrue(NowPlayingDetailSwitchMath.isQueueMounted(0.996f))
        assertFalse(NowPlayingDetailSwitchMath.computeFrame(0.996f).isLyricsMounted)
        assertTrue(NowPlayingDetailSwitchMath.computeFrame(0.996f).isQueueMounted)
    }

    @Test
    fun `NowPlayingDetailSwitchMath mid-transition reversal flips target policy without transform discontinuity`() {
        val lyrics = NowPlayingDetailSwitchMath.Panel.LYRICS
        val queue = NowPlayingDetailSwitchMath.Panel.QUEUE

        // Before motion begins, switching target forces the incoming panel mounted immediately.
        assertTrue(NowPlayingDetailSwitchMath.shouldMountPanel(queue, progress = 0f, target = queue))
        assertTrue(NowPlayingDetailSwitchMath.shouldMountPanel(lyrics, progress = 1f, target = lyrics))

        // Mid-flight LYRICS -> QUEUE at p = 0.5f: Queue is target on top, Lyrics is outgoing behind.
        val beforeFrame = NowPlayingDetailSwitchMath.computeFrame(0.5f)
        val queueBefore = NowPlayingDetailSwitchMath.panelLayerPolicy(queue, target = queue)
        val lyricsBefore = NowPlayingDetailSwitchMath.panelLayerPolicy(lyrics, target = queue)
        assertTrue(queueBefore.isTarget)
        assertFalse(queueBefore.isOutgoing)
        assertEquals(1f, queueBefore.zIndex, 1e-6f)
        assertFalse(lyricsBefore.isTarget)
        assertTrue(lyricsBefore.isOutgoing)
        assertEquals(0f, lyricsBefore.zIndex, 1e-6f)
        assertTrue(NowPlayingDetailSwitchMath.shouldMountPanel(queue, progress = 0.5f, target = queue))
        assertTrue(NowPlayingDetailSwitchMath.shouldMountPanel(lyrics, progress = 0.5f, target = queue))

        // Mid-transition reversal back to LYRICS at the exact same p = 0.5f:
        // layer ownership flips cleanly while the visual transform frame stays C0-continuous.
        val afterFrame = NowPlayingDetailSwitchMath.computeFrame(0.5f)
        assertEquals(beforeFrame, afterFrame)

        val lyricsAfter = NowPlayingDetailSwitchMath.panelLayerPolicy(lyrics, target = lyrics)
        val queueAfter = NowPlayingDetailSwitchMath.panelLayerPolicy(queue, target = lyrics)
        assertTrue(lyricsAfter.isTarget)
        assertFalse(lyricsAfter.isOutgoing)
        assertEquals(1f, lyricsAfter.zIndex, 1e-6f)
        assertFalse(queueAfter.isTarget)
        assertTrue(queueAfter.isOutgoing)
        assertEquals(0f, queueAfter.zIndex, 1e-6f)

        // Reverse progression from 0.5f back to 0f settles monotonically and unmounts Queue at 0.004f.
        val reverseSamples = listOf(0.5f, 0.4f, 0.25f, 0.1f, 0.0041f, 0.004f, 0f)
        var prev = afterFrame
        for (p in reverseSamples) {
            val f = NowPlayingDetailSwitchMath.computeFrame(p)
            assertTrue("lyricsAlpha should rise on reversal", f.lyricsAlpha >= prev.lyricsAlpha - 1e-5f)
            assertTrue("queueAlpha should fall on reversal", f.queueAlpha <= prev.queueAlpha + 1e-5f)
            assertTrue("lyricsOffsetDp should move toward 0", f.lyricsOffsetDp >= prev.lyricsOffsetDp - 1e-5f)
            assertTrue("queueOffsetDp should recede toward +MAX", f.queueOffsetDp >= prev.queueOffsetDp - 1e-5f)
            assertTrue("lyricsScale should rise toward 1", f.lyricsScale >= prev.lyricsScale - 1e-5f)
            assertTrue("queueScale should recede toward MIN", f.queueScale <= prev.queueScale + 1e-5f)
            assertTrue(NowPlayingDetailSwitchMath.shouldMountPanel(lyrics, progress = p, target = lyrics))
            assertEquals(
                p > NowPlayingDetailSwitchMath.QUEUE_MOUNT_THRESHOLD,
                NowPlayingDetailSwitchMath.shouldMountPanel(queue, progress = p, target = lyrics),
            )
            prev = f
        }
        assertEquals(1f, prev.lyricsAlpha, 1e-4f)
        assertEquals(0f, prev.lyricsOffsetDp, 1e-4f)
        assertEquals(1f, prev.lyricsScale, 1e-4f)
        assertEquals(0f, prev.queueAlpha, 1e-4f)
        assertEquals(NowPlayingDetailSwitchMath.MAX_HORIZONTAL_SHIFT_DP, prev.queueOffsetDp, 1e-4f)
        assertEquals(NowPlayingDetailSwitchMath.MIN_RECEDING_SCALE, prev.queueScale, 1e-4f)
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
