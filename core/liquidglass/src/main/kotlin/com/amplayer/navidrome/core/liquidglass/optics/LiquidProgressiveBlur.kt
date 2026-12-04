package com.amplayer.navidrome.core.liquidglass.optics

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp as lerpColor
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tokens.ResolvedGlassEngine
import com.amplayer.navidrome.core.liquidglass.tokens.resolveGlassEngine

/**
 * Edge-free vertical progressive top blur + protective gradient scrim for top navigation headers.
 *
 * - **API 33+ with live [LiquidBackdrop]**: renders a hardware-blurred backdrop layer (protected by
 *   [LiquidBackdropRecordingGuard] per-backdrop recursion guard, zero edge refraction, zero
 *   chromatic aberration) smoothly feathered via a vertical `BlendMode.DstIn` alpha curve from
 *   full softness at `y = 0` down to exact `0f` at `y = height` (zero horizontal cutoff seam),
 *   blended gently with [scrimColor] for status-bar legibility.
 * - **API 29–32 / static fallback**: renders a smooth 4-stop vertical [scrimColor] gradient with
 *   zero offscreen blur cost.
 * - Reads [alphaProvider] strictly in draw/layer phases for zero recomposition during scroll fades.
 */
@Composable
fun Modifier.liquidProgressiveTopBlur(
    backdrop: LiquidBackdrop? = LocalLiquidBackdrop.current,
    maxBlurRadius: Dp = 14.dp,
    scrimColor: Color = Color.Transparent,
    alphaProvider: () -> Float = { 1f },
    blurEnabled: Boolean = true,
    glassTier: LiquidGlassTier = LocalLiquidGlassTier.current,
    topBackdropDarkness: Float? = null,
): Modifier {
    val effectiveScrimColor = resolveAdaptiveProgressiveTopScrimColor(
        baseScrimColor = scrimColor,
        topBackdropDarkness = topBackdropDarkness,
    )
    val engine = resolveGlassEngine(
        tier = glassTier,
        sdkInt = Build.VERSION.SDK_INT,
        blurEnabled = blurEnabled,
        hasBackdrop = backdrop != null,
    )

    if (engine == ResolvedGlassEngine.LIQUID_GLASS_BACKDROP && backdrop != null) {
        return this
            .graphicsLayer {
                val a = sanitizeProgressiveAlpha(alphaProvider())
                alpha = a
                compositingStrategy = if (a > 0.001f) {
                    CompositingStrategy.Offscreen
                } else {
                    CompositingStrategy.Auto
                }
            }
            .drawWithCache {
                val verticalFeatherMask = Brush.verticalGradient(
                    0.00f to Color.Black,
                    0.34f to Color.Black.copy(alpha = 0.88f),
                    0.66f to Color.Black.copy(alpha = 0.44f),
                    0.88f to Color.Black.copy(alpha = 0.12f),
                    1.00f to Color.Transparent,
                )
                onDrawWithContent {
                    if (sanitizeProgressiveAlpha(alphaProvider()) <= 0.001f) return@onDrawWithContent
                    drawContent()
                    drawRect(
                        brush = verticalFeatherMask,
                        blendMode = BlendMode.DstIn,
                    )
                }
            }
            .liquidBackdropSurface(
                backdrop = backdrop,
                shape = { RectangleShape },
                blurEnabled = blurEnabled,
                glassTier = glassTier,
                effects = { _ ->
                    if (sanitizeProgressiveAlpha(alphaProvider()) <= 0.001f) {
                        LiquidBackdropEffects.Disabled
                    } else {
                        LiquidBackdropEffects(
                            blurRadiusPx = maxBlurRadius.toPx().coerceAtLeast(0f),
                            refractionHeightPx = 0f,
                            refractionAmountPx = 0f,
                            depthEffect = false,
                            chromaticAberration = false,
                            applyVibrancy = true,
                        )
                    }
                },
                canSampleBackdrop = { sanitizeProgressiveAlpha(alphaProvider()) > 0.001f },
                onDrawSurface = {
                    if (effectiveScrimColor.alpha > 0.001f) {
                        drawRect(
                            brush = Brush.verticalGradient(
                                0.00f to effectiveScrimColor.copy(alpha = 0.74f),
                                0.45f to effectiveScrimColor.copy(alpha = 0.46f),
                                0.80f to effectiveScrimColor.copy(alpha = 0.14f),
                                1.00f to Color.Transparent,
                            ),
                        )
                    }
                },
                fallback = {
                    this.drawProgressiveFallbackScrim(
                        scrimColor = effectiveScrimColor,
                        alphaProvider = alphaProvider,
                    )
                },
            )
    }

    return this.drawProgressiveFallbackScrim(
        scrimColor = effectiveScrimColor,
        alphaProvider = alphaProvider,
    )
}

/**
 * Adapts the progressive top blur's protective mist hue to the live luminance of content scrolling
 * beneath the top chrome (`topBackdropDarkness = 0f` -> bright light mist, `1f` -> soft dark mist)
 * while preserving a subtle 20% tie to [baseScrimColor] so dark covers under a light top bar (or
 * light covers under a dark top bar) blend organically without harsh contrast slabs.
 */
fun resolveAdaptiveProgressiveTopScrimColor(
    baseScrimColor: Color,
    topBackdropDarkness: Float?,
): Color {
    if (baseScrimColor.alpha <= 0.001f || topBackdropDarkness == null || !topBackdropDarkness.isFinite()) {
        return baseScrimColor
    }
    val darkness = topBackdropDarkness.coerceIn(0f, 1f)
    val adaptiveMist = lerpColor(Color(0xFFF6F6FA), Color(0xFF121216), darkness)
    return lerpColor(adaptiveMist, baseScrimColor.copy(alpha = 1f), 0.20f)
        .copy(alpha = baseScrimColor.alpha)
}

private fun Modifier.drawProgressiveFallbackScrim(
    scrimColor: Color,
    alphaProvider: () -> Float,
): Modifier = this.drawBehind {
    val a = sanitizeProgressiveAlpha(alphaProvider())
    if (a <= 0.001f || scrimColor.alpha <= 0.001f || size.height <= 0f || size.width <= 0f) {
        return@drawBehind
    }
    drawRect(
        brush = Brush.verticalGradient(
            0.00f to scrimColor.copy(alpha = 0.94f * a),
            0.42f to scrimColor.copy(alpha = 0.72f * a),
            0.78f to scrimColor.copy(alpha = 0.30f * a),
            1.00f to Color.Transparent,
        ),
    )
}

internal fun sanitizeProgressiveAlpha(raw: Float): Float =
    if (raw.isFinite()) raw.coerceIn(0f, 1f) else 0f
