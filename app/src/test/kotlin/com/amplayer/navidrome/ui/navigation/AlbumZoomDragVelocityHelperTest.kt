package com.amplayer.navidrome.ui.navigation

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AlbumZoomDragVelocityHelperTest {

    @Test
    fun `stationary hold frames decay velocity to zero after fast downward drag`() {
        val tracker = AlbumZoomDragVelocityTracker()
        tracker.reset(downTimeMs = 0L, rootPosition = Offset(540f, 560f))

        // 240ms downward drag at ~2340 px/s (simulating 0.24 -> 0.48 on 2340px screen)
        var t = 0L
        var y = 560f
        for (step in 1..30) {
            t = step * 8L
            y = 560f + 561.6f * (step / 30f)
            tracker.recordPressed(t, Offset(540f, y))
        }

        // 280ms stationary hold with 120Hz zero-delta MOVE frames (matching AppAutomationTouchInjector)
        for (holdStep in 1..35) {
            t += 8L
            tracker.recordPressed(t, Offset(540f, y))
        }

        val releaseVelocity = tracker.calculateReleaseVelocity(upTimeMs = t)
        assertEquals(0f, releaseVelocity.x, 1e-2f)
        assertEquals(0f, releaseVelocity.y, 1e-2f)
    }

    @Test
    fun `silent hold gap before ACTION_UP zeroes velocity for digitizers that drop stationary moves`() {
        val tracker = AlbumZoomDragVelocityTracker()
        tracker.reset(downTimeMs = 0L, rootPosition = Offset(540f, 560f))
        var t = 0L
        var y = 560f
        for (step in 1..20) {
            t = step * 8L
            y = 560f + 400f * (step / 20f)
            tracker.recordPressed(t, Offset(540f, y))
        }

        // 280ms pause with NO intermediate ACTION_MOVE events before ACTION_UP
        val releaseVelocity = tracker.calculateReleaseVelocity(upTimeMs = t + 280L)
        assertEquals(Offset.Zero, releaseVelocity)

        // Exact 40ms boundary also zeroes velocity
        assertEquals(Offset.Zero, tracker.calculateReleaseVelocity(upTimeMs = t + ALBUM_ZOOM_VELOCITY_STOP_GAP_MS))
    }

    @Test
    fun `fast fling without hold preserves full downward release velocity`() {
        val tracker = AlbumZoomDragVelocityTracker()
        tracker.reset(downTimeMs = 0L, rootPosition = Offset(540f, 560f))
        var t = 0L
        var y = 560f
        for (step in 1..20) {
            t = step * 8L
            y = 560f + 480f * (step / 20f) // 3000 px/s
            tracker.recordPressed(t, Offset(540f, y))
        }

        val releaseVelocity = tracker.calculateReleaseVelocity(upTimeMs = t + 8L)
        assertTrue("Expected full fling velocity > 2000 px/s, got ${releaseVelocity.y}", releaseVelocity.y > 2000f)
    }

    @Test
    fun `reset clears previous gesture velocity samples cleanly`() {
        val tracker = AlbumZoomDragVelocityTracker()
        tracker.reset(downTimeMs = 0L, rootPosition = Offset(540f, 560f))
        for (step in 1..15) {
            tracker.recordPressed(step * 8L, Offset(540f, 560f + step * 30f))
        }
        assertTrue(tracker.calculateReleaseVelocity(120L).y > 2000f)

        // New stationary gesture
        tracker.reset(downTimeMs = 500L, rootPosition = Offset(540f, 600f))
        tracker.recordPressed(508L, Offset(540f, 600f))
        tracker.recordPressed(516L, Offset(540f, 600f))
        val vel = tracker.calculateReleaseVelocity(524L)
        assertEquals(0f, vel.x, 1e-2f)
        assertEquals(0f, vel.y, 1e-2f)
    }
}
