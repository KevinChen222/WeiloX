package com.amplayer.navidrome.core.lyrics.physics

import androidx.compose.runtime.Immutable
import com.amplayer.navidrome.core.model.LyricLine
import com.amplayer.navidrome.core.model.LyricWord
import com.amplayer.navidrome.core.model.VoiceAgent
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Pure Kotlin Apple Music / MeiloX Live Lyrics physics & timing math.
 *
 * Covers focus range resolution, distance-scaled spring placement stiffness, progressive depth
 * blur quantization, luminance modulation steps, active/inactive scale curves, karaoke syllable
 * lift & long-syllable emphasis, and interlude three-dot breathing curves.
 * Zero Android framework dependencies so every formula is 100% JVM unit testable.
 */
@Immutable
object LyricsPhysicsMath {

    // --- Per-line spring placement constants (59fps-calibrated asymptotic settle) ---
    const val SPRING_PLACEMENT_DAMPING_RATIO: Float = 0.90f
    const val SPRING_PLACEMENT_BASE_STIFFNESS: Float = 165f
    const val SPRING_PLACEMENT_MAX_ADAPTIVE_STIFFNESS: Float = 235f
    const val SPRING_PLACEMENT_FAST_INTERVAL_MS: Long = 300L
    const val SPRING_PLACEMENT_SLOW_INTERVAL_MS: Long = 2_500L
    const val SPRING_PLACEMENT_DISTANCE_SLOPE: Float = 0f
    const val SPRING_PLACEMENT_MIN_STIFFNESS: Float = 165f
    const val DEFAULT_VISUAL_ENTRY_LEAD_MS: Long = 260L

    // --- Staggered top-to-bottom wave cascade (+50ms per row, capped at 8 steps) ---
    const val WAVE_CASCADE_STEP_DELAY_MS: Long = 50L
    const val WAVE_CASCADE_MAX_STEPS: Int = 8

    // --- Blur pool cleanup & legacy collective jelly constants ---
    const val LYRICS_JELLY_IMPULSE_Y_DP: Float = 4.2f
    const val LYRICS_JELLY_IMPULSE_SCALE_Y: Float = 0.011f
    const val LYRICS_JELLY_IMPULSE_SCALE_X: Float = 0.003f
    const val LYRICS_JELLY_REBOUND_DAMPING: Float = 0.58f
    const val LYRICS_JELLY_REBOUND_STIFFNESS: Float = 220f
    const val LYRICS_BLUR_POOL_CLEANUP_DELAY_MS: Long = 500L

    // --- Legacy cascade constants retained for backwards compatibility ---
    const val CASCADE_DAMPING_RATIO: Float = SPRING_PLACEMENT_DAMPING_RATIO
    const val CASCADE_STIFFNESS: Float = SPRING_PLACEMENT_BASE_STIFFNESS
    const val CASCADE_STEP_DELAY_MS: Long = WAVE_CASCADE_STEP_DELAY_MS
    const val CASCADE_MAX_DELAY_STEPS: Int = WAVE_CASCADE_MAX_STEPS

    // --- Progressive depth-of-field blur constants (dp converted via density, 0.5px pool slots) ---
    const val MAX_BLUR_DISTANCE: Int = 5
    const val BLUR_DELTA_PX: Float = 3f
    const val BLUR_STEPS_PER_PX: Int = 2
    const val MAX_CACHED_BLUR_PX: Int = 48
    const val MAX_RENDER_BLUR_PX: Float = 18f
    const val RENDER_BLUR_STEP_PX: Float = 1.5f
    const val FAR_ROW_RENDER_BLUR_STEP_PX: Float = 3.0f
    const val FAR_ROW_BLUR_DISTANCE_THRESHOLD: Int = 3
    const val FOCUS_TRANSITION_DURATION_MS: Int = 260
    const val BLUR_SHARPEN_DURATION_MS: Int = 320
    const val BLUR_EXIT_DURATION_MS: Int = 150
    const val BLUR_IDLE_SHIFT_DURATION_MS: Int = 260

    // --- Luminance & BlendMode.Plus alpha constants (calibrated to reference hollow/solid contrast) ---
    const val ACTIVE_LINE_LUMINANCE: Float = 1.0f
    const val IDLE_INACTIVE_LINE_LUMINANCE: Float = 0.20f
    const val BROWSING_INACTIVE_LINE_LUMINANCE: Float = 0.42f
    const val GAP_WAITING_LINE_ALPHA: Float = 0.22f
    const val LUMINANCE_STEPS: Int = 96

    // --- Active / inactive line scale constants (`0.975f <-> 1.0f`, left/right-anchored) ---
    const val INACTIVE_LINE_SCALE: Float = 0.975f
    const val ACTIVE_LINE_SCALE: Float = 1.0f
    const val FOCUS_IN_SCALE_DURATION_MS: Int = 350
    const val FOCUS_OUT_SCALE_DURATION_MS: Int = 220
    const val FOCUS_IN_SCALE_DAMPING_RATIO: Float = 0.86f
    const val FOCUS_IN_SCALE_STIFFNESS: Float = 340f
    const val FOCUS_OUT_SCALE_DAMPING_RATIO: Float = 1.0f
    const val FOCUS_OUT_SCALE_STIFFNESS: Float = 500f

    // --- Row internal margins keeping optical bloom & depth blur clear of RenderNode bounds ---
    const val LYRICS_ROW_HORIZONTAL_PADDING_DP: Float = 28f
    const val LYRICS_ROW_VERTICAL_PADDING_DP: Float = 14f

    // --- Background vocal sub-lyric timing & subordinate Plus luminance ---
    const val BG_VOCAL_FONT_SCALE: Float = 0.64f
    const val BG_VOCAL_EXPAND_DURATION_MS: Int = 260
    const val BG_VOCAL_COLLAPSE_DURATION_MS: Int = 200
    const val BG_VOCAL_UNSUNG_ALPHA: Float = 0.18f
    const val BG_VOCAL_SUNG_ALPHA: Float = 0.56f
    const val BG_VOCAL_LIFT_SCALE: Float = 0.70f

