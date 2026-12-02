package com.amplayer.navidrome.core.subsonic

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.subsonic.dto.AlbumId3Dto
import com.amplayer.navidrome.core.subsonic.dto.ChildDto
import com.amplayer.navidrome.core.subsonic.dto.RecordLabelDto
import com.amplayer.navidrome.core.subsonic.dto.SubsonicEnvelopeDto
import com.amplayer.navidrome.core.subsonic.dto.SubsonicMappers
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SubsonicCopyrightMapperTest {

    private val serverId = ServerId("srv-copyright")
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
        explicitNulls = false
    }

    @Test
    fun `maps explicit album copyright field and trims whitespace`() {
        val raw = """
            {
              "subsonic-response": {
                "status": "ok",
                "version": "1.16.1",
                "album": {
                  "id": "al-1",
                  "name": "Random Access Memories",
                  "artist": "Daft Punk",
                  "copyright": "  ℗ 2013 Daft Life Ltd.  ",
                  "recordLabels": [{"name": "Columbia"}]
                }
              }
            }
        """.trimIndent()
        val envelope = json.decodeFromString<SubsonicEnvelopeDto>(raw)
        val album = requireNotNull(SubsonicMappers.toAlbum(envelope.response.album!!, serverId))
        assertEquals("℗ 2013 Daft Life Ltd.", album.copyright)
    }

    @Test
    fun `falls back to majority non-blank track copyright when album copyright is absent`() {
        val raw = """
            {
              "subsonic-response": {
                "status": "ok",
                "version": "1.16.1",
                "album": {
                  "id": "al-2",
                  "name": "Discovery",
                  "artist": "Daft Punk",
                  "song": [
                    {"id": "s-1", "title": "One More Time", "copyright": "  "},
                    {"id": "s-2", "title": "Aerodynamic", "copyright": "℗ 2001 Virgin Records"},
                    {"id": "s-3", "title": "Digital Love", "copyright": "℗ 2001 Daft Life Ltd."},
                    {"id": "s-4", "title": "Harder Better Faster Stronger", "copyright": "℗ 2001 Daft Life Ltd."}
                  ]
                }
              }
            }
        """.trimIndent()
        val envelope = json.decodeFromString<SubsonicEnvelopeDto>(raw)
        val detail = SubsonicMappers.toAlbumWithSongs(envelope.response.album!!, serverId)
        assertEquals("℗ 2001 Daft Life Ltd.", detail.album.copyright)
    }

    @Test
    fun `does not fabricate copyright from plain recordLabels without copyright markings`() {
        val dto = AlbumId3Dto(
            id = JsonPrimitive("al-3"),
            name = "Selected Ambient Works",
            artist = "Aphex Twin",
            copyright = "   ",
            recordLabels = listOf(
                RecordLabelDto(name = "Warp Records"),
                RecordLabelDto(name = "Capitol"),
                RecordLabelDto(name = "Sony Music"),
            ),
            song = listOf(
                ChildDto(id = JsonPrimitive("s-1"), title = "Xtal", copyright = null),
            ),
        )
        val album = requireNotNull(SubsonicMappers.toAlbum(dto, serverId))
        assertNull(album.copyright)
    }

    @Test
    fun `accepts recordLabels entry only when it explicitly carries copyright notice markings`() {
        val dto = AlbumId3Dto(
            id = JsonPrimitive("al-4"),
            name = "Midnights",
            artist = "Taylor Swift",
            recordLabels = listOf(
                RecordLabelDto(name = "Republic Records"),
                RecordLabelDto(name = "℗ 2022 Taylor Swift"),
                RecordLabelDto(name = "© 2022 Republic Records"),
                RecordLabelDto(name = "℗ 2022 taylor swift"),
            ),
        )
        val album = requireNotNull(SubsonicMappers.toAlbum(dto, serverId))
        assertEquals("℗ 2022 Taylor Swift · © 2022 Republic Records", album.copyright)
    }

    @Test
    fun `returns null when neither copyright nor copyright-marked recordLabels exist`() {
        val dto = AlbumId3Dto(
            id = JsonPrimitive("al-5"),
            name = "Untagged Album",
            artist = "Indie Artist",
        )
        val album = requireNotNull(SubsonicMappers.toAlbum(dto, serverId))
        assertNull(album.copyright)
    }
}
