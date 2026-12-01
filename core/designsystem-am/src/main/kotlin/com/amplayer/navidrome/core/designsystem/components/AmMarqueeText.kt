package com.amplayer.navidrome.core.designsystem.components

import androidx.compose.foundation.MarqueeSpacing
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset

/**
 * MeiloX-style single-line fading-edge marquee text:
 * - When the text fits inside the viewport, renders flush-left with zero offscreen layer overhead.
 * - When overflowing, extends the leading fade buffer negatively so resting text keeps its exact
 *   left alignment while scrolled glyphs dissolve softly across both edges via [BlendMode.DstIn].
 */
@Composable
fun AmFadingMarqueeText(
    text: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    edgeFadeWidth: Dp = 14.dp,
    enabled: Boolean = true,
    delayMillis: Int = 2800,
    gapWidth: Dp = 30.dp,
    resetKey: Any = Unit,
) {
    val density = LocalDensity.current
    val safeEdge = edgeFadeWidth.coerceAtLeast(0.dp)
    val edgePx = with(density) { safeEdge.toPx() }
    val resolvedStyle = remember(style, color) { style.copy(color = color) }

    key(text, resetKey) {
        var viewportWidth by remember { mutableIntStateOf(0) }
        var textWidth by remember { mutableIntStateOf(0) }

        BasicText(
            text = text,
            style = resolvedStyle,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Clip,
            onTextLayout = { result -> textWidth = result.size.width },
            modifier = modifier
                .fillMaxWidth()
                .layout { measurable, constraints ->
                    val inset = safeEdge.roundToPx()
                    val placeable = measurable.measure(constraints.offset(horizontal = inset))
                    layout(constraints.constrainWidth(placeable.width - inset), placeable.height) {
                        if (constraints.maxWidth > 0) {
                            placeable.placeRelative(-inset, 0)
                        }
                    }
                }
                .onSizeChanged { viewportWidth = it.width }
                .graphicsLayer {
                    val overflows = size.width > 0f && textWidth + edgePx > size.width
                    compositingStrategy = if (overflows && edgePx > 0f) {
                        CompositingStrategy.Offscreen
                    } else {
                        CompositingStrategy.Auto
                    }
                    clip = true
                }
                .drawWithCache {
                    val edgeFraction = if (size.width > 0f) {
                        (edgePx / size.width).coerceIn(0f, 0.45f)
                    } else {
                        0f
                    }
                    val maskBrush = if (edgeFraction > 0f) {
                        Brush.horizontalGradient(
                            0f to Color.Transparent,
                            edgeFraction * 0.25f to Color.Black.copy(alpha = 0.17f),
                            edgeFraction * 0.50f to Color.Black.copy(alpha = 0.36f),
                            edgeFraction * 0.75f to Color.Black.copy(alpha = 0.70f),
                            edgeFraction to Color.Black,
                            1f - edgeFraction to Color.Black,
                            1f - edgeFraction * 0.75f to Color.Black.copy(alpha = 0.70f),
                            1f - edgeFraction * 0.50f to Color.Black.copy(alpha = 0.36f),
                            1f - edgeFraction * 0.25f to Color.Black.copy(alpha = 0.17f),
                            1f to Color.Transparent,
                        )
                    } else {
                        null
                    }
                    onDrawWithContent {
                        drawContent()
                        if (maskBrush != null && size.width > 0f && textWidth + edgePx > size.width) {
                            drawRect(brush = maskBrush, blendMode = BlendMode.DstIn)
                        }
                    }
                }
                .basicMarquee(
                    iterations = if (enabled && viewportWidth > 0) Int.MAX_VALUE else 0,
                    repeatDelayMillis = delayMillis,
                    initialDelayMillis = delayMillis,
                    spacing = MarqueeSpacing((gapWidth - safeEdge).coerceAtLeast(12.dp)),
                    velocity = with(density) { (viewportWidth.toDp() / 13.5f).coerceIn(22.dp, 44.dp) },
                )
                .padding(start = safeEdge),
        )
    }
}
