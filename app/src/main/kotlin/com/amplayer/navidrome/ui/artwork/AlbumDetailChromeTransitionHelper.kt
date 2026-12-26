package com.amplayer.navidrome.ui.artwork

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp as lerpFloat
import androidx.compose.runtime.Immutable
import com.amplayer.navidrome.core.designsystem.theme.AlbumBackdropPalette
import com.amplayer.navidrome.core.designsystem.theme.AlbumDetailMeltGradientSpec
import com.amplayer.navidrome.core.designsystem.theme.toLiquidGlassPalette
import com.amplayer.navidrome.ui.DetailCornerChromeMetrics
import com.amplayer.navidrome.ui.DetailCornerGlassSpec
import com.amplayer.navidrome.ui.lerpDetailCornerGlassSpec
import com.amplayer.navidrome.ui.resolveDetailCornerGlassSpec

/**
 * Continuous foreground ink and hero-action palette interpolated smoothly across
 * `inkPolarityBlendProgress ∈ [0, 1]` so titles, Play pill, borders, shadows, dividers, and icons
 * transition in exact lockstep with zero threshold pop.
 */
@Immutable
internal data class AlbumDetailInkPalette(
    val primaryInk: Color,
    val artistInk: Color,
    val metaInk: Color,
    val descriptionInk: Color,
    val secondaryInk: Color,
    val trackMoreInk: Color,
    val hairlineDivider: Color,
    val actionCircleFill: Color,
    val actionCircleBorder: Color,
    val playContainer: Color,
    val playContent: Color,
    val playOutline: Color,
    val playGlow: Color,
    val playDisabledContainer: Color,
    val playDisabledContent: Color,
    val actionHighlightColor: Color,
    val heroBorderColor: Color,
    val heroShadowBaseAlpha: Float,
)

private fun staticInkPaletteFor(
    isLightBackdrop: Boolean,
    tone: Float,
    backdropColor: Color,
): AlbumDetailInkPalette {
    val darkInk = Color(0xFF0A0A0C)
    return if (isLightBackdrop) {
        val bright = tone >= 88f
        AlbumDetailInkPalette(
            primaryInk = darkInk,
            artistInk = darkInk.copy(alpha = 0.92f),
            metaInk = darkInk.copy(alpha = if (bright) 0.52f else 0.64f),
            descriptionInk = darkInk.copy(alpha = 0.84f),
            secondaryInk = darkInk.copy(alpha = if (bright) 0.48f else 0.62f),
            trackMoreInk = darkInk.copy(alpha = if (bright) 0.52f else 0.66f),
            hairlineDivider = darkInk.copy(alpha = if (bright) 0.10f else 0.13f),
            actionCircleFill = Color.Black.copy(alpha = if (bright) 0.075f else 0.095f),
            actionCircleBorder = Color.Black.copy(alpha = 0.06f),
            playContainer = Color.Black.copy(alpha = 0.10f),
            playContent = darkInk,
            playOutline = Color.Black.copy(alpha = 0.08f),
            playGlow = Color.Black.copy(alpha = 0.16f),
            playDisabledContainer = Color.Black.copy(alpha = 0.06f),
            playDisabledContent = darkInk.copy(alpha = 0.45f),
            actionHighlightColor = Color.Black,
            heroBorderColor = Color.Black.copy(alpha = 0.05f),
            heroShadowBaseAlpha = 0.34f,
        )
    } else {
        AlbumDetailInkPalette(
            primaryInk = Color.White,
            artistInk = Color.White.copy(alpha = 0.96f),
            metaInk = Color.White.copy(alpha = 0.76f),
            descriptionInk = Color.White.copy(alpha = 0.80f),
            secondaryInk = Color.White.copy(alpha = 0.66f),
            trackMoreInk = Color.White.copy(alpha = 0.72f),
            hairlineDivider = Color.White.copy(alpha = 0.14f),
            actionCircleFill = Color.White.copy(alpha = 0.14f),
            actionCircleBorder = Color.White.copy(alpha = 0.10f),
            playContainer = Color.White,
            playContent = backdropColor,
            playOutline = Color.Transparent,
            playGlow = Color.White.copy(alpha = 0.28f),
            playDisabledContainer = Color.White.copy(alpha = 0.65f),
            playDisabledContent = backdropColor.copy(alpha = 0.72f),
            actionHighlightColor = Color.White,
            heroBorderColor = Color.White.copy(alpha = 0.10f),
            heroShadowBaseAlpha = 0.42f,
        )
    }
}

