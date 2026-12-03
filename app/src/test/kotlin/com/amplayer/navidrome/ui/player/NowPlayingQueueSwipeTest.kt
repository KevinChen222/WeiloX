package com.amplayer.navidrome.ui.player

import androidx.compose.ui.graphics.vector.VectorGroup
import androidx.compose.ui.graphics.vector.VectorPath
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NowPlayingQueueSwipeTest {

    @Test
    fun `evaluateGestureLock prioritizes vertical scroll and blocks right-swipe on closed rows`() {
        val slop = 16f

        // Below touch slop stays undecided
        assertEquals(
            QueueSwipeRevealMath.GestureLockDecision.UNDECIDED,
            QueueSwipeRevealMath.evaluateGestureLock(
                totalDxPx = -10f,
                totalDyPx = 8f,
                touchSlopPx = slop,
                isCurrentlyOpen = false,
            ),
        )

        // Vertical scroll yields immediately
        assertEquals(
            QueueSwipeRevealMath.GestureLockDecision.YIELD_VERTICAL,
            QueueSwipeRevealMath.evaluateGestureLock(
                totalDxPx = -6f,
                totalDyPx = 22f,
                touchSlopPx = slop,
                isCurrentlyOpen = false,
            ),
        )

        // Ambiguous diagonal yields to vertical scroll
        assertEquals(
            QueueSwipeRevealMath.GestureLockDecision.YIELD_VERTICAL,
            QueueSwipeRevealMath.evaluateGestureLock(
                totalDxPx = -18f,
                totalDyPx = 17f,
                touchSlopPx = slop,
                isCurrentlyOpen = false,
            ),
        )

        // Swipe-right on a closed row yields (never drags right or fights back gestures)
        assertEquals(
            QueueSwipeRevealMath.GestureLockDecision.YIELD_VERTICAL,
            QueueSwipeRevealMath.evaluateGestureLock(
                totalDxPx = 28f,
                totalDyPx = 2f,
                touchSlopPx = slop,
                isCurrentlyOpen = false,
            ),
        )

        // Clear swipe-left on a closed row locks horizontal
        assertEquals(
            QueueSwipeRevealMath.GestureLockDecision.LOCK_HORIZONTAL,
            QueueSwipeRevealMath.evaluateGestureLock(
                totalDxPx = -26f,
                totalDyPx = 6f,
                touchSlopPx = slop,
                isCurrentlyOpen = false,
            ),
        )

        // Clear swipe-right on an ALREADY OPEN row locks horizontal so user can close it
        assertEquals(
            QueueSwipeRevealMath.GestureLockDecision.LOCK_HORIZONTAL,
            QueueSwipeRevealMath.evaluateGestureLock(
                totalDxPx = 26f,
                totalDyPx = 5f,
                touchSlopPx = slop,
                isCurrentlyOpen = true,
            ),
        )
    }

    @Test
    fun `initialDragDeltaAfterLock subtracts touch slop without reversing direction`() {
        assertEquals(-4f, QueueSwipeRevealMath.initialDragDeltaAfterLock(-20f, 16f), 1e-4f)
        assertEquals(0f, QueueSwipeRevealMath.initialDragDeltaAfterLock(-12f, 16f), 1e-4f)
        assertEquals(5f, QueueSwipeRevealMath.initialDragDeltaAfterLock(21f, 16f), 1e-4f)
        assertEquals(0f, QueueSwipeRevealMath.initialDragDeltaAfterLock(Float.NaN, 16f), 1e-4f)
    }

    @Test
    fun `mapRawOffsetToVisualPx clamps right at zero, tracks 1-to-1 in reveal range, and rubber-bands overswipe`() {
        val reveal = 180f
        val maxOver = 80f

        // Hard clamp at 0 on right drag
        assertEquals(0f, QueueSwipeRevealMath.mapRawOffsetToVisualPx(45f, reveal, maxOver), 1e-4f)
        assertEquals(0f, QueueSwipeRevealMath.mapRawOffsetToVisualPx(0f, reveal, maxOver), 1e-4f)

        // 1:1 tracking inside [0, -reveal]
        assertEquals(-90f, QueueSwipeRevealMath.mapRawOffsetToVisualPx(-90f, reveal, maxOver), 1e-4f)
        assertEquals(-180f, QueueSwipeRevealMath.mapRawOffsetToVisualPx(-180f, reveal, maxOver), 1e-4f)

        // Smooth monotonic rubber-band beyond -reveal, strictly bounded by -(reveal + maxOver)
        val slightOver = QueueSwipeRevealMath.mapRawOffsetToVisualPx(-220f, reveal, maxOver)
        val mediumOver = QueueSwipeRevealMath.mapRawOffsetToVisualPx(-340f, reveal, maxOver)
        val extremeOver = QueueSwipeRevealMath.mapRawOffsetToVisualPx(-5000f, reveal, maxOver)
        assertTrue(slightOver < -reveal)
        assertTrue(mediumOver < slightOver)
        assertTrue(extremeOver < mediumOver)
        assertTrue(extremeOver > -(reveal + maxOver))

        // Invalid / non-finite input safety
        assertEquals(0f, QueueSwipeRevealMath.mapRawOffsetToVisualPx(Float.NaN, reveal, maxOver), 1e-4f)
        assertEquals(0f, QueueSwipeRevealMath.mapRawOffsetToVisualPx(-50f, 0f, maxOver), 1e-4f)
    }

    @Test
    fun `shouldSnapOpen honors distance threshold and directional fling velocities`() {
        val reveal = 200f
        val fling = 700f

        // Below 42% threshold with low velocity -> snaps closed
        assertFalse(QueueSwipeRevealMath.shouldSnapOpen(-70f, 0f, reveal, fling))

        // Above 42% threshold with low velocity -> snaps open
        assertTrue(QueueSwipeRevealMath.shouldSnapOpen(-90f, 0f, reveal, fling))

        // Fast left fling opens even from small displacement
        assertTrue(QueueSwipeRevealMath.shouldSnapOpen(-20f, -950f, reveal, fling))

        // Fast right fling closes even when past open threshold
        assertFalse(QueueSwipeRevealMath.shouldSnapOpen(-190f, 850f, reveal, fling))

        // Safety on NaN / invalid reveal width
        assertFalse(QueueSwipeRevealMath.shouldSnapOpen(Float.NaN, -1000f, reveal, fling))
        assertFalse(QueueSwipeRevealMath.shouldSnapOpen(-100f, -1000f, 0f, fling))
    }

    @Test
    fun `computeActionVisuals smoothly reveals outline trash button and gates interactivity`() {
        val reveal = 180f
        val maxOver = 70f

        val closed = QueueSwipeRevealMath.computeActionVisuals(0f, reveal, maxOver)
        assertEquals(0f, closed.revealFraction, 1e-4f)
        assertEquals(0f, closed.iconAlpha, 1e-4f)
        assertFalse(closed.isInteractive)

        val slight = QueueSwipeRevealMath.computeActionVisuals(-20f, reveal, maxOver)
        assertEquals(0f, slight.iconAlpha, 1e-4f)
        assertFalse(slight.isInteractive)

        val halfway = QueueSwipeRevealMath.computeActionVisuals(-95f, reveal, maxOver)
        assertTrue(halfway.iconAlpha in 0.4f..0.8f)
        assertTrue(halfway.iconScale in 0.85f..0.95f)
        assertTrue(halfway.isInteractive)

        val open = QueueSwipeRevealMath.computeActionVisuals(-180f, reveal, maxOver)
        assertEquals(1f, open.revealFraction, 1e-4f)
        assertEquals(1f, open.iconAlpha, 1e-4f)
        assertEquals(1f, open.iconScale, 1e-4f)
        assertEquals(0f, open.iconTranslationXPx, 1e-4f)
        assertTrue(open.isInteractive)

        val overswiped = QueueSwipeRevealMath.computeActionVisuals(-230f, reveal, maxOver)
        assertEquals(1f, overswiped.iconAlpha, 1e-4f)
        assertTrue(overswiped.iconScale > 1f && overswiped.iconScale <= 1.07f)
        assertTrue(overswiped.isInteractive)
    }

    @Test
    fun `QueueSwipeState enforces single open row, scroll close, delete reset, and pruning`() {
        var state = QueueSwipeState()
        assertFalse(state.hasOpenRow)
        assertNull(state.openItemId)

        // Swipe open row A
        state = state.onSwipeStart("q1")
        assertEquals("q1", state.swipingItemId)
        assertNull(state.openItemId)

        state = state.onSwipeSettled("q1", snappedOpen = true)
        assertTrue(state.hasOpenRow)
        assertTrue(state.isItemOpen("q1"))
        assertFalse(state.isItemOpen("q2"))
        assertNull(state.swipingItemId)

        // Starting swipe on row B immediately closes row A
        state = state.onSwipeStart("q2")
        assertFalse(state.hasOpenRow)
        assertFalse(state.isItemOpen("q1"))
        assertEquals("q2", state.swipingItemId)

        // Settling row B open leaves only row B open
        state = state.onSwipeSettled("q2", snappedOpen = true)
        assertTrue(state.isItemOpen("q2"))
        assertFalse(state.isItemOpen("q1"))

        // Re-grabbing already-open row B preserves its open marker until settle decides
        state = state.onSwipeStart("q2")
        assertTrue(state.isItemOpen("q2"))
        state = state.onSwipeSettled("q2", snappedOpen = false)
        assertFalse(state.hasOpenRow)
        assertNull(state.openItemId)

        // Deleting an open row cleanly resets both open and swiping state
        state = state.onSwipeStart("q3").onSwipeSettled("q3", snappedOpen = true)
        assertTrue(state.isItemOpen("q3"))
        state = state.onItemDeleted("q3")
        assertFalse(state.hasOpenRow)
        assertNull(state.openItemId)
        assertNull(state.swipingItemId)

        // closeAll clears open row (e.g., on LazyColumn scroll or drag-to-reorder start)
        state = state.onSwipeStart("q4").onSwipeSettled("q4", snappedOpen = true)
        assertTrue(state.hasOpenRow)
        state = state.closeAll()
        assertFalse(state.hasOpenRow)
        assertNull(state.openItemId)

        // pruneMissing clears open row if removed externally, keeps it if still present
        state = state.onSwipeStart("q5").onSwipeSettled("q5", snappedOpen = true)
        val preserved = state.pruneMissing(listOf("q4", "q5", "q6"))
        assertTrue(preserved.isItemOpen("q5"))
        val pruned = preserved.pruneMissing(listOf("q4", "q6"))
        assertFalse(pruned.hasOpenRow)
        assertNull(pruned.openItemId)
    }

    @Test
    fun `trash icon is pure minimalist outline stroke and mode pills have balanced proportions`() {
        val icon = QueueSwipeIcons.TrashOutline
        assertEquals(24f, icon.viewportWidth, 1e-4f)
        assertEquals(24f, icon.viewportHeight, 1e-4f)

        val paths = collectPaths(icon.root)
        assertEquals("Trash icon should define lid/body and interior rib stroke paths", 2, paths.size)
        paths.forEach { path ->
            assertNull("Trash outline icon must not have filled backing shapes", path.fill)
            assertTrue("Trash outline stroke must be visible", path.stroke != null && path.strokeLineWidth > 1.5f)
        }

        // Mode pill icon-to-capsule height proportion stays balanced (~48%..58%)
        val standardRatio = QueueModePillMetrics.ICON_SIZE_DP / QueueModePillMetrics.PILL_HEIGHT_DP
        val infinityRatio = QueueModePillMetrics.INFINITY_ICON_SIZE_DP / QueueModePillMetrics.PILL_HEIGHT_DP
        assertTrue("Standard mode icon ratio $standardRatio should be balanced", standardRatio in 0.48f..0.58f)
        assertTrue("Infinity mode icon ratio $infinityRatio should be balanced", infinityRatio in 0.48f..0.60f)
    }

    @Test
    fun `shouldStartExternalSettle preserves in-flight fling velocity and honors external closeAll`() {
        // Active user finger drag is never interrupted by external sync
        assertFalse(
            QueueSwipeRevealMath.shouldStartExternalSettle(
                isUserDragging = true,
                currentOffsetPx = -100f,
                activeSettleTargetPx = null,
                desiredTargetPx = 0f,
            ),
        )

        // Already settling to the same target (e.g. from a user fling) -> do NOT clobber velocity
        assertFalse(
            QueueSwipeRevealMath.shouldStartExternalSettle(
                isUserDragging = false,
                currentOffsetPx = -60f,
                activeSettleTargetPx = -180f,
                desiredTargetPx = -180f,
            ),
        )

        // External target flipped while settling (e.g. closeAll during open fling) -> start closing
        assertTrue(
            QueueSwipeRevealMath.shouldStartExternalSettle(
                isUserDragging = false,
                currentOffsetPx = -60f,
                activeSettleTargetPx = -180f,
                desiredTargetPx = 0f,
            ),
        )

        // Already resting at target with no in-flight animation -> no-op
        assertFalse(
            QueueSwipeRevealMath.shouldStartExternalSettle(
                isUserDragging = false,
                currentOffsetPx = -180f,
                activeSettleTargetPx = null,
                desiredTargetPx = -180f,
            ),
        )
    }

    @Test
    fun `QueueSwipeRowState preserves fling job, honors closeAll, and avoids stale offset during coroutine handoff`() {
        val dispatcher = QueuedDispatcher()
        val scope = CoroutineScope(Job() + dispatcher)
        val rowState = QueueSwipeRowState(scope)

        // 1. User drags to -120px and flings open to -180px (settle coroutine is queued, not yet run)
        assertEquals(0f, rowState.beginDrag(), 1e-4f)
        rowState.updateDragOffset(-120f)
        assertEquals(-120f, rowState.currentOffsetPx(), 1e-4f)

        rowState.settleTo(targetPx = -180f, initialVelocityPxPerSec = -950f, stiffness = 460f)
        assertEquals(1, dispatcher.dispatchedCount)
        assertEquals(-120f, rowState.currentOffsetPx(), 1e-4f)

        // 2. LaunchedEffect fires with isSwipeOpen = true -> must NOT restart/clobber the fling settle
        rowState.syncExternalTarget(targetPx = -180f, stiffness = 460f)
        assertEquals(1, dispatcher.dispatchedCount)
        assertEquals(-120f, rowState.currentOffsetPx(), 1e-4f)

        // 3. closeAll() fires during the 1-frame handoff window before settle coroutine starts ->
        //    must NOT be skipped and must schedule a close settle from exact -120px
        rowState.syncExternalTarget(targetPx = 0f, stiffness = 460f)
        assertEquals(2, dispatcher.dispatchedCount)
        assertEquals(-120f, rowState.currentOffsetPx(), 1e-4f)

        // 4. User immediately grabs the row again before the close coroutine executes ->
        //    beginDrag() must read live -120px instead of stale Animatable(0f)
        val resumedOffset = rowState.beginDrag()
        assertEquals(-120f, resumedOffset, 1e-4f)
        assertEquals(-120f, rowState.currentOffsetPx(), 1e-4f)
    }

    @Test
    fun `autoDelete threshold math arms past threshold, cancels on retreat, and triggers delete on release`() {
        val minThresholdPx = 288f // 96dp @ 3x
        // Narrow row uses min threshold; wide row scales to ~32% of row width
        assertEquals(minThresholdPx, QueueSwipeRevealMath.resolveAutoDeleteThresholdPx(rowWidthPx = 800f, minThresholdPx = minThresholdPx), 1e-4f)
        assertEquals(384f, QueueSwipeRevealMath.resolveAutoDeleteThresholdPx(rowWidthPx = 1200f, minThresholdPx = minThresholdPx), 1e-4f)
        assertEquals(minThresholdPx, QueueSwipeRevealMath.resolveAutoDeleteThresholdPx(rowWidthPx = 0f, minThresholdPx = minThresholdPx), 1e-4f)

        val threshold = 320f
        val maxExtra = 360f

        // 1:1 tracking up to -threshold, clamped at 0 on right drag, damped beyond -threshold
        assertEquals(0f, QueueSwipeRevealMath.mapRawOffsetForAutoDeletePx(40f, threshold, maxExtra), 1e-4f)
        assertEquals(-160f, QueueSwipeRevealMath.mapRawOffsetForAutoDeletePx(-160f, threshold, maxExtra), 1e-4f)
        assertEquals(-320f, QueueSwipeRevealMath.mapRawOffsetForAutoDeletePx(-320f, threshold, maxExtra), 1e-4f)
        val past = QueueSwipeRevealMath.mapRawOffsetForAutoDeletePx(-500f, threshold, maxExtra)
        assertTrue(past < -threshold)
        assertTrue(past > -(threshold + maxExtra))

        // Below threshold -> not armed, release resets
        assertFalse(QueueSwipeRevealMath.isAutoDeleteArmed(-240f, threshold))
        assertEquals(
            QueueSwipeRevealMath.SwipeReleaseOutcome.RESET,
            QueueSwipeRevealMath.evaluateAutoDeleteRelease(-240f, threshold),
        )

        // Past threshold -> armed (red trash cue), release auto-deletes
        assertTrue(QueueSwipeRevealMath.isAutoDeleteArmed(-320f, threshold))
        assertTrue(QueueSwipeRevealMath.isAutoDeleteArmed(-410f, threshold))
        assertEquals(
            QueueSwipeRevealMath.SwipeReleaseOutcome.AUTO_DELETE,
            QueueSwipeRevealMath.evaluateAutoDeleteRelease(-320f, threshold),
        )
        val armedVisuals = QueueSwipeRevealMath.computeActionVisuals(
            offsetPx = -340f,
            revealWidthPx = 192f,
            maxOverswipePx = 84f,
            autoDeleteThresholdPx = threshold,
        )
        assertTrue(armedVisuals.isAutoDeleteArmed)

        // Sliding back inside threshold cancels armed state and resets on release
        assertFalse(QueueSwipeRevealMath.isAutoDeleteArmed(-260f, threshold))
        assertEquals(
            QueueSwipeRevealMath.SwipeReleaseOutcome.RESET,
            QueueSwipeRevealMath.evaluateAutoDeleteRelease(-260f, threshold),
        )
    }

    private class QueuedDispatcher : CoroutineDispatcher() {
        var dispatchedCount: Int = 0
            private set

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            dispatchedCount += 1
        }
    }

    private fun collectPaths(group: VectorGroup): List<VectorPath> {
        val result = mutableListOf<VectorPath>()
        for (i in 0 until group.size) {
            when (val node = group[i]) {
                is VectorPath -> result += node
                is VectorGroup -> result += collectPaths(node)
            }
        }
        return result
    }
}
