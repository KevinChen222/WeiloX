package com.amplayer.navidrome.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.RegisterAutomationScrollContainer
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.core.database.SearchUiResult
import com.amplayer.navidrome.core.designsystem.components.AmTopProgressiveScrim
import com.amplayer.navidrome.core.designsystem.components.LocalAmBottomChromePadding
import com.amplayer.navidrome.core.designsystem.components.LocalAmBrowseBackdropAllowed
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.PluginSearchType
import com.amplayer.navidrome.ui.common.LocalSongActions
import com.amplayer.navidrome.ui.common.shouldTriggerListPrefetch
import com.amplayer.navidrome.ui.navigation.BindDockBackdropScrollState
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.ui.navigation.RequestDockBackdropResampleOnChange
import com.amplayer.navidrome.ui.playlists.LocalPlaylistActions
import com.amplayer.navidrome.ui.plugin.PluginAuthTab
import com.amplayer.navidrome.ui.plugin.PluginSearchUiState
import com.amplayer.navidrome.ui.search.SearchBrowseContent
import com.amplayer.navidrome.ui.search.SearchScopeFilter
import com.amplayer.navidrome.ui.search.catalogActiveSearchItems
import com.amplayer.navidrome.ui.search.pluginActiveSearchItems
import com.amplayer.navidrome.ui.search.recentSearchesListItems
import java.util.Locale
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.collections.immutable.persistentMapOf
import ui.feice.mochi.basic.Text

/**
 * Search screen coordinated with the split Liquid Glass bottom dock Search Bar, delegating browse
 * and active search surfaces to `com.amplayer.navidrome.ui.search`:
 * - [SearchBrowseContent] & [catalogActiveSearchItems] (Subsonic `search3` / offline `FTS4`)
 * - [pluginActiveSearchItems] (plugin multi-tab, podcasts & custom search tabs)
 * - [recentSearchesListItems]
 */
