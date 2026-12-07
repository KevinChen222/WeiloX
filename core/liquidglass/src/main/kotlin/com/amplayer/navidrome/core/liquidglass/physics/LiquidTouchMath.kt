package com.amplayer.navidrome.core.liquidglass.physics

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidPhysicsDefaults
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.tanh

/**
 * Gesture disambiguation outcome for an interactive Liquid Glass button inside a vertically
 * scrollable container such as `LazyColumn`.
 */
@Immutable
enum class GestureResolution {
    UNDECIDED,
    LOCK_GLASS_DRAG,
    YIELD_TO_SCROLL,
}

/**
 * Tunable physical response parameters for directional Liquid Glass buttons.
 * Separates 4 motion channels so fingertip highlight, glass silhouette deformation,
 * damped body translation, and crisp foreground content parallax each move with distinct authority.
 */
@Immutable
data class LiquidPhysicsParams(
    val pressSwell: Float = LiquidPhysicsDefaults.Default.pressSwell,
    val maxDirectionalStretch: Float = LiquidPhysicsDefaults.Default.maxDirectionalStretch,
    val crossAxisThinning: Float = LiquidPhysicsDefaults.Default.crossAxisThinning,
    val maxTranslationXPx: Float = 36f,
    val maxTranslationYPx: Float = 27f,
    val translationDecayPx: Float = 120f,
    val stretchDecayPx: Float = 105f,
    val contentParallaxRatio: Float = LiquidPhysicsDefaults.Default.contentParallaxRatio,
    val reducedMotionScale: Float = LiquidPhysicsDefaults.Default.reducedMotionScale,
    val densityPx: Float = 1f,
) {
    companion object {
        val Default: LiquidPhysicsParams = LiquidPhysicsParams()

        fun forDensity(
            density: Density,
            defaults: LiquidPhysicsDefaults = LiquidPhysicsDefaults.Default,
        ): LiquidPhysicsParams = with(density) {
            LiquidPhysicsParams(
                pressSwell = defaults.pressSwell,
                maxDirectionalStretch = defaults.maxDirectionalStretch,
                crossAxisThinning = defaults.crossAxisThinning,
                maxTranslationXPx = defaults.maxTranslationXDp.dp.toPx(),
                maxTranslationYPx = defaults.maxTranslationYDp.dp.toPx(),
                translationDecayPx = defaults.translationDecayDp.dp.toPx(),
                stretchDecayPx = defaults.stretchDecayDp.dp.toPx(),
                contentParallaxRatio = defaults.contentParallaxRatio,
                reducedMotionScale = defaults.reducedMotionScale,
                densityPx = density.density.coerceAtLeast(0.5f),
            )
        }
    }
}

/**
 * Frame-evaluated directional deformation & optical highlight state computed by
 * [LiquidTouchMath.computeDeformation].
 */
@Immutable
data class LiquidDeformation(
    val translationX: Float,
    val translationY: Float,
    val scaleX: Float,
    val scaleY: Float,
    val pivotX: Float,
    val pivotY: Float,
    val contentOffsetX: Float,
    val contentOffsetY: Float,
    val highlightCenterX: Float,
    val highlightCenterY: Float,
    val highlightAngleDeg: Float,
    val highlightIntensity: Float,
    val edgeBoost: Float,
    val dragRatio: Float,
    val glowDispersion: Float = 0f,
) {
    companion object {
        val Rest: LiquidDeformation = LiquidDeformation(
            translationX = 0f,
            translationY = 0f,
            scaleX = 1f,
            scaleY = 1f,
            pivotX = 0.5f,
            pivotY = 0.5f,
            contentOffsetX = 0f,
            contentOffsetY = 0f,
            highlightCenterX = 0f,
            highlightCenterY = 0f,
            highlightAngleDeg = 45f,
            highlightIntensity = 0f,
            edgeBoost = 0f,
            dragRatio = 0f,
            glowDispersion = 0f,
        )
    }
}

/**
 * Pure Kotlin math governing Liquid Glass interactive touch highlights, directional glass
 * silhouette deformation, bounded damped body translation, fingertip coordinate compensation,
 * and scroll-vs-drag disambiguation. Zero Android framework dependencies for fast JVM unit tests.
 */
@Immutable
object LiquidTouchMath {
    const val DEFAULT_HOLD_LOCK_DELAY_MS: Long = 130L
    const val DEFAULT_VERTICAL_SLOPE_RATIO: Float = 1.25f
    const val MAX_CONTENT_PARALLAX_RATIO: Float = 0.30f
    const val FLEX_MIN_DIMENSION_DP: Float = 44f
    const val FLEX_MAX_DIMENSION_DP: Float = 160f
    const val FLEX_SMALL_STRETCH_CAP: Float = 0.12f
    const val FLEX_LARGE_STRETCH_CAP: Float = 0.02f
    const val GLOW_MIN_RADIUS_DP: Float = 40f
    const val GLOW_MAX_RADIUS_DP: Float = 160f
    const val GLOW_RELEASE_DISPERSION_SCALE: Float = 2.2f

