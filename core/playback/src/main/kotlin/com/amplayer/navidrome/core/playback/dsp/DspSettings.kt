package com.amplayer.navidrome.core.playback.dsp

import com.amplayer.navidrome.core.model.AutoEqImportResult as ModelAutoEqImportResult
import com.amplayer.navidrome.core.model.AutoEqParser as ModelAutoEqParser
import com.amplayer.navidrome.core.model.DitherMode as ModelDitherMode
import com.amplayer.navidrome.core.model.DspSettings as ModelDspSettings
import com.amplayer.navidrome.core.model.LimiterSettings as ModelLimiterSettings
import com.amplayer.navidrome.core.model.ParametricEqSettings as ModelParametricEqSettings
import com.amplayer.navidrome.core.model.PeqBand as ModelPeqBand
import com.amplayer.navidrome.core.model.PeqFilterType as ModelPeqFilterType
import kotlin.math.abs
import kotlin.math.pow

typealias PeqFilterType = ModelPeqFilterType
typealias PeqBand = ModelPeqBand
typealias ParametricEqSettings = ModelParametricEqSettings
typealias DitherMode = ModelDitherMode
typealias LimiterSettings = ModelLimiterSettings
typealias DspSettings = ModelDspSettings
typealias AutoEqImportResult = ModelAutoEqImportResult
typealias AutoEqParser = ModelAutoEqParser

internal data class BiquadCoefficients(
    val b0: Double,
    val b1: Double,
    val b2: Double,
    val a1: Double,
    val a2: Double,
) {
    companion object {
        fun fromBand(band: PeqBand, sampleRateHz: Int): BiquadCoefficients {
            val safeRate = sampleRateHz.coerceAtLeast(1)
            val nyquistClampedFreq = band.frequencyHz.coerceIn(20.0, safeRate * 0.495)
            val omega = 2.0 * Math.PI * nyquistClampedFreq / safeRate
            val sine = kotlin.math.sin(omega)
            val cosine = kotlin.math.cos(omega)
            val alpha = sine / (2.0 * band.q)
            val amplitude = 10.0.pow(band.gainDb / 40.0)
            val beta = 2.0 * kotlin.math.sqrt(amplitude) * alpha
            val values = when (band.type) {
                PeqFilterType.PEAK -> doubleArrayOf(
                    1.0 + alpha * amplitude,
                    -2.0 * cosine,
                    1.0 - alpha * amplitude,
                    1.0 + alpha / amplitude,
                    -2.0 * cosine,
                    1.0 - alpha / amplitude,
                )
                PeqFilterType.LOW_SHELF -> doubleArrayOf(
                    amplitude * ((amplitude + 1.0) - (amplitude - 1.0) * cosine + beta),
                    2.0 * amplitude * ((amplitude - 1.0) - (amplitude + 1.0) * cosine),
                    amplitude * ((amplitude + 1.0) - (amplitude - 1.0) * cosine - beta),
                    (amplitude + 1.0) + (amplitude - 1.0) * cosine + beta,
                    -2.0 * ((amplitude - 1.0) + (amplitude + 1.0) * cosine),
                    (amplitude + 1.0) + (amplitude - 1.0) * cosine - beta,
                )
                PeqFilterType.HIGH_SHELF -> doubleArrayOf(
                    amplitude * ((amplitude + 1.0) + (amplitude - 1.0) * cosine + beta),
                    -2.0 * amplitude * ((amplitude - 1.0) + (amplitude + 1.0) * cosine),
                    amplitude * ((amplitude + 1.0) + (amplitude - 1.0) * cosine - beta),
                    (amplitude + 1.0) - (amplitude - 1.0) * cosine + beta,
                    2.0 * ((amplitude - 1.0) - (amplitude + 1.0) * cosine),
                    (amplitude + 1.0) - (amplitude - 1.0) * cosine - beta,
                )
            }
            val a0 = values[3]
            return BiquadCoefficients(
                b0 = values[0] / a0,
                b1 = values[1] / a0,
                b2 = values[2] / a0,
                a1 = values[4] / a0,
                a2 = values[5] / a0,
            )
        }
    }
}

internal fun sanitizeDbGain(value: Double): Float =
    if (value.isFinite()) 10.0.pow(value / 20.0).toFloat() else 1f

internal fun isUnity(value: Float): Boolean = abs(value - 1f) < 0.00001f
