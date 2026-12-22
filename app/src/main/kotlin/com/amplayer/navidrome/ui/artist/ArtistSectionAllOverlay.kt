package com.amplayer.navidrome.ui.artist

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.components.LocalAmBottomChromePadding
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.ui.common.LocalSongActions
import com.amplayer.navidrome.ui.common.TrackSwipeActionRow
import com.amplayer.navidrome.ui.playlists.LocalPlaylistActions
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.flow.first
import ui.feice.mochi.basic.Text

@Composable
internal fun ArtistSectionAllOverlay(
    destination: ArtistFullListDestination,
    metrics: ArtistLayoutMetrics,
    songsState: ArtistTopSongsUiState,
    songActions: ArtistSongRowActions,
    discographySections: ImmutableList<ArtistUiDiscographySection>,
    discographyState: ArtistDiscographyRailUiState,
    albumActions: ArtistAlbumCardActions,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BackHandler(enabled = true, onBack = onDismiss)
    val bottomPadding = LocalAmBottomChromePadding.current + 28.dp
    val titleRes = when (destination) {
        ArtistFullListDestination.Songs ->
            if (songsState.isRankedTopSongs) R.string.artist_top_songs_section else R.string.artist_songs_plain_section
        is ArtistFullListDestination.Discography -> artistUiSectionTitleRes(destination.kind)
    }
    val rawPrimaryInk = when (destination) {
        ArtistFullListDestination.Songs -> songsState.primaryInk
        is ArtistFullListDestination.Discography -> discographyState.primaryInk
    }
    val primaryInk = if (rawPrimaryInk.isSpecified) rawPrimaryInk else AmTheme.colors.labelPrimary
    Box(modifier = modifier.fillMaxSize().background(AmTheme.colors.bgCanvas)) {
        Column(modifier = Modifier.fillMaxSize()) {
            ArtistFullListHeader(stringResource(titleRes), primaryInk, metrics, onDismiss)
            when (destination) {
                ArtistFullListDestination.Songs ->
                    ArtistFullSongsList(songsState, metrics, songActions, bottomPadding)
                is ArtistFullListDestination.Discography -> {
                    val section = discographySections.firstOrNull { it.kind == destination.kind }
                    if (section != null) {
                        ArtistFullDiscographyList(section, discographyState, metrics, albumActions, bottomPadding)
                    } else {
                        ArtistAlbumsEmptyBlock(discographyState.secondaryInk)
                    }
                }
            }
        }
    }
}

@Composable
private fun ArtistFullListHeader(
    title: String,
    primaryInk: androidx.compose.ui.graphics.Color,
    metrics: ArtistLayoutMetrics,
    onDismiss: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().statusBarsPadding()
            .padding(horizontal = metrics.horizontalPadding, vertical = 10.dp)
            .testTag("artist_full_list_header"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier.size(44.dp).clip(CircleShape)
                .clickable(role = Role.Button, onClick = onDismiss)
                .testTag("artist_full_list_back"),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                painter = rememberVectorPainter(WeiloMochiIcons.chevronBack()),
                contentDescription = stringResource(R.string.bm_back),
                colorFilter = ColorFilter.tint(primaryInk),
                modifier = Modifier.size(20.dp),
            )
        }
        Text(
            text = title,
            style = AmTheme.typography.title2.copy(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold),
            color = primaryInk, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 6.dp).weight(1f),
        )
    }
}

