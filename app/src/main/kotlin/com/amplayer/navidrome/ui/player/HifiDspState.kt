package com.amplayer.navidrome.ui.player

import androidx.compose.runtime.Immutable
import com.amplayer.navidrome.core.model.AudioDeviceCategory
import com.amplayer.navidrome.core.model.AutoEqImportResult
import com.amplayer.navidrome.core.model.AutoEqParser
import com.amplayer.navidrome.core.model.DspSettings
import com.amplayer.navidrome.core.model.ParametricEqSettings
import com.amplayer.navidrome.core.model.PerDeviceAudioProfile
import com.amplayer.navidrome.core.model.PeqBand
import com.amplayer.navidrome.core.model.PeqFilterType
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

@Immutable
internal data class AutoEqPreviewUiState(
    val rawText: String = "",
    val parsedBandCount: Int = 0,
    val recommendedPreampDb: Double = 0.0,
    val ignoredLines: Int = 0,
    val result: AutoEqImportResult? = null,
) {
    val canApply: Boolean
        get() = parsedBandCount > 0 && result != null
}

internal object HifiDspUiReducer {
    fun previewAutoEq(rawText: String): AutoEqPreviewUiState {
        if (rawText.isBlank()) {
            return AutoEqPreviewUiState(rawText = rawText)
        }
        val parsed = AutoEqParser.parse(rawText)
        return AutoEqPreviewUiState(
            rawText = rawText,
            parsedBandCount = parsed.settings.bands.size,
            recommendedPreampDb = parsed.recommendedPreampDb,
            ignoredLines = parsed.ignoredLines,
            result = parsed,
        )
    }

    fun applyAutoEq(current: DspSettings, preview: AutoEqPreviewUiState): DspSettings {
        val imported = preview.result ?: return current
        if (imported.settings.bands.isEmpty()) return current
        return current.copy(
            parametricEq = imported.settings.copy(
                enabled = true,
                preampDb = imported.recommendedPreampDb.coerceIn(-24.0, 24.0),
            ),
        )
    }

    fun addDefaultPeqBand(current: ParametricEqSettings): ParametricEqSettings {
        if (current.bands.size >= ParametricEqSettings.MAX_BANDS) return current
        val nextFreq = when (current.bands.size) {
            0 -> 60.0
            1 -> 250.0
            2 -> 1_000.0
            3 -> 4_000.0
            4 -> 10_000.0
            else -> (1_000.0 * (1 + (current.bands.size % 8))).coerceIn(20.0, 20_000.0)
        }
        return current.copy(
            enabled = true,
            bands = current.bands + PeqBand(
                type = PeqFilterType.PEAK,
                frequencyHz = nextFreq,
                q = 1.0,
                gainDb = 0.0,
            ),
        )
    }

    fun updatePeqBand(
        current: ParametricEqSettings,
        index: Int,
        transform: (PeqBand) -> PeqBand,
    ): ParametricEqSettings {
        if (index !in current.bands.indices) return current
        val updated = current.bands.toMutableList()
        val candidate = transform(updated[index])
        updated[index] = candidate.copy(
            frequencyHz = candidate.frequencyHz.coerceIn(20.0, 20_000.0),
            q = candidate.q.coerceIn(0.1, 16.0),
            gainDb = candidate.gainDb.coerceIn(-24.0, 24.0),
        )
        return current.copy(bands = updated)
    }

    fun removePeqBand(current: ParametricEqSettings, index: Int): ParametricEqSettings {
        if (index !in current.bands.indices) return current
        val updated = current.bands.toMutableList().apply { removeAt(index) }
        return current.copy(bands = updated)
    }

    fun resetPeqGainsToFlat(current: ParametricEqSettings): ParametricEqSettings = current.copy(
        preampDb = 0.0,
        bands = current.bands.map { it.copy(gainDb = 0.0) },
    )

    private const val MIN_FREQ_HZ = 20.0
    private const val MAX_FREQ_HZ = 20_000.0
    private val LOG_MIN_FREQ = ln(MIN_FREQ_HZ)
    private val LOG_MAX_FREQ = ln(MAX_FREQ_HZ)

    fun normalizedLogFrequency(frequencyHz: Double): Float {
        val clamped = frequencyHz.coerceIn(MIN_FREQ_HZ, MAX_FREQ_HZ)
        return ((ln(clamped) - LOG_MIN_FREQ) / (LOG_MAX_FREQ - LOG_MIN_FREQ)).toFloat().coerceIn(0f, 1f)
    }

    fun frequencyFromNormalizedLog(normalized: Float): Double {
        val t = normalized.coerceIn(0f, 1f)
        return exp(LOG_MIN_FREQ + t * (LOG_MAX_FREQ - LOG_MIN_FREQ)).coerceIn(MIN_FREQ_HZ, MAX_FREQ_HZ)
    }

