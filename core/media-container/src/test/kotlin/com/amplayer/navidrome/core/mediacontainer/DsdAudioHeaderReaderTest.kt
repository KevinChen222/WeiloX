package com.amplayer.navidrome.core.mediacontainer

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class DsdAudioHeaderReaderTest {

    @Test
    fun `parses Sony DSF header for DSD64 and DSD256 with ID3 offset`() {
        val dsd64 = buildDsf(
            sampleRateHz = 2_822_400,
            channels = 2,
            sampleCountPerChannel = 2_822_400L * 120L,
            id3Tag = "ID3\u0003\u0000\u0000\u0000\u0000\u0000\u000a0123456789".toByteArray(Charsets.ISO_8859_1),
        )
        val parsed64 = DsdAudioHeaderReader.read(dsd64)
        assertNotNull(parsed64)
        assertEquals(DsdContainerFormat.DSF, parsed64!!.format)
        assertEquals(2_822_400, parsed64.samplingRateHz)
        assertEquals(2, parsed64.channelCount)
        assertEquals(1, parsed64.bitsPerSample)
        assertEquals(120_000L, parsed64.durationMs)
        assertEquals(5644, parsed64.bitRateKbps)
        assertEquals("DSD64", parsed64.dsdRateLabel)
        assertNotNull(parsed64.id3Offset)

        val dsd256 = buildDsf(
            sampleRateHz = 11_289_600,
            channels = 2,
            sampleCountPerChannel = 11_289_600L * 10L,
            id3Tag = null,
        )
        val parsed256 = DsdAudioHeaderReader.read(dsd256.inputStream())
        assertNotNull(parsed256)
        assertEquals("DSD256", parsed256!!.dsdRateLabel)
        assertEquals(1, parsed256.bitsPerSample)
        assertEquals(10_000L, parsed256.durationMs)
        assertNull(parsed256.id3Offset)
    }

    @Test
    fun `parses Philips DSDIFF DFF header for DSD128 and DSD512 with optional ID3 chunk`() {
        val dsd128 = buildDff(
            sampleRateHz = 5_644_800,
            channels = 2,
            soundBytes = (5_644_800L * 2L) / (8L * 100L), // 10ms = 14,112 bytes
            includeOddSizedPropSubchunk = true,
            includeId3Chunk = true,
        )
        val parsed = DsdAudioHeaderReader.read(dsd128)
        assertNotNull(parsed)
        assertEquals(DsdContainerFormat.DFF, parsed!!.format)
        assertEquals(5_644_800, parsed.samplingRateHz)
        assertEquals(2, parsed.channelCount)
        assertEquals(1, parsed.bitsPerSample)
        assertEquals(10L, parsed.durationMs)
        assertEquals("DSD128", parsed.dsdRateLabel)
        assertFalse(parsed.isCompressed)
        assertNotNull(parsed.id3Offset)

        val dsd512 = buildDff(
            sampleRateHz = 22_579_200,
            channels = 2,
            soundBytes = (22_579_200L * 2L) / (8L * 100L), // 10ms = 56,448 bytes (exact)
        )
        val parsed512 = DsdAudioHeaderReader.read(dsd512.inputStream())
        assertNotNull(parsed512)
        assertEquals("DSD512", parsed512!!.dsdRateLabel)
        assertEquals(10L, parsed512.durationMs)
    }

    private fun buildDsf(
        sampleRateHz: Int,
        channels: Int,
        sampleCountPerChannel: Long,
        id3Tag: ByteArray?,
    ): ByteArray {
        val dataSize = 64
        val id3Offset = if (id3Tag != null) (28L + 52L + 12L + dataSize) else 0L
        val totalSize = 28L + 52L + 12L + dataSize + (id3Tag?.size?.toLong() ?: 0L)

        val out = ByteArrayOutputStream()
        fun le32(v: Int) = out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array())
        fun le64(v: Long) = out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(v).array())

        // DSD chunk (28 bytes)
        out.write("DSD ".toByteArray(Charsets.ISO_8859_1))
        le64(28L)
        le64(totalSize)
        le64(id3Offset)

        // fmt chunk (52 bytes)
        out.write("fmt ".toByteArray(Charsets.ISO_8859_1))
        le64(52L)
        le32(1)
        le32(0)
        le32(channels)
        le32(channels)
        le32(sampleRateHz)
        le32(1)
        le64(sampleCountPerChannel)
        le32(4096)
        le32(0)

        // data chunk
        out.write("data".toByteArray(Charsets.ISO_8859_1))
        le64(12L + dataSize)
        out.write(ByteArray(dataSize))
        if (id3Tag != null) out.write(id3Tag)
        return out.toByteArray()
    }

    private fun buildDff(
        sampleRateHz: Int,
        channels: Int,
        soundBytes: Long,
        includeOddSizedPropSubchunk: Boolean = false,
        includeId3Chunk: Boolean = false,
    ): ByteArray {
        fun be16(v: Int) = ByteBuffer.allocate(2).order(ByteOrder.BIG_ENDIAN).putShort(v.toShort()).array()
        fun be32(v: Int) = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(v).array()
        fun be64(v: Long) = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putLong(v).array()

        val propBody = ByteArrayOutputStream()
        propBody.write("SND ".toByteArray(Charsets.ISO_8859_1))
        // FS
        propBody.write("FS  ".toByteArray(Charsets.ISO_8859_1))
        propBody.write(be64(4L))
        propBody.write(be32(sampleRateHz))
        // CHNL
        propBody.write("CHNL".toByteArray(Charsets.ISO_8859_1))
        propBody.write(be64(2L + channels * 4L))
        propBody.write(be16(channels))
        repeat(channels) { propBody.write("SLFT".toByteArray(Charsets.ISO_8859_1)) }
        // Optional odd-sized subchunk to verify 2-byte alignment
        if (includeOddSizedPropSubchunk) {
            propBody.write("CMPR".toByteArray(Charsets.ISO_8859_1))
            propBody.write(be64(9L))
            propBody.write("DSD \u0004none".toByteArray(Charsets.ISO_8859_1))
            propBody.write(0) // pad byte
        }
        val propBytes = propBody.toByteArray()

        val id3Bytes = if (includeId3Chunk) {
            "ID3\u0003\u0000\u0000\u0000\u0000\u0000\u0004test".toByteArray(Charsets.ISO_8859_1)
        } else {
            null
        }
        val chunks = ByteArrayOutputStream()
        chunks.write("FVER".toByteArray(Charsets.ISO_8859_1))
        chunks.write(be64(4L))
        chunks.write(be32(0x01050000))

        chunks.write("PROP".toByteArray(Charsets.ISO_8859_1))
        chunks.write(be64(propBytes.size.toLong()))
        chunks.write(propBytes)
        if ((propBytes.size and 1) == 1) chunks.write(0)

        chunks.write("DSD ".toByteArray(Charsets.ISO_8859_1))
        chunks.write(be64(soundBytes))
        chunks.write(ByteArray(soundBytes.toInt()))
        if ((soundBytes and 1L) == 1L) chunks.write(0)

        if (id3Bytes != null) {
            chunks.write("ID3 ".toByteArray(Charsets.ISO_8859_1))
            chunks.write(be64(id3Bytes.size.toLong()))
            chunks.write(id3Bytes)
        }

        val body = chunks.toByteArray()
        val frm8 = ByteArrayOutputStream()
        frm8.write("FRM8".toByteArray(Charsets.ISO_8859_1))
        frm8.write(be64(4L + body.size.toLong()))
        frm8.write("DSD ".toByteArray(Charsets.ISO_8859_1))
        frm8.write(body)
        return frm8.toByteArray()
    }
}
