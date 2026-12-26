package com.amplayer.navidrome.core.playback.media.dsd

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.ParserException
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import com.amplayer.navidrome.core.model.AudioDeviceCategory
import com.amplayer.navidrome.core.model.DsdDeliveryMode
import com.amplayer.navidrome.core.model.DsdOutputMode
import com.amplayer.navidrome.core.model.MixerNegotiationStatus
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.DsdDeliveryObservation
import com.amplayer.navidrome.core.playback.PlaybackOutputDeviceCapabilities
import com.amplayer.navidrome.core.playback.PlaybackOutputRoutes
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.cache.PlaybackStreamRequest
import com.amplayer.navidrome.core.playback.cache.PluginStreamResolutionCache
import com.amplayer.navidrome.core.playback.stream.safePlaybackMessage
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.min
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

@UnstableApi
class DsdPlaybackHardeningTest {

    @After
    fun tearDown() {
        PlaybackOutputRoutes.stop()
    }

    @Test
    fun resolvesExact44_1kAnd48kDsdFamiliesThroughDsd512() {
        // 44.1 kHz family
        assertEquals(88_200 to 4, DsdExtractor.resolveTargetPcmRate(2_822_400))
        assertEquals(176_400 to 4, DsdExtractor.resolveTargetPcmRate(5_644_800))
        assertEquals(176_400 to 8, DsdExtractor.resolveTargetPcmRate(11_289_600))
        assertEquals(176_400 to 16, DsdExtractor.resolveTargetPcmRate(22_579_200))
        // 48 kHz family
        assertEquals(96_000 to 4, DsdExtractor.resolveTargetPcmRate(3_072_000))
        assertEquals(192_000 to 4, DsdExtractor.resolveTargetPcmRate(6_144_000))
        assertEquals(192_000 to 8, DsdExtractor.resolveTargetPcmRate(12_288_000))
        assertEquals(192_000 to 16, DsdExtractor.resolveTargetPcmRate(24_576_000))
    }

    @Test
    fun preservesLeftRightChannelOrderAndLsbMsbParityAcrossDsfAndDff() {
        val blockSize = 64
        val leftBytes = ByteArray(blockSize) { 0xFF.toByte() } // all 1s -> strong positive
        val rightBytes = ByteArray(blockSize) { 0x00.toByte() } // all 0s -> strong negative

        val dsf = buildPlanarDsf(
            dsdRateHz = 2_822_400,
            channelData = listOf(leftBytes, rightBytes),
            blockSize = blockSize,
            lsbFirst = true,
        )
        val dff = buildInterleavedDff(
            dsdRateHz = 2_822_400,
            channelData = listOf(leftBytes, rightBytes),
        )

        val dsfFloats = extractPcmFloats(DsdExtractor(), dsf)
        val dffFloats = extractPcmFloats(DsdExtractor(), dff)
        assertEquals(dsfFloats.size, dffFloats.size)
        // Inspect steady-state last frame (after FIR filter warm-up)
        val lastL = dsfFloats[dsfFloats.size - 2]
        val lastR = dsfFloats[dsfFloats.size - 1]
        assertTrue("Left channel must be strongly positive, got $lastL", lastL > 0.8f)
        assertTrue("Right channel must be strongly negative, got $lastR", lastR < -0.8f)
        // Symmetric bytes (0xFF/0x00) yield bit-identical output between DSF LSB and DFF MSB
        assertArrayEquals(
            dsfFloats.map { it.toRawBits() }.toIntArray(),
            dffFloats.map { it.toRawBits() }.toIntArray(),
        )

        // Asymmetric bit pattern verifies LSB-first vs MSB-first bit reversal agreement
        val asymLsb = ByteArray(blockSize) { 0xB1.toByte() } // 10110001 LSB -> 10001101 MSB = 0x8D
        val asymMsb = ByteArray(blockSize) { 0x8D.toByte() }
        val dsfAsym = extractPcmFloats(
            DsdExtractor(),
            buildPlanarDsf(2_822_400, listOf(asymLsb, asymLsb), blockSize = blockSize, lsbFirst = true),
        )
        val dffAsym = extractPcmFloats(
            DsdExtractor(),
            buildInterleavedDff(2_822_400, listOf(asymMsb, asymMsb)),
        )
        assertArrayEquals(
            dsfAsym.map { it.toRawBits() }.toIntArray(),
            dffAsym.map { it.toRawBits() }.toIntArray(),
        )
    }