    // --- Karaoke feathered sweep & restrained long-syllable optical bloom ---
    const val SYLLABLE_LIFT_DP: Float = 0f
    const val SYLLABLE_LIFT_PX: Float = 0f
    const val SYLLABLE_LIFT_SPRING_RATE: Float = 6f
    const val SYLLABLE_LIFT_TAIL_START: Float = 0.75f
    const val SYLLABLE_LIFT_MIN_DURATION_MS: Long = 220L
    const val SYLLABLE_LIFT_MAX_DURATION_MS: Long = 650L
    const val SYLLABLE_LIFT_SETTLE_MS: Long = 450L
    const val KARAOKE_INACTIVE_ALPHA: Float = 0.28f
    const val KARAOKE_SWEEP_FEATHER_DP: Float = 17f
    const val KARAOKE_MIN_FADE_WIDTH_PX: Float = 100f
    const val GLOW_BLUR_STEPS_PER_PX: Int = 2
    const val MAX_GLOW_BLUR_PX: Int = 10
    const val ACTIVE_SYLLABLE_GLOW_BLUR_DP: Float = 0f
    const val ACTIVE_SYLLABLE_GLOW_ALPHA: Float = 0f

    const val LONG_SYLLABLE_THRESHOLD_MS: Long = 600L
    const val LONG_SYLLABLE_MAX_FLOAT_DP: Float = 0f
    const val LONG_SYLLABLE_MAX_SCALE_DELTA: Float = 0f
    const val LONG_SYLLABLE_GLOW_BLUR_DP: Float = 6.0f
    const val LONG_SYLLABLE_MAX_GLOW_ALPHA: Float = 0.11f
    const val LONG_SYLLABLE_ENVELOPE_EXPONENT: Double = 0.85

    // --- Viewport edge dissolve heights (dp) ---
    const val TOP_EDGE_FADE_DP: Float = 68f
    const val BOTTOM_EDGE_FADE_CONTROLS_VISIBLE_DP: Float = 72f
    const val BOTTOM_EDGE_FADE_FULLSCREEN_DP: Float = 132f

    // --- Interlude three-dot timing & breathing ---
    const val INTERLUDE_BREATH_PERIOD_MS: Long = 1_600L
    const val INTERLUDE_PRE_VOCAL_EXIT_MS: Long = 380L
    const val INTERLUDE_DOT_MIN_ALPHA: Float = 0.24f
    const val INTERLUDE_DOT_MAX_ALPHA: Float = 0.95f
    const val INTERLUDE_DOT_MIN_SCALE: Float = 0.88f
    const val INTERLUDE_DOT_MAX_SCALE: Float = 1.08f
    const val INTERLUDE_EXIT_PEAK_SCALE: Float = 1.14f

    // --- Manual browsing & scroll anchor ---
    const val ACTIVE_LINE_ANCHOR_FRACTION: Float = 0.26f
    const val MANUAL_SCROLL_RESUME_DELAY_MS: Long = 5_000L
    const val MANUAL_SCROLL_UNBLUR_DURATION_MS: Int = 300
    const val MANUAL_SCROLL_INACTIVE_ALPHA: Float = BROWSING_INACTIVE_LINE_LUMINANCE
    const val SNAP_SCROLL_EXTRA_LINES: Int = 2

    /**
     * Resolves the current focus range at [positionMs] (with [offsetMs] applied).
     *
     * Supports simultaneous duet lines (`PRIMARY`/`GROUP` + `SECONDARY`) when their active spans
     * overlap. When playback sits inside a quiet gap between lines, [LyricsFocusState.allIndices]
     * is empty (unless an explicit interlude row covers that timestamp) and
     * [LyricsFocusState.firstIndex] anchors to the upcoming line.
     */
    fun resolveFocusState(
        lines: List<LyricLine>,
        positionMs: Long,
        offsetMs: Long = 0L,
    ): LyricsFocusState {
        if (lines.isEmpty()) return LyricsFocusState(firstIndex = -1, allIndices = emptyList())
        val adjustedMs = positionMs + offsetMs

        var latestLeftIndex = -1
        var latestRightIndex = -1
        var activeInterludeIndex = -1

        for (index in lines.indices) {
            val line = lines[index]
            if (line.startTimeMs > adjustedMs) break
            if (line.isInterlude) {
                val endMs = effectiveEndMs(lines, index)
                if (adjustedMs < endMs) {
                    activeInterludeIndex = index
                }
            } else if (line.voiceAgent == VoiceAgent.SECONDARY) {
                latestRightIndex = index
            } else {
                latestLeftIndex = index
            }
        }

        val leftActive = latestLeftIndex >= 0 && adjustedMs < effectiveEndMs(lines, latestLeftIndex)
        val rightActive = latestRightIndex >= 0 && adjustedMs < effectiveEndMs(lines, latestRightIndex)
        val activeIndices: List<Int> = when {
            leftActive && rightActive -> if (latestLeftIndex <= latestRightIndex) {
                listOf(latestLeftIndex, latestRightIndex)
            } else {
                listOf(latestRightIndex, latestLeftIndex)
            }
            leftActive -> listOf(latestLeftIndex)
            rightActive -> listOf(latestRightIndex)
            activeInterludeIndex >= 0 -> listOf(activeInterludeIndex)
            else -> emptyList()
        }

        val firstIndex = activeIndices.firstOrNull()
            ?: upcomingLineIndex(lines, adjustedMs)

        return LyricsFocusState(
            firstIndex = firstIndex,
            allIndices = activeIndices,
        )
    }

    /**
     * Computes effective exclusive end timestamp for [index], honoring explicit `endTimeMs`,
     * background vocal extensions, and same-side replacement when `endTimeMs` is omitted.
     */
    fun effectiveEndMs(lines: List<LyricLine>, index: Int): Long {
        val line = lines[index]
        val bgMaxEnd = line.backgroundLines.maxOfOrNull { it.endTimeMs ?: it.startTimeMs } ?: Long.MIN_VALUE
        val explicitEnd = line.endTimeMs?.let { maxOf(it, bgMaxEnd) }
        if (explicitEnd != null && explicitEnd > line.startTimeMs) {
            return explicitEnd
        }
        // Infer end from next same-side line (or next line for interludes)
        val isSecondary = line.voiceAgent == VoiceAgent.SECONDARY
        for (nextIdx in (index + 1) until lines.size) {
            val next = lines[nextIdx]
            if (line.isInterlude) {
                if (next.startTimeMs > line.startTimeMs) return next.startTimeMs
            } else if (!next.isInterlude) {
                val nextSecondary = next.voiceAgent == VoiceAgent.SECONDARY
                if (nextSecondary == isSecondary && next.startTimeMs > line.startTimeMs) {
                    return next.startTimeMs
                }
            } else if (next.startTimeMs > line.startTimeMs) {
                return next.startTimeMs
            }
        }
        return Long.MAX_VALUE
    }

