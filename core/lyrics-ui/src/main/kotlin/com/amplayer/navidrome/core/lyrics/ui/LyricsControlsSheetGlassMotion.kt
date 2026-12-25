package com.amplayer.navidrome.core.lyrics.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdropEffects
import com.amplayer.navidrome.core.liquidglass.optics.liquidBackdropSurface
import com.amplayer.navidrome.core.liquidglass.physics.LiquidGlassOutlineCache
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassEnvironment
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidGlassFaceRecipe
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidOpticsSpec
import kotlin.math.roundToInt
import ui.feice.mochi.anim.MochiMotionTokens
import ui.feice.mochi.anim.mochiReduceMotion
import ui.feice.mochi.shape.mochiBorder

private val LyricsControlsSheetTransformOrigin = TransformOrigin(0.92f, 0f)
private const val SHEET_OPEN_INITIAL_SCALE = 0.92f
private const val SHEET_CLOSE_TARGET_SCALE = 0.94f
internal const val LYRICS_SHEET_ZERO_OPACITY_EPSILON = 0.001f
internal const val LYRICS_SHEET_OPTICS_MIN_PROGRESS = 0.01f
private const val LIVE_LAYER_SOLIDIFY_END = 0.12f
private const val FALLBACK_LAYER_SOLIDIFY_END = 0.26f
private const val BLUR_RAMP_END = 0.42f
private const val FACE_AND_FILL_RAMP_END = 0.45f
private const val REFRACTION_RAMP_START = 0.05f
private const val REFRACTION_RAMP_END = 0.55f
private const val RIM_RAMP_START = 0.04f
private const val CONTENT_REVEAL_START = 0.30f
private const val CONTENT_REVEAL_END = 0.72f
private const val SCRIM_RAMP_END = 0.50f
private const val BLUR_QUANTIZATION_STEP_PX = 2f
private const val FACE_QUANTIZATION_STEPS = 16f

