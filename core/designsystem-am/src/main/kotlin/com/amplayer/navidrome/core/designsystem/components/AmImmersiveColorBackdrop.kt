package com.amplayer.navidrome.core.designsystem.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import com.amplayer.navidrome.core.designsystem.theme.AlbumBackdropPalette
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPalette
import com.amplayer.navidrome.core.designsystem.theme.HctColorMath
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList

/**
 * Resolves the single, theme-invariant pure-solid immersive background color for Album Detail
 * screens (and Album Zoom transition cards).
 *
 * Intentionally ignores Light / Dark / OLED app theme flags so every album preserves its authentic
 * cover-driven ground color (e.g., pure white, soft matcha green, or deep obsidian) identically
 * across all appearance modes.
 */
fun resolveAlbumSolidBackdropColor(
    palette: ArtworkPalette,
    albumBackdrop: AlbumBackdropPalette? = palette.albumBackdrop,
): Color = albumBackdrop?.backgroundColor
    ?: palette.fluidAnchors.firstOrNull()
    ?: AlbumBackdropPalette.Default.backgroundColor

/**
 * Pure Kotlin generator producing 4 vertical atmospheric gradient stops derived from a Now Playing
 * [ArtworkPalette] across Light, Dark, and OLED luminance profiles:
 * - **Light mode** (`isDarkTheme = false, isOledMode = false`): dark-mid atmospheric tones
 *   (`top T in [30, 46.5]` gliding smoothly to `bottom T in [24, 40]`) preserving white text clarity.
 * - **Dark mode** (`isDarkTheme = true, isOledMode = false`): rich deep tones
 *   (`top T in [15, 30]` -> `bottom T in [8, 18]`) guaranteeing WCAG contrast >= 5.2:1 for white text.
 * - **OLED mode** (`isOledMode = true`): ultra-deep tones (`top T in [6, 19]` -> `bottom T in [3, 6]`).
 */
fun immersiveBackdropGradientColors(
    palette: ArtworkPalette,
    isDarkTheme: Boolean = palette.isDarkTheme,
    isOledMode: Boolean = palette.isOledMode,
): ImmutableList<Color> {
    val effectiveDark = isDarkTheme || isOledMode
    val anchors = palette.fluidAnchors
    if (anchors.isEmpty()) {
        return when {
            isOledMode -> persistentListOf(
                Color(0xFF141218),
                Color(0xFF0C0C10),
                Color(0xFF060608),
                Color(0xFF000000),
            )
            effectiveDark -> persistentListOf(
                Color(0xFF282026),
                Color(0xFF1E1920),
                Color(0xFF17141B),
                Color(0xFF121016),
            )
            else -> persistentListOf(
                Color(0xFF636A74),
                Color(0xFF5A626D),
                Color(0xFF515863),
                Color(0xFF474E59),
            )
        }
    }

    val c0 = anchors.getOrElse(0) { Color(0xFF261E26) }
    val c1 = anchors.getOrElse(1) { c0 }
    val c2 = anchors.getOrElse(2) { c1 }
    val c3 = anchors.getOrElse(3) { c2 }

    fun clampStop(
        color: Color,
        minTone: Double,
        maxTone: Double,
        chromaMin: Double,
        chromaMax: Double,
        chromaScale: Double,
    ): Color {
        val hct = HctColorMath.argbToHct(color.toArgb())
        val targetTone = hct.tone.coerceIn(minTone, maxTone)
        val targetChroma = if (palette.isAchromatic) {
            hct.chroma.coerceAtMost(7.0)
        } else {
            (hct.chroma * chromaScale).coerceIn(chromaMin, chromaMax)
        }
        return HctColorMath.hctToColor(
            hue = hct.hue,
            chroma = targetChroma,
            tone = targetTone,
        )
    }

    return when {
        isOledMode -> listOf(
            clampStop(c0, minTone = 6.0, maxTone = 19.0, chromaMin = 4.0, chromaMax = 32.0, chromaScale = 1.00),
            clampStop(lerp(c0, c1, 0.55f), minTone = 5.0, maxTone = 14.0, chromaMin = 4.0, chromaMax = 28.0, chromaScale = 0.92),
            clampStop(lerp(c1, c2, 0.60f), minTone = 4.0, maxTone = 10.0, chromaMin = 3.0, chromaMax = 24.0, chromaScale = 0.84),
            clampStop(lerp(c2, c3, 0.50f), minTone = 3.0, maxTone = 6.0, chromaMin = 3.0, chromaMax = 20.0, chromaScale = 0.74),
        ).toImmutableList()

        effectiveDark -> listOf(
            clampStop(c0, minTone = 15.0, maxTone = 30.0, chromaMin = 4.0, chromaMax = 38.0, chromaScale = 1.00),
            clampStop(lerp(c0, c1, 0.50f), minTone = 12.0, maxTone = 25.0, chromaMin = 4.0, chromaMax = 36.0, chromaScale = 0.94),
            clampStop(lerp(c1, c2, 0.55f), minTone = 10.0, maxTone = 21.0, chromaMin = 4.0, chromaMax = 32.0, chromaScale = 0.88),
            clampStop(lerp(c2, c3, 0.50f), minTone = 8.0, maxTone = 17.0, chromaMin = 4.0, chromaMax = 28.0, chromaScale = 0.82),
        ).toImmutableList()

        else -> listOf(
            clampStop(c0, minTone = 30.0, maxTone = 46.5, chromaMin = 4.0, chromaMax = 40.0, chromaScale = 1.00),
            clampStop(lerp(c0, c1, 0.45f), minTone = 28.0, maxTone = 44.0, chromaMin = 4.0, chromaMax = 38.0, chromaScale = 0.96),
            clampStop(lerp(c1, c2, 0.50f), minTone = 26.0, maxTone = 41.5, chromaMin = 4.0, chromaMax = 36.0, chromaScale = 0.92),
            clampStop(lerp(c2, c3, 0.45f), minTone = 24.0, maxTone = 39.0, chromaMin = 4.0, chromaMax = 34.0, chromaScale = 0.88),
        ).toImmutableList()
    }
}