    /**
     * Index of the next upcoming line strictly after [adjustedPositionMs], or the last line if
     * playback has passed all lines.
     */
    fun upcomingLineIndex(lines: List<LyricLine>, adjustedPositionMs: Long): Int {
        if (lines.isEmpty()) return -1
        val next = lines.indexOfFirst { it.startTimeMs > adjustedPositionMs }
        return if (next >= 0) next else lines.lastIndex
    }

    /**
     * Distance `d >= 0` from [rowIndex] to the current focus range `[start..end]`.
     * Rows inside the focus range return `0`.
     */
    fun distanceFromFocus(rowIndex: Int, focus: LyricsFocusState): Int {
        val start = focus.allIndices.firstOrNull() ?: focus.firstIndex
        val end = focus.allIndices.lastOrNull() ?: focus.firstIndex
        if (start < 0 || end < 0) return 0
        return maxOf(0, start - rowIndex, rowIndex - end)
    }

    /**
     * Signed distance from [rowIndex] to the current focus range `[start..end]`:
     * `0` inside focus, negative above focus, positive below focus (approaching bottom controls).
     */
    fun signedDistanceFromFocus(rowIndex: Int, focus: LyricsFocusState): Int {
        val start = focus.allIndices.firstOrNull() ?: focus.firstIndex
        val end = focus.allIndices.lastOrNull() ?: focus.firstIndex
        if (start < 0 || end < 0) return 0
        return when {
            rowIndex < start -> rowIndex - start
            rowIndex > end -> rowIndex - end
            else -> 0
        }
    }

    /**
     * Directional depth-of-field blur radius in dp calibrated to frame-by-frame measurements:
     * - `d <= -2`: `7.5..9.5 dp`
     * - `d = -1`: `4.8 dp`
     * - `d = 0`: `0.0 dp` (razor sharp)
     * - `d = +1..+5+`: `2.8, 4.2, 6.0, 8.0, 10.0 dp`
     */
    fun blurRadiusDpForSignedDistance(signedDistance: Int): Float = when {
        signedDistance == 0 -> 0f
        signedDistance > 0 -> when (signedDistance) {
            1 -> 2.8f
            2 -> 4.2f
            3 -> 6.0f
            4 -> 8.0f
            else -> 10.0f
        }
        else -> when (-signedDistance) {
            1 -> 4.8f
            2 -> 7.5f
            else -> 9.5f
        }
    }

    /**
     * Directional depth-of-field blur radius converted to pixels for a given display [density].
     */
    fun blurRadiusPxForSignedDistance(
        signedDistance: Int,
        density: Float = 1f,
    ): Float = blurRadiusDpForSignedDistance(signedDistance) * density.coerceAtLeast(0f)

    /**
     * Asymmetric depth-blur transition duration in milliseconds:
     * - Manual drag ([isBrowsing]): `0ms` (snap immediately to `0 dp`)
     * - Entering or anchored at focus (`isFocused || signedDistance == 0`): `320ms` smooth sharpen
     * - Exiting active (`d=0 -> d=-1`): `150ms` (rapid dim & blur into top dissolve)
     * - Idle depth shift: `260ms`
     */
    fun blurTransitionDurationMs(
        wasFocused: Boolean,
        isFocused: Boolean,
        isBrowsing: Boolean,
        signedDistance: Int,
    ): Int = when {
        isBrowsing -> 0
        isFocused || signedDistance == 0 -> BLUR_SHARPEN_DURATION_MS
        wasFocused || signedDistance == -1 -> BLUR_EXIT_DURATION_MS
        else -> BLUR_IDLE_SHIFT_DURATION_MS
    }

    /**
     * Asymmetric `BlendMode.Plus` alpha transition duration matching the depth-blur cadence.
     */
    fun alphaTransitionDurationMs(
        wasFocused: Boolean,
        isFocused: Boolean,
        isBrowsing: Boolean,
        signedDistance: Int,
    ): Int = when {
        isBrowsing -> BLUR_EXIT_DURATION_MS
        isFocused || signedDistance == 0 -> BLUR_SHARPEN_DURATION_MS
        wasFocused || signedDistance == -1 -> BLUR_EXIT_DURATION_MS
        else -> BLUR_IDLE_SHIFT_DURATION_MS
    }

    /**
     * Calibrated `BlendMode.Plus` effective luminance ladder:
     * - Focused singing (`isFocused == true`): `1.00f` (sung words pure solid white, unsung words
     *   at [KARAOKE_INACTIVE_ALPHA] = `0.28f`)
     * - Manual browsing (`isBrowsing`): `0.42f` (crisp uniform hollow clarity, distinct from solid)
     * - Quiet-gap waiting (`!isFocused && signedDistance == 0`): `0.22f` (strictly hollow — never
     *   pre-illuminated to solid white before singing begins)
     * - Above focus (past): `d = -1 -> 0.13f`, `d <= -2 -> 0.07f`
     * - Below focus (upcoming): `d = +1 -> 0.18f`, `+2 -> 0.14f`, `+3 -> 0.11f`, `+4 -> 0.09f`, `>= +5 -> 0.07f`
     */
    fun targetDistanceAlpha(
        isFocused: Boolean,
        isBrowsing: Boolean,
        signedDistance: Int,
    ): Float {
        if (isFocused) return ACTIVE_LINE_LUMINANCE
        if (isBrowsing) return BROWSING_INACTIVE_LINE_LUMINANCE
        return when {
            signedDistance == 0 -> GAP_WAITING_LINE_ALPHA
            signedDistance > 0 -> when (signedDistance) {
                1 -> 0.18f
                2 -> 0.14f
                3 -> 0.11f
                4 -> 0.09f
                else -> 0.07f
            }
            else -> when (-signedDistance) {
                1 -> 0.13f
                else -> 0.07f
            }
        }
    }