    /**
     * Size-adaptive stretch factor aligned with iOS 26 / Mochi `GlassFlex`:
     * interpolates smoothly between compact `44.dp` buttons (`1.0f`, full 12% flex envelope)
     * and large `>= 160.dp` controls (`0.1667f`, restrained 2% flex envelope) so wide controls
     * deform subtly without distorting proportions.
     */
    fun computeSizeAdaptiveStretchFactor(longEdgeDp: Float): Float {
        if (!longEdgeDp.isFinite() || longEdgeDp <= 0f) return 1f
        val t = ((longEdgeDp - FLEX_MIN_DIMENSION_DP) / (FLEX_MAX_DIMENSION_DP - FLEX_MIN_DIMENSION_DP))
            .coerceIn(0f, 1f)
        val cap = FLEX_SMALL_STRETCH_CAP + (FLEX_LARGE_STRETCH_CAP - FLEX_SMALL_STRETCH_CAP) * t
        return (cap / FLEX_SMALL_STRETCH_CAP).coerceIn(FLEX_LARGE_STRETCH_CAP / FLEX_SMALL_STRETCH_CAP, 1f)
    }

    /**
     * Computes fingertip radial highlight radius aligned with Mochi `MochiGlowDefaults.radius`
     * (`short * 1.2 + long * 0.15`, clamped to `40..160.dp`) plus `GlassGlowState`-aligned
     * outward radial dispersion during release fade (`1.0x -> 2.2x`).
     */
    fun computeMochiAlignedGlowRadius(
        widthPx: Float,
        heightPx: Float,
        densityPx: Float,
        glowDispersion: Float = 0f,
    ): Float {
        if (!widthPx.isFinite() || !heightPx.isFinite() || widthPx <= 0f || heightPx <= 0f) {
            return GLOW_MIN_RADIUS_DP
        }
        val safeDensity = if (densityPx.isFinite() && densityPx > 0f) densityPx else 1f
        val short = minOf(widthPx, heightPx)
        val long = maxOf(widthPx, heightPx)
        val minPx = GLOW_MIN_RADIUS_DP * safeDensity
        val maxPx = GLOW_MAX_RADIUS_DP * safeDensity
        val baseRadius = (short * 1.2f + long * 0.15f).coerceIn(minPx, maxPx)
        val safeDispersion = if (glowDispersion.isFinite()) glowDispersion.coerceIn(0f, 1f) else 0f
        val dispersionScale = 1f + (GLOW_RELEASE_DISPERSION_SCALE - 1f) * safeDispersion
        return baseRadius * dispersionScale
    }

    /**
     * Smoothly saturating hyperbolic-tangent displacement (`maxShift * tanh(delta / decay)`).
     * Strictly bounded inside `(-maxShiftPx, +maxShiftPx)` regardless of drag distance.
     */
    fun computeDampedTranslation(
        deltaPx: Float,
        maxShiftPx: Float,
        decayPx: Float,
    ): Float {
        if (!deltaPx.isFinite() || !maxShiftPx.isFinite() || !decayPx.isFinite()) return 0f
        if (maxShiftPx <= 0f || decayPx <= 0f) return 0f
        return maxShiftPx * tanh((deltaPx / decayPx).toDouble()).toFloat()
    }

    /**
     * Disambiguates a pointer movement starting on an interactive button inside a vertical scroll
     * container (`LazyColumn`):
     * - While displacement `< touchSlopPx`, stays [GestureResolution.UNDECIDED] so taps fire cleanly.
     * - A fast, predominantly vertical swipe (`|dy| > |dx| * 1.25` and `elapsedMs < 130ms`) yields
     *   immediately via [GestureResolution.YIELD_TO_SCROLL] so scrolling is never blocked and no
     *   accidental click occurs.
     * - A horizontal/diagonal drag OR a deliberate press-and-hold (`elapsedMs >= 130ms`) locks into
     *   [GestureResolution.LOCK_GLASS_DRAG] for continuous liquid glass deformation.
     */
    fun resolveDragOrScroll(
        dxPx: Float,
        dyPx: Float,
        touchSlopPx: Float,
        elapsedMs: Long,
        allowVerticalScrollYield: Boolean = true,
        holdLockDelayMs: Long = DEFAULT_HOLD_LOCK_DELAY_MS,
    ): GestureResolution {
        if (!dxPx.isFinite() || !dyPx.isFinite() || !touchSlopPx.isFinite()) {
            return GestureResolution.UNDECIDED
        }
        val safeSlop = touchSlopPx.coerceAtLeast(1f)
        val dist = hypot(dxPx.toDouble(), dyPx.toDouble()).toFloat()
        if (dist < safeSlop) {
            return GestureResolution.UNDECIDED
        }
        if (!allowVerticalScrollYield) {
            return GestureResolution.LOCK_GLASS_DRAG
        }
        val absX = abs(dxPx)
        val absY = abs(dyPx)
        val safeElapsed = elapsedMs.coerceAtLeast(0L)
        val isPredominantlyVertical = absY > absX * DEFAULT_VERTICAL_SLOPE_RATIO
        return if (isPredominantlyVertical && safeElapsed < holdLockDelayMs) {
            GestureResolution.YIELD_TO_SCROLL
        } else {
            GestureResolution.LOCK_GLASS_DRAG
        }
    }

