package com.amplayer.navidrome.core.liquidglass.tokens

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import com.amplayer.navidrome.core.jelly.JellyTimeScale
import com.amplayer.navidrome.core.liquidglass.tuning.BottomBarBlurDefaults

/**
 * Theme-neutral runtime environment bridged into `:core:liquidglass` by the host design system
 * (e.g. `AppleMusicTheme`). Keeps `:core:liquidglass` decoupled from app-level theme, motion, and
 * haptics modules while remaining fully functional standalone with sensible defaults.
 */
@Immutable
data class LiquidGlassEnvironment(
    val isDark: Boolean = false,
    val defaultSurfaceTint: Color = Color(0xFFF9F9FB).copy(alpha = 0.76f),
    val defaultBorderHighlight: Color = Color.Black.copy(alpha = 0.08f),
    val defaultBrandAccent: Color = Color(0xFFFA233B),
    val defaultOnArtworkPillTint: Color = Color.White.copy(alpha = 0.14f),
    /**
     * Global motion time scale (`1.0f` = real time, `0.5f` = 2x slow-mo, `0.25f` = 4x slow-mo).
     * Scales spring stiffness quadratically (`k' = k * scale^2`) while keeping damping unchanged.
     */
    val motionTimeScale: Float = 1.0f,
    /**
     * Optional confirm haptic callback invoked on clean tap / accessibility click.
     * When `null`, `:core:liquidglass` uses a built-in Android `View.performHapticFeedback` fallback.
     */
    val onConfirmHaptic: (() -> Unit)? = null,
) {
    /**
     * Applies [motionTimeScale] to [baseStiffness] via `k' = k * scale^2`, clamped safely so
     * Compose `spring()` invariants (`stiffness > 0`) always hold.
     */
    fun effectiveStiffness(baseStiffness: Float): Float =
        effectiveLiquidStiffness(baseStiffness = baseStiffness, motionTimeScale = motionTimeScale)

    companion object {
        val Default: LiquidGlassEnvironment = LiquidGlassEnvironment()
    }
}

/**
 * Pure helper computing slow-motion-adjusted spring stiffness (`k' = k * scale^2`) with strict
 * finite positive bounds, delegating to the single-source-of-truth [JellyTimeScale].
 */
fun effectiveLiquidStiffness(
    baseStiffness: Float,
    motionTimeScale: Float = 1.0f,
): Float = JellyTimeScale.effectiveSpringStiffness(
    baseStiffness = baseStiffness,
    timeScale = motionTimeScale,
)

/**
 * Lightweight, design-system-neutral ambient color snapshot extracted from the active screen's
 * artwork or immersive background, consumed by [DynamicGlassTint] to harmonize glass hue & alpha.
 */
@Immutable
data class LiquidGlassPalette(
    val anchorColor: Color,
    val accentColorLight: Color? = null,
    val accentColorDark: Color? = null,
    val isAchromatic: Boolean = false,
) {
    fun accentColor(isDark: Boolean): Color? =
        if (isAchromatic) null else if (isDark) accentColorDark else accentColorLight
}

val LocalLiquidGlassEnvironment: ProvidableCompositionLocal<LiquidGlassEnvironment> =
    staticCompositionLocalOf { LiquidGlassEnvironment.Default }

/**
 * Ambient [LiquidGlassPalette] of the active screen (e.g. Album Detail, Artist Detail, Now Playing),
 * or `null` on neutral system canvases (Home / Library / Search).
 */
val LocalLiquidGlassPalette: ProvidableCompositionLocal<LiquidGlassPalette?> =
    compositionLocalOf { null }

/**
 * Propagates the user-configured bottom-bar Liquid Glass blur radius (in dp, `0f..32f`, default `10f`)
 * to the TabBar capsule, Search circle, MiniPlayerBar, and UnifiedMiniPlayerHost morph vessel.
 */
val LocalBottomBarBlurRadiusDp: ProvidableCompositionLocal<Float> =
    compositionLocalOf { BottomBarBlurDefaults.DEFAULT_RADIUS_DP }
