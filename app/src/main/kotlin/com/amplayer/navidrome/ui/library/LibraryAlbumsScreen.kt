package com.amplayer.navidrome.ui.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.AppUiAutomationAlbumZoomOpener
import com.amplayer.navidrome.automation.ui.RegisterAutomationScrollContainer
import com.amplayer.navidrome.automation.ui.RegisterLibraryAlbumsGridIndexResolver
import com.amplayer.navidrome.ui.local.LocalFolderBrowserLogic
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.core.designsystem.components.rememberAmHaptics
import com.amplayer.navidrome.core.designsystem.components.rememberLargeTitleCollapseState
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.theme.AmArtworkRadii
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.LibraryAlbumSortOrder
import com.amplayer.navidrome.core.model.LibraryTechFilter
import com.amplayer.navidrome.core.model.LocalTechFacets
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.data.LibraryAlbumViewMode
import com.amplayer.navidrome.ui.AlbumQuickPlayMode
import com.amplayer.navidrome.ui.DetailCornerMenuPillButton
import com.amplayer.navidrome.ui.LIBRARY_ALBUM_SORT_ANCHOR_ID
import com.amplayer.navidrome.ui.LibraryAlbumSortPill
import com.amplayer.navidrome.ui.LibraryGridAlbumCard
import com.amplayer.navidrome.ui.LibrarySubPageLargeTitle
import com.amplayer.navidrome.ui.LibrarySubPageScaffold
import com.amplayer.navidrome.ui.LibrarySubPageScrollStates
import com.amplayer.navidrome.ui.resolveDetailCornerGlassSpec
import com.amplayer.navidrome.ui.buildLibraryAlbumLetterIndexMap
import com.amplayer.navidrome.ui.buildLibraryAlbumSortMenuActions
import com.amplayer.navidrome.ui.common.LocalSongActions
import com.amplayer.navidrome.ui.common.rateSongCallbackFor
import com.amplayer.navidrome.ui.common.pillLabelRes
import com.amplayer.navidrome.ui.common.toPreviewCard
import com.amplayer.navidrome.ui.formatLibraryGridAlbumSubtitle
import com.amplayer.navidrome.ui.libraryAllAlbumsGridItems
import com.amplayer.navidrome.ui.navigation.AlbumZoomAnchor
import com.amplayer.navidrome.ui.navigation.BindBrowseScrollAnchor
import com.amplayer.navidrome.ui.navigation.BindDockScrollMinimization
import com.amplayer.navidrome.ui.navigation.BrowseScrollAnchor
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.ui.navigation.RequestDockBackdropResampleOnChange
import com.amplayer.navidrome.ui.playlists.LocalPlaylistActions
import com.amplayer.navidrome.ui.plugin.PluginAuthTab
import com.amplayer.navidrome.ui.plugin.PluginErrorBanner
import com.amplayer.navidrome.ui.plugin.PluginLibrarySignInCard
import com.amplayer.navidrome.ui.plugin.PluginLibraryState
import com.amplayer.navidrome.ui.rememberLibrarySubPageScrollStates
import com.amplayer.navidrome.ui.resolveClosestIndex
import com.amplayer.navidrome.ui.resolveLibraryAlbumSortPillFromMenuAction
import com.amplayer.navidrome.ui.resolveLibraryAlbumViewModeFromMenuAction
import com.amplayer.navidrome.ui.showAlbumMenu
import com.amplayer.navidrome.ui.showSongMenu
import com.amplayer.navidrome.ui.toLibraryAlbumSortOrder
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import ui.feice.mochi.basic.MochiEmptyState
import ui.feice.mochi.basic.Text

