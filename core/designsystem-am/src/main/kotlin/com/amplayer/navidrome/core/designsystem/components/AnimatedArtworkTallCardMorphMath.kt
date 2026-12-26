package com.amplayer.navidrome.core.designsystem.components

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.util.lerp

/**
 * Direction of a unified tall-card dynamic artwork morph between full-bleed (`collapseProgress = 0f`)
 * and a compact 1:1 square artwork anchor (`collapseProgress = 1f`).
 */
enum class TallCardMorphDirection {
    /** Full-bleed tall card collapsing into a 1:1 square (`collapseProgress`: `0f -> 1f`). */
    COLLAPSE_TO_SQUARE,

    /** Compact 1:1 square expanding into a full-bleed tall card (`collapseProgress`: `1f -> 0f`). */
    EXPAND_TO_FULL_BLEED,
}

/**
 * Single-frame geometry and crossfade state shared across Now Playing sub-view morphs,
 * MiniPlayer expand/collapse, and AlbumZoom cached open/dismiss transitions.
 */
@Immutable
data class TallCardMorphFrame(
    val collapseProgress: Float,
    val direction: TallCardMorphDirection,
    val cardRect: Rect,
    val squareRect: Rect,
    val cornerRadiusDp: Float,
    val tallCardAlpha: Float,
    val squareArtworkAlpha: Float,
    val fullBleedChromeAlpha: Float,
    val tallCardContentScale: Float,
    val borderAlpha: Float,
)

/**
 * Pure-Kotlin tall-card rounded morph math for full-bleed dynamic cover transitions:
 * - One G2 rounded tall card interpolates between full-screen `startRect` (flush `0dp` when resting
 *   at `<= 0.001f`, detaching to `~44dp` display corners) and compact square `endRect` (`8dp`).
 * - Collapse (`0f -> 1f`): anchored `1:1` square fades IN over `[0.70, 0.96]`; tall card fades OUT
 *   over `[0.74, 0.98]`.
 * - Expand (`1f -> 0f`): tall card fades IN over `[0.85, 0.45]`; `1:1` square fades OUT over
 *   `[0.80, 0.42]`; full-bleed title/chrome reveals over `[0.35, 0.05]`.
 */
object AnimatedArtworkTallCardMorphMath {
    const val RESTING_FLUSH_EPSILON: Float = 0.001f
    const val CORNER_DETACH_RAMP_SPAN: Float = 0.025f
    const val DEFAULT_ACTIVE_START_CORNER_DP: Float = 44f
    const val DEFAULT_END_CORNER_DP: Float = 8f
    const val DEFAULT_END_BORDER_ALPHA: Float = 0.14f

    const val COLLAPSE_SQUARE_IN_START: Float = 0.70f
    const val COLLAPSE_SQUARE_IN_END: Float = 0.96f
    const val COLLAPSE_TALL_OUT_START: Float = 0.74f
    const val COLLAPSE_TALL_OUT_END: Float = 0.98f
    const val COLLAPSE_CHROME_OUT_END: Float = 0.28f

    const val EXPAND_TALL_IN_START: Float = 0.85f
    const val EXPAND_TALL_IN_END: Float = 0.45f
    const val EXPAND_SQUARE_OUT_START: Float = 0.80f
    const val EXPAND_SQUARE_OUT_END: Float = 0.42f
    const val EXPAND_CHROME_IN_START: Float = 0.35f
    const val EXPAND_CHROME_IN_END: Float = 0.05f

