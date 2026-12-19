package com.amplayer.navidrome.core.liquidglass.components

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdropEffects
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdropShadow
import com.amplayer.navidrome.core.liquidglass.optics.LiquidGlassExteriorShadowPainter
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.isLiquidGlassLensSupportedShape
import com.amplayer.navidrome.core.liquidglass.optics.liquidBackdropSurface
import com.amplayer.navidrome.core.liquidglass.physics.LiquidGlassOutlineCache
import com.amplayer.navidrome.core.liquidglass.physics.drawDualContrastGlassContour
import com.amplayer.navidrome.core.liquidglass.physics.drawInsetFeatheredGlassVeil
import com.amplayer.navidrome.core.liquidglass.physics.isPillOrCircleShape
import com.amplayer.navidrome.core.liquidglass.tokens.DynamicGlassTint
import com.amplayer.navidrome.core.liquidglass.tokens.GlassSurfaceRole
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassPalette
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassEnvironment
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassPalette
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tokens.ResolvedGlassEngine
import com.amplayer.navidrome.core.liquidglass.tokens.resolveGlassEngine
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidGlassFaceRecipe
import com.amplayer.navidrome.core.liquidglass.tuning.LocalLiquidGlassTuning
import com.kyant.capsule.ContinuousCapsule

/**
 * Unified pure Liquid Glass surface modifier built on [Modifier.liquidBackdropSurface].
 *
 * Renders live optical vibrancy + hardware blur + size-clamped edge lens refraction + specular
 * highlight from Frame 0 on API 33+, falling back to a purely translucent glass veil with specular
 * hairline when no [LiquidBackdrop] is attached or on API 29-32.
 */
