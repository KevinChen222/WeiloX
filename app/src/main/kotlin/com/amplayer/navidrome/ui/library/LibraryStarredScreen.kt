package com.amplayer.navidrome.ui.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.RegisterAutomationScrollContainer
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.core.designsystem.components.rememberAmHaptics
import com.amplayer.navidrome.core.designsystem.components.rememberLargeTitleCollapseState
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.ui.FavoritesCategory
import com.amplayer.navidrome.ui.LibrarySubPageLargeTitle
import com.amplayer.navidrome.ui.LibrarySubPageScaffold
import com.amplayer.navidrome.ui.common.LocalSongActions
import com.amplayer.navidrome.ui.common.shouldTriggerListPrefetch
import com.amplayer.navidrome.ui.navigation.BindDockScrollMinimization
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.ui.navigation.RequestDockBackdropResampleOnChange
import com.amplayer.navidrome.ui.playlists.LocalPlaylistActions
import com.amplayer.navidrome.ui.plugin.PluginCustomLibrarySectionState
import com.amplayer.navidrome.ui.plugin.PluginLibrarySignInCard
import com.amplayer.navidrome.ui.plugin.pluginCustomLibrarySectionGridItems
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.flow.distinctUntilChanged

@Composable
internal fun LibraryStarredScreen(
    content: StarredLibraryContent,
    actions: StarredLibraryActions,
    pluginState: StarredPluginState? = null,
    pluginActions: StarredPluginActions? = null,
    onScrollMinimizedChanged: (Boolean) -> Unit = {},
    handleSystemBack: Boolean = true,
    gridState: LazyGridState = rememberLazyGridState(),
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val isNavTransitioning = LocalIsNavTransitioning.current
    val contextMenu = LocalAmContextMenuState.current
    val playlistActions = LocalPlaylistActions.current
    val songActions = LocalSongActions.current
    val appMenuBackdrop = LocalLiquidBackdrop.current
    val haptics = rememberAmHaptics()

    val favoriteCustomSections = pluginState?.favoriteCustomSections ?: persistentListOf()
    val customSectionStates = pluginState?.customSectionStates ?: persistentMapOf()
    val showPodcastsTab = pluginState?.showPodcastsTab == true
    val visibleBuiltInCategories = remember(showPodcastsTab) {
        resolveVisibleStarredCategories(showPodcastsTab)
    }
    var selectedCustomSectionId by rememberSaveable { mutableStateOf<String?>(null) }
    val activeCustomSection = remember(selectedCustomSectionId, favoriteCustomSections) {
        selectedCustomSectionId?.let { id -> favoriteCustomSections.firstOrNull { it.id == id } }
    }
    val effectiveSelectedCategory = resolveEffectiveStarredCategory(
        selectedCategory = content.selectedCategory,
        showPodcastsTab = showPodcastsTab,
    )

    LaunchedEffect(showPodcastsTab, content.selectedCategory) {
        if (!showPodcastsTab && content.selectedCategory == FavoritesCategory.PODCASTS) {
            actions.onSelectCategory(FavoritesCategory.SONGS)
        }
    }
    LaunchedEffect(favoriteCustomSections, selectedCustomSectionId) {
        if (selectedCustomSectionId != null && favoriteCustomSections.none { it.id == selectedCustomSectionId }) {
            selectedCustomSectionId = null
        }
    }
    LaunchedEffect(activeCustomSection?.id) {
        activeCustomSection?.let { pluginActions?.onEnsureCustomSectionLoaded?.invoke(it, false) }
    }
    LaunchedEffect(Unit) {
        actions.onEnsureFresh()
    }

    LaunchedEffect(
        gridState,
        pluginState != null,
        pluginState?.isLoggedIn,
        pluginState?.showSignInPrompt,
        effectiveSelectedCategory,
        activeCustomSection?.id,
        content.songs.size,
        content.albums.size,
        content.artists.size,
        pluginState?.podcastsSlice?.items?.size,
        pluginState?.songsSlice?.hasMore,
        pluginState?.songsSlice?.isLoading,
        pluginState?.albumsSlice?.hasMore,
        pluginState?.albumsSlice?.isLoading,
        pluginState?.artistsSlice?.hasMore,
        pluginState?.artistsSlice?.isLoading,
        pluginState?.podcastsSlice?.hasMore,
        pluginState?.podcastsSlice?.isLoading,
        customSectionStates,
    ) {
        if (pluginState == null || pluginActions == null) return@LaunchedEffect
        val spec = resolveStarredPaginationSpec(
            pluginState = pluginState,
            effectiveCategory = effectiveSelectedCategory,
            activeCustomSection = activeCustomSection,
        )
        if (!spec.canLoadMore) return@LaunchedEffect
        snapshotFlow {
            val info = gridState.layoutInfo
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            lastVisible to info.totalItemsCount
        }.distinctUntilChanged().collect { (lastVisible, total) ->
            if (spec.canLoadMore && shouldTriggerListPrefetch(lastVisibleIndex = lastVisible, totalItemsCount = total, threshold = spec.threshold)) {
                when (spec.target) {
                    StarredLoadMoreTarget.CUSTOM_SECTION -> activeCustomSection?.let(pluginActions.onLoadMoreCustomSection)
                    StarredLoadMoreTarget.SONGS -> pluginActions.onLoadMoreSongs()
                    StarredLoadMoreTarget.ALBUMS -> pluginActions.onLoadMoreAlbums()
                    StarredLoadMoreTarget.ARTISTS -> pluginActions.onLoadMoreArtists()
                    StarredLoadMoreTarget.PODCASTS -> pluginActions.onLoadMorePodcasts()
                    StarredLoadMoreTarget.NONE -> Unit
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
    RequestDockBackdropResampleOnChange(currentTabKey)
    val collapseState = rememberLargeTitleCollapseState(gridState)
    RegisterAutomationScrollContainer("library.starred", gridState = gridState, collapseState = collapseState)

    val pageTitle = stringResource(R.string.favorites_title)
    val songsTabLabel = stringResource(R.string.favorites_tab_songs)
    val albumsTabLabel = stringResource(R.string.favorites_tab_albums)
    val artistsTabLabel = stringResource(R.string.favorites_tab_artists)
    val podcastsTabLabel = stringResource(R.string.favorites_tab_podcasts)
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
    val summaryText = if (activeCustomSection != null) {
        val secState = customSectionStates[activeCustomSection.id] ?: PluginCustomLibrarySectionState()
        stringResource(
            R.string.plugin_custom_section_items_count,
            secState.displayCountFor(activeCustomSection.itemType),
        )
    } else {
        when (effectiveSelectedCategory) {
            FavoritesCategory.SONGS -> {
                val count = maxOf(pluginState?.effectiveLikedSongCount ?: content.songs.size, content.songs.size)
                pluralStringResource(R.plurals.favorites_songs_count_plural, count, count)
            }
            FavoritesCategory.ALBUMS -> pluralStringResource(R.plurals.favorites_albums_count_plural, content.albums.size, content.albums.size)
            FavoritesCategory.ARTISTS -> pluralStringResource(R.plurals.favorites_artists_count_plural, content.artists.size, content.artists.size)
            FavoritesCategory.PODCASTS -> {
                val count = pluginState?.podcastsSlice?.items?.size ?: 0
                pluralStringResource(R.plurals.favorites_podcasts_count_plural, count, count)
            }
        }
    }
    val renderCtx = StarredGridRenderContext(
        isNavTransitioning = isNavTransitioning,
        contextMenu = contextMenu,
        playlistActions = playlistActions,
        songActions = songActions,
        appMenuBackdrop = appMenuBackdrop,
        haptics = haptics,
        playAllLabel = stringResource(R.string.favorites_play_all),
        shuffleAllLabel = stringResource(R.string.favorites_shuffle_all),
        unstarLabel = stringResource(R.string.favorites_action_unstar),
        starLabel = stringResource(R.string.favorites_action_star),
        openArtistLabel = stringResource(R.string.favorites_action_open_artist),
        moreActionsLabel = stringResource(R.string.favorites_more_actions),
        filledStarIcon = WeiloMochiIcons.star(selected = true),
        artistNameStyle = AmTheme.typography.body.copy(color = colors.labelPrimary),
        artistCountStyle = AmTheme.typography.caption1.tabularNumbers.copy(color = colors.labelSecondary),
        monogramStyle = AmTheme.typography.headline.copy(color = colors.brandText),
    )

    LibrarySubPageScaffold(
        pageTitle = pageTitle,
        testTag = "library_subpage_starred",
        collapseState = collapseState,
        onBack = actions.onBack,
        handleSystemBack = handleSystemBack,
        modifier = modifier,
    ) { contentPadding ->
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
                StarredCategorySelectorHeader(
                    visibleBuiltInCategories = visibleBuiltInCategories,
                    favoriteCustomSections = favoriteCustomSections,
                    allTabLabels = allTabLabels,
                    selectedTabIndex = selectedTabIndex,
                    summaryText = summaryText,
                    onSelectBuiltInCategory = { category ->
                        selectedCustomSectionId = null
                        actions.onSelectCategory(category)
                    },
                    onSelectCustomSection = { section ->
                        selectedCustomSectionId = section.id
                        pluginActions?.onEnsureCustomSectionLoaded?.invoke(section, false)
                    },
                )
            }

            if (activeCustomSection != null && pluginState != null && pluginActions != null) {
                val secState = customSectionStates[activeCustomSection.id]
                    ?: PluginCustomLibrarySectionState()
                pluginCustomLibrarySectionGridItems(
                    section = activeCustomSection,
                    sectionState = secState,
                    showPluginSignInPrompt = pluginState.showSignInPrompt,
                    currentPlayingSongId = content.currentPlayingSongId,
                    isPlaying = content.isPlaying,
                    canToggleSubscribePodcast = pluginActions.canToggleSubscribePodcast,
                    isPodcastSubscribed = pluginActions.isPodcastSubscribed,
                    onRetry = { pluginActions.onEnsureCustomSectionLoaded(activeCustomSection, true) },
                    onPlaySongsAtIndex = actions.onPlaySongsAtIndex,
                    onPlayPodcastEpisode = pluginActions.onPlayPodcastEpisode,
                    onOpenAlbum = actions.onOpenAlbum,
                    onOpenAlbumWithAnchor = actions.onOpenAlbumWithAnchor,
                    onPlayAlbumQuick = actions.onPlayAlbumQuick,
                    onOpenArtist = actions.onOpenArtist,
                    onOpenPlaylist = pluginActions.onOpenPlaylist,
                    onPlayPlaylistQuick = pluginActions.onPlayPlaylistQuick,
                    onPlayPlaylistNext = pluginActions.onPlayPlaylistNext,
                    onPlayPlaylistLater = pluginActions.onPlayPlaylistLater,
                    onOpenPodcast = pluginActions.onOpenPodcast,
                    onPlayPodcastLatest = pluginActions.onPlayPodcastLatest,
                    onToggleSubscribePodcast = pluginActions.onToggleSubscribePodcast,
                    onOpenPluginAuth = pluginActions.onOpenPluginAuthWithTab,
                )
            } else if (pluginState?.showSignInPrompt == true && pluginActions?.onOpenPluginAuth != null) {
                item(
                    key = "favorites_plugin_signin",
                    span = { GridItemSpan(maxLineSpan) },
                ) {
                    PluginLibrarySignInCard(
                        onSignIn = pluginActions.onOpenPluginAuth,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            } else when (effectiveSelectedCategory) {
                FavoritesCategory.SONGS -> starredSongsGridItems(
                    songs = content.songs,
                    currentPlayingSongId = content.currentPlayingSongId,
                    isPlaying = content.isPlaying,
                    pluginSlice = pluginState?.songsSlice,
                    onRetry = pluginActions?.onRetrySongs,
                    onOpenPluginAuth = pluginActions?.onOpenPluginAuthWithTab,
                    onPlaySongsAtIndex = actions.onPlaySongsAtIndex,
                    ctx = renderCtx,
                )

                FavoritesCategory.ALBUMS -> starredAlbumsGridItems(
                    albums = content.albums,
                    pluginSlice = pluginState?.albumsSlice,
                    actions = actions,
                    onRetry = pluginActions?.onRetryAlbums,
                    onOpenPluginAuth = pluginActions?.onOpenPluginAuthWithTab,
                    ctx = renderCtx,
                )

                FavoritesCategory.ARTISTS -> starredArtistsGridItems(
                    artists = content.artists,
                    pluginSlice = pluginState?.artistsSlice,
                    actions = actions,
                    onRetry = pluginActions?.onRetryArtists,
                    onOpenPluginAuth = pluginActions?.onOpenPluginAuthWithTab,
                    ctx = renderCtx,
                )

                FavoritesCategory.PODCASTS -> starredPodcastsGridItems(
                    pluginSlice = pluginState?.podcastsSlice,
                    pluginActions = pluginActions,
                    isNavTransitioning = isNavTransitioning,
                )
            }
        }
    }
}
