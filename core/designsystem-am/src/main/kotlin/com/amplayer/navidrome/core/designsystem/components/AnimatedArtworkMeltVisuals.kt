package com.amplayer.navidrome.core.designsystem.components

import android.graphics.BitmapShader
import android.graphics.ComposeShader
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.Shader
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkEdgeSampler
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkTopBorderDetector
import com.amplayer.navidrome.core.designsystem.theme.MeltGradientStop
import com.amplayer.navidrome.core.designsystem.theme.NowPlayingMeltGradientSpec
import com.amplayer.navidrome.core.designsystem.theme.TrimmedCenterCropTransform
import com.amplayer.navidrome.core.designsystem.theme.VideoEdgeMargins
import androidx.compose.ui.graphics.toArgb
import kotlin.math.roundToInt

private val FROZEN_FEATHER_STOP_COLORS: IntArray =
    IntArray(AnimatedArtworkEdgeSampler.FEATHER_STOP_ALPHAS.size) { idx ->
        val alphaByte =
            (AnimatedArtworkEdgeSampler.FEATHER_STOP_ALPHAS[idx] * 255f + 0.5f).toInt().coerceIn(0, 255)
        (alphaByte shl 24) or 0x00FFFFFF
    }

/** Builds `SRC_OVER` inverse-feather backing stop colors (`alpha = 1 - f(y)`) for zero-FBO fade. */
internal fun buildInverseFeatherBackingStopColors(backingArgb: Int): IntArray {
    val rgb = backingArgb and 0x00FFFFFF
    val alphas = AnimatedArtworkEdgeSampler.FEATHER_STOP_ALPHAS
    return IntArray(alphas.size) { idx ->
        val invAlphaByte = ((1f - alphas[idx]) * 255f + 0.5f).toInt().coerceIn(0, 255)
        (invAlphaByte shl 24) or rgb
    }
}

/**
 * Pure-Kotlin closed-form 2D affine mapping from source bitmap pixels `(bx, by)` to viewport pixels
 * `(x', y')` algebraically equivalent to `FeatheredAnimatedArtworkView.applyCenterCropTransform`.
 */
@Immutable
internal data class FrozenFrameShaderTransform(
    val scaleX: Float,
    val scaleY: Float,
    val translateX: Float,
    val translateY: Float,
    val trim: TrimmedCenterCropTransform,
) {
    fun mapBitmapPoint(bx: Float, by: Float): Pair<Float, Float> =
        (bx * scaleX + translateX) to (by * scaleY + translateY)
}

internal fun resolveEffectiveFrozenFrameAspectRatio(
    bitmapWidth: Int,
    bitmapHeight: Int,
    videoAspectRatio: Float?,
): Float? {
    val explicit = videoAspectRatio?.takeIf { it.isFinite() && it > 0.05f }
    if (explicit != null) return explicit
    return if (bitmapWidth > 0 && bitmapHeight > 0) {
        bitmapWidth.toFloat() / bitmapHeight.toFloat()
    } else {
        null
    }
}

internal fun computeFrozenFrameShaderTransform(
    viewWidth: Float,
    viewHeight: Float,
    bitmapWidth: Int,
    bitmapHeight: Int,
    videoAspectRatio: Float? = null,
    edgeMargins: VideoEdgeMargins = VideoEdgeMargins(),
): FrozenFrameShaderTransform {
    if (!viewWidth.isFinite() || !viewHeight.isFinite() || viewWidth <= 0f || viewHeight <= 0f ||
        bitmapWidth <= 0 || bitmapHeight <= 0
    ) {
        return FrozenFrameShaderTransform(1f, 1f, 0f, 0f, TrimmedCenterCropTransform(1f, 1f, 0f))
    }
    val effectiveRatio = resolveEffectiveFrozenFrameAspectRatio(bitmapWidth, bitmapHeight, videoAspectRatio)
    val trim = AnimatedArtworkTopBorderDetector.computeTrimmedCenterCropTransform(
        viewWidth = viewWidth.roundToInt(),
        viewHeight = viewHeight.roundToInt(),
        videoAspectRatio = effectiveRatio,
        margins = edgeMargins,
    )
    val baseScaleX = viewWidth / bitmapWidth.toFloat()
    val baseScaleY = viewHeight / bitmapHeight.toFloat()
    return FrozenFrameShaderTransform(
        scaleX = baseScaleX * trim.scaleX,
        scaleY = baseScaleY * trim.scaleY,
        translateX = viewWidth * 0.5f * (1f - trim.scaleX),
        translateY = viewHeight * 0.5f * (1f - trim.scaleY) + trim.translateYPx,
        trim = trim,
    )
}

