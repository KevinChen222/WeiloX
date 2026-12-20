package com.amplayer.navidrome.core.designsystem.cover

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.memory.MemoryCache
import com.amplayer.navidrome.core.designsystem.theme.AmArtworkRadii
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.cachedMochiRoundedRectangle
import com.amplayer.navidrome.core.designsystem.theme.toHardwareClipShape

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
    shape: Shape = cachedMochiRoundedRectangle(cornerRadius),
    placeholderColor: Color = AmTheme.colors.artworkPlaceholder,
    borderColor: Color = AmTheme.colors.artworkBorder,
    enforceSquare: Boolean = true,
    deferColdLoad: Boolean = false,
    onPainterLoaded: ((Painter?) -> Unit)? = null,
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
    val fallbackPlaceholderKey = remember(context, request, isMemoryCached) {
        if (request == null || isMemoryCached) {
            null
        } else {
            runCatching { request.cachedFallbackMemoryCacheKey(context) }.getOrNull()
        }
    }
    // Latch once loading has been permitted for this request so a subsequent outgoing transition
    // (`deferColdLoad: false -> true`) never unmounts an already-loaded AsyncImage on Close Frame 0.
    var hasInitiatedLoad by remember(context, request) {
        mutableStateOf(request != null && (!deferColdLoad || isMemoryCached || fallbackPlaceholderKey != null))
    }
    if (!hasInitiatedLoad && request != null && (!deferColdLoad || isMemoryCached || fallbackPlaceholderKey != null)) {
        hasInitiatedLoad = true
    }
    val shouldLoadImage = request != null && hasInitiatedLoad
    val imageRequest = remember(context, request, shouldLoadImage, isMemoryCached, fallbackPlaceholderKey) {
        if (!shouldLoadImage) {
            null
        } else {
            request.toCoilImageRequest(
                context = context,
                crossfadeMillis = if (isMemoryCached || fallbackPlaceholderKey != null) 0 else 180,
                placeholderMemoryCacheKey = fallbackPlaceholderKey,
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
                val outline = clipShape.createOutline(size, layoutDirection, this)
                onDrawWithContent {
                    drawContent()
                    drawOutline(
                        outline = outline,
                        color = borderColor,
                        style = stroke,
                    )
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
                onSuccess = if (onPainterLoaded != null) {
                    { state -> onPainterLoaded(state.painter) }
                } else {
                    null
                },
                onError = if (onPainterLoaded != null) {
                    { onPainterLoaded(null) }
                } else {
                    null
                },
            )
        }
    }
}

/**
 * Normalizes artwork clip shapes to G2 continuous shapes backed by `MochiContinuity` via
 * [toHardwareClipShape] for GPU-convex clipping and cached outlines.
 */
internal fun resolveHardwareArtworkShape(shape: Shape): Shape = shape.toHardwareClipShape()