    /**
     * Row-level depth-of-field multiplier applied to `LyricsLineRow.graphicsLayer.alpha`.
     *
     * Inactive lines render their base text at [KARAOKE_INACTIVE_ALPHA] (`0.28f`), so scaling the
     * row layer by `effective / KARAOKE_INACTIVE_ALPHA` achieves the exact calibrated [targetDistanceAlpha]
     * on screen while transitioning smoothly to `1.0f` on focus with zero brightness dip.
     */
    fun targetRowDepthAlpha(
        isFocused: Boolean,
        isBrowsing: Boolean,
        signedDistance: Int,
    ): Float {
        if (isFocused || isBrowsing) return ACTIVE_LINE_LUMINANCE
        val effective = targetDistanceAlpha(
            isFocused = false,
            isBrowsing = false,
            signedDistance = signedDistance,
        )
        return (effective / KARAOKE_INACTIVE_ALPHA).coerceIn(0f, 1f)
    }

    /**
     * Target depth-of-field blur radius in pixels for a lyric row.
     * Any row at the focus position (`signedDistance == 0`, including an upcoming line anchored in
     * a pre-vocal gap before singing begins) or when [inactiveLineBlurEnabled] is `false` targets
     * `0px` so inactive lines stay crisp.
     */
    fun targetBlurRadiusPx(
        isSynced: Boolean,
        isFocused: Boolean,
        clearBlurImmediately: Boolean,
        signedDistance: Int,
        density: Float,
        inactiveLineBlurEnabled: Boolean = true,
    ): Float {
        if (!inactiveLineBlurEnabled || !isSynced || isFocused || clearBlurImmediately || signedDistance == 0) {
            return 0f
        }
        return blurRadiusPxForSignedDistance(
            signedDistance = signedDistance,
            density = density,
        )
    }

    /**
     * Compact GPU render blur curve in dp that preserves progressive depth steps while keeping the
     * maximum Skia blur kernel within [MAX_RENDER_BLUR_PX] (`18px`) on 3x–3.5x displays.
     */
    fun renderBlurRadiusDpForSignedDistance(signedDistance: Int): Float = when {
        signedDistance == 0 -> 0f
        signedDistance > 0 -> when (signedDistance) {
            1 -> 2.4f
            2 -> 3.6f
            3 -> 4.8f
            4 -> 5.4f
            else -> 6.0f
        }
        else -> when (-signedDistance) {
            1 -> 4.0f
            2 -> 5.2f
            else -> 5.8f
        }
    }

    /**
     * Target GPU depth-blur radius in pixels capped at [MAX_RENDER_BLUR_PX] (`18px`) for 120Hz.
     * Returns `0f` whenever [inactiveLineBlurEnabled] is `false`.
     */
    fun targetRenderBlurRadiusPx(
        isSynced: Boolean,
        isFocused: Boolean,
        clearBlurImmediately: Boolean,
        signedDistance: Int,
        density: Float,
        inactiveLineBlurEnabled: Boolean = true,
    ): Float {
        if (!inactiveLineBlurEnabled || !isSynced || isFocused || clearBlurImmediately || signedDistance == 0) {
            return 0f
        }
        return (renderBlurRadiusDpForSignedDistance(signedDistance) * density.coerceAtLeast(0f))
            .coerceAtMost(MAX_RENDER_BLUR_PX)
    }

    /**
     * Effective GPU depth-blur transition duration: keeps smooth asymmetric blur transitions on
     * focus-adjacent rows (`|signedDistance| < 3` or entering/exiting focus), while snapping far
     * peripheral rows (`|signedDistance| >= 3`) directly to avoid simultaneous multi-row Skia blur
     * FBO re-rasterization during 120Hz line-transition waves.
     */
    fun effectiveBlurTransitionDurationMs(
        wasFocused: Boolean,
        isFocused: Boolean,
        isBrowsing: Boolean,
        signedDistance: Int,
    ): Int {
        if (!wasFocused && !isFocused && !isBrowsing && abs(signedDistance) >= FAR_ROW_BLUR_DISTANCE_THRESHOLD) {
            return 0
        }
        return blurTransitionDurationMs(
            wasFocused = wasFocused,
            isFocused = isFocused,
            isBrowsing = isBrowsing,
            signedDistance = signedDistance,
        )
    }

    /**
     * Quantizes a GPU blur radius onto `1.5px` steps (`[0, 1.5, 3.0, ..., 18.0]`) so blurred rows
     * share at most 12 pre-cached `BlurEffect` instances while transitioning smoothly.
     */
    fun quantizeRenderBlurRadiusPx(radiusPx: Float): Float {
        if (!radiusPx.isFinite() || radiusPx <= 0f) return 0f
        val capped = radiusPx.coerceAtMost(MAX_RENDER_BLUR_PX)
        val step = (capped / RENDER_BLUR_STEP_PX).roundToInt()
        if (step <= 0) return 0f
        return (step * RENDER_BLUR_STEP_PX).coerceAtMost(MAX_RENDER_BLUR_PX)
    }

    /**
     * Distance-aware render blur quantization: preserves fine `1.5px` steps on focus-adjacent rows
     * (`|signedDistance| < 3`) and snaps far peripheral rows (`|signedDistance| >= 3`) onto `3.0px`
     * steps to reduce HWUI RenderEffect invalidations during rapid line transitions.
     */
    fun quantizeRenderBlurRadiusPxForDistance(
        radiusPx: Float,
        signedDistance: Int,
    ): Float {
        if (!radiusPx.isFinite() || radiusPx <= 0f) return 0f
        val stepPx = if (abs(signedDistance) >= FAR_ROW_BLUR_DISTANCE_THRESHOLD) {
            FAR_ROW_RENDER_BLUR_STEP_PX
        } else {
            RENDER_BLUR_STEP_PX
        }
        val capped = radiusPx.coerceAtMost(MAX_RENDER_BLUR_PX)
        val step = (capped / stepPx).roundToInt()
        if (step <= 0) return 0f
        return (step * stepPx).coerceAtMost(MAX_RENDER_BLUR_PX)
    }

    /**
     * Resolves the bottom viewport edge dissolve height in dp as bottom controls transition
     * between visible (`~72 dp`) and hidden fullscreen focus mode (`~132 dp`).
     */
    fun resolveBottomEdgeFadeDp(
        controlsVisibilityFraction: Float,
        fullscreenFadeDp: Float = BOTTOM_EDGE_FADE_FULLSCREEN_DP,
        controlsVisibleFadeDp: Float = BOTTOM_EDGE_FADE_CONTROLS_VISIBLE_DP,
    ): Float {
        val v = if (controlsVisibilityFraction.isFinite()) {
            controlsVisibilityFraction.coerceIn(0f, 1f)
        } else {
            0f
        }
        return fullscreenFadeDp + (controlsVisibleFadeDp - fullscreenFadeDp) * v
    }

