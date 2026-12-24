package com.amplayer.navidrome.ui.artist

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.RegisterAutomationScrollContainer
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.components.LocalAmBottomChromePadding
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.ui.DetailCornerChromeMetrics
import com.amplayer.navidrome.ui.common.LocalSongActions
import com.amplayer.navidrome.ui.common.TrackSwipeActionRow
import com.amplayer.navidrome.ui.computeAlbumTopScrimAlpha
import com.amplayer.navidrome.ui.playlists.LocalPlaylistActions
import kotlinx.coroutines.flow.first

internal fun parseArtistFullListDestination(
    route: String,
    resolvedPage: ArtistResolvedPageData,
): ArtistFullListDestination? = when {
    route == ArtistFullListDestination.Songs.routeKey -> ArtistFullListDestination.Songs
    route == ArtistFullListDestination.SimilarArtists.routeKey -> ArtistFullListDestination.SimilarArtists
    route.startsWith("section_all:disc:") -> {
        val kindName = route.removePrefix("section_all:disc:")
        ArtistUiSectionKind.entries.firstOrNull { it.name == kindName }?.let {
            ArtistFullListDestination.Discography(it)
        }
    }
    route.startsWith("section_all:plugin:") -> {
        val sectionId = route.removePrefix("section_all:plugin:")
        val section = resolvedPage.pluginSections.firstOrNull { it.id == sectionId }
            ?: resolvedPage.topSongsPluginSection?.takeIf { it.id == sectionId }
            ?: resolvedPage.similarArtistsPluginSection?.takeIf { it.id == sectionId }
        section?.let { ArtistFullListDestination.PluginSection(it.id, it.title) }
    }
    else -> null
}

@Composable
internal fun resolveArtistFullListTitle(
    destination: ArtistFullListDestination,
    resolvedPage: ArtistResolvedPageData,
    isRankedTopSongs: Boolean,
): String = when (destination) {
    ArtistFullListDestination.Songs -> resolvedPage.topSongsPluginSection?.title?.takeIf { it.isNotBlank() }
        ?: stringResource(
            if (isRankedTopSongs) R.string.artist_top_songs_section else R.string.artist_songs_plain_section,
        )
    is ArtistFullListDestination.Discography -> stringResource(artistUiSectionTitleRes(destination.kind))
    is ArtistFullListDestination.PluginSection -> destination.title
    ArtistFullListDestination.SimilarArtists -> resolvedPage.similarArtistsPluginSection?.title?.takeIf { it.isNotBlank() }
        ?: stringResource(R.string.artist_similar_artists_section)
}

