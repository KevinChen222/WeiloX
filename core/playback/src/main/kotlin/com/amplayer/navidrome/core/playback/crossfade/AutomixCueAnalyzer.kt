package com.amplayer.navidrome.core.playback.crossfade

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Coarse envelope profile of the start of an incoming track.
 */
enum class AutomixIntroProfile {
    SILENT_OR_UNKNOWN,
    AMBIENT_GRADUAL,
    DROP_OR_VOCAL,
    STEADY_MODERATE,
}

/**
 * Coarse envelope profile of the tail of an outgoing track.
 */
enum class AutomixOutroProfile {
    SILENT_OR_UNKNOWN,
    FADE_OUT,
    COLD_END,
    STEADY_MODERATE,
}

/**
 * Lightweight cue, silence, envelope, and rhythm summary extracted purely in RAM from
 * intro/outro PCM or the circular DSP stats tap.
 */
data class AutomixCueAnalysis(
    val headSilenceEndMs: Long = 0L,
    val headBeatAnchorMs: Long? = null,
    val tailDecayStartMs: Long? = null,
    val tailSilenceStartMs: Long? = null,
    val tempoEstimateBpm: Float? = null,
    val tempoConfidence: Float = 0f,
    val tailBeatAnchorMs: Long? = null,
    val introProfile: AutomixIntroProfile = AutomixIntroProfile.SILENT_OR_UNKNOWN,
    val outroProfile: AutomixOutroProfile = AutomixOutroProfile.SILENT_OR_UNKNOWN,
    val introEnergyRmsDb: Float = AutomixCueAnalyzer.SILENCE_FLOOR_DB,
    val outroEnergyRmsDb: Float = AutomixCueAnalyzer.SILENCE_FLOOR_DB,
    val analyzedDurationMs: Long = 0L,
) {
    val hasConfidentTempo: Boolean
        get() = tempoEstimateBpm != null && tempoConfidence >= AutomixCueAnalyzer.HIGH_TEMPO_CONFIDENCE_THRESHOLD
}

/**
 * Pure JVM lightweight PCM envelope, silence, onset, and autocorrelation BPM analyzer.
 *
 * Guarantees:
 * - Zero Android / Compose / disk I/O dependencies.
 * - Downmixes interleaved multi-channel PCM directly into compact 10ms RMS + transient frames
 *   (10s window = 1000 floats ~= 4 KiB) and releases all temporary buffers immediately on return.
 */
object AutomixCueAnalyzer {

    const val FRAME_MS: Long = 10L
    const val SILENCE_FLOOR_DB: Float = -96f
    const val MIN_BPM: Float = 70f
    const val MAX_BPM: Float = 180f
    const val MIN_REPORTED_TEMPO_CONFIDENCE: Float = 0.30f
    const val HIGH_TEMPO_CONFIDENCE_THRESHOLD: Float = 0.55f

    private const val MIN_SILENCE_THRESHOLD_DB: Float = -50f
    private const val MAX_SILENCE_THRESHOLD_DB: Float = -38f
    private const val SILENCE_MARGIN_BELOW_REF_DB: Float = 30f
    private const val SHARP_ATTACK_OVER_THRESHOLD_DB: Float = 8f
    private const val MIN_ACTIVE_REF_DB: Float = -54f
    private const val SMOOTH_WINDOW_FRAMES: Int = 40 // 400ms moving average
    private const val MIN_FRAMES_FOR_TEMPO: Int = 300 // 3.0s active audio
    private const val MIN_FADE_OUT_DECAY_MS: Long = 2_000L
    private const val MAX_COLD_END_DECAY_MS: Long = 800L

    /**
     * Analyzes an intro PCM window starting at [windowStartOffsetMs] (normally `0L`).
     */
    fun analyzeIntroPcm(
        interleavedFloatPcm: FloatArray,
        sampleRateHz: Int,
        channelCount: Int,
        windowStartOffsetMs: Long = 0L,
        sampleCount: Int = interleavedFloatPcm.size,
    ): AutomixCueAnalysis {
        val (rms, diffRms) = extractEnvelopeFrames(
            samples = interleavedFloatPcm,
            sampleCount = sampleCount,
            sampleRateHz = sampleRateHz,
            channelCount = channelCount,
        )
        return analyzeEnvelopeWindow(
            rmsFrames = rms,
            diffRmsFrames = diffRms,
            windowStartOffsetMs = windowStartOffsetMs,
            analyzeIntro = true,
            analyzeOutro = false,
        )
    }

