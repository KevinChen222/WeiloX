package com.amplayer.navidrome.core.playback.crossfade

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong
import kotlin.math.sin

/**
 * Gain ramp curve used during a dual-player Automix or fixed crossfade overlap.
 */
enum class AutomixGainCurve {
    EQUAL_POWER,
    S_CURVE,
    LOGARITHMIC,
}

/**
 * Transient low-frequency bass-swap filter plan applied to outgoing primary and incoming
 * secondary `DspProcessorChain` instances during long overlaps (`>= 3s`).
 */
data class AutomixBassSwapPlan(
    val enabled: Boolean = false,
    val cutoffHz: Double = DEFAULT_CUTOFF_HZ,
    val maxCutDb: Double = DEFAULT_MAX_CUT_DB,
    val swapMidpointProgress: Float = DEFAULT_MIDPOINT_PROGRESS,
    val q: Double = DEFAULT_Q,
) {
    /**
     * Evaluates `(primaryLowShelfDb, secondaryLowShelfDb)` at normalized ramp [progress] in `0f..1f`.
     *
     * Incoming secondary lows stay attenuated at the start of the overlap, cross smoothly over the
     * swap midpoint to `0 dB` before promotion, while outgoing primary lows attenuate toward
     * [maxCutDb] so dual kick/bass lines never clash.
     */
    fun gainsAt(progress: Float): Pair<Double, Double> {
        if (!enabled || maxCutDb >= -0.05) return 0.0 to 0.0
        val p = progress.coerceIn(0f, 1f)
        val halfWidth = SWAP_TRANSITION_HALF_WIDTH
        val start = (swapMidpointProgress - halfWidth).coerceIn(0f, 0.9f)
        val end = (swapMidpointProgress + halfWidth).coerceIn(start + 0.05f, 1f)
        val t = ((p - start) / (end - start)).coerceIn(0f, 1f)
        val smooth = (t * t * (3f - 2f * t)).toDouble()
        val primaryDb = maxCutDb * smooth
        val secondaryDb = maxCutDb * (1.0 - smooth)
        return primaryDb to secondaryDb
    }

    companion object {
        const val MIN_OVERLAP_FOR_BASS_SWAP_MS: Long = 3_000L
        const val DEFAULT_CUTOFF_HZ: Double = 130.0
        const val DEFAULT_MAX_CUT_DB: Double = -14.0
        const val DEFAULT_MIDPOINT_PROGRESS: Float = 0.5f
        const val DEFAULT_Q: Double = 0.707
        private const val SWAP_TRANSITION_HALF_WIDTH: Float = 0.18f
    }
}

/**
 * Deterministic execution plan emitted by [AutomixTransitionPlanner].
 */
data class AutomixTransitionPlan(
    val cutOutRemainingMs: Long,
    val secondaryStartPositionMs: Long,
    val overlapDurationMs: Long,
    val gainCurve: AutomixGainCurve,
    val bassSwap: AutomixBassSwapPlan,
    val beatAlignedOffsetMs: Long = 0L,
    val isBeatMatched: Boolean = false,
    val isFallback: Boolean = false,
) {
    val isGaplessNoOp: Boolean
        get() = overlapDurationMs <= 0L && cutOutRemainingMs <= 0L && secondaryStartPositionMs <= 0L
}

/**
 * Gain curve math shared by [CrossfadeEngine] and pure JVM unit tests.
 */
object AutomixGainCurves {
    fun fadeInGain(curve: AutomixGainCurve, progress: Float): Float {
        val p = progress.coerceIn(0f, 1f)
        if (p <= 0f) return 0f
        if (p >= 1f) return 1f
        return when (curve) {
            AutomixGainCurve.EQUAL_POWER -> sin(p.toDouble() * (PI * 0.5)).toFloat().coerceIn(0f, 1f)
            AutomixGainCurve.S_CURVE -> {
                val s = p * p * (3f - 2f * p)
                sin(s.toDouble() * (PI * 0.5)).toFloat().coerceIn(0f, 1f)
            }
            AutomixGainCurve.LOGARITHMIC -> CrossfadePolicy.logarithmicFadeInGain(p)
        }
    }

