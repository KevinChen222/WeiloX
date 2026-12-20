package com.amplayer.navidrome.ui.navigation

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import ui.feice.mochi.basic.Text
import ui.feice.mochi.shape.MochiRoundedRectangle

/**
 * Pure visual-only (`zIndex = 1.5f`, zero `pointerInput`) shared-element overlay flying the
 * originating row's title text (and optional leading icon) smoothly between the source list row
 * and the destination sub-page's large title (or collapsed inline top-bar title on scrolled close).
 *
 * Uses dual-layer GPU scaling + smooth alpha morphing anchored at `TransformOrigin(0f, 0.5f)` so
 * text never triggers per-frame `StaticLayout` reflow or glyph-atlas thrashing at 120Hz, while
 * matching both the source row's font weight and the destination large title's font weight with
 * pixel-exact C0 continuity on start and end frames.
 */
@Composable
internal fun LibraryTitleZoomFlyingOverlay(
    initialSource: LibraryTitleZoomSourceHostGeometry,
    fallbackTarget: LibraryTitleZoomTargetHostGeometry,
    isClosing: Boolean,
    reduceMotion: Boolean,
    hostHeightPx: Float,
    readExpandFraction: () -> Float,
    readDissolveAlpha: () -> Float,
    liveSourceProvider: () -> LibraryTitleZoomSourceHostGeometry,
    liveTargetProvider: () -> LibraryTitleZoomTargetHostGeometry,
    modifier: Modifier = Modifier,
) {
    if (reduceMotion) return
    val density = LocalDensity.current
    val sourcePayload = initialSource.payload
    val targetSnapshot = liveTargetProvider()
    val isSameLabel = remember(sourcePayload.label, targetSnapshot.label) {
        sourcePayload.label == targetSnapshot.label
    }
    val sourceFontSizeSp = remember(sourcePayload.textStyle) {
        sourcePayload.textStyle.resolvedFontSizeSp(fallbackSp = 19f)
    }
    val targetFontSizeSp = remember(targetSnapshot.textStyle, targetSnapshot.isInlineTopBarTitle) {
        targetSnapshot.textStyle.resolvedFontSizeSp(
            fallbackSp = if (targetSnapshot.isInlineTopBarTitle) 17f else 34f,
        )
    }

    fun currentFrame(): LibraryTitleZoomFrame {
        val currentSource = liveSourceProvider()
        val currentTarget = liveTargetProvider()
        return LibraryTitleZoomMath.computeFrame(
            expandFraction = readExpandFraction(),
            isClosing = isClosing,
            dissolveAlpha = readDissolveAlpha(),
            reduceMotion = false,
            sourceTitleRect = currentSource.titleRectInHost,
            sourceIconRect = currentSource.iconRectInHost,
            targetTitleRect = currentTarget.titleRectInHost,
            sourceFontSizeSp = sourceFontSizeSp,
            targetFontSizeSp = targetFontSizeSp,
            hostHeightPx = hostHeightPx,
            topChromeBottomInHostPx = currentSource.topChromeBottomInHostPx,
            isSameLabel = isSameLabel,
        )
    }

    val sourceMaxWidthDp = with(density) {
        (initialSource.titleRectInHost.width + 2f).coerceAtLeast(1f).toDp()
    }
    val targetMaxWidthDp = with(density) {
        (targetSnapshot.titleRectInHost.width + 2f).coerceAtLeast(1f).toDp()
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .zIndex(1.5f)
            .drawWithContent {
                val topClip = currentFrame().flyingTopClipPx
                if (topClip > 0.5f && topClip < size.height) {
                    clipRect(
                        left = 0f,
                        top = topClip,
                        right = size.width,
                        bottom = size.height,
                    ) {
                        this@drawWithContent.drawContent()
                    }
                } else {
                    drawContent()
                }
            },
    ) {
        // 1. Accompanying leading icon (maintains natural relative offset beside the zooming text).
        val iconVisual = sourcePayload.iconVisual
        if (iconVisual != null && initialSource.iconRectInHost != null) {
            val slotSizeDp = iconVisual.slotSizeDp.dp
            val iconSizeDp = iconVisual.iconSizeDp.dp
            val iconShape = remember(iconVisual.containerCornerDp) {
                if (iconVisual.containerCornerDp > 0f) {
                    MochiRoundedRectangle(iconVisual.containerCornerDp.dp)
                } else {
                    null
                }
            }
            Box(
                modifier = Modifier
                    .size(slotSizeDp)
                    .graphicsLayer {
                        val frame = currentFrame()
                        val a = frame.iconAlpha
                        alpha = a
                        if (a > 0.001f && frame.hasIcon) {
                            transformOrigin = TransformOrigin.Center
                            translationX = frame.iconCenterX - size.width * 0.5f
                            translationY = frame.iconCenterY - size.height * 0.5f
                            scaleX = frame.iconScale
                            scaleY = frame.iconScale
                        }
                    }
                    .then(
                        if (iconVisual.containerColor != null && iconShape != null) {
                            Modifier
                                .clip(iconShape)
                                .background(iconVisual.containerColor, iconShape)
                        } else {
                            Modifier
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    painter = rememberVectorPainter(iconVisual.icon),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(iconVisual.tint),
                    modifier = Modifier.size(iconSizeDp),
                )
            }
        }

        // 2. Destination-weight title layer (rendered at crisp high-res target size, scaled down
        //    at start so there is never blurry upscaling).
        Text(
            text = targetSnapshot.label.ifBlank { fallbackTarget.label },
            style = targetSnapshot.textStyle,
            color = targetSnapshot.textColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .widthIn(max = targetMaxWidthDp)
                .graphicsLayer {
                    val frame = currentFrame()
                    val a = frame.targetTextAlpha
                    alpha = a
                    if (a > 0.001f) {
                        transformOrigin = TransformOrigin(0f, 0.5f)
                        translationX = frame.titleAnchorX
                        translationY = frame.titleAnchorY - size.height * 0.5f
                        scaleX = frame.targetTextScale
                        scaleY = frame.targetTextScale
                    }
                },
        )

        // 3. Source-weight title layer (pixel-exact match to the originating row on start/end
        //    frames, smoothly cross-dissolving into the target-weight layer as the title grows).
        Text(
            text = sourcePayload.label,
            style = sourcePayload.textStyle,
            color = sourcePayload.textColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .widthIn(max = sourceMaxWidthDp)
                .graphicsLayer {
                    val frame = currentFrame()
                    val a = frame.sourceTextAlpha
                    alpha = a
                    if (a > 0.001f) {
                        transformOrigin = TransformOrigin(0f, 0.5f)
                        translationX = frame.titleAnchorX
                        translationY = frame.titleAnchorY - size.height * 0.5f
                        scaleX = frame.sourceTextScale
                        scaleY = frame.sourceTextScale
                    }
                },
        )
    }
}
