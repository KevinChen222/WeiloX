package com.amplayer.navidrome.ui.artist

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.RegisterAutomationOverlay
import com.amplayer.navidrome.automation.ui.RegisterAutomationScrollContainer
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.components.LocalAmBottomChromePadding
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.ui.common.LocalSongActions
import com.amplayer.navidrome.ui.common.TrackSwipeActionRow
import com.amplayer.navidrome.ui.navigation.AlbumZoomTopChromeKey
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomTopChromeKey
import com.amplayer.navidrome.ui.playlists.LocalPlaylistActions
import kotlinx.coroutines.flow.first
import ui.feice.mochi.basic.Text

@Composable
internal fun ArtistSectionAllOverlay(
    destination: ArtistFullListDestination,
    metrics: ArtistLayoutMetrics,
    resolvedPage: ArtistResolvedPageData,
    songsState: ArtistTopSongsUiState,
    songActions: ArtistSongRowActions,
    discographyState: ArtistDiscographyRailUiState,
    albumActions: ArtistAlbumCardActions,
    pluginActions: ArtistPluginSectionActions,
    topChromeKey: AlbumZoomTopChromeKey,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BackHandler(enabled = true, onBack = onDismiss)
    RegisterAutomationOverlay(
        overlayId = "library.artist.detail.section_all",
        occludedTargetPrefix = "library.artist.detail",
        onBack = onDismiss,
    )
    val bottomPadding = LocalAmBottomChromePadding.current + 28.dp
    val title = when (destination) {
        ArtistFullListDestination.Songs -> resolvedPage.topSongsPluginSection?.title?.takeIf { it.isNotBlank() }
            ?: stringResource(
                if (songsState.isRankedTopSongs) R.string.artist_top_songs_section else R.string.artist_songs_plain_section,
            )
        is ArtistFullListDestination.Discography -> stringResource(artistUiSectionTitleRes(destination.kind))
        is ArtistFullListDestination.PluginSection -> destination.title
        ArtistFullListDestination.SimilarArtists -> resolvedPage.similarArtistsPluginSection?.title?.takeIf { it.isNotBlank() }
            ?: stringResource(R.string.artist_similar_artists_section)
    }
    val rawPrimaryInk = when (destination) {
        ArtistFullListDestination.Songs -> songsState.primaryInk
        else -> discographyState.primaryInk
    }
    val primaryInk = if (rawPrimaryInk.isSpecified) rawPrimaryInk else AmTheme.colors.labelPrimary

    CompositionLocalProvider(LocalAlbumZoomTopChromeKey provides topChromeKey) {
        // Consume unhandled pointer events on the full-screen overlay root so clicks never pass
        // through to the artist hero or top chrome underneath.
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(AmTheme.colors.bgCanvas)
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            awaitPointerEvent().changes.forEach { it.consume() }
                        }
                    }
                }
                .automationTarget(
                    id = "library.artist.detail.section_all",
                    type = AutomationTargetType.DIALOG,
                    label = title,
                    interactive = false,
                ),
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                ArtistFullListHeader(title, primaryInk, metrics, onDismiss)
                when (destination) {
                    ArtistFullListDestination.Songs ->
                        ArtistFullSongsList(songsState, metrics, songActions, bottomPadding)
                    is ArtistFullListDestination.Discography -> {
                        val section = resolvedPage.discographySections.firstOrNull { it.kind == destination.kind }
                        if (section != null) {
                            ArtistFullDiscographyList(section, discographyState, metrics, albumActions, bottomPadding)
                        } else {
                            ArtistAlbumsEmptyBlock(discographyState.secondaryInk)
                        }
                    }
                    is ArtistFullListDestination.PluginSection -> {
                        val section = resolvedPage.pluginSections.firstOrNull { it.id == destination.sectionId }
                            ?: resolvedPage.topSongsPluginSection?.takeIf { it.id == destination.sectionId }
                            ?: resolvedPage.similarArtistsPluginSection?.takeIf { it.id == destination.sectionId }
                        if (section != null) {
                            ArtistFullPluginSectionList(
                                section = section,
                                songsState = songsState,
                                songActions = songActions,
                                discographyState = discographyState,
                                albumActions = albumActions,
                                pluginActions = pluginActions,
                                metrics = metrics,
                                bottomPadding = bottomPadding,
                            )
                        } else {
                            ArtistAlbumsEmptyBlock(discographyState.secondaryInk)
                        }
                    }
                    ArtistFullListDestination.SimilarArtists -> {
                        val onOpenArtist = pluginActions.onOpenArtist
                        val simSection = resolvedPage.similarArtistsPluginSection
                        if (resolvedPage.similarArtists.isNotEmpty() && onOpenArtist != null) {
                            ArtistFullSimilarArtistsList(
                                artists = resolvedPage.similarArtists,
                                primaryInk = primaryInk,
                                secondaryInk = discographyState.secondaryInk,
                                artworkBorder = discographyState.artworkBorder,
                                metrics = metrics,
                                bottomPadding = bottomPadding,
                                onOpenArtist = onOpenArtist,
                                hasMore = simSection?.hasMore == true,
                                isLoadingMore = simSection?.isLoadingMore == true,
                                loadMoreError = simSection?.loadMoreError,
                                onLoadMore = simSection?.let { sec ->
                                    {
                                        if (!sec.loadMoreError.isNullOrBlank()) {
                                            pluginActions.onRetrySection(sec.id)
                                        } else {
                                            pluginActions.onLoadMoreSection(sec.id)
                                        }
                                    }
                                },
                            )
                        } else {
                            ArtistAlbumsEmptyBlock(discographyState.secondaryInk)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ArtistFullListHeader(
    title: String,
    primaryInk: Color,
    metrics: ArtistLayoutMetrics,
    onDismiss: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = metrics.horizontalPadding, vertical = 10.dp)
            .testTag("artist_full_list_header"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val backLabel = stringResource(R.string.bm_back)
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .clickable(role = Role.Button, onClick = onDismiss)
                .testTag("artist_full_list_back")
                .automationTarget(
                    id = "library.artist.detail.section_all.back",
                    type = AutomationTargetType.BUTTON,
                    label = backLabel,
                    onClick = onDismiss,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                painter = rememberVectorPainter(WeiloMochiIcons.chevronBack()),
                contentDescription = backLabel,
                colorFilter = ColorFilter.tint(primaryInk),
                modifier = Modifier.size(20.dp),
            )
        }
        Text(
            text = title,
            style = AmTheme.typography.title2.copy(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold),
            color = primaryInk,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 6.dp).weight(1f),
        )
    }
}

