package com.amplayer.navidrome.core.contextmenu

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import kotlin.math.roundToInt
import coil3.compose.AsyncImage
import coil3.compose.asPainter
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.cover.cachedHeroPreview
import com.amplayer.navidrome.core.designsystem.cover.toCoilImageRequest
import com.amplayer.navidrome.core.designsystem.theme.AmDarkColors
import com.amplayer.navidrome.core.designsystem.theme.AmLightColors
import com.amplayer.navidrome.core.designsystem.theme.AmOledBlackColors
import com.amplayer.navidrome.core.designsystem.theme.AmTheme

internal const val AM_CONTEXT_MENU_PREVIEW_ARTWORK_INSET_DP: Float = 12f
internal const val AM_CONTEXT_MENU_PREVIEW_FOOTER_HEIGHT_DP: Float = 64f
internal const val AM_CONTEXT_MENU_PREVIEW_TEST_TAG: String = "am_context_menu_album_preview"

private const val PREVIEW_CARD_CORNER_DP: Float = AM_CONTEXT_MENU_PREVIEW_CARD_CORNER_DP
private val PreviewCardDarkSurface = Color(0xFF1C1C1E)
private val PreviewCardOledSurface = Color(0xFF16161A)
private val PreviewCardLightSurface = Color(0xFFFFFFFF)

