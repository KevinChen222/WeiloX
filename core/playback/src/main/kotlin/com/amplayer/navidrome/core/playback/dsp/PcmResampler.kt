package com.amplayer.navidrome.core.playback.dsp

import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sin

/**
 * Pure-Kotlin polyphase Blackman-Harris windowed-sinc PCM resampler used only when the active
 * audio output rejects the decoded sample rate (e.g. 352.8/384/768 kHz tracks on a 192 kHz DAC).
 */
internal class PcmResampler(
    val inputSampleRateHz: Int,
    val outputSampleRateHz: Int,
    val channelCount: Int,
) {
    init {
        require(inputSampleRateHz > 0) { "inputSampleRateHz must be > 0" }
        require(outputSampleRateHz > 0) { "outputSampleRateHz must be > 0" }
        require(channelCount > 0) { "channelCount must be > 0" }
    }

    private val step: Double = inputSampleRateHz.toDouble() / outputSampleRateHz.toDouble()
    private val filterTable: Array<FloatArray> = buildPolyphaseTable(inputSampleRateHz, outputSampleRateHz)

    // Sliding history holding up to NUM_TAPS samples per channel. Starts pre-padded with
    // HALF_TAPS zero samples so the first output frame aligns with input frame 0.
    private val history = FloatArray((NUM_TAPS + 2) * channelCount)
    private var historyValid = HALF_TAPS
    private var fractionalPos = 0.0

    fun reset() {
        history.fill(0f)
        historyValid = HALF_TAPS
        fractionalPos = 0.0
    }

    fun maxOutputFrames(inputFrames: Int): Int {
        if (inputFrames <= 0) return 0
        return ceil(inputFrames.toDouble() * outputSampleRateHz / inputSampleRateHz).toInt() + 4
    }

    /**
     * Resamples [inputFrames] interleaved float frames from [input] into [output].
     * Returns the number of output frames written.
     */
    fun process(input: FloatArray, inputFrames: Int, output: FloatArray): Int {
        if (inputFrames <= 0) return 0
        val maxOut = output.size / channelCount
        require(maxOut >= maxOutputFrames(inputFrames)) {
            "Output buffer too small: got $maxOut frames, need at least ${maxOutputFrames(inputFrames)}"
        }
        val totalAvailable = historyValid + inputFrames
        val minRequired = NUM_TAPS
        if (totalAvailable < minRequired) {
            appendToHistory(input, inputFrames)
            return 0
        }

        // Virtual timeline: index 0..historyValid-1 lives in history[],
        // index historyValid..totalAvailable-1 lives in input[].
        var pos = fractionalPos + HALF_TAPS
        val maxPos = (totalAvailable - HALF_TAPS).toDouble()
        var outFrames = 0

        while (pos < maxPos && outFrames < maxOut) {
            val center = floor(pos).toInt()
            val frac = pos - center
            val phaseScaled = frac * NUM_PHASES
            val phaseIdx = phaseScaled.toInt().coerceIn(0, NUM_PHASES - 1)
            val phaseFrac = (phaseScaled - phaseIdx).toFloat()
            val tapsA = filterTable[phaseIdx]
            val tapsB = filterTable[phaseIdx + 1]
            val baseSample = center - HALF_TAPS + 1

            for (ch in 0 until channelCount) {
                var acc = 0.0
                for (t in 0 until NUM_TAPS) {
                    val sampleIdx = baseSample + t
                    val sample = if (sampleIdx < historyValid) {
                        history[sampleIdx * channelCount + ch]
                    } else {
                        input[(sampleIdx - historyValid) * channelCount + ch]
                    }
                    val coeff = tapsA[t] + (tapsB[t] - tapsA[t]) * phaseFrac
                    acc += sample * coeff
                }
                output[outFrames * channelCount + ch] = acc.toFloat()
            }
            outFrames++
            pos += step
        }

        val consumed = floor(pos - HALF_TAPS).toInt().coerceIn(0, totalAvailable)
        fractionalPos = (pos - HALF_TAPS) - consumed
        retainTail(input, inputFrames, consumed, totalAvailable)
        return outFrames
    }

    /** Flushes the remaining HALF_TAPS filter delay at end-of-stream with zero padding. */
    fun drainTail(output: FloatArray): Int {
        val zeros = FloatArray(HALF_TAPS * channelCount)
        return process(zeros, HALF_TAPS, output)
    }

    private fun appendToHistory(input: FloatArray, inputFrames: Int) {
        val dstOffset = historyValid * channelCount
        System.arraycopy(input, 0, history, dstOffset, inputFrames * channelCount)
        historyValid += inputFrames
    }

    private fun retainTail(input: FloatArray, inputFrames: Int, consumed: Int, totalAvailable: Int) {
        val remaining = (totalAvailable - consumed).coerceIn(0, NUM_TAPS + 2)
        val keepStart = totalAvailable - remaining
        if (keepStart < historyValid) {
            val fromHistory = (historyValid - keepStart).coerceAtMost(remaining)
            val fromInput = (remaining - fromHistory).coerceIn(0, inputFrames)
            System.arraycopy(history, keepStart * channelCount, history, 0, fromHistory * channelCount)
            System.arraycopy(input, 0, history, fromHistory * channelCount, fromInput * channelCount)
            historyValid = fromHistory + fromInput
        } else {
            val inputStart = keepStart - historyValid
            val fromInput = remaining.coerceIn(0, (inputFrames - inputStart).coerceAtLeast(0))
            System.arraycopy(input, inputStart * channelCount, history, 0, fromInput * channelCount)
            historyValid = fromInput
        }
    }

    companion object {
        private const val HALF_TAPS = 16
        private const val NUM_TAPS = HALF_TAPS * 2
        private const val NUM_PHASES = 256

        private val STANDARD_FALLBACK_RATES = intArrayOf(
            192_000,
            176_400,
            96_000,
            88_200,
            48_000,
            44_100,
        )

        /**
         * Returns ordered fallback sample rates when [sourceRateHz] cannot be opened on the audio sink.
         * Prefers exact integer divisors at hi-res rates (>= 88.2 kHz), then DAC-supported hi-res rates,
         * then exact integer divisors at standard rates (44.1/48 kHz), then standard rates, and finally
         * upsampling targets for low source rates.
         */
        fun selectFallbackSampleRates(
            sourceRateHz: Int,
            supportedRatesHz: List<Int> = emptyList(),
        ): List<Int> {
            if (sourceRateHz <= 0) return emptyList()
            val ordered = LinkedHashSet<Int>()
            val supportedDesc = supportedRatesHz
                .filter { it > 0 && it != sourceRateHz }
                .distinct()
                .sortedDescending()
            val standardDesc = STANDARD_FALLBACK_RATES.filter { it != sourceRateHz }
            val poolDesc = (supportedDesc + standardDesc).distinct().sortedDescending()

            // 1. Exact integer divisors >= 88.2 kHz supported by DAC (e.g. 384k->192k, 352.8k->176.4k).
            for (rate in supportedDesc) {
                if (rate in 88_200 until sourceRateHz && sourceRateHz % rate == 0) ordered += rate
            }
            // 2. If DAC rates are unknown, prefer exact integer divisors >= 88.2 kHz from standard pool.
            if (supportedDesc.isEmpty()) {
                for (rate in standardDesc) {
                    if (rate in 88_200 until sourceRateHz && sourceRateHz % rate == 0) ordered += rate
                }
            }
            // 3. Other DAC-supported hi-res rates < sourceRateHz (e.g. 352.8k -> 192k on 48k-family hi-res DAC).
            for (rate in supportedDesc) {
                if (rate in 88_200 until sourceRateHz) ordered += rate
            }
            // 4. Exact integer divisors < 88.2 kHz (e.g. 96k->48k, 88.2k->44.1k, 352.8k->44.1k).
            for (rate in poolDesc) {
                if (rate < min(88_200, sourceRateHz) && sourceRateHz % rate == 0) ordered += rate
            }
            // 5. Remaining supported or standard rates < sourceRateHz, descending.
            for (rate in supportedDesc) {
                if (rate < sourceRateHz) ordered += rate
            }
            for (rate in standardDesc) {
                if (rate < sourceRateHz) ordered += rate
            }
            // 6. Upsampling targets for low-rate streams (e.g. 8/11.025/22.05 kHz on 44.1k+ DACs):
            // exact integer multiples first (ascending), then remaining rates above sourceRateHz.
            val aboveAsc = (supportedDesc + standardDesc).filter { it > sourceRateHz }.distinct().sorted()
            for (rate in aboveAsc) {
                if (rate % sourceRateHz == 0) ordered += rate
            }
            for (rate in aboveAsc) {
                ordered += rate
            }
            return ordered.toList()
        }

        private fun buildPolyphaseTable(inputRateHz: Int, outputRateHz: Int): Array<FloatArray> {
            val ratio = min(1.0, outputRateHz.toDouble() / inputRateHz.toDouble())
            // Keep transition band safely inside Nyquist of the lower rate.
            val cutoff = 0.45 * ratio
            return Array(NUM_PHASES + 1) { phase ->
                val frac = phase.toDouble() / NUM_PHASES
                val raw = DoubleArray(NUM_TAPS)
                var sum = 0.0
                for (t in 0 until NUM_TAPS) {
                    val x = (t - (HALF_TAPS - 1)) - frac
                    val sinc = if (kotlin.math.abs(x) < 1e-12) {
                        2.0 * cutoff
                    } else {
                        sin(2.0 * PI * cutoff * x) / (PI * x)
                    }
                    // 4-term Blackman-Harris window (>92 dB sidelobe attenuation)
                    val u = (t - frac + 0.5) / NUM_TAPS
                    val w = if (u in 0.0..1.0) {
                        0.35875 -
                            0.48829 * cos(2.0 * PI * u) +
                            0.14128 * cos(4.0 * PI * u) -
                            0.01168 * cos(6.0 * PI * u)
                    } else {
                        0.0
                    }
                    val v = sinc * w
                    raw[t] = v
                    sum += v
                }
                val norm = if (sum != 0.0) 1.0 / sum else 1.0
                FloatArray(NUM_TAPS) { t -> (raw[t] * norm).toFloat() }
            }
        }
    }
}
