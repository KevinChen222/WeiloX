package com.amplayer.navidrome.core.pluginruntime.adapter

import com.amplayer.navidrome.core.source.PluginRequestHeaderKind
import com.amplayer.navidrome.core.source.PluginRequestHeaderRule
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PluginAnimatedArtworkParserTest {

    private val square = "https://square.example.com/video.mp4"
    private val tall = "https://portrait.example.com/video.m3u8"

    private fun parse(json: String) = PluginAnimatedArtworkParser.parse(
        raw = Json.parseToJsonElement(json),
        requestHeaders = listOf(
            PluginRequestHeaderRule(
                hosts = listOf("portrait.example.com"),
                kinds = setOf(PluginRequestHeaderKind.IMAGE),
                headers = mapOf("X-Variant" to "portrait"),
            ),
        ),
        userVariables = emptyMap(),
        storageLookup = { null },
    )

    @Test
    fun `url_tall determines the preferred URL MIME type and request headers`() {
        val spec = requireNotNull(parse("""{"url":"$square","url_tall":"$tall"}"""))
        assertEquals(tall, spec.preferredVideoUrl(preferTall = true))
        assertEquals(square, spec.preferredVideoUrl(preferTall = false))
        assertEquals("application/x-mpegURL", spec.mimeType)
        assertEquals("portrait", spec.headers["X-Variant"])
    }

    @Test
    fun `snake case aliases respect priority and validate each candidate before falling back`() {
        val spec = requireNotNull(parse(
            """{"squareVideoUrl":" ","square_url":"$square","url":"$tall","url_tall":"file:///invalid","tall_url":"$tall"}""",
        ))
        assertEquals(square, spec.squareVideoUrl)
        assertEquals(tall, spec.tallVideoUrl)
        assertEquals(tall, parse("""{"tallVideoUrl":"$tall","url_tall":"$square"}""")?.tallVideoUrl)
        assertEquals(square, parse("""{"uri":"$square","tall_url":"file:///invalid"}""")?.preferredVideoUrl(true))
        assertNull(parse("""{"url_tall":"data:video/mp4","square_url":"file:///invalid"}"""))
    }
}
