package com.amplayer.navidrome.core.pluginruntime.adapter

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ServerId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginEntityMapperAlbumMetadataTest {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val mapper = PluginEntityMapper(PluginPayloadCodec(json))
    private val serverId = ServerId("plugin:album_meta_test")

    private fun parseObj(raw: String) = json.parseToJsonElement(raw).jsonObject

    @Test
    fun `tri-state explicit parsing supports boolean numeric string explicitStatus and contentRating`() {
        val cases = listOf(
            """{"isExplicit":true}""" to true,
            """{"isExplicit":false}""" to false,
            """{"explicit":true}""" to true,
            """{"explicit":false}""" to false,
            """{"isExplicit":1}""" to true,
            """{"isExplicit":0}""" to false,
            """{"explicit":1}""" to true,
            """{"explicit":0}""" to false,
            """{"isExplicit":"true"}""" to true,
            """{"isExplicit":"FALSE"}""" to false,
            """{"explicit":"1"}""" to true,
            """{"explicit":"0"}""" to false,
            """{"explicitStatus":"Explicit"}""" to true,
            """{"explicitStatus":"clean"}""" to false,
            """{"explicitStatus":"notExplicit"}""" to false,
            """{"explicitStatus":"NONE"}""" to false,
            """{"contentRating":"EXPLICIT"}""" to true,
            """{"contentRating":"Clean"}""" to false,
            """{"isExplicit":"unknown"}""" to null,
            """{"isExplicit":2}""" to null,
            """{"explicitStatus":"pending"}""" to null,
            """{"contentRating":"pg13"}""" to null,
            """{}""" to null,
        )
        for ((payload, expected) in cases) {
            val obj = parseObj(payload)
            assertEquals("Failed for $payload", expected, PluginAlbumMetadataParser.parseExplicitTriState(obj))
        }
    }

    @Test
    fun `mapAlbum preserves tri-state isExplicit and fallback while mapSong defaults absent to false`() {
        val explicitAlbum = mapper.mapAlbum(
            serverId,
            parseObj("""{"id":"a1","title":"Explicit LP","artist":"A","explicitStatus":"explicit"}"""),
        )!!
        assertEquals(true, explicitAlbum.isExplicit)

        val cleanAlbum = mapper.mapAlbum(
            serverId,
            parseObj("""{"id":"a2","title":"Clean LP","artist":"A","explicitStatus":"notExplicit"}"""),
        )!!
        assertEquals(false, cleanAlbum.isExplicit)

        val unknownAlbum = mapper.mapAlbum(
            serverId,
            parseObj("""{"id":"a3","title":"Unknown LP","artist":"A"}"""),
        )!!
        assertNull(unknownAlbum.isExplicit)

        val fallbackPreserved = mapper.mapAlbum(
            serverId,
            parseObj("""{"id":"a1","title":"Explicit LP"}"""),
            fallback = explicitAlbum,
        )!!
        assertEquals(true, fallbackPreserved.isExplicit)

        val songExplicit = mapper.mapSong(
            serverId,
            parseObj("""{"id":"s1","title":"Track 1","artist":"A","contentRating":"explicit"}"""),
        )!!
        assertTrue(songExplicit.isExplicit)

        val songAbsent = mapper.mapSong(
            serverId,
            parseObj("""{"id":"s2","title":"Track 2","artist":"A"}"""),
        )!!
        assertFalse(songAbsent.isExplicit)

        assertTrue(PluginHomeSectionHintParser.parseItemExplicit(parseObj("""{"explicitStatus":"explicit"}""")))
        assertFalse(PluginHomeSectionHintParser.parseItemExplicit(parseObj("""{"explicitStatus":"clean"}"""), fallback = true))
        assertTrue(PluginHomeSectionHintParser.parseItemExplicit(parseObj("""{}"""), fallback = true))
    }

    @Test
    fun `description parses aliases in priority order preserves paragraphs and rejects raw JSON dumps`() {
        val direct = mapper.mapAlbum(
            serverId,
            parseObj("""{"id":"d1","title":"D1","artist":"A","description":"First paragraph.\r\n\r\nSecond paragraph.","editorialNotes":{"standard":"Ignored"}}"""),
        )!!
        assertEquals("First paragraph.\n\nSecond paragraph.", direct.description)

        val editorialStandard = mapper.mapAlbum(
            serverId,
            parseObj("""{"id":"d2","title":"D2","artist":"A","editorialNotes":{"standard":"Full editorial note.","short":"Short note."}}"""),
        )!!
        assertEquals("Full editorial note.", editorialStandard.description)

        val editorialShortFallback = mapper.mapAlbum(
            serverId,
            parseObj("""{"id":"d3","title":"D3","artist":"A","editorialNotes":{"standard":"   ","short":"Short note."}}"""),
        )!!
        assertEquals("Short note.", editorialShortFallback.description)

        val editorialPlainString = mapper.mapAlbum(
            serverId,
            parseObj("""{"id":"d4","title":"D4","artist":"A","editorialNotes":"Plain editorial text."}"""),
        )!!
        assertEquals("Plain editorial text.", editorialPlainString.description)

        for (alias in listOf("notes", "comment", "summary", "intro", "desc")) {
            val mapped = mapper.mapAlbum(
                serverId,
                parseObj("""{"id":"d_$alias","title":"Title","artist":"A","$alias":"Alias $alias text"}"""),
            )!!
            assertEquals("Alias $alias text", mapped.description)
        }

        val blankAndDumps = mapper.mapAlbum(
            serverId,
            parseObj("""{"id":"d_bad","title":"Bad","artist":"A","description":"{\"id\":\"internal\",\"token\":\"secret\"}","notes":"   ","summary":"null","desc":"[1,2,3]"}"""),
        )!!
        assertNull(blankAndDumps.description)
    }

    @Test
    fun `copyright recordLabel and releaseVersion handle aliases multiline preservation and copyright dedup`() {
        val pAndC = mapper.mapAlbum(
            serverId,
            parseObj(
                """
                {
                  "id": "c1",
                  "title": "Commercial Album",
                  "artist": "Artist",
                  "pLine": "℗ 2026 Studio One",
                  "cLine": "© 2026 Studio One Publishing",
                  "recordLabels": [
                    "℗ 2026 Studio One",
                    {"name": "Aurora Records"},
                    {"title": "aurora records"},
                    "Horizon Lab"
                  ],
                  "edition": "Deluxe Remaster"
                }
                """.trimIndent(),
            ),
        )!!
        assertEquals("℗ 2026 Studio One\n© 2026 Studio One Publishing", pAndC.copyright)
        assertEquals("Aurora Records, Horizon Lab", pAndC.recordLabel)
        assertEquals("Deluxe Remaster", pAndC.releaseVersion)

        val copyrightTextAndCompany = mapper.mapAlbum(
            serverId,
            parseObj(
                """
                {
                  "id": "c2",
                  "title": "Copyright Text Album",
                  "artist": "Artist",
                  "copyrightText": "Independent Release 2025",
                  "recordLabel": "Independent Release 2025",
                  "company": "North Star Audio",
                  "version": "Live Session"
                }
                """.trimIndent(),
            ),
        )!!
        assertEquals("Independent Release 2025", copyrightTextAndCompany.copyright)
        assertEquals("North Star Audio", copyrightTextAndCompany.recordLabel)
        assertEquals("Live Session", copyrightTextAndCompany.releaseVersion)

        val publisherFallback = mapper.mapAlbum(
            serverId,
            parseObj("""{"id":"c3","title":"Pub","artist":"A","publisher":"Echo Press"}"""),
        )!!
        assertEquals("Echo Press", publisherFallback.recordLabel)
        assertNull(publisherFallback.copyright)

        val songAliases = mapper.mapSong(
            serverId,
            parseObj("""{"id":"s_alias","title":"Song","artist":"A","company":"Signal House","edition":"Acoustic Mix"}"""),
        )!!
        assertEquals("Signal House", songAliases.recordLabel)
        assertEquals("Acoustic Mix", songAliases.releaseVersion)

        val fallbackAlbum = Album(
            id = "c4",
            serverId = serverId,
            title = "Fallback",
            displayArtist = "A",
            description = "Kept description",
            copyright = "℗ 2024 Kept",
            recordLabel = "Kept Label",
            releaseVersion = "Kept Edition",
            isExplicit = false,
        )
        val mergedPartial = mapper.mapAlbum(
            serverId,
            parseObj("""{"id":"c4","title":"Fallback","artist":"A"}"""),
            fallback = fallbackAlbum,
        )!!
        assertEquals("Kept description", mergedPartial.description)
        assertEquals("℗ 2024 Kept", mergedPartial.copyright)
        assertEquals("Kept Label", mergedPartial.recordLabel)
        assertEquals("Kept Edition", mergedPartial.releaseVersion)
        assertEquals(false, mergedPartial.isExplicit)
    }
}
