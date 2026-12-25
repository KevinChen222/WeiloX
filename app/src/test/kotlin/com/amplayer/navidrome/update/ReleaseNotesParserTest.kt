package com.amplayer.navidrome.update

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun `extractUserFacingNotes strips CI title, duplicate heading, APK boilerplate, and SHA-256 checksums`() {
        val ciBody = """
            ## WeiloX v2.0.80 (Test)

            ### 更新内容

            - 优化中文更新日志展示与更新后首次打开提示
            - 修复了已知问题

            Release APKs only (ABI-split `arm64-v8a` & `x86_64`, R8 Full Mode).

            ### SHA-256 Checksums
            ```text
            1234567890abcdef1234567890abcdef1234567890abcdef1234567890abcdef  WeiloX-v2.0.80-arm64-v8a-release.apk
            fedcba0987654321fedcba0987654321fedcba0987654321fedcba0987654321  WeiloX-v2.0.80-x86_64-release.apk
            ```
        """.trimIndent()

        val extracted = ReleaseNotesParser.extractUserFacingNotes(ciBody)
        assertEquals(
            "- 优化中文更新日志展示与更新后首次打开提示\n- 修复了已知问题",
            extracted,
        )

        val blocks = ReleaseNotesParser.parse(ciBody)
        assertEquals(
            listOf(
                ReleaseNoteBlock.Bullet("优化中文更新日志展示与更新后首次打开提示"),
                ReleaseNoteBlock.Bullet("修复了已知问题"),
            ),
            blocks,
        )
    }

    @Test
    fun `extractUserFacingNotes returns empty string when body contains only CI boilerplate`() {
        val boilerplateOnly = """
            ## WeiloX v2.0.80

            Release APKs only (ABI-split `arm64-v8a` & `x86_64`, R8 Full Mode).

            ### SHA-256 Checksums
            ```text
            aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa  WeiloX-v2.0.80-arm64-v8a-release.apk
            ```
        """.trimIndent()

        assertEquals("", ReleaseNotesParser.extractUserFacingNotes(boilerplateOnly))
        assertTrue(ReleaseNotesParser.parse(boilerplateOnly).isEmpty())
    }

    @Test
    fun `bundled release_notes_current asset exists and parses into clean Chinese release notes`() {
        var dir = File(System.getProperty("user.dir") ?: ".").canonicalFile
        repeat(6) {
            if (File(dir, "app/src/main/assets/release_notes_current.md").isFile) return@repeat
            dir = dir.parentFile ?: return@repeat
        }
        val assetFile = File(dir, "app/src/main/assets/release_notes_current.md")
        assertTrue("Missing bundled release notes asset: ${assetFile.path}", assetFile.isFile)

        val raw = assetFile.readText(Charsets.UTF_8)
        assertTrue("Bundled release notes must contain Chinese text", Regex("[\u4E00-\u9FFF]").containsMatchIn(raw))
        assertFalse("Bundled release notes must not include raw git log hashes", raw.contains("(`"))

        val blocks = ReleaseNotesParser.parse(raw)
        assertTrue("Bundled release notes must parse into at least one block", blocks.isNotEmpty())
    }

    @Test
    fun `returns empty list for null or blank notes`() {
        assertTrue(ReleaseNotesParser.parse(null).isEmpty())
        assertTrue(ReleaseNotesParser.parse("   \n\t  ").isEmpty())
    }
}
