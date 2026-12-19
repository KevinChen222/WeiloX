package com.amplayer.navidrome.core.subsonic

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.subsonic.dto.AlbumId3Dto
import com.amplayer.navidrome.core.subsonic.dto.SubsonicEnvelopeDto
import com.amplayer.navidrome.core.subsonic.dto.SubsonicMappers
import kotlinx.collections.immutable.persistentListOf
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SubsonicReleaseTypesMapperTest {

    private val serverId = ServerId("srv-release-types")
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
        explicitNulls = false
    }

    @Test
    fun `maps multi-value OpenSubsonic releaseTypes with trimming, lowercasing, and deduplication`() {
        val raw = """
            {
              "subsonic-response": {
                "status": "ok",
                "version": "1.16.1",
                "openSubsonic": true,
                "album": {
                  "id": "al-live",
                  "name": "Alive 2007",
                  "artist": "Daft Punk",
                  "releaseTypes": [" Album ", "LIVE", "album", "", "   ", "live"]
                }
              }
            }
        """.trimIndent()

        val envelope = json.decodeFromString<SubsonicEnvelopeDto>(raw)
        val album = requireNotNull(SubsonicMappers.toAlbum(envelope.response.album!!, serverId))
        assertEquals(listOf("album", "live"), album.releaseTypes)
    }

    @Test
    fun `maps single-value releaseTypes from getArtist artist album list`() {
        val raw = """
            {
              "subsonic-response": {
                "status": "ok",
                "version": "1.16.1",
                "openSubsonic": true,
                "artist": {
                  "id": "ar-1",
                  "name": "Burial",
                  "album": [
                    {
                      "id": "al-ep",
                      "name": "Kindred",
                      "artist": "Burial",
                      "releaseTypes": ["EP"]
                    },
                    {
                      "id": "al-single",
                      "name": "Archangel",
                      "artist": "Burial",
                      "releaseTypes": ["Single"]
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        val envelope = json.decodeFromString<SubsonicEnvelopeDto>(raw)
        val artistWithAlbums = SubsonicMappers.toArtistWithAlbums(envelope.response.artist!!, serverId)
        assertEquals(2, artistWithAlbums.albums.size)
        assertEquals(listOf("ep"), artistWithAlbums.albums[0].releaseTypes)
        assertEquals(listOf("single"), artistWithAlbums.albums[1].releaseTypes)
    }

    @Test
    fun `defaults to empty releaseTypes when absent or empty on older Subsonic servers`() {
        val raw = """
            {
              "subsonic-response": {
                "status": "ok",
                "version": "1.16.1",
                "albumList2": {
                  "album": [
                    { "id": "al-absent", "name": "Legacy Album", "artist": "Legacy Artist" },
                    { "id": "al-empty", "name": "Empty Types", "artist": "Legacy Artist", "releaseTypes": [] }
                  ]
                }
              }
            }
        """.trimIndent()

        val envelope = json.decodeFromString<SubsonicEnvelopeDto>(raw)
        val albums = envelope.response.albumList2!!.album.mapNotNull { SubsonicMappers.toAlbum(it, serverId) }
        assertEquals(2, albums.size)
        assertTrue(albums[0].releaseTypes.isEmpty())
        assertEquals(persistentListOf<String>(), albums[1].releaseTypes)

        val directDto = AlbumId3Dto(
            id = JsonPrimitive("al-direct"),
            name = "Direct",
            artist = "Artist",
        )
        assertTrue(requireNotNull(SubsonicMappers.toAlbum(directDto, serverId)).releaseTypes.isEmpty())
    }

    @Test
    fun `parses ChildDto releaseTypes in directory fallback without breaking song mapping`() {
        val raw = """
            {
              "subsonic-response": {
                "status": "ok",
                "version": "1.16.1",
                "directory": {
                  "id": "dir-1",
                  "name": "Live Sessions",
                  "child": [
                    {
                      "id": "s-1",
                      "isDir": false,
                      "title": "Opening",
                      "artist": "Band",
                      "album": "Live Sessions",
                      "duration": 210,
                      "releaseTypes": ["Album", "Live"]
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        val envelope = json.decodeFromString<SubsonicEnvelopeDto>(raw)
        val albumWithSongs = requireNotNull(
            SubsonicMappers.toAlbumWithSongsFromDirectory(
                dto = envelope.response.directory!!,
                serverId = serverId,
                requestedAlbumId = "dir-1",
            ),
        )
        assertEquals(listOf("album", "live"), albumWithSongs.album.releaseTypes)
        assertEquals("s-1", albumWithSongs.songs.single().id)
    }
}
