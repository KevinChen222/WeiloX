package com.amplayer.navidrome.core.lyrics.physics

import com.amplayer.navidrome.core.lyrics.share.updateContiguousSelection
import com.amplayer.navidrome.core.lyrics.ui.KARAOKE_FRAME_INTERVAL_NANOS
import com.amplayer.navidrome.core.model.LyricLine
import com.amplayer.navidrome.core.model.LyricWord
import com.amplayer.navidrome.core.model.VoiceAgent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsPhysicsMathTest {

    @Test
    fun springWavePlacementAndStaggerDelayMatchCalibratedFit() {
        assertEquals(0.90f, LyricsPhysicsMath.SPRING_PLACEMENT_DAMPING_RATIO, 0.0001f)
        assertEquals(165f, LyricsPhysicsMath.SPRING_PLACEMENT_BASE_STIFFNESS, 0.0001f)
        assertEquals(165f, LyricsPhysicsMath.springStiffnessForDistance(0), 0.0001f)
        assertEquals(165f, LyricsPhysicsMath.springStiffnessForDistance(1), 0.0001f)
        assertEquals(165f, LyricsPhysicsMath.springStiffnessForDistance(-1), 0.0001f)
        assertEquals(165f, LyricsPhysicsMath.springStiffnessForDistance(5), 0.0001f)

        // Exact +50ms per-row top-to-bottom wave delay on auto-advance (capped at 8 steps = 400ms)
        assertEquals(0L, LyricsPhysicsMath.waveCascadeDelayMs(signedDistance = -3, isAutoAdvance = true))
        assertEquals(0L, LyricsPhysicsMath.waveCascadeDelayMs(signedDistance = -1, isAutoAdvance = true))
        assertEquals(50L, LyricsPhysicsMath.waveCascadeDelayMs(signedDistance = 0, isAutoAdvance = true))
        assertEquals(100L, LyricsPhysicsMath.waveCascadeDelayMs(signedDistance = 1, isAutoAdvance = true))
        assertEquals(150L, LyricsPhysicsMath.waveCascadeDelayMs(signedDistance = 2, isAutoAdvance = true))
        assertEquals(200L, LyricsPhysicsMath.waveCascadeDelayMs(signedDistance = 3, isAutoAdvance = true))
        assertEquals(400L, LyricsPhysicsMath.waveCascadeDelayMs(signedDistance = 7, isAutoAdvance = true))
        assertEquals(400L, LyricsPhysicsMath.waveCascadeDelayMs(signedDistance = 15, isAutoAdvance = true))

        // Immediately bypassed on manual drag / snap / backward jump
        assertEquals(0L, LyricsPhysicsMath.waveCascadeDelayMs(signedDistance = 0, isAutoAdvance = false))
        assertEquals(0L, LyricsPhysicsMath.waveCascadeDelayMs(signedDistance = 3, isAutoAdvance = false))
    }

    @Test
    fun blurRadiusAndHalfPixelQuantizationCoverExpandedPool() {
        assertEquals(48, LyricsPhysicsMath.MAX_CACHED_BLUR_PX)
        assertEquals(0f, LyricsPhysicsMath.blurRadiusPxForDistance(0), 0.0001f)
        assertEquals(3f, LyricsPhysicsMath.blurRadiusPxForDistance(1), 0.0001f)
        assertEquals(6f, LyricsPhysicsMath.blurRadiusPxForDistance(-2), 0.0001f)
        assertEquals(9f, LyricsPhysicsMath.blurRadiusPxForDistance(3), 0.0001f)
        assertEquals(12f, LyricsPhysicsMath.blurRadiusPxForDistance(4), 0.0001f)
        assertEquals(15f, LyricsPhysicsMath.blurRadiusPxForDistance(5), 0.0001f)
        assertEquals(15f, LyricsPhysicsMath.blurRadiusPxForDistance(12), 0.0001f)

        assertEquals(0f, LyricsPhysicsMath.quantizeBlurRadiusPx(0f), 0.0001f)
        assertEquals(0f, LyricsPhysicsMath.quantizeBlurRadiusPx(0.1f), 0.0001f)
        assertEquals(0.5f, LyricsPhysicsMath.quantizeBlurRadiusPx(0.3f), 0.0001f)
        assertEquals(3.0f, LyricsPhysicsMath.quantizeBlurRadiusPx(2.8f), 0.0001f)
        assertEquals(3.0f, LyricsPhysicsMath.quantizeBlurRadiusPx(3.2f), 0.0001f)
        assertEquals(3.5f, LyricsPhysicsMath.quantizeBlurRadiusPx(3.4f), 0.0001f)
        assertEquals(-1, LyricsPhysicsMath.blurCacheStepIndex(0f))
        assertEquals(0, LyricsPhysicsMath.blurCacheStepIndex(0.5f))
        assertEquals(5, LyricsPhysicsMath.blurCacheStepIndex(3.0f))
        assertEquals(79, LyricsPhysicsMath.blurCacheStepIndex(40.0f))
        assertEquals(95, LyricsPhysicsMath.blurCacheStepIndex(48.0f))
    }

    @Test
    fun dpDepthBlurLadderPlusAlphaAndAsymmetricTimingMatchCalibration() {
        // Calibrated dp blur ladder
        assertEquals(9.5f, LyricsPhysicsMath.blurRadiusDpForSignedDistance(-3), 0.0001f)
        assertEquals(7.5f, LyricsPhysicsMath.blurRadiusDpForSignedDistance(-2), 0.0001f)
        assertEquals(4.8f, LyricsPhysicsMath.blurRadiusDpForSignedDistance(-1), 0.0001f)
        assertEquals(0.0f, LyricsPhysicsMath.blurRadiusDpForSignedDistance(0), 0.0001f)
        assertEquals(2.8f, LyricsPhysicsMath.blurRadiusDpForSignedDistance(1), 0.0001f)
        assertEquals(4.2f, LyricsPhysicsMath.blurRadiusDpForSignedDistance(2), 0.0001f)
        assertEquals(6.0f, LyricsPhysicsMath.blurRadiusDpForSignedDistance(3), 0.0001f)
        assertEquals(8.0f, LyricsPhysicsMath.blurRadiusDpForSignedDistance(4), 0.0001f)
        assertEquals(10.0f, LyricsPhysicsMath.blurRadiusDpForSignedDistance(5), 0.0001f)
        assertEquals(10.0f, LyricsPhysicsMath.blurRadiusDpForSignedDistance(9), 0.0001f)

        // Density conversion stays inside 48px cached pool even at 4x density for 10dp
        assertEquals(30.0f, LyricsPhysicsMath.blurRadiusPxForSignedDistance(5, density = 3f), 0.001f)
        assertEquals(40.0f, LyricsPhysicsMath.blurRadiusPxForSignedDistance(5, density = 4f), 0.001f)
        assertTrue(LyricsPhysicsMath.blurRadiusPxForSignedDistance(5, density = 4f) <= LyricsPhysicsMath.MAX_CACHED_BLUR_PX)

        // Calibrated BlendMode.Plus effective alpha ladder (including quiet-gap hollow invariant)
        assertEquals(1.0f, LyricsPhysicsMath.targetDistanceAlpha(isFocused = true, isBrowsing = false, signedDistance = 0), 0.0001f)
        assertEquals(0.22f, LyricsPhysicsMath.targetDistanceAlpha(isFocused = false, isBrowsing = false, signedDistance = 0), 0.0001f)
        assertEquals(0.42f, LyricsPhysicsMath.targetDistanceAlpha(isFocused = false, isBrowsing = true, signedDistance = 4), 0.0001f)
        assertEquals(0.07f, LyricsPhysicsMath.targetDistanceAlpha(isFocused = false, isBrowsing = false, signedDistance = -3), 0.0001f)
        assertEquals(0.07f, LyricsPhysicsMath.targetDistanceAlpha(isFocused = false, isBrowsing = false, signedDistance = -2), 0.0001f)
        assertEquals(0.13f, LyricsPhysicsMath.targetDistanceAlpha(isFocused = false, isBrowsing = false, signedDistance = -1), 0.0001f)
        assertEquals(0.18f, LyricsPhysicsMath.targetDistanceAlpha(isFocused = false, isBrowsing = false, signedDistance = 1), 0.0001f)
        assertEquals(0.14f, LyricsPhysicsMath.targetDistanceAlpha(isFocused = false, isBrowsing = false, signedDistance = 2), 0.0001f)
        assertEquals(0.11f, LyricsPhysicsMath.targetDistanceAlpha(isFocused = false, isBrowsing = false, signedDistance = 3), 0.0001f)
        assertEquals(0.09f, LyricsPhysicsMath.targetDistanceAlpha(isFocused = false, isBrowsing = false, signedDistance = 4), 0.0001f)
        assertEquals(0.07f, LyricsPhysicsMath.targetDistanceAlpha(isFocused = false, isBrowsing = false, signedDistance = 5), 0.0001f)

        // Focus-slot rows (including quiet-gap waiting row at signedDistance == 0) target 0px blur
        // so unblur transitions smoothly on focus arrival before highlighting begins; rows below stay blurred.
        assertEquals(0f, LyricsPhysicsMath.targetBlurRadiusPx(isSynced = true, isFocused = true, clearBlurImmediately = false, signedDistance = 0, density = 3f), 0.001f)
        assertEquals(0f, LyricsPhysicsMath.targetBlurRadiusPx(isSynced = true, isFocused = false, clearBlurImmediately = false, signedDistance = 0, density = 3f), 0.001f)
        assertEquals(8.4f, LyricsPhysicsMath.targetBlurRadiusPx(isSynced = true, isFocused = false, clearBlurImmediately = false, signedDistance = 1, density = 3f), 0.001f)
        assertEquals(0f, LyricsPhysicsMath.targetBlurRadiusPx(isSynced = true, isFocused = false, clearBlurImmediately = true, signedDistance = 2, density = 3f), 0.001f)

        // Asymmetric blur transition timing: immediate snap on drag, 320ms smooth sharpen on focus arrival, 150ms exit
        assertEquals(0, LyricsPhysicsMath.blurTransitionDurationMs(wasFocused = false, isFocused = false, isBrowsing = true, signedDistance = 2))
        assertEquals(320, LyricsPhysicsMath.blurTransitionDurationMs(wasFocused = false, isFocused = true, isBrowsing = false, signedDistance = 0))
        assertEquals(320, LyricsPhysicsMath.blurTransitionDurationMs(wasFocused = false, isFocused = false, isBrowsing = false, signedDistance = 0))
        assertEquals(150, LyricsPhysicsMath.blurTransitionDurationMs(wasFocused = true, isFocused = false, isBrowsing = false, signedDistance = -1))
        assertEquals(260, LyricsPhysicsMath.blurTransitionDurationMs(wasFocused = false, isFocused = false, isBrowsing = false, signedDistance = 2))
    }

    @Test
    fun luminanceTargetsAndScaleCurvesAreCalibrated() {
        assertEquals(1.0f, LyricsPhysicsMath.targetLuminance(isFocused = true, isBrowsing = false), 0.0001f)
        assertEquals(1.0f, LyricsPhysicsMath.targetLuminance(isFocused = true, isBrowsing = true), 0.0001f)
        assertEquals(0.20f, LyricsPhysicsMath.targetLuminance(isFocused = false, isBrowsing = false), 0.0001f)
        assertEquals(0.42f, LyricsPhysicsMath.targetLuminance(isFocused = false, isBrowsing = true), 0.0001f)

        assertEquals(0, LyricsPhysicsMath.luminanceStepIndex(0.20f))
        assertEquals(LyricsPhysicsMath.LUMINANCE_STEPS, LyricsPhysicsMath.luminanceStepIndex(1.0f))
        val browsingStep = LyricsPhysicsMath.luminanceStepIndex(0.42f)
        assertEquals(0.42f, LyricsPhysicsMath.luminanceGainForStep(browsingStep), 0.01f)
        assertEquals(0.20f, LyricsPhysicsMath.luminanceGainForStep(0), 0.0001f)
        assertEquals(1.0f, LyricsPhysicsMath.luminanceGainForStep(LyricsPhysicsMath.LUMINANCE_STEPS), 0.0001f)

        assertEquals(1.0f, LyricsPhysicsMath.targetLineScale(isFocused = true), 0.0001f)
        assertEquals(0.975f, LyricsPhysicsMath.targetLineScale(isFocused = false), 0.0001f)
        // Focus scale transitions are physics springs (slightly underdamped in, critically damped out)
        assertEquals(0.86f, LyricsPhysicsMath.FOCUS_IN_SCALE_DAMPING_RATIO, 0.0001f)
        assertEquals(340f, LyricsPhysicsMath.FOCUS_IN_SCALE_STIFFNESS, 0.0001f)
        assertEquals(1.0f, LyricsPhysicsMath.FOCUS_OUT_SCALE_DAMPING_RATIO, 0.0001f)
        assertTrue(
            LyricsPhysicsMath.FOCUS_OUT_SCALE_STIFFNESS > LyricsPhysicsMath.FOCUS_IN_SCALE_STIFFNESS,
        )
        assertEquals(5_000L, LyricsPhysicsMath.MANUAL_SCROLL_RESUME_DELAY_MS)
        assertEquals(500L, LyricsPhysicsMath.LYRICS_BLUR_POOL_CLEANUP_DELAY_MS)
    }

    @Test
    fun resolveFocusStateSupportsOverlappingDuetInterludesAndQuietGaps() {
        val lines = listOf(
            LyricLine(startTimeMs = 0L, endTimeMs = 5_000L, text = ""), // interlude
            LyricLine(startTimeMs = 5_000L, endTimeMs = 10_000L, text = "Lead line", voiceAgent = VoiceAgent.PRIMARY),
            LyricLine(startTimeMs = 8_000L, endTimeMs = 13_000L, text = "Duet reply", voiceAgent = VoiceAgent.SECONDARY),
            LyricLine(startTimeMs = 16_000L, endTimeMs = 20_000L, text = "After gap", voiceAgent = VoiceAgent.PRIMARY),
        )

        val introFocus = LyricsPhysicsMath.resolveFocusState(lines, positionMs = 2_000L)
        assertEquals(0, introFocus.firstIndex)
        assertEquals(listOf(0), introFocus.allIndices)

        val duetFocus = LyricsPhysicsMath.resolveFocusState(lines, positionMs = 9_000L)
        assertEquals(1, duetFocus.firstIndex)
        assertEquals(listOf(1, 2), duetFocus.allIndices)
        assertEquals(1, LyricsPhysicsMath.distanceFromFocus(0, duetFocus))
        assertEquals(0, LyricsPhysicsMath.distanceFromFocus(1, duetFocus))
        assertEquals(0, LyricsPhysicsMath.distanceFromFocus(2, duetFocus))
        assertEquals(1, LyricsPhysicsMath.distanceFromFocus(3, duetFocus))

        val gapFocus = LyricsPhysicsMath.resolveFocusState(lines, positionMs = 14_500L)
        assertEquals(3, gapFocus.firstIndex)
        assertTrue(gapFocus.allIndices.isEmpty())
        assertEquals(0, LyricsPhysicsMath.distanceFromFocus(3, gapFocus))
        assertEquals(2, LyricsPhysicsMath.distanceFromFocus(1, gapFocus))
    }

    @Test
    fun karaokeHighlightLiftIsDisabledAnd120HzSweepParametersAreCalibrated() {
        assertEquals(8_333_333L, KARAOKE_FRAME_INTERVAL_NANOS)
        assertEquals(0.28f, LyricsPhysicsMath.KARAOKE_INACTIVE_ALPHA, 0.0001f)
        assertTrue(LyricsPhysicsMath.KARAOKE_SWEEP_FEATHER_DP in 16f..18f)
        assertEquals(0.18f, LyricsPhysicsMath.BG_VOCAL_UNSUNG_ALPHA, 0.0001f)
        assertEquals(0.56f, LyricsPhysicsMath.BG_VOCAL_SUNG_ALPHA, 0.0001f)
        assertEquals(260, LyricsPhysicsMath.BG_VOCAL_EXPAND_DURATION_MS)
        assertEquals(200, LyricsPhysicsMath.BG_VOCAL_COLLAPSE_DURATION_MS)

        // Highlight upward lift is disabled (0 across all progress phases and lift scales)
        assertEquals(0f, LyricsPhysicsMath.SYLLABLE_LIFT_DP, 0.0001f)
        assertEquals(0f, LyricsPhysicsMath.SYLLABLE_LIFT_PX, 0.0001f)
        for (progress in floatArrayOf(-0.2f, 0f, 0.1f, 0.25f, 0.5f, 0.75f, 0.9f, 1.0f, 2.5f)) {
            assertEquals(0f, LyricsPhysicsMath.karaokeLiftOffsetDp(progress), 0.0001f)
            assertEquals(0f, LyricsPhysicsMath.karaokeLiftOffsetDp(progress, liftScale = 0.7f), 0.0001f)
            assertEquals(0f, LyricsPhysicsMath.karaokeLiftOffsetPx(progress), 0.0001f)
        }

        // Lift rise duration helper remains clamped to natural perceptual bounds
        assertEquals(LyricsPhysicsMath.SYLLABLE_LIFT_MIN_DURATION_MS, LyricsPhysicsMath.karaokeLiftDurationMs(80L))
        assertEquals(420L, LyricsPhysicsMath.karaokeLiftDurationMs(420L))
        assertEquals(LyricsPhysicsMath.SYLLABLE_LIFT_MAX_DURATION_MS, LyricsPhysicsMath.karaokeLiftDurationMs(1_200L))

        // Normal fast syllables render razor-sharp without fuzzy shadow halo
        assertEquals(0f, LyricsPhysicsMath.activeSyllableGlowBlurDp(0f), 0.0001f)
        assertEquals(0f, LyricsPhysicsMath.activeSyllableGlowAlpha(1f), 0.0001f)
        assertEquals(0f, LyricsPhysicsMath.activeSyllableGlowBlurDp(0.5f), 0.001f)
        assertEquals(0f, LyricsPhysicsMath.activeSyllableGlowAlpha(0.5f), 0.001f)

        // Snap scroll policy
        assertFalse(LyricsPhysicsMath.shouldSnapScroll(fromIndex = 2, toIndex = 4, visibleLineCount = 4))
        assertFalse(LyricsPhysicsMath.shouldSnapScroll(fromIndex = 2, toIndex = 7, visibleLineCount = 4))
        assertTrue(LyricsPhysicsMath.shouldSnapScroll(fromIndex = 2, toIndex = 8, visibleLineCount = 4))
    }

    @Test
    fun cascadeDelayFollowsClamped50msPerStepFormula() {
        assertEquals(0L, LyricsPhysicsMath.cascadeDelayMs(rowIndex = 5, activeIndex = 5))
        assertEquals(50L, LyricsPhysicsMath.cascadeDelayMs(rowIndex = 6, activeIndex = 5))
        assertEquals(150L, LyricsPhysicsMath.cascadeDelayMs(rowIndex = 2, activeIndex = 5))
        assertEquals(400L, LyricsPhysicsMath.cascadeDelayMs(rowIndex = 13, activeIndex = 5))
        assertEquals(400L, LyricsPhysicsMath.cascadeDelayMs(rowIndex = 30, activeIndex = 5))
    }

    @Test
    fun wordSweepAndRestrainedLongSyllableGlowBehaveAccuratelyWithoutFloat() {
        assertEquals(0f, LyricsPhysicsMath.wordSweepProgress(900L, 1_000L, 2_000L), 0.0001f)
        assertEquals(0.5f, LyricsPhysicsMath.wordSweepProgress(1_500L, 1_000L, 2_000L), 0.0001f)
        assertEquals(1f, LyricsPhysicsMath.wordSweepProgress(2_500L, 1_000L, 2_000L), 0.0001f)

        val shortWord = LyricWord("hi", 1_000L, 1_450L)
        val longWord = LyricWord("forever", 1_000L, 1_800L)
        val longPunct = LyricWord("...", 1_000L, 2_000L)
        assertFalse(LyricsPhysicsMath.isLongSyllable(shortWord))
        assertTrue(LyricsPhysicsMath.isLongSyllable(longWord))
        assertFalse(LyricsPhysicsMath.isLongSyllable(longPunct))

        assertEquals(0f, LyricsPhysicsMath.longSyllableEnvelope(0f), 0.0001f)
        assertEquals(0f, LyricsPhysicsMath.longSyllableEnvelope(1f), 0.0001f)
        val midEnvelope = LyricsPhysicsMath.longSyllableEnvelope(0.45f)
        assertTrue("Envelope should peak near 1.0, was $midEnvelope", midEnvelope > 0.95f)

        // Float and scale pop are disabled across all progress phases
        for (progress in floatArrayOf(0f, 0.2f, 0.45f, 0.7f, 1.0f)) {
            assertEquals(0f, LyricsPhysicsMath.longSyllableFloatOffsetDp(progress), 0.0001f)
            assertEquals(1f, LyricsPhysicsMath.longSyllableScale(progress), 0.0001f)
        }

        // Long-syllable optical bloom is conservatively restrained and smooth
        val glowBlurDp = LyricsPhysicsMath.longSyllableGlowBlurDp(0.45f)
        val glowAlpha = LyricsPhysicsMath.longSyllableGlowAlpha(0.45f)
        assertTrue("Expected restrained sustain bloom blur in 5.5..6.2dp, was $glowBlurDp", glowBlurDp in 5.5f..6.2f)
        assertTrue("Expected conservative sustain bloom alpha in 0.08..0.12, was $glowAlpha", glowAlpha in 0.08f..0.12f)
        assertEquals(0f, LyricsPhysicsMath.longSyllableGlowAlpha(0f), 0.0001f)
        assertEquals(0f, LyricsPhysicsMath.longSyllableGlowAlpha(1f), 0.0001f)
    }

    @Test
    fun focusArrivalUnblursSmoothlyBeforeHighlightBeginsWithoutAbruptDrop() {
        val lines = listOf(
            LyricLine(startTimeMs = 1_000L, endTimeMs = 4_200L, text = "First line"),
            LyricLine(startTimeMs = 5_000L, endTimeMs = 8_500L, text = "Second line"),
            LyricLine(startTimeMs = 9_000L, endTimeMs = 12_000L, text = "Third line"),
        )
        val density = 3f

        // 1. While Line 0 is active (3500ms), Line 1 sits below at d = +1 with 2.8dp blur.
        val duringLine0 = LyricsPhysicsMath.resolveFocusState(lines, positionMs = 3_500L)
        assertEquals(0, duringLine0.firstIndex)
        assertEquals(1, LyricsPhysicsMath.signedDistanceFromFocus(1, duringLine0))
        assertEquals(
            8.4f,
            LyricsPhysicsMath.targetBlurRadiusPx(
                isSynced = true,
                isFocused = 1 in duringLine0.allIndices,
                clearBlurImmediately = false,
                signedDistance = 1,
                density = density,
            ),
            0.001f,
        )

        // 2. When Line 0 ends (4200ms -> quiet gap), Line 1 moves up to the focus slot (d = 0, !isFocused).
        //    Its target blur immediately transitions to 0px over 320ms (never holding lower-row blur until 5000ms),
        //    while staying hollow (GAP_WAITING_LINE_ALPHA) until vocals begin.
        val duringGap = LyricsPhysicsMath.resolveFocusState(lines, positionMs = 4_500L)
        assertEquals(1, duringGap.firstIndex)
        assertTrue(duringGap.allIndices.isEmpty())
        assertEquals(0, LyricsPhysicsMath.signedDistanceFromFocus(1, duringGap))
        assertEquals(
            0f,
            LyricsPhysicsMath.targetBlurRadiusPx(
                isSynced = true,
                isFocused = false,
                clearBlurImmediately = false,
                signedDistance = 0,
                density = density,
            ),
            0.001f,
        )
        assertEquals(
            LyricsPhysicsMath.BLUR_SHARPEN_DURATION_MS,
            LyricsPhysicsMath.blurTransitionDurationMs(
                wasFocused = false,
                isFocused = false,
                isBrowsing = false,
                signedDistance = 0,
            ),
        )
        assertTrue(LyricsPhysicsMath.BLUR_SHARPEN_DURATION_MS >= 300)
        assertEquals(
            LyricsPhysicsMath.GAP_WAITING_LINE_ALPHA,
            LyricsPhysicsMath.targetDistanceAlpha(isFocused = false, isBrowsing = false, signedDistance = 0),
            0.0001f,
        )
        // Surrounding lines still keep proper depth blur during the gap.
        assertEquals(
            14.4f,
            LyricsPhysicsMath.targetBlurRadiusPx(
                isSynced = true,
                isFocused = false,
                clearBlurImmediately = false,
                signedDistance = LyricsPhysicsMath.signedDistanceFromFocus(0, duringGap),
                density = density,
            ),
            0.001f,
        )
        assertEquals(
            8.4f,
            LyricsPhysicsMath.targetBlurRadiusPx(
                isSynced = true,
                isFocused = false,
                clearBlurImmediately = false,
                signedDistance = LyricsPhysicsMath.signedDistanceFromFocus(2, duringGap),
                density = density,
            ),
            0.001f,
        )

        // 3. When Line 1 vocals start (5000ms), target blur stays 0px (no abrupt blur jump on highlight start).
        val duringLine1 = LyricsPhysicsMath.resolveFocusState(lines, positionMs = 5_000L)
        assertEquals(1, duringLine1.firstIndex)
        assertEquals(listOf(1), duringLine1.allIndices)
        assertEquals(
            0f,
            LyricsPhysicsMath.targetBlurRadiusPx(
                isSynced = true,
                isFocused = true,
                clearBlurImmediately = false,
                signedDistance = 0,
                density = density,
            ),
            0.001f,
        )
    }

    @Test
    fun interludeDotsProgressivelyFillBreatheAndPopBeforeVocalExit() {
        val early = LyricsPhysicsMath.interludeState(
            positionMs = 1_000L,
            startTimeMs = 0L,
            endTimeMs = 6_000L,
            animationsEnabled = true,
        )
        assertTrue(early.alpha0 > 0.55f)
        assertEquals(LyricsPhysicsMath.INTERLUDE_DOT_MIN_ALPHA, early.alpha1, 0.001f)
        assertEquals(LyricsPhysicsMath.INTERLUDE_DOT_MIN_ALPHA, early.alpha2, 0.001f)
        assertEquals(1f, early.containerScale, 0.001f)

        val staticState = LyricsPhysicsMath.interludeState(
            positionMs = 3_000L,
            startTimeMs = 0L,
            endTimeMs = 6_000L,
            animationsEnabled = false,
        )
        assertEquals(1f, staticState.scale0, 0.001f)
        assertEquals(1f, staticState.scale1, 0.001f)
        assertEquals(1f, staticState.scale2, 0.001f)

        val preExitPop = LyricsPhysicsMath.interludeState(
            positionMs = 5_700L,
            startTimeMs = 0L,
            endTimeMs = 6_000L,
            animationsEnabled = true,
        )
        assertTrue("Expected pop scale > 1.05, got ${preExitPop.containerScale}", preExitPop.containerScale > 1.05f)

        val nearEnd = LyricsPhysicsMath.interludeState(
            positionMs = 5_970L,
            startTimeMs = 0L,
            endTimeMs = 6_000L,
            animationsEnabled = true,
        )
        assertTrue("Expected collapsed scale < 0.3, got ${nearEnd.containerScale}", nearEnd.containerScale < 0.3f)
        assertTrue("Expected collapsed alpha < 0.3, got ${nearEnd.containerAlpha}", nearEnd.containerAlpha < 0.3f)
    }

    @Test
    fun contiguousShareSelectionRespectsMaxSixLines() {
        assertEquals(2 to 3, updateContiguousSelection(2, 2, 3, maxLines = 6))
        assertEquals(1 to 3, updateContiguousSelection(2, 3, 1, maxLines = 6))
        assertEquals(6 to 6, updateContiguousSelection(0, 5, 6, maxLines = 6))
        assertEquals(1 to 2, updateContiguousSelection(1, 3, 3, maxLines = 6))
    }

    @Test
    fun resolveBottomControlsFadeAndFullscreenEdgeDissolveAreSmooth() {
        // Controls visible with toolbarClearancePx = 0f (relocated LyricsControlsSheet)
        val visible = LyricsPhysicsMath.resolveBottomControlsFadeRange(
            rawRange = 768f..1040f,
            viewportHeightPx = 1700f,
            toolbarClearancePx = 0f,
            extraFadeLeadPx = 0f,
        )
        assertEquals(768f, visible.start, 0.5f)
        assertEquals(1040f, visible.endInclusive, 0.5f)

        // Focus mode (controls hidden off bottom): releases cleanly
        val hidden = LyricsPhysicsMath.resolveBottomControlsFadeRange(
            rawRange = 1700f..1700f,
            viewportHeightPx = 1700f,
            toolbarClearancePx = 0f,
            extraFadeLeadPx = 0f,
        )
        assertEquals(1700f, hidden.start, 0.5f)
        assertEquals(1700f, hidden.endInclusive, 0.5f)

        // Bottom edge dissolve expands smoothly from 72dp (controls visible) to 132dp (fullscreen)
        assertEquals(72f, LyricsPhysicsMath.resolveBottomEdgeFadeDp(controlsVisibilityFraction = 1f), 0.001f)
        assertEquals(102f, LyricsPhysicsMath.resolveBottomEdgeFadeDp(controlsVisibilityFraction = 0.5f), 0.001f)
        assertEquals(132f, LyricsPhysicsMath.resolveBottomEdgeFadeDp(controlsVisibilityFraction = 0f), 0.001f)
    }

    @Test
    fun adaptiveSpringStiffnessAndEarlyVisualScrollLeadRespectBoundsAndHollowInvariants() {
        // Tempo-adaptive spring stiffness scales smoothly between 165f (relaxed) and 235f (rapid-fire)
        assertEquals(165f, LyricsPhysicsMath.adaptiveSpringStiffness(null), 0.001f)
        assertEquals(165f, LyricsPhysicsMath.adaptiveSpringStiffness(3_000L), 0.001f)
        assertEquals(165f, LyricsPhysicsMath.adaptiveSpringStiffness(2_500L), 0.001f)
        assertEquals(235f, LyricsPhysicsMath.adaptiveSpringStiffness(300L), 0.001f)
        assertEquals(235f, LyricsPhysicsMath.adaptiveSpringStiffness(150L), 0.001f)
        val mediumStiffness = LyricsPhysicsMath.adaptiveSpringStiffness(1_400L)
        assertEquals(182.5f, mediumStiffness, 0.5f)
        assertTrue(LyricsPhysicsMath.adaptiveSpringStiffness(600L) > mediumStiffness)
        assertTrue(mediumStiffness > LyricsPhysicsMath.adaptiveSpringStiffness(2_000L))

        val lines = listOf(
            LyricLine(startTimeMs = 0L, endTimeMs = 2_000L, text = ""), // interlude
            LyricLine(startTimeMs = 2_000L, endTimeMs = 5_000L, text = "First line"),
            LyricLine(startTimeMs = 5_200L, endTimeMs = 6_000L, text = "Fast chorus", voiceAgent = VoiceAgent.PRIMARY),
            LyricLine(startTimeMs = 5_800L, endTimeMs = 8_000L, text = "Overlapping duet", voiceAgent = VoiceAgent.SECONDARY),
            LyricLine(startTimeMs = 6_050L, endTimeMs = 9_000L, text = "Next phrase", voiceAgent = VoiceAgent.PRIMARY),
        )

        // lineIntervalBefore skips interlude rows cleanly
        assertEquals(null, LyricsPhysicsMath.lineIntervalBefore(lines, 0))
        assertEquals(null, LyricsPhysicsMath.lineIntervalBefore(lines, 1))
        assertEquals(3_200L, LyricsPhysicsMath.lineIntervalBefore(lines, 2))
        assertEquals(600L, LyricsPhysicsMath.lineIntervalBefore(lines, 3))

        // Early visual scroll lead (~260ms): at 4980ms (220ms before line 2 start 5200ms),
        // focusState remains strictly on line 1 while scrollAnchorIndex leads to line 2 when playing.
        val focusBeforeLine2 = LyricsPhysicsMath.resolveFocusState(lines, positionMs = 4_980L)
        assertEquals(1, focusBeforeLine2.firstIndex)
        assertEquals(listOf(1), focusBeforeLine2.allIndices)
        assertEquals(
            2,
            LyricsPhysicsMath.resolveScrollAnchorIndex(
                lines = lines,
                positionMs = 4_980L,
                isPlaying = true,
                focusState = focusBeforeLine2,
            ),
        )
        // Never leads when paused
        assertEquals(
            1,
            LyricsPhysicsMath.resolveScrollAnchorIndex(
                lines = lines,
                positionMs = 4_980L,
                isPlaying = false,
                focusState = focusBeforeLine2,
            ),
        )
        // Too early (4800ms -> 400ms before 5200ms > 260ms lead): stays on line 1
        assertEquals(
            1,
            LyricsPhysicsMath.resolveScrollAnchorIndex(
                lines = lines,
                positionMs = 4_800L,
                isPlaying = true,
            ),
        )
        // During overlapping duet (5900ms: both lines 2 and 3 active): never skips past active duet
        val duetFocus = LyricsPhysicsMath.resolveFocusState(lines, positionMs = 5_900L)
        assertEquals(listOf(2, 3), duetFocus.allIndices)
        assertEquals(
            2,
            LyricsPhysicsMath.resolveScrollAnchorIndex(
                lines = lines,
                positionMs = 5_900L,
                isPlaying = true,
                focusState = duetFocus,
            ),
        )
    }

    @Test
    fun cappedRenderBlurCurvePreservesProgressionWithin18PxBudget() {
        assertEquals(0f, LyricsPhysicsMath.renderBlurRadiusDpForSignedDistance(0), 0.001f)
        val r1 = LyricsPhysicsMath.renderBlurRadiusDpForSignedDistance(1)
        val r2 = LyricsPhysicsMath.renderBlurRadiusDpForSignedDistance(2)
        val r5 = LyricsPhysicsMath.renderBlurRadiusDpForSignedDistance(5)
        assertTrue(r1 > 0f && r1 < r2 && r2 < r5)

        val d5on4x = LyricsPhysicsMath.targetRenderBlurRadiusPx(
            isSynced = true,
            isFocused = false,
            clearBlurImmediately = false,
            signedDistance = 5,
            density = 4f,
        )
        assertEquals(LyricsPhysicsMath.MAX_RENDER_BLUR_PX, d5on4x, 0.001f)

        assertEquals(0f, LyricsPhysicsMath.quantizeRenderBlurRadiusPx(0.4f), 0.001f)
        assertEquals(1.5f, LyricsPhysicsMath.quantizeRenderBlurRadiusPx(1.2f), 0.001f)
        assertEquals(18f, LyricsPhysicsMath.quantizeRenderBlurRadiusPx(28f), 0.001f)

        // Focus-adjacent rows retain fine 1.5px steps and smooth transitions; far peripheral rows
        // (|signedDistance| >= 3) snap directly on coarser 3.0px steps to avoid multi-row blur churn.
        assertEquals(1.5f, LyricsPhysicsMath.quantizeRenderBlurRadiusPxForDistance(1.2f, signedDistance = 1), 0.001f)
        assertEquals(15f, LyricsPhysicsMath.quantizeRenderBlurRadiusPxForDistance(14.0f, signedDistance = 3), 0.001f)
        assertEquals(
            320,
            LyricsPhysicsMath.effectiveBlurTransitionDurationMs(
                wasFocused = false,
                isFocused = true,
                isBrowsing = false,
                signedDistance = 0,
            ),
        )
        assertEquals(
            260,
            LyricsPhysicsMath.effectiveBlurTransitionDurationMs(
                wasFocused = false,
                isFocused = false,
                isBrowsing = false,
                signedDistance = 2,
            ),
        )
        assertEquals(
            0,
            LyricsPhysicsMath.effectiveBlurTransitionDurationMs(
                wasFocused = false,
                isFocused = false,
                isBrowsing = false,
                signedDistance = 3,
            ),
        )
    }

    @Test
    fun disablingInactiveLineBlurForcesZeroRadiusAcrossAllDistances() {
        val density = 3.5f
        val distances = listOf(-3, -2, -1, 0, 1, 2, 3, 4, 5)
        for (distance in distances) {
            assertEquals(
                "Expected targetBlurRadiusPx == 0f when inactiveLineBlurEnabled=false at d=$distance",
                0f,
                LyricsPhysicsMath.targetBlurRadiusPx(
                    isSynced = true,
                    isFocused = false,
                    clearBlurImmediately = false,
                    signedDistance = distance,
                    density = density,
                    inactiveLineBlurEnabled = false,
                ),
                0.0001f,
            )
            assertEquals(
                "Expected targetRenderBlurRadiusPx == 0f when inactiveLineBlurEnabled=false at d=$distance",
                0f,
                LyricsPhysicsMath.targetRenderBlurRadiusPx(
                    isSynced = true,
                    isFocused = false,
                    clearBlurImmediately = false,
                    signedDistance = distance,
                    density = density,
                    inactiveLineBlurEnabled = false,
                ),
                0.0001f,
            )
            if (distance != 0) {
                assertTrue(
                    "Expected non-zero blur when inactiveLineBlurEnabled=true at d=$distance",
                    LyricsPhysicsMath.targetRenderBlurRadiusPx(
                        isSynced = true,
                        isFocused = false,
                        clearBlurImmediately = false,
                        signedDistance = distance,
                        density = density,
                        inactiveLineBlurEnabled = true,
                    ) > 0f,
                )
            }
        }
    }
}