private fun previewSmoothstep(edge0: Float, edge1: Float, x: Float): Float {
    val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

internal fun computePreviewCardChromeAlpha(flightProgress: Float): Float =
    previewSmoothstep(0.06f, 0.50f, flightProgress.coerceIn(0f, 1f))

internal fun computePreviewCardFooterAlpha(flightProgress: Float): Float =
    previewSmoothstep(0.14f, 0.45f, flightProgress.coerceIn(0f, 1f))

private class HalfDpRoundedShapeCache {
    private val cache = HashMap<Int, RoundedCornerShape>(32)

    fun get(radiusDp: Float): RoundedCornerShape {
        val bucket = (radiusDp.coerceAtLeast(0f) * 2f).roundToInt()
        return cache.getOrPut(bucket) { RoundedCornerShape((bucket * 0.5f).dp) }
    }
}

/**
 * Floating elevated album preview card rendered above the detached Mochi Liquid Glass context menu.
 *
 * Performs a synchronous Coil memory-cache lookup via [SubsonicCoverRequest.cachedHeroPreview] and
 * draws the resulting [coil3.Image] directly via `asPainter(context)` on Frame 0 so the preview
 * card never flashes a placeholder frame during open or close flight. A silent `crossfadeMillis = 0`
 * [AsyncImage] upgrade is mounted only on cold-cache misses or when upgrading a `THUMBNAIL_240`
 * list/search thumbnail to [CoverArtTier.GRID_400].
 */
@Composable
internal fun ContextMenuAlbumPreviewCard(
    preview: AmContextMenuAlbumPreview,
    targetWidthDp: Dp,
    previewProgress: () -> Float,
    modifier: Modifier = Modifier,
    useDarkCards: Boolean = AmTheme.colors.isDark,
    chromeDissolveAlpha: () -> Float = { 1f },
    isArtworkHandedOff: () -> Boolean = { false },
) {
    val context = LocalContext.current
    val amColors = AmTheme.colors
    val palette = when {
        useDarkCards && amColors.isOled -> AmOledBlackColors
        useDarkCards -> AmDarkColors
        else -> AmLightColors
    }
    val cardSurfaceColor = when {
        useDarkCards && amColors.isOled -> PreviewCardOledSurface
        useDarkCards -> PreviewCardDarkSurface
        else -> PreviewCardLightSurface
    }
    val cardBorderColor = palette.glassBorderHighlight

    val coverRequest: SubsonicCoverRequest? = preview.coverRequest
    val syncCachedImage = remember(context, coverRequest) {
        coverRequest?.let { req ->
            runCatching { req.cachedHeroPreview(context) }.getOrNull()
        }
    }
    val syncPainter = remember(context, syncCachedImage) {
        syncCachedImage?.asPainter(context)
    }

    // Only mount a secondary AsyncImage when cold-cached or upgrading a small list thumbnail.
    val needsSilentUpgrade = coverRequest != null && (
        syncCachedImage == null ||
            coverRequest.tier == CoverArtTier.THUMBNAIL_240
        )
    val upgradeCoilRequest = remember(context, coverRequest, needsSilentUpgrade) {
        coverRequest?.takeIf { needsSilentUpgrade }?.let { req ->
            val targetCover = if (req.tier == CoverArtTier.THUMBNAIL_240) {
                req.copy(tier = CoverArtTier.GRID_400)
            } else {
                req
            }
            targetCover.toCoilImageRequest(
                context = context,
                crossfadeMillis = 0,
            )
        }
    }

    val density = LocalDensity.current
    if (preview.style == AmContextMenuAlbumPreviewStyle.FULL_BLEED_HERO) {
        ContextMenuFullBleedHeroPreviewCard(
            preview = preview,
            targetWidthDp = targetWidthDp,
            previewProgress = previewProgress,
            palette = palette,
            cardBorderColor = cardBorderColor,
            syncPainter = syncPainter,
            upgradeCoilRequest = upgradeCoilRequest,
            modifier = modifier,
            chromeDissolveAlpha = chromeDissolveAlpha,
            isArtworkHandedOff = isArtworkHandedOff,
        )
        return
    }
    val startScale = remember(targetWidthDp, preview.sourceArtworkBoundsInRoot, density.density) {
        val targetW = with(density) { targetWidthDp.toPx() }
        val insetPx = with(density) { AM_CONTEXT_MENU_PREVIEW_ARTWORK_INSET_DP.dp.toPx() }
        val localArtSize = (targetW - 2f * insetPx).coerceAtLeast(1f)
        val srcW = preview.sourceArtworkBoundsInRoot?.takeIf { !it.isEmpty && it.width > 1f }?.width
        if (srcW != null) (srcW / localArtSize).coerceIn(0.20f, 1.80f) else 1f
    }
    val sourceRadiusCompensatedDp = remember(preview.sourceCornerRadiusDp, startScale, targetWidthDp) {
        val maxLocalRadiusDp = ((targetWidthDp.value - 2f * AM_CONTEXT_MENU_PREVIEW_ARTWORK_INSET_DP) * 0.5f)
            .coerceAtLeast(0f)
        (preview.sourceCornerRadiusDp / startScale).coerceIn(0f, maxLocalRadiusDp)
    }
    val artworkShapeCache = remember { HalfDpRoundedShapeCache() }

    Column(
        modifier = modifier
            .width(targetWidthDp)
            .wrapContentHeight()
            .testTag(AM_CONTEXT_MENU_PREVIEW_TEST_TAG)
            .drawWithCache {
                val strokePx = 0.5.dp.toPx()
                val halfStroke = strokePx * 0.5f
                val stroke = Stroke(width = strokePx)
                val outerRadiusPx = PREVIEW_CARD_CORNER_DP.dp.toPx().coerceIn(0f, size.minDimension * 0.5f)
                val outerCorner = CornerRadius(outerRadiusPx, outerRadiusPx)
                val borderRadiusPx = (outerRadiusPx - halfStroke).coerceIn(0f, size.minDimension * 0.5f)
                val borderCorner = CornerRadius(borderRadiusPx, borderRadiusPx)
                val insetTopLeft = Offset(halfStroke, halfStroke)
                val insetSize = Size(
                    width = (size.width - strokePx).coerceAtLeast(0f),
                    height = (size.height - strokePx).coerceAtLeast(0f),
                )
                val artInsetPx = AM_CONTEXT_MENU_PREVIEW_ARTWORK_INSET_DP.dp.toPx()
                val localArtSize = (size.width - 2f * artInsetPx).coerceAtLeast(0f)
                val artCornerPx = AM_CONTEXT_MENU_PREVIEW_ARTWORK_CORNER_DP.dp.toPx()
                    .coerceIn(0f, localArtSize * 0.5f)
                val artworkHolePath = Path().apply {
                    if (localArtSize > 0.5f) {
                        addRoundRect(
                            RoundRect(
                                left = artInsetPx,
                                top = artInsetPx,
                                right = artInsetPx + localArtSize,
                                bottom = artInsetPx + localArtSize,
                                cornerRadius = CornerRadius(artCornerPx, artCornerPx),
                            ),
                        )
                    }
                }
                onDrawWithContent {
                    val dissolve = chromeDissolveAlpha().coerceIn(0f, 1f)
                    val handedOff = isArtworkHandedOff()
                    val chromeAlpha = computePreviewCardChromeAlpha(previewProgress()) * dissolve
                    if (chromeAlpha > 0.004f) {
                        if (handedOff && localArtSize > 0.5f) {
                            clipPath(artworkHolePath, clipOp = ClipOp.Difference) {
                                drawRoundRect(
                                    color = cardSurfaceColor,
                                    cornerRadius = outerCorner,
                                    alpha = chromeAlpha,
                                )
                            }
                        } else {
                            drawRoundRect(
                                color = cardSurfaceColor,
                                cornerRadius = outerCorner,
                                alpha = chromeAlpha,
                            )
                        }
                    }
                    drawContent()
                    if (chromeAlpha > 0.004f) {
                        drawRoundRect(
                            color = cardBorderColor,
                            topLeft = insetTopLeft,
                            size = insetSize,
                            cornerRadius = borderCorner,
                            style = stroke,
                            alpha = chromeAlpha,
                        )
                    }
                }
            },
    ) {
        Box(
            modifier = Modifier
                .padding(
                    start = AM_CONTEXT_MENU_PREVIEW_ARTWORK_INSET_DP.dp,
                    top = AM_CONTEXT_MENU_PREVIEW_ARTWORK_INSET_DP.dp,
                    end = AM_CONTEXT_MENU_PREVIEW_ARTWORK_INSET_DP.dp,
                )
                .fillMaxWidth()
                .aspectRatio(1f)
                .graphicsLayer {
                    val handedOff = isArtworkHandedOff()
                    val dissolve = chromeDissolveAlpha().coerceIn(0f, 1f)
                    val p = previewProgress().coerceIn(0f, 1f)
                    val radiusDp = lerp(sourceRadiusCompensatedDp, AM_CONTEXT_MENU_PREVIEW_ARTWORK_CORNER_DP, p)
                    shape = artworkShapeCache.get(radiusDp)
                    clip = true
                    alpha = if (handedOff) 0f else dissolve
                }
                .background(palette.artworkPlaceholder)
                .drawWithCache {
                    val strokePx = 0.5.dp.toPx()
                    val halfStroke = strokePx * 0.5f
                    val stroke = Stroke(width = strokePx)
                    val insetTopLeft = Offset(halfStroke, halfStroke)
                    val insetSize = Size(
                        width = (size.width - strokePx).coerceAtLeast(0f),
                        height = (size.height - strokePx).coerceAtLeast(0f),
                    )
                    onDrawWithContent {
                        drawContent()
                        val p = previewProgress().coerceIn(0f, 1f)
                        val radiusDp = lerp(sourceRadiusCompensatedDp, AM_CONTEXT_MENU_PREVIEW_ARTWORK_CORNER_DP, p)
                        val radiusPx = (radiusDp.dp.toPx() - halfStroke).coerceIn(0f, size.minDimension * 0.5f)
                        drawRoundRect(
                            color = palette.artworkBorder,
                            topLeft = insetTopLeft,
                            size = insetSize,
                            cornerRadius = CornerRadius(radiusPx, radiusPx),
                            style = stroke,
                        )
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            if (syncPainter == null) {
                Image(
                    painter = rememberVectorPainter(AmIcons.MusicNote),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(palette.labelTertiary),
                    modifier = Modifier.size(36.dp),
                )
            } else {
                Image(
                    painter = syncPainter,
                    contentDescription = preview.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            if (upgradeCoilRequest != null) {
                AsyncImage(
                    model = upgradeCoilRequest,
                    contentDescription = if (syncPainter == null) preview.title else null,
                    contentScale = ContentScale.Crop,
                    placeholder = syncPainter,
                    error = syncPainter,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer {
                    alpha = computePreviewCardFooterAlpha(previewProgress()) * chromeDissolveAlpha().coerceIn(0f, 1f)
                }
                .padding(start = 12.dp, top = 8.dp, end = 12.dp, bottom = 12.dp),
        ) {
            BasicText(
                text = preview.title,
                style = AmTheme.typography.headline.copy(
                    fontSize = 15.sp,
                    lineHeight = 19.sp,
                    fontWeight = FontWeight.Bold,
                    color = palette.labelPrimary,
                ),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (preview.subtitle.isNotBlank()) {
                Spacer(modifier = Modifier.height(2.dp))
                BasicText(
                    text = preview.subtitle,
                    style = AmTheme.typography.subhead.copy(
                        fontSize = 13.sp,
                        lineHeight = 17.sp,
                        fontWeight = FontWeight.Normal,
                        color = palette.labelSecondary,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun ContextMenuFullBleedHeroPreviewCard(
    preview: AmContextMenuAlbumPreview,
    targetWidthDp: Dp,
    previewProgress: () -> Float,
    palette: com.amplayer.navidrome.core.designsystem.theme.AmColors,
    cardBorderColor: Color,
    syncPainter: androidx.compose.ui.graphics.painter.Painter?,
    upgradeCoilRequest: coil3.request.ImageRequest?,
    modifier: Modifier = Modifier,
    chromeDissolveAlpha: () -> Float = { 1f },
    isArtworkHandedOff: () -> Boolean = { false },
) {
    val density = LocalDensity.current
    val aspectRatio = remember(preview.artworkAspectRatio, preview.sourceArtworkBoundsInRoot) {
        resolvePreviewArtworkAspectRatio(
            preview = preview,
            sourceBoundsInWindow = preview.sourceArtworkBoundsInRoot,
        )
    }
    val startScale = remember(targetWidthDp, preview.sourceArtworkBoundsInRoot, density.density) {
        val targetW = with(density) { targetWidthDp.toPx() }.coerceAtLeast(1f)
        val srcW = preview.sourceArtworkBoundsInRoot?.takeIf { !it.isEmpty && it.width > 1f }?.width
        if (srcW != null) (srcW / targetW).coerceIn(0.20f, 1.80f) else 1f
    }
    val sourceRadiusCompensatedDp = remember(preview.sourceCornerRadiusDp, startScale, targetWidthDp) {
        val maxLocalRadiusDp = (targetWidthDp.value * 0.5f).coerceAtLeast(0f)
        (preview.sourceCornerRadiusDp / startScale).coerceIn(0f, maxLocalRadiusDp)
    }
    val artworkShapeCache = remember { HalfDpRoundedShapeCache() }

    Box(
        modifier = modifier
            .width(targetWidthDp)
            .aspectRatio(aspectRatio)
            .testTag(AM_CONTEXT_MENU_PREVIEW_TEST_TAG)
            .graphicsLayer {
                val p = previewProgress().coerceIn(0f, 1f)
                val radiusDp = lerp(sourceRadiusCompensatedDp, PREVIEW_CARD_CORNER_DP, p)
                shape = artworkShapeCache.get(radiusDp)
                clip = true
            }
            .drawWithCache {
                val strokePx = 0.5.dp.toPx()
                val halfStroke = strokePx * 0.5f
                val stroke = Stroke(width = strokePx)
                val insetTopLeft = Offset(halfStroke, halfStroke)
                val insetSize = Size(
                    width = (size.width - strokePx).coerceAtLeast(0f),
                    height = (size.height - strokePx).coerceAtLeast(0f),
                )
                onDrawWithContent {
                    drawContent()
                    val dissolve = chromeDissolveAlpha().coerceIn(0f, 1f)
                    val p = previewProgress().coerceIn(0f, 1f)
                    val borderAlpha = computePreviewCardChromeAlpha(p) * dissolve
                    if (borderAlpha > 0.004f) {
                        val radiusDp = lerp(sourceRadiusCompensatedDp, PREVIEW_CARD_CORNER_DP, p)
                        val radiusPx = (radiusDp.dp.toPx() - halfStroke).coerceIn(0f, size.minDimension * 0.5f)
                        drawRoundRect(
                            color = cardBorderColor,
                            topLeft = insetTopLeft,
                            size = insetSize,
                            cornerRadius = CornerRadius(radiusPx, radiusPx),
                            style = stroke,
                            alpha = borderAlpha,
                        )
                    }
                }
            },
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val handedOff = isArtworkHandedOff()
                    val dissolve = chromeDissolveAlpha().coerceIn(0f, 1f)
                    alpha = if (handedOff) 0f else dissolve
                }
                .background(palette.artworkPlaceholder),
            contentAlignment = Alignment.Center,
        ) {
            if (syncPainter == null) {
                Image(
                    painter = rememberVectorPainter(AmIcons.MusicNote),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(palette.labelTertiary),
                    modifier = Modifier.size(54.dp),
                )
            } else {
                Image(
                    painter = syncPainter,
                    contentDescription = preview.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            if (upgradeCoilRequest != null) {
                AsyncImage(
                    model = upgradeCoilRequest,
                    contentDescription = if (syncPainter == null) preview.title else null,
                    contentScale = ContentScale.Crop,
                    placeholder = syncPainter,
                    error = syncPainter,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        preview.heroOverlayContent?.let { overlayContent ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        alpha = chromeDissolveAlpha().coerceIn(0f, 1f)
                    },
            ) {
                overlayContent(syncPainter, previewProgress, chromeDissolveAlpha)
            }
        }
    }
}
