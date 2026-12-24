package com.amplayer.navidrome.core.lyrics.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdropEffects
import com.amplayer.navidrome.core.liquidglass.optics.liquidBackdropSurface
import com.amplayer.navidrome.core.liquidglass.physics.LiquidGlassOutlineCache
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidOpticsSpec
import ui.feice.mochi.anim.MochiMotionTokens
import ui.feice.mochi.anim.mochiReduceMotion
import ui.feice.mochi.shape.mochiBorder

private val LyricsControlsSheetTransformOrigin = TransformOrigin(0.92f, 0f)
private const val SHEET_OPEN_INITIAL_SCALE = 0.92f
private const val SHEET_CLOSE_TARGET_SCALE = 0.94f

internal fun computeLyricsControlsSheetScale(
    progress: Float,
    closing: Boolean,
): Float {
    val p = if (progress.isFinite()) progress else 0f
    val start = if (closing) SHEET_CLOSE_TARGET_SCALE else SHEET_OPEN_INITIAL_SCALE
    return (start + (1f - start) * p).coerceAtLeast(0.05f)
}

internal fun computeLyricsControlsSheetAlpha(progress: Float): Float {
    val p = if (progress.isFinite()) progress else 0f
    return p.coerceIn(0f, 1f)
}

internal fun shouldSampleLyricsControlsBackdrop(progress: Float): Boolean =
    progress.isFinite() && progress > 0.01f

@Stable
internal class LyricsControlsSheetMotionState(
    val progress: Animatable<Float, *>,
    val isClosingProvider: () -> Boolean,
    val isMountedProvider: () -> Boolean,
)

@Composable
internal fun rememberLyricsControlsSheetMotion(visible: Boolean): LyricsControlsSheetMotionState {
    val reduceMotion = mochiReduceMotion()
    val progress = remember { Animatable(if (visible) 1f else 0f) }
    var closing by remember { mutableStateOf(false) }

    LaunchedEffect(visible, reduceMotion) {
        closing = !visible
        val target = if (visible) 1f else 0f
        if (reduceMotion) {
            progress.snapTo(target)
        } else {
            if (visible && progress.value <= 0.001f) {
                withFrameNanos { }
            }
            val spec = if (visible) MochiMotionTokens.Pop else MochiMotionTokens.Settle
            progress.animateTo(targetValue = target, animationSpec = spec)
        }
    }

    val currentVisible by rememberUpdatedState(visible)
    val isMounted = remember(progress) {
        derivedStateOf { currentVisible || progress.value > 0.001f || progress.isRunning }
    }
    return remember(progress, isMounted) {
        LyricsControlsSheetMotionState(
            progress = progress,
            isClosingProvider = { closing },
            isMountedProvider = { isMounted.value },
        )
    }
}

@Composable
internal fun Modifier.lyricsControlsGlassCard(
    motion: LyricsControlsSheetMotionState,
    backdrop: LiquidBackdrop?,
    shape: Shape,
    glassTier: LiquidGlassTier,
    surfaceOptics: LiquidOpticsSpec,
    liveFill: Color,
    fallbackFill: Color,
): Modifier {
    val rimOutlineCache = remember { LiquidGlassOutlineCache() }
    // Sink scale and alpha into drawBackdrop's layerBlock so FreezableLayerBackdrop inverts
    // the transform in 1:1 screen space instead of zooming or freezing a parent graphicsLayer.
    val cardLayerBlock: GraphicsLayerScope.() -> Unit = {
        val p = motion.progress.value
        val s = computeLyricsControlsSheetScale(progress = p, closing = motion.isClosingProvider())
        scaleX = s
        scaleY = s
        alpha = computeLyricsControlsSheetAlpha(progress = p)
        transformOrigin = LyricsControlsSheetTransformOrigin
    }

    return this.liquidBackdropSurface(
        backdrop = backdrop,
        shape = { shape },
        glassTier = glassTier,
        effects = { _ ->
            val p = motion.progress.value
            if (!shouldSampleLyricsControlsBackdrop(p)) {
                LiquidBackdropEffects.Disabled
            } else {
                val weight = p.coerceIn(0f, 1f)
                LiquidBackdropEffects(
                    blurRadiusPx = surfaceOptics.blurRadius.toPx(),
                    refractionHeightPx = surfaceOptics.refractionHeight.toPx() * weight,
                    refractionAmountPx = surfaceOptics.refractionAmount.toPx() * weight,
                    depthEffect = surfaceOptics.depthEffect,
                    chromaticAberration = surfaceOptics.chromaticAberration,
                    applyVibrancy = surfaceOptics.vibrancy,
                )
            }
        },
        canSampleBackdrop = { shouldSampleLyricsControlsBackdrop(motion.progress.value) },
        highlight = null,
        layerBlock = cardLayerBlock,
        onDrawSurface = { drawRect(color = liveFill) },
        onDrawFront = {
            val p = motion.progress.value
            if (shouldSampleLyricsControlsBackdrop(p)) {
                val rimAlpha = p.coerceIn(0f, 1f)
                val outline = rimOutlineCache.getOuterOutline(
                    shape = shape,
                    size = size,
                    layoutDirection = layoutDirection,
                    density = this,
                )
                val rimBrush = rimOutlineCache.getOuterFresnelBrush(
                    widthPx = size.width,
                    heightPx = size.height,
                    outerPeak = 0.24f * rimAlpha,
                    outerMid = 0.065f * rimAlpha,
                    outerReflected = 0.15f * rimAlpha,
                )
                drawOutline(
                    outline = outline,
                    brush = rimBrush,
                    style = Stroke(width = 0.75.dp.toPx()),
                )
            }
        },
        fallback = {
            this
                .graphicsLayer(block = cardLayerBlock)
                .clip(shape)
                .background(color = fallbackFill, shape = shape)
                .mochiBorder(
                    width = 0.5.dp,
                    color = LyricsControlsSheetColors.BorderTopColor,
                    shape = shape,
                )
        },
    )
}