    /**
     * Analyzes an intro PCM16 buffer starting at [windowStartOffsetMs].
     */
    fun analyzeIntroPcm16(
        interleavedPcm16: ShortArray,
        sampleRateHz: Int,
        channelCount: Int,
        windowStartOffsetMs: Long = 0L,
        sampleCount: Int = interleavedPcm16.size,
    ): AutomixCueAnalysis {
        val (rms, diffRms) = extractEnvelopeFramesPcm16(
            samples = interleavedPcm16,
            sampleCount = sampleCount,
            sampleRateHz = sampleRateHz,
            channelCount = channelCount,
        )
        return analyzeEnvelopeWindow(
            rmsFrames = rms,
            diffRmsFrames = diffRms,
            windowStartOffsetMs = windowStartOffsetMs,
            analyzeIntro = true,
            analyzeOutro = false,
        )
    }

    /**
     * Analyzes an outro PCM window starting at [windowStartOffsetMs] relative to the track start.
     */
    fun analyzeOutroPcm(
        interleavedFloatPcm: FloatArray,
        sampleRateHz: Int,
        channelCount: Int,
        windowStartOffsetMs: Long,
        sampleCount: Int = interleavedFloatPcm.size,
    ): AutomixCueAnalysis {
        val (rms, diffRms) = extractEnvelopeFrames(
            samples = interleavedFloatPcm,
            sampleCount = sampleCount,
            sampleRateHz = sampleRateHz,
            channelCount = channelCount,
        )
        return analyzeEnvelopeWindow(
            rmsFrames = rms,
            diffRmsFrames = diffRms,
            windowStartOffsetMs = windowStartOffsetMs,
            analyzeIntro = false,
            analyzeOutro = true,
        )
    }

    /**
     * Analyzes a full-track float PCM buffer for both intro and outro cues (convenient for short
     * local tracks and deterministic JVM tests).
     */
    fun analyzeFullTrackPcm(
        interleavedFloatPcm: FloatArray,
        sampleRateHz: Int,
        channelCount: Int,
        sampleCount: Int = interleavedFloatPcm.size,
    ): AutomixCueAnalysis {
        val (rms, diffRms) = extractEnvelopeFrames(
            samples = interleavedFloatPcm,
            sampleCount = sampleCount,
            sampleRateHz = sampleRateHz,
            channelCount = channelCount,
        )
        return analyzeEnvelopeWindow(
            rmsFrames = rms,
            diffRmsFrames = diffRms,
            windowStartOffsetMs = 0L,
            analyzeIntro = true,
            analyzeOutro = true,
        )
    }

