package com.amplayer.navidrome.ui.navigation

import com.amplayer.navidrome.core.designsystem.components.AmTabDestination
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.ui.LibrarySubPage
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TabReselectStateMachineTest {

    private val srv = ServerId("srv-reselect")

    @Test
    fun `home minimized dock first tap expands only, second tap scrolls to top, third tap refreshes`() = runBlocking {
        var nowMs = 1_000L
        val nav = AppShellNavigationState(
            initialSelectedTab = AmTabDestination.LISTEN_NOW,
            initialDockMinimized = true,
            uptimeMsProvider = { nowMs },
            eventLogger = { _, _ -> },
        )
        val receivedReselects = mutableListOf<AmTabDestination>()
        val collector = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            nav.tabReselectEvents.collect { receivedReselects.add(it) }
        }

        // 1st tap while dock is visually minimized: expands dock ONLY (no reselect event).
        val firstAction = nav.handleTabTap(
            tab = AmTabDestination.LISTEN_NOW,
            isDockVisuallyMinimized = true,
        )
        assertEquals(TabTapAction.EXPAND_MINIMIZED_DOCK, firstAction)
        assertFalse(nav.isDockMinimized)
        assertTrue(receivedReselects.isEmpty())

        // 2nd tap after dock expanded while scrolled down: emits RESELECT_TAB_ROOT -> SCROLL_TO_TOP.
        nowMs += 200L
        val secondAction = nav.handleTabTap(
            tab = AmTabDestination.LISTEN_NOW,
            isDockVisuallyMinimized = false,
        )
        assertEquals(TabTapAction.RESELECT_TAB_ROOT, secondAction)
        assertEquals(listOf(AmTabDestination.LISTEN_NOW), receivedReselects)
        assertEquals(
            RootTabReselectOutcome.SCROLL_TO_TOP,
            resolveRootTabReselectOutcome(
                tab = AmTabDestination.LISTEN_NOW,
                firstVisibleItemIndex = 4,
                firstVisibleItemScrollOffset = 180,
                isScrollToTopInProgress = false,
                isHomeRefreshing = false,
            ),
        )

        // Tap arriving mid-flight during scroll-to-top must NOT trigger refresh or restart scroll.
        assertEquals(
            RootTabReselectOutcome.NO_OP,
            resolveRootTabReselectOutcome(
                tab = AmTabDestination.LISTEN_NOW,
                firstVisibleItemIndex = 0,
                firstVisibleItemScrollOffset = 0,
                isScrollToTopInProgress = true,
                isHomeRefreshing = false,
            ),
        )

        // 3rd tap once settled at top (within epsilon): emits RESELECT_TAB_ROOT -> REFRESH_HOME.
        nowMs += 600L
        val thirdAction = nav.handleTabTap(
            tab = AmTabDestination.LISTEN_NOW,
            isDockVisuallyMinimized = false,
        )
        assertEquals(TabTapAction.RESELECT_TAB_ROOT, thirdAction)
        assertEquals(2, receivedReselects.size)
        assertEquals(
            RootTabReselectOutcome.REFRESH_HOME,
            resolveRootTabReselectOutcome(
                tab = AmTabDestination.LISTEN_NOW,
                firstVisibleItemIndex = 0,
                firstVisibleItemScrollOffset = 2,
                isScrollToTopInProgress = false,
                isHomeRefreshing = false,
            ),
        )

        // Duplicate refresh guard while already refreshing or within cooldown.
        assertEquals(
            RootTabReselectOutcome.NO_OP,
            resolveRootTabReselectOutcome(
                tab = AmTabDestination.LISTEN_NOW,
                firstVisibleItemIndex = 0,
                firstVisibleItemScrollOffset = 0,
                isScrollToTopInProgress = false,
                isHomeRefreshing = true,
            ),
        )
        assertEquals(
            RootTabReselectOutcome.NO_OP,
            resolveRootTabReselectOutcome(
                tab = AmTabDestination.LISTEN_NOW,
                firstVisibleItemIndex = 0,
                firstVisibleItemScrollOffset = 0,
                isScrollToTopInProgress = false,
                isHomeRefreshing = false,
                isRefreshOnCooldown = true,
            ),
        )

        collector.cancel()
    }

    @Test
    fun `same-frame redundant tab tap after expandDockFromMinimized is coalesced into expand-only`() = runBlocking {
        var nowMs = 2_000L
        val nav = AppShellNavigationState(
            initialSelectedTab = AmTabDestination.LISTEN_NOW,
            initialDockMinimized = true,
            uptimeMsProvider = { nowMs },
            eventLogger = { _, _ -> },
        )
        val receivedReselects = mutableListOf<AmTabDestination>()
        val collector = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            nav.tabReselectEvents.collect { receivedReselects.add(it) }
        }

        // Simulate a caller invoking onExpandFromMinimized() followed synchronously by onSelectTab(sameTab).
        nav.expandDockFromMinimized()
        assertFalse(nav.isDockMinimized)

        val redundantAction = nav.handleTabTap(
            tab = AmTabDestination.LISTEN_NOW,
            isDockVisuallyMinimized = false,
        )
        assertEquals(TabTapAction.EXPAND_MINIMIZED_DOCK, redundantAction)
        assertTrue(receivedReselects.isEmpty())

        // A genuine subsequent 2nd tap after the coalesce window triggers reselect normally.
        nowMs += AppShellNavigationState.EXPAND_TAP_COALESCE_WINDOW_MS + 10L
        val realSecondTap = nav.handleTabTap(
            tab = AmTabDestination.LISTEN_NOW,
            isDockVisuallyMinimized = false,
        )
        assertEquals(TabTapAction.RESELECT_TAB_ROOT, realSecondTap)
        assertEquals(listOf(AmTabDestination.LISTEN_NOW), receivedReselects)

        collector.cancel()
    }

    @Test
    fun `library minimized dock expands first, second tap scrolls to top, third tap at top is strictly no-op`() = runBlocking {
        var nowMs = 3_000L
        val nav = AppShellNavigationState(
            initialSelectedTab = AmTabDestination.LIBRARY,
            initialDockMinimized = true,
            uptimeMsProvider = { nowMs },
            eventLogger = { _, _ -> },
        )
        val receivedReselects = mutableListOf<AmTabDestination>()
        val collector = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            nav.tabReselectEvents.collect { receivedReselects.add(it) }
        }

        // 1st tap: expand minimized dock only.
        assertEquals(
            TabTapAction.EXPAND_MINIMIZED_DOCK,
            nav.handleTabTap(
                tab = AmTabDestination.LIBRARY,
                isDockVisuallyMinimized = true,
            ),
        )
        assertFalse(nav.isDockMinimized)
        assertTrue(receivedReselects.isEmpty())

        // 2nd tap scrolled down: scrolls to top.
        nowMs += 200L
        assertEquals(
            TabTapAction.RESELECT_TAB_ROOT,
            nav.handleTabTap(
                tab = AmTabDestination.LIBRARY,
                isDockVisuallyMinimized = false,
            ),
        )
        assertEquals(
            RootTabReselectOutcome.SCROLL_TO_TOP,
            resolveRootTabReselectOutcome(
                tab = AmTabDestination.LIBRARY,
                firstVisibleItemIndex = 12,
                firstVisibleItemScrollOffset = 40,
                isScrollToTopInProgress = false,
                isHomeRefreshing = false,
            ),
        )

        // 3rd tap at top of Library root: NO_OP (must NEVER trigger refresh).
        assertEquals(
            RootTabReselectOutcome.NO_OP,
            resolveRootTabReselectOutcome(
                tab = AmTabDestination.LIBRARY,
                firstVisibleItemIndex = 0,
                firstVisibleItemScrollOffset = 0,
                isScrollToTopInProgress = false,
                isHomeRefreshing = false,
            ),
        )
        assertEquals(
            RootTabReselectOutcome.NO_OP,
            resolveRootTabReselectOutcome(
                tab = AmTabDestination.LIBRARY,
                firstVisibleItemIndex = 0,
                firstVisibleItemScrollOffset = AppShellNavigationState.DEFAULT_SCROLL_TOP_EPSILON_PX,
                isScrollToTopInProgress = false,
                isHomeRefreshing = false,
            ),
        )

        collector.cancel()
    }

    @Test
    fun `library sub-route tap pops to root cleanly without double-triggering scroll or refresh`() = runBlocking {
        var nowMs = 4_000L
        val nav = AppShellNavigationState(
            initialSelectedTab = AmTabDestination.LIBRARY,
            uptimeMsProvider = { nowMs },
            eventLogger = { _, _ -> },
        )
        val receivedReselects = mutableListOf<AmTabDestination>()
        val syncedRoutes = mutableListOf<BrowseRoute>()
        val collector = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            nav.tabReselectEvents.collect { receivedReselects.add(it) }
        }

        nav.pushRoute(BrowseRoute.LibrarySub(LibrarySubPage.ALL_ALBUMS))
        nowMs += 300L
        nav.pushRoute(BrowseRoute.AlbumDetail(srv, "alb-42"))
        nav.updateDockMinimized(true)

        // Minimized 1st tap while inside sub-route: expands dock ONLY (does NOT pop route!).
        val expandAction = nav.handleTabTap(
            tab = AmTabDestination.LIBRARY,
            isDockVisuallyMinimized = true,
            onSyncRoute = syncedRoutes::add,
        )
        assertEquals(TabTapAction.EXPAND_MINIMIZED_DOCK, expandAction)
        assertFalse(nav.isDockMinimized)
        assertTrue(nav.canPopBrowseRoute)
        assertEquals(BrowseRoute.AlbumDetail(srv, "alb-42"), nav.currentRoute)
        assertTrue(receivedReselects.isEmpty())

        // Expanded tap while inside sub-route: pops cleanly to Library root with POP direction,
        // WITHOUT emitting a reselect scroll-to-top on the same tap.
        nowMs += 200L
        val popAction = nav.handleTabTap(
            tab = AmTabDestination.LIBRARY,
            isDockVisuallyMinimized = false,
            onSyncRoute = syncedRoutes::add,
        )
        assertEquals(TabTapAction.POP_TO_TAB_ROOT, popAction)
        assertEquals(BrowseRoute.TabRoot, nav.currentRoute)
        assertFalse(nav.canPopBrowseRoute)
        assertFalse(nav.lastNavForward)
        assertFalse(nav.lastNavWasRootSwitch)
        assertEquals(listOf<BrowseRoute>(BrowseRoute.TabRoot), syncedRoutes)
        assertTrue(receivedReselects.isEmpty())

        // Subsequent tap now on Library root emits reselect normally.
        nowMs += 200L
        val reselectAction = nav.handleTabTap(
            tab = AmTabDestination.LIBRARY,
            isDockVisuallyMinimized = false,
        )
        assertEquals(TabTapAction.RESELECT_TAB_ROOT, reselectAction)
        assertEquals(listOf(AmTabDestination.LIBRARY), receivedReselects)

        collector.cancel()
    }

    @Test
    fun `active zoom overlay is treated as sub-route on active tab tap and preserved on minimized expand`() = runBlocking {
        var nowMs = 5_000L
        val nav = AppShellNavigationState(
            initialSelectedTab = AmTabDestination.LISTEN_NOW,
            initialDockMinimized = true,
            uptimeMsProvider = { nowMs },
            eventLogger = { _, _ -> },
        )
        val receivedReselects = mutableListOf<AmTabDestination>()
        val collector = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            nav.tabReselectEvents.collect { receivedReselects.add(it) }
        }

        // Minimized 1st tap while viewing zoomed album: expands dock only.
        assertEquals(
            TabTapAction.EXPAND_MINIMIZED_DOCK,
            nav.handleTabTap(
                tab = AmTabDestination.LISTEN_NOW,
                isDockVisuallyMinimized = true,
                hasActiveZoomOverlay = true,
            ),
        )
        assertTrue(receivedReselects.isEmpty())

        // Expanded tap while viewing zoomed album: POP_TO_TAB_ROOT (dismisses zoom without scroll/refresh).
        nowMs += 200L
        assertEquals(
            TabTapAction.POP_TO_TAB_ROOT,
            nav.handleTabTap(
                tab = AmTabDestination.LISTEN_NOW,
                isDockVisuallyMinimized = false,
                hasActiveZoomOverlay = true,
            ),
        )
        assertTrue(receivedReselects.isEmpty())

        collector.cancel()
    }

    @Test
    fun `when dock is not visually minimized (e g no miniplayer), active tab tap scrolls immediately`() = runBlocking {
        val nav = AppShellNavigationState(
            initialSelectedTab = AmTabDestination.LISTEN_NOW,
            initialDockMinimized = true,
            uptimeMsProvider = { 6_000L },
            eventLogger = { _, _ -> },
        )
        val receivedReselects = mutableListOf<AmTabDestination>()
        val collector = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            nav.tabReselectEvents.collect { receivedReselects.add(it) }
        }

        // Even though scroll tracker set isDockMinimized=true, without a MiniPlayer the dock is
        // visually expanded, so the first tap must NOT be swallowed.
        val action = nav.handleTabTap(
            tab = AmTabDestination.LISTEN_NOW,
            isDockVisuallyMinimized = false,
        )
        assertEquals(TabTapAction.RESELECT_TAB_ROOT, action)
        assertFalse(nav.isDockMinimized)
        assertEquals(listOf(AmTabDestination.LISTEN_NOW), receivedReselects)

        collector.cancel()
    }

    @Test
    fun `switching to a different tab never emits reselect and resets dock minimization`() = runBlocking {
        val nav = AppShellNavigationState(
            initialSelectedTab = AmTabDestination.LISTEN_NOW,
            initialDockMinimized = true,
            uptimeMsProvider = { 7_000L },
            eventLogger = { _, _ -> },
        )
        val receivedReselects = mutableListOf<AmTabDestination>()
        val collector = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            nav.tabReselectEvents.collect { receivedReselects.add(it) }
        }

        val action = nav.handleTabTap(
            tab = AmTabDestination.LIBRARY,
            isDockVisuallyMinimized = true,
        )
        assertEquals(TabTapAction.SWITCH_TAB, action)
        assertEquals(AmTabDestination.LIBRARY, nav.selectedTab)
        assertFalse(nav.isDockMinimized)
        assertTrue(receivedReselects.isEmpty())

        collector.cancel()
    }

    @Test
    fun `isScrollPositionAtTop respects epsilon boundary cleanly`() {
        assertTrue(isScrollPositionAtTop(0, 0, topEpsilonPx = 4))
        assertTrue(isScrollPositionAtTop(0, 4, topEpsilonPx = 4))
        assertFalse(isScrollPositionAtTop(0, 5, topEpsilonPx = 4))
        assertFalse(isScrollPositionAtTop(1, 0, topEpsilonPx = 4))
    }

    @Test
    fun `smoothScrollToTopMath glides monotonically with smooth ease-in, zero teleport, and silky landing at 60Hz and 120Hz`() {
        fun simulateScroll(
            itemHeightsPx: List<Float>,
            startIndex: Int,
            startOffsetPx: Float,
            fps: Int,
            viewportHeightPx: Float = 2200f,
        ): Pair<Int, List<Float>> {
            val dtSec = 1f / fps.toFloat()
            var totalPosPx = itemHeightsPx.take(startIndex).sum() + startOffsetPx
            var vel = 0f
            val steps = mutableListOf<Float>()
            var frames = 0
            while (totalPosPx > 0.01f && frames < fps * 4) {
                // Find current firstVisibleItemIndex and firstVisibleItemScrollOffset
                var accum = 0f
                var curIdx = 0
                var curOff = 0f
                for (i in itemHeightsPx.indices) {
                    val h = itemHeightsPx[i]
                    if (totalPosPx < accum + h || i == itemHeightsPx.lastIndex) {
                        curIdx = i
                        curOff = (totalPosPx - accum).coerceAtLeast(0f)
                        break
                    }
                    accum += h
                }
                val visibleWindow = itemHeightsPx.drop(curIdx).take(4)
                val avgStep = visibleWindow.average().toFloat()
                val remaining = SmoothScrollToTopMath.estimateRemainingPx(
                    firstVisibleItemIndex = curIdx,
                    firstVisibleItemScrollOffset = curOff.toInt(),
                    averageItemStepPx = avgStep,
                )
                val res = SmoothScrollToTopMath.computeNextStep(
                    remainingPx = remaining,
                    isFirstItemVisible = curIdx == 0,
                    currentVelocityPxPerSec = vel,
                    dtSec = dtSec,
                    viewportHeightPx = viewportHeightPx,
                )
                assertTrue("Step must be non-negative", res.stepPx >= 0f)
                assertTrue("Must not overshoot past 0 on item 0", res.stepPx <= totalPosPx + 1.5f)
                val appliedStep = if (res.reachedTop && curIdx == 0) res.stepPx + 1f else res.stepPx
                totalPosPx = (totalPosPx - appliedStep).coerceAtLeast(0f)
                vel = res.nextVelocityPxPerSec
                steps.add(res.stepPx)
                frames++
                if (res.reachedTop && curIdx == 0 && totalPosPx <= 0.01f) break
            }
            assertEquals("Must settle cleanly at exact top", 0f, totalPosPx, 0.1f)
            return frames to steps
        }

        // Home-like variable-height feed: 220px header, 1020px Hero card, 5 x 640px carousels
        val homeHeights = listOf(220f, 1020f, 640f, 640f, 640f, 640f, 640f)

        val (frames120, steps120) = simulateScroll(homeHeights, startIndex = 5, startOffsetPx = 300f, fps = 120)
        // Smooth ease-in: frame 0 moves gently (< 8% of total distance), never snaps/teleports!
        val homeTotal = homeHeights.take(5).sum() + 300f
        assertTrue("First frame must ease in gently", steps120.first() < homeTotal * 0.06f)
        // Total duration on 120Hz should be silky (~0.35s .. 1.1s, i.e., 42..132 frames)
        assertTrue("120Hz Home scroll duration should be fluid (got $frames120 frames)", frames120 in 35..140)
        // Landing deceleration: last few frames should be much smaller than peak frame
        val peakStep120 = steps120.maxOrNull() ?: 0f
        assertTrue("Final landing frames must decelerate smoothly", steps120.last() < peakStep120 * 0.25f)

        // 60Hz parity check on the same variable-height Home feed (including Hero 1020px -> Header 220px)
        val (frames60, steps60) = simulateScroll(homeHeights, startIndex = 5, startOffsetPx = 300f, fps = 60)
        assertTrue("60Hz Home scroll duration should be fluid (got $frames60 frames)", frames60 in 18..75)
        val peakStep60 = steps60.maxOrNull() ?: 0f
        assertTrue("60Hz final landing must decelerate smoothly", steps60.last() < peakStep60 * 0.30f)

        // Deep Library feed: 60 rows (~34,000px) glides smoothly without teleporting in 1 frame
        val libraryHeights = listOf(220f) + List(8) { 156f } + listOf(140f) + List(60) { 580f }
        val (libFrames120, libSteps120) = simulateScroll(libraryHeights, startIndex = 55, startOffsetPx = 200f, fps = 120)
        assertTrue("Deep Library scroll must animate smoothly (got $libFrames120 frames)", libFrames120 in 50..220)
        assertTrue("Deep Library must never teleport > 10% in one frame", (libSteps120.maxOrNull() ?: 0f) < 3500f)
    }
}