    @Test
    fun downmixes51MultichannelDsfAndDffDeterministicallyToStereoAndRefusesDop() {
        val blockSize = 64
        val silence = ByteArray(blockSize) { 0x69.toByte() }
        val hot = ByteArray(blockSize) { 0xFF.toByte() }
        // 5.1 layout: FL=silence, FR=silence, C=hot, LFE=silence, SL=hot, SR=silence
        // If surround/center were silently dropped, both L & R would be near 0.
        // With ITU-R BS.775 downmix, Left receives C + SL (> Right which receives C only), both > 0 and <= 1.0.
        val channels51 = listOf(silence, silence, hot, silence, hot, silence)
        val dsf51 = buildPlanarDsf(
            dsdRateHz = 3_072_000,
            channelData = channels51,
            blockSize = blockSize,
            lsbFirst = true,
            channelType = 7, // DSF 5.1
        )
        val dff51 = buildInterleavedDff(
            dsdRateHz = 3_072_000,
            channelData = channels51,
        )

        // Even if DoP gate claims allowed, >2ch MUST stay DSD_TO_PCM stereo downmix
        val dopAlwaysAllow: (Int) -> DopGateDecision = { rate ->
            DopGateDecision(
                allowed = true,
                targetSampleRateHz = rate / 16,
                targetPcmEncoding = C.ENCODING_PCM_24BIT,
                deliveryMode = DsdDeliveryMode.DOP,
                reason = "Verified Bit-Perfect",
            )
        }

        val dsfOut = RecordingExtractorOutput()
        val dsfExtractor = DsdExtractor(dopGateProvider = dopAlwaysAllow)
        dsfExtractor.init(dsfOut)
        runExtractorToEnd(dsfExtractor, dsf51)

        val dsfFmt = checkNotNull(dsfOut.track.format)
        assertEquals(96_000, dsfFmt.sampleRate)
        assertEquals(2, dsfFmt.channelCount)
        assertEquals(C.ENCODING_PCM_FLOAT, dsfFmt.pcmEncoding)
        val obs = checkNotNull(dsfFmt.customData as? DsdDeliveryObservation)
        assertEquals(DsdDeliveryMode.DSD_TO_PCM, obs.mode)
        assertEquals(3_072_000, obs.sourceSampleRateHz)
        assertEquals(6, obs.sourceChannelCount)
        assertTrue(obs.downmixedToStereo)
        assertEquals(DsdFormatSupport.REASON_MULTICHANNEL_DOWNMIX, obs.conversionReason)

        val dsfFloats = toFloatArray(dsfOut.track.bytes.toByteArray())
        val lastL = dsfFloats[dsfFloats.size - 2]
        val lastR = dsfFloats[dsfFloats.size - 1]
        assertTrue("Downmixed L should contain C+SL (> 0.3), got $lastL", lastL > 0.3f)
        assertTrue("Downmixed R should contain C (> 0.15), got $lastR", lastR > 0.15f)
        assertTrue("Downmixed L ($lastL) should exceed R ($lastR) due to SL", lastL > lastR + 0.1f)
        assertTrue("No clipping", dsfFloats.all { abs(it) <= 1.0f })

        // Seek map bytePosition uses 6 source channels (not 2 output channels)
        val seekMap = checkNotNull(dsfOut.seekMap)
        assertEquals(92L, seekMap.getSeekPoints(0L).first.position)
        val endPts = seekMap.getSeekPoints(seekMap.durationUs)
        assertEquals(92L + (blockSize.toLong() * 6L), endPts.first.position)

        // DFF 5.1 downmix produces valid stereo output with identical channel metadata
        val dffOut = RecordingExtractorOutput()
        val dffExtractor = DsdExtractor(dopGateProvider = dopAlwaysAllow)
        dffExtractor.init(dffOut)
        runExtractorToEnd(dffExtractor, dff51)
        val dffFmt = checkNotNull(dffOut.track.format)
        assertEquals(2, dffFmt.channelCount)
        assertEquals(96_000, dffFmt.sampleRate)
        assertTrue((dffFmt.customData as DsdDeliveryObservation).downmixedToStereo)
    }