    /**
     * Shared pure-envelope entry point consumed by both PCM decoding and the zero-alloc live
     * circular DSP stats tap.
     */
    fun analyzeEnvelopeWindow(
        rmsFrames: FloatArray,
        diffRmsFrames: FloatArray,
        windowStartOffsetMs: Long = 0L,
        analyzeIntro: Boolean = true,
        analyzeOutro: Boolean = true,
    ): AutomixCueAnalysis {
        val n = min(rmsFrames.size, diffRmsFrames.size)
        if (n <= 0) return AutomixCueAnalysis()
        val safeOffsetMs = windowStartOffsetMs.coerceAtLeast(0L)
        val analyzedDurationMs = n * FRAME_MS

        val rmsDb = FloatArray(n) { idx -> linearToDb(rmsFrames[idx]) }
        val refDb = computeReferenceDb(rmsDb)
        if (refDb <= MIN_ACTIVE_REF_DB) {
            return AutomixCueAnalysis(
                headSilenceEndMs = if (analyzeIntro) safeOffsetMs + analyzedDurationMs else 0L,
                tailDecayStartMs = if (analyzeOutro) safeOffsetMs else null,
                tailSilenceStartMs = if (analyzeOutro) safeOffsetMs else null,
                introProfile = AutomixIntroProfile.SILENT_OR_UNKNOWN,
                outroProfile = AutomixOutroProfile.SILENT_OR_UNKNOWN,
                introEnergyRmsDb = SILENCE_FLOOR_DB,
                outroEnergyRmsDb = SILENCE_FLOOR_DB,
                analyzedDurationMs = analyzedDurationMs,
            )
        }

        val silenceThresholdDb = (refDb - SILENCE_MARGIN_BELOW_REF_DB)
            .coerceIn(MIN_SILENCE_THRESHOLD_DB, MAX_SILENCE_THRESHOLD_DB)

        val firstActive = findFirstActiveFrame(rmsDb, silenceThresholdDb)
        val lastActive = findLastActiveFrame(rmsDb, silenceThresholdDb)
        if (firstActive < 0 || lastActive < firstActive) {
            return AutomixCueAnalysis(
                headSilenceEndMs = if (analyzeIntro) safeOffsetMs + analyzedDurationMs else 0L,
                tailDecayStartMs = if (analyzeOutro) safeOffsetMs else null,
                tailSilenceStartMs = if (analyzeOutro) safeOffsetMs else null,
                analyzedDurationMs = analyzedDurationMs,
            )
        }

        val headSilenceEndMs = if (analyzeIntro) safeOffsetMs + firstActive * FRAME_MS else 0L
        val introEnergyDb = if (analyzeIntro) {
            meanDb(rmsDb, firstActive, min(n, firstActive + 400))
        } else {
            SILENCE_FLOOR_DB
        }
        val introProfile = if (analyzeIntro) {
            classifyIntroProfile(rmsDb, firstActive, n)
        } else {
            AutomixIntroProfile.SILENT_OR_UNKNOWN
        }

        var tailSilenceStartMs: Long? = null
        var tailDecayStartMs: Long? = null
        var outroProfile = AutomixOutroProfile.SILENT_OR_UNKNOWN
        var outroEnergyDb = SILENCE_FLOOR_DB
        if (analyzeOutro) {
            val outroSliceStart = max(firstActive, lastActive - 1_500)
            outroEnergyDb = meanDb(rmsDb, outroSliceStart, lastActive + 1)
            val outroResult = analyzeOutroEnvelope(
                rmsDb = rmsDb,
                startFrame = outroSliceStart,
                lastActiveFrame = lastActive,
                windowStartOffsetMs = safeOffsetMs,
            )
            tailSilenceStartMs = outroResult.tailSilenceStartMs
            tailDecayStartMs = outroResult.tailDecayStartMs
            outroProfile = outroResult.profile
        }

        val tempoResult = estimateTempoAndBeats(
            rmsFrames = rmsFrames,
            diffRmsFrames = diffRmsFrames,
            firstActive = firstActive,
            lastActive = lastActive,
            windowStartOffsetMs = safeOffsetMs,
        )

        return AutomixCueAnalysis(
            headSilenceEndMs = headSilenceEndMs,
            headBeatAnchorMs = if (analyzeIntro) tempoResult.headBeatAnchorMs else null,
            tailDecayStartMs = tailDecayStartMs,
            tailSilenceStartMs = tailSilenceStartMs,
            tempoEstimateBpm = tempoResult.bpm,
            tempoConfidence = tempoResult.confidence,
            tailBeatAnchorMs = if (analyzeOutro) tempoResult.tailBeatAnchorMs else null,
            introProfile = introProfile,
            outroProfile = outroProfile,
            introEnergyRmsDb = introEnergyDb,
            outroEnergyRmsDb = outroEnergyDb,
            analyzedDurationMs = analyzedDurationMs,
        )
    }

    internal fun extractEnvelopeFrames(
        samples: FloatArray,
        sampleCount: Int,
        sampleRateHz: Int,
        channelCount: Int,
    ): Pair<FloatArray, FloatArray> {
        val safeChannels = channelCount.coerceAtLeast(1)
        val safeRate = sampleRateHz.coerceAtLeast(1_000)
        val clampedSamples = sampleCount.coerceIn(0, samples.size)
        val totalPcmFrames = clampedSamples / safeChannels
        val hopPcmFrames = ((safeRate * FRAME_MS) / 1_000L).toInt().coerceAtLeast(1)
        val envelopeCount = totalPcmFrames / hopPcmFrames
        if (envelopeCount <= 0) return FloatArray(0) to FloatArray(0)

        val rms = FloatArray(envelopeCount)
        val diffRms = FloatArray(envelopeCount)
        val invChannels = 1.0f / safeChannels.toFloat()
        var prevMono = 0.0f
        var sampleOffset = 0

        for (frame in 0 until envelopeCount) {
            var sumSq = 0.0
            var sumDiffSq = 0.0
            for (i in 0 until hopPcmFrames) {
                var mono = 0.0f
                for (ch in 0 until safeChannels) {
                    val s = samples[sampleOffset + ch]
                    if (s.isFinite()) mono += s
                }
                mono *= invChannels
                sampleOffset += safeChannels
                val d = mono - prevMono
                prevMono = mono
                sumSq += mono * mono
                sumDiffSq += d * d
            }
            rms[frame] = sqrt(sumSq / hopPcmFrames).toFloat()
            diffRms[frame] = sqrt(sumDiffSq / hopPcmFrames).toFloat()
        }
        return rms to diffRms
    }