    /** Evaluates [TallCardMorphFrame] in collapse-progress coords (`0f` = full screen, `1f` = square). */
    fun evaluate(
        collapseProgress: Float,
        direction: TallCardMorphDirection,
        startRect: Rect,
        endRect: Rect,
        restingStartCornerDp: Float = 0f,
        activeStartCornerDp: Float = DEFAULT_ACTIVE_START_CORNER_DP,
        endCornerDp: Float = DEFAULT_END_CORNER_DP,
        endBorderAlpha: Float = DEFAULT_END_BORDER_ALPHA,
    ): TallCardMorphFrame {
        val p = sanitizeUnit(collapseProgress)
        val cardRect = Rect(
            left = lerp(startRect.left, endRect.left, p),
            top = lerp(startRect.top, endRect.top, p),
            right = lerp(startRect.right, endRect.right, p),
            bottom = lerp(startRect.bottom, endRect.bottom, p),
        )
        val squareSide = minOf(cardRect.width, cardRect.height).coerceAtLeast(0f)
        val squareRect = Rect(cardRect.left, cardRect.top, cardRect.left + squareSide, cardRect.top + squareSide)
        val cornerRadiusDp = computeCornerRadiusDp(p, restingStartCornerDp, activeStartCornerDp, endCornerDp)
        val tallCardAlpha: Float
        val squareArtworkAlpha: Float
        val fullBleedChromeAlpha: Float
        when (direction) {
            TallCardMorphDirection.COLLAPSE_TO_SQUARE -> {
                squareArtworkAlpha = smoothRange(p, COLLAPSE_SQUARE_IN_START, COLLAPSE_SQUARE_IN_END)
                tallCardAlpha = 1f - smoothRange(p, COLLAPSE_TALL_OUT_START, COLLAPSE_TALL_OUT_END)
                fullBleedChromeAlpha = 1f - smoothRange(p, 0f, COLLAPSE_CHROME_OUT_END)
            }
            TallCardMorphDirection.EXPAND_TO_FULL_BLEED -> {
                tallCardAlpha = smoothRangeDescending(p, EXPAND_TALL_IN_START, EXPAND_TALL_IN_END)
                squareArtworkAlpha = 1f - smoothRangeDescending(p, EXPAND_SQUARE_OUT_START, EXPAND_SQUARE_OUT_END)
                fullBleedChromeAlpha = smoothRangeDescending(p, EXPAND_CHROME_IN_START, EXPAND_CHROME_IN_END)
            }
        }
        val safeStartW = startRect.width.coerceAtLeast(1f)
        val safeStartH = startRect.height.coerceAtLeast(1f)
        val contentScale = maxOf(cardRect.width / safeStartW, cardRect.height / safeStartH).coerceAtLeast(0.01f)
        val borderAlpha = (endBorderAlpha.coerceIn(0f, 1f) * squareArtworkAlpha).coerceIn(0f, 1f)
        return TallCardMorphFrame(
            collapseProgress = p,
            direction = direction,
            cardRect = cardRect,
            squareRect = squareRect,
            cornerRadiusDp = cornerRadiusDp,
            tallCardAlpha = tallCardAlpha.coerceIn(0f, 1f),
            squareArtworkAlpha = squareArtworkAlpha.coerceIn(0f, 1f),
            fullBleedChromeAlpha = fullBleedChromeAlpha.coerceIn(0f, 1f),
            tallCardContentScale = contentScale,
            borderAlpha = borderAlpha,
        )
    }

    /** Convenience wrapper for open-progress coords (`0f` = square [endRect], `1f` = full screen [startRect]). */
    fun evaluateFromOpenProgress(
        openProgress: Float,
        isOpening: Boolean,
        startRect: Rect,
        endRect: Rect,
        restingStartCornerDp: Float = 0f,
        activeStartCornerDp: Float = DEFAULT_ACTIVE_START_CORNER_DP,
        endCornerDp: Float = DEFAULT_END_CORNER_DP,
        endBorderAlpha: Float = DEFAULT_END_BORDER_ALPHA,
    ): TallCardMorphFrame = evaluate(
        collapseProgress = 1f - sanitizeUnit(openProgress),
        direction = if (isOpening) TallCardMorphDirection.EXPAND_TO_FULL_BLEED else TallCardMorphDirection.COLLAPSE_TO_SQUARE,
        startRect = startRect,
        endRect = endRect,
        restingStartCornerDp = restingStartCornerDp,
        activeStartCornerDp = activeStartCornerDp,
        endCornerDp = endCornerDp,
        endBorderAlpha = endBorderAlpha,
    )