    @Test
    fun reportsLocalizedErrorCodesForCorruptedDstAndMalformedTruncatedDsdFiles() {
        // 1. Corrupted/empty DST-compressed DFF (missing FRTE/DSTF) throws ParserException carrying DsdMalformedContainerException
        val corruptedDstDff = buildDstDff()
        val dstEx = assertThrows(ParserException::class.java) {
            val extractor = DsdExtractor()
            extractor.init(RecordingExtractorOutput())
            runExtractorToEnd(extractor, corruptedDstDff)
        }
        val dstPlaybackEx = object : PlaybackException(
            "Corrupted DST",
            dstEx,
            ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            android.os.Bundle.EMPTY,
            0L,
        ) {}
        assertEquals(DsdErrorClassifier.ERROR_CODE_DSD_MALFORMED, dstPlaybackEx.safePlaybackMessage())
        assertEquals(
            DsdErrorClassifier.ERROR_CODE_DSD_DST_UNSUPPORTED,
            DsdErrorClassifier.classifyCauseChain(listOf(DsdDstUnsupportedException())),
        )

        // 2. Truncated DSF header throws ParserException carrying DsdMalformedContainerException
        val truncatedDsf = "DSD \u001c\u0000\u0000\u0000\u0000\u0000\u0000\u0000".toByteArray(Charsets.ISO_8859_1)
        val malEx = assertThrows(ParserException::class.java) {
            val extractor = DsdExtractor()
            extractor.init(RecordingExtractorOutput())
            runExtractorToEnd(extractor, truncatedDsf)
        }
        val malPlaybackEx = object : PlaybackException(
            "Malformed DSF",
            malEx,
            ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            android.os.Bundle.EMPTY,
            0L,
        ) {}
        assertEquals(DsdErrorClassifier.ERROR_CODE_DSD_MALFORMED, malPlaybackEx.safePlaybackMessage())
    }

    @Test
    fun supportsSeekResetAndConsecutiveTrackSwitchingAcross44_1kAnd48kTracks() {
        val dsf44 = buildPlanarDsf(
            dsdRateHz = 2_822_400,
            channelData = listOf(ByteArray(128) { 0xFF.toByte() }, ByteArray(128) { 0x69.toByte() }),
            blockSize = 64,
            lsbFirst = true,
        )
        val extractor1 = DsdExtractor()
        val out1 = RecordingExtractorOutput()
        extractor1.init(out1)
        runExtractorToEnd(extractor1, dsf44)
        val fullPass = out1.track.bytes.toByteArray()

        // Seek back to 0 and re-read produces bit-identical PCM stream
        out1.track.bytes.reset()
        extractor1.seek(92L, 0L)
        runExtractorToEnd(extractor1, dsf44, startPos = 92L)
        assertArrayEquals(fullPass, out1.track.bytes.toByteArray())

        // Consecutive switch to 48k DSD128 DFF
        val dff48 = buildInterleavedDff(
            dsdRateHz = 6_144_000,
            channelData = listOf(ByteArray(64) { 0x69.toByte() }, ByteArray(64) { 0xFF.toByte() }),
        )
        val extractor2 = DsdExtractor()
        val out2 = RecordingExtractorOutput()
        extractor2.init(out2)
        runExtractorToEnd(extractor2, dff48)
        assertEquals(192_000, out2.track.format!!.sampleRate)
        assertEquals(2, out2.track.format!!.channelCount)
    }