    internal fun extractEnvelopeFramesPcm16(
        samples: ShortArray,
        sampleCount: Int,
        sampleRateHz: Int,
        channelCount: Int,
    ): Pair<FloatArray, FloatArray> {
        val safeChannels = channelCount.coerceAtLeast(1)
        val safeRate = sampleRateHz.coerceAtLeast(1_000)
        val clampedSamples = sampleCount.coerceIn(0, samples.size)
        val totalPcmFrames = clampedSamples / safeChannels
        val hopPcmFrames = ((safeRate * FRAME_MS) / 1_000L).toInt().coerceAtLeast(1)
        val envelopeCount = totalPcmFrames / hopPcmFrames
        if (envelopeCount <= 0) return FloatArray(0) to FloatArray(0)

        val rms = FloatArray(envelopeCount)
        val diffRms = FloatArray(envelopeCount)
        val scale = 1.0f / (32768.0f * safeChannels.toFloat())
        var prevMono = 0.0f
        var sampleOffset = 0

        for (frame in 0 until envelopeCount) {
            var sumSq = 0.0
            var sumDiffSq = 0.0
            for (i in 0 until hopPcmFrames) {
                var monoSum = 0
                for (ch in 0 until safeChannels) {
                    monoSum += samples[sampleOffset + ch].toInt()
                }
                val mono = monoSum * scale
                sampleOffset += safeChannels
                val d = mono - prevMono
                prevMono = mono
                sumSq += mono * mono
                sumDiffSq += d * d
            }
            rms[frame] = sqrt(sumSq / hopPcmFrames).toFloat()
            diffRms[frame] = sqrt(sumDiffSq / hopPcmFrames).toFloat()
        }
        return rms to diffRms
    }

    private fun linearToDb(rms: Float): Float {
        if (!rms.isFinite() || rms <= 1e-5f) return SILENCE_FLOOR_DB
        return (20.0 * log10(rms.toDouble())).toFloat().coerceAtLeast(SILENCE_FLOOR_DB)
    }

    private fun computeReferenceDb(rmsDb: FloatArray): Float {
        val active = FloatArray(rmsDb.size)
        var count = 0
        for (value in rmsDb) {
            if (value > -60f) {
                active[count++] = value
            }
        }
        if (count == 0) return SILENCE_FLOOR_DB
        val trimmed = active.copyOf(count)
        trimmed.sort()
        val p85Index = ((count - 1) * 85) / 100
        return trimmed[p85Index]
    }

    private fun findFirstActiveFrame(rmsDb: FloatArray, thresholdDb: Float): Int {
        val n = rmsDb.size
        for (i in 0 until n) {
            val current = rmsDb[i]
            if (current > thresholdDb) {
                val isSharp = current > thresholdDb + SHARP_ATTACK_OVER_THRESHOLD_DB
                val isSustained = i + 1 < n && rmsDb[i + 1] > thresholdDb
                if (isSharp || isSustained) return i
            }
        }
        return -1
    }

    private fun findLastActiveFrame(rmsDb: FloatArray, thresholdDb: Float): Int {
        for (i in rmsDb.lastIndex downTo 0) {
            val current = rmsDb[i]
            if (current > thresholdDb) {
                val isSharp = current > thresholdDb + SHARP_ATTACK_OVER_THRESHOLD_DB
                val isSustained = i - 1 >= 0 && rmsDb[i - 1] > thresholdDb
                if (isSharp || isSustained) return i
            }
        }
        return -1
    }

