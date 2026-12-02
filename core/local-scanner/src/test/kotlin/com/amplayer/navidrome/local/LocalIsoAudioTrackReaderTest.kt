package com.amplayer.navidrome.local

import com.amplayer.navidrome.core.mediacontainer.IsoContainerWalker
import java.io.EOFException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalIsoAudioTrackReaderTest {

    @Test
    fun aacM4aWithEmbeddedArtworkReportsAudioTrackBitrate256InsteadOfContainer258() {
        // 1000 AAC frames of 1024 samples at 44,100 Hz = 23.2199546 s.
        // Audio elementary stream bytes = 743,039 -> 743,039 * 8 * 44100 / 1,024,000 = 256,000 bps (256 kbps).
        // Add a large 8,000-byte metadata/artwork atom so total file bitrate would be ~258.8 kbps!
        val frameCount = 1000
        val sizes = IntArray(frameCount) { i -> if (i < 39) 744 else 743 } // sum = 743,039 bytes
        val esdsPayload = buildEsdsAacLc44100Stereo(avgBitrate = 256_000)
        val audioTrack = track(
            id = 1,
            type = "mp4a",
            config = box("esds", esdsPayload),
            sampleSizes = sizes,
            times = intArrayOf(frameCount, 1024),
            rate = 44_100,
        )
        val artworkPadding = box("udta", ByteArray(8_000))
        val file = box("ftyp", ByteArray(16)) +
            box("mdat", ByteArray(750_000)) +
            box("moov", audioTrack + artworkPadding)

        // Confirm total file bitrate is indeed ~261+ kbps while audio track bitrate is strictly 256 kbps
        val totalFileBitrateKbps = ((file.size.toLong() * 8L * 44_100L) / (frameCount.toLong() * 1024L) + 500L) / 1000L
        assertTrue("Expected container/file bitrate > 257 kbps, got $totalFileBitrateKbps", totalFileBitrateKbps >= 258L)

        val summary = readIso(file)
        assertNotNull(summary)
        assertEquals("audio/mp4a-latm", summary!!.mimeType)
        assertEquals(256, summary.bitRateKbps)
        assertEquals(44_100, summary.sampleRateHz)
        assertEquals(2, summary.channelCount)
        assertFalse(summary.isDolbyAtmos)
    }

    @Test
    fun alacM4aExtractsAlacMimeBitDepthSampleRateAndAudioBitrate() {
        val cookie = ByteBuffer.allocate(28).apply {
            put(9, 24)
            put(13, 2)
            putInt(24, 96_000)
        }.array()
        val file = mp4(
            track(
                id = 1,
                type = "alac",
                config = box("alac", cookie),
                sampleSizes = intArrayOf(12_000, 12_000),
                times = intArrayOf(2, 4096),
                rate = 96_000,
            ),
            dataSize = 30_000,
        )
        val summary = readIso(file)!!
        assertEquals("audio/alac", summary.mimeType)
        assertEquals(24, summary.bitDepth)
        assertEquals(96_000, summary.sampleRateHz)
        assertEquals(2, summary.channelCount)
        assertEquals(2250, summary.bitRateKbps)
        assertFalse(summary.isDolbyAtmos)
    }

    @Test
    fun dolbyAtmosM4aExtractsEac3JocAc4ImsAndAc4AjocMimes() {
        val jocFile = mp4(
            track(
                id = 1,
                type = "ec-3",
                config = box("dec3", dec3(peakKbps = 768, joc = true)),
                sampleSizes = intArrayOf(3072, 3072),
                times = intArrayOf(2, 1536),
                rate = 48_000,
            ),
            dataSize = 10_000,
        )
        val joc = readIso(jocFile)!!
        assertEquals("audio/eac3-joc", joc.mimeType)
        assertTrue(joc.isDolbyAtmos)
        assertEquals(768, joc.bitRateKbps)

        val imsFile = mp4(
            track(
                id = 1,
                type = "ac-4",
                config = box("dac4", dac4(version = 2, ajoc = false, atmos = true)),
                sampleSizes = intArrayOf(683, 682),
                times = intArrayOf(2, 1024),
                rate = 48_000,
            ),
            dataSize = 10_000,
        )
        val ims = readIso(imsFile)!!
        assertEquals("audio/ac4; codecs=ac-4.02.02", ims.mimeType)
        assertTrue(ims.isDolbyAtmos)
        assertEquals(256, ims.bitRateKbps)

        val ajocFile = mp4(
            track(
                id = 1,
                type = "ac-4",
                config = box("dac4", dac4(version = 1, ajoc = true, atmos = true)),
                sampleSizes = intArrayOf(683, 682),
                times = intArrayOf(2, 1024),
                rate = 48_000,
            ),
            dataSize = 10_000,
        )
        val ajoc = readIso(ajocFile)!!
        assertEquals("audio/ac4; codecs=ac-4.02.01", ajoc.mimeType)
        assertTrue(ajoc.isDolbyAtmos)
    }

    @Test
    fun wavFallbackPrefersFmtAudioBitrateOverInflatedContainerBitrate() {
        val base = LocalAudioFileMetadata(
            uriString = "file:///music/test.wav",
            relativeKey = "test.wav",
            displayName = "test.wav",
            parentFolderName = "music",
            sizeBytes = 40_000_000L,
            lastModifiedMs = 1L,
            title = null,
            artist = null,
            album = null,
            albumArtist = null,
            genre = null,
            year = null,
            trackNumber = null,
            discNumber = null,
            durationMs = 200_000L,
            bitRateKbps = 1480, // inflated overall file bitrate with embedded cover art
            samplingRateHz = 44_100,
            mimeType = "audio/wav",
            hasEmbeddedArtwork = true,
        )
        val wavTags = WavTagMetadata(
            bitRateKbps = 1411, // exact PCM fmt chunk audio bitrate
            samplingRateHz = 44_100,
            bitDepth = 16,
            channelCount = 2,
        )
        val merged = LocalAudioTagParser.applyWavTagFallback(base, wavTags)
        assertEquals(1411, merged.bitRateKbps)
    }

    @Test
    fun multiTrackMp4PrefersDolbyAtmosOverStereoFallback() {
        val stereoAac = track(
            id = 1,
            type = "mp4a",
            config = box("esds", buildEsdsAacLc44100Stereo(avgBitrate = 256_000)),
            sampleSizes = intArrayOf(743, 743),
            times = intArrayOf(2, 1024),
            rate = 44_100,
        )
        val atmosEc3 = track(
            id = 2,
            type = "ec-3",
            config = box("dec3", dec3(peakKbps = 768, joc = true)),
            sampleSizes = intArrayOf(3072, 3072),
            times = intArrayOf(2, 1536),
            rate = 48_000,
        )
        val file = mp4(stereoAac, atmosEc3, dataSize = 10_000)

        val summary = readIso(file)
        assertNotNull(summary)
        summary!!
        assertEquals("audio/eac3-joc", summary.mimeType)
        assertTrue(summary.isDolbyAtmos)
        assertEquals(768, summary.bitRateKbps)
        assertEquals(48_000, summary.sampleRateHz)
        assertEquals(6, summary.channelCount)
    }

    @Test
    fun fileChannelNonZeroStartOffsetReadsSliceWithoutMutatingChannelPosition() {
        val cookie = ByteBuffer.allocate(28).apply {
            put(9, 24)
            put(13, 2)
            putInt(24, 96_000)
        }.array()
        val file = mp4(
            track(
                id = 1,
                type = "alac",
                config = box("alac", cookie),
                sampleSizes = intArrayOf(12_000, 12_000),
                times = intArrayOf(2, 4096),
                rate = 96_000,
            ),
            dataSize = 30_000,
        )
        val prefix = ByteArray(19) { 0x11 }
        val suffix = ByteArray(13) { 0x22 }
        val temp = Files.createTempFile("local-iso-slice", ".m4a")
        try {
            Files.write(temp, prefix + file + suffix)
            FileChannel.open(temp).use { channel ->
                channel.position(7L)
                val summary = LocalIsoAudioTrackReader.read(
                    channel = channel,
                    start = prefix.size.toLong(),
                    length = file.size.toLong(),
                )
                assertEquals(7L, channel.position())
                assertNotNull(summary)
                assertEquals("audio/alac", summary!!.mimeType)
                assertEquals(24, summary.bitDepth)
                assertEquals(96_000, summary.sampleRateHz)
                assertEquals(2250, summary.bitRateKbps)
            }
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    @Test
    fun truncatedStreamReturnsNull() {
        val file = mp4(
            track(
                id = 1,
                type = "ec-3",
                config = box("dec3", dec3(peakKbps = 768, joc = true)),
                sampleSizes = intArrayOf(3072, 3072),
                times = intArrayOf(2, 1536),
                rate = 48_000,
            ),
            dataSize = 10_000,
        )
        assertNull(
            LocalIsoAudioTrackReader.read(file.size.toLong()) { _, target ->
                target.put(0)
            },
        )
        assertNull(
            LocalIsoAudioTrackReader.read(file.size.toLong()) { _, _ ->
                throw EOFException("truncated")
            },
        )
        val temp = Files.createTempFile("local-iso-truncated", ".m4a")
        try {
            Files.write(temp, file.copyOf(file.size / 2))
            FileChannel.open(temp).use { channel ->
                assertNull(LocalIsoAudioTrackReader.read(channel, 0L, file.size.toLong()))
            }
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    @Test
    fun sixtyFourBitExtendedBoxesExtractAudioTrack() {
        val atmosTrack = track(
            id = 1,
            type = "ec-3",
            config = box("dec3", dec3(peakKbps = 768, joc = true)),
            sampleSizes = intArrayOf(3072, 3072),
            times = intArrayOf(2, 1536),
            rate = 48_000,
        )
        val file = box("ftyp", ByteArray(4)) +
            box64("mdat", ByteArray(10_000)) +
            box64("moov", atmosTrack)

        val summary = readIso(file)
        assertNotNull(summary)
        assertEquals("audio/eac3-joc", summary!!.mimeType)
        assertTrue(summary.isDolbyAtmos)
        assertEquals(768, summary.bitRateKbps)
    }

    @Test
    fun fragmentedMp4WithMoofUsesCodecFallbackBitrateInsteadOfIncompleteSampleTable() {
        val aacTrack = track(
            id = 1,
            type = "mp4a",
            config = box("esds", buildEsdsAacLc44100Stereo(avgBitrate = 256_000)),
            sampleSizes = intArrayOf(100, 100), // Would measure ~34 kbps if treated as complete
            times = intArrayOf(2, 1024),
            rate = 44_100,
        )
        val fragmentedAac = box("ftyp", ByteArray(4)) +
            box("moov", aacTrack) +
            box("moof", ByteArray(16)) +
            box("mdat", ByteArray(10_000))

        val aacSummary = readIso(fragmentedAac)
        assertNotNull(aacSummary)
        assertEquals("audio/mp4a-latm", aacSummary!!.mimeType)
        assertEquals(256, aacSummary.bitRateKbps)
        assertEquals(44_100, aacSummary.sampleRateHz)
        assertEquals(2, aacSummary.channelCount)

        val ec3Track = track(
            id = 1,
            type = "ec-3",
            config = box("dec3", dec3(peakKbps = 768, joc = true)),
            sampleSizes = intArrayOf(3072, 3072),
            times = intArrayOf(2, 1536),
            rate = 48_000,
        )
        val fragmentedEc3 = box("ftyp", ByteArray(4)) +
            box("moov", ec3Track) +
            box("moof", ByteArray(16)) +
            box("mdat", ByteArray(10_000))

        val ec3Summary = readIso(fragmentedEc3)
        assertNotNull(ec3Summary)
        assertEquals("audio/eac3-joc", ec3Summary!!.mimeType)
        assertTrue(ec3Summary.isDolbyAtmos)
        assertNull(ec3Summary.averageBitrateBps)
    }

    @Test
    fun oversizedMoovIsSafelyRejectedWithoutReadingPayload() {
        val ftyp = box("ftyp", ByteArray(0))
        val oversizedPayload = IsoContainerWalker.MAX_MOOV_BYTES + 1L
        val moovHeader = boxHeader64("moov", 16L + oversizedPayload)
        val total = ftyp.size.toLong() + 16L + oversizedPayload

        val summary = LocalIsoAudioTrackReader.read(total) { offset, target ->
            val count = target.remaining()
            assertTrue("Should not read oversized moov payload", count <= 8)
            when (offset) {
                0L -> target.put(ftyp, 0, count)
                8L -> target.put(moovHeader, 0, count)
                16L -> target.put(moovHeader, 8, count)
                else -> throw AssertionError("Unexpected read offset=$offset")
            }
        }
        assertNull(summary)
    }

    private fun readIso(bytes: ByteArray): LocalIsoAudioTrackSummary? =
        LocalIsoAudioTrackReader.read(bytes.size.toLong()) { offset, target ->
            target.put(bytes, offset.toInt(), target.remaining())
        }

    private fun buildEsdsAacLc44100Stereo(avgBitrate: Int): ByteArray {
        val asc = byteArrayOf(0x12, 0x10) // AAC-LC, 44.1kHz, stereo
        val decSpecificInfo = byteArrayOf(0x05, asc.size.toByte()) + asc
        val decConfigBody = ByteBuffer.allocate(13 + decSpecificInfo.size).apply {
            put(0x40) // MPEG-4 Audio
            put(0x15) // audio stream
            put(0); put(0); put(0) // bufferSizeDB
            putInt(avgBitrate) // maxBitrate
            putInt(avgBitrate) // avgBitrate
            put(decSpecificInfo)
        }.array()
        val decConfig = byteArrayOf(0x04, decConfigBody.size.toByte()) + decConfigBody
        val esBody = byteArrayOf(0x00, 0x01, 0x00) + decConfig
        val esDesc = byteArrayOf(0x03, esBody.size.toByte()) + esBody
        return ints(0) + esDesc
    }

    private fun track(
        id: Int,
        type: String,
        config: ByteArray,
        sampleSizes: IntArray,
        times: IntArray,
        rate: Int = 48_000,
    ): ByteArray {
        val stsd = box("stsd", ints(0, 1) + box(type, ByteArray(28) + config))
        val stsz = box("stsz", ints(0, 0, sampleSizes.size, *sampleSizes))
        val stts = box("stts", ints(0, times.size / 2, *times))
        val table = box("minf", box("stbl", stsd + stsz + stts))
        val header = box("mdhd", ints(0, 0, 0, rate, 99999)) + box("hdlr", ints(0, 0) + "soun".toByteArray())
        return box("trak", box("tkhd", ints(0, 0, 0, id)) + box("mdia", header + table))
    }

    private fun mp4(vararg tracks: ByteArray, dataSize: Int = 4096): ByteArray =
        box("ftyp", byteArrayOf()) + box("mdat", ByteArray(dataSize)) + box("moov", tracks.reduce(ByteArray::plus))

    private fun dec3(peakKbps: Int, joc: Boolean): ByteArray = bits {
        put(peakKbps, 13); put(0, 3)
        put(0, 2); put(16, 5); put(0, 5); put(7, 3); put(1, 1)
        put(0, 3); put(0, 4); put(0, 1)
        if (joc) { put(1, 8); put(16, 8) }
    }

    private fun dac4(version: Int, ajoc: Boolean, atmos: Boolean): ByteArray {
        val presentation = bits {
            put(31, 5); put(1, 3)
            put(0, 1); put(0, 19); put(0, 3)
            put(1, 1); put(0, 2); put(1, 8)
            put(0, 3); put(if (ajoc) 1 else 0, 1)
            if (ajoc) { put(1, 1); put(3, 6) }
            put(0, 4); put(0, 1)
            put(0, 4)
            align()
            put(if (atmos) 0x40 else 0, 8)
        }
        return bits {
            put(1, 3); put(2, 7); put(1, 1); put(13, 4); put(1, 9)
            put(0, 1); put(0, 66); align()
            put(version, 8); put(presentation.size, 8)
        } + presentation
    }

    private fun ints(vararg values: Int): ByteArray = ByteBuffer.allocate(values.size * 4).apply {
        values.forEach { putInt(it) }
    }.array()

    private fun box(type: String, payload: ByteArray): ByteArray =
        ints(payload.size + 8) + type.toByteArray() + payload

    private fun boxHeader64(type: String, size64: Long): ByteArray =
        ByteBuffer.allocate(16).putInt(1).put(type.toByteArray()).putLong(size64).array()

    private fun box64(type: String, payload: ByteArray): ByteArray =
        boxHeader64(type, payload.size.toLong() + 16L) + payload

    private fun bits(write: BitWriter.() -> Unit): ByteArray = BitWriter().apply(write).bytes()

    private class BitWriter {
        private val bits = mutableListOf<Int>()
        fun put(value: Int, count: Int) {
            for (i in count - 1 downTo 0) bits.add(if (i < 32) (value ushr i) and 1 else 0)
        }
        fun align() {
            while (bits.size % 8 != 0) bits.add(0)
        }
        fun bytes(): ByteArray {
            align()
            return bits.chunked(8).map { part -> part.fold(0) { byte, bit -> byte * 2 + bit }.toByte() }.toByteArray()
        }
    }
}
