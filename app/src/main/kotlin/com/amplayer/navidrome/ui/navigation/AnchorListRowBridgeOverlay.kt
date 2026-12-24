package com.amplayer.navidrome.ui.navigation

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.ScaleFactor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import ui.feice.mochi.basic.MochiBadge
import ui.feice.mochi.basic.Text

/**
 * Pixel-matched source-row bridge rendered inside the clipped expanding/collapsing card shell for
 * Library category & custom-section rows. Carries the exact row surface fill + icon + label +
 * optional subtitle + count/badge + chevron so rows lift smoothly out of their origin slot and
 * land back at the live scrolled slot with zero blank-card slab.
 */
@Composable
internal fun AnchorListRowBridgeOverlay(
    anchor: AnchorCardHostRect,
    rowBridge: AnchorListRowBridgeVisual,
    isClosing: Boolean,
    readExpandFraction: () -> Float,
    liveAnchorFor: (AnchorCardHostRect) -> AnchorCardHostRect,
    resolveRevealRect: (AnchorCardHostRect, Float) -> Rect,
) {
    val density = LocalDensity.current
    val colors = AmTheme.colors
    Box(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                alpha = AnchorCardTransitionSpec.anchorListRowBridgeAlpha(
                    expandFraction = readExpandFraction(),
                    isClosing = isClosing,
                )
            }
            .background(rowBridge.containerColor),
    ) {
        Box(
            modifier = Modifier
                .size(
                    with(density) { anchor.width.toDp() },
                    with(density) { anchor.height.toDp() },
                )
                .graphicsLayer {
                    val expand = readExpandFraction()
                    val rowAlpha = AnchorCardTransitionSpec.anchorListRowBridgeAlpha(
                        expandFraction = expand,
                        isClosing = isClosing,
                    )
                    if (rowAlpha <= 0.001f) return@graphicsLayer
                    val currentAnchor = liveAnchorFor(anchor)
                    val reveal = resolveRevealRect(currentAnchor, expand)
                    val scale = (
                        reveal.width /
                            (currentAnchor.right - currentAnchor.left).coerceAtLeast(1f)
                        ).coerceIn(0.95f, 1.08f)
                    val extraHeight = (reveal.height - size.height).coerceAtLeast(0f)
                    transformOrigin = TransformOrigin(0.5f, 0.5f)
                    translationX = reveal.center.x - size.width * 0.5f
                    translationY = reveal.top + extraHeight * 0.16f * expand
                    scaleX = scale
                    scaleY = scale
                },
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier.size(28.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        painter = rememberVectorPainter(rowBridge.icon),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(colors.brandPrimary),
                        modifier = Modifier.size(22.dp),
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = rowBridge.label,
                        style = AmTheme.typography.title3.copy(
                            fontSize = 19.sp,
                            fontWeight = FontWeight.Normal,
                        ),
                        color = colors.labelPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (rowBridge.subtitle.isNotBlank()) {
                        Text(
                            text = rowBridge.subtitle,
                            style = AmTheme.typography.caption1,
                            color = colors.labelSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (rowBridge.showCountAsBadge) {
                    val badgeText = rowBridge.countLabel.takeIf { it.isNotEmpty() && it != "0" }
                    if (badgeText != null) {
                        MochiBadge(
                            text = badgeText,
                            color = colors.brandPrimary,
                            contentColor = colors.onBrandPrimary,
                            modifier = Modifier.padding(end = 6.dp),
                        )
                    }
                } else if (rowBridge.countLabel.isNotEmpty() && rowBridge.countLabel != "0") {
                    Text(
                        text = rowBridge.countLabel,
                        style = AmTheme.typography.subhead.tabularNumbers,
                        color = colors.labelSecondary,
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                }
                Image(
                    painter = rememberVectorPainter(rowBridge.chevronIcon),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(colors.labelTertiary),
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

internal fun DrawScope.drawAnchorCoverBridge(
    painter: Painter,
    reveal: Rect,
    bridgeAlpha: Float,
) {
    val bridgeWidth = reveal.width
    val bridgeHeight = reveal.height
    if (bridgeAlpha <= 0.001f || bridgeWidth <= 0f || bridgeHeight <= 0f) return
    val bridgeSize = Size(bridgeWidth, bridgeHeight)
    val intrinsic = painter.intrinsicSize
    val scaleFactor = if (intrinsic.isSpecified && intrinsic.width > 0f && intrinsic.height > 0f) {
        ContentScale.Crop.computeScaleFactor(intrinsic, bridgeSize)
    } else {
        ScaleFactor(1f, 1f)
    }
    val drawWidth = if (intrinsic.isSpecified && intrinsic.width > 0f) {
        intrinsic.width * scaleFactor.scaleX
    } else {
        bridgeWidth
    }
    val drawHeight = if (intrinsic.isSpecified && intrinsic.height > 0f) {
        intrinsic.height * scaleFactor.scaleY
    } else {
        bridgeHeight
    }
    val left = reveal.left + (bridgeWidth - drawWidth) * 0.5f
    val top = reveal.top + (bridgeHeight - drawHeight) * 0.5f
    clipRect(left = reveal.left, top = reveal.top, right = reveal.right, bottom = reveal.bottom) {
        translate(left = left, top = top) {
            with(painter) {
                draw(size = Size(drawWidth, drawHeight), alpha = bridgeAlpha)
            }
        }
    }
}