/**
 * Smoothly interpolates every Album Detail foreground color and action-bar style between
 * [staticBackdrop] and the animated melt backdrop using continuous [blend] (`0f` -> `1f`).
 */
internal fun resolveAlbumDetailInkPalette(
    staticBackdrop: AlbumBackdropPalette,
    pageState: AnimatedArtworkPageState,
): AlbumDetailInkPalette = resolveAlbumDetailInkPaletteForBlend(
    staticBackdrop = staticBackdrop,
    meltIsLightBackdrop = pageState.albumMeltSpec?.isLightBackdrop,
    blend = pageState.snapshot.inkPolarityBlendProgress,
    meltBackdropColor = pageState.albumMeltSpec?.stableBackdropColor ?: staticBackdrop.backgroundColor,
)

internal fun resolveAlbumDetailInkPaletteForBlend(
    staticBackdrop: AlbumBackdropPalette,
    meltIsLightBackdrop: Boolean?,
    blend: Float,
    meltBackdropColor: Color = Color(0xFF1F1F1F),
): AlbumDetailInkPalette {
    val staticPalette = staticInkPaletteFor(
        isLightBackdrop = staticBackdrop.isLightBackdrop,
        tone = staticBackdrop.tone,
        backdropColor = staticBackdrop.backgroundColor,
    )
    if (meltIsLightBackdrop == null || blend <= 0.002f) return staticPalette
    val t = blend.coerceIn(0f, 1f)
    val animatedPalette = staticInkPaletteFor(
        isLightBackdrop = meltIsLightBackdrop,
        tone = 24f,
        backdropColor = meltBackdropColor,
    )
    if (t >= 0.999f) return animatedPalette
    return AlbumDetailInkPalette(
        primaryInk = lerp(staticPalette.primaryInk, animatedPalette.primaryInk, t),
        artistInk = lerp(staticPalette.artistInk, animatedPalette.artistInk, t),
        metaInk = lerp(staticPalette.metaInk, animatedPalette.metaInk, t),
        descriptionInk = lerp(staticPalette.descriptionInk, animatedPalette.descriptionInk, t),
        secondaryInk = lerp(staticPalette.secondaryInk, animatedPalette.secondaryInk, t),
        trackMoreInk = lerp(staticPalette.trackMoreInk, animatedPalette.trackMoreInk, t),
        hairlineDivider = lerp(staticPalette.hairlineDivider, animatedPalette.hairlineDivider, t),
        actionCircleFill = lerp(staticPalette.actionCircleFill, animatedPalette.actionCircleFill, t),
        actionCircleBorder = lerp(staticPalette.actionCircleBorder, animatedPalette.actionCircleBorder, t),
        playContainer = lerp(staticPalette.playContainer, animatedPalette.playContainer, t),
        playContent = lerp(staticPalette.playContent, animatedPalette.playContent, t),
        playOutline = lerp(staticPalette.playOutline, animatedPalette.playOutline, t),
        playGlow = lerp(staticPalette.playGlow, animatedPalette.playGlow, t),
        playDisabledContainer = lerp(staticPalette.playDisabledContainer, animatedPalette.playDisabledContainer, t),
        playDisabledContent = lerp(staticPalette.playDisabledContent, animatedPalette.playDisabledContent, t),
        actionHighlightColor = lerp(staticPalette.actionHighlightColor, animatedPalette.actionHighlightColor, t),
        heroBorderColor = lerp(staticPalette.heroBorderColor, animatedPalette.heroBorderColor, t),
        heroShadowBaseAlpha = lerpFloat(staticPalette.heroShadowBaseAlpha, animatedPalette.heroShadowBaseAlpha, t),
    )
}

/**
 * Pure continuous interpolation between the static Album Detail corner glass spec and the
 * animated melt backdrop corner glass spec, eliminating any discrete `blend = 0.50` flash.
 */
