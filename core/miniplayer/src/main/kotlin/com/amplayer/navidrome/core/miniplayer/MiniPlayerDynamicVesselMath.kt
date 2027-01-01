package com.amplayer.navidrome.core.miniplayer

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.util.lerp
import com.amplayer.navidrome.core.designsystem.motion.AmJellyPhysics

/**
 * Single-frame geometry for the dynamic tall-card mode's dedicated outer Liquid Glass capsule.
 * Decouples dynamic morph vessel framing from static `MiniPlayerMorphEngine.containerRect` so
 * mid-collapse never reveals a 450-550px frosted slab above the track list.
 */
@Immutable
data class DynamicOuterVesselGeometry(
    val rect: Rect,
    val cornerPx: Float,
)

/**
 * Pure-Kotlin 120Hz outer-capsule unfurling and size-coupled squircle corner math for dynamic
 * tall-card MiniPlayer <-> Now Playing morphs.
 */
@Immutable
object MiniPlayerDynamicVesselMath {
    /** Progress where the dynamic collapse outer glass capsule begins fading in (`alpha = 0f`). */
    const val DYNAMIC_COLLAPSE_VESSEL_START_PROGRESS: Float = 0.26f

    /** Progress where the dynamic collapse outer glass capsule reaches full opacity (`alpha = 1f`). */
    const val DYNAMIC_COLLAPSE_VESSEL_END_PROGRESS: Float = 0.08f

    /** Silent pre-mount threshold so the `0.5x` backdrop blur bakes ahead of `0.26f` capsule reveal. */
    const val DYNAMIC_COLLAPSE_VESSEL_PREMOUNT_PROGRESS: Float = 0.34f

    /**
     * Hard upper ratio of `cardCornerPx / min(width, height)` during flight so shrinking thumbnails
     * stay crisp Apple Music squircles and never distort into `0.50` circles (`6.5dp / 32dp = 0.203`).
     */
    const val MAX_DYNAMIC_CARD_CORNER_RATIO: Float = 0.24f

    /** Hard ceiling on dynamic collapse outer vessel height relative to resting `miniContainerRect`. */
    const val DYNAMIC_COLLAPSE_VESSEL_MAX_HEIGHT_MULTIPLIER: Float = 1.18f

    /** Start progress where the compact collapse vessel begins unfurling horizontally (`vT = 0f`). */
    const val DYNAMIC_COLLAPSE_VESSEL_GEOMETRY_START_PROGRESS: Float = 0.28f

    /** Progress span over which the collapse vessel settles to exact `miniContainerRect` (`0.28 -> 0.06`). */
    const val DYNAMIC_COLLAPSE_VESSEL_GEOMETRY_SPAN: Float = 0.22f

    /** Initial height multiplier at capsule emergence (`p = 0.28f`), strictly below `1.18x`. */
    const val DYNAMIC_COLLAPSE_VESSEL_INITIAL_HEIGHT_MULTIPLIER: Float = 1.14f

    /** Minimum horizontal unfurl width fraction anchored to the arriving thumbnail side. */
    const val DYNAMIC_COLLAPSE_VESSEL_MIN_WIDTH_FRACTION: Float = 0.72f

    /** Soft vertical lift ceiling while the capsule dissolves during early dynamic expand (`p <= 0.22f`). */
    const val DYNAMIC_EXPAND_VESSEL_MAX_HEIGHT_MULTIPLIER: Float = 1.18f

