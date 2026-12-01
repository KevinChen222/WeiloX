package com.amplayer.navidrome.core.liquidmenu

import android.graphics.BlurMaskFilter
import android.graphics.Paint as AndroidPaint
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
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
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp as lerpFloat
import com.amplayer.navidrome.core.jelly.JellyPhysics
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdropEffects
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdropHighlight
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdropInnerShadow
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdropShadow
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.liquidBackdropSurface
import com.amplayer.navidrome.core.liquidglass.tokens.DynamicGlassTint
import com.amplayer.navidrome.core.liquidglass.tokens.GlassSurfaceRole
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassPalette
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassEnvironment
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassPalette
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidPressHighlightTuning
import com.amplayer.navidrome.core.liquidglass.tuning.LocalLiquidGlassTuning
import com.kyant.capsule.ContinuousRoundedRectangle

private val ReusablePanelEdgeGlowPath: ThreadLocal<Path> = object : ThreadLocal<Path>() {
    override fun initialValue(): Path = Path()
}

private val ReusableOffsetShadowPath: ThreadLocal<Path> = object : ThreadLocal<Path>() {
    override fun initialValue(): Path = Path()
}

private class OffsetShadowPaintCache {
    val paint: AndroidPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG)
    var lastBlurPx: Float = -1f
}

private val ReusableOffsetShadowPaint: ThreadLocal<OffsetShadowPaintCache> =
    object : ThreadLocal<OffsetShadowPaintCache>() {
        override fun initialValue(): OffsetShadowPaintCache = OffsetShadowPaintCache()
    }

/**
 * Calibrated translucent glass surface colors for a Liquid Menu panel.
 */
@Immutable
data class LiquidMenuSurfaceColors(
    val topFill: Color,
    val bottomFill: Color,
    val fallbackTopFill: Color,
    val fallbackBottomFill: Color,
    val shadowColor: Color,
    val borderSpecTopLeft: Color,
    val borderSpecBottomRight: Color,
    val borderSpecMid: Color,
    val edgeGlowTint: Color,
) {
    companion object {
        const val DARK_TOP_FILL_ALPHA: Float = 0.45f
        const val DARK_BOTTOM_FILL_ALPHA: Float = 0.49f
        const val DARK_FALLBACK_FILL_ALPHA: Float = 0.86f
        const val DARK_SHADOW_ALPHA: Float = 0.48f
        const val DARK_RIM_HAIRLINE_MAX_ALPHA: Float = 0.12f

        fun resolve(
            isDarkSurface: Boolean,
            palette: LiquidGlassPalette?,
        ): LiquidMenuSurfaceColors {
            val dynamic = DynamicGlassTint.resolve(
                role = GlassSurfaceRole.CONTEXT_MENU,
                palette = palette,
                isDarkSurface = isDarkSurface,
            )

            return if (isDarkSurface) {
                val baseDark = Color(0xFF18181A)
                val topColor = lerp(baseDark, dynamic.primaryFill.copy(alpha = 1f), 0.35f)
                val bottomColor = lerp(Color(0xFF141416), dynamic.secondaryFill.copy(alpha = 1f), 0.30f)
                LiquidMenuSurfaceColors(
                    topFill = topColor.copy(alpha = DARK_TOP_FILL_ALPHA),
                    bottomFill = bottomColor.copy(alpha = DARK_BOTTOM_FILL_ALPHA),
                    fallbackTopFill = topColor.copy(alpha = DARK_FALLBACK_FILL_ALPHA),
                    fallbackBottomFill = bottomColor.copy(alpha = DARK_FALLBACK_FILL_ALPHA),
                    shadowColor = Color.Black.copy(alpha = DARK_SHADOW_ALPHA),
                    borderSpecTopLeft = Color.White.copy(alpha = DARK_RIM_HAIRLINE_MAX_ALPHA),
                    borderSpecBottomRight = Color.White.copy(alpha = 0.09f),
                    borderSpecMid = Color.White.copy(alpha = 0.03f),
                    edgeGlowTint = Color(0xFFF4F8FF),
                )
            } else {
                val topColor = lerp(Color(0xFFF8F8FA), dynamic.primaryFill.copy(alpha = 1f), 0.35f)
                val bottomColor = lerp(Color(0xFFF0F1F6), dynamic.secondaryFill.copy(alpha = 1f), 0.35f)
                LiquidMenuSurfaceColors(
                    topFill = topColor.copy(alpha = 0.62f),
                    bottomFill = bottomColor.copy(alpha = 0.58f),
                    fallbackTopFill = topColor.copy(alpha = 0.88f),
                    fallbackBottomFill = bottomColor.copy(alpha = 0.86f),
                    shadowColor = Color.Black.copy(alpha = 0.22f),
                    borderSpecTopLeft = Color.White.copy(alpha = 0.22f),
                    borderSpecBottomRight = Color.White.copy(alpha = 0.14f),
                    borderSpecMid = Color.Black.copy(alpha = 0.04f),
                    edgeGlowTint = Color.White,
                )
            }
        }
    }
}

