package com.amplayer.navidrome.core.designsystem.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.MarqueeSpacing
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/**
 * MeiloX-style single-line fading-edge marquee text:
 * - When the text fits inside the viewport, renders flush-left with zero offscreen layer overhead.
 * - Strictly clipped to its own `[0, width]` layout bounds so scrolled glyphs never bleed past the
 *   left alignment guide; resting text starts crisp flush-left with right-edge fade only, and a
 *   restrained in-bounds leading fade engages smoothly once marquee scrolling begins.
 */
@Composable
fun AmFadingMarqueeText(
    text: String,
    style: TextStyle,
    color: Color = Color.Unspecified,
    modifier: Modifier = Modifier,
    edgeFadeWidth: Dp = 14.dp,
    enabled: Boolean = true,
    delayMillis: Int = 2800,
    gapWidth: Dp = 30.dp,
    resetKey: Any = Unit,
    colorProducer: ColorProducer? = null,
) {
    val density = LocalDensity.current
    val safeRightEdge = edgeFadeWidth.coerceAtLeast(0.dp)
    val safeLeftEdge = safeRightEdge.coerceAtMost(10.dp)
    val rightEdgePx = with(density) { safeRightEdge.toPx() }
    val leftEdgePx = with(density) { safeLeftEdge.toPx() }
    val resolvedStyle = remember(style, color) { style.copy(color = color) }

    key(text, resetKey) {
        var viewportWidth by remember { mutableIntStateOf(0) }
        var textWidth by remember { mutableIntStateOf(0) }
        val leftFadeAlpha = remember { Animatable(0f) }

        val overflowsLayout = viewportWidth > 0 && textWidth > viewportWidth
        LaunchedEffect(enabled, overflowsLayout, delayMillis) {
            if (!enabled || !overflowsLayout) {
                leftFadeAlpha.snapTo(0f)
            } else {
                leftFadeAlpha.snapTo(0f)
                delay(delayMillis.coerceAtLeast(0).toLong())
                leftFadeAlpha.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(durationMillis = 220),
                )
            }
        }

        BasicText(
            text = text,
            style = resolvedStyle,
            color = colorProducer,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Clip,
            onTextLayout = { result -> textWidth = result.size.width },
            modifier = modifier
                .fillMaxWidth()
                .onSizeChanged { viewportWidth = it.width }
                .graphicsLayer {
                    val overflows = size.width > 0f && textWidth > size.width
                    compositingStrategy = if (overflows && rightEdgePx > 0f) {
                        CompositingStrategy.Offscreen
                    } else {
                        CompositingStrategy.Auto
                    }
                    clip = true
                }
                .drawWithCache {
                    val rightFrac = if (size.width > 0f) {
                        (rightEdgePx / size.width).coerceIn(0f, 0.35f)
                    } else {
                        0f
                    }
                    val leftFadeWidthPx = leftEdgePx.coerceIn(0f, size.width * 0.20f)
                    val rightOnlyMask = if (rightFrac > 0f) {
                        Brush.horizontalGradient(
                            0f to Color.Black,
                            1f - rightFrac to Color.Black,
                            1f - rightFrac * 0.75f to Color.Black.copy(alpha = 0.70f),
                            1f - rightFrac * 0.50f to Color.Black.copy(alpha = 0.36f),
                            1f - rightFrac * 0.25f to Color.Black.copy(alpha = 0.17f),
                            1f to Color.Transparent,
                        )
                    } else {
                        null
                    }
                    val fullLeftFadeMask = if (leftFadeWidthPx > 0.5f) {
                        Brush.horizontalGradient(
                            0f to Color.Transparent,
                            0.30f to Color.Black.copy(alpha = 0.22f),
                            0.65f to Color.Black.copy(alpha = 0.62f),
                            1f to Color.Black,
                            startX = 0f,
                            endX = leftFadeWidthPx,
                        )
                    } else {
                        null
                    }
                    onDrawWithContent {
                        drawContent()
                        if (size.width > 0f && textWidth > size.width) {
                            if (rightOnlyMask != null) {
                                drawRect(brush = rightOnlyMask, blendMode = BlendMode.DstIn)
                            }
                            val leadingAlpha = leftFadeAlpha.value.coerceIn(0f, 1f)
                            if (fullLeftFadeMask != null && leadingAlpha > 0.001f) {
                                val brush = if (leadingAlpha >= 0.999f) {
                                    fullLeftFadeMask
                                } else {
                                    Brush.horizontalGradient(
                                        0f to Color.Black.copy(alpha = (1f - leadingAlpha).coerceIn(0f, 1f)),
                                        0.30f to Color.Black.copy(alpha = (1f - 0.78f * leadingAlpha).coerceIn(0f, 1f)),
                                        0.65f to Color.Black.copy(alpha = (1f - 0.38f * leadingAlpha).coerceIn(0f, 1f)),
                                        1f to Color.Black,
                                        startX = 0f,
                                        endX = leftFadeWidthPx,
                                    )
                                }
                                drawRect(
                                    brush = brush,
                                    size = Size(leftFadeWidthPx, size.height),
                                    blendMode = BlendMode.DstIn,
                                )
                            }
                        }
                    }
                }
                .basicMarquee(
                    iterations = if (enabled && viewportWidth > 0) Int.MAX_VALUE else 0,
                    repeatDelayMillis = delayMillis,
                    initialDelayMillis = delayMillis,
                    spacing = MarqueeSpacing(gapWidth.coerceAtLeast(12.dp)),
                    velocity = with(density) { (viewportWidth.toDp() / 13.5f).coerceIn(22.dp, 44.dp) },
                ),
        )
    }
}
