package com.amplayer.navidrome.core.liquidmenu

import android.graphics.Paint as AndroidPaint
import android.graphics.RuntimeShader
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp as lerpFloat
import com.amplayer.navidrome.core.jelly.JellyPhysics
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdropEffects
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.liquidBackdropSurface
import com.amplayer.navidrome.core.liquidglass.tokens.DynamicGlassTint
import com.amplayer.navidrome.core.liquidglass.tokens.GlassSurfaceRole
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassPalette
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassEnvironment
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassPalette
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tokens.ResolvedGlassEngine
import com.amplayer.navidrome.core.liquidglass.tokens.resolveGlassEngine
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidPressHighlightTuning
import com.amplayer.navidrome.core.liquidglass.tuning.LocalLiquidGlassTuning
import com.kyant.capsule.ContinuousRoundedRectangle

private val ReusablePanelEdgeGlowPath: ThreadLocal<Path> = object : ThreadLocal<Path>() {
    override fun initialValue(): Path = Path()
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
        const val DARK_TOP_FILL_ALPHA: Float = 0.44f
        const val DARK_BOTTOM_FILL_ALPHA: Float = 0.48f
        const val DARK_FALLBACK_FILL_ALPHA: Float = 0.86f
        const val LIGHT_TOP_FILL_ALPHA: Float = 0.58f
        const val LIGHT_BOTTOM_FILL_ALPHA: Float = 0.54f
        const val LIGHT_FALLBACK_TOP_FILL_ALPHA: Float = 0.86f
        const val LIGHT_FALLBACK_BOTTOM_FILL_ALPHA: Float = 0.84f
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
                    topFill = topColor.copy(alpha = LIGHT_TOP_FILL_ALPHA),
                    bottomFill = bottomColor.copy(alpha = LIGHT_BOTTOM_FILL_ALPHA),
                    fallbackTopFill = topColor.copy(alpha = LIGHT_FALLBACK_TOP_FILL_ALPHA),
                    fallbackBottomFill = bottomColor.copy(alpha = LIGHT_FALLBACK_BOTTOM_FILL_ALPHA),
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
 * Continuous per-frame specular rim recipe for [Modifier.liquidMenuGlassPanel].
 *
 * Keeps stroke geometry, corner curvature, and diagonal specular alphas identical across launch,
 * mid-morph, settled rest, and collapse (zero post-settle highlight/shape handoff snaps), while
 * preserving a subtle outer contact hairline on light canvases and soft stretch glint on pull.
 */
@Immutable
internal data class LiquidMenuRimSpec(
    val innerVignetteAlpha: Float,
    val outerContactAlpha: Float,
    val specularStrokeWidthDp: Float,
    val specularTopLeftAlpha: Float,
    val specularMidAlpha: Float,
    val specularBottomRightAlpha: Float,
    val stretchGlintAlpha: Float,
) {
    companion object {
        const val SPECULAR_STROKE_WIDTH_DP: Float = 0.75f
        const val LIGHT_OUTER_CONTACT_ALPHA: Float = 0.055f

        fun resolve(
            colors: LiquidMenuSurfaceColors,
            isDarkSurface: Boolean,
            opticsWeight: Float,
            stretchEdgeGlowIntensity: Float,
            pressTuning: LiquidPressHighlightTuning,
        ): LiquidMenuRimSpec {
            val weight = if (opticsWeight.isFinite()) opticsWeight.coerceIn(0f, 1f) else 0f
            val stretch = if (stretchEdgeGlowIntensity.isFinite()) {
                stretchEdgeGlowIntensity.coerceIn(0f, 1f)
            } else {
                0f
            }

            val innerVignetteAlpha = ((if (isDarkSurface) 0.10f else 0.045f) * weight).coerceIn(0f, 0.20f)
            val outerContactAlpha = if (isDarkSurface) 0f else (LIGHT_OUTER_CONTACT_ALPHA * weight).coerceIn(0f, 0.12f)
            val topLeftBoost = pressTuning.scaledAlpha(if (isDarkSurface) 0.18f else 0.34f)
            val midBoost = pressTuning.scaledAlpha(if (isDarkSurface) 0.06f else 0.08f)
            val bottomRightBoost = pressTuning.scaledAlpha(if (isDarkSurface) 0.12f else 0.20f)

            val tlAlpha = ((colors.borderSpecTopLeft.alpha + topLeftBoost) * weight)
                .coerceIn(0f, if (isDarkSurface) 0.26f else 0.48f)
            val midBase = if (isDarkSurface) colors.borderSpecMid.alpha else 0.06f
            val midAlpha = ((midBase + midBoost) * weight)
                .coerceIn(0f, if (isDarkSurface) 0.10f else 0.16f)
            val brAlpha = ((colors.borderSpecBottomRight.alpha + bottomRightBoost) * weight)
                .coerceIn(0f, if (isDarkSurface) 0.20f else 0.34f)

            val stretchGlintAlpha = pressTuning.scaledAlpha(
                MAX_STRETCH_RIM_GLINT_ALPHA * stretch * weight,
            ).coerceIn(0f, MAX_STRETCH_RIM_GLINT_ALPHA)

            return LiquidMenuRimSpec(
                innerVignetteAlpha = innerVignetteAlpha,
                outerContactAlpha = outerContactAlpha,
                specularStrokeWidthDp = SPECULAR_STROKE_WIDTH_DP,
                specularTopLeftAlpha = tlAlpha,
                specularMidAlpha = midAlpha,
                specularBottomRightAlpha = brAlpha,
                stretchGlintAlpha = stretchGlintAlpha,
            )
        }
    }
}

/**
 * Renders the Liquid Menu panel's localized frosted glass surface via `:core:liquidglass`
 * [Modifier.liquidBackdropSurface] at live physical dimensions:
 * - Continuous G2 rounded silhouette (`ContinuousRoundedRectangle(cornerRadiusDp.dp)`) morphing
 *   continuously from overrounded droplet to final resting corner radius with zero post-settle
 *   corner jump.
 * - Calibrated translucent glass fill (`0.44f–0.48f` dark, `0.58f–0.54f` light; `0.86f` dark /
 *   `0.86f–0.84f` light on API 29-32 fallback) allowing live 4dp artwork refraction around the
 *   curved perimeter while keeping menu text crisp across busy backdrops.
 * - Dynamic launch & overscroll perimeter lens refraction driven by [edgeLensBoostProvider] and
 *   [flexFrameProvider].
 * - Smoothly blooming exterior drop shadow (`shadowRadius = 24.dp`, `shadowOffsetY = 8.dp`) driven
 *   continuously by [shadowProgressProvider] with zero post-expand settle pop.
 * - Unified inline diagonal specular bevel and whisper-soft stretched-rim glint in `onDrawFront`
 *   with zero offscreen `HighlightNode` allocation and zero post-settle edge flicker.
 */
@Composable
fun Modifier.liquidMenuGlassPanel(
    cornerRadiusDpProvider: () -> Float,
    opticsWeightProvider: () -> Float = { 1f },
    edgeLensBoostProvider: () -> Float = { 1f },
    flexFrameProvider: () -> LiquidMenuFlexFrame = { LiquidMenuFlexFrame.Rest },
    @Suppress("UNUSED_PARAMETER") isMorphingProvider: () -> Boolean = { false },
    shadowProgressProvider: () -> Float = { 1f },
    layerBlock: (GraphicsLayerScope.() -> Unit)? = null,
    backdrop: LiquidBackdrop? = LocalLiquidBackdrop.current,
    isDarkSurface: Boolean = LocalLiquidGlassEnvironment.current.isDark,
    ambientPalette: LiquidGlassPalette? = LocalLiquidGlassPalette.current,
    shadowRadius: Dp = 24.dp,
    shadowOffsetY: Dp = 8.dp,
): Modifier {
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
    val shapeCache = remember { CachedMenuShapeHolder() }
    val analyticalShadowShader = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching { RuntimeShader(ANALYTICAL_ROUNDED_SHADOW_AGSL) }.getOrNull()
        } else {
            null
        }
    }
    val analyticalShadowPaint = remember { AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG) }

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

    // Keep G2 ContinuousRoundedRectangle invariant across morphing and settled rest with
    // 0.25dp quantized caching so the panel silhouette never snaps between corner curves.
    fun readSafeShape(): Shape = shapeCache.get(radiusDp = readSafeCornerRadiusDp())

    val useAnalyticalBackdropShadow = analyticalShadowShader != null &&
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        resolveGlassEngine(
            tier = glassTier,
            sdkInt = Build.VERSION.SDK_INT,
            blurEnabled = true,
            hasBackdrop = backdrop != null,
        ) == ResolvedGlassEngine.LIQUID_GLASS_BACKDROP

    return this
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
            layerBlock = layerBlock,
            // Inline analytical specular bevel in onDrawFront owns the perimeter rim continuously
            // from launch through settled rest, avoiding offscreen HighlightNode allocation and
            // eliminating the post-settle BlendMode.Plus edge flash.
            highlight = null,
            // Analytical AGSL drop shadow & inset rim replace offscreen Shadow and InnerShadow
            // RenderNodes, avoiding large transient VRAM allocations on QHD+ Skia Vulkan.
            shadow = null,
            innerShadow = null,
            onDrawSurface = {
                drawRect(brush = fillBrush)
            },
            onDrawFront = {
                drawSubtleGlassRimAndStretchGlint(
                    cornerRadiusPx = readSafeCornerRadiusDp().dp.toPx(),
                    colors = colors,
                    isDarkSurface = isDarkSurface,
                    opticsWeight = readSafeOpticsWeight(),
                    flex = flexFrameProvider(),
                    pressTuning = pressTuning,
                )
            },
            fallback = {
                this
                    .graphicsLayer {
                        layerBlock?.invoke(this)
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
                            cornerRadiusPx = readSafeCornerRadiusDp().dp.toPx(),
                            colors = colors,
                            isDarkSurface = isDarkSurface,
                            opticsWeight = readSafeOpticsWeight(),
                            flex = flexFrameProvider(),
                            pressTuning = pressTuning,
                        )
                    }
            },
        )
        .let { base ->
            if (useAnalyticalBackdropShadow && analyticalShadowShader != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val shadowUniformCache = remember { AnalyticalMenuShadowUniformCache() }
                base.drawBehind {
                    val shadowAlpha = LiquidMenuShadowMath.computeBackdropShadowAlpha(
                        openProgress = readSafeShadowProgress(),
                        opticsWeight = readSafeOpticsWeight(),
                    )
                    if (shadowAlpha <= 0.005f || size.width <= 1f || size.height <= 1f) return@drawBehind
                    val blurPx = shadowRadius.toPx().coerceAtLeast(1f)
                    val offsetYPx = shadowOffsetY.toPx()
                    val pad = blurPx * 1.55f
                    val crPx = readSafeCornerRadiusDp().dp.toPx()
                        .coerceIn(1f, size.minDimension * 0.5f)
                    val sigma = blurPx * 0.52f
                    val effectiveShadowAlpha = (colors.shadowColor.alpha * shadowAlpha * 1.12f).coerceIn(0f, 0.72f)
                    val uniformsChanged = shadowUniformCache.updateIfChanged(
                        widthPx = size.width,
                        heightPx = size.height,
                        cornerRadiusPx = crPx,
                        offsetYPx = offsetYPx,
                        sigma = sigma,
                        alpha = effectiveShadowAlpha,
                    )
                    if (uniformsChanged || analyticalShadowPaint.shader !== analyticalShadowShader) {
                        analyticalShadowShader.setFloatUniform("uBoxSize", size.width, size.height)
                        analyticalShadowShader.setFloatUniform("uCornerRadius", crPx)
                        analyticalShadowShader.setFloatUniform("uOffsetY", offsetYPx)
                        analyticalShadowShader.setFloatUniform("uSigma", sigma)
                        analyticalShadowShader.setFloatUniform("uShadowAlpha", effectiveShadowAlpha)
                        analyticalShadowPaint.shader = null
                        analyticalShadowPaint.shader = analyticalShadowShader
                    }
                    drawIntoCanvas { canvas ->
                        canvas.nativeCanvas.drawRect(
                            -pad,
                            -pad + offsetYPx.coerceAtMost(0f),
                            size.width + pad,
                            size.height + pad + offsetYPx.coerceAtLeast(0f),
                            analyticalShadowPaint,
                        )
                    }
                }
            } else {
                base
            }
        }
}

