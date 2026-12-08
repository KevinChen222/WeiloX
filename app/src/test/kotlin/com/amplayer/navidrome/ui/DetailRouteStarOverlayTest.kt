package com.amplayer.navidrome.ui

import com.amplayer.navidrome.core.model.ServerId
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DetailRouteStarOverlayTest {

    private val keyA = DetailRouteKey(serverId = ServerId("srv-1"), entityId = "alb-1")
    private val keyB = DetailRouteKey(serverId = ServerId("srv-1"), entityId = "alb-2")

    @Test
    fun `without active overlay refresh and upstream pass incoming values through unchanged`() {
        val overlay = DetailRouteStarOverlay()
        val handle = overlay.beginRefresh(keyA)

        assertTrue(
            overlay.resolveForRefresh(
                key = keyA,
                incomingStarred = true,
                handle = handle,
                isAuthoritativeServerRefresh = true,
            ),
        )
        assertFalse(overlay.resolveForUpstream(keyA, observedStarred = false))
        overlay.endRefresh(keyA, handle)
    }

    @Test
    fun `stale refresh started before user toggle cannot clobber optimistic star or trailing upstream emission`() {
        val overlay = DetailRouteStarOverlay()
        val staleHandle = overlay.beginRefresh(keyA)

        // User stars the album while the pre-toggle refresh is still in flight.
        overlay.recordToggle(keyA, nextStarred = true)

        // Pre-toggle refresh completes with stale `false`; optimistic `true` MUST hold.
        assertTrue(
            overlay.resolveForRefresh(
                key = keyA,
                incomingStarred = false,
                handle = staleHandle,
                isAuthoritativeServerRefresh = true,
            ),
        )
        overlay.endRefresh(keyA, staleHandle)

        // Trailing Room emission from that stale write still carries `false`; masked until confirmed.
        assertTrue(overlay.resolveForUpstream(keyA, observedStarred = false))

        // Room confirms the optimistic toggle (`true`).
        assertTrue(overlay.resolveForUpstream(keyA, observedStarred = true))

        // Subsequent external change on another client (`false`) now applies cleanly.
        assertFalse(overlay.resolveForUpstream(keyA, observedStarred = false))
    }

    @Test
    fun `confirmed toggle remains protected while another stale pre-toggle refresh is still in flight`() {
        val overlay = DetailRouteStarOverlay()
        val staleHandle = overlay.beginRefresh(keyA)
        overlay.recordToggle(keyA, nextStarred = true)

        // Room confirms toggle first while staleHandle has not yet ended.
        assertTrue(overlay.resolveForUpstream(keyA, observedStarred = true))
        // Conflicting Room emission while stale refresh is still active must not roll back.
        assertTrue(overlay.resolveForUpstream(keyA, observedStarred = false))

        overlay.endRefresh(keyA, staleHandle)
        // Once stale refresh finishes, a new external Room emission can supersede the overlay.
        assertFalse(overlay.resolveForUpstream(keyA, observedStarred = false))
    }

    @Test
    fun `post-toggle authoritative refresh clears confirmed overlay and accepts newer server state`() {
        val overlay = DetailRouteStarOverlay()
        overlay.recordToggle(keyA, nextStarred = true)

        val handle = overlay.beginRefresh(keyA)
        // Before Room confirmation, conflicting refresh still respects optimistic toggle.
        assertTrue(
            overlay.resolveForRefresh(
                key = keyA,
                incomingStarred = false,
                handle = handle,
                isAuthoritativeServerRefresh = false,
            ),
        )
        // Matching refresh confirms the overlay.
        assertTrue(
            overlay.resolveForRefresh(
                key = keyA,
                incomingStarred = true,
                handle = handle,
                isAuthoritativeServerRefresh = false,
            ),
        )
        overlay.endRefresh(keyA, handle)

        // Next authoritative server refresh started after toggle clears the overlay.
        val authHandle = overlay.beginRefresh(keyA)
        assertFalse(
            overlay.resolveForRefresh(
                key = keyA,
                incomingStarred = false,
                handle = authHandle,
                isAuthoritativeServerRefresh = true,
            ),
        )
        overlay.endRefresh(keyA, authHandle)
    }

    @Test
    fun `overlays are isolated per route key and cleared completely on clear()`() {
        val overlay = DetailRouteStarOverlay()
        overlay.recordToggle(keyA, nextStarred = true)

        assertTrue(overlay.resolveForUpstream(keyA, observedStarred = false))
        assertFalse(overlay.resolveForUpstream(keyB, observedStarred = false))

        overlay.clear()
        assertFalse(overlay.resolveForUpstream(keyA, observedStarred = false))
    }
}