@Composable
internal fun ArtistFullSongsList(
    state: ArtistTopSongsUiState,
    metrics: ArtistLayoutMetrics,
    actions: ArtistSongRowActions,
    bottomPadding: Dp,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    RegisterAutomationScrollContainer(containerId = "library.artist.detail.section_all", listState = listState)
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
internal fun ArtistFullDiscographyList(
    section: ArtistUiDiscographySection,
    state: ArtistDiscographyRailUiState,
    metrics: ArtistLayoutMetrics,
    actions: ArtistAlbumCardActions,
    bottomPadding: Dp,
    modifier: Modifier = Modifier,
) {
    val rows = remember(section.albums) { section.albums.chunked(2) }
    val gridState = remember(state, section.showPrimaryArtistSubtitle, metrics.cardCornerRadius) {
        ArtistAlbumGridUiState(
            artistKey = state.artistKey,
            selectedSortOrder = state.selectedSortOrder,
            showPrimaryArtistSubtitle = section.showPrimaryArtistSubtitle,
            sourceKeyPrefix = "overlay",
            cardCornerRadius = metrics.cardCornerRadius,
            isDarkSurface = state.isDarkSurface,
            primaryInk = state.primaryInk,
            secondaryInk = state.secondaryInk,
            artworkBorder = state.artworkBorder,
        )
    }
    val listState = rememberLazyListState()
    RegisterAutomationScrollContainer(containerId = "library.artist.detail.section_all", listState = listState)
    LaunchedEffect(
        listState,
        rows.size,
        state.showPaginationControls,
        state.hasMoreAlbums,
        state.isLoadingMoreAlbums,
        state.loadMoreAlbumsError,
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