@Composable
fun SearchScreen(
    activeServer: ServerConfig?,
    searchQuery: String,
    isSearchActive: Boolean,
    onSearchQueryChange: (String) -> Unit,
    onCommitSearch: (String) -> Unit,
    recentSearches: ImmutableList<String>,
    onClearRecentSearches: () -> Unit,
    searchState: SearchUiResult,
    genres: ImmutableList<Genre>,
    sampleAlbums: ImmutableList<Album>,
    genreCoverArtIds: ImmutableMap<String, String> = persistentMapOf(),
    onEnsureGenreCovers: (List<String>) -> Unit = {},
    currentPlayingSongId: String?,
    isPlaying: Boolean,
    onOpenSettings: (() -> Unit)? = null,
    onOpenGenre: (String) -> Unit,
    onOpenAlbum: (Album) -> Unit,
    onOpenArtist: (Artist) -> Unit,
    onPlaySong: (Song) -> Unit,
    onPlayAlbumQuick: (Album, AlbumQuickPlayMode) -> Unit,
    onPlayNextSong: (Song) -> Unit = LocalSongActions.current::playNext,
    onPlayLaterSong: (Song) -> Unit = LocalSongActions.current::playLater,
    listState: LazyListState = rememberLazyListState(),
    modifier: Modifier = Modifier,
    pluginSearchState: PluginSearchUiState = PluginSearchUiState(),
    onSelectPluginSearchType: (PluginSearchType) -> Unit = {},
    onSelectPluginCustomSearchTab: (String) -> Unit = {},
    onLoadMorePluginSearch: () -> Unit = {},
    onOpenPlaylist: (Playlist) -> Unit = {},
    onOpenPodcast: (Podcast) -> Unit = {},
    onPlayPodcastEpisode: (Song) -> Unit = onPlaySong,
    onPlayPodcastLatest: (Podcast) -> Unit = {},
    canToggleSubscribePodcast: (Podcast) -> Boolean = { false },
    isPodcastSubscribed: (Podcast) -> Boolean = { it.subscribed },
    onToggleSubscribePodcast: ((Podcast) -> Unit)? = null,
    onOpenPluginAuth: ((PluginAuthTab?) -> Unit)? = null,
) {
    val colors = AmTheme.colors
    val activeSearchListState = rememberLazyListState()
    var scopeFilter by rememberSaveable { mutableStateOf(SearchScopeFilter.ALL) }
    val latestOnSearchQueryChange by rememberUpdatedState(onSearchQueryChange)
    LaunchedEffect(isSearchActive) {
        if (!isSearchActive && searchQuery.isNotEmpty()) {
            latestOnSearchQueryChange("")
        }
    }
    RegisterAutomationScrollContainer(
        containerId = "search",
        listState = if (isSearchActive) activeSearchListState else listState,
    )

    val genreCoverLookup = remember(activeServer?.id, genreCoverArtIds, sampleAlbums) {
        buildGenreCoverLookup(
            activeServerId = activeServer?.id,
            genreCoverArtIds = genreCoverArtIds,
            sampleAlbums = sampleAlbums,
        )
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .testTag("search_screen")
            .background(colors.bgCanvas),
    ) {
        AnimatedContent(
            targetState = isSearchActive,
            transitionSpec = {
                fadeIn(animationSpec = tween(durationMillis = 200)) togetherWith
                    fadeOut(animationSpec = tween(durationMillis = 150))
            },
            label = "search_browse_active_crossfade",
        ) { active ->
            if (!active) {
                SearchBrowseContent(
                    activeServer = activeServer,
                    genres = genres,
                    genreCoverLookup = genreCoverLookup,
                    onEnsureGenreCovers = onEnsureGenreCovers,
                    listState = listState,
                    isPageActive = !isSearchActive,
                    onOpenSettings = onOpenSettings,
                    onOpenGenre = onOpenGenre,
                )
            } else {
                SearchActiveContent(
                    activeServer = activeServer,
                    searchQuery = searchQuery,
                    scopeFilter = scopeFilter,
                    onScopeFilterChange = { scopeFilter = it },
                    onSearchQueryChange = onSearchQueryChange,
                    onCommitSearch = onCommitSearch,
                    recentSearches = recentSearches,
                    onClearRecentSearches = onClearRecentSearches,
                    searchState = searchState,
                    currentPlayingSongId = currentPlayingSongId,
                    isPlaying = isPlaying,
                    listState = activeSearchListState,
                    onOpenAlbum = onOpenAlbum,
                    onOpenArtist = onOpenArtist,
                    onPlaySong = onPlaySong,
                    onPlayAlbumQuick = onPlayAlbumQuick,
                    onPlayNextSong = onPlayNextSong,
                    onPlayLaterSong = onPlayLaterSong,
                    pluginSearchState = pluginSearchState,
                    onSelectPluginSearchType = onSelectPluginSearchType,
                    onSelectPluginCustomSearchTab = onSelectPluginCustomSearchTab,
                    onLoadMorePluginSearch = onLoadMorePluginSearch,
                    onOpenPlaylist = onOpenPlaylist,
                    onOpenPodcast = onOpenPodcast,
                    onPlayPodcastEpisode = onPlayPodcastEpisode,
                    onPlayPodcastLatest = onPlayPodcastLatest,
                    canToggleSubscribePodcast = canToggleSubscribePodcast,
                    isPodcastSubscribed = isPodcastSubscribed,
                    onToggleSubscribePodcast = onToggleSubscribePodcast,
                    onOpenPluginAuth = onOpenPluginAuth,
                )
            }
        }
    }
}

