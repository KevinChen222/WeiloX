package com.amplayer.navidrome.core.miniplayer

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.core.designsystem.motion.AmJellyPhysics

/**
 * Pure-Kotlin 120Hz visibility and horizontal clearance math for the resting MiniPlayer
 * title/artist/controls chrome during dynamic tall-card MiniPlayer <-> Now Playing morphs.
 *
 * Guarantees the hard zero-overlap invariant:
 * - On `COLLAPSING`, `computeDynamicMiniChromeAlpha(...) > 0f` implies the shrinking dynamic tall
 *   card has strictly cleared `textStartX` by at least `clearanceMarginPx` (symmetrically in LTR
 *   and RTL), followed by a smooth `smootherstep` reveal across `p in [0.18f, 0.03f]` (`~50-75ms`
 *   at 120Hz) that reaches `1.0f` cleanly before `finalizeCollapseHandoff()`.
 * - On `EXPANDING`, chrome begins at `1.0f` at rest (`p = 0f`) and clears smoothly ahead of the
 *   expanding card edge before the card touches the first character of the title.
 */
@Immutable
object MiniPlayerDynamicChromeMath {
    /** Progress where post-clearance MiniPlayer chrome fade-in starts on collapse (`alpha = 0f`). */
    const val COLLAPSE_CHROME_FADE_START_PROGRESS: Float = 0.18f

    /** Progress where post-clearance MiniPlayer chrome fade-in finishes on collapse (`alpha = 1f`). */
    const val COLLAPSE_CHROME_FADE_END_PROGRESS: Float = 0.03f

    /**
     * Default horizontal air cushion as a fraction of resting artwork-to-text gap (`~2.5-2.9dp`).
     * Combined with [DEFAULT_CLEARANCE_FADE_SPAN_GAP_FRACTION] (`0.30 + 0.50 = 0.80 < 1.0`), this
     * guarantees `clearanceRamp == 1.0f` at rest (`p = 0f`) with 20% headroom in both regular and
     * compact dock modes.
     */
    const val DEFAULT_CLEARANCE_MARGIN_GAP_FRACTION: Float = 0.30f

    /** Default horizontal clearance ramp span as a fraction of resting artwork-to-text gap. */
    const val DEFAULT_CLEARANCE_FADE_SPAN_GAP_FRACTION: Float = 0.50f

    fun defaultClearanceMarginPx(artworkGapPx: Float): Float =
        if (artworkGapPx.isFinite()) (artworkGapPx * DEFAULT_CLEARANCE_MARGIN_GAP_FRACTION).coerceAtLeast(0f) else 0f

    fun defaultClearanceFadeSpanPx(artworkGapPx: Float): Float =
        if (artworkGapPx.isFinite()) (artworkGapPx * DEFAULT_CLEARANCE_FADE_SPAN_GAP_FRACTION).coerceAtLeast(1f) else 1f

    /**
     * Computes the horizontal left coordinate (px) for the resting-width chrome `Row` inside
     * [containerRect], centering when wider and anchoring to the layout start edge (left in LTR,
     * right in RTL) while a compact dynamic outer vessel is still unfurling horizontally.
     */
    fun computeMiniChromeRowLeft(
        containerRect: Rect,
        rowWidthPx: Float,
        isRtl: Boolean = false,
    ): Float {
        val safeRowW = if (rowWidthPx.isFinite()) rowWidthPx.coerceAtLeast(0f) else 0f
        val extraW = containerRect.width - safeRowW
        return when {
            extraW >= 0f -> containerRect.left + extraW * 0.5f
            isRtl -> containerRect.right - safeRowW
            else -> containerRect.left
        }
    }

    /**
     * Computes the horizontal screen coordinate (px) where the MiniPlayer title/artist text column
     * begins inside the morphing outer vessel (`inOuterVessel == true`), matching `MorphMiniChromeLayer`
     * in both LTR and RTL layouts.
     */
    fun computeMiniChromeTextStartX(
        containerRect: Rect,
        rowWidthPx: Float,
        miniChromeStartPx: Float,
        isRtl: Boolean = false,
    ): Float {
        val safeRowW = if (rowWidthPx.isFinite()) rowWidthPx.coerceAtLeast(0f) else 0f
        val safeStart = if (miniChromeStartPx.isFinite()) miniChromeStartPx.coerceAtLeast(0f) else 0f
        val baseRowLeft = computeMiniChromeRowLeft(containerRect, safeRowW, isRtl)
        return if (isRtl) {
            baseRowLeft + safeRowW - safeStart
        } else {
            baseRowLeft + safeStart
        }
    }

    /**
     * Computes `[0f, 1f]` chrome opacity gated by horizontal clearance between the inner dynamic
     * tall card and [textStartX].
     *
     * Hard invariant:
     * - LTR (`isRtl == false`): `result > 0f => innerCardRightPx + clearanceMarginPx < textStartX`.
     * - RTL (`isRtl == true`): `result > 0f => innerCardLeftPx - clearanceMarginPx > textStartX`.
     */
    fun computeDynamicMiniChromeAlpha(
        progress: Float,
        direction: MiniPlayerMorphDirection,
        baseMiniChromeAlpha: Float,
        innerCardRightPx: Float,
        textStartX: Float,
        clearanceMarginPx: Float,
        fadeSpanPx: Float = (clearanceMarginPx * 0.85f).coerceAtLeast(1f),
        innerCardLeftPx: Float = Float.NaN,
        isRtl: Boolean = false,
    ): Float {
        val safeBase = if (baseMiniChromeAlpha.isFinite()) baseMiniChromeAlpha.coerceIn(0f, 1f) else 0f
        if (safeBase <= 0f || !textStartX.isFinite()) return 0f

        val cardFacingEdgePx = if (isRtl) innerCardLeftPx else innerCardRightPx
        if (!cardFacingEdgePx.isFinite()) return 0f

        val safeMargin = if (clearanceMarginPx.isFinite()) clearanceMarginPx.coerceAtLeast(0f) else 0f
        val safeFadeSpan = if (fadeSpanPx.isFinite()) fadeSpanPx.coerceAtLeast(1f) else 1f
        val clearancePx = if (isRtl) {
            (cardFacingEdgePx - safeMargin) - textStartX
        } else {
            textStartX - (cardFacingEdgePx + safeMargin)
        }
        if (clearancePx <= 0f) return 0f

        val clearanceRamp = AmJellyPhysics.smootherstep((clearancePx / safeFadeSpan).coerceIn(0f, 1f))
        if (direction == MiniPlayerMorphDirection.EXPANDING) {
            return (safeBase * clearanceRamp).coerceIn(0f, 1f)
        }

        val p = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
        val fadeWindow = (COLLAPSE_CHROME_FADE_START_PROGRESS - COLLAPSE_CHROME_FADE_END_PROGRESS)
            .coerceAtLeast(1e-4f)
        val progressFade = AmJellyPhysics.smootherstep(
            ((COLLAPSE_CHROME_FADE_START_PROGRESS - p) / fadeWindow).coerceIn(0f, 1f),
        )
        return (safeBase * clearanceRamp * progressFade).coerceIn(0f, 1f)
    }
}
