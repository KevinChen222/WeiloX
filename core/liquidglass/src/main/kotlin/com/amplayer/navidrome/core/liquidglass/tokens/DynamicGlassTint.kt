package com.amplayer.navidrome.core.liquidglass.tokens

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance

/**
 * Semantic role of a translucent Liquid Glass surface for adaptive opacity & hue calibration.
 */
enum class GlassSurfaceRole {
    CONTEXT_MENU,
    ON_ARTWORK_BUTTON,
    CLEAR_CONTROL,
    BOTTOM_DOCK,
    MINI_PLAYER,
}

/**
 * Background-adapted glass fill, specular rim, and ink tokens produced by [DynamicGlassTint].
 */
@Immutable
data class DynamicGlassTokens(
    val primaryFill: Color,
    val secondaryFill: Color,
    val borderTop: Color,
    val borderBottom: Color,
    val labelPrimary: Color,
    val labelSecondary: Color,
    val labelTertiary: Color,
    val dividerColor: Color,
    val destructive: Color,
)

/**
 * Dynamic background-aware Liquid Glass tint & opacity engine.
 *
 * Computes perceptually calibrated glass fill alpha and harmonic hue infusion from the live
 * [LiquidGlassPalette] (when on an immersive album/artist/player screen) or theme luminance (when
 * on neutral canvases), keeping glass genuinely transparent over rich backdrops while preserving
 * WCAG >= 4.5:1 foreground legibility across dark, colorful, and light surfaces.
 */
@Immutable
object DynamicGlassTint {

    /**
     * Resolves harmonized glass fill & specular rim tokens for [role] over [palette] / [isDarkSurface].
     */
    fun resolve(
        role: GlassSurfaceRole,
        palette: LiquidGlassPalette?,
        isDarkSurface: Boolean,
    ): DynamicGlassTokens {
        val anchorColor = palette?.anchorColor
        val accentColor = palette?.accentColor(isDark = isDarkSurface)
        val backdropLuminance = anchorColor?.luminance() ?: if (isDarkSurface) 0.06f else 0.92f

        return when (role) {
            GlassSurfaceRole.CONTEXT_MENU -> resolveContextMenu(
                anchorColor = anchorColor,
                accentColor = accentColor,
                backdropLuminance = backdropLuminance,
                isDarkSurface = isDarkSurface,
            )

            GlassSurfaceRole.ON_ARTWORK_BUTTON -> resolveOnArtworkButton(
                anchorColor = anchorColor,
                backdropLuminance = backdropLuminance,
            )

            GlassSurfaceRole.CLEAR_CONTROL -> resolveClearControl(
                anchorColor = anchorColor,
                backdropLuminance = backdropLuminance,
                isDarkSurface = isDarkSurface,
            )

            GlassSurfaceRole.BOTTOM_DOCK,
            GlassSurfaceRole.MINI_PLAYER,
            -> resolveDockOrMiniPlayer(
                isMiniPlayer = role == GlassSurfaceRole.MINI_PLAYER,
                anchorColor = anchorColor,
                backdropLuminance = backdropLuminance,
                isDarkSurface = isDarkSurface,
            )
        }
    }

    /**
     * Resolves the readable static fallback fill used on API 29-32 or when live optical backdrop
     * sampling is unavailable (`#F8F8FA @ 0.64` Light, `#1C1C1E @ 0.54` Dark, `#121216 @ 0.62` OLED).
     */
    fun resolveStaticFallbackFill(
        isDarkSurface: Boolean,
        isOled: Boolean = false,
    ): Color = when {
        !isDarkSurface -> Color(0xFFF8F8FA).copy(alpha = 0.64f)
        isOled -> Color(0xFF121216).copy(alpha = 0.62f)
        else -> Color(0xFF1C1C1E).copy(alpha = 0.54f)
    }

