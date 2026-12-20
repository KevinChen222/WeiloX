package com.amplayer.navidrome.ui.library

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.contextmenu.AmContextMenuAlbumPreview
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.core.contextmenu.amContextMenuAnchorTrigger
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.AmNowPlayingEqualizerBars
import com.amplayer.navidrome.core.designsystem.components.rememberAmHaptics
import com.amplayer.navidrome.core.designsystem.components.rememberLargeTitleCollapseState
import com.amplayer.navidrome.core.designsystem.cover.AmCoverArtwork
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiChip
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiChipGroup
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSegmentedControl
import com.amplayer.navidrome.core.designsystem.mochi.weiloTrackRowPressFeedback
import com.amplayer.navidrome.core.designsystem.theme.AmArtworkRadii
import com.amplayer.navidrome.core.designsystem.theme.AmHardwareShapes
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.PluginLibrarySectionSpec
import com.amplayer.navidrome.ui.AlbumQuickPlayMode
import com.amplayer.navidrome.ui.FavoritesCategory
import com.amplayer.navidrome.ui.LibraryGridAlbumCard
import com.amplayer.navidrome.ui.LibrarySubPageLargeTitle
import com.amplayer.navidrome.ui.LibrarySubPageScaffold
import com.amplayer.navidrome.ui.common.AmTrackMoreButton
import com.amplayer.navidrome.ui.common.ArtistAvatarArtwork
import com.amplayer.navidrome.ui.common.LocalSongActions
import com.amplayer.navidrome.ui.common.TrackSwipeActionRow
import com.amplayer.navidrome.ui.common.rateSongCallbackFor
import com.amplayer.navidrome.ui.common.PluginAndPodcastIcons
import com.amplayer.navidrome.ui.formatLibraryGridAlbumSubtitle
import com.amplayer.navidrome.ui.navigation.AlbumZoomAnchor
import com.amplayer.navidrome.ui.navigation.BindDockScrollMinimization
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.ui.navigation.RequestDockBackdropResampleOnChange
import com.amplayer.navidrome.ui.playlists.LocalPlaylistActions
import com.amplayer.navidrome.ui.plugin.PluginAuthTab
import com.amplayer.navidrome.ui.plugin.PluginCustomLibrarySectionState
import com.amplayer.navidrome.ui.plugin.PluginErrorBanner
import com.amplayer.navidrome.ui.plugin.PluginErrorRemediation
import com.amplayer.navidrome.ui.plugin.PluginLibrarySignInCard
import com.amplayer.navidrome.ui.plugin.PodcastGridCard
import com.amplayer.navidrome.ui.plugin.pluginCustomLibrarySectionGridItems
import com.amplayer.navidrome.ui.showAlbumMenu
import com.amplayer.navidrome.ui.showFavoriteArtistMenu
import com.amplayer.navidrome.ui.showSongMenu
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.flow.distinctUntilChanged
import ui.feice.mochi.basic.MochiEmptyState
import ui.feice.mochi.basic.Text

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
    pluginSongsError: String? = null,
    pluginSongsRemediation: PluginErrorRemediation? = null,
    onRetryPluginSongs: (() -> Unit)? = null,
    onLoadMorePluginSongs: () -> Unit = {},
    hasMorePluginAlbums: Boolean = false,
    isLoadingPluginAlbums: Boolean = false,
    pluginAlbumsError: String? = null,
    pluginAlbumsRemediation: PluginErrorRemediation? = null,
    onRetryPluginAlbums: (() -> Unit)? = null,
    onLoadMorePluginAlbums: () -> Unit = {},
    hasMorePluginArtists: Boolean = false,
    isLoadingPluginArtists: Boolean = false,
    pluginArtistsError: String? = null,
    pluginArtistsRemediation: PluginErrorRemediation? = null,
    onRetryPluginArtists: (() -> Unit)? = null,
    onLoadMorePluginArtists: () -> Unit = {},
    subscribedPodcasts: ImmutableList<Podcast> = persistentListOf(),
    supportsPodcasts: Boolean = false,
    hasMorePluginPodcasts: Boolean = false,
    isLoadingPluginPodcasts: Boolean = false,
    pluginPodcastsError: String? = null,
    pluginPodcastsRemediation: PluginErrorRemediation? = null,
    onRetryPluginPodcasts: (() -> Unit)? = null,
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
    RequestDockBackdropResampleOnChange(currentTabKey)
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
                                WeiloMochiActivityIndicator(size = 24.dp, color = colors.brandPrimary)
                            }
                        }
                    } else if (starredSongs.isEmpty() && isPluginSource && pluginSongsError != null) {
                        item(
                            key = "favorites_error_songs",
                            span = { GridItemSpan(maxLineSpan) },
                        ) {
                            PluginErrorBanner(
                                message = pluginSongsError,
                                remediation = pluginSongsRemediation,
                                onRetry = onRetryPluginSongs,
                                onOpenPluginAuth = onOpenPluginAuthWithTab,
                                modifier = Modifier.padding(top = 8.dp),
                            )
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
                                    WeiloMochiIcon(spec = WeiloMochiIcons.Star, selected = false, size = 40.dp)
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
                                    onRateSong = songActions.rateSongCallbackFor(song),
                                )
                            }
                            Column(modifier = Modifier.fillMaxWidth()) {
                                TrackSwipeActionRow(
                                    itemKey = "fav_song_${index}_${song.id}",
                                    song = song,
                                    onPlayNext = { songActions.playNext(song) },
                                    onPlayLater = { songActions.playLater(song) },
                                    onToggleFavorite = { songActions.toggleStar(song) },
                                    onAddToPlaylist = { playlistActions.add(listOf(song)) },
                                ) {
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
                                    WeiloMochiActivityIndicator(size = 20.dp, color = colors.brandPrimary)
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
                                WeiloMochiActivityIndicator(size = 24.dp, color = colors.brandPrimary)
                            }
                        }
                    } else if (starredAlbums.isEmpty() && isPluginSource && pluginAlbumsError != null) {
                        item(
                            key = "favorites_error_albums",
                            span = { GridItemSpan(maxLineSpan) },
                        ) {
                            PluginErrorBanner(
                                message = pluginAlbumsError,
                                remediation = pluginAlbumsRemediation,
                                onRetry = onRetryPluginAlbums,
                                onOpenPluginAuth = onOpenPluginAuthWithTab,
                                modifier = Modifier.padding(top = 8.dp),
                            )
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
                                    WeiloMochiIcon(spec = WeiloMochiIcons.Star, selected = false, size = 40.dp)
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
                                    WeiloMochiActivityIndicator(size = 20.dp, color = colors.brandPrimary)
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
                                WeiloMochiActivityIndicator(size = 24.dp, color = colors.brandPrimary)
                            }
                        }
                    } else if (starredArtists.isEmpty() && isPluginSource && pluginArtistsError != null) {
                        item(
                            key = "favorites_error_artists",
                            span = { GridItemSpan(maxLineSpan) },
                        ) {
                            PluginErrorBanner(
                                message = pluginArtistsError,
                                remediation = pluginArtistsRemediation,
                                onRetry = onRetryPluginArtists,
                                onOpenPluginAuth = onOpenPluginAuthWithTab,
                                modifier = Modifier.padding(top = 8.dp),
                            )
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
                                    WeiloMochiIcon(spec = WeiloMochiIcons.Star, selected = false, size = 40.dp)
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
                                    WeiloMochiActivityIndicator(size = 20.dp, color = colors.brandPrimary)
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
                                WeiloMochiActivityIndicator(size = 24.dp, color = colors.brandPrimary)
                            }
                        }
                    } else if (subscribedPodcasts.isEmpty() && isPluginSource && pluginPodcastsError != null) {
                        item(
                            key = "favorites_error_podcasts",
                            span = { GridItemSpan(maxLineSpan) },
                        ) {
                            PluginErrorBanner(
                                message = pluginPodcastsError,
                                remediation = pluginPodcastsRemediation,
                                onRetry = onRetryPluginPodcasts,
                                onOpenPluginAuth = onOpenPluginAuthWithTab,
                                modifier = Modifier.padding(top = 8.dp),
                            )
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
                                    WeiloMochiIcon(spec = PluginAndPodcastIcons.Podcast, selected = false, size = 40.dp)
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
                                    WeiloMochiActivityIndicator(size = 20.dp, color = colors.brandPrimary)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
