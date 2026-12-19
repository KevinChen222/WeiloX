package com.amplayer.navidrome.core.designsystem.cover

import coil3.size.Size
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubsonicCoverKeyerTest {

    @Test
    fun `cacheKey format is deterministic regardless of dynamic auth salt or token`() {
        val server = ServerId("srv-nas-1")
        val first = SubsonicCoverRequest(serverId = server, coverArtId = "al-1001", tier = CoverArtTier.GRID_400)
        val second = SubsonicCoverRequest(serverId = server, coverArtId = "al-1001", tier = CoverArtTier.GRID_400)

        val firstKey = SubsonicCoverKeyer.cacheKey(first)
        val secondKey = SubsonicCoverKeyer.cacheKey(second)

        assertEquals("cover:srv-nas-1:al-1001:400", firstKey)
        assertEquals(firstKey, secondKey)
        assertEquals(firstKey, first.stableCacheKey)
        assertFalse(firstKey.contains("salt"))
        assertFalse(firstKey.contains("token"))
        assertFalse(firstKey.contains("apiKey"))
    }

    @Test
    fun `typed requests carry catalogue metadata independently of the image key`() {
        val server = ServerId("library")
        val tier = CoverArtTier.GRID_400
        val album = Album("record", server, "Live", displayArtist = "Band", coverArtId = "opaque-art")
        val song = Song("track", server, "Track", albumId = album.id, albumTitle = album.title,
            displayArtist = "Soloist", displayAlbumArtist = "Band", coverArtId = "mf-track")
        val request = requireNotNull(SubsonicCoverRequest.from(song, tier))
        assertEquals(SubsonicCoverRequest.from(album, tier)?.album, request.album)
        assertEquals("cover:library:mf-track:400", request.stableCacheKey)
        assertNull(SubsonicCoverRequest.from(song.copy(coverArtId = " "), tier))
        assertNull(SubsonicCoverRequest.from(song.copy(serverId = ServerId("local:folder")), tier)?.album)
    }

    @Test
    fun `playlist cover helper defaults to GRID_400 and rejects blank or missing coverArtId`() {
        val server = ServerId("srv-pl")
        val playlist = Playlist(
            id = "pl-1",
            serverId = server,
            name = "Late Night Mix",
            coverArtId = "pl-cov-1",
        )

        val defaultReq = requireNotNull(SubsonicCoverRequest.from(playlist))
        assertEquals(server, defaultReq.serverId)
        assertEquals("pl-cov-1", defaultReq.coverArtId)
        assertEquals(CoverArtTier.GRID_400, defaultReq.tier)
        assertNull(defaultReq.album)
        assertEquals("cover:srv-pl:pl-cov-1:400", defaultReq.stableCacheKey)

        val detailReq = requireNotNull(SubsonicCoverRequest.from(playlist, CoverArtTier.DETAIL_640))
        assertEquals(CoverArtTier.DETAIL_640, detailReq.tier)
        assertEquals("cover:srv-pl:pl-cov-1:640", detailReq.stableCacheKey)

        assertNull(SubsonicCoverRequest.from(playlist.copy(coverArtId = null)))
        assertNull(SubsonicCoverRequest.from(playlist.copy(coverArtId = "   ")))
    }

    @Test
    fun `cacheKey isolates serverId, coverArtId, and size tier`() {
        val srvA = ServerId("srv-a")
        val srvB = ServerId("srv-b")

        val keyA240 = SubsonicCoverKeyer.cacheKey(SubsonicCoverRequest(srvA, "al-1", CoverArtTier.THUMBNAIL_240))
        val keyA400 = SubsonicCoverKeyer.cacheKey(SubsonicCoverRequest(srvA, "al-1", CoverArtTier.GRID_400))
        val keyA640 = SubsonicCoverKeyer.cacheKey(SubsonicCoverRequest(srvA, "al-1", CoverArtTier.DETAIL_640))
        val keyA64 = SubsonicCoverKeyer.cacheKey(SubsonicCoverRequest(srvA, "al-1", CoverArtTier.AMBIENT_64))
        val keyB400 = SubsonicCoverKeyer.cacheKey(SubsonicCoverRequest(srvB, "al-1", CoverArtTier.GRID_400))
        val keyOtherArt = SubsonicCoverKeyer.cacheKey(SubsonicCoverRequest(srvA, "al-2", CoverArtTier.GRID_400))

        assertEquals("cover:srv-a:al-1:240", keyA240)
        assertEquals("cover:srv-a:al-1:400", keyA400)
        assertEquals("cover:srv-a:al-1:640", keyA640)
        assertEquals("cover:srv-a:al-1:64", keyA64)
        assertNotEquals(keyA400, keyB400)
        assertNotEquals(keyA400, keyOtherArt)
        assertNotEquals(keyA240, keyA400)
        assertNotEquals(keyA400, keyA640)
        assertNotEquals(keyA640, keyA64)
    }

    @Test
    fun `original hero uses source dimensions and a distinct cache identity`() {
        val request = SubsonicCoverRequest(ServerId("library"), "cover", CoverArtTier.ORIGINAL)
        assertEquals(Size.ORIGINAL, request.tier.decodeSize)
        assertEquals(3072, request.tier.sizePx)
        assertTrue(request.tier.allowHardware)
        for (preview in CoverArtTier.entries.filterNot { it == CoverArtTier.ORIGINAL }) {
            assertEquals(Size(preview.sizePx, preview.sizePx), preview.decodeSize)
            assertNotEquals(request.stableCacheKey, request.copy(tier = preview).stableCacheKey)
        }
    }

    @Test
    fun `cover tiers enforce expected size and hardware bitmap policy`() {
        assertEquals(240, CoverArtTier.THUMBNAIL_240.sizePx)
        assertTrue(CoverArtTier.THUMBNAIL_240.preferRgb565)
        assertTrue(CoverArtTier.THUMBNAIL_240.allowHardware)

        assertEquals(400, CoverArtTier.GRID_400.sizePx)
        assertFalse(CoverArtTier.GRID_400.preferRgb565)
        assertTrue(CoverArtTier.GRID_400.allowHardware)

        assertEquals(640, CoverArtTier.DETAIL_640.sizePx)
        assertFalse(CoverArtTier.DETAIL_640.preferRgb565)
        assertTrue(CoverArtTier.DETAIL_640.allowHardware)

        assertEquals(64, CoverArtTier.AMBIENT_64.sizePx)
        assertFalse(CoverArtTier.AMBIENT_64.preferRgb565)
        assertFalse(CoverArtTier.AMBIENT_64.allowHardware)
    }

    @Test
    fun `candidateHeroPreviewCacheKeys probes requested tier first then descending hero tiers without duplicates`() {
        val srv = ServerId("srv-hero")
        val detailReq = SubsonicCoverRequest(srv, "cov-9", CoverArtTier.DETAIL_640)
        assertEquals(
            listOf(
                "cover:srv-hero:cov-9:640",
                "cover:srv-hero:cov-9:400",
                "cover:srv-hero:cov-9:240",
            ),
            detailReq.candidateHeroPreviewCacheKeys(),
        )

        val originalReq = SubsonicCoverRequest(srv, "cov-9", CoverArtTier.ORIGINAL)
        assertEquals(
            listOf(
                "cover:srv-hero:cov-9:original",
                "cover:srv-hero:cov-9:640",
                "cover:srv-hero:cov-9:400",
                "cover:srv-hero:cov-9:240",
            ),
            originalReq.candidateHeroPreviewCacheKeys(),
        )
    }
}
