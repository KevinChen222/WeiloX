package com.amplayer.navidrome.ui.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowseScrollAnchorExplicitPositioningTest {

    @Test
    fun explicitPositioningToZeroDoesNotLatchPendingRestoreFromPriorScrolledPosition() {
        val anchor = BrowseScrollAnchor()

        anchor.recordObservedPosition(
            firstVisibleItemIndex = 25,
            firstVisibleItemScrollOffset = 140,
            totalItemsCount = 120,
            isScrollInProgress = true,
        )
        assertEquals(ScrollPositionSnapshot(25, 140), anchor.savedPosition)

        anchor.beginExplicitPositioning(targetIndex = 0, targetOffsetPx = 0)
        assertTrue(anchor.isExplicitPositioningActive)
        assertNull(anchor.pendingRestore)
        assertEquals(ScrollPositionSnapshot(0, 0), anchor.savedPosition)

        anchor.recordObservedPosition(
            firstVisibleItemIndex = 10,
            firstVisibleItemScrollOffset = 50,
            totalItemsCount = 120,
            isScrollInProgress = true,
        )
        anchor.recordObservedPosition(
            firstVisibleItemIndex = 0,
            firstVisibleItemScrollOffset = 0,
            totalItemsCount = 120,
            isScrollInProgress = false,
        )
        assertNull(anchor.pendingRestore)
        assertNull(
            anchor.resolvePendingRestore(
                currentIndex = 0,
                currentOffset = 0,
                totalItemsCount = 120,
                isScrollInProgress = false,
            ),
        )

        anchor.commitExplicitPositioning(actualIndex = 0, actualOffsetPx = 0)
        assertFalse(anchor.isExplicitPositioningActive)
        assertNull(anchor.pendingRestore)
        assertEquals(ScrollPositionSnapshot(0, 0), anchor.savedPosition)

        anchor.recordObservedPosition(
            firstVisibleItemIndex = 0,
            firstVisibleItemScrollOffset = 0,
            totalItemsCount = 120,
            isScrollInProgress = false,
        )
        assertNull(anchor.pendingRestore)
        assertNull(
            anchor.resolvePendingRestore(
                currentIndex = 0,
                currentOffset = 0,
                totalItemsCount = 120,
                isScrollInProgress = false,
            ),
        )
    }

    @Test
    fun explicitPositioningClearsPriorPendingRestoreAndSuppressesRestoreDuringFlight() {
        val anchor = BrowseScrollAnchor()
        anchor.captureBeforeNavigation(firstVisibleItemIndex = 30, firstVisibleItemScrollOffset = 80)
        assertEquals(ScrollPositionSnapshot(30, 80), anchor.pendingRestore)

        anchor.beginExplicitPositioning(targetIndex = 12, targetOffsetPx = 160)
        assertTrue(anchor.isExplicitPositioningActive)
        assertNull(anchor.pendingRestore)
        assertNull(
            anchor.resolvePendingRestore(
                currentIndex = 0,
                currentOffset = 0,
                totalItemsCount = 100,
                isScrollInProgress = false,
            ),
        )

        anchor.commitExplicitPositioning(actualIndex = 12, actualOffsetPx = 140)
        assertFalse(anchor.isExplicitPositioningActive)
        assertNull(anchor.pendingRestore)
        assertEquals(ScrollPositionSnapshot(12, 140), anchor.savedPosition)
    }

    @Test
    fun explicitPositioningToStickyHeaderOffsetPreservesPositionAndResumesTransientRestoreAfterCommit() {
        val anchor = BrowseScrollAnchor()
        anchor.recordObservedPosition(
            firstVisibleItemIndex = 8,
            firstVisibleItemScrollOffset = 300,
            totalItemsCount = 60,
            isScrollInProgress = true,
        )

        anchor.beginExplicitPositioning(targetIndex = 0, targetOffsetPx = 120)
        anchor.recordObservedPosition(
            firstVisibleItemIndex = 0,
            firstVisibleItemScrollOffset = 0,
            totalItemsCount = 60,
            isScrollInProgress = false,
        )
        anchor.commitExplicitPositioning(actualIndex = 0, actualOffsetPx = 120)

        assertFalse(anchor.isExplicitPositioningActive)
        assertEquals(ScrollPositionSnapshot(0, 120), anchor.savedPosition)
        assertNull(anchor.pendingRestore)

        anchor.recordObservedPosition(
            firstVisibleItemIndex = 0,
            firstVisibleItemScrollOffset = 120,
            totalItemsCount = 60,
            isScrollInProgress = false,
        )
        assertNull(anchor.pendingRestore)

        anchor.recordObservedPosition(
            firstVisibleItemIndex = 0,
            firstVisibleItemScrollOffset = 0,
            totalItemsCount = 60,
            isScrollInProgress = false,
        )
        assertEquals(
            ScrollPositionSnapshot(0, 120),
            anchor.resolvePendingRestore(
                currentIndex = 0,
                currentOffset = 0,
                totalItemsCount = 60,
                isScrollInProgress = false,
            ),
        )
    }

    @Test
    fun clearCaptureAndNegativeInputsHandleExplicitPositioningSafely() {
        val anchor = BrowseScrollAnchor()
        anchor.beginExplicitPositioning(targetIndex = -4, targetOffsetPx = -12)
        assertTrue(anchor.isExplicitPositioningActive)
        assertEquals(ScrollPositionSnapshot(0, 0), anchor.savedPosition)

        anchor.clear()
        assertFalse(anchor.isExplicitPositioningActive)
        assertNull(anchor.savedPosition)
        assertNull(anchor.pendingRestore)

        anchor.beginExplicitPositioning(targetIndex = 5, targetOffsetPx = 20)
        anchor.captureBeforeNavigation(firstVisibleItemIndex = 14, firstVisibleItemScrollOffset = 44)
        assertFalse(anchor.isExplicitPositioningActive)
        assertEquals(ScrollPositionSnapshot(14, 44), anchor.pendingRestore)

        anchor.beginExplicitPositioning(targetIndex = 1, targetOffsetPx = 1)
        anchor.commitExplicitPositioning(actualIndex = -2, actualOffsetPx = -8)
        assertFalse(anchor.isExplicitPositioningActive)
        assertEquals(ScrollPositionSnapshot(0, 0), anchor.savedPosition)
    }
}
