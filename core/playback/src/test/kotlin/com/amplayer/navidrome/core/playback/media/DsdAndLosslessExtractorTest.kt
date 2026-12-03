package com.amplayer.navidrome.core.playback.media

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.ParserException
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import com.amplayer.navidrome.core.playback.media.ape.ApeExtractor
import com.amplayer.navidrome.core.playback.media.ape.LOCAL_APE_MIME
import com.amplayer.navidrome.core.playback.media.dsd.DsdExtractor
import com.amplayer.navidrome.core.playback.media.dsd.DsdToPcmConverter
import com.amplayer.navidrome.core.playback.media.wavpack.AUDIO_WAVPACK_MIME
import com.amplayer.navidrome.core.playback.media.wavpack.WavPackExtractor
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.min
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

@UnstableApi
class DsdAndLosslessExtractorTest {

    @Test
    fun dsdRateResolutionMapsDsd64AndDsd128AndDsd256Properly() {
        assertEquals(88_200 to 4, DsdExtractor.resolveTargetPcmRate(2_822_400))
        assertEquals(96_000 to 4, DsdExtractor.resolveTargetPcmRate(3_072_000))
        assertEquals(176_400 to 4, DsdExtractor.resolveTargetPcmRate(5_644_800))
        assertEquals(176_400 to 8, DsdExtractor.resolveTargetPcmRate(11_289_600))
    }

    @Test
    fun dsdToPcmConverterProducesSilentOutputForDsdSilenceAndPositiveForOnes() {
        val conv = DsdToPcmConverter(channels = 1, decimationBytesPerSample = 4, lsbFirst = true)
        val silenceBlock = ByteArray(4) { 0x69 }
        repeat(6) {
            val sample = conv.decimateOneSample(0, silenceBlock, 0)
            assertTrue("Expected near-zero output for 0x69 DSD silence, got $sample", abs(sample) < 0.05f)
        }

        val onesBlock = ByteArray(4) { 0xFF.toByte() }
        var high = 0f
        repeat(8) {
            high = conv.decimateOneSample(0, onesBlock, 0)
        }
        assertTrue("Expected positive PCM output for all-1s DSD, got $high", high > 0.8f)
    }

    @Test
    fun dsdExtractorSniffsReadsAndSeeksSyntheticDsfFile() {
        val blockSize = 64
        val channels = 2
        val dsdRate = 2_822_400
        val payloadSize = blockSize * channels * 2 // 2 block groups
        val totalFileSize = 92L + payloadSize
        val dsf = ByteArray(totalFileSize.toInt())
        val bb = ByteBuffer.wrap(dsf).order(ByteOrder.LITTLE_ENDIAN)

        // DSD chunk (28 bytes)
        bb.put("DSD ".encodeToByteArray())
        bb.putLong(28L)
        bb.putLong(totalFileSize)
        bb.putLong(0L)
        // fmt chunk (52 bytes)
        bb.put("fmt ".encodeToByteArray())
        bb.putLong(52L)
        bb.putInt(1) // format version
        bb.putInt(0) // format id
        bb.putInt(2) // channel type
        bb.putInt(channels)
        bb.putInt(dsdRate)
        bb.putInt(1) // LSB first
        bb.putLong((blockSize * 2 * 8).toLong()) // sample count per channel
        bb.putInt(blockSize)
        bb.putInt(0) // reserved
        // data chunk (12 + payload)
        bb.put("data".encodeToByteArray())
        bb.putLong(12L + payloadSize)
        for (i in 92 until dsf.size) {
            dsf[i] = 0x69
        }

        val extractor = DsdExtractor()
        val sniffInput = memoryInput(dsf)
        assertTrue(extractor.sniff(sniffInput))
        assertEquals(0L, sniffInput.peekPosition)
        assertFalse(extractor.sniff(memoryInput("RIFF12345678WAVE".encodeToByteArray())))

        val output = RecordingExtractorOutput()
        extractor.init(output)
        runExtractorToEnd(extractor, dsf)

        val fmt = output.track.format
        assertNotNull(fmt)
        assertEquals(MimeTypes.AUDIO_RAW, fmt!!.sampleMimeType)
        assertEquals(88_200, fmt.sampleRate)
        assertEquals(2, fmt.channelCount)
        assertEquals(C.ENCODING_PCM_FLOAT, fmt.pcmEncoding)
        assertTrue(output.seekMap!!.isSeekable)
        // 128 bytes per channel / 4 bytes per PCM sample = 32 PCM frames * 2 channels * 4 bytes = 256 bytes
        assertEquals(256, output.track.bytes.size())

        extractor.seek(0L, 100L)
        val pts = output.seekMap!!.getSeekPoints(0L)
        assertEquals(92L, pts.first.position)
    }

