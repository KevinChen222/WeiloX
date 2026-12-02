package com.amplayer.navidrome.core.liquidglass.components

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdropEffects
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdropHighlight
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.isLiquidGlassLensSupportedShape
import com.amplayer.navidrome.core.liquidglass.optics.liquidBackdropSurface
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
): Modifier {
    val env = LocalLiquidGlassEnvironment.current
    val optics = LocalLiquidGlassTuning.current.optics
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
    val useBackdropHighlight =
        engine == ResolvedGlassEngine.LIQUID_GLASS_BACKDROP && showBorder && lensShapeSupported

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
                    depthEffect = true,
                    chromaticAberration = true,
                )
            }
        },
        highlight = {
            if (useBackdropHighlight && canSampleBackdrop?.invoke() != false) {
                LiquidBackdropHighlight(
                    width = optics.surfaceHighlightWidth,
                    blurRadius = optics.surfaceHighlightBlur,
                    alpha = optics.surfaceHighlightAlpha,
                    color = Color.White.copy(alpha = optics.surfaceHighlightColorAlpha),
                    angle = 45f,
                    falloff = optics.surfaceHighlightFalloff,
                )
            } else {
                null
            }
        },
        canSampleBackdrop = canSampleBackdrop?.let { gate -> { gate() } },
        onDrawSurface = {
            if (canSampleBackdrop?.invoke() != false) {
                drawRect(color = appearance.tintColor)
            }
        },
        fallback = {
            val clearVeil = appearance.tintColor.copy(
                alpha = appearance.tintColor.alpha.coerceAtMost(
                    resolveStaticFallbackGlassMaxAlpha(isDark = env.isDark),
                ),
            )
            this
                .clip(shape)
                .background(color = clearVeil, shape = shape)
        },
    )

    if (!showBorder || useBackdropHighlight) {
        return glassLayer
    }

    val specularBorder = Brush.verticalGradient(
        colors = listOf(appearance.borderTop, appearance.borderBottom),
    )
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
    val highlightBrush = Brush.verticalGradient(
        colors = listOf(
            Color.White.copy(alpha = borderTopAlpha),
            Color.White.copy(alpha = borderBottomAlpha),
        ),
    )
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
