package com.amplayer.navidrome.core.playback.media.probe

import com.amplayer.navidrome.core.mediacontainer.IsoContainerWalker
import java.io.EOFException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioTrackProbeTest {
    @Test fun jocUsesCodedTrackBytesAndTimeInsteadOfDec3OrFileSize() {
        val jocConfig = dec3(peakKbps = 1536, joc = true)
        val movie = mp4(
            track(3, "ec-3", box("dec3", jocConfig), intArrayOf(1800, 2700), intArrayOf(2, 1536)),
            track(8, "ac-3", byteArrayOf(), intArrayOf(768, 768), intArrayOf(2, 1536)),
            track(9, "avc1", byteArrayOf(), intArrayOf(1), intArrayOf(1, 1), handler = "vide"),
            dataSize = 98_000,
        )
        val tracks = readIso(movie)
        assertEquals(listOf(3L, 8L), tracks.map { it.trackId })
        val joc = tracks[0]
        assertEquals(AudioCodec.EAC3, joc.codec)
        assertEquals(AudioTrackProfile.EAC3_JOC, joc.profile)
        assertEquals("audio/eac3-joc", joc.codecMimeType)
        assertEquals(true, joc.dolbyAtmos)
        assertEquals(562_500L, joc.averageBitrateBps)
        assertEquals(6, joc.channelCount)
        assertEquals("FL / FR / FC / LFE / SL / SR", joc.channelLayout)
        assertEquals(192_000L, tracks[1].averageBitrateBps)
    }

    @Test fun dec3ValidatesExtensionAfterAllSubstreams() {
        val config = dec3(peakKbps = 768, joc = true, multiple = true)
        assertEquals(AudioTrackProfile.EAC3_JOC, parseEc3Config(ByteBuffer.wrap(config))?.profile)
        assertNull(parseEc3Config(ByteBuffer.wrap(config.dropLast(1).toByteArray()))?.profile)
        assertNull(parseEc3Config(ByteBuffer.wrap(dec3(peakKbps = 768, joc = false)))?.atmos)
    }

    @Test fun ac4SeparatesImsAjocAndAtmosFlags() {
        val ims = parseAc4Config(ByteBuffer.wrap(dac4(2, ajoc = false, atmos = true)))!!
        assertEquals(AudioTrackProfile.AC4_IMS, ims.profile)
        assertEquals(true, ims.atmos)
        val imsWithoutAtmos = parseAc4Config(ByteBuffer.wrap(dac4(2, ajoc = false, atmos = false)))!!
        assertEquals(AudioTrackProfile.AC4_IMS, imsWithoutAtmos.profile)
        assertNull(imsWithoutAtmos.atmos)
        val ajoc = parseAc4Config(ByteBuffer.wrap(dac4(1, ajoc = true, atmos = false)))!!
        assertEquals(AudioTrackProfile.AC4_A_JOC, ajoc.profile)
        assertNull(ajoc.atmos)
        val generic = parseAc4Config(ByteBuffer.wrap(dac4(1, ajoc = false, atmos = true)))!!
        assertNull(generic.profile)
        assertEquals(true, generic.atmos)
        val incomplete = dac4(2, ajoc = false, atmos = true).dropLast(1).toByteArray()
        assertNull(parseAc4Config(ByteBuffer.wrap(incomplete)))
    }

    @Test fun readsAlacCookieAndDoesNotInferMp4aCodecWithoutDecoderConfig() {
        val cookie = ByteBuffer.allocate(28).apply {
            put(9, 24)
            put(13, 2)
            putInt(24, 96_000)
        }.array()
        val tracks = readIso(mp4(
            track(1, "alac", box("alac", cookie), intArrayOf(1024), intArrayOf(1, 4096), rate = 96_000),
            track(2, "mp4a", byteArrayOf(), intArrayOf(500), intArrayOf(1, 1024)),
        ))
        assertEquals(AudioCodec.ALAC, tracks[0].codec)
        assertEquals(24, tracks[0].bitDepth)
        assertEquals(96000, tracks[0].sampleRateHz)
        assertEquals(2, tracks[0].channelCount)
        assertEquals(192_000L, tracks[0].averageBitrateBps)
        assertEquals(AudioCodec.UNKNOWN, tracks[1].codec)
        assertNull(tracks[1].profile)
        val lc = AudioTrackInfo(AudioCodec.UNKNOWN).withAacConfig(ByteBuffer.wrap(byteArrayOf(0x12, 0x10)))
        assertEquals(AudioCodec.AAC, lc.codec)
        assertEquals(AudioTrackProfile.AAC_LC, lc.profile)
        assertEquals(44_100, lc.sampleRateHz)
    }

    @Test fun clippedFinalDolbyDeltaDoesNotShortenTheCodedAccessUnit() {
        val sizeTable = box("stsz", ints(0, 768, 40))
        val file = mp4(track(
            1, "ec-3", box("dec3", dec3(peakKbps = 768, joc = true)),
            intArrayOf(), intArrayOf(39, 1536, 1, 96), sizes = sizeTable,
        ), dataSize = 31_000)
        assertEquals(192_000L, readIso(file).single().averageBitrateBps)
        val malformed = mp4(track(
            1, "ec-3", box("dec3", dec3(peakKbps = 768, joc = true)),
            intArrayOf(), intArrayOf(2, 96, 38, 1536), sizes = sizeTable,
        ), dataSize = 31_000)
        assertNull(readIso(malformed).single().averageBitrateBps)
    }

    @Test fun compactSizesUseOnlyTheDeclaredNibbleCountAndVariableDurations() {
        val compact = box("stz2", ints(0, 4, 3) + byteArrayOf(0x34, 0x5f))
        val file = mp4(track(4, "Opus", byteArrayOf(), intArrayOf(), intArrayOf(2, 480, 1, 960), sizes = compact))
        assertEquals(2_400L, readIso(file).single().averageBitrateBps)
    }

    @Test fun incompleteAndFragmentedTimingReturnUnknownBitrate() {
        val wrong = track(1, "ec-3", byteArrayOf(), intArrayOf(6, 7), intArrayOf(1, 1536))
        assertNull(readIso(mp4(wrong)).single().averageBitrateBps)
        val valid = track(2, "ec-3", byteArrayOf(), intArrayOf(6, 7), intArrayOf(2, 1536))
        assertNull(readIso(mp4(valid, box("mvex", byteArrayOf()))).single().averageBitrateBps)
        assertNull(readIso(mp4(valid, dataSize = 10)).single().averageBitrateBps)
        assertNull(averageBitrate(Long.MAX_VALUE, 1, Long.MAX_VALUE))
    }

    @Test fun rangeReaderSkipsMediaPayloadAndEnforcesTheCallbackContract() {
        val file = mp4(track(4, "ac-4", box("dac4", dac4(2, false, true)), intArrayOf(500), intArrayOf(1, 1024)))
        val reads = mutableListOf<Pair<Long, Int>>()
        val range = IsoAudioTracks.read(file.size.toLong()) { offset, target ->
            reads += offset to target.remaining()
            target.put(file, offset.toInt(), target.remaining())
        }!!
        assertEquals(readIso(file), range)
        assertEquals(AudioTrackProfile.AC4_IMS, range.single().profile)
        assertEquals(187_500L, range.single().averageBitrateBps)
        assertFalse(reads.any { (offset, size) -> offset < 4112 && offset + size > 16 })
        assertThrows(EOFException::class.java) {
            IsoAudioTracks.read(file.size.toLong()) { _, target -> target.put(0) }
        }
        val cause = EOFException("truncated transport")
        assertSame(cause, assertThrows(EOFException::class.java) {
            IsoAudioTracks.read(file.size.toLong()) { _, _ -> throw cause }
        })
    }

    @Test fun matchesExactTrackAndRejectsAmbiguousOrIncompatibleCandidates() {
        val a = AudioTrackInfo(AudioCodec.EAC3, trackId = 4, sampleRateHz = 48000, channelCount = 6)
        val b = a.copy(trackId = 9, channelCount = 2)
        val tracks = listOf(a, b)
        assertSame(a, matchAudioTrack(tracks, "4", "audio/eac3-joc", null, null))
        assertSame(b, matchAudioTrack(tracks, null, "audio/eac3", 48000, 2))
        assertNull(matchAudioTrack(tracks, null, "audio/eac3", 48000, null))
        assertNull(matchAudioTrack(tracks, "8", "audio/eac3", null, null))
        assertNull(matchAudioTrack(tracks, "4", "audio/alac", null, null))
        assertEquals(AudioCodec.UNKNOWN, AudioCodec.fromMimeType("audio/mp4"))
        assertEquals(AudioCodec.DSD, AudioCodec.fromMimeType("audio/x-dsd"))
        assertEquals(AudioCodec.DSD, AudioCodec.fromMimeType("audio/dff"))
        assertEquals(AudioCodec.DSD, AudioCodec.fromMimeType("audio/x-dff"))
    }

    @Test fun channelLayoutRequiresAnExplicitPositionalMaskAndAConsistentCount() {
        assertEquals("FL / FR", androidChannelLayout(0x0c, 2))
        assertEquals("FL / FR / FC / LFE / SL / SR", androidChannelLayout(0x183c, 6))
        assertNull(androidChannelLayout(0x183c, 2))
        assertNull(androidChannelLayout(0x4000_0003, 2))
        assertNull(androidChannelLayout(0x4, 1))
        assertNull(androidChannelLayout(null, 2))
    }

    @Test fun dsfUsesOneBitPerSampleAndIgnoresPaddingAndMetadata() {
        val dsf = ByteBuffer.allocate(132).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("DSD ".toByteArray()); putLong(28); putLong(132); putLong(124)
            put("fmt ".toByteArray()); putLong(52); putInt(1); putInt(0); putInt(2); putInt(2)
            putInt(2_822_400); putInt(8); putLong(80); putInt(16); putInt(0)
            put("data".toByteArray()); putLong(44)
        }.array()
        val track = readDsd(dsf)!!
        assertEquals(AudioCodec.DSD, track.codec)
        assertEquals(1, track.bitDepth)
        assertEquals(5_644_800L, track.averageBitrateBps)
        assertEquals("FL / FR", track.channelLayout)
        val mismatchedType = dsf.copyOf().apply { this[48] = 7 }
        assertNull(readDsd(mismatchedType)!!.channelLayout)
        assertNull(readDsd(dsf.copyOf(95)))
    }

    @Test fun dsdiffDistinguishesCompressedDstFromRawDsd() {
        fun dff(type: String, speakers: String = "SLFTSRGT"): ByteArray = chunk("FRM8", "DSD ".toByteArray() + chunk(
            "PROP", "SND ".toByteArray() + chunk("FS  ", ints(5_644_800)) +
                chunk("CHNL", byteArrayOf(0, 2) + speakers.toByteArray()) +
                chunk("CMPR", type.toByteArray() + byteArrayOf(0)),
        ) + chunk(type, ByteArray(32)))
        val raw = readDsd(dff("DSD "))!!
        assertEquals(AudioCodec.DSD, raw.codec)
        assertEquals(11_289_600L, raw.averageBitrateBps)
        assertEquals("FL / FR", raw.channelLayout)
        assertEquals("FR / FL", readDsd(dff("DSD ", "SRGTSLFT"))!!.channelLayout)
        assertNull(readDsd(dff("DSD ", "SLFTMLFT"))!!.channelLayout)
        val compressed = readDsd(dff("DST "))!!
        assertEquals(AudioCodec.DST, compressed.codec)
        assertNull(compressed.averageBitrateBps)
    }

    @Test fun platformFrameReadersRejectTruncationAndCountEac3DependentsOnce() {
        fun ec3(dependent: Boolean): ByteArray = ByteArray(128).apply {
            this[0] = 0x0b
            this[1] = 0x77
            this[2] = if (dependent) 0x40 else 0
            this[3] = 63
            this[4] = 0x34 // 48 kHz, six blocks, stereo
            this[5] = 0x80.toByte() // bsid 16
        }
        val packet = ec3(false) + ec3(true)
        val timing = dolbyPacketTiming(ByteBuffer.wrap(packet), AudioCodec.EAC3)!!
        assertEquals(1536L, timing.samples)
        assertEquals(48000, timing.sampleRate)
        assertEquals(64_000L, averageBitrate(packet.size.toLong(), timing.samples, timing.sampleRate.toLong()))
        assertNull(dolbyPacketTiming(ByteBuffer.wrap(packet.copyOf(145)), AudioCodec.EAC3))
        val mpeg = ByteBuffer.allocate(417).apply { putInt(0, 0xfffb9000.toInt()) }
        assertEquals(PacketTiming(1152, 44100), mpegPacketTiming(mpeg))
        mpeg.limit(415)
        assertNull(mpegPacketTiming(mpeg))

        // ADTS AAC frame: 44.1 kHz (index 4), 743-byte frame, 1 raw data block (1024 samples) -> ~256 kbps
        val adtsFrame = ByteArray(743).apply {
            this[0] = 0xff.toByte()
            this[1] = 0xf1.toByte() // MPEG-4, layer 0, no CRC (7-byte header)
            this[2] = 0x50.toByte() // profile AAC-LC, sampleRateIdx=4 (44.1kHz)
            this[3] = (0x80 or ((743 ushr 11) and 0x03)).toByte()
            this[4] = ((743 ushr 3) and 0xff).toByte()
            this[5] = (((743 and 0x07) shl 5) or 0x1f).toByte()
            this[6] = 0xfc.toByte() // 0 additional blocks -> 1024 samples
        }
        val adtsTiming = adtsPacketTiming(ByteBuffer.wrap(adtsFrame))!!
        assertEquals(PacketTiming(1024, 44100), adtsTiming)
        assertEquals(255_987L, averageBitrate(adtsFrame.size.toLong(), adtsTiming.samples, adtsTiming.sampleRate.toLong()))
        assertNull(adtsPacketTiming(ByteBuffer.wrap(adtsFrame.copyOf(700))))
    }

    @Test fun codecFromMimeTypeHandlesDolbyAtmosAndCodecsParameters() {
        assertEquals(AudioCodec.EAC3, AudioCodec.fromMimeType("audio/eac3joc"))
        assertEquals(AudioCodec.AC4, AudioCodec.fromMimeType("audio/ac4-ims"))
        assertEquals(AudioCodec.AC4, AudioCodec.fromMimeType("audio/ac4-ajoc"))
        assertEquals(AudioCodec.ALAC, AudioCodec.fromMimeType("audio/mp4; codecs=alac"))
        assertEquals(AudioCodec.AAC, AudioCodec.fromMimeType("audio/mp4; codecs=\"mp4a.40.2\""))
        assertEquals(AudioCodec.UNKNOWN, AudioCodec.fromMimeType("audio/mp4"))
    }

    @Test fun multiTrackMp4ReturnsBothStereoAacAndDolbyAtmosTracks() {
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
        val tracks = readIso(mp4(stereoAac, atmosEc3, dataSize = 10_000))
        assertEquals(listOf(1L, 2L), tracks.map { it.trackId })

        val stereo = tracks[0]
        assertEquals(AudioCodec.AAC, stereo.codec)
        assertEquals(AudioTrackProfile.AAC_LC, stereo.profile)
        assertNull(stereo.dolbyAtmos)
        assertEquals(44_100, stereo.sampleRateHz)
        assertEquals(2, stereo.channelCount)
        assertEquals("FL / FR", stereo.channelLayout)
        assertEquals(255_987L, stereo.averageBitrateBps)

        val atmos = tracks[1]
        assertEquals(AudioCodec.EAC3, atmos.codec)
        assertEquals(AudioTrackProfile.EAC3_JOC, atmos.profile)
        assertEquals(true, atmos.dolbyAtmos)
        assertEquals(48_000, atmos.sampleRateHz)
        assertEquals(6, atmos.channelCount)
        assertEquals("FL / FR / FC / LFE / SL / SR", atmos.channelLayout)
        assertEquals(768_000L, atmos.averageBitrateBps)
    }

    @Test fun fileChannelNonZeroStartOffsetPreservesChannelPosition() {
        val movie = mp4(
            track(5, "ec-3", box("dec3", dec3(peakKbps = 768, joc = true)), intArrayOf(3072, 3072), intArrayOf(2, 1536)),
            dataSize = 10_000,
        )
        val prefix = ByteArray(17) { 0x44 }
        val suffix = ByteArray(11) { 0x55 }
        val path = Files.createTempFile("audio-probe-offset", ".mp4")
        try {
            Files.write(path, prefix + movie + suffix)
            FileChannel.open(path).use { channel ->
                channel.position(5L)
                val tracks = IsoAudioTracks.read(channel, prefix.size.toLong(), movie.size.toLong())!!
                assertEquals(5L, channel.position())
                assertEquals(5L, tracks.single().trackId)
                assertEquals(AudioTrackProfile.EAC3_JOC, tracks.single().profile)
                assertEquals(768_000L, tracks.single().averageBitrateBps)
            }
        } finally {
            Files.deleteIfExists(path)
        }
    }

    @Test fun truncatedFileChannelPropagatesEofException() {
        val full = mp4(
            track(1, "ec-3", box("dec3", dec3(peakKbps = 768, joc = true)), intArrayOf(3072, 3072), intArrayOf(2, 1536)),
            dataSize = 10_000,
        )
        val path = Files.createTempFile("audio-probe-truncated", ".mp4")
        try {
            Files.write(path, full.copyOf(full.size / 2))
            FileChannel.open(path).use { channel ->
                assertThrows(EOFException::class.java) {
                    IsoAudioTracks.read(channel, 0L, full.size.toLong())
                }
            }
        } finally {
            Files.deleteIfExists(path)
        }
    }

    @Test fun sixtyFourBitExtendedBoxesDecodeAudioTracksAndBitrate() {
        val atmosTrack = track(
            id = 7,
            type = "ec-3",
            config = box("dec3", dec3(peakKbps = 768, joc = true)),
            sampleSizes = intArrayOf(3072, 3072),
            times = intArrayOf(2, 1536),
            rate = 48_000,
        )
        val file = box("ftyp", ByteArray(4)) +
            box64("mdat", ByteArray(10_000)) +
            box64("moov", atmosTrack)

        val tracks = readIso(file)
        assertEquals(7L, tracks.single().trackId)
        assertEquals(AudioCodec.EAC3, tracks.single().codec)
        assertEquals(AudioTrackProfile.EAC3_JOC, tracks.single().profile)
        assertEquals(true, tracks.single().dolbyAtmos)
        assertEquals(768_000L, tracks.single().averageBitrateBps)
    }

    @Test fun fragmentedMp4WithMoofReturnsTracksWithNullBitrate() {
        val atmosTrack = track(
            id = 3,
            type = "ec-3",
            config = box("dec3", dec3(peakKbps = 768, joc = true)),
            sampleSizes = intArrayOf(3072, 3072),
            times = intArrayOf(2, 1536),
            rate = 48_000,
        )
        val fragmented = box("ftyp", ByteArray(4)) +
            box("moov", atmosTrack) +
            box("moof", ByteArray(16)) +
            box("mdat", ByteArray(10_000))

        val tracks = readIso(fragmented)
        assertEquals(3L, tracks.single().trackId)
        assertEquals(AudioCodec.EAC3, tracks.single().codec)
        assertEquals(AudioTrackProfile.EAC3_JOC, tracks.single().profile)
        assertEquals(true, tracks.single().dolbyAtmos)
        assertNull(tracks.single().averageBitrateBps)
    }

    @Test fun oversizedMoovReturnsNullWithoutReadingPayload() {
        val ftyp = box("ftyp", ByteArray(0))
        val oversizedPayload = IsoContainerWalker.MAX_MOOV_BYTES + 1L
        val moovHeader = boxHeader64("moov", 16L + oversizedPayload)
        val total = ftyp.size.toLong() + 16L + oversizedPayload

        val result = IsoAudioTracks.read(total) { offset, target ->
            val count = target.remaining()
            assertTrue("Should not read oversized moov payload", count <= 8)
            when (offset) {
                0L -> target.put(ftyp, 0, count)
                8L -> target.put(moovHeader, 0, count)
                16L -> target.put(moovHeader, 8, count)
                else -> throw AssertionError("Unexpected read offset=$offset")
            }
        }
        assertNull(result)
    }

    private fun buildEsdsAacLc44100Stereo(avgBitrate: Int): ByteArray {
        val asc = byteArrayOf(0x12, 0x10) // AAC-LC, 44.1kHz, stereo
        val decSpecificInfo = byteArrayOf(0x05, asc.size.toByte()) + asc
        val decConfigBody = ByteBuffer.allocate(13 + decSpecificInfo.size).apply {
            put(0x40) // MPEG-4 Audio
            put(0x15) // audio stream
            put(0); put(0); put(0) // bufferSizeDB
            putInt(avgBitrate)
            putInt(avgBitrate)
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
        rate: Int = 48000,
        handler: String = "soun",
        sizes: ByteArray = box("stsz", ints(0, 0, sampleSizes.size, *sampleSizes)),
    ): ByteArray {
        val stsd = box("stsd", ints(0, 1) + box(type, ByteArray(28) + config))
        val stts = box("stts", ints(0, times.size / 2, *times))
        val table = box("minf", box("stbl", stsd + sizes + stts))
        val header = box("mdhd", ints(0, 0, 0, rate, 99999)) + box("hdlr", ints(0, 0) + handler.toByteArray())
        return box("trak", box("tkhd", ints(0, 0, 0, id)) + box("mdia", header + table))
    }

    private fun mp4(vararg tracks: ByteArray, dataSize: Int = 4096): ByteArray =
        box("ftyp", byteArrayOf()) + box("mdat", ByteArray(dataSize)) + box("moov", tracks.reduce(ByteArray::plus))

    private fun readIso(bytes: ByteArray): List<AudioTrackInfo> = withAsset(bytes) { channel, start ->
        IsoAudioTracks.read(channel, start, bytes.size.toLong())!!
    }

    private fun readDsd(bytes: ByteArray): AudioTrackInfo? = withAsset(bytes) { channel, start ->
        DsdAudioTrack.read(channel, start, bytes.size.toLong())
    }

    private fun <T> withAsset(bytes: ByteArray, open: (java.nio.channels.FileChannel, Long) -> T): T {
        val path = Files.createTempFile("audio-probe", ".bin")
        return try {
            Files.write(path, ByteArray(13) + bytes + ByteArray(9))
            java.nio.channels.FileChannel.open(path).use { open(it, 13) }
        } finally {
            Files.deleteIfExists(path)
        }
    }

    private fun dec3(peakKbps: Int, joc: Boolean, multiple: Boolean = false): ByteArray = bits {
        put(peakKbps, 13); put(if (multiple) 1 else 0, 3)
        repeat(if (multiple) 2 else 1) { index ->
            put(0, 2); put(16, 5); put(0, 5); put(7, 3); put(1, 1)
            put(0, 3); put(index, 4); put(0, if (index == 0) 1 else 9)
        }
        if (joc) { put(1, 8); put(16, 8) }
    }

    private fun dac4(version: Int, ajoc: Boolean, atmos: Boolean): ByteArray {
        val presentation = bits {
            put(31, 5); put(1, 3) // single group, mdcompat
            put(0, 1); put(0, 19); put(0, 3) // no ID, coded channels, core or filter
            put(1, 1); put(0, 2); put(1, 8) // one object substream in this group
            put(0, 3); put(if (ajoc) 1 else 0, 1)
            if (ajoc) { put(1, 1); put(3, 6) }
            put(0, 4); put(0, 1) // composition and no content type
            put(0, 4) // no virtualization, additional EMDF, bitrate or alternative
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

    private fun box(type: String, payload: ByteArray): ByteArray = ints(payload.size + 8) + type.toByteArray() + payload

    private fun boxHeader64(type: String, size64: Long): ByteArray =
        ByteBuffer.allocate(16).putInt(1).put(type.toByteArray()).putLong(size64).array()

    private fun box64(type: String, payload: ByteArray): ByteArray =
        boxHeader64(type, payload.size.toLong() + 16L) + payload

    private fun chunk(type: String, payload: ByteArray): ByteArray =
        type.toByteArray() + ByteBuffer.allocate(8).putLong(payload.size.toLong()).array() + payload + ByteArray(payload.size % 2)

    private fun bits(write: BitFixture.() -> Unit): ByteArray = BitFixture().apply(write).bytes()

    private class BitFixture {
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