    fun fadeOutGain(curve: AutomixGainCurve, progress: Float): Float {
        val p = progress.coerceIn(0f, 1f)
        if (p <= 0f) return 1f
        if (p >= 1f) return 0f
        return when (curve) {
            AutomixGainCurve.EQUAL_POWER -> cos(p.toDouble() * (PI * 0.5)).toFloat().coerceIn(0f, 1f)
            AutomixGainCurve.S_CURVE -> {
                val s = p * p * (3f - 2f * p)
                cos(s.toDouble() * (PI * 0.5)).toFloat().coerceIn(0f, 1f)
            }
            AutomixGainCurve.LOGARITHMIC -> CrossfadePolicy.logarithmicFadeOutGain(p)
        }
    }
}

/**
 * Pure JVM Automix transition planner.
 *
 * Combines outgoing outro and incoming intro [AutomixCueAnalysis] snapshots to compute:
 * - Silence-trimmed cut-out & pre-rolled secondary start position (`max(0, headSilenceEndMs - preRollMs)`).
 * - Content-adaptive overlap duration and gain curve:
 *   - Fade-out × Ambient/Gradual intro -> smooth `6s–10s` S-Curve / Equal-Power blend.
 *   - Cold end × Drop/Vocal intro -> tight `0.5s–1.8s` Equal-Power punch-in.
 * - High-confidence matching tempo (`<= ±4%` BPM diff) -> phase-aligned trigger offset without
 *   altering playback speed or pitch.
 * - Transient low-end bass-swap parameters for overlaps `>= 3s`.
 */
object AutomixTransitionPlanner {

    const val DEFAULT_PRE_ROLL_MS: Long = 80L
    const val MAX_TEMPO_DIFF_RATIO: Float = 0.04f
    const val MIN_SHORT_TRACK_DURATION_MS: Long = 4_000L
    const val MAX_HEAD_SILENCE_TRIM_MS: Long = 15_000L
    const val MAX_TAIL_SILENCE_TRIM_MS: Long = 15_000L
    const val MIN_OVERLAP_MS: Long = 500L
    const val MAX_OVERLAP_MS: Long = 10_000L
    const val FADE_AMBIENT_MIN_OVERLAP_MS: Long = 6_000L
    const val FADE_AMBIENT_MAX_OVERLAP_MS: Long = 10_000L
    const val COLD_DROP_MIN_OVERLAP_MS: Long = 500L
    const val COLD_DROP_MAX_OVERLAP_MS: Long = 1_800L

    fun fixedCrossfadePlan(durationSec: Int): AutomixTransitionPlan {
        val safeMs = (durationSec.coerceAtLeast(0) * 1_000L)
        return AutomixTransitionPlan(
            cutOutRemainingMs = safeMs,
            secondaryStartPositionMs = 0L,
            overlapDurationMs = safeMs,
            gainCurve = AutomixGainCurve.LOGARITHMIC,
            bassSwap = AutomixBassSwapPlan(enabled = false),
            isFallback = true,
        )
    }

    fun gaplessPlan(): AutomixTransitionPlan = AutomixTransitionPlan(
        cutOutRemainingMs = 0L,
        secondaryStartPositionMs = 0L,
        overlapDurationMs = 0L,
        gainCurve = AutomixGainCurve.LOGARITHMIC,
        bassSwap = AutomixBassSwapPlan(enabled = false),
        isFallback = true,
    )