@Composable
private fun ArtistFullSongsList(
    state: ArtistTopSongsUiState,
    metrics: ArtistLayoutMetrics,
    actions: ArtistSongRowActions,
    bottomPadding: Dp,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val songActions = LocalSongActions.current
    val playlistActions = LocalPlaylistActions.current
    val favoriteActiveTint = AmTheme.colors.brandPrimary
    LaunchedEffect(listState, state.songs.size, state.hasMoreSongs, state.isLoadingMoreSongs, state.loadMoreSongsError) {
        if (state.songs.isEmpty() || !state.hasMoreSongs || state.isLoadingMoreSongs) return@LaunchedEffect
        if (state.loadMoreSongsError != null) return@LaunchedEffect
        val loadMore = actions.onLoadMoreSongs ?: return@LaunchedEffect
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
            .first { lastVisible -> lastVisible >= state.songs.lastIndex - 2 }
        loadMore()
    }
    LazyColumn(
        modifier = modifier.fillMaxSize().testTag("artist_full_songs_list"),
        state = listState,
        contentPadding = PaddingValues(bottom = bottomPadding),
    ) {
        itemsIndexed(
            items = state.songs,
            key = { index, song -> "artist_full_song_${index}_${song.id}" },
            contentType = { _, _ -> "artist_full_song_row" },
        ) { index, song ->
            Column(modifier = Modifier.fillMaxWidth()) {
                TrackSwipeActionRow(
                    itemKey = "artist_full_song_row_${index}_${song.id}",
                    song = song,
                    onPlayNext = { songActions.playNext(song) },
                    onPlayLater = { songActions.playLater(song) },
                    onToggleFavorite = { songActions.toggleStar(song) },
                    onAddToPlaylist = { playlistActions.add(listOf(song)) },
                    idleIconTint = state.primaryInk.copy(alpha = 0.78f),
                    armedIconTint = favoriteActiveTint,
                ) {
                    ArtistTopSongRow(song, index, state, metrics, actions, horizontalPadding = metrics.horizontalPadding)
                }
                if (index < state.songs.lastIndex) {
                    AmHairlineDivider(
                        startIndent = metrics.horizontalPadding + metrics.songCoverSize + metrics.songTextGap,
                        endIndent = metrics.horizontalPadding,
                        color = state.dividerColor,
                    )
                }
            }
        }
        item(key = "artist_full_songs_pagination_footer", contentType = "artist_full_songs_pagination_footer") {
            if (state.isLoadingMoreSongs || (state.hasMoreSongs && actions.onLoadMoreSongs != null)) {
                ArtistSongsPaginationFooter(
                    isLoadingMoreSongs = state.isLoadingMoreSongs,
                    hasMoreSongs = state.hasMoreSongs,
                    loadMoreSongsError = state.loadMoreSongsError,
                    onLoadMoreSongs = actions.onLoadMoreSongs,
                    primaryInk = state.primaryInk,
                    secondaryInk = state.secondaryInk,
                    secondaryCircleFill = AmTheme.colors.surfaceElevated,
                )
            }
        }
    }
}

@Composable
private fun ArtistFullDiscographyList(
    section: ArtistUiDiscographySection,
    state: ArtistDiscographyRailUiState,
    metrics: ArtistLayoutMetrics,
    actions: ArtistAlbumCardActions,
    bottomPadding: Dp,
    modifier: Modifier = Modifier,
) {
    val rows = remember(section.albums) { section.albums.chunked(2) }
    val gridState = remember(state, section.showPrimaryArtistSubtitle) {
        ArtistAlbumGridUiState(
            artistKey = state.artistKey,
            selectedSortOrder = state.selectedSortOrder,
            showPrimaryArtistSubtitle = section.showPrimaryArtistSubtitle,
            isDarkSurface = state.isDarkSurface,
            primaryInk = state.primaryInk,
            secondaryInk = state.secondaryInk,
            artworkBorder = state.artworkBorder,
        )
    }
    val listState = rememberLazyListState()
    LaunchedEffect(
        listState, rows.size, state.showPaginationControls, state.hasMoreAlbums,
        state.isLoadingMoreAlbums, state.loadMoreAlbumsError,
    ) {
        if (!state.showPaginationControls || !state.hasMoreAlbums) return@LaunchedEffect
        if (state.isLoadingMoreAlbums || state.loadMoreAlbumsError != null) return@LaunchedEffect
        if (rows.isEmpty()) return@LaunchedEffect
        val loadMore = actions.onLoadMoreAlbums ?: return@LaunchedEffect
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
            .first { lastVisible -> lastVisible >= rows.lastIndex - 2 }
        loadMore()
    }
    LazyColumn(
        modifier = modifier.fillMaxSize().testTag("artist_full_discography_list_${section.kind.name}"),
        state = listState,
        contentPadding = PaddingValues(bottom = bottomPadding),
    ) {
        itemsIndexed(
            items = rows,
            key = { index, row -> "artist_full_album_row_${section.kind.name}_${index}_${row.joinToString("_") { it.id }}" },
            contentType = { _, _ -> "artist_full_album_row" },
        ) { _, row ->
            ArtistAlbumGridRow(
                pair = row,
                state = gridState,
                actions = actions,
                horizontalPadding = metrics.horizontalPadding,
            )
        }
        item(key = "artist_full_albums_pagination_footer", contentType = "artist_full_albums_pagination_footer") {
            if (state.showPaginationControls && (state.isLoadingMoreAlbums || state.hasMoreAlbums || section.albums.size > 20)) {
                ArtistAlbumsPaginationFooter(
                    isLoadingMoreAlbums = state.isLoadingMoreAlbums,
                    hasMoreAlbums = state.hasMoreAlbums,
                    loadMoreAlbumsError = state.loadMoreAlbumsError,
                    sortedAlbumsCount = section.albums.size,
                    onLoadMoreAlbums = actions.onLoadMoreAlbums,
                    primaryInk = state.primaryInk,
                    secondaryInk = state.secondaryInk,
                    secondaryCircleFill = AmTheme.colors.surfaceElevated,
                )
            }
        }
    }
}