internal fun resolveAlbumDetailCornerGlassSpec(
    staticSpec: DetailCornerGlassSpec,
    animatedSpec: DetailCornerGlassSpec?,
    inkPolarityBlend: Float,
): DetailCornerGlassSpec {
    if (animatedSpec == null || !inkPolarityBlend.isFinite() || inkPolarityBlend <= 0.002f) {
        return staticSpec
    }
    return lerpDetailCornerGlassSpec(
        start = staticSpec,
        stop = animatedSpec,
        fraction = inkPolarityBlend.coerceIn(0f, 1f),
    )
}

/**
 * Computes symmetric horizontal padding for the centered pinned album title inside
 * `DetailCornerTopBar` so it maintains `>= 8dp` visual clearance from the right-side Liquid Glass
 * capsule (`104dp` for `[Share | ...]` on online/plugin albums, `44dp` for `[...]` on local albums)
 * and ellipsizes cleanly instead of sliding under the capsule.
 */
internal fun resolveAlbumDetailTopBarTitleHorizontalClearance(
    hasTwoSlotRightCapsule: Boolean,
): Dp = if (hasTwoSlotRightCapsule) {
    DetailCornerChromeMetrics.PillSlotWidth * 2 + 8.dp
} else {
    DetailCornerChromeMetrics.ControlHeight + 12.dp
}

@Stable
private class StaticCornerGlassSmoother(initialSpec: DetailCornerGlassSpec) {
    private var startSpec: DetailCornerGlassSpec = initialSpec
    private var targetSpec: DetailCornerGlassSpec = initialSpec
    private val progressAnim = Animatable(1f)

    suspend fun animateTo(nextSpec: DetailCornerGlassSpec) {
        if (nextSpec == targetSpec) return
        startSpec = currentSpec()
        targetSpec = nextSpec
        progressAnim.snapTo(0f)
        progressAnim.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = DetailCornerChromeMetrics.MODE_TRANSITION_DURATION_MS),
        )
    }

    fun currentSpec(): DetailCornerGlassSpec =
        lerpDetailCornerGlassSpec(startSpec, targetSpec, progressAnim.value)
}

/**
 * Draw-phase provider for Album Detail's corner Liquid Glass controls:
 * - Cold static cover palette shifts animate smoothly over `MODE_TRANSITION_DURATION_MS` (180ms).
 * - Static <-> animated artwork handoff blends directly in draw phase using [blendProvider] with
 *   zero 180ms restart lag and zero `0.50` threshold flash.
 */
@Composable
internal fun rememberAlbumDetailCornerGlassSpecProvider(
    staticBackdrop: AlbumBackdropPalette,
    animatedMeltSpec: AlbumDetailMeltGradientSpec?,
    blendProvider: () -> Float,
): () -> DetailCornerGlassSpec {
    val staticGlassPalette = remember(staticBackdrop) { staticBackdrop.toLiquidGlassPalette() }
    val staticSpec = remember(staticGlassPalette, staticBackdrop.isLightBackdrop) {
        resolveDetailCornerGlassSpec(
            isLightSurface = staticBackdrop.isLightBackdrop,
            palette = staticGlassPalette,
            isOverHeroArtwork = false,
        )
    }
    val animatedSpec = remember(animatedMeltSpec, staticBackdrop) {
        animatedMeltSpec?.let { melt ->
            val meltPalette = staticBackdrop.copy(
                backgroundColor = melt.stableBackdropColor,
                isLightBackdrop = melt.isLightBackdrop,
                tone = 24f,
            ).toLiquidGlassPalette()
            resolveDetailCornerGlassSpec(
                isLightSurface = melt.isLightBackdrop,
                palette = meltPalette,
                isOverHeroArtwork = false,
            )
        }
    }
    val staticSmoother = remember { StaticCornerGlassSmoother(staticSpec) }
    LaunchedEffect(staticSpec) {
        staticSmoother.animateTo(staticSpec)
    }
    val latestAnimatedSpec by rememberUpdatedState(animatedSpec)
    val latestBlendProvider by rememberUpdatedState(blendProvider)
    return remember(staticSmoother) {
        {
            resolveAlbumDetailCornerGlassSpec(
                staticSpec = staticSmoother.currentSpec(),
                animatedSpec = latestAnimatedSpec,
                inkPolarityBlend = latestBlendProvider(),
            )
        }
    }
}