/**
 * Single-pass hardware `ComposeShader(BitmapShader, LinearGradient, DST_IN)` feathered frozen/poster
 * frame renderer (0 Offscreen FBO, 0 `saveLayer`, 0 per-frame allocations at 120Hz) matching live
 * `TextureView` center-crop overscan ([AnimatedArtworkTopBorderDetector.computeTrimmedCenterCropTransform])
 * and exact `DST_IN` bottom feather stops ([AnimatedArtworkEdgeSampler.FEATHER_STOP_FRACTIONS] /
 * [AnimatedArtworkEdgeSampler.FEATHER_STOP_ALPHAS]) with 0px shift across `:core:miniplayer` and `:app`.
 */
@Composable
fun AnimatedArtworkFeatheredFrozenFrame(
    bitmap: ImageBitmap,
    featherBottomFraction: Float = AnimatedArtworkEdgeSampler.FEATHER_BOTTOM_FRACTION,
    alphaProvider: () -> Float = { 1f },
    modifier: Modifier = Modifier,
    edgeMargins: VideoEdgeMargins = VideoEdgeMargins(),
    contentDescription: String? = null,
    videoAspectRatio: Float? = null,
    backingColor: Color? = null,
) {
    val clampedFeather = featherBottomFraction.coerceIn(0f, 0.45f)
    val androidBitmap = remember(bitmap) {
        runCatching { bitmap.asAndroidBitmap() }.getOrNull()
            ?.takeIf { !it.isRecycled && it.width > 0 && it.height > 0 }
    }
    if (androidBitmap == null) {
        AnimatedArtworkFeatheredFrozenFrameFallback(
            bitmap = bitmap,
            clampedFeather = clampedFeather,
            alphaProvider = alphaProvider,
            edgeMargins = edgeMargins,
            contentDescription = contentDescription,
            videoAspectRatio = videoAspectRatio,
            modifier = modifier,
        )
        return
    }

    val currentAlphaProvider = rememberUpdatedState(alphaProvider)
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG) }
    val shaderMatrix = remember { Matrix() }
    val backingStopColors = remember(backingColor) { backingColor?.let { buildInverseFeatherBackingStopColors(it.toArgb()) } }
    val semanticsModifier = if (contentDescription != null) {
        Modifier.semantics {
            this.contentDescription = contentDescription
            role = Role.Image
        }
    } else {
        Modifier
    }

    Spacer(
        modifier = modifier
            .then(semanticsModifier)
            .drawWithCache {
                val w = size.width
                val h = size.height
                val ready = !androidBitmap.isRecycled && w > 1f && h > 1f
                val shaderBuilt = if (ready) {
                    runCatching {
                        val bmpW = androidBitmap.width
                        val bmpH = androidBitmap.height
                        val transform = computeFrozenFrameShaderTransform(
                            viewWidth = w,
                            viewHeight = h,
                            bitmapWidth = bmpW,
                            bitmapHeight = bmpH,
                            videoAspectRatio = videoAspectRatio,
                            edgeMargins = edgeMargins,
                        )
                        shaderMatrix.reset()
                        shaderMatrix.setScale(w / bmpW.toFloat(), h / bmpH.toFloat())
                        shaderMatrix.postScale(
                            transform.trim.scaleX,
                            transform.trim.scaleY,
                            w * 0.5f,
                            h * 0.5f,
                        )
                        if (transform.trim.translateYPx != 0f) {
                            shaderMatrix.postTranslate(0f, transform.trim.translateYPx)
                        }
                        val bitmapShader = BitmapShader(
                            androidBitmap,
                            Shader.TileMode.CLAMP,
                            Shader.TileMode.CLAMP,
                        ).apply {
                            setLocalMatrix(shaderMatrix)
                        }
                        paint.shader = if (clampedFeather > 0.005f) {
                            val featherStartY = h * (1f - clampedFeather)
                            val stopColors = backingStopColors ?: FROZEN_FEATHER_STOP_COLORS
                            val gradient = LinearGradient(
                                0f,
                                featherStartY,
                                0f,
                                h,
                                stopColors,
                                AnimatedArtworkEdgeSampler.FEATHER_STOP_FRACTIONS,
                                Shader.TileMode.CLAMP,
                            )
                            val mode = if (backingStopColors != null) PorterDuff.Mode.SRC_OVER else PorterDuff.Mode.DST_IN
                            ComposeShader(bitmapShader, gradient, mode)
                        } else {
                            bitmapShader
                        }
                        true
                    }.getOrDefault(false)
                } else {
                    paint.shader = null
                    false
                }
                onDrawBehind {
                    if (!shaderBuilt || androidBitmap.isRecycled) return@onDrawBehind
                    val alpha = currentAlphaProvider.value().let {
                        if (it.isFinite()) it.coerceIn(0f, 1f) else 0f
                    }
                    if (alpha <= 0.001f) return@onDrawBehind
                    paint.alpha = (alpha * 255f + 0.5f).toInt().coerceIn(0, 255)
                    drawIntoCanvas { canvas ->
                        canvas.nativeCanvas.drawRect(0f, 0f, size.width, size.height, paint)
                    }
                }
            },
    )
}

