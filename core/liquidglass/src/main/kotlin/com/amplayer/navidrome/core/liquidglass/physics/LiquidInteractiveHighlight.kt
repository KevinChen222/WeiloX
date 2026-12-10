package com.amplayer.navidrome.core.liquidglass.physics

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidPressHighlightTuning
import com.kyant.capsule.ContinuousCapsule
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

private val ReusableHighlightClipPath: ThreadLocal<Path> = object : ThreadLocal<Path>() {
    override fun initialValue(): Path = Path()
}

/**
 * Per-node cache for [Shape.createOutline] outer and concentric-inset [Outline]s keyed by
 * `(shape, size, layoutDirection, density, fontScale, insetPx)`. Eliminates per-frame G2
 * [Path] allocations inside `onDrawFront` for static and settled Liquid Glass surfaces.
 */
@Stable
class LiquidGlassOutlineCache {
    private var cachedShape: Shape? = null
    private var cachedSize: Size = Size.Unspecified
    private var cachedLayoutDirection: LayoutDirection? = null
    private var cachedDensity: Float = Float.NaN
    private var cachedFontScale: Float = Float.NaN
    private var cachedOuterOutline: Outline? = null

    private var cachedInsetPx: Float = Float.NaN
    private var cachedInsetSize: Size = Size.Unspecified
    private var cachedInsetOutline: Outline? = null

    private var cachedVeilTint: Color = Color.Unspecified
    private var cachedVeilInsetBucket: Int = Int.MIN_VALUE
    private var cachedVeilHeightPx: Int = Int.MIN_VALUE
    private var cachedVeilBrush: Brush? = null

    private var cachedOuterWidthPx: Int = Int.MIN_VALUE
    private var cachedOuterHeightPx: Int = Int.MIN_VALUE
    private var cachedOuterPeakBucket: Int = Int.MIN_VALUE
    private var cachedOuterMidBucket: Int = Int.MIN_VALUE
    private var cachedOuterReflectBucket: Int = Int.MIN_VALUE
    private var cachedOuterBrush: Brush? = null

    private var cachedInnerWidthPx: Int = Int.MIN_VALUE
    private var cachedInnerHeightPx: Int = Int.MIN_VALUE
    private var cachedInnerPeakBucket: Int = Int.MIN_VALUE
    private var cachedInnerReflectBucket: Int = Int.MIN_VALUE
    private var cachedInnerBrush: Brush? = null

    private var cachedContactWidthPx: Int = Int.MIN_VALUE
    private var cachedContactAlphaBucket: Int = Int.MIN_VALUE
    private var cachedContactLightBucket: Int = Int.MIN_VALUE
    private var cachedContactBrush: Brush? = null

    private var cachedLipHeightPx: Int = Int.MIN_VALUE
    private var cachedLipAlphaBucket: Int = Int.MIN_VALUE
    private var cachedLipBrush: Brush? = null

    fun getFeatheredVeilBrush(
        bodyColor: Color,
        insetFrac: Float,
        heightPx: Float,
    ): Brush {
        val insetBucket = (insetFrac * 256f).roundToInt()
        val hPx = heightPx.roundToInt()
        val existing = cachedVeilBrush
        if (
            existing != null &&
            cachedVeilTint == bodyColor &&
            cachedVeilInsetBucket == insetBucket &&
            cachedVeilHeightPx == hPx
        ) {
            return existing
        }
        val created = Brush.verticalGradient(
            0.0f to Color.Transparent,
            insetFrac to bodyColor,
            1f - insetFrac to bodyColor,
            1.0f to Color.Transparent,
        )
        cachedVeilTint = bodyColor
        cachedVeilInsetBucket = insetBucket
        cachedVeilHeightPx = hPx
        cachedVeilBrush = created
        return created
    }

    fun getOuterFresnelBrush(
        widthPx: Float,
        heightPx: Float,
        outerPeak: Float,
        outerMid: Float,
        outerReflected: Float,
    ): Brush {
        val wPx = widthPx.roundToInt()
        val hPx = heightPx.roundToInt()
        val peakBucket = (outerPeak * 255f).roundToInt()
        val midBucket = (outerMid * 255f).roundToInt()
        val reflectBucket = (outerReflected * 255f).roundToInt()
        val existing = cachedOuterBrush
        if (
            existing != null &&
            cachedOuterWidthPx == wPx &&
            cachedOuterHeightPx == hPx &&
            cachedOuterPeakBucket == peakBucket &&
            cachedOuterMidBucket == midBucket &&
            cachedOuterReflectBucket == reflectBucket
        ) {
            return existing
        }
        val created = Brush.linearGradient(
            0.00f to Color.White.copy(alpha = outerPeak),
            0.24f to Color.White.copy(alpha = outerMid),
            0.76f to Color.White.copy(alpha = outerMid),
            1.00f to Color.White.copy(alpha = outerReflected),
            start = Offset(0f, 0f),
            end = Offset(0f, heightPx),
        )
        cachedOuterWidthPx = wPx
        cachedOuterHeightPx = hPx
        cachedOuterPeakBucket = peakBucket
        cachedOuterMidBucket = midBucket
        cachedOuterReflectBucket = reflectBucket
        cachedOuterBrush = created
        return created
    }

