package com.amplayer.navidrome.ui.navigation

import com.amplayer.navidrome.ui.resolveAdaptiveRefreshRateTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IosParallaxNavTransitionTest {

    @Test
    fun pushAndPopMaintainStrictZOrderAndCleanDisposal() {
        val state = IosNavTransitionState(initialState = "tab_library", initialKey = "tab_library")
        assertFalse(state.isTransitioning)
        assertEquals(0f, state.activeLayerZIndex(), 1e-4f)

        // Push LibraryRoot -> Playlists
        val pushStarted = state.onTargetChanged(
            nextState = "entry_1_playlists",
            nextKey = "entry_1_playlists",
            isRootSwitch = false,
            isForward = true,
            currentProgress = 1f,
        )
        assertTrue(pushStarted)
        assertTrue(state.isTransitioning)
        assertEquals(NavTransitionMode.PUSH, state.mode)
        assertEquals(0f, state.pendingStartProgress, 1e-4f)
        assertEquals("entry_1_playlists", state.activeKey)
        assertEquals("tab_library", state.outgoingKey)
        // Incoming sheet must sit above outgoing parent on Push
        assertTrue(state.activeLayerZIndex() > state.outgoingLayerZIndex())

        val pushVersion = state.transitionVersion
        state.onTransitionFinished(pushVersion)
        assertFalse(state.isTransitioning)
        assertNull(state.outgoingState)

        // Pop Playlists -> LibraryRoot
        val popStarted = state.onTargetChanged(
            nextState = "tab_library",
            nextKey = "tab_library",
            isRootSwitch = false,
            isForward = false,
            currentProgress = 1f,
        )
        assertTrue(popStarted)
        assertTrue(state.isTransitioning)
        assertEquals(NavTransitionMode.POP, state.mode)
        assertEquals(0f, state.pendingStartProgress, 1e-4f)
        assertEquals("tab_library", state.activeKey)
        assertEquals("entry_1_playlists", state.outgoingKey)
        // Outgoing sheet must sit above returning parent on Pop
        assertTrue(state.outgoingLayerZIndex() > state.activeLayerZIndex())

        state.onTransitionFinished(state.transitionVersion)
        assertFalse(state.isTransitioning)
        assertNull(state.outgoingState)
        assertEquals("tab_library", state.activeKey)
    }

    @Test
    fun immediateBackDuringMidFlightPushReversesContinuouslyWithoutStuckLayer() {
        for (inFlightProgress in listOf(0.0f, 0.05f, 0.28f, 0.72f)) {
            val state = IosNavTransitionState(initialState = "tab_library", initialKey = "tab_library")

            state.onTargetChanged(
                nextState = "entry_1_albums",
                nextKey = "entry_1_albums",
                isRootSwitch = false,
                isForward = true,
                currentProgress = 1f,
            )
            val pushVersion = state.transitionVersion

            // Immediately hit Back mid-flight before Push finishes!
            val reversed = state.onTargetChanged(
                nextState = "tab_library",
                nextKey = "tab_library",
                isRootSwitch = false,
                isForward = false,
                currentProgress = inFlightProgress,
            )
            assertTrue(reversed)
            assertEquals(NavTransitionMode.POP, state.mode)
            assertEquals("tab_library", state.activeKey)
            assertEquals("entry_1_albums", state.outgoingKey)
            // Pixel-exact reversal start progress
            assertEquals(1f - inFlightProgress, state.pendingStartProgress, 1e-4f)
            // Popping layer stays cleanly on top
            assertTrue(state.outgoingLayerZIndex() > state.activeLayerZIndex())

            // Stale completion from cancelled Push MUST NOT clear the active Pop transition
            state.onTransitionFinished(pushVersion)
            assertTrue(state.isTransitioning)
            assertEquals("entry_1_albums", state.outgoingKey)

            // Current Pop completion cleanly disposes the exiting layer
            state.onTransitionFinished(state.transitionVersion)
            assertFalse(state.isTransitioning)
            assertNull(state.outgoingState)
            assertEquals("tab_library", state.activeKey)
            assertEquals(0f, state.activeLayerZIndex(), 1e-4f)
        }
    }

    @Test
    fun multiDepthConsecutivePopsNeverInvertZIndex() {
        val state = IosNavTransitionState(initialState = "root", initialKey = "root")
        val stack = listOf("root", "sub_1", "detail_2", "detail_3")

        // Push root -> sub_1 -> detail_2 -> detail_3
        for (i in 1 until stack.size) {
            state.onTargetChanged(
                nextState = stack[i],
                nextKey = stack[i],
                isRootSwitch = false,
                isForward = true,
                currentProgress = 1f,
            )
            assertTrue(state.activeLayerZIndex() > state.outgoingLayerZIndex())
            state.onTransitionFinished(state.transitionVersion)
        }

        // Consecutive pops detail_3 -> detail_2 -> sub_1 -> root (including mid-flight interrupts)
        for (i in stack.lastIndex - 1 downTo 0) {
            state.onTargetChanged(
                nextState = stack[i],
                nextKey = stack[i],
                isRootSwitch = false,
                isForward = false,
                currentProgress = 0.4f,
            )
            assertEquals(NavTransitionMode.POP, state.mode)
            assertTrue(
                "Pop to ${stack[i]} must keep exiting layer on top",
                state.outgoingLayerZIndex() > state.activeLayerZIndex(),
            )
        }

        state.onTransitionFinished(state.transitionVersion)
        assertFalse(state.isTransitioning)
        assertEquals("root", state.activeKey)
    }

    @Test
    fun rapidPushPopHammerAlwaysSettlesCleanly() {
        val state = IosNavTransitionState(initialState = "tab_library", initialKey = "tab_library")
        repeat(50) { idx ->
            val subKey = "entry_${idx}_playlists"
            state.onTargetChanged(
                nextState = subKey,
                nextKey = subKey,
                isRootSwitch = false,
                isForward = true,
                currentProgress = 0.2f,
            )
            state.onTargetChanged(
                nextState = "tab_library",
                nextKey = "tab_library",
                isRootSwitch = false,
                isForward = false,
                currentProgress = 0.15f,
            )
            assertEquals(NavTransitionMode.POP, state.mode)
            assertEquals(0.85f, state.pendingStartProgress, 1e-4f)
            assertTrue(state.outgoingLayerZIndex() > state.activeLayerZIndex())
        }

        state.onTransitionFinished(state.transitionVersion)
        assertFalse(state.isTransitioning)
        assertNull(state.outgoingState)
        assertEquals("tab_library", state.activeKey)
    }

    @Test
    fun rootTabSwitchMidTransitionCleanlyCrossfades() {
        val state = IosNavTransitionState(initialState = "tab_library", initialKey = "tab_library")
        state.onTargetChanged(
            nextState = "entry_1_artists",
            nextKey = "entry_1_artists",
            isRootSwitch = false,
            isForward = true,
            currentProgress = 1f,
        )
        // Switch root tab while Push is still running
        state.onTargetChanged(
            nextState = "tab_listen_now",
            nextKey = "tab_listen_now",
            isRootSwitch = true,
            isForward = true,
            currentProgress = 0.35f,
        )
        assertEquals(NavTransitionMode.ROOT_FADE, state.mode)
        assertEquals(0f, state.pendingStartProgress, 1e-4f)
        assertEquals("tab_listen_now", state.activeKey)
        assertEquals("entry_1_artists", state.outgoingKey)
        assertTrue(state.activeLayerZIndex() > state.outgoingLayerZIndex())

        state.onTransitionFinished(state.transitionVersion)
        assertFalse(state.isTransitioning)
        assertNull(state.outgoingState)
    }

    @Test
    fun rootFadeMaintainsFullOpaqueCoverageWithZeroBrightnessDip() {
        for (step in 0..20) {
            val p = step / 20f
            val outgoingAlpha = rootFadeLayerAlpha(isActive = false, progress = p)
            val activeAlpha = rootFadeLayerAlpha(isActive = true, progress = p)
            val outgoingScale = rootFadeLayerScale(isActive = false, progress = p)
            val activeScale = rootFadeLayerScale(isActive = true, progress = p)
            assertEquals("Outgoing layer must stay opaque during ROOT_FADE", 1f, outgoingAlpha, 1e-4f)
            assertEquals("Active layer must fade smoothly 0..1", p, activeAlpha, 1e-4f)
            assertEquals("Outgoing layer must stay stationary at scale 1f", 1f, outgoingScale, 1e-4f)
            assertEquals(
                "Active layer must gently scale 0.985f..1f",
                ROOT_FADE_INCOMING_START_SCALE + (1f - ROOT_FADE_INCOMING_START_SCALE) * p,
                activeScale,
                1e-4f,
            )
            // Alpha-over composited coverage: active over opaque outgoing must always equal 1.0
            val compositedCoverage = activeAlpha + outgoingAlpha * (1f - activeAlpha)
            assertEquals("Zero brightness dip at p=$p", 1f, compositedCoverage, 1e-4f)
        }
    }

    @Test
    fun rapidRootTabReversalMidFadeContinuesFromExactAlphaWithoutFlash() {
        for (inFlightProgress in listOf(0.05f, 0.25f, 0.5f, 0.85f)) {
            val state = IosNavTransitionState(initialState = "tab_listen_now", initialKey = "tab_listen_now")

            // Home -> Library
            state.onTargetChanged(
                nextState = "tab_library",
                nextKey = "tab_library",
                isRootSwitch = true,
                isForward = true,
                currentProgress = 1f,
            )
            val firstVersion = state.transitionVersion
            assertEquals(NavTransitionMode.ROOT_FADE, state.mode)
            assertEquals(0f, state.pendingStartProgress, 1e-4f)
            assertTrue(state.activeLayerZIndex() > state.outgoingLayerZIndex())

            // Rapidly tap back to Home mid-fade (Library -> Home)
            val reversed = state.onTargetChanged(
                nextState = "tab_listen_now",
                nextKey = "tab_listen_now",
                isRootSwitch = true,
                isForward = true,
                currentProgress = inFlightProgress,
            )
            assertTrue(reversed)
            assertEquals(NavTransitionMode.ROOT_FADE, state.mode)
            assertEquals("tab_listen_now", state.activeKey)
            assertEquals("tab_library", state.outgoingKey)
            assertEquals(1f - inFlightProgress, state.pendingStartProgress, 1e-4f)
            assertTrue(state.activeLayerZIndex() > state.outgoingLayerZIndex())

            // Reversal duration scales down cleanly with remaining alpha travel
            val durationMs = rootFadeDurationMillis(state.pendingStartProgress)
            assertTrue(durationMs in ROOT_FADE_MIN_REVERSAL_DURATION_MS..ROOT_FADE_DURATION_MS)
            assertEquals(ROOT_FADE_DURATION_MS, rootFadeDurationMillis(0f))

            // Stale completion from cancelled fade must not clear the reversed fade
            state.onTransitionFinished(firstVersion)
            assertTrue(state.isTransitioning)
            assertEquals("tab_library", state.outgoingKey)

            state.onTransitionFinished(state.transitionVersion)
            assertFalse(state.isTransitioning)
            assertNull(state.outgoingState)
            assertEquals("tab_listen_now", state.activeKey)
        }
    }

    @Test
    fun rapidThreeWayRootTabSwitchResetsCleanlyAndSettles() {
        val state = IosNavTransitionState(initialState = "tab_listen_now", initialKey = "tab_listen_now")

        state.onTargetChanged(
            nextState = "tab_library",
            nextKey = "tab_library",
            isRootSwitch = true,
            isForward = true,
            currentProgress = 1f,
        )
        // Mid-fade switch to a third distinct root tab (Search)
        state.onTargetChanged(
            nextState = "tab_search",
            nextKey = "tab_search",
            isRootSwitch = true,
            isForward = true,
            currentProgress = 0.4f,
        )
        assertEquals(NavTransitionMode.ROOT_FADE, state.mode)
        assertEquals(0f, state.pendingStartProgress, 1e-4f)
        assertEquals("tab_search", state.activeKey)
        assertEquals("tab_library", state.outgoingKey)
        assertTrue(state.activeLayerZIndex() > state.outgoingLayerZIndex())

        state.onTransitionFinished(state.transitionVersion)
        assertFalse(state.isTransitioning)
        assertNull(state.outgoingState)
        assertEquals("tab_search", state.activeKey)
    }

    @Test
    fun dockScrollMinimizeTrackerPreservesStateOnBackNavigationAndTracksDeltas() {
        var clockMs = 1_000L
        // Returning to a scrolled Home list (index=3, offset=140) must NOT fire a false minimize event
        val tracker = DockScrollMinimizeTracker(
            initialIndex = 3,
            initialOffset = 140,
            clockMs = { clockMs },
        )
        assertNull(tracker.onScrollPosition(index = 3, offset = 140))

        // Gradual downward drag accumulates across frames until exceeding 90px minimize threshold
        clockMs += 16L
        assertNull(tracker.onScrollPosition(index = 3, offset = 175)) // +35px
        clockMs += 16L
        assertNull(tracker.onScrollPosition(index = 3, offset = 215)) // +75px
        clockMs += 16L
        assertEquals(true, tracker.onScrollPosition(index = 3, offset = 235)) // +95px -> minimize

        // Small jitter below threshold stays silent
        clockMs += 30L
        assertNull(tracker.onScrollPosition(index = 3, offset = 220))
        clockMs += 30L
        assertNull(tracker.onScrollPosition(index = 3, offset = 240))

        // Scrolling downward across item boundary minimizes cleanly
        clockMs += 30L
        assertEquals(true, tracker.onScrollPosition(index = 4, offset = 10))

        // Scrolling upward back into the top zone (index=0, offset < 20) expands dock immediately
        clockMs += 40L
        assertEquals(false, tracker.onScrollPosition(index = 0, offset = 12))
    }

    @Test
    fun dockScrollMinimizeTrackerPreservesExistingDockStateOnFreshScreenEntry() {
        var clockMs = 2_000L
        // Entering a fresh screen at (0, 0) must emit null so a minimized dock stays minimized
        // and an expanded dock stays expanded until the user actively scrolls.
        val tracker = DockScrollMinimizeTracker(
            initialIndex = 0,
            initialOffset = 0,
            clockMs = { clockMs },
        )
        assertNull(tracker.onScrollPosition(index = 0, offset = 0))

        // Initial small downward scroll within top zone (< 20px) must NOT pop dock open
        clockMs += 20L
        assertNull(tracker.onScrollPosition(index = 0, offset = 6))
        clockMs += 20L
        assertNull(tracker.onScrollPosition(index = 0, offset = 18))

        // Continuing downward past 90px minimizes the dock
        clockMs += 20L
        assertNull(tracker.onScrollPosition(index = 0, offset = 80))
        clockMs += 20L
        assertEquals(true, tracker.onScrollPosition(index = 0, offset = 96))

        // Actively scrolling upward back into the top zone (< 20px) expands the dock
        clockMs += 40L
        assertEquals(false, tracker.onScrollPosition(index = 0, offset = 12))

        // Returning to a screen parked just past the top zone preserves state until upward scroll
        val parkedTracker = DockScrollMinimizeTracker(
            initialIndex = 0,
            initialOffset = 22,
            clockMs = { clockMs },
        )
        assertNull(parkedTracker.onScrollPosition(index = 0, offset = 22))
        clockMs += 40L
        assertEquals(false, parkedTracker.onScrollPosition(index = 0, offset = 8))
    }

    @Test
    fun dockScrollMinimizeTrackerIgnoresModerateUpwardScrollsAndModerateFlicksAndResetsOnDownwardMotion() {
        assertEquals(880f, DockScrollMinimizeTracker.DEFAULT_EXPAND_DISTANCE_THRESHOLD_PX, 1e-4f)
        assertEquals(5000f, DockScrollMinimizeTracker.DEFAULT_EXPAND_VELOCITY_THRESHOLD_PX_PER_SEC, 1e-4f)
        assertEquals(160f, DockScrollMinimizeTracker.DEFAULT_EXPAND_VELOCITY_MIN_DISTANCE_PX, 1e-4f)

        var clockMs = 5_000L
        val tracker = DockScrollMinimizeTracker(
            initialIndex = 8,
            initialOffset = 900,
            topExpandThresholdPx = 20,
            minimizeDistanceThresholdPx = 96f, // 32dp @ 3x
            expandDistanceThresholdPx = 960f, // 320dp @ 3x
            expandVelocityThresholdPxPerSec = 5550f, // 1850dp/s @ 3x
            expandVelocityMinDistancePx = 168f, // 56dp @ 3x
            clockMs = { clockMs },
        )

        // Moderate 180dp (540px @ 3x) slow upward scroll over 540ms (1000 px/s) MUST stay minimized
        var offset = 900
        repeat(27) {
            clockMs += 20L
            offset -= 20
            assertNull(
                "Moderate upward scroll step #$it (total ${(900 - offset)}px) must keep dock minimized",
                tracker.onScrollPosition(index = 8, offset = offset),
            )
        }

        // Gentle upward nudge crossing an item boundary with exact scrollDeltaPx=-24f stays minimized
        clockMs += 30L
        assertNull(tracker.onScrollPosition(index = 7, offset = 700, scrollDeltaPx = -24f))

        // Any downward nudge resets accumulatedUpPx = 0f so subsequent upward scroll starts fresh
        clockMs += 30L
        assertNull(tracker.onScrollPosition(index = 7, offset = 712, scrollDeltaPx = 12f))

        // Moderate 1200dp/s (3600px/s @ 3x) flick over 270px (90dp >= 56dp burst) MUST NOT expand
        clockMs += 300L // idle gap resets velocity window
        offset = 712
        assertNull(tracker.onScrollPosition(index = 7, offset = offset - 54)) // frame 0 starts window
        offset -= 54
        repeat(4) {
            clockMs += 15L
            offset -= 54 // 54px / 15ms = 3600px/s = 1200dp/s < 1850dp/s
            assertNull(
                "Moderate 1200dp/s flick step #$it must keep dock minimized",
                tracker.onScrollPosition(index = 7, offset = offset),
            )
        }

        // Short fast thumb twitch (120px = 40dp in 16ms = 7500px/s, below 56dp=168px min burst) MUST NOT trigger
        clockMs += 300L // idle gap resets velocity window
        assertNull(tracker.onScrollPosition(index = 7, offset = offset - 20))
        clockMs += 16L
        assertNull(tracker.onScrollPosition(index = 7, offset = offset - 140))
    }

    @Test
    fun dockScrollMinimizeTrackerExpandsOnSustained340dpScrollBrisk2000dpPerSecFlingOrTopOfList() {
        // 1. Sustained 340dp (1020px @ 3x) slow upward scroll expands cleanly at >= 320dp (960px)
        var clockMs = 10_000L
        val longScrollTracker = DockScrollMinimizeTracker(
            initialIndex = 10,
            initialOffset = 1_200,
            expandDistanceThresholdPx = 960f, // 320dp @ 3x
            expandVelocityThresholdPxPerSec = 5550f, // 1850dp/s @ 3x
            expandVelocityMinDistancePx = 168f, // 56dp @ 3x
            clockMs = { clockMs },
        )
        var offset = 1_200
        var expandedAtStep = -1
        for (step in 1..34) {
            clockMs += 30L
            offset -= 30 // 1000 px/s (~333 dp/s), 34 steps = 1020px = 340dp
            val result = longScrollTracker.onScrollPosition(index = 10, offset = offset)
            if (result == false) {
                expandedAtStep = step
                break
            }
            assertNull(result)
        }
        assertEquals("32 steps * 30px = 960px (320dp) should expand on step 32", 32, expandedAtStep)

        // 2. Brisk 2000dp/s (6000px/s @ 3x) upward fling over >= 56dp (168px) expands cleanly well below 320dp
        clockMs = 20_000L
        val flingTracker = DockScrollMinimizeTracker(
            initialIndex = 10,
            initialOffset = 800,
            expandDistanceThresholdPx = 960f, // 320dp @ 3x
            expandVelocityThresholdPxPerSec = 5550f, // 1850dp/s @ 3x
            expandVelocityMinDistancePx = 168f, // 56dp @ 3x
            clockMs = { clockMs },
        )
        // Idle pause then 3 brisk 16ms frames of 96px each (192px in 32ms = 6000px/s = 2000dp/s >= 1850dp/s)
        clockMs += 500L
        assertNull(flingTracker.onScrollPosition(index = 10, offset = 704))
        clockMs += 16L
        assertNull(flingTracker.onScrollPosition(index = 10, offset = 608))
        clockMs += 16L
        assertEquals(false, flingTracker.onScrollPosition(index = 10, offset = 512))

        // 3. Slow gentle upward arrival at very top of list (index=0, offset < 20) expands cleanly
        clockMs = 30_000L
        val topTracker = DockScrollMinimizeTracker(
            initialIndex = 0,
            initialOffset = 45,
            topExpandThresholdPx = 20,
            expandDistanceThresholdPx = 960f,
            expandVelocityThresholdPxPerSec = 5550f,
            expandVelocityMinDistancePx = 168f,
            clockMs = { clockMs },
        )
        clockMs += 60L
        assertNull(topTracker.onScrollPosition(index = 0, offset = 25))
        clockMs += 60L
        assertEquals(false, topTracker.onScrollPosition(index = 0, offset = 15))
    }

    @Test
    fun dockScrollMinimizeTrackerBlocksAllUpwardExpandTriggersWhenAllowUpwardExpandIsFalse() {
        var clockMs = 40_000L
        val tracker = DockScrollMinimizeTracker(
            initialIndex = 0,
            initialOffset = 0,
            topExpandThresholdPx = 20,
            minimizeDistanceThresholdPx = 96f, // 32dp @ 3x
            expandDistanceThresholdPx = 960f, // 320dp @ 3x
            expandVelocityThresholdPxPerSec = 5550f, // 1850dp/s @ 3x
            expandVelocityMinDistancePx = 168f, // 56dp @ 3x
            allowUpwardExpand = false,
            clockMs = { clockMs },
        )

        // Downward scroll (> 32dp) still minimizes cleanly on Album/Artist/Playlist detail screens
        clockMs += 20L
        assertNull(tracker.onScrollPosition(index = 0, offset = 60))
        clockMs += 20L
        assertEquals(true, tracker.onScrollPosition(index = 0, offset = 110))

        // Scroll deep down into the track list
        clockMs += 30L
        assertEquals(true, tracker.onScrollPosition(index = 10, offset = 1_400))

        // 1. Sustained slow upward scroll (> 360dp / 1080px) MUST remain null (never auto-expand)
        var offset = 1_400
        repeat(36) { step ->
            clockMs += 30L
            offset -= 30
            assertNull(
                "Sustained upward scroll step #$step must stay null when allowUpwardExpand=false",
                tracker.onScrollPosition(index = 10, offset = offset),
            )
        }

        // 2. Brisk 2500dp/s (7500px/s @ 3x) upward fling over 240px MUST remain null
        clockMs += 500L
        assertNull(tracker.onScrollPosition(index = 10, offset = offset - 80))
        offset -= 80
        repeat(4) { step ->
            clockMs += 16L
            offset -= 120 // 120px / 16ms = 7500px/s = 2500dp/s
            assertNull(
                "Brisk upward fling step #$step must stay null when allowUpwardExpand=false",
                tracker.onScrollPosition(index = 10, offset = offset),
            )
        }

        // 3. Arriving all the way back at the very top of the list (index=0, offset=0) MUST remain null
        clockMs += 40L
        assertNull(tracker.onScrollPosition(index = 0, offset = 40))
        clockMs += 40L
        assertNull(tracker.onScrollPosition(index = 0, offset = 12))
        clockMs += 40L
        assertNull(tracker.onScrollPosition(index = 0, offset = 0))

        // Subsequent small downward scroll stays silent, while > 32dp still minimizes cleanly
        clockMs += 20L
        assertNull(tracker.onScrollPosition(index = 0, offset = 50))
        clockMs += 20L
        assertEquals(true, tracker.onScrollPosition(index = 0, offset = 105))
    }

    @Test
    fun visibleItemDeltaAnchorComputesExactCrossBoundaryDelta() {
        val anchor = VisibleItemDeltaAnchor()
        // Initial layout: items 4, 5, 6 at y = -10, 190, 390
        val frame0Indices = intArrayOf(4, 5, 6)
        val frame0Y = intArrayOf(-10, 190, 390)
        assertNull(
            anchor.computeDeltaInternal(
                firstIndex = 4,
                firstScrollOffset = 10,
                itemCount = frame0Indices.size,
                indexAt = { frame0Indices[it] },
                offsetYAt = { frame0Y[it] },
            ),
        )

        // Gentle upward scroll by 22px crosses boundary from index 4 -> index 3 (item 4 moves from -10 to +12)
        val frame1Indices = intArrayOf(3, 4, 5)
        val frame1Y = intArrayOf(-188, 12, 212)
        val upDelta = anchor.computeDeltaInternal(
            firstIndex = 3,
            firstScrollOffset = 188,
            itemCount = frame1Indices.size,
            indexAt = { frame1Indices[it] },
            offsetYAt = { frame1Y[it] },
        )
        assertEquals(-22f, upDelta ?: 0f, 1e-4f)

        // Downward scroll by 35px crosses back from index 3 -> index 4 (item 4 moves from +12 to -23)
        val frame2Indices = intArrayOf(4, 5, 6)
        val frame2Y = intArrayOf(-23, 177, 377)
        val downDelta = anchor.computeDeltaInternal(
            firstIndex = 4,
            firstScrollOffset = 23,
            itemCount = frame2Indices.size,
            indexAt = { frame2Indices[it] },
            offsetYAt = { frame2Y[it] },
        )
        assertEquals(35f, downDelta ?: 0f, 1e-4f)
    }

    @Test
    fun freshPushAndPopDeferOneFrameWhileReversalsAndRootFadeStartImmediately() {
        assertTrue(shouldDeferFirstFrameForPush(NavTransitionMode.PUSH, startProgress = 0f))
        assertTrue(shouldDeferFirstFrameForPush(NavTransitionMode.POP, startProgress = 0f))
        assertFalse(shouldDeferFirstFrameForPush(NavTransitionMode.PUSH, startProgress = 0.25f))
        assertFalse(shouldDeferFirstFrameForPush(NavTransitionMode.POP, startProgress = 0.25f))
        assertFalse(shouldDeferFirstFrameForPush(NavTransitionMode.ROOT_FADE, startProgress = 0f))
        assertFalse(shouldDeferFirstFrameForPush(NavTransitionMode.PUSH, startProgress = Float.NaN))
        assertFalse(shouldDeferFirstFrameForPush(NavTransitionMode.POP, startProgress = Float.NaN))
    }

    @Test
    fun rootFadeAndPopPacingAreCalibratedToCalmerWave6Springs() {
        assertEquals(320, ROOT_FADE_DURATION_MS)
        assertEquals(75, ROOT_FADE_MIN_REVERSAL_DURATION_MS)
        assertEquals(320, rootFadeDurationMillis(0f))
        assertEquals(75, rootFadeDurationMillis(0.95f))

        assertEquals(0.98f, POP_STIFFNESS_SCALE, 1e-4f)
        val pushStiffness = 310f
        assertEquals(pushStiffness * 0.98f, popTransitionStiffness(pushStiffness), 1e-4f)
        assertEquals(310f * 0.98f, popTransitionStiffness(Float.NaN), 1e-4f)
    }

    @Test
    fun adaptiveRefreshRateTargetResolvesDeviceMaxHzWhenActiveAndZeroWhenIdle() {
        assertEquals(120f, resolveAdaptiveRefreshRateTarget(isActiveMotion = true, maxSupportedRefreshRateHz = 120f), 1e-4f)
        assertEquals(144f, resolveAdaptiveRefreshRateTarget(isActiveMotion = true, maxSupportedRefreshRateHz = 144f), 1e-4f)
        assertEquals(90f, resolveAdaptiveRefreshRateTarget(isActiveMotion = true, maxSupportedRefreshRateHz = 90f), 1e-4f)
        assertEquals(60f, resolveAdaptiveRefreshRateTarget(isActiveMotion = true, maxSupportedRefreshRateHz = 48f), 1e-4f)
        assertEquals(60f, resolveAdaptiveRefreshRateTarget(isActiveMotion = true, maxSupportedRefreshRateHz = null), 1e-4f)
        assertEquals(60f, resolveAdaptiveRefreshRateTarget(isActiveMotion = true, maxSupportedRefreshRateHz = Float.NaN), 1e-4f)
        assertEquals(0f, resolveAdaptiveRefreshRateTarget(isActiveMotion = false, maxSupportedRefreshRateHz = 120f), 1e-4f)
    }

    @Test
    fun suppressedOutgoingOverrideSlidesIncomingArtistOverPromotedAlbumAndReversesCleanlyOnMidFlightBack() {
        val state = IosNavTransitionState(initialState = "tab_listen_now", initialKey = "tab_listen_now")

        // Zoomed Album A -> Artist Y: outgoing override is promoted Album A, suppressed so live zoom
        // overlay handles the outgoing parallax shift with zero flash of tab_listen_now.
        val started = state.onTargetChanged(
            nextState = "entry_2_artist_Y",
            nextKey = "entry_2_artist_Y",
            isRootSwitch = false,
            isForward = true,
            currentProgress = 1f,
            outgoingOverrideState = "entry_1_album_A",
            outgoingOverrideKey = "entry_1_album_A",
            suppressOutgoing = true,
        )
        assertTrue(started)
        assertTrue(state.isTransitioning)
        assertTrue(state.isSuppressingOutgoing)
        assertEquals(NavTransitionMode.PUSH, state.mode)
        assertEquals("entry_1_album_A", state.outgoingKey)
        assertEquals("entry_2_artist_Y", state.activeKey)
        assertEquals(0f, state.pendingStartProgress, 1e-4f)
        assertTrue(state.activeLayerZIndex() > state.outgoingLayerZIndex())

        // Mid-flight Back pops to promoted Album A: exact reversal resumes from 1 - 0.35 = 0.65 and
        // immediately releases suppression so IosParallaxNavHost renders both layers cleanly.
        val reversed = state.onTargetChanged(
            nextState = "entry_1_album_A",
            nextKey = "entry_1_album_A",
            isRootSwitch = false,
            isForward = false,
            currentProgress = 0.35f,
        )
        assertTrue(reversed)
        assertFalse(state.isSuppressingOutgoing)
        assertEquals(NavTransitionMode.POP, state.mode)
        assertEquals("entry_1_album_A", state.activeKey)
        assertEquals("entry_2_artist_Y", state.outgoingKey)
        assertEquals(0.65f, state.pendingStartProgress, 1e-4f)
        assertTrue(state.outgoingLayerZIndex() > state.activeLayerZIndex())

        state.onTransitionFinished(state.transitionVersion)
        assertFalse(state.isTransitioning)
        assertFalse(state.isSuppressingOutgoing)
        assertNull(state.outgoingState)
        assertEquals("entry_1_album_A", state.activeKey)
    }

    @Test
    fun anchorExpandAndCollapseMaintainZOrderAndCleanDisposal() {
        val anchor = AnchorCardHostRect(
            left = 40f,
            top = 600f,
            right = 520f,
            bottom = 1_000f,
            cornerRadiusDp = 18f,
        )
        val state = IosNavTransitionState(initialState = "tab_library", initialKey = "tab_library")

        val expandStarted = state.onTargetChanged(
            nextState = "entry_1_albums",
            nextKey = "entry_1_albums",
            isRootSwitch = false,
            isForward = true,
            currentProgress = 1f,
            anchorRect = anchor,
        )
        assertTrue(expandStarted)
        assertTrue(state.isTransitioning)
        assertEquals(NavTransitionMode.ANCHOR_EXPAND, state.mode)
        assertEquals(anchor, state.activeAnchorRect)
        assertEquals(0f, state.pendingStartProgress, 1e-4f)
        assertTrue(
            "Expanded page must grow above the blurred source page",
            state.activeLayerZIndex() > state.outgoingLayerZIndex(),
        )

        val expandVersion = state.transitionVersion
        state.onTransitionFinished(expandVersion)
        assertFalse(state.isTransitioning)
        assertNull(state.outgoingState)
        assertNull("Settled anchor flight must release its rect", state.activeAnchorRect)

        val collapseStarted = state.onTargetChanged(
            nextState = "tab_library",
            nextKey = "tab_library",
            isRootSwitch = false,
            isForward = false,
            currentProgress = 1f,
            anchorRect = anchor,
        )
        assertTrue(collapseStarted)
        assertTrue(state.isTransitioning)
        assertEquals(NavTransitionMode.ANCHOR_COLLAPSE, state.mode)
        assertEquals(anchor, state.activeAnchorRect)
        assertTrue(
            "Collapsing page must stay above the returning source page",
            state.outgoingLayerZIndex() > state.activeLayerZIndex(),
        )

        // A stale completion from the finished expand must never clear the collapse leg.
        state.onTransitionFinished(expandVersion)
        assertTrue(state.isTransitioning)
        assertEquals(anchor, state.activeAnchorRect)

        state.onTransitionFinished(state.transitionVersion)
        assertFalse(state.isTransitioning)
        assertNull(state.outgoingState)
        assertNull(state.activeAnchorRect)
        assertEquals("tab_library", state.activeKey)
        assertEquals(0f, state.activeLayerZIndex(), 1e-4f)
    }

    @Test
    fun midFlightAnchorExpandReversalPreservesExactProgressAndAnchorRect() {
        val anchor = AnchorCardHostRect(
            left = 24f,
            top = 800f,
            right = 504f,
            bottom = 1_280f,
            cornerRadiusDp = 20f,
        )
        for (inFlightProgress in listOf(0f, 0.12f, 0.37f, 0.86f)) {
            val state = IosNavTransitionState(initialState = "tab_library", initialKey = "tab_library")
            state.onTargetChanged(
                nextState = "entry_1_playlists",
                nextKey = "entry_1_playlists",
                isRootSwitch = false,
                isForward = true,
                currentProgress = 1f,
                anchorRect = anchor,
            )
            val expandVersion = state.transitionVersion
            assertEquals(NavTransitionMode.ANCHOR_EXPAND, state.mode)
            assertEquals(anchor, state.activeAnchorRect)

            // Immediately go Back mid-flight. The resolver may already return null when the
            // source card scrolled away; the conserved rect must keep the anchor mode alive.
            val reversed = state.onTargetChanged(
                nextState = "tab_library",
                nextKey = "tab_library",
                isRootSwitch = false,
                isForward = false,
                currentProgress = inFlightProgress,
                anchorRect = null,
            )
            assertTrue(reversed)
            assertEquals(NavTransitionMode.ANCHOR_COLLAPSE, state.mode)
            assertEquals("tab_library", state.activeKey)
            assertEquals("entry_1_playlists", state.outgoingKey)
            assertEquals(anchor, state.activeAnchorRect)
            assertEquals(1f - inFlightProgress, state.pendingStartProgress, 1e-4f)
            assertTrue(state.outgoingLayerZIndex() > state.activeLayerZIndex())

            // Stale completion from the cancelled expand must not clear the reversed anchor leg.
            state.onTransitionFinished(expandVersion)
            assertTrue(state.isTransitioning)
            assertEquals(anchor, state.activeAnchorRect)

            state.onTransitionFinished(state.transitionVersion)
            assertFalse(state.isTransitioning)
            assertNull(state.outgoingState)
            assertNull(state.activeAnchorRect)
            assertEquals("tab_library", state.activeKey)
        }
    }

    @Test
    fun nullAnchorFallsBackToStandardPushAndPop() {
        val state = IosNavTransitionState(initialState = "tab_library", initialKey = "tab_library")
        state.onTargetChanged(
            nextState = "entry_1_songs",
            nextKey = "entry_1_songs",
            isRootSwitch = false,
            isForward = true,
            currentProgress = 1f,
            anchorRect = null,
        )
        assertEquals(NavTransitionMode.PUSH, state.mode)
        assertNull(state.activeAnchorRect)
        assertTrue(state.activeLayerZIndex() > state.outgoingLayerZIndex())

        state.onTransitionFinished(state.transitionVersion)
        assertNull(state.activeAnchorRect)

        state.onTargetChanged(
            nextState = "tab_library",
            nextKey = "tab_library",
            isRootSwitch = false,
            isForward = false,
            currentProgress = 1f,
            anchorRect = null,
        )
        assertEquals(NavTransitionMode.POP, state.mode)
        assertNull(state.activeAnchorRect)
        assertTrue(state.outgoingLayerZIndex() > state.activeLayerZIndex())

        state.onTransitionFinished(state.transitionVersion)
        assertFalse(state.isTransitioning)
        assertNull(state.outgoingState)
        assertEquals("tab_library", state.activeKey)
    }

    @Test
    fun inPlaceActiveStateUpdateReturnsFalseAndPreservesActiveAnchorCollapse() {
        val anchor = AnchorCardHostRect(
            left = 40f,
            top = 600f,
            right = 520f,
            bottom = 1_000f,
            cornerRadiusDp = 18f,
            anchorKey = AnchorCardKey.Playlist(com.amplayer.navidrome.core.model.ServerId("srv-1"), "pl-hero"),
            isHeroCard = true,
        )
        val state = IosNavTransitionState(
            initialState = "entry_1_daily",
            initialKey = "entry_1_daily",
        )

        val startedCollapse = state.onTargetChanged(
            nextState = "tab_listen_now_v1",
            nextKey = "tab_listen_now",
            isRootSwitch = false,
            isForward = false,
            currentProgress = 1f,
            anchorRect = anchor,
        )
        assertTrue(startedCollapse)
        assertEquals(NavTransitionMode.ANCHOR_COLLAPSE, state.mode)
        val collapseVersion = state.transitionVersion

        // Recomposition updating activeState under the same key must NOT start a new transition.
        val startedAgain = state.onTargetChanged(
            nextState = "tab_listen_now_v2",
            nextKey = "tab_listen_now",
            isRootSwitch = false,
            isForward = false,
            currentProgress = 0.4f,
            anchorRect = null,
        )
        assertFalse(startedAgain)
        assertEquals("tab_listen_now_v2", state.activeState)
        assertEquals(collapseVersion, state.transitionVersion)
        assertEquals(NavTransitionMode.ANCHOR_COLLAPSE, state.mode)
        assertEquals(anchor, state.activeAnchorRect)
        assertEquals("entry_1_daily", state.outgoingKey)
    }
}
