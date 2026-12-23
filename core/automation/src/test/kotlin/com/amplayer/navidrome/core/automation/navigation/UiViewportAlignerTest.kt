package com.amplayer.navidrome.core.automation.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UiViewportAlignerTest {

    @Test
    fun `computeDesiredItemTopPx deducts top bottom and IME insets across align modes`() {
        // Viewport = 2400px, top = 200px, bottom chrome + miniplayer = 300px, IME = 500px
        // Usable band = [200, 1600], usable height = 1400px, item height = 200px
        val start = UiViewportAligner.computeDesiredItemTopPx(
            viewportHeightPx = 2400f, topInsetPx = 200f, bottomInsetPx = 300f,
            imeInsetPx = 500f, itemHeightPx = 200f, align = UiAlignMode.START,
        )
        assertEquals(200f, start, 1e-3f)

        val center = UiViewportAligner.computeDesiredItemTopPx(
            viewportHeightPx = 2400f, topInsetPx = 200f, bottomInsetPx = 300f,
            imeInsetPx = 500f, itemHeightPx = 200f, align = UiAlignMode.CENTER,
        )
        assertEquals(800f, center, 1e-3f)

        val end = UiViewportAligner.computeDesiredItemTopPx(
            viewportHeightPx = 2400f, topInsetPx = 200f, bottomInsetPx = 300f,
            imeInsetPx = 500f, itemHeightPx = 200f, align = UiAlignMode.END,
        )
        assertEquals(1400f, end, 1e-3f)

        val startWithOffset = UiViewportAligner.computeDesiredItemTopPx(
            viewportHeightPx = 2400f, topInsetPx = 200f, bottomInsetPx = 300f,
            imeInsetPx = 500f, itemHeightPx = 200f, align = UiAlignMode.START, offsetPx = 48f,
        )
        assertEquals(248f, startWithOffset, 1e-3f)
    }

    @Test
    fun `nearest mode preserves already visible items and snaps clipped items into safe band`() {
        val inside = UiViewportAligner.computeDesiredItemTopPx(
            viewportHeightPx = 2000f, topInsetPx = 180f, bottomInsetPx = 220f,
            imeInsetPx = 0f, itemHeightPx = 150f, align = UiAlignMode.NEAREST, currentItemTopPx = 600f,
        )
        assertEquals(600f, inside, 1e-3f)

        val above = UiViewportAligner.computeDesiredItemTopPx(
            viewportHeightPx = 2000f, topInsetPx = 180f, bottomInsetPx = 220f,
            imeInsetPx = 0f, itemHeightPx = 150f, align = UiAlignMode.NEAREST, currentItemTopPx = 50f,
        )
        assertEquals(180f, above, 1e-3f)

        val below = UiViewportAligner.computeDesiredItemTopPx(
            viewportHeightPx = 2000f, topInsetPx = 180f, bottomInsetPx = 220f,
            imeInsetPx = 0f, itemHeightPx = 150f, align = UiAlignMode.NEAREST, currentItemTopPx = 1700f,
        )
        assertEquals(1630f, below, 1e-3f)
    }

    @Test
    fun `computeClampedAlignErrorDp converts pixel delta to non negative dp`() {
        assertEquals(12f, UiViewportAligner.computeClampedAlignErrorDp(300f, 336f, density = 3f), 1e-4f)
        assertEquals(12f, UiViewportAligner.computeClampedAlignErrorDp(336f, 300f, density = 3f), 1e-4f)
        assertEquals(0f, UiViewportAligner.computeClampedAlignErrorDp(Float.NaN, 300f, density = 3f), 1e-4f)
    }

    @Test
    fun `computeStickyTitleTargetScrollPx lands safely before and after pin threshold`() {
        val before = UiViewportAligner.computeStickyTitleTargetScrollPx(
            collapseStartPx = 0f, pinThresholdPx = 120f, collapseEndPx = 180f, stickyState = "before",
        )
        assertTrue("Expected before ($before) >= 0 and < 120", before >= 0f && before < 120f)
        assertEquals(60f, before, 1e-3f)

        val after = UiViewportAligner.computeStickyTitleTargetScrollPx(
            collapseStartPx = 0f, pinThresholdPx = 120f, collapseEndPx = 180f, stickyState = "after",
        )
        assertTrue("Expected after ($after) > 120", after > 120f)
        assertEquals(180f, after, 1e-3f)

        val collapsedAtPin = UiViewportAligner.computeStickyTitleTargetScrollPx(
            collapseStartPx = 0f, pinThresholdPx = 120f, collapseEndPx = 120f, stickyState = UiStickyTitleState.AFTER,
        )
        assertTrue(collapsedAtPin > 120f)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `computeStickyTitleTargetScrollPx rejects invalid stickyState wire name`() {
        UiViewportAligner.computeStickyTitleTargetScrollPx(0f, 100f, 160f, "middle")
    }
}