    /**
     * Computes the dedicated outer Liquid Glass vessel rect and pill corner radius for dynamic
     * tall-card mode:
     * - `COLLAPSING`: remains compact (`<= 1.18x` resting height, never `550px`), anchors cleanly
     *   to the dock/mini slot with [coverDipYPx] cushion (`bottom <= fullContainerRect.bottom`),
     *   and unfurls symmetrically from the arriving thumbnail side across `p in [0.28f, 0.06f]`
     *   (left-anchored in LTR, right-anchored in RTL).
     * - `EXPANDING`: starts at exact `miniContainerRect` (`p = 0f`) and lifts gently up to
     *   `1.18x` resting height (`<= 1.25x`) across `p in [0f, 0.22f]` while fading out cleanly.
     */
    fun computeDynamicOuterVesselGeometry(
        rawProgress: Float,
        direction: MiniPlayerMorphDirection,
        miniContainerRect: Rect,
        miniArtworkRect: Rect,
        innerCardRect: Rect,
        miniCornerRadiusPx: Float,
        coverDipYPx: Float = 0f,
        isRtl: Boolean = false,
        fullContainerRect: Rect? = null,
    ): DynamicOuterVesselGeometry {
        val p = AmJellyPhysics.decomposeOvershoot(rawProgress).clamped
        val miniW = sanitizePositive(miniContainerRect.width)
        val miniH = sanitizePositive(miniContainerRect.height)
        val miniLeft = sanitizeCoord(miniContainerRect.left)
        val miniRight = (miniLeft + miniW).coerceAtLeast(miniLeft + 1f)
        val miniBottom = sanitizeCoord(miniContainerRect.bottom)
        val safeMiniCorner = if (miniCornerRadiusPx.isFinite() && miniCornerRadiusPx > 0f) {
            miniCornerRadiusPx
        } else {
            miniH * 0.5f
        }
        val safeDip = if (coverDipYPx.isFinite()) coverDipYPx.coerceAtLeast(0f) else 0f
        val minTop = fullContainerRect?.top?.takeIf { it.isFinite() } ?: Float.NEGATIVE_INFINITY
        val maxBottom = fullContainerRect?.bottom?.takeIf { it.isFinite() } ?: Float.POSITIVE_INFINITY

        val rect = if (direction == MiniPlayerMorphDirection.COLLAPSING) {
            val vT = AmJellyPhysics.smootherstep(
                ((DYNAMIC_COLLAPSE_VESSEL_GEOMETRY_START_PROGRESS - p) / DYNAMIC_COLLAPSE_VESSEL_GEOMETRY_SPAN)
                    .coerceIn(0f, 1f),
            )
            val maxH = miniH * DYNAMIC_COLLAPSE_VESSEL_MAX_HEIGHT_MULTIPLIER
            val h = lerp(miniH * DYNAMIC_COLLAPSE_VESSEL_INITIAL_HEIGHT_MULTIPLIER, miniH, vT)
                .coerceIn(1f, maxH)
            val bottom = (miniBottom + safeDip).coerceAtMost(maxBottom)
            val top = (bottom - h).coerceAtLeast(minTop)

            val rawInset = if (isRtl) {
                miniRight - sanitizeCoord(miniArtworkRect.right)
            } else {
                sanitizeCoord(miniArtworkRect.left) - miniLeft
            }
            val sideInset = rawInset.coerceIn(0f, miniW * 0.25f)

            if (isRtl) {
                val right = miniRight
                val cardLeft = sanitizeCoord(innerCardRect.left)
                val startLeft = minOf(
                    cardLeft - sideInset,
                    miniRight - miniW * DYNAMIC_COLLAPSE_VESSEL_MIN_WIDTH_FRACTION,
                ).coerceIn(miniLeft, (right - 1f).coerceAtLeast(miniLeft))
                val left = lerp(startLeft, miniLeft, vT)
                    .coerceIn(miniLeft, (right - 1f).coerceAtLeast(miniLeft))
                Rect(left = left, top = top, right = right, bottom = bottom.coerceAtLeast(top + 1f))
            } else {
                val left = miniLeft
                val cardRight = sanitizeCoord(innerCardRect.right)
                val startRight = maxOf(
                    cardRight + sideInset,
                    miniLeft + miniW * DYNAMIC_COLLAPSE_VESSEL_MIN_WIDTH_FRACTION,
                ).coerceIn((left + 1f).coerceAtMost(miniRight), miniRight)
                val right = lerp(startRight, miniRight, vT)
                    .coerceIn((left + 1f).coerceAtMost(miniRight), miniRight)
                Rect(left = left, top = top, right = right, bottom = bottom.coerceAtLeast(top + 1f))
            }
        } else {
            val expandSpan = MiniPlayerDynamicMorphMath.OUTER_VESSEL_EXPAND_END.coerceAtLeast(1e-4f)
            val eT = AmJellyPhysics.smootherstep((p / expandSpan).coerceIn(0f, 1f))
            val h = lerp(miniH, miniH * DYNAMIC_EXPAND_VESSEL_MAX_HEIGHT_MULTIPLIER, eT)
                .coerceAtLeast(1f)
            val bottom = miniBottom.coerceAtMost(maxBottom)
            val top = (bottom - h).coerceAtLeast(minTop)
            val fullLeft = fullContainerRect?.left?.takeIf { it.isFinite() } ?: miniLeft
            val fullRight = fullContainerRect?.right?.takeIf { it.isFinite() } ?: miniRight
            val left = lerp(miniLeft, fullLeft, eT * 0.12f)
            val right = lerp(miniRight, fullRight, eT * 0.12f).coerceAtLeast(left + 1f)
            Rect(left = left, top = top, right = right, bottom = bottom.coerceAtLeast(top + 1f))
        }

        val maxCorner = (minOf(rect.width, rect.height) * 0.5f).coerceAtLeast(0f)
        val cornerPx = safeMiniCorner.coerceIn(0f, maxCorner)
        return DynamicOuterVesselGeometry(rect = rect, cornerPx = cornerPx)
    }