/**
 * Pure Kotlin helper converting [ArtworkPalette.fluidWeights] into 4 strictly increasing vertical
 * gradient stop positions in `[0f, 1f]` so dominant cover colors naturally occupy a wider vertical
 * band while accent tones frame the lower regions cleanly.
 */
fun immersiveBackdropGradientStops(
    palette: ArtworkPalette,
): ImmutableList<Float> {
    val w = normalizedBackdropWeights(palette)
    val stop1 = (w[0] * 0.85f).coerceIn(0.18f, 0.56f)
    val stop2 = (stop1 + w[1] * 0.90f).coerceIn(stop1 + 0.14f, 0.86f)
    return persistentListOf(0.00f, stop1, stop2, 1.00f)
}

private fun normalizedBackdropWeights(palette: ArtworkPalette): FloatArray {
    val raw = FloatArray(4) { idx ->
        palette.fluidWeights.getOrElse(idx) {
            ArtworkPalette.DEFAULT_FLUID_WEIGHTS[idx]
        }.takeIf { it.isFinite() && it > 0f } ?: ArtworkPalette.DEFAULT_FLUID_WEIGHTS[idx]
    }
    val total = raw.sum().coerceAtLeast(1e-4f)
    return FloatArray(4) { idx -> raw[idx] / total }
}

/**
 * Pure-solid, theme-invariant immersive color backdrop for Album Detail & Album Zoom surfaces.
 *
 * Uses zero gradients or radial blooms so the album cover's outer edge blends seamlessly into a
 * uniform solid color extracted by [AlbumBackdropPalette], with smooth draw-phase color crossfading
 * across album changes.
 */
@Composable
fun AmImmersiveColorBackdrop(
    palette: ArtworkPalette,
    modifier: Modifier = Modifier,
    @Suppress("UNUSED_PARAMETER") isDarkTheme: Boolean = AmTheme.colors.isDark,
    @Suppress("UNUSED_PARAMETER") isOledMode: Boolean = AmTheme.colors.isOled,
    albumBackdrop: AlbumBackdropPalette? = palette.albumBackdrop,
    onColorSettled: ((Color) -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val targetColor = remember(palette, albumBackdrop) {
        resolveAlbumSolidBackdropColor(palette = palette, albumBackdrop = albumBackdrop)
    }
    val animatedColor by animateColorAsState(
        targetValue = targetColor,
        animationSpec = tween(
            durationMillis = ALBUM_SOLID_BACKDROP_CROSSFADE_MS,
            easing = FastOutSlowInEasing,
        ),
        label = "album_solid_backdrop_color",
        finishedListener = onColorSettled,
    )

    Box(
        modifier = modifier
            .fillMaxSize()
            .drawBehind {
                drawRect(color = animatedColor)
            },
        content = content,
    )
}

private const val ALBUM_SOLID_BACKDROP_CROSSFADE_MS: Int = 340