    /**
     * Pulls the bottom controls alpha-dissolve range upward by [toolbarClearancePx] and widens the
     * fade lead by [extraFadeLeadPx] proportionally while controls are visible, ensuring lyrics
     * reach `alpha = 0f` strictly above the floating `[译][音][- +0.0s +][分享]` toolbar while
     * smoothly releasing back to full viewport height in Focus Mode.
     */
    fun resolveBottomControlsFadeRange(
        rawRange: ClosedFloatingPointRange<Float>,
        viewportHeightPx: Float,
        toolbarClearancePx: Float,
        extraFadeLeadPx: Float,
    ): ClosedFloatingPointRange<Float> {
        if (!viewportHeightPx.isFinite() || viewportHeightPx <= 0f) return 0f..0f
        val safeStart = if (rawRange.start.isFinite()) rawRange.start.coerceIn(0f, viewportHeightPx) else viewportHeightPx
        val safeEnd = if (rawRange.endInclusive.isFinite()) rawRange.endInclusive.coerceIn(safeStart, viewportHeightPx) else viewportHeightPx
        val visibilityFraction = ((viewportHeightPx - safeStart) / (viewportHeightPx * 0.25f).coerceAtLeast(1f))
            .coerceIn(0f, 1f)
        val clearance = toolbarClearancePx.coerceAtLeast(0f) * visibilityFraction
        val lead = extraFadeLeadPx.coerceAtLeast(0f) * visibilityFraction
        val adjustedEnd = (safeEnd - clearance).coerceIn(0f, viewportHeightPx)
        val bandHeight = ((safeEnd - safeStart) + lead).coerceAtLeast(0f)
        val adjustedStart = (adjustedEnd - bandHeight).coerceIn(0f, adjustedEnd)
        return adjustedStart..adjustedEnd
    }

    /**
     * Vertical placement spring stiffness (`165f` uniform near-critically damped asymptotic settle).
     */
    fun springStiffnessForDistance(distance: Int): Float =
        (SPRING_PLACEMENT_BASE_STIFFNESS - abs(distance) * SPRING_PLACEMENT_DISTANCE_SLOPE)
            .coerceAtLeast(SPRING_PLACEMENT_MIN_STIFFNESS)

    /**
     * Tempo-adaptive vertical scroll spring stiffness scaled by the interval between consecutive
     * lyric lines: keeps calibrated `165f` on relaxed phrasing (`>= 2500ms`) and smoothly tightens
     * up to `235f` on rapid-fire lines (`<= 300ms`) so fast tracks never lag behind vocals.
     */
    fun adaptiveSpringStiffness(lineIntervalMs: Long?): Float {
        if (lineIntervalMs == null || lineIntervalMs <= 0L) return SPRING_PLACEMENT_BASE_STIFFNESS
        if (lineIntervalMs >= SPRING_PLACEMENT_SLOW_INTERVAL_MS) return SPRING_PLACEMENT_BASE_STIFFNESS
        val clamped = lineIntervalMs.coerceIn(SPRING_PLACEMENT_FAST_INTERVAL_MS, SPRING_PLACEMENT_SLOW_INTERVAL_MS)
        val span = (SPRING_PLACEMENT_SLOW_INTERVAL_MS - SPRING_PLACEMENT_FAST_INTERVAL_MS).toFloat()
        val fastFactor = (1f - (clamped - SPRING_PLACEMENT_FAST_INTERVAL_MS).toFloat() / span).coerceIn(0f, 1f)
        return SPRING_PLACEMENT_BASE_STIFFNESS +
            (SPRING_PLACEMENT_MAX_ADAPTIVE_STIFFNESS - SPRING_PLACEMENT_BASE_STIFFNESS) * fastFactor * fastFactor
    }

    /**
     * Computes the time interval (ms) between [lineIndex] and the nearest preceding non-interlude line,
     * returning `null` if unavailable or non-positive.
     */
    fun lineIntervalBefore(lines: List<LyricLine>, lineIndex: Int): Long? {
        val current = lines.getOrNull(lineIndex) ?: return null
        if (current.isInterlude) return null
        for (i in (lineIndex - 1) downTo 0) {
            val prev = lines[i]
            if (!prev.isInterlude) {
                val delta = current.startTimeMs - prev.startTimeMs
                return delta.takeIf { it > 0L }
            }
        }
        return null
    }

    /**
     * Resolves the scroll target line index with a modest visual entry lead ([maxLeadMs], default
     * `260ms`) during active playback so the next line glides into the focus slot smoothly just
     * before singing begins, without pre-illuminating [LyricsFocusState.allIndices].
     */
    fun resolveScrollAnchorIndex(
        lines: List<LyricLine>,
        positionMs: Long,
        offsetMs: Long = 0L,
        isPlaying: Boolean = true,
        maxLeadMs: Long = DEFAULT_VISUAL_ENTRY_LEAD_MS,
        focusState: LyricsFocusState = resolveFocusState(lines, positionMs, offsetMs),
    ): Int {
        val baseIndex = focusState.firstIndex
        if (!isPlaying || maxLeadMs <= 0L || baseIndex !in lines.indices) return baseIndex

        val adjustedMs = positionMs + offsetMs
        val nextIndex = upcomingLineIndex(lines, adjustedMs)
        if (nextIndex !in lines.indices || nextIndex <= baseIndex) return baseIndex

        val nextLine = lines[nextIndex]
        if (nextLine.isInterlude) return baseIndex

        val timeUntilNext = nextLine.startTimeMs - adjustedMs
        if (timeUntilNext !in 1L..maxLeadMs) return baseIndex

        // Do not scroll away early if a currently active non-interlude line still sings significantly
        // past nextLine.startTimeMs (e.g. overlapping duet phrases).
        for (activeIdx in focusState.allIndices) {
            val activeLine = lines[activeIdx]
            if (activeLine.isInterlude) continue
            val activeEnd = effectiveEndMs(lines, activeIdx)
            if (activeEnd != Long.MAX_VALUE && activeEnd > nextLine.startTimeMs + 120L) {
                return baseIndex
            }
        }
        return nextIndex
    }

