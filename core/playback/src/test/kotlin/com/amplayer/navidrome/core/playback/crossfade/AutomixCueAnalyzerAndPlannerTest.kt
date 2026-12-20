package com.amplayer.navidrome.core.playback.crossfade

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomixCueAnalyzerAndPlannerTest {

    private val sampleRate = 16_000

    @Test
    fun silenceTrack_trimsLeadingAndTrailingDeadAirWithPreRoll() {
        // Outgoing track: 6s steady audio + 4s trailing digital silence (window starts at 170s, total 180s)
        val outroPcm = synthSegment(durationMs = 10_000L) { tSec ->
            if (tSec < 6.0) 0.35f * sin(2.0 * PI * 440.0 * tSec).toFloat() else 0f
        }
        val outgoing = AutomixCueAnalyzer.analyzeOutroPcm(
            interleavedFloatPcm = outroPcm,
            sampleRateHz = sampleRate,
            channelCount = 1,
            windowStartOffsetMs = 170_000L,
        )
        assertNotNull(outgoing.tailSilenceStartMs)
        assertTrue(
            "Expected tailSilenceStartMs near 176000ms, got ${outgoing.tailSilenceStartMs}",
            outgoing.tailSilenceStartMs!! in 175_900L..176_200L,
        )

        // Incoming track: 2.5s leading digital silence + 7.5s active audio
        val introPcm = synthSegment(durationMs = 10_000L) { tSec ->
            if (tSec >= 2.5) 0.35f * sin(2.0 * PI * 330.0 * tSec).toFloat() else 0f
        }
        val incoming = AutomixCueAnalyzer.analyzeIntroPcm(
            interleavedFloatPcm = introPcm,
            sampleRateHz = sampleRate,
            channelCount = 1,
        )
        assertTrue(
            "Expected headSilenceEndMs near 2500ms, got ${incoming.headSilenceEndMs}",
            incoming.headSilenceEndMs in 2_450L..2_600L,
        )

        val plan = AutomixTransitionPlanner.planTransition(
            outgoing = outgoing,
            incoming = incoming,
            currentTrackDurationMs = 180_000L,
            nextTrackDurationMs = 200_000L,
            preRollMs = 80L,
        )
        assertEquals((incoming.headSilenceEndMs - 80L).coerceAtLeast(0L), plan.secondaryStartPositionMs)
        // Cut-out must happen early enough to skip the ~4s trailing silence plus the overlap duration.
        val trailingSilenceMs = 180_000L - outgoing.tailSilenceStartMs
        assertTrue(
            "Expected cutOutRemainingMs (${plan.cutOutRemainingMs}) >= trailingSilence ($trailingSilenceMs) + overlap (${plan.overlapDurationMs})",
            plan.cutOutRemainingMs >= trailingSilenceMs + plan.overlapDurationMs - 50L,
        )
    }

    @Test
    fun pureSilenceBuffer_reportsSilentProfileWithoutNaN() {
        val silence = FloatArray(sampleRate * 5)
        val analysis = AutomixCueAnalyzer.analyzeFullTrackPcm(silence, sampleRate, 1)
        assertEquals(AutomixIntroProfile.SILENT_OR_UNKNOWN, analysis.introProfile)
        assertEquals(AutomixOutroProfile.SILENT_OR_UNKNOWN, analysis.outroProfile)
        assertNull(analysis.tempoEstimateBpm)
        assertEquals(0f, analysis.tempoConfidence, 1e-6f)
    }

    @Test
    fun fadeOutIntoAmbientGradualIntro_plansLongSmoothWindowWithBassSwap() {
        // Outgoing: 4s steady body followed by 8s smooth exponential fade-out into 1s silence
        val outroPcm = synthSegment(durationMs = 13_000L) { tSec ->
            val amp = when {
                tSec < 4.0 -> 0.45
                tSec < 12.0 -> 0.45 * exp(-0.55 * (tSec - 4.0))
                else -> 0.0
            }
            (amp * sin(2.0 * PI * 220.0 * tSec)).toFloat()
        }
        val outgoing = AutomixCueAnalyzer.analyzeOutroPcm(
            interleavedFloatPcm = outroPcm,
            sampleRateHz = sampleRate,
            channelCount = 1,
            windowStartOffsetMs = 187_000L,
        )
        assertEquals(AutomixOutroProfile.FADE_OUT, outgoing.outroProfile)
        assertNotNull(outgoing.tailDecayStartMs)
        assertNotNull(outgoing.tailSilenceStartMs)
        assertTrue(outgoing.tailSilenceStartMs!! - outgoing.tailDecayStartMs!! >= 4_000L)

        // Incoming: gradual ambient swell from quiet (-36 dB) to full (-7 dB) over 5 seconds
        val introPcm = synthSegment(durationMs = 10_000L) { tSec ->
            val ramp = (tSec / 5.0).coerceIn(0.0, 1.0)
            val amp = 0.015 + 0.42 * (ramp * ramp)
            (amp * sin(2.0 * PI * 196.0 * tSec)).toFloat()
        }
        val incoming = AutomixCueAnalyzer.analyzeIntroPcm(
            interleavedFloatPcm = introPcm,
            sampleRateHz = sampleRate,
            channelCount = 1,
        )
        assertEquals(AutomixIntroProfile.AMBIENT_GRADUAL, incoming.introProfile)

        val plan = AutomixTransitionPlanner.planTransition(
            outgoing = outgoing,
            incoming = incoming,
            currentTrackDurationMs = 200_000L,
            nextTrackDurationMs = 210_000L,
        )
        assertTrue(
            "Expected long overlap 6s–10s for fade-out × ambient intro, got ${plan.overlapDurationMs}ms",
            plan.overlapDurationMs in 6_000L..10_000L,
        )
        assertTrue(
            "Expected S_CURVE or EQUAL_POWER for smooth blend, got ${plan.gainCurve}",
            plan.gainCurve == AutomixGainCurve.S_CURVE || plan.gainCurve == AutomixGainCurve.EQUAL_POWER,
        )
        assertTrue("Long overlaps >= 3s must enable transient bass-swap", plan.bassSwap.enabled)
        assertEquals(130.0, plan.bassSwap.cutoffHz, 1e-3)
    }

    @Test
    fun coldEndIntoDropVocalIntro_plansTightShortTransitionWithoutBassSwap() {
        // Outgoing: full energy right up to 8.0s, then immediate hard cut to silence
        val outroPcm = synthSegment(durationMs = 10_000L) { tSec ->
            if (tSec < 8.0) 0.50f * sin(2.0 * PI * 320.0 * tSec).toFloat() else 0f
        }
        val outgoing = AutomixCueAnalyzer.analyzeOutroPcm(
            interleavedFloatPcm = outroPcm,
            sampleRateHz = sampleRate,
            channelCount = 1,
            windowStartOffsetMs = 170_000L,
        )
        assertEquals(AutomixOutroProfile.COLD_END, outgoing.outroProfile)

        // Incoming: immediate loud drop at t = 0.05s
        val introPcm = synthSegment(durationMs = 8_000L) { tSec ->
            if (tSec >= 0.05) 0.55f * sin(2.0 * PI * 520.0 * tSec).toFloat() else 0f
        }
        val incoming = AutomixCueAnalyzer.analyzeIntroPcm(
            interleavedFloatPcm = introPcm,
            sampleRateHz = sampleRate,
            channelCount = 1,
        )
        assertEquals(AutomixIntroProfile.DROP_OR_VOCAL, incoming.introProfile)

        val plan = AutomixTransitionPlanner.planTransition(
            outgoing = outgoing,
            incoming = incoming,
            currentTrackDurationMs = 180_000L,
            nextTrackDurationMs = 190_000L,
        )
        assertTrue(
            "Expected tight transition 0.5s–1.8s for cold-end × drop intro, got ${plan.overlapDurationMs}ms",
            plan.overlapDurationMs in 500L..1_800L,
        )
        assertFalse("Short transitions < 3s must not enable bass-swap", plan.bassSwap.enabled)
    }

    @Test
    fun matchingTempoWithinFourPercent_alignsBeatPhaseWithoutSpeedChange() {
        // Outgoing: 120 BPM drum pulse train (0.500s period), beats at 0.0, 0.5, 1.0...
        val outroPcm = synthKickTrain(durationMs = 10_000L, bpm = 120.0, initialOffsetMs = 0L)
        val outgoing = AutomixCueAnalyzer.analyzeOutroPcm(
            interleavedFloatPcm = outroPcm,
            sampleRateHz = sampleRate,
            channelCount = 1,
            windowStartOffsetMs = 170_000L,
        )
        assertNotNull(outgoing.tempoEstimateBpm)
        assertTrue("Expected outgoing BPM ~120, got ${outgoing.tempoEstimateBpm}", abs(outgoing.tempoEstimateBpm!! - 120f) <= 2.5f)
        assertTrue("Expected high tempo confidence, got ${outgoing.tempoConfidence}", outgoing.tempoConfidence >= 0.60f)

        // Incoming: 122 BPM (+1.67%, well within ±4%) with beats offset by +180ms
        val introPcm = synthKickTrain(durationMs = 10_000L, bpm = 122.0, initialOffsetMs = 180L)
        val incoming = AutomixCueAnalyzer.analyzeIntroPcm(
            interleavedFloatPcm = introPcm,
            sampleRateHz = sampleRate,
            channelCount = 1,
        )
        assertNotNull(incoming.tempoEstimateBpm)
        assertTrue("Expected incoming BPM ~122, got ${incoming.tempoEstimateBpm}", abs(incoming.tempoEstimateBpm!! - 122f) <= 2.5f)
        assertTrue("Expected high tempo confidence, got ${incoming.tempoConfidence}", incoming.tempoConfidence >= 0.60f)
        assertNotNull(incoming.headBeatAnchorMs)

        val plan = AutomixTransitionPlanner.planTransition(
            outgoing = outgoing,
            incoming = incoming,
            currentTrackDurationMs = 180_000L,
            nextTrackDurationMs = 200_000L,
        )
        assertTrue("Expected matching <= ±4% BPM tracks to be beat-matched", plan.isBeatMatched)
        assertTrue(
            "Expected beatAlignedOffsetMs bounded within half beat period, got ${plan.beatAlignedOffsetMs}",
            abs(plan.beatAlignedOffsetMs) <= 260L,
        )

        // Non-matching tempo (120 BPM vs 136 BPM -> > 11% diff) must NOT beat-match
        val fastPcm = synthKickTrain(durationMs = 10_000L, bpm = 136.0, initialOffsetMs = 0L)
        val fastIncoming = AutomixCueAnalyzer.analyzeIntroPcm(fastPcm, sampleRate, 1)
        val mismatchedPlan = AutomixTransitionPlanner.planTransition(
            outgoing = outgoing,
            incoming = fastIncoming,
            currentTrackDurationMs = 180_000L,
            nextTrackDurationMs = 200_000L,
        )
        assertFalse("BPM diff > 4% must not trigger beat-matching", mismatchedPlan.isBeatMatched)
    }

    @Test
    fun shortAndBoundaryDurationTracks_staySafeAndNeverExceedBounds() {
        val sampleAnalysis = AutomixCueAnalysis(
            headSilenceEndMs = 5_000L,
            tailDecayStartMs = 1_000L,
            tailSilenceStartMs = 2_000L,
            outroProfile = AutomixOutroProfile.FADE_OUT,
            introProfile = AutomixIntroProfile.AMBIENT_GRADUAL,
        )

        // Very short track (< 4s) -> safe gapless no-op
        val tinyPlan = AutomixTransitionPlanner.planTransition(
            outgoing = sampleAnalysis,
            incoming = sampleAnalysis,
            currentTrackDurationMs = 3_000L,
            nextTrackDurationMs = 180_000L,
        )
        assertTrue(tinyPlan.isGaplessNoOp)

        // Short 10s track with large reported silence -> bounded trim & bounded overlap
        val shortTrackPlan = AutomixTransitionPlanner.planTransition(
            outgoing = sampleAnalysis.copy(tailSilenceStartMs = 9_000L),
            incoming = sampleAnalysis.copy(headSilenceEndMs = 8_000L),
            currentTrackDurationMs = 10_000L,
            nextTrackDurationMs = 10_000L,
        )
        assertTrue(shortTrackPlan.secondaryStartPositionMs <= 3_333L)
        assertTrue(shortTrackPlan.overlapDurationMs <= 3_500L)
        assertTrue(shortTrackPlan.cutOutRemainingMs < 10_000L)

        // Zero / unknown duration -> gapless no-op
        assertTrue(
            AutomixTransitionPlanner.planTransition(
                outgoing = sampleAnalysis,
                incoming = sampleAnalysis,
                currentTrackDurationMs = 0L,
                nextTrackDurationMs = 180_000L,
            ).isGaplessNoOp,
        )
    }

    @Test
    fun gainCurvesAndBassSwapPlan_areSmoothMonotonicAndConstantPower() {
        for (curve in AutomixGainCurve.entries) {
            assertEquals(0f, AutomixGainCurves.fadeInGain(curve, 0f), 1e-6f)
            assertEquals(1f, AutomixGainCurves.fadeInGain(curve, 1f), 1e-6f)
            assertEquals(1f, AutomixGainCurves.fadeOutGain(curve, 0f), 1e-6f)
            assertEquals(0f, AutomixGainCurves.fadeOutGain(curve, 1f), 1e-6f)

            var prevIn = -1f
            var prevOut = 2f
            for (step in 0..20) {
                val p = step / 20f
                val gIn = AutomixGainCurves.fadeInGain(curve, p)
                val gOut = AutomixGainCurves.fadeOutGain(curve, p)
                assertTrue(gIn >= prevIn - 1e-6f)
                assertTrue(gOut <= prevOut + 1e-6f)
                if (curve == AutomixGainCurve.EQUAL_POWER || curve == AutomixGainCurve.S_CURVE) {
                    assertEquals(1f, gIn * gIn + gOut * gOut, 1e-4f)
                }
                prevIn = gIn
                prevOut = gOut
            }
        }

        val bassSwap = AutomixBassSwapPlan(enabled = true, cutoffHz = 130.0, maxCutDb = -14.0)
        val (p0, s0) = bassSwap.gainsAt(0f)
        val (pMid, sMid) = bassSwap.gainsAt(0.5f)
        val (p1, s1) = bassSwap.gainsAt(1f)
        assertEquals(0.0, p0, 1e-6)
        assertEquals(-14.0, s0, 1e-6)
        assertEquals(-7.0, pMid, 1e-4)
        assertEquals(-7.0, sMid, 1e-4)
        assertEquals(-14.0, p1, 1e-6)
        assertEquals(0.0, s1, 1e-6)
    }

    private fun synthSegment(durationMs: Long, sampleAtSec: (Double) -> Float): FloatArray {
        val totalSamples = ((sampleRate * durationMs) / 1_000L).toInt()
        return FloatArray(totalSamples) { i -> sampleAtSec(i.toDouble() / sampleRate) }
    }

    private fun synthKickTrain(durationMs: Long, bpm: Double, initialOffsetMs: Long): FloatArray {
        val periodSec = 60.0 / bpm
        val offsetSec = initialOffsetMs / 1_000.0
        return synthSegment(durationMs) { tSec ->
            if (tSec < offsetSec) return@synthSegment 0f
            val local = (tSec - offsetSec) % periodSec
            val kickEnv = exp(-local * 28.0)
            val carrier = sin(2.0 * PI * (60.0 + 140.0 * exp(-local * 40.0)) * local)
            val hat = 0.12 * exp(-local * 60.0) * sin(2.0 * PI * 2_400.0 * local)
            (0.65 * kickEnv * carrier + hat).toFloat()
        }
    }
}
