package com.amplayer.navidrome.ui.player

import com.amplayer.navidrome.core.model.ParametricEqSettings
import java.util.Locale
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt

internal enum class PeqNumericField {
    PREAMP_DB,
    FREQUENCY_HZ,
    GAIN_DB,
    Q_FACTOR,
}

internal sealed interface PeqNumericValidationError {
    data object Blank : PeqNumericValidationError
    data object Malformed : PeqNumericValidationError
    data class OutOfRange(val min: Double, val max: Double) : PeqNumericValidationError
}

internal sealed interface PeqNumericParseResult {
    data class Valid(val value: Double) : PeqNumericParseResult
    data class Invalid(val error: PeqNumericValidationError) : PeqNumericParseResult
}

internal object HifiDspPeqParameterFormat {
    const val MIN_FREQ_HZ: Double = 20.0
    const val MAX_FREQ_HZ: Double = 20_000.0
    const val DEFAULT_FREQ_HZ: Double = 1_000.0

    const val MIN_DB: Double = -24.0
    const val MAX_DB: Double = 24.0
    const val DEFAULT_DB: Double = 0.0

    const val MIN_Q: Double = 0.10
    const val MAX_Q: Double = 16.00
    const val DEFAULT_Q: Double = 1.00

    /** Visual accent / non-flat threshold aligned with 0.01 dB manual precision. */
    const val GAIN_COLOR_THRESHOLD_DB: Double = 0.005

    private val LOG_MIN_Q: Double = ln(MIN_Q)
    private val LOG_MAX_Q: Double = ln(MAX_Q)
    private val STRICT_DECIMAL_REGEX = Regex("^[+-]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)$")

    fun allowsNegative(field: PeqNumericField): Boolean =
        field == PeqNumericField.PREAMP_DB || field == PeqNumericField.GAIN_DB

    fun rangeFor(field: PeqNumericField): ClosedFloatingPointRange<Double> = when (field) {
        PeqNumericField.PREAMP_DB, PeqNumericField.GAIN_DB -> MIN_DB..MAX_DB
        PeqNumericField.FREQUENCY_HZ -> MIN_FREQ_HZ..MAX_FREQ_HZ
        PeqNumericField.Q_FACTOR -> MIN_Q..MAX_Q
    }

    fun defaultBandFrequencyHz(bandIndex: Int): Double = when (bandIndex) {
        0 -> 60.0
        1 -> 250.0
        2 -> 1_000.0
        3 -> 4_000.0
        4 -> 10_000.0
        else -> (1_000.0 * (1 + (bandIndex.coerceAtLeast(0) % 8))).coerceIn(MIN_FREQ_HZ, MAX_FREQ_HZ)
    }

    fun defaultResetValue(field: PeqNumericField, bandIndex: Int? = null): Double = when (field) {
        PeqNumericField.PREAMP_DB, PeqNumericField.GAIN_DB -> DEFAULT_DB
        PeqNumericField.Q_FACTOR -> DEFAULT_Q
        PeqNumericField.FREQUENCY_HZ -> bandIndex?.let(::defaultBandFrequencyHz) ?: DEFAULT_FREQ_HZ
    }

    fun snapFrequencyHz(rawHz: Double): Double {
        if (!rawHz.isFinite()) return DEFAULT_FREQ_HZ
        return rawHz.roundToInt().toDouble().coerceIn(MIN_FREQ_HZ, MAX_FREQ_HZ)
    }

    /** Snaps slider drags to 0.1 dB steps over -24.0..+24.0 dB. */
    fun snapSliderDb(rawDb: Double): Double {
        if (!rawDb.isFinite()) return DEFAULT_DB
        val snapped = (rawDb * 10.0).roundToInt() / 10.0
        return canonicalizeZero(snapped.coerceIn(MIN_DB, MAX_DB))
    }

    /** Snaps manual keyboard entries to 0.01 dB precision over -24.00..+24.00 dB. */
    fun snapManualDb(rawDb: Double): Double {
        if (!rawDb.isFinite()) return DEFAULT_DB
        val snapped = (rawDb * 100.0).roundToInt() / 100.0
        return canonicalizeZero(snapped.coerceIn(MIN_DB, MAX_DB))
    }

    /** Snaps Q values to 0.01 steps over 0.10..16.00. */
    fun snapQ(rawQ: Double): Double {
        if (!rawQ.isFinite()) return DEFAULT_Q
        val snapped = (rawQ * 100.0).roundToInt() / 100.0
        return snapped.coerceIn(MIN_Q, MAX_Q)
    }

    /** Maps Q over [0.10, 16.00] onto a logarithmic [0f, 1f] slider position. */
    fun normalizedLogQ(q: Double): Float {
        val clamped = if (q.isFinite()) q.coerceIn(MIN_Q, MAX_Q) else DEFAULT_Q
        return ((ln(clamped) - LOG_MIN_Q) / (LOG_MAX_Q - LOG_MIN_Q)).toFloat().coerceIn(0f, 1f)
    }

    /** Inverse logarithmic slider mapping back to a 0.01-stepped Q in [0.10, 16.00]. */
    fun qFromNormalizedLog(normalized: Float): Double {
        val t = if (normalized.isFinite()) normalized.coerceIn(0f, 1f) else 0f
        val raw = exp(LOG_MIN_Q + t * (LOG_MAX_Q - LOG_MIN_Q))
        return snapQ(raw)
    }