    private fun classifyIntroProfile(
        rmsDb: FloatArray,
        firstActive: Int,
        frameCount: Int,
    ): AutomixIntroProfile {
        val available = frameCount - firstActive
        if (available < 30) return AutomixIntroProfile.STEADY_MODERATE

        val earlyEnd = min(frameCount, firstActive + 30) // 300ms
        val earlyPeak = maxDb(rmsDb, firstActive, min(frameCount, firstActive + 20))
        val earlyMean = meanDb(rmsDb, firstActive, earlyEnd)

        val bodyStart = if (available >= 250) firstActive + 150 else firstActive + available / 2
        val bodyEnd = min(frameCount, firstActive + 500)
        val bodyRefDb = percentileDb(rmsDb, bodyStart, bodyEnd, 75)

        if (earlyPeak >= bodyRefDb - 5.5f && earlyMean >= bodyRefDb - 8.5f) {
            return AutomixIntroProfile.DROP_OR_VOCAL
        }

        val slopeEnd = min(frameCount, firstActive + 400)
        val slopeDbPerSec = linearSlopeDbPerSec(rmsDb, firstActive, slopeEnd)
        val lateMean = meanDb(rmsDb, bodyStart, bodyEnd)
        if (earlyMean <= bodyRefDb - 6.5f && lateMean - earlyMean >= 5.5f && slopeDbPerSec >= 1.2f) {
            return AutomixIntroProfile.AMBIENT_GRADUAL
        }

        return AutomixIntroProfile.STEADY_MODERATE
    }

    private data class OutroResult(
        val tailSilenceStartMs: Long,
        val tailDecayStartMs: Long,
        val profile: AutomixOutroProfile,
    )

    private fun analyzeOutroEnvelope(
        rmsDb: FloatArray,
        startFrame: Int,
        lastActiveFrame: Int,
        windowStartOffsetMs: Long,
    ): OutroResult {
        val tailSilenceStartMs = windowStartOffsetMs + (lastActiveFrame + 1) * FRAME_MS
        val activeLength = lastActiveFrame - startFrame + 1
        if (activeLength < 40) {
            return OutroResult(
                tailSilenceStartMs = tailSilenceStartMs,
                tailDecayStartMs = windowStartOffsetMs + startFrame * FRAME_MS,
                profile = AutomixOutroProfile.COLD_END,
            )
        }

        val smooth = movingAverage(rmsDb, startFrame, lastActiveFrame + 1, SMOOTH_WINDOW_FRAMES)
        val bodyWindowEnd = max(1, (smooth.size * 55) / 100)
        val bodyRefDb = percentileDb(smooth, 0, bodyWindowEnd, 75)

        // Walk backward from the end of active audio until smoothed loudness reaches near body level.
        var decayRelStart = smooth.lastIndex
        val plateauThresholdDb = bodyRefDb - 2.5f
        while (decayRelStart > 0 && smooth[decayRelStart] < plateauThresholdDb) {
            decayRelStart--
        }

        // Refine plateau start if there is a clear earlier monotonic fade-out region.
        val tailEndDb = smooth.last()
        val levelDropDb = bodyRefDb - tailEndDb
        val decayFrames = (smooth.lastIndex - decayRelStart).coerceAtLeast(0)
        val decayMs = decayFrames * FRAME_MS
        val slopeDbPerSec = if (decayFrames >= 20) {
            linearSlopeDbPerSec(smooth, decayRelStart, smooth.size)
        } else {
            0f
        }

        val profile = when {
            decayMs >= MIN_FADE_OUT_DECAY_MS && levelDropDb >= 8.0f && slopeDbPerSec <= -1.1f ->
                AutomixOutroProfile.FADE_OUT
            decayMs <= MAX_COLD_END_DECAY_MS ->
                AutomixOutroProfile.COLD_END
            else ->
                AutomixOutroProfile.STEADY_MODERATE
        }

        val tailDecayStartMs = windowStartOffsetMs + (startFrame + decayRelStart) * FRAME_MS
        return OutroResult(
            tailSilenceStartMs = tailSilenceStartMs,
            tailDecayStartMs = tailDecayStartMs.coerceAtMost(tailSilenceStartMs),
            profile = profile,
        )
    }

    private data class TempoResult(
        val bpm: Float?,
        val confidence: Float,
        val headBeatAnchorMs: Long?,
        val tailBeatAnchorMs: Long?,
    )

