package com.amplayer.navidrome.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ArtistBiographySanitizerTest {

    @Test
    fun `returns null for null, blank, or markup-only inputs`() {
        assertNull(ArtistBiographySanitizer.sanitize(null))
        assertNull(ArtistBiographySanitizer.sanitize(""))
        assertNull(ArtistBiographySanitizer.sanitize("   \n\t  "))
        assertNull(ArtistBiographySanitizer.sanitize("<p><br/></p>"))
        assertNull(
            ArtistBiographySanitizer.sanitize(
                """<a href="https://www.last.fm/music/Daft+Punk">Read more on Last.fm</a>.""",
            ),
        )
    }

    @Test
    fun `strips LastFm boilerplate anchor while preserving normal anchor text and paragraph breaks`() {
        val raw = """
            <p>Daft Punk were a French electronic music duo formed in 1993 by
            <a href="https://example.com/thomas">Thomas Bangalter</a> &amp; Guy-Manuel.</p>
            <p>They won &quot;Album of the Year&quot;.<br/>Listen to <b>Discovery</b> &#39;01.</p>
            <a target="_blank" href="https://www.last.fm/music/Daft+Punk" rel="nofollow">Read more on Last.fm</a>.
        """.trimIndent()

        val expected = """
            Daft Punk were a French electronic music duo formed in 1993 by
            Thomas Bangalter & Guy-Manuel.

            They won "Album of the Year".
            Listen to Discovery '01.
        """.trimIndent()

        assertEquals(expected, ArtistBiographySanitizer.sanitize(raw))
    }

    @Test
    fun `decodes standard named, decimal, and hex HTML entities in single pass without double decoding`() {
        val raw = "A &amp; B &lt;3&gt; &quot;Rock&#39;n&#x27;Roll&quot; &amp;lt;literal&amp;gt; 1&nbsp;2"
        assertEquals(
            "A & B <3> \"Rock'n'Roll\" &lt;literal&gt; 1 2",
            ArtistBiographySanitizer.sanitize(raw),
        )
    }

    @Test
    fun `normalizes CRLF, tabs, excessive blank lines, and strips script or style blocks`() {
        val raw = "  First   line\twith   spaces.\r\n\r\n\r\n\r\n<script>alert(1)</script><style>.x{}</style>Second   paragraph.  "
        assertEquals(
            "First line with spaces.\n\nSecond paragraph.",
            ArtistBiographySanitizer.sanitize(raw),
        )
    }

    @Test
    fun `preserves non-tag angle brackets and is idempotent`() {
        val raw = "Tempo < 120 BPM & Energy > 80%"
        val once = ArtistBiographySanitizer.sanitize(raw)
        assertEquals("Tempo < 120 BPM & Energy > 80%", once)
        assertEquals(once, ArtistBiographySanitizer.sanitize(once))
    }
}
