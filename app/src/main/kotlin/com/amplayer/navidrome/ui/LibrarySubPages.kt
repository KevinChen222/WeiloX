package com.amplayer.navidrome.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.paging.compose.LazyPagingItems
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.contextmenu.AmContextMenuAlbumPreview
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.core.contextmenu.amContextMenuAnchorTrigger
import com.amplayer.navidrome.core.database.isDevicePlaylist
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.AmNowPlayingEqualizerBars
import com.amplayer.navidrome.core.designsystem.components.AmTopChromeMetrics
import com.amplayer.navidrome.core.designsystem.components.rememberAmHaptics
import com.amplayer.navidrome.core.designsystem.components.rememberLargeTitleCollapseState
import com.amplayer.navidrome.core.designsystem.cover.AmCoverArtwork
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiChip
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiChipGroup
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiConfirmationDialog
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDialog
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDialogTextField
import com.amplayer.navidrome.core.designsystem.mochi.PreviewChromeOccluderZone
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.previewChromeCapsuleOccluder
import com.amplayer.navidrome.core.designsystem.mochi.rememberWeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSegmentedControl
import com.amplayer.navidrome.core.designsystem.mochi.weiloDialogAction
import com.amplayer.navidrome.core.designsystem.mochi.weiloMochiButtonColors
import com.amplayer.navidrome.core.designsystem.mochi.weiloTrackRowPressFeedback
import com.amplayer.navidrome.core.designsystem.theme.AmArtworkRadii
import com.amplayer.navidrome.core.designsystem.theme.AmHardwareShapes
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassButton
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassCircleButton
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassStyle
import com.amplayer.navidrome.core.liquidglass.components.liquidGlassSurface
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.LibraryAlbumSortOrder
import com.amplayer.navidrome.core.model.LibraryTechFilter
import com.amplayer.navidrome.core.model.LocalDirectoryListing
import com.amplayer.navidrome.core.model.LocalDirectorySortOrder
import com.amplayer.navidrome.core.model.LocalTechFacets
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.PluginLibrarySectionSpec
import com.amplayer.navidrome.data.LibraryAlbumViewMode
import com.amplayer.navidrome.local.LocalFolderManifestCodec
import com.amplayer.navidrome.local.LocalFolderStats
import com.amplayer.navidrome.ui.common.AmTrackMoreButton
import com.amplayer.navidrome.ui.common.ArtistAvatarArtwork
import com.amplayer.navidrome.ui.common.LocalCustomArtworkController
import com.amplayer.navidrome.ui.common.LocalCustomArtworkState
import com.amplayer.navidrome.ui.common.LocalSongActions
import com.amplayer.navidrome.ui.common.PlaylistCoverArtwork
import com.amplayer.navidrome.ui.common.PluginAndPodcastIcons
import com.amplayer.navidrome.ui.plugin.PluginAuthTab
import com.amplayer.navidrome.ui.plugin.PluginCustomLibrarySectionState
import com.amplayer.navidrome.ui.plugin.PodcastGridCard
import com.amplayer.navidrome.ui.plugin.pluginCustomLibrarySectionGridItems
import com.amplayer.navidrome.ui.common.PlaylistCustomCoverPolicy
import com.amplayer.navidrome.ui.common.rememberCustomImagePicker
import com.amplayer.navidrome.ui.common.rememberWritablePlaylistIds
import com.amplayer.navidrome.ui.local.LocalFolderNavLocation
import com.amplayer.navidrome.ui.local.localFolderBrowserItems
import com.amplayer.navidrome.ui.navigation.AlbumTileBoundsRef
import com.amplayer.navidrome.ui.navigation.AlbumZoomAnchor
import com.amplayer.navidrome.ui.navigation.BindDockScrollMinimization
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.ui.navigation.albumZoomSourceArtwork
import com.amplayer.navidrome.ui.playlists.LocalPlaylistActions
import com.amplayer.navidrome.ui.playlists.storageLabel
import com.amplayer.navidrome.ui.plugin.PluginLibrarySignInCard
import com.amplayer.navidrome.ui.plugin.PluginLibraryState
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.basic.MochiEmptyState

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
    pluginLibrary: PluginLibraryState? = null,
    onOpenPluginAuth: (() -> Unit)? = null,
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

    val gridState = scrollStates.albumsGridState
    BindDockScrollMinimization(
        gridState = gridState,
        onScrollMinimizedChanged = onScrollMinimizedChanged,
        allowUpwardExpand = true,
    )
    val collapseState = rememberLargeTitleCollapseState(gridState)

    LaunchedEffect(
        gridState,
        isPluginSource,
        scopedPluginLibrary?.isLoggedIn,
        scopedPluginLibrary?.savedAlbums?.size,
        scopedPluginLibrary?.albumsEnd,
        scopedPluginLibrary?.isLoadingAlbums,
    ) {
        if (!isPluginSource || scopedPluginLibrary == null) return@LaunchedEffect
        if (!scopedPluginLibrary.isLoggedIn || scopedPluginLibrary.albumsEnd || scopedPluginLibrary.isLoadingAlbums) {
            return@LaunchedEffect
        }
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
        if (previous != null && previous != selectedAlbumSortOrder &&
            (gridState.firstVisibleItemIndex > 0 || gridState.firstVisibleItemScrollOffset > 0)
        ) {
            gridState.scrollToItem(0)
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
    val showAzBar = !isPluginSource && selectedAlbumSortOrder == LibraryAlbumSortOrder.ALPHABETICAL_BY_NAME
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

    LibrarySubPageScaffold(
        pageTitle = "专辑",
        testTag = "library_subpage_all_albums",
        collapseState = collapseState,
        onBack = onBack,
        handleSystemBack = handleSystemBack,
        showAzBar = showAzBar,
        onSelectAzLetter = { letter ->
            val targetIdx = resolveClosestIndex(albumLetterIndexMap, letter)
            if (targetIdx != null) {
                scope.launch { gridState.scrollToItem(targetIdx) }
            }
        },
        trailingTopBarAction = if (isPluginSource) {
            null
        } else {
            { topBarBackdrop, canSampleBackdrop ->
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .height(36.dp)
                        .previewChromeCapsuleOccluder(zone = PreviewChromeOccluderZone.TOP_CAPSULE)
                        .testTag("library_albums_sort_button")
                        .liquidGlassSurface(
                            shape = AmShapes.Pill,
                            backdrop = topBarBackdrop,
                            canSampleBackdrop = canSampleBackdrop,
                        )
                        .amContextMenuAnchorTrigger(
                            onTap = null,
                            isInScrollableContainer = false,
                            bloomShape = AmShapes.Pill,
                            anchorId = LIBRARY_ALBUM_SORT_ANCHOR_ID,
                            onOpenMenuLabel = "排序：${selectedAlbumSortOrder.pillLabel(selected = true)}",
                            onOpenMenu = openAlbumSortMenu,
                        )
                        .padding(horizontal = 13.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "排序 · ${selectedAlbumSortOrder.pillLabel(selected = true)}",
                        style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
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
                    title = "专辑",
                    collapseState = collapseState,
                )
            }
            if (isPluginSource) {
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
                            LibraryGridAlbumCard(
                                album = album,
                                sourceKey = "library_plugin_albums_${album.id}",
                                onOpenAlbum = onOpenAlbum,
                                onOpenAlbumWithAnchor = onOpenAlbumWithAnchor,
                                deferColdLoad = isNavTransitioning,
                                onLongPress = { anchorY, anchorBounds, artworkBounds, openDetail, openFromPreview ->
                                    contextMenu?.showAlbumMenu(
                                        album = album,
                                        anchorYFraction = anchorY,
                                        anchorBoundsInRoot = anchorBounds,
                                        isDarkSurface = colors.isDark,
                                        backdrop = appMenuBackdrop,
                                        accentColor = colors.brandPrimary,
                                        previewCard = AmContextMenuAlbumPreview(
                                            title = album.title,
                                            subtitle = formatLibraryGridAlbumSubtitle(album),
                                            coverRequest = SubsonicCoverRequest.from(album, CoverArtTier.GRID_400),
                                            sourceArtworkBoundsInRoot = artworkBounds,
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
                    onOpenAlbum = onOpenAlbum,
                    onOpenAlbumWithAnchor = onOpenAlbumWithAnchor,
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
                        )
                    },
                    albumViewMode = albumViewMode,
                )
            }
        }
    }
}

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
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val isNavTransitioning = LocalIsNavTransitioning.current
    val contextMenu = LocalAmContextMenuState.current
    val playlistActions = LocalPlaylistActions.current
    val songActions = LocalSongActions.current
    val gridState = scrollStates.genreAlbumsGridState
    val pageTitle = selectedGenreName ?: "流派专辑"

    BindDockScrollMinimization(
        gridState = gridState,
        onScrollMinimizedChanged = onScrollMinimizedChanged,
        allowUpwardExpand = true,
    )
    val collapseState = rememberLargeTitleCollapseState(gridState)

    LaunchedEffect(selectedGenreName) {
        val previous = scrollStates.lastGenreName
        scrollStates.lastGenreName = selectedGenreName
        if (previous != null && previous != selectedGenreName &&
            (gridState.firstVisibleItemIndex > 0 || gridState.firstVisibleItemScrollOffset > 0)
        ) {
            gridState.scrollToItem(0)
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
                onOpenAlbum = onOpenAlbum,
                onOpenAlbumWithAnchor = onOpenAlbumWithAnchor,
                onPlayAlbumQuick = onPlayAlbumQuick,
                onGoToArtists = songActions::goToArtists,
                onToggleFavoriteAlbum = songActions::toggleStarAlbum,
            )
        }
    }
}