    fun planTransition(
        outgoing: AutomixCueAnalysis?,
        incoming: AutomixCueAnalysis?,
        currentTrackDurationMs: Long,
        nextTrackDurationMs: Long,
        preRollMs: Long = DEFAULT_PRE_ROLL_MS,
        fallbackFixedCrossfadeSec: Int = 0,
    ): AutomixTransitionPlan {
        if (currentTrackDurationMs < MIN_SHORT_TRACK_DURATION_MS ||
            nextTrackDurationMs < MIN_SHORT_TRACK_DURATION_MS
        ) {
            return gaplessPlan()
        }

        if (outgoing == null && incoming == null) {
            return if (fallbackFixedCrossfadeSec > 0) {
                fixedCrossfadePlan(fallbackFixedCrossfadeSec)
            } else {
                gaplessPlan()
            }
        }

        val safePreRollMs = preRollMs.coerceIn(0L, 250L)

        // 1. Silence-trimmed secondary start position.
        val rawHeadSilenceMs = incoming?.headSilenceEndMs?.coerceAtLeast(0L) ?: 0L
        val maxSafeHeadTrimMs = minOf(
            MAX_HEAD_SILENCE_TRIM_MS,
            (nextTrackDurationMs / 3L).coerceAtLeast(0L),
            (nextTrackDurationMs - 2_000L).coerceAtLeast(0L),
        )
        val boundedHeadSilenceMs = rawHeadSilenceMs.coerceAtMost(maxSafeHeadTrimMs)
        val secondaryStartPositionMs = max(0L, boundedHeadSilenceMs - safePreRollMs)

        // 2. Trailing silence of outgoing track.
        val rawTailSilenceStartMs = outgoing?.tailSilenceStartMs
            ?.coerceIn(0L, currentTrackDurationMs)
            ?: currentTrackDurationMs
        val maxSafeTailTrimMs = minOf(
            MAX_TAIL_SILENCE_TRIM_MS,
            (currentTrackDurationMs / 3L).coerceAtLeast(0L),
            (currentTrackDurationMs - 2_000L).coerceAtLeast(0L),
        )
        val trailingSilenceMs = (currentTrackDurationMs - rawTailSilenceStartMs)
            .coerceIn(0L, maxSafeTailTrimMs)
        val effectiveTailEndMs = (currentTrackDurationMs - trailingSilenceMs).coerceAtLeast(2_000L)

        // 3. Base overlap duration & gain curve from outro × intro profiles.
        val outroProfile = outgoing?.outroProfile ?: AutomixOutroProfile.STEADY_MODERATE
        val introProfile = incoming?.introProfile ?: AutomixIntroProfile.STEADY_MODERATE
        val decaySpanMs = if (outgoing?.tailDecayStartMs != null && outgoing.tailSilenceStartMs != null) {
            (outgoing.tailSilenceStartMs - outgoing.tailDecayStartMs).coerceAtLeast(0L)
        } else {
            0L
        }

        val (rawOverlapMs, gainCurve, minTargetMs, maxTargetMs) = resolveProfileWindow(
            outroProfile = outroProfile,
            introProfile = introProfile,
            decaySpanMs = decaySpanMs,
        )

        // Cap overlap safely for short tracks so neither song is swallowed.
        val nextPlayableMs = (nextTrackDurationMs - secondaryStartPositionMs).coerceAtLeast(0L)
        val maxSafeOverlapMs = minOf(
            MAX_OVERLAP_MS,
            (effectiveTailEndMs * 35L) / 100L,
            (nextPlayableMs * 35L) / 100L,
        )
        if (maxSafeOverlapMs < MIN_OVERLAP_MS) {
            return if (trailingSilenceMs > 0L || secondaryStartPositionMs > 0L) {
                AutomixTransitionPlan(
                    cutOutRemainingMs = trailingSilenceMs + MIN_OVERLAP_MS.coerceAtMost(effectiveTailEndMs / 2L),
                    secondaryStartPositionMs = secondaryStartPositionMs,
                    overlapDurationMs = MIN_OVERLAP_MS.coerceAtMost(effectiveTailEndMs / 2L),
                    gainCurve = AutomixGainCurve.EQUAL_POWER,
                    bassSwap = AutomixBassSwapPlan(enabled = false),
                )
            } else {
                gaplessPlan()
            }
        }

        var overlapDurationMs = rawOverlapMs.coerceIn(MIN_OVERLAP_MS, maxSafeOverlapMs)
        var cutOutRemainingMs = trailingSilenceMs + overlapDurationMs
        var beatAlignedOffsetMs = 0L
        var isBeatMatched = false

        // 4. High-confidence matching tempo (<= ±4% BPM diff) -> beat-quantized overlap & phase-aligned trigger.
        val tempoMatch = checkMatchingTempo(outgoing, incoming)
        if (tempoMatch != null) {
            val beatPeriodMs = tempoMatch.beatPeriodMs
            val effectiveMinTarget = minTargetMs.coerceAtMost(maxSafeOverlapMs)
            val effectiveMaxTarget = maxTargetMs.coerceAtMost(maxSafeOverlapMs)
            val quantizedOverlap = quantizeOverlapToBeats(
                targetMs = overlapDurationMs,
                beatPeriodMs = beatPeriodMs,
                minMs = effectiveMinTarget,
                maxMs = effectiveMaxTarget,
            )
            overlapDurationMs = quantizedOverlap.coerceIn(MIN_OVERLAP_MS, maxSafeOverlapMs)
            cutOutRemainingMs = trailingSilenceMs + overlapDurationMs

            val outBeatMs = outgoing?.tailBeatAnchorMs
            val inBeatMs = incoming?.headBeatAnchorMs
            if (outBeatMs != null && inBeatMs != null && beatPeriodMs > 0L) {
                val rawTriggerMs = currentTrackDurationMs - cutOutRemainingMs
                val incomingFirstBeatOffsetMs = (inBeatMs - secondaryStartPositionMs).coerceAtLeast(0L)
                val projectedInBeatOnOutgoingClock = rawTriggerMs + incomingFirstBeatOffsetMs
                val phaseDiff = shortestPhaseDeltaMs(
                    sourceMs = projectedInBeatOnOutgoingClock,
                    anchorMs = outBeatMs,
                    periodMs = beatPeriodMs,
                )
                // Apply phase alignment offset while keeping trigger safely within track bounds.
                val candidateTriggerMs = rawTriggerMs + phaseDiff
                val minAllowedTriggerMs = currentTrackDurationMs - minOf(
                    (currentTrackDurationMs * 45L) / 100L,
                    trailingSilenceMs + maxSafeOverlapMs + beatPeriodMs / 2L,
                )
                val maxAllowedTriggerMs = effectiveTailEndMs - MIN_OVERLAP_MS
                val clampedTriggerMs = candidateTriggerMs.coerceIn(
                    minAllowedTriggerMs.coerceAtLeast(0L),
                    maxAllowedTriggerMs.coerceAtLeast(minAllowedTriggerMs.coerceAtLeast(0L)),
                )
                beatAlignedOffsetMs = clampedTriggerMs - rawTriggerMs
                cutOutRemainingMs = (currentTrackDurationMs - clampedTriggerMs)
                    .coerceIn(MIN_OVERLAP_MS, currentTrackDurationMs)
                // Keep overlap ending before or at effectiveTailEndMs so no trailing dead air plays.
                overlapDurationMs = minOf(overlapDurationMs, (effectiveTailEndMs - clampedTriggerMs).coerceAtLeast(MIN_OVERLAP_MS))
            }
            isBeatMatched = true
        }

        val clampedCutOutRemainingMs = cutOutRemainingMs.coerceIn(
            overlapDurationMs,
            (currentTrackDurationMs - 1_000L).coerceAtLeast(overlapDurationMs),
        )
        val enableBassSwap = overlapDurationMs >= AutomixBassSwapPlan.MIN_OVERLAP_FOR_BASS_SWAP_MS

        return AutomixTransitionPlan(
            cutOutRemainingMs = clampedCutOutRemainingMs,
            secondaryStartPositionMs = secondaryStartPositionMs,
            overlapDurationMs = overlapDurationMs,
            gainCurve = gainCurve,
            bassSwap = AutomixBassSwapPlan(enabled = enableBassSwap),
            beatAlignedOffsetMs = beatAlignedOffsetMs,
            isBeatMatched = isBeatMatched,
            isFallback = false,
        )
    }

