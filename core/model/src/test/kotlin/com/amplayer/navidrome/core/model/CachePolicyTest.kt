package com.amplayer.navidrome.core.model

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CachePolicyTest {

    @After
    fun resetRuntimePolicy() {
        CacheRuntimePolicy.refreshPreset = CacheRefreshPreset.STANDARD
        CacheRuntimePolicy.otherCacheLimitMb = OtherCacheQuotaAllocation.DEFAULT_LIMIT_MB
    }

    @Test
    fun `CacheRefreshPreset parses names case-insensitively and defaults to STANDARD`() {
        assertEquals(CacheRefreshPreset.FAST, CacheRefreshPreset.fromNameOrDefault("fast"))
        assertEquals(CacheRefreshPreset.STANDARD, CacheRefreshPreset.fromNameOrDefault(" STANDARD "))
        assertEquals(CacheRefreshPreset.DATA_SAVER, CacheRefreshPreset.fromNameOrDefault("DATA_SAVER"))
        assertEquals(CacheRefreshPreset.STANDARD, CacheRefreshPreset.fromNameOrDefault("unknown"))
        assertEquals(CacheRefreshPreset.STANDARD, CacheRefreshPreset.fromNameOrDefault(null))
    }

    @Test
    fun `CacheCompleteness distinguishes authoritative snapshots from partial or unknown rows`() {
        assertTrue(CacheCompleteness.FULL.isAuthoritative)
        assertTrue(CacheCompleteness.EMPTY_CONFIRMED.isAuthoritative)
        assertFalse(CacheCompleteness.UNKNOWN.isAuthoritative)
        assertFalse(CacheCompleteness.PARTIAL.isAuthoritative)
        assertEquals(CacheCompleteness.FULL, CacheCompleteness.fromNameOrDefault("full"))
        assertEquals(CacheCompleteness.UNKNOWN, CacheCompleteness.fromNameOrDefault("invalid"))
    }

    @Test
    fun `CacheResourceKind TTLs are monotonic across presets and format cleanly`() {
        for (kind in CacheResourceKind.entries) {
            val fast = kind.ttlMs(CacheRefreshPreset.FAST)
            val standard = kind.ttlMs(CacheRefreshPreset.STANDARD)
            val saver = kind.ttlMs(CacheRefreshPreset.DATA_SAVER)
            assertTrue("Expected positive TTL for $kind", fast > 0L)
            assertTrue("Expected FAST <= STANDARD for $kind", fast <= standard)
            assertTrue("Expected STANDARD <= DATA_SAVER for $kind", standard <= saver)
        }
        assertEquals("30 min", CacheResourceKind.HOME_DYNAMIC_FEED.formattedTtl(CacheRefreshPreset.STANDARD))
        assertEquals("1 h", CacheResourceKind.FAVORITES_AND_PLAYLISTS.formattedTtl(CacheRefreshPreset.STANDARD))
        assertEquals("24 h", CacheResourceKind.ARTIST_ALBUMS.formattedTtl(CacheRefreshPreset.STANDARD))
        assertEquals("3 d", CacheResourceKind.ALBUM_TRACKS.formattedTtl(CacheRefreshPreset.STANDARD))
        assertEquals("30 d", CacheResourceKind.REMOTE_ARTWORK.formattedTtl(CacheRefreshPreset.STANDARD))
        assertEquals("Immediate", formatCacheTtlDuration(0L))
        assertEquals("1 s", formatCacheTtlDuration(500L))

        val visible = CacheResourceKind.settingsVisibleKinds
        assertFalse(CacheResourceKind.REMOTE_TRACK_PROBE_UNSUPPORTED in visible)
        assertFalse(CacheResourceKind.SERVER_CAPABILITIES in visible)
        assertTrue(CacheResourceKind.HOME_DYNAMIC_FEED in visible)
        assertTrue(CacheResourceKind.REMOTE_ARTWORK in visible)
        assertTrue(CacheResourceKind.REMOTE_LYRICS in visible)
    }

    @Test
    fun `isCacheTimestampFresh enforces TTL boundaries and rejects clock rollback`() {
        val validatedAt = 100_000L
        val ttl = 60_000L
        assertTrue(isCacheTimestampFresh(validatedAt, validatedAt, ttl))
        assertTrue(isCacheTimestampFresh(validatedAt, validatedAt + ttl - 1L, ttl))
        assertFalse(isCacheTimestampFresh(validatedAt, validatedAt + ttl, ttl))
        assertFalse(isCacheTimestampFresh(validatedAt, validatedAt - 1L, ttl))
        assertFalse(isCacheTimestampFresh(0L, 1_000L, ttl))
        assertFalse(isCacheTimestampFresh(-10L, 1_000L, ttl))
        assertFalse(isCacheTimestampFresh(validatedAt, validatedAt, 0L))
    }

    @Test
    fun `OtherCacheQuotaAllocation clamps limit and splits buckets with 85-10-2-3 shares`() {
        val minAlloc = OtherCacheQuotaAllocation.forLimitMb(16)
        assertEquals(64L * OtherCacheQuotaAllocation.BYTES_PER_MB, minAlloc.totalLimitBytes)
        assertEquals(16L * OtherCacheQuotaAllocation.BYTES_PER_MB, minAlloc.localPreviewBytes)

        val maxAlloc = OtherCacheQuotaAllocation.forLimitMb(4096)
        assertEquals(2048L * OtherCacheQuotaAllocation.BYTES_PER_MB, maxAlloc.totalLimitBytes)
        assertEquals(128L * OtherCacheQuotaAllocation.BYTES_PER_MB, maxAlloc.localPreviewBytes)

        val std = OtherCacheQuotaAllocation.forLimitMb(256)
        val total = 256L * OtherCacheQuotaAllocation.BYTES_PER_MB
        assertEquals(total, std.totalLimitBytes)
        assertEquals((total * 85L) / 100L, std.remoteArtworkBytes)
        assertEquals((total * 10L) / 100L, std.lyricsBytes)
        assertEquals((total * 2L) / 100L, std.metadataBytes)
        assertEquals(total - std.remoteArtworkBytes - std.lyricsBytes - std.metadataBytes, std.probeBytes)
        assertEquals(total, std.remoteArtworkBytes + std.metadataBytes + std.lyricsBytes + std.probeBytes)

        val breakdown = OtherCacheUsageBreakdown(
            remoteArtworkBytes = 100L,
            metadataBytes = 200L,
            lyricsBytes = 300L,
            probeBytes = 400L,
            localPreviewBytes = 999L,
        )
        assertEquals(1_000L, breakdown.totalOtherCacheBytes)
    }

    @Test
    fun `CacheRuntimePolicy reflects active preset and quota changes dynamically`() {
        CacheRuntimePolicy.refreshPreset = CacheRefreshPreset.FAST
        assertEquals(15 * 60_000L, CacheRuntimePolicy.ttlMs(CacheResourceKind.HOME_DYNAMIC_FEED))

        CacheRuntimePolicy.refreshPreset = CacheRefreshPreset.DATA_SAVER
        assertEquals(2 * 60 * 60_000L, CacheRuntimePolicy.ttlMs(CacheResourceKind.HOME_DYNAMIC_FEED))

        CacheRuntimePolicy.otherCacheLimitMb = 512
        assertEquals(512L * OtherCacheQuotaAllocation.BYTES_PER_MB, CacheRuntimePolicy.quotaAllocation().totalLimitBytes)
    }
}
