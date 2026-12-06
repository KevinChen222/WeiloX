package com.amplayer.navidrome.core.designsystem.cover

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.memory.MemoryCache
import com.amplayer.navidrome.core.designsystem.theme.AmArtworkRadii
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.kyant.capsule.ContinuousRoundedRectangle
import ui.feice.mochi.shape.MochiRoundedRectangle

/**
 * Apple Music style square album/artist artwork container using Kyant0/Capsule G2 continuous
 * corners and a crisp 0.5dp inner hairline border drawn on top of the decoded image
 * (Light `Black 8%` / Dark `White 12%`) so pure white covers never blend into white surfaces
 * and pure black covers never melt into OLED black backgrounds.
 *
 * When [deferColdLoad] is `true` (e.g. during an active horizontal route push animation),
 * memory-cached covers still render synchronously on Frame 0 while cold disk/network decodes
 * defer until the transition settles, avoiding concurrent bitmap decode/upload frame drops.
 */
@Composable
fun AmCoverArtwork(
    request: SubsonicCoverRequest?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = AmArtworkRadii.GridCardDp.dp,
    shape: Shape = MochiRoundedRectangle(cornerRadius),
    placeholderColor: Color = AmTheme.colors.artworkPlaceholder,
    borderColor: Color = AmTheme.colors.artworkBorder,
    enforceSquare: Boolean = true,
    deferColdLoad: Boolean = false,
    placeholderContent: (@Composable () -> Unit)? = null,
) {
    val context = LocalContext.current

    val isMemoryCached = remember(context, request) {
        if (request == null) {
            false
        } else {
            runCatching {
                SingletonImageLoader.get(context).memoryCache
                    ?.get(MemoryCache.Key(request.stableCacheKey)) != null
            }.getOrDefault(false)
        }
    }
    val shouldLoadImage = request != null && (!deferColdLoad || isMemoryCached)
    val imageRequest = remember(context, request, shouldLoadImage, isMemoryCached) {
        if (!shouldLoadImage) {
            null
        } else {
            request.toCoilImageRequest(
                context = context,
                crossfadeMillis = if (isMemoryCached) 0 else 180,
            )
        }
    }

    val clipShape = remember(shape) {
        resolveHardwareArtworkShape(shape)
    }

    Box(
        modifier = (if (enforceSquare) modifier.aspectRatio(1f) else modifier)
            .clip(clipShape)
            .background(placeholderColor)
            .drawWithCache {
                val stroke = Stroke(width = 1.dp.toPx())
                if (clipShape is RoundedCornerShape) {
                    val crPx = clipShape.topStart.toPx(size, this)
                        .coerceIn(0f, size.minDimension * 0.5f)
                    val corner = CornerRadius(crPx, crPx)
                    onDrawWithContent {
                        drawContent()
                        drawRoundRect(
                            color = borderColor,
                            cornerRadius = corner,
                            style = stroke,
                        )
                    }
                } else {
                    val outline = clipShape.createOutline(size, layoutDirection, this)
                    onDrawWithContent {
                        drawContent()
                        drawOutline(
                            outline = outline,
                            color = borderColor,
                            style = stroke,
                        )
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (placeholderContent != null) {
            placeholderContent()
        }
        if (imageRequest != null) {
            AsyncImage(
                model = imageRequest,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/**
 * Converts [ContinuousRoundedRectangle] into a matching hardware [RoundedCornerShape] so scrolling
 * cover tiles use GPU `RenderNode.setClipToOutline` + analytic `drawRoundRect` borders instead of
 * per-card Skia stencil `Path` masks.
 */
internal fun resolveHardwareArtworkShape(shape: Shape): Shape =
    if (shape is ContinuousRoundedRectangle) {
        RoundedCornerShape(
            topStart = shape.topStart,
            topEnd = shape.topEnd,
            bottomEnd = shape.bottomEnd,
            bottomStart = shape.bottomStart,
        )
    } else {
        shape
    }
