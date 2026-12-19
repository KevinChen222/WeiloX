package com.amplayer.navidrome.core.playback.dsp

import androidx.media3.common.C
import com.amplayer.navidrome.core.model.ParametricEqSettings
import com.amplayer.navidrome.core.model.PeqBand
import com.amplayer.navidrome.core.model.PeqFilterType
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class DspProcessorsEqRuntimeParityTest {

    private class ReferenceEqRuntime(
        private val coefficients: Array<BiquadCoefficients>,
        private val preamp: Float,
        val channels: Int,
    ) {
        private val x1 = Array(coefficients.size) { DoubleArray(channels) }
        private val x2 = Array(coefficients.size) { DoubleArray(channels) }
        private val y1 = Array(coefficients.size) { DoubleArray(channels) }
        private val y2 = Array(coefficients.size) { DoubleArray(channels) }

        fun process(input: Float, channel: Int): Float {
            var value = input.toDouble() * preamp
            for (index in coefficients.indices) {
                val c = coefficients[index]
                val output = c.b0 * value +
                    c.b1 * x1[index][channel] +
                    c.b2 * x2[index][channel] -
                    c.a1 * y1[index][channel] -
                    c.a2 * y2[index][channel]
                x2[index][channel] = x1[index][channel]
                x1[index][channel] = value
                y2[index][channel] = y1[index][channel]
                y1[index][channel] = output
                value = output
            }
            return value.toFloat()
        }
    }

    private fun sampleBands(): List<PeqBand> = listOf(
        PeqBand(PeqFilterType.LOW_SHELF, 32.0, 0.707, 2.0),
        PeqBand(PeqFilterType.LOW_SHELF, 85.0, 0.75, 4.5),
        PeqBand(PeqFilterType.PEAK, 240.0, 1.4, -2.8),
        PeqBand(PeqFilterType.PEAK, 980.0, 2.1, 3.2),
        PeqBand(PeqFilterType.PEAK, 3_400.0, 1.8, -4.1),
        PeqBand(PeqFilterType.PEAK, 7_800.0, 2.6, 2.4),
        PeqBand(PeqFilterType.HIGH_SHELF, 12_500.0, 0.707, 3.0),
        PeqBand(PeqFilterType.HIGH_SHELF, 18_500.0, 0.707, -1.8),
    )

    @Test
    fun eqRuntime_matchesReference2dArrayCascadeBitForBitAcrossChannels() {
        val sampleRate = 48_000
        val preampDb = -3.5
        val preampLinear = 10.0.pow(preampDb / 20.0).toFloat()
        val coeffs = sampleBands()
            .map { BiquadCoefficients.fromBand(it, sampleRate) }
            .toTypedArray()

        for (channels in listOf(1, 2, 6)) {
            val actual = ParametricEqStage.EqRuntime(coeffs, preampLinear, channels)
            val reference = ReferenceEqRuntime(coeffs, preampLinear, channels)
            for (frame in 0 until 1_024) {
                for (ch in 0 until channels) {
                    val t = frame.toDouble() / sampleRate
                    val sample = when {
                        frame == 0 -> 1.0f
                        frame == 127 -> -0.95f
                        frame % 97 == 0 -> 1e-20f
                        else -> (
                            0.45 * sin(2.0 * PI * (110.0 + ch * 37.0) * t) +
                                0.30 * sin(2.0 * PI * (1_760.0 + ch * 113.0) * t) +
                                0.15 * sin(2.0 * PI * 9_400.0 * t)
                            ).toFloat()
                    }
                    val expectedOut = reference.process(sample, ch)
                    val actualOut = actual.process(sample, ch)
                    assertEquals(
                        "Float raw bits diverged at channels=$channels frame=$frame ch=$ch",
                        expectedOut.toRawBits(),
                        actualOut.toRawBits(),
                    )
                }
            }
        }
    }

    @Test
    fun parametricEqStage_processAndProcessInPlaceMatchAcrossFloatAndPcm16() {
        val settings = ParametricEqSettings(
            enabled = true,
            preampDb = -2.25,
            bands = sampleBands(),
        )
        val frames = 256
        val channels = 2

        val floatBytes = ByteArray(frames * channels * Float.SIZE_BYTES)
        val floatInit = ByteBuffer.wrap(floatBytes).order(ByteOrder.nativeOrder())
        for (i in 0 until frames * channels) {
            floatInit.putFloat((0.6 * sin(i * 0.13)).toFloat())
        }

        val stageCopy = ParametricEqStage().apply {
            configure(48_000, channels)
            setSettings(settings)
        }
        val stageInPlace = ParametricEqStage().apply {
            configure(48_000, channels)
            setSettings(settings)
        }

        val floatInput = ByteBuffer.wrap(floatBytes.copyOf()).order(ByteOrder.nativeOrder())
        val floatOutput = ByteBuffer.allocate(floatBytes.size).order(ByteOrder.nativeOrder())
        stageCopy.process(floatInput, floatOutput, C.ENCODING_PCM_FLOAT)

        val floatInPlaceBuf = ByteBuffer.wrap(floatBytes.copyOf()).order(ByteOrder.nativeOrder())
        stageInPlace.processInPlace(floatInPlaceBuf, C.ENCODING_PCM_FLOAT)
        assertArrayEquals(floatOutput.array(), floatInPlaceBuf.array())

        val pcm16Bytes = ByteArray(frames * channels * Short.SIZE_BYTES)
        val pcm16Init = ByteBuffer.wrap(pcm16Bytes).order(ByteOrder.nativeOrder())
        for (i in 0 until frames * channels) {
            pcm16Init.putShort((18_000.0 * sin(i * 0.19)).toInt().toShort())
        }

        val pcmStageCopy = ParametricEqStage().apply {
            configure(44_100, channels)
            setSettings(settings)
        }
        val pcmStageInPlace = ParametricEqStage().apply {
            configure(44_100, channels)
            setSettings(settings)
        }

        val pcmInput = ByteBuffer.wrap(pcm16Bytes.copyOf()).order(ByteOrder.nativeOrder())
        val pcmOutput = ByteBuffer.allocate(pcm16Bytes.size).order(ByteOrder.nativeOrder())
        pcmStageCopy.process(pcmInput, pcmOutput, C.ENCODING_PCM_16BIT)

        val pcmInPlaceBuf = ByteBuffer.wrap(pcm16Bytes.copyOf()).order(ByteOrder.nativeOrder())
        pcmStageInPlace.processInPlace(pcmInPlaceBuf, C.ENCODING_PCM_16BIT)
        assertArrayEquals(pcmOutput.array(), pcmInPlaceBuf.array())
    }
}
