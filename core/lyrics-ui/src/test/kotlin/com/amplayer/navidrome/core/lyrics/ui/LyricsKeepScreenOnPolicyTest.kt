package com.amplayer.navidrome.core.lyrics.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsKeepScreenOnPolicyTest {

    @Test
    fun keepScreenOnRequiresPreferenceEnabledAndLyricsActiveAndLifecycleStarted() {
        assertTrue(
            LyricsKeepScreenOnPolicy.shouldKeepScreenOn(
                keepScreenOnEnabled = true,
                isLyricsActive = true,
                isLifecycleStarted = true,
            ),
        )
        assertFalse(
            LyricsKeepScreenOnPolicy.shouldKeepScreenOn(
                keepScreenOnEnabled = false,
                isLyricsActive = true,
                isLifecycleStarted = true,
            ),
        )
        assertFalse(
            LyricsKeepScreenOnPolicy.shouldKeepScreenOn(
                keepScreenOnEnabled = true,
                isLyricsActive = false,
                isLifecycleStarted = true,
            ),
        )
        assertFalse(
            LyricsKeepScreenOnPolicy.shouldKeepScreenOn(
                keepScreenOnEnabled = true,
                isLyricsActive = true,
                isLifecycleStarted = false,
            ),
        )
        assertFalse(
            LyricsKeepScreenOnPolicy.shouldKeepScreenOn(
                keepScreenOnEnabled = false,
                isLyricsActive = false,
                isLifecycleStarted = false,
            ),
        )
    }

    @Test
    fun leaseNeverTouchesHostWhenNeverAcquiredAndReleasesImmediatelyOnExit() {
        val events = mutableListOf<Boolean>()
        val lease = LyricsKeepScreenOnLease { events += it }

        // Updating false or releasing when never acquired must not clobber host state.
        lease.update(false)
        lease.release()
        assertFalse(lease.isHolding)
        assertTrue(events.isEmpty())

        // Entering active lyrics with preference enabled acquires once.
        lease.update(true)
        lease.update(true)
        assertTrue(lease.isHolding)
        assertEquals(listOf(true), events)

        // Leaving lyrics / collapsing Now Playing / backgrounding releases immediately.
        lease.update(false)
        lease.update(false)
        assertFalse(lease.isHolding)
        assertEquals(listOf(true, false), events)

        // Re-acquiring and then disposing (unmounting view) guarantees release.
        lease.update(true)
        assertTrue(lease.isHolding)
        lease.release()
        lease.release()
        assertFalse(lease.isHolding)
        assertEquals(listOf(true, false, true, false), events)
    }
}
