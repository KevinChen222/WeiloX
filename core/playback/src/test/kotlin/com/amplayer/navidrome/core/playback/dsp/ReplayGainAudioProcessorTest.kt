package com.amplayer.navidrome.core.playback.dsp

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.UnhandledAudioFormatException
import com.amplayer.navidrome.core.model.ReplayGainInfo
import com.amplayer.navidrome.core.model.ReplayGainMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

class ReplayGainAudioProcessorTest {

    private fun pcm16Format(): AudioProcessor.AudioFormat =
        AudioProcessor.AudioFormat(44_100, 2, C.ENCODING_PCM_16BIT)

    private fun pcmFloatFormat(): AudioProcessor.AudioFormat =
        AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_FLOAT)

    private fun createPcm16Buffer(vararg samples: Short): ByteBuffer {
        val buffer = ByteBuffer.allocateDirect(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        samples.forEach { buffer.putShort(it) }
        buffer.flip()
        return buffer
    }

    private fun readPcm16Samples(buffer: ByteBuffer): ShortArray {
        val ordered = buffer.order(ByteOrder.LITTLE_ENDIAN)
        val count = ordered.remaining() / 2
        return ShortArray(count) { ordered.short }
    }

    @Test
    fun pcm16_attenuation_scalesSamplesDownAccurately() {
        val processor = ReplayGainAudioProcessor()
        processor.configure(pcm16Format())
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)

        // -6.0206 dB ~= 0.5x linear gain
        processor.updateReplayGain(
            info = ReplayGainInfo(trackGainDb = -6.0206, trackPeak = 1.0),
            mode = ReplayGainMode.TRACK,
            preferAlbumGain = false,
            preAmpDb = 0.0,
            preventClipping = true,
        )

        val input = createPcm16Buffer(10_000, -10_000, 20_000, -30_000)
        processor.queueInput(input)
        val output = readPcm16Samples(processor.output)

        assertEquals(4, output.size)
        assertTrue(abs(output[0] - 5_000) <= 2)
        assertTrue(abs(output[1] - (-5_000)) <= 2)
        assertTrue(abs(output[2] - 10_000) <= 2)
        assertTrue(abs(output[3] - (-15_000)) <= 2)
    }

    @Test
    fun pcm16_positiveBoost_appliesGainAndHardClipsToPreventWrapAround() {
        val processor = ReplayGainAudioProcessor()
        processor.configure(pcm16Format())
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)

        // +6.0206 dB ~= 2.0x linear gain without peak ceiling (quiet track + preamp boost)
        processor.updateReplayGain(
            info = ReplayGainInfo(trackGainDb = 4.0, trackPeak = null),
            mode = ReplayGainMode.TRACK,
            preferAlbumGain = false,
            preAmpDb = 2.0206,
            preventClipping = true,
        )

        // 5000 -> ~10000; 24000 * 2.0 -> hard-clipped to 32767 (NOT wrapped negative!)
        // -24000 * 2.0 -> hard-clipped to -32768
        val input = createPcm16Buffer(5_000, 24_000, -24_000, -4_000)
        processor.queueInput(input)
        val output = readPcm16Samples(processor.output)

        assertTrue(abs(output[0] - 10_000) <= 3)
        assertEquals(Short.MAX_VALUE, output[1])
        assertEquals(Short.MIN_VALUE, output[2])
        assertTrue(abs(output[3] - (-8_000)) <= 3)
    }

    @Test
    fun pcm16_peakAwareClippingProtection_limitsBoostToInversePeak() {
        val processor = ReplayGainAudioProcessor()
        processor.configure(pcm16Format())
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)

        // Requested +6 dB (~2.0x), but peak is 0.8 -> capped at 1 / 0.8 = 1.25x
        processor.updateReplayGain(
            info = ReplayGainInfo(trackGainDb = 6.0, trackPeak = 0.8),
            mode = ReplayGainMode.TRACK,
            preferAlbumGain = false,
            preAmpDb = 0.0,
            preventClipping = true,
        )

        assertEquals(1.25, processor.currentLinearGain, 1e-3)
        val input = createPcm16Buffer(10_000)
        processor.queueInput(input)
        val output = readPcm16Samples(processor.output)
        assertTrue(abs(output[0] - 12_500) <= 2)
    }

    @Test
    fun pcmFloat_scalesAndClipsWithinUnitRange() {
        val processor = ReplayGainAudioProcessor()
        processor.configure(pcmFloatFormat())
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)
        processor.setLinearGain(2.0)

        val input = ByteBuffer.allocateDirect(16).order(ByteOrder.LITTLE_ENDIAN).apply {
            putFloat(0.25f)
            putFloat(-0.25f)
            putFloat(0.8f)
            putFloat(-0.9f)
            flip()
        }
        processor.queueInput(input)
        val out = processor.output.order(ByteOrder.LITTLE_ENDIAN)

        assertEquals(0.5f, out.float, 1e-4f)
        assertEquals(-0.5f, out.float, 1e-4f)
        assertEquals(1.0f, out.float, 1e-4f)
        assertEquals(-1.0f, out.float, 1e-4f)
    }

    @Test(expected = UnhandledAudioFormatException::class)
    fun unsupportedEncoding_throwsUnhandledAudioFormatException() {
        val processor = ReplayGainAudioProcessor()
        processor.configure(AudioProcessor.AudioFormat(44_100, 2, C.ENCODING_PCM_8BIT))
    }
}