@Composable
private fun AnimatedArtworkFeatheredFrozenFrameFallback(
    bitmap: ImageBitmap,
    clampedFeather: Float,
    alphaProvider: () -> Float,
    edgeMargins: VideoEdgeMargins,
    contentDescription: String?,
    videoAspectRatio: Float?,
    modifier: Modifier,
) {
    val effectiveRatio = resolveEffectiveFrozenFrameAspectRatio(bitmap.width, bitmap.height, videoAspectRatio)
    val maskStops = remember(clampedFeather) {
        if (clampedFeather > 0.005f) {
            val startFrac = (1f - clampedFeather).coerceIn(0f, 1f)
            val fractions = AnimatedArtworkEdgeSampler.FEATHER_STOP_FRACTIONS
            val alphas = AnimatedArtworkEdgeSampler.FEATHER_STOP_ALPHAS
            Array(fractions.size + 1) { idx ->
                if (idx == 0) {
                    0f to Color.White
                } else {
                    val sIdx = idx - 1
                    val frac = (startFrac + fractions[sIdx] * clampedFeather).coerceIn(0f, 1f)
                    frac to Color.White.copy(alpha = alphas[sIdx])
                }
            }
        } else {
            null
        }
    }
    Box(
        modifier = modifier
            .clipToBounds()
            .graphicsLayer {
                compositingStrategy = CompositingStrategy.Offscreen
                alpha = alphaProvider().coerceIn(0f, 1f)
            }
            .drawWithCache {
                val maskBrush = if (maskStops != null && size.height > 1f) {
                    Brush.verticalGradient(colorStops = maskStops, startY = 0f, endY = size.height)
                } else {
                    null
                }
                onDrawWithContent {
                    drawContent()
                    if (maskBrush != null) drawRect(brush = maskBrush, blendMode = BlendMode.DstIn)
                }
            },
    ) {
        Image(
            bitmap = bitmap,
            contentDescription = contentDescription,
            contentScale = ContentScale.FillBounds,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val t = AnimatedArtworkTopBorderDetector.computeTrimmedCenterCropTransform(
                        size.width.roundToInt(),
                        size.height.roundToInt(),
                        effectiveRatio,
                        edgeMargins,
                    )
                    transformOrigin = TransformOrigin.Center
                    scaleX = t.scaleX
                    scaleY = t.scaleY
                    translationY = t.translateYPx
                },
        )
    }
}

