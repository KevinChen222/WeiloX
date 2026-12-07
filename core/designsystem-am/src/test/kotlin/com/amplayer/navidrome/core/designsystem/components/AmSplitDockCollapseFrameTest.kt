package com.amplayer.navidrome.core.designsystem.components

import com.amplayer.navidrome.core.designsystem.theme.AmMotion
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AmSplitDockCollapseFrameTest {

    @Test
    fun `dock scroll collapse tokens align with Mochi Present spring`() {
        assertEquals(AmMotion.Present.dampingRatio, DOCK_SCROLL_COLLAPSE_DAMPING, 1e-4f)
        assertEquals(AmMotion.Present.stiffness, DOCK_SCROLL_COLLAPSE_STIFFNESS, 1e-4f)
    }

    @Test
    fun `computeSplitDockCollapseFrame matches exact stacked and inline endpoints`() {
        val density = 3f
        val containerW = 360f * density
        val stackedInset = DOCK_STACKED_EXTRA_HORIZONTAL_INSET_DP * density
        val compactInset = DOCK_COMPACT_EXTRA_HORIZONTAL_INSET_DP * density
        val regularTabH = 54f * density
        val compactRowH = DOCK_COMPACT_ROW_HEIGHT_DP * density
        val miniH = 44f * density
        val chromeGap = 7f * density
        val inlineGap = DOCK_HORIZONTAL_GAP_DP * density

        val expanded = computeSplitDockCollapseFrame(
            containerWidthPx = containerW,
            stackedInsetPx = stackedInset,
            compactInsetPx = compactInset,
            regularTabHeightPx = regularTabH,
            compactRowHeightPx = compactRowH,
            regularMiniHeightPx = miniH,
            chromeGapPx = chromeGap,
            inlineGapPx = inlineGap,
            minStackedMiniWidthPx = 160f * density,
            minInlineMiniWidthPx = 120f * density,
            collapseProgress = 0f,
        )
        assertEquals(stackedInset, expanded.leftTabLeftPx, 1e-3f)
        assertEquals(regularTabH, expanded.leftTabHeightPx, 1e-3f)
        assertEquals(stackedInset, expanded.searchRightInsetPx, 1e-3f)
        assertEquals(regularTabH, expanded.searchSizePx, 1e-3f)
        assertEquals(stackedInset, expanded.miniPlayerLeftPx, 1e-3f)
        assertEquals(containerW - stackedInset * 2f, expanded.miniPlayerWidthPx, 1e-3f)
        assertEquals(miniH, expanded.miniPlayerHeightPx, 1e-3f)
        assertEquals(regularTabH + chromeGap, expanded.miniPlayerBottomOffsetPx, 1e-3f)
        assertEquals(1f, expanded.rowExpandFraction, 1e-4f)

        val collapsed = computeSplitDockCollapseFrame(
            containerWidthPx = containerW,
            stackedInsetPx = stackedInset,
            compactInsetPx = compactInset,
            regularTabHeightPx = regularTabH,
            compactRowHeightPx = compactRowH,
            regularMiniHeightPx = miniH,
            chromeGapPx = chromeGap,
            inlineGapPx = inlineGap,
            minStackedMiniWidthPx = 160f * density,
            minInlineMiniWidthPx = 120f * density,
            collapseProgress = 1f,
        )
        assertEquals(compactInset, collapsed.leftTabLeftPx, 1e-3f)
        assertEquals(compactRowH, collapsed.leftTabWidthPx, 1e-3f)
        assertEquals(compactRowH, collapsed.leftTabHeightPx, 1e-3f)
        assertEquals(compactInset, collapsed.searchRightInsetPx, 1e-3f)
        assertEquals(compactRowH, collapsed.searchSizePx, 1e-3f)
        assertEquals(compactInset + compactRowH + inlineGap, collapsed.miniPlayerLeftPx, 1e-3f)
        assertEquals(
            containerW - compactInset * 2f - compactRowH * 2f - inlineGap * 2f,
            collapsed.miniPlayerWidthPx,
            1e-3f,
        )
        assertEquals(miniH, collapsed.miniPlayerHeightPx, 1e-3f)
        assertEquals(0f, collapsed.miniPlayerBottomOffsetPx, 1e-3f)
        assertEquals(0f, collapsed.rowExpandFraction, 1e-4f)

        // Exact inline clearance between left circle, MiniPlayer, and right search circle
        val leftCircleRight = collapsed.leftTabLeftPx + collapsed.leftTabWidthPx
        val rightCircleLeft = containerW - collapsed.searchRightInsetPx - collapsed.searchSizePx
        assertEquals(inlineGap, collapsed.miniPlayerLeftPx - leftCircleRight, 1e-3f)
        assertEquals(inlineGap, rightCircleLeft - (collapsed.miniPlayerLeftPx + collapsed.miniPlayerWidthPx), 1e-3f)
    }

    @Test
    fun `computeSplitDockCollapseFrame is strictly monotonic with zero discrete jumps across 0 to 1`() {
        val density = 3f
        val samples = (0..20).map { step ->
            val p = step / 20f
            computeSplitDockCollapseFrame(
                containerWidthPx = 360f * density,
                stackedInsetPx = DOCK_STACKED_EXTRA_HORIZONTAL_INSET_DP * density,
                compactInsetPx = DOCK_COMPACT_EXTRA_HORIZONTAL_INSET_DP * density,
                regularTabHeightPx = 54f * density,
                compactRowHeightPx = DOCK_COMPACT_ROW_HEIGHT_DP * density,
                regularMiniHeightPx = 44f * density,
                chromeGapPx = 7f * density,
                inlineGapPx = DOCK_HORIZONTAL_GAP_DP * density,
                minStackedMiniWidthPx = 160f * density,
                minInlineMiniWidthPx = 120f * density,
                collapseProgress = p,
            )
        }

        val totalWidthDelta = abs(samples.first().miniPlayerWidthPx - samples.last().miniPlayerWidthPx)
        val totalLeftDelta = abs(samples.last().miniPlayerLeftPx - samples.first().miniPlayerLeftPx)
        val totalBottomDelta = abs(samples.first().miniPlayerBottomOffsetPx - samples.last().miniPlayerBottomOffsetPx)
        val expectedStepWidth = totalWidthDelta / 20f
        val expectedStepLeft = totalLeftDelta / 20f
        val expectedStepBottom = totalBottomDelta / 20f

        for (i in 1 until samples.size) {
            val prev = samples[i - 1]
            val curr = samples[i]

            // Monotonic progression for every channel
            assertTrue("leftTabLeftPx must advance monotonically", curr.leftTabLeftPx >= prev.leftTabLeftPx - 1e-3f)
            assertTrue("leftTabWidthPx must shrink monotonically", curr.leftTabWidthPx <= prev.leftTabWidthPx + 1e-3f)
            assertTrue("leftTabHeightPx must shrink monotonically", curr.leftTabHeightPx <= prev.leftTabHeightPx + 1e-3f)
            assertTrue("searchSizePx must shrink monotonically", curr.searchSizePx <= prev.searchSizePx + 1e-3f)
            assertTrue("miniPlayerLeftPx must advance monotonically", curr.miniPlayerLeftPx >= prev.miniPlayerLeftPx - 1e-3f)
            assertTrue("miniPlayerWidthPx must shrink monotonically", curr.miniPlayerWidthPx <= prev.miniPlayerWidthPx + 1e-3f)
            assertTrue("miniPlayerBottomOffsetPx must descend monotonically", curr.miniPlayerBottomOffsetPx <= prev.miniPlayerBottomOffsetPx + 1e-3f)
            assertTrue("rowExpandFraction must decrease monotonically", curr.rowExpandFraction <= prev.rowExpandFraction + 1e-4f)
            assertEquals("miniPlayerHeightPx must remain constant 44dp", prev.miniPlayerHeightPx, curr.miniPlayerHeightPx, 1e-3f)

            // Constant per-5% step proves zero threshold jumps anywhere in [0, 1]
            assertEquals(expectedStepWidth, prev.miniPlayerWidthPx - curr.miniPlayerWidthPx, 1e-2f)
            assertEquals(expectedStepLeft, curr.miniPlayerLeftPx - prev.miniPlayerLeftPx, 1e-2f)
            assertEquals(expectedStepBottom, prev.miniPlayerBottomOffsetPx - curr.miniPlayerBottomOffsetPx, 1e-2f)
        }
    }

    @Test
    fun `computeSplitDockCollapseFrame guards spring overshoot and non-finite inputs`() {
        val density = 3f
        for (p in listOf(-0.02f, 1.02f, -5f, 5f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            val frame = computeSplitDockCollapseFrame(
                containerWidthPx = 360f * density,
                stackedInsetPx = 3f * density,
                compactInsetPx = 8f * density,
                regularTabHeightPx = 54f * density,
                compactRowHeightPx = 44f * density,
                regularMiniHeightPx = 44f * density,
                chromeGapPx = 7f * density,
                inlineGapPx = 7f * density,
                minStackedMiniWidthPx = 160f * density,
                minInlineMiniWidthPx = 120f * density,
                collapseProgress = p,
            )
            assertTrue(frame.leftTabWidthPx.isFinite() && frame.leftTabWidthPx > 0f)
            assertTrue(frame.searchSizePx.isFinite() && frame.searchSizePx > 0f)
            assertTrue(frame.miniPlayerLeftPx.isFinite() && frame.miniPlayerLeftPx >= 0f)
            assertTrue(frame.miniPlayerWidthPx.isFinite() && frame.miniPlayerWidthPx > 0f)
            assertTrue(frame.miniPlayerHeightPx.isFinite() && frame.miniPlayerHeightPx > 0f)
            assertTrue(frame.miniPlayerBottomOffsetPx.isFinite())
            assertTrue(frame.rowExpandFraction in 0f..1f)
        }
    }
}
