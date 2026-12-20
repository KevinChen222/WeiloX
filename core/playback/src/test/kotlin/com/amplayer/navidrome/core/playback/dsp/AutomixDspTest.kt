package com.amplayer.navidrome.core.playback.dsp

import com.amplayer.navidrome.core.model.DspSettings
import com.amplayer.navidrome.core.model.ParametricEqSettings
import com.amplayer.navidrome.core.model.PeqBand
import com.amplayer.navidrome.core.model.PeqFilterType
import com.amplayer.navidrome.core.playback.crossfade.AutomixOutroProfile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomixDspTest {

    @Test
    fun transientBassSwap_attenuatesLowEndPreservesHighsAndEngagesLimiterGuard() {
        val chain = DspProcessorChain()
        chain.configureStages(48_000, 2)
        chain.applySettings(DspSettings(), directBypass = false)
        assertFalse(chain.bassSwapStage.isActive)
        assertFalse(chain.limiterStage.isActive)

        // Apply -14 dB low-shelf around 130 Hz
        chain.setTransientAutomixBassSwap(lowShelfGainDb = -14.0, cutoffHz = 130.0)
        assertTrue(chain.bassSwapStage.isActive)
        assertTrue("Limiter guard must automatically protect against transient overshoot", chain.limiterStage.isActive)

        // 60 Hz low sine should be strongly attenuated
        val lowBuf = createStereoSine(48_000, freqHz = 60.0, frames = 2_400, amplitude = 0.4f)
        val lowBefore = computeRms(lowBuf)
        chain.processFloatBuffer(lowBuf, outputPcm16 = false)
        val lowAfter = computeRms(lowBuf)
        assertTrue("Expected 60 Hz RMS to drop significantly ($lowAfter < $lowBefore * 0.45)", lowAfter < lowBefore * 0.45f)

        // 2 kHz high sine should remain nearly untouched
        val highBuf = createStereoSine(48_000, freqHz = 2_000.0, frames = 2_400, amplitude = 0.4f)
        val highBefore = computeRms(highBuf)
        chain.processFloatBuffer(highBuf, outputPcm16 = false)
        val highAfter = computeRms(highBuf)
        assertTrue("Expected 2 kHz RMS to stay near unity ($highAfter vs $highBefore)", abs(highAfter - highBefore) < highBefore * 0.12f)

        // Hot peak above -0.3 dBFS is safely clamped by transient limiter guard
        val hotBuf = ByteBuffer.allocateDirect(16).order(ByteOrder.nativeOrder()).apply {
            putFloat(1.35f).putFloat(-1.35f).putFloat(0.2f).putFloat(-0.2f).flip()
        }
        chain.processFloatBuffer(hotBuf, outputPcm16 = false)
        assertTrue(abs(hotBuf.getFloat(0)) <= 0.97f)
        assertTrue(abs(hotBuf.getFloat(4)) <= 0.97f)
    }

    @Test
    fun clearTransientAutomixDsp_atomicallyRestoresUserPeqAndBitwiseUnityPassthrough() {
        val userPeq = ParametricEqSettings(
            enabled = true,
            preampDb = -2.0,
            bands = listOf(
                PeqBand(PeqFilterType.PEAK, 1_000.0, 1.0, 5.0),
                PeqBand(PeqFilterType.HIGH_SHELF, 8_000.0, 0.707, 3.0),
            ),
        )
        val chain = DspProcessorChain()
        chain.configureStages(48_000, 2)
        chain.applySettings(DspSettings(parametricEq = userPeq), directBypass = false)

        chain.setTransientAutomixBassSwap(lowShelfGainDb = -14.0, cutoffHz = 130.0)
        assertTrue(chain.bassSwapStage.isActive)
        assertTrue(chain.limiterStage.isActive)

        // Simulate atomic promotion cleanup
        chain.clearTransientAutomixDsp()
        assertFalse(chain.bassSwapStage.isActive)
        assertFalse("Transient limiter guard must disengage when user limiter is off", chain.limiterStage.isActive)
        assertEquals("User 32-band PEQ settings must remain 100% untouched", userPeq, chain.settings.parametricEq)
        assertTrue(chain.eqStage.isActive)

        // With user PEQ disabled, post-clear chain must be bitwise transparent
        chain.applySettings(DspSettings(), directBypass = false)
        assertFalse(chain.hasActiveStage)
        val samples = FloatArray(16) { (it - 8) * 0.05f }
        val buf = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder()).apply {
            samples.forEach { putFloat(it) }
            flip()
        }
        chain.processFloatBuffer(buf, outputPcm16 = false)
        val out = FloatArray(16) { buf.getFloat(it * 4) }
        assertArrayEquals(samples, out, 0f)
    }

    @Test
    fun directBypass_disablesBassSwapAndOutroStatsTapCompletely() {
        val chain = DspProcessorChain()
        chain.configureStages(48_000, 2)
        chain.setOutroStatsEnabled(true)
        chain.setTransientAutomixBassSwap(-12.0)
        assertTrue(chain.bassSwapStage.isActive)
        assertTrue(chain.outroStatsTap.enabled)

        chain.applySettings(DspSettings(), directBypass = true)
        assertFalse(chain.bassSwapStage.isActive)
        assertFalse(chain.limiterStage.isActive)
        assertFalse(chain.outroStatsTap.enabled)

        // Attempting to re-enable under direct bypass must be a no-op
        chain.setTransientAutomixBassSwap(-14.0)
        chain.setOutroStatsEnabled(true)
        assertFalse(chain.bassSwapStage.isActive)
        assertFalse(chain.outroStatsTap.enabled)
    }

    @Test
    fun outroStatsTap_capturesStreamingFadeOutCircularWindowWithoutMutatingBuffers() {
        val chain = DspProcessorChain()
        val rate = 16_000
        chain.configureStages(rate, 2)
        chain.setOutroStatsEnabled(true)

        // Stream 10 seconds in 250ms chunks: 3s steady -> 5s fade-out -> 2s silence
        val chunkFrames = rate / 4
        val chunkBuf = ByteBuffer.allocateDirect(chunkFrames * 2 * 4).order(ByteOrder.nativeOrder())
        for (chunkIdx in 0 until 40) {
            chunkBuf.clear()
            for (f in 0 until chunkFrames) {
                val tSec = (chunkIdx * chunkFrames + f).toDouble() / rate
                val amp = when {
                    tSec < 3.0 -> 0.45
                    tSec < 8.0 -> 0.45 * exp(-0.85 * (tSec - 3.0))
                    else -> 0.0
                }
                val s = (amp * sin(2.0 * PI * 300.0 * tSec)).toFloat()
                chunkBuf.putFloat(s).putFloat(s)
            }
            chunkBuf.flip()
            val posBefore = chunkBuf.position()
            val limitBefore = chunkBuf.limit()
            chain.processFloatBuffer(chunkBuf, outputPcm16 = false)
            assertEquals(posBefore, chunkBuf.position())
            assertEquals(limitBefore, chunkBuf.limit())
        }

        val analysis = chain.outroStatsTap.snapshotAnalysis(currentPositionMs = 190_000L)
        assertNotNull(analysis)
        assertEquals(AutomixOutroProfile.FADE_OUT, analysis!!.outroProfile)
        assertNotNull(analysis.tailSilenceStartMs)
        assertTrue(
            "Expected tailSilenceStartMs ~188000ms (2s trailing silence before 190000ms), got ${analysis.tailSilenceStartMs}",
            analysis.tailSilenceStartMs!! in 186_500L..189_200L,
        )
    }

    private fun createStereoSine(sampleRate: Int, freqHz: Double, frames: Int, amplitude: Float): ByteBuffer {
        val buf = ByteBuffer.allocateDirect(frames * 2 * 4).order(ByteOrder.nativeOrder())
        for (i in 0 until frames) {
            val s = (amplitude * sin(2.0 * PI * freqHz * i / sampleRate)).toFloat()
            buf.putFloat(s).putFloat(s)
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