/**
 * Zero-allocation base edge-melt backdrop mounted behind the feathered artwork stage in Now Playing,
 * sub-view morphs, and MiniPlayer tall-card morphs so resting and in-flight cards match bit-for-bit.
 */
@Composable
fun NowPlayingBaseMeltCanvas(
    meltSpec: NowPlayingMeltGradientSpec,
    stageFraction: Float = 0.66f,
    alphaProvider: () -> Float = { 1f },
    modifier: Modifier = Modifier,
) {
    val stage = stageFraction.takeIf { it.isFinite() }?.coerceIn(0.40f, 0.85f) ?: 0.66f
    val baseStops = remember(meltSpec, stage) {
        val midEnd = (stage * 0.84f).coerceIn(0.30f, 0.86f)
        val bottomStart = (stage * 1.14f).coerceIn(midEnd + 0.05f, 0.96f)
        arrayOf(
            0.00f to meltSpec.midBridgeColor,
            midEnd to meltSpec.midBridgeColor,
            bottomStart to meltSpec.bottomAnchorColor,
            1.00f to meltSpec.bottomAnchorColor,
        )
    }
    val glowCenterYFraction = (stage * 1.04f).coerceIn(0.55f, 0.85f)
    Spacer(
        modifier = modifier
            .graphicsLayer { alpha = alphaProvider().coerceIn(0f, 1f) }
            .drawWithCache {
                val baseBrush = if (size.width > 1f && size.height > 1f) {
                    Brush.verticalGradient(colorStops = baseStops, startY = 0f, endY = size.height)
                } else {
                    null
                }
                val glowRadius = maxOf(size.width * 0.90f, size.height * 0.52f)
                val centerY = size.height * glowCenterYFraction
                val leftGlow = if (meltSpec.hasHorizontalHueSplit && size.width > 1f && size.height > 1f) {
                    Brush.radialGradient(
                        colorStops = arrayOf(
                            0.00f to meltSpec.leftBottomColor.copy(alpha = 0.52f),
                            0.55f to meltSpec.leftBottomColor.copy(alpha = 0.20f),
                            1.00f to Color.Transparent,
                        ),
                        center = Offset(0f, centerY),
                        radius = glowRadius,
                    )
                } else {
                    null
                }
                val rightGlow = if (meltSpec.hasHorizontalHueSplit && size.width > 1f && size.height > 1f) {
                    Brush.radialGradient(
                        colorStops = arrayOf(
                            0.00f to meltSpec.rightBottomColor.copy(alpha = 0.52f),
                            0.55f to meltSpec.rightBottomColor.copy(alpha = 0.20f),
                            1.00f to Color.Transparent,
                        ),
                        center = Offset(size.width, centerY),
                        radius = glowRadius,
                    )
                } else {
                    null
                }
                onDrawBehind {
                    if (baseBrush != null) drawRect(brush = baseBrush)
                    if (leftGlow != null) drawRect(brush = leftGlow)
                    if (rightGlow != null) drawRect(brush = rightGlow)
                }
            },
    )
}

/**
 * Shared pure-Compose melt gradient overlay canvas (vertical center melt + optional top protective
 * scrim + optional horizontal split-tone side glows + optional scroll translation) shared by Album
 * Detail, Now Playing, and MiniPlayer tall-card transitions.
 */