    /**
     * Exact top-to-bottom `+50ms` per-row wave cascade start delay during forward auto-advance:
     * - `d <= -1`: `0ms` (exiting line starts upward immediately at `t0`)
     * - `d = 0`: `+50ms` (sharpening begins at `t0`, upward travel follows 50ms later)
     * - `d = +1`: `+100ms`, `d = +2`: `+150ms`, ... capped at 8 steps (`400ms`).
     *
     * Returns `0L` whenever [isAutoAdvance] is `false` (manual browsing / snap / backward jump).
     */
    fun waveCascadeDelayMs(
        signedDistance: Int,
        isAutoAdvance: Boolean = true,
    ): Long {
        if (!isAutoAdvance) return 0L
        val step = (signedDistance + 1).coerceIn(0, WAVE_CASCADE_MAX_STEPS)
        return step * WAVE_CASCADE_STEP_DELAY_MS
    }

    /**
     * Returns `true` when the active lyric line advances naturally forward by 1–2 rows while the
     * lyrics viewport is active, not being manually scrolled, and motion is enabled.
     */
    fun shouldTriggerAutoAdvanceJelly(
        previousLineIndex: Int,
        nextLineIndex: Int,
        isActive: Boolean,
        isUserManuallyScrolling: Boolean,
        animationsDisabled: Boolean,
    ): Boolean = isActive &&
        !isUserManuallyScrolling &&
        !animationsDisabled &&
        previousLineIndex >= 0 &&
        nextLineIndex > previousLineIndex &&
        (nextLineIndex - previousLineIndex) <= 2

    /**
     * Computes the collective upward Q-jelly micro-bounce transform (`translationYDp`, `scaleX`,
     * `scaleY`) for a normalized spring [impulse] (`1f` at peak upward nudge, rebounding cleanly
     * around `0f` with slight underdamped cushion).
     */
    fun computeAutoAdvanceJellyTransform(impulse: Float): LyricsJellyTransform {
        val j = if (impulse.isFinite()) impulse.coerceIn(-0.45f, 1.25f) else 0f
        return LyricsJellyTransform(
            translationYDp = -j * LYRICS_JELLY_IMPULSE_Y_DP,
            scaleX = 1f - j * LYRICS_JELLY_IMPULSE_SCALE_X,
            scaleY = 1f + j * LYRICS_JELLY_IMPULSE_SCALE_Y,
        )
    }

    /**
     * Progressive depth-of-field blur radius in pixels: `min(distance, 4) * 3` (`0, 3, 6, 9, 12px`).
     */
    fun blurRadiusPxForDistance(
        distance: Int,
        blurDeltaPx: Float = BLUR_DELTA_PX,
    ): Float = min(abs(distance), MAX_BLUR_DISTANCE) * blurDeltaPx

    /**
     * Quantizes a blur radius in pixels onto the `0.5px` step grid (`BLUR_STEPS_PER_PX = 2`).
     */
    fun quantizeBlurRadiusPx(radiusPx: Float): Float {
        if (radiusPx <= 0f) return 0f
        val step = (radiusPx * BLUR_STEPS_PER_PX).roundToInt()
        return if (step <= 0) 0f else step.toFloat() / BLUR_STEPS_PER_PX
    }

    /**
     * Maps a blur radius in pixels to its 0-based quantized cache slot, or `-1` when crisp (`0px`).
     */
    fun blurCacheStepIndex(radiusPx: Float): Int {
        if (radiusPx <= 0f) return -1
        val step = (radiusPx * BLUR_STEPS_PER_PX).roundToInt()
        return if (step <= 0) -1 else step - 1
    }

    /**
     * Target RGB luminance multiplier: `1.0f` focused, `0.72f` browsing inactive, `0.40f` idle inactive.
     */
    fun targetLuminance(isFocused: Boolean, isBrowsing: Boolean): Float = when {
        isFocused -> ACTIVE_LINE_LUMINANCE
        isBrowsing -> BROWSING_INACTIVE_LINE_LUMINANCE
        else -> IDLE_INACTIVE_LINE_LUMINANCE
    }

    /**
     * Maps a luminance value in `[0.40f..1.0f]` to its quantized step in `0..96`.
     * Steps `>= LUMINANCE_STEPS` represent identity (`1.0f`, no `ColorFilter` needed).
     */
    fun luminanceStepIndex(luminance: Float): Int =
        ((luminance - IDLE_INACTIVE_LINE_LUMINANCE) * LUMINANCE_STEPS /
            (ACTIVE_LINE_LUMINANCE - IDLE_INACTIVE_LINE_LUMINANCE))
            .roundToInt()
            .coerceIn(0, LUMINANCE_STEPS)

    /**
     * Computes the RGB gain multiplier for a quantized luminance step in `0..96`.
     */
    fun luminanceGainForStep(step: Int): Float =
        IDLE_INACTIVE_LINE_LUMINANCE +
            (ACTIVE_LINE_LUMINANCE - IDLE_INACTIVE_LINE_LUMINANCE) *
            step.coerceIn(0, LUMINANCE_STEPS) / LUMINANCE_STEPS

    /**
     * Target scale for a lyric line row: `1.0f` focused vs `0.98f` unfocused.
     */
    fun targetLineScale(isFocused: Boolean): Float =
        if (isFocused) ACTIVE_LINE_SCALE else INACTIVE_LINE_SCALE

    /**
     * Decides whether a scroll jump from [fromIndex] to [toIndex] is far enough beyond the
     * visible viewport (`visibleLineCount + 2`) that it should snap-fade instead of spring-scroll.
     */
    fun shouldSnapScroll(
        fromIndex: Int,
        toIndex: Int,
        visibleLineCount: Int,
    ): Boolean {
        if (visibleLineCount <= 0 || fromIndex < 0 || toIndex < 0) return true
        return abs(toIndex - fromIndex) >= visibleLineCount + SNAP_SCROLL_EXTRA_LINES
    }

    /**
     * Resolves a syllable's upward lift rise duration from its active duration, clamped into
     * `[220ms, 650ms]` so fast syllables lift briskly and long notes glide smoothly.
     */
    fun karaokeLiftDurationMs(wordDurationMs: Long): Long =
        wordDurationMs.coerceIn(SYLLABLE_LIFT_MIN_DURATION_MS, SYLLABLE_LIFT_MAX_DURATION_MS)

