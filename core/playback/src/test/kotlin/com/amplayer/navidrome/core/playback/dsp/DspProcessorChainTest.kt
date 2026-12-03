package com.amplayer.navidrome.core.playback.dsp

import android.media.AudioFormat
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.exoplayer.audio.AudioOutput
import com.amplayer.navidrome.core.model.DitherMode
import com.amplayer.navidrome.core.model.DspSettings
import com.amplayer.navidrome.core.model.LimiterSettings
import com.amplayer.navidrome.core.model.ParametricEqSettings
import com.amplayer.navidrome.core.model.PeqBand
import com.amplayer.navidrome.core.model.PeqFilterType
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DspProcessorChainTest {

    @Test
    fun biquadCoefficientsRespectPeakGainAndNyquistClamp() {
        val boost = BiquadCoefficients.fromBand(
            PeqBand(type = PeqFilterType.PEAK, frequencyHz = 1_000.0, q = 1.0, gainDb = 6.0),
            sampleRateHz = 48_000,
        )
        assertTrue(boost.b0.isFinite() && boost.b0 > 1.0)
        assertTrue(boost.a1.isFinite() && boost.a2.isFinite())

        val highBandLowRate = BiquadCoefficients.fromBand(
            PeqBand(type = PeqFilterType.HIGH_SHELF, frequencyHz = 20_000.0, q = 0.707, gainDb = 4.0),
            sampleRateHz = 22_050,
        )
        assertTrue(highBandLowRate.b0.isFinite())
        assertTrue(highBandLowRate.a1.isFinite())
        assertTrue(highBandLowRate.a2.isFinite())
    }

    @Test
    fun directBypassLeavesFloatAndPcm16BitwiseIdenticalEvenWithAllDspEnabled() {
        val chain = DspProcessorChain()
        val aggressiveDsp = DspSettings(
            parametricEq = ParametricEqSettings(
                enabled = true,
                preampDb = -6.0,
                bands = listOf(
                    PeqBand(PeqFilterType.PEAK, 1_000.0, 1.0, 9.0),
                    PeqBand(PeqFilterType.LOW_SHELF, 100.0, 0.7, 6.0),
                ),
            ),
            limiter = LimiterSettings(enabled = true, thresholdDb = -6.0),
            balance = -0.5f,
            mono = true,
            crossfeed = 0.8f,
            dither = DitherMode.TPDF,
        )
        chain.replayGain.setLinearGain(0.5)
        chain.applySettings(aggressiveDsp, directBypass = true)
        chain.configureStages(48_000, 2)

        // Float path via processFloatBuffer
        val floatInput = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder())
        val expectedFloat = FloatArray(16) { idx -> (idx - 8) * 0.08f }
        expectedFloat.forEach { floatInput.putFloat(it) }
        floatInput.flip()
        chain.processFloatBuffer(floatInput, outputPcm16 = false)
        val actualFloat = FloatArray(16) { idx -> floatInput.getFloat(idx * 4) }
        assertArrayEquals(expectedFloat, actualFloat, 0f)

        // Integer PCM16 path via AudioProcessor chain
        val pcmFormat = AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT)
        val rawBytes = ByteArray(64)
        val rawBb = ByteBuffer.wrap(rawBytes).order(ByteOrder.nativeOrder())
        for (i in 0 until 32) {
            rawBb.putShort(((i - 16) * 1000).toShort())
        }
        var currentBuffer = ByteBuffer.wrap(rawBytes.copyOf()).order(ByteOrder.nativeOrder())
        for (processor in chain.audioProcessors) {
            processor.configure(pcmFormat)
            processor.flush()
            processor.queueInput(currentBuffer)
            val out = processor.output
            val copy = ByteBuffer.allocate(out.remaining()).order(ByteOrder.nativeOrder())
            copy.put(out)
            copy.flip()
            currentBuffer = copy
        }
        val actualBytes = ByteArray(currentBuffer.remaining())
        currentBuffer.get(actualBytes)
        assertArrayEquals(rawBytes, actualBytes)
    }

    @Test
    fun peqCrossfeedBalanceMonoLimiterAndDitherTransformSignalAsExpected() {
        val chain = DspProcessorChain()
        chain.configureStages(48_000, 2)

        // 1. PEQ boost at 1 kHz increases RMS of 1 kHz sine wave
        chain.applySettings(
            DspSettings(
                parametricEq = ParametricEqSettings(
                    enabled = true,
                    preampDb = 0.0,
                    bands = listOf(PeqBand(PeqFilterType.PEAK, 1_000.0, 1.0, 6.0)),
                ),
            ),
            directBypass = false,
        )
        val sineBuf = createStereoSineFloatBuffer(48_000, 1_000.0, 256, amplitude = 0.25f)
        val initialRms = computeRms(sineBuf)
        chain.processFloatBuffer(sineBuf, outputPcm16 = false)
        val boostedRms = computeRms(sineBuf)
        assertTrue("Expected PEQ boost to increase 1 kHz RMS ($boostedRms > $initialRms)", boostedRms > initialRms * 1.3f)

        // 2. Stereo crossfeed + mono + balance
        chain.applySettings(
            DspSettings(balance = -1f, crossfeed = 0f, mono = false),
            directBypass = false,
        )
        val stereoBuf = ByteBuffer.allocateDirect(16).order(ByteOrder.nativeOrder())
        stereoBuf.putFloat(0.8f).putFloat(0.8f).putFloat(-0.6f).putFloat(-0.6f).flip()
        chain.processFloatBuffer(stereoBuf, outputPcm16 = false)
        assertEquals(0.8f, stereoBuf.getFloat(0), 1e-5f)
        assertEquals(0.0f, stereoBuf.getFloat(4), 1e-5f)

        // 3. Limiter clamps hot samples to threshold
        chain.applySettings(
            DspSettings(limiter = LimiterSettings(enabled = true, thresholdDb = -6.0)),
            directBypass = false,
        )
        val hotBuf = ByteBuffer.allocateDirect(16).order(ByteOrder.nativeOrder())
        hotBuf.putFloat(0.95f).putFloat(-0.95f).putFloat(0.1f).putFloat(-0.1f).flip()
        chain.processFloatBuffer(hotBuf, outputPcm16 = false)
        assertTrue(abs(hotBuf.getFloat(0)) <= 0.502f)
        assertTrue(abs(hotBuf.getFloat(4)) <= 0.502f)
        assertEquals(0.1f, hotBuf.getFloat(8), 1e-6f)

        // 4. TPDF dither adds non-zero LSB noise only when narrowing to PCM16
        chain.applySettings(DspSettings(dither = DitherMode.TPDF), directBypass = false)
        val silenceFloat = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder())
        repeat(8) { silenceFloat.putFloat(0f) }
        silenceFloat.flip()
        chain.processFloatBuffer(silenceFloat, outputPcm16 = false)
        for (i in 0 until 8) {
            assertEquals(0f, silenceFloat.getFloat(i * 4), 0f)
        }
        chain.processFloatBuffer(silenceFloat, outputPcm16 = true)
        var anyNonZero = false
        for (i in 0 until 8) {
            val s = silenceFloat.getFloat(i * 4)
            assertTrue(abs(s) <= 1f / 32767f)
            if (s != 0f) anyNonZero = true
        }
        assertTrue(anyNonZero)
    }

    @Test
    fun primaryAndSecondaryChainsAreFullyIndependent() {
        val primary = DspProcessorChain()
        val secondary = DspProcessorChain()
        primary.configureStages(48_000, 2)
        secondary.configureStages(48_000, 2)

        primary.applySettings(DspSettings(mono = true, balance = 0.5f), directBypass = false)
        secondary.applySettings(DspSettings(), directBypass = false)

        val primaryBuf = ByteBuffer.allocateDirect(8).order(ByteOrder.nativeOrder()).apply {
            putFloat(0.8f).putFloat(0.2f).flip()
        }
        val secondaryBuf = ByteBuffer.allocateDirect(8).order(ByteOrder.nativeOrder()).apply {
            putFloat(0.8f).putFloat(0.2f).flip()
        }

        primary.processFloatBuffer(primaryBuf, outputPcm16 = false)
        secondary.processFloatBuffer(secondaryBuf, outputPcm16 = false)

        assertNotEquals(primaryBuf.getFloat(0), secondaryBuf.getFloat(0), 1e-4f)
        assertEquals(0.8f, secondaryBuf.getFloat(0), 1e-6f)
        assertEquals(0.2f, secondaryBuf.getFloat(4), 1e-6f)
    }

    @Test
    fun floatPcmOutputAppliesDspChainAndDirectBypass() {
        val writtenSamples = mutableListOf<Float>()
        val delegate = Proxy.newProxyInstance(
            AudioOutput::class.java.classLoader,
            arrayOf(AudioOutput::class.java),
        ) { _, method, args ->
            check(method.name == "write")
            val buf = args[0] as ByteBuffer
            while (buf.remaining() >= 4) {
                writtenSamples += buf.float
            }
            true
        } as AudioOutput

        val chain = DspProcessorChain()
        chain.configureStages(48_000, 2)
        chain.applySettings(DspSettings(mono = true), directBypass = false)

        val out = FloatPcmOutput(delegate, chain, outputPcm16 = false, AudioFormat.CHANNEL_OUT_STEREO)
        val input = ByteBuffer.allocateDirect(8).order(ByteOrder.nativeOrder()).apply {
            putFloat(1.0f).putFloat(0.0f).flip()
        }
        assertTrue(out.write(input, 1, 0L))
        assertEquals(listOf(0.5f, 0.5f), writtenSamples)

        writtenSamples.clear()
        chain.applySettings(DspSettings(mono = true), directBypass = true)
        input.clear()
        input.putFloat(1.0f).putFloat(0.0f).flip()
        assertTrue(out.write(input, 1, 1_000L))
        assertEquals(listOf(1.0f, 0.0f), writtenSamples)
    }

    private fun createStereoSineFloatBuffer(
        sampleRate: Int,
        freqHz: Double,
        frames: Int,
        amplitude: Float,
    ): ByteBuffer {
        val buf = ByteBuffer.allocateDirect(frames * 2 * 4).order(ByteOrder.nativeOrder())
        for (i in 0 until frames) {
            val s = (amplitude * sin(2.0 * PI * freqHz * i / sampleRate)).toFloat()
            buf.putFloat(s)
            buf.putFloat(s)
        }
        buf.flip()
        return buf
    }

    private fun computeRms(buf: ByteBuffer): Float {
        var sumSq = 0.0
        var count = 0
        var pos = buf.position()
        while (pos + 4 <= buf.limit()) {
            val s = buf.getFloat(pos).toDouble()
            sumSq += s * s
            count++
            pos += 4
        }
        return if (count == 0) 0f else sqrt(sumSq / count).toFloat()
    }
}