@Composable
fun Modifier.liquidGlassSurface(
    shape: Shape,
    blurRadius: Dp = LocalLiquidGlassTuning.current.optics.surfaceDefault.blurRadius,
    tintColor: Color = LocalLiquidGlassEnvironment.current.defaultSurfaceTint,
    borderColor: Color = LocalLiquidGlassEnvironment.current.defaultBorderHighlight,
    blurEnabled: Boolean = true,
    showBorder: Boolean = true,
    glassTier: LiquidGlassTier = LocalLiquidGlassTier.current,
    backdrop: LiquidBackdrop? = LocalLiquidBackdrop.current,
    refractionHeight: Dp = LocalLiquidGlassTuning.current.optics.surfaceDefault.refractionHeight,
    refractionAmount: Dp = LocalLiquidGlassTuning.current.optics.surfaceDefault.refractionAmount,
    dynamicRole: GlassSurfaceRole? = null,
    canSampleBackdrop: (() -> Boolean)? = null,
    elevationShadow: (() -> LiquidBackdropShadow?)? = null,
    outerContactStrokeColor: Color = Color.Unspecified,
    tintColorProvider: (() -> Color)? = null,
    outerContactStrokeColorProvider: (() -> Color)? = null,
    layerBlock: (GraphicsLayerScope.() -> Unit)? = null,
    useFastRoundRect: (() -> Boolean)? = null,
    faceDarkFraction: Float? = null,
    faceDarkFractionProvider: (() -> Float)? = null,
    faceRecipeOverride: LiquidGlassFaceRecipe? = null,
): Modifier {
    val env = LocalLiquidGlassEnvironment.current
    val tuning = LocalLiquidGlassTuning.current
    val optics = tuning.optics
    val highlightTuning = tuning.pressHighlight
    val outlineCache = remember { LiquidGlassOutlineCache() }
    val exteriorShadowPainter = remember(elevationShadow != null) {
        if (elevationShadow != null) LiquidGlassExteriorShadowPainter() else null
    }
    val roleOptics = when (dynamicRole) {
        GlassSurfaceRole.BOTTOM_DOCK -> optics.dockCapsule
        GlassSurfaceRole.MINI_PLAYER -> optics.miniPlayerCapsule
        GlassSurfaceRole.CONTEXT_MENU -> optics.contextMenuPanel
        else -> optics.surfaceDefault
    }
    val dynamicPalette = LocalLiquidGlassPalette.current
    val appearance = resolveLiquidGlassSurfaceAppearance(
        tintColor = tintColor,
        defaultTintBarColor = env.defaultSurfaceTint,
        borderColor = borderColor,
        palette = dynamicPalette,
        isDarkSurface = env.isDark,
        dynamicRole = dynamicRole,
    )

    val engine = resolveGlassEngine(
        tier = glassTier,
        sdkInt = Build.VERSION.SDK_INT,
        blurEnabled = blurEnabled,
        hasBackdrop = backdrop != null,
    )
    val lensShapeSupported = isLiquidGlassLensSupportedShape(shape)
    val useInlineContour =
        engine == ResolvedGlassEngine.LIQUID_GLASS_BACKDROP && showBorder && lensShapeSupported
    val hasOuterContactStroke = outerContactStrokeColorProvider != null ||
        (outerContactStrokeColor.isSpecified && outerContactStrokeColor.alpha > 0.001f)
    val isPillShape = isPillOrCircleShape(shape)

    val glassLayer = this.liquidBackdropSurface(
        backdrop = backdrop,
        shape = { shape },
        blurEnabled = blurEnabled,
        glassTier = glassTier,
        effects = { size ->
            if (canSampleBackdrop?.invoke() == false) {
                LiquidBackdropEffects.Disabled
            } else {
                val isLargeFace = (size.minDimension / density) > LiquidGlassFaceRecipe.LARGE_FACE_MIN_DIM_DP ||
                    dynamicRole == GlassSurfaceRole.CONTEXT_MENU
                val isClearFace = dynamicRole == GlassSurfaceRole.ON_ARTWORK_BUTTON
                val darkFrac = faceDarkFractionProvider?.invoke() ?: faceDarkFraction
                val resolvedFace = faceRecipeOverride ?: LiquidGlassFaceRecipe.resolve(
                    isDark = env.isDark,
                    isOled = env.isOled,
                    isLarge = isLargeFace,
                    isClear = isClearFace,
                    isTinted = glassTier.isTintedStyle(),
                    darkFraction = darkFrac,
                )
                LiquidBackdropEffects(
                    blurRadiusPx = blurRadius.toPx(),
                    refractionHeightPx = refractionHeight.toPx(),
                    refractionAmountPx = refractionAmount.toPx(),
                    depthEffect = roleOptics.depthEffect,
                    chromaticAberration = roleOptics.chromaticAberration,
                    applyVibrancy = roleOptics.vibrancy,
                    outerRefractionHeightPx = roleOptics.outerRefractionHeight.toPx(),
                    outerRefractionAmountPx = roleOptics.outerRefractionAmount.toPx(),
                    outerRefractionOpacity = roleOptics.outerRefractionOpacity,
                    faceRecipe = resolvedFace,
                )
            }
        },
        layerBlock = layerBlock,
        canSampleBackdrop = canSampleBackdrop?.let { gate -> { gate() } },
        onDrawBehind = if (elevationShadow != null && exteriorShadowPainter != null) {
            {
                val spec = elevationShadow()
                if (spec != null) {
                    exteriorShadowPainter.draw(
                        drawScope = this,
                        shape = shape,
                        shadow = spec,
                    )
                }
            }
        } else {
            null
        },
        onDrawSurface = {
            val resolvedTint = tintColorProvider?.invoke() ?: appearance.tintColor
            drawInsetFeatheredGlassVeil(
                tintColor = resolvedTint,
                outlineCache = outlineCache,
            )
        },
        onDrawFront = if (showBorder || hasOuterContactStroke) {
            {
                val fastRoundRect = isPillShape || useFastRoundRect?.invoke() == true
                if (showBorder && lensShapeSupported) {
                    val liveDarkFrac = faceDarkFractionProvider?.invoke() ?: faceDarkFraction
                    val lightSurfaceWeight = resolveLiquidGlassSurfaceLightWeight(
                        isDarkSurface = env.isDark,
                        faceDarkFraction = liveDarkFrac,
                    )
                    val safeBackdropDarkness = liveDarkFrac?.takeIf { it.isFinite() }?.coerceIn(0f, 1f)
                        ?: if (env.isDark) 1f else 0f
                    drawDualContrastGlassContour(
                        shape = shape,
                        isLightSurface = lightSurfaceWeight >= 0.5f,
                        edgeBoost = 0f,
                        tuning = highlightTuning,
                        outlineCache = outlineCache,
                        useFastRoundRect = fastRoundRect,
                        includeSpecularHighlight = useInlineContour,
                        lightSurfaceWeight = lightSurfaceWeight,
                        backdropDarkness = safeBackdropDarkness,
                    )
                }
                val contactColor = outerContactStrokeColorProvider?.invoke() ?: outerContactStrokeColor
                if (contactColor.isSpecified && contactColor.alpha > 0.001f) {
                    if (fastRoundRect && isPillShape) {
                        val r = size.minDimension * 0.5f
                        drawRoundRect(
                            color = contactColor,
                            cornerRadius = CornerRadius(r, r),
                            style = Stroke(width = 0.5.dp.toPx()),
                        )
                    } else {
                        val outline = outlineCache.getOuterOutline(shape, size, layoutDirection, this)
                        drawOutline(
                            outline = outline,
                            color = contactColor,
                            style = Stroke(width = 0.5.dp.toPx()),
                        )
                    }
                }
            }
        } else {
            null
        },
        allowHalfResBackdrop = true,
        fallback = {
            val resolvedFallbackTint = when {
                tintColorProvider != null -> tintColorProvider()
                dynamicRole != null -> DynamicGlassTint.resolveStaticFallbackFill(
                    isDarkSurface = env.isDark,
                    isOled = env.isOled,
                )
                else -> appearance.tintColor
            }
            val clearVeil = resolvedFallbackTint.copy(
                alpha = resolvedFallbackTint.alpha.coerceAtMost(
                    resolveStaticFallbackGlassMaxAlpha(isDark = env.isDark),
                ),
            )
            val shadowSpec = elevationShadow?.invoke()
            val withShadow = if (shadowSpec != null && shadowSpec.alpha > 0.001f && shadowSpec.radius > 0.dp) {
                val shadowColor = shadowSpec.color.copy(
                    alpha = (shadowSpec.color.alpha * shadowSpec.alpha).coerceIn(0f, 1f),
                )
                this.shadow(
                    elevation = (shadowSpec.radius * 0.45f).coerceAtLeast(2.dp),
                    shape = shape,
                    clip = false,
                    ambientColor = shadowColor,
                    spotColor = shadowColor,
                )
            } else {
                this
            }
            val baseFallback = withShadow
                .clip(shape)
                .background(color = clearVeil, shape = shape)
            val contactColor = outerContactStrokeColorProvider?.invoke() ?: outerContactStrokeColor
            if (contactColor.isSpecified && contactColor.alpha > 0.001f) {
                baseFallback.border(width = 0.5.dp, color = contactColor, shape = shape)
            } else {
                baseFallback
            }
        },
    )

    if (!showBorder || useInlineContour) {
        return glassLayer
    }

    val specularBorder = remember(appearance.borderTop, appearance.borderBottom) {
        Brush.verticalGradient(
            colors = listOf(appearance.borderTop, appearance.borderBottom),
        )
    }
    return glassLayer.border(width = 0.5.dp, brush = specularBorder, shape = shape)
}

