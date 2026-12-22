package com.amplayer.navidrome.ui.artist

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.contextmenu.*
import com.amplayer.navidrome.core.designsystem.cover.*
import com.amplayer.navidrome.core.designsystem.mochi.*
import com.amplayer.navidrome.core.designsystem.theme.AmArtworkRadii
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ArtistAlbumSortOrder
import com.amplayer.navidrome.ui.AlbumQuickPlayMode
import com.amplayer.navidrome.ui.common.LocalSongActions
import com.amplayer.navidrome.ui.formatArtistAlbumCardDisplaySubtitle
import com.amplayer.navidrome.ui.navigation.*
import com.amplayer.navidrome.ui.playlists.LocalPlaylistActions
import com.amplayer.navidrome.ui.plugin.PluginAuthTab
import com.amplayer.navidrome.ui.plugin.PluginErrorRemediation
import com.amplayer.navidrome.ui.plugin.toInitialAuthTab
import com.amplayer.navidrome.ui.showAlbumMenu
import kotlinx.coroutines.flow.first
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.Text
@Composable
private fun artistTonalButtonColors(primaryInk: Color, container: Color) =
    weiloMochiButtonColors(style = MochiButtonStyle.Tonal).copy(container = container, content = primaryInk)
@Composable
internal fun ArtistAlbumsErrorBlock(
    errorMessage: String, errorRemediation: PluginErrorRemediation?,
    onOpenPluginAuth: ((PluginAuthTab?) -> Unit)?, onRetry: (() -> Unit)?,
    primaryInk: Color, secondaryInk: Color, secondaryCircleFill: Color,
) {
    val actionColors = artistTonalButtonColors(primaryInk, secondaryCircleFill)
    Column(
        modifier = Modifier.fillMaxWidth()
            .padding(horizontal = ARTIST_CONTENT_HORIZONTAL_PADDING, vertical = 28.dp)
            .testTag("artist_detail_error_state"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = stringResource(R.string.artist_detail_load_failed),
            style = AmTheme.typography.headline.copy(fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center),
            color = primaryInk,
        )
        Text(
            text = errorMessage,
            style = AmTheme.typography.subhead.copy(textAlign = TextAlign.Center),
            color = secondaryInk,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (errorRemediation != null && onOpenPluginAuth != null) {
                val label = when (errorRemediation) {
                    PluginErrorRemediation.SIGN_IN -> stringResource(R.string.plugin_error_action_sign_in)
                    PluginErrorRemediation.CONFIGURE_VARS -> stringResource(R.string.plugin_error_action_configure)
                }
                WeiloMochiButton(
                    onClick = { onOpenPluginAuth(errorRemediation.toInitialAuthTab()) },
                    style = MochiButtonStyle.Filled, minHeight = 38.dp,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    modifier = Modifier.testTag("artist_detail_remediate_btn"),
                ) {
                    Text(label, style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold), color = Color.White)
                }
            }
            if (onRetry != null) {
                WeiloMochiButton(
                    onClick = onRetry, style = MochiButtonStyle.Tonal, colors = actionColors,
                    minHeight = 38.dp, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    modifier = Modifier.testTag("artist_detail_retry_btn"),
                ) {
                    Text(stringResource(R.string.bm_retry), style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold), color = primaryInk)
                }
            }
        }
    }
}
@Composable
internal fun ArtistAlbumsEmptyBlock(secondaryInk: Color, modifier: Modifier = Modifier) {
    Box(modifier = modifier.fillMaxWidth().padding(vertical = 32.dp), contentAlignment = Alignment.Center) {
        Text(stringResource(R.string.bm_artist_no_albums), style = AmTheme.typography.subhead, color = secondaryInk)
    }
}
@Composable
internal fun ArtistDiscographyRail(
    section: ArtistUiDiscographySection, state: ArtistDiscographyRailUiState,
    metrics: ArtistLayoutMetrics, listState: LazyListState,
    actions: ArtistAlbumCardActions, modifier: Modifier = Modifier,
) {
    LaunchedEffect(
        listState, section.albums.size, state.showPaginationControls,
        state.hasMoreAlbums, state.isLoadingMoreAlbums, state.loadMoreAlbumsError,
    ) {
        if (!state.showPaginationControls || !state.hasMoreAlbums) return@LaunchedEffect
        if (state.isLoadingMoreAlbums || state.loadMoreAlbumsError != null) return@LaunchedEffect
        if (section.albums.isEmpty()) return@LaunchedEffect
        val loadMore = actions.onLoadMoreAlbums ?: return@LaunchedEffect
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
            .first { lastVisible -> lastVisible >= section.albums.lastIndex - 2 }
        loadMore()
    }
    Column(modifier = modifier.fillMaxWidth()) {
        ArtistSectionHeader(
            title = stringResource(artistUiSectionTitleRes(section.kind)),
            showChevron = section.albums.size > 2 || (state.showPaginationControls && state.hasMoreAlbums),
            onClick = { actions.onOpenSectionAll(section.kind) },
            metrics = metrics, primaryInk = state.primaryInk, secondaryInk = state.secondaryInk,
        )
        LazyRow(
            modifier = Modifier.fillMaxWidth().testTag("artist_discography_rail_${section.kind.name}"),
            state = listState,
            contentPadding = PaddingValues(horizontal = metrics.horizontalPadding),
            horizontalArrangement = Arrangement.spacedBy(metrics.cardSpacing),
        ) {
            itemsIndexed(
                items = section.albums,
                key = { index, album -> "artist_disc_${section.kind.name}_${index}_${album.id}" },
                contentType = { _, _ -> "artist_disc_album" },
            ) { _, album ->
                ArtistAlbumCard(
                    album, state.artistKey, state.selectedSortOrder, section.showPrimaryArtistSubtitle,
                    state.isDarkSurface, state.primaryInk, state.secondaryInk, state.artworkBorder,
                    actions, Modifier.width(metrics.regularCardWidth),
                )
            }
            if (state.showPaginationControls && (state.isLoadingMoreAlbums || state.hasMoreAlbums)) {
                item(key = "artist_disc_rail_pagination_${section.kind.name}", contentType = "artist_disc_rail_pagination") {
                    ArtistDiscographyRailPaginationCard(state, actions, metrics)
                }
            }
        }
    }
}
@Composable
private fun ArtistDiscographyRailPaginationCard(
    state: ArtistDiscographyRailUiState, actions: ArtistAlbumCardActions, metrics: ArtistLayoutMetrics,
) {
    val loadMore = actions.onLoadMoreAlbums
    Box(
        modifier = Modifier.width(metrics.regularCardWidth).heightIn(min = 96.dp)
            .clip(RoundedCornerShape(metrics.cardCornerRadius)).background(AmTheme.colors.surfaceElevated)
            .testTag("artist_disc_rail_pagination_card"),
        contentAlignment = Alignment.Center,
    ) {
        if (state.isLoadingMoreAlbums) {
            WeiloMochiActivityIndicator(size = 18.dp, color = state.primaryInk)
        } else if (state.hasMoreAlbums && loadMore != null) {
            val buttonColors = artistTonalButtonColors(state.primaryInk, state.primaryInk.copy(alpha = 0.10f))
            Column(
                modifier = Modifier.padding(horizontal = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (!state.loadMoreAlbumsError.isNullOrBlank()) {
                    Text(
                        text = state.loadMoreAlbumsError, color = state.secondaryInk, maxLines = 2,
                        style = AmTheme.typography.caption1.copy(textAlign = TextAlign.Center),
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                WeiloMochiButton(
                    onClick = loadMore, style = MochiButtonStyle.Tonal, colors = buttonColors,
                    yieldToScroll = true, minHeight = 34.dp,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier.testTag("artist_rail_load_more_albums_btn"),
                ) {
                    Text(
                        text = stringResource(
                            if (!state.loadMoreAlbumsError.isNullOrBlank()) R.string.artist_albums_retry_load_more
                            else R.string.artist_albums_load_more,
                        ),
                        style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                        color = state.primaryInk,
                    )
                }
            }
        }
    }
}
@Composable
private fun ArtistAlbumCard(
    album: Album, artistKey: String?, selectedSortOrder: ArtistAlbumSortOrder,
    showPrimaryArtistSubtitle: Boolean, isDarkSurface: Boolean,
    primaryInk: Color, secondaryInk: Color, artworkBorder: Color,
    actions: ArtistAlbumCardActions, modifier: Modifier = Modifier,
) {
    val contextMenu = LocalAmContextMenuState.current
    val appMenuBackdrop = LocalLiquidBackdrop.current
    val songActions = LocalSongActions.current
    val playlistActions = LocalPlaylistActions.current
    val onOpenWithAnchor = actions.onOpenAlbumWithAnchor
    val sourceKey = "artist_${artistKey ?: album.serverId.value}_album_${album.id}"
    val boundsRef = remember(sourceKey) { AlbumTileBoundsRef() }
    val openAlbumTile: (Album) -> Unit = { target ->
        val anchor = boundsRef.toAnchor(sourceKey = sourceKey, cornerRadiusDp = AmArtworkRadii.GridCardDp)
        if (onOpenWithAnchor != null && anchor != null) onOpenWithAnchor(target, anchor) else actions.onOpenAlbum(target)
    }
    Column(
        modifier = modifier.amContextMenuAnchorTrigger(
            onTap = { openAlbumTile(album) },
            onOpenMenu = { anchorY, anchorBounds ->
                val cardSubtitle = formatArtistAlbumCardDisplaySubtitle(album, selectedSortOrder)
                    ?.let { "${album.displayArtist} · $it" } ?: album.displayArtist
                contextMenu?.showAlbumMenu(
                    album = album, anchorYFraction = anchorY, anchorBoundsInRoot = anchorBounds,
                    isDarkSurface = isDarkSurface, backdrop = appMenuBackdrop,
                    previewCard = AmContextMenuAlbumPreview(
                        title = album.title, subtitle = cardSubtitle,
                        coverRequest = SubsonicCoverRequest.from(album, CoverArtTier.GRID_400),
                        sourceArtworkBoundsInRoot = boundsRef.currentUnclippedBoundsInRoot()
                            ?: Rect(anchorBounds.left, anchorBounds.top, anchorBounds.right, anchorBounds.top + anchorBounds.width),
                        sourceCornerRadiusDp = AmArtworkRadii.GridCardDp,
                        onPreviewClick = { liveArtworkBounds ->
                            val anchor = boundsRef.toAnchor(
                                sourceKey = sourceKey, cornerRadiusDp = AmArtworkRadii.GridCardDp,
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
            contentDescription = album.title, shape = AmArtworkRadii.GridCardShape,
            borderColor = artworkBorder,
            onPainterLoaded = { painter -> zoomController?.registerSourceCoverPainter(sourceKey, painter) },
            modifier = Modifier.fillMaxWidth()
                .albumZoomSourceArtwork(sourceKey = sourceKey, boundsRef = boundsRef)
                .weiloCardPressFeedback(shape = AmArtworkRadii.GridCardShape),
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = album.title,
            style = AmTheme.typography.subhead.copy(fontSize = 14.5.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold),
            color = primaryInk, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        val subtitle = if (showPrimaryArtistSubtitle) album.displayArtist
        else formatArtistAlbumCardDisplaySubtitle(album, selectedSortOrder)
        if (!subtitle.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = AmTheme.typography.caption1.copy(fontSize = 13.sp, lineHeight = 16.sp),
                color = secondaryInk, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
@Composable
internal fun ArtistAlbumGridRow(
    pair: List<Album>, state: ArtistAlbumGridUiState, actions: ArtistAlbumCardActions,
    horizontalPadding: Dp = ARTIST_CONTENT_HORIZONTAL_PADDING, modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth().padding(horizontal = horizontalPadding)
            .padding(bottom = ARTIST_ALBUM_GRID_ROW_GAP),
        horizontalArrangement = Arrangement.spacedBy(ARTIST_ALBUM_GRID_COLUMN_GAP),
    ) {
        pair.forEach { album ->
            key(album.id) {
                ArtistAlbumCard(
                    album, state.artistKey, state.selectedSortOrder, state.showPrimaryArtistSubtitle,
                    state.isDarkSurface, state.primaryInk, state.secondaryInk, state.artworkBorder,
                    actions, Modifier.weight(1f),
                )
            }
        }
        if (pair.size == 1) Spacer(modifier = Modifier.weight(1f))
    }
}
@Composable
internal fun ArtistDiscographySkeletonRail(
    metrics: ArtistLayoutMetrics, surfaceColor: Color, modifier: Modifier = Modifier,
) {
    LazyRow(
        modifier = modifier.fillMaxWidth().testTag("artist_discography_skeleton_rail"),
        userScrollEnabled = false,
        contentPadding = PaddingValues(horizontal = metrics.horizontalPadding),
        horizontalArrangement = Arrangement.spacedBy(metrics.cardSpacing),
    ) {
        items(count = 4, contentType = { "artist_discography_skeleton_card" }) {
            Column(modifier = Modifier.width(metrics.regularCardWidth)) {
                Box(modifier = Modifier.fillMaxWidth().aspectRatio(1f)
                    .clip(AmArtworkRadii.GridCardShape).background(surfaceColor))
                Spacer(modifier = Modifier.height(8.dp))
                Box(modifier = Modifier.fillMaxWidth(0.72f).height(12.dp)
                    .clip(RoundedCornerShape(4.dp)).background(surfaceColor))
                Spacer(modifier = Modifier.height(4.dp))
                Box(modifier = Modifier.fillMaxWidth(0.42f).height(10.dp)
                    .clip(RoundedCornerShape(4.dp)).background(surfaceColor))
            }
        }
    }
}
@Composable
internal fun ArtistAlbumsPaginationFooter(
    isLoadingMoreAlbums: Boolean, hasMoreAlbums: Boolean, loadMoreAlbumsError: String?,
    sortedAlbumsCount: Int, onLoadMoreAlbums: (() -> Unit)?,
    primaryInk: Color, secondaryInk: Color, secondaryCircleFill: Color,
) {
    val footerButtonColors = artistTonalButtonColors(primaryInk, secondaryCircleFill)
    Column(
        modifier = Modifier.fillMaxWidth()
            .padding(horizontal = ARTIST_CONTENT_HORIZONTAL_PADDING, vertical = 10.dp)
            .testTag("artist_albums_pagination_footer"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        when {
            isLoadingMoreAlbums -> Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                WeiloMochiActivityIndicator(size = 16.dp, color = primaryInk)
                Text(stringResource(R.string.artist_albums_loading_more), style = AmTheme.typography.caption1, color = secondaryInk)
            }
            hasMoreAlbums && onLoadMoreAlbums != null -> {
                if (!loadMoreAlbumsError.isNullOrBlank()) {
                    Text(
                        text = loadMoreAlbumsError, color = secondaryInk,
                        style = AmTheme.typography.caption1.copy(textAlign = TextAlign.Center),
                    )
                }
                WeiloMochiButton(
                    onClick = onLoadMoreAlbums, style = MochiButtonStyle.Tonal, colors = footerButtonColors,
                    yieldToScroll = true, minHeight = 40.dp,
                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
                    modifier = Modifier.testTag("artist_load_more_albums_btn"),
                ) {
                    val labelRes = if (!loadMoreAlbumsError.isNullOrBlank()) R.string.artist_albums_retry_load_more
                    else R.string.artist_albums_load_more
                    Text(stringResource(labelRes), style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold), color = primaryInk)
                }
            }
            !hasMoreAlbums && sortedAlbumsCount > 20 -> Text(
                text = stringResource(R.string.artist_albums_all_loaded, sortedAlbumsCount),
                style = AmTheme.typography.caption1,
                color = secondaryInk,
            )
        }
    }
}

@Composable
internal fun ArtistSongsPaginationFooter(
    isLoadingMoreSongs: Boolean,
    hasMoreSongs: Boolean,
    loadMoreSongsError: String?,
    onLoadMoreSongs: (() -> Unit)?,
    primaryInk: Color,
    secondaryInk: Color,
    secondaryCircleFill: Color,
) {
    val songFooterButtonColors = weiloMochiButtonColors(style = MochiButtonStyle.Tonal).copy(
        container = secondaryCircleFill,
        content = primaryInk,
    )
    Column(
        modifier = Modifier.fillMaxWidth()
            .padding(horizontal = ARTIST_CONTENT_HORIZONTAL_PADDING, vertical = 10.dp)
            .testTag("artist_songs_pagination_footer"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (isLoadingMoreSongs) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                WeiloMochiActivityIndicator(size = 16.dp, color = primaryInk)
                Text(
                    text = stringResource(R.string.playlist_songs_loading_more),
                    style = AmTheme.typography.caption1,
                    color = secondaryInk,
                )
            }
        } else if (hasMoreSongs && onLoadMoreSongs != null) {
            if (!loadMoreSongsError.isNullOrBlank()) {
                Text(
                    text = loadMoreSongsError,
                    style = AmTheme.typography.caption1.copy(textAlign = TextAlign.Center),
                    color = secondaryInk,
                )
            }
            WeiloMochiButton(
                onClick = onLoadMoreSongs,
                style = MochiButtonStyle.Tonal,
                colors = songFooterButtonColors,
                yieldToScroll = true,
                minHeight = 40.dp,
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
                modifier = Modifier.testTag("artist_load_more_songs_btn"),
            ) {
                Text(
                    text = stringResource(
                        if (!loadMoreSongsError.isNullOrBlank()) {
                            R.string.playlist_songs_retry_load_more
                        } else {
                            R.string.playlist_songs_load_more
                        },
                    ),
                    style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                    color = primaryInk,
                )
            }
        }
    }
}
