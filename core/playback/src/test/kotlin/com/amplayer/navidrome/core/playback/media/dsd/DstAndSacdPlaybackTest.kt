package com.amplayer.navidrome.core.playback.media.dsd

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.DefaultContentMetadata
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import com.amplayer.navidrome.core.mediacontainer.DstFrameDecoder
import com.amplayer.navidrome.core.mediacontainer.SacdAreaType
import com.amplayer.navidrome.core.mediacontainer.SacdEncryptedIsoException
import com.amplayer.navidrome.core.mediacontainer.SacdFrameFormat
import com.amplayer.navidrome.core.mediacontainer.SacdIsoParser
import com.amplayer.navidrome.core.mediacontainer.SacdIsoPlaybackPath
import com.amplayer.navidrome.core.model.DsdDeliveryMode
import com.amplayer.navidrome.core.playback.DsdDeliveryObservation
import com.amplayer.navidrome.core.playback.download.AudioRouteTarget
import com.amplayer.navidrome.core.playback.download.UnifiedAudioDataSourceFactory
import com.amplayer.navidrome.core.playback.stream.safePlaybackMessage
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.URI
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.NavigableSet
import java.util.Random
import java.util.TreeSet
import kotlin.math.abs
import kotlin.math.min
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@UnstableApi
class DstAndSacdPlaybackTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun extractsDstCompressedDffWithDstiAndLinearSeekBitIdenticalToUncompressedDff() {
        val rng = Random(4242L)
        val frame1Raw = ByteArray(DstFrameDecoder.DSD64_BYTES_PER_CHANNEL * 2).also(rng::nextBytes)
        val frame2Raw = ByteArray(DstFrameDecoder.DSD64_BYTES_PER_CHANNEL * 2).also(rng::nextBytes)
        val allRaw = frame1Raw + frame2Raw

        val dstFrame1 = encodeSimpleCodedDstFrame(frame1Raw, channels = 2)
        val dstFrame2 = encodeSimpleCodedDstFrame(frame2Raw, channels = 2)

        val uncompressedDff = buildPlainDff(2_822_400, 2, allRaw)
        val dstDffWithIndex = buildDstDff(2_822_400, 2, listOf(dstFrame1, dstFrame2), includeDsti = true, includeDstc = true)
        val dstDffWithoutIndex = buildDstDff(2_822_400, 2, listOf(dstFrame1, dstFrame2), includeDsti = false, includeDstc = false)

        val expectedPcm = extractAllPcmBytes(DsdExtractor(), uncompressedDff)
        val dstIndexedPcm = extractAllPcmBytes(DsdExtractor(), dstDffWithIndex)
        val dstLinearPcm = extractAllPcmBytes(DsdExtractor(), dstDffWithoutIndex)

        assertArrayEquals("DST DFF with DSTI must decode bit-identical to uncompressed DFF", expectedPcm, dstIndexedPcm)
        assertArrayEquals("DST DFF without DSTI must decode bit-identical to uncompressed DFF", expectedPcm, dstLinearPcm)