@Composable
internal fun LibraryArtistsScreen(
    artists: ImmutableList<Artist>,
    sortedArtists: ImmutableList<Artist> = artists,
    artistLetterIndexMap: ImmutableMap<Char, Int> = persistentMapOf(),
    onBack: () -> Unit,
    onOpenArtist: (Artist) -> Unit,
    onScrollMinimizedChanged: (Boolean) -> Unit = {},
    handleSystemBack: Boolean = true,
    listState: LazyListState = rememberLazyListState(),
    isPluginSource: Boolean = false,
    showPluginSignInPrompt: Boolean = false,
    isLoadingPluginArtists: Boolean = false,
    hasMorePluginArtists: Boolean = false,
    canUnfollowPluginArtist: Boolean = false,
    onOpenPluginAuth: (() -> Unit)? = null,
    onLoadMorePluginArtists: () -> Unit = {},
    onToggleFavoriteArtist: ((Artist) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val isNavTransitioning = LocalIsNavTransitioning.current
    val contextMenu = LocalAmContextMenuState.current
    val appMenuBackdrop = LocalLiquidBackdrop.current
    val scope = rememberCoroutineScope()
    val openArtistLabel = stringResource(R.string.favorites_action_open_artist)
    val unstarLabel = stringResource(R.string.favorites_action_unstar)
    val starLabel = stringResource(R.string.favorites_action_star)

    BindDockScrollMinimization(
        listState = listState,
        onScrollMinimizedChanged = onScrollMinimizedChanged,
        allowUpwardExpand = true,
    )
    val collapseState = rememberLargeTitleCollapseState(listState)

    LaunchedEffect(listState, isPluginSource, hasMorePluginArtists, isLoadingPluginArtists, artists.size) {
        if (!isPluginSource || !hasMorePluginArtists || isLoadingPluginArtists) return@LaunchedEffect
        snapshotFlow {
            val info = listState.layoutInfo
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            lastVisible to info.totalItemsCount
        }.distinctUntilChanged().collect { (lastVisible, total) ->
            if (total > 0 && lastVisible >= total - 8) {
                onLoadMorePluginArtists()
            }
        }
    }

    val resolvedArtists = remember(sortedArtists, artists, artistLetterIndexMap) {
        if (artistLetterIndexMap.isNotEmpty() || artists.isEmpty()) {
            sortedArtists
        } else {
            artists.sortedBy { it.name.lowercase() }
        }
    }
    val resolvedLetterMap = remember(artistLetterIndexMap, resolvedArtists) {
        if (artistLetterIndexMap.isNotEmpty() || resolvedArtists.isEmpty()) {
            artistLetterIndexMap
        } else {
            buildLetterIndexMap(resolvedArtists.map { it.name }, headerOffset = 0)
        }
    }

    LibrarySubPageScaffold(
        pageTitle = "艺人",
        testTag = "library_subpage_all_artists",
        collapseState = collapseState,
        onBack = onBack,
        handleSystemBack = handleSystemBack,
        showAzBar = !isPluginSource || resolvedArtists.isNotEmpty(),
        onSelectAzLetter = { letter ->
            val targetIdx = resolveClosestIndex(resolvedLetterMap, letter)
            if (targetIdx != null) {
                scope.launch { listState.scrollToItem(targetIdx + 1) }
            }
        },
        modifier = modifier,
    ) { contentPadding ->
        val artistNameStyle = AmTheme.typography.body.copy(color = colors.labelPrimary)
        val artistCountStyle = AmTheme.typography.caption1.tabularNumbers.copy(color = colors.labelSecondary)
        val monogramStyle = AmTheme.typography.headline.copy(color = colors.brandText)

        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = contentPadding,
        ) {
            item(key = "subpage_large_title") {
                LibrarySubPageLargeTitle(
                    title = "艺人",
                    collapseState = collapseState,
                    bottomPadding = 10.dp,
                )
            }
            when {
                isPluginSource && showPluginSignInPrompt && onOpenPluginAuth != null -> {
                    item(key = "plugin_artists_signin") {
                        PluginLibrarySignInCard(
                            onSignIn = onOpenPluginAuth,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                }

                isPluginSource && isLoadingPluginArtists && resolvedArtists.isEmpty() -> {
                    item(key = "plugin_artists_loading") {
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

                isPluginSource && resolvedArtists.isEmpty() -> {
                    item(key = "plugin_artists_empty") {
                        MochiEmptyState(
                            title = stringResource(R.string.plugin_library_empty_title),
                            message = stringResource(R.string.plugin_library_empty_body),
                            icon = {
                                WeiloMochiIcon(
                                    spec = WeiloMochiIcons.People,
                                    selected = false,
                                    size = 40.dp,
                                )
                            },
                            modifier = Modifier.padding(top = 24.dp),
                        )
                    }
                }

                else -> {
                    itemsIndexed(
                        items = resolvedArtists,
                        key = { _, a -> a.id },
                        contentType = { _, _ -> "artist_row" },
                    ) { index, artist ->
                        val rowInteractionSource = remember { MutableInteractionSource() }
                        val rowActionModifier = if (
                            isPluginSource && canUnfollowPluginArtist && onToggleFavoriteArtist != null
                        ) {
                            Modifier.amContextMenuAnchorTrigger(
                                onTap = { onOpenArtist(artist) },
                                onOpenMenu = { anchorY, anchorBounds ->
                                    contextMenu?.showFavoriteArtistMenu(
                                        artist = artist,
                                        activeTint = colors.brandPrimary,
                                        anchorYFraction = anchorY,
                                        anchorBoundsInRoot = anchorBounds,
                                        isDarkSurface = colors.isDark,
                                        backdrop = appMenuBackdrop,
                                        openLabel = openArtistLabel,
                                        unstarLabel = unstarLabel,
                                        starLabel = starLabel,
                                        onOpenArtist = onOpenArtist,
                                        onToggleFavorite = onToggleFavoriteArtist,
                                    )
                                },
                            )
                        } else {
                            Modifier.clickable(
                                interactionSource = rowInteractionSource,
                                indication = null,
                            ) { onOpenArtist(artist) }
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("artist_row_${artist.id}")
                                .clip(AmHardwareShapes.ListThumb)
                                .weiloTrackRowPressFeedback(
                                    shape = AmHardwareShapes.ListThumb,
                                    interactionSource = rowInteractionSource,
                                )
                                .then(rowActionModifier)
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            ArtistAvatarArtwork(
                                artist = artist,
                                tier = CoverArtTier.THUMBNAIL_240,
                                contentDescription = artist.name,
                                shape = CircleShape,
                                deferColdLoad = isNavTransitioning,
                                modifier = Modifier.size(46.dp),
                                placeholderContent = {
                                    BasicText(
                                        text = artist.name.take(1).uppercase(),
                                        style = monogramStyle,
                                    )
                                },
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                BasicText(
                                    text = artist.name,
                                    style = artistNameStyle,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (!isPluginSource || artist.albumCount > 0) {
                                    BasicText(
                                        text = "${artist.albumCount} 张专辑",
                                        style = artistCountStyle,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                        if (index < resolvedArtists.lastIndex) {
                            AmHairlineDivider(startIndent = 58.dp)
                        }
                    }
                    if (isPluginSource && isLoadingPluginArtists) {
                        item(key = "plugin_artists_append_loading") {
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
        }
    }
}

@Composable
internal fun LibraryPlaylistsScreen(
    activeServer: ServerConfig?,
    playlists: ImmutableList<Playlist>,
    onBack: () -> Unit,
    onOpenPlaylist: (Playlist) -> Unit,
    onPlayPlaylistQuick: (Playlist, Boolean) -> Unit,
    onPlayPlaylistNext: ((Playlist) -> Unit)? = null,
    onPlayPlaylistLater: ((Playlist) -> Unit)? = null,
    onScrollMinimizedChanged: (Boolean) -> Unit = {},
    handleSystemBack: Boolean = true,
    listState: LazyListState = rememberLazyListState(),
    pluginLibrary: PluginLibraryState? = null,
    onOpenPluginAuth: (() -> Unit)? = null,
    onLoadMorePluginPlaylists: () -> Unit = {},
    onUnsubscribePluginPlaylist: ((Playlist) -> Unit)? = null,
    onRenamePluginPlaylist: ((Playlist, String) -> Unit)? = null,
    onDeletePluginPlaylist: ((Playlist) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val isNavTransitioning = LocalIsNavTransitioning.current
    val contextMenu = LocalAmContextMenuState.current
    val appMenuBackdrop = LocalLiquidBackdrop.current
    val playlistActions = LocalPlaylistActions.current
    val customArtworkState = LocalCustomArtworkState.current
    val customArtworkController = LocalCustomArtworkController.current
    val createPlaylistServerId = activeServer?.id
    val writablePlaylistIds = rememberWritablePlaylistIds(createPlaylistServerId)
    val isPluginSource = activeServer?.isPlugin == true
    val scopedPluginLibrary = if (isPluginSource && pluginLibrary?.serverId == activeServer?.id) {
        pluginLibrary
    } else {
        null
    }

    var pendingCoverServerId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingCoverPlaylistId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingDeletePlaylist by remember { mutableStateOf<Playlist?>(null) }
    var pendingRenamePlaylist by remember { mutableStateOf<Playlist?>(null) }
    var renameDraftText by remember { mutableStateOf("") }
    val launchPlaylistCoverPicker = rememberCustomImagePicker { uri ->
        val srvId = pendingCoverServerId?.takeIf { it.isNotBlank() }?.let(::ServerId)
        val plId = pendingCoverPlaylistId?.takeIf { it.isNotBlank() }
        pendingCoverServerId = null
        pendingCoverPlaylistId = null
        if (srvId != null && plId != null) {
            customArtworkController?.importPlaylistCover(srvId, plId, uri)
        }
    }
    val customPlaylistCoverLabel = stringResource(R.string.custom_playlist_cover_action)
    val resetPlaylistCoverLabel = stringResource(R.string.reset_playlist_cover_action)
    val subscribePlaylistLabel = stringResource(R.string.plugin_playlist_action_subscribe)
    val unsubscribePlaylistLabel = stringResource(R.string.plugin_playlist_action_unsubscribe)
    val renamePlaylistLabel = stringResource(R.string.plugin_playlist_action_rename)
    val deletePlaylistLabel = stringResource(R.string.plugin_playlist_action_delete)
    val playlistCustomCoverIcon = WeiloMochiIcons.image(selected = false)
    val playlistResetCoverIcon = WeiloMochiIcons.refresh()
    val playlistRenameIcon = rememberWeiloMochiIcon(WeiloMochiIcons.Edit, selected = false)
    val playlistDeleteIcon = WeiloMochiIcons.trash(selected = false)
    val likedHeartIcon = WeiloMochiIcons.heart(selected = true)

    BindDockScrollMinimization(
        listState = listState,
        onScrollMinimizedChanged = onScrollMinimizedChanged,
        allowUpwardExpand = true,
    )
    val collapseState = rememberLargeTitleCollapseState(listState)

    LaunchedEffect(
        listState,
        isPluginSource,
        scopedPluginLibrary?.isLoggedIn,
        scopedPluginLibrary?.createdPlaylists?.size,
        scopedPluginLibrary?.subscribedPlaylists?.size,
        scopedPluginLibrary?.playlistsEnd,
        scopedPluginLibrary?.isLoadingPlaylists,
    ) {
        if (!isPluginSource || scopedPluginLibrary == null) return@LaunchedEffect
        if (!scopedPluginLibrary.isLoggedIn || scopedPluginLibrary.playlistsEnd || scopedPluginLibrary.isLoadingPlaylists) {
            return@LaunchedEffect
        }
        snapshotFlow {
            val info = listState.layoutInfo
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            lastVisible to info.totalItemsCount
        }.distinctUntilChanged().collect { (lastVisible, total) ->
            if (total > 0 && lastVisible >= total - 8) {
                onLoadMorePluginPlaylists()
            }
        }
    }

    val canCreatePlaylist = createPlaylistServerId != null
    val deviceOnlyPlaylists = remember(isPluginSource, playlists) {
        if (isPluginSource) playlists.filter { it.isDevicePlaylist } else emptyList()
    }

    LibrarySubPageScaffold(
        pageTitle = "播放列表",
        testTag = "library_subpage_all_playlists",
        collapseState = collapseState,
        onBack = onBack,
        handleSystemBack = handleSystemBack,
        trailingTopBarAction = if (canCreatePlaylist) {
            { topBarBackdrop, canSampleBackdrop ->
                LiquidGlassCircleButton(
                    onClick = { playlistActions.create(createPlaylistServerId) },
                    contentDescription = "新建播放列表",
                    size = AmTopChromeMetrics.ControlRowHeight,
                    style = LiquidGlassStyle.CLEAR,
                    backdrop = topBarBackdrop,
                    canSampleBackdrop = canSampleBackdrop,
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .testTag("library_create_playlist"),
                ) {
                    Image(
                        painter = rememberVectorPainter(AmIcons.Plus),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(colors.brandPrimary),
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        } else {
            null
        },
        modifier = modifier,
    ) { contentPadding ->
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = contentPadding,
        ) {
            item(key = "subpage_large_title") {
                LibrarySubPageLargeTitle(
                    title = "播放列表",
                    collapseState = collapseState,
                    bottomPadding = 10.dp,
                )
            }
            if (isPluginSource) {
                val hasAccountPlaylists = scopedPluginLibrary?.hasAnyAccountPlaylists == true
                when {
                    scopedPluginLibrary?.showSignInPrompt == true && onOpenPluginAuth != null -> {
                        item(key = "plugin_playlists_signin") {
                            PluginLibrarySignInCard(
                                onSignIn = onOpenPluginAuth,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                    }

                    scopedPluginLibrary?.isLoadingPlaylists == true && !hasAccountPlaylists && deviceOnlyPlaylists.isEmpty() -> {
                        item(key = "plugin_playlists_loading") {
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

                    !hasAccountPlaylists && deviceOnlyPlaylists.isEmpty() -> {
                        item(key = "plugin_playlists_empty") {
                            MochiEmptyState(
                                title = stringResource(R.string.plugin_library_empty_title),
                                message = stringResource(R.string.plugin_library_empty_body),
                                icon = {
                                    WeiloMochiIcon(
                                        spec = WeiloMochiIcons.Heart,
                                        selected = false,
                                        size = 40.dp,
                                    )
                                },
                                modifier = Modifier.padding(top = 24.dp),
                            )
                        }
                    }

                    hasAccountPlaylists && scopedPluginLibrary != null -> {
                        val likedPlaylist = scopedPluginLibrary.likedPlaylist
                        if (likedPlaylist != null) {
                            item(key = "plugin_playlist_liked_${likedPlaylist.id}") {
                                val sourceKey = "library_plugin_liked_${likedPlaylist.id}"
                                val likedSubtitle = buildString {
                                    append(stringResource(R.string.plugin_playlists_liked_badge))
                                    if (likedPlaylist.songCount > 0) {
                                        append(" · ${likedPlaylist.songCount} 首曲目")
                                    }
                                }
                                LibraryPlaylistRow(
                                    playlist = likedPlaylist,
                                    sourceKey = sourceKey,
                                    subtitleText = likedSubtitle,
                                    isNavTransitioning = isNavTransitioning,
                                    leadingBadgeIcon = likedHeartIcon,
                                    onTap = { onOpenPlaylist(likedPlaylist) },
                                    onOpenMenu = { anchorY, anchorBounds, artworkBounds ->
                                        contextMenu?.showPlaylistMenu(
                                            playlist = likedPlaylist,
                                            anchorYFraction = anchorY,
                                            anchorBoundsInRoot = anchorBounds,
                                            anchorId = sourceKey,
                                            isDarkSurface = colors.isDark,
                                            backdrop = appMenuBackdrop,
                                            accentColor = colors.brandPrimary,
                                            previewCard = AmContextMenuAlbumPreview(
                                                title = likedPlaylist.name,
                                                subtitle = likedSubtitle,
                                                coverRequest = SubsonicCoverRequest.from(likedPlaylist, CoverArtTier.THUMBNAIL_240),
                                                customCoverFilePath = customArtworkState.playlistCoverPath(likedPlaylist.serverId, likedPlaylist.id),
                                                sourceArtworkBoundsInRoot = artworkBounds,
                                                sourceCornerRadiusDp = AmArtworkRadii.ListThumbDp,
                                                onPreviewClick = { _ ->
                                                    onOpenPlaylist(likedPlaylist)
                                                    false
                                                },
                                            ),
                                            onPlayNow = { onPlayPlaylistQuick(it, false) },
                                            onShuffle = { onPlayPlaylistQuick(it, true) },
                                            onPlayNext = onPlayPlaylistNext,
                                            onPlayLater = onPlayPlaylistLater,
                                            onOpenDetail = onOpenPlaylist,
                                        )
                                    },
                                )
                            }
                        }

                        if (scopedPluginLibrary.createdPlaylists.isNotEmpty()) {
                            item(key = "plugin_playlists_created_header") {
                                Text(
                                    text = stringResource(R.string.plugin_playlists_section_created),
                                    style = AmTheme.typography.headline.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.labelSecondary,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 18.dp, bottom = 6.dp)
                                        .testTag("plugin_playlists_created_header"),
                                )
                            }
                            itemsIndexed(
                                items = scopedPluginLibrary.createdPlaylists,
                                key = { _, p -> "plugin_created_${p.id}" },
                            ) { index, playlist ->
                                val sourceKey = "library_plugin_created_${playlist.id}"
                                val subtitle = "${playlist.songCount} 首曲目"
                                val canRename = scopedPluginLibrary.capabilities.supportsPlaylistRename &&
                                    onRenamePluginPlaylist != null
                                val canDelete = scopedPluginLibrary.capabilities.supportsPlaylistDelete &&
                                    onDeletePluginPlaylist != null
                                LibraryPlaylistRow(
                                    playlist = playlist,
                                    sourceKey = sourceKey,
                                    subtitleText = subtitle,
                                    isNavTransitioning = isNavTransitioning,
                                    onTap = { onOpenPlaylist(playlist) },
                                    onOpenMenu = { anchorY, anchorBounds, artworkBounds ->
                                        contextMenu?.showPlaylistMenu(
                                            playlist = playlist,
                                            anchorYFraction = anchorY,
                                            anchorBoundsInRoot = anchorBounds,
                                            anchorId = sourceKey,
                                            isDarkSurface = colors.isDark,
                                            backdrop = appMenuBackdrop,
                                            accentColor = colors.brandPrimary,
                                            previewCard = AmContextMenuAlbumPreview(
                                                title = playlist.name,
                                                subtitle = subtitle,
                                                coverRequest = SubsonicCoverRequest.from(playlist, CoverArtTier.THUMBNAIL_240),
                                                customCoverFilePath = customArtworkState.playlistCoverPath(playlist.serverId, playlist.id),
                                                sourceArtworkBoundsInRoot = artworkBounds,
                                                sourceCornerRadiusDp = AmArtworkRadii.ListThumbDp,
                                                onPreviewClick = { _ ->
                                                    onOpenPlaylist(playlist)
                                                    false
                                                },
                                            ),
                                            onPlayNow = { onPlayPlaylistQuick(it, false) },
                                            onShuffle = { onPlayPlaylistQuick(it, true) },
                                            onPlayNext = onPlayPlaylistNext,
                                            onPlayLater = onPlayPlaylistLater,
                                            onOpenDetail = onOpenPlaylist,
                                            canRename = canRename,
                                            renameLabel = renamePlaylistLabel,
                                            renameIcon = playlistRenameIcon,
                                            onRename = { target ->
                                                renameDraftText = target.name
                                                pendingRenamePlaylist = target
                                            },
                                            canDelete = canDelete,
                                            deleteLabel = deletePlaylistLabel,
                                            deleteIcon = playlistDeleteIcon,
                                            onDelete = { target -> pendingDeletePlaylist = target },
                                        )
                                    },
                                )
                                if (index < scopedPluginLibrary.createdPlaylists.lastIndex) {
                                    AmHairlineDivider(startIndent = 60.dp)
                                }
                            }
                        }

                        if (scopedPluginLibrary.subscribedPlaylists.isNotEmpty()) {
                            item(key = "plugin_playlists_subscribed_header") {
                                Text(
                                    text = stringResource(R.string.plugin_playlists_section_subscribed),
                                    style = AmTheme.typography.headline.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.labelSecondary,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 18.dp, bottom = 6.dp)
                                        .testTag("plugin_playlists_subscribed_header"),
                                )
                            }
                            itemsIndexed(
                                items = scopedPluginLibrary.subscribedPlaylists,
                                key = { _, p -> "plugin_subscribed_${p.id}" },
                            ) { index, playlist ->
                                val sourceKey = "library_plugin_subscribed_${playlist.id}"
                                val subtitle = "${playlist.songCount} 首曲目"
                                val canUnsubscribe = scopedPluginLibrary.capabilities.supportsCollectionSaveMutation &&
                                    onUnsubscribePluginPlaylist != null
                                LibraryPlaylistRow(
                                    playlist = playlist,
                                    sourceKey = sourceKey,
                                    subtitleText = subtitle,
                                    isNavTransitioning = isNavTransitioning,
                                    onTap = { onOpenPlaylist(playlist) },
                                    onOpenMenu = { anchorY, anchorBounds, artworkBounds ->
                                        contextMenu?.showPlaylistMenu(
                                            playlist = playlist,
                                            anchorYFraction = anchorY,
                                            anchorBoundsInRoot = anchorBounds,
                                            anchorId = sourceKey,
                                            isDarkSurface = colors.isDark,
                                            backdrop = appMenuBackdrop,
                                            accentColor = colors.brandPrimary,
                                            previewCard = AmContextMenuAlbumPreview(
                                                title = playlist.name,
                                                subtitle = subtitle,
                                                coverRequest = SubsonicCoverRequest.from(playlist, CoverArtTier.THUMBNAIL_240),
                                                customCoverFilePath = customArtworkState.playlistCoverPath(playlist.serverId, playlist.id),
                                                sourceArtworkBoundsInRoot = artworkBounds,
                                                sourceCornerRadiusDp = AmArtworkRadii.ListThumbDp,
                                                onPreviewClick = { _ ->
                                                    onOpenPlaylist(playlist)
                                                    false
                                                },
                                            ),
                                            onPlayNow = { onPlayPlaylistQuick(it, false) },
                                            onShuffle = { onPlayPlaylistQuick(it, true) },
                                            onPlayNext = onPlayPlaylistNext,
                                            onPlayLater = onPlayPlaylistLater,
                                            onOpenDetail = onOpenPlaylist,
                                            canToggleSubscribe = canUnsubscribe,
                                            isSubscribed = true,
                                            subscribeLabel = subscribePlaylistLabel,
                                            unsubscribeLabel = unsubscribePlaylistLabel,
                                            onToggleSubscribe = onUnsubscribePluginPlaylist,
                                        )
                                    },
                                )
                                if (index < scopedPluginLibrary.subscribedPlaylists.lastIndex) {
                                    AmHairlineDivider(startIndent = 60.dp)
                                }
                            }
                        }

                        if (scopedPluginLibrary.isLoadingPlaylists) {
                            item(key = "plugin_playlists_append_loading") {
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
                if (deviceOnlyPlaylists.isNotEmpty()) {
                    item(key = "plugin_playlists_device_header") {
                        Text(
                            text = "仅本设备",
                            style = AmTheme.typography.headline.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.labelSecondary,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 18.dp, bottom = 6.dp)
                                .testTag("plugin_playlists_device_header"),
                        )
                    }
                    itemsIndexed(
                        items = deviceOnlyPlaylists,
                        key = { _, p -> "plugin_device_${p.id}" },
                    ) { index, playlist ->
                        val sourceKey = "library_playlist_${playlist.id}"
                        val subtitle = "${playlist.storageLabel} · ${playlist.songCount} 首曲目"
                        val canCustomizeCover = customArtworkController != null &&
                            PlaylistCustomCoverPolicy.canCustomizeCover(playlist, writablePlaylistIds, activeServer)
                        val hasCustomCover = customArtworkState.hasPlaylistCover(playlist.serverId, playlist.id)
                        LibraryPlaylistRow(
                            playlist = playlist,
                            sourceKey = sourceKey,
                            subtitleText = subtitle,
                            isNavTransitioning = isNavTransitioning,
                            onTap = { onOpenPlaylist(playlist) },
                            onOpenMenu = { anchorY, anchorBounds, artworkBounds ->
                                contextMenu?.showPlaylistMenu(
                                    playlist = playlist,
                                    anchorYFraction = anchorY,
                                    anchorBoundsInRoot = anchorBounds,
                                    anchorId = sourceKey,
                                    isDarkSurface = colors.isDark,
                                    backdrop = appMenuBackdrop,
                                    accentColor = colors.brandPrimary,
                                    previewCard = AmContextMenuAlbumPreview(
                                        title = playlist.name,
                                        subtitle = subtitle,
                                        coverRequest = SubsonicCoverRequest.from(playlist, CoverArtTier.THUMBNAIL_240),
                                        customCoverFilePath = customArtworkState.playlistCoverPath(playlist.serverId, playlist.id),
                                        sourceArtworkBoundsInRoot = artworkBounds,
                                        sourceCornerRadiusDp = AmArtworkRadii.ListThumbDp,
                                        onPreviewClick = { _ ->
                                            onOpenPlaylist(playlist)
                                            false
                                        },
                                    ),
                                    onPlayNow = { onPlayPlaylistQuick(it, false) },
                                    onShuffle = { onPlayPlaylistQuick(it, true) },
                                    onPlayNext = onPlayPlaylistNext,
                                    onPlayLater = onPlayPlaylistLater,
                                    onOpenDetail = onOpenPlaylist,
                                    canCustomizeCover = canCustomizeCover,
                                    hasCustomCover = hasCustomCover,
                                    customCoverLabel = customPlaylistCoverLabel,
                                    resetCoverLabel = resetPlaylistCoverLabel,
                                    customCoverIcon = playlistCustomCoverIcon,
                                    resetCoverIcon = playlistResetCoverIcon,
                                    onCustomizeCover = { target ->
                                        pendingCoverServerId = target.serverId.value
                                        pendingCoverPlaylistId = target.id
                                        launchPlaylistCoverPicker()
                                    },
                                    onResetCover = { target ->
                                        customArtworkController?.resetPlaylistCover(target.serverId, target.id)
                                    },
                                )
                            },
                        )
                        if (index < deviceOnlyPlaylists.lastIndex) {
                            AmHairlineDivider(startIndent = 60.dp)
                        }
                    }
                }
            } else {
                itemsIndexed(items = playlists, key = { _, p -> p.id }) { index, playlist ->
                    val sourceKey = "library_playlist_${playlist.id}"
                    val subtitle = "${playlist.storageLabel} · ${playlist.songCount} 首曲目"
                    val canCustomizeCover = customArtworkController != null &&
                        PlaylistCustomCoverPolicy.canCustomizeCover(playlist, writablePlaylistIds, activeServer)
                    val hasCustomCover = customArtworkState.hasPlaylistCover(playlist.serverId, playlist.id)
                    LibraryPlaylistRow(
                        playlist = playlist,
                        sourceKey = sourceKey,
                        subtitleText = subtitle,
                        isNavTransitioning = isNavTransitioning,
                        onTap = { onOpenPlaylist(playlist) },
                        onOpenMenu = { anchorY, anchorBounds, artworkBounds ->
                            contextMenu?.showPlaylistMenu(
                                playlist = playlist,
                                anchorYFraction = anchorY,
                                anchorBoundsInRoot = anchorBounds,
                                anchorId = sourceKey,
                                isDarkSurface = colors.isDark,
                                backdrop = appMenuBackdrop,
                                accentColor = colors.brandPrimary,
                                previewCard = AmContextMenuAlbumPreview(
                                    title = playlist.name,
                                    subtitle = subtitle,
                                    coverRequest = SubsonicCoverRequest.from(playlist, CoverArtTier.THUMBNAIL_240),
                                    customCoverFilePath = customArtworkState.playlistCoverPath(playlist.serverId, playlist.id),
                                    sourceArtworkBoundsInRoot = artworkBounds,
                                    sourceCornerRadiusDp = AmArtworkRadii.ListThumbDp,
                                    onPreviewClick = { _ ->
                                        onOpenPlaylist(playlist)
                                        false
                                    },
                                ),
                                onPlayNow = { onPlayPlaylistQuick(it, false) },
                                onShuffle = { onPlayPlaylistQuick(it, true) },
                                onPlayNext = onPlayPlaylistNext,
                                onPlayLater = onPlayPlaylistLater,
                                onOpenDetail = onOpenPlaylist,
                                canCustomizeCover = canCustomizeCover,
                                hasCustomCover = hasCustomCover,
                                customCoverLabel = customPlaylistCoverLabel,
                                resetCoverLabel = resetPlaylistCoverLabel,
                                customCoverIcon = playlistCustomCoverIcon,
                                resetCoverIcon = playlistResetCoverIcon,
                                onCustomizeCover = { target ->
                                    pendingCoverServerId = target.serverId.value
                                    pendingCoverPlaylistId = target.id
                                    launchPlaylistCoverPicker()
                                },
                                onResetCover = { target ->
                                    customArtworkController?.resetPlaylistCover(target.serverId, target.id)
                                },
                            )
                        },
                    )
                    if (index < playlists.lastIndex) {
                        AmHairlineDivider(startIndent = 60.dp)
                    }
                }
            }
        }
    }

    val renameTarget = pendingRenamePlaylist
    if (renameTarget != null) {
        val submitRename: () -> Unit = {
            val trimmed = renameDraftText.trim()
            if (trimmed.isNotEmpty()) {
                pendingRenamePlaylist = null
                if (trimmed != renameTarget.name) {
                    onRenamePluginPlaylist?.invoke(renameTarget, trimmed)
                }
            }
        }
        WeiloMochiDialog(
            visible = true,
            onDismissRequest = { pendingRenamePlaylist = null },
            title = stringResource(R.string.plugin_playlist_rename_title),
            modifier = Modifier.testTag("library_plugin_playlist_rename_dialog"),
            actions = listOf(
                weiloDialogAction(
                    label = stringResource(R.string.server_settings_cancel),
                    role = MochiDialogActionRole.Cancel,
                    onClick = { pendingRenamePlaylist = null },
                ),
                weiloDialogAction(
                    label = stringResource(R.string.plugin_playlist_rename_confirm),
                    role = MochiDialogActionRole.Primary,
                    enabled = renameDraftText.trim().isNotEmpty(),
                    onClick = submitRename,
                ),
            ),
        ) {
            WeiloMochiDialogTextField(
                value = renameDraftText,
                onValueChange = { renameDraftText = it },
                placeholder = stringResource(R.string.plugin_playlist_rename_placeholder),
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submitRename() }),
                modifier = Modifier.testTag("library_plugin_playlist_rename_field"),
            )
        }
    }

    val deleteTarget = pendingDeletePlaylist
    if (deleteTarget != null) {
        WeiloMochiConfirmationDialog(
            visible = true,
            onDismissRequest = { pendingDeletePlaylist = null },
            title = stringResource(R.string.plugin_playlist_delete_confirm_title),
            message = stringResource(R.string.plugin_playlist_delete_confirm_body, deleteTarget.name),
            actions = listOf(
                weiloDialogAction(
                    label = stringResource(R.string.server_settings_cancel),
                    role = MochiDialogActionRole.Cancel,
                ),
                weiloDialogAction(
                    label = deletePlaylistLabel,
                    role = MochiDialogActionRole.Destructive,
                    onClick = {
                        pendingDeletePlaylist = null
                        onDeletePluginPlaylist?.invoke(deleteTarget)
                    },
                ),
            ),
        )
    }
}

@Composable
private fun LibraryPlaylistRow(
    playlist: Playlist,
    sourceKey: String,
    subtitleText: String,
    isNavTransitioning: Boolean,
    onTap: () -> Unit,
    onOpenMenu: (Float, Rect, Rect) -> Unit,
    leadingBadgeIcon: ImageVector? = null,
) {
    val colors = AmTheme.colors
    val boundsRef = remember(sourceKey) { AlbumTileBoundsRef() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("playlist_row_${playlist.id}")
            .clip(AmHardwareShapes.ListThumb)
            .weiloTrackRowPressFeedback(shape = AmHardwareShapes.ListThumb)
            .amContextMenuAnchorTrigger(
                onTap = onTap,
                anchorId = sourceKey,
                onOpenMenu = { anchorY, anchorBounds ->
                    val artworkBounds = boundsRef.currentUnclippedBoundsInRoot() ?: anchorBounds
                    onOpenMenu(anchorY, anchorBounds, artworkBounds)
                },
            )
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        PlaylistCoverArtwork(
            playlist = playlist,
            tier = CoverArtTier.THUMBNAIL_240,
            contentDescription = playlist.name,
            shape = AmShapes.ArtworkThumb,
            deferColdLoad = isNavTransitioning,
            modifier = Modifier
                .size(48.dp)
                .albumZoomSourceArtwork(sourceKey = sourceKey, boundsRef = boundsRef),
            placeholderContent = {
                Image(
                    painter = rememberVectorPainter(leadingBadgeIcon ?: AmIcons.MusicNote),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(
                        if (leadingBadgeIcon != null) colors.brandPrimary else colors.labelTertiary,
                    ),
                    modifier = Modifier.size(20.dp),
                )
            },
        )
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                if (leadingBadgeIcon != null) {
                    Image(
                        painter = rememberVectorPainter(leadingBadgeIcon),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(colors.brandPrimary),
                        modifier = Modifier.size(14.dp),
                    )
                }
                Text(
                    text = playlist.name,
                    style = AmTheme.typography.body.copy(fontWeight = FontWeight.Medium),
                    color = colors.labelPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = subtitleText,
                style = AmTheme.typography.caption1.tabularNumbers,
                color = colors.labelSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Image(
            painter = rememberVectorPainter(AmIcons.ChevronRight),
            contentDescription = null,
            colorFilter = ColorFilter.tint(colors.labelTertiary),
            modifier = Modifier.size(18.dp),
        )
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

    BindDockScrollMinimization(
        listState = listState,
        onScrollMinimizedChanged = onScrollMinimizedChanged,
        allowUpwardExpand = true,
    )
    val collapseState = rememberLargeTitleCollapseState(listState)

    LibrarySubPageScaffold(
        pageTitle = "流派",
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
                    title = "流派",
                    collapseState = collapseState,
                    bottomPadding = 10.dp,
                )
            }
            itemsIndexed(items = genres, key = { _, g -> g.name }) { index, genre ->
                val rowInteractionSource = remember { MutableInteractionSource() }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                        .clip(AmHardwareShapes.ListThumb)
                        .weiloTrackRowPressFeedback(
                            shape = AmHardwareShapes.ListThumb,
                            interactionSource = rowInteractionSource,
                        )
                        .clickable(
                            interactionSource = rowInteractionSource,
                            indication = null,
                        ) { onOpenGenre(genre.name) },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = genre.name,
                        style = AmTheme.typography.body,
                        color = colors.labelPrimary,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "${genre.albumCount} 专辑 · ${genre.songCount} 曲",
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

@Composable
internal fun LibraryStarredScreen(
    starredSongs: ImmutableList<Song>,
    starredAlbums: ImmutableList<Album> = persistentListOf(),
    starredArtists: ImmutableList<Artist> = persistentListOf(),
    selectedCategory: FavoritesCategory = FavoritesCategory.SONGS,
    onSelectCategory: (FavoritesCategory) -> Unit = {},
    currentPlayingSongId: String?,
    isPlaying: Boolean,
    onBack: () -> Unit,
    onPlaySongsAtIndex: (songs: List<Song>, startIndex: Int, shuffle: Boolean) -> Unit,
    onOpenAlbum: (Album) -> Unit = {},
    onOpenAlbumWithAnchor: ((Album, AlbumZoomAnchor) -> Unit)? = null,
    onPlayAlbumQuick: (Album, AlbumQuickPlayMode) -> Unit = { _, _ -> },
    onOpenArtist: (Artist) -> Unit = {},
    onToggleFavoriteAlbum: (Album) -> Unit = {},
    onToggleFavoriteArtist: (Artist) -> Unit = {},
    onEnsureFresh: () -> Unit = {},
    onScrollMinimizedChanged: (Boolean) -> Unit = {},
    handleSystemBack: Boolean = true,
    gridState: LazyGridState = rememberLazyGridState(),
    showPluginSignInPrompt: Boolean = false,
    onOpenPluginAuth: (() -> Unit)? = null,
    isPluginSource: Boolean = false,
    starredSongsTotalCount: Int = starredSongs.size,
    hasMorePluginSongs: Boolean = false,
    isLoadingPluginSongs: Boolean = false,
    onLoadMorePluginSongs: () -> Unit = {},
    hasMorePluginAlbums: Boolean = false,
    isLoadingPluginAlbums: Boolean = false,
    onLoadMorePluginAlbums: () -> Unit = {},
    hasMorePluginArtists: Boolean = false,
    isLoadingPluginArtists: Boolean = false,
    onLoadMorePluginArtists: () -> Unit = {},
    subscribedPodcasts: ImmutableList<Podcast> = persistentListOf(),
    supportsPodcasts: Boolean = false,
    hasMorePluginPodcasts: Boolean = false,
    isLoadingPluginPodcasts: Boolean = false,
    onLoadMorePluginPodcasts: () -> Unit = {},
    onOpenPodcast: (Podcast) -> Unit = {},
    onPlayPodcastLatest: (Podcast) -> Unit = {},
    canToggleSubscribePodcast: (Podcast) -> Boolean = { false },
    isPodcastSubscribed: (Podcast) -> Boolean = { it.subscribed },
    onToggleSubscribePodcast: ((Podcast) -> Unit)? = null,
    favoriteCustomSections: ImmutableList<PluginLibrarySectionSpec> = persistentListOf(),
    customSectionStates: Map<String, PluginCustomLibrarySectionState> = emptyMap(),
    onEnsureCustomSectionLoaded: (PluginLibrarySectionSpec, Boolean) -> Unit = { _, _ -> },
    onLoadMoreCustomSection: (PluginLibrarySectionSpec) -> Unit = {},
    onPlayPodcastEpisode: (Song) -> Unit = { onPlaySongsAtIndex(listOf(it), 0, false) },
    onOpenPlaylist: (Playlist) -> Unit = {},
    onPlayPlaylistQuick: (Playlist, Boolean) -> Unit = { _, _ -> },
    onPlayPlaylistNext: ((Playlist) -> Unit)? = null,
    onPlayPlaylistLater: ((Playlist) -> Unit)? = null,
    onOpenPluginAuthWithTab: ((PluginAuthTab?) -> Unit)? = onOpenPluginAuth?.let { fn -> { _ -> fn() } },
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val isNavTransitioning = LocalIsNavTransitioning.current
    val contextMenu = LocalAmContextMenuState.current
    val playlistActions = LocalPlaylistActions.current
    val songActions = LocalSongActions.current
    val appMenuBackdrop = LocalLiquidBackdrop.current
    val haptics = rememberAmHaptics()

    val showPodcastsTab = supportsPodcasts || subscribedPodcasts.isNotEmpty()
    val visibleBuiltInCategories = remember(showPodcastsTab) {
        if (showPodcastsTab) {
            listOf(
                FavoritesCategory.SONGS,
                FavoritesCategory.ALBUMS,
                FavoritesCategory.ARTISTS,
                FavoritesCategory.PODCASTS,
            )
        } else {
            listOf(
                FavoritesCategory.SONGS,
                FavoritesCategory.ALBUMS,
                FavoritesCategory.ARTISTS,
            )
        }
    }
    var selectedCustomSectionId by rememberSaveable { mutableStateOf<String?>(null) }
    val activeCustomSection = remember(selectedCustomSectionId, favoriteCustomSections) {
        selectedCustomSectionId?.let { id -> favoriteCustomSections.firstOrNull { it.id == id } }
    }
    val effectiveSelectedCategory = if (!showPodcastsTab && selectedCategory == FavoritesCategory.PODCASTS) {
        FavoritesCategory.SONGS
    } else {
        selectedCategory
    }

    LaunchedEffect(showPodcastsTab, selectedCategory) {
        if (!showPodcastsTab && selectedCategory == FavoritesCategory.PODCASTS) {
            onSelectCategory(FavoritesCategory.SONGS)
        }
    }
    LaunchedEffect(favoriteCustomSections, selectedCustomSectionId) {
        if (selectedCustomSectionId != null && favoriteCustomSections.none { it.id == selectedCustomSectionId }) {
            selectedCustomSectionId = null
        }
    }
    LaunchedEffect(activeCustomSection?.id) {
        activeCustomSection?.let { onEnsureCustomSectionLoaded(it, false) }
    }

    LaunchedEffect(Unit) {
        onEnsureFresh()
    }

    LaunchedEffect(
        gridState,
        isPluginSource,
        showPluginSignInPrompt,
        effectiveSelectedCategory,
        activeCustomSection?.id,
        starredSongs.size,
        starredAlbums.size,
        starredArtists.size,
        subscribedPodcasts.size,
        hasMorePluginSongs,
        isLoadingPluginSongs,
        hasMorePluginAlbums,
        isLoadingPluginAlbums,
        hasMorePluginArtists,
        isLoadingPluginArtists,
        hasMorePluginPodcasts,
        isLoadingPluginPodcasts,
        customSectionStates,
    ) {
        if (!isPluginSource || showPluginSignInPrompt) return@LaunchedEffect
        val customSec = activeCustomSection
        if (customSec != null) {
            val secState = customSectionStates[customSec.id] ?: PluginCustomLibrarySectionState()
            if (secState.isEnd || secState.isLoading || secState.page <= 0) return@LaunchedEffect
            snapshotFlow {
                val info = gridState.layoutInfo
                val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: -1
                lastVisible to info.totalItemsCount
            }.distinctUntilChanged().collect { (lastVisible, total) ->
                if (total > 0 && lastVisible >= total - 6) {
                    onLoadMoreCustomSection(customSec)
                }
            }
            return@LaunchedEffect
        }
        val (hasMore, isLoading, threshold) = when (effectiveSelectedCategory) {
            FavoritesCategory.SONGS -> Triple(hasMorePluginSongs, isLoadingPluginSongs, 12)
            FavoritesCategory.ALBUMS -> Triple(hasMorePluginAlbums, isLoadingPluginAlbums, 4)
            FavoritesCategory.ARTISTS -> Triple(hasMorePluginArtists, isLoadingPluginArtists, 6)
            FavoritesCategory.PODCASTS -> Triple(hasMorePluginPodcasts, isLoadingPluginPodcasts, 4)
        }
        if (!hasMore || isLoading) return@LaunchedEffect
        snapshotFlow {
            val info = gridState.layoutInfo
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            lastVisible to info.totalItemsCount
        }.distinctUntilChanged().collect { (lastVisible, total) ->
            if (total > 0 && lastVisible >= total - threshold) {
                when (effectiveSelectedCategory) {
                    FavoritesCategory.SONGS -> onLoadMorePluginSongs()
                    FavoritesCategory.ALBUMS -> onLoadMorePluginAlbums()
                    FavoritesCategory.ARTISTS -> onLoadMorePluginArtists()
                    FavoritesCategory.PODCASTS -> onLoadMorePluginPodcasts()
                }
            }
        }
    }

    var previousTabKey by remember { mutableStateOf(activeCustomSection?.id ?: effectiveSelectedCategory.name) }
    val currentTabKey = activeCustomSection?.id ?: effectiveSelectedCategory.name
    LaunchedEffect(currentTabKey) {
        if (previousTabKey != currentTabKey) {
            previousTabKey = currentTabKey
            if (gridState.firstVisibleItemIndex > 0 || gridState.firstVisibleItemScrollOffset > 0) {
                gridState.scrollToItem(0)
            }
        }
    }

    BindDockScrollMinimization(
        gridState = gridState,
        onScrollMinimizedChanged = onScrollMinimizedChanged,
        allowUpwardExpand = true,
    )
    val collapseState = rememberLargeTitleCollapseState(gridState)

    val pageTitle = stringResource(R.string.favorites_title)
    val songsTabLabel = stringResource(R.string.favorites_tab_songs)
    val albumsTabLabel = stringResource(R.string.favorites_tab_albums)
    val artistsTabLabel = stringResource(R.string.favorites_tab_artists)
    val podcastsTabLabel = stringResource(R.string.favorites_tab_podcasts)
    val totalTabCount = visibleBuiltInCategories.size + favoriteCustomSections.size
    val allTabLabels = remember(
        visibleBuiltInCategories,
        favoriteCustomSections,
        songsTabLabel,
        albumsTabLabel,
        artistsTabLabel,
        podcastsTabLabel,
    ) {
        buildList {
            visibleBuiltInCategories.forEach { cat ->
                add(
                    when (cat) {
                        FavoritesCategory.SONGS -> songsTabLabel
                        FavoritesCategory.ALBUMS -> albumsTabLabel
                        FavoritesCategory.ARTISTS -> artistsTabLabel
                        FavoritesCategory.PODCASTS -> podcastsTabLabel
                    },
                )
            }
            favoriteCustomSections.forEach { sec -> add(sec.title) }
        }
    }
    val selectedTabIndex = remember(
        activeCustomSection,
        effectiveSelectedCategory,
        visibleBuiltInCategories,
        favoriteCustomSections,
    ) {
        if (activeCustomSection != null) {
            val secIdx = favoriteCustomSections.indexOfFirst { it.id == activeCustomSection.id }
            if (secIdx >= 0) visibleBuiltInCategories.size + secIdx else 0
        } else {
            visibleBuiltInCategories.indexOf(effectiveSelectedCategory).coerceAtLeast(0)
        }
    }
    val playAllLabel = stringResource(R.string.favorites_play_all)
    val shuffleAllLabel = stringResource(R.string.favorites_shuffle_all)
    val unstarLabel = stringResource(R.string.favorites_action_unstar)
    val starLabel = stringResource(R.string.favorites_action_star)
    val openArtistLabel = stringResource(R.string.favorites_action_open_artist)
    val moreActionsLabel = stringResource(R.string.favorites_more_actions)
    val filledStarIcon = WeiloMochiIcons.star(selected = true)

    LibrarySubPageScaffold(
        pageTitle = pageTitle,
        testTag = "library_subpage_starred",
        collapseState = collapseState,
        onBack = onBack,
        handleSystemBack = handleSystemBack,
        modifier = modifier,
    ) { contentPadding ->
        val artistNameStyle = AmTheme.typography.body.copy(color = colors.labelPrimary)
        val artistCountStyle = AmTheme.typography.caption1.tabularNumbers.copy(color = colors.labelSecondary)
        val monogramStyle = AmTheme.typography.headline.copy(color = colors.brandText)

        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            state = gridState,
            modifier = Modifier
                .fillMaxSize()
                .testTag("favorites_grid"),
            contentPadding = contentPadding,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalArrangement = Arrangement.spacedBy(0.dp),
        ) {
            item(
                key = "subpage_large_title",
                span = { GridItemSpan(maxLineSpan) },
            ) {
                LibrarySubPageLargeTitle(
                    title = pageTitle,
                    collapseState = collapseState,
                    bottomPadding = 12.dp,
                )
            }

            item(
                key = "favorites_category_segmented",
                span = { GridItemSpan(maxLineSpan) },
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    val selectTabByIndex: (Int) -> Unit = { idx ->
                        if (idx < visibleBuiltInCategories.size) {
                            selectedCustomSectionId = null
                            visibleBuiltInCategories.getOrNull(idx)?.let(onSelectCategory)
                        } else {
                            val sec = favoriteCustomSections.getOrNull(idx - visibleBuiltInCategories.size)
                            if (sec != null) {
                                selectedCustomSectionId = sec.id
                                onEnsureCustomSectionLoaded(sec, false)
                            }
                        }
                    }
                    val tabTestTagForIndex: (Int) -> String = { idx ->
                        if (idx < visibleBuiltInCategories.size) {
                            "favorites_tab_${visibleBuiltInCategories[idx].testTagSuffix}"
                        } else {
                            val sec = favoriteCustomSections[idx - visibleBuiltInCategories.size]
                            "favorites_tab_custom_${sec.id}"
                        }
                    }
                    if (totalTabCount <= 4) {
                        WeiloMochiSegmentedControl(
                            items = allTabLabels,
                            selectedIndex = selectedTabIndex,
                            onSelect = selectTabByIndex,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("favorites_category_segmented"),
                            optionTestTag = tabTestTagForIndex,
                        )
                    } else {
                        WeiloMochiChipGroup(
                            wrap = false,
                            contentPadding = PaddingValues(horizontal = 0.dp),
                            spacing = 8.dp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("favorites_category_segmented"),
                        ) {
                            allTabLabels.forEachIndexed { idx, label ->
                                WeiloMochiChip(
                                    label = label,
                                    selected = idx == selectedTabIndex,
                                    onClick = { selectTabByIndex(idx) },
                                    modifier = Modifier.testTag(tabTestTagForIndex(idx)),
                                )
                            }
                        }
                    }
                    val summaryText = if (activeCustomSection != null) {
                        val secState = customSectionStates[activeCustomSection.id]
                            ?: PluginCustomLibrarySectionState()
                        stringResource(
                            R.string.plugin_custom_section_items_count,
                            secState.displayCountFor(activeCustomSection.itemType),
                        )
                    } else {
                        when (effectiveSelectedCategory) {
                            FavoritesCategory.SONGS -> stringResource(
                                R.string.favorites_songs_count,
                                maxOf(starredSongsTotalCount, starredSongs.size),
                            )
                            FavoritesCategory.ALBUMS -> stringResource(R.string.favorites_albums_count, starredAlbums.size)
                            FavoritesCategory.ARTISTS -> stringResource(R.string.favorites_artists_count, starredArtists.size)
                            FavoritesCategory.PODCASTS -> stringResource(
                                R.string.favorites_podcasts_count,
                                subscribedPodcasts.size,
                            )
                        }
                    }
                    Text(
                        text = summaryText,
                        style = AmTheme.typography.subhead.tabularNumbers,
                        color = colors.labelSecondary,
                        modifier = Modifier.testTag("favorites_category_summary"),
                    )
                }
            }

            if (activeCustomSection != null) {
                val secState = customSectionStates[activeCustomSection.id]
                    ?: PluginCustomLibrarySectionState()
                pluginCustomLibrarySectionGridItems(
                    section = activeCustomSection,
                    sectionState = secState,
                    showPluginSignInPrompt = showPluginSignInPrompt,
                    currentPlayingSongId = currentPlayingSongId,
                    isPlaying = isPlaying,
                    canToggleSubscribePodcast = canToggleSubscribePodcast,
                    isPodcastSubscribed = isPodcastSubscribed,
                    onRetry = { onEnsureCustomSectionLoaded(activeCustomSection, true) },
                    onPlaySongsAtIndex = onPlaySongsAtIndex,
                    onPlayPodcastEpisode = onPlayPodcastEpisode,
                    onOpenAlbum = onOpenAlbum,
                    onOpenAlbumWithAnchor = onOpenAlbumWithAnchor,
                    onPlayAlbumQuick = onPlayAlbumQuick,
                    onOpenArtist = onOpenArtist,
                    onOpenPlaylist = onOpenPlaylist,
                    onPlayPlaylistQuick = onPlayPlaylistQuick,
                    onPlayPlaylistNext = onPlayPlaylistNext,
                    onPlayPlaylistLater = onPlayPlaylistLater,
                    onOpenPodcast = onOpenPodcast,
                    onPlayPodcastLatest = onPlayPodcastLatest,
                    onToggleSubscribePodcast = onToggleSubscribePodcast,
                    onOpenPluginAuth = onOpenPluginAuthWithTab,
                )
            } else if (showPluginSignInPrompt && onOpenPluginAuth != null) {
                item(
                    key = "favorites_plugin_signin",
                    span = { GridItemSpan(maxLineSpan) },
                ) {
                    PluginLibrarySignInCard(
                        onSignIn = onOpenPluginAuth,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            } else when (effectiveSelectedCategory) {
                FavoritesCategory.SONGS -> {
                    if (starredSongs.isEmpty() && isPluginSource && isLoadingPluginSongs) {
                        item(
                            key = "favorites_loading_songs",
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
                    } else if (starredSongs.isEmpty()) {
                        item(
                            key = "favorites_empty_songs",
                            span = { GridItemSpan(maxLineSpan) },
                        ) {
                            MochiEmptyState(
                                title = stringResource(R.string.favorites_empty_songs_title),
                                message = stringResource(R.string.favorites_empty_songs_message),
                                icon = {
                                    WeiloMochiIcon(
                                        spec = WeiloMochiIcons.Star,
                                        selected = false,
                                        size = 40.dp,
                                    )
                                },
                                modifier = Modifier
                                    .padding(top = 24.dp)
                                    .testTag("favorites_empty_songs"),
                            )
                        }
                    } else {
                        item(
                            key = "favorites_songs_actions",
                            span = { GridItemSpan(maxLineSpan) },
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                FavoritesPrimaryActionButton(
                                    label = playAllLabel,
                                    icon = AmIcons.Play,
                                    testTag = "favorites_songs_play_all",
                                    onClick = {
                                        haptics.tick()
                                        onPlaySongsAtIndex(starredSongs, 0, false)
                                    },
                                    modifier = Modifier.weight(1f),
                                )
                                FavoritesPrimaryActionButton(
                                    label = shuffleAllLabel,
                                    icon = AmIcons.Shuffle,
                                    testTag = "favorites_songs_shuffle_all",
                                    onClick = {
                                        haptics.tick()
                                        onPlaySongsAtIndex(starredSongs, 0, true)
                                    },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }

                        gridItemsIndexed(
                            items = starredSongs,
                            key = { index, song -> "fav_song_${index}_${song.id}" },
                            span = { _, _ -> GridItemSpan(maxLineSpan) },
                            contentType = { _, _ -> "favorite_song_row" },
                        ) { index, song ->
                            val isCurrent = song.id == currentPlayingSongId
                            val openSongMenu: (Float, Rect) -> Unit = { anchorY, anchorBounds ->
                                contextMenu?.showSongMenu(
                                    song = song,
                                    anchorYFraction = anchorY,
                                    anchorBoundsInRoot = anchorBounds,
                                    isDarkSurface = colors.isDark,
                                    backdrop = appMenuBackdrop,
                                    accentColor = colors.brandPrimary,
                                    onPlaySingleSongOnly = songActions::playSingleSongOnly,
                                    onPlayNext = songActions::playNext,
                                    onPlayLater = songActions::playLater,
                                    showQueueActions = true,
                                    onToggleStar = songActions::toggleStar,
                                    onAddToPlaylist = { playlistActions.add(listOf(it)) },
                                    onGoToAlbum = songActions::goToAlbum,
                                    onGoToPodcast = songActions::goToPodcast,
                                    onGoToArtists = songActions::goToArtists,
                                    onShowMediaInfo = songActions::showMediaInfo,
                                )
                            }
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("favorite_song_row_${song.id}"),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(AmHardwareShapes.ListThumb)
                                            .weiloTrackRowPressFeedback(shape = AmHardwareShapes.ListThumb)
                                            .amContextMenuAnchorTrigger(
                                                onTap = { onPlaySongsAtIndex(starredSongs, index, false) },
                                                onOpenMenu = openSongMenu,
                                            )
                                            .padding(vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        AmCoverArtwork(
                                            request = SubsonicCoverRequest.from(song, CoverArtTier.THUMBNAIL_240),
                                            contentDescription = song.title,
                                            shape = AmShapes.ArtworkThumb,
                                            deferColdLoad = isNavTransitioning,
                                            modifier = Modifier.size(44.dp),
                                        )
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = song.title,
                                                style = AmTheme.typography.body.copy(
                                                    fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                                ),
                                                color = if (isCurrent) colors.brandText else colors.labelPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                text = song.displayArtist,
                                                style = AmTheme.typography.caption1,
                                                color = colors.labelSecondary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        if (isCurrent) {
                                            AmNowPlayingEqualizerBars(isPlaying = isPlaying)
                                        }
                                    }
                                    Box(
                                        modifier = Modifier
                                            .size(34.dp)
                                            .clip(CircleShape)
                                            .testTag("favorite_song_star_${song.id}")
                                            .semantics {
                                                role = Role.Button
                                                contentDescription = unstarLabel
                                            }
                                            .clickable {
                                                haptics.tick()
                                                songActions.toggleStar(song)
                                            },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Image(
                                            painter = rememberVectorPainter(filledStarIcon),
                                            contentDescription = null,
                                            colorFilter = ColorFilter.tint(colors.brandPrimary),
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                    AmTrackMoreButton(
                                        tint = colors.labelSecondary,
                                        onOpenMenu = { anchorY, anchorBounds ->
                                            haptics.tick()
                                            openSongMenu(anchorY, anchorBounds)
                                        },
                                        testTag = "favorite_song_more_${song.id}",
                                        contentDescription = moreActionsLabel,
                                        onClickLabel = moreActionsLabel,
                                    )
                                }
                                if (index < starredSongs.lastIndex) {
                                    AmHairlineDivider(startIndent = 54.dp)
                                }
                            }
                        }
                        if (isPluginSource && isLoadingPluginSongs) {
                            item(
                                key = "favorites_songs_append_loading",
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

                FavoritesCategory.ALBUMS -> {
                    if (starredAlbums.isEmpty() && isPluginSource && isLoadingPluginAlbums) {
                        item(
                            key = "favorites_loading_albums",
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
                    } else if (starredAlbums.isEmpty()) {
                        item(
                            key = "favorites_empty_albums",
                            span = { GridItemSpan(maxLineSpan) },
                        ) {
                            MochiEmptyState(
                                title = stringResource(R.string.favorites_empty_albums_title),
                                message = stringResource(R.string.favorites_empty_albums_message),
                                icon = {
                                    WeiloMochiIcon(
                                        spec = WeiloMochiIcons.Star,
                                        selected = false,
                                        size = 40.dp,
                                    )
                                },
                                modifier = Modifier
                                    .padding(top = 24.dp)
                                    .testTag("favorites_empty_albums"),
                            )
                        }
                    } else {
                        gridItems(
                            items = starredAlbums,
                            key = { album -> "fav_album_${album.id}" },
                            contentType = { "favorite_album_card" },
                        ) { album ->
                            LibraryGridAlbumCard(
                                album = album,
                                sourceKey = "library_favorites_album_${album.id}",
                                onOpenAlbum = onOpenAlbum,
                                onOpenAlbumWithAnchor = onOpenAlbumWithAnchor,
                                deferColdLoad = isNavTransitioning,
                                onLongPress = { anchorY, anchorBounds, artworkBounds, openDetail, openFromPreview ->
                                    contextMenu?.showAlbumMenu(
                                        album = album,
                                        anchorYFraction = anchorY,
                                        anchorBoundsInRoot = anchorBounds,
                                        isDarkSurface = colors.isDark,
                                        backdrop = appMenuBackdrop,
                                        accentColor = colors.brandPrimary,
                                        previewCard = AmContextMenuAlbumPreview(
                                            title = album.title,
                                            subtitle = formatLibraryGridAlbumSubtitle(album),
                                            coverRequest = SubsonicCoverRequest.from(album, CoverArtTier.GRID_400),
                                            sourceArtworkBoundsInRoot = artworkBounds,
                                            sourceCornerRadiusDp = AmArtworkRadii.GridCardDp,
                                            onPreviewClick = openFromPreview,
                                        ),
                                        onAddToPlaylist = playlistActions::addAlbum,
                                        onPlayNext = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_NEXT) },
                                        onPlayLater = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_LATER) },
                                        onOpenDetail = openDetail,
                                        onToggleFavorite = onToggleFavoriteAlbum,
                                        onGoToArtists = songActions::goToArtists,
                                    )
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 16.dp),
                            )
                        }
                        if (isPluginSource && isLoadingPluginAlbums) {
                            item(
                                key = "favorites_albums_append_loading",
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

                FavoritesCategory.ARTISTS -> {
                    if (starredArtists.isEmpty() && isPluginSource && isLoadingPluginArtists) {
                        item(
                            key = "favorites_loading_artists",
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
                    } else if (starredArtists.isEmpty()) {
                        item(
                            key = "favorites_empty_artists",
                            span = { GridItemSpan(maxLineSpan) },
                        ) {
                            MochiEmptyState(
                                title = stringResource(R.string.favorites_empty_artists_title),
                                message = stringResource(R.string.favorites_empty_artists_message),
                                icon = {
                                    WeiloMochiIcon(
                                        spec = WeiloMochiIcons.Star,
                                        selected = false,
                                        size = 40.dp,
                                    )
                                },
                                modifier = Modifier
                                    .padding(top = 24.dp)
                                    .testTag("favorites_empty_artists"),
                            )
                        }
                    } else {
                        gridItemsIndexed(
                            items = starredArtists,
                            key = { _, artist -> "fav_artist_${artist.id}" },
                            span = { _, _ -> GridItemSpan(maxLineSpan) },
                            contentType = { _, _ -> "favorite_artist_row" },
                        ) { index, artist ->
                            val openArtistMenu: (Float, Rect) -> Unit = { anchorY, anchorBounds ->
                                contextMenu?.showFavoriteArtistMenu(
                                    artist = artist,
                                    activeTint = colors.brandPrimary,
                                    anchorYFraction = anchorY,
                                    anchorBoundsInRoot = anchorBounds,
                                    isDarkSurface = colors.isDark,
                                    backdrop = appMenuBackdrop,
                                    openLabel = openArtistLabel,
                                    unstarLabel = unstarLabel,
                                    starLabel = starLabel,
                                    onOpenArtist = onOpenArtist,
                                    onToggleFavorite = onToggleFavoriteArtist,
                                )
                            }
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("favorite_artist_row_${artist.id}"),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(AmHardwareShapes.ListThumb)
                                            .weiloTrackRowPressFeedback(shape = AmHardwareShapes.ListThumb)
                                            .amContextMenuAnchorTrigger(
                                                onTap = { onOpenArtist(artist) },
                                                onOpenMenu = openArtistMenu,
                                            )
                                            .padding(vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        ArtistAvatarArtwork(
                                            artist = artist,
                                            tier = CoverArtTier.THUMBNAIL_240,
                                            contentDescription = artist.name,
                                            shape = CircleShape,
                                            deferColdLoad = isNavTransitioning,
                                            modifier = Modifier.size(46.dp),
                                            placeholderContent = {
                                                BasicText(
                                                    text = artist.name.take(1).uppercase(),
                                                    style = monogramStyle,
                                                )
                                            },
                                        )
                                        Column(modifier = Modifier.weight(1f)) {
                                            BasicText(
                                                text = artist.name,
                                                style = artistNameStyle,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            if (artist.albumCount > 0) {
                                                BasicText(
                                                    text = stringResource(R.string.favorites_albums_count, artist.albumCount),
                                                    style = artistCountStyle,
                                                    maxLines = 1,
                                                )
                                            }
                                        }
                                    }
                                    Box(
                                        modifier = Modifier
                                            .size(34.dp)
                                            .clip(CircleShape)
                                            .testTag("favorite_artist_star_${artist.id}")
                                            .semantics {
                                                role = Role.Button
                                                contentDescription = unstarLabel
                                            }
                                            .clickable {
                                                haptics.tick()
                                                onToggleFavoriteArtist(artist)
                                            },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Image(
                                            painter = rememberVectorPainter(filledStarIcon),
                                            contentDescription = null,
                                            colorFilter = ColorFilter.tint(colors.brandPrimary),
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                    AmTrackMoreButton(
                                        tint = colors.labelSecondary,
                                        onOpenMenu = { anchorY, anchorBounds ->
                                            haptics.tick()
                                            openArtistMenu(anchorY, anchorBounds)
                                        },
                                        testTag = "favorite_artist_more_${artist.id}",
                                        contentDescription = moreActionsLabel,
                                        onClickLabel = moreActionsLabel,
                                    )
                                }
                                if (index < starredArtists.lastIndex) {
                                    AmHairlineDivider(startIndent = 58.dp)
                                }
                            }
                        }
                        if (isPluginSource && isLoadingPluginArtists) {
                            item(
                                key = "favorites_artists_append_loading",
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

                FavoritesCategory.PODCASTS -> {
                    if (subscribedPodcasts.isEmpty() && isPluginSource && isLoadingPluginPodcasts) {
                        item(
                            key = "favorites_loading_podcasts",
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
                    } else if (subscribedPodcasts.isEmpty()) {
                        item(
                            key = "favorites_empty_podcasts",
                            span = { GridItemSpan(maxLineSpan) },
                        ) {
                            MochiEmptyState(
                                title = stringResource(R.string.favorites_empty_podcasts_title),
                                message = stringResource(R.string.favorites_empty_podcasts_message),
                                icon = {
                                    WeiloMochiIcon(
                                        spec = PluginAndPodcastIcons.Podcast,
                                        selected = false,
                                        size = 40.dp,
                                    )
                                },
                                modifier = Modifier
                                    .padding(top = 24.dp)
                                    .testTag("favorites_empty_podcasts"),
                            )
                        }
                    } else {
                        gridItems(
                            items = subscribedPodcasts,
                            key = { podcast -> "fav_podcast_${podcast.id}" },
                            contentType = { "favorite_podcast_card" },
                        ) { podcast ->
                            PodcastGridCard(
                                podcast = podcast,
                                sourceKey = "library_favorites_podcast_${podcast.id}",
                                onOpenPodcast = onOpenPodcast,
                                onPlayPodcastLatest = onPlayPodcastLatest,
                                canToggleSubscribe = canToggleSubscribePodcast(podcast),
                                isSubscribed = isPodcastSubscribed(podcast),
                                onToggleSubscribe = onToggleSubscribePodcast,
                                deferColdLoad = isNavTransitioning,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 16.dp),
                            )
                        }
                        if (isPluginSource && isLoadingPluginPodcasts) {
                            item(
                                key = "favorites_podcasts_append_loading",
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
            }
        }
    }
}

@Composable
private fun FavoritesPrimaryActionButton(
    label: String,
    icon: ImageVector,
    testTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val baseTonal = weiloMochiButtonColors(style = MochiButtonStyle.Tonal)
    val buttonColors = remember(baseTonal, colors) {
        baseTonal.copy(
            container = colors.surfaceElevated,
            content = colors.brandPrimary,
            pressedContainer = colors.brandPrimary.copy(alpha = 0.12f),
            glow = colors.brandPrimary.copy(alpha = 0.18f),
        )
    }
    WeiloMochiButton(
        onClick = onClick,
        modifier = modifier.testTag(testTag),
        style = MochiButtonStyle.Tonal,
        minHeight = 44.dp,
        contentPadding = PaddingValues(horizontal = 16.dp),
        colors = buttonColors,
    ) {
        Image(
            painter = rememberVectorPainter(icon),
            contentDescription = null,
            colorFilter = ColorFilter.tint(colors.brandPrimary),
            modifier = Modifier.size(16.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = label,
            style = AmTheme.typography.headline,
            color = colors.brandPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun LibraryMusicFoldersScreen(
    activeServer: ServerConfig?,
    musicFolders: ImmutableList<MusicFolder> = persistentListOf(),
    currentPlayingSongId: String? = null,
    isPlaying: Boolean = false,
    onBack: () -> Unit,
    onSelectMusicFolder: (String?) -> Unit = {},
    localFolders: ImmutableList<LocalFolderStats> = persistentListOf(),
    localDirectoryListing: LocalDirectoryListing = LocalDirectoryListing(null, "", persistentListOf(), persistentListOf()),
    localFolderLocation: LocalFolderNavLocation = LocalFolderNavLocation(),
    localDirectorySortMode: LocalDirectorySortOrder = LocalDirectorySortOrder.Default,
    onSelectLocalFolderLocation: (LocalFolderNavLocation) -> Unit = {},
    onSetLocalDirectorySortMode: (LocalDirectorySortOrder) -> Unit = {},
    onLocateCurrentPlayingInLocalFolders: () -> Unit = {},
    onPlayLocalDirectory: (Boolean) -> Unit = {},
    onPlayLocalSongsAtIndex: (List<Song>, Int) -> Unit = { _, _ -> },
    onOpenLocalSourceManagement: () -> Unit = {},
    onScrollMinimizedChanged: (Boolean) -> Unit = {},
    handleSystemBack: Boolean = true,
    listState: LazyListState = rememberLazyListState(),
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val isNavTransitioning = LocalIsNavTransitioning.current
    val contextMenu = LocalAmContextMenuState.current
    val playlistActions = LocalPlaylistActions.current
    val songActions = LocalSongActions.current
    val isLocalFolder = activeServer?.isLocalFolder == true

    BindDockScrollMinimization(
        listState = listState,
        onScrollMinimizedChanged = onScrollMinimizedChanged,
        allowUpwardExpand = true,
    )
    val collapseState = rememberLargeTitleCollapseState(listState)

    val mergedLocalFolders = remember(isLocalFolder, activeServer?.primaryUrl, localFolders) {
        if (isLocalFolder && activeServer != null) {
            LocalFolderManifestCodec.mergeWithStats(
                rawPrimaryUrl = activeServer.primaryUrl,
                scannedStats = localFolders,
            ).toImmutableList()
        } else {
            persistentListOf()
        }
    }

    LibrarySubPageScaffold(
        pageTitle = "音乐文件夹",
        testTag = "library_subpage_music_folders",
        collapseState = collapseState,
        onBack = onBack,
        handleSystemBack = handleSystemBack,
        trailingTopBarAction = if (isLocalFolder) {
            { topBarBackdrop, canSampleBackdrop ->
                LiquidGlassButton(
                    onClick = onOpenLocalSourceManagement,
                    shape = AmShapes.Pill,
                    style = LiquidGlassStyle.CLEAR,
                    backdrop = topBarBackdrop,
                    canSampleBackdrop = canSampleBackdrop,
                    contentDescription = stringResource(R.string.local_browser_manage_sources),
                    minHeight = 36.dp,
                    contentPadding = PaddingValues(horizontal = 13.dp, vertical = 6.dp),
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .testTag("local_folder_manage_sources_button"),
                ) {
                    Text(
                        text = stringResource(R.string.local_browser_manage_sources),
                        style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.brandPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        } else {
            null
        },
        modifier = modifier,
    ) { contentPadding ->
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = contentPadding,
        ) {
            item(key = "subpage_large_title") {
                LibrarySubPageLargeTitle(
                    title = "音乐文件夹",
                    collapseState = collapseState,
                    bottomPadding = 10.dp,
                )
            }
            if (isLocalFolder) {
                localFolderBrowserItems(
                    listing = localDirectoryListing,
                    location = localFolderLocation,
                    sortMode = localDirectorySortMode,
                    localFolders = mergedLocalFolders,
                    currentPlayingSongId = currentPlayingSongId,
                    isPlaying = isPlaying,
                    canLocatePlaying = currentPlayingSongId != null,
                    deferColdLoad = isNavTransitioning,
                    onSelectBreadcrumb = onSelectLocalFolderLocation,
                    onEnterFolder = { node ->
                        onSelectLocalFolderLocation(
                            LocalFolderNavLocation(
                                rootId = node.rootId,
                                relativePath = node.relativePath,
                            ),
                        )
                    },
                    onToggleSortMode = onSetLocalDirectorySortMode,
                    onLocateCurrentPlaying = onLocateCurrentPlayingInLocalFolders,
                    onPlayCurrentDirectory = { onPlayLocalDirectory(false) },
                    onPlayDirectoryRecursive = { onPlayLocalDirectory(true) },
                    onPlaySongAtIndex = onPlayLocalSongsAtIndex,
                    onOpenSongMenu = { song, anchorY, anchorBounds ->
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
                        )
                    },
                    onOpenSourceManagement = onOpenLocalSourceManagement,
                )
            } else {
                item(key = "folder_all") {
                    val allSelected = activeServer?.musicFolderId == null
                    val allInteractionSource = remember { MutableInteractionSource() }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                            .clip(AmHardwareShapes.ListThumb)
                            .weiloTrackRowPressFeedback(
                                shape = AmHardwareShapes.ListThumb,
                                interactionSource = allInteractionSource,
                            )
                            .clickable(
                                interactionSource = allInteractionSource,
                                indication = null,
                            ) { onSelectMusicFolder(null) },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "全部音乐文件夹",
                            style = AmTheme.typography.body.copy(
                                fontWeight = if (allSelected) FontWeight.SemiBold else FontWeight.Normal,
                            ),
                            color = if (allSelected) colors.brandText else colors.labelPrimary,
                        )
                        if (allSelected) {
                            Image(
                                painter = rememberVectorPainter(WeiloMochiIcons.checkmark()),
                                contentDescription = null,
                                colorFilter = ColorFilter.tint(colors.brandText),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    AmHairlineDivider()
                }
                items(items = musicFolders, key = { it.id }) { folder ->
                    val selected = activeServer?.musicFolderId == folder.id
                    val folderInteractionSource = remember { MutableInteractionSource() }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                            .clip(AmHardwareShapes.ListThumb)
                            .weiloTrackRowPressFeedback(
                                shape = AmHardwareShapes.ListThumb,
                                interactionSource = folderInteractionSource,
                            )
                            .clickable(
                                interactionSource = folderInteractionSource,
                                indication = null,
                            ) { onSelectMusicFolder(folder.id) },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = folder.name,
                            style = AmTheme.typography.body.copy(
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            ),
                            color = if (selected) colors.brandText else colors.labelPrimary,
                        )
                        if (selected) {
                            Image(
                                painter = rememberVectorPainter(WeiloMochiIcons.checkmark()),
                                contentDescription = null,
                                colorFilter = ColorFilter.tint(colors.brandText),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    AmHairlineDivider()
                }
            }
        }
    }
}