private class AnalyticalMenuShadowUniformCache {
    private var valid: Boolean = false
    private var lastWBits: Int = 0
    private var lastHBits: Int = 0
    private var lastCrBits: Int = 0
    private var lastOyBits: Int = 0
    private var lastSigmaBits: Int = 0
    private var lastAlphaBits: Int = 0

    fun updateIfChanged(
        widthPx: Float,
        heightPx: Float,
        cornerRadiusPx: Float,
        offsetYPx: Float,
        sigma: Float,
        alpha: Float,
    ): Boolean {
        val wBits = widthPx.toRawBits()
        val hBits = heightPx.toRawBits()
        val crBits = cornerRadiusPx.toRawBits()
        val oyBits = offsetYPx.toRawBits()
        val sBits = sigma.toRawBits()
        val aBits = alpha.toRawBits()
        if (
            valid &&
            wBits == lastWBits &&
            hBits == lastHBits &&
            crBits == lastCrBits &&
            oyBits == lastOyBits &&
            sBits == lastSigmaBits &&
            aBits == lastAlphaBits
        ) {
            return false
        }
        valid = true
        lastWBits = wBits
        lastHBits = hBits
        lastCrBits = crBits
        lastOyBits = oyBits
        lastSigmaBits = sBits
        lastAlphaBits = aBits
        return true
    }
}