/**
 * Pure, C2-smooth shadow ramp math for [Modifier.liquidMenuGlassPanel] so both the surrounding
 * backdrop elevation shadow and the downward-offset exterior shadow bloom organically during
 * expansion and fade cleanly during collapse — eliminating any abrupt post-settle shadow flash.
 */
internal object LiquidMenuShadowMath {
    const val OFFSET_SHADOW_START_PROGRESS: Float = 0.14f
    const val OFFSET_SHADOW_END_PROGRESS: Float = 0.94f
    const val BACKDROP_SHADOW_LAUNCH_FLOOR: Float = 0.04f

    fun computeOffsetShadowWeight(
        openProgress: Float,
        opticsWeight: Float,
    ): Float {
        val safeOpen = if (openProgress.isFinite()) openProgress.coerceIn(0f, 1f) else 0f
        val safeOptics = if (opticsWeight.isFinite()) opticsWeight.coerceIn(0f, 1f) else 0f
        val span = (OFFSET_SHADOW_END_PROGRESS - OFFSET_SHADOW_START_PROGRESS).coerceAtLeast(1e-4f)
        val t = ((safeOpen - OFFSET_SHADOW_START_PROGRESS) / span).coerceIn(0f, 1f)
        return (JellyPhysics.smootherstep(t) * safeOptics).coerceIn(0f, 1f)
    }

    fun computeBackdropShadowAlpha(
        openProgress: Float,
        opticsWeight: Float,
    ): Float {
        val safeOpen = if (openProgress.isFinite()) openProgress.coerceIn(0f, 1f) else 0f
        val safeOptics = if (opticsWeight.isFinite()) opticsWeight.coerceIn(0f, 1f) else 0f
        val bloom = lerpFloat(BACKDROP_SHADOW_LAUNCH_FLOOR, 1f, JellyPhysics.smoothstep(safeOpen))
        return (bloom * safeOptics).coerceIn(0f, 1f)
    }
}

/**
 * Renders the Liquid Menu panel's localized frosted glass surface via `:core:liquidglass`
 * [Modifier.liquidBackdropSurface] at live physical dimensions:
 * - Continuous squircle (`ContinuousRoundedRectangle(cornerRadiusDp.dp)`) morphing dynamically
 *   from overrounded droplet to final `34.dp` radius.
 * - Calibrated translucent glass fill (`0.45f–0.49f` dark, `0.86f` API 29-32 fallback) allowing
 *   vivid live artwork refraction around the curved `34.dp` perimeter while keeping white text crisp.
 * - Dynamic launch & overscroll perimeter lens refraction driven by [edgeLensBoostProvider] and
 *   [flexFrameProvider] (`* (1f + 0.30f * edgeGlowIntensity)`).
 * - Smoothly blooming exterior drop shadow (`shadowRadius = 24.dp`, `shadowOffsetY = 8.dp`) driven
 *   continuously by [shadowProgressProvider] with zero post-expand settle pop.
 * - Optical `LiquidBackdropHighlight` edge refraction plus an ultra-delicate (`<= 0.12f`) diagonal
 *   hairline and whisper-soft (`<= 0.07f` scaled) stretched-rim specular glint.
 */