    /**
     * Maps the user's fingertip coordinates (in the button's untranslated layout space) into the
     * button's transformed local draw space so the radial specular highlight stays locked directly
     * underneath the fingertip even while the glass body translates and elongates.
     */
    fun computeCompensatedHighlightPoint(
        pointerLocalX: Float,
        pointerLocalY: Float,
        bodyTranslationX: Float,
        bodyTranslationY: Float,
        widthPx: Float,
        heightPx: Float,
        scaleX: Float = 1f,
        scaleY: Float = 1f,
        pivotX: Float = 0.5f,
        pivotY: Float = 0.5f,
    ): Offset {
        if (!pointerLocalX.isFinite() || !pointerLocalY.isFinite() ||
            !bodyTranslationX.isFinite() || !bodyTranslationY.isFinite() ||
            !widthPx.isFinite() || !heightPx.isFinite() ||
            widthPx <= 0f || heightPx <= 0f
        ) {
            return Offset.Zero
        }
        val safeScaleX = if (scaleX.isFinite() && scaleX > 0.25f) scaleX else 1f
        val safeScaleY = if (scaleY.isFinite() && scaleY > 0.25f) scaleY else 1f
        val safePivotX = if (pivotX.isFinite()) pivotX.coerceIn(0f, 1f) else 0.5f
        val safePivotY = if (pivotY.isFinite()) pivotY.coerceIn(0f, 1f) else 0.5f

        val originX = widthPx * safePivotX
        val originY = heightPx * safePivotY
        val compensatedX = originX + (pointerLocalX - bodyTranslationX - originX) / safeScaleX
        val compensatedY = originY + (pointerLocalY - bodyTranslationY - originY) / safeScaleY
        return Offset(
            x = compensatedX.coerceIn(0f, widthPx),
            y = compensatedY.coerceIn(0f, heightPx),
        )
    }