    @Test
    fun propagatesPluginServerTranscodedSourceFormatAndClearsStaleRouteFallbackReason() {
        val cache = PluginStreamResolutionCache(
            songLookup = { _, _ -> null },
            nowMs = { 1_000L },
            defaultShortTtlMs = 60_000L,
            maxShortTtlMs = 120_000L,
            noStoreUrlHandoffTtlMs = 30_000L,
        )
        val req = PlaybackStreamRequest(
            serverId = ServerId("plugin:navidrome:home"),
            songId = "dsd-1",
            transcodeProfile = TranscodeProfile.WiFiDefault,
            qualityTier = AudioQualityTier.LOSSLESS,
        )
        cache.recordResolution(
            req,
            ResolvedStreamMedia(
                uri = "https://nas.example/stream/dsd-1.flac",
                actualQuality = AudioQualityTier.LOSSLESS,
                mimeType = "audio/flac",
                sampleRateHz = 88_200,
                bitDepth = 24,
                isServerTranscoded = true,
                sourceFormat = "DSD64",
            ),
        )
        val telemetry = checkNotNull(cache.peekTelemetry(req))
        assertEquals(true, telemetry.isServerTranscoded)
        assertEquals("DSD64", telemetry.sourceFormat)

        // Verify PlaybackOutputRoutes clears stale DoP fallback reason cleanly
        PlaybackOutputRoutes.bindDopRuntime(
            settingsProvider = {
                PlaybackSettings(
                    directBypass = false,
                    dsdOutputMode = DsdOutputMode.DOP_WHEN_VERIFIED_BIT_PERFECT,
                )
            },
            volumeProvider = { 1.0f },
            onInvalidatedMidStream = {},
        )
        PlaybackOutputRoutes.setTargetCapabilitiesForTesting(
            PlaybackOutputDeviceCapabilities(
                deviceId = 7,
                category = AudioDeviceCategory.USB_DAC,
                supportsBitPerfectMixer = false,
            ),
        )
        val decision = PlaybackOutputRoutes.evaluateDopGate(2_822_400)
        assertFalse(decision.allowed)
        assertNotNull(PlaybackOutputRoutes.currentDopFallbackReason())

        PlaybackOutputRoutes.clearStaleDsdRouteMetadata()
        assertNull(PlaybackOutputRoutes.currentDopFallbackReason())
    }

    private fun extractPcmFloats(extractor: DsdExtractor, bytes: ByteArray): FloatArray {
        val out = RecordingExtractorOutput()
        extractor.init(out)
        runExtractorToEnd(extractor, bytes)
        return toFloatArray(out.track.bytes.toByteArray())
    }

    private fun toFloatArray(pcmBytes: ByteArray): FloatArray {
        val fb = ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        return FloatArray(fb.remaining()).also { fb.get(it) }
    }

    private fun runExtractorToEnd(extractor: DsdExtractor, bytes: ByteArray, startPos: Long = 0L) {
        var pos = startPos
        val holder = PositionHolder()
        var steps = 0
        while (steps++ < 10_000) {
            val input = memoryInput(bytes, pos)
            when (extractor.read(input, holder)) {
                Extractor.RESULT_END_OF_INPUT -> return
                Extractor.RESULT_SEEK -> pos = holder.position
                Extractor.RESULT_CONTINUE -> pos = input.position
            }
        }
        error("Extractor did not finish")
    }