    fun getInnerBevelBrush(
        widthPx: Float,
        heightPx: Float,
        innerPeak: Float,
        innerReflect: Float,
    ): Brush {
        val wPx = widthPx.roundToInt()
        val hPx = heightPx.roundToInt()
        val peakBucket = (innerPeak * 255f).roundToInt()
        val reflectBucket = (innerReflect * 255f).roundToInt()
        val existing = cachedInnerBrush
        if (
            existing != null &&
            cachedInnerWidthPx == wPx &&
            cachedInnerHeightPx == hPx &&
            cachedInnerPeakBucket == peakBucket &&
            cachedInnerReflectBucket == reflectBucket
        ) {
            return existing
        }
        val created = Brush.linearGradient(
            0.00f to Color.White.copy(alpha = innerPeak),
            0.30f to Color.Transparent,
            0.74f to Color.Transparent,
            1.00f to Color.White.copy(alpha = innerReflect),
            start = Offset(0f, 0f),
            end = Offset(0f, heightPx),
        )
        cachedInnerWidthPx = wPx
        cachedInnerHeightPx = hPx
        cachedInnerPeakBucket = peakBucket
        cachedInnerReflectBucket = reflectBucket
        cachedInnerBrush = created
        return created
    }

    fun getContactContourBrush(
        widthPx: Float,
        darkAlpha: Float,
        isLightSurface: Boolean,
        lightSurfaceWeight: Float = if (isLightSurface) 1f else 0f,
    ): Brush {
        val safeLight = if (lightSurfaceWeight.isFinite()) lightSurfaceWeight.coerceIn(0f, 1f) else 0f
        val wPx = widthPx.roundToInt()
        val alphaBucket = (darkAlpha * 255f).roundToInt()
        val lightBucket = (safeLight * 255f).roundToInt()
        val existing = cachedContactBrush
        if (
            existing != null &&
            cachedContactWidthPx == wPx &&
            cachedContactAlphaBucket == alphaBucket &&
            cachedContactLightBucket == lightBucket
        ) {
            return existing
        }
        // Glasmio horizontal-flank exterior contour: wraps wider in Light (106 deg) vs tighter flanks in Dark (75 deg).
        val flankAlpha = darkAlpha.coerceIn(0f, 1f)
        val centerAlpha = (flankAlpha * lerp(0.24f, 0.72f, safeLight)).coerceIn(0f, 1f)
        val created = Brush.horizontalGradient(
            0.00f to Color.Black.copy(alpha = flankAlpha),
            0.22f to Color.Black.copy(alpha = centerAlpha),
            0.78f to Color.Black.copy(alpha = centerAlpha),
            1.00f to Color.Black.copy(alpha = flankAlpha),
            startX = 0f,
            endX = widthPx,
        )
        cachedContactWidthPx = wPx
        cachedContactAlphaBucket = alphaBucket
        cachedContactLightBucket = lightBucket
        cachedContactBrush = created
        return created
    }

    fun getInnerTopLipBrush(
        heightPx: Float,
        lipAlpha: Float = 0.06f,
    ): Brush {
        val hPx = heightPx.roundToInt()
        val alphaBucket = (lipAlpha * 255f).roundToInt()
        val existing = cachedLipBrush
        if (
            existing != null &&
            cachedLipHeightPx == hPx &&
            cachedLipAlphaBucket == alphaBucket
        ) {
            return existing
        }
        val safeAlpha = lipAlpha.coerceIn(0f, 1f)
        val created = Brush.verticalGradient(
            0.00f to Color.Black.copy(alpha = safeAlpha),
            0.38f to Color.Transparent,
            1.00f to Color.Transparent,
            startY = 0f,
            endY = heightPx,
        )
        cachedLipHeightPx = hPx
        cachedLipAlphaBucket = alphaBucket
        cachedLipBrush = created
        return created
    }

    fun getOuterOutline(
        shape: Shape,
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val existing = cachedOuterOutline
        if (
            existing != null &&
            cachedShape == shape &&
            cachedSize == size &&
            cachedLayoutDirection == layoutDirection &&
            cachedDensity == density.density &&
            cachedFontScale == density.fontScale
        ) {
            return existing
        }
        val created = shape.createOutline(size, layoutDirection, density)
        cachedShape = shape
        cachedSize = size
        cachedLayoutDirection = layoutDirection
        cachedDensity = density.density
        cachedFontScale = density.fontScale
        cachedOuterOutline = created
        // Invalidate inset cache whenever outer geometry changes.
        cachedInsetOutline = null
        cachedInsetSize = Size.Unspecified
        cachedInsetPx = Float.NaN
        return created
    }

    fun getInsetOutline(
        shape: Shape,
        insetSize: Size,
        insetPx: Float,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val existing = cachedInsetOutline
        if (
            existing != null &&
            cachedShape == shape &&
            cachedInsetSize == insetSize &&
            cachedInsetPx == insetPx &&
            cachedLayoutDirection == layoutDirection &&
            cachedDensity == density.density &&
            cachedFontScale == density.fontScale
        ) {
            return existing
        }
        val created = shape.createOutline(insetSize, layoutDirection, density)
        cachedInsetSize = insetSize
        cachedInsetPx = insetPx
        cachedInsetOutline = created
        return created
    }
}

internal fun isPillOrCircleShape(shape: Shape): Boolean =
    shape == ContinuousCapsule || shape == CircleShape

internal fun isHardwareRoundedShape(shape: Shape): Boolean =
    shape is RoundedCornerShape || shape == CircleShape || shape == ContinuousCapsule