    @Test
    fun dsdExtractorSniffsAndReadsSyntheticDffAndRejectsDst() {
        val dff = buildSyntheticDff(compression = "DSD ", dsdRate = 5_644_800, channels = 2, payloadBytes = 32)
        val extractor = DsdExtractor()
        assertTrue(extractor.sniff(memoryInput(dff)))

        val output = RecordingExtractorOutput()
        extractor.init(output)
        runExtractorToEnd(extractor, dff)
        val fmt = output.track.format!!
        assertEquals(176_400, fmt.sampleRate)
        assertEquals(2, fmt.channelCount)
        assertEquals(C.ENCODING_PCM_FLOAT, fmt.pcmEncoding)
        // 32 bytes / (4 * 2) = 4 PCM frames * 2 ch * 4 bytes = 32 bytes
        assertEquals(32, output.track.bytes.size())

        val dst = buildSyntheticDff(compression = "DST ", dsdRate = 2_822_400, channels = 2, payloadBytes = 16)
        val dstExtractor = DsdExtractor()
        dstExtractor.init(RecordingExtractorOutput())
        assertThrows(ParserException::class.java) {
            runExtractorToEnd(dstExtractor, dst)
        }
    }

    @Test
    fun wavPackExtractorSniffsAndEmitsCompletePacket() {
        val payload = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        val block = ByteArray(32 + payload.size)
        val bb = ByteBuffer.wrap(block).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("wvpk".encodeToByteArray())
        bb.putInt(24 + payload.size) // ckSize
        bb.putShort(0x0410.toShort()) // version
        bb.putShort(0) // block_index_u8 / total_samples_u8
        bb.putInt(1024) // total_samples
        bb.putInt(0) // block_index
        bb.putInt(1024) // block_samples
        // flags: stereo (bit 2 = 0), 44100 Hz (index 9 << 23), initial + final (0x1800)
        bb.putInt((9 shl 23) or 0x1800)
        bb.putInt(0) // crc
        payload.copyInto(block, 32)

        val extractor = WavPackExtractor()
        assertTrue(extractor.sniff(memoryInput(block)))
        assertFalse(extractor.sniff(memoryInput("fLaC0000000000000000000000000000".encodeToByteArray())))

        val output = RecordingExtractorOutput()
        extractor.init(output)
        runExtractorToEnd(extractor, block)
        val fmt = output.track.format!!
        assertEquals(AUDIO_WAVPACK_MIME, fmt.sampleMimeType)
        assertEquals(44_100, fmt.sampleRate)
        assertEquals(2, fmt.channelCount)
        assertEquals(block.size, output.track.bytes.size())
    }

