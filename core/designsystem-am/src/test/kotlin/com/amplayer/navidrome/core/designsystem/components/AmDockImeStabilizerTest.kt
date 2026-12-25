package com.amplayer.navidrome.core.designsystem.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AmDockImeStabilizerTest {

    @Test
    fun suppressesOneToTwoFrameDownwardDipDuringImeRiseOnFocus() {
        val stabilizer = DockImeLiftStabilizer()
        val samples = listOf(
            0L to 0,
            16L to 180,
            32L to 360,
            48L to 520,
            64L to 470, // 1-frame downward glitch
            80L to 495, // 2-frame downward glitch
            96L to 640,
            112L to 760,
            128L to 820,
        )
        val outputs = mutableListOf<Int>()
        for ((t, raw) in samples) {
            outputs += stabilizer.stabilize(
                rawLiftPx = raw,
                isSearchActive = true,
                focusRequestToken = 1,
                nowUptimeMs = t,
            )
        }

        for (i in 1 until outputs.size) {
            assertTrue(
                "IME lift must rise monotonically without downward bounce: ${outputs[i - 1]} -> ${outputs[i]} at index $i",
                outputs[i] >= outputs[i - 1],
            )
        }
        assertEquals(listOf(0, 180, 360, 520, 520, 520, 640, 760, 820), outputs)
    }

    @Test
    fun respondsImmediatelyWhenImeDismissesAfterSettlingOpen() {
        val stabilizer = DockImeLiftStabilizer()
        assertEquals(0, stabilizer.stabilize(0, isSearchActive = true, focusRequestToken = 1, nowUptimeMs = 0L))
        assertEquals(400, stabilizer.stabilize(400, isSearchActive = true, focusRequestToken = 1, nowUptimeMs = 16L))
        assertEquals(800, stabilizer.stabilize(800, isSearchActive = true, focusRequestToken = 1, nowUptimeMs = 32L))
        // Hold steady past settle threshold (>= 120ms)
        assertEquals(800, stabilizer.stabilize(800, isSearchActive = true, focusRequestToken = 1, nowUptimeMs = 180L))

        // First frame of genuine keyboard dismissal tracks downward immediately
        assertEquals(620, stabilizer.stabilize(620, isSearchActive = true, focusRequestToken = 1, nowUptimeMs = 200L))
        assertEquals(300, stabilizer.stabilize(300, isSearchActive = true, focusRequestToken = 1, nowUptimeMs = 216L))
        assertEquals(0, stabilizer.stabilize(0, isSearchActive = true, focusRequestToken = 1, nowUptimeMs = 232L))
    }

    @Test
    fun resetsImmediatelyToZeroWhenSearchInputExits() {
        val stabilizer = DockImeLiftStabilizer()
        assertEquals(700, stabilizer.stabilize(700, isSearchActive = true, focusRequestToken = 1, nowUptimeMs = 16L))
        assertEquals(0, stabilizer.stabilize(700, isSearchActive = false, focusRequestToken = 1, nowUptimeMs = 32L))
        assertEquals(0, stabilizer.currentLiftPx)
    }

    @Test
    fun allowsGenuineCancellationDuringRiseAfterThreeConsecutiveDrops() {
        val stabilizer = DockImeLiftStabilizer()
        assertEquals(500, stabilizer.stabilize(500, isSearchActive = true, focusRequestToken = 1, nowUptimeMs = 16L))
        // 1st and 2nd drops held
        assertEquals(500, stabilizer.stabilize(420, isSearchActive = true, focusRequestToken = 1, nowUptimeMs = 32L))
        assertEquals(500, stabilizer.stabilize(300, isSearchActive = true, focusRequestToken = 1, nowUptimeMs = 48L))
        // 3rd consecutive drop commits to closing
        assertEquals(180, stabilizer.stabilize(180, isSearchActive = true, focusRequestToken = 1, nowUptimeMs = 64L))
        assertEquals(0, stabilizer.stabilize(0, isSearchActive = true, focusRequestToken = 1, nowUptimeMs = 80L))
    }
}