/**
 * Draws the zero-lag fingertip radial specular glow + directional edge highlight inside [shape].
 *
 * All highlight alphas are driven by [tuning] (including [LiquidPressHighlightTuning.masterBrightnessScale])
 * so interactive press brightness can be calibrated globally in one place. Strokes the true
 * [shape] outline rather than hardcoding pill corner radii, and reuses a thread-local clip [Path]
 * to avoid per-frame allocations.
 */
fun DrawScope.drawLiquidInteractiveHighlight(
    deformation: LiquidDeformation,
    shape: Shape,
    highlightColor: Color = Color.White,
    isLightSurface: Boolean = false,
    tuning: LiquidPressHighlightTuning = LiquidPressHighlightTuning.Default,
    outlineCache: LiquidGlassOutlineCache? = null,
    lightSurfaceWeight: Float = if (isLightSurface) 1f else 0f,
) {
    if (size.width <= 1f || size.height <= 1f) return
    val intensity = deformation.highlightIntensity
    if (intensity <= 0.005f) return

    val safeLight = if (lightSurfaceWeight.isFinite()) lightSurfaceWeight.coerceIn(0f, 1f) else 0f
    val darkWeight = 1f - safeLight
    val outline = outlineCache?.getOuterOutline(shape, size, layoutDirection, this)
        ?: shape.createOutline(size, layoutDirection, this)
    val center = Offset(
        x = deformation.highlightCenterX.coerceIn(0f, size.width),
        y = deformation.highlightCenterY.coerceIn(0f, size.height),
    )
    val dispersion = deformation.glowDispersion.coerceIn(0f, 1f)
    // Glasmio 2-stage LittleGlow radius: min(0.75 * minDim, 80dp) expanding 4x (1 + 3 * dispersion) on release.
    val baseLittleGlowRadius = min(size.minDimension * 0.75f, 80.dp.toPx()).coerceAtLeast(24.dp.toPx())
    val radialRadius = baseLittleGlowRadius * (1f + 3f * dispersion)

    // 0. Unclipped outer liquid-light bloom halo radiating past the fingertip
    val outerHaloRadius = (size.maxDimension * 0.92f).coerceAtLeast(48f) * (1f + 0.35f * dispersion)
    val haloCoreAlpha = tuning.scaledAlpha(
        lerp(tuning.outerHaloCoreAlphaDark, tuning.outerHaloCoreAlphaLight, safeLight) * intensity,
    )
    val haloMidAlpha = tuning.scaledAlpha(
        lerp(tuning.outerHaloMidAlphaDark, tuning.outerHaloMidAlphaLight, safeLight) * intensity,
    )
    if (haloCoreAlpha > 0.001f) {
        drawCircle(
            brush = Brush.radialGradient(
                0.0f to highlightColor.copy(alpha = haloCoreAlpha),
                0.55f to highlightColor.copy(alpha = haloMidAlpha),
                1.0f to Color.Transparent,
                center = center,
                radius = outerHaloRadius,
            ),
            radius = outerHaloRadius,
            center = center,
            blendMode = BlendMode.Plus,
        )
    }

    fun DrawScope.drawClippedLayers() {
        // Stage 1: Full-surface vibrant glass lift on press (restrained cool-white in Light, Plus in Dark)
        if (safeLight > 0.001f) {
            val lightLiftAlpha = tuning.scaledAlpha(tuning.surfaceLiftAlphaLight * intensity * safeLight)
            if (lightLiftAlpha > 0.001f) {
                drawRect(
                    color = highlightColor.copy(alpha = lightLiftAlpha),
                    blendMode = BlendMode.SrcOver,
                )
            }
        }
        if (darkWeight > 0.001f) {
            val darkLiftAlpha = tuning.scaledAlpha(tuning.surfaceLiftAlphaDark * 1.25f * intensity * darkWeight)
            if (darkLiftAlpha > 0.001f) {
                drawRect(
                    color = highlightColor.copy(alpha = darkLiftAlpha),
                    blendMode = BlendMode.Plus,
                )
            }
        }

        // Stage 2: Fingertip LittleGlow radial specular pool expanding to 4x on release
        if (safeLight > 0.001f) {
            val coreAlpha = tuning.scaledAlpha(tuning.lightPoolCoreAlpha * 0.85f * intensity * safeLight)
            val midAlpha = tuning.scaledAlpha(tuning.lightPoolMidAlpha * 0.85f * intensity * safeLight)
            val outerAlpha = tuning.scaledAlpha(tuning.lightPoolOuterAlpha * 0.85f * intensity * safeLight)
            if (coreAlpha > 0.001f) {
                drawCircle(
                    brush = Brush.radialGradient(
                        0.0f to Color.White.copy(alpha = coreAlpha),
                        0.42f to Color(0xFFD8ECFF).copy(alpha = midAlpha),
                        0.78f to Color(0xFF9AC8FF).copy(alpha = outerAlpha),
                        1.0f to Color.Transparent,
                        center = center,
                        radius = radialRadius,
                    ),
                    radius = radialRadius,
                    center = center,
                    blendMode = BlendMode.SrcOver,
                )
            }
            val plusCore = tuning.scaledAlpha(tuning.lightPoolPlusCoreAlpha * intensity * safeLight)
            val plusMid = tuning.scaledAlpha(tuning.lightPoolPlusMidAlpha * intensity * safeLight)
            if (plusCore > 0.001f) {
                drawCircle(
                    brush = Brush.radialGradient(
                        0.0f to Color.White.copy(alpha = plusCore),
                        0.52f to Color.White.copy(alpha = plusMid),
                        1.0f to Color.Transparent,
                        center = center,
                        radius = radialRadius * 0.80f,
                    ),
                    radius = radialRadius * 0.80f,
                    center = center,
                    blendMode = BlendMode.Plus,
                )
            }
        }
        if (darkWeight > 0.001f) {
            val coreAlpha = tuning.scaledAlpha(tuning.darkPoolCoreAlpha * 1.35f * intensity * darkWeight)
            val midAlpha = tuning.scaledAlpha(tuning.darkPoolMidAlpha * 1.30f * intensity * darkWeight)
            val outerAlpha = tuning.scaledAlpha(tuning.darkPoolOuterAlpha * 1.25f * intensity * darkWeight)
            if (coreAlpha > 0.001f) {
                drawCircle(
                    brush = Brush.radialGradient(
                        0.0f to highlightColor.copy(alpha = coreAlpha),
                        0.40f to highlightColor.copy(alpha = midAlpha),
                        0.78f to highlightColor.copy(alpha = outerAlpha),
                        1.0f to Color.Transparent,
                        center = center,
                        radius = radialRadius,
                    ),
                    radius = radialRadius,
                    center = center,
                    blendMode = BlendMode.Plus,
                )
            }
        }

        // 3. Directional edge specular rim oriented toward drag/touch vector (honoring actual shape outline)
        val angleRad = deformation.highlightAngleDeg * (PI / 180.0)
        val dx = cos(angleRad).toFloat()
        val dy = sin(angleRad).toFloat()
        val halfW = size.width * 0.5f
        val halfH = size.height * 0.5f
        val edgeStart = Offset(halfW + dx * halfW, halfH + dy * halfH)
        val edgeEnd = Offset(halfW - dx * halfW, halfH - dy * halfH)

        val boost = deformation.edgeBoost
        val rimPeakAlpha = tuning.scaledAlpha(
            lerp(
                lerp(tuning.rimBaseAlphaDark, tuning.rimBaseAlphaLight, safeLight),
                lerp(tuning.rimPeakAlphaDark, tuning.rimPeakAlphaLight, safeLight),
                boost,
            ) * intensity,
        )
        if (rimPeakAlpha > 0.001f) {
            val rimMidAlpha = rimPeakAlpha * 0.40f
            drawOutline(
                outline = outline,
                brush = Brush.linearGradient(
                    0.0f to highlightColor.copy(alpha = rimPeakAlpha),
                    0.42f to highlightColor.copy(alpha = rimMidAlpha),
                    1.0f to Color.Transparent,
                    start = edgeStart,
                    end = edgeEnd,
                ),
                style = Stroke(width = lerp(1.0.dp.toPx(), 1.9.dp.toPx(), boost)),
                blendMode = BlendMode.Plus,
            )
        }
    }

    when (outline) {
        is Outline.Rectangle -> {
            clipRect(
                left = outline.rect.left,
                top = outline.rect.top,
                right = outline.rect.right,
                bottom = outline.rect.bottom,
            ) {
                drawClippedLayers()
            }
        }

        else -> {
            val path = (ReusableHighlightClipPath.get() ?: Path()).apply {
                rewind()
                addOutline(outline)
            }
            clipPath(path) {
                drawClippedLayers()
            }
        }
    }
}