    /** Computes tall-card corner radius in dp (`0dp` flush when `<= 0.001f`, `~44dp -> 8dp` in flight). */
    fun computeCornerRadiusDp(
        collapseProgress: Float,
        restingStartCornerDp: Float = 0f,
        activeStartCornerDp: Float = DEFAULT_ACTIVE_START_CORNER_DP,
        endCornerDp: Float = DEFAULT_END_CORNER_DP,
    ): Float {
        val p = sanitizeUnit(collapseProgress)
        val safeRest = restingStartCornerDp.coerceAtLeast(0f)
        if (p <= RESTING_FLUSH_EPSILON) return safeRest
        val flightCorner = lerp(activeStartCornerDp.coerceAtLeast(0f), endCornerDp.coerceAtLeast(0f), p)
        val detachT = smoothRange(p, RESTING_FLUSH_EPSILON, RESTING_FLUSH_EPSILON + CORNER_DETACH_RAMP_SPAN)
        return lerp(safeRest, flightCorner, detachT).coerceAtLeast(0f)
    }

    /**
     * Unified 1:1 shared-cover alpha multiplier for open-progress transitions (`0f` = square,
     * `1f` = full-bleed) covering cached opening, dragging/canceling, and closing.
     */
    fun computeDynamicSharedCoverAlpha(
        openProgress: Float,
        dynamicBlend: Float,
        isOpening: Boolean,
        isDraggingOrCanceling: Boolean,
        isClosing: Boolean,
    ): Float {
        val blend = sanitizeUnit(dynamicBlend)
        if (blend <= AnimatedArtworkTransitionMath.VISIBLE_THRESHOLD) return 1f
        val collapse = 1f - sanitizeUnit(openProgress)
        val squareAlpha = when {
            isDraggingOrCanceling -> 0f
            isOpening -> 1f - smoothRangeDescending(collapse, EXPAND_SQUARE_OUT_START, EXPAND_SQUARE_OUT_END)
            isClosing -> smoothRange(collapse, COLLAPSE_SQUARE_IN_START, COLLAPSE_SQUARE_IN_END)
            else -> return 1f
        }
        return (1f - AnimatedArtworkTransitionMath.smoothstep(blend) * (1f - squareAlpha)).coerceIn(0f, 1f)
    }

    /** Unified tall-card alpha in open-progress coords (`0f` = square, `1f` = full-bleed). */
    fun computeDynamicTallCardAlpha(
        openProgress: Float,
        dynamicBlend: Float,
        isOpening: Boolean,
        isDraggingOrCanceling: Boolean,
        isClosing: Boolean,
    ): Float {
        val blend = sanitizeUnit(dynamicBlend)
        if (blend <= AnimatedArtworkTransitionMath.VISIBLE_THRESHOLD) return 0f
        val collapse = 1f - sanitizeUnit(openProgress)
        val tallAlpha = when {
            isDraggingOrCanceling -> 1f
            isOpening -> smoothRangeDescending(collapse, EXPAND_TALL_IN_START, EXPAND_TALL_IN_END)
            isClosing -> 1f - smoothRange(collapse, COLLAPSE_TALL_OUT_START, COLLAPSE_TALL_OUT_END)
            else -> 1f
        }
        return (AnimatedArtworkTransitionMath.smoothstep(blend) * tallAlpha).coerceIn(0f, 1f)
    }

    private fun sanitizeUnit(value: Float): Float = if (value.isFinite()) value.coerceIn(0f, 1f) else 0f

    private fun smoothRange(x: Float, start: Float, end: Float): Float =
        if (end <= start) (if (x >= end) 1f else 0f) else AnimatedArtworkTransitionMath.smoothstep(((x - start) / (end - start)).coerceIn(0f, 1f))

    private fun smoothRangeDescending(x: Float, highStart: Float, lowEnd: Float): Float =
        if (highStart <= lowEnd) (if (x <= lowEnd) 1f else 0f) else AnimatedArtworkTransitionMath.smoothstep(((highStart - x) / (highStart - lowEnd)).coerceIn(0f, 1f))
}