@Composable
fun Modifier.liquidMenuGlassPanel(
    cornerRadiusDpProvider: () -> Float,
    opticsWeightProvider: () -> Float = { 1f },
    edgeLensBoostProvider: () -> Float = { 1f },
    flexFrameProvider: () -> LiquidMenuFlexFrame = { LiquidMenuFlexFrame.Rest },
    isMorphingProvider: () -> Boolean = { false },
    shadowProgressProvider: () -> Float = { 1f },
    backdrop: LiquidBackdrop? = LocalLiquidBackdrop.current,
    isDarkSurface: Boolean = LocalLiquidGlassEnvironment.current.isDark,
    ambientPalette: LiquidGlassPalette? = LocalLiquidGlassPalette.current,
    shadowRadius: Dp = 24.dp,
    shadowOffsetY: Dp = 8.dp,
): Modifier {
    @Suppress("UNUSED_VARIABLE")
    val keepCompatMorphingProvider = isMorphingProvider
    val glassTier = LocalLiquidGlassTier.current
    val tuning = LocalLiquidGlassTuning.current
    val panelOptics = tuning.optics.contextMenuPanel
    val pressTuning = tuning.pressHighlight

    val colors = remember(isDarkSurface, ambientPalette) {
        LiquidMenuSurfaceColors.resolve(
            isDarkSurface = isDarkSurface,
            palette = ambientPalette,
        )
    }

    val fillBrush = remember(colors) {
        Brush.verticalGradient(colors = listOf(colors.topFill, colors.bottomFill))
    }
    val fallbackFillBrush = remember(colors) {
        Brush.verticalGradient(colors = listOf(colors.fallbackTopFill, colors.fallbackBottomFill))
    }
    val shapeCache = remember { CachedSquircleShapeHolder() }

    fun readSafeOpticsWeight(): Float =
        opticsWeightProvider().let { if (it.isFinite()) it.coerceIn(0f, 1f) else 1f }

    fun readSafeShadowProgress(): Float =
        shadowProgressProvider().let { if (it.isFinite()) it.coerceIn(0f, 1f) else 1f }

    fun readSafeEdgeLensBoost(): Float =
        edgeLensBoostProvider().let { if (it.isFinite()) it.coerceIn(0.5f, 2.2f) else 1f }

    fun readSafeCornerRadiusDp(): Float =
        cornerRadiusDpProvider().let {
            if (it.isFinite()) it.coerceAtLeast(1f) else LiquidMenuAnchor.DEFAULT_CORNER_RADIUS_DP
        }

    fun readSafeShape(): Shape = shapeCache.get(readSafeCornerRadiusDp())

    return this
        .drawBehind {
            val weight = readSafeOpticsWeight()
            val offsetShadowWeight = LiquidMenuShadowMath.computeOffsetShadowWeight(
                openProgress = readSafeShadowProgress(),
                opticsWeight = weight,
            )
            if (offsetShadowWeight > 0.005f &&
                shadowOffsetY > 0.dp &&
                size.width > 1f &&
                size.height > 1f
            ) {
                drawExteriorOffsetDropShadow(
                    cornerRadiusPx = readSafeCornerRadiusDp().dp.toPx(),
                    shadowRadiusPx = shadowRadius.toPx(),
                    shadowOffsetYPx = shadowOffsetY.toPx(),
                    shadowColor = colors.shadowColor,
                    weight = offsetShadowWeight,
                )
            }
        }
        .liquidBackdropSurface(
            backdrop = backdrop,
            shape = ::readSafeShape,
            glassTier = glassTier,
            effects = { _ ->
                val weight = readSafeOpticsWeight()
                if (weight <= 0.01f) {
                    LiquidBackdropEffects.Disabled
                } else {
                    val lensBoost = readSafeEdgeLensBoost()
                    val stretchIntensity = flexFrameProvider().edgeGlowIntensity.coerceIn(0f, 1f)
                    val stretchRefractionBoost = 1f + STRETCH_REFRACTION_BOOST * stretchIntensity
                    val heightBoost = (1f + 0.35f * (lensBoost - 1f)).coerceIn(0.6f, 1.75f)
                    LiquidBackdropEffects(
                        blurRadiusPx = panelOptics.blurRadius.toPx() * weight,
                        refractionHeightPx = panelOptics.refractionHeight.toPx() * weight * heightBoost,
                        refractionAmountPx = panelOptics.refractionAmount.toPx() * weight * lensBoost * stretchRefractionBoost,
                        depthEffect = panelOptics.depthEffect,
                        chromaticAberration = panelOptics.chromaticAberration,
                        applyVibrancy = panelOptics.vibrancy,
                    )
                }
            },
            canSampleBackdrop = {
                readSafeOpticsWeight() > 0.01f
            },
            highlight = {
                val weight = readSafeOpticsWeight()
                if (weight <= 0.01f) {
                    null
                } else {
                    LiquidBackdropHighlight(
                        width = 0.75.dp,
                        blurRadius = 0.65.dp,
                        alpha = (pressTuning.scaledAlpha(if (isDarkSurface) 0.42f else 0.56f) * weight)
                            .coerceIn(0f, 1f),
                        color = Color.White.copy(alpha = if (isDarkSurface) 0.62f else 0.82f),
                        angle = 45f,
                        falloff = 1.2f,
                    )
                }
            },
            shadow = {
                val shadowAlpha = LiquidMenuShadowMath.computeBackdropShadowAlpha(
                    openProgress = readSafeShadowProgress(),
                    opticsWeight = readSafeOpticsWeight(),
                )
                if (shadowAlpha <= 0.005f) {
                    null
                } else {
                    LiquidBackdropShadow(
                        radius = shadowRadius,
                        color = colors.shadowColor,
                        alpha = shadowAlpha,
                    )
                }
            },
            innerShadow = {
                val weight = readSafeOpticsWeight()
                if (weight <= 0.01f) {
                    null
                } else {
                    LiquidBackdropInnerShadow(
                        radius = 7.dp,
                        alpha = (if (isDarkSurface) 0.16f else 0.06f) * weight,
                    )
                }
            },
            onDrawSurface = {
                drawRect(brush = fillBrush)
            },
            onDrawFront = {
                drawSubtleGlassRimAndStretchGlint(
                    shape = readSafeShape(),
                    colors = colors,
                    opticsWeight = readSafeOpticsWeight(),
                    flex = flexFrameProvider(),
                    pressTuning = pressTuning,
                )
            },
            fallback = {
                this
                    .graphicsLayer {
                        val shadowAlpha = LiquidMenuShadowMath.computeBackdropShadowAlpha(
                            openProgress = readSafeShadowProgress(),
                            opticsWeight = readSafeOpticsWeight(),
                        )
                        shadowElevation = shadowRadius.toPx() * 0.75f * shadowAlpha
                        shape = readSafeShape()
                        clip = false
                        ambientShadowColor = colors.shadowColor
                        spotShadowColor = colors.shadowColor
                    }
                    .drawWithContent {
                        val currentShape = readSafeShape()
                        val outline = currentShape.createOutline(size, layoutDirection, this)
                        drawClippedOutline(outline) {
                            drawRect(brush = fallbackFillBrush)
                            this@drawWithContent.drawContent()
                        }
                        drawSubtleGlassRimAndStretchGlint(
                            shape = currentShape,
                            colors = colors,
                            opticsWeight = readSafeOpticsWeight(),
                            flex = flexFrameProvider(),
                            pressTuning = pressTuning,
                        )
                    }
            },
        )
}

