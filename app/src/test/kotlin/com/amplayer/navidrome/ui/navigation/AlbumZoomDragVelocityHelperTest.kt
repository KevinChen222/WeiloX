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
    fun `explicit stationary MOVE reaching 40ms zeroes velocity immediately`() {
        val tracker = AlbumZoomDragVelocityTracker()
        tracker.reset(downTimeMs = 0L, rootPosition = Offset(540f, 560f))

        var t = 0L
        var y = 560f
        for (step in 1..20) {
            t = step * 8L
            y = 560f + 480f * (step / 20f)
            tracker.recordPressed(t, Offset(540f, y))
        }

        // Exact 40ms explicit stationary MOVE hold
        t += ALBUM_ZOOM_VELOCITY_STOP_GAP_MS
        tracker.recordPressed(t, Offset(540f, y))

        assertEquals(Offset.Zero, tracker.calculateReleaseVelocity(upTimeMs = t))
    }

    @Test
    fun `silent hold gap before ACTION_UP zeroes velocity at 85ms and beyond`() {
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
        assertEquals(Offset.Zero, tracker.calculateReleaseVelocity(upTimeMs = t + 280L))

        // Exact 85ms silent UP boundary also zeroes velocity
        assertEquals(Offset.Zero, tracker.calculateReleaseVelocity(upTimeMs = t + ALBUM_ZOOM_UP_ONLY_STOP_GAP_MS))
    }

    @Test
    fun `pure ACTION_UP gap of 40 to 60ms preserves fast flick velocity`() {
        val tracker = AlbumZoomDragVelocityTracker()
        tracker.reset(downTimeMs = 0L, rootPosition = Offset(540f, 560f))
        var t = 0L
        var y = 560f
        for (step in 1..20) {
            t = step * 8L
            y = 560f + 480f * (step / 20f) // 3000 px/s
            tracker.recordPressed(t, Offset(540f, y))
        }

        val velAt40 = tracker.calculateReleaseVelocity(upTimeMs = t + ALBUM_ZOOM_VELOCITY_STOP_GAP_MS)
        val velAt55 = tracker.calculateReleaseVelocity(upTimeMs = t + 55L)
        assertTrue("Expected 40ms pure UP gap to keep velocity > 2000 px/s, got ${velAt40.y}", velAt40.y > 2000f)
        assertTrue("Expected 55ms pure UP gap to keep velocity > 2000 px/s, got ${velAt55.y}", velAt55.y > 2000f)
    }

    @Test
    fun `mid-drag 40 to 60ms frame jitter falls back to clamped last moving segment velocity`() {
        val tracker = AlbumZoomDragVelocityTracker()
        tracker.reset(downTimeMs = 0L, rootPosition = Offset(540f, 560f))
        var t = 0L
        var y = 560f
        for (step in 1..15) {
            t = step * 8L
            y = 560f + 360f * (step / 15f) // 3000 px/s up to t=120ms
            tracker.recordPressed(t, Offset(540f, y))
        }

        // Single 50ms frame/readback stall before the final moving sample: Compose VelocityTracker1D
        // resets internally (>= 40ms gap), so fallback uses the last moving segment (~3000 px/s).
        t += 50L
        y += 150f
        tracker.recordPressed(t, Offset(540f, y))

        val releaseVelocity = tracker.calculateReleaseVelocity(upTimeMs = t + 8L)
        assertEquals(0f, releaseVelocity.x, 1e-2f)
        assertEquals(3000f, releaseVelocity.y, 1f)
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
