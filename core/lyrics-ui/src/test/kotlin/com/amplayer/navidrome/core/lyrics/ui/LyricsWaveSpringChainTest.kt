package com.amplayer.navidrome.core.lyrics.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsWaveSpringChainTest {

    @Test
    fun forwardAutoAdvanceInitializesCounterOffsetAndStaggeredWaveDelays() {
        val chain = LyricsWaveSpringChain()

        chain.onScrollShift(
            deltaPx = 120f,
            focusStartIndex = 5,
            focusEndIndex = 5,
            isAutoAdvance = true,
            stiffness = 185f,
        )

        assertTrue(chain.isActive)
        // Every tracked row receives the exact +120px counter-offset (0 visual jump at t0)
        assertEquals(120f, chain.offsetForRow(3), 0.01f)
        assertEquals(120f, chain.offsetForRow(4), 0.01f)
        assertEquals(120f, chain.offsetForRow(5), 0.01f)
        assertEquals(120f, chain.offsetForRow(6), 0.01f)
        assertEquals(120f, chain.offsetForRow(13), 0.01f)

        // Exact +50ms per-row stagger capped at 400ms
        assertEquals(0L, chain.delayRemainingMsForRow(4))
        assertEquals(50L, chain.delayRemainingMsForRow(5))
        assertEquals(100L, chain.delayRemainingMsForRow(6))
        assertEquals(400L, chain.delayRemainingMsForRow(12))
        assertEquals(400L, chain.delayRemainingMsForRow(13))
    }

    @Test
    fun advanceStartsExitingRowImmediatelyAndSettlesEntireWaveCleanly() {
        val chain = LyricsWaveSpringChain()
        chain.onScrollShift(
            deltaPx = 100f,
            focusStartIndex = 5,
            focusEndIndex = 5,
            isAutoAdvance = true,
            stiffness = 165f,
        )

        // After 32ms: d=-1 (row 4, 0ms delay) already traveled toward 0; d=0 (row 5, 50ms delay)
        // and d=+2 (row 7, 150ms delay) stay cleanly anchored at +100px.
        repeat(4) {
            chain.advance(0.008f)
        }
        assertTrue(chain.offsetForRow(4) < 98f)
        assertEquals(100f, chain.offsetForRow(5), 0.01f)
        assertEquals(100f, chain.offsetForRow(7), 0.01f)

        // After 100ms total: row 5 (50ms delay) is gliding, row 7 (150ms delay) still waiting 50ms.
        repeat(9) {
            chain.advance(0.008f)
        }
        assertTrue(chain.offsetForRow(5) < 95f)
        assertEquals(100f, chain.offsetForRow(7), 0.01f)

        // Advance until fully settled (~1.2s of 120Hz frames)
        var frames = 0
        while (chain.isActive && frames < 240) {
            chain.advance(1f / 120f)
            frames++
        }

        assertFalse(chain.isActive)
        assertEquals(0f, chain.offsetForRow(4), 0.001f)
        assertEquals(0f, chain.offsetForRow(5), 0.001f)
        assertEquals(0f, chain.offsetForRow(7), 0.001f)
        assertEquals(0f, chain.offsetForRow(13), 0.001f)
    }

    @Test
    fun rapidConsecutiveShiftAccumulatesOffsetWithoutVisualSnapOrStall() {
        val chain = LyricsWaveSpringChain()
        chain.onScrollShift(
            deltaPx = 90f,
            focusStartIndex = 4,
            focusEndIndex = 4,
            isAutoAdvance = true,
            stiffness = 220f,
        )

        // Advance 64ms so row 4 (50ms delay) has started moving
        repeat(8) {
            chain.advance(0.008f)
        }
        val row4BeforeSecondShift = chain.offsetForRow(4)
        val row6BeforeSecondShift = chain.offsetForRow(6) // 150ms delay, still at 90f

        assertTrue(row4BeforeSecondShift < 90f)
        assertEquals(90f, row6BeforeSecondShift, 0.01f)

        // Second consecutive advance shifts layout by another 80px (focus moves to row 5)
        chain.onScrollShift(
            deltaPx = 80f,
            focusStartIndex = 5,
            focusEndIndex = 5,
            isAutoAdvance = true,
            stiffness = 235f,
        )

        // Visual offsets add +80px continuously
        assertEquals(row4BeforeSecondShift + 80f, chain.offsetForRow(4), 0.01f)
        assertEquals(row6BeforeSecondShift + 80f, chain.offsetForRow(6), 0.01f)
        // Row 4 was already gliding so its remaining delay stays 0ms (no mid-air freeze)
        assertEquals(0L, chain.delayRemainingMsForRow(4))

        // Eventually settles cleanly back to 0
        var frames = 0
        while (chain.isActive && frames < 240) {
            chain.advance(1f / 120f)
            frames++
        }
        assertFalse(chain.isActive)
        assertEquals(0f, chain.offsetForRow(4), 0.001f)
        assertEquals(0f, chain.offsetForRow(6), 0.001f)
    }

    @Test
    fun resetAndNonAutoAdvanceRespectImmediateCancellationAndZeroDelay() {
        val chain = LyricsWaveSpringChain()

        chain.onScrollShift(
            deltaPx = -100f,
            focusStartIndex = 8,
            focusEndIndex = 8,
            isAutoAdvance = false,
        )
        assertTrue(chain.isActive)
        assertEquals(-100f, chain.offsetForRow(8), 0.01f)
        assertEquals(0L, chain.delayRemainingMsForRow(8))
        assertEquals(0L, chain.delayRemainingMsForRow(11))

        chain.reset()
        assertFalse(chain.isActive)
        assertEquals(0f, chain.offsetForRow(8), 0.001f)
        assertEquals(0f, chain.offsetForRow(11), 0.001f)
    }
}
