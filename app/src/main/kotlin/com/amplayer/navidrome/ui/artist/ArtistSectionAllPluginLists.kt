package com.amplayer.navidrome.ui.artist

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.automation.ui.RegisterAutomationScrollContainer
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.source.PluginArtistSectionKind
import com.amplayer.navidrome.core.source.PluginItemType
import com.amplayer.navidrome.core.source.PluginShelfItem
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.flow.first

@Composable
internal fun ArtistFullPluginSectionList(
    section: ArtistResolvedPluginSection,
    songsState: ArtistTopSongsUiState,
    songActions: ArtistSongRowActions,
    discographyState: ArtistDiscographyRailUiState,
    albumActions: ArtistAlbumCardActions,
    pluginActions: ArtistPluginSectionActions,
    metrics: ArtistLayoutMetrics,
    topPadding: Dp,
    bottomPadding: Dp,
    sourceKeyPrefix: String = "overlay",
    onBindListState: (LazyListState) -> Unit = {},
) {
    val onLoadOrRetry: () -> Unit = {
        if (!section.loadMoreError.isNullOrBlank()) {
            pluginActions.onRetrySection(section.id)
        } else {
            pluginActions.onLoadMoreSection(section.id)
        }
    }
    when (section.itemType) {
        PluginItemType.SONG -> {
            val songs = remember(section.items) {
                section.items.mapNotNull { (it as? PluginShelfItem.SongItem)?.song }.toImmutableList()
            }
            ArtistFullSongsList(
                state = songsState.copy(
                    songs = songs,
                    hasMoreSongs = section.hasMore,
                    isLoadingMoreSongs = section.isLoadingMore,
                    loadMoreSongsError = section.loadMoreError,
                ),
                metrics = metrics,
                actions = songActions.copy(
                    onPlaySongAtIndex = { idx -> pluginActions.onPlaySongs(songs, idx) },
                    onLoadMoreSongs = onLoadOrRetry,
                ),
                topPadding = topPadding,
                bottomPadding = bottomPadding,
                onBindListState = onBindListState,
            )
        }
        PluginItemType.ARTIST -> {
            val artists = remember(section.items) {
                section.items.mapNotNull { (it as? PluginShelfItem.ArtistItem)?.artist }.toImmutableList()
            }
            val onOpenArtist = pluginActions.onOpenArtist
            if (artists.isNotEmpty() && onOpenArtist != null) {
                ArtistFullSimilarArtistsList(
                    artists = artists,
                    primaryInk = discographyState.primaryInk,
                    secondaryInk = discographyState.secondaryInk,
                    artworkBorder = discographyState.artworkBorder,
                    metrics = metrics,
                    topPadding = topPadding,
                    bottomPadding = bottomPadding,
                    onOpenArtist = onOpenArtist,
                    hasMore = section.hasMore,
                    isLoadingMore = section.isLoadingMore,
                    loadMoreError = section.loadMoreError,
                    onLoadMore = onLoadOrRetry,
                    onBindListState = onBindListState,
                )
            } else {
                Box(modifier = Modifier.fillMaxSize().padding(top = topPadding)) {
                    ArtistAlbumsEmptyBlock(discographyState.secondaryInk)
                }
            }
        }
        PluginItemType.PLAYLIST -> {
            val playlists = remember(section.items) {
                section.items.mapNotNull { (it as? PluginShelfItem.PlaylistItem)?.playlist }
            }
            val rows = remember(playlists) { playlists.chunked(2) }
            val listState = rememberLazyListState()
            SideEffect { onBindListState(listState) }
            RegisterAutomationScrollContainer(containerId = "library.artist.detail.section_all", listState = listState)
            LaunchedEffect(listState, rows.size, section.hasMore, section.isLoadingMore, section.loadMoreError) {
                if (!section.hasMore || section.isLoadingMore || section.loadMoreError != null || rows.isEmpty()) return@LaunchedEffect
                snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
                    .first { lastVisible -> lastVisible >= rows.lastIndex - 2 }
                pluginActions.onLoadMoreSection(section.id)
            }
            LazyColumn(
                modifier = Modifier.fillMaxSize().testTag("artist_full_plugin_playlists_${section.id}"),
                state = listState,
                contentPadding = PaddingValues(top = topPadding, bottom = bottomPadding),
            ) {
                itemsIndexed(
                    items = rows,
                    key = { index, row -> "artist_full_pl_${section.id}_${index}_${row.joinToString("_") { it.id }}" },
                    contentType = { _, _ -> "artist_full_playlist_row" },
                ) { _, row ->
                    ArtistPlaylistGridRow(
                        pair = row,
                        cardCornerRadius = metrics.cardCornerRadius,
                        primaryInk = discographyState.primaryInk,
                        secondaryInk = discographyState.secondaryInk,
                        artworkBorder = discographyState.artworkBorder,
                        onPlaylistClick = pluginActions.onPlaylistClick,
                        horizontalPadding = metrics.horizontalPadding,
                    )
                }
                item(key = "artist_full_plugin_pl_footer", contentType = "artist_full_plugin_pl_footer") {
                    if (section.isLoadingMore || section.hasMore || !section.loadMoreError.isNullOrBlank()) {
                        ArtistAlbumsPaginationFooter(
                            isLoadingMoreAlbums = section.isLoadingMore,
                            hasMoreAlbums = section.hasMore || !section.loadMoreError.isNullOrBlank(),
                            loadMoreAlbumsError = section.loadMoreError,
                            sortedAlbumsCount = playlists.size,
                            onLoadMoreAlbums = onLoadOrRetry,
                            primaryInk = discographyState.primaryInk,
                            secondaryInk = discographyState.secondaryInk,
                            secondaryCircleFill = AmTheme.colors.surfaceElevated,
                        )
                    }
                }
            }
        }
        else -> {
            val albums = remember(section.items) {
                section.items.mapNotNull { (it as? PluginShelfItem.AlbumItem)?.album }.toImmutableList()
            }
            val syntheticSection = remember(section.id, albums, section.kind) {
                ArtistUiDiscographySection(
                    kind = ArtistUiSectionKind.ALBUMS,
                    albums = albums,
                    showPrimaryArtistSubtitle = section.kind == PluginArtistSectionKind.APPEARS_ON,
                )
            }
            ArtistFullDiscographyList(
                section = syntheticSection,
                state = discographyState.copy(
                    showPaginationControls = section.hasMore || section.isLoadingMore || !section.loadMoreError.isNullOrBlank(),
                    hasMoreAlbums = section.hasMore || !section.loadMoreError.isNullOrBlank(),
                    isLoadingMoreAlbums = section.isLoadingMore,
                    loadMoreAlbumsError = section.loadMoreError,
                ),
                metrics = metrics,
                actions = albumActions.copy(onLoadMoreAlbums = onLoadOrRetry),
                topPadding = topPadding,
                bottomPadding = bottomPadding,
                sourceKeyPrefix = sourceKeyPrefix,
                onBindListState = onBindListState,
            )
        }
    }
}