    /**
     * Evaluates the composite RBJ biquad magnitude response (in dB, clamped to ±24 dB) for
     * [peq] at [sampleCount] logarithmically spaced frequencies from 20 Hz to 20 kHz.
     */
    fun computePeqResponseCurveDb(
        peq: ParametricEqSettings,
        sampleCount: Int = 96,
        referenceSampleRateHz: Double = 48_000.0,
    ): FloatArray {
        val count = sampleCount.coerceAtLeast(2)
        val out = FloatArray(count)
        val activeBands = peq.bands
        for (i in 0 until count) {
            val t = i.toFloat() / (count - 1).toFloat()
            val freq = frequencyFromNormalizedLog(t)
            var totalDb = peq.preampDb
            for (band in activeBands) {
                if (abs(band.gainDb) > 0.001) {
                    totalDb += evaluateBiquadMagnitudeDb(band, freq, referenceSampleRateHz)
                }
            }
            out[i] = totalDb.coerceIn(-24.0, 24.0).toFloat()
        }
        return out
    }

    /**
     * Evaluates the single RBJ biquad filter magnitude response (dB) at [evalFreqHz].
     */
    internal fun evaluateBiquadMagnitudeDb(
        band: PeqBand,
        evalFreqHz: Double,
        sampleRateHz: Double = 48_000.0,
    ): Double {
        val fc = band.frequencyHz.coerceIn(MIN_FREQ_HZ, (sampleRateHz * 0.45).coerceAtMost(MAX_FREQ_HZ))
        val q = band.q.coerceIn(0.1, 16.0)
        val gainDb = band.gainDb.coerceIn(-24.0, 24.0)
        if (abs(gainDb) <= 0.0001) return 0.0

        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * fc / sampleRateHz
        val cosW0 = cos(w0)
        val sinW0 = sin(w0)
        val alpha = sinW0 / (2.0 * q)

        val b0: Double
        val b1: Double
        val b2: Double
        val a0: Double
        val a1: Double
        val a2: Double
        when (band.type) {
            PeqFilterType.PEAK -> {
                b0 = 1.0 + alpha * a
                b1 = -2.0 * cosW0
                b2 = 1.0 - alpha * a
                a0 = 1.0 + alpha / a
                a1 = -2.0 * cosW0
                a2 = 1.0 - alpha / a
            }
            PeqFilterType.LOW_SHELF -> {
                val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
                b0 = a * ((a + 1.0) - (a - 1.0) * cosW0 + twoSqrtAAlpha)
                b1 = 2.0 * a * ((a - 1.0) - (a + 1.0) * cosW0)
                b2 = a * ((a + 1.0) - (a - 1.0) * cosW0 - twoSqrtAAlpha)
                a0 = (a + 1.0) + (a - 1.0) * cosW0 + twoSqrtAAlpha
                a1 = -2.0 * ((a - 1.0) + (a + 1.0) * cosW0)
                a2 = (a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha
            }
            PeqFilterType.HIGH_SHELF -> {
                val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
                b0 = a * ((a + 1.0) + (a - 1.0) * cosW0 + twoSqrtAAlpha)
                b1 = -2.0 * a * ((a - 1.0) + (a + 1.0) * cosW0)
                b2 = a * ((a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha)
                a0 = (a + 1.0) - (a - 1.0) * cosW0 + twoSqrtAAlpha
                a1 = 2.0 * ((a - 1.0) - (a + 1.0) * cosW0)
                a2 = (a + 1.0) - (a - 1.0) * cosW0 - twoSqrtAAlpha
            }
        }

        val w = 2.0 * PI * evalFreqHz / sampleRateHz
        val cosW = cos(w)
        val sinW = sin(w)
        val cos2W = cos(2.0 * w)
        val sin2W = sin(2.0 * w)

        val numRe = b0 + b1 * cosW + b2 * cos2W
        val numIm = -(b1 * sinW + b2 * sin2W)
        val denRe = a0 + a1 * cosW + a2 * cos2W
        val denIm = -(a1 * sinW + a2 * sin2W)

        val magSq = (numRe * numRe + numIm * numIm) / (denRe * denRe + denIm * denIm).coerceAtLeast(1e-18)
        return 10.0 * log10(magSq.coerceAtLeast(1e-18))
    }

    fun resolveProfile(
        profiles: Map<AudioDeviceCategory, PerDeviceAudioProfile>,
        category: AudioDeviceCategory,
    ): PerDeviceAudioProfile = profiles[category] ?: PerDeviceAudioProfile(category = category)

    fun formatBalance(balance: Float, centerLabel: String = "Center"): String {
        val pct = (balance * 100f).roundToInt()
        return when {
            abs(pct) <= 1 -> centerLabel
            pct < 0 -> "L ${-pct}%"
            else -> "R $pct%"
        }
    }

    fun formatFrequency(hz: Double): String = if (hz >= 1_000.0) {
        String.format(Locale.US, "%.2fkHz", hz / 1_000.0)
    } else {
        "${hz.roundToInt()}Hz"
    }
}
