package com.amplayer.navidrome.core.designsystem.cover

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DsdCoverCacheAndValidationTest {

    @Test
    fun `validateLocalArtworkPayload enforces byteLimit and image bounds validity even at ORIGINAL tier`() {
        val validBytes = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(),
            0x00, 0x10, 0x4A, 0x46, 0x49, 0x46, 0x00, 0x01,
        )
        val corruptBytes = "CORRUPTED_EMBEDDED_DSD_COVER".toByteArray(Charsets.US_ASCII)

        // Valid image within limit passes
        val accepted = SubsonicCoverFetcher.validateLocalArtworkPayload(
            rawBytes = validBytes,
            byteLimit = 64,
            boundsDecoder = { 1000 to 1000 },
        )
        assertArrayEquals(validBytes, accepted)

        // Oversized image rejected without poisoning cache
        assertNull(
            SubsonicCoverFetcher.validateLocalArtworkPayload(
                rawBytes = ByteArray(128) { 0x42 },
                byteLimit = 64,
                boundsDecoder = { 1000 to 1000 },
            ),
        )

        // Corrupted image returning invalid/zero bounds rejected so fallback cover or placeholder triggers
        assertNull(
            SubsonicCoverFetcher.validateLocalArtworkPayload(
                rawBytes = corruptBytes,
                byteLimit = SubsonicCoverFetcher.MAX_LOCAL_ARTWORK_BYTES,
                boundsDecoder = { null },
            ),
        )
        assertNull(
            SubsonicCoverFetcher.validateLocalArtworkPayload(
                rawBytes = corruptBytes,
                byteLimit = SubsonicCoverFetcher.MAX_LOCAL_ARTWORK_BYTES,
                boundsDecoder = { 0 to 0 },
            ),
        )
        assertNull(
            SubsonicCoverFetcher.validateLocalArtworkPayload(
                rawBytes = ByteArray(0),
                byteLimit = 1024,
                boundsDecoder = { 100 to 100 },
            ),
        )

        assertTrue(SubsonicCoverFetcher.hasRecognizedEmbeddedArtworkHeader(validBytes))
        assertFalse(SubsonicCoverFetcher.hasRecognizedEmbeddedArtworkHeader(corruptBytes))
    }

    @Test
    fun `local DSD cover cache key invalidates on rescan lastModifiedMs change and isolates rapid track switches`() {
        val localServer = ServerId("local:hifi")
        val dsdTrackA1 = Song(
            id = "dsd-track-a",
            serverId = localServer,
            title = "Track A",
            displayArtist = "Artist",
            suffix = "dsf",
            coverArtId = "local-art:audio:file:///music/A.dsf",
            createdAtEpochMs = 1_700_000_001_000L,
        )
        val dsdTrackA2Edited = dsdTrackA1.copy(createdAtEpochMs = 1_700_000_999_000L)
        val dsdTrackB = Song(
            id = "dsd-track-b",
            serverId = localServer,
            title = "Track B",
            displayArtist = "Artist",
            suffix = "dff",
            coverArtId = "local-art:audio:file:///music/B.dff",
            createdAtEpochMs = 1_700_000_001_000L,
        )

        val reqA1 = checkNotNull(SubsonicCoverRequest.from(dsdTrackA1, CoverArtTier.ORIGINAL))
        val reqA2 = checkNotNull(SubsonicCoverRequest.from(dsdTrackA2Edited, CoverArtTier.ORIGINAL))
        val reqB = checkNotNull(SubsonicCoverRequest.from(dsdTrackB, CoverArtTier.ORIGINAL))

        // Rescanning modified DSD file automatically invalidates memory & disk cache key without clearing library
        assertNotEquals(reqA1.stableCacheKey, reqA2.stableCacheKey)
        assertNotEquals(reqA1.artworkIdentityKey, reqA2.artworkIdentityKey)
        assertTrue(reqA1.stableCacheKey.contains("@m1700000001000:original"))
        assertTrue(reqA2.stableCacheKey.contains("@m1700000999000:original"))

        // Cross-tier preview keys preserve the same local revision stamp
        val reqA2Grid = checkNotNull(SubsonicCoverRequest.from(dsdTrackA2Edited, CoverArtTier.GRID_400))
        assertEquals(reqA2.artworkIdentityKey, reqA2Grid.artworkIdentityKey)
        assertTrue(reqA2Grid.stableCacheKey in reqA2.candidateHeroPreviewCacheKeys())

        // Rapid track switching never cross-contaminates distinct DSD files
        assertNotEquals(reqA1.stableCacheKey, reqB.stableCacheKey)
        assertNotEquals(reqA1.artworkIdentityKey, reqB.artworkIdentityKey)

        // Local album revision invalidation works identically
        val album1 = Album(
            id = "alb-dsd",
            serverId = localServer,
            title = "SACD",
            displayArtist = "Artist",
            coverArtId = "local-art:audio:file:///music/A.dsf",
            createdAtEpochMs = 1_700_000_001_000L,
        )
        val album2 = album1.copy(createdAtEpochMs = 1_700_000_999_000L)
        assertNotEquals(
            SubsonicCoverRequest.from(album1, CoverArtTier.GRID_400)?.stableCacheKey,
            SubsonicCoverRequest.from(album2, CoverArtTier.GRID_400)?.stableCacheKey,
        )

        // Disk cache metadata freshness check
        assertFalse(SubsonicCoverFetcher.isLocalStampStale("1000:4096", "1000:4096"))
        assertTrue(SubsonicCoverFetcher.isLocalStampStale("1000:4096", "2000:4096"))
        assertTrue(SubsonicCoverFetcher.isLocalStampStale("1000:4096", "1000:8192"))
        assertFalse(SubsonicCoverFetcher.isLocalStampStale(null, "1000:4096"))
    }
}