    private fun resolveContextMenu(
        anchorColor: Color?,
        accentColor: Color?,
        backdropLuminance: Float,
        isDarkSurface: Boolean,
    ): DynamicGlassTokens {
        if (!isDarkSurface) {
            val infusedTop = if (anchorColor != null) {
                lerp(Color(0xFFFDFDFF), anchorColor, 0.08f)
            } else {
                Color(0xFFFDFDFF)
            }
            val infusedBottom = if (anchorColor != null) {
                lerp(Color(0xFFF2F3F8), anchorColor, 0.06f)
            } else {
                Color(0xFFF2F3F8)
            }
            val lightTopAlpha = (0.18f + (1f - backdropLuminance).coerceIn(0f, 1f) * 0.04f)
                .coerceIn(0.18f, 0.22f)
            val lightBottomAlpha = (lightTopAlpha - 0.02f).coerceIn(0.16f, 0.20f)
            return DynamicGlassTokens(
                primaryFill = infusedTop.copy(alpha = lightTopAlpha),
                secondaryFill = infusedBottom.copy(alpha = lightBottomAlpha),
                borderTop = Color.White.copy(alpha = 0.72f),
                borderBottom = Color.Black.copy(alpha = 0.10f),
                labelPrimary = Color(0xFF0A0A0C),
                labelSecondary = Color(0xFF3C3C43).copy(alpha = 0.68f),
                labelTertiary = Color(0xFF3C3C43).copy(alpha = 0.36f),
                dividerColor = Color(0xFF3C3C43).copy(alpha = 0.16f),
                destructive = Color(0xFFFF3B30),
            )
        }

        val baseDark = Color(0xFF1A1B20)
        val infusedTop = if (anchorColor != null) {
            val blended = lerp(baseDark, anchorColor, 0.22f)
            if (accentColor != null) lerp(blended, accentColor, 0.06f) else blended
        } else {
            Color(0xFF222329)
        }
        val infusedBottom = if (anchorColor != null) {
            lerp(Color(0xFF121318), anchorColor, 0.18f)
        } else {
            Color(0xFF18191E)
        }

        val adaptiveTopAlpha = (0.14f + backdropLuminance.coerceIn(0f, 0.40f) * 0.125f)
            .coerceIn(0.14f, 0.19f)
        val adaptiveBottomAlpha = (adaptiveTopAlpha + 0.01f).coerceIn(0.15f, 0.20f)

        return DynamicGlassTokens(
            primaryFill = infusedTop.copy(alpha = adaptiveTopAlpha),
            secondaryFill = infusedBottom.copy(alpha = adaptiveBottomAlpha),
            borderTop = Color.White.copy(alpha = 0.28f),
            borderBottom = Color.White.copy(alpha = 0.09f),
            labelPrimary = Color.White.copy(alpha = 0.96f),
            labelSecondary = Color(0xFFEBEBF5).copy(alpha = 0.72f),
            labelTertiary = Color(0xFFEBEBF5).copy(alpha = 0.42f),
            dividerColor = Color.White.copy(alpha = 0.14f),
            destructive = Color(0xFFFF453A),
        )
    }

    private fun resolveOnArtworkButton(
        anchorColor: Color?,
        backdropLuminance: Float,
    ): DynamicGlassTokens {
        val baseColor = if (anchorColor != null) {
            lerp(Color.White, anchorColor, 0.28f)
        } else {
            Color.White
        }
        val baseAlpha = (0.14f + (0.25f - backdropLuminance).coerceIn(-0.04f, 0.06f))
            .coerceIn(0.12f, 0.22f)
        val darkScrimAlpha = (0.14f + backdropLuminance.coerceIn(0f, 0.45f) * 0.22f)
            .coerceIn(0.14f, 0.26f)

        return DynamicGlassTokens(
            primaryFill = baseColor.copy(alpha = baseAlpha),
            secondaryFill = Color.Black.copy(alpha = darkScrimAlpha),
            borderTop = Color.White.copy(alpha = 0.30f),
            borderBottom = Color.White.copy(alpha = 0.10f),
            labelPrimary = Color.White.copy(alpha = 0.96f),
            labelSecondary = Color.White.copy(alpha = 0.72f),
            labelTertiary = Color.White.copy(alpha = 0.40f),
            dividerColor = Color.White.copy(alpha = 0.14f),
            destructive = Color(0xFFFF453A),
        )
    }

