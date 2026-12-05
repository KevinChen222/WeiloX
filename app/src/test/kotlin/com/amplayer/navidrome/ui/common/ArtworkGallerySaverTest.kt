package com.amplayer.navidrome.ui.common

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtworkGallerySaverTest {

    @Test
    fun `detectImageFormat identifies JPEG PNG WebP GIF BMP and rejects unknown bytes`() {
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE1.toByte(), 0x00)
        assertEquals(DetectedImageFormat("image/jpeg", "jpg"), detectImageFormat(jpeg))

        val png = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00,
        )
        assertEquals(DetectedImageFormat("image/png", "png"), detectImageFormat(png))

        val webp = "RIFF\u0024\u0000\u0000\u0000WEBP".toByteArray(Charsets.ISO_8859_1)
        assertEquals(DetectedImageFormat("image/webp", "webp"), detectImageFormat(webp))

        val gif89 = "GIF89a\u0001\u0000".toByteArray(Charsets.ISO_8859_1)
        assertEquals(DetectedImageFormat("image/gif", "gif"), detectImageFormat(gif89))

        val bmp = byteArrayOf('B'.code.toByte(), 'M'.code.toByte(), 0x36, 0x00)
        assertEquals(DetectedImageFormat("image/bmp", "bmp"), detectImageFormat(bmp))

        // RIFF WAVE is not WebP
        val riffWave = "RIFF\u0024\u0000\u0000\u0000WAVE".toByteArray(Charsets.ISO_8859_1)
        assertNull(detectImageFormat(riffWave))
        assertNull(detectImageFormat(byteArrayOf()))
        assertNull(detectImageFormat(byteArrayOf(0x00, 0x01, 0x02)))
    }

    @Test
    fun `sanitizeArtworkFileBaseName strips illegal chars collapses whitespace and caps length`() {
        assertEquals("Exile_on_Main_St", sanitizeArtworkFileBaseName("Exile on Main St."))
        assertEquals("A_B_C_D", sanitizeArtworkFileBaseName("  A/B:C*\"D?<>|  "))
        assertEquals("周杰伦_晴天", sanitizeArtworkFileBaseName("周杰伦 / 晴天"))
        assertEquals("Cover", sanitizeArtworkFileBaseName(null))
        assertEquals("Cover", sanitizeArtworkFileBaseName("   ...///   "))

        val longTitle = "VeryLongAlbumTitle".repeat(10)
        val sanitized = sanitizeArtworkFileBaseName(longTitle)
        assertTrue("Sanitized name must be capped <= 64 chars (was ${sanitized.length})", sanitized.length <= 64)
        assertFalse(sanitized.endsWith('_'))
    }

    @Test
    fun `buildArtworkSaveFileName formats timestamp and extension consistently`() {
        val ts = 1_765_000_000_000L
        val expectedStamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(ts))
        assertEquals(
            "WeiloX_Happy_${expectedStamp}.jpg",
            buildArtworkSaveFileName("Happy", "JPG", ts),
        )
        assertEquals(
            "WeiloX_Cover_${expectedStamp}.png",
            buildArtworkSaveFileName("   ", ".png", ts),
        )
        assertEquals(
            "WeiloX_Exile_on_Main_St_${expectedStamp}.webp",
            buildArtworkSaveFileName("Exile on Main St.", "webp", ts),
        )
    }

    @Test
    fun `ArtworkSaveGuard prevents overlapping saves and resets cleanly on finish`() {
        val guard = ArtworkSaveGuard()
        assertFalse(guard.isSaving)
        assertTrue(guard.tryBegin())
        assertTrue(guard.isSaving)
        assertFalse("Second concurrent save must be rejected", guard.tryBegin())

        guard.finish()
        assertFalse(guard.isSaving)
        assertTrue("Save must be allowed again after finish", guard.tryBegin())
        guard.finish()
    }
}
