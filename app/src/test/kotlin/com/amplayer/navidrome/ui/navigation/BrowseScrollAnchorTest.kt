package com.amplayer.navidrome.ui.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BrowseScrollAnchorTest {

    @Test
    fun capturesPositionBeforeAlbumNavigationAndRestoresAfterRemountCollapse() {
        val anchor = BrowseScrollAnchor()

        // User scrolls down to album row 42 (offset 180px)
        anchor.recordObservedPosition(
            firstVisibleItemIndex = 42,
            firstVisibleItemScrollOffset = 180,
            totalItemsCount = 120,
            isScrollInProgress = true,
        )
        anchor.captureBeforeNavigation(
            firstVisibleItemIndex = 42,
            firstVisibleItemScrollOffset = 180,
        )

        // While remounting, paged items briefly report 0 -> must wait without losing pending target
        assertNull(
            anchor.resolvePendingRestore(
                currentIndex = 0,
                currentOffset = 0,
                totalItemsCount = 0,
                isScrollInProgress = false,
            ),
        )
        assertEquals(ScrollPositionSnapshot(42, 180), anchor.pendingRestore)

        // Once async/paging reload reaches enough items, exact (42, 180) is returned
        val restoreTarget = anchor.resolvePendingRestore(
            currentIndex = 0,
            currentOffset = 0,
            totalItemsCount = 120,
            isScrollInProgress = false,
        )
        assertEquals(ScrollPositionSnapshot(42, 180), restoreTarget)

        anchor.markRestored(restoreTarget!!)
        assertNull(anchor.pendingRestore)
        assertEquals(ScrollPositionSnapshot(42, 180), anchor.savedPosition)
    }

    @Test
    fun intactPositionDuringAlbumZoomCloseCompletesAsNoOpWithoutFightingZoomAnchor() {
        val anchor = BrowseScrollAnchor()
        anchor.captureBeforeNavigation(firstVisibleItemIndex = 28, firstVisibleItemScrollOffset = 96)

        // Placeholders kept exact position intact -> resolve returns null and clears pending restore
        val restore = anchor.resolvePendingRestore(
            currentIndex = 28,
            currentOffset = 96,
            totalItemsCount = 100,
            isScrollInProgress = false,
        )
        assertNull(restore)
        assertNull(anchor.pendingRestore)
    }

    @Test
    fun manualUserScrollImmediatelyYieldsPendingRestoreForScrollSafeClose() {
        val anchor = BrowseScrollAnchor()
        anchor.captureBeforeNavigation(firstVisibleItemIndex = 30, firstVisibleItemScrollOffset = 64)

        // User drags list during AlbumZoom close -> immediately cancels pending restore
        anchor.recordObservedPosition(
            firstVisibleItemIndex = 24,
            firstVisibleItemScrollOffset = 12,
            totalItemsCount = 100,
            isScrollInProgress = true,
        )
        assertNull(anchor.pendingRestore)
        assertEquals(ScrollPositionSnapshot(24, 12), anchor.savedPosition)
    }

    @Test
    fun unexpectedNonUserCollapseToZeroSchedulesRestorationOfPreviousPosition() {
        val anchor = BrowseScrollAnchor()
        anchor.recordObservedPosition(
            firstVisibleItemIndex = 19,
            firstVisibleItemScrollOffset = 210,
            totalItemsCount = 80,
            isScrollInProgress = true,
        )
        // Non-user-driven reset to (0, 0) (e.g. transient paging/data refresh)
        anchor.recordObservedPosition(
            firstVisibleItemIndex = 0,
            firstVisibleItemScrollOffset = 0,
            totalItemsCount = 80,
            isScrollInProgress = false,
        )
        assertEquals(
            ScrollPositionSnapshot(19, 210),
            anchor.resolvePendingRestore(
                currentIndex = 0,
                currentOffset = 0,
                totalItemsCount = 80,
                isScrollInProgress = false,
            ),
        )
    }

    @Test
    fun intentionalClearDropsSavedAndPendingRestoreForSortOrTabScrollToTop() {
        val anchor = BrowseScrollAnchor()
        anchor.captureBeforeNavigation(firstVisibleItemIndex = 50, firstVisibleItemScrollOffset = 40)
        anchor.clear()

        assertNull(anchor.savedPosition)
        assertNull(anchor.pendingRestore)
        assertNull(
            anchor.resolvePendingRestore(
                currentIndex = 0,
                currentOffset = 0,
                totalItemsCount = 100,
                isScrollInProgress = false,
            ),
        )
    }
}