/**
 * Draws a soft downward-offset exterior ambient shadow strictly outside the panel's outline
 * (`ClipOp.Difference`) so the semi-transparent glass interior is never darkened.
 *
 * Uses `native.drawRoundRect` (instead of a cubic-bezier squircle `Path`) so Android HWUI/Skia
 * takes the GPU analytical RRect blur fast path rather than CPU alpha-mask rasterization.
 */
private fun DrawScope.drawExteriorOffsetDropShadow(
    cornerRadiusPx: Float,
    shadowRadiusPx: Float,
    shadowOffsetYPx: Float,
    shadowColor: Color,
    weight: Float,
) {
    val blurPx = (shadowRadiusPx * 0.65f).coerceIn(1f, 64f)
    val effectiveAlpha = (shadowColor.alpha * 0.42f * weight).coerceIn(0f, 0.48f)
    if (effectiveAlpha <= 0.004f) return

    val safeRadius = cornerRadiusPx.coerceIn(0f, size.minDimension * 0.5f)
    val path = (ReusableOffsetShadowPath.get() ?: Path()).apply {
        rewind()
        addRoundRect(
            RoundRect(
                left = 0f,
                top = 0f,
                right = size.width,
                bottom = size.height,
                cornerRadius = CornerRadius(safeRadius, safeRadius),
            ),
        )
    }

    clipPath(path, clipOp = ClipOp.Difference) {
        drawIntoCanvas { canvas ->
            val cache = ReusableOffsetShadowPaint.get() ?: OffsetShadowPaintCache()
            val paint = cache.paint
            paint.color = shadowColor.copy(alpha = effectiveAlpha).toArgb()
            if (cache.lastBlurPx != blurPx) {
                paint.maskFilter = BlurMaskFilter(blurPx, BlurMaskFilter.Blur.NORMAL)
                cache.lastBlurPx = blurPx
            }
            val native = canvas.nativeCanvas
            native.save()
            native.translate(0f, shadowOffsetYPx)
            native.drawRoundRect(0f, 0f, size.width, size.height, safeRadius, safeRadius, paint)
            native.restore()
        }
    }
}

private class CachedSquircleShapeHolder {
    private var lastRadiusKey: Int = Int.MIN_VALUE
    private var cachedShape: ContinuousRoundedRectangle =
        ContinuousRoundedRectangle(LiquidMenuAnchor.DEFAULT_CORNER_RADIUS_DP.dp)

