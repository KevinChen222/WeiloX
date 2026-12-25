package com.amplayer.navidrome.ui.home

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.contextmenu.amContextMenuAnchorTrigger
import com.amplayer.navidrome.core.designsystem.cover.AmCoverArtwork
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidmenu.computeAnticipationLiftedBounds
import com.amplayer.navidrome.core.liquidmenu.liquidMenuPressAnticipation
import com.amplayer.navidrome.core.liquidmenu.rememberLiquidMenuPressAnticipationState
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.source.PluginHomeSectionDisplayStyle
import com.amplayer.navidrome.ui.HomeSectionSpec
import com.amplayer.navidrome.ui.HomeShelfItem
import com.amplayer.navidrome.ui.common.PlaylistCoverArtwork
import com.amplayer.navidrome.ui.navigation.AlbumTileBoundsRef
import com.amplayer.navidrome.ui.navigation.albumZoomSourceArtwork
import ui.feice.mochi.effect.overscroll.mochiContainedScroll
import ui.feice.mochi.effect.overscroll.rememberMochiOverscrollEffect

internal enum class HomeSectionRenderStyle {
    SQUARE_RAIL,
    PORTRAIT_EDITORIAL,
}

/**
 * Determines whether a mid-page Home section should render as F890 3:4 editorial portrait cards
 * or ordinary square rails strictly from real data and explicit plugin hints:
 * - Never fakes portrait cards by plugin name, title keywords, or fixed slot positions.
 * - Avoids promoting a shelf whose items duplicate the Top Picks Hero rail.
 */
internal fun resolveHomeSectionRenderStyle(
    section: HomeSectionSpec,
    heroItemKeys: Set<String>,
): HomeSectionRenderStyle {
    if (section.items.isEmpty()) return HomeSectionRenderStyle.SQUARE_RAIL
    if (section.displayStyle == PluginHomeSectionDisplayStyle.SQUARE_RAIL) {
        return HomeSectionRenderStyle.SQUARE_RAIL
    }
    val hasValidArtworkAndDestination = section.items.all { item ->
        when (item) {
            is HomeShelfItem.Playlist -> item.title.isNotBlank() && !item.playlist.coverArtId.isNullOrBlank()
            is HomeShelfItem.Album -> item.title.isNotBlank() && !item.album.coverArtId.isNullOrBlank()
            is HomeShelfItem.Podcast -> item.title.isNotBlank() && !item.podcast.coverArt.isNullOrBlank()
            else -> false
        }
    }
    if (!hasValidArtworkAndDestination) return HomeSectionRenderStyle.SQUARE_RAIL

    val overlapCount = section.items.count { it.stableKey in heroItemKeys }
    val duplicatesHero = overlapCount >= section.items.size ||
        (section.items.size >= 2 && overlapCount * 2 >= section.items.size)
    if (duplicatesHero) return HomeSectionRenderStyle.SQUARE_RAIL

    if (section.displayStyle == PluginHomeSectionDisplayStyle.PORTRAIT_EDITORIAL) {
        return HomeSectionRenderStyle.PORTRAIT_EDITORIAL
    }

    val isEligibleCuratedPlaylistShelf = section.id == "plugin_daily_playlists" &&
        section.items.size >= 2 &&
        section.items.all { it is HomeShelfItem.Playlist }
    return if (isEligibleCuratedPlaylistShelf) {
        HomeSectionRenderStyle.PORTRAIT_EDITORIAL
    } else {
        HomeSectionRenderStyle.SQUARE_RAIL
    }
}

private val MidPageEditorialScrimBrush: Brush = Brush.verticalGradient(
    colorStops = arrayOf(
        0.00f to Color.Black.copy(alpha = 0.08f),
        0.34f to Color.Black.copy(alpha = 0.24f),
        0.52f to Color.Black.copy(alpha = 0.34f),
        0.78f to Color.Black.copy(alpha = 0.56f),
        1.00f to Color.Black.copy(alpha = 0.72f),
    ),
)