/**
 * Zero-blur luminous glass pill used over rich fluid artwork backgrounds: uses translucent fill +
 * subtle top-lit specular hairline with zero offscreen RenderEffect allocation.
 */
@Composable
fun Modifier.onArtworkGlassPill(
    shape: Shape = ContinuousCapsule,
    tintColor: Color = LocalLiquidGlassEnvironment.current.defaultOnArtworkPillTint,
    borderTopAlpha: Float = 0.16f,
    borderBottomAlpha: Float = 0.05f,
): Modifier {
    val highlightBrush = remember(borderTopAlpha, borderBottomAlpha) {
        Brush.verticalGradient(
            colors = listOf(
                Color.White.copy(alpha = borderTopAlpha),
                Color.White.copy(alpha = borderBottomAlpha),
            ),
        )
    }
    return this
        .clip(shape)
        .background(color = tintColor, shape = shape)
        .border(width = 0.5.dp, brush = highlightBrush, shape = shape)
}

const val LIQUID_GLASS_STATIC_FALLBACK_MAX_ALPHA_LIGHT: Float = 0.64f
const val LIQUID_GLASS_STATIC_FALLBACK_MAX_ALPHA_DARK: Float = 0.54f

/**
 * Resolves the surface polarity weight (`1f` = light frosted glass, `0f` = dark glass) for
 * [Modifier.liquidGlassSurface] contours and press highlights.
 *
 * Strictly follows theme polarity ([isDarkSurface]) so Light-mode capsules stay light frosted glass
 * over dark album covers and Dark-mode capsules stay dark glass over bright artwork.
 */