    fun get(radiusDp: Float): ContinuousRoundedRectangle {
        val safeRadius = if (radiusDp.isFinite()) radiusDp.coerceAtLeast(1f) else LiquidMenuAnchor.DEFAULT_CORNER_RADIUS_DP
        val key = (safeRadius * 4f).toInt()
        if (key != lastRadiusKey) {
            lastRadiusKey = key
            cachedShape = ContinuousRoundedRectangle((key * 0.25f).dp)
        }
        return cachedShape
    }
}

/**
 * Draws an ultra-delicate diagonal rim hairline (`<= 0.12f`) plus a whisper-soft (`<= 0.07f`
 * scaled) specular glint along the stretched rim during rubberband overscroll pulls.
 * All heavy interior `BlendMode.Plus` fog blobs are intentionally omitted so real live backdrop
 * refraction carries the overscroll optical feedback.
 */
private fun DrawScope.drawSubtleGlassRimAndStretchGlint(
    shape: Shape,
    colors: LiquidMenuSurfaceColors,
    opticsWeight: Float,
    flex: LiquidMenuFlexFrame,
    pressTuning: LiquidPressHighlightTuning,
) {
    if (size.width <= 1f || size.height <= 1f) return
    val weight = opticsWeight.coerceIn(0f, 1f)
    if (weight <= 0.01f) return

    val outline = shape.createOutline(size, layoutDirection, this)

    // 1. Whisper-soft specular edge glint along the stretched rim (<= 0.07f scaled)
    val stretchGlintAlpha = pressTuning.scaledAlpha(
        MAX_STRETCH_RIM_GLINT_ALPHA * flex.edgeGlowIntensity.coerceIn(0f, 1f) * weight,
    ).coerceAtMost(MAX_STRETCH_RIM_GLINT_ALPHA)
    if (stretchGlintAlpha > 0.002f && flex.edgeGlowSide != LiquidMenuPullEdge.NONE) {
        drawClippedOutline(outline) {
            val isBottom = flex.edgeGlowSide == LiquidMenuPullEdge.BOTTOM
            val rimY = if (isBottom) size.height else 0f
            val focalX = size.width * flex.touchXFraction.coerceIn(0.15f, 0.85f)
            val endY = if (isBottom) size.height * 0.65f else size.height * 0.35f
            drawOutline(
                outline = outline,
                brush = Brush.linearGradient(
                    0.0f to colors.edgeGlowTint.copy(alpha = stretchGlintAlpha),
                    0.35f to colors.edgeGlowTint.copy(alpha = stretchGlintAlpha * 0.35f),
                    1.0f to Color.Transparent,
                    start = Offset(focalX, rimY),
                    end = Offset(size.width * 0.5f, endY),
                ),
                style = Stroke(width = 0.9.dp.toPx()),
                blendMode = BlendMode.Screen,
            )
        }
    }

    // 2. Ultra-delicate diagonal specular hairline (optical LiquidBackdropHighlight owns the primary rim)
    val tlAlpha = (colors.borderSpecTopLeft.alpha * weight).coerceIn(0f, 0.24f)
    val midAlpha = (colors.borderSpecMid.alpha * weight).coerceIn(0f, 0.12f)
    val brAlpha = (colors.borderSpecBottomRight.alpha * weight).coerceIn(0f, 0.18f)
    drawOutline(
        outline = outline,
        brush = Brush.linearGradient(
            0.0f to colors.borderSpecTopLeft.copy(alpha = tlAlpha),
            0.35f to colors.borderSpecMid.copy(alpha = midAlpha),
            0.65f to colors.borderSpecMid.copy(alpha = midAlpha),
            1.0f to colors.borderSpecBottomRight.copy(alpha = brAlpha),
            start = Offset.Zero,
            end = Offset(size.width, size.height),
        ),
        style = Stroke(width = 0.5.dp.toPx()),
    )
}

private inline fun DrawScope.drawClippedOutline(
    outline: Outline,
    block: DrawScope.() -> Unit,
) {
    when (outline) {
        is Outline.Rectangle -> {
            clipRect(
                left = outline.rect.left,
                top = outline.rect.top,
                right = outline.rect.right,
                bottom = outline.rect.bottom,
                block = block,
            )
        }

        else -> {
            val path = (ReusablePanelEdgeGlowPath.get() ?: Path()).apply {
                rewind()
                addOutline(outline)
            }
            clipPath(path, block = block)
        }
    }
}

private const val STRETCH_REFRACTION_BOOST: Float = 0.42f
private const val MAX_STRETCH_RIM_GLINT_ALPHA: Float = 0.07f
