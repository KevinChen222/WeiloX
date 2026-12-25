package com.amplayer.navidrome.core.automation.navigation

import com.amplayer.navidrome.core.automation.spi.UiHostSnapshot
import com.amplayer.navidrome.core.automation.spi.UiStickyMetrics
import com.amplayer.navidrome.core.automation.spi.UiTargetInspection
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

    @Test
    fun `computeStickyTitleTargetScrollPx respects topInsetPx and unscrolledHeaderTopPx in before state`() {
        // Realme RMX5062: density = 3.5, statusBar = 40dp (140px), collapse = 6/22/30dp (21/77/105px)
        // Header sits immediately below statusBarsPadding -> unscrolledHeaderTopPx == topInsetPx (140px).
        val beforeFlush = UiViewportAligner.computeStickyTitleTargetScrollPx(
            collapseStartPx = 21f,
            pinThresholdPx = 77f,
            collapseEndPx = 105f,
            stickyState = UiStickyTitleState.BEFORE,
            topInsetPx = 140f,
            unscrolledHeaderTopPx = 140f,
        )
        assertEquals(0f, beforeFlush, 1e-3f)
        assertTrue(beforeFlush < 77f)

        // When header has 21px (6dp) extra breathing room below status bar, before caps at 21px
        // so resulting header top (161 - 21 = 140px) never crosses into topInsetPx.
        val beforeWithHeadroom = UiViewportAligner.computeStickyTitleTargetScrollPx(
            collapseStartPx = 21f,
            pinThresholdPx = 77f,
            collapseEndPx = 105f,
            stickyState = UiStickyTitleState.BEFORE,
            topInsetPx = 140f,
            unscrolledHeaderTopPx = 161f,
        )
        assertEquals(21f, beforeWithHeadroom, 1e-3f)
        assertTrue(161f - beforeWithHeadroom >= 140f)
        assertTrue(beforeWithHeadroom < 77f)

        // Without explicit unscrolledHeaderTopPx, positive topInsetPx is deducted from rawBefore.
        val beforeDeducted = UiViewportAligner.computeStickyTitleTargetScrollPx(
            collapseStartPx = 98f,
            pinThresholdPx = 133f,
            collapseEndPx = 161f,
            stickyState = "before",
            topInsetPx = 140f,
        )
        assertEquals(0f, beforeDeducted, 1e-3f)

        // After state always advances past pinThresholdPx regardless of topInsetPx.
        val after = UiViewportAligner.computeStickyTitleTargetScrollPx(
            collapseStartPx = 21f,
            pinThresholdPx = 77f,
            collapseEndPx = 105f,
            stickyState = UiStickyTitleState.AFTER,
            topInsetPx = 140f,
            unscrolledHeaderTopPx = 140f,
        )
        assertEquals(105f, after, 1e-3f)
        assertTrue(after > 77f)
    }

    @Test
    fun `computeStickyTitleTargetScrollPx sanitizes non-finite topInsetPx and unscrolledHeaderTopPx`() {
        val beforeNaNInset = UiViewportAligner.computeStickyTitleTargetScrollPx(
            collapseStartPx = 20f,
            pinThresholdPx = 80f,
            collapseEndPx = 120f,
            stickyState = UiStickyTitleState.BEFORE,
            topInsetPx = Float.NaN,
            unscrolledHeaderTopPx = null,
        )
        assertEquals(50f, beforeNaNInset, 1e-3f)

        val beforeNaNHeader = UiViewportAligner.computeStickyTitleTargetScrollPx(
            collapseStartPx = 20f,
            pinThresholdPx = 80f,
            collapseEndPx = 120f,
            stickyState = UiStickyTitleState.BEFORE,
            topInsetPx = 120f,
            unscrolledHeaderTopPx = Float.NaN,
        )
        assertEquals(0f, beforeNaNHeader, 1e-3f)
    }

    @Test
    fun `stickyPinned assertions pass false for safe before scroll and true for after scroll`() {
        val density = 3.5f
        val topInsetPx = 40f * density
        val startPx = 6f * density
        val pinPx = 22f * density
        val endPx = 30f * density

        val beforeScroll = UiViewportAligner.computeStickyTitleTargetScrollPx(
            collapseStartPx = startPx,
            pinThresholdPx = pinPx,
            collapseEndPx = endPx,
            stickyState = UiStickyTitleState.BEFORE,
            topInsetPx = topInsetPx,
            unscrolledHeaderTopPx = topInsetPx,
        )
        val afterScroll = UiViewportAligner.computeStickyTitleTargetScrollPx(
            collapseStartPx = startPx,
            pinThresholdPx = pinPx,
            collapseEndPx = endPx,
            stickyState = UiStickyTitleState.AFTER,
            topInsetPx = topInsetPx,
            unscrolledHeaderTopPx = topInsetPx,
        )

        val snapshot = UiHostSnapshot(
            revision = 1L,
            currentPage = "library",
            currentTab = "library",
            density = density,
            topInsetPx = topInsetPx,
            settled = true,
        )
        val beforeInspection = UiTargetInspection(
            found = true,
            visible = true,
            settled = true,
            boundsDp = UiRectDp(0f, 40f, 365.7f, 100f),
            stickyMetrics = UiStickyMetrics(beforeScroll, startPx, pinPx, endPx, isPinned = beforeScroll > pinPx),
        )
        val afterInspection = UiTargetInspection(
            found = true,
            visible = true,
            settled = true,
            boundsDp = UiRectDp(0f, 34f, 365.7f, 94f),
            stickyMetrics = UiStickyMetrics(afterScroll, startPx, pinPx, endPx, isPinned = afterScroll > pinPx),
        )

        val beforeChecks = UiAutomationSupport.evaluateAssertions(mapOf("stickyPinned" to "false"), snapshot, beforeInspection)
        assertTrue(beforeChecks.all { it.passed })
        val afterChecks = UiAutomationSupport.evaluateAssertions(mapOf("stickyPinned" to "true"), snapshot, afterInspection)
        assertTrue(afterChecks.all { it.passed })
    }
}