    private fun buildPlanarDsf(
        dsdRateHz: Int,
        channelData: List<ByteArray>,
        blockSize: Int,
        lsbFirst: Boolean,
        channelType: Int = channelData.size,
    ): ByteArray {
        val channels = channelData.size
        val bytesPerChannel = channelData.first().size
        val groups = bytesPerChannel / blockSize
        val payloadSize = bytesPerChannel * channels
        val totalSize = 92L + payloadSize
        val out = ByteArrayOutputStream()
        fun le32(v: Int) = out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array())
        fun le64(v: Long) = out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(v).array())

        out.write("DSD ".encodeToByteArray())
        le64(28L)
        le64(totalSize)
        le64(0L)
        out.write("fmt ".encodeToByteArray())
        le64(52L)
        le32(1)
        le32(0)
        le32(channelType)
        le32(channels)
        le32(dsdRateHz)
        le32(if (lsbFirst) 1 else 8)
        le64(bytesPerChannel.toLong() * 8L)
        le32(blockSize)
        le32(0)
        out.write("data".encodeToByteArray())
        le64(12L + payloadSize)
        for (g in 0 until groups) {
            val off = g * blockSize
            for (ch in 0 until channels) {
                out.write(channelData[ch], off, blockSize)
            }
        }
        return out.toByteArray()
    }

    private fun buildInterleavedDff(
        dsdRateHz: Int,
        channelData: List<ByteArray>,
    ): ByteArray {
        val channels = channelData.size
        val bytesPerChannel = channelData.first().size
        val interleaved = ByteArray(bytesPerChannel * channels)
        for (i in 0 until bytesPerChannel) {
            for (ch in 0 until channels) {
                interleaved[i * channels + ch] = channelData[ch][i]
            }
        }
        val prop = ByteArrayOutputStream().apply {
            write("SND ".encodeToByteArray())
            write("FS  ".encodeToByteArray())
            write(be64(4L))
            write(be32(dsdRateHz))
            write("CHNL".encodeToByteArray())
            write(be64(2L + channels * 4L))
            write(be16(channels))
            repeat(channels) { write("SLFT".encodeToByteArray()) }
            write("CMPR".encodeToByteArray())
            write(be64(4L))
            write("DSD ".encodeToByteArray())
        }.toByteArray()
        val body = ByteArrayOutputStream().apply {
            write("PROP".encodeToByteArray())
            write(be64(prop.size.toLong()))
            write(prop)
            write("DSD ".encodeToByteArray())
            write(be64(interleaved.size.toLong()))
            write(interleaved)
        }.toByteArray()
        return ByteArrayOutputStream().apply {
            write("FRM8".encodeToByteArray())
            write(be64(4L + body.size.toLong()))
            write("DSD ".encodeToByteArray())
            write(body)
        }.toByteArray()
    }

    private fun buildDstDff(): ByteArray {
        val prop = ByteArrayOutputStream().apply {
            write("SND ".encodeToByteArray())
            write("FS  ".encodeToByteArray())
            write(be64(4L))
            write(be32(2_822_400))
            write("CHNL".encodeToByteArray())
            write(be64(10L))
            write(be16(2))
            write("SLFT".encodeToByteArray())
            write("SRGT".encodeToByteArray())
            write("CMPR".encodeToByteArray())
            write(be64(4L))
            write("DST ".encodeToByteArray())
        }.toByteArray()
        val body = ByteArrayOutputStream().apply {
            write("PROP".encodeToByteArray())
            write(be64(prop.size.toLong()))
            write(prop)
            write("DST ".encodeToByteArray())
            write(be64(16L))
            write(ByteArray(16))
        }.toByteArray()
        return ByteArrayOutputStream().apply {
            write("FRM8".encodeToByteArray())
            write(be64(4L + body.size.toLong()))
            write("DSD ".encodeToByteArray())
            write(body)
        }.toByteArray()
    }

    private fun be16(v: Int): ByteArray = ByteBuffer.allocate(2).order(ByteOrder.BIG_ENDIAN).putShort(v.toShort()).array()
    private fun be32(v: Int): ByteArray = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(v).array()
    private fun be64(v: Long): ByteArray = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putLong(v).array()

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
}