fun resolveLiquidGlassSurfaceLightWeight(
    isDarkSurface: Boolean,
    faceDarkFraction: Float?,
): Float {
    @Suppress("UNUSED_VARIABLE")
    val ignoredBackdropDarkness = faceDarkFraction
    return if (isDarkSurface) 0f else 1f
}

/**
 * Maximum fill opacity applied to clear translucent glass surfaces and buttons on API 29-32 or
 * no-backdrop static fallback (`0.64f` Light / `0.54f` Dark) so adjacent capsules and circular
 * buttons render with Glasmio-calibrated readability.
 */
fun resolveStaticFallbackGlassMaxAlpha(isDark: Boolean): Float =
    if (isDark) LIQUID_GLASS_STATIC_FALLBACK_MAX_ALPHA_DARK else LIQUID_GLASS_STATIC_FALLBACK_MAX_ALPHA_LIGHT

/**
 * Resolves the unified soft outer elevation shadow shared across floating Liquid Glass bottom
 * dock capsules, search capsule, MiniPlayer bar, adjacent circular buttons, and large menu panels.
 *
 * - Large panels (`isLargeSurface = true`): `24.dp` radius, `0.18f` alpha, `offsetY = 8.dp`.
 * - Dark mode (`isDarkSurface = true`): `8.dp` radius, `0.16f` alpha, `offsetY = 8.dp`.
 * - Light mode (`isDarkSurface = false`): restrained airy diffusion on pure white (`10.dp`,
 *   `0.055f` alpha, `offsetY = 4.dp`, zero dark perimeter line) smoothly deepening to a soft
 *   grounding drop shadow over dark covers (`12.dp`, `0.20f` alpha, `offsetY = 6.dp`).
 */
fun resolveLiquidGlassElevationShadow(
    isDarkSurface: Boolean,
    backdropDarkness: Float? = null,
    elevationScale: Float = 1f,
    isLargeSurface: Boolean = false,
): LiquidBackdropShadow {
    val scale = if (elevationScale.isFinite()) elevationScale.coerceIn(0f, 2f) else 1f
    if (isLargeSurface) {
        return LiquidBackdropShadow(
            radius = 24.dp,
            color = Color.Black.copy(alpha = (0.18f * scale).coerceIn(0f, 0.30f)),
            alpha = 1f,
            offsetY = 8.dp,
        )
    }
    if (isDarkSurface) {
        val shadowAlpha = (0.16f * scale).coerceIn(0f, 0.28f)
        return LiquidBackdropShadow(
            radius = 8.dp,
            color = Color.Black.copy(alpha = shadowAlpha),
            alpha = 1f,
            offsetY = 8.dp,
        )
    }
    val darkness = backdropDarkness?.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f
    val radiusDp = lerp(10f, 12f, darkness)
    val shadowAlpha = (lerp(0.055f, 0.20f, darkness) * scale).coerceIn(0f, 0.28f)
    val offsetYDp = lerp(4f, 6f, darkness)
    return LiquidBackdropShadow(
        radius = radiusDp.dp,
        color = Color.Black.copy(alpha = shadowAlpha),
        alpha = 1f,
        offsetY = offsetYDp.dp,
    )
}

