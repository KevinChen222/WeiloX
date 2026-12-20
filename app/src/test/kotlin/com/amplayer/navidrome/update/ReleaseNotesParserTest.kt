package com.amplayer.navidrome.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseNotesParserTest {

    @Test
    fun `parses headings, bullets, numbered items, and cleans inline markdown`() {
        val raw = """
            ## What's New
            - Added **in-app updates** with `SHA256SUMS.txt` verification
            * Improved [Liquid Glass](https://example.com) contrast
            
            1. First step
            2) Second step
            
            Final summary line.
        """.trimIndent()

        val blocks = ReleaseNotesParser.parse(raw)
        assertEquals(
            listOf(
                ReleaseNoteBlock.Heading("What's New"),
                ReleaseNoteBlock.Bullet("Added in-app updates with SHA256SUMS.txt verification"),
                ReleaseNoteBlock.Bullet("Improved Liquid Glass contrast"),
                ReleaseNoteBlock.Numbered("1", "First step"),
                ReleaseNoteBlock.Numbered("2", "Second step"),
                ReleaseNoteBlock.Paragraph("Final summary line."),
            ),
            blocks,
        )
    }

    @Test
    fun `returns empty list for null or blank notes`() {
        assertTrue(ReleaseNotesParser.parse(null).isEmpty())
        assertTrue(ReleaseNotesParser.parse("   \n\t  ").isEmpty())
    }
}