    /**
     * Computes all 4 motion channels for a single frame from raw press progress, touch origin, and
     * current pointer coordinates (both in untranslated button-local pixels).
     */
    fun computeDeformation(
        widthPx: Float,
        heightPx: Float,
        pressProgress: Float,
        touchOriginX: Float,
        touchOriginY: Float,
        pointerX: Float,
        pointerY: Float,
        reducedMotion: Boolean = false,
        params: LiquidPhysicsParams = LiquidPhysicsParams.Default,
        glowDispersion: Float = 0f,
    ): LiquidDeformation {
        if (!widthPx.isFinite() || !heightPx.isFinite() || widthPx <= 1f || heightPx <= 1f) {
            return LiquidDeformation.Rest
        }
        val safePress = if (pressProgress.isFinite()) pressProgress.coerceIn(0f, 1.15f) else 0f
        val clampedPress = safePress.coerceIn(0f, 1f)
        val safeDispersion = if (glowDispersion.isFinite()) glowDispersion.coerceIn(0f, 1f) else 0f
        val dx = if (pointerX.isFinite() && touchOriginX.isFinite()) pointerX - touchOriginX else 0f
        val dy = if (pointerY.isFinite() && touchOriginY.isFinite()) pointerY - touchOriginY else 0f
        val dragDist = hypot(dx.toDouble(), dy.toDouble()).toFloat()

        if (clampedPress <= 0.0005f && dragDist <= 0.25f) {
            return LiquidDeformation.Rest.copy(
                highlightCenterX = widthPx * 0.5f,
                highlightCenterY = heightPx * 0.5f,
            )
        }

        val motionScale = if (reducedMotion) {
            params.reducedMotionScale.coerceIn(0f, 1f)
        } else {
            1f
        }

        // Channel 1: Damped body translation (strictly bounded near home slot)
        val tx = computeDampedTranslation(
            deltaPx = dx,
            maxShiftPx = params.maxTranslationXPx * motionScale,
            decayPx = params.translationDecayPx,
        )
        val ty = computeDampedTranslation(
            deltaPx = dy,
            maxShiftPx = params.maxTranslationYPx * motionScale,
            decayPx = params.translationDecayPx,
        )

        // Channel 2: Size-adaptive directional glass silhouette deformation + anchor pivot shift
        val dragRatio = if (params.stretchDecayPx > 0f && dragDist > 0f) {
            tanh((dragDist / params.stretchDecayPx).toDouble()).toFloat().coerceIn(0f, 1f)
        } else {
            0f
        }
        val baseSwell = 1f + params.pressSwell * motionScale * clampedPress
        val ux = if (dragDist > 1e-3f) abs(dx) / dragDist else 0f
        val uy = if (dragDist > 1e-3f) abs(dy) / dragDist else 0f
        val signedX = if (dragDist > 1e-3f) dx / dragDist else 0f
        val signedY = if (dragDist > 1e-3f) dy / dragDist else 0f

        val aspect = (widthPx / heightPx).coerceIn(0.35f, 4.5f)
        val xAspectFactor = if (aspect > 1.5f) (1.5f / aspect).coerceIn(0.58f, 1f) else 1f
        val yAspectFactor = if (aspect < 0.7f) (aspect / 0.7f).coerceIn(0.58f, 1f) else 1f
        val safeDensity = if (params.densityPx.isFinite() && params.densityPx > 0f) params.densityPx else 1f
        val sizeAdaptiveFlex = computeSizeAdaptiveStretchFactor(maxOf(widthPx, heightPx) / safeDensity)

        val effStretch = params.maxDirectionalStretch * motionScale * dragRatio * sizeAdaptiveFlex
        val dirX = ux * ux - params.crossAxisThinning * uy * uy
        val dirY = uy * uy - params.crossAxisThinning * ux * ux

        val scaleX = (baseSwell + effStretch * dirX * xAspectFactor).coerceIn(0.88f, 1.34f)
        val scaleY = (baseSwell + effStretch * dirY * yAspectFactor).coerceIn(0.88f, 1.34f)

        // Anchor the opposite side of the pull so diagonal drag visibly elongates toward drag target
        val pivotShift = 0.24f * motionScale * dragRatio
        val pivotX = (0.5f - signedX * pivotShift).coerceIn(0.24f, 0.76f)
        val pivotY = (0.5f - signedY * pivotShift).coerceIn(0.24f, 0.76f)

        // Channel 3: Crisp foreground content parallax (strictly <= 0.30x of body translation)
        val contentRatio = params.contentParallaxRatio.coerceIn(0f, MAX_CONTENT_PARALLAX_RATIO)
        val contentOffsetX = tx * contentRatio
        val contentOffsetY = ty * contentRatio

        // Channel 4: Compensated fingertip highlight center & directional specular rim angle
        val safePointerX = if (pointerX.isFinite()) pointerX else widthPx * 0.5f
        val safePointerY = if (pointerY.isFinite()) pointerY else heightPx * 0.5f
        val highlightPos = computeCompensatedHighlightPoint(
            pointerLocalX = safePointerX,
            pointerLocalY = safePointerY,
            bodyTranslationX = tx,
            bodyTranslationY = ty,
            widthPx = widthPx,
            heightPx = heightPx,
            scaleX = scaleX,
            scaleY = scaleY,
            pivotX = pivotX,
            pivotY = pivotY,
        )

        val relX = (highlightPos.x - widthPx * 0.5f) / (widthPx * 0.5f).coerceAtLeast(1f)
        val relY = (highlightPos.y - heightPx * 0.5f) / (heightPx * 0.5f).coerceAtLeast(1f)
        val angleVecX = relX * 0.45f + signedX * dragRatio * 1.15f
        val angleVecY = relY * 0.45f + signedY * dragRatio * 1.15f
        val highlightAngleDeg = if (hypot(angleVecX.toDouble(), angleVecY.toDouble()) > 0.05) {
            Math.toDegrees(atan2(angleVecY.toDouble(), angleVecX.toDouble())).toFloat()
        } else {
            45f
        }

        val highlightIntensity = (clampedPress * 0.88f + dragRatio * 0.12f).coerceIn(0f, 1f)
        val edgeBoost = (clampedPress * 0.55f + dragRatio * 0.45f).coerceIn(0f, 1f)

        return LiquidDeformation(
            translationX = tx,
            translationY = ty,
            scaleX = scaleX,
            scaleY = scaleY,
            pivotX = pivotX,
            pivotY = pivotY,
            contentOffsetX = contentOffsetX,
            contentOffsetY = contentOffsetY,
            highlightCenterX = highlightPos.x,
            highlightCenterY = highlightPos.y,
            highlightAngleDeg = highlightAngleDeg,
            highlightIntensity = highlightIntensity,
            edgeBoost = edgeBoost,
            dragRatio = dragRatio,
            glowDispersion = safeDispersion,
        )
    }
}
