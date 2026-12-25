package com.amplayer.navidrome.ui.library

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.paging.compose.LazyPagingItems
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.RegisterAutomationScrollContainer
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.rememberLargeTitleCollapseState
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.weiloTrackRowPressFeedback
import com.amplayer.navidrome.core.designsystem.theme.AmHardwareShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.ui.AlbumQuickPlayMode
import com.amplayer.navidrome.ui.LibrarySubPageLargeTitle
import com.amplayer.navidrome.ui.LibrarySubPageScaffold
import com.amplayer.navidrome.ui.LibrarySubPageScrollStates
import com.amplayer.navidrome.ui.common.LocalSongActions
import com.amplayer.navidrome.ui.libraryGenreAlbumsGridItems
import com.amplayer.navidrome.ui.navigation.AlbumZoomAnchor
import com.amplayer.navidrome.ui.navigation.BindBrowseScrollAnchor
import com.amplayer.navidrome.ui.navigation.BindDockScrollMinimization
import com.amplayer.navidrome.ui.navigation.BrowseScrollAnchor
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.ui.navigation.LocalMochiCardExpandParentRoute
import com.amplayer.navidrome.ui.navigation.LocalMochiCardExpandRegistry
import com.amplayer.navidrome.ui.navigation.MochiCardExpandKey
import com.amplayer.navidrome.ui.navigation.MochiCardExpandSharedSlot
import com.amplayer.navidrome.ui.navigation.RequestDockBackdropResampleOnChange
import com.amplayer.navidrome.ui.navigation.mochiCardExpandSharedSource
import com.amplayer.navidrome.ui.navigation.mochiCardExpandSource
import com.amplayer.navidrome.ui.playlists.LocalPlaylistActions
import com.amplayer.navidrome.ui.rememberLibrarySubPageScrollStates
import kotlinx.collections.immutable.ImmutableList
import ui.feice.mochi.basic.Text

@Composable
internal fun LibraryGenreAlbumsScreen(
    selectedGenreName: String?,
    pagedGenreAlbums: LazyPagingItems<Album>,
    onBack: () -> Unit,
    onOpenAlbum: (Album) -> Unit,
    onOpenAlbumWithAnchor: ((Album, AlbumZoomAnchor) -> Unit)? = null,
    onPlayAlbumQuick: (Album, AlbumQuickPlayMode) -> Unit,
    onScrollMinimizedChanged: (Boolean) -> Unit = {},
    handleSystemBack: Boolean = true,
    scrollStates: LibrarySubPageScrollStates = rememberLibrarySubPageScrollStates(),
    gridStateOverride: LazyGridState? = null,
    scrollAnchorOverride: BrowseScrollAnchor? = null,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val isNavTransitioning = LocalIsNavTransitioning.current
    val contextMenu = LocalAmContextMenuState.current
    val playlistActions = LocalPlaylistActions.current
    val songActions = LocalSongActions.current
    val gridState = gridStateOverride ?: scrollStates.gridStateForGenre(selectedGenreName)
    val scrollAnchor = scrollAnchorOverride ?: scrollStates.genreAlbumsScrollAnchor
    val pageTitle = selectedGenreName ?: stringResource(R.string.bm_library_genre_albums_fallback)

    BindDockScrollMinimization(
        gridState = gridState,
        onScrollMinimizedChanged = onScrollMinimizedChanged,
        allowUpwardExpand = true,
    )
    RequestDockBackdropResampleOnChange(selectedGenreName)
    BindBrowseScrollAnchor(
        gridState = gridState,
        anchor = scrollAnchor,
        itemCountHint = pagedGenreAlbums?.itemCount ?: 0,
    )
    val openAlbumPreservingScroll: (Album) -> Unit = remember(onOpenAlbum, gridState, scrollAnchor) {
        { album ->
            scrollAnchor.captureBeforeNavigation(
                firstVisibleItemIndex = gridState.firstVisibleItemIndex,
                firstVisibleItemScrollOffset = gridState.firstVisibleItemScrollOffset,
            )
            onOpenAlbum(album)
        }
    }
    val openAlbumWithAnchorPreservingScroll: ((Album, AlbumZoomAnchor) -> Unit)? = remember(
        onOpenAlbumWithAnchor,
        gridState,
        scrollAnchor,
    ) {
        onOpenAlbumWithAnchor?.let { delegate ->
            { album, anchor ->
                scrollAnchor.captureBeforeNavigation(
                    firstVisibleItemIndex = gridState.firstVisibleItemIndex,
                    firstVisibleItemScrollOffset = gridState.firstVisibleItemScrollOffset,
                )
                delegate(album, anchor)
            }
        }
    }
    val collapseState = rememberLargeTitleCollapseState(gridState)
    RegisterAutomationScrollContainer(
        containerId = "library.genre.detail",
        gridState = gridState,
        scrollAnchor = scrollAnchor,
        collapseState = collapseState,
    )

    LaunchedEffect(selectedGenreName) {
        val previous = scrollStates.lastGenreName
        scrollStates.lastGenreName = selectedGenreName
        if (previous != null && previous != selectedGenreName) {
            scrollAnchor.clear()
            if (gridState.firstVisibleItemIndex > 0 || gridState.firstVisibleItemScrollOffset > 0) {
                gridState.scrollToItem(0)
            }
        }
    }

    LibrarySubPageScaffold(
        pageTitle = pageTitle,
        testTag = "library_subpage_genre_albums",
        collapseState = collapseState,
        onBack = onBack,
        handleSystemBack = handleSystemBack,
        modifier = modifier,
    ) { contentPadding ->
        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            state = gridState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = contentPadding,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(
                key = "subpage_large_title",
                span = { GridItemSpan(maxLineSpan) },
            ) {
                LibrarySubPageLargeTitle(
                    title = pageTitle,
                    collapseState = collapseState,
                )
            }
            libraryGenreAlbumsGridItems(
                colors = colors,
                pageTitle = pageTitle,
                selectedGenreName = selectedGenreName,
                pagedGenreAlbums = pagedGenreAlbums,
                isNavTransitioning = isNavTransitioning,
                contextMenu = contextMenu,
                playlistActions = playlistActions,
                onOpenAlbum = openAlbumPreservingScroll,
                onOpenAlbumWithAnchor = openAlbumWithAnchorPreservingScroll,
                onPlayAlbumQuick = onPlayAlbumQuick,
                onGoToArtists = songActions::goToArtists,
                onToggleFavoriteAlbum = songActions::toggleStarAlbum,
            )
        }
    }
}