    private data class ProfileWindow(
        val targetMs: Long,
        val curve: AutomixGainCurve,
        val minMs: Long,
        val maxMs: Long,
    )

    private fun resolveProfileWindow(
        outroProfile: AutomixOutroProfile,
        introProfile: AutomixIntroProfile,
        decaySpanMs: Long,
    ): ProfileWindow = when {
        outroProfile == AutomixOutroProfile.FADE_OUT &&
            introProfile == AutomixIntroProfile.AMBIENT_GRADUAL -> {
            val target = if (decaySpanMs > 0L) {
                decaySpanMs.coerceIn(FADE_AMBIENT_MIN_OVERLAP_MS, FADE_AMBIENT_MAX_OVERLAP_MS)
            } else {
                8_000L
            }
            ProfileWindow(
                targetMs = target,
                curve = AutomixGainCurve.S_CURVE,
                minMs = FADE_AMBIENT_MIN_OVERLAP_MS,
                maxMs = FADE_AMBIENT_MAX_OVERLAP_MS,
            )
        }

        outroProfile == AutomixOutroProfile.COLD_END &&
            introProfile == AutomixIntroProfile.DROP_OR_VOCAL -> ProfileWindow(
            targetMs = 950L,
            curve = AutomixGainCurve.EQUAL_POWER,
            minMs = COLD_DROP_MIN_OVERLAP_MS,
            maxMs = COLD_DROP_MAX_OVERLAP_MS,
        )

        outroProfile == AutomixOutroProfile.FADE_OUT &&
            introProfile == AutomixIntroProfile.DROP_OR_VOCAL -> ProfileWindow(
            targetMs = 3_200L,
            curve = AutomixGainCurve.EQUAL_POWER,
            minMs = 2_400L,
            maxMs = 4_200L,
        )

        outroProfile == AutomixOutroProfile.COLD_END &&
            introProfile == AutomixIntroProfile.AMBIENT_GRADUAL -> ProfileWindow(
            targetMs = 3_200L,
            curve = AutomixGainCurve.S_CURVE,
            minMs = 2_200L,
            maxMs = 4_200L,
        )

        outroProfile == AutomixOutroProfile.FADE_OUT ||
            introProfile == AutomixIntroProfile.AMBIENT_GRADUAL -> ProfileWindow(
            targetMs = 6_000L,
            curve = AutomixGainCurve.S_CURVE,
            minMs = 4_500L,
            maxMs = 8_000L,
        )

        outroProfile == AutomixOutroProfile.COLD_END ||
            introProfile == AutomixIntroProfile.DROP_OR_VOCAL -> ProfileWindow(
            targetMs = 1_800L,
            curve = AutomixGainCurve.EQUAL_POWER,
            minMs = 1_000L,
            maxMs = 2_800L,
        )

        else -> ProfileWindow(
            targetMs = 4_000L,
            curve = AutomixGainCurve.EQUAL_POWER,
            minMs = 3_000L,
            maxMs = 6_000L,
        )
    }

