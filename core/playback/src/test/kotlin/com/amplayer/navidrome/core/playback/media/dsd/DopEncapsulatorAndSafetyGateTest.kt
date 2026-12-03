package com.amplayer.navidrome.core.playback.media.dsd

import android.media.AudioFormat
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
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
import com.amplayer.navidrome.core.playback.DsdDeliveryObservation
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@UnstableApi
class DopEncapsulatorAndSafetyGateTest {

    @Test
    fun dopEncapsulatorPacks24BitWithAlternatingMarkersAndBitReversal() {
        val enc = DopEncapsulator(pcmEncoding = C.ENCODING_PCM_24BIT, lsbFirst = true)
        // 2 frames, 2 channels, planar DSF layout: channelStride = 4 bytes
        // Ch0: [0x80, 0x12, 0xFF, 0x00] -> reversed: [0x01, 0x48, 0xFF, 0x00]
        // Ch1: [0x01, 0x48, 0xAA, 0x55] -> reversed: [0x80, 0x12, 0x55, 0xAA]
        val dsdPlanar = byteArrayOf(
            0x80.toByte(), 0x12, 0xFF.toByte(), 0x00,
            0x01, 0x48, 0xAA.toByte(), 0x55,
        )
        val out = ByteBuffer.allocate(2 * 2 * 3)
        enc.encodePlanar(
            dsdBytes = dsdPlanar,
            channelStride = 4,
            offsetInChannel = 0,
            frames = 2,
            channels = 2,
            outBuffer = out,
        )
        val expected = byteArrayOf(
            // Frame 0 (marker 0x05): LE 24-bit [newerMsb, olderMsb, marker]
            0x48, 0x01, 0x05, // Ch0: [0x01, 0x48] -> [0x48, 0x01, 0x05]
            0x12, 0x80.toByte(), 0x05, // Ch1: [0x80, 0x12] -> [0x12, 0x80, 0x05]
            // Frame 1 (marker 0xFA):
            0x00, 0xFF.toByte(), 0xFA.toByte(), // Ch0: [0xFF, 0x00]
            0xAA.toByte(), 0x55, 0xFA.toByte(), // Ch1: [0x55, 0xAA]
        )
        assertArrayEquals(expected, out.array())

        // Reset restores 0x05 on next frame
        enc.reset()
        val resetOut = ByteBuffer.allocate(1 * 2 * 3)
        enc.encodePlanar(dsdPlanar, channelStride = 4, offsetInChannel = 0, frames = 1, channels = 2, outBuffer = resetOut)
        assertEquals(0x05.toByte(), resetOut.array()[2])
        assertEquals(0x05.toByte(), resetOut.array()[5])
    }

    @Test
    fun dopEncapsulatorPacks32BitInterleavedMsbFirst() {
        val enc = DopEncapsulator(pcmEncoding = C.ENCODING_PCM_32BIT, lsbFirst = false)
        // DFF interleaved 1 byte/ch: [ch0_b0, ch1_b0, ch0_b1, ch1_b1] for frame 0, then frame 1
        val dffBytes = byteArrayOf(
            0x11, 0x22, 0x33, 0x44,
            0x55, 0x66, 0x77, 0x88.toByte(),
        )
        val out = ByteBuffer.allocate(2 * 2 * 4)
        enc.encodeInterleaved(dsdBytes = dffBytes, offset = 0, frames = 2, channels = 2, outBuffer = out)
        val expected = byteArrayOf(
            // Frame 0 (marker 0x05): LE 32-bit [0x00, newer, older, marker]
            0x00, 0x33, 0x11, 0x05,
            0x00, 0x44, 0x22, 0x05,
            // Frame 1 (marker 0xFA):
            0x00, 0x77, 0x55, 0xFA.toByte(),
            0x00, 0x88.toByte(), 0x66, 0xFA.toByte(),
        )
        assertArrayEquals(expected, out.array())
    }

