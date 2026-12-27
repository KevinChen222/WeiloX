package com.amplayer.navidrome.ui.artist

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.core.contextmenu.AM_CONTEXT_MENU_PREVIEW_ARTWORK_CORNER_DP
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.core.contextmenu.amContextMenuAnchorTrigger
import com.amplayer.navidrome.core.designsystem.cover.AmCoverArtwork
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidmenu.liquidMenuPressAnticipation
import com.amplayer.navidrome.core.liquidmenu.rememberLiquidMenuPressAnticipationState
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ArtistAlbumSortOrder
import com.amplayer.navidrome.ui.AlbumQuickPlayMode
import com.amplayer.navidrome.ui.common.LocalSongActions
import com.amplayer.navidrome.ui.common.captureEntityPreviewTriggerBounds
import com.amplayer.navidrome.ui.common.toPreviewCard
import com.amplayer.navidrome.ui.formatArtistAlbumCardDisplaySubtitle
import com.amplayer.navidrome.ui.navigation.AlbumTileBoundsRef
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomController
import com.amplayer.navidrome.ui.navigation.albumZoomSourceArtwork
import com.amplayer.navidrome.ui.navigation.withFloatingPreviewOpening
import com.amplayer.navidrome.ui.playlists.LocalPlaylistActions
import com.amplayer.navidrome.ui.showAlbumMenu
import kotlinx.coroutines.flow.first
import ui.feice.mochi.basic.Text

@Composable
internal fun ArtistDiscographyRail(
    section: ArtistUiDiscographySection,
    state: ArtistDiscographyRailUiState,
    metrics: ArtistLayoutMetrics,
    listState: LazyListState,
    actions: ArtistAlbumCardActions,
    modifier: Modifier = Modifier,
    sourceKeyPrefix: String = "rail",
    cardWidth: Dp = metrics.regularCardWidth,
    cardCornerRadius: Dp = metrics.cardCornerRadius,
    horizontalPadding: Dp = metrics.horizontalPadding,
    cardSpacing: Dp = metrics.cardSpacing,
    headerTopPadding: Dp = metrics.sectionInterGroupGap,
    headerBottomPadding: Dp = metrics.sectionHeaderToContentGap,
) {
    LaunchedEffect(
        listState,
        section.albums.size,
        state.showPaginationControls,
        state.hasMoreAlbums,
        state.isLoadingMoreAlbums,
        state.loadMoreAlbumsError,
    ) {
        if (!state.showPaginationControls || !state.hasMoreAlbums) return@LaunchedEffect
        if (state.isLoadingMoreAlbums || state.loadMoreAlbumsError != null) return@LaunchedEffect
        if (section.albums.isEmpty()) return@LaunchedEffect
        val loadMore = actions.onLoadMoreAlbums ?: return@LaunchedEffect
        var hasScrolled = false
        snapshotFlow {
            val visible = listState.layoutInfo.visibleItemsInfo
            val firstVisible = visible.firstOrNull()?.index ?: 0
            val lastVisible = visible.lastOrNull()?.index ?: -1
            Triple(listState.isScrollInProgress, firstVisible, lastVisible)
        }.first { (scrolling, firstVisible, lastVisible) ->
            if (scrolling || firstVisible > 0) hasScrolled = true
            val threshold = (section.albums.lastIndex - 2).coerceAtLeast(0)
            (hasScrolled && lastVisible >= threshold) || (section.albums.size > 3 && firstVisible > 0 && lastVisible >= threshold)
        }
        loadMore()
    }
    val cardStyle = remember(
        cardCornerRadius,
        sourceKeyPrefix,
        state.isDarkSurface,
        state.primaryInk,
        state.secondaryInk,
        state.artworkBorder,
    ) {
        ArtistAlbumCardStyle(
            cardCornerRadius = cardCornerRadius,
            sourceKeyPrefix = sourceKeyPrefix,
            isDarkSurface = state.isDarkSurface,
            primaryInk = state.primaryInk,
            secondaryInk = state.secondaryInk,
            artworkBorder = state.artworkBorder,
        )
    }
    Column(modifier = modifier.fillMaxWidth()) {
        ArtistSectionHeader(
            title = stringResource(artistUiSectionTitleRes(section.kind)),
            showChevron = section.albums.size > 2 || (state.showPaginationControls && state.hasMoreAlbums),
            onClick = { actions.onOpenSectionAll(section.kind) },
            metrics = metrics,
            primaryInk = state.primaryInk,
            secondaryInk = state.secondaryInk,
            sectionId = section.kind.name.lowercase(),
            horizontalPadding = horizontalPadding,
            topPadding = headerTopPadding,
            bottomPadding = headerBottomPadding,
        )
        LazyRow(
            modifier = Modifier.fillMaxWidth().testTag("artist_discography_rail_${section.kind.name}"),
            state = listState,
            contentPadding = PaddingValues(horizontal = horizontalPadding),
            horizontalArrangement = Arrangement.spacedBy(cardSpacing),
        ) {
            itemsIndexed(
                items = section.albums,
                key = { index, album -> "artist_disc_${section.kind.name}_${index}_${album.id}" },
                contentType = { _, _ -> "artist_disc_album" },
            ) { _, album ->
                ArtistAlbumCard(
                    album = album,
                    artistKey = state.artistKey,
                    selectedSortOrder = state.selectedSortOrder,
                    showPrimaryArtistSubtitle = section.showPrimaryArtistSubtitle,
                    style = cardStyle,
                    actions = actions,
                    modifier = Modifier.width(cardWidth),
                )
            }
            if (state.showPaginationControls && (state.isLoadingMoreAlbums || state.hasMoreAlbums)) {
                item(key = "artist_disc_rail_pagination_${section.kind.name}", contentType = "artist_disc_rail_pagination") {
                    ArtistDiscographyRailPaginationCard(
                        isLoadingMore = state.isLoadingMoreAlbums,
                        hasMore = state.hasMoreAlbums,
                        loadMoreError = state.loadMoreAlbumsError,
                        onLoadMore = actions.onLoadMoreAlbums,
                        cardWidth = cardWidth,
                        cardCornerRadius = cardCornerRadius,
                        primaryInk = state.primaryInk,
                        secondaryInk = state.secondaryInk,
                    )
                }
            }
        }
    }
}

