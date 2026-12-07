package com.amplayer.navidrome.core.miniplayer

import com.amplayer.navidrome.core.designsystem.components.DOCK_COMPACT_EXTRA_HORIZONTAL_INSET_DP
import com.amplayer.navidrome.core.designsystem.components.DOCK_COMPACT_ROW_HEIGHT_DP
import com.amplayer.navidrome.core.designsystem.components.DOCK_HORIZONTAL_GAP_DP
import com.amplayer.navidrome.core.designsystem.components.DOCK_STACKED_EXTRA_HORIZONTAL_INSET_DP
import com.amplayer.navidrome.core.designsystem.components.computeSplitDockCollapseFrame
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MiniPlayerCollapseContinuityTest {

    @Test
    fun `computeCollapseChrome matches regular and compact endpoints exactly`() {
        val expanded = MiniPlayerChromeSpec.computeCollapseChrome(0f)
        assertEquals(0f, expanded.collapseProgress, 1e-4f)
        assertEquals(MiniPlayerChromeSpec.ARTWORK_SIZE_DP, expanded.artworkSizeDp, 1e-4f)
        assertEquals(MiniPlayerMorphEngine.MINI_ARTWORK_CORNER_DP, expanded.artworkCornerDp, 1e-4f)
        assertEquals(MiniPlayerChromeSpec.EXPANDED_ARTWORK_TEXT_GAP_DP, expanded.artworkToTextGapDp, 1e-4f)
        assertEquals(MiniPlayerChromeSpec.EXPANDED_EDGE_FADE_DP, expanded.edgeFadeWidthDp, 1e-4f)
        assertEquals(1f, expanded.titleScale, 1e-4f)
        assertEquals(0f, expanded.titleVerticalOffsetDp, 1e-4f)
        assertEquals(1f, expanded.artistAlpha, 1e-4f)
        assertEquals(1f, expanded.nextButtonWidthFraction, 1e-4f)
        assertEquals(1f, expanded.nextButtonAlpha, 1e-4f)
        assertEquals(1f, expanded.nextButtonScale, 1e-4f)
        assertTrue(expanded.isNextButtonMounted)
        assertTrue(expanded.isNextButtonInteractive)

        val compact = MiniPlayerChromeSpec.computeCollapseChrome(1f)
        assertEquals(1f, compact.collapseProgress, 1e-4f)
        assertEquals(MiniPlayerChromeSpec.ARTWORK_SIZE_DP, compact.artworkSizeDp, 1e-4f)
        assertEquals(MiniPlayerMorphEngine.MINI_ARTWORK_CORNER_DP, compact.artworkCornerDp, 1e-4f)
        assertEquals(MiniPlayerChromeSpec.COMPACT_ARTWORK_TEXT_GAP_DP, compact.artworkToTextGapDp, 1e-4f)
        assertEquals(MiniPlayerChromeSpec.COMPACT_EDGE_FADE_DP, compact.edgeFadeWidthDp, 1e-4f)
        assertEquals(1f, compact.titleScale, 1e-4f)
        assertEquals(0f, compact.titleVerticalOffsetDp, 1e-4f)
        assertEquals(1f, compact.artistAlpha, 1e-4f)
        assertEquals(0f, compact.nextButtonWidthFraction, 1e-4f)
        assertEquals(0f, compact.nextButtonAlpha, 1e-4f)
        assertEquals(MiniPlayerChromeSpec.NEXT_BUTTON_HIDDEN_SCALE, compact.nextButtonScale, 1e-4f)
        assertFalse(compact.isNextButtonMounted)
        assertFalse(compact.isNextButtonInteractive)
    }

    @Test
    fun `internal chrome channels and text viewport transition monotonically with zero discrete jumps across 0 to 1`() {
        val samples = (0..20).map { idx ->
            val p = idx / 20f
            val dockFrame = computeSplitDockCollapseFrame(
                containerWidthPx = 360f,
                stackedInsetPx = DOCK_STACKED_EXTRA_HORIZONTAL_INSET_DP,
                compactInsetPx = DOCK_COMPACT_EXTRA_HORIZONTAL_INSET_DP,
                regularTabHeightPx = 54f,
                compactRowHeightPx = DOCK_COMPACT_ROW_HEIGHT_DP,
                regularMiniHeightPx = MiniPlayerChromeSpec.COMPACT_BAR_HEIGHT_DP,
                chromeGapPx = 7f,
                inlineGapPx = DOCK_HORIZONTAL_GAP_DP,
                minStackedMiniWidthPx = 160f,
                minInlineMiniWidthPx = 120f,
                collapseProgress = p,
            )
            val chrome = MiniPlayerChromeSpec.computeCollapseChrome(p)
            val textViewportDp = MiniPlayerChromeSpec.computeTextViewportWidthDp(
                capsuleWidthDp = dockFrame.miniPlayerWidthPx,
                collapseProgress = p,
            )
            Triple(p, chrome, textViewportDp)
        }

        val totalViewportDelta = samples.first().third - samples.last().third
        assertTrue("Expected positive viewport shrink from stacked to inline", totalViewportDelta > 50f)
        val expectedViewportStep = totalViewportDelta / 20f

        for (i in 1 until samples.size) {
            val (_, prev, prevViewport) = samples[i - 1]
            val (p, curr, currViewport) = samples[i]

            // Title scale, vertical offset, artwork dimensions, and artist alpha never pop or jump
            assertEquals("Title scale must stay strictly 1.0 at p=$p", 1f, curr.titleScale, 1e-5f)
            assertEquals("Title vertical offset must stay 0dp at p=$p", 0f, curr.titleVerticalOffsetDp, 1e-5f)
            assertEquals("Artwork size must stay crisp 30dp at p=$p", MiniPlayerChromeSpec.ARTWORK_SIZE_DP, curr.artworkSizeDp, 1e-5f)
            assertEquals("Artwork corner must stay 6dp at p=$p", MiniPlayerMorphEngine.MINI_ARTWORK_CORNER_DP, curr.artworkCornerDp, 1e-5f)
            assertEquals("Artist alpha must stay 1.0 at p=$p", 1f, curr.artistAlpha, 1e-5f)

            // Gaps & marquee fade interpolate smoothly without discrete steps
            assertTrue("artworkToTextGapDp must shrink monotonically", curr.artworkToTextGapDp <= prev.artworkToTextGapDp + 1e-4f)
            assertTrue("artworkToTextGapDp step must be tiny", abs(curr.artworkToTextGapDp - prev.artworkToTextGapDp) <= 0.1f)
            assertTrue("edgeFadeWidthDp must grow monotonically", curr.edgeFadeWidthDp >= prev.edgeFadeWidthDp - 1e-4f)
            assertTrue("edgeFadeWidthDp step must be tiny", abs(curr.edgeFadeWidthDp - prev.edgeFadeWidthDp) <= 0.15f)

            // Trailing Skip Next slot collapses continuously & monotonically
            assertTrue("nextButtonWidthFraction must decrease monotonically", curr.nextButtonWidthFraction <= prev.nextButtonWidthFraction + 1e-4f)
            assertEquals(0.05f, prev.nextButtonWidthFraction - curr.nextButtonWidthFraction, 1e-4f)
            assertTrue("nextButtonAlpha must decrease monotonically", curr.nextButtonAlpha <= prev.nextButtonAlpha + 1e-4f)
            assertTrue("nextButtonAlpha must have zero sudden step jump", prev.nextButtonAlpha - curr.nextButtonAlpha <= 0.20f)
            assertTrue("nextButtonScale must decrease monotonically", curr.nextButtonScale <= prev.nextButtonScale + 1e-4f)
            assertTrue("nextButtonScale must stay in [0.78, 1.0]", curr.nextButtonScale in MiniPlayerChromeSpec.NEXT_BUTTON_HIDDEN_SCALE..1f)

            // Combined capsule + Skip Next layout guarantees 100% linear monotonic text viewport width
            assertTrue(
                "Text viewport must shrink monotonically (no mid-collapse widening at p=$p): prev=$prevViewport curr=$currViewport",
                currViewport <= prevViewport + 1e-3f,
            )
            assertEquals(
                "Text viewport step must remain uniform (zero discrete button-removal jump at p=$p)",
                expectedViewportStep,
                prevViewport - currViewport,
                0.05f,
            )
        }
    }

    @Test
    fun `skip next icon fades completely to zero before slot narrows past safe clearance`() {
        val fadeComplete = MiniPlayerChromeSpec.computeCollapseChrome(0.52f)
        assertEquals(0f, fadeComplete.nextButtonAlpha, 1e-4f)
        val remainingSlotDp = MiniPlayerChromeSpec.NEXT_SLOT_FULL_WIDTH_DP * fadeComplete.nextButtonWidthFraction
        assertTrue(
            "Expected >= 18dp slot width when Skip Next finishes fading out, got $remainingSlotDp dp",
            remainingSlotDp >= 18f,
        )
    }

    @Test
    fun `computeCollapseChrome guards out-of-range and non-finite inputs`() {
        for (p in listOf(-1f, -0.05f, 1.05f, 4f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            val chrome = MiniPlayerChromeSpec.computeCollapseChrome(p)
            assertTrue(chrome.collapseProgress in 0f..1f)
            assertEquals(1f, chrome.titleScale, 1e-5f)
            assertTrue(chrome.nextButtonWidthFraction in 0f..1f)
            assertTrue(chrome.nextButtonAlpha in 0f..1f)
            assertTrue(chrome.nextButtonScale in MiniPlayerChromeSpec.NEXT_BUTTON_HIDDEN_SCALE..1f)
            assertTrue(chrome.artworkToTextGapDp.isFinite())
            assertTrue(chrome.edgeFadeWidthDp.isFinite())
        }
    }
}