internal class CachedMenuShapeHolder {
    private var lastRadiusKey: Int = Int.MIN_VALUE
    private var cachedShape: ContinuousRoundedRectangle? = null

    fun get(radiusDp: Float): ContinuousRoundedRectangle {
        val safeRadius = if (radiusDp.isFinite()) radiusDp.coerceAtLeast(1f) else LiquidMenuAnchor.DEFAULT_CORNER_RADIUS_DP
        val key = (safeRadius * 4f).toInt()
        val existing = cachedShape
        if (key != lastRadiusKey || existing == null) {
            lastRadiusKey = key
            val created = ContinuousRoundedRectangle((key * 0.25f).dp)
            cachedShape = created
            return created
        }
        return existing
    }
}

/**
 * Draws the unified hardware-accelerated diagonal specular glass rim, subtle inner depth vignette,
 * light-mode outer contact hairline, and stretched-rim glint on pull via analytical `drawRoundRect`
 * (zero CPU SW Path Mask allocation and zero morph-to-rest handoff discontinuity).
 */
private fun DrawScope.drawSubtleGlassRimAndStretchGlint(
    cornerRadiusPx: Float,
    colors: LiquidMenuSurfaceColors,
    isDarkSurface: Boolean,
    opticsWeight: Float,
    flex: LiquidMenuFlexFrame,
    pressTuning: LiquidPressHighlightTuning,
) {
    if (size.width <= 1f || size.height <= 1f) return
    val weight = opticsWeight.coerceIn(0f, 1f)
    if (weight <= 0.01f) return

    val safeRadius = cornerRadiusPx.coerceIn(0f, size.minDimension * 0.5f)
    val corner = CornerRadius(safeRadius, safeRadius)
    val rim = LiquidMenuRimSpec.resolve(
        colors = colors,
        isDarkSurface = isDarkSurface,
        opticsWeight = weight,
        stretchEdgeGlowIntensity = flex.edgeGlowIntensity,
        pressTuning = pressTuning,
    )

    // 0. Hardware inset rim vignette for subtle edge depth
    if (rim.innerVignetteAlpha > 0.002f) {
        drawRoundRect(
            color = Color.Black.copy(alpha = rim.innerVignetteAlpha),
            cornerRadius = corner,
            style = Stroke(width = 3.5.dp.toPx()),
        )
    }

    // 1. Delicate outer contact hairline on light canvases for crisp separation over white pages
    if (rim.outerContactAlpha > 0.002f) {
        drawRoundRect(
            color = Color.Black.copy(alpha = rim.outerContactAlpha),
            cornerRadius = corner,
            style = Stroke(width = 0.5.dp.toPx()),
        )
    }

    // 2. Whisper-soft specular edge glint along the stretched rim (<= 0.07f scaled)
    if (rim.stretchGlintAlpha > 0.002f && flex.edgeGlowSide != LiquidMenuPullEdge.NONE) {
        val isBottom = flex.edgeGlowSide == LiquidMenuPullEdge.BOTTOM
        val rimY = if (isBottom) size.height else 0f
        val focalX = size.width * flex.touchXFraction.coerceIn(0.15f, 0.85f)
        val endY = if (isBottom) size.height * 0.65f else size.height * 0.35f
        drawRoundRect(
            brush = Brush.linearGradient(
                0.0f to colors.edgeGlowTint.copy(alpha = rim.stretchGlintAlpha),
                0.35f to colors.edgeGlowTint.copy(alpha = rim.stretchGlintAlpha * 0.35f),
                1.0f to Color.Transparent,
                start = Offset(focalX, rimY),
                end = Offset(size.width * 0.5f, endY),
            ),
            cornerRadius = corner,
            style = Stroke(width = 0.9.dp.toPx()),
            blendMode = BlendMode.Screen,
        )
    }

    // 3. Continuous diagonal 45-degree white specular bevel (identical across morph and rest)
    drawRoundRect(
        brush = Brush.linearGradient(
            0.0f to Color.White.copy(alpha = rim.specularTopLeftAlpha),
            0.35f to Color.White.copy(alpha = rim.specularMidAlpha),
            0.65f to Color.White.copy(alpha = rim.specularMidAlpha),
            1.0f to Color.White.copy(alpha = rim.specularBottomRightAlpha),
            start = Offset.Zero,
            end = Offset(size.width, size.height),
        ),
        cornerRadius = corner,
        style = Stroke(width = rim.specularStrokeWidthDp.dp.toPx()),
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

/**
 * Single-pass analytical rounded-rectangle exterior drop shadow AGSL shader.
 * Evaluates smooth Gaussian falloff outside the live rounded-rect outline and strictly cuts out
 * the translucent glass interior (`panelSdf < 0.0`) with zero offscreen `VkImage` allocations.
 */
private const val ANALYTICAL_ROUNDED_SHADOW_AGSL: String = """
uniform float2 uBoxSize;
uniform float uCornerRadius;
uniform float uOffsetY;
uniform float uSigma;
uniform float uShadowAlpha;

float roundedBoxSdf(float2 p, float2 halfSize, float r) {
    float2 q = abs(p) - max(halfSize - float2(r), float2(0.0));
    return length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - r;
}

half4 main(float2 coord) {
    float2 halfSize = uBoxSize * 0.5;
    float r = min(uCornerRadius, min(halfSize.x, halfSize.y));
    float panelSdf = roundedBoxSdf(coord - halfSize, halfSize, r);
    if (panelSdf <= 0.0) {
        return half4(0.0);
    }
    float shadowSdf = roundedBoxSdf(coord - float2(halfSize.x, halfSize.y + uOffsetY), halfSize, r);
    float s = max(uSigma, 1.0);
    float d = max(shadowSdf, 0.0) / s;
    float falloff = exp(-0.5 * d * d);
    float edgeMask = smoothstep(0.0, 1.5, panelSdf);
    float a = clamp(uShadowAlpha * falloff * edgeMask, 0.0, 1.0);
    return half4(0.0, 0.0, 0.0, a);
}
"""