    @Test
    fun dopSafetyGateAllowsVerifiedBitPerfectUsbDacAndFailsClosedOtherwise() {
        val valid = DopGateInput(
            dsdOutputMode = DsdOutputMode.DOP_WHEN_VERIFIED_BIT_PERFECT,
            directBypass = true,
            playbackSpeed = 1.0f,
            playerVolume = 1.0f,
            deviceCategory = AudioDeviceCategory.USB_DAC,
            mixerStatus = MixerNegotiationStatus.BIT_PERFECT_ACTIVE,
            dsdSampleRateHz = 2_822_400,
            supportedSampleRatesHz = listOf(44_100, 88_200, 176_400, 352_800),
            supportedPcmEncodings = listOf(AudioFormat.ENCODING_PCM_16BIT, AudioFormat.ENCODING_PCM_32BIT),
            negotiatedMixerSampleRateHz = 176_400,
            negotiatedMixerEncoding = AudioFormat.ENCODING_PCM_32BIT,
        )
        val ok = DopSafetyGate.evaluate(valid)
        assertTrue(ok.allowed)
        assertEquals(176_400, ok.targetSampleRateHz)
        assertEquals(C.ENCODING_PCM_32BIT, ok.targetPcmEncoding)
        assertEquals(DsdDeliveryMode.DOP, ok.deliveryMode)

        // DSD128 -> 352.8 kHz with 24-bit integer PCM
        val dsd128 = DopSafetyGate.evaluate(
            valid.copy(
                dsdSampleRateHz = 5_644_800,
                supportedPcmEncodings = listOf(AudioFormat.ENCODING_PCM_24BIT_PACKED),
                negotiatedMixerSampleRateHz = 352_800,
                negotiatedMixerEncoding = AudioFormat.ENCODING_PCM_24BIT_PACKED,
            ),
        )
        assertTrue(dsd128.allowed)
        assertEquals(352_800, dsd128.targetSampleRateHz)
        assertEquals(C.ENCODING_PCM_24BIT, dsd128.targetPcmEncoding)

        // Any safety violation must fail closed to DSD_TO_PCM
        val failCases = listOf(
            valid.copy(dsdOutputMode = DsdOutputMode.PCM_CONVERSION),
            valid.copy(directBypass = false),
            valid.copy(playbackSpeed = 1.05f),
            valid.copy(playerVolume = 0.8f),
            valid.copy(isOffload = true),
            valid.copy(isTunneling = true),
            valid.copy(deviceCategory = AudioDeviceCategory.WIRED),
            valid.copy(deviceCategory = AudioDeviceCategory.BLUETOOTH),
            valid.copy(deviceCategory = AudioDeviceCategory.SPEAKER),
            valid.copy(deviceCategory = null),
            valid.copy(mixerStatus = MixerNegotiationStatus.UNSUPPORTED_API),
            valid.copy(mixerStatus = MixerNegotiationStatus.DEFAULT_MIXER),
            valid.copy(mixerStatus = MixerNegotiationStatus.NATIVE_RATE_MATCHED),
            valid.copy(mixerStatus = MixerNegotiationStatus.FAILED_FALLBACK),
            valid.copy(negotiatedMixerSampleRateHz = 192_000),
            valid.copy(supportedSampleRatesHz = listOf(44_100, 88_200), negotiatedMixerSampleRateHz = null),
            valid.copy(
                supportedPcmEncodings = listOf(AudioFormat.ENCODING_PCM_16BIT),
                negotiatedMixerEncoding = AudioFormat.ENCODING_PCM_16BIT,
            ),
            valid.copy(negotiatedMixerEncoding = AudioFormat.ENCODING_PCM_FLOAT),
        )
        for (input in failCases) {
            val res = DopSafetyGate.evaluate(input)
            assertFalse("Expected fail-closed for $input", res.allowed)
            assertNull(res.targetSampleRateHz)
            assertNull(res.targetPcmEncoding)
            assertEquals(DsdDeliveryMode.DSD_TO_PCM, res.deliveryMode)
        }
    }