    private fun estimateTempoAndBeats(
        rmsFrames: FloatArray,
        diffRmsFrames: FloatArray,
        firstActive: Int,
        lastActive: Int,
        windowStartOffsetMs: Long,
    ): TempoResult {
        val activeLen = lastActive - firstActive + 1
        if (activeLen < MIN_FRAMES_FOR_TEMPO) {
            return TempoResult(null, 0f, null, null)
        }

        val onset = FloatArray(activeLen)
        var prevLogRms = ln(1.0 + 40.0 * rmsFrames[firstActive].coerceAtLeast(0f)).toFloat()
        var prevLogDiff = ln(1.0 + 40.0 * diffRmsFrames[firstActive].coerceAtLeast(0f)).toFloat()
        var onsetSum = 0.0
        for (i in 1 until activeLen) {
            val idx = firstActive + i
            val logRms = ln(1.0 + 40.0 * rmsFrames[idx].coerceAtLeast(0f)).toFloat()
            val logDiff = ln(1.0 + 40.0 * diffRmsFrames[idx].coerceAtLeast(0f)).toFloat()
            val flux = max(0f, logRms - prevLogRms) + 0.6f * max(0f, logDiff - prevLogDiff)
            onset[i] = flux
            onsetSum += flux
            prevLogRms = logRms
            prevLogDiff = logDiff
        }

        val meanOnset = (onsetSum / activeLen).toFloat()
        var variance = 0.0
        for (i in 0 until activeLen) {
            val centered = onset[i] - meanOnset
            variance += centered * centered
        }
        if (variance < 1e-4) {
            return TempoResult(null, 0f, null, null)
        }

        val minLag = ((60_000.0 / MAX_BPM) / FRAME_MS).roundToInt().coerceAtLeast(25) // ~33
        val maxLag = ((60_000.0 / MIN_BPM) / FRAME_MS).roundToInt().coerceAtMost(activeLen / 2 - 2) // ~86
        if (maxLag <= minLag + 2) {
            return TempoResult(null, 0f, null, null)
        }

        val corr = FloatArray(maxLag + 2)
        for (lag in (minLag - 1)..(maxLag + 1)) {
            corr[lag] = normalizedOnsetCorrelation(onset, meanOnset, lag)
        }

        var bestLag = minLag
        var bestScore = Float.NEGATIVE_INFINITY
        for (lag in minLag..maxLag) {
            val base = corr[lag]
            val doubleLag = lag * 2
            val harmonic = if (doubleLag < activeLen / 2) {
                normalizedOnsetCorrelation(onset, meanOnset, doubleLag).coerceAtLeast(0f)
            } else {
                0f
            }
            val candidateBpm = 60_000f / (lag * FRAME_MS)
            val octaveBias = if (candidateBpm in 85f..160f) 1.03f else 1.0f
            val score = (base + 0.25f * harmonic) * octaveBias
            if (score > bestScore) {
                bestScore = score
                bestLag = lag
            }
        }

        val rawPeak = corr[bestLag].coerceIn(0f, 1f)
        // Compute non-peak background correlation floor for confidence contrast.
        var bgSum = 0f
        var bgCount = 0
        for (lag in minLag..maxLag) {
            val nearMain = abs(lag - bestLag) <= 3
            val nearHalf = abs(lag * 2 - bestLag) <= 3
            val nearDouble = abs(lag - bestLag * 2) <= 3
            if (!nearMain && !nearHalf && !nearDouble) {
                bgSum += corr[lag].coerceAtLeast(0f)
                bgCount++
            }
        }
        val bgFloor = if (bgCount > 0) bgSum / bgCount else 0f
        val contrast = ((rawPeak - bgFloor) / (1f - bgFloor).coerceAtLeast(0.15f)).coerceIn(0f, 1f)
        val confidence = (rawPeak * 0.65f + contrast * 0.35f).coerceIn(0f, 1f)
        if (confidence < MIN_REPORTED_TEMPO_CONFIDENCE) {
            return TempoResult(null, confidence, null, null)
        }

        // Parabolic interpolation around bestLag for sub-frame BPM accuracy.
        val yPrev = corr[bestLag - 1]
        val yCurr = corr[bestLag]
        val yNext = corr[bestLag + 1]
        val denom = (yPrev - 2f * yCurr + yNext)
        val delta = if (abs(denom) > 1e-6f) {
            (0.5f * (yPrev - yNext) / denom).coerceIn(-0.5f, 0.5f)
        } else {
            0f
        }
        val refinedLag = (bestLag + delta).coerceIn(minLag.toFloat(), maxLag.toFloat())
        val bpm = (60_000.0 / (refinedLag * FRAME_MS)).toFloat().coerceIn(MIN_BPM, MAX_BPM)

        // Find dominant beat grid phase over the onset envelope.
        val period = refinedLag.roundToInt().coerceAtLeast(1)
        var bestPhase = 0
        var bestPhaseEnergy = Float.NEGATIVE_INFINITY
        for (phase in 0 until period) {
            var energy = 0f
            var count = 0
            var pos = phase
            while (pos < activeLen) {
                energy += onset[pos]
                count++
                pos += period
            }
            val avg = if (count > 0) energy / count else 0f
            if (avg > bestPhaseEnergy) {
                bestPhaseEnergy = avg
                bestPhase = phase
            }
        }
        val headBeatAnchorMs = windowStartOffsetMs + (firstActive + bestPhase) * FRAME_MS
        val lastBeatSteps = ((activeLen - 1 - bestPhase).coerceAtLeast(0)) / period
        val tailBeatAnchorMs = windowStartOffsetMs + (firstActive + bestPhase + lastBeatSteps * period) * FRAME_MS

        return TempoResult(
            bpm = bpm,
            confidence = confidence,
            headBeatAnchorMs = headBeatAnchorMs,
            tailBeatAnchorMs = tailBeatAnchorMs,
        )
    }

