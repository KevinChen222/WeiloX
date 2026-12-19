package com.amplayer.navidrome.core.liquidglass.physics

import androidx.compose.foundation.shape.AbsoluteCutCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.CutCornerShape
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
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidPressHighlightTuning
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

/**
 * Returns `true` strictly for true circular/G1 pills ([CircleShape]) where analytic `drawRoundRect`
 * matches the clip path 1:1. G2 continuous capsules (`MochiCapsule`, `ContinuousCapsule`) return
 * `false` so their specular contour and contact hairline stroke the cached G2 [Outline] matching
 * [HalfResLiquidBackdropNode]'s G2 clip path.
 */
internal fun isPillOrCircleShape(shape: Shape): Boolean = shape == CircleShape

/**
 * Returns `true` for rounded and G2 continuous [CornerBasedShape]s (`RoundedCornerShape`,
 * `CircleShape`, `AbsoluteRoundedCornerShape`, `ContinuousRoundedRectangle` including
 * `MochiRoundedRectangle` and `MochiCapsule`, and `AbsoluteContinuousRoundedRectangle`),
 * excluding chamfered cut-corner shapes.
 */
internal fun isHardwareRoundedShape(shape: Shape): Boolean =
    shape is CornerBasedShape &&
        shape !is CutCornerShape &&
        shape !is AbsoluteCutCornerShape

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
    val brushCache = ThreadHighlightBrushCache.get()!!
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
            brush = brushCache.haloBrush(
                highlightColor = highlightColor,
                coreAlpha = haloCoreAlpha,
                midAlpha = haloMidAlpha,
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
                    brush = brushCache.lightPoolBrush(
                        coreAlpha = coreAlpha,
                        midAlpha = midAlpha,
                        outerAlpha = outerAlpha,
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
                    brush = brushCache.lightPlusBrush(
                        plusCore = plusCore,
                        plusMid = plusMid,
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
                    brush = brushCache.darkPoolBrush(
                        highlightColor = highlightColor,
                        coreAlpha = coreAlpha,
                        midAlpha = midAlpha,
                        outerAlpha = outerAlpha,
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
                brush = brushCache.rimLinearBrush(
                    highlightColor = highlightColor,
                    rimPeakAlpha = rimPeakAlpha,
                    rimMidAlpha = rimMidAlpha,
                    edgeStart = edgeStart,
                    edgeEnd = edgeEnd,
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
    val brushCache = ThreadHighlightBrushCache.get()!!
    drawRect(
        brush = brushCache.rectVeilBrush(
            tintColor = tintColor,
            edgeAlpha = edgeAlpha,
            effectiveBodyAlpha = effectiveBodyAlpha,
            insetFrac = insetFrac,
            rectTop = rect.top,
            rectBottom = rect.bottom,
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
    val specularMidRatio: Float = 0.16f,
    val specularStrokeBaseDp: Float = 0.85f,
)

fun resolveDualContrastGlassContourParams(
    lightSurfaceWeight: Float,
    edgeBoost: Float,
    tuning: LiquidPressHighlightTuning = LiquidPressHighlightTuning.Default,
    backdropDarkness: Float = 0f,
): DualContrastGlassContourParams {
    val safeLight = if (lightSurfaceWeight.isFinite()) lightSurfaceWeight.coerceIn(0f, 1f) else 0f
    val clampedBoost = if (edgeBoost.isFinite()) edgeBoost.coerceIn(0f, 1f) else 0f
    val safeBackdropDark = if (backdropDarkness.isFinite()) backdropDarkness.coerceIn(0f, 1f) else 0f
    val lightOnDarkBoost = safeLight * safeBackdropDark
    val lightDarkStroke = lerp(tuning.contourDarkAlphaLight, 0f, safeBackdropDark)
    val darkStrokeAlpha = lerp(tuning.contourDarkAlphaDark, lightDarkStroke, safeLight)
    val contactCenterRatio = lerp(0.24f, 0.72f, safeLight)
    val topBase = lerp(tuning.contourWhiteTopBaseDark, tuning.contourWhiteTopBaseLight, safeLight)
    val topPeak = lerp(tuning.contourWhiteTopPeakDark, tuning.contourWhiteTopPeakLight, safeLight)
    val bottomBase = lerp(tuning.contourWhiteBottomBaseDark, tuning.contourWhiteBottomBaseLight, safeLight)
    val bottomPeak = lerp(tuning.contourWhiteBottomPeakDark, tuning.contourWhiteBottomPeakLight, safeLight)
    val baseTopWhite = tuning.scaledAlpha(lerp(topBase, topPeak, clampedBoost))
    val baseBottomWhite = tuning.scaledAlpha(lerp(bottomBase, bottomPeak, clampedBoost))
    val topWhiteAlpha = lerp(baseTopWhite, maxOf(baseTopWhite, 0.48f), lightOnDarkBoost)
    val bottomWhiteAlpha = lerp(baseBottomWhite, maxOf(baseBottomWhite, 0.26f), lightOnDarkBoost)
    return DualContrastGlassContourParams(
        darkStrokeAlpha = darkStrokeAlpha,
        contactCenterRatio = contactCenterRatio,
        topWhiteAlpha = topWhiteAlpha,
        bottomWhiteAlpha = bottomWhiteAlpha,
        specularMidRatio = lerp(0.16f, 0.34f, lightOnDarkBoost),
        specularStrokeBaseDp = lerp(0.85f, 1.05f, lightOnDarkBoost),
    )
}

/**
 * Draws a dual-contrast adaptive contour with layered 3D curved-lens rings (zero rainbow
 * chromatic aberration):
 * 1. Whisper-soft outer contact hairline on pure-white light surfaces (dissolving to `0f` over
 *    dark covers in Light mode so zero dark perimeter line appears).
 * 2. Outer vertical Fresnel specular ring (top primary highlight + bottom reflection), lifting
 *    to a crisp ~2–3px luminous bright white inner rim when Light-mode glass floats over dark covers.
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
    backdropDarkness: Float = if (isLightSurface) 0f else 1f,
) {
    if (size.width <= 1f || size.height <= 1f) return
    val clampedBoost = edgeBoost.coerceIn(0f, 1f)
    val safeLight = if (lightSurfaceWeight.isFinite()) lightSurfaceWeight.coerceIn(0f, 1f) else 0f
    val params = resolveDualContrastGlassContourParams(
        lightSurfaceWeight = safeLight,
        edgeBoost = clampedBoost,
        tuning = tuning,
        backdropDarkness = backdropDarkness,
    )
    val darkStrokeAlpha = params.darkStrokeAlpha
    val topWhiteAlpha = params.topWhiteAlpha
    val bottomWhiteAlpha = params.bottomWhiteAlpha
    val specularLift = if (includeSpecularHighlight) 0.08f else 0f
    val specularWidthPx = lerp(params.specularStrokeBaseDp, 1.30f, clampedBoost).dp.toPx()

    // Hardware analytic drawRoundRect fast-path for pills/circles (0 Path allocs, 0 Path strokes).
    val contactStrokePx = 0.533.dp.toPx()
    val contactBrush = if (darkStrokeAlpha > 0.001f) {
        outlineCache?.getContactContourBrush(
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
    } else {
        null
    }
    if (useFastRoundRect && isPillOrCircleShape(shape)) {
        val outerRadius = size.minDimension * 0.5f
        val outerCorner = CornerRadius(outerRadius, outerRadius)
        if (contactBrush != null) {
            drawRoundRect(
                brush = contactBrush,
                cornerRadius = outerCorner,
                style = Stroke(width = contactStrokePx),
            )
        }
        if (topWhiteAlpha > 0.001f || bottomWhiteAlpha > 0.001f || specularLift > 0.001f) {
            val outerPeak = (topWhiteAlpha * 1.25f + specularLift).coerceIn(0f, 0.72f)
            val outerReflected = (bottomWhiteAlpha * 1.35f + specularLift * 0.65f).coerceIn(0f, 0.50f)
            val outerMid = (outerPeak * params.specularMidRatio).coerceIn(0f, 0.28f)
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
                style = Stroke(width = specularWidthPx),
            )
        }
        return
    }

    val outline = outlineCache?.getOuterOutline(shape, size, layoutDirection, this)
        ?: shape.createOutline(size, layoutDirection, this)

    if (contactBrush != null) {
        drawOutline(
            outline = outline,
            brush = contactBrush,
            style = Stroke(width = contactStrokePx),
        )
    }

    if (topWhiteAlpha > 0.001f || bottomWhiteAlpha > 0.001f || specularLift > 0.001f) {
        // Outer vertical top-down key/fill specular ring (angle = 0 deg)
        val outerPeak = (topWhiteAlpha * 1.25f + specularLift).coerceIn(0f, 0.72f)
        val outerReflected = (bottomWhiteAlpha * 1.35f + specularLift * 0.65f).coerceIn(0f, 0.50f)
        val outerMid = (outerPeak * params.specularMidRatio).coerceIn(0f, 0.28f)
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
            style = Stroke(width = specularWidthPx),
        )
    }
}

/**
 * Draws the exact same dual-contrast glass contour as [drawDualContrastGlassContour] for an
 * arbitrary animated [rect] and uniform [cornerRadiusPx], scaled cleanly by [alphaMultiplier].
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
    backdropDarkness: Float = if (isLightSurface) 0f else 1f,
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
        backdropDarkness = backdropDarkness,
    )
    val brushCache = ThreadHighlightBrushCache.get()!!
    val darkStrokeAlpha = (params.darkStrokeAlpha * weight).coerceIn(0f, 1f)
    if (darkStrokeAlpha > 0.001f) {
        val centerAlpha = (darkStrokeAlpha * params.contactCenterRatio).coerceIn(0f, 1f)
        drawRoundRect(
            brush = brushCache.rectContactBrush(
                darkStrokeAlpha = darkStrokeAlpha,
                centerAlpha = centerAlpha,
                rectLeft = rect.left,
                rectRight = rect.right,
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
        val basePeak = (topWhiteAlpha * 1.25f + specularLift).coerceIn(0f, 0.72f)
        val outerPeak = (basePeak * weight).coerceIn(0f, 1f)
        val outerReflected = ((bottomWhiteAlpha * 1.35f + specularLift * 0.65f).coerceIn(0f, 0.50f) * weight)
            .coerceIn(0f, 1f)
        val outerMid = ((basePeak * params.specularMidRatio).coerceIn(0f, 0.28f) * weight).coerceIn(0f, 1f)
        val specularWidthPx = lerp(params.specularStrokeBaseDp, 1.30f, clampedBoost).dp.toPx()
        if (outerPeak > 0.001f || outerReflected > 0.001f) {
            drawRoundRect(
                brush = brushCache.rectSpecularBrush(
                    outerPeak = outerPeak,
                    outerMid = outerMid,
                    outerReflected = outerReflected,
                    rectLeft = rect.left,
                    rectTop = rect.top,
                    rectBottom = rect.bottom,
                ),
                topLeft = rect.topLeft,
                size = rect.size,
                cornerRadius = outerCorner,
                style = Stroke(width = specularWidthPx),
            )
        }
    }
}

private val ThreadHighlightBrushCache: ThreadLocal<InteractiveHighlightBrushCache> =
    object : ThreadLocal<InteractiveHighlightBrushCache>() {
        override fun initialValue(): InteractiveHighlightBrushCache = InteractiveHighlightBrushCache()
    }

/**
 * Memoizes immutable Compose [Brush] instances keyed by exact IEEE-754 raw bits of all color,
 * stop, and coordinate inputs so stationary frames allocate zero brushes while any animated change
 * constructs a fresh immutable [Brush] without stale `ShaderBrush` size caching or in-place
 * `Shader.setLocalMatrix` mutation.
 */
private class InteractiveHighlightBrushCache {
    private var haloColor: Color = Color.Unspecified
    private var haloCoreBits: Int = 0
    private var haloMidBits: Int = 0
    private var haloCenterXBits: Int = 0
    private var haloCenterYBits: Int = 0
    private var haloRadiusBits: Int = 0
    private var cachedHaloBrush: Brush? = null

    private var lightPoolCoreBits: Int = 0
    private var lightPoolMidBits: Int = 0
    private var lightPoolOuterBits: Int = 0
    private var lightPoolCenterXBits: Int = 0
    private var lightPoolCenterYBits: Int = 0
    private var lightPoolRadiusBits: Int = 0
    private var cachedLightPoolBrush: Brush? = null

    private var lightPlusCoreBits: Int = 0
    private var lightPlusMidBits: Int = 0
    private var lightPlusCenterXBits: Int = 0
    private var lightPlusCenterYBits: Int = 0
    private var lightPlusRadiusBits: Int = 0
    private var cachedLightPlusBrush: Brush? = null

    private var darkPoolColor: Color = Color.Unspecified
    private var darkPoolCoreBits: Int = 0
    private var darkPoolMidBits: Int = 0
    private var darkPoolOuterBits: Int = 0
    private var darkPoolCenterXBits: Int = 0
    private var darkPoolCenterYBits: Int = 0
    private var darkPoolRadiusBits: Int = 0
    private var cachedDarkPoolBrush: Brush? = null

    private var rimColor: Color = Color.Unspecified
    private var rimPeakBits: Int = 0
    private var rimMidBits: Int = 0
    private var rimStartPacked: Long = 0L
    private var rimEndPacked: Long = 0L
    private var cachedRimLinearBrush: Brush? = null

    // 4-stop feathered veil includes exact (insetFrac, rectTop, rectBottom) in the brush cache key
    // so the ~3dp rim feather ramp matches resting capsules bit-for-bit at every morph height.
    private var veilBaseColor: Color = Color.Unspecified
    private var veilEdgeBits: Int = 0
    private var veilBodyBits: Int = 0
    private var veilInsetBits: Int = 0
    private var veilTopBits: Int = 0
    private var veilBottomBits: Int = 0
    private var cachedVeilBrush: Brush? = null

    private var rectContactFlankBits: Int = 0
    private var rectContactCenterBits: Int = 0
    private var rectContactLeftBits: Int = 0
    private var rectContactRightBits: Int = 0
    private var cachedRectContactBrush: Brush? = null

    private var rectSpecPeakBits: Int = 0
    private var rectSpecMidBits: Int = 0
    private var rectSpecReflBits: Int = 0
    private var rectSpecLeftBits: Int = 0
    private var rectSpecTopBits: Int = 0
    private var rectSpecBottomBits: Int = 0
    private var cachedRectSpecBrush: Brush? = null

    fun haloBrush(
        highlightColor: Color,
        coreAlpha: Float,
        midAlpha: Float,
        center: Offset,
        radius: Float,
    ): Brush {
        val coreBits = coreAlpha.toRawBits()
        val midBits = midAlpha.toRawBits()
        val cxBits = center.x.toRawBits()
        val cyBits = center.y.toRawBits()
        val rBits = radius.toRawBits()
        val prev = cachedHaloBrush
        if (
            prev != null &&
            highlightColor == haloColor &&
            coreBits == haloCoreBits &&
            midBits == haloMidBits &&
            cxBits == haloCenterXBits &&
            cyBits == haloCenterYBits &&
            rBits == haloRadiusBits
        ) {
            return prev
        }
        return Brush.radialGradient(
            0.0f to highlightColor.copy(alpha = coreAlpha),
            0.55f to highlightColor.copy(alpha = midAlpha),
            1.0f to Color.Transparent,
            center = center,
            radius = radius,
        ).also {
            haloColor = highlightColor
            haloCoreBits = coreBits
            haloMidBits = midBits
            haloCenterXBits = cxBits
            haloCenterYBits = cyBits
            haloRadiusBits = rBits
            cachedHaloBrush = it
        }
    }

    fun lightPoolBrush(
        coreAlpha: Float,
        midAlpha: Float,
        outerAlpha: Float,
        center: Offset,
        radius: Float,
    ): Brush {
        val coreBits = coreAlpha.toRawBits()
        val midBits = midAlpha.toRawBits()
        val outerBits = outerAlpha.toRawBits()
        val cxBits = center.x.toRawBits()
        val cyBits = center.y.toRawBits()
        val rBits = radius.toRawBits()
        val prev = cachedLightPoolBrush
        if (
            prev != null &&
            coreBits == lightPoolCoreBits &&
            midBits == lightPoolMidBits &&
            outerBits == lightPoolOuterBits &&
            cxBits == lightPoolCenterXBits &&
            cyBits == lightPoolCenterYBits &&
            rBits == lightPoolRadiusBits
        ) {
            return prev
        }
        return Brush.radialGradient(
            0.0f to Color.White.copy(alpha = coreAlpha),
            0.42f to Color(0xFFD8ECFF).copy(alpha = midAlpha),
            0.78f to Color(0xFF9AC8FF).copy(alpha = outerAlpha),
            1.0f to Color.Transparent,
            center = center,
            radius = radius,
        ).also {
            lightPoolCoreBits = coreBits
            lightPoolMidBits = midBits
            lightPoolOuterBits = outerBits
            lightPoolCenterXBits = cxBits
            lightPoolCenterYBits = cyBits
            lightPoolRadiusBits = rBits
            cachedLightPoolBrush = it
        }
    }

    fun lightPlusBrush(
        plusCore: Float,
        plusMid: Float,
        center: Offset,
        radius: Float,
    ): Brush {
        val coreBits = plusCore.toRawBits()
        val midBits = plusMid.toRawBits()
        val cxBits = center.x.toRawBits()
        val cyBits = center.y.toRawBits()
        val rBits = radius.toRawBits()
        val prev = cachedLightPlusBrush
        if (
            prev != null &&
            coreBits == lightPlusCoreBits &&
            midBits == lightPlusMidBits &&
            cxBits == lightPlusCenterXBits &&
            cyBits == lightPlusCenterYBits &&
            rBits == lightPlusRadiusBits
        ) {
            return prev
        }
        return Brush.radialGradient(
            0.0f to Color.White.copy(alpha = plusCore),
            0.52f to Color.White.copy(alpha = plusMid),
            1.0f to Color.Transparent,
            center = center,
            radius = radius,
        ).also {
            lightPlusCoreBits = coreBits
            lightPlusMidBits = midBits
            lightPlusCenterXBits = cxBits
            lightPlusCenterYBits = cyBits
            lightPlusRadiusBits = rBits
            cachedLightPlusBrush = it
        }
    }

    fun darkPoolBrush(
        highlightColor: Color,
        coreAlpha: Float,
        midAlpha: Float,
        outerAlpha: Float,
        center: Offset,
        radius: Float,
    ): Brush {
        val coreBits = coreAlpha.toRawBits()
        val midBits = midAlpha.toRawBits()
        val outerBits = outerAlpha.toRawBits()
        val cxBits = center.x.toRawBits()
        val cyBits = center.y.toRawBits()
        val rBits = radius.toRawBits()
        val prev = cachedDarkPoolBrush
        if (
            prev != null &&
            highlightColor == darkPoolColor &&
            coreBits == darkPoolCoreBits &&
            midBits == darkPoolMidBits &&
            outerBits == darkPoolOuterBits &&
            cxBits == darkPoolCenterXBits &&
            cyBits == darkPoolCenterYBits &&
            rBits == darkPoolRadiusBits
        ) {
            return prev
        }
        return Brush.radialGradient(
            0.0f to highlightColor.copy(alpha = coreAlpha),
            0.40f to highlightColor.copy(alpha = midAlpha),
            0.78f to highlightColor.copy(alpha = outerAlpha),
            1.0f to Color.Transparent,
            center = center,
            radius = radius,
        ).also {
            darkPoolColor = highlightColor
            darkPoolCoreBits = coreBits
            darkPoolMidBits = midBits
            darkPoolOuterBits = outerBits
            darkPoolCenterXBits = cxBits
            darkPoolCenterYBits = cyBits
            darkPoolRadiusBits = rBits
            cachedDarkPoolBrush = it
        }
    }

    fun rimLinearBrush(
        highlightColor: Color,
        rimPeakAlpha: Float,
        rimMidAlpha: Float,
        edgeStart: Offset,
        edgeEnd: Offset,
    ): Brush {
        val peakBits = rimPeakAlpha.toRawBits()
        val midBits = rimMidAlpha.toRawBits()
        val prev = cachedRimLinearBrush
        if (
            prev != null &&
            highlightColor == rimColor &&
            peakBits == rimPeakBits &&
            midBits == rimMidBits &&
            edgeStart.packedValue == rimStartPacked &&
            edgeEnd.packedValue == rimEndPacked
        ) {
            return prev
        }
        return Brush.linearGradient(
            0.0f to highlightColor.copy(alpha = rimPeakAlpha),
            0.42f to highlightColor.copy(alpha = rimMidAlpha),
            1.0f to Color.Transparent,
            start = edgeStart,
            end = edgeEnd,
        ).also {
            rimColor = highlightColor
            rimPeakBits = peakBits
            rimMidBits = midBits
            rimStartPacked = edgeStart.packedValue
            rimEndPacked = edgeEnd.packedValue
            cachedRimLinearBrush = it
        }
    }

    fun rectVeilBrush(
        tintColor: Color,
        edgeAlpha: Float,
        effectiveBodyAlpha: Float,
        insetFrac: Float,
        rectTop: Float,
        rectBottom: Float,
    ): Brush {
        val eBits = edgeAlpha.toRawBits()
        val bBits = effectiveBodyAlpha.toRawBits()
        val iBits = insetFrac.toRawBits()
        val topBits = rectTop.toRawBits()
        val bottomBits = rectBottom.toRawBits()
        val prev = cachedVeilBrush
        if (
            prev != null &&
            tintColor == veilBaseColor &&
            eBits == veilEdgeBits &&
            bBits == veilBodyBits &&
            iBits == veilInsetBits &&
            topBits == veilTopBits &&
            bottomBits == veilBottomBits
        ) {
            return prev
        }
        val edgeColor = tintColor.copy(alpha = edgeAlpha)
        val bodyColor = tintColor.copy(alpha = effectiveBodyAlpha)
        return Brush.verticalGradient(
            0.0f to edgeColor,
            insetFrac to bodyColor,
            1f - insetFrac to bodyColor,
            1.0f to edgeColor,
            startY = rectTop,
            endY = rectBottom,
        ).also {
            veilBaseColor = tintColor
            veilEdgeBits = eBits
            veilBodyBits = bBits
            veilInsetBits = iBits
            veilTopBits = topBits
            veilBottomBits = bottomBits
            cachedVeilBrush = it
        }
    }

    fun rectContactBrush(
        darkStrokeAlpha: Float,
        centerAlpha: Float,
        rectLeft: Float,
        rectRight: Float,
    ): Brush {
        val fBits = darkStrokeAlpha.toRawBits()
        val cBits = centerAlpha.toRawBits()
        val lBits = rectLeft.toRawBits()
        val rBits = rectRight.toRawBits()
        val prev = cachedRectContactBrush
        if (
            prev != null &&
            fBits == rectContactFlankBits &&
            cBits == rectContactCenterBits &&
            lBits == rectContactLeftBits &&
            rBits == rectContactRightBits
        ) {
            return prev
        }
        val flank = Color.Black.copy(alpha = darkStrokeAlpha)
        val center = Color.Black.copy(alpha = centerAlpha)
        return Brush.horizontalGradient(
            0.00f to flank,
            0.22f to center,
            0.78f to center,
            1.00f to flank,
            startX = rectLeft,
            endX = rectRight,
        ).also {
            rectContactFlankBits = fBits
            rectContactCenterBits = cBits
            rectContactLeftBits = lBits
            rectContactRightBits = rBits
            cachedRectContactBrush = it
        }
    }

    fun rectSpecularBrush(
        outerPeak: Float,
        outerMid: Float,
        outerReflected: Float,
        rectLeft: Float,
        rectTop: Float,
        rectBottom: Float,
    ): Brush {
        val pBits = outerPeak.toRawBits()
        val mBits = outerMid.toRawBits()
        val rBits = outerReflected.toRawBits()
        val lBits = rectLeft.toRawBits()
        val topBits = rectTop.toRawBits()
        val botBits = rectBottom.toRawBits()
        val prev = cachedRectSpecBrush
        if (
            prev != null &&
            pBits == rectSpecPeakBits &&
            mBits == rectSpecMidBits &&
            rBits == rectSpecReflBits &&
            lBits == rectSpecLeftBits &&
            topBits == rectSpecTopBits &&
            botBits == rectSpecBottomBits
        ) {
            return prev
        }
        return Brush.linearGradient(
            0.00f to Color.White.copy(alpha = outerPeak),
            0.24f to Color.White.copy(alpha = outerMid),
            0.76f to Color.White.copy(alpha = outerMid),
            1.00f to Color.White.copy(alpha = outerReflected),
            start = Offset(rectLeft, rectTop),
            end = Offset(rectLeft, rectBottom),
        ).also {
            rectSpecPeakBits = pBits
            rectSpecMidBits = mBits
            rectSpecReflBits = rBits
            rectSpecLeftBits = lBits
            rectSpecTopBits = topBits
            rectSpecBottomBits = botBits
            cachedRectSpecBrush = it
        }
    }
}