@Composable
fun AnimatedArtworkMeltGradientCanvas(
    centerStops: List<MeltGradientStop>,
    leftStops: List<MeltGradientStop> = centerStops,
    rightStops: List<MeltGradientStop> = centerStops,
    hasHorizontalHueSplit: Boolean = false,
    topScrimStops: List<MeltGradientStop> = emptyList(),
    alphaProvider: () -> Float = { 1f },
    modifier: Modifier = Modifier,
    scrollOffsetPxProvider: (() -> Float)? = null,
    splitGlowAlphaMultiplierProvider: (() -> Float)? = null,
) {
    val centerPairs = remember(centerStops) { centerStops.map { it.fraction to it.color }.toTypedArray() }
    val leftBottom = remember(leftStops) { leftStops.lastOrNull()?.color }
    val rightBottom = remember(rightStops) { rightStops.lastOrNull()?.color }
    val topPairs = remember(topScrimStops) { topScrimStops.map { it.fraction to it.color }.toTypedArray() }
    val solidEndColor = remember(centerStops) { centerStops.lastOrNull()?.color }

    Box(
        modifier = modifier
            .fillMaxSize()
            .graphicsLayer { alpha = alphaProvider().coerceIn(0f, 1f) }
            .drawWithCache {
                val centerBrush = if (size.width > 1f && size.height > 1f && centerPairs.isNotEmpty()) {
                    Brush.verticalGradient(colorStops = centerPairs, startY = 0f, endY = size.height)
                } else {
                    null
                }
                val topBrush = if (size.width > 1f && size.height > 1f && topPairs.isNotEmpty()) {
                    Brush.verticalGradient(colorStops = topPairs, startY = 0f, endY = size.height)
                } else {
                    null
                }
                val glowRadius = maxOf(size.width * 0.85f, size.height * 0.42f)
                val baseGlowCenterY = size.height * 0.74f
                val leftGlowBrush = if (hasHorizontalHueSplit && leftBottom != null && size.width > 1f && size.height > 1f) {
                    Brush.radialGradient(
                        colorStops = arrayOf(
                            0.00f to leftBottom.copy(alpha = 0.32f),
                            0.55f to leftBottom.copy(alpha = 0.12f),
                            1.00f to Color.Transparent,
                        ),
                        center = Offset(0f, baseGlowCenterY),
                        radius = glowRadius,
                    )
                } else {
                    null
                }
                val rightGlowBrush = if (hasHorizontalHueSplit && rightBottom != null && size.width > 1f && size.height > 1f) {
                    Brush.radialGradient(
                        colorStops = arrayOf(
                            0.00f to rightBottom.copy(alpha = 0.32f),
                            0.55f to rightBottom.copy(alpha = 0.12f),
                            1.00f to Color.Transparent,
                        ),
                        center = Offset(size.width, baseGlowCenterY),
                        radius = glowRadius,
                    )
                } else {
                    null
                }
                onDrawBehind {
                    if (size.width <= 1f || size.height <= 1f) return@onDrawBehind
                    if (topBrush != null) {
                        drawRect(brush = topBrush)
                    }
                    val scrollShift = (scrollOffsetPxProvider?.invoke() ?: 0f)
                        .let { if (it.isFinite()) it.coerceAtLeast(0f) else 0f }
                    if (centerBrush != null) {
                        when {
                            scrollShift <= 0.5f -> drawRect(brush = centerBrush)
                            scrollShift >= size.height && solidEndColor != null -> drawRect(color = solidEndColor)
                            else -> withTransform({ translate(top = -scrollShift) }) {
                                drawRect(brush = centerBrush, topLeft = Offset(0f, scrollShift), size = size)
                            }
                        }
                    }
                    val glowMult = (splitGlowAlphaMultiplierProvider?.invoke() ?: 1f)
                        .let { if (it.isFinite()) it.coerceIn(0f, 1f) else 1f }
                    if (leftGlowBrush != null && rightGlowBrush != null && glowMult > 0.002f &&
                        baseGlowCenterY - scrollShift + glowRadius > 0f
                    ) {
                        if (scrollShift <= 0.5f) {
                            drawRect(brush = leftGlowBrush, alpha = glowMult)
                            drawRect(brush = rightGlowBrush, alpha = glowMult)
                        } else {
                            withTransform({ translate(top = -scrollShift) }) {
                                drawRect(brush = leftGlowBrush, topLeft = Offset(0f, scrollShift), size = size, alpha = glowMult)
                                drawRect(brush = rightGlowBrush, topLeft = Offset(0f, scrollShift), size = size, alpha = glowMult)
                            }
                        }
                    }
                }
            },
    )
}