@Composable
internal fun ArtistAlbumCard(
    album: Album,
    artistKey: String?,
    selectedSortOrder: ArtistAlbumSortOrder,
    showPrimaryArtistSubtitle: Boolean,
    style: ArtistAlbumCardStyle,
    actions: ArtistAlbumCardActions,
    modifier: Modifier = Modifier,
) {
    val contextMenu = LocalAmContextMenuState.current
    val appMenuBackdrop = LocalLiquidBackdrop.current
    val songActions = LocalSongActions.current
    val playlistActions = LocalPlaylistActions.current
    val onOpenWithAnchor = actions.onOpenAlbumWithAnchor
    val cardShape = remember(style.cardCornerRadius) { RoundedCornerShape(style.cardCornerRadius) }
    val cornerRadiusDp = style.cardCornerRadius.value
    val sourceKey = "artist_${style.sourceKeyPrefix}_${artistKey ?: album.serverId.value}_album_${album.id}"
    val boundsRef = remember(sourceKey) { AlbumTileBoundsRef() }
    val anticipationState = rememberLiquidMenuPressAnticipationState()
    val openAlbumTile: (Album) -> Unit = { target ->
        val anchor = boundsRef.toAnchor(sourceKey = sourceKey, cornerRadiusDp = cornerRadiusDp)
        if (onOpenWithAnchor != null && anchor != null) onOpenWithAnchor(target, anchor) else actions.onOpenAlbum(target)
    }
    Column(
        modifier = modifier.amContextMenuAnchorTrigger(
            onTap = { openAlbumTile(album) },
            anchorId = sourceKey,
            anticipationState = anticipationState,
            onOpenMenu = { anchorY, anchorBounds ->
                val triggerBounds = captureEntityPreviewTriggerBounds(
                    anchorY, anchorBounds, boundsRef, anticipationState, squareFallbackFromTop = true,
                )
                val cardSubtitle = formatArtistAlbumCardDisplaySubtitle(album, selectedSortOrder)
                    ?.let { "${album.displayArtist} · $it" } ?: album.displayArtist
                contextMenu?.showAlbumMenu(
                    album = album,
                    anchorYFraction = triggerBounds.anchorY,
                    anchorBoundsInRoot = triggerBounds.restingAnchorBounds,
                    anchorId = sourceKey,
                    isDarkSurface = style.isDarkSurface,
                    backdrop = appMenuBackdrop,
                    previewCard = triggerBounds.toPreviewCard(
                        title = album.title,
                        subtitle = cardSubtitle,
                        coverRequest = SubsonicCoverRequest.from(album, CoverArtTier.GRID_400),
                        sourceCornerRadiusDp = cornerRadiusDp,
                        onPreviewClick = { liveArtworkBounds ->
                            val anchor = boundsRef.toAnchor(
                                sourceKey = sourceKey,
                                cornerRadiusDp = cornerRadiusDp,
                            )?.withFloatingPreviewOpening(
                                liveArtworkBoundsInRoot = liveArtworkBounds,
                                cornerRadiusDp = AM_CONTEXT_MENU_PREVIEW_ARTWORK_CORNER_DP,
                            )
                            if (onOpenWithAnchor != null && anchor != null) {
                                onOpenWithAnchor(album, anchor)
                                true
                            } else {
                                actions.onOpenAlbum(album)
                                false
                            }
                        },
                    ),
                    onPlayNext = { actions.onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_NEXT) },
                    onPlayLater = { actions.onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_LATER) },
                    onOpenDetail = openAlbumTile,
                    onToggleFavorite = songActions::toggleStarAlbum,
                    onAddToPlaylist = playlistActions::addAlbum,
                    onGoToArtists = actions.onGoToArtists,
                )
            },
        ),
    ) {
        val zoomController = LocalAlbumZoomController.current
        AmCoverArtwork(
            request = SubsonicCoverRequest.from(album, CoverArtTier.GRID_400),
            contentDescription = album.title,
            shape = cardShape,
            borderColor = style.artworkBorder,
            onPainterLoaded = { painter -> zoomController?.registerSourceCoverPainter(sourceKey, painter) },
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .albumZoomSourceArtwork(sourceKey = sourceKey, boundsRef = boundsRef)
                .liquidMenuPressAnticipation(anticipationState, cardShape, style.isDarkSurface),
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = album.title,
            style = AmTheme.typography.subhead.copy(fontSize = 14.5.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold),
            color = style.primaryInk,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        val subtitle = if (showPrimaryArtistSubtitle) album.displayArtist
        else formatArtistAlbumCardDisplaySubtitle(album, selectedSortOrder)
        if (!subtitle.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = AmTheme.typography.caption1.copy(fontSize = 13.sp, lineHeight = 16.sp),
                color = style.secondaryInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun ArtistAlbumGridRow(
    pair: List<Album>,
    state: ArtistAlbumGridUiState,
    actions: ArtistAlbumCardActions,
    horizontalPadding: Dp = ARTIST_CONTENT_HORIZONTAL_PADDING,
    modifier: Modifier = Modifier,
) {
    val cardStyle = remember(
        state.cardCornerRadius,
        state.sourceKeyPrefix,
        state.isDarkSurface,
        state.primaryInk,
        state.secondaryInk,
        state.artworkBorder,
    ) {
        ArtistAlbumCardStyle(
            cardCornerRadius = state.cardCornerRadius,
            sourceKeyPrefix = state.sourceKeyPrefix,
            isDarkSurface = state.isDarkSurface,
            primaryInk = state.primaryInk,
            secondaryInk = state.secondaryInk,
            artworkBorder = state.artworkBorder,
        )
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPadding)
            .padding(bottom = ARTIST_ALBUM_GRID_ROW_GAP),
        horizontalArrangement = Arrangement.spacedBy(ARTIST_ALBUM_GRID_COLUMN_GAP),
    ) {
        pair.forEach { album ->
            key(album.id) {
                ArtistAlbumCard(
                    album = album,
                    artistKey = state.artistKey,
                    selectedSortOrder = state.selectedSortOrder,
                    showPrimaryArtistSubtitle = state.showPrimaryArtistSubtitle,
                    style = cardStyle,
                    actions = actions,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        if (pair.size == 1) Spacer(modifier = Modifier.weight(1f))
    }
}