    @Test
    fun dsdExtractorEmitsDopAndZeroesStreamOnMidStreamInvalidation() {
        val blockSize = 4 // 2 DoP frames per block group
        val dsf = buildSyntheticDsf(blockSize = blockSize, blockGroups = 2, payloadPattern = byteArrayOf(0x80.toByte(), 0x12, 0xFF.toByte(), 0x00))

        var allowDop = true
        var invalidatedCallbacks = 0
        val extractor = DsdExtractor(
            dopGateProvider = { dsdRate ->
                if (allowDop) {
                    DopGateDecision(
                        allowed = true,
                        targetSampleRateHz = dsdRate / 16,
                        targetPcmEncoding = C.ENCODING_PCM_24BIT,
                        deliveryMode = DsdDeliveryMode.DOP,
                        reason = "Verified Bit-Perfect",
                    )
                } else {
                    DopGateDecision(
                        allowed = false,
                        deliveryMode = DsdDeliveryMode.DSD_TO_PCM,
                        reason = "Gate invalidated",
                    )
                }
            },
            onDopInvalidatedMidStream = { invalidatedCallbacks++ },
        )

        val output = RecordingExtractorOutput()
        extractor.init(output)

        // Read header + block 0 under valid gate
        val holder = PositionHolder()
        var pos = 0L
        while (true) {
            val input = memoryInput(dsf, pos)
            val res = extractor.read(input, holder)
            when (res) {
                Extractor.RESULT_SEEK -> pos = holder.position
                Extractor.RESULT_CONTINUE -> {
                    pos = input.position
                    break
                }
                else -> error("Unexpected extractor result before block 1: $res")
            }
        }

        val fmt = output.track.format
        assertNotNull(fmt)
        assertEquals(176_400, fmt!!.sampleRate)
        assertEquals(C.ENCODING_PCM_24BIT, fmt.pcmEncoding)
        assertEquals(DsdDeliveryMode.DOP, (fmt.customData as? DsdDeliveryObservation)?.mode)
        // Block 0: 2 frames * 2 channels * 3 bytes = 12 bytes
        val firstBlockBytes = output.track.bytes.toByteArray()
        assertEquals(12, firstBlockBytes.size)
        assertEquals(0x05.toByte(), firstBlockBytes[2])
        assertEquals(0xFA.toByte(), firstBlockBytes[8])
        assertEquals(0, invalidatedCallbacks)

        // Invalidate gate before block 1: extractor must output digital silence & notify callback once
        allowDop = false
        val block1Result = extractor.read(memoryInput(dsf, pos), holder)
        assertEquals(Extractor.RESULT_END_OF_INPUT, block1Result)
        assertEquals(1, invalidatedCallbacks)

        val totalBytes = output.track.bytes.toByteArray()
        assertEquals(24, totalBytes.size)
        val secondBlockBytes = totalBytes.copyOfRange(12, 24)
        assertArrayEquals(ByteArray(12) { 0 }, secondBlockBytes)
    }

    @Test
    fun dsdExtractorReportsDsdToPcmDeliveryObservationWhenDopDisabled() {
        val dsf = buildSyntheticDsf(blockSize = 16, blockGroups = 1, payloadPattern = byteArrayOf(0x69))
        val extractor = DsdExtractor(
            dopGateProvider = {
                DopGateDecision(
                    allowed = false,
                    deliveryMode = DsdDeliveryMode.DSD_TO_PCM,
                    reason = "Disabled",
                )
            },
        )
        val output = RecordingExtractorOutput()
        extractor.init(output)
        var pos = 0L
        val holder = PositionHolder()
        var steps = 0
        while (steps++ < 20) {
            val input = memoryInput(dsf, pos)
            when (extractor.read(input, holder)) {
                Extractor.RESULT_END_OF_INPUT -> break
                Extractor.RESULT_SEEK -> pos = holder.position
                Extractor.RESULT_CONTINUE -> pos = input.position
            }
        }
        val fmt = output.track.format!!
        assertEquals(88_200, fmt.sampleRate)
        assertEquals(C.ENCODING_PCM_FLOAT, fmt.pcmEncoding)
        assertEquals(DsdDeliveryMode.DSD_TO_PCM, (fmt.customData as? DsdDeliveryObservation)?.mode)
    }

    private fun buildSyntheticDsf(blockSize: Int, blockGroups: Int, payloadPattern: ByteArray): ByteArray {
        val channels = 2
        val payloadSize = blockSize * channels * blockGroups
        val totalFileSize = 92L + payloadSize
        val dsf = ByteArray(totalFileSize.toInt())
        val bb = ByteBuffer.wrap(dsf).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("DSD ".encodeToByteArray())
        bb.putLong(28L)
        bb.putLong(totalFileSize)
        bb.putLong(0L)
        bb.put("fmt ".encodeToByteArray())
        bb.putLong(52L)
        bb.putInt(1)
        bb.putInt(0)
        bb.putInt(2)
        bb.putInt(channels)
        bb.putInt(2_822_400)
        bb.putInt(1) // LSB first
        bb.putLong((blockSize * blockGroups * 8).toLong())
        bb.putInt(blockSize)
        bb.putInt(0)
        bb.put("data".encodeToByteArray())
        bb.putLong(12L + payloadSize)
        for (i in 0 until payloadSize) {
            dsf[92 + i] = payloadPattern[i % payloadPattern.size]
        }
        return dsf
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
        override fun track(id: Int, type: Int): TrackOutput = track
        override fun endTracks() = Unit
        override fun seekMap(seekMap: SeekMap) = Unit
    }
}
