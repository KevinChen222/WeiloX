package com.amplayer.navidrome.debug

import org.junit.Assert.assertEquals
import org.junit.Test

class PerfHudAccumulatorTest {

    @Test
    fun `tracks 120Hz slow frame budget and jank rates accurately`() {
        val acc = LockFreeFrameAccumulator()

        acc.record(durationUiNanos = 4_000_000L, isJank = false)
        acc.record(durationUiNanos = 8_333_333L, isJank = false) // exactly on budget -> not slow
        acc.record(durationUiNanos = 10_500_000L, isJank = false) // > 8.33ms -> slow120
        acc.record(durationUiNanos = 18_000_000L, isJank = true) // > 8.33ms & jank

        val sample = acc.snapshotAndResetWindowMax()
        assertEquals(4, sample.totalFrames)
        assertEquals(25f, sample.jankPercent, 0.01f)
        assertEquals(50f, sample.slow120Percent, 0.01f)
        assertEquals(18f, sample.lastFrameMs, 0.01f)
        assertEquals(18f, sample.maxWindowFrameMs, 0.01f)

        // Window max resets after snapshot
        val next = acc.snapshotAndResetWindowMax()
        assertEquals(0f, next.maxWindowFrameMs, 0.001f)

        acc.resetAll()
        val cleared = acc.snapshotAndResetWindowMax()
        assertEquals(0, cleared.totalFrames)
        assertEquals(0f, cleared.jankPercent, 0.001f)
    }
}
