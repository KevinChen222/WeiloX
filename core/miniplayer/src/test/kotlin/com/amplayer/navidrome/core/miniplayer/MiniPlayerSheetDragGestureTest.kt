package com.amplayer.navidrome.core.miniplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MiniPlayerSheetDragGestureTest {

    @Test
    fun `stationary hold frames after fast downward sweep decay release velocity to zero`() {
        val tracker = ExpandedSheetDragVelocityTracker()
        tracker.reset(startTimeMs = 1_000L)

        // Simulate 240ms downward drag (0.22 -> 0.46 on 2340px screen: ~540px at 120Hz)
        var t = 1_000L
        repeat(30) {
            t += 8L
            tracker.recordSample(uptimeMillis = t, deltaYPx = 18f)
        }
        // Without hold, immediate release carries strong downward fling velocity (> 1500 px/s)
        val immediateVelocity = tracker.calculateReleaseVelocityY(releaseTimeMs = t + 4L)
        assertTrue("Expected brisk downward velocity before hold, got $immediateVelocity", immediateVelocity > 1_500f)

        // Simulate 350ms stationary hold with frame-paced zero-delta ACTION_MOVE samples
        repeat(44) {
            t += 8L
            tracker.recordSample(uptimeMillis = t, deltaYPx = 0f)
        }
        val postHoldVelocity = tracker.calculateReleaseVelocityY(releaseTimeMs = t + 1L)
        assertEquals(0f, postHoldVelocity, 1e-4f)

        // At p = 0.70 (24% screen height pull) with zero release velocity, expanded sheet rebounds
        assertTrue(
            MiniPlayerMorphEngine.shouldExpandAfterDrag(
                progress = 0.70f,
                dragStartedExpanded = true,
                velocityYPxPerSec = postHoldVelocity,
                velocityThresholdPxPerSec = 731f,
            ),
        )
    }

    @Test
    fun `silent digitizer hold gap without stationary MOVE events still clears stale velocity`() {
        val tracker = ExpandedSheetDragVelocityTracker()
        tracker.reset(startTimeMs = 5_000L)

        var t = 5_000L
        repeat(20) {
            t += 8L
            tracker.recordSample(uptimeMillis = t, deltaYPx = 20f)
        }
        // No MOVE events emitted during 280ms finger hold; ACTION_UP arrives 280ms later
        val velocityAfterSilentHold = tracker.calculateReleaseVelocityY(releaseTimeMs = t + 280L)
        assertEquals(0f, velocityAfterSilentHold, 1e-4f)

        // Exactly at EXPANDED_SHEET_DRAG_HOLD_STOP_MS boundary also zeros stale velocity
        assertEquals(0f, tracker.calculateReleaseVelocityY(releaseTimeMs = t + EXPANDED_SHEET_DRAG_HOLD_STOP_MS), 1e-4f)
    }

    @Test
    fun `fast downward and upward flicks without hold preserve full directional fling velocity`() {
        val downTracker = ExpandedSheetDragVelocityTracker()
        downTracker.reset(startTimeMs = 2_000L)
        var t = 2_000L
        repeat(18) {
            t += 8L
            downTracker.recordSample(uptimeMillis = t, deltaYPx = 24f)
        }
        val downVel = downTracker.calculateReleaseVelocityY(releaseTimeMs = t + 6L)
        assertTrue("Expected fast downward fling > 2000 px/s, got $downVel", downVel > 2_000f)
        assertFalse(
            MiniPlayerMorphEngine.shouldExpandAfterDrag(
                progress = 0.90f,
                dragStartedExpanded = true,
                velocityYPxPerSec = downVel,
                velocityThresholdPxPerSec = 731f,
            ),
        )

        val upTracker = ExpandedSheetDragVelocityTracker()
        upTracker.reset(startTimeMs = 3_000L)
        var tu = 3_000L
        repeat(10) {
            tu += 8L
            upTracker.recordSample(uptimeMillis = tu, deltaYPx = 20f)
        }
        repeat(14) {
            tu += 8L
            upTracker.recordSample(uptimeMillis = tu, deltaYPx = -24f)
        }
        val upVel = upTracker.calculateReleaseVelocityY(releaseTimeMs = tu + 5L)
        assertTrue("Expected upward reversal velocity < -1500 px/s, got $upVel", upVel < -1_500f)
        assertTrue(
            MiniPlayerMorphEngine.shouldExpandAfterDrag(
                progress = 0.55f,
                dragStartedExpanded = true,
                velocityYPxPerSec = upVel,
                velocityThresholdPxPerSec = 731f,
            ),
        )
    }

    @Test
    fun `non-finite deltas and zero-movement gestures safely return zero velocity`() {
        val tracker = ExpandedSheetDragVelocityTracker()
        tracker.reset(startTimeMs = 100L)
        tracker.recordSample(uptimeMillis = 108L, deltaYPx = Float.NaN)
        tracker.recordSample(uptimeMillis = 116L, deltaYPx = Float.POSITIVE_INFINITY)
        assertEquals(0f, tracker.calculateReleaseVelocityY(releaseTimeMs = 120L), 1e-4f)
    }
}