/**
 * Computes the exact `(edgeAlpha, effectiveBodyAlpha)` SrcOver compositing alphas produced by
 * [drawInsetFeatheredGlassVeil] (`edgeAlpha + deltaAlpha * (1 - edgeAlpha)`), ensuring single-pass
 * rect veils such as [drawInsetFeatheredGlassVeilInRect] match resting capsules bit-for-bit across
 * dark and light backdrops with zero interior brightness jump.
 */
fun computeFeatheredGlassVeilEffectiveAlphas(
    tintAlpha: Float,
    edgeRimFraction: Float = 0.64f,
): Pair<Float, Float> {
    val safeAlpha = if (tintAlpha.isFinite()) tintAlpha.coerceIn(0f, 1f) else 0f
    val clampedRim = if (edgeRimFraction.isFinite()) edgeRimFraction.coerceIn(0.35f, 1f) else 0.64f
    val edgeAlpha = (safeAlpha * clampedRim).coerceIn(0f, 1f)
    val deltaAlpha = (safeAlpha - edgeAlpha).coerceAtLeast(0f)
    val effectiveBodyAlpha = (edgeAlpha + deltaAlpha * (1f - edgeAlpha)).coerceIn(0f, 1f)
    return edgeAlpha to effectiveBodyAlpha
}

/**
 * Draws an inset feathered glass veil inside a clipped Liquid Glass surface: keeps the outermost
 * `~3dp` rim band more translucent (`edgeRimFraction`) so underlying content reveals refractive
 * edge contact first before smoothly transitioning into the full frosted interior body.
 */
