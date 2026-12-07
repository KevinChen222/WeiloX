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
        effects = { _ ->
            if (canSampleBackdrop?.invoke() == false) {
                LiquidBackdropEffects.Disabled
            } else {
                LiquidBackdropEffects(
                    blurRadiusPx = blurRadius.toPx(),
                    refractionHeightPx = refractionHeight.toPx(),
                    refractionAmountPx = refractionAmount.toPx(),
                    depthEffect = roleOptics.depthEffect,
                    chromaticAberration = roleOptics.chromaticAberration,
                    applyVibrancy = roleOptics.vibrancy,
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
                    drawDualContrastGlassContour(
                        shape = shape,
                        isLightSurface = !env.isDark,
                        edgeBoost = 0f,
                        tuning = highlightTuning,
                        outlineCache = outlineCache,
                        useFastRoundRect = fastRoundRect,
                        includeSpecularHighlight = useInlineContour,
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
            val resolvedFallbackTint = tintColorProvider?.invoke() ?: appearance.tintColor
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

const val LIQUID_GLASS_STATIC_FALLBACK_MAX_ALPHA_LIGHT: Float = 0.36f
const val LIQUID_GLASS_STATIC_FALLBACK_MAX_ALPHA_DARK: Float = 0.42f

/**
 * Maximum fill opacity applied to clear translucent glass surfaces and buttons on API 29-32 or
 * no-backdrop static fallback so adjacent capsules and circular buttons render with unified
 * translucency.
 */
fun resolveStaticFallbackGlassMaxAlpha(isDark: Boolean): Float =
    if (isDark) LIQUID_GLASS_STATIC_FALLBACK_MAX_ALPHA_DARK else LIQUID_GLASS_STATIC_FALLBACK_MAX_ALPHA_LIGHT

/**
 * Resolves the unified soft outer elevation shadow shared across floating Liquid Glass bottom
 * dock capsules, search capsule, MiniPlayer bar, and adjacent circular buttons.
 *
 * Adapts smoothly via [backdropDarkness] (`0f` over bright/white backgrounds -> `1f` over dark
 * canvases) so floating glass capsules stay cleanly separated over pure-white light surfaces
 * without introducing heavy dark halos in dark mode.
 */
fun resolveLiquidGlassElevationShadow(
    isDarkSurface: Boolean,
    backdropDarkness: Float? = null,
    elevationScale: Float = 1f,
): LiquidBackdropShadow {
    val darkness = backdropDarkness?.takeIf { it.isFinite() }?.coerceIn(0f, 1f)
        ?: if (isDarkSurface) 1f else 0f
    val scale = if (elevationScale.isFinite()) elevationScale.coerceIn(0f, 2f) else 1f
    val radiusDp = lerp(12f, 10f, darkness)
    val shadowAlpha = (lerp(0.12f, 0.20f, darkness) * scale).coerceIn(0f, 0.36f)
    return LiquidBackdropShadow(
        radius = radiusDp.dp,
        color = Color.Black.copy(alpha = shadowAlpha),
        alpha = 1f,
    )
}

/**
 * Resolves the subtle `0.5dp` outer contact hairline stroke that keeps light-mode floating glass
 * capsules crisp against pure-white surfaces while smoothly dissolving to [Color.Transparent]
 * over dark backgrounds.
 */
fun resolveLiquidGlassOuterContactStrokeColor(
    isDarkSurface: Boolean,
    backdropDarkness: Float? = null,
): Color {
    val darkness = backdropDarkness?.takeIf { it.isFinite() }?.coerceIn(0f, 1f)
        ?: if (isDarkSurface) 1f else 0f
    val alpha = (0.08f * (1f - darkness)).coerceIn(0f, 0.08f)
    return if (alpha <= 0.001f) Color.Transparent else Color.Black.copy(alpha = alpha)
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