    /**
     * Vertical syllable lift offset in dp during karaoke highlighting (currently `0f` because
     * upward word lift is disabled).
     */
    fun karaokeLiftOffsetDp(
        progress: Float,
        liftScale: Float = 1f,
    ): Float {
        val targetLift = -SYLLABLE_LIFT_DP * liftScale.coerceAtLeast(0f)
        if (progress <= 0f || targetLift == 0f) return 0f
        if (progress >= 1f) return targetLift

        val springTime = progress * SYLLABLE_LIFT_SPRING_RATE
        val remaining = (1f + springTime) * exp(-springTime)
        val tail = ((progress - SYLLABLE_LIFT_TAIL_START) / (1f - SYLLABLE_LIFT_TAIL_START))
            .coerceAtLeast(0f)
        val envelope = 1f - tail * tail * (3f - 2f * tail)
        return targetLift * (1f - remaining * envelope)
    }

    /**
     * Legacy pixel vertical syllable lift offset (currently `0f` because upward word lift is
     * disabled).
     */
    fun karaokeLiftOffsetPx(progress: Float): Float {
        if (progress <= 0f || SYLLABLE_LIFT_PX == 0f) return 0f
        if (progress >= 1f) return -SYLLABLE_LIFT_PX

        val springTime = progress * SYLLABLE_LIFT_SPRING_RATE
        val remaining = (1f + springTime) * exp(-springTime)
        val tail = ((progress - SYLLABLE_LIFT_TAIL_START) / (1f - SYLLABLE_LIFT_TAIL_START))
            .coerceAtLeast(0f)
        val envelope = 1f - tail * tail * (3f - 2f * tail)
        return -SYLLABLE_LIFT_PX * (1f - remaining * envelope)
    }

    /**
     * Staggered spring cascade start delay: `min(abs(rowIndex - activeIndex), 8) * 50L` ms.
     */
    fun cascadeDelayMs(rowIndex: Int, activeIndex: Int): Long {
        val distance = abs(rowIndex - activeIndex)
        return min(distance, CASCADE_MAX_DELAY_STEPS) * CASCADE_STEP_DELAY_MS
    }

    /**
     * Normalized sweep progress in `[0f, 1f]` for a single timed syllable or word span.
     */
    fun wordSweepProgress(
        positionMs: Long,
        startTimeMs: Long,
        endTimeMs: Long,
    ): Float {
        if (positionMs <= startTimeMs) return 0f
        if (positionMs >= endTimeMs) return 1f
        val duration = endTimeMs - startTimeMs
        if (duration <= 0L) return 1f
        return ((positionMs - startTimeMs).toFloat() / duration.toFloat()).coerceIn(0f, 1f)
    }

    /**
     * Subtle sinusoidal arch envelope `sin(PI * u)` in `[0f, 1f]` for active sweeping syllables.
     */
    fun activeSyllableGlowEnvelope(progress: Float): Float {
        val u = progress.coerceIn(0f, 1f).toDouble()
        if (u <= 0.0 || u >= 1.0) return 0f
        return sin(PI * u).toFloat().coerceIn(0f, 1f)
    }

    /** Glow blur radius in dp for active normal syllables (`0dp`, normal syllables stay sharp). */
    fun activeSyllableGlowBlurDp(progress: Float): Float =
        ACTIVE_SYLLABLE_GLOW_BLUR_DP * activeSyllableGlowEnvelope(progress)

    /** Glow alpha for active normal syllables (`0f`, normal syllables stay sharp). */
    fun activeSyllableGlowAlpha(progress: Float): Float =
        ACTIVE_SYLLABLE_GLOW_ALPHA * activeSyllableGlowEnvelope(progress)

    /**
     * Determines whether a syllable qualifies for restrained long-syllable optical bloom.
     */
    fun isLongSyllable(word: LyricWord): Boolean {
        if (word.durationMs < LONG_SYLLABLE_THRESHOLD_MS) return false
        val trimmed = word.text.trim()
        if (trimmed.isEmpty()) return false
        return trimmed.any { it.isLetterOrDigit() }
    }

    /**
     * Smooth sinusoidal arch envelope `sin(PI * u^0.85)` in `[0f, 1f]` for long-syllable emphasis.
     */
    fun longSyllableEnvelope(progress: Float): Float {
        val u = progress.coerceIn(0f, 1f).toDouble()
        if (u <= 0.0 || u >= 1.0) return 0f
        return sin(PI * u.pow(LONG_SYLLABLE_ENVELOPE_EXPONENT)).toFloat().coerceIn(0f, 1f)
    }

    /** Vertical float offset in dp for sustained syllables (currently `0f`, float disabled). */
    fun longSyllableFloatOffsetDp(progress: Float): Float =
        if (LONG_SYLLABLE_MAX_FLOAT_DP == 0f) 0f else LONG_SYLLABLE_MAX_FLOAT_DP * longSyllableEnvelope(progress)

    /** Scale multiplier for sustained syllables (currently `1.0f`, scale pop disabled). */
    fun longSyllableScale(progress: Float): Float =
        1f + LONG_SYLLABLE_MAX_SCALE_DELTA * longSyllableEnvelope(progress)

    /** Soft bloom blur radius in dp for sustained syllables (peaks at `6.0dp`). */
    fun longSyllableGlowBlurDp(progress: Float): Float =
        LONG_SYLLABLE_GLOW_BLUR_DP * longSyllableEnvelope(progress)

    /** Restrained additive glow alpha for sustained syllables (peaks at `0.11f`). */
    fun longSyllableGlowAlpha(progress: Float): Float =
        LONG_SYLLABLE_MAX_GLOW_ALPHA * longSyllableEnvelope(progress)