    /** Lossless 1 Hz display across the entire 20..20000 Hz range (never truncates units above 1 kHz). */
    fun formatFrequency(hz: Double): String = "${snapFrequencyHz(hz).roundToInt()} Hz"

    /**
     * Formats Gain / Pre-amp dB values:
     * - `0.0 dB` when within ±0.005 dB of zero
     * - `%+.1f dB` when exact tenth of a dB (e.g. `+1.2 dB`, `-3.0 dB`)
     * - `%+.2f dB` when hundredths digit is non-zero (e.g. `+1.25 dB`, `-0.05 dB`)
     */
    fun formatDb(db: Double): String {
        val clamped = if (db.isFinite()) db.coerceIn(MIN_DB, MAX_DB) else DEFAULT_DB
        val centiDb = (clamped * 100.0).roundToInt()
        if (centiDb == 0) return "0.0 dB"
        val snapped = centiDb / 100.0
        return if (centiDb % 10 == 0) {
            String.format(Locale.US, "%+.1f dB", snapped)
        } else {
            String.format(Locale.US, "%+.2f dB", snapped)
        }
    }

    fun formatQ(q: Double): String = String.format(Locale.US, "%.2f", snapQ(q))

    fun formatQLabel(q: Double): String = "Q ${formatQ(q)}"

    fun formatInputInitialText(field: PeqNumericField, value: Double): String = when (field) {
        PeqNumericField.FREQUENCY_HZ -> "${snapFrequencyHz(value).roundToInt()}"
        PeqNumericField.Q_FACTOR -> formatQ(value)
        PeqNumericField.PREAMP_DB, PeqNumericField.GAIN_DB -> {
            val clamped = if (value.isFinite()) value.coerceIn(MIN_DB, MAX_DB) else DEFAULT_DB
            val centiDb = (clamped * 100.0).roundToInt()
            when {
                centiDb == 0 -> "0.0"
                centiDb % 10 == 0 -> String.format(Locale.US, "%.1f", centiDb / 100.0)
                else -> String.format(Locale.US, "%.2f", centiDb / 100.0)
            }
        }
    }

    fun normalizeNumericInput(rawInput: String): String {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return ""
        val sb = StringBuilder(trimmed.length)
        for (ch in trimmed) {
            sb.append(
                when (ch) {
                    '\uFF0D', '\u2014', '\u2212', '\u2013', '\uFE63' -> '-'
                    '\uFF0B', '\uFE62' -> '+'
                    '\uFF0E', ',', '\uFF0C', '\u3002' -> '.'
                    in '\uFF10'..'\uFF19' -> ('0'.code + (ch.code - '\uFF10'.code)).toChar()
                    else -> ch
                },
            )
        }
        return sb.toString()
    }

    fun parseNumericInput(field: PeqNumericField, rawInput: String): PeqNumericParseResult {
        val normalized = normalizeNumericInput(rawInput)
        if (normalized.isEmpty()) {
            return PeqNumericParseResult.Invalid(PeqNumericValidationError.Blank)
        }
        if (!STRICT_DECIMAL_REGEX.matches(normalized)) {
            return PeqNumericParseResult.Invalid(PeqNumericValidationError.Malformed)
        }
        val parsed = normalized.toDoubleOrNull()?.takeIf { it.isFinite() }
            ?: return PeqNumericParseResult.Invalid(PeqNumericValidationError.Malformed)
        val range = rangeFor(field)
        if (parsed < range.start || parsed > range.endInclusive) {
            return PeqNumericParseResult.Invalid(
                PeqNumericValidationError.OutOfRange(min = range.start, max = range.endInclusive),
            )
        }
        val snapped = when (field) {
            PeqNumericField.FREQUENCY_HZ -> snapFrequencyHz(parsed)
            PeqNumericField.Q_FACTOR -> snapQ(parsed)
            PeqNumericField.PREAMP_DB, PeqNumericField.GAIN_DB -> snapManualDb(parsed)
        }
        return PeqNumericParseResult.Valid(snapped)
    }

    fun toggleNumericSign(rawInput: String): String {
        val normalized = normalizeNumericInput(rawInput)
        if (normalized.isEmpty()) return "-"
        return when {
            normalized.startsWith("-") -> normalized.removePrefix("-")
            normalized.startsWith("+") -> "-${normalized.removePrefix("+")}"
            else -> "-$normalized"
        }
    }

    fun applyNumericInput(
        peq: ParametricEqSettings,
        field: PeqNumericField,
        bandIndex: Int?,
        value: Double,
    ): ParametricEqSettings = when (field) {
        PeqNumericField.PREAMP_DB -> peq.copy(preampDb = snapManualDb(value))
        PeqNumericField.FREQUENCY_HZ -> bandIndex?.let { idx ->
            HifiDspUiReducer.updatePeqBand(peq, idx) { it.copy(frequencyHz = snapFrequencyHz(value)) }
        } ?: peq
        PeqNumericField.GAIN_DB -> bandIndex?.let { idx ->
            HifiDspUiReducer.updatePeqBand(peq, idx) { it.copy(gainDb = snapManualDb(value)) }
        } ?: peq
        PeqNumericField.Q_FACTOR -> bandIndex?.let { idx ->
            HifiDspUiReducer.updatePeqBand(peq, idx) { it.copy(q = snapQ(value)) }
        } ?: peq
    }

    private fun canonicalizeZero(value: Double): Double = if (value == 0.0) 0.0 else value
}