        // Seek to frame 2 (~13_333 us) with DSTI and without DSTI (linear scan fallback)
        val frame2SeekUs = 13_334L
        val seekIndexed = extractAfterSeek(dstDffWithIndex, frame2SeekUs)
        val seekLinear = extractAfterSeek(dstDffWithoutIndex, frame2SeekUs)
        assertTrue("Seek to frame 2 must produce audio", seekIndexed.isNotEmpty())
        assertArrayEquals("DSTI seek and linear-scan fallback must match exactly", seekIndexed, seekLinear)
        // Frame 2 output length should be exactly half of 2-frame track
        assertEquals(expectedPcm.size / 2, seekIndexed.size)
    }

    @Test
    fun extracts51MultichannelDstDffWithStereoDownmix() {
        val bytesPerCh = DstFrameDecoder.DSD64_BYTES_PER_CHANNEL
        val raw6ch = ByteArray(bytesPerCh * 6)
        // Center (ch 2) and Surround Left (ch 4) hot = 0xFF, others neutral = 0x69
        for (i in 0 until bytesPerCh) {
            raw6ch[i * 6 + 0] = 0x69.toByte()
            raw6ch[i * 6 + 1] = 0x69.toByte()
            raw6ch[i * 6 + 2] = 0xFF.toByte()
            raw6ch[i * 6 + 3] = 0x69.toByte()
            raw6ch[i * 6 + 4] = 0xFF.toByte()
            raw6ch[i * 6 + 5] = 0x69.toByte()
        }
        val dstFrame = ByteArray(1 + raw6ch.size).apply {
            this[0] = 0x00 // dstCoded=0 6ch
            raw6ch.copyInto(this, 1)
        }
        val dstDff = buildDstDff(2_822_400, 6, listOf(dstFrame), includeDsti = true, includeDstc = false)

        val out = RecordingExtractorOutput()
        val extractor = DsdExtractor(downmixMultichannelToStereo = true)
        extractor.init(out)
        runExtractorToEnd(extractor, dstDff)

        val fmt = checkNotNull(out.track.format)
        assertEquals(88_200, fmt.sampleRate)
        assertEquals(2, fmt.channelCount)
        val obs = checkNotNull(fmt.customData as? DsdDeliveryObservation)
        assertEquals(DsdDeliveryMode.DSD_TO_PCM, obs.mode)
        assertEquals(6, obs.sourceChannelCount)
        assertTrue(obs.downmixedToStereo)

        val floats = toFloatArray(out.track.bytes.toByteArray())
        val lastL = floats[floats.size - 2]
        val lastR = floats[floats.size - 1]
        assertTrue("Downmixed L ($lastL) should exceed R ($lastR)", lastL > lastR + 0.1f)
    }

    @Test
    fun playsSacdIsoVirtualTracksWithBoundaryIsolationSeekAndDstMultichannel() {
        val isoFile = tempFolder.newFile("playback_sacd.iso")
        // Track 1 Stereo: all 0xFF (+1.0); Track 2 Stereo: all 0x00 (-1.0)
        // If track 1 bled into track 2's sectors, track 1's tail would drop below 0!
        val t1Raw = ByteArray(2032 * 4) { 0xFF.toByte() }
        val t2Raw = ByteArray(2032 * 4) { 0x00.toByte() }

        // Multi-Ch 5.1 Track 1 DST: 2 coded DST frames spanning multiple sectors
        val rng = Random(9911L)
        val mchFrame1Raw = ByteArray(DstFrameDecoder.DSD64_BYTES_PER_CHANNEL * 6).also(rng::nextBytes)
        val mchFrame2Raw = ByteArray(DstFrameDecoder.DSD64_BYTES_PER_CHANNEL * 6).also(rng::nextBytes)
        val mchDst1 = encodeSimpleCodedDstFrame(mchFrame1Raw, channels = 6)
        val mchDst2 = encodeSimpleCodedDstFrame(mchFrame2Raw, channels = 6)

        writePlaybackSacdIso(isoFile, t1Raw, t2Raw, listOf(mchDst1, mchDst2))
        val disc = checkNotNull(SacdIsoParser.parse(isoFile))
        val stereo = checkNotNull(disc.stereoArea)
        val mch = checkNotNull(disc.multichannelArea)

        fun openTrackStream(areaType: SacdAreaType, trackIdx: Int): ByteArray {
            val area = if (areaType == SacdAreaType.STEREO) stereo else mch
            val track = area.tracks[trackIdx]
            val path = SacdIsoPlaybackPath(
                sourceUri = isoFile.toURI().toString(),
                areaType = areaType,
                trackNumber = track.trackNumber,
                startLsn = track.startLsn,
                lengthLsn = track.lengthLsn,
                sectorSize = disc.sectorSize,
                sectorDataOffset = disc.sectorDataOffset,
                frameFormat = track.frameFormat,
                channelCount = track.channelCount,
                sampleRateHz = track.sampleRateHz,
                durationMs = track.durationMs,
            )
            val ds = createJvmFileSacdDataSource()
            return readAllFromDataSource(ds, path.encode())
        }

        // Verify UnifiedAudioDataSourceFactory routes both file: and content:// SACD virtual URIs as local original tracks
        val router = UnifiedAudioDataSourceFactory(
            simpleCache = NoOpTestCache(),
            remoteUpstreamFactory = DataSource.Factory { error("Network must not be used for SACD") },
            offlineFileLookup = { _, _ -> null },
            isOfflineMode = { true },
        )
        val stereo1Path = SacdIsoPlaybackPath(
            sourceUri = isoFile.toURI().toString(),
            areaType = SacdAreaType.STEREO,
            trackNumber = 1,
            startLsn = stereo.tracks[0].startLsn,
            lengthLsn = stereo.tracks[0].lengthLsn,
            sectorSize = disc.sectorSize,
            sectorDataOffset = disc.sectorDataOffset,
            frameFormat = stereo.frameFormat,
            channelCount = stereo.channelCount,
            sampleRateHz = stereo.sampleRateHz,
            durationMs = stereo.tracks[0].durationMs,
        )
        val filePlan = router.resolvePlan(stereo1Path.encode())
        assertEquals(AudioRouteTarget.LOCAL_OFFLINE_FILE, filePlan.target)
        assertEquals(true, filePlan.isSourceOriginal)
        val safPlan = router.resolvePlan(stereo1Path.copy(sourceUri = "content://docs/tree/music/disc.iso").encode())
        assertEquals(AudioRouteTarget.LOCAL_CONTENT_URI, safPlan.target)
        assertEquals(true, safPlan.isSourceOriginal)

        // 1. Track 1 Stereo: must stay strongly positive (+1.0) all the way to the last sample (zero bleed into Track 2!)
        val t1Bytes = openTrackStream(SacdAreaType.STEREO, 0)
        val t1Extractor = DsdExtractor()
        assertTrue(t1Extractor.sniff(memoryInput(t1Bytes, 0L)))
        val t1Floats = toFloatArray(extractAllPcmBytes(t1Extractor, t1Bytes))
        assertTrue("Track 1 tail must be > +0.85 (no bleed from Track 2), got ${t1Floats.last()}", t1Floats.last() > 0.85f)

        // 2. Track 2 Stereo (cross-track switch): must be strongly negative (-1.0)
        val t2Bytes = openTrackStream(SacdAreaType.STEREO, 1)
        val t2Floats = toFloatArray(extractAllPcmBytes(DsdExtractor(), t2Bytes))
        assertTrue("Track 2 tail must be < -0.85, got ${t2Floats.last()}", t2Floats.last() < -0.85f)

        // 3. Within-track seek on Stereo Track 1 produces valid bounded PCM without bleeding
        val seekedT1 = toFloatArray(extractAfterSeek(t1Bytes, 5_000L))
        assertTrue("Seeked Track 1 must emit samples", seekedT1.isNotEmpty())
        assertTrue("Seeked Track 1 must remain positive", seekedT1.last() > 0.85f)

        // 4. Multi-Channel 5.1 DST virtual track decodes both multi-sector DST frames and downmixes cleanly
        val mchBytes = openTrackStream(SacdAreaType.MULTICHANNEL, 0)
        val mchOut = RecordingExtractorOutput()
        val mchExtractor = DsdExtractor(downmixMultichannelToStereo = true)
        mchExtractor.init(mchOut)
        runExtractorToEnd(mchExtractor, mchBytes)
        val mchFmt = checkNotNull(mchOut.track.format)
        assertEquals(88_200, mchFmt.sampleRate)
        assertEquals(2, mchFmt.channelCount)
        assertEquals(6, (mchFmt.customData as DsdDeliveryObservation).sourceChannelCount)
        assertTrue((mchFmt.customData as DsdDeliveryObservation).downmixedToStereo)
        assertTrue("Decoded 5.1 DST SACD track must produce audio", mchOut.track.bytes.size() > 0)

        // 5. Within-track seek on DST SACD track cleanly syncs to next frame_start == 1 packet
        val seekedMch = extractAfterSeek(mchBytes, 14_000L)
        assertTrue("Seeked DST SACD track must decode remaining frame cleanly", seekedMch.isNotEmpty())
    }

    @Test
    fun rejectsEncryptedSacdVirtualUriWithTypedLocalizedErrorCode() {
        val encryptedPath = SacdIsoPlaybackPath(
            sourceUri = "file:///music/locked.iso",
            areaType = SacdAreaType.STEREO,
            trackNumber = 1,
            startLsn = 600L,
            lengthLsn = 10L,
            sectorSize = 2048,
            sectorDataOffset = 0,
            frameFormat = SacdFrameFormat.DSD_3_IN_16,
            channelCount = 2,
            sampleRateHz = 2_822_400,
            durationMs = 5_000L,
            encrypted = true,
        )
        val ds = createJvmFileSacdDataSource()
        val ex = assertThrows(IOException::class.java) {
            ds.openVirtual(encryptedPath.encode())
        }
        assertTrue(ex.cause is SacdEncryptedIsoException)

        val playbackEx = object : PlaybackException(
            "Encrypted SACD",
            ex,
            ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            android.os.Bundle.EMPTY,
            0L,
        ) {}
        assertEquals(DsdErrorClassifier.ERROR_CODE_SACD_ENCRYPTED, playbackEx.safePlaybackMessage())
    }

    private fun createJvmFileSacdDataSource(): SacdIsoDataSource = SacdIsoDataSource { sourceUri, physicalOffset, length ->
        val file = if (sourceUri.startsWith("file:")) File(URI(sourceUri)) else File(sourceUri)
        val raf = RandomAccessFile(file, "r")
        raf.seek(physicalOffset)
        var remaining = length
        object : SacdIsoDataSource.UpstreamSliceReader {
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (remaining <= 0L) return C.RESULT_END_OF_INPUT
                val toRead = minOf(length.toLong(), remaining).toInt()
                val n = raf.read(buffer, offset, toRead)
                if (n <= 0) return C.RESULT_END_OF_INPUT
                remaining -= n.toLong()
                return n
            }
            override fun close() = raf.close()
        }
    }

    private fun readAllFromDataSource(ds: SacdIsoDataSource, uriString: String): ByteArray {
        val out = ByteArrayOutputStream()
        try {
            ds.openVirtual(uriString)
            val buf = ByteArray(4096)
            while (true) {
                val read = ds.read(buf, 0, buf.size)
                if (read == C.RESULT_END_OF_INPUT || read <= 0) break
                out.write(buf, 0, read)
            }
        } finally {
            ds.close()
        }
        return out.toByteArray()
    }

    private fun extractAllPcmBytes(extractor: DsdExtractor, bytes: ByteArray): ByteArray {
        val out = RecordingExtractorOutput()
        extractor.init(out)
        runExtractorToEnd(extractor, bytes)
        return out.track.bytes.toByteArray()
    }

    private fun extractAfterSeek(bytes: ByteArray, seekTimeUs: Long): ByteArray {
        val extractor = DsdExtractor()
        val out = RecordingExtractorOutput()
        extractor.init(out)
        // Step once to parse header and obtain SeekMap
        val holder = PositionHolder()
        var pos = 0L
        while (out.seekMap == null) {
            val input = memoryInput(bytes, pos)
            when (extractor.read(input, holder)) {
                Extractor.RESULT_SEEK -> pos = holder.position
                Extractor.RESULT_CONTINUE -> pos = input.position
                Extractor.RESULT_END_OF_INPUT -> break
            }
        }
        val seekPoint = checkNotNull(out.seekMap).getSeekPoints(seekTimeUs).first
        out.track.bytes.reset()
        extractor.seek(seekPoint.position, seekPoint.timeUs)
        runExtractorToEnd(extractor, bytes, startPos = seekPoint.position)
        return out.track.bytes.toByteArray()
    }

    private fun runExtractorToEnd(extractor: DsdExtractor, bytes: ByteArray, startPos: Long = 0L) {
        var pos = startPos
        val holder = PositionHolder()
        var steps = 0
        while (steps++ < 20_000) {
            val input = memoryInput(bytes, pos)
            when (extractor.read(input, holder)) {
                Extractor.RESULT_END_OF_INPUT -> return
                Extractor.RESULT_SEEK -> pos = holder.position
                Extractor.RESULT_CONTINUE -> pos = input.position
            }
        }
        error("Extractor did not finish")
    }

    private fun encodeSimpleCodedDstFrame(rawInterleaved: ByteArray, channels: Int): ByteArray {
        val coefs = intArrayOf(48, -24, 12, -6)
        val ptable = intArrayOf(15, 35, 55, 75, 95, 115, 127)
        val bits = ArrayList<Int>(40_000)
        fun put(v: Int, n: Int) {
            for (i in n - 1 downTo 0) bits += (v ushr i) and 1
        }
        fun putSigned(v: Int, n: Int) = put(if (v < 0) (1 shl n) + v else v, n)

        put(1, 1); put(1, 1); put(1, 1); put(1, 1); put(1, 1); put(1, 1)
        repeat(channels) { put(1, 1) } // HalfProb=true
        put(coefs.size - 1, 7); put(0, 1)
        for (c in coefs) putSigned(c, 9)
        put(ptable.size - 1, 6); put(0, 1)
        for (p in ptable) put(p, 7)

        var a = 4095
        var c = 0
        val acBits = ArrayList<Int>(40_000).apply { add(0) }
        fun acEnc(bit: Int, prob: Int) {
            val ap = ((a ushr 8) or ((a ushr 7) and 1)) * prob
            val h = a - ap
            if (bit == 1) { c += h; a = ap } else { a = h }
            while (a < 2048) {
                a = a shl 1
                if (c >= 4096) {
                    c -= 4096
                    var idx = acBits.size - 1
                    while (idx >= 0 && acBits[idx] == 1) { acBits[idx] = 0; idx-- }
                    acBits[idx] = 1
                }
                acBits += (c ushr 11) and 1
                c = (c shl 1) and 0xFFF
            }
        }
        var x = coefs[0] and 0x7F
        var rev7 = 0
        repeat(7) { rev7 = (rev7 shl 1) or (x and 1); x = x ushr 1 }
        acEnc(0, rev7 + 1)
        val histLo = LongArray(channels) { -0x5555_5555_5555_5556L }
        val bitsPerCh = DstFrameDecoder.DSD64_BYTES_PER_CHANNEL * 8
        for (b in 0 until bitsPerCh) {
            val byteIdx = b ushr 3
            val shift = 7 - (b and 7)
            for (ch in 0 until channels) {
                var pred = 0
                val lo = histLo[ch]
                for (k in coefs.indices) {
                    pred += if (((lo ushr k) and 1L) != 0L) coefs[k] else -coefs[k]
                }
                val prob = if (b < coefs.size) 128 else ptable[(abs(pred) ushr 3).coerceAtMost(ptable.size - 1)] + 1
                val actual = (rawInterleaved[byteIdx * channels + ch].toInt() ushr shift) and 1
                acEnc(actual xor (if (pred >= 0) 1 else 0), prob)
                histLo[ch] = (lo shl 1) or actual.toLong()
            }
        }
        for (i in 11 downTo 0) acBits += (c ushr i) and 1
        bits.addAll(acBits)

        val out = ByteArray((bits.size + 7) / 8)
        for (i in bits.indices) {
            if (bits[i] != 0) out[i ushr 3] = (out[i ushr 3].toInt() or (1 shl (7 - (i and 7)))).toByte()
        }
        return out
    }

    private fun buildPlainDff(rateHz: Int, channels: Int, rawInterleaved: ByteArray): ByteArray {
        val prop = buildDffProp(rateHz, channels, "DSD ")
        val body = ByteArrayOutputStream().apply {
            write("PROP".encodeToByteArray()); write(be64(prop.size.toLong())); write(prop)
            write("DSD ".encodeToByteArray()); write(be64(rawInterleaved.size.toLong())); write(rawInterleaved)
            if ((rawInterleaved.size and 1) != 0) write(0)
        }.toByteArray()
        return ByteArrayOutputStream().apply {
            write("FRM8".encodeToByteArray()); write(be64(4L + body.size)); write("DSD ".encodeToByteArray()); write(body)
        }.toByteArray()
    }

    private fun buildDstDff(
        rateHz: Int,
        channels: Int,
        frames: List<ByteArray>,
        includeDsti: Boolean,
        includeDstc: Boolean,
    ): ByteArray {
        val prop = buildDffProp(rateHz, channels, "DST ")
        val dstPayload = ByteArrayOutputStream()
        dstPayload.write("FRTE".encodeToByteArray())
        dstPayload.write(be64(6L))
        dstPayload.write(be32(frames.size))
        dstPayload.write(be16(75))

        // Absolute offset of DST chunk payload = 16 (FRM8+size+DSD ) + 12 + prop.size + 12 (DST +size)
        val dstChunkPayloadBase = 16L + 12L + prop.size.toLong() + 12L
        val dstiOffsets = mutableListOf<Pair<Long, Int>>()
        for (frame in frames) {
            if (includeDstc) {
                dstPayload.write("DSTC".encodeToByteArray())
                dstPayload.write(be64(4L))
                dstPayload.write(be32(0x12345678))
            }
            val payloadAbsOffset = dstChunkPayloadBase + dstPayload.size().toLong() + 12L
            dstiOffsets += payloadAbsOffset to frame.size
            dstPayload.write("DSTF".encodeToByteArray())
            dstPayload.write(be64(frame.size.toLong()))
            dstPayload.write(frame)
            if ((frame.size and 1) != 0) dstPayload.write(0)
        }
        val dstBytes = dstPayload.toByteArray()
        val body = ByteArrayOutputStream().apply {
            write("PROP".encodeToByteArray()); write(be64(prop.size.toLong())); write(prop)
            write("DST ".encodeToByteArray()); write(be64(dstBytes.size.toLong())); write(dstBytes)
            if ((dstBytes.size and 1) != 0) write(0)
            if (includeDsti) {
                write("DSTI".encodeToByteArray())
                write(be64(dstiOffsets.size * 12L))
                for ((off, len) in dstiOffsets) {
                    write(be64(off))
                    write(be32(len))
                }
            }
        }.toByteArray()
        return ByteArrayOutputStream().apply {
            write("FRM8".encodeToByteArray()); write(be64(4L + body.size)); write("DSD ".encodeToByteArray()); write(body)
        }.toByteArray()
    }

    private fun buildDffProp(rateHz: Int, channels: Int, cmpr: String): ByteArray = ByteArrayOutputStream().apply {
        write("SND ".encodeToByteArray())
        write("FS  ".encodeToByteArray()); write(be64(4L)); write(be32(rateHz))
        val speakers = if (channels == 2) listOf("SLFT", "SRGT") else listOf("MLFT", "MRGT", "C   ", "LFE ", "LS  ", "RS  ")
        write("CHNL".encodeToByteArray()); write(be64(2L + channels * 4L)); write(be16(channels))
        speakers.take(channels).forEach { write(it.encodeToByteArray()) }
        write("CMPR".encodeToByteArray()); write(be64(4L)); write(cmpr.encodeToByteArray())
    }.toByteArray()

    private fun writePlaybackSacdIso(
        file: File,
        stereoT1: ByteArray,
        stereoT2: ByteArray,
        mchDstFrames: List<ByteArray>,
    ) {
        val s1Secs = packPlainDsdSectors(stereoT1)
        val s2Secs = packPlainDsdSectors(stereoT2)
        val m1Secs = packDstSectors(mchDstFrames)
        val s1Start = 600L
        val s2Start = s1Start + s1Secs.size
        val m1Start = s2Start + s2Secs.size + 2L

        RandomAccessFile(file, "rw").use { raf ->
            raf.setLength((m1Start + m1Secs.size + 4L) * 2048L)
            fun putSec(lsn: Long, data: ByteArray) {
                raf.seek(lsn * 2048L); raf.write(data, 0, 2048)
            }
            val mtoc = ByteArray(2048)
            "SACDMTOC".encodeToByteArray().copyInto(mtoc, 0)
            putBe32(mtoc, 0x40, 530); putBe32(mtoc, 0x48, 550)
            putBe16(mtoc, 0x54, 3); putBe16(mtoc, 0x56, 3)
            putSec(510L, mtoc)

            // Stereo Area
            val sHdr = ByteArray(2048)
            "TWOCHTOC".encodeToByteArray().copyInto(sHdr, 0)
            putBe16(sHdr, 0x0A, 3); sHdr[0x10] = 0x04; sHdr[0x14] = 3; sHdr[0x20] = 2; sHdr[0x3B] = 2
            putSec(530L, sHdr)
            val sTrl1 = ByteArray(2048)
            "SACDTRL1".encodeToByteArray().copyInto(sTrl1, 0)
            putBe32(sTrl1, 0x08, s1Start.toInt()); putBe32(sTrl1, 0x0C, s2Start.toInt())
            putBe32(sTrl1, 0x404, s1Secs.size); putBe32(sTrl1, 0x408, s2Secs.size)
            putSec(531L, sTrl1)
            val sTrl2 = ByteArray(2048)
            "SACDTRL2".encodeToByteArray().copyInto(sTrl2, 0)
            // ~11.5 ms per 4 sectors @ DSD64 stereo (set 1 frame = 13ms so totalPcmFrames covers full sectors)
            sTrl2[0x406] = 1; sTrl2[0x40A] = 1
            putSec(532L, sTrl2)

            // Multi-Ch DST Area
            val mHdr = ByteArray(2048)
            "MULCHTOC".encodeToByteArray().copyInto(mHdr, 0)
            putBe16(mHdr, 0x0A, 3); mHdr[0x10] = 0x04; mHdr[0x14] = 0; mHdr[0x20] = 6; mHdr[0x3B] = 1
            putSec(550L, mHdr)
            val mTrl1 = ByteArray(2048)
            "SACDTRL1".encodeToByteArray().copyInto(mTrl1, 0)
            putBe32(mTrl1, 0x08, m1Start.toInt()); putBe32(mTrl1, 0x404, m1Secs.size)
            putSec(551L, mTrl1)
            val mTrl2 = ByteArray(2048)
            "SACDTRL2".encodeToByteArray().copyInto(mTrl2, 0)
            mTrl2[0x406] = mchDstFrames.size.toByte() // exact 75fps frames
            putSec(552L, mTrl2)

            s1Secs.forEachIndexed { i, d -> putSec(s1Start + i, d) }
            s2Secs.forEachIndexed { i, d -> putSec(s2Start + i, d) }
            m1Secs.forEachIndexed { i, d -> putSec(m1Start + i, d) }
        }
    }

    private fun packPlainDsdSectors(raw: ByteArray): List<ByteArray> {
        val out = mutableListOf<ByteArray>()
        var off = 0
        while (off < raw.size) {
            val len = minOf(2032, raw.size - off)
            val sec = ByteArray(2048)
            sec[0] = ((1 shl 5) or (1 shl 2)).toByte()
            putBe16(sec, 1, (1 shl 15) or (2 shl 11) or len)
            raw.copyInto(sec, 6, off, off + len)
            out += sec
            off += len
        }
        return out
    }

    private fun packDstSectors(frames: List<ByteArray>): List<ByteArray> {
        val out = mutableListOf<ByteArray>()
        for (frame in frames) {
            var off = 0
            var first = true
            while (off < frame.size) {
                val len = minOf(2000, frame.size - off)
                val sec = ByteArray(2048)
                val fi = if (first) 1 else 0
                sec[0] = ((1 shl 5) or (fi shl 2) or 1).toByte()
                putBe16(sec, 1, ((if (first) 1 else 0) shl 15) or (2 shl 11) or len)
                frame.copyInto(sec, 1 + 2 + fi * 4, off, off + len)
                out += sec
                off += len
                first = false
            }
        }
        return out
    }

    private fun toFloatArray(pcmBytes: ByteArray): FloatArray {
        val fb = ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        return FloatArray(fb.remaining()).also { fb.get(it) }
    }

    private fun be16(v: Int) = ByteBuffer.allocate(2).order(ByteOrder.BIG_ENDIAN).putShort(v.toShort()).array()
    private fun be32(v: Int) = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(v).array()
    private fun be64(v: Long) = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putLong(v).array()
    private fun putBe16(dst: ByteArray, o: Int, v: Int) { dst[o] = (v ushr 8).toByte(); dst[o + 1] = v.toByte() }
    private fun putBe32(dst: ByteArray, o: Int, v: Int) { ByteBuffer.wrap(dst, o, 4).order(ByteOrder.BIG_ENDIAN).putInt(v) }

    private fun memoryInput(bytes: ByteArray, startPos: Long = 0L): DefaultExtractorInput {
        var cursor = startPos.toInt()
        val reader = DataReader { target, offset, length ->
            if (cursor >= bytes.size) -1
            else {
                val count = min(length, bytes.size - cursor)
                bytes.copyInto(target, offset, cursor, cursor + count)
                cursor += count
                count
            }
        }
        return DefaultExtractorInput(reader, startPos, bytes.size.toLong())
    }

    private class RecordingTrackOutput : TrackOutput {
        var format: Format? = null
        val bytes = ByteArrayOutputStream()
        override fun format(format: Format) { this.format = format }
        override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int {
            val tmp = ByteArray(length)
            val read = input.read(tmp, 0, length)
            if (read > 0) bytes.write(tmp, 0, read)
            return read
        }
        override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
            bytes.write(data.data, data.position, length)
            data.skipBytes(length)
        }
        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) = Unit
    }

    private class RecordingExtractorOutput : ExtractorOutput {
        val track = RecordingTrackOutput()
        var seekMap: SeekMap? = null
        override fun track(id: Int, type: Int): TrackOutput = track
        override fun endTracks() = Unit
        override fun seekMap(seekMap: SeekMap) { this.seekMap = seekMap }
    }

    private class NoOpTestCache : Cache {
        override fun getUid(): Long = 0L
        override fun release() = Unit
        override fun addListener(key: String, listener: Cache.Listener): NavigableSet<CacheSpan> = TreeSet()
        override fun removeListener(key: String, listener: Cache.Listener) = Unit
        override fun getCachedSpans(key: String): NavigableSet<CacheSpan> = TreeSet()
        override fun getKeys(): MutableSet<String> = mutableSetOf()
        override fun getCacheSpace(): Long = 0L
        override fun startReadWrite(key: String, position: Long, length: Long): CacheSpan = throw UnsupportedOperationException()
        override fun startReadWriteNonBlocking(key: String, position: Long, length: Long): CacheSpan? = null
        override fun startFile(key: String, position: Long, length: Long): File = throw UnsupportedOperationException()
        override fun commitFile(file: File, length: Long) = Unit
        override fun releaseHoleSpan(holeSpan: CacheSpan) = Unit
        override fun removeResource(key: String) = Unit
        override fun removeSpan(span: CacheSpan) = Unit
        override fun isCached(key: String, position: Long, length: Long): Boolean = false
        override fun getCachedLength(key: String, position: Long, length: Long): Long = 0L
        override fun getCachedBytes(key: String, position: Long, length: Long): Long = 0L
        override fun applyContentMetadataMutations(key: String, mutations: ContentMetadataMutations) = Unit
        override fun getContentMetadata(key: String): ContentMetadata = DefaultContentMetadata.EMPTY
    }
}
