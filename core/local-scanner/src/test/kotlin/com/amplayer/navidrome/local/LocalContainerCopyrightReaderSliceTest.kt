package com.amplayer.navidrome.local

import java.io.ByteArrayOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalContainerCopyrightReaderSliceTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `resolveLogicalFileSlice handles bounded, UNKNOWN_LENGTH, clamped, and invalid bounds`() {
        assertEquals(
            LogicalFileSlice(startOffset = 64L, length = 128L),
            resolveLogicalFileSlice(startOffset = 64L, declaredLength = 128L, physicalSize = 512L),
        )
        // AssetFileDescriptor.UNKNOWN_LENGTH == -1L spans from startOffset to EOF
        assertEquals(
            LogicalFileSlice(startOffset = 64L, length = 448L),
            resolveLogicalFileSlice(startOffset = 64L, declaredLength = -1L, physicalSize = 512L),
        )
        // Oversized declaredLength clamps to physicalSize - startOffset
        assertEquals(
            LogicalFileSlice(startOffset = 400L, length = 112L),
            resolveLogicalFileSlice(startOffset = 400L, declaredLength = 1_000L, physicalSize = 512L),
        )
        // Invalid offsets / empty slices return null
        assertNull(resolveLogicalFileSlice(startOffset = 512L, declaredLength = 10L, physicalSize = 512L))
        assertNull(resolveLogicalFileSlice(startOffset = 600L, declaredLength = -1L, physicalSize = 512L))
        assertNull(resolveLogicalFileSlice(startOffset = -1L, declaredLength = 100L, physicalSize = 512L))
        assertNull(resolveLogicalFileSlice(startOffset = 0L, declaredLength = 0L, physicalSize = 512L))
        assertNull(resolveLogicalFileSlice(startOffset = 0L, declaredLength = 10L, physicalSize = 0L))
    }

    @Test
    fun `reads embedded FLAC slice between prefix and suffix decoy files without cross-reading`() {
        val prefixDecoy = buildFlac(listOf("COPYRIGHT=℗ 1999 Prefix Decoy"))
        val targetSlice = buildFlac(listOf("TITLE=Target", "COPYRIGHT=℗ 2025 Target Slice"))
        val suffixDecoy = buildFlac(listOf("COPYRIGHT=℗ 2099 Suffix Decoy"))
        val container = tempFolder.newFile("flac-pack.bin").apply {
            writeBytes(prefixDecoy + targetSlice + suffixDecoy)
        }

        RandomAccessFile(container, "r").use { raf ->
            val channel = raf.channel
            channel.position(13L)

            val actual = LocalContainerCopyrightReader.read(
                channel = channel,
                startOffset = prefixDecoy.size.toLong(),
                length = targetSlice.size.toLong(),
            )

            assertEquals("℗ 2025 Target Slice", actual)
            assertEquals(13L, channel.position())
        }
    }

    @Test
    fun `copyright-less slice does not leak decoy copyright from suffix`() {
        val prefixDecoy = buildMp4(mdatSize = 64, copyright = "℗ 1999 Prefix Decoy")
        val emptyTarget = buildMp4(mdatSize = 64, copyright = null)
        val suffixDecoy = buildMp4(mdatSize = 64, copyright = "℗ 2099 Suffix Decoy")
        val container = tempFolder.newFile("mp4-no-leak.bin").apply {
            writeBytes(prefixDecoy + emptyTarget + suffixDecoy)
        }

        RandomAccessFile(container, "r").use { raf ->
            val actual = LocalContainerCopyrightReader.read(
                channel = raf.channel,
                startOffset = prefixDecoy.size.toLong(),
                length = emptyTarget.size.toLong(),
            )
            assertNull(actual)
        }
    }

    @Test
    fun `reads non-faststart MP4 slice larger than 4 MiB stream limit between decoys`() {
        val prefixDecoy = buildMp4(mdatSize = 32, copyright = "℗ 2001 Prefix MP4")
        val largeMdatBytes = 5 * 1024 * 1024 // Exceeds StreamSource's 4 MiB cap
        val targetSlice = buildMp4(mdatSize = largeMdatBytes, copyright = "℗ 2026 Late Moov Slice")
        val suffixDecoy = buildMp4(mdatSize = 32, copyright = "℗ 2099 Suffix MP4")

        val container = tempFolder.newFile("mp4-late-moov-pack.bin").apply {
            outputStream().use { out ->
                out.write(prefixDecoy)
                out.write(targetSlice)
                out.write(suffixDecoy)
            }
        }

        RandomAccessFile(container, "r").use { raf ->
            val channel = raf.channel
            channel.position(7L)

            val actual = LocalContainerCopyrightReader.read(
                channel = channel,
                startOffset = prefixDecoy.size.toLong(),
                length = targetSlice.size.toLong(),
            )

            assertEquals("℗ 2026 Late Moov Slice", actual)
            assertEquals(7L, channel.position())
        }
    }

    @Test
    fun `reads embedded WAV slice between prefix and suffix decoys via both copyright and WAV readers`() {
        val prefixDecoy = buildWav(pcmBytes = ByteArray(128), copyright = "© 1990 Prefix WAV")
        val targetSlice = buildWav(pcmBytes = ByteArray(4096), copyright = "℗ 2025 Target WAV Slice")
        val suffixDecoy = buildWav(pcmBytes = ByteArray(128), copyright = "© 2099 Suffix WAV")
        val container = tempFolder.newFile("wav-pack.bin").apply {
            writeBytes(prefixDecoy + targetSlice + suffixDecoy)
        }

        RandomAccessFile(container, "r").use { raf ->
            val channel = raf.channel
            channel.position(19L)

            val copyright = LocalContainerCopyrightReader.read(
                channel = channel,
                startOffset = prefixDecoy.size.toLong(),
                length = targetSlice.size.toLong(),
            )
            assertEquals("℗ 2025 Target WAV Slice", copyright)
            assertEquals(19L, channel.position())

            val wavTags = WavRiffTagReader.read(
                channel = channel,
                startOffset = prefixDecoy.size.toLong(),
                length = targetSlice.size.toLong(),
            )
            assertEquals("℗ 2025 Target WAV Slice", wavTags?.copyright)
            assertEquals(19L, channel.position())
        }
    }

    @Test
    fun `streaming fallback continues working for non-seekable InputStream`() {
        val flac = buildFlac(listOf("COPYRIGHT=℗ 2024 Stream Fallback"))
        assertEquals(
            "℗ 2024 Stream Fallback",
            LocalContainerCopyrightReader.read(flac.inputStream()),
        )
    }

    private fun buildFlac(comments: List<String>): ByteArray {
        val vc = ByteArrayOutputStream().apply {
            val vendor = "WeiloXSliceTest".toByteArray(Charsets.UTF_8)
            write(le32(vendor.size))
            write(vendor)
            write(le32(comments.size))
            for (comment in comments) {
                val bytes = comment.toByteArray(Charsets.UTF_8)
                write(le32(bytes.size))
                write(bytes)
            }
        }.toByteArray()

        return ByteArrayOutputStream().apply {
            write("fLaC".toByteArray(Charsets.US_ASCII))
            write(0x84) // Last block + VORBIS_COMMENT
            write((vc.size ushr 16) and 0xFF)
            write((vc.size ushr 8) and 0xFF)
            write(vc.size and 0xFF)
            write(vc)
        }.toByteArray()
    }

    private fun buildMp4(mdatSize: Int, copyright: String?): ByteArray {
        val ftyp = mp4Box("ftyp", "M4A ".toByteArray(Charsets.US_ASCII) + ByteArray(8))
        val mdat = mp4Box("mdat", ByteArray(mdatSize))
        val moovPayload = if (copyright != null) {
            val dataPayload = be32(1) + ByteArray(4) + copyright.toByteArray(Charsets.UTF_8)
            val ilst = mp4Box("ilst", mp4Box("cprt", mp4Box("data", dataPayload)))
            val meta = mp4Box("meta", ByteArray(4) + ilst)
            mp4Box("udta", meta)
        } else {
            mp4Box("udta", ByteArray(0))
        }
        val moov = mp4Box("moov", moovPayload)
        return ftyp + mdat + moov
    }

    private fun buildWav(pcmBytes: ByteArray, copyright: String): ByteArray {
        val chunks = ByteArrayOutputStream()
        val fmt = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(1)
            .putShort(2)
            .putInt(44_100)
            .putInt(176_400)
            .putShort(4)
            .putShort(16)
            .array()
        writeRiffChunk(chunks, "fmt ", fmt)
        writeRiffChunk(chunks, "data", pcmBytes)

        val listBody = ByteArrayOutputStream().apply {
            write("INFO".toByteArray(Charsets.US_ASCII))
            writeRiffChunk(this, "ICOP", copyright.toByteArray(Charsets.UTF_8) + byteArrayOf(0))
        }.toByteArray()
        writeRiffChunk(chunks, "LIST", listBody)

        val body = chunks.toByteArray()
        return "RIFF".toByteArray(Charsets.US_ASCII) +
            le32(4 + body.size) +
            "WAVE".toByteArray(Charsets.US_ASCII) +
            body
    }

    private fun writeRiffChunk(out: ByteArrayOutputStream, id: String, payload: ByteArray) {
        out.write(id.toByteArray(Charsets.US_ASCII))
        out.write(le32(payload.size))
        out.write(payload)
        if ((payload.size and 1) == 1) out.write(0)
    }

    private fun mp4Box(type: String, payload: ByteArray): ByteArray =
        be32(8 + payload.size) + type.toByteArray(Charsets.ISO_8859_1) + payload

    private fun le32(v: Int): ByteArray = byteArrayOf(
        (v and 0xFF).toByte(),
        ((v ushr 8) and 0xFF).toByte(),
        ((v ushr 16) and 0xFF).toByte(),
        ((v ushr 24) and 0xFF).toByte(),
    )

    private fun be32(v: Int): ByteArray = byteArrayOf(
        ((v ushr 24) and 0xFF).toByte(),
        ((v ushr 16) and 0xFF).toByte(),
        ((v ushr 8) and 0xFF).toByte(),
        (v and 0xFF).toByte(),
    )
}