fun DrawScope.drawInsetFeatheredGlassVeil(
    tintColor: Color,
    edgeRimFraction: Float = 0.64f,
    outlineCache: LiquidGlassOutlineCache? = null,
) {
    if (size.width <= 1f || size.height <= 1f || tintColor.alpha <= 0.001f) return
    val clampedRim = edgeRimFraction.coerceIn(0.35f, 1f)
    val edgeAlpha = (tintColor.alpha * clampedRim).coerceIn(0f, 1f)
    val deltaAlpha = (tintColor.alpha - edgeAlpha).coerceAtLeast(0f)
    drawRect(color = tintColor.copy(alpha = edgeAlpha))
    if (deltaAlpha <= 0.002f) return
    val insetFrac = (3.dp.toPx() / size.height.coerceAtLeast(1f)).coerceIn(0.04f, 0.24f)
    val bodyColor = tintColor.copy(alpha = deltaAlpha)
    val veilBrush = outlineCache?.getFeatheredVeilBrush(
        bodyColor = bodyColor,
        insetFrac = insetFrac,
        heightPx = size.height,
    ) ?: Brush.verticalGradient(
        0.0f to Color.Transparent,
        insetFrac to bodyColor,
        1f - insetFrac to bodyColor,
        1.0f to Color.Transparent,
    )
    drawRect(brush = veilBrush)
}

/**
 * Draws a single-pass inset feathered glass veil inside an arbitrary animated [rect] whose
 * vertical alpha ramp matches [drawInsetFeatheredGlassVeil]'s two-pass SrcOver stacking
 * bit-for-bit across both the `~3dp` rim transition and the interior body.
 */
fun DrawScope.drawInsetFeatheredGlassVeilInRect(
    rect: Rect,
    tintColor: Color,
    edgeRimFraction: Float = 0.64f,
) {
    if (
        !rect.left.isFinite() ||
        !rect.top.isFinite() ||
        !rect.width.isFinite() ||
        !rect.height.isFinite() ||
        rect.width <= 1f ||
        rect.height <= 1f ||
        tintColor.alpha <= 0.001f
    ) {
        return
    }
    val (edgeAlpha, effectiveBodyAlpha) = computeFeatheredGlassVeilEffectiveAlphas(
        tintAlpha = tintColor.alpha,
        edgeRimFraction = edgeRimFraction,
    )
    if (effectiveBodyAlpha <= 0.001f) return
    if (effectiveBodyAlpha - edgeAlpha <= 0.002f) {
        drawRect(
            color = tintColor.copy(alpha = edgeAlpha),
            topLeft = rect.topLeft,
            size = rect.size,
        )
        return
    }
    val insetFrac = (3.dp.toPx() / rect.height.coerceAtLeast(1f)).coerceIn(0.04f, 0.24f)
    drawRect(
        brush = Brush.verticalGradient(
            0.0f to tintColor.copy(alpha = edgeAlpha),
            insetFrac to tintColor.copy(alpha = effectiveBodyAlpha),
            1f - insetFrac to tintColor.copy(alpha = effectiveBodyAlpha),
            1.0f to tintColor.copy(alpha = edgeAlpha),
            startY = rect.top,
            endY = rect.bottom,
        ),
        topLeft = rect.topLeft,
        size = rect.size,
    )
}

/**
 * Continuously interpolated dual-contrast contour parameters derived from [lightSurfaceWeight]
 * (`0f` = dark surface, `1f` = light surface), eliminating discrete `t = 0.5` midpoint snaps
 * during adaptive Light <-> Dark backdrop crossfades.
 */
@Immutable
data class DualContrastGlassContourParams(
    val darkStrokeAlpha: Float,
    val contactCenterRatio: Float,
    val topWhiteAlpha: Float,
    val bottomWhiteAlpha: Float,
)

fun resolveDualContrastGlassContourParams(
    lightSurfaceWeight: Float,
    edgeBoost: Float,
    tuning: LiquidPressHighlightTuning = LiquidPressHighlightTuning.Default,
): DualContrastGlassContourParams {
    val safeLight = if (lightSurfaceWeight.isFinite()) lightSurfaceWeight.coerceIn(0f, 1f) else 0f
    val clampedBoost = if (edgeBoost.isFinite()) edgeBoost.coerceIn(0f, 1f) else 0f
    val darkStrokeAlpha = lerp(tuning.contourDarkAlphaDark, tuning.contourDarkAlphaLight, safeLight)
    val contactCenterRatio = lerp(0.24f, 0.72f, safeLight)
    val topBase = lerp(tuning.contourWhiteTopBaseDark, tuning.contourWhiteTopBaseLight, safeLight)
    val topPeak = lerp(tuning.contourWhiteTopPeakDark, tuning.contourWhiteTopPeakLight, safeLight)
    val bottomBase = lerp(tuning.contourWhiteBottomBaseDark, tuning.contourWhiteBottomBaseLight, safeLight)
    val bottomPeak = lerp(tuning.contourWhiteBottomPeakDark, tuning.contourWhiteBottomPeakLight, safeLight)
    return DualContrastGlassContourParams(
        darkStrokeAlpha = darkStrokeAlpha,
        contactCenterRatio = contactCenterRatio,
        topWhiteAlpha = tuning.scaledAlpha(lerp(topBase, topPeak, clampedBoost)),
        bottomWhiteAlpha = tuning.scaledAlpha(lerp(bottomBase, bottomPeak, clampedBoost)),
    )
}

