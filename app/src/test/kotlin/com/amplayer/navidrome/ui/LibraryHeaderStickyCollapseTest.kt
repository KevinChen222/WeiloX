package com.amplayer.navidrome.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.automation.ui.AppUiAutomationHostBridge
import com.amplayer.navidrome.automation.ui.RegisteredScrollContainer
import com.amplayer.navidrome.automation.ui.RegisteredUiTarget
import com.amplayer.navidrome.core.automation.navigation.UiStickyTitleState
import com.amplayer.navidrome.core.automation.navigation.UiViewportAligner
import com.amplayer.navidrome.core.designsystem.components.AmTopChromeMetrics
import com.amplayer.navidrome.ui.library.LibraryHeaderCollapseMetrics
import com.amplayer.navidrome.ui.library.computeLibraryLargeHeaderSafeTranslationYPx
import com.amplayer.navidrome.ui.library.computeLibraryLargeHeaderTrailingAlpha
import com.amplayer.navidrome.ui.library.computeLibraryPinnedActionsAlpha
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryHeaderStickyCollapseTest {

    @Test
    fun `collapse thresholds align with top chrome TopOffset and stay strictly ordered`() {
        assertEquals(AmTopChromeMetrics.TopOffset, LibraryHeaderCollapseMetrics.CollapseStartDp)
        assertTrue(LibraryHeaderCollapseMetrics.CollapseStartDp < LibraryHeaderCollapseMetrics.PinThresholdDp)
        assertTrue(LibraryHeaderCollapseMetrics.PinThresholdDp < LibraryHeaderCollapseMetrics.CollapseEndDp)
    }

    @Test
    fun `large header safe translation prevents status bar overlap across devices and scroll offsets`() {
        val densities = listOf(2.0f, 3.0f, 3.5f)
        val statusBarsDp = listOf(24f, 32f, 40f, 48f)
        for (density in densities) {
            val topOffsetPx = AmTopChromeMetrics.TopOffset.value * density
            for (statusBarDp in statusBarsDp) {
                val statusBarPx = statusBarDp * density
                for (scrollDp in 0..120 step 2) {
                    val scrollPx = scrollDp * density
                    val translationY = computeLibraryLargeHeaderSafeTranslationYPx(scrollPx, topOffsetPx)
                    val visualRowTopPx = (statusBarPx + topOffsetPx - scrollPx) + translationY
                    assertTrue(
                        "Expected visualRowTopPx ($visualRowTopPx) >= statusBarPx ($statusBarPx) at scrollDp=$scrollDp",
                        visualRowTopPx >= statusBarPx - 1e-3f,
                    )
                    if (scrollPx == 0f) {
                        assertEquals(statusBarPx + topOffsetPx, visualRowTopPx, 1e-3f)
                    } else if (scrollPx >= topOffsetPx) {
                        assertEquals(statusBarPx, visualRowTopPx, 1e-3f)
                    }
                }
            }
        }
    }

    @Test
    fun `trailing and pinned action alphas hand off continuously at pin threshold without pop`() {
        val density = 3.5f
        val startPx = LibraryHeaderCollapseMetrics.CollapseStartDp.value * density
        val pinPx = LibraryHeaderCollapseMetrics.PinThresholdDp.value * density
        val endPx = LibraryHeaderCollapseMetrics.CollapseEndDp.value * density

        assertEquals(1f, computeLibraryLargeHeaderTrailingAlpha(0f, startPx, pinPx), 1e-4f)
        assertEquals(1f, computeLibraryLargeHeaderTrailingAlpha(startPx, startPx, pinPx), 1e-4f)
        assertEquals(0f, computeLibraryPinnedActionsAlpha(0f, pinPx, endPx), 1e-4f)
        assertEquals(0f, computeLibraryPinnedActionsAlpha(startPx, pinPx, endPx), 1e-4f)

        val midUnpinned = (startPx + pinPx) * 0.5f
        val trailingMid = computeLibraryLargeHeaderTrailingAlpha(midUnpinned, startPx, pinPx)
        assertEquals(0.5f, trailingMid, 1e-4f)
        assertEquals(0f, computeLibraryPinnedActionsAlpha(midUnpinned, pinPx, endPx), 1e-4f)

        // Exact pin threshold: both layers meet at 0f for a C0-continuous handoff.
        assertEquals(0f, computeLibraryLargeHeaderTrailingAlpha(pinPx, startPx, pinPx), 1e-4f)
        assertEquals(0f, computeLibraryPinnedActionsAlpha(pinPx, pinPx, endPx), 1e-4f)

        val midPinned = (pinPx + endPx) * 0.5f
        assertEquals(0f, computeLibraryLargeHeaderTrailingAlpha(midPinned, startPx, pinPx), 1e-4f)
        assertEquals(0.5f, computeLibraryPinnedActionsAlpha(midPinned, pinPx, endPx), 1e-4f)

        assertEquals(0f, computeLibraryLargeHeaderTrailingAlpha(endPx, startPx, pinPx), 1e-4f)
        assertEquals(1f, computeLibraryPinnedActionsAlpha(endPx, pinPx, endPx), 1e-4f)
        assertEquals(1f, computeLibraryPinnedActionsAlpha(endPx * 2f, pinPx, endPx), 1e-4f)
    }

    @Test
    fun `draw-phase header helpers sanitize negative and non-finite inputs`() {
        assertEquals(0f, computeLibraryLargeHeaderSafeTranslationYPx(-10f, 18f), 1e-4f)
        assertEquals(0f, computeLibraryLargeHeaderSafeTranslationYPx(Float.NaN, 18f), 1e-4f)
        assertEquals(1f, computeLibraryLargeHeaderTrailingAlpha(Float.NaN, 21f, 77f), 1e-4f)
        assertEquals(0f, computeLibraryPinnedActionsAlpha(Float.NaN, 77f, 105f), 1e-4f)
    }

    @Test
    fun `stickyState before keeps library header below status bar and passes stickyPinned assertions`() {
        // Realme RMX5062 @ 560dpi (density = 3.5), 40dp status bar (140px).
        val density = 3.5f
        val statusBarDp = 40f
        val topInsetPx = statusBarDp * density
        val startDp = LibraryHeaderCollapseMetrics.CollapseStartDp.value
        val pinDp = LibraryHeaderCollapseMetrics.PinThresholdDp.value
        val endDp = LibraryHeaderCollapseMetrics.CollapseEndDp.value

        val beforeScrollPx = UiViewportAligner.computeStickyTitleTargetScrollPx(
            collapseStartPx = startDp * density,
            pinThresholdPx = pinDp * density,
            collapseEndPx = endDp * density,
            stickyState = UiStickyTitleState.BEFORE,
            topInsetPx = topInsetPx,
            unscrolledHeaderTopPx = topInsetPx,
        ).roundToInt()
        assertEquals(0, beforeScrollPx)

        val headerTargetBefore = RegisteredUiTarget(
            token = 1L,
            targetId = "library.header.title",
            role = "header",
            label = "Library",
            dataId = null,
            entryId = null,
            occurrence = null,
            enabled = true,
            checked = null,
            selected = null,
            interactive = false,
            onClick = null,
            onLongClick = null,
            onSetSlider = null,
            onInputText = null,
            initialBoundsPx = Rect(0f, topInsetPx, 1280f, topInsetPx + 60f * density),
        )
        val beforeContainer = RegisteredScrollContainer(
            containerId = "library",
            listState = LazyListState(firstVisibleItemIndex = 0, firstVisibleItemScrollOffset = beforeScrollPx),
            collapseStartDp = startDp,
            pinThresholdDp = pinDp,
            collapseEndDp = endDp,
        )
        val beforeInspection = AppUiAutomationHostBridge.buildLibraryStickyHeaderInspection(
            container = beforeContainer,
            registered = headerTargetBefore,
            density = density,
            settled = true,
            settleReason = "settled",
        )
        assertTrue(beforeInspection.found)
        assertTrue(beforeInspection.visible)
        assertNotNull(beforeInspection.boundsDp)
        assertTrue(
            "Expected library.header.title top (${beforeInspection.boundsDp!!.top}) >= statusBarDp ($statusBarDp)",
            beforeInspection.boundsDp!!.top >= statusBarDp,
        )
        assertFalse(beforeInspection.stickyMetrics!!.isPinned)
        assertEquals(0f, beforeInspection.stickyMetrics!!.currentScrollPx, 1e-3f)
        assertEquals(pinDp * density, beforeInspection.stickyMetrics!!.pinThresholdPx, 1e-3f)

        val afterScrollPx = UiViewportAligner.computeStickyTitleTargetScrollPx(
            collapseStartPx = startDp * density,
            pinThresholdPx = pinDp * density,
            collapseEndPx = endDp * density,
            stickyState = UiStickyTitleState.AFTER,
            topInsetPx = topInsetPx,
            unscrolledHeaderTopPx = topInsetPx,
        ).roundToInt()
        assertEquals((endDp * density).roundToInt(), afterScrollPx)

        val afterContainer = beforeContainer.copy(
            listState = LazyListState(firstVisibleItemIndex = 0, firstVisibleItemScrollOffset = afterScrollPx),
        )
        val afterInspection = AppUiAutomationHostBridge.buildLibraryStickyHeaderInspection(
            container = afterContainer,
            registered = headerTargetBefore,
            density = density,
            settled = true,
            settleReason = "settled",
        )
        assertTrue(afterInspection.stickyMetrics!!.isPinned)
        assertEquals(endDp * density, afterInspection.stickyMetrics!!.currentScrollPx, 1e-3f)
    }
}