@Composable
private fun SearchActiveContent(
    activeServer: ServerConfig?,
    searchQuery: String,
    scopeFilter: SearchScopeFilter,
    onScopeFilterChange: (SearchScopeFilter) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onCommitSearch: (String) -> Unit,
    recentSearches: ImmutableList<String>,
    onClearRecentSearches: () -> Unit,
    searchState: SearchUiResult,
    currentPlayingSongId: String?,
    isPlaying: Boolean,
    listState: LazyListState,
    onOpenAlbum: (Album) -> Unit,
    onOpenArtist: (Artist) -> Unit,
    onPlaySong: (Song) -> Unit,
    onPlayAlbumQuick: (Album, AlbumQuickPlayMode) -> Unit,
    onPlayNextSong: (Song) -> Unit,
    onPlayLaterSong: (Song) -> Unit,
    pluginSearchState: PluginSearchUiState,
    onSelectPluginSearchType: (PluginSearchType) -> Unit,
    onSelectPluginCustomSearchTab: (String) -> Unit,
    onLoadMorePluginSearch: () -> Unit,
    onOpenPlaylist: (Playlist) -> Unit,
    onOpenPodcast: (Podcast) -> Unit,
    onPlayPodcastEpisode: (Song) -> Unit,
    onPlayPodcastLatest: (Podcast) -> Unit,
    canToggleSubscribePodcast: (Podcast) -> Boolean,
    isPodcastSubscribed: (Podcast) -> Boolean,
    onToggleSubscribePodcast: ((Podcast) -> Unit)?,
    onOpenPluginAuth: ((PluginAuthTab?) -> Unit)? = null,
) {
    val colors = AmTheme.colors
    val bottomClearance = LocalAmBottomChromePadding.current
    val contextMenu = LocalAmContextMenuState.current
    val playlistActions = LocalPlaylistActions.current
    val songActions = LocalSongActions.current
    val density = LocalDensity.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current

    val imeBottomDp = with(density) { WindowInsets.ime.getBottom(this).toDp() }
    val isImeVisible by rememberUpdatedState(imeBottomDp > 48.dp)
    val dismissKeyboard: () -> Unit by rememberUpdatedState {
        focusManager.clearFocus(force = false)
        keyboardController?.hide()
        Unit
    }
    val listBottomPadding = maxOf(imeBottomDp + 80.dp, bottomClearance + 16.dp)

    BindDockBackdropScrollState(listState)
    RequestDockBackdropResampleOnChange(
        searchQuery.isBlank(),
        scopeFilter,
        pluginSearchState.activeType,
        pluginSearchState.activeCustomTabId,
        searchState.isLoading,
        pluginSearchState.isLoadingInitial,
    )

    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress }
            .collect { scrolling ->
                if (scrolling && isImeVisible) {
                    dismissKeyboard()
                }
            }
    }

    val isPluginSearch = activeServer?.isPlugin == true && searchQuery.isNotBlank()
    val latestOnLoadMorePluginSearch by rememberUpdatedState(onLoadMorePluginSearch)
    val latestPluginState by rememberUpdatedState(pluginSearchState)
    LaunchedEffect(listState, isPluginSearch) {
        if (!isPluginSearch) return@LaunchedEffect
        snapshotFlow {
            val layout = listState.layoutInfo
            val lastVisible = layout.visibleItemsInfo.lastOrNull()?.index ?: -1
            lastVisible to layout.totalItemsCount
        }.distinctUntilChanged().collect { (lastVisible, total) ->
            val state = latestPluginState
            if (
                shouldTriggerListPrefetch(lastVisibleIndex = lastVisible, totalItemsCount = total, threshold = 4) &&
                !state.isLoadingInitial &&
                !state.isLoadingMore &&
                !state.isCurrentTabEnd() &&
                state.hasLoadedCurrentTab()
            ) {
                latestOnLoadMorePluginSearch()
            }
        }
    }

    val topBarBackdrop = rememberLiquidBackdrop()
    val browseBackdropAllowed = LocalAmBrowseBackdropAllowed.current
    val isNavTransitioning = LocalIsNavTransitioning.current
    val topBarBackdropEnabled = browseBackdropAllowed()
    val topBarMaxRecordHeightProvider = rememberTopChromeBackdropMaxRecordHeightPxProvider()
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.bgCanvas),
    ) {
    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .liquidGlassSource(
                backdrop = topBarBackdrop,
                enabled = topBarBackdropEnabled,
                freezeRecording = { isNavTransitioning },
                maxRecordHeightPxProvider = topBarMaxRecordHeightProvider,
            )
            .background(colors.bgCanvas)
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(
                        requireUnconsumed = false,
                        pass = PointerEventPass.Final,
                    )
                    val downPosition = down.position
                    val touchSlop = viewConfiguration.touchSlop
                    var movedBeyondSlop = false
                    var upConsumedByChild = false
                    while (true) {
                        val event = awaitPointerEvent(pass = PointerEventPass.Final)
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if ((change.position - downPosition).getDistance() > touchSlop) {
                            movedBeyondSlop = true
                        }
                        if (!change.pressed) {
                            upConsumedByChild = change.isConsumed
                            break
                        }
                    }
                    if (!movedBeyondSlop && !upConsumedByChild && isImeVisible) {
                        dismissKeyboard()
                    }
                }
            }
            .testTag("search_active_list"),
        contentPadding = PaddingValues(top = statusBarTop + 36.dp, bottom = listBottomPadding),
    ) {
        if (activeServer == null) {
            item(key = "search_active_no_server", contentType = "search_status") {
                Text(
                    text = stringResource(R.string.bm_search_connect_prompt),
                    style = AmTheme.typography.subhead,
                    color = colors.labelSecondary,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
                )
            }
        } else if (searchQuery.isBlank()) {
            recentSearchesListItems(
                activeServer = activeServer,
                recentSearches = recentSearches,
                pluginSearchState = pluginSearchState,
                onClearRecentSearches = onClearRecentSearches,
                onSelectTerm = { term ->
                    onSearchQueryChange(term)
                    onCommitSearch(term)
                    dismissKeyboard()
                },
            )
        } else if (activeServer.isPlugin) {
            pluginActiveSearchItems(
                colors = colors,
                activeServer = activeServer,
                searchQuery = searchQuery,
                pluginSearchState = pluginSearchState,
                currentPlayingSongId = currentPlayingSongId,
                isPlaying = isPlaying,
                dismissKeyboard = dismissKeyboard,
                onSearchQueryChange = onSearchQueryChange,
                onCommitSearch = onCommitSearch,
                onSelectPluginSearchType = onSelectPluginSearchType,
                onSelectPluginCustomSearchTab = onSelectPluginCustomSearchTab,
                onLoadMorePluginSearch = onLoadMorePluginSearch,
                onOpenAlbum = onOpenAlbum,
                onOpenArtist = onOpenArtist,
                onPlaySong = onPlaySong,
                onPlayAlbumQuick = onPlayAlbumQuick,
                onPlayNextSong = onPlayNextSong,
                onPlayLaterSong = onPlayLaterSong,
                onOpenPlaylist = onOpenPlaylist,
                onOpenPodcast = onOpenPodcast,
                onPlayPodcastEpisode = onPlayPodcastEpisode,
                onPlayPodcastLatest = onPlayPodcastLatest,
                canToggleSubscribePodcast = canToggleSubscribePodcast,
                isPodcastSubscribed = isPodcastSubscribed,
                onToggleSubscribePodcast = onToggleSubscribePodcast,
                onOpenPluginAuth = onOpenPluginAuth,
            )
        } else {
            catalogActiveSearchItems(
                colors = colors,
                activeServer = activeServer,
                searchQuery = searchQuery,
                scopeFilter = scopeFilter,
                onScopeFilterChange = onScopeFilterChange,
                searchState = searchState,
                currentPlayingSongId = currentPlayingSongId,
                isPlaying = isPlaying,
                contextMenu = contextMenu,
                playlistActions = playlistActions,
                songActions = songActions,
                dismissKeyboard = dismissKeyboard,
                onCommitSearch = onCommitSearch,
                onOpenAlbum = onOpenAlbum,
                onOpenArtist = onOpenArtist,
                onPlaySong = onPlaySong,
                onPlayAlbumQuick = onPlayAlbumQuick,
                onPlayNextSong = onPlayNextSong,
                onPlayLaterSong = onPlayLaterSong,
            )
        }
    }

    AmTopProgressiveScrim(
        modifier = Modifier
            .align(Alignment.TopCenter)
            .fillMaxWidth()
            .height(statusBarTop + 30.dp),
        baseColor = colors.bgCanvas,
        backdrop = topBarBackdrop,
        enableProgressiveBlur = topBarBackdropEnabled,
    )
    }
}