@Composable
internal fun ArtistSectionAllBody(
    destination: ArtistFullListDestination,
    metrics: ArtistLayoutMetrics,
    resolvedPage: ArtistResolvedPageData,
    songsState: ArtistTopSongsUiState,
    songActions: ArtistSongRowActions,
    discographyState: ArtistDiscographyRailUiState,
    albumActions: ArtistAlbumCardActions,
    pluginActions: ArtistPluginSectionActions,
    chromeBridge: ArtistRootChromeBridge,
    isTopRoute: Boolean,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val statusBarTopDp = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val topPadding = statusBarTopDp + DetailCornerChromeMetrics.TopOffset + DetailCornerChromeMetrics.ControlHeight + 8.dp
    val bottomPadding = LocalAmBottomChromePadding.current + 28.dp
    val topScrimRampPx = with(density) { 18.dp.toPx() }
    val routeToken = remember(destination.routeKey) { Any() }
    val title = resolveArtistFullListTitle(
        destination = destination,
        resolvedPage = resolvedPage,
        isRankedTopSongs = songsState.isRankedTopSongs,
    )
    val rawPrimaryInk = when (destination) {
        ArtistFullListDestination.Songs -> songsState.primaryInk
        else -> discographyState.primaryInk
    }
    val primaryInk = if (rawPrimaryInk.isSpecified) rawPrimaryInk else AmTheme.colors.labelPrimary
    val sourceKeyPrefix = "overlay_${destination.routeKey}"

    DisposableEffect(chromeBridge, routeToken) {
        onDispose { chromeBridge.clearSectionAllScrim(routeToken) }
    }
    val bindListState: (LazyListState) -> Unit = remember(chromeBridge, routeToken, isTopRoute, topScrimRampPx) {
        { activeListState ->
            if (isTopRoute) {
                chromeBridge.updateSectionAllScrim(routeToken) {
                    computeAlbumTopScrimAlpha(
                        firstVisibleItemIndex = activeListState.firstVisibleItemIndex,
                        firstVisibleItemScrollOffset = activeListState.firstVisibleItemScrollOffset,
                        rampPx = topScrimRampPx,
                    )
                }
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(AmTheme.colors.bgCanvas)
            .automationTarget(
                id = "library.artist.detail.section_all",
                type = AutomationTargetType.DIALOG,
                label = title,
                interactive = false,
            ),
    ) {
        when (destination) {
            ArtistFullListDestination.Songs ->
                ArtistFullSongsList(
                    state = songsState,
                    metrics = metrics,
                    actions = songActions,
                    topPadding = topPadding,
                    bottomPadding = bottomPadding,
                    onBindListState = bindListState,
                )
            is ArtistFullListDestination.Discography -> {
                val section = resolvedPage.discographySections.firstOrNull { it.kind == destination.kind }
                if (section != null) {
                    ArtistFullDiscographyList(
                        section = section,
                        state = discographyState,
                        metrics = metrics,
                        actions = albumActions,
                        topPadding = topPadding,
                        bottomPadding = bottomPadding,
                        sourceKeyPrefix = sourceKeyPrefix,
                        onBindListState = bindListState,
                    )
                } else {
                    Box(modifier = Modifier.fillMaxSize().padding(top = topPadding)) {
                        ArtistAlbumsEmptyBlock(discographyState.secondaryInk)
                    }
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
                        topPadding = topPadding,
                        bottomPadding = bottomPadding,
                        sourceKeyPrefix = sourceKeyPrefix,
                        onBindListState = bindListState,
                    )
                } else {
                    Box(modifier = Modifier.fillMaxSize().padding(top = topPadding)) {
                        ArtistAlbumsEmptyBlock(discographyState.secondaryInk)
                    }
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
                        topPadding = topPadding,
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
                        onBindListState = bindListState,
                    )
                } else {
                    Box(modifier = Modifier.fillMaxSize().padding(top = topPadding)) {
                        ArtistAlbumsEmptyBlock(discographyState.secondaryInk)
                    }
                }
            }
        }
    }
}

@Composable
internal fun ArtistFullSongsList(
    state: ArtistTopSongsUiState,
    metrics: ArtistLayoutMetrics,
    actions: ArtistSongRowActions,
    topPadding: Dp,
    bottomPadding: Dp,
    onBindListState: (LazyListState) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    SideEffect { onBindListState(listState) }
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
        contentPadding = PaddingValues(top = topPadding, bottom = bottomPadding),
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
    topPadding: Dp,
    bottomPadding: Dp,
    sourceKeyPrefix: String = "overlay",
    onBindListState: (LazyListState) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val rows = remember(section.albums) { section.albums.chunked(2) }
    val gridState = remember(state, section.showPrimaryArtistSubtitle, metrics.cardCornerRadius, sourceKeyPrefix) {
        ArtistAlbumGridUiState(
            artistKey = state.artistKey,
            selectedSortOrder = state.selectedSortOrder,
            showPrimaryArtistSubtitle = section.showPrimaryArtistSubtitle,
            sourceKeyPrefix = sourceKeyPrefix,
            cardCornerRadius = metrics.cardCornerRadius,
            isDarkSurface = state.isDarkSurface,
            primaryInk = state.primaryInk,
            secondaryInk = state.secondaryInk,
            artworkBorder = state.artworkBorder,
        )
    }
    val listState = rememberLazyListState()
    SideEffect { onBindListState(listState) }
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
        contentPadding = PaddingValues(top = topPadding, bottom = bottomPadding),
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
