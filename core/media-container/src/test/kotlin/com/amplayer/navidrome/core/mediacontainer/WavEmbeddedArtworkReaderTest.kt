package com.amplayer.navidrome.core.mediacontainer

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WavEmbeddedArtworkReaderTest {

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
        val extracted = WavEmbeddedArtworkReader.extract(channel)
        assertArrayEquals(frontJpeg, extracted)
        assertTrue(
            "Must seek past 512KB data chunk instead of reading it; read=${channel.bytesRead}",
            channel.bytesRead < 2_048L,
        )
    }

    @Test
    fun `falls back to non-front picture when no Front Cover exists`() {
        val backApic = buildApicFrame(mime = "image/png", picType = 4, desc = "Back", image = backPng)
        val wav = buildRiffWave(
            riffChunk("id3 ", buildId3Header(3, backApic.size) + backApic),
        )
        assertArrayEquals(backPng, WavEmbeddedArtworkReader.extract(wav))
    }

    @Test
    fun `handles RF64 ds64 64-bit data chunk size without reading audio payload`() {
        val dataSize = 128 * 1024
        val ds64Payload = ByteArrayOutputStream().apply {
            write(int64LE(0L)) // riffSize (unused)
            write(int64LE(dataSize.toLong())) // dataSize
            write(int64LE(0L)) // sampleCount
            write(int32LE(0)) // tableLength
        }.toByteArray()
        val frontApic = buildApicFrame(mime = "image/jpeg", picType = 3, desc = "", image = frontJpeg)
        val rf64Body = ByteArrayOutputStream().apply {
            write("WAVE".toByteArray(Charsets.US_ASCII))
            write(riffChunk("ds64", ds64Payload))
            write("data".toByteArray(Charsets.US_ASCII))
            write(int32LE(-1)) // 0xFFFFFFFF -> look up ds64 dataSize
            write(ByteArray(dataSize))
            write(riffChunk("id3 ", buildId3Header(3, frontApic.size) + frontApic))
        }.toByteArray()
        val rf64 = ByteArrayOutputStream().apply {
            write("RF64".toByteArray(Charsets.US_ASCII))
            write(int32LE(-1))
            write(rf64Body)
        }.toByteArray()

        val channel = CountingChannel(rf64)
        assertArrayEquals(frontJpeg, WavEmbeddedArtworkReader.extract(channel))
        assertTrue(
            "RF64 must seek past data chunk using ds64 size; read=${channel.bytesRead}",
            channel.bytesRead < 2_048L,
        )
    }

    @Test
    fun `extracts ID3v2_2 PIC and ID3v2_4 DLI+unsync frames and ignores non-WAV or URL APIC`() {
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
        assertArrayEquals(frontJpeg, WavEmbeddedArtworkReader.extract(v22Wav))

        // ID3v2.4 APIC with Data Length Indicator (0x0001) + frame unsync (0x0002)
        val rawPayload = ByteArrayOutputStream().apply {
            write(0x00)
            write("image/jpeg".toByteArray(Charsets.US_ASCII))
            write(0x00)
            write(0x03)
            write(0x00)
            write(frontJpeg)
        }.toByteArray()
        val dliAndPayload = ByteArrayOutputStream().apply {
            write(synchsafe32(rawPayload.size))
            write(unsync(rawPayload))
        }.toByteArray()
        val v24Frame = ByteArrayOutputStream().apply {
            write("APIC".toByteArray(Charsets.US_ASCII))
            write(synchsafe32(dliAndPayload.size))
            write(byteArrayOf(0x00, 0x03)) // unsync + data length indicator
            write(dliAndPayload)
        }.toByteArray()
        val v24Wav = buildRiffWave(
            riffChunk("id3 ", buildId3Header(4, v24Frame.size) + v24Frame),
        )
        assertArrayEquals(frontJpeg, WavEmbeddedArtworkReader.extract(v24Wav))

        val urlApic = buildApicFrame(mime = "-->", picType = 3, desc = "", image = "https://example.com/a.jpg".toByteArray())
        val urlWav = buildRiffWave(riffChunk("id3 ", buildId3Header(3, urlApic.size) + urlApic))
        assertNull(WavEmbeddedArtworkReader.extract(urlWav))
        assertNull(WavEmbeddedArtworkReader.extract("fLaC000000000000".toByteArray()))
        assertNull(WavEmbeddedArtworkReader.extract(buildRiffWave(riffChunk("data", ByteArray(64)))))
    }

    @Test
    fun `rejects oversized artwork frame without allocating and returns null on non-seekable channel`() {
        val oversizedFrameSize = WavEmbeddedArtworkReader.MAX_ARTWORK_FRAME_BYTES + 64
        val fakeId3ChunkSize = 10 + 10 + oversizedFrameSize
        val headerOnlyPrefix = ByteArrayOutputStream().apply {
            write("RIFF".toByteArray(Charsets.US_ASCII))
            write(int32LE(4 + 8 + fakeId3ChunkSize))
            write("WAVE".toByteArray(Charsets.US_ASCII))
            write("id3 ".toByteArray(Charsets.US_ASCII))
            write(int32LE(fakeId3ChunkSize))
            write(buildId3Header(3, 10 + oversizedFrameSize))
            write("APIC".toByteArray(Charsets.US_ASCII))
            write(int32BE(oversizedFrameSize))
            write(byteArrayOf(0x00, 0x00))
        }.toByteArray()

        val virtualOversized = VirtualTailChannel(
            prefix = headerOnlyPrefix,
            totalSize = headerOnlyPrefix.size.toLong() + oversizedFrameSize.toLong(),
        )
        assertNull(WavEmbeddedArtworkReader.extract(virtualOversized))
        assertTrue(
            "Oversized frame must be skipped without reading its payload; read=${virtualOversized.bytesRead}",
            virtualOversized.bytesRead <= headerOnlyPrefix.size.toLong(),
        )

        val nonSeekable = object : SeekableByteChannel {
            override fun isOpen(): Boolean = true
            override fun close() = Unit
            override fun read(dst: ByteBuffer): Int = throw IOException("ESPIPE")
            override fun write(src: ByteBuffer): Int = throw UnsupportedOperationException()
            override fun position(): Long = throw IOException("ESPIPE")
            override fun position(newPosition: Long): SeekableByteChannel = throw IOException("ESPIPE")
            override fun size(): Long = throw IOException("ESPIPE")
            override fun truncate(size: Long): SeekableByteChannel = throw UnsupportedOperationException()
        }
        assertNull(WavEmbeddedArtworkReader.extract(nonSeekable))
    }

    @Test
    fun `extracts trailing ID3v2 Front Cover APIC from DSF including 2MB cover without reading DSD payload`() {
        val dsdPayloadSize = 512 * 1024
        val twoMbJpeg = ByteArray(2 * 1024 * 1024).apply {
            frontJpeg.copyInto(this, 0)
            this[size - 2] = 0xFF.toByte()
            this[size - 1] = 0xD9.toByte()
        }
        val apic = buildApicFrame(mime = "image/jpeg", picType = 3, desc = "", image = twoMbJpeg)
        val id3Tag = buildId3Header(3, apic.size) + apic
        val dsf = buildDsf(dsdPayloadBytes = dsdPayloadSize, trailingId3 = id3Tag)

        val channel = CountingChannel(dsf)
        val extracted = WavEmbeddedArtworkReader.extract(channel)
        assertArrayEquals(twoMbJpeg, extracted)
        assertTrue(
            "DSF artwork read must seek past 512KB DSD sample payload; read=${channel.bytesRead}",
            channel.bytesRead < id3Tag.size + 1_024L,
        )

        val dsfNoMeta = buildDsf(dsdPayloadBytes = 4096, trailingId3 = null)
        assertNull(WavEmbeddedArtworkReader.extract(dsfNoMeta))
    }

    @Test
    fun `extracts ID3 chunk Front Cover APIC from DFF without reading DSD sample payload`() {
        val dsdPayloadSize = 256 * 1024
        val apic = buildApicFrame(mime = "image/jpeg", picType = 3, desc = "", image = frontJpeg)
        val id3Tag = buildId3Header(3, apic.size) + apic
        val dff = buildDff(dsdPayloadBytes = dsdPayloadSize, id3ChunkPayload = id3Tag)

        val channel = CountingChannel(dff)
        val extracted = WavEmbeddedArtworkReader.extract(channel)
        assertArrayEquals(frontJpeg, extracted)
        assertTrue(
            "DFF artwork read must seek past 256KB DSD sample payload; read=${channel.bytesRead}",
            channel.bytesRead < 2_048L,
        )
    }

    @Test
    fun `extractFromFileUriOrPath resolves absolute paths, file URIs, and rejects unsupported URIs`() {
        val tempDir = Files.createTempDirectory("wav-artwork-reader-test").toFile()
        try {
            val frontApic = buildApicFrame(mime = "image/jpeg", picType = 3, desc = "", image = frontJpeg)
            val wav = buildRiffWave(
                riffChunk("data", ByteArray(4096)),
                riffChunk("id3 ", buildId3Header(3, frontApic.size) + frontApic),
            )
            val wavFile = File(tempDir, "track 01 #front.wav").apply { writeBytes(wav) }

            assertArrayEquals(
                frontJpeg,
                WavEmbeddedArtworkReader.extractFromFileUriOrPath(wavFile.absolutePath),
            )
            assertArrayEquals(
                frontJpeg,
                WavEmbeddedArtworkReader.extractFromFileUriOrPath(wavFile.toURI().toString()),
            )
            assertArrayEquals(
                frontJpeg,
                WavEmbeddedArtworkReader.extractFromFileUriOrPath("file://${wavFile.absolutePath}"),
            )
            assertArrayEquals(
                frontJpeg,
                WavEmbeddedArtworkReader.extractFromFileUriOrPath("FILE://${wavFile.absolutePath}"),
            )

            assertNull(WavEmbeddedArtworkReader.extractFromFileUriOrPath(tempDir.absolutePath))
            assertNull(WavEmbeddedArtworkReader.extractFromFileUriOrPath(File(tempDir, "missing.wav").absolutePath))
            assertNull(WavEmbeddedArtworkReader.extractFromFileUriOrPath("content://media/external/audio/media/42"))
            assertNull(WavEmbeddedArtworkReader.extractFromFileUriOrPath("https://example.com/song.wav"))
            assertNull(WavEmbeddedArtworkReader.extractFromFileUriOrPath(""))
            assertNull(WavEmbeddedArtworkReader.extractFromFileUriOrPath("file://"))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    private fun buildDsf(dsdPayloadBytes: Int, trailingId3: ByteArray?): ByteArray {
        val dataChunkSize = 12L + dsdPayloadBytes.toLong()
        val id3Pointer = if (trailingId3 != null) 28L + 52L + dataChunkSize else 0L
        val totalSize = 28L + 52L + dataChunkSize + (trailingId3?.size?.toLong() ?: 0L)
        return ByteArrayOutputStream().apply {
            // DSD chunk (28 bytes)
            write("DSD ".toByteArray(Charsets.US_ASCII))
            write(int64LE(28L))
            write(int64LE(totalSize))
            write(int64LE(id3Pointer))
            // fmt chunk (52 bytes)
            write("fmt ".toByteArray(Charsets.US_ASCII))
            write(int64LE(52L))
            write(int32LE(1)) // format version
            write(int32LE(0)) // format ID (DSD raw)
            write(int32LE(2)) // stereo channel type
            write(int32LE(2)) // channel count
            write(int32LE(2_822_400)) // DSD64
            write(int32LE(1)) // bits per sample
            write(int64LE(dsdPayloadBytes.toLong() * 4L))
            write(int32LE(4096)) // block size per channel
            write(int32LE(0)) // reserved
            // data chunk
            write("data".toByteArray(Charsets.US_ASCII))
            write(int64LE(dataChunkSize))
            write(ByteArray(dsdPayloadBytes))
            if (trailingId3 != null) write(trailingId3)
        }.toByteArray()
    }

    private fun buildDff(dsdPayloadBytes: Int, id3ChunkPayload: ByteArray): ByteArray {
        fun dffChunk(id: String, payload: ByteArray): ByteArray = ByteArrayOutputStream().apply {
            write(id.toByteArray(Charsets.US_ASCII))
            write(int64BE(payload.size.toLong()))
            write(payload)
            if ((payload.size and 1) == 1) write(0)
        }.toByteArray()

        val propBody = ByteArrayOutputStream().apply {
            write("SND ".toByteArray(Charsets.US_ASCII))
            write(dffChunk("FS  ", int32BE(2_822_400)))
            write(dffChunk("CHNL", byteArrayOf(0, 2) + "SLFTSRGT".toByteArray(Charsets.US_ASCII)))
            write(dffChunk("CMPR", "DSD ".toByteArray(Charsets.US_ASCII) + byteArrayOf(0)))
        }.toByteArray()
        val formBody = ByteArrayOutputStream().apply {
            write("DSD ".toByteArray(Charsets.US_ASCII))
            write(dffChunk("PROP", propBody))
            write(dffChunk("DSD ", ByteArray(dsdPayloadBytes)))
            write(dffChunk("ID3 ", id3ChunkPayload))
        }.toByteArray()
        return ByteArrayOutputStream().apply {
            write("FRM8".toByteArray(Charsets.US_ASCII))
            write(int64BE(formBody.size.toLong()))
            write(formBody)
        }.toByteArray()
    }

    private fun int64BE(v: Long): ByteArray = ByteArray(8) { idx ->
        ((v ushr ((7 - idx) * 8)) and 0xFFL).toByte()
    }

    private fun unsync(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(data.size + 16)
        for (i in data.indices) {
            val b = data[i]
            out.write(b.toInt() and 0xFF)
            if (b == 0xFF.toByte() && i + 1 < data.size &&
                ((data[i + 1].toInt() and 0xE0) == 0xE0 || data[i + 1] == 0x00.toByte())
            ) {
                out.write(0x00)
            }
        }
        return out.toByteArray()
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

    private fun synchsafe32(v: Int): ByteArray = byteArrayOf(
        ((v ushr 21) and 0x7F).toByte(),
        ((v ushr 14) and 0x7F).toByte(),
        ((v ushr 7) and 0x7F).toByte(),
        (v and 0x7F).toByte(),
    )

    private fun int32LE(v: Int): ByteArray = byteArrayOf(
        (v and 0xFF).toByte(), ((v ushr 8) and 0xFF).toByte(),
        ((v ushr 16) and 0xFF).toByte(), ((v ushr 24) and 0xFF).toByte(),
    )

    private fun int64LE(v: Long): ByteArray = ByteArray(8) { idx ->
        ((v ushr (idx * 8)) and 0xFFL).toByte()
    }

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

    private class VirtualTailChannel(
        private val prefix: ByteArray,
        private val totalSize: Long,
    ) : SeekableByteChannel {
        private var open = true
        private var pos = 0L
        var bytesRead: Long = 0L

        override fun isOpen(): Boolean = open
        override fun close() { open = false }
        override fun read(dst: ByteBuffer): Int {
            if (pos >= totalSize) return -1
            var count = 0
            while (dst.hasRemaining() && pos < totalSize) {
                val b = if (pos < prefix.size) prefix[pos.toInt()] else 0
                dst.put(b)
                pos++
                count++
            }
            bytesRead += count.toLong()
            return count
        }
        override fun write(src: ByteBuffer): Int = throw UnsupportedOperationException()
        override fun position(): Long = pos
        override fun position(newPosition: Long): SeekableByteChannel {
            require(newPosition in 0L..totalSize)
            pos = newPosition
            return this
        }
        override fun size(): Long = totalSize
        override fun truncate(size: Long): SeekableByteChannel = throw UnsupportedOperationException()
    }
}