@Composable
internal fun LibraryAlbumsScreen(
    activeServer: ServerConfig?,
    pagedAlbums: LazyPagingItems<Album>?,
    selectedAlbumSortOrder: LibraryAlbumSortOrder,
    onSelectAlbumSortOrder: (LibraryAlbumSortOrder) -> Unit,
    albumViewMode: LibraryAlbumViewMode,
    onSelectAlbumViewMode: ((LibraryAlbumViewMode) -> Unit)?,
    onBack: () -> Unit,
    onOpenAlbum: (Album) -> Unit,
    onOpenAlbumWithAnchor: ((Album, AlbumZoomAnchor) -> Unit)? = null,
    onPlayAlbumQuick: (Album, AlbumQuickPlayMode) -> Unit,
    currentPlayingSongId: String? = null,
    isPlaying: Boolean = false,
    localTechFilter: LibraryTechFilter = LibraryTechFilter(),
    localTechFacets: LocalTechFacets = LocalTechFacets(),
    filteredLocalSongs: ImmutableList<Song> = persistentListOf(),
    onUpdateLocalTechFilter: (LibraryTechFilter) -> Unit = {},
    onPlayLocalSongsAtIndex: (List<Song>, Int) -> Unit = { _, _ -> },
    onScrollMinimizedChanged: (Boolean) -> Unit = {},
    handleSystemBack: Boolean = true,
    scrollStates: LibrarySubPageScrollStates = rememberLibrarySubPageScrollStates(),
    gridStateOverride: LazyGridState? = null,
    scrollAnchorOverride: BrowseScrollAnchor? = null,
    pluginLibrary: PluginLibraryState? = null,
    onOpenPluginAuth: (() -> Unit)? = null,
    onOpenPluginAuthWithTab: ((PluginAuthTab?) -> Unit)? = onOpenPluginAuth?.let { fn -> { _ -> fn() } },
    onRetryPluginAlbums: (() -> Unit)? = null,
    onLoadMorePluginAlbums: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val isNavTransitioning = LocalIsNavTransitioning.current
    val contextMenu = LocalAmContextMenuState.current
    val playlistActions = LocalPlaylistActions.current
    val songActions = LocalSongActions.current
    val appMenuBackdrop = LocalLiquidBackdrop.current
    val haptics = rememberAmHaptics()
    val scope = rememberCoroutineScope()
    val isPluginSource = activeServer?.isPlugin == true
    val scopedPluginLibrary = if (isPluginSource && pluginLibrary?.serverId == activeServer?.id) {
        pluginLibrary
    } else {
        null
    }
    val usePluginSavedAlbums = isPluginSource && scopedPluginLibrary?.capabilities?.supportsFullCatalogSync != true

    val gridState = gridStateOverride ?: scrollStates.albumsGridState
    val scrollAnchor = scrollAnchorOverride ?: scrollStates.albumsScrollAnchor
    BindDockScrollMinimization(gridState = gridState, onScrollMinimizedChanged = onScrollMinimizedChanged, allowUpwardExpand = true)
    RequestDockBackdropResampleOnChange(selectedAlbumSortOrder, albumViewMode, localTechFilter)
    val albumItemCountHint = if (usePluginSavedAlbums) scopedPluginLibrary?.savedAlbums?.size ?: 0 else pagedAlbums?.itemCount ?: 0
    BindBrowseScrollAnchor(gridState = gridState, anchor = scrollAnchor, itemCountHint = albumItemCountHint)
    val openAlbumPreservingScroll: (Album) -> Unit = remember(onOpenAlbum, gridState, scrollAnchor) {
        { album ->
            scrollAnchor.captureBeforeNavigation(gridState.firstVisibleItemIndex, gridState.firstVisibleItemScrollOffset)
            onOpenAlbum(album)
        }
    }
    val openAlbumWithAnchorPreservingScroll: ((Album, AlbumZoomAnchor) -> Unit)? = remember(onOpenAlbumWithAnchor, gridState, scrollAnchor) {
        onOpenAlbumWithAnchor?.let { delegate ->
            { album, anchor ->
                scrollAnchor.captureBeforeNavigation(gridState.firstVisibleItemIndex, gridState.firstVisibleItemScrollOffset)
                delegate(album, anchor)
            }
        }
    }
    val collapseState = rememberLargeTitleCollapseState(gridState)
    RegisterAutomationScrollContainer("library.albums", gridState = gridState, scrollAnchor = scrollAnchor, collapseState = collapseState)
    RegisterLibraryAlbumsGridIndexResolver(
        gridState = gridState,
        resolver = { albumId ->
            AppUiAutomationAlbumZoomOpener.resolveLibraryAlbumGridItemIndex(
                albumId = albumId, usePluginSavedAlbums = usePluginSavedAlbums,
                pluginSavedAlbums = scopedPluginLibrary?.savedAlbums.orEmpty(),
                pagedAlbumSnapshot = pagedAlbums?.itemSnapshotList,
                isLocalServer = activeServer?.isLocalFolder == true,
                isLocalTechFilterActive = LocalFolderBrowserLogic.isFilterActive(localTechFilter),
            )
        },
        isLoadingMore = {
            if (usePluginSavedAlbums) scopedPluginLibrary?.isLoadingAlbums == true
            else pagedAlbums?.loadState?.let { it.append is LoadState.Loading || it.refresh is LoadState.Loading } == true
        },
    )

    LaunchedEffect(
        gridState, usePluginSavedAlbums, scopedPluginLibrary?.isLoggedIn,
        scopedPluginLibrary?.savedAlbums?.size, scopedPluginLibrary?.albumsEnd, scopedPluginLibrary?.isLoadingAlbums,
    ) {
        if (!usePluginSavedAlbums || scopedPluginLibrary == null) return@LaunchedEffect
        if (!scopedPluginLibrary.isLoggedIn || scopedPluginLibrary.albumsEnd || scopedPluginLibrary.isLoadingAlbums) return@LaunchedEffect
        snapshotFlow {
            val info = gridState.layoutInfo
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            lastVisible to info.totalItemsCount
        }.distinctUntilChanged().collect { (lastVisible, total) ->
            if (total > 0 && lastVisible >= total - 4) {
                onLoadMorePluginAlbums()
            }
        }
    }

    LaunchedEffect(selectedAlbumSortOrder) {
        val previous = scrollStates.lastAlbumSortOrder
        scrollStates.lastAlbumSortOrder = selectedAlbumSortOrder
        if (previous != null && previous != selectedAlbumSortOrder) {
            scrollAnchor.clear()
            if (gridState.firstVisibleItemIndex > 0 || gridState.firstVisibleItemScrollOffset > 0) {
                gridState.scrollToItem(0)
            }
        }
    }

    val albumSnapshot = pagedAlbums?.itemSnapshotList
    val albumCount = pagedAlbums?.itemCount ?: 0
    val albumLetterIndexMap = remember(albumSnapshot, selectedAlbumSortOrder) {
        if (albumSnapshot == null) {
            persistentMapOf()
        } else {
            buildLibraryAlbumLetterIndexMap(
                useLocalReleaseYearFallback = false,
                fallbackReleaseYearAlbums = emptyList(),
                albumSnapshot = albumSnapshot,
            )
        }
    }
    val showAzBar = !usePluginSavedAlbums && selectedAlbumSortOrder == LibraryAlbumSortOrder.ALPHABETICAL_BY_NAME
    val menuCheckmarkIcon = WeiloMochiIcons.checkmark()
    val openAlbumSortMenu: (Float, Rect) -> Unit = { anchorY, bounds ->
        haptics.tick()
        contextMenu?.show(
            header = null,
            actions = buildLibraryAlbumSortMenuActions(
                effectiveAlbumSortOrder = selectedAlbumSortOrder,
                activeTint = colors.brandPrimary,
                albumViewMode = albumViewMode,
                includeViewModeToggle = onSelectAlbumViewMode != null,
                selectedIcon = menuCheckmarkIcon,
            ),
            anchorYFraction = anchorY,
            anchorBoundsInRoot = bounds,
            anchorId = LIBRARY_ALBUM_SORT_ANCHOR_ID,
            isDarkSurface = colors.isDark,
            ambientPalette = null,
            backdrop = appMenuBackdrop,
            onAction = { action ->
                val selectedMode = resolveLibraryAlbumViewModeFromMenuAction(action.id)
                if (selectedMode != null) {
                    onSelectAlbumViewMode?.invoke(selectedMode)
                    return@show
                }
                when (val pill = resolveLibraryAlbumSortPillFromMenuAction(action.id)) {
                    LibraryAlbumSortPill.ReleaseYear -> {
                        onSelectAlbumSortOrder(selectedAlbumSortOrder.toggledReleaseYearOrder())
                    }
                    is LibraryAlbumSortPill.ServerList -> {
                        onSelectAlbumSortOrder(pill.sortOrder)
                    }
                    null -> Unit
                }
            },
        )
    }

    val albumsTitle = stringResource(R.string.bm_library_albums_title)
    LibrarySubPageScaffold(
        pageTitle = albumsTitle,
        testTag = "library_subpage_all_albums",
        collapseState = collapseState,
        onBack = onBack,
        handleSystemBack = handleSystemBack,
        showAzBar = showAzBar,
        onSelectAzLetter = { letter ->
            val targetIdx = resolveClosestIndex(albumLetterIndexMap, letter)
            if (targetIdx != null) {
                scrollAnchor.clear()
                scope.launch { gridState.scrollToItem(targetIdx) }
            }
        },
        trailingTopBarAction = if (usePluginSavedAlbums) {
            null
        } else {
            { topBarBackdrop, canSampleBackdrop ->
                val activeSortLabel = stringResource(selectedAlbumSortOrder.pillLabelRes(selected = true))
                val cornerGlassSpec = remember(colors.isDark) {
                    resolveDetailCornerGlassSpec(isLightSurface = !colors.isDark)
                }
                DetailCornerMenuPillButton(
                    spec = cornerGlassSpec,
                    backdrop = topBarBackdrop,
                    anchorId = LIBRARY_ALBUM_SORT_ANCHOR_ID,
                    contentDescription = stringResource(R.string.bm_library_sort_a11y, activeSortLabel),
                    testTag = "library_albums_sort_button",
                    onOpenMenu = openAlbumSortMenu,
                    canSampleBackdrop = canSampleBackdrop,
                    modifier = Modifier.align(Alignment.CenterEnd),
                ) {
                    Text(
                        text = stringResource(R.string.bm_library_sort_pill, activeSortLabel),
                        style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.brandPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        },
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
                    title = albumsTitle,
                    collapseState = collapseState,
                )
            }
            if (usePluginSavedAlbums) {
                val savedAlbums = scopedPluginLibrary?.savedAlbums ?: persistentListOf()
                when {
                    scopedPluginLibrary?.showSignInPrompt == true && onOpenPluginAuth != null -> {
                        item(
                            key = "plugin_albums_signin",
                            span = { GridItemSpan(maxLineSpan) },
                        ) {
                            PluginLibrarySignInCard(
                                onSignIn = onOpenPluginAuth,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                    }

                    scopedPluginLibrary?.isLoadingAlbums == true && savedAlbums.isEmpty() -> {
                        item(
                            key = "plugin_albums_loading",
                            span = { GridItemSpan(maxLineSpan) },
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 48.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                WeiloMochiActivityIndicator(
                                    size = 24.dp,
                                    color = colors.brandPrimary,
                                )
                            }
                        }
                    }

                    scopedPluginLibrary?.savedAlbumsError != null && savedAlbums.isEmpty() -> {
                        item(
                            key = "plugin_albums_error",
                            span = { GridItemSpan(maxLineSpan) },
                        ) {
                            PluginErrorBanner(
                                message = scopedPluginLibrary.savedAlbumsError,
                                remediation = scopedPluginLibrary.savedAlbumsRemediation,
                                onRetry = onRetryPluginAlbums,
                                onOpenPluginAuth = onOpenPluginAuthWithTab,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                    }

                    savedAlbums.isEmpty() -> {
                        item(
                            key = "plugin_albums_empty",
                            span = { GridItemSpan(maxLineSpan) },
                        ) {
                            MochiEmptyState(
                                title = stringResource(R.string.plugin_library_empty_title),
                                message = stringResource(R.string.plugin_library_empty_body),
                                icon = {
                                    WeiloMochiIcon(
                                        spec = WeiloMochiIcons.Star,
                                        selected = false,
                                        size = 40.dp,
                                    )
                                },
                                modifier = Modifier.padding(top = 24.dp),
                            )
                        }
                    }

                    else -> {
                        gridItems(
                            items = savedAlbums,
                            key = { album -> "plugin_al_${album.id}" },
                            contentType = { "plugin_album_card" },
                        ) { album ->
                            val sourceKey = "library_plugin_albums_${album.id}"
                            LibraryGridAlbumCard(
                                album = album,
                                sourceKey = sourceKey,
                                onOpenAlbum = openAlbumPreservingScroll,
                                onOpenAlbumWithAnchor = openAlbumWithAnchorPreservingScroll,
                                deferColdLoad = isNavTransitioning,
                                onLongPress = { triggerBounds, openDetail, openFromPreview ->
                                    contextMenu?.showAlbumMenu(
                                        album = album,
                                        anchorYFraction = triggerBounds.anchorY, anchorBoundsInRoot = triggerBounds.restingAnchorBounds,
                                        anchorId = sourceKey,
                                        isDarkSurface = colors.isDark,
                                        backdrop = appMenuBackdrop,
                                        accentColor = colors.brandPrimary,
                                        previewCard = triggerBounds.toPreviewCard(
                                            title = album.title,
                                            subtitle = formatLibraryGridAlbumSubtitle(album),
                                            coverRequest = SubsonicCoverRequest.from(album, CoverArtTier.GRID_400),
                                            sourceCornerRadiusDp = AmArtworkRadii.GridCardDp,
                                            onPreviewClick = openFromPreview,
                                        ),
                                        onAddToPlaylist = playlistActions::addAlbum,
                                        onPlayNext = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_NEXT) },
                                        onPlayLater = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_LATER) },
                                        onOpenDetail = openDetail,
                                        onToggleFavorite = songActions::toggleStarAlbum,
                                        onGoToArtists = songActions::goToArtists,
                                    )
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        if (scopedPluginLibrary?.isLoadingAlbums == true) {
                            item(
                                key = "plugin_albums_append_loading",
                                span = { GridItemSpan(maxLineSpan) },
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 16.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    WeiloMochiActivityIndicator(
                                        size = 20.dp,
                                        color = colors.brandPrimary,
                                    )
                                }
                            }
                        }
                    }
                }
            } else if (pagedAlbums != null) {
                libraryAllAlbumsGridItems(
                    colors = colors,
                    effectiveAlbumSortOrder = selectedAlbumSortOrder,
                    usesExternalAlbumSort = true,
                    useLocalReleaseYearFallback = false,
                    albumCount = albumCount,
                    pagedAlbums = pagedAlbums,
                    fallbackReleaseYearAlbums = emptyList(),
                    scrollStates = scrollStates,
                    isNavTransitioning = isNavTransitioning,
                    contextMenu = contextMenu,
                    playlistActions = playlistActions,
                    onSelectAlbumListType = { onSelectAlbumSortOrder(it.toLibraryAlbumSortOrder()) },
                    onSelectAlbumSortOrder = onSelectAlbumSortOrder,
                    onOpenAlbum = openAlbumPreservingScroll,
                    onOpenAlbumWithAnchor = openAlbumWithAnchorPreservingScroll,
                    onPlayAlbumQuick = onPlayAlbumQuick,
                    onGoToArtists = songActions::goToArtists,
                    onToggleFavoriteAlbum = songActions::toggleStarAlbum,
                    isLocalServer = activeServer?.isLocalFolder == true,
                    localTechFilter = localTechFilter,
                    localTechFacets = localTechFacets,
                    filteredLocalSongs = filteredLocalSongs,
                    currentPlayingSongId = currentPlayingSongId,
                    isPlaying = isPlaying,
                    onUpdateLocalTechFilter = onUpdateLocalTechFilter,
                    onPlayLocalFilteredSong = onPlayLocalSongsAtIndex,
                    onOpenSongContextMenu = { song, anchorY, anchorBounds ->
                        contextMenu?.showSongMenu(
                            song = song,
                            anchorYFraction = anchorY,
                            anchorBoundsInRoot = anchorBounds,
                            onPlaySingleSongOnly = songActions::playSingleSongOnly,
                            onPlayNext = songActions::playNext,
                            onPlayLater = songActions::playLater,
                            showQueueActions = true,
                            onToggleStar = songActions::toggleStar,
                            onAddToPlaylist = { playlistActions.add(listOf(it)) },
                            onGoToAlbum = songActions::goToAlbum,
                            onGoToArtists = songActions::goToArtists,
                            onShowMediaInfo = songActions::showMediaInfo,
                            onRateSong = songActions.rateSongCallbackFor(song),
                        )
                    },
                    albumViewMode = albumViewMode,
                )
            }
        }
    }
}