/**
 * Returns [Color.Transparent] so floating Liquid Glass capsules never stack a second dark outer
 * perimeter stroke on top of [drawDualContrastGlassContour] (eliminating dark edge lines on pure
 * white backgrounds while preserving crisp silhouette definition via contour + elevation shadow).
 */
fun resolveLiquidGlassOuterContactStrokeColor(
    isDarkSurface: Boolean,
    backdropDarkness: Float? = null,
): Color {
    @Suppress("UNUSED_VARIABLE")
    val ignoredIsDark = isDarkSurface
    @Suppress("UNUSED_VARIABLE")
    val ignoredDarkness = backdropDarkness
    return Color.Transparent
}

/**
 * Decouples visual chrome (analytical exterior shadow, translucent glass veil, dual-contrast
 * contour, and specular rim) from [canSampleBackdrop]. Pausing backdrop sampling during navigation
 * transitions skips only offscreen backdrop capture and blur/lens shaders so visible glass
 * surfaces render with shadow and contour from Frame 0 instead of popping in after transition end.
 */
@Immutable
data class LiquidGlassBackdropGatePolicy(
    val sampleBackdropAndEffects: Boolean,
    val drawExteriorShadow: Boolean,
    val drawSurfaceVeil: Boolean,
    val drawFrontContour: Boolean,
)

private val BACKDROP_GATE_POLICY_ACTIVE = LiquidGlassBackdropGatePolicy(
    sampleBackdropAndEffects = true,
    drawExteriorShadow = true,
    drawSurfaceVeil = true,
    drawFrontContour = true,
)

private val BACKDROP_GATE_POLICY_PAUSED = LiquidGlassBackdropGatePolicy(
    sampleBackdropAndEffects = false,
    drawExteriorShadow = true,
    drawSurfaceVeil = true,
    drawFrontContour = true,
)

fun resolveLiquidGlassBackdropGatePolicy(
    canSampleBackdrop: Boolean,
): LiquidGlassBackdropGatePolicy =
    if (canSampleBackdrop) BACKDROP_GATE_POLICY_ACTIVE else BACKDROP_GATE_POLICY_PAUSED

@Immutable
data class LiquidGlassSurfaceAppearance(
    val tintColor: Color,
    val borderTop: Color,
    val borderBottom: Color,
)

fun resolveLiquidGlassSurfaceAppearance(
    tintColor: Color,
    defaultTintBarColor: Color,
    borderColor: Color,
    palette: LiquidGlassPalette?,
    isDarkSurface: Boolean,
    dynamicRole: GlassSurfaceRole? = null,
): LiquidGlassSurfaceAppearance {
    val shouldUseDynamic = dynamicRole != null || (palette != null && tintColor == defaultTintBarColor)
    if (shouldUseDynamic) {
        val tokens = DynamicGlassTint.resolve(
            role = dynamicRole ?: GlassSurfaceRole.CLEAR_CONTROL,
            palette = palette,
            isDarkSurface = isDarkSurface,
        )
        return LiquidGlassSurfaceAppearance(
            tintColor = tokens.primaryFill,
            borderTop = tokens.borderTop.copy(alpha = tokens.borderTop.alpha.coerceAtMost(0.32f)),
            borderBottom = tokens.borderBottom.copy(alpha = tokens.borderBottom.alpha.coerceAtMost(0.16f)),
        )
    }
    return LiquidGlassSurfaceAppearance(
        tintColor = tintColor,
        borderTop = borderColor.copy(alpha = (borderColor.alpha * 1.15f).coerceAtMost(0.18f)),
        borderBottom = borderColor.copy(alpha = (borderColor.alpha * 0.72f).coerceAtMost(0.12f)),
    )
}