/**
 * Draws a dual-contrast adaptive contour with layered concentric 3D curved-lens rings (zero
 * rainbow chromatic aberration):
 * 1. Subtle outer dark contact hairline for legibility on pure-white backgrounds.
 * 2. Outer diagonal Fresnel specular ring (top-left primary highlight + bottom-right reflection).
 * 3. Inset concentric bevel refraction ring (`~2.2dp` inside the perimeter) creating rich curved
 *    glass lens depth across circles, capsules, and continuous rounded cards.
 */
fun DrawScope.drawDualContrastGlassContour(
    shape: Shape,
    isLightSurface: Boolean,
    edgeBoost: Float,
    tuning: LiquidPressHighlightTuning = LiquidPressHighlightTuning.Default,
    outlineCache: LiquidGlassOutlineCache? = null,
    useFastRoundRect: Boolean = false,
    includeSpecularHighlight: Boolean = false,
    lightSurfaceWeight: Float = if (isLightSurface) 1f else 0f,
) {
    if (size.width <= 1f || size.height <= 1f) return
    val clampedBoost = edgeBoost.coerceIn(0f, 1f)
    val safeLight = if (lightSurfaceWeight.isFinite()) lightSurfaceWeight.coerceIn(0f, 1f) else 0f
    val params = resolveDualContrastGlassContourParams(
        lightSurfaceWeight = safeLight,
        edgeBoost = clampedBoost,
        tuning = tuning,
    )
    val darkStrokeAlpha = params.darkStrokeAlpha
    val topWhiteAlpha = params.topWhiteAlpha
    val bottomWhiteAlpha = params.bottomWhiteAlpha
    val specularLift = if (includeSpecularHighlight) 0.08f else 0f

    // Hardware analytic drawRoundRect fast-path for pills/circles (0 Path allocs, 0 Path strokes).
    val contactStrokePx = 0.533.dp.toPx()
    val contactBrush = outlineCache?.getContactContourBrush(
        widthPx = size.width,
        darkAlpha = darkStrokeAlpha,
        isLightSurface = safeLight >= 0.5f,
        lightSurfaceWeight = safeLight,
    ) ?: run {
        val flankAlpha = darkStrokeAlpha.coerceIn(0f, 1f)
        val centerAlpha = (flankAlpha * params.contactCenterRatio).coerceIn(0f, 1f)
        Brush.horizontalGradient(
            0.00f to Color.Black.copy(alpha = flankAlpha),
            0.22f to Color.Black.copy(alpha = centerAlpha),
            0.78f to Color.Black.copy(alpha = centerAlpha),
            1.00f to Color.Black.copy(alpha = flankAlpha),
            startX = 0f,
            endX = size.width,
        )
    }
    if (useFastRoundRect && isPillOrCircleShape(shape)) {
        val outerRadius = size.minDimension * 0.5f
        val outerCorner = CornerRadius(outerRadius, outerRadius)
        drawRoundRect(
            brush = contactBrush,
            cornerRadius = outerCorner,
            style = Stroke(width = contactStrokePx),
        )
        if (topWhiteAlpha > 0.001f || bottomWhiteAlpha > 0.001f || specularLift > 0.001f) {
            val outerPeak = (topWhiteAlpha * 1.25f + specularLift).coerceIn(0f, 0.72f)
            val outerReflected = (bottomWhiteAlpha * 1.35f + specularLift * 0.65f).coerceIn(0f, 0.50f)
            val outerMid = (outerPeak * 0.16f).coerceIn(0f, 0.14f)
            val outerBrush = outlineCache?.getOuterFresnelBrush(
                widthPx = size.width,
                heightPx = size.height,
                outerPeak = outerPeak,
                outerMid = outerMid,
                outerReflected = outerReflected,
            ) ?: Brush.linearGradient(
                0.00f to Color.White.copy(alpha = outerPeak),
                0.24f to Color.White.copy(alpha = outerMid),
                0.76f to Color.White.copy(alpha = outerMid),
                1.00f to Color.White.copy(alpha = outerReflected),
                start = Offset(0f, 0f),
                end = Offset(0f, size.height),
            )
            drawRoundRect(
                brush = outerBrush,
                cornerRadius = outerCorner,
                style = Stroke(width = lerp(0.85.dp.toPx(), 1.30.dp.toPx(), clampedBoost)),
            )

            val ringInsetPx = 2.2.dp.toPx()
            if (size.minDimension > ringInsetPx * 4f) {
                inset(ringInsetPx) {
                    val innerRadius = size.minDimension * 0.5f
                    val innerCorner = CornerRadius(innerRadius, innerRadius)
                    val innerPeak = (topWhiteAlpha * 0.58f).coerceIn(0f, 0.34f)
                    val innerReflect = (bottomWhiteAlpha * 0.65f).coerceIn(0f, 0.24f)
                    if (innerPeak > 0.002f) {
                        val innerBrush = outlineCache?.getInnerBevelBrush(
                            widthPx = size.width,
                            heightPx = size.height,
                            innerPeak = innerPeak,
                            innerReflect = innerReflect,
                        ) ?: Brush.linearGradient(
                            0.00f to Color.White.copy(alpha = innerPeak),
                            0.30f to Color.Transparent,
                            0.74f to Color.Transparent,
                            1.00f to Color.White.copy(alpha = innerReflect),
                            start = Offset(0f, 0f),
                            end = Offset(0f, size.height),
                        )
                        drawRoundRect(
                            brush = innerBrush,
                            cornerRadius = innerCorner,
                            style = Stroke(width = 0.85.dp.toPx()),
                        )
                    }
                    val topLipBrush = outlineCache?.getInnerTopLipBrush(
                        heightPx = size.height,
                        lipAlpha = 0.06f,
                    ) ?: Brush.verticalGradient(
                        0.00f to Color.Black.copy(alpha = 0.06f),
                        0.38f to Color.Transparent,
                        1.00f to Color.Transparent,
                        startY = 0f,
                        endY = size.height,
                    )
                    drawRoundRect(
                        brush = topLipBrush,
                        cornerRadius = innerCorner,
                        style = Stroke(width = 0.75.dp.toPx()),
                    )
                }
            }
        }
        return
    }

    val outline = outlineCache?.getOuterOutline(shape, size, layoutDirection, this)
        ?: shape.createOutline(size, layoutDirection, this)

    drawOutline(
        outline = outline,
        brush = contactBrush,
        style = Stroke(width = contactStrokePx),
    )

    if (topWhiteAlpha > 0.001f || bottomWhiteAlpha > 0.001f || specularLift > 0.001f) {
        // Outer vertical top-down key/fill specular ring (angle = 0 deg)
        val outerPeak = (topWhiteAlpha * 1.25f + specularLift).coerceIn(0f, 0.72f)
        val outerReflected = (bottomWhiteAlpha * 1.35f + specularLift * 0.65f).coerceIn(0f, 0.50f)
        val outerMid = (outerPeak * 0.16f).coerceIn(0f, 0.14f)
        val outerBrush = outlineCache?.getOuterFresnelBrush(
            widthPx = size.width,
            heightPx = size.height,
            outerPeak = outerPeak,
            outerMid = outerMid,
            outerReflected = outerReflected,
        ) ?: Brush.linearGradient(
            0.00f to Color.White.copy(alpha = outerPeak),
            0.24f to Color.White.copy(alpha = outerMid),
            0.76f to Color.White.copy(alpha = outerMid),
            1.00f to Color.White.copy(alpha = outerReflected),
            start = Offset(0f, 0f),
            end = Offset(0f, size.height),
        )
        drawOutline(
            outline = outline,
            brush = outerBrush,
            style = Stroke(width = lerp(0.85.dp.toPx(), 1.30.dp.toPx(), clampedBoost)),
        )

        // Concentric inset curved-lens refraction ring + subtle 0.06 inner top depth lip
        val ringInsetPx = 2.2.dp.toPx()
        if (size.minDimension > ringInsetPx * 4f) {
            inset(ringInsetPx) {
                val insetOutline = outlineCache?.getInsetOutline(
                    shape = shape,
                    insetSize = size,
                    insetPx = ringInsetPx,
                    layoutDirection = layoutDirection,
                    density = this,
                ) ?: shape.createOutline(size, layoutDirection, this)
                val innerPeak = (topWhiteAlpha * 0.58f).coerceIn(0f, 0.34f)
                val innerReflect = (bottomWhiteAlpha * 0.65f).coerceIn(0f, 0.24f)
                if (innerPeak > 0.002f) {
                    val innerBrush = outlineCache?.getInnerBevelBrush(
                        widthPx = size.width,
                        heightPx = size.height,
                        innerPeak = innerPeak,
                        innerReflect = innerReflect,
                    ) ?: Brush.linearGradient(
                        0.00f to Color.White.copy(alpha = innerPeak),
                        0.30f to Color.Transparent,
                        0.74f to Color.Transparent,
                        1.00f to Color.White.copy(alpha = innerReflect),
                        start = Offset(0f, 0f),
                        end = Offset(0f, size.height),
                    )
                    drawOutline(
                        outline = insetOutline,
                        brush = innerBrush,
                        style = Stroke(width = 0.85.dp.toPx()),
                    )
                }
                val topLipBrush = outlineCache?.getInnerTopLipBrush(
                    heightPx = size.height,
                    lipAlpha = 0.06f,
                ) ?: Brush.verticalGradient(
                    0.00f to Color.Black.copy(alpha = 0.06f),
                    0.38f to Color.Transparent,
                    1.00f to Color.Transparent,
                    startY = 0f,
                    endY = size.height,
                )
                drawOutline(
                    outline = insetOutline,
                    brush = topLipBrush,
                    style = Stroke(width = 0.75.dp.toPx()),
                )
            }
        }
    }
}

