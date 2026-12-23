package com.amplayer.navidrome.core.subsonic.diagnostics

import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class CoverCacheDiagnosticsHookTest {

    @Before
    fun setUp() {
        DiagnosticsGate.reset()
        CoverCacheDiagnosticsHook.reset()
    }

    @After
    fun tearDown() {
        DiagnosticsGate.reset()
        CoverCacheDiagnosticsHook.reset()
    }

    @Test
    fun `recording is a complete no-op when gate is disabled or unrelated bit is enabled`() {
        CoverCacheDiagnosticsHook.recordCacheOutcome(
            tier = CoverCacheDiagnosticsHook.TIER_GRID_400,
            cacheHit = CoverCacheDiagnosticsHook.CACHE_HIT_MEMORY_EXACT,
            decodeMs = 12L,
            coverKey = "cover:s1:c1:400",
            nowMonoNanos = 100L,
        )
        CoverCacheDiagnosticsHook.recordDecodeTiming(
            tier = CoverCacheDiagnosticsHook.TIER_DETAIL_640,
            decodeMs = 24L,
            nowMonoNanos = 200L,
        )
        CoverCacheDiagnosticsHook.recordFirstPainted(
            firstPaintedMs = 30L,
            tier = CoverCacheDiagnosticsHook.TIER_DETAIL_640,
            nowMonoNanos = 300L,
        )

        DiagnosticsGate.enable(DiagnosticsGate.BIT_ARTWORK_FLUID or DiagnosticsGate.BIT_PLAYBACK)
        CoverCacheDiagnosticsHook.recordCacheOutcome(
            tier = CoverCacheDiagnosticsHook.TIER_ORIGINAL,
            cacheHit = CoverCacheDiagnosticsHook.CACHE_HIT_NETWORK,
            decodeMs = 55L,
            coverKey = "cover:s1:c2:original",
            nowMonoNanos = 400L,
        )

        val snap = CoverCacheDiagnosticsHook.snapshot()
        assertEquals(0L, snap.requestGen)
        assertEquals(CoverCacheDiagnosticsHook.TIER_UNKNOWN, snap.tier)
        assertEquals(CoverCacheDiagnosticsHook.CACHE_HIT_NONE, snap.cacheHit)
        assertEquals(-1L, snap.decodeMs)
        assertEquals(-1L, snap.firstPaintedMs)
        assertEquals(0L, snap.hitCount)
        assertEquals(0L, snap.missCount)
        assertNull(snap.lastCoverKey)
        assertEquals(0L, snap.updatedMonoNanos)
    }

    @Test
    fun `captures cache hits misses decode and firstPainted metrics when BIT_ARTWORK_COVER is enabled`() {
        DiagnosticsGate.enable(DiagnosticsGate.BIT_ARTWORK_COVER)

        CoverCacheDiagnosticsHook.recordCacheOutcome(
            tier = CoverCacheDiagnosticsHook.tierForSizePx(400),
            cacheHit = CoverCacheDiagnosticsHook.CACHE_HIT_MEMORY_EXACT,
            decodeMs = 4L,
            coverKey = "cover:s1:a1:400",
            nowMonoNanos = 1_000L,
        )
        CoverCacheDiagnosticsHook.recordCacheOutcome(
            tier = CoverCacheDiagnosticsHook.tierForSizePx(640),
            cacheHit = CoverCacheDiagnosticsHook.CACHE_HIT_MEMORY_FALLBACK,
            coverKey = "cover:s1:a1:640",
            nowMonoNanos = 2_000L,
        )
        CoverCacheDiagnosticsHook.recordCacheOutcome(
            tier = CoverCacheDiagnosticsHook.tierForSizePx(240),
            cacheHit = CoverCacheDiagnosticsHook.CACHE_HIT_DISK,
            coverKey = "cover:s1:a2:240",
            nowMonoNanos = 3_000L,
        )
        CoverCacheDiagnosticsHook.recordCacheOutcome(
            tier = CoverCacheDiagnosticsHook.tierForSizePx(null),
            cacheHit = CoverCacheDiagnosticsHook.CACHE_HIT_NETWORK,
            decodeMs = 48L,
            coverKey = "cover:s1:a3:original",
            nowMonoNanos = 4_000L,
        )
        CoverCacheDiagnosticsHook.recordFirstPainted(
            firstPaintedMs = 62L,
            tier = CoverCacheDiagnosticsHook.TIER_ORIGINAL,
            coverKey = "cover:s1:a3:original",
            nowMonoNanos = 5_000L,
        )

        val snap = CoverCacheDiagnosticsHook.snapshot()
        assertEquals(4L, snap.requestGen)
        assertEquals(CoverCacheDiagnosticsHook.TIER_ORIGINAL, snap.tier)
        assertEquals(CoverCacheDiagnosticsHook.CACHE_HIT_NETWORK, snap.cacheHit)
        assertEquals(48L, snap.decodeMs)
        assertEquals(62L, snap.firstPaintedMs)
        assertEquals(3L, snap.hitCount)
        assertEquals(1L, snap.missCount)
        assertEquals("cover:s1:a3:original", snap.lastCoverKey)
        assertEquals(5_000L, snap.updatedMonoNanos)

        CoverCacheDiagnosticsHook.reset()
        val cleared = CoverCacheDiagnosticsHook.snapshot()
        assertEquals(0L, cleared.requestGen)
        assertEquals(0L, cleared.hitCount)
        assertEquals(0L, cleared.missCount)
        assertEquals(-1L, cleared.firstPaintedMs)
    }
}
