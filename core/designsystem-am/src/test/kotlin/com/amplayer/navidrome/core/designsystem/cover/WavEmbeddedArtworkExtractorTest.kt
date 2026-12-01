package com.amplayer.navidrome.core.designsystem.cover

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WavEmbeddedArtworkExtractorTest {

    private val frontJpeg = byteArrayOf(
        0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(),
        0x00, 0x10, 'J'.code.toByte(), 'F'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(),
        0x01, 0x02, 0x03, 0x04, 0xFF.toByte(), 0xD9.toByte(),
    )
    private val backPng = byteArrayOf(
        0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(),
        0x0D, 0x0A, 0x1A, 0x0A, 0x01, 0x02, 0x03, 0x04,
    )

    @Test
    fun `seeks past large data chunk and prefers Front Cover APIC in WAV id3 chunk`() {
        val backApic = buildApicFrame(mime = "image/png", picType = 4, desc = "Back", image = backPng)
        val frontApic = buildApicFrame(mime = "image/jpeg", picType = 3, desc = "", image = frontJpeg)
        val id3Body = backApic + frontApic
        val wav = buildRiffWave(
            riffChunk("data", ByteArray(512 * 1024)),
            riffChunk("id3 ", buildId3Header(3, id3Body.size) + id3Body),
        )

        val channel = CountingChannel(wav)
        val extracted = WavEmbeddedArtworkExtractor.extractFromChannel(channel)
        assertArrayEquals(frontJpeg, extracted)
        assertTrue(
            "Must seek past 512KB data chunk instead of reading it; read=${channel.bytesRead}",
            channel.bytesRead < 2_048L,
        )
    }

    @Test
    fun `extracts ID3v2_2 PIC and ignores non-WAV files and URL APIC references`() {
        val picPayload = ByteArrayOutputStream().apply {
            write(0x00)
            write("JPG".toByteArray(Charsets.US_ASCII))
            write(0x03)
            write(0x00)
            write(frontJpeg)
        }.toByteArray()
        val picFrame = ByteArrayOutputStream().apply {
            write("PIC".toByteArray(Charsets.US_ASCII))
            write(byteArrayOf(0x00, ((picPayload.size ushr 8) and 0xFF).toByte(), (picPayload.size and 0xFF).toByte()))
            write(picPayload)
        }.toByteArray()
        val v22Wav = buildRiffWave(
            riffChunk("ID3 ", buildId3Header(2, picFrame.size) + picFrame),
        )
        assertArrayEquals(frontJpeg, WavEmbeddedArtworkExtractor.extractFromBytes(v22Wav))

        val urlApic = buildApicFrame(mime = "-->", picType = 3, desc = "", image = "https://example.com/a.jpg".toByteArray())
        val urlWav = buildRiffWave(riffChunk("id3 ", buildId3Header(3, urlApic.size) + urlApic))
        assertNull(WavEmbeddedArtworkExtractor.extractFromBytes(urlWav))
        assertNull(WavEmbeddedArtworkExtractor.extractFromBytes("fLaC000000000000".toByteArray()))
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

    private class CountingChannel(private val data: ByteArray) : SeekableByteChannel {
        private var open = true
        private var pos = 0
        var bytesRead: Long = 0L

        override fun isOpen(): Boolean = open
        override fun close() { open = false }
        override fun read(dst: ByteBuffer): Int {
            if (pos >= data.size) return -1
            val n = minOf(dst.remaining(), data.size - pos)
            dst.put(data, pos, n)
            pos += n
            bytesRead += n.toLong()
            return n
        }
        override fun write(src: ByteBuffer): Int = throw UnsupportedOperationException()
        override fun position(): Long = pos.toLong()
        override fun position(newPosition: Long): SeekableByteChannel { pos = newPosition.toInt(); return this }
        override fun size(): Long = data.size.toLong()
        override fun truncate(size: Long): SeekableByteChannel = throw UnsupportedOperationException()
    }
}