@Composable
internal fun LibraryGenresScreen(
    genres: ImmutableList<Genre>,
    onBack: () -> Unit,
    onOpenGenre: (String) -> Unit,
    onScrollMinimizedChanged: (Boolean) -> Unit = {},
    handleSystemBack: Boolean = true,
    listState: LazyListState = rememberLazyListState(),
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val mochiCardRegistry = LocalMochiCardExpandRegistry.current
    val parentRoute = LocalMochiCardExpandParentRoute.current
    val genreRowStyle = AmTheme.typography.body

    BindDockScrollMinimization(
        listState = listState,
        onScrollMinimizedChanged = onScrollMinimizedChanged,
        allowUpwardExpand = true,
    )
    val collapseState = rememberLargeTitleCollapseState(listState)
    RegisterAutomationScrollContainer("library.genres", listState = listState, collapseState = collapseState)

    val genresTitle = stringResource(R.string.bm_library_genres_title)
    LibrarySubPageScaffold(
        pageTitle = genresTitle,
        testTag = "library_subpage_all_genres",
        collapseState = collapseState,
        onBack = onBack,
        handleSystemBack = handleSystemBack,
        modifier = modifier,
    ) { contentPadding ->
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = contentPadding,
        ) {
            item(key = "subpage_large_title") {
                LibrarySubPageLargeTitle(
                    title = genresTitle,
                    collapseState = collapseState,
                    bottomPadding = 10.dp,
                )
            }
            if (genres.isEmpty()) {
                item(key = "library_genres_empty") {
                    LibraryEmptyStatePlaceholder(
                        title = stringResource(R.string.bm_library_genres_empty_title),
                        message = stringResource(R.string.bm_library_genres_empty_message),
                        iconSpec = WeiloMochiIcons.MusicalNotes,
                        testTag = "library_genres_empty",
                    )
                }
            } else itemsIndexed(items = genres, key = { _, g -> g.name }) { index, genre ->
                val rowInteractionSource = remember { MutableInteractionSource() }
                val genreExpandKey = MochiCardExpandKey.Genre(genre.name)
                val genreSourceId = "library_genre_${genre.name}"
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                        .mochiCardExpandSource(
                            key = genreExpandKey,
                            sourceId = genreSourceId,
                            cornerRadius = 14.dp,
                            containerColor = colors.bgCanvas,
                        )
                        .clip(AmHardwareShapes.ListThumb)
                        .weiloTrackRowPressFeedback(
                            shape = AmHardwareShapes.ListThumb,
                            interactionSource = rowInteractionSource,
                        )
                        .clickable(
                            interactionSource = rowInteractionSource,
                            indication = null,
                        ) {
                            mochiCardRegistry?.selectSourceForNextTransition(
                                key = genreExpandKey,
                                parentRoute = parentRoute,
                                sourceId = genreSourceId,
                            )
                            onOpenGenre(genre.name)
                        },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Box(modifier = Modifier.weight(1f)) {
                        Text(
                            text = genre.name,
                            style = genreRowStyle,
                            color = colors.labelPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.mochiCardExpandSharedSource(
                                key = genreExpandKey,
                                sourceId = genreSourceId,
                                slot = MochiCardExpandSharedSlot.TITLE,
                            ),
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val albumsText = pluralStringResource(R.plurals.bm_albums_count_plural, genre.albumCount, genre.albumCount)
                        val songsText = pluralStringResource(R.plurals.bm_songs_count_plural, genre.songCount, genre.songCount)
                        Text(
                            text = "$albumsText · $songsText",
                            style = AmTheme.typography.caption1.tabularNumbers,
                            color = colors.labelSecondary,
                        )
                        Image(
                            painter = rememberVectorPainter(AmIcons.ChevronRight),
                            contentDescription = null,
                            colorFilter = ColorFilter.tint(colors.labelTertiary),
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
                if (index < genres.lastIndex) {
                    AmHairlineDivider()
                }
            }
        }
    }
}
