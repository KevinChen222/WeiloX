package com.amplayer.navidrome.core.designsystem.cover

import com.amplayer.navidrome.core.mediacontainer.WavEmbeddedArtworkReader
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WavEmbeddedArtworkExtractorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val frontJpeg = byteArrayOf(
        0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(),
        0x00, 0x10, 'J'.code.toByte(), 'F'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(),
        0x01, 0x02, 0x03, 0x04, 0xFF.toByte(), 0xD9.toByte(),
    )

    @Test
    fun `designsystem wrapper matches WavEmbeddedArtworkReader for file URIs, raw paths, and bytes`() {
        val apic = buildApicFrame(mime = "image/jpeg", picType = 3, desc = "", image = frontJpeg)
        val wavBytes = buildRiffWave(
            riffChunk("data", ByteArray(4096)),
            riffChunk("id3 ", buildId3Header(3, apic.size) + apic),
        )
        val file = tempFolder.newFile("sample.wav").apply { writeBytes(wavBytes) }

        val expected = WavEmbeddedArtworkReader.extract(wavBytes)
        assertArrayEquals(frontJpeg, expected)
        assertArrayEquals(expected, WavEmbeddedArtworkExtractor.extractFromBytes(wavBytes))
        assertArrayEquals(expected, WavEmbeddedArtworkExtractor.extract(null, file.toURI().toString()))
        assertArrayEquals(expected, WavEmbeddedArtworkExtractor.extract(null, file.absolutePath))
    }

    @Test
    fun `designsystem wrapper returns null cleanly on missing, non-WAV, null-context content URI, and non-seekable input`() {
        val nonWav = tempFolder.newFile("plain.flac").apply { writeBytes("fLaC000000000000".toByteArray()) }
        assertNull(WavEmbeddedArtworkExtractor.extract(null, nonWav.toURI().toString()))
        assertNull(WavEmbeddedArtworkExtractor.extract(null, "/nonexistent/path/missing.wav"))
        assertNull(WavEmbeddedArtworkExtractor.extract(null, "content://media/external/audio/1"))
        assertNull(WavEmbeddedArtworkExtractor.extract(null, "https://example.com/a.wav"))

        val nonSeekable = object : SeekableByteChannel {
            override fun isOpen(): Boolean = true
            override fun close() = Unit
            override fun read(dst: ByteBuffer): Int = throw IOException("non-seekable")
            override fun write(src: ByteBuffer): Int = throw UnsupportedOperationException()
            override fun position(): Long = throw IOException("non-seekable")
            override fun position(newPosition: Long): SeekableByteChannel = throw IOException("non-seekable")
            override fun size(): Long = throw IOException("non-seekable")
            override fun truncate(size: Long): SeekableByteChannel = throw UnsupportedOperationException()
        }
        assertNull(WavEmbeddedArtworkExtractor.extractFromChannel(nonSeekable))
    }

    private fun buildApicFrame(mime: String, picType: Int, desc: String, image: ByteArray): ByteArray {
        val payload = ByteArrayOutputStream().apply {
            write(0x00)
            write(mime.toByteArray(Charsets.US_ASCII))
            write(0x00)
            write(picType)
            write(desc.toByteArray(Charsets.US_ASCII))
            write(0x00)
            write(image)
        }.toByteArray()
        return ByteArrayOutputStream().apply {
            write("APIC".toByteArray(Charsets.US_ASCII))
            write(int32BE(payload.size))
            write(byteArrayOf(0x00, 0x00))
            write(payload)
        }.toByteArray()
    }

    private fun buildRiffWave(vararg chunks: ByteArray): ByteArray {
        val body = ByteArrayOutputStream().apply {
            write("WAVE".toByteArray(Charsets.US_ASCII))
            chunks.forEach { write(it) }
        }.toByteArray()
        return ByteArrayOutputStream().apply {
            write("RIFF".toByteArray(Charsets.US_ASCII))
            write(int32LE(body.size))
            write(body)
        }.toByteArray()
    }

    private fun riffChunk(id: String, payload: ByteArray): ByteArray = ByteArrayOutputStream().apply {
        write(id.toByteArray(Charsets.US_ASCII))
        write(int32LE(payload.size))
        write(payload)
        if ((payload.size and 1) == 1) write(0)
    }.toByteArray()

    private fun buildId3Header(ver: Int, bodySize: Int): ByteArray = byteArrayOf(
        'I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), ver.toByte(), 0x00, 0x00,
        ((bodySize ushr 21) and 0x7F).toByte(),
        ((bodySize ushr 14) and 0x7F).toByte(),
        ((bodySize ushr 7) and 0x7F).toByte(),
        (bodySize and 0x7F).toByte(),
    )

    private fun int32LE(v: Int): ByteArray = byteArrayOf(
        (v and 0xFF).toByte(), ((v ushr 8) and 0xFF).toByte(),
        ((v ushr 16) and 0xFF).toByte(), ((v ushr 24) and 0xFF).toByte(),
    )

    private fun int32BE(v: Int): ByteArray = byteArrayOf(
        ((v ushr 24) and 0xFF).toByte(), ((v ushr 16) and 0xFF).toByte(),
        ((v ushr 8) and 0xFF).toByte(), (v and 0xFF).toByte(),
    )
}
