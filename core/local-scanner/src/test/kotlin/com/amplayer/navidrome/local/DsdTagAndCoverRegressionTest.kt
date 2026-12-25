package com.amplayer.navidrome.local

import com.amplayer.navidrome.core.model.ServerId
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DsdTagAndCoverRegressionTest {

    private val validJpeg = byteArrayOf(
        0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(),
        0x00, 0x10, 'J'.code.toByte(), 'F'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(),
        0x01, 0x02, 0x03, 0x04, 0xFF.toByte(), 0xD9.toByte(),
    )

    @Test
    fun `parses tagged DSF with CJK UTF-8 UTF-16 multi-artist composer lyrics and front cover`() {
        val id3Body = ByteArrayOutputStream().apply {
            write(textFrame("TIT2", 3, "夜に駆ける / 星空".toByteArray(Charsets.UTF_8)))
            write(textFrame("TPE1", 1, "YOASOBI".toByteArray(Charsets.UTF_16)))
            write(textFrame("TPE1", 3, "Ayase".toByteArray(Charsets.UTF_8)))
            write(textFrame("TPE2", 3, "YOASOBI Official".toByteArray(Charsets.UTF_8)))
            write(textFrame("TALB", 1, "THE BOOK (SACD)".toByteArray(Charsets.UTF_16)))
            write(textFrame("TRCK", 0, "03/09".toByteArray(Charsets.ISO_8859_1)))
            write(textFrame("TPOS", 0, "2/2".toByteArray(Charsets.ISO_8859_1)))
            write(textFrame("TDRC", 3, "2021-01-06".toByteArray(Charsets.UTF_8)))
            write(textFrame("TCON", 3, "J-Pop".toByteArray(Charsets.UTF_8)))
            write(textFrame("TCOM", 3, "Ayase".toByteArray(Charsets.UTF_8)))
            write(usltFrame("jpn", "沈むように溶けてゆくように"))
            write(apicFrame("image/jpeg", 3, validJpeg))
        }.toByteArray()
        val dsf = buildDsf(sampleRateHz = 2_822_400, channels = 2, id3Tag = buildId3Tag(4, id3Body))

        val extra = checkNotNull(LocalHiFiTagReader.read(dsf, displayName = "03 - Track.dsf"))
        assertEquals("夜に駆ける / 星空", extra.title)
        assertEquals("YOASOBI / Ayase", extra.artist)
        assertEquals("YOASOBI Official", extra.albumArtist)
        assertEquals("THE BOOK (SACD)", extra.album)
        assertEquals(3, extra.trackNumber)
        assertEquals(2, extra.discNumber)
        assertEquals(2021, extra.year)
        assertEquals("J-Pop", extra.genre)
        assertEquals("Ayase", extra.composer)
        assertEquals("沈むように溶けてゆくように", extra.embeddedLyrics)
        assertEquals(true, extra.hasEmbeddedArtwork)
        assertEquals(2_822_400, extra.samplingRateHz)
        assertEquals(1, extra.bitDepth)
        assertEquals(2, extra.channelCount)
    }

    @Test
    fun `recovers text tags and embedded cover flag when declared ID3 size exceeds slice by 1 byte`() {
        val body = ByteArrayOutputStream().apply {
            write(textFrame("TIT2", 3, "Truncated Tail Track".toByteArray(Charsets.UTF_8)))
            write(textFrame("TPE1", 3, "Miles Davis".toByteArray(Charsets.UTF_8)))
            write(textFrame("TALB", 3, "Kind of Blue SACD".toByteArray(Charsets.UTF_8)))
            write(apicFrame("image/jpeg", 3, validJpeg))
        }.toByteArray()
        // Declare ID3 body size 1 byte larger than actual slice bytes (off-by-1 tagger bug)
        val offByOneId3 = buildId3Tag(3, body, declaredSizeOverride = body.size + 1)
        val dsf = buildDsf(sampleRateHz = 2_822_400, channels = 2, id3Tag = offByOneId3)

        val extra = checkNotNull(LocalHiFiTagReader.read(dsf, displayName = "fallback_name.dsf"))
        assertEquals("Truncated Tail Track", extra.title)
        assertEquals("Miles Davis", extra.artist)
        assertEquals("Kind of Blue SACD", extra.album)
        assertEquals(true, extra.hasEmbeddedArtwork)
    }

    @Test
    fun `preserves text tags and cover flag on over-2MB globally unsynchronized ID3v2_3 tag`() {
        val title = textFrame("TIT2", 3, "Large Cover Unsync DSD".toByteArray(Charsets.UTF_8))
        val bigJpeg = ByteArray(2_400_000) { idx -> if (idx % 128 == 0) 0xFF.toByte() else 0x55 }
        validJpeg.copyInto(bigJpeg, 0)
        val apic = apicFrame("image/jpeg", 3, bigJpeg)
        val artistAfterCover = textFrame("TPE1", 3, "Bill Evans".toByteArray(Charsets.UTF_8))
        val albumAfterCover = textFrame("TALB", 3, "Waltz for Debby".toByteArray(Charsets.UTF_8))
        val plainBody = title + apic + artistAfterCover + albumAfterCover
        val unsyncedBody = applyUnsync(plainBody)
        assertTrue(unsyncedBody.size > 2 * 1024 * 1024)

        val id3 = buildId3Tag(majorVersion = 3, body = unsyncedBody, flags = 0x80)
        val dsf = buildDsf(sampleRateHz = 5_644_800, channels = 2, id3Tag = id3)

        val extra = checkNotNull(LocalHiFiTagReader.read(dsf, displayName = "unsync.dsf"))
        assertEquals("Large Cover Unsync DSD", extra.title)
        assertEquals("Bill Evans", extra.artist)
        assertEquals("Waltz for Debby", extra.album)
        assertEquals(true, extra.hasEmbeddedArtwork)
        assertEquals(5_644_800, extra.samplingRateHz)
        assertEquals(1, extra.bitDepth)
    }

    @Test
    fun `corrupted APIC payload preserves sibling text tags and leaves hasEmbeddedArtwork false`() {
        val badImage = "CORRUPT_NOT_JPEG_OR_PNG_BYTES_12345".toByteArray(Charsets.US_ASCII)
        val body = ByteArrayOutputStream().apply {
            write(textFrame("TIT2", 3, "Corrupt Cover Still Tagged".toByteArray(Charsets.UTF_8)))
            write(apicFrame("image/jpeg", 3, badImage))
            write(textFrame("TPE1", 3, "Keith Jarrett".toByteArray(Charsets.UTF_8)))
            write(textFrame("TALB", 3, "The Koln Concert".toByteArray(Charsets.UTF_8)))
        }.toByteArray()
        val dsf = buildDsf(sampleRateHz = 2_822_400, channels = 2, id3Tag = buildId3Tag(3, body))

        val extra = checkNotNull(LocalHiFiTagReader.read(dsf, displayName = "corrupt_cover.dsf"))
        assertEquals("Corrupt Cover Still Tagged", extra.title)
        assertEquals("Keith Jarrett", extra.artist)
        assertEquals("The Koln Concert", extra.album)
        assertFalse(extra.hasEmbeddedArtwork == true)
    }

    @Test
    fun `recovers DSF tags when id3Pointer is zero and DFF tags across uppercase lowercase post-FRM8 and StreamSource`() {
        val body = ByteArrayOutputStream().apply {
            write(textFrame("TIT2", 3, "Zero Pointer Title".toByteArray(Charsets.UTF_8)))
            write(textFrame("TPE1", 3, "Ryuichi Sakamoto".toByteArray(Charsets.UTF_8)))
            write(apicFrame("image/jpeg", 3, validJpeg))
        }.toByteArray()
        val id3 = buildId3Tag(3, body)

        // 1. DSF with id3Pointer == 0 and appended ID3
        val dsfZeroPtr = buildDsf(sampleRateHz = 3_072_000, channels = 2, id3Tag = id3, zeroId3Pointer = true)
        val parsedDsf = checkNotNull(LocalHiFiTagReader.read(dsfZeroPtr, displayName = "zero.dsf"))
        assertEquals("Zero Pointer Title", parsedDsf.title)
        assertEquals("Ryuichi Sakamoto", parsedDsf.artist)
        assertEquals(true, parsedDsf.hasEmbeddedArtwork)
        assertEquals(3_072_000, parsedDsf.samplingRateHz)

        // 2. DFF with lowercase "id3 " chunk
        val dffLower = buildDff(sampleRateHz = 2_822_400, channels = 2, soundBytes = 256, insideId3ChunkId = "id3 ", insideId3Payload = id3)
        val parsedLower = checkNotNull(LocalHiFiTagReader.read(dffLower, displayName = "lower.dff"))
        assertEquals("Zero Pointer Title", parsedLower.title)
        assertEquals(true, parsedLower.hasEmbeddedArtwork)

        // 3. DFF with post-FRM8 raw ID3
        val dffPost = buildDff(sampleRateHz = 2_822_400, channels = 2, soundBytes = 256, postFrm8Suffix = id3)
        val parsedPost = checkNotNull(LocalHiFiTagReader.read(dffPost, displayName = "post.dff"))
        assertEquals("Zero Pointer Title", parsedPost.title)
        assertEquals(true, parsedPost.hasEmbeddedArtwork)

        // 4. Sequential StreamSource DFF with ID3 before DSD chunk (even with 8 MiB virtual audio tail!)
        val dffPreId3Prefix = buildDffWithPreAudioId3Prefix(sampleRateHz = 6_144_000, channels = 2, declaredAudioBytes = 8L * 1024L * 1024L, id3Payload = id3)
        val streamPre = VirtualTailInputStream(dffPreId3Prefix, virtualTailBytes = 8L * 1024L * 1024L)
        val parsedStreamPre = checkNotNull(LocalHiFiTagReader.read(streamPre, displayName = "stream_pre.dff"))
        assertEquals("Zero Pointer Title", parsedStreamPre.title)
        assertEquals("Ryuichi Sakamoto", parsedStreamPre.artist)
        assertEquals(6_144_000, parsedStreamPre.samplingRateHz)
        assertEquals(1, parsedStreamPre.bitDepth)
        assertTrue("Must not read multi-MB audio payload; read=${streamPre.bytesRead}", streamPre.bytesRead < 32 * 1024L)

        // 5. Sequential StreamSource DFF with small post-DSD ID3 (< 4 MiB)
        val parsedStreamPost = checkNotNull(LocalHiFiTagReader.read(ByteArrayInputStream(dffLower), displayName = "stream_post.dff"))
        assertEquals("Zero Pointer Title", parsedStreamPost.title)
        assertEquals(2_822_400, parsedStreamPost.samplingRateHz)

        // 6. Sequential StreamSource DFF where audio > 4 MiB before ID3: preserves DSD header specs without OOM
        val hugePrefix = buildDffHeaderWithDeclaredAudio(sampleRateHz = 11_289_600, channels = 6, declaredAudioBytes = 12L * 1024L * 1024L)
        val hugeStream = VirtualTailInputStream(hugePrefix, virtualTailBytes = 12L * 1024L * 1024L)
        val parsedHuge = checkNotNull(LocalHiFiTagReader.read(hugeStream, displayName = "huge_stream.dff"))
        assertNull(parsedHuge.title)
        assertEquals(11_289_600, parsedHuge.samplingRateHz)
        assertEquals(6, parsedHuge.channelCount)
        assertEquals(1, parsedHuge.bitDepth)
    }

    @Test
    fun `untagged DSD falls back to filename cleanly while Room catalog keeps original 1-bit DSD specs`() {
        val untaggedDsf = buildDsf(sampleRateHz = 2_822_400, channels = 2, id3Tag = null)
        val extra = checkNotNull(LocalHiFiTagReader.read(untaggedDsf, displayName = "01 - Autumn Leaves.dsf"))
        assertNull(extra.title)
        assertNull(extra.artist)
        assertFalse(extra.hasEmbeddedArtwork == true)

        val base = LocalAudioFileMetadata(
            uriString = "file:///music/Jazz/01 - Autumn Leaves.dsf",
            relativeKey = "dir/Jazz/01 - Autumn Leaves.dsf",
            displayName = "01 - Autumn Leaves.dsf",
            parentFolderName = "Jazz",
            sizeBytes = untaggedDsf.size.toLong(),
            lastModifiedMs = 1_700_000_000_000L,
            title = null,
            artist = null,
            album = null,
            albumArtist = null,
            genre = null,
            year = null,
            trackNumber = null,
            discNumber = null,
            durationMs = 0L,
            bitRateKbps = 0,
            samplingRateHz = null,
            bitDepth = null,
            channelCount = null,
            mimeType = "audio/dsf",
            hasEmbeddedArtwork = false,
            folderCoverUri = "file:///music/Jazz/cover.jpg",
            relativeDir = "Jazz",
            sourceFolderUri = "file:///music",
        )
        val enriched = LocalHiFiTagReader.applyTo(base, extra)
        val library = LocalAudioTagParser.buildLibrary(ServerId("local:dsd"), listOf(enriched))
        val song = library.songs.single()
        assertEquals("01 - Autumn Leaves", song.title)
        assertEquals(2_822_400, song.samplingRateHz)
        assertEquals(1, song.bitDepth)
        assertEquals(2, song.channelCount)
        assertTrue(song.isDsdAudio)
        assertEquals("local-art:img:file:///music/Jazz/cover.jpg", song.coverArtId)
    }

    private fun textFrame(id: String, encoding: Int, payloadBytes: ByteArray): ByteArray {
        val body = byteArrayOf(encoding.toByte()) + payloadBytes
        return ByteArrayOutputStream().apply {
            write(id.toByteArray(Charsets.US_ASCII))
            write(be32(body.size))
            write(byteArrayOf(0, 0))
            write(body)
        }.toByteArray()
    }

    private fun usltFrame(lang: String, lyrics: String): ByteArray {
        val body = ByteArrayOutputStream().apply {
            write(3) // UTF-8
            write(lang.toByteArray(Charsets.US_ASCII))
            write(0) // empty content descriptor
            write(lyrics.toByteArray(Charsets.UTF_8))
        }.toByteArray()
        return ByteArrayOutputStream().apply {
            write("USLT".toByteArray(Charsets.US_ASCII))
            write(be32(body.size))
            write(byteArrayOf(0, 0))
            write(body)
        }.toByteArray()
    }

    private fun apicFrame(mime: String, picType: Int, image: ByteArray): ByteArray {
        val body = ByteArrayOutputStream().apply {
            write(0)
            write(mime.toByteArray(Charsets.ISO_8859_1))
            write(0)
            write(picType)
            write(0)
            write(image)
        }.toByteArray()
        return ByteArrayOutputStream().apply {
            write("APIC".toByteArray(Charsets.US_ASCII))
            write(be32(body.size))
            write(byteArrayOf(0, 0))
            write(body)
        }.toByteArray()
    }

    private fun buildId3Tag(
        majorVersion: Int,
        body: ByteArray,
        flags: Int = 0,
        declaredSizeOverride: Int? = null,
    ): ByteArray = ByteArrayOutputStream().apply {
        write("ID3".toByteArray(Charsets.US_ASCII))
        write(byteArrayOf(majorVersion.toByte(), 0x00, flags.toByte()))
        write(synchsafe32(declaredSizeOverride ?: body.size))
        write(body)
    }.toByteArray()

    private fun applyUnsync(raw: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(raw.size + raw.size / 16)
        for (i in raw.indices) {
            val b = raw[i]
            out.write(b.toInt() and 0xFF)
            if (b == 0xFF.toByte()) {
                val next = if (i + 1 < raw.size) raw[i + 1].toInt() and 0xFF else 0
                if (next == 0x00 || (next and 0xE0) == 0xE0 || i == raw.lastIndex) {
                    out.write(0x00)
                }
            }
        }
        return out.toByteArray()
    }

    private fun buildDsf(
        sampleRateHz: Int,
        channels: Int,
        id3Tag: ByteArray?,
        zeroId3Pointer: Boolean = false,
    ): ByteArray {
        val dataSize = 64
        val dataEnd = 28L + 52L + 12L + dataSize
        val id3Offset = if (id3Tag != null && !zeroId3Pointer) dataEnd else 0L
        val total = dataEnd + (id3Tag?.size?.toLong() ?: 0L)
        val out = ByteArrayOutputStream()
        fun le32(v: Int) = out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array())
        fun le64(v: Long) = out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(v).array())

        out.write("DSD ".toByteArray(Charsets.ISO_8859_1))
        le64(28L)
        le64(total)
        le64(id3Offset)
        out.write("fmt ".toByteArray(Charsets.ISO_8859_1))
        le64(52L)
        le32(1)
        le32(0)
        le32(channels)
        le32(channels)
        le32(sampleRateHz)
        le32(1)
        le64(sampleRateHz.toLong() * 2L)
        le32(4096)
        le32(0)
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
        insideId3ChunkId: String? = null,
        insideId3Payload: ByteArray? = null,
        postFrm8Suffix: ByteArray? = null,
    ): ByteArray {
        val prop = buildDffProp(sampleRateHz, channels)
        val chunks = ByteArrayOutputStream().apply {
            write("FVER".toByteArray(Charsets.ISO_8859_1))
            write(be64(4L))
            write(be32(0x01050000))
            write("PROP".toByteArray(Charsets.ISO_8859_1))
            write(be64(prop.size.toLong()))
            write(prop)
            if ((prop.size and 1) == 1) write(0)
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

    private fun buildDffWithPreAudioId3Prefix(
        sampleRateHz: Int,
        channels: Int,
        declaredAudioBytes: Long,
        id3Payload: ByteArray,
    ): ByteArray {
        val prop = buildDffProp(sampleRateHz, channels)
        val id3Pad = id3Payload.size and 1
        val bodyBeforeAudio = ByteArrayOutputStream().apply {
            write("FVER".toByteArray(Charsets.ISO_8859_1))
            write(be64(4L))
            write(be32(0x01050000))
            write("PROP".toByteArray(Charsets.ISO_8859_1))
            write(be64(prop.size.toLong()))
            write(prop)
            if ((prop.size and 1) == 1) write(0)
            write("ID3 ".toByteArray(Charsets.ISO_8859_1))
            write(be64(id3Payload.size.toLong()))
            write(id3Payload)
            if (id3Pad == 1) write(0)
            write("DSD ".toByteArray(Charsets.ISO_8859_1))
            write(be64(declaredAudioBytes))
        }.toByteArray()
        return ByteArrayOutputStream().apply {
            write("FRM8".toByteArray(Charsets.ISO_8859_1))
            write(be64(4L + bodyBeforeAudio.size.toLong() + declaredAudioBytes))
            write("DSD ".toByteArray(Charsets.ISO_8859_1))
            write(bodyBeforeAudio)
        }.toByteArray()
    }

    private fun buildDffHeaderWithDeclaredAudio(
        sampleRateHz: Int,
        channels: Int,
        declaredAudioBytes: Long,
    ): ByteArray {
        val prop = buildDffProp(sampleRateHz, channels)
        val bodyBeforeAudio = ByteArrayOutputStream().apply {
            write("FVER".toByteArray(Charsets.ISO_8859_1))
            write(be64(4L))
            write(be32(0x01050000))
            write("PROP".toByteArray(Charsets.ISO_8859_1))
            write(be64(prop.size.toLong()))
            write(prop)
            if ((prop.size and 1) == 1) write(0)
            write("DSD ".toByteArray(Charsets.ISO_8859_1))
            write(be64(declaredAudioBytes))
        }.toByteArray()
        return ByteArrayOutputStream().apply {
            write("FRM8".toByteArray(Charsets.ISO_8859_1))
            write(be64(4L + bodyBeforeAudio.size.toLong() + declaredAudioBytes))
            write("DSD ".toByteArray(Charsets.ISO_8859_1))
            write(bodyBeforeAudio)
        }.toByteArray()
    }

    private fun buildDffProp(sampleRateHz: Int, channels: Int): ByteArray = ByteArrayOutputStream().apply {
        write("SND ".toByteArray(Charsets.ISO_8859_1))
        write("FS  ".toByteArray(Charsets.ISO_8859_1))
        write(be64(4L))
        write(be32(sampleRateHz))
        write("CHNL".toByteArray(Charsets.ISO_8859_1))
        write(be64(2L + channels * 4L))
        write(be16(channels))
        repeat(channels) { write("SLFT".toByteArray(Charsets.ISO_8859_1)) }
    }.toByteArray()

    private class VirtualTailInputStream(
        private val prefix: ByteArray,
        private val virtualTailBytes: Long,
    ) : InputStream() {
        var bytesRead: Long = 0L
            private set
        private val total = prefix.size.toLong() + virtualTailBytes

        override fun read(): Int {
            if (bytesRead >= total) return -1
            val v = if (bytesRead < prefix.size) prefix[bytesRead.toInt()].toInt() and 0xFF else 0x69
            bytesRead++
            return v
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (bytesRead >= total) return -1
            val count = minOf(len.toLong(), total - bytesRead).toInt()
            if (bytesRead < prefix.size) {
                val fromPrefix = minOf(count, prefix.size - bytesRead.toInt())
                prefix.copyInto(b, off, bytesRead.toInt(), bytesRead.toInt() + fromPrefix)
                if (fromPrefix < count) b.fill(0x69, off + fromPrefix, off + count)
            } else {
                b.fill(0x69, off, off + count)
            }
            bytesRead += count.toLong()
            return count
        }
    }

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