    internal data class TempoMatch(
        val avgBpm: Float,
        val beatPeriodMs: Long,
    )

    internal fun checkMatchingTempo(
        outgoing: AutomixCueAnalysis?,
        incoming: AutomixCueAnalysis?,
    ): TempoMatch? {
        if (outgoing == null || incoming == null) return null
        if (!outgoing.hasConfidentTempo || !incoming.hasConfidentTempo) return null
        val bpmA = outgoing.tempoEstimateBpm ?: return null
        val bpmB = incoming.tempoEstimateBpm ?: return null
        if (bpmA <= 0f || bpmB <= 0f) return null
        val relDiff = abs(bpmA - bpmB) / max(bpmA, bpmB)
        if (relDiff > MAX_TEMPO_DIFF_RATIO) return null
        val avgBpm = (bpmA + bpmB) * 0.5f
        val beatPeriodMs = (60_000.0 / avgBpm).roundToLong().coerceAtLeast(250L)
        return TempoMatch(avgBpm = avgBpm, beatPeriodMs = beatPeriodMs)
    }

    private fun quantizeOverlapToBeats(
        targetMs: Long,
        beatPeriodMs: Long,
        minMs: Long,
        maxMs: Long,
    ): Long {
        if (beatPeriodMs <= 0L) return targetMs.coerceIn(minMs, maxMs)
        val rawBeats = max(1L, (targetMs.toDouble() / beatPeriodMs.toDouble()).roundToLong())
        val preferredBeats = when {
            rawBeats >= 12L -> ((rawBeats + 2L) / 4L) * 4L
            rawBeats >= 6L -> ((rawBeats + 1L) / 2L) * 2L
            else -> rawBeats
        }
        val snapped = preferredBeats * beatPeriodMs
        if (snapped in minMs..maxMs) return snapped
        val nearestInRange = ((targetMs.coerceIn(minMs, maxMs).toDouble() / beatPeriodMs).roundToLong() * beatPeriodMs)
        return nearestInRange.coerceIn(minMs, maxMs)
    }

    private fun shortestPhaseDeltaMs(
        sourceMs: Long,
        anchorMs: Long,
        periodMs: Long,
    ): Long {
        if (periodMs <= 0L) return 0L
        var mod = (anchorMs - sourceMs) % periodMs
        if (mod > periodMs / 2L) mod -= periodMs
        if (mod < -periodMs / 2L) mod += periodMs
        return mod
    }
}
