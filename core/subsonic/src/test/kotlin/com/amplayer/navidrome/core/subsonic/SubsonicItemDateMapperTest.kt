package com.amplayer.navidrome.core.subsonic

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.subsonic.dto.SubsonicEnvelopeDto
import com.amplayer.navidrome.core.subsonic.dto.SubsonicMappers
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SubsonicItemDateMapperTest {

    private val serverId = ServerId("srv-item-dates")
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
        explicitNulls = false
    }

    @Test
    fun `maps OpenSubsonic releaseDate and originalReleaseDate ItemDate objects preserving precision`() {
        val raw = """
            {
              "subsonic-response": {
                "status": "ok",
                "version": "1.16.1",
                "openSubsonic": true,
                "album": {
                  "id": "al-full",
                  "name": "Full Date Album",
                  "artist": "MyGO!!!!!",
                  "year": 2026,
                  "releaseDate": { "year": 2026, "month": 3, "day": 15 },
                  "originalReleaseDate": {},
                  "song": [
                    {
                      "id": "s-month",
                      "title": "Month Only Track",
                      "artist": "MyGO!!!!!",
                      "releaseDate": { "year": 2026, "month": 3 }
                    },
                    {
                      "id": "s-orig-fallback",
                      "title": "Original Date Fallback Track",
                      "artist": "MyGO!!!!!",
                      "releaseDate": {},
                      "originalReleaseDate": { "year": 2024, "month": 11, "day": 8 }
                    },
                    {
                      "id": "s-year-only",
                      "title": "Year Only Track",
                      "artist": "MyGO!!!!!",
                      "year": 2023,
                      "releaseDate": { "year": 2023 }
                    },
                    {
                      "id": "s-none",
                      "title": "Undated Track",
                      "artist": "MyGO!!!!!"
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        val envelope = json.decodeFromString<SubsonicEnvelopeDto>(raw)
        val albumWithSongs = SubsonicMappers.toAlbumWithSongs(envelope.response.album!!, serverId)

        assertEquals(2026, albumWithSongs.album.year)
        assertEquals("2026-03-15", albumWithSongs.album.originalReleaseDate)

        val songsById = albumWithSongs.songs.associateBy { it.id }
        assertEquals("2026-03", songsById.getValue("s-month").originalReleaseDate)
        assertEquals(2026, songsById.getValue("s-month").year)

        assertEquals("2024-11-08", songsById.getValue("s-orig-fallback").originalReleaseDate)
        assertEquals(2024, songsById.getValue("s-orig-fallback").year)

        assertEquals("2023", songsById.getValue("s-year-only").originalReleaseDate)
        assertEquals(2023, songsById.getValue("s-year-only").year)

        assertNull(songsById.getValue("s-none").originalReleaseDate)
        assertNull(songsById.getValue("s-none").year)
    }

    @Test
    fun `prefers higher-precision originalReleaseDate when releaseDate is same-year year-only`() {
        val raw = """
            {
              "subsonic-response": {
                "status": "ok",
                "version": "1.16.1",
                "openSubsonic": true,
                "album": {
                  "id": "al-same-year",
                  "name": "Precision Upgrade",
                  "artist": "Artist",
                  "year": 2025,
                  "releaseDate": { "year": 2025 },
                  "originalReleaseDate": { "year": 2025, "month": 7, "day": 21 }
                }
              }
            }
        """.trimIndent()

        val envelope = json.decodeFromString<SubsonicEnvelopeDto>(raw)
        val album = requireNotNull(SubsonicMappers.toAlbum(envelope.response.album!!, serverId))
        assertEquals(2025, album.year)
        assertEquals("2025-07-21", album.originalReleaseDate)
    }
}