    @Test
    fun apeExtractorSniffsParsesHeaderAndEmitsPackets() {
        // Build a synthetic MAC 3.99 file with 1 frame of 16 bytes
        val headerLen = 24
        val seekTableLen = 4
        val framePayload = byteArrayOf(10, 20, 30, 40, 50, 60, 70, 80)
        val firstFramePos = 52 + headerLen + seekTableLen
        val file = ByteArray(firstFramePos + framePayload.size)
        val bb = ByteBuffer.wrap(file).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("MAC ".encodeToByteArray())
        bb.putShort(3990.toShort()) // version
        bb.putShort(0)
        // Descriptor (44 bytes after 8-byte prefix = total 52)
        bb.putInt(52) // descriptor_length
        bb.putInt(headerLen) // header_length
        bb.putInt(seekTableLen) // seektable_length
        bb.putInt(0) // wavheader_length
        bb.putInt(framePayload.size) // audio_data_length
        bb.putInt(0) // audio_data_length_high
        bb.putInt(0) // wavtail_length
        bb.position(52)
        // Header (24 bytes)
        bb.putShort(2000.toShort()) // compression_type
        bb.putShort(0) // format_flags (16-bit)
        bb.putInt(73728) // blocks_per_frame
        bb.putInt(1024) // final_frame_blocks
        bb.putInt(1) // total_frames
        bb.putShort(16.toShort()) // bps
        bb.putShort(2.toShort()) // channels
        bb.putInt(44_100) // sample_rate
        // Seektable (1 entry)
        bb.putInt(firstFramePos)
        framePayload.copyInto(file, firstFramePos)

        val extractor = ApeExtractor()
        assertTrue(extractor.sniff(memoryInput(file)))
        val output = RecordingExtractorOutput()
        extractor.init(output)
        runExtractorToEnd(extractor, file)

        val fmt = output.track.format!!
        assertEquals(LOCAL_APE_MIME, fmt.sampleMimeType)
        assertEquals(44_100, fmt.sampleRate)
        assertEquals(2, fmt.channelCount)
        assertEquals(8, fmt.initializationData.first().size)
        // 8-byte FFmpeg packet header (nblocks + skip) + 8-byte frame payload
        assertEquals(16, output.track.bytes.size())
    }

    private fun buildSyntheticDff(
        compression: String,
        dsdRate: Int,
        channels: Int,
        payloadBytes: Int,
    ): ByteArray {
        val propSub = ByteArrayOutputStream().apply {
            write("SND ".encodeToByteArray())
            // FS
            write("FS  ".encodeToByteArray())
            write(ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putLong(4L).array())
            write(ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(dsdRate).array())
            // CHNL
            write("CHNL".encodeToByteArray())
            write(ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putLong(2L + channels * 4L).array())
            write(ByteBuffer.allocate(2).order(ByteOrder.BIG_ENDIAN).putShort(channels.toShort()).array())
            repeat(channels) { write("SLFT".encodeToByteArray()) }
            // CMPR
            write("CMPR".encodeToByteArray())
            write(ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putLong(4L).array())
            write(compression.encodeToByteArray())
        }.toByteArray()

        val dsdPayload = ByteArray(payloadBytes) { 0x69 }
        val formPayloadSize = 4L + (12L + propSub.size) + (12L + dsdPayload.size)
        return ByteArrayOutputStream().apply {
            write("FRM8".encodeToByteArray())
            write(ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putLong(formPayloadSize).array())
            write("DSD ".encodeToByteArray())
            write("PROP".encodeToByteArray())
            write(ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putLong(propSub.size.toLong()).array())
            write(propSub)
            write("DSD ".encodeToByteArray())
            write(ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putLong(dsdPayload.size.toLong()).array())
            write(dsdPayload)
        }.toByteArray()
    }

    private fun runExtractorToEnd(extractor: Extractor, data: ByteArray) {
        var pos = 0L
        val holder = PositionHolder()
        var steps = 0
        while (steps++ < 1_000) {
            val input = memoryInput(data, startPos = pos)
            val res = extractor.read(input, holder)
            when (res) {
                Extractor.RESULT_END_OF_INPUT -> return
                Extractor.RESULT_SEEK -> pos = holder.position
                Extractor.RESULT_CONTINUE -> pos = input.position
            }
        }
        error("Extractor did not terminate")
    }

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

        override fun format(format: Format) {
            this.format = format
        }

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

        override fun sampleMetadata(
            timeUs: Long,
            flags: Int,
            size: Int,
            offset: Int,
            cryptoData: TrackOutput.CryptoData?,
        ) = Unit
    }

    private class RecordingExtractorOutput : ExtractorOutput {
        val track = RecordingTrackOutput()
        var seekMap: SeekMap? = null

        override fun track(id: Int, type: Int): TrackOutput = track
        override fun endTracks() = Unit
        override fun seekMap(seekMap: SeekMap) {
            this.seekMap = seekMap
        }
    }
}
