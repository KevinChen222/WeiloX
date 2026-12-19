package com.amplayer.navidrome.core.lyrics.physics

import com.amplayer.navidrome.core.model.LyricLine
import com.amplayer.navidrome.core.model.LyricWord
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class LyricsSweepAndClockTest {

    @Test
    fun monotonicGuardSuppressesMicroJitterButAllowsSeeksAndPause() {
        val guard = LyricsMonotonicPositionGuard()
        assertEquals(1_000L, guard.filter(1_000L, isPlaying = true))
        assertEquals(1_016L, guard.filter(1_016L, isPlaying = true))

        // Micro backward jitter (< 120ms) is suppressed so syllable glow/sweep never double-flashes.
        assertEquals(1_016L, guard.filter(1_004L, isPlaying = true))
        assertEquals(1_016L, guard.filter(950L, isPlaying = true))

        // Forward progress resumes seamlessly.
        assertEquals(1_025L, guard.filter(1_025L, isPlaying = true))

        // Intentional backward seek (>= 120ms) snaps immediately.
        assertEquals(500L, guard.filter(500L, isPlaying = true))

        // Pause accepts any position immediately (e.g. scrubber drag while paused).
        assertEquals(490L, guard.filter(490L, isPlaying = false))
    }

    @Test
    fun sanitizeSweepSpansRemovesOverlapsWhilePreservingGaps() {
        val sanitized = LyricsSweepMath.sanitizeSweepSpans(
            listOf(
                1_000L to 1_400L, // overlaps next by 50ms
                1_350L to 1_700L, // followed by a 100ms gap
                1_800L to 1_800L, // zero-duration punctuation token
                1_800L to 2_200L,
            ),
        )
        assertEquals(4, sanitized.size)
        assertEquals(KaraokeSweepSpan(1_000L, 1_350L), sanitized[0])
        assertEquals(KaraokeSweepSpan(1_350L, 1_700L), sanitized[1])
        assertEquals(KaraokeSweepSpan(1_800L, 1_800L), sanitized[2])
        assertEquals(KaraokeSweepSpan(1_800L, 2_200L), sanitized[3])

        for (i in 1 until sanitized.size) {
            assertTrue(sanitized[i].startMs >= sanitized[i - 1].endMs)
            assertTrue(sanitized[i].endMs >= sanitized[i].startMs)
        }
    }

    @Test
    fun rowSweepStateMaintainsExactBoundaryContinuityAndClassifiesWordsLtrAndRtl() {
        val feather = 50f
        // LTR unstarted boundary: fadeEnd == minX (entire row is unsung)
        val ltrStart = LyricsSweepMath.computeRowSweepState(
            minX = 100f,
            maxX = 500f,
            currentPixelX = 100f,
            featherWidthPx = feather,
            isRtl = false,
        )
        assertEquals(0f, ltrStart.progress01, 0.0001f)
        assertEquals(100f, ltrStart.fadeEndX, 0.001f)
        assertEquals(
            KaraokeWordSweepRegion.FULLY_UNSUNG,
            LyricsSweepMath.classifyWordRegion(100f, 180f, ltrStart.fadeStartX, ltrStart.fadeEndX, isRtl = false),
        )

        // LTR mid-sweep: preceding word FULLY_SUNG, active word SWEEPING, trailing word FULLY_UNSUNG
        val ltrMid = LyricsSweepMath.computeRowSweepState(
            minX = 100f,
            maxX = 500f,
            currentPixelX = 300f,
            featherWidthPx = feather,
            isRtl = false,
        )
        assertEquals(0.5f, ltrMid.progress01, 0.0001f)
        assertEquals(300f, ltrMid.fadeCenterX, 0.001f)
        assertEquals(
            KaraokeWordSweepRegion.FULLY_SUNG,
            LyricsSweepMath.classifyWordRegion(100f, 200f, ltrMid.fadeStartX, ltrMid.fadeEndX, isRtl = false),
        )
        assertEquals(
            KaraokeWordSweepRegion.SWEEPING,
            LyricsSweepMath.classifyWordRegion(250f, 350f, ltrMid.fadeStartX, ltrMid.fadeEndX, isRtl = false),
        )
        assertEquals(
            KaraokeWordSweepRegion.FULLY_UNSUNG,
            LyricsSweepMath.classifyWordRegion(400f, 500f, ltrMid.fadeStartX, ltrMid.fadeEndX, isRtl = false),
        )

        // LTR settled boundary: fadeStart == maxX (entire row is sung)
        val ltrEnd = LyricsSweepMath.computeRowSweepState(
            minX = 100f,
            maxX = 500f,
            currentPixelX = 500f,
            featherWidthPx = feather,
            isRtl = false,
        )
        assertEquals(1f, ltrEnd.progress01, 0.0001f)
        assertEquals(500f, ltrEnd.fadeStartX, 0.001f)
        assertEquals(
            KaraokeWordSweepRegion.FULLY_SUNG,
            LyricsSweepMath.classifyWordRegion(420f, 500f, ltrEnd.fadeStartX, ltrEnd.fadeEndX, isRtl = false),
        )

        // RTL boundaries: unstarted at maxX, settled at minX
        val rtlStart = LyricsSweepMath.computeRowSweepState(
            minX = 100f,
            maxX = 500f,
            currentPixelX = 500f,
            featherWidthPx = feather,
            isRtl = true,
        )
        assertEquals(0f, rtlStart.progress01, 0.0001f)
        assertEquals(500f, rtlStart.fadeStartX, 0.001f)
        assertEquals(
            KaraokeWordSweepRegion.FULLY_UNSUNG,
            LyricsSweepMath.classifyWordRegion(420f, 500f, rtlStart.fadeStartX, rtlStart.fadeEndX, isRtl = true),
        )

        val rtlEnd = LyricsSweepMath.computeRowSweepState(
            minX = 100f,
            maxX = 500f,
            currentPixelX = 100f,
            featherWidthPx = feather,
            isRtl = true,
        )
        assertEquals(1f, rtlEnd.progress01, 0.0001f)
        assertEquals(100f, rtlEnd.fadeEndX, 0.001f)
        assertEquals(
            KaraokeWordSweepRegion.FULLY_SUNG,
            LyricsSweepMath.classifyWordRegion(100f, 180f, rtlEnd.fadeStartX, rtlEnd.fadeEndX, isRtl = true),
        )
    }

    @Test
    fun lowPowerFrameGatingSkipsIdleSettledAndBufferingRedraws() {
        // Inactive / paused / stopped / reduced-motion -> never tick
        assertFalse(
            LyricsSweepMath.shouldRedrawKaraokeFrame(
                isActive = false,
                isPlaying = true,
                isStarted = true,
                animationsDisabled = false,
                positionMs = 2_000L,
                lastDrawnPositionMs = 1_900L,
                earliestAnimStartMs = 1_000L,
                latestAnimEndMs = 4_000L,
            ),
        )
        assertFalse(
            LyricsSweepMath.shouldRedrawKaraokeFrame(
                isActive = true,
                isPlaying = false,
                isStarted = true,
                animationsDisabled = false,
                positionMs = 2_000L,
                lastDrawnPositionMs = 1_900L,
                earliestAnimStartMs = 1_000L,
                latestAnimEndMs = 4_000L,
            ),
        )
        // Buffering (position unchanged) -> zero GPU redraws
        assertFalse(
            LyricsSweepMath.shouldRedrawKaraokeFrame(
                isActive = true,
                isPlaying = true,
                isStarted = true,
                animationsDisabled = false,
                positionMs = 2_000L,
                lastDrawnPositionMs = 2_000L,
                earliestAnimStartMs = 1_000L,
                latestAnimEndMs = 4_000L,
            ),
        )
        // Transitioning into settled draws once, then skips all subsequent frames in trailing hold
        assertTrue(
            LyricsSweepMath.shouldRedrawKaraokeFrame(
                isActive = true,
                isPlaying = true,
                isStarted = true,
                animationsDisabled = false,
                positionMs = 4_010L,
                lastDrawnPositionMs = 3_990L,
                earliestAnimStartMs = 1_000L,
                latestAnimEndMs = 4_000L,
            ),
        )
        assertFalse(
            LyricsSweepMath.shouldRedrawKaraokeFrame(
                isActive = true,
                isPlaying = true,
                isStarted = true,
                animationsDisabled = false,
                positionMs = 4_200L,
                lastDrawnPositionMs = 4_010L,
                earliestAnimStartMs = 1_000L,
                latestAnimEndMs = 4_000L,
            ),
        )
        // Seeking back into window immediately resumes drawing
        assertTrue(
            LyricsSweepMath.shouldRedrawKaraokeFrame(
                isActive = true,
                isPlaying = true,
                isStarted = true,
                animationsDisabled = false,
                positionMs = 2_500L,
                lastDrawnPositionMs = 4_200L,
                earliestAnimStartMs = 1_000L,
                latestAnimEndMs = 4_000L,
            ),
        )
    }

    @Test
    fun interludeAdaptiveFramePacingAvoidsBeatAliasingAndSavesPowerAt120Hz() {
        // On 120Hz panel (8.33ms VSync), skip intermediate frame (8.33ms < 14.5ms) and draw on 2nd VSync (16.67ms)
        assertFalse(
            LyricsSweepMath.shouldRedrawInterludeFrame(
                isActive = true,
                isPlaying = true,
                isStarted = true,
                animationsDisabled = false,
                positionMs = 1_008L,
                lastDrawnPositionMs = 1_000L,
                startTimeMs = 0L,
                endTimeMs = 9_000L,
                elapsedSinceLastDrawNanos = 8_333_333L,
                estimatedVsyncPeriodNanos = 8_333_333L,
            ),
        )
        assertTrue(
            LyricsSweepMath.shouldRedrawInterludeFrame(
                isActive = true,
                isPlaying = true,
                isStarted = true,
                animationsDisabled = false,
                positionMs = 1_017L,
                lastDrawnPositionMs = 1_000L,
                startTimeMs = 0L,
                endTimeMs = 9_000L,
                elapsedSinceLastDrawNanos = 16_666_666L,
                estimatedVsyncPeriodNanos = 8_333_333L,
            ),
        )
        // On 60Hz (16.67ms) or 90Hz (11.11ms) panels, hit EVERY VSync with zero beat-aliasing
        assertTrue(
            LyricsSweepMath.shouldRedrawInterludeFrame(
                isActive = true,
                isPlaying = true,
                isStarted = true,
                animationsDisabled = false,
                positionMs = 1_011L,
                lastDrawnPositionMs = 1_000L,
                startTimeMs = 0L,
                endTimeMs = 9_000L,
                elapsedSinceLastDrawNanos = 11_111_111L,
                estimatedVsyncPeriodNanos = 11_111_111L,
            ),
        )
        // Unchanged position (buffering) skips redraw
        assertFalse(
            LyricsSweepMath.shouldRedrawInterludeFrame(
                isActive = true,
                isPlaying = true,
                isStarted = true,
                animationsDisabled = false,
                positionMs = 1_011L,
                lastDrawnPositionMs = 1_011L,
                startTimeMs = 0L,
                endTimeMs = 9_000L,
                elapsedSinceLastDrawNanos = 16_666_666L,
                estimatedVsyncPeriodNanos = 16_666_666L,
            ),
        )
    }

    @Test
    fun fillInterludeStateMatchesImmutableStateAndIsSmoothAcross60HzSampling() {
        val scratch = MutableInterludeVisualState()
        var prevScale0 = 0f
        var prevContainerScale = 1f
        var prevContainerAlpha = 1f

        // Sample 0..9000ms every 16ms (~60Hz) and assert exact parity + smooth frame-to-frame deltas
        for (posMs in 0L..9_000L step 16L) {
            LyricsPhysicsMath.fillInterludeState(
                positionMs = posMs,
                startTimeMs = 0L,
                endTimeMs = 9_000L,
                animationsEnabled = true,
                out = scratch,
            )
            val expected = LyricsPhysicsMath.interludeState(
                positionMs = posMs,
                startTimeMs = 0L,
                endTimeMs = 9_000L,
                animationsEnabled = true,
            )
            assertEquals(expected.progress, scratch.progress, 0.0001f)
            assertEquals(expected.alpha0, scratch.alpha0, 0.0001f)
            assertEquals(expected.alpha1, scratch.alpha1, 0.0001f)
            assertEquals(expected.alpha2, scratch.alpha2, 0.0001f)
            assertEquals(expected.scale0, scratch.scale0, 0.0001f)
            assertEquals(expected.scale1, scratch.scale1, 0.0001f)
            assertEquals(expected.scale2, scratch.scale2, 0.0001f)
            assertEquals(expected.containerScale, scratch.containerScale, 0.0001f)
            assertEquals(expected.containerAlpha, scratch.containerAlpha, 0.0001f)

            if (posMs > 0L) {
                assertTrue(
                    "Breathing dot scale jumped abruptly at $posMs ms",
                    abs(scratch.scale0 - prevScale0) < 0.02f,
                )
                assertTrue(
                    "Exit containerScale jumped abruptly at $posMs ms",
                    abs(scratch.containerScale - prevContainerScale) < 0.18f,
                )
                assertTrue(
                    "Exit containerAlpha jumped abruptly at $posMs ms",
                    abs(scratch.containerAlpha - prevContainerAlpha) < 0.16f,
                )
            }
            prevScale0 = scratch.scale0
            prevContainerScale = scratch.containerScale
            prevContainerAlpha = scratch.containerAlpha
        }
    }

    @Test
    fun adaptiveFocusPollDelayTightensNearLineBoundariesAndRelaxesMidLine() {
        val lines = listOf(
            LyricLine(startTimeMs = 0L, endTimeMs = 5_000L, text = ""),
            LyricLine(startTimeMs = 5_000L, endTimeMs = 9_000L, text = "Line 1"),
            LyricLine(startTimeMs = 9_500L, endTimeMs = 14_000L, text = "Line 2"),
        )
        assertEquals(100L, LyricsSweepMath.adaptiveFocusPollDelayMs(lines, positionMs = 2_000L, offsetMs = 0L, isPlaying = true))
        // Visual scroll-entry lead boundary (`5_000 - 260 = 4_740ms`) also tightens polling cleanly
        assertEquals(40L, LyricsSweepMath.adaptiveFocusPollDelayMs(lines, positionMs = 4_600L, offsetMs = 0L, isPlaying = true))
        assertEquals(16L, LyricsSweepMath.adaptiveFocusPollDelayMs(lines, positionMs = 4_680L, offsetMs = 0L, isPlaying = true))
        assertEquals(40L, LyricsSweepMath.adaptiveFocusPollDelayMs(lines, positionMs = 4_850L, offsetMs = 0L, isPlaying = true))
        assertEquals(16L, LyricsSweepMath.adaptiveFocusPollDelayMs(lines, positionMs = 4_950L, offsetMs = 0L, isPlaying = true))
        assertEquals(250L, LyricsSweepMath.adaptiveFocusPollDelayMs(lines, positionMs = 4_950L, offsetMs = 0L, isPlaying = false))
    }

    @Test
    fun highRefreshRateGateActivatesOnlyDuringActiveMotionAndDropsWhenSettledOrPaused() {
        assertTrue(
            LyricsSweepMath.shouldRequestHighRefreshRate(
                isVisiblyActive = true,
                animationsDisabled = false,
                isWaveActive = true,
                isFocusTransitionActive = false,
                isScrollInProgress = false,
            ),
        )
        assertTrue(
            LyricsSweepMath.shouldRequestHighRefreshRate(
                isVisiblyActive = true,
                animationsDisabled = false,
                isWaveActive = false,
                isFocusTransitionActive = true,
                isScrollInProgress = false,
            ),
        )
        assertTrue(
            LyricsSweepMath.shouldRequestHighRefreshRate(
                isVisiblyActive = true,
                animationsDisabled = false,
                isWaveActive = false,
                isFocusTransitionActive = false,
                isScrollInProgress = true,
            ),
        )
        // Settled / idle / hidden / reduced-motion must NOT hold high refresh rate
        assertFalse(
            LyricsSweepMath.shouldRequestHighRefreshRate(
                isVisiblyActive = true,
                animationsDisabled = false,
                isWaveActive = false,
                isFocusTransitionActive = false,
                isScrollInProgress = false,
            ),
        )
        assertFalse(
            LyricsSweepMath.shouldRequestHighRefreshRate(
                isVisiblyActive = false,
                animationsDisabled = false,
                isWaveActive = true,
                isFocusTransitionActive = true,
                isScrollInProgress = true,
            ),
        )
        assertFalse(
            LyricsSweepMath.shouldRequestHighRefreshRate(
                isVisiblyActive = true,
                animationsDisabled = true,
                isWaveActive = true,
                isFocusTransitionActive = true,
                isScrollInProgress = true,
            ),
        )
    }

    @Test
    fun preSingingQuietGapAndLeadInWordsStayStrictlyHollowNeverPreSolid() {
        val lines = listOf(
            LyricLine(
                startTimeMs = 2_000L,
                endTimeMs = 4_000L,
                text = "Oh",
                words = persistentListOf(LyricWord("Oh", 2_200L, 3_600L)),
            ),
            LyricLine(
                startTimeMs = 6_000L,
                endTimeMs = 9_500L,
                text = "Oh baby",
                words = persistentListOf(
                    LyricWord("Oh", 6_300L, 7_400L, isTrailingSpace = true),
                    LyricWord("baby", 7_400L, 9_200L),
                ),
            ),
        )

        // 1. Before first line (0..2000ms quiet intro gap): line 0 is anchored (signedDistance == 0)
        //    but NOT focused -> MUST stay strictly hollow (< KARAOKE_INACTIVE_ALPHA), never 1.0f solid!
        val introGap = LyricsPhysicsMath.resolveFocusState(lines, positionMs = 1_000L)
        assertEquals(0, introGap.firstIndex)
        assertTrue(introGap.allIndices.isEmpty())
        val line0Focused = 0 in introGap.allIndices
        val line0SignedDist = LyricsPhysicsMath.signedDistanceFromFocus(0, introGap)
        assertFalse(line0Focused)
        assertEquals(0, line0SignedDist)
        assertEquals(
            InactiveKaraokeLineMode.UPCOMING_HOLLOW,
            LyricsSweepMath.resolveInactiveLineMode(isSynced = true, signedDistance = line0SignedDist),
        )
        assertEquals(
            KaraokeWordSweepRegion.FULLY_UNSUNG,
            LyricsSweepMath.resolveWordRegionForTimeline(
                isSynced = true,
                isActive = false,
                signedDistance = line0SignedDist,
                positionMs = 1_000L,
                rowEarliestAnimStartMs = 2_200L,
                wordLeft = 0f,
                wordRight = 100f,
                sweepState = null,
                isRtl = false,
            ),
        )
        val introGapAlpha = LyricsPhysicsMath.targetDistanceAlpha(
            isFocused = line0Focused,
            isBrowsing = false,
            signedDistance = line0SignedDist,
        )
        assertTrue("Quiet-gap upcoming line must be hollow (< 0.28f), was $introGapAlpha", introGapAlpha < LyricsPhysicsMath.KARAOKE_INACTIVE_ALPHA)
        assertEquals(
            "Focus-slot quiet-gap row must unblur to 0px upon arrival before singing begins",
            0f,
            LyricsPhysicsMath.targetBlurRadiusPx(
                isSynced = true,
                isFocused = false,
                clearBlurImmediately = false,
                signedDistance = 0,
                density = 3f,
            ),
            0.001f,
        )
        assertTrue(
            "Upcoming row still below the focus slot must remain depth-blurred",
            LyricsPhysicsMath.targetBlurRadiusPx(
                isSynced = true,
                isFocused = false,
                clearBlurImmediately = false,
                signedDistance = 1,
                density = 3f,
            ) > 0f,
        )

        // 2. Active line lead-in (line.startTimeMs <= posMs < firstWord.startTimeMs):
        //    even though isActive == true, every word MUST remain FULLY_UNSUNG until firstWord.startTimeMs!
        val leadInFocus = LyricsPhysicsMath.resolveFocusState(lines, positionMs = 2_100L)
        assertTrue(0 in leadInFocus.allIndices)
        assertEquals(
            KaraokeWordSweepRegion.FULLY_UNSUNG,
            LyricsSweepMath.resolveWordRegionForTimeline(
                isSynced = true,
                isActive = true,
                signedDistance = 0,
                positionMs = 2_100L,
                rowEarliestAnimStartMs = 2_200L,
                wordLeft = 0f,
                wordRight = 100f,
                sweepState = null,
                isRtl = false,
            ),
        )

        // 3. Inter-line quiet gap (4000..6000ms): line 1 anchored (signedDistance == 0, !isFocused)
        //    must stay strictly hollow (0.22f) and never flash solid before 6000ms!
        val midGap = LyricsPhysicsMath.resolveFocusState(lines, positionMs = 5_000L)
        assertEquals(1, midGap.firstIndex)
        assertTrue(midGap.allIndices.isEmpty())
        assertEquals(
            LyricsPhysicsMath.GAP_WAITING_LINE_ALPHA,
            LyricsPhysicsMath.targetDistanceAlpha(isFocused = false, isBrowsing = false, signedDistance = 0),
            0.0001f,
        )
        assertEquals(
            InactiveKaraokeLineMode.PAST_SETTLED,
            LyricsSweepMath.resolveInactiveLineMode(isSynced = true, signedDistance = -1),
        )
        assertEquals(
            InactiveKaraokeLineMode.PLAIN_UNSYNCED,
            LyricsSweepMath.resolveInactiveLineMode(isSynced = false, signedDistance = 2),
        )

        // 4. Row depth alpha compensation reproduces exact targetDistanceAlpha across all tiers
        for (dist in -3..6) {
            val expected = LyricsPhysicsMath.targetDistanceAlpha(
                isFocused = false,
                isBrowsing = false,
                signedDistance = dist,
            )
            val rowDepth = LyricsPhysicsMath.targetRowDepthAlpha(
                isFocused = false,
                isBrowsing = false,
                signedDistance = dist,
            )
            assertEquals(
                "Effective alpha mismatch at signedDistance=$dist",
                expected,
                rowDepth * LyricsPhysicsMath.KARAOKE_INACTIVE_ALPHA,
                0.001f,
            )
        }
    }

    @Test
    fun shortOhLongSyllableOpticalBloomStaysStrictlyInsideUnclippedRowMargins() {
        for (density in floatArrayOf(1f, 3f, 4f)) {
            val glowBlurPx = LyricsPhysicsMath.LONG_SYLLABLE_GLOW_BLUR_DP * density
            val horizontalPadPx = LyricsPhysicsMath.LYRICS_ROW_HORIZONTAL_PADDING_DP * density
            val verticalPadPx = LyricsPhysicsMath.LYRICS_ROW_VERTICAL_PADDING_DP * density
            val maxLiftPx = (LyricsPhysicsMath.SYLLABLE_LIFT_DP + abs(LyricsPhysicsMath.LONG_SYLLABLE_MAX_FLOAT_DP)) * density
            val topHeadroomPx = (LyricsPhysicsMath.SYLLABLE_LIFT_DP + abs(LyricsPhysicsMath.LONG_SYLLABLE_MAX_FLOAT_DP) + 2f) * density

            // Short isolated word "oh" starting at x = 0 (most clip-sensitive position)
            val wordWidthPx = 36f * density
            val wordHeightPx = 34f * density
            val peakTopPx = topHeadroomPx - maxLiftPx

            // Boundary endpoints vanish cleanly
            assertNull(
                LyricsSweepMath.computeLongSyllableBloom(0f, peakTopPx, wordWidthPx, wordHeightPx, 0f, glowBlurPx),
            )
            assertNull(
                LyricsSweepMath.computeLongSyllableBloom(0f, peakTopPx, wordWidthPx, wordHeightPx, 1f, glowBlurPx),
            )

            val peakBloom = LyricsSweepMath.computeLongSyllableBloom(
                wordLeft = 0f,
                wordTop = peakTopPx,
                wordWidth = wordWidthPx,
                wordHeight = wordHeightPx,
                wordProgress = 0.45f,
                glowBlurPx = glowBlurPx,
            )
            assertNotNull(peakBloom)
            peakBloom!!

            assertTrue(
                "Bloom alpha should stay conservative in 0.08..${LyricsPhysicsMath.LONG_SYLLABLE_MAX_GLOW_ALPHA}, was ${peakBloom.alpha}",
                peakBloom.alpha in 0.08f..LyricsPhysicsMath.LONG_SYLLABLE_MAX_GLOW_ALPHA && peakBloom.alpha <= 0.12f,
            )
            // Verify smooth continuous bloom alpha curve with no abrupt jump across [0, 1]
            var prevAlpha = 0f
            for (step in 0..50) {
                val u = step / 50f
                val alpha = LyricsSweepMath.computeLongSyllableBloom(
                    wordLeft = 0f,
                    wordTop = peakTopPx,
                    wordWidth = wordWidthPx,
                    wordHeight = wordHeightPx,
                    wordProgress = u,
                    glowBlurPx = glowBlurPx,
                )?.alpha ?: 0f
                assertTrue(
                    "Bloom alpha jumped abruptly at u=$u (prev=$prevAlpha, cur=$alpha)",
                    abs(alpha - prevAlpha) < 0.02f,
                )
                prevAlpha = alpha
            }
            // The left & top elliptical bloom perimeter must stay strictly inside the row's internal
            // unclipped horizontal/vertical padding -> zero rectangular edge cut.
            val maxScale = 1f + LyricsPhysicsMath.LONG_SYLLABLE_MAX_SCALE_DELTA
            val leftReachPx = (peakBloom.radiusX * maxScale) - peakBloom.centerX
            val topReachPx = (peakBloom.radiusY * maxScale) - peakBloom.centerY
            assertTrue(
                "Left bloom reach ($leftReachPx px) must stay strictly inside horizontal padding ($horizontalPadPx px) at ${density}x",
                leftReachPx < horizontalPadPx - 8f * density,
            )
            assertTrue(
                "Top bloom reach ($topReachPx px) must stay strictly inside top padding ($verticalPadPx px) at ${density}x",
                topReachPx < verticalPadPx - 4f * density,
            )
        }
    }

    @Test
    fun calibratedLuminanceLadderMaintainsClearHollowToSolidContrast() {
        val activeSung = LyricsPhysicsMath.ACTIVE_LINE_LUMINANCE
        val browsing = LyricsPhysicsMath.targetDistanceAlpha(isFocused = false, isBrowsing = true, signedDistance = 1)
        val activeUnsung = LyricsPhysicsMath.KARAOKE_INACTIVE_ALPHA
        val gapWaiting = LyricsPhysicsMath.targetDistanceAlpha(isFocused = false, isBrowsing = false, signedDistance = 0)
        val d1 = LyricsPhysicsMath.targetDistanceAlpha(isFocused = false, isBrowsing = false, signedDistance = 1)
        val d2 = LyricsPhysicsMath.targetDistanceAlpha(isFocused = false, isBrowsing = false, signedDistance = 2)
        val past1 = LyricsPhysicsMath.targetDistanceAlpha(isFocused = false, isBrowsing = false, signedDistance = -1)
        val d3 = LyricsPhysicsMath.targetDistanceAlpha(isFocused = false, isBrowsing = false, signedDistance = 3)
        val d4 = LyricsPhysicsMath.targetDistanceAlpha(isFocused = false, isBrowsing = false, signedDistance = 4)
        val d5 = LyricsPhysicsMath.targetDistanceAlpha(isFocused = false, isBrowsing = false, signedDistance = 5)
        val past2 = LyricsPhysicsMath.targetDistanceAlpha(isFocused = false, isBrowsing = false, signedDistance = -2)

        assertTrue("Sung/unsung contrast ratio must be >= 3.5x", activeSung / activeUnsung >= 3.5f)
        assertTrue(activeSung > browsing)
        assertTrue(browsing > activeUnsung)
        assertTrue(activeUnsung > gapWaiting)
        assertTrue(gapWaiting > d1)
        assertTrue(d1 > d2)
        assertTrue(d2 > past1)
        assertTrue(past1 > d3)
        assertTrue(d3 > d4)
        assertTrue(d4 > d5)
        assertEquals(d5, past2, 0.0001f)

        // Background vocals remain strictly subordinate to primary lyrics
        assertTrue(LyricsPhysicsMath.BG_VOCAL_UNSUNG_ALPHA < activeUnsung)
        assertTrue(LyricsPhysicsMath.BG_VOCAL_SUNG_ALPHA > LyricsPhysicsMath.BG_VOCAL_UNSUNG_ALPHA)
        assertTrue(LyricsPhysicsMath.BG_VOCAL_SUNG_ALPHA < activeSung)
    }

    @Test
    fun smoothPlaybackClockSlewsGentlySuppressesTransientBackwardJitterAndFreezesOnStall() {
        val clock = LyricsSmoothPlaybackClock()
        var wallMs = 1_000L

        // Initial seed
        assertEquals(5_000L, clock.sample(rawPositionMs = 5_000L, isPlaying = true, nowMs = wallMs))

        // Inside ±12ms deadband: advances smoothly at 1.0x between coarse polls
        wallMs += 50L
        assertEquals(5_050L, clock.sample(rawPositionMs = 5_055L, isPlaying = true, nowMs = wallMs))

        // Moderate forward drift (+100ms, below hard jump 260ms): slews gently upward (<= 1.12x) without snapping
        wallMs += 100L
        val atDriftDetect = clock.sample(rawPositionMs = 5_250L, isPlaying = true, nowMs = wallMs)
        assertEquals(5_150L, atDriftDetect)
        wallMs += 100L
        val afterSlew = clock.sample(rawPositionMs = 5_350L, isPlaying = true, nowMs = wallMs)
        assertTrue("Expected gentle forward slew in (5250..5265), got $afterSlew", afterSlew in 5_255L..5_265L)

        // Transient single backward outlier (< 150ms confirm window) never snaps sweep backward
        wallMs += 50L
        val duringOutlier = clock.sample(rawPositionMs = 4_800L, isPlaying = true, nowMs = wallMs)
        assertTrue("Transient backward sample must not rewind clock ($duringOutlier < $afterSlew)", duringOutlier >= afterSlew)

        // Sustained backward jump (>= 150ms confirm window) rebases cleanly
        wallMs += LyricsSmoothPlaybackClock.BACKWARD_CONFIRM_WINDOW_MS
        assertEquals(4_800L, clock.sample(rawPositionMs = 4_800L, isPlaying = true, nowMs = wallMs))

        // Hard forward discontinuity (>= 260ms) rebases immediately
        wallMs += 50L
        assertEquals(9_000L, clock.sample(rawPositionMs = 9_000L, isPlaying = true, nowMs = wallMs))

        // Explicit seek rebases instantaneously even backward
        wallMs += 20L
        assertEquals(3_000L, clock.sample(rawPositionMs = 3_000L, isPlaying = true, nowMs = wallMs, isSeek = true))

        // Pause transition never snaps swept glyph backward even if player reports slightly earlier frame
        wallMs += 100L
        val beforePause = clock.sample(rawPositionMs = 3_100L, isPlaying = true, nowMs = wallMs)
        wallMs += 20L
        val onPause = clock.sample(rawPositionMs = 3_080L, isPlaying = false, nowMs = wallMs)
        assertEquals(beforePause, onPause)

        // Resume rebases cleanly on authoritative player position
        wallMs += 200L
        assertEquals(3_080L, clock.sample(rawPositionMs = 3_080L, isPlaying = true, nowMs = wallMs))

        // Network buffering stall (>= 450ms unchanged raw position) freezes projection instead of running away
        wallMs += 200L
        val midBuffer = clock.sample(rawPositionMs = 3_080L, isPlaying = true, nowMs = wallMs)
        wallMs += LyricsSmoothPlaybackClock.STALL_HOLD_MS
        val stalled1 = clock.sample(rawPositionMs = 3_080L, isPlaying = true, nowMs = wallMs)
        wallMs += 300L
        val stalled2 = clock.sample(rawPositionMs = 3_080L, isPlaying = true, nowMs = wallMs)
        assertEquals(midBuffer, stalled1)
        assertEquals(stalled1, stalled2)
    }

    @Test
    fun optimisticSeekGuardHoldsPreviewConfirmsWithinDecoderToleranceAndRollsBackOnTimeout() {
        val guard = LyricsOptimisticSeekGuard(confirmTimeoutMs = 700L)
        assertFalse(guard.isPreviewActive)
        assertEquals(12_000L, guard.resolvePosition(12_000L, nowWallMs = 1_000L))

        // Tap line at 60_000ms while player still reports stale 12_000ms
        guard.beginPreview(targetPositionMs = 60_000L, nowWallMs = 1_000L)
        assertTrue(guard.isPreviewActive)
        assertEquals(60_000L, guard.resolvePosition(rawPlayerPositionMs = 12_000L, nowWallMs = 1_100L))
        assertTrue(guard.isPreviewActive)

        // Player settles 90ms early on decoder keyframe (within 120ms tolerance): confirms and floors at target
        assertEquals(60_000L, guard.resolvePosition(rawPlayerPositionMs = 59_910L, nowWallMs = 1_220L))
        assertFalse(guard.isPreviewActive)
        assertEquals(60_050L, guard.resolvePosition(rawPlayerPositionMs = 60_050L, nowWallMs = 1_360L))

        // Failed seek times out after 700ms and rolls back cleanly to authoritative player position
        guard.beginPreview(targetPositionMs = 90_000L, nowWallMs = 2_000L)
        assertEquals(90_000L, guard.resolvePosition(rawPlayerPositionMs = 60_200L, nowWallMs = 2_650L))
        assertTrue(guard.isPreviewActive)
        assertEquals(60_300L, guard.resolvePosition(rawPlayerPositionMs = 60_300L, nowWallMs = 2_700L))
        assertFalse(guard.isPreviewActive)

        // Explicit cancel (e.g. user starts dragging) clears preview immediately
        guard.beginPreview(targetPositionMs = 40_000L, nowWallMs = 3_000L)
        assertTrue(guard.isPreviewActive)
        guard.cancel()
        assertFalse(guard.isPreviewActive)
        assertEquals(60_400L, guard.resolvePosition(rawPlayerPositionMs = 60_400L, nowWallMs = 3_020L))
    }

    @Test
    fun zeroAllocationScratchFillHelpersMatchPureSweepAndOpticalBloomBitForBit() {
        val sweepScratch = MutableKaraokeRowSweepState()
        val sweepInputs = listOf(
            Triple(100f to 500f, 100f, false),
            Triple(100f to 500f, 275.5f, false),
            Triple(100f to 500f, 500f, false),
            Triple(100f to 500f, 500f, true),
            Triple(100f to 500f, 210.25f, true),
            Triple(100f to 500f, 100f, true),
            Triple(200f to 200f, 200f, false),
            Triple(200f to 200f, 200f, true),
        )
        for ((bounds, pixelX, isRtl) in sweepInputs) {
            val expected = LyricsSweepMath.computeRowSweepState(
                minX = bounds.first,
                maxX = bounds.second,
                currentPixelX = pixelX,
                featherWidthPx = 51f,
                isRtl = isRtl,
            )
            val actual = LyricsSweepMath.fillRowSweepState(
                minX = bounds.first,
                maxX = bounds.second,
                currentPixelX = pixelX,
                featherWidthPx = 51f,
                isRtl = isRtl,
                out = sweepScratch,
            )
            assertTrue(actual === sweepScratch)
            assertEquals(expected.progress01.toRawBits(), actual.progress01.toRawBits())
            assertEquals(expected.fadeCenterX.toRawBits(), actual.fadeCenterX.toRawBits())
            assertEquals(expected.fadeStartX.toRawBits(), actual.fadeStartX.toRawBits())
            assertEquals(expected.fadeEndX.toRawBits(), actual.fadeEndX.toRawBits())
        }

        val bloomScratch = MutableKaraokeOpticalBloom()
        for (step in 0..20) {
            val progress = step / 20f
            val expected = LyricsSweepMath.computeLongSyllableBloom(
                wordLeft = 64f,
                wordTop = 128f,
                wordWidth = 96f,
                wordHeight = 42f,
                wordProgress = progress,
                glowBlurPx = 18f,
            )
            val active = LyricsSweepMath.fillLongSyllableBloom(
                wordLeft = 64f,
                wordTop = 128f,
                wordWidth = 96f,
                wordHeight = 42f,
                wordProgress = progress,
                glowBlurPx = 18f,
                out = bloomScratch,
            )
            if (expected == null) {
                assertFalse(active)
            } else {
                assertTrue(active)
                assertEquals(expected.centerX.toRawBits(), bloomScratch.centerX.toRawBits())
                assertEquals(expected.centerY.toRawBits(), bloomScratch.centerY.toRawBits())
                assertEquals(expected.radiusX.toRawBits(), bloomScratch.radiusX.toRawBits())
                assertEquals(expected.radiusY.toRawBits(), bloomScratch.radiusY.toRawBits())
                assertEquals(expected.alpha.toRawBits(), bloomScratch.alpha.toRawBits())
            }
        }
    }
}