    private fun normalizedOnsetCorrelation(onset: FloatArray, mean: Float, lag: Int): Float {
        val count = onset.size - lag
        if (count <= 20) return 0f
        var dot = 0.0
        var normA = 0.0
        var normB = 0.0
        for (i in 0 until count) {
            val a = (onset[i] - mean).toDouble()
            val b = (onset[i + lag] - mean).toDouble()
            dot += a * b
            normA += a * a
            normB += b * b
        }
        val denom = sqrt(normA * normB)
        return if (denom > 1e-9) (dot / denom).toFloat().coerceIn(-1f, 1f) else 0f
    }

    private fun movingAverage(src: FloatArray, start: Int, endExclusive: Int, window: Int): FloatArray {
        val len = (endExclusive - start).coerceAtLeast(0)
        if (len == 0) return FloatArray(0)
        val out = FloatArray(len)
        val half = window / 2
        var prefix = DoubleArray(len + 1)
        for (i in 0 until len) {
            prefix[i + 1] = prefix[i] + src[start + i]
        }
        for (i in 0 until len) {
            val lo = (i - half).coerceAtLeast(0)
            val hi = (i + half + 1).coerceAtMost(len)
            out[i] = ((prefix[hi] - prefix[lo]) / (hi - lo)).toFloat()
        }
        return out
    }

    private fun meanDb(values: FloatArray, start: Int, endExclusive: Int): Float {
        val lo = start.coerceIn(0, values.size)
        val hi = endExclusive.coerceIn(lo, values.size)
        if (hi <= lo) return SILENCE_FLOOR_DB
        var sum = 0.0
        for (i in lo until hi) sum += values[i]
        return (sum / (hi - lo)).toFloat()
    }

    private fun maxDb(values: FloatArray, start: Int, endExclusive: Int): Float {
        val lo = start.coerceIn(0, values.size)
        val hi = endExclusive.coerceIn(lo, values.size)
        if (hi <= lo) return SILENCE_FLOOR_DB
        var best = SILENCE_FLOOR_DB
        for (i in lo until hi) {
            if (values[i] > best) best = values[i]
        }
        return best
    }

    private fun percentileDb(values: FloatArray, start: Int, endExclusive: Int, percentile: Int): Float {
        val lo = start.coerceIn(0, values.size)
        val hi = endExclusive.coerceIn(lo, values.size)
        if (hi <= lo) return SILENCE_FLOOR_DB
        val copy = values.copyOfRange(lo, hi)
        copy.sort()
        val idx = ((copy.size - 1) * percentile.coerceIn(0, 100)) / 100
        return copy[idx]
    }

    private fun linearSlopeDbPerSec(values: FloatArray, start: Int, endExclusive: Int): Float {
        val lo = start.coerceIn(0, values.size)
        val hi = endExclusive.coerceIn(lo, values.size)
        val count = hi - lo
        if (count < 2) return 0f
        var sumX = 0.0
        var sumY = 0.0
        var sumXY = 0.0
        var sumXX = 0.0
        for (i in 0 until count) {
            val x = i * (FRAME_MS / 1_000.0)
            val y = values[lo + i].toDouble()
            sumX += x
            sumY += y
            sumXY += x * y
            sumXX += x * x
        }
        val denom = count * sumXX - sumX * sumX
        if (abs(denom) < 1e-9) return 0f
        return ((count * sumXY - sumX * sumY) / denom).toFloat()
    }
}
