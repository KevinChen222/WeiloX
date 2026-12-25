package com.amplayer.navidrome.core.mediacontainer

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DsdContainerAndArtworkRegressionTest {

    private val validJpeg = byteArrayOf(
        0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(),
        0x00, 0x10, 'J'.code.toByte(), 'F'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(),
        0x01, 0x02, 0x03, 0x04, 0xFF.toByte(), 0xD9.toByte(),
    )
    private val validPng = byteArrayOf(
        0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(),
        0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D,
    )
    private val validWebp = "RIFF\u0010\u0000\u0000\u0000WEBPVP8 ".toByteArray(Charsets.ISO_8859_1)
    private val validGif = "GIF89a\u0001\u0000\u0001\u0000\u0000\u0000".toByteArray(Charsets.ISO_8859_1)

    @Test
    fun `preserves exact 44_1kHz and 48kHz DSD family sample rates across DSF and DFF`() {
        val rateCases = listOf(
            2_822_400 to "DSD64",
            5_644_800 to "DSD128",
            11_289_600 to "DSD256",
            22_579_200 to "DSD512",
            3_072_000 to "DSD64",
            6_144_000 to "DSD128",
            12_288_000 to "DSD256",
            24_576_000 to "DSD512",
        )
        for ((rateHz, expectedLabel) in rateCases) {
            val dsf = buildDsf(sampleRateHz = rateHz, channels = 2, sampleCountPerChannel = rateHz.toLong() * 5L)
            val parsedDsf = checkNotNull(DsdAudioHeaderReader.read(dsd = dsf))
            assertEquals("DSF rate $rateHz", rateHz, parsedDsf.samplingRateHz)
            assertEquals("DSF label $rateHz", expectedLabel, parsedDsf.dsdRateLabel)
            assertEquals(1, parsedDsf.bitsPerSample)
            assertEquals(5_000L, parsedDsf.durationMs)

            val dff = buildDff(sampleRateHz = rateHz, channels = 2, soundBytes = rateHz.toLong() * 2L / 8L)
            val parsedDff = checkNotNull(DsdAudioHeaderReader.read(dff))
            assertEquals("DFF rate $rateHz", rateHz, parsedDff.samplingRateHz)
            assertEquals("DFF label $rateHz", expectedLabel, parsedDff.dsdRateLabel)
            assertEquals(1_000L, parsedDff.durationMs)
        }
    }

    @Test
    fun `recovers DSF trailing ID3 when id3Pointer is zero or declared totalFileSize exceeds actual file length`() {
        val frontApic = buildApicFrame(mime = "image/jpeg", picType = 3, image = validJpeg)
        val id3Tag = buildId3v23Tag(frontApic)

        // Case 1: id3Pointer == 0 and ID3 appended directly after data chunk
        val dsfZeroPtrDirect = buildDsf(
            sampleRateHz = 2_822_400,
            channels = 2,
            sampleCountPerChannel = 2_822_400L,
            id3Tag = id3Tag,
            writeZeroId3Pointer = true,
        )
        val parsedDirect = checkNotNull(DsdAudioHeaderReader.read(dsfZeroPtrDirect))
        assertNotNull(parsedDirect.id3Offset)
        assertArrayEquals(validJpeg, WavEmbeddedArtworkReader.extract(dsfZeroPtrDirect))

        // Case 2: id3Pointer == 0 with extra zero padding before appended ID3 in EOF tail window
        val dsfZeroPtrTail = buildDsf(
            sampleRateHz = 2_822_400,
            channels = 2,
            sampleCountPerChannel = 2_822_400L,
            id3Tag = id3Tag,
            writeZeroId3Pointer = true,
            paddingBeforeId3 = 512,
        )
        val parsedTail = checkNotNull(DsdAudioHeaderReader.read(dsfZeroPtrTail))
        assertNotNull(parsedTail.id3Offset)
        assertArrayEquals(validJpeg, WavEmbeddedArtworkReader.extract(dsfZeroPtrTail))

        // Case 3: declared totalFileSize inflated beyond actual file size is clamped cleanly
        val dsfInflatedTotal = buildDsf(
            sampleRateHz = 2_822_400,
            channels = 2,
            sampleCountPerChannel = 2_822_400L,
            id3Tag = id3Tag,
            overrideTotalFileSize = 999_999_999L,
        )
        val parsedInflated = checkNotNull(DsdAudioHeaderReader.read(dsfInflatedTotal))
        assertNotNull(parsedInflated.id3Offset)
        assertEquals(dsfInflatedTotal.size.toLong() - parsedInflated.id3Offset!!, parsedInflated.id3Size)
        assertArrayEquals(validJpeg, WavEmbeddedArtworkReader.extract(dsfInflatedTotal))
    }

    @Test
    fun `matches DFF lowercase id3 chunk and post-FRM8 appended raw and wrapped ID3 blocks`() {
        val frontApic = buildApicFrame(mime = "image/png", picType = 3, image = validPng)
        val id3Tag = buildId3v23Tag(frontApic)

        // 1. Lowercase "id3 " chunk inside FRM8
        val dffLower = buildDff(
            sampleRateHz = 2_822_400,
            channels = 2,
            soundBytes = 128L,
            insideId3ChunkId = "id3 ",
            insideId3Payload = id3Tag,
        )
        val parsedLower = checkNotNull(DsdAudioHeaderReader.read(dffLower))
        assertNotNull(parsedLower.id3Offset)
        assertArrayEquals(validPng, WavEmbeddedArtworkReader.extract(dffLower))

        // 2. Post-FRM8 raw ID3 tag appended after FRM8 formEnd
        val dffPostRaw = buildDff(
            sampleRateHz = 2_822_400,
            channels = 2,
            soundBytes = 128L,
            postFrm8Suffix = id3Tag,
        )
        val parsedPostRaw = checkNotNull(DsdAudioHeaderReader.read(dffPostRaw))
        assertNotNull(parsedPostRaw.id3Offset)
        assertArrayEquals(validPng, WavEmbeddedArtworkReader.extract(dffPostRaw))

        // 3. Post-FRM8 wrapped "ID3 " chunk (with 1-byte odd-size pad before chunk)
        val wrappedChunk = ByteArrayOutputStream().apply {
            write(0x00) // optional alignment pad byte
            write("id3 ".toByteArray(Charsets.ISO_8859_1))
            write(be64(id3Tag.size.toLong()))
            write(id3Tag)
        }.toByteArray()
        val dffPostWrapped = buildDff(
            sampleRateHz = 2_822_400,
            channels = 2,
            soundBytes = 128L,
            postFrm8Suffix = wrappedChunk,
        )
        val parsedPostWrapped = checkNotNull(DsdAudioHeaderReader.read(dffPostWrapped))
        assertNotNull(parsedPostWrapped.id3Offset)
        assertArrayEquals(validPng, WavEmbeddedArtworkReader.extract(dffPostWrapped))
    }

    @Test
    fun `skips corrupted front cover APIC cleanly and falls back to valid sibling image or null`() {
        val corruptedBytes = "NOT_AN_IMAGE_PAYLOAD_1234567890".toByteArray(Charsets.US_ASCII)
        val badFront = buildApicFrame(mime = "image/jpeg", picType = 3, image = corruptedBytes)
        val goodBackPng = buildApicFrame(mime = "image/png", picType = 4, image = validPng)
        val dsfMixed = buildDsf(
            sampleRateHz = 2_822_400,
            channels = 2,
            sampleCountPerChannel = 2_822_400L,
            id3Tag = buildId3v23Tag(badFront + goodBackPng),
        )
        assertArrayEquals(validPng, WavEmbeddedArtworkReader.extract(dsfMixed))

        // All corrupted APIC frames must return null rather than corrupt bytes
        val dsfAllCorrupt = buildDsf(
            sampleRateHz = 2_822_400,
            channels = 2,
            sampleCountPerChannel = 2_822_400L,
            id3Tag = buildId3v23Tag(badFront),
        )
        assertNull(WavEmbeddedArtworkReader.extract(dsfAllCorrupt))

        // WebP and GIF signatures are accepted cleanly
        val dsfWebp = buildDsf(
            sampleRateHz = 2_822_400,
            channels = 2,
            sampleCountPerChannel = 2_822_400L,
            id3Tag = buildId3v23Tag(buildApicFrame(mime = "image/webp", picType = 3, image = validWebp)),
        )
        assertArrayEquals(validWebp, WavEmbeddedArtworkReader.extract(dsfWebp))

        val dsfGif = buildDsf(
            sampleRateHz = 2_822_400,
            channels = 2,
            sampleCountPerChannel = 2_822_400L,
            id3Tag = buildId3v23Tag(buildApicFrame(mime = "image/gif", picType = 3, image = validGif)),
        )
        assertArrayEquals(validGif, WavEmbeddedArtworkReader.extract(dsfGif))

        // maxArtworkBytes limit is enforced cleanly
        val largeJpeg = validJpeg + ByteArray(4_096) { 0x11 }
        val dsfBounded = buildDsf(
            sampleRateHz = 2_822_400,
            channels = 2,
            sampleCountPerChannel = 2_822_400L,
            id3Tag = buildId3v23Tag(buildApicFrame(mime = "image/jpeg", picType = 3, image = largeJpeg)),
        )
        assertNull(WavEmbeddedArtworkReader.extract(dsfBounded, maxArtworkBytes = 1_024))
        assertArrayEquals(largeJpeg, WavEmbeddedArtworkReader.extract(dsfBounded, maxArtworkBytes = 8_192))

        // Validator direct checks
        assertTrue(EmbeddedImageSignatureValidator.isValidImagePayload(validJpeg))
        assertTrue(EmbeddedImageSignatureValidator.isValidImagePayload(validPng))
        assertTrue(EmbeddedImageSignatureValidator.isValidImagePayload(validWebp))
        assertTrue(EmbeddedImageSignatureValidator.isValidImagePayload(validGif))
        assertFalse(EmbeddedImageSignatureValidator.isValidImagePayload(corruptedBytes))
    }

    private fun DsdAudioHeaderReader.read(dsd: ByteArray): DsdAudioHeader? = read(dsd)

    private fun buildDsf(
        sampleRateHz: Int,
        channels: Int,
        sampleCountPerChannel: Long,
        id3Tag: ByteArray? = null,
        writeZeroId3Pointer: Boolean = false,
        paddingBeforeId3: Int = 0,
        overrideTotalFileSize: Long? = null,
    ): ByteArray {
        val dataSize = 64
        val dataEnd = 28L + 52L + 12L + dataSize
        val id3Offset = when {
            id3Tag == null || writeZeroId3Pointer -> 0L
            else -> dataEnd + paddingBeforeId3
        }
        val actualTotal = dataEnd + paddingBeforeId3 + (id3Tag?.size?.toLong() ?: 0L)
        val out = ByteArrayOutputStream()
        fun le32(v: Int) = out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array())
        fun le64(v: Long) = out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(v).array())

        out.write("DSD ".toByteArray(Charsets.ISO_8859_1))
        le64(28L)
        le64(overrideTotalFileSize ?: actualTotal)
        le64(id3Offset)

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

        out.write("data".toByteArray(Charsets.ISO_8859_1))
        le64(12L + dataSize)
        out.write(ByteArray(dataSize))
        if (paddingBeforeId3 > 0) out.write(ByteArray(paddingBeforeId3))
        if (id3Tag != null) out.write(id3Tag)
        return out.toByteArray()
    }

    private fun buildDff(
        sampleRateHz: Int,
        channels: Int,
        soundBytes: Long,
        insideId3ChunkId: String? = null,
        insideId3Payload: ByteArray? = null,
        postFrm8Suffix: ByteArray? = null,
    ): ByteArray {
        val propBody = ByteArrayOutputStream().apply {
            write("SND ".toByteArray(Charsets.ISO_8859_1))
            write("FS  ".toByteArray(Charsets.ISO_8859_1))
            write(be64(4L))
            write(be32(sampleRateHz))
            write("CHNL".toByteArray(Charsets.ISO_8859_1))
            write(be64(2L + channels * 4L))
            write(be16(channels))
            repeat(channels) { write("SLFT".toByteArray(Charsets.ISO_8859_1)) }
        }.toByteArray()

        val chunks = ByteArrayOutputStream().apply {
            write("FVER".toByteArray(Charsets.ISO_8859_1))
            write(be64(4L))
            write(be32(0x01050000))
            write("PROP".toByteArray(Charsets.ISO_8859_1))
            write(be64(propBody.size.toLong()))
            write(propBody)
            if ((propBody.size and 1) == 1) write(0)
            write("DSD ".toByteArray(Charsets.ISO_8859_1))
            write(be64(soundBytes))
            write(ByteArray(soundBytes.toInt()))
            if ((soundBytes and 1L) == 1L) write(0)
            if (insideId3ChunkId != null && insideId3Payload != null) {
                write(insideId3ChunkId.toByteArray(Charsets.ISO_8859_1))
                write(be64(insideId3Payload.size.toLong()))
                write(insideId3Payload)
                if ((insideId3Payload.size and 1) == 1) write(0)
            }
        }.toByteArray()

        return ByteArrayOutputStream().apply {
            write("FRM8".toByteArray(Charsets.ISO_8859_1))
            write(be64(4L + chunks.size.toLong()))
            write("DSD ".toByteArray(Charsets.ISO_8859_1))
            write(chunks)
            if (postFrm8Suffix != null) write(postFrm8Suffix)
        }.toByteArray()
    }

    private fun buildApicFrame(mime: String, picType: Int, image: ByteArray, desc: String = ""): ByteArray {
        val payload = ByteArrayOutputStream().apply {
            write(0x00)
            write(mime.toByteArray(Charsets.ISO_8859_1))
            write(0x00)
            write(picType)
            write(desc.toByteArray(Charsets.ISO_8859_1))
            write(0x00)
            write(image)
        }.toByteArray()
        return ByteArrayOutputStream().apply {
            write("APIC".toByteArray(Charsets.US_ASCII))
            write(be32(payload.size))
            write(byteArrayOf(0x00, 0x00))
            write(payload)
        }.toByteArray()
    }

    private fun buildId3v23Tag(body: ByteArray): ByteArray = ByteArrayOutputStream().apply {
        write("ID3".toByteArray(Charsets.US_ASCII))
        write(byteArrayOf(0x03, 0x00, 0x00))
        write(synchsafe32(body.size))
        write(body)
    }.toByteArray()

    private fun be16(v: Int): ByteArray = ByteBuffer.allocate(2).order(ByteOrder.BIG_ENDIAN).putShort(v.toShort()).array()
    private fun be32(v: Int): ByteArray = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(v).array()
    private fun be64(v: Long): ByteArray = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putLong(v).array()
    private fun synchsafe32(size: Int): ByteArray = byteArrayOf(
        ((size ushr 21) and 0x7F).toByte(),
        ((size ushr 14) and 0x7F).toByte(),
        ((size ushr 7) and 0x7F).toByte(),
        (size and 0x7F).toByte(),
    )
}