    /**
     * Size-coupled hardware corner radius for the dynamic tall card. Interpolates from resting
     * `6.5dp` to `screenCornerRadiusPx` by actual rendered `min(w, h)` rather than raw `p`,
     * flattens smoothly to `0f` across `p in [0.80f, 1.00f]`, and enforces the hard squircle cap
     * `max(miniCornerPx, min(w, h) * 0.24f)` to eliminate circular thumbnail distortion.
     */
    fun computeSizeCoupledDynamicCardCornerPx(
        progress: Float,
        innerCardRect: Rect,
        miniArtworkRect: Rect,
        fullContainerRect: Rect,
        screenCornerRadiusPx: Float,
        densityPxPerDp: Float,
        upperBreach: Float = 0f,
        isDragging: Boolean = false,
    ): Float {
        val p = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
        val safeUpperBreach = if (upperBreach.isFinite()) upperBreach.coerceAtLeast(0f) else 0f
        if (p >= 1f && !isDragging && safeUpperBreach <= 0.0005f) return 0f

        val dp = if (densityPxPerDp.isFinite()) densityPxPerDp.coerceAtLeast(1f) else 1f
        val miniCornerPx = MiniPlayerMorphEngine.MINI_ARTWORK_CORNER_DP * dp
        val safeScreenCornerPx = if (screenCornerRadiusPx.isFinite()) screenCornerRadiusPx.coerceAtLeast(0f) else 0f

        val curMin = minOf(sanitizeNonNegative(innerCardRect.width), sanitizeNonNegative(innerCardRect.height))
        val miniMin = minOf(sanitizePositive(miniArtworkRect.width), sanitizePositive(miniArtworkRect.height))
        val fullMin = minOf(sanitizePositive(fullContainerRect.width), sanitizePositive(fullContainerRect.height))
            .coerceAtLeast(miniMin + 1f)

        val sizeT = ((curMin - miniMin) / (fullMin - miniMin)).coerceIn(0f, 1f)
        val baseCorner = lerp(miniCornerPx, safeScreenCornerPx, AmJellyPhysics.smoothstep(sizeT))
        val flushStart = MiniPlayerDynamicMorphMath.CORNER_FLUSH_START_PROGRESS
        val rawCorner = if (p <= flushStart) {
            baseCorner
        } else {
            val flushSpan = (1f - flushStart).coerceAtLeast(1e-4f)
            val flushT = AmJellyPhysics.smoothstep(((p - flushStart) / flushSpan).coerceIn(0f, 1f))
            lerp(baseCorner, 0f, flushT)
        }

        val maxSquircleCorner = maxOf(miniCornerPx, curMin * MAX_DYNAMIC_CARD_CORNER_RATIO)
        val maxLegalCorner = minOf(maxSquircleCorner, curMin * 0.45f).coerceAtLeast(0f)
        return rawCorner.coerceIn(0f, maxLegalCorner)
    }

    /** Synthesizes a compact resting pill rect when legacy callers omit `miniContainerRect`. */
    internal fun inferFallbackMiniContainerRect(
        miniArtworkRect: Rect,
        fullContainerRect: Rect,
        densityPxPerDp: Float,
    ): Rect {
        val dp = if (densityPxPerDp.isFinite()) densityPxPerDp.coerceAtLeast(1f) else 1f
        val padV = 8f * dp
        val marginH = 16f * dp
        val fullL = sanitizeCoord(fullContainerRect.left)
        val fullT = sanitizeCoord(fullContainerRect.top)
        val fullR = sanitizeCoord(fullContainerRect.right).coerceAtLeast(fullL + 1f)
        val fullB = sanitizeCoord(fullContainerRect.bottom).coerceAtLeast(fullT + 1f)
        val left = minOf(sanitizeCoord(miniArtworkRect.left) - padV, fullL + marginH).coerceIn(fullL, fullR - 1f)
        val right = maxOf(sanitizeCoord(miniArtworkRect.right) + padV, fullR - marginH).coerceIn(left + 1f, fullR)
        val top = (sanitizeCoord(miniArtworkRect.top) - padV).coerceIn(fullT, fullB - 1f)
        val bottom = (sanitizeCoord(miniArtworkRect.bottom) + padV).coerceIn(top + 1f, fullB)
        return Rect(left = left, top = top, right = right, bottom = bottom)
    }

    private fun sanitizePositive(value: Float): Float =
        if (value.isFinite()) value.coerceAtLeast(1f) else 1f

    private fun sanitizeNonNegative(value: Float): Float =
        if (value.isFinite()) value.coerceAtLeast(0f) else 0f

    private fun sanitizeCoord(value: Float): Float =
        if (value.isFinite()) value else 0f
}