@Composable
internal fun ArtistFullSimilarArtistsList(
    artists: ImmutableList<Artist>,
    primaryInk: Color,
    secondaryInk: Color,
    artworkBorder: Color,
    metrics: ArtistLayoutMetrics,
    topPadding: Dp,
    bottomPadding: Dp,
    onOpenArtist: (Artist) -> Unit,
    hasMore: Boolean = false,
    isLoadingMore: Boolean = false,
    loadMoreError: String? = null,
    onLoadMore: (() -> Unit)? = null,
    onBindListState: (LazyListState) -> Unit = {},
) {
    val rows = remember(artists) { artists.chunked(3) }
    val isNavTransitioning = LocalIsNavTransitioning.current
    val listState = rememberLazyListState()
    SideEffect { onBindListState(listState) }
    RegisterAutomationScrollContainer(containerId = "library.artist.detail.section_all", listState = listState)
    val secondaryCircleFill = primaryInk.copy(alpha = 0.10f)
    LaunchedEffect(listState, rows.size, hasMore, isLoadingMore, loadMoreError, onLoadMore) {
        if (!hasMore || isLoadingMore || loadMoreError != null || onLoadMore == null || rows.isEmpty()) {
            return@LaunchedEffect
        }
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
            .first { lastVisible -> lastVisible >= rows.lastIndex - 2 }
        onLoadMore()
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize().testTag("artist_full_similar_artists_list"),
        state = listState,
        contentPadding = PaddingValues(
            start = metrics.horizontalPadding,
            end = metrics.horizontalPadding,
            top = topPadding,
            bottom = bottomPadding,
        ),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        itemsIndexed(
            items = rows,
            key = { index, row -> "artist_full_sim_row_${index}_${row.joinToString("_") { it.id }}" },
            contentType = { _, _ -> "artist_full_similar_row" },
        ) { _, row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                row.forEach { artist ->
                    Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.TopCenter) {
                        SimilarArtistAvatarTile(
                            artist = artist,
                            avatarSize = 92.dp,
                            isNavTransitioning = isNavTransitioning,
                            primaryInk = primaryInk,
                            artworkBorder = artworkBorder,
                            secondaryCircleFill = secondaryCircleFill,
                            onClick = { onOpenArtist(artist) },
                        )
                    }
                }
                repeat(3 - row.size) { Spacer(modifier = Modifier.weight(1f)) }
            }
        }
        if (onLoadMore != null && (isLoadingMore || hasMore || !loadMoreError.isNullOrBlank())) {
            item(key = "artist_full_sim_footer", contentType = "artist_full_sim_footer") {
                ArtistAlbumsPaginationFooter(
                    isLoadingMoreAlbums = isLoadingMore,
                    hasMoreAlbums = hasMore || !loadMoreError.isNullOrBlank(),
                    loadMoreAlbumsError = loadMoreError,
                    sortedAlbumsCount = artists.size,
                    onLoadMoreAlbums = onLoadMore,
                    primaryInk = primaryInk,
                    secondaryInk = secondaryInk,
                    secondaryCircleFill = AmTheme.colors.surfaceElevated,
                )
            }
        }
    }
}