private fun sheetSmoothstep(edge0: Float, edge1: Float, x: Float): Float {
    val span = (edge1 - edge0).coerceAtLeast(1e-4f)
    val t = ((x - edge0) / span).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

/**
 * Per-frame optical parameters decoupling the glass substrate from foreground content so the live
 * backdrop layer solidifies early (`liveLayerAlpha = 1f` before content appears) and modulates
 * blur, vibrancy face, and tint continuously instead of alpha-blending unblurred lyrics through
 * semi-transparent sheet text.
 */
@Immutable
internal data class LyricsControlsSheetOpticalFrame(
    val liveLayerAlpha: Float,
    val fallbackLayerAlpha: Float,
    val blurWeight: Float,
    val refractionWeight: Float,
    val faceWeight: Float,
    val surfaceFillWeight: Float,
    val rimAlpha: Float,
    val contentAlpha: Float,
    val scrimAlphaFraction: Float,
    val sampleBackdrop: Boolean,
) {
    companion object {
        val Hidden: LyricsControlsSheetOpticalFrame = LyricsControlsSheetOpticalFrame(
            liveLayerAlpha = 0f,
            fallbackLayerAlpha = 0f,
            blurWeight = 0f,
            refractionWeight = 0f,
            faceWeight = 0f,
            surfaceFillWeight = 0f,
            rimAlpha = 0f,
            contentAlpha = 0f,
            scrimAlphaFraction = 0f,
            sampleBackdrop = false,
        )
    }
}

internal fun computeLyricsControlsSheetScale(
    progress: Float,
    closing: Boolean,
): Float {
    val p = if (progress.isFinite()) progress else 0f
    val start = if (closing) SHEET_CLOSE_TARGET_SCALE else SHEET_OPEN_INITIAL_SCALE
    return (start + (1f - start) * p).coerceAtLeast(0.05f)
}

internal fun computeLyricsControlsSheetOpticalFrame(progress: Float): LyricsControlsSheetOpticalFrame {
    if (!progress.isFinite() || progress <= LYRICS_SHEET_OPTICS_MIN_PROGRESS) {
        return LyricsControlsSheetOpticalFrame.Hidden
    }
    val p = progress.coerceIn(0f, 1f)
    return LyricsControlsSheetOpticalFrame(
        liveLayerAlpha = sheetSmoothstep(LYRICS_SHEET_OPTICS_MIN_PROGRESS, LIVE_LAYER_SOLIDIFY_END, p),
        fallbackLayerAlpha = sheetSmoothstep(LYRICS_SHEET_OPTICS_MIN_PROGRESS, FALLBACK_LAYER_SOLIDIFY_END, p),
        blurWeight = sheetSmoothstep(LYRICS_SHEET_OPTICS_MIN_PROGRESS, BLUR_RAMP_END, p),
        refractionWeight = sheetSmoothstep(REFRACTION_RAMP_START, REFRACTION_RAMP_END, p),
        faceWeight = sheetSmoothstep(LYRICS_SHEET_OPTICS_MIN_PROGRESS, FACE_AND_FILL_RAMP_END, p),
        surfaceFillWeight = sheetSmoothstep(LYRICS_SHEET_OPTICS_MIN_PROGRESS, FACE_AND_FILL_RAMP_END, p),
        rimAlpha = sheetSmoothstep(RIM_RAMP_START, FACE_AND_FILL_RAMP_END, p),
        contentAlpha = sheetSmoothstep(CONTENT_REVEAL_START, CONTENT_REVEAL_END, p),
        scrimAlphaFraction = sheetSmoothstep(LYRICS_SHEET_OPTICS_MIN_PROGRESS, SCRIM_RAMP_END, p),
        sampleBackdrop = true,
    )
}

internal fun computeLyricsControlsSheetAlpha(progress: Float): Float =
    computeLyricsControlsSheetOpticalFrame(progress).liveLayerAlpha

internal fun shouldSampleLyricsControlsBackdrop(progress: Float): Boolean =
    progress.isFinite() && progress > LYRICS_SHEET_OPTICS_MIN_PROGRESS

internal fun resolveLyricsControlsSheetBlurDp(
    surfaceBlur: Dp,
    contextMenuBlur: Dp,
): Dp = maxOf(surfaceBlur, contextMenuBlur)

internal fun quantizeLyricsSheetBlurPx(
    maxBlurPx: Float,
    blurWeight: Float,
): Float {
    if (!maxBlurPx.isFinite() || maxBlurPx <= 0f || !blurWeight.isFinite() || blurWeight <= LYRICS_SHEET_ZERO_OPACITY_EPSILON) {
        return 0f
    }
    if (blurWeight >= 0.999f) return maxBlurPx
    val raw = maxBlurPx * blurWeight.coerceIn(0f, 1f)
    if (raw < 0.5f) return 0f
    val minStep = minOf(BLUR_QUANTIZATION_STEP_PX, maxBlurPx)
    return ((raw / BLUR_QUANTIZATION_STEP_PX).roundToInt() * BLUR_QUANTIZATION_STEP_PX)
        .coerceIn(minStep, maxBlurPx)
}

internal fun computeLyricsControlsSheetFaceRecipe(
    target: LiquidGlassFaceRecipe,
    faceWeight: Float,
    applyVibrancy: Boolean,
): LiquidGlassFaceRecipe {
    if (!applyVibrancy || !target.enabled || !faceWeight.isFinite() || faceWeight <= LYRICS_SHEET_ZERO_OPACITY_EPSILON) {
        return LiquidGlassFaceRecipe.Disabled
    }
    if (faceWeight >= 0.999f) return target
    val quantized = ((faceWeight.coerceIn(0f, 1f) * FACE_QUANTIZATION_STEPS).roundToInt() / FACE_QUANTIZATION_STEPS)
        .coerceIn(0f, 1f)
    if (quantized <= 0f) return LiquidGlassFaceRecipe.Disabled
    return LiquidGlassFaceRecipe.lerp(
        light = LiquidGlassFaceRecipe.Disabled,
        dark = target,
        darkFraction = quantized,
    )
}

@Stable
internal class LyricsControlsSheetMotionState(
    val progress: Animatable<Float, *>,
    val isClosingProvider: () -> Boolean,
    val isMountedProvider: () -> Boolean,
)

@Composable
internal fun rememberLyricsControlsSheetMotion(
    visible: Boolean,
    onMountedChanged: ((Boolean) -> Unit)? = null,
): LyricsControlsSheetMotionState {
    val reduceMotion = mochiReduceMotion()
    val progress = remember { Animatable(if (visible) 1f else 0f) }
    var closing by remember { mutableStateOf(false) }
    val latestOnMountedChanged by rememberUpdatedState(onMountedChanged)

    LaunchedEffect(visible, reduceMotion) {
        closing = !visible
        val target = if (visible) 1f else 0f
        if (reduceMotion) {
            progress.snapTo(target)
        } else {
            if (visible && progress.value <= LYRICS_SHEET_ZERO_OPACITY_EPSILON) {
                withFrameNanos { }
            }
            val spec = if (visible) MochiMotionTokens.Pop else MochiMotionTokens.Settle
            progress.animateTo(targetValue = target, animationSpec = spec)
        }
    }

    val currentVisible by rememberUpdatedState(visible)
    val isMounted = remember(progress) {
        derivedStateOf { currentVisible || progress.value > LYRICS_SHEET_ZERO_OPACITY_EPSILON || progress.isRunning }
    }
    val mountedValue = isMounted.value
    LaunchedEffect(mountedValue) {
        latestOnMountedChanged?.invoke(mountedValue)
    }
    DisposableEffect(Unit) {
        onDispose {
            latestOnMountedChanged?.invoke(false)
        }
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
    blurRadius: Dp,
    liveFill: Color,
    fallbackFill: Color,
): Modifier {
    val rimOutlineCache = remember { LiquidGlassOutlineCache() }
    val env = LocalLiquidGlassEnvironment.current
    val isTinted = glassTier.isTintedStyle()
    val targetFaceRecipe = remember(env.isDark, env.isOled, isTinted) {
        LiquidGlassFaceRecipe.resolve(
            isDark = env.isDark,
            isOled = env.isOled,
            isLarge = true,
            isTinted = isTinted,
        )
    }
    // Sink scale and alpha into drawBackdrop's layerBlock so FreezableLayerBackdrop inverts
    // the transform in 1:1 screen space instead of zooming or freezing a parent graphicsLayer.
    val liveCardLayerBlock: GraphicsLayerScope.() -> Unit = {
        val p = motion.progress.value
        val s = computeLyricsControlsSheetScale(progress = p, closing = motion.isClosingProvider())
        scaleX = s
        scaleY = s
        alpha = computeLyricsControlsSheetOpticalFrame(p).liveLayerAlpha
        transformOrigin = LyricsControlsSheetTransformOrigin
    }
    val fallbackCardLayerBlock: GraphicsLayerScope.() -> Unit = {
        val p = motion.progress.value
        val s = computeLyricsControlsSheetScale(progress = p, closing = motion.isClosingProvider())
        scaleX = s
        scaleY = s
        alpha = computeLyricsControlsSheetOpticalFrame(p).fallbackLayerAlpha
        transformOrigin = LyricsControlsSheetTransformOrigin
    }

    return this.liquidBackdropSurface(
        backdrop = backdrop,
        shape = { shape },
        glassTier = glassTier,
        effects = { _ ->
            val optical = computeLyricsControlsSheetOpticalFrame(motion.progress.value)
            if (!optical.sampleBackdrop) {
                LiquidBackdropEffects.Disabled
            } else {
                val faceRecipe = computeLyricsControlsSheetFaceRecipe(
                    target = targetFaceRecipe,
                    faceWeight = optical.faceWeight,
                    applyVibrancy = surfaceOptics.vibrancy,
                )
                LiquidBackdropEffects(
                    blurRadiusPx = quantizeLyricsSheetBlurPx(
                        maxBlurPx = blurRadius.toPx(),
                        blurWeight = optical.blurWeight,
                    ),
                    refractionHeightPx = surfaceOptics.refractionHeight.toPx() * optical.refractionWeight,
                    refractionAmountPx = surfaceOptics.refractionAmount.toPx() * optical.refractionWeight,
                    depthEffect = surfaceOptics.depthEffect,
                    chromaticAberration = surfaceOptics.chromaticAberration,
                    applyVibrancy = faceRecipe.enabled,
                    faceRecipe = faceRecipe,
                )
            }
        },
        canSampleBackdrop = { shouldSampleLyricsControlsBackdrop(motion.progress.value) },
        highlight = null,
        layerBlock = liveCardLayerBlock,
        onDrawSurface = {
            val fillWeight = computeLyricsControlsSheetOpticalFrame(motion.progress.value).surfaceFillWeight
            if (fillWeight > LYRICS_SHEET_ZERO_OPACITY_EPSILON) {
                drawRect(color = liveFill.copy(alpha = liveFill.alpha * fillWeight))
            }
        },
        onDrawFront = {
            val rimAlpha = computeLyricsControlsSheetOpticalFrame(motion.progress.value).rimAlpha
            if (rimAlpha > LYRICS_SHEET_ZERO_OPACITY_EPSILON) {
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
                .graphicsLayer(block = fallbackCardLayerBlock)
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