@Composable
internal fun HomeMidPageEditorialPortraitCard(
    item: HomeShelfItem,
    section: HomeSectionSpec,
    occurrence: Int,
    metrics: HomeResponsiveMetrics,
    onClick: () -> Unit,
    onLongPress: ((anchorY: Float, restingBounds: Rect, liftedBounds: Rect, liftedScale: Float) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val typography = AmTheme.typography
    val cardShape = metrics.portraitCardShape
    val sourceKey = remember(section.testTagPrefix, item.stableKey) {
        "${section.testTagPrefix}editorial_${item.stableKey}"
    }
    val boundsRef = remember(sourceKey) { AlbumTileBoundsRef() }
    val anticipationState = rememberLiquidMenuPressAnticipationState()
    val placeholderIcon = WeiloMochiIcons.musicalNotes(selected = false)
    val mainTitleStyle = remember(typography) {
        typography.title2.copy(
            fontSize = 22.sp,
            lineHeight = 26.sp,
            fontWeight = FontWeight.Bold,
            color = Color.White,
            textAlign = TextAlign.Center,
        )
    }
    val summaryStyle = remember(typography) {
        typography.subhead.copy(
            fontSize = 13.sp,
            lineHeight = 18.sp,
            fontWeight = FontWeight.Normal,
            color = Color.White.copy(alpha = 0.88f),
        )
    }
    val onTriggerLongPress: ((Float, Rect) -> Unit)? = onLongPress?.let { handler ->
        { anchorY, anchorBounds ->
            val resting = boundsRef.currentUnclippedBoundsInRoot() ?: anchorBounds
            val liftedScale = anticipationState.currentScale
            val lifted = computeAnticipationLiftedBounds(resting, liftedScale)
            handler(anchorY, resting, lifted, liftedScale)
        }
    }
    val summaryText = remember(item) {
        when (item) {
            is HomeShelfItem.Playlist -> item.subtitleOverride?.trim()?.takeIf { it.isNotEmpty() }
                ?: item.playlist.comment?.trim()?.takeIf { it.isNotEmpty() }
            is HomeShelfItem.Album -> item.album.displayArtist.takeIf { it.isNotBlank() }
            is HomeShelfItem.Podcast -> item.subtitle.takeIf { it.isNotBlank() }
            else -> item.subtitle.takeIf { it.isNotBlank() }
        }
    }
    val interactionMod = if (onTriggerLongPress != null) {
        Modifier.amContextMenuAnchorTrigger(
            onTap = onClick,
            anchorId = sourceKey,
            mergeDescendants = true,
            anticipationState = anticipationState,
            onOpenMenu = onTriggerLongPress,
        )
    } else {
        Modifier
    }

    Box(
        modifier = modifier
            .width(metrics.portraitWidth)
            .height(metrics.portraitHeight)
            .automationTarget(
                id = "home.section.item",
                type = AutomationTargetType.ALBUM_CARD,
                label = item.title,
                dataId = item.id,
                entryId = sourceKey,
                occurrence = occurrence,
                onClick = onClick,
                onLongClick = onTriggerLongPress?.let { trigger ->
                    {
                        val rect = boundsRef.currentUnclippedBoundsInRoot() ?: Rect.Zero
                        trigger(0.5f, rect)
                    }
                },
            )
            .testTag(sourceKey)
            .albumZoomSourceArtwork(sourceKey = sourceKey, boundsRef = boundsRef)
            .then(interactionMod)
            .liquidMenuPressAnticipation(
                state = anticipationState,
                shape = cardShape,
                isDarkSurface = colors.isDark,
            )
            .clip(cardShape)
            .background(colors.artworkPlaceholder, cardShape),
    ) {
        when (item) {
            is HomeShelfItem.Playlist -> {
                PlaylistCoverArtwork(
                    playlist = item.playlist,
                    tier = CoverArtTier.DETAIL_640,
                    contentDescription = null,
                    shape = cardShape,
                    modifier = Modifier.fillMaxSize(),
                    placeholderContent = {
                        Image(
                            painter = rememberVectorPainter(placeholderIcon),
                            contentDescription = null,
                            colorFilter = ColorFilter.tint(colors.labelTertiary),
                            modifier = Modifier
                                .size(48.dp)
                                .clearAndSetSemantics {},
                        )
                    },
                )
            }

            is HomeShelfItem.Album -> {
                val req = remember(item.album.serverId, item.album.coverArtId) {
                    SubsonicCoverRequest.from(item.album, CoverArtTier.DETAIL_640)
                }
                AmCoverArtwork(
                    request = req,
                    contentDescription = null,
                    shape = cardShape,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            is HomeShelfItem.Podcast -> {
                val req = remember(item.podcast.serverId, item.podcast.coverArt) {
                    item.podcast.coverArt?.takeIf { it.isNotBlank() }?.let { artId ->
                        SubsonicCoverRequest(item.serverId, artId, CoverArtTier.DETAIL_640)
                    }
                }
                AmCoverArtwork(
                    request = req,
                    contentDescription = null,
                    shape = cardShape,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            else -> Unit
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MidPageEditorialScrimBrush),
        )

        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp),
            contentAlignment = Alignment.Center,
        ) {
            BasicText(
                text = item.title,
                style = mainTitleStyle,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        if (!summaryText.isNullOrBlank()) {
            BasicText(
                text = summaryText,
                style = summaryStyle,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, bottom = 19.dp),
            )
        }
    }
}

@Composable
internal fun HomePortraitEditorialCarousel(
    section: HomeSectionSpec,
    rowState: LazyListState,
    metrics: HomeResponsiveMetrics,
    onOpenPlaylist: (Playlist) -> Unit,
    onOpenItem: (HomeShelfItem) -> Unit,
    onPlaylistEditorialLongPress: (Playlist, String, String, Float, Rect, Rect, Float) -> Unit,
) {
    val rowOverscroll = rememberMochiOverscrollEffect()
    LazyRow(
        state = rowState,
        overscrollEffect = rowOverscroll,
        modifier = Modifier
            .height(metrics.portraitHeight)
            .mochiContainedScroll(rowOverscroll),
        contentPadding = PaddingValues(horizontal = metrics.horizontalMargin),
        horizontalArrangement = Arrangement.spacedBy(metrics.cardGap),
    ) {
        itemsIndexed(
            items = section.items,
            key = { _, item -> "${section.testTagPrefix}portrait_${item.stableKey}" },
            contentType = { _, _ -> "editorial_portrait_card" },
        ) { index, item ->
            val onLongPress: ((Float, Rect, Rect, Float) -> Unit)? = when (item) {
                is HomeShelfItem.Playlist -> { anchorY, resting, lifted, scale ->
                    onPlaylistEditorialLongPress(
                        item.playlist,
                        "${section.testTagPrefix}editorial_${item.stableKey}",
                        item.subtitle,
                        anchorY,
                        resting,
                        lifted,
                        scale,
                    )
                }
                else -> null
            }
            HomeMidPageEditorialPortraitCard(
                item = item,
                section = section,
                occurrence = index + 1,
                metrics = metrics,
                onClick = {
                    if (item is HomeShelfItem.Playlist) onOpenPlaylist(item.playlist) else onOpenItem(item)
                },
                onLongPress = onLongPress,
            )
        }
    }
}