    /**
     * Zero-allocation variant of [interludeState] that writes all fields into [out] for per-frame
     * `Canvas` rendering with zero object or `Pair` allocations.
     */
    fun fillInterludeState(
        positionMs: Long,
        startTimeMs: Long,
        endTimeMs: Long,
        animationsEnabled: Boolean = true,
        out: MutableInterludeVisualState,
    ) {
        val durationMs = (endTimeMs - startTimeMs).coerceAtLeast(1L)
        val elapsedMs = (positionMs - startTimeMs).coerceIn(0L, durationMs)
        val progress = (elapsedMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)

        out.progress = progress
        out.alpha0 = dotSegmentAlpha(progress, 0f, 1f / 3f)
        out.alpha1 = dotSegmentAlpha(progress, 1f / 3f, 2f / 3f)
        out.alpha2 = dotSegmentAlpha(progress, 2f / 3f, 1f)

        if (animationsEnabled) {
            val basePhase =
                ((elapsedMs % INTERLUDE_BREATH_PERIOD_MS).toDouble() / INTERLUDE_BREATH_PERIOD_MS.toDouble()) * (2.0 * PI)
            val phaseShift = (2.0 * PI) / 3.0
            out.scale0 = breathingDotScale(basePhase)
            out.scale1 = breathingDotScale(basePhase - phaseShift)
            out.scale2 = breathingDotScale(basePhase - 2.0 * phaseShift)
        } else {
            out.scale0 = 1f
            out.scale1 = 1f
            out.scale2 = 1f
        }

        val remainingMs = (endTimeMs - positionMs).coerceAtLeast(0L)
        val exitWindow = min(INTERLUDE_PRE_VOCAL_EXIT_MS, durationMs / 2L).coerceAtLeast(1L)
        if (remainingMs >= exitWindow) {
            out.containerScale = 1f
            out.containerAlpha = 1f
        } else if (!animationsEnabled) {
            val linear = (remainingMs.toFloat() / exitWindow.toFloat()).coerceIn(0f, 1f)
            out.containerScale = linear
            out.containerAlpha = linear
        } else {
            val exitProgress = (1f - remainingMs.toFloat() / exitWindow.toFloat()).coerceIn(0f, 1f)
            if (exitProgress < 0.35f) {
                val t = exitProgress / 0.35f
                out.containerScale = 1f + (INTERLUDE_EXIT_PEAK_SCALE - 1f) * sin(t * (PI / 2.0)).toFloat()
                out.containerAlpha = 1f
            } else {
                val t = ((exitProgress - 0.35f) / 0.65f).coerceIn(0f, 1f)
                val eased = t * t
                out.containerScale = INTERLUDE_EXIT_PEAK_SCALE * (1f - eased)
                out.containerAlpha = (1f - eased).coerceIn(0f, 1f)
            }
        }
    }

    /**
     * Computes visual state for the three interlude dots (`[0..0.33, 0.33..0.66, 0.66..1.0]` fill,
     * `120°` phase-shifted wave breathing, and pre-vocal `380ms` pop-and-collapse exit curve).
     */
    fun interludeState(
        positionMs: Long,
        startTimeMs: Long,
        endTimeMs: Long,
        animationsEnabled: Boolean = true,
    ): InterludeVisualState {
        val scratch = MutableInterludeVisualState()
        fillInterludeState(
            positionMs = positionMs,
            startTimeMs = startTimeMs,
            endTimeMs = endTimeMs,
            animationsEnabled = animationsEnabled,
            out = scratch,
        )
        return InterludeVisualState(
            progress = scratch.progress,
            alpha0 = scratch.alpha0,
            alpha1 = scratch.alpha1,
            alpha2 = scratch.alpha2,
            scale0 = scratch.scale0,
            scale1 = scratch.scale1,
            scale2 = scratch.scale2,
            containerScale = scratch.containerScale,
            containerAlpha = scratch.containerAlpha,
        )
    }

    /**
     * Discrete depth-of-field table keyed by line distance `d = abs(rowIndex - activeIndex)`.
     */
    fun depthTierForDistance(distance: Int): LyricsDepthTier {
        val d = abs(distance)
        return when {
            d == 0 -> DEPTH_TIERS[0]
            d == 1 -> DEPTH_TIERS[1]
            d == 2 -> DEPTH_TIERS[2]
            d == 3 -> DEPTH_TIERS[3]
            d == 4 -> DEPTH_TIERS[4]
            else -> DEPTH_TIERS[5]
        }
    }

    private fun dotSegmentAlpha(progress: Float, segStart: Float, segEnd: Float): Float {
        val local = ((progress - segStart) / (segEnd - segStart)).coerceIn(0f, 1f)
        return INTERLUDE_DOT_MIN_ALPHA + (INTERLUDE_DOT_MAX_ALPHA - INTERLUDE_DOT_MIN_ALPHA) * local
    }

    private fun breathingDotScale(phaseRad: Double): Float {
        val wave = (0.5 + 0.5 * sin(phaseRad)).toFloat()
        return INTERLUDE_DOT_MIN_SCALE + (INTERLUDE_DOT_MAX_SCALE - INTERLUDE_DOT_MIN_SCALE) * wave
    }

    private val DEPTH_TIERS: List<LyricsDepthTier> = listOf(
        LyricsDepthTier(tierIndex = 0, blurDp = 0.0f, alpha = 1.00f),
        LyricsDepthTier(tierIndex = 1, blurDp = 2.8f, alpha = 0.18f),
        LyricsDepthTier(tierIndex = 2, blurDp = 4.2f, alpha = 0.14f),
        LyricsDepthTier(tierIndex = 3, blurDp = 6.0f, alpha = 0.11f),
        LyricsDepthTier(tierIndex = 4, blurDp = 8.0f, alpha = 0.09f),
        LyricsDepthTier(tierIndex = 5, blurDp = 10.0f, alpha = 0.07f),
    )
}

/**
 * Resolved playback focus snapshot: [firstIndex] is the scroll anchor target while [allIndices]
 * lists every currently singing line (supporting simultaneous duet vocals).
 */
@Immutable
data class LyricsFocusState(
    val firstIndex: Int,
    val allIndices: List<Int>,
)

/**
 * Immutable 5-tier depth-of-field parameters for a lyric line at a given distance from the active line.
 */
@Immutable
data class LyricsDepthTier(
    val tierIndex: Int,
    val blurDp: Float,
    val alpha: Float,
)

/**
 * Mutable scratch container for zero-allocation per-frame interlude dot rendering.
 */
class MutableInterludeVisualState {
    var progress: Float = 0f
    var alpha0: Float = 0f
    var alpha1: Float = 0f
    var alpha2: Float = 0f
    var scale0: Float = 1f
    var scale1: Float = 1f
    var scale2: Float = 1f
    var containerScale: Float = 1f
    var containerAlpha: Float = 1f
}

/**
 * Immutable per-frame visual snapshot for the three interlude dots.
 */
@Immutable
data class InterludeVisualState(
    val progress: Float,
    val alpha0: Float,
    val alpha1: Float,
    val alpha2: Float,
    val scale0: Float,
    val scale1: Float,
    val scale2: Float,
    val containerScale: Float,
    val containerAlpha: Float,
)

/**
 * Immutable collective micro-jelly viewport transform sampled in `graphicsLayer` on auto-advance.
 */
@Immutable
data class LyricsJellyTransform(
    val translationYDp: Float,
    val scaleX: Float,
    val scaleY: Float,
)
