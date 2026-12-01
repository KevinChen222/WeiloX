package com.amplayer.navidrome.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CustomFontValidationTest {

    @Test
    fun `extension validation accepts ttf and otf case-insensitively and rejects others`() {
        assertTrue(CustomFontValidation.isSupportedFontExtension("LXGWWenKai.ttf"))
        assertTrue(CustomFontValidation.isSupportedFontExtension("SourceHanSans.OTF"))
        assertTrue(CustomFontValidation.isSupportedFontExtension("/storage/emulated/0/Download/Font.TtF"))
        assertTrue(CustomFontValidation.isSupportedFontExtension("C:\\Fonts\\PingFang.otf"))

        assertFalse(CustomFontValidation.isSupportedFontExtension("webfont.woff"))
        assertFalse(CustomFontValidation.isSupportedFontExtension("webfont.woff2"))
        assertFalse(CustomFontValidation.isSupportedFontExtension("song.mp3"))
        assertFalse(CustomFontValidation.isSupportedFontExtension("readme.txt"))
        assertFalse(CustomFontValidation.isSupportedFontExtension(".ttf"))
        assertFalse(CustomFontValidation.isSupportedFontExtension("no_extension"))
        assertFalse(CustomFontValidation.isSupportedFontExtension(""))
        assertFalse(CustomFontValidation.isSupportedFontExtension(null))
    }

    @Test
    fun `hasUnsupportedExplicitExtension rejects non-font extensions while allowing extensionless SAF names`() {
        assertTrue(CustomFontValidation.hasUnsupportedExplicitExtension("document.pdf"))
        assertTrue(CustomFontValidation.hasUnsupportedExplicitExtension("archive.zip"))
        assertTrue(CustomFontValidation.hasUnsupportedExplicitExtension("font.woff2"))

        assertFalse(CustomFontValidation.hasUnsupportedExplicitExtension("custom.ttf"))
        assertFalse(CustomFontValidation.hasUnsupportedExplicitExtension("custom.OTF"))
        assertFalse(CustomFontValidation.hasUnsupportedExplicitExtension("document_12345"))
        assertFalse(CustomFontValidation.hasUnsupportedExplicitExtension(null))
    }

    @Test
    fun `magic header validation accepts TrueType, OpenType CFF, Apple true, and ttcf`() {
        // 00 01 00 00 (TrueType / OpenType TT)
        assertTrue(
            CustomFontValidation.isValidFontHeader(
                byteArrayOf(0x00, 0x01, 0x00, 0x00, 0x00, 0x0C, 0x00, 0x80.toByte()),
            ),
        )
        // OTTO (OpenType CFF .otf)
        assertTrue(
            CustomFontValidation.isValidFontHeader(
                byteArrayOf(0x4F, 0x54, 0x54, 0x4F, 0x00, 0x0B),
            ),
        )
        // true (Apple TrueType)
        assertTrue(
            CustomFontValidation.isValidFontHeader(
                "true\u0000\u000A".toByteArray(Charsets.US_ASCII),
            ),
        )
        // ttcf (TrueType Collection)
        assertTrue(
            CustomFontValidation.isValidFontHeader(
                "ttcf\u0000\u0001\u0000\u0000".toByteArray(Charsets.US_ASCII),
            ),
        )
    }

    @Test
    fun `magic header validation rejects non-font binary headers and truncated buffers`() {
        // Empty / < 4 bytes
        assertFalse(CustomFontValidation.isValidFontHeader(byteArrayOf()))
        assertFalse(CustomFontValidation.isValidFontHeader(byteArrayOf(0x00, 0x01, 0x00)))
        // PNG header
        assertFalse(
            CustomFontValidation.isValidFontHeader(
                byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A),
            ),
        )
        // ZIP / PK header
        assertFalse(
            CustomFontValidation.isValidFontHeader(
                byteArrayOf(0x50, 0x4B, 0x03, 0x04),
            ),
        )
        // WOFF / WOFF2 (not raw TTF/OTF)
        assertFalse(CustomFontValidation.isValidFontHeader("wOFF\u0000\u0001".toByteArray(Charsets.US_ASCII)))
        assertFalse(CustomFontValidation.isValidFontHeader("wOF2\u0000\u0001".toByteArray(Charsets.US_ASCII)))
        // Plain text
        assertFalse(CustomFontValidation.isValidFontHeader("Hello World".toByteArray(Charsets.UTF_8)))
    }

    @Test
    fun `file size bounds reject empty, tiny, and oversized files`() {
        assertFalse(CustomFontValidation.isValidFontSize(0L))
        assertFalse(CustomFontValidation.isValidFontSize(11L))
        assertTrue(CustomFontValidation.isValidFontSize(12L))
        assertTrue(CustomFontValidation.isValidFontSize(1024L * 1024L * 12L))
        assertTrue(CustomFontValidation.isValidFontSize(CustomFontValidation.MAX_FONT_FILE_BYTES))
        assertFalse(CustomFontValidation.isValidFontSize(CustomFontValidation.MAX_FONT_FILE_BYTES + 1L))
    }

    @Test
    fun `inferStorageExtension preserves explicit extension and infers otf or ttf from header`() {
        val ttfHeader = byteArrayOf(0x00, 0x01, 0x00, 0x00)
        val otfHeader = byteArrayOf(0x4F, 0x54, 0x54, 0x4F)

        assertEquals("ttf", CustomFontValidation.inferStorageExtension("MyFont.TTF", otfHeader))
        assertEquals("otf", CustomFontValidation.inferStorageExtension("MyFont.otf", ttfHeader))
        assertEquals("otf", CustomFontValidation.inferStorageExtension("opaque_doc_id", otfHeader))
        assertEquals("ttf", CustomFontValidation.inferStorageExtension(null, ttfHeader))
    }

    @Test
    fun `extractDisplayName cleans paths, extensions, and underscores while preserving CJK names`() {
        assertEquals("LXGWWenKai-Regular", CustomFontValidation.extractDisplayName("LXGWWenKai-Regular.ttf"))
        assertEquals("霞鹜文楷 Lite", CustomFontValidation.extractDisplayName("/Downloads/霞鹜文楷_Lite.OTF"))
        assertEquals("Apple SF Pro", CustomFontValidation.extractDisplayName("primary:Fonts/Apple__SF_Pro.ttf"))
        assertEquals("RootFont", CustomFontValidation.extractDisplayName("primary:RootFont.ttf"))
        assertEquals("My Custom Font", CustomFontValidation.extractDisplayName("  My_Custom   Font.otf  "))
        assertEquals(CustomFontValidation.DEFAULT_DISPLAY_NAME, CustomFontValidation.extractDisplayName(null))
        assertEquals(CustomFontValidation.DEFAULT_DISPLAY_NAME, CustomFontValidation.extractDisplayName("   "))
        assertEquals(CustomFontValidation.DEFAULT_DISPLAY_NAME, CustomFontValidation.extractDisplayName(".ttf"))
    }

    @Test
    fun `extractExtension returns null for dotfiles and extensionless names`() {
        assertNull(CustomFontValidation.extractExtension(".hidden"))
        assertNull(CustomFontValidation.extractExtension("trailingdot."))
        assertNull(CustomFontValidation.extractExtension("plainname"))
        assertEquals("otf", CustomFontValidation.extractExtension("dir.v1/font.OTF"))
    }

    @Test
    fun `SAF picker MIME types include font types and wildcard fallback`() {
        val mimeList = CustomFontValidation.PICKER_MIME_TYPES.toList()
        assertTrue("font/ttf" in mimeList)
        assertTrue("font/otf" in mimeList)
        assertTrue("*/*" in mimeList)
    }
}
