package com.amplayer.navidrome.core.contextmenu

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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

internal const val AM_CONTEXT_MENU_PREVIEW_FOOTER_HEIGHT_DP: Float = 92f
internal const val AM_CONTEXT_MENU_PREVIEW_TEST_TAG: String = "am_context_menu_album_preview"

private val PreviewCardShape = RoundedCornerShape(20.dp)
private val PreviewArtworkShape = RoundedCornerShape(10.dp)
private val PreviewCardDarkSurface = Color(0xFF1C1C1E)
private val PreviewCardOledSurface = Color(0xFF16161A)
private val PreviewCardLightSurface = Color(0xFFFFFFFF)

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

    Column(
        modifier = modifier
            .width(targetWidthDp)
            .fillMaxHeight()
            .testTag(AM_CONTEXT_MENU_PREVIEW_TEST_TAG)
            .clip(PreviewCardShape)
            .background(cardSurfaceColor)
            .drawWithCache {
                val strokePx = 0.5.dp.toPx()
                val halfStroke = strokePx * 0.5f
                val stroke = Stroke(width = strokePx)
                val radiusPx = (20.dp.toPx() - halfStroke).coerceIn(0f, size.minDimension * 0.5f)
                val corner = CornerRadius(radiusPx, radiusPx)
                val insetTopLeft = Offset(halfStroke, halfStroke)
                val insetSize = Size(
                    width = (size.width - strokePx).coerceAtLeast(0f),
                    height = (size.height - strokePx).coerceAtLeast(0f),
                )
                onDrawWithContent {
                    drawContent()
                    drawRoundRect(
                        color = cardBorderColor,
                        topLeft = insetTopLeft,
                        size = insetSize,
                        cornerRadius = corner,
                        style = stroke,
                    )
                }
            },
    ) {
        Box(
            modifier = Modifier
                .padding(start = 12.dp, top = 12.dp, end = 12.dp)
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(PreviewArtworkShape)
                .clipToBounds()
                .background(palette.artworkPlaceholder)
                .drawWithCache {
                    val strokePx = 0.5.dp.toPx()
                    val halfStroke = strokePx * 0.5f
                    val stroke = Stroke(width = strokePx)
                    val radiusPx = (10.dp.toPx() - halfStroke).coerceIn(0f, size.minDimension * 0.5f)
                    val corner = CornerRadius(radiusPx, radiusPx)
                    val insetTopLeft = Offset(halfStroke, halfStroke)
                    val insetSize = Size(
                        width = (size.width - strokePx).coerceAtLeast(0f),
                        height = (size.height - strokePx).coerceAtLeast(0f),
                    )
                    onDrawWithContent {
                        drawContent()
                        drawRoundRect(
                            color = palette.artworkBorder,
                            topLeft = insetTopLeft,
                            size = insetSize,
                            cornerRadius = corner,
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
                .weight(1f)
                .graphicsLayer {
                    // Keep footer text legible immediately on lift-off and right up to close landing
                    // so source-card text -> preview footer -> source-card text has zero blank gap.
                    val p = previewProgress().coerceIn(0f, 1f)
                    val t = (p / 0.18f).coerceIn(0f, 1f)
                    val smooth = t * t * (3f - 2f * t)
                    alpha = 0.35f + 0.65f * smooth
                }
                .padding(start = 12.dp, top = 8.dp, end = 12.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.Center,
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
                Spacer(modifier = Modifier.height(3.dp))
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
