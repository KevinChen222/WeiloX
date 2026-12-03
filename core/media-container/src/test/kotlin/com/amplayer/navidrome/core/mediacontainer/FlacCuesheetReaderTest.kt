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

class FlacCuesheetReaderTest {

    @Test
    fun `reads STREAMINFO, VORBIS_COMMENT, binary CUESHEET, and PICTURE from FLAC container`() {
        val streamInfo = buildStreamInfo(
            sampleRateHz = 44_100,
            channels = 2,
            bitsPerSample = 16,
            totalSamples = 44_100L * 180L,
        )
        val vorbis = buildVorbisComment(
            vendor = "reference libFLAC",
            comments = listOf(
                "ALBUM=Kind of Blue",
                "LABEL=Columbia",
                "CATALOGNUMBER=CS 8163",
                "REPLAYGAIN_ALBUM_GAIN=-5.42 dB",
                "REPLAYGAIN_ALBUM_PEAK=0.9812",
                "DR=13",
            ),
        )
        val cuesheet = buildBinaryCuesheet(
            catalog = "0074640816328",
            leadInSamples = 88_200L,
            isCd = true,
            tracks = listOf(
                TestCueTrack(
                    number = 1,
                    offsetSamples = 0L,
                    isAudio = true,
                    isrc = "USSM15900101",
                    indices = listOf(0L to 0, 88_200L to 1),
                ),
                TestCueTrack(
                    number = 2,
                    offsetSamples = 44_100L * 90L,
                    isAudio = true,
                    isrc = "USSM15900102",
                    indices = listOf(0L to 0, 588L * 15L to 1),
                ),
                TestCueTrack(
                    number = 170,
                    offsetSamples = 44_100L * 180L,
                    isAudio = false,
                    isrc = null,
                    indices = emptyList(),
                ),
            ),
        )
        val frontArt = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3, 4, 5, 6)
        val backArt = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 9, 8, 7, 6)
        val flac = buildFlacFile(
            blocks = listOf(
                0 to streamInfo,
                4 to vorbis,
                5 to cuesheet,
                6 to buildPictureBlock(pictureType = 4, mimeType = "image/jpeg", data = backArt),
                6 to buildPictureBlock(pictureType = 3, mimeType = "image/png", data = frontArt),
            ),
        )

        val meta = FlacCuesheetReader.readMetadata(flac)
        assertNotNull(meta)
        assertEquals(44_100, meta!!.streamInfo?.sampleRateHz)
        assertEquals(2, meta.streamInfo?.channels)
        assertEquals(16, meta.streamInfo?.bitsPerSample)
        assertEquals(180_000L, meta.streamInfo?.durationMs)
        assertEquals("Columbia", meta.firstComment("LABEL"))
        assertEquals("CS 8163", meta.firstComment("CATALOGNUMBER"))
        assertEquals("-5.42 dB", meta.firstComment("REPLAYGAIN_ALBUM_GAIN"))
        assertTrue(meta.hasEmbeddedArtwork)

        val parsedCue = meta.cuesheet
        assertNotNull(parsedCue)
        assertEquals("0074640816328", parsedCue!!.mediaCatalogNumber)
        assertTrue(parsedCue.isCd)
        assertEquals(2, parsedCue.audioTracks.size)

        val t1 = parsedCue.audioTracks[0]
        assertEquals(1, t1.number)
        assertEquals("USSM15900101", t1.isrc)
        assertEquals(150L, t1.startFrame75(44_100)) // 88200 / 588 = 150 frames (2s)
        assertEquals(150L, t1.pregapFrames75(44_100))

        val t2 = parsedCue.audioTracks[1]
        assertEquals(2, t2.number)
        assertEquals(90L * 75L + 15L, t2.startFrame75(44_100))
        assertEquals(15L, t2.pregapFrames75(44_100))

        assertArrayEquals(frontArt, FlacCuesheetReader.extractArtwork(flac))
    }

    @Test
    fun `skips leading ID3v2 header before fLaC and rejects external picture URLs`() {
        val id3 = ByteArray(20).apply {
            this[0] = 'I'.code.toByte()
            this[1] = 'D'.code.toByte()
            this[2] = '3'.code.toByte()
            this[3] = 3
            this[9] = 10 // 10-byte body
        }
        val streamInfo = buildStreamInfo(96_000, 2, 24, 96_000L * 10L)
        val linkPic = buildPictureBlock(3, "-->", "https://example.test/cover.jpg".toByteArray())
        val flac = id3 + buildFlacFile(listOf(0 to streamInfo, 6 to linkPic))

        val meta = FlacCuesheetReader.readMetadata(flac)
        assertNotNull(meta)
        assertEquals(96_000, meta!!.streamInfo?.sampleRateHz)
        assertEquals(24, meta.streamInfo?.bitsPerSample)
        assertFalse(meta.hasEmbeddedArtwork)
        assertNull(FlacCuesheetReader.extractArtwork(flac))
    }

    private data class TestCueTrack(
        val number: Int,
        val offsetSamples: Long,
        val isAudio: Boolean,
        val isrc: String?,
        val indices: List<Pair<Long, Int>>,
    )

    private fun buildFlacFile(blocks: List<Pair<Int, ByteArray>>): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray(Charsets.ISO_8859_1))
        blocks.forEachIndexed { idx, (type, payload) ->
            val isLast = if (idx == blocks.lastIndex) 0x80 else 0
            out.write(isLast or (type and 0x7F))
            out.write((payload.size ushr 16) and 0xFF)
            out.write((payload.size ushr 8) and 0xFF)
            out.write(payload.size and 0xFF)
            out.write(payload)
        }
        return out.toByteArray()
    }

    private fun buildStreamInfo(
        sampleRateHz: Int,
        channels: Int,
        bitsPerSample: Int,
        totalSamples: Long,
    ): ByteArray {
        val data = ByteArray(34)
        val packed = (sampleRateHz shl 12) or
            (((channels - 1) and 0x07) shl 9) or
            (((bitsPerSample - 1) and 0x1F) shl 4) or
            ((totalSamples ushr 32).toInt() and 0x0F)
        data[10] = ((packed ushr 24) and 0xFF).toByte()
        data[11] = ((packed ushr 16) and 0xFF).toByte()
        data[12] = ((packed ushr 8) and 0xFF).toByte()
        data[13] = (packed and 0xFF).toByte()
        data[14] = ((totalSamples ushr 24) and 0xFF).toByte()
        data[15] = ((totalSamples ushr 16) and 0xFF).toByte()
        data[16] = ((totalSamples ushr 8) and 0xFF).toByte()
        data[17] = (totalSamples and 0xFF).toByte()
        return data
    }

    private fun buildVorbisComment(vendor: String, comments: List<String>): ByteArray {
        val out = ByteArrayOutputStream()
        fun writeLe32(v: Int) {
            val buf = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array()
            out.write(buf)
        }
        val vendorBytes = vendor.toByteArray(Charsets.UTF_8)
        writeLe32(vendorBytes.size)
        out.write(vendorBytes)
        writeLe32(comments.size)
        for (comment in comments) {
            val bytes = comment.toByteArray(Charsets.UTF_8)
            writeLe32(bytes.size)
            out.write(bytes)
        }
        return out.toByteArray()
    }

    private fun buildBinaryCuesheet(
        catalog: String,
        leadInSamples: Long,
        isCd: Boolean,
        tracks: List<TestCueTrack>,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        val catBuf = ByteArray(128)
        catalog.toByteArray(Charsets.ISO_8859_1).copyInto(catBuf)
        out.write(catBuf)
        out.write(ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putLong(leadInSamples).array())
        out.write(if (isCd) 0x80 else 0x00)
        out.write(ByteArray(258))
        out.write(tracks.size)
        for (track in tracks) {
            out.write(ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putLong(track.offsetSamples).array())
            out.write(track.number)
            val isrcBuf = ByteArray(12)
            track.isrc?.toByteArray(Charsets.ISO_8859_1)?.copyInto(isrcBuf)
            out.write(isrcBuf)
            out.write(if (track.isAudio) 0x00 else 0x80)
            out.write(ByteArray(13))
            out.write(track.indices.size)
            for ((offset, pointNum) in track.indices) {
                out.write(ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putLong(offset).array())
                out.write(pointNum)
                out.write(ByteArray(3))
            }
        }
        return out.toByteArray()
    }

    private fun buildPictureBlock(pictureType: Int, mimeType: String, data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        fun writeBe32(v: Int) {
            out.write(ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(v).array())
        }
        val mimeBytes = mimeType.toByteArray(Charsets.ISO_8859_1)
        writeBe32(pictureType)
        writeBe32(mimeBytes.size)
        out.write(mimeBytes)
        writeBe32(0) // description
        writeBe32(600)
        writeBe32(600)
        writeBe32(24)
        writeBe32(0)
        writeBe32(data.size)
        out.write(data)
        return out.toByteArray()
    }
}