/**
 * Draws the exact same dual-contrast glass contour (`0.533dp` horizontal-flank dark outer stroke +
 * vertical top-down key/fill specular ring + `2.2dp` inset bevel ring + `0.06` inner top depth lip)
 * as [drawDualContrastGlassContour] for an arbitrary animated [rect] and uniform [cornerRadiusPx],
 * scaled cleanly by [alphaMultiplier].
 *
 * Used by morphing glass containers (such as `:core:miniplayer`'s unified vessel) so their front
 * rim matches resting [liquidGlassSurface] pixel-for-pixel before handoff.
 */
fun DrawScope.drawDualContrastGlassContourInRect(
    rect: Rect,
    cornerRadiusPx: Float,
    isLightSurface: Boolean,
    edgeBoost: Float = 0f,
    tuning: LiquidPressHighlightTuning = LiquidPressHighlightTuning.Default,
    includeSpecularHighlight: Boolean = false,
    alphaMultiplier: Float = 1f,
    lightSurfaceWeight: Float = if (isLightSurface) 1f else 0f,
) {
    val weight = if (alphaMultiplier.isFinite()) alphaMultiplier.coerceIn(0f, 1f) else 0f
    if (weight <= 0.002f || rect.width <= 2f || rect.height <= 2f) return
    val clampedBoost = edgeBoost.coerceIn(0f, 1f)
    val maxR = min(rect.width, rect.height) * 0.5f
    val cr = if (cornerRadiusPx.isFinite()) cornerRadiusPx.coerceIn(0f, maxR) else 0f
    val outerCorner = CornerRadius(cr, cr)

    val params = resolveDualContrastGlassContourParams(
        lightSurfaceWeight = lightSurfaceWeight,
        edgeBoost = clampedBoost,
        tuning = tuning,
    )
    val darkStrokeAlpha = (params.darkStrokeAlpha * weight).coerceIn(0f, 1f)
    if (darkStrokeAlpha > 0.001f) {
        val centerAlpha = (darkStrokeAlpha * params.contactCenterRatio).coerceIn(0f, 1f)
        drawRoundRect(
            brush = Brush.horizontalGradient(
                0.00f to Color.Black.copy(alpha = darkStrokeAlpha),
                0.22f to Color.Black.copy(alpha = centerAlpha),
                0.78f to Color.Black.copy(alpha = centerAlpha),
                1.00f to Color.Black.copy(alpha = darkStrokeAlpha),
                startX = rect.left,
                endX = rect.right,
            ),
            topLeft = rect.topLeft,
            size = rect.size,
            cornerRadius = outerCorner,
            style = Stroke(width = 0.533.dp.toPx()),
        )
    }

    val topWhiteAlpha = params.topWhiteAlpha
    val bottomWhiteAlpha = params.bottomWhiteAlpha
    val specularLift = if (includeSpecularHighlight) 0.08f else 0f
    if (topWhiteAlpha > 0.001f || bottomWhiteAlpha > 0.001f || specularLift > 0.001f) {
        val outerPeak = ((topWhiteAlpha * 1.25f + specularLift).coerceIn(0f, 0.72f) * weight).coerceIn(0f, 1f)
        val outerReflected = ((bottomWhiteAlpha * 1.35f + specularLift * 0.65f).coerceIn(0f, 0.50f) * weight)
            .coerceIn(0f, 1f)
        val outerMid = ((topWhiteAlpha * 1.25f + specularLift).coerceIn(0f, 0.72f) * 0.16f)
            .coerceIn(0f, 0.14f) * weight
        if (outerPeak > 0.001f || outerReflected > 0.001f) {
            drawRoundRect(
                brush = Brush.linearGradient(
                    0.00f to Color.White.copy(alpha = outerPeak),
                    0.24f to Color.White.copy(alpha = outerMid.coerceIn(0f, 1f)),
                    0.76f to Color.White.copy(alpha = outerMid.coerceIn(0f, 1f)),
                    1.00f to Color.White.copy(alpha = outerReflected),
                    start = Offset(rect.left, rect.top),
                    end = Offset(rect.left, rect.bottom),
                ),
                topLeft = rect.topLeft,
                size = rect.size,
                cornerRadius = outerCorner,
                style = Stroke(width = lerp(0.85.dp.toPx(), 1.30.dp.toPx(), clampedBoost)),
            )
        }

        val ringInsetPx = 2.2.dp.toPx()
        if (min(rect.width, rect.height) > ringInsetPx * 4f) {
            val insetLeft = rect.left + ringInsetPx
            val insetTop = rect.top + ringInsetPx
            val insetW = rect.width - ringInsetPx * 2f
            val insetH = rect.height - ringInsetPx * 2f
            val innerR = (cr - ringInsetPx).coerceIn(0f, min(insetW, insetH) * 0.5f)
            val innerCorner = CornerRadius(innerR, innerR)
            val insetTopLeft = Offset(insetLeft, insetTop)
            val insetSize = Size(insetW, insetH)

            val innerPeak = ((topWhiteAlpha * 0.58f).coerceIn(0f, 0.34f) * weight).coerceIn(0f, 1f)
            val innerReflect = ((bottomWhiteAlpha * 0.65f).coerceIn(0f, 0.24f) * weight).coerceIn(0f, 1f)
            if (innerPeak > 0.002f) {
                drawRoundRect(
                    brush = Brush.linearGradient(
                        0.00f to Color.White.copy(alpha = innerPeak),
                        0.30f to Color.Transparent,
                        0.74f to Color.Transparent,
                        1.00f to Color.White.copy(alpha = innerReflect),
                        start = Offset(insetLeft, insetTop),
                        end = Offset(insetLeft, insetTop + insetH),
                    ),
                    topLeft = insetTopLeft,
                    size = insetSize,
                    cornerRadius = innerCorner,
                    style = Stroke(width = 0.85.dp.toPx()),
                )
            }
            val innerLipAlpha = (0.06f * weight).coerceIn(0f, 1f)
            if (innerLipAlpha > 0.001f) {
                drawRoundRect(
                    brush = Brush.verticalGradient(
                        0.00f to Color.Black.copy(alpha = innerLipAlpha),
                        0.38f to Color.Transparent,
                        1.00f to Color.Transparent,
                        startY = insetTop,
                        endY = insetTop + insetH,
                    ),
                    topLeft = insetTopLeft,
                    size = insetSize,
                    cornerRadius = innerCorner,
                    style = Stroke(width = 0.75.dp.toPx()),
                )
            }
        }
    }
}
