package com.amplayer.navidrome.ui.player

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NowPlayingGlassOverlayScrollTest {

    private class PullToDismissHarness(
        var canPullToDismiss: Boolean = true,
        dismissDistanceThresholdPx: Float = 300f,
        dismissVelocityThresholdPx: Float = 2400f,
        minFlingDragPx: Float = 100f,
    ) {
        var offsetPx: Float = 0f
        var dismissCount: Int = 0
        val snapBackVelocities: MutableList<Float> = mutableListOf()

        val connection = NowPlayingSheetPullToDismissConnection(
            getOffsetPx = { offsetPx },
            setOffsetPx = { offsetPx = it },
            canPullToDismiss = { canPullToDismiss },
            dismissDistanceThresholdPx = dismissDistanceThresholdPx,
            dismissVelocityThresholdPx = dismissVelocityThresholdPx,
            minFlingDragPx = minFlingDragPx,
            onDismiss = { dismissCount += 1 },
            onSnapBack = { v ->
                snapBackVelocities += v
                offsetPx = 0f
            },
        )
    }

    @Test
    fun pointerBarrierNeverConsumesSubSlopMovesAndYieldsToChildScroll() {
        val touchSlop = 24f

        // Sub-slop vertical moves must NEVER be claimed so child verticalScroll / MochiWheelPicker /
        // sliders complete their Final-pass slop verification intact.
        assertFalse(
            NowPlayingGlassOverlayMath.shouldBarrierClaimVerticalDrag(
                cumulativeDeltaY = 5f,
                touchSlop = touchSlop,
                childConsumed = false,
            ),
        )
        assertFalse(
            NowPlayingGlassOverlayMath.shouldBarrierClaimVerticalDrag(
                cumulativeDeltaY = -23.9f,
                touchSlop = touchSlop,
                childConsumed = false,
            ),
        )

        // Once child verticalScroll / wheel picker consumes at slop, barrier must never steal.
        assertFalse(
            NowPlayingGlassOverlayMath.shouldBarrierClaimVerticalDrag(
                cumulativeDeltaY = 40f,
                touchSlop = touchSlop,
                childConsumed = true,
            ),
        )

        // Unconsumed vertical drags on scrim or non-scrollable header crossing touchSlop ARE claimed
        // before UnifiedMiniPlayerHost's collapse detector sees them.
        assertTrue(
            NowPlayingGlassOverlayMath.shouldBarrierClaimVerticalDrag(
                cumulativeDeltaY = 24f,
                touchSlop = touchSlop,
                childConsumed = false,
            ),
        )
        assertTrue(
            NowPlayingGlassOverlayMath.shouldBarrierClaimVerticalDrag(
                cumulativeDeltaY = -28f,
                touchSlop = touchSlop,
                childConsumed = false,
            ),
        )
        assertFalse(
            NowPlayingGlassOverlayMath.shouldBarrierClaimVerticalDrag(
                cumulativeDeltaY = Float.NaN,
                touchSlop = touchSlop,
                childConsumed = false,
            ),
        )

        assertEquals(0f, NowPlayingGlassOverlayMath.computePostSlopDelta(20f, touchSlop), 1e-4f)
        assertEquals(6f, NowPlayingGlassOverlayMath.computePostSlopDelta(30f, touchSlop), 1e-4f)
        assertEquals(-4f, NowPlayingGlassOverlayMath.computePostSlopDelta(-28f, touchSlop), 1e-4f)
    }

    @Test
    fun upwardScrollNeverTriggersPullToDismissAndLeavesBottomOverscrollIntact() = runBlocking {
        val harness = PullToDismissHarness()

        // Upward drag while at rest: onPreScroll and onPostScroll must both return Zero.
        val pre = harness.connection.onPreScroll(
            available = Offset(0f, -80f),
            source = NestedScrollSource.UserInput,
        )
        assertEquals(Offset.Zero, pre)
        assertEquals(0f, harness.offsetPx, 1e-4f)

        // Reached bottom edge with unconsumed upward overscroll: still Zero so MochiOverscrollEffect bounces.
        val post = harness.connection.onPostScroll(
            consumed = Offset(0f, -20f),
            available = Offset(0f, -60f),
            source = NestedScrollSource.UserInput,
        )
        assertEquals(Offset.Zero, post)
        assertEquals(0f, harness.offsetPx, 1e-4f)

        // Upward fling passes untouched to child scroll & overscroll.
        assertEquals(Velocity.Zero, harness.connection.onPreFling(Velocity(0f, -3000f)))
        assertEquals(Velocity.Zero, harness.connection.onPostFling(Velocity(0f, -2000f), Velocity(0f, -1000f)))
        assertEquals(0, harness.dismissCount)
    }

    @Test
    fun midListDownwardScrollScrollsContentFirstWithoutMovingSheet() = runBlocking {
        val harness = PullToDismissHarness()

        // Child still has scrollOffset > 0: onPreScroll must return Zero so child consumes the drag.
        val pre = harness.connection.onPreScroll(
            available = Offset(0f, 120f),
            source = NestedScrollSource.UserInput,
        )
        assertEquals(Offset.Zero, pre)
        assertEquals(0f, harness.offsetPx, 1e-4f)

        // Child consumed the entire downward scroll (available == 0): sheet stays pinned at 0.
        val post = harness.connection.onPostScroll(
            consumed = Offset(0f, 120f),
            available = Offset.Zero,
            source = NestedScrollSource.UserInput,
        )
        assertEquals(Offset.Zero, post)
        assertEquals(0f, harness.offsetPx, 1e-4f)

        // Fling back toward top edge does not get intercepted while offset == 0.
        assertEquals(Velocity.Zero, harness.connection.onPreFling(Velocity(0f, 2800f)))
        // Momentum hitting top edge (SideEffect) must NEVER pull or dismiss the sheet.
        val momentumPost = harness.connection.onPostScroll(
            consumed = Offset.Zero,
            available = Offset(0f, 180f),
            source = NestedScrollSource.SideEffect,
        )
        assertEquals(Offset.Zero, momentumPost)
        assertEquals(0f, harness.offsetPx, 1e-4f)
        assertEquals(0, harness.dismissCount)
    }

    @Test
    fun topEdgeDownwardOverscrollDragsSheetAndReversingUpwardUnwindsOffsetFirst() = runBlocking {
        val harness = PullToDismissHarness(dismissDistanceThresholdPx = 300f)

        // At top edge (scrollState.value == 0), child leaves downward delta unconsumed.
        val post1 = harness.connection.onPostScroll(
            consumed = Offset.Zero,
            available = Offset(0f, 90f),
            source = NestedScrollSource.UserInput,
        )
        assertEquals(Offset(0f, 90f), post1)
        assertEquals(90f, harness.offsetPx, 1e-4f)

        // Continuing downward while offset > 0 is consumed in onPreScroll so inner list stays steady.
        val preDown = harness.connection.onPreScroll(
            available = Offset(0f, 40f),
            source = NestedScrollSource.UserInput,
        )
        assertEquals(Offset(0f, 40f), preDown)
        assertEquals(130f, harness.offsetPx, 1e-4f)

        // Reversing upward by 50px unwinds sheet from 130 -> 80 without scrolling content yet.
        val preUpPartial = harness.connection.onPreScroll(
            available = Offset(0f, -50f),
            source = NestedScrollSource.UserInput,
        )
        assertEquals(Offset(0f, -50f), preUpPartial)
        assertEquals(80f, harness.offsetPx, 1e-4f)

        // Reversing upward by 140px unwinds remaining 80px to 0 and leaves -60px for inner scroll!
        val preUpHandoff = harness.connection.onPreScroll(
            available = Offset(0f, -140f),
            source = NestedScrollSource.UserInput,
        )
        assertEquals(Offset(0f, -80f), preUpHandoff)
        assertEquals(0f, harness.offsetPx, 1e-4f)
    }

    @Test
    fun pullReleaseArbitratesDistanceVelocityCancelFlickAndSnapBack() = runBlocking {
        // 1. Slow drag past distance threshold dismisses even at zero velocity.
        val distanceHarness = PullToDismissHarness(
            dismissDistanceThresholdPx = 300f,
            dismissVelocityThresholdPx = 2400f,
            minFlingDragPx = 100f,
        )
        distanceHarness.connection.onPostScroll(Offset.Zero, Offset(0f, 320f), NestedScrollSource.UserInput)
        assertEquals(Velocity.Zero, distanceHarness.connection.onPreFling(Velocity.Zero))
        assertEquals(1, distanceHarness.dismissCount)
        assertTrue(distanceHarness.snapBackVelocities.isEmpty())

        // 2. Intentional downward flick past minFlingDrag dismisses below distance threshold.
        val flickHarness = PullToDismissHarness(
            dismissDistanceThresholdPx = 300f,
            dismissVelocityThresholdPx = 2400f,
            minFlingDragPx = 100f,
        )
        flickHarness.connection.onPostScroll(Offset.Zero, Offset(0f, 120f), NestedScrollSource.UserInput)
        assertEquals(Velocity(0f, 2800f), flickHarness.connection.onPreFling(Velocity(0f, 2800f)))
        assertEquals(1, flickHarness.dismissCount)

        // 3. Small overshoot (< minFlingDrag) from a fast mid-list scroll-to-top flick snaps back
        //    instead of accidentally dismissing.
        val overshootHarness = PullToDismissHarness(
            dismissDistanceThresholdPx = 300f,
            dismissVelocityThresholdPx = 2400f,
            minFlingDragPx = 100f,
        )
        overshootHarness.connection.onPostScroll(Offset.Zero, Offset(0f, 40f), NestedScrollSource.UserInput)
        assertEquals(Velocity(0f, 3200f), overshootHarness.connection.onPreFling(Velocity(0f, 3200f)))
        assertEquals(0, overshootHarness.dismissCount)
        assertEquals(listOf(3200f), overshootHarness.snapBackVelocities)
        assertEquals(0f, overshootHarness.offsetPx, 1e-4f)

        // 4. Strong upward cancel flick snaps back even when dragged past distance threshold.
        val cancelFlickHarness = PullToDismissHarness(
            dismissDistanceThresholdPx = 300f,
            dismissVelocityThresholdPx = 2400f,
            minFlingDragPx = 100f,
        )
        cancelFlickHarness.connection.onPostScroll(Offset.Zero, Offset(0f, 340f), NestedScrollSource.UserInput)
        assertEquals(Velocity(0f, -2600f), cancelFlickHarness.connection.onPreFling(Velocity(0f, -2600f)))
        assertEquals(0, cancelFlickHarness.dismissCount)
        assertEquals(listOf(-2600f), cancelFlickHarness.snapBackVelocities)
    }

    @Test
    fun directHeaderDragDismissesOrSnapsBackAndAttenuatesScrimSmoothly() {
        val harness = PullToDismissHarness(
            dismissDistanceThresholdPx = 300f,
            dismissVelocityThresholdPx = 2400f,
            minFlingDragPx = 100f,
        )

        // Upward drag on header stays clamped at 0.
        harness.connection.onDirectDragDelta(-60f)
        assertEquals(0f, harness.offsetPx, 1e-4f)

        // Short downward drag on header snaps back on release.
        harness.connection.onDirectDragDelta(80f)
        assertEquals(80f, harness.offsetPx, 1e-4f)
        harness.connection.onDirectDragEnd(velocityYPxPerSec = 200f)
        assertEquals(0, harness.dismissCount)
        assertEquals(listOf(200f), harness.snapBackVelocities)

        // Interrupted gesture cancels cleanly back to rest.
        harness.connection.onDirectDragDelta(150f)
        harness.connection.onDirectDragCancel()
        assertEquals(0, harness.dismissCount)
        assertEquals(0f, harness.offsetPx, 1e-4f)

        // Full downward pull on header dismisses.
        harness.connection.onDirectDragDelta(320f)
        harness.connection.onDirectDragEnd(velocityYPxPerSec = 100f)
        assertEquals(1, harness.dismissCount)

        // Scrim attenuation stays bounded in [0.45f, 1f] and handles non-finite inputs safely.
        assertEquals(1f, NowPlayingGlassOverlayMath.computePullDismissScrimMultiplier(0f, 560f), 1e-4f)
        assertEquals(1f, NowPlayingGlassOverlayMath.computePullDismissScrimMultiplier(Float.NaN, 560f), 1e-4f)
        assertEquals(0.725f, NowPlayingGlassOverlayMath.computePullDismissScrimMultiplier(280f, 560f), 1e-3f)
        assertEquals(0.45f, NowPlayingGlassOverlayMath.computePullDismissScrimMultiplier(900f, 560f), 1e-4f)
    }
}