    private fun resolveClearControl(
        anchorColor: Color?,
        backdropLuminance: Float,
        isDarkSurface: Boolean,
    ): DynamicGlassTokens {
        val fill = if (isDarkSurface) {
            val base = if (anchorColor != null) lerp(Color(0xFF1F2026), anchorColor, 0.25f) else Color(0xFF222328)
            val alpha = (0.01f + backdropLuminance.coerceIn(0f, 0.50f) * 0.10f).coerceIn(0.01f, 0.06f)
            base.copy(alpha = alpha)
        } else {
            val base = if (anchorColor != null) lerp(Color(0xFFFAFAFC), anchorColor, 0.10f) else Color(0xFFFAFAFC)
            val alpha = (0.04f + (1f - backdropLuminance).coerceIn(0f, 0.50f) * 0.08f).coerceIn(0.04f, 0.08f)
            base.copy(alpha = alpha)
        }
        return DynamicGlassTokens(
            primaryFill = fill,
            secondaryFill = fill,
            borderTop = if (isDarkSurface) Color.White.copy(alpha = 0.24f) else Color.White.copy(alpha = 0.62f),
            borderBottom = if (isDarkSurface) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.08f),
            labelPrimary = if (isDarkSurface) Color.White.copy(alpha = 0.96f) else Color(0xFF0A0A0C),
            labelSecondary = if (isDarkSurface) Color.White.copy(alpha = 0.70f) else Color(0xFF3C3C43).copy(alpha = 0.65f),
            labelTertiary = if (isDarkSurface) Color.White.copy(alpha = 0.40f) else Color(0xFF3C3C43).copy(alpha = 0.35f),
            dividerColor = if (isDarkSurface) Color.White.copy(alpha = 0.12f) else Color.Black.copy(alpha = 0.10f),
            destructive = if (isDarkSurface) Color(0xFFFF453A) else Color(0xFFFF3B30),
        )
    }

    private fun resolveDockOrMiniPlayer(
        isMiniPlayer: Boolean,
        anchorColor: Color?,
        backdropLuminance: Float,
        isDarkSurface: Boolean,
    ): DynamicGlassTokens {
        if (!isDarkSurface) {
            val fill = if (anchorColor != null) {
                val base = lerp(Color(0xFFFAFAFC), anchorColor, 0.08f)
                val baseAlpha = if (isMiniPlayer) 0.115f else 0.10f
                val adapted = (baseAlpha + (1f - backdropLuminance).coerceIn(0f, 1f) * 0.045f)
                    .coerceIn(0.10f, 0.16f)
                base.copy(alpha = adapted)
            } else {
                val baseAlpha = if (isMiniPlayer) 0.09f else 0.07f
                Color(0xFFFAFAFC).copy(alpha = baseAlpha)
            }
            return DynamicGlassTokens(
                primaryFill = fill,
                secondaryFill = fill,
                borderTop = Color.White.copy(alpha = 0.65f),
                borderBottom = Color.Black.copy(alpha = 0.08f),
                labelPrimary = Color(0xFF0A0A0C),
                labelSecondary = Color(0xFF3C3C43).copy(alpha = 0.65f),
                labelTertiary = Color(0xFF3C3C43).copy(alpha = 0.35f),
                dividerColor = Color.Black.copy(alpha = 0.10f),
                destructive = Color(0xFFFF3B30),
            )
        }
        val fill = if (anchorColor != null) {
            val base = lerp(Color(0xFF18191E), anchorColor, 0.30f)
            val baseAlpha = if (isMiniPlayer) 0.115f else 0.10f
            val adapted = (baseAlpha + backdropLuminance.coerceIn(0f, 0.40f) * 0.11f)
                .coerceIn(0.10f, 0.16f)
            base.copy(alpha = adapted)
        } else {
            val baseAlpha = if (isMiniPlayer) 0.04f else 0.02f
            val adapted = (baseAlpha + backdropLuminance.coerceIn(0f, 0.35f) * 0.055f)
                .coerceIn(0.01f, 0.06f)
            Color(0xFF1A1A1E).copy(alpha = adapted)
        }
        return DynamicGlassTokens(
            primaryFill = fill,
            secondaryFill = fill,
            borderTop = Color.White.copy(alpha = 0.24f),
            borderBottom = Color.White.copy(alpha = 0.08f),
            labelPrimary = Color.White.copy(alpha = 0.96f),
            labelSecondary = Color(0xFFEBEBF5).copy(alpha = 0.72f),
            labelTertiary = Color(0xFFEBEBF5).copy(alpha = 0.40f),
            dividerColor = Color.White.copy(alpha = 0.12f),
            destructive = Color(0xFFFF453A),
        )
    }
}