/**
 * Builds a genre-name (trimmed lowercase) -> [SubsonicCoverRequest] map using only albums/songs
 * that genuinely belong to each genre. Never falls back to unrelated albums.
 */
internal fun buildGenreCoverLookup(
    activeServerId: ServerId?,
    genreCoverArtIds: Map<String, String>,
    sampleAlbums: List<Album>,
    tier: CoverArtTier = CoverArtTier.THUMBNAIL_240,
): Map<String, SubsonicCoverRequest> = buildMap {
    if (activeServerId != null) {
        genreCoverArtIds.forEach { (rawGenre, rawCoverArtId) ->
            val key = rawGenre.trim().lowercase(Locale.ROOT)
            val coverArtId = rawCoverArtId.trim()
            if (key.isNotEmpty() && coverArtId.isNotEmpty()) {
                put(key, SubsonicCoverRequest(activeServerId, coverArtId, tier))
            }
        }
    }
    sampleAlbums.forEach { album ->
        if (activeServerId != null && album.serverId != activeServerId) return@forEach
        val coverRequest = SubsonicCoverRequest.from(album, tier) ?: return@forEach
        album.genres.forEach { rawGenre ->
            val key = rawGenre.trim().lowercase(Locale.ROOT)
            if (key.isNotEmpty()) {
                putIfAbsent(key, coverRequest)
            }
        }
    }
}
