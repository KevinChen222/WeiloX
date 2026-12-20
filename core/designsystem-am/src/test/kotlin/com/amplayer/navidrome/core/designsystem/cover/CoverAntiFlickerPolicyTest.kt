package com.amplayer.navidrome.core.designsystem.cover

import coil3.decode.DataSource
import com.amplayer.navidrome.core.model.ServerId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoverAntiFlickerPolicyTest {

    @Test
    fun `artworkIdentityKey matches across all tiers and normalizes unsigned plugin CDN resize URLs`() {
        val subsonicServer = ServerId("srv-1")
        val thumb = SubsonicCoverRequest(subsonicServer, "al-42", CoverArtTier.THUMBNAIL_240)
        val grid = SubsonicCoverRequest(subsonicServer, "al-42", CoverArtTier.GRID_400)
        val detail = SubsonicCoverRequest(subsonicServer, "al-42", CoverArtTier.DETAIL_640)
        val original = SubsonicCoverRequest(subsonicServer, "al-42", CoverArtTier.ORIGINAL)

        assertEquals("cover:srv-1:al-42", thumb.artworkIdentityKey)
        assertEquals(thumb.artworkIdentityKey, grid.artworkIdentityKey)
        assertEquals(thumb.artworkIdentityKey, detail.artworkIdentityKey)
        assertEquals(thumb.artworkIdentityKey, original.artworkIdentityKey)
        assertNotEquals(
            thumb.artworkIdentityKey,
            SubsonicCoverRequest(subsonicServer, "al-99", CoverArtTier.THUMBNAIL_240).artworkIdentityKey,
        )

        val pluginServer = ServerId("plugin:demo")
        val pluginThumb = SubsonicCoverRequest(
            serverId = pluginServer,
            coverArtId = "http://cdn.example.com/art/cover.jpg?param=200y200",
            tier = CoverArtTier.THUMBNAIL_240,
        )
        val pluginDetail = SubsonicCoverRequest(
            serverId = pluginServer,
            coverArtId = "https://cdn.example.com/art/cover.jpg?param=600y600",
            tier = CoverArtTier.DETAIL_640,
        )
        assertEquals(pluginThumb.artworkIdentityKey, pluginDetail.artworkIdentityKey)
    }

    @Test
    fun `fallbackCacheTiers covers every display tier without duplicates or self-references`() {
        val srv = ServerId("srv-tier")

        assertEquals(
            listOf("cover:srv-tier:c1:640", "cover:srv-tier:c1:400", "cover:srv-tier:c1:240"),
            SubsonicCoverRequest(srv, "c1", CoverArtTier.ORIGINAL).candidateFallbackCacheKeys(),
        )
        assertEquals(
            listOf("cover:srv-tier:c1:original", "cover:srv-tier:c1:400", "cover:srv-tier:c1:240"),
            SubsonicCoverRequest(srv, "c1", CoverArtTier.DETAIL_640).candidateFallbackCacheKeys(),
        )
        assertEquals(
            listOf("cover:srv-tier:c1:640", "cover:srv-tier:c1:original", "cover:srv-tier:c1:240"),
            SubsonicCoverRequest(srv, "c1", CoverArtTier.GRID_400).candidateFallbackCacheKeys(),
        )
        assertEquals(
            listOf("cover:srv-tier:c1:400", "cover:srv-tier:c1:640", "cover:srv-tier:c1:original"),
            SubsonicCoverRequest(srv, "c1", CoverArtTier.THUMBNAIL_240).candidateFallbackCacheKeys(),
        )
        assertTrue(
            SubsonicCoverRequest(srv, "c1", CoverArtTier.AMBIENT_64).candidateFallbackCacheKeys().isEmpty(),
        )
    }

    @Test
    fun `resolvePreferredCoverMemoryCacheKey respects tier priority, area, empty extras tie-break, and skips recycled entries`() {
        data class Entry(
            val key: String,
            val exactExtras: Boolean,
            val area: Long,
        )

        val entries = listOf(
            Entry("cover:s1:a1:original", exactExtras = true, area = -1L), // recycled / unusable
            Entry("cover:s1:a1:640", exactExtras = false, area = 640L * 640L),
            Entry("cover:s1:a1:640", exactExtras = true, area = 640L * 640L),
            Entry("cover:s1:a1:640", exactExtras = false, area = 320L * 320L),
            Entry("cover:s1:a1:400", exactExtras = true, area = 400L * 400L),
        )

        val matched = resolvePreferredCoverMemoryCacheKey(
            candidateKeys = listOf("cover:s1:a1:original", "cover:s1:a1:640", "cover:s1:a1:400"),
            availableKeys = entries,
            keyNameOf = { it.key },
            isExactEmptyExtras = { it.exactExtras },
            pixelAreaOf = { it.area },
        )
        assertEquals("cover:s1:a1:640", matched?.key)
        assertEquals(true, matched?.exactExtras)
        assertEquals(640L * 640L, matched?.area)

        val fallbackToGrid = resolvePreferredCoverMemoryCacheKey(
            candidateKeys = listOf("", "cover:s1:a1:original", "cover:s1:a1:400"),
            availableKeys = entries,
            keyNameOf = { it.key },
            isExactEmptyExtras = { it.exactExtras },
            pixelAreaOf = { it.area },
        )
        assertEquals("cover:s1:a1:400", fallbackToGrid?.key)

        val missing = resolvePreferredCoverMemoryCacheKey(
            candidateKeys = listOf("cover:s1:missing:640"),
            availableKeys = entries,
            keyNameOf = { it.key },
            isExactEmptyExtras = { it.exactExtras },
            pixelAreaOf = { it.area },
        )
        assertNull(missing)
    }

    @Test
    fun `shouldUseCoverCrossfade fades strictly for cold network hits and snaps memory and disk hits`() {
        assertTrue(shouldUseCoverCrossfade(isSuccess = true, dataSource = DataSource.NETWORK, durationMillis = 140))
        assertFalse(shouldUseCoverCrossfade(isSuccess = true, dataSource = DataSource.MEMORY_CACHE, durationMillis = 140))
        assertFalse(shouldUseCoverCrossfade(isSuccess = true, dataSource = DataSource.MEMORY, durationMillis = 140))
        assertFalse(shouldUseCoverCrossfade(isSuccess = true, dataSource = DataSource.DISK, durationMillis = 140))
        assertFalse(shouldUseCoverCrossfade(isSuccess = true, dataSource = DataSource.NETWORK, durationMillis = 0))
        assertFalse(shouldUseCoverCrossfade(isSuccess = false, dataSource = DataSource.NETWORK, durationMillis = 140))
        assertFalse(shouldUseCoverCrossfade(isSuccess = true, dataSource = null, durationMillis = 140))
    }

    @Test
    fun `shouldRetainPreviousCoverPainter keeps same-cover tier upgrades and gates cross-cover retention`() {
        // Same artwork upgrading from thumbnail to detail always retains
        assertTrue(
            shouldRetainPreviousCoverPainter(
                previousArtworkIdentity = "cover:srv-1:art-a",
                currentArtworkIdentity = "cover:srv-1:art-a",
                retainAcrossDifferentArtwork = false,
            ),
        )
        // Recycled list row switching to a different artwork must NOT retain stale cover
        assertFalse(
            shouldRetainPreviousCoverPainter(
                previousArtworkIdentity = "cover:srv-1:art-a",
                currentArtworkIdentity = "cover:srv-1:art-b",
                retainAcrossDifferentArtwork = false,
            ),
        )
        // Detail hero surface refining coverArtId retains old cover until new cover finishes loading
        assertTrue(
            shouldRetainPreviousCoverPainter(
                previousArtworkIdentity = "cover:srv-1:art-a",
                currentArtworkIdentity = "cover:srv-1:art-b",
                retainAcrossDifferentArtwork = true,
            ),
        )
        // Missing identities never retain
        assertFalse(
            shouldRetainPreviousCoverPainter(
                previousArtworkIdentity = null,
                currentArtworkIdentity = "cover:srv-1:art-b",
                retainAcrossDifferentArtwork = true,
            ),
        )
        assertFalse(
            shouldRetainPreviousCoverPainter(
                previousArtworkIdentity = "cover:srv-1:art-a",
                currentArtworkIdentity = "   ",
                retainAcrossDifferentArtwork = true,
            ),
        )
    }

    @Test
    fun `shouldStartCoverAsyncLoad skips exact cache hits, defers cold loads during transitions, and latches across close`() {
        // No request or exact memory cache hit never mounts AsyncImage
        assertFalse(
            shouldStartCoverAsyncLoad(
                hasRequest = false,
                hasExactMemoryCacheHit = false,
                deferColdLoad = false,
                alreadyInitiatedLoad = false,
            ),
        )
        assertFalse(
            shouldStartCoverAsyncLoad(
                hasRequest = true,
                hasExactMemoryCacheHit = true,
                deferColdLoad = false,
                alreadyInitiatedLoad = false,
            ),
        )
        // Cold load defers while transition is active (sync fallback stays visible underneath)
        assertFalse(
            shouldStartCoverAsyncLoad(
                hasRequest = true,
                hasExactMemoryCacheHit = false,
                deferColdLoad = true,
                alreadyInitiatedLoad = false,
            ),
        )
        // Starts immediately when settled
        assertTrue(
            shouldStartCoverAsyncLoad(
                hasRequest = true,
                hasExactMemoryCacheHit = false,
                deferColdLoad = false,
                alreadyInitiatedLoad = false,
            ),
        )
        // Stays latched during outgoing close transition (`deferColdLoad: false -> true`)
        assertTrue(
            shouldStartCoverAsyncLoad(
                hasRequest = true,
                hasExactMemoryCacheHit = false,
                deferColdLoad = true,
                alreadyInitiatedLoad = true,
            ),
        )
    }
}
