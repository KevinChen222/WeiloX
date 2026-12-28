package com.amplayer.navidrome.core.designsystem.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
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
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkEdgeSampler
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkTopBorderDetector
import com.amplayer.navidrome.core.designsystem.theme.MeltGradientStop
import com.amplayer.navidrome.core.designsystem.theme.NowPlayingMeltGradientSpec
import com.amplayer.navidrome.core.designsystem.theme.VideoEdgeMargins

/**
 * Pure-Compose feathered frozen/poster frame renderer matching live `TextureView` center-crop
 * overscan ([AnimatedArtworkTopBorderDetector.computeTrimmedCenterCropTransform]) and exact
 * `DST_IN` bottom feather stops ([AnimatedArtworkEdgeSampler.FEATHER_STOP_FRACTIONS] /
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
) {
    val clampedFeather = featherBottomFraction.coerceIn(0f, 0.45f)
    val hasTrim = edgeMargins.hasTrim
    val bmpRatio = if (bitmap.height > 0) bitmap.width.toFloat() / bitmap.height.toFloat() else null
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
            contentScale = if (hasTrim) ContentScale.FillBounds else ContentScale.Crop,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    if (hasTrim) {
                        val t = AnimatedArtworkTopBorderDetector.computeTrimmedCenterCropTransform(
                            size.width.toInt(),
                            size.height.toInt(),
                            bmpRatio,
                            edgeMargins,
                        )
                        transformOrigin = TransformOrigin.Center
                        scaleX = t.scaleX
                        scaleY = t.scaleY
                        translationY = t.translateYPx
                    }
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
