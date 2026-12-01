package com.amplayer.navidrome.core.playback.media.ape

import androidx.media3.common.DataReader
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.min

@UnstableApi
class ApePlaybackTest {
    @Test
    fun `opaque SAF document can be marked using its scanned suffix or MIME`() {
        val doc = "/tree/library/document/34928"
        assertTrue(isLocalApe("content", doc, "application/octet-stream", "APE"))
        assertTrue(isLocalApe("content", doc, "Audio/X-APE; charset=utf-8"))
        assertFalse(isLocalApe("content", doc, "audio/ape", "flac"))
    }

    @Test
    fun `file path fallback does not broaden routing to ordinary audio or remote URLs`() {
        assertTrue(isLocalApe("file", "/albums/image.Ape", null))
        for (extension in listOf("flac", "wav", "mp3")) {
            assertFalse(isLocalApe("file", "/albums/track.$extension", "audio/$extension", extension))
            assertFalse(isLocalApe("content", "/document/41", "audio/$extension", extension))
        }
        assertFalse(isLocalApe("https", "/albums/image.ape", "audio/ape", "ape"))
        assertFalse(isLocalApe("amplayer", "/albums/image.ape", "audio/ape", "ape"))
        assertFalse(isLocalApe("content", "/document/opaque.ape", null))
    }

    @Test
    fun `tagged APE header verification preserves the input position`() {
        val tag = byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 4, 0, 0, 0, 0, 0, 3, 1, 2, 3)
        val input = extractorInput(tag + "MAC ".encodeToByteArray())
        assertTrue(sniffApe(input))
        assertEquals(0L, input.position)
        assertEquals(0L, input.peekPosition)
        assertTrue(sniffApe(extractorInput("MAC ".encodeToByteArray())))
        assertFalse(sniffApe(extractorInput("RIFF".encodeToByteArray())))
        assertFalse(sniffApe(extractorInput(tag)))
        assertFalse(sniffApe(extractorInput(tag.copyOf().apply { this[9] = (-1).toByte() })))
    }

    @Test
    fun `CUE start and end split a decoded packet without gaps at fractional frames`() {
        val rate = 44_100
        val startUs = 1_013_000L
        val endUs = 1_027_000L
        val packetFrame = 44_100L
        val before = apePcmWindow(packetFrame, 2_000, rate, 0, startUs)
        val clip = apePcmWindow(packetFrame, 2_000, rate, startUs, endUs)
        val after = apePcmWindow(packetFrame, 2_000, rate, endUs, null)
        assertEquals(0..573, before)
        assertEquals(574..1190, clip)
        assertEquals(1191..1999, after)
        assertTrue(apePcmWindow(packetFrame, 500, rate, startUs, endUs).isEmpty())
        assertTrue(apePcmWindow(packetFrame + 1_500, 500, rate, startUs, endUs).isEmpty())
    }

    @Test
    fun `absolute seek discards preroll inside a decoded packet`() {
        val rate = 48_000
        val first = 5L * rate
        val requestedUs = 5_006_001L
        val window = apePcmWindow(first, 512, rate, requestedUs, null)
        assertEquals(289..511, window)
        assertTrue(apeFrameTimeUs(first + window.first, rate) >= requestedUs)
        assertTrue(apeFrameTimeUs(first + window.first - 1, rate) < requestedUs)
        for (frame in listOf(1L, 8_192L, 73728L, 9_999_999L)) {
            assertEquals(frame, apeFrameAtTime(apeFrameTimeUs(frame, rate), rate))
        }
    }

    private fun extractorInput(bytes: ByteArray): DefaultExtractorInput {
        var position = 0
        val reader = DataReader { target, offset, length ->
            if (position == bytes.size) {
                -1
            } else {
                val count = min(length, bytes.size - position)
                bytes.copyInto(target, offset, position, position + count)
                position += count
                count
            }
        }
        return DefaultExtractorInput(reader, 0L, bytes.size.toLong())
    }
}
