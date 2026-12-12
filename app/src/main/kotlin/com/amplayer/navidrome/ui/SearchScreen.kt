package com.amplayer.navidrome.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.ui.res.stringResource
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiChip
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiChipGroup
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSegmentedControl
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiTrackListSkeleton
import com.amplayer.navidrome.core.designsystem.mochi.weiloCardPressFeedback
import com.amplayer.navidrome.core.designsystem.mochi.weiloTrackRowPressFeedback
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiEmptyState
import ui.feice.mochi.effect.content.MochiBlurText
import ui.feice.mochi.effect.content.MochiBlurTransitions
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.core.contextmenu.AmContextMenuAlbumPreview
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.core.contextmenu.amContextMenuAnchorTrigger
import com.amplayer.navidrome.core.database.SearchSource
import com.amplayer.navidrome.core.database.SearchUiResult
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.AmLargeTitleHeader
import com.amplayer.navidrome.core.designsystem.components.AmNowPlayingEqualizerBars
import com.amplayer.navidrome.core.designsystem.components.AmPinnedGlassTopBar
import com.amplayer.navidrome.core.designsystem.components.LocalAmBottomChromePadding
import com.amplayer.navidrome.core.designsystem.components.LocalAmBrowseBackdropAllowed
import com.amplayer.navidrome.core.designsystem.components.rememberLargeTitleCollapseState
import com.amplayer.navidrome.core.designsystem.cover.AmCoverArtwork
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.theme.AmArtworkRadii
import com.amplayer.navidrome.core.designsystem.theme.AmHardwareShapes
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.ui.navigation.unclippedBoundsInRoot
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.PluginItemType
import com.amplayer.navidrome.core.source.PluginSearchType
import com.amplayer.navidrome.ui.common.AmTrackMoreButton
import com.amplayer.navidrome.ui.common.ArtistAvatarArtwork
import com.amplayer.navidrome.ui.common.PlaylistCoverArtwork
import com.amplayer.navidrome.ui.common.TrackSwipeActionRow
import com.amplayer.navidrome.ui.common.formatEpisodeMetaLine
import com.amplayer.navidrome.ui.common.formatPodcastCompactMeta
import com.amplayer.navidrome.ui.common.formatPodcastSubtitle
import com.amplayer.navidrome.ui.common.fromPodcast
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomController
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.ui.common.LocalSongActions
import com.amplayer.navidrome.ui.playlists.LocalPlaylistActions
import com.amplayer.navidrome.ui.plugin.PluginAuthTab
import com.amplayer.navidrome.ui.plugin.PluginErrorRemediation
import com.amplayer.navidrome.ui.plugin.PluginSearchTopTab
import com.amplayer.navidrome.ui.plugin.PluginSearchUiState
import com.amplayer.navidrome.ui.plugin.resolvePluginSearchTopTabs
import com.amplayer.navidrome.ui.plugin.toInitialAuthTab
import kotlin.math.abs
import kotlinx.collections.immutable.ImmutableList

private enum class SearchScopeFilter(val label: String) {
    ALL("全部"),
    ARTISTS("艺人"),
    ALBUMS("专辑"),
    SONGS("歌曲"),
}

private val GenreGradientPalettes: List<Pair<Color, Color>> = listOf(
    Color(0xFFFA233B) to Color(0xFFFF6A5B),
    Color(0xFF5856D6) to Color(0xFFAF52DE),
    Color(0xFF007AFF) to Color(0xFF32ADE6),
    Color(0xFFFF9500) to Color(0xFFFF3B30),
    Color(0xFF30B0C7) to Color(0xFF34C759),
    Color(0xFFE63975) to Color(0xFFFF7A9E),
    Color(0xFF2B6CB0) to Color(0xFF4FD1C5),
    Color(0xFF8E24AA) to Color(0xFFD81B60),
)

/**
 * Search screen coordinated with the split Liquid Glass bottom dock Search Bar:
 * - **Browse mode (`!isSearchActive`)**: displays the large `"搜索"` header and dual-tone genre
 *   browse cards while the bottom dock hosts `[PreviousTabCircle] [SearchBar]`.
 * - **Active search mode (`isSearchActive`)**: crossfades cleanly to Recent Searches (when query
 *   is blank) or scoped online (`search3`) / offline (`FTS4`) results. Dismissing the soft
 *   keyboard keeps Active Search visible with `[PreviousTabCircle] [SearchBar] [✕]` in the dock
 *   until the user taps `✕` (returns to Browse) or the left tab circle (returns to previous tab).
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

    val genreCoverLookup = remember(sampleAlbums) {
        buildMap<String, SubsonicCoverRequest> {
            sampleAlbums.forEach { album ->
                val coverRequest = SubsonicCoverRequest.from(album, CoverArtTier.THUMBNAIL_240)
                    ?: return@forEach
                album.genres.forEach { g ->
                    putIfAbsent(
                        g.lowercase(),
                        coverRequest,
                    )
                }
            }
        }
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
                    sampleAlbums = sampleAlbums,
                    genreCoverLookup = genreCoverLookup,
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
private fun SearchBrowseContent(
    activeServer: ServerConfig?,
    genres: ImmutableList<Genre>,
    sampleAlbums: ImmutableList<Album>,
    genreCoverLookup: Map<String, SubsonicCoverRequest>,
    listState: LazyListState,
    isPageActive: Boolean,
    onOpenSettings: (() -> Unit)?,
    onOpenGenre: (String) -> Unit,
) {
    val colors = AmTheme.colors
    val bottomClearance = LocalAmBottomChromePadding.current
    val isNavTransitioning = LocalIsNavTransitioning.current
    val browseBackdropAllowed = LocalAmBrowseBackdropAllowed.current
    val albumZoomController = LocalAlbumZoomController.current
    val isOccludedByAlbumZoom = albumZoomController != null &&
        albumZoomController.isActive &&
        albumZoomController.phase == JellyZoomPhase.SETTLED
    val collapseState = rememberLargeTitleCollapseState(listState)
    val topBarBackdrop = rememberLiquidBackdrop()
    var isTopBarGlassVisible by remember { mutableStateOf(false) }
    val topBarBackdropEnabled = (collapseState.isPinned || isTopBarGlassVisible) &&
        isPageActive &&
        !isOccludedByAlbumZoom &&
        browseBackdropAllowed()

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
                )
                .background(colors.bgCanvas)
                .testTag("search_list"),
            contentPadding = PaddingValues(bottom = bottomClearance + 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item(key = "search_large_header") {
                AmLargeTitleHeader(
                    title = "搜索",
                    collapseState = collapseState,
                    trailingContent = if (activeServer != null && onOpenSettings != null) {
                        {
                            UserAvatarButton(
                                initial = activeServer.username.take(1).uppercase()
                                    .ifBlank { activeServer.name.take(1).uppercase().ifBlank { "A" } },
                                onClick = onOpenSettings,
                            )
                        }
                    } else {
                        null
                    },
                )
            }

            if (activeServer == null) {
                item(key = "search_no_server") {
                    Text(
                        text = "请先连接 Navidrome 服务器以启用在线 search3 与离线 FTS4 检索。",
                        style = AmTheme.typography.subhead,
                        color = colors.labelSecondary,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
                    )
                }
            } else if (activeServer.isPlugin) {
                item(key = "search_plugin_browse_hint") {
                    MochiEmptyState(
                        title = activeServer.name,
                        message = stringResource(R.string.plugin_home_empty_body),
                        icon = {
                            WeiloMochiIcon(
                                spec = WeiloMochiIcons.ExtensionPuzzle,
                                size = 40.dp,
                                tint = colors.labelTertiary,
                            )
                        },
                        modifier = Modifier
                            .padding(top = 48.dp)
                            .testTag("search_plugin_browse_hint"),
                    )
                }
            } else {
                val displayGenres = genres.ifEmpty {
                    listOf("Electronic", "Pop", "Jazz", "Classical", "Rock", "Ambient").map {
                        Genre(name = it, serverId = activeServer.id)
                    }
                }
                val rows = displayGenres.chunked(2)
                itemsIndexed(items = rows, key = { idx, pair -> "genre_row_${idx}_${pair.first().name}" }) { _, pair ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        pair.forEach { genre ->
                            GenreBrowseCard(
                                genre = genre,
                                coverRequest = genreCoverLookup[genre.name.lowercase()]
                                    ?: sampleAlbums.firstOrNull()?.let { a ->
                                        SubsonicCoverRequest.from(a, CoverArtTier.THUMBNAIL_240)
                                    },
                                onClick = { onOpenGenre(genre.name) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        if (pair.size == 1) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }

        AmPinnedGlassTopBar(
            title = "搜索",
            visible = collapseState.isPinned,
            backdrop = topBarBackdrop,
            canSampleBackdrop = { topBarBackdropEnabled },
            onGlassVisibleChanged = { isTopBarGlassVisible = it },
        )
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

    // Scrolling the active search list dismisses the soft keyboard (State C -> State D) while
    // keeping Active Search results/history visible on screen.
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
        }.collect { (lastVisible, total) ->
            val state = latestPluginState
            if (
                total > 0 &&
                lastVisible >= total - 4 &&
                !state.isLoadingInitial &&
                !state.isLoadingMore &&
                !state.isCurrentTabEnd() &&
                state.hasLoadedCurrentTab()
            ) {
                latestOnLoadMorePluginSearch()
            }
        }
    }

    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .background(colors.bgCanvas)
            .statusBarsPadding()
            // Observe taps in Final pass without consuming so tapping blank space dismisses IME
            // while clickable items still fire on first tap.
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
        contentPadding = PaddingValues(top = 12.dp, bottom = listBottomPadding),
    ) {
        if (activeServer == null) {
            item(key = "search_active_no_server", contentType = "search_status") {
                Text(
                    text = "请先连接 Navidrome 服务器或添加本地音乐文件夹。",
                    style = AmTheme.typography.subhead,
                    color = colors.labelSecondary,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
                )
            }
        } else if (searchQuery.isBlank()) {
            if (recentSearches.isNotEmpty()) {
                item(key = "recent_searches_header", contentType = "section_header") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "最近搜索",
                            style = AmTheme.typography.headline,
                            color = colors.labelPrimary,
                        )
                        val clearInteractionSource = remember { MutableInteractionSource() }
                        Text(
                            text = "清除",
                            style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.Medium),
                            color = colors.brandText,
                            modifier = Modifier
                                .testTag("clear_recent_searches")
                                .clip(AmHardwareShapes.SearchField)
                                .weiloTrackRowPressFeedback(
                                    shape = AmHardwareShapes.SearchField,
                                    interactionSource = clearInteractionSource,
                                    tint = colors.brandPrimary,
                                )
                                .clickable(
                                    interactionSource = clearInteractionSource,
                                    indication = null,
                                    onClick = onClearRecentSearches,
                                )
                                .padding(vertical = 2.dp, horizontal = 4.dp),
                        )
                    }
                }

                itemsIndexed(
                    items = recentSearches,
                    key = { idx, term -> "recent_term_${idx}_$term" },
                    contentType = { _, _ -> "recent_search_row" },
                ) { index, term ->
                    val recentRowInteraction = remember { MutableInteractionSource() }
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weiloTrackRowPressFeedback(
                                    interactionSource = recentRowInteraction,
                                )
                                .clickable(
                                    interactionSource = recentRowInteraction,
                                    indication = null,
                                ) {
                                    onSearchQueryChange(term)
                                    onCommitSearch(term)
                                    dismissKeyboard()
                                }
                                .padding(horizontal = 20.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(colors.surfaceElevated, CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                Image(
                                    painter = rememberVectorPainter(AmIcons.Search),
                                    contentDescription = null,
                                    colorFilter = ColorFilter.tint(colors.labelSecondary),
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                            Text(
                                text = term,
                                style = AmTheme.typography.body,
                                color = colors.labelPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Image(
                                painter = rememberVectorPainter(AmIcons.ChevronRight),
                                contentDescription = null,
                                colorFilter = ColorFilter.tint(colors.labelTertiary),
                                modifier = Modifier.size(14.dp),
                            )
                        }
                        if (index < recentSearches.lastIndex) {
                            AmHairlineDivider(startIndent = 66.dp)
                        }
                    }
                }
            } else {
                item(key = "recent_searches_empty", contentType = "search_status") {
                    Text(
                        text = when {
                            activeServer.isPlugin && pluginSearchState.supportsAnyPodcastSearch ->
                                "输入关键词搜索单曲、专辑、艺人、歌单或播客"
                            activeServer.isPlugin ->
                                "输入关键词搜索单曲、专辑、艺人或歌单"
                            else ->
                                "输入艺人、歌曲、专辑或流派名称开始搜索"
                        },
                        style = AmTheme.typography.subhead,
                        color = colors.labelSecondary,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 20.dp),
                    )
                }
            }
        } else if (activeServer.isPlugin) {
            val topTabs = resolvePluginSearchTopTabs(
                supportedTypes = pluginSearchState.supportedTypes,
                customTabs = pluginSearchState.customTabs,
            )
            val activeCustomTab = pluginSearchState.activeCustomTab
            val isPodcastGroupActive = activeCustomTab == null &&
                (pluginSearchState.activeType == PluginSearchType.PODCAST ||
                    pluginSearchState.activeType == PluginSearchType.PODCAST_EPISODE)
            val selectedTopTabIndex = when {
                activeCustomTab != null -> topTabs.indexOfFirst {
                    it is PluginSearchTopTab.Custom && it.tab.id == activeCustomTab.id
                }
                isPodcastGroupActive -> topTabs.indexOfFirst { it is PluginSearchTopTab.PodcastGroup }
                else -> topTabs.indexOfFirst {
                    it is PluginSearchTopTab.BuiltIn && it.type == pluginSearchState.activeType
                }
            }.coerceAtLeast(0)

            val activeDisplayItemType: PluginItemType = when {
                activeCustomTab != null -> activeCustomTab.itemType
                else -> when (pluginSearchState.activeType) {
                    PluginSearchType.SONG -> PluginItemType.SONG
                    PluginSearchType.ALBUM -> PluginItemType.ALBUM
                    PluginSearchType.ARTIST -> PluginItemType.ARTIST
                    PluginSearchType.PLAYLIST -> PluginItemType.PLAYLIST
                    PluginSearchType.PODCAST -> PluginItemType.PODCAST
                    PluginSearchType.PODCAST_EPISODE -> PluginItemType.PODCAST_EPISODE
                }
            }

            // Compact meta header row so the category selector gets its own full-width row and
            // never squeezes on portrait screens.
            item(key = "plugin_search_meta_row", contentType = "search_meta") {
                val pluginSourceLabel = stringResource(R.string.search_source_plugin)
                val statusLabel = if (pluginSearchState.isLoadingInitial || pluginSearchState.isLoadingMore) {
                    "检索中…"
                } else {
                    pluginSourceLabel
                }
                SearchSourceMetaRow(
                    sourceName = activeServer.name,
                    statusLabel = statusLabel,
                )
            }

            item(key = "plugin_search_filters", contentType = "search_filters") {
                val playlistsTabLabel = stringResource(R.string.search_scope_playlists)
                val podcastsTabLabel = stringResource(R.string.search_scope_podcasts)
                val tabLabels = remember(topTabs, playlistsTabLabel, podcastsTabLabel) {
                    topTabs.map { tab ->
                        when (tab) {
                            is PluginSearchTopTab.BuiltIn -> when (tab.type) {
                                PluginSearchType.SONG -> "歌曲"
                                PluginSearchType.ALBUM -> "专辑"
                                PluginSearchType.ARTIST -> "艺人"
                                PluginSearchType.PLAYLIST -> playlistsTabLabel
                                PluginSearchType.PODCAST,
                                PluginSearchType.PODCAST_EPISODE,
                                -> podcastsTabLabel
                            }
                            PluginSearchTopTab.PodcastGroup -> podcastsTabLabel
                            is PluginSearchTopTab.Custom -> tab.tab.title
                        }
                    }
                }
                val handleSelectTopTab: (PluginSearchTopTab) -> Unit = { tab ->
                    when (tab) {
                        is PluginSearchTopTab.BuiltIn -> onSelectPluginSearchType(tab.type)
                        PluginSearchTopTab.PodcastGroup -> {
                            val target = when {
                                pluginSearchState.activeType == PluginSearchType.PODCAST_EPISODE &&
                                    pluginSearchState.supportsPodcastEpisodes -> PluginSearchType.PODCAST_EPISODE
                                pluginSearchState.supportsPodcastShows -> PluginSearchType.PODCAST
                                else -> PluginSearchType.PODCAST_EPISODE
                            }
                            onSelectPluginSearchType(target)
                        }
                        is PluginSearchTopTab.Custom -> onSelectPluginCustomSearchTab(tab.tab.id)
                    }
                }
                if (topTabs.size <= 5) {
                    WeiloMochiSegmentedControl(
                        items = tabLabels,
                        selectedIndex = selectedTopTabIndex,
                        onSelect = { idx ->
                            topTabs.getOrNull(idx)?.let(handleSelectTopTab)
                        },
                        height = 34.dp,
                        optionTestTag = { idx ->
                            "plugin_search_tab_${topTabs[idx].testTagSuffix}"
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 20.dp, end = 20.dp, bottom = 4.dp),
                    )
                } else {
                    WeiloMochiChipGroup(
                        wrap = false,
                        contentPadding = PaddingValues(horizontal = 20.dp),
                        spacing = 8.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 4.dp)
                            .testTag("plugin_search_scrollable_tabs"),
                    ) {
                        topTabs.forEachIndexed { idx, tab ->
                            WeiloMochiChip(
                                label = tabLabels[idx],
                                selected = idx == selectedTopTabIndex,
                                onClick = { handleSelectTopTab(tab) },
                                modifier = Modifier.testTag("plugin_search_tab_${tab.testTagSuffix}"),
                            )
                        }
                    }
                }
            }

            if (isPodcastGroupActive && pluginSearchState.supportsBothPodcastSubModes) {
                item(key = "plugin_search_podcast_submode", contentType = "search_subfilters") {
                    WeiloMochiChipGroup(
                        wrap = false,
                        contentPadding = PaddingValues(horizontal = 20.dp),
                        spacing = 8.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp, bottom = 6.dp)
                            .testTag("plugin_search_podcast_submode_row"),
                    ) {
                        WeiloMochiChip(
                            label = stringResource(R.string.search_podcast_shows),
                            selected = pluginSearchState.activeType == PluginSearchType.PODCAST,
                            onClick = { onSelectPluginSearchType(PluginSearchType.PODCAST) },
                            modifier = Modifier.testTag("plugin_podcast_submode_shows"),
                        )
                        WeiloMochiChip(
                            label = stringResource(R.string.search_podcast_episodes),
                            selected = pluginSearchState.activeType == PluginSearchType.PODCAST_EPISODE,
                            onClick = { onSelectPluginSearchType(PluginSearchType.PODCAST_EPISODE) },
                            modifier = Modifier.testTag("plugin_podcast_submode_episodes"),
                        )
                    }
                }
            }

            val suggestions = pluginSearchState.displayedSuggestions
            if (pluginSearchState.supportsSuggestions && suggestions.isNotEmpty()) {
                item(key = "plugin_search_suggestions", contentType = "search_suggestions") {
                    WeiloMochiChipGroup(
                        wrap = false,
                        contentPadding = PaddingValues(horizontal = 20.dp),
                        spacing = 8.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp, bottom = 6.dp)
                            .testTag("plugin_search_suggestions_row"),
                    ) {
                        suggestions.forEachIndexed { idx, suggestion ->
                            WeiloMochiChip(
                                label = suggestion,
                                selected = false,
                                leadingIcon = {
                                    WeiloMochiIcon(
                                        spec = WeiloMochiIcons.Search,
                                        size = 13.dp,
                                        tint = colors.labelSecondary,
                                    )
                                },
                                onClick = {
                                    onSearchQueryChange(suggestion)
                                    onCommitSearch(suggestion)
                                    dismissKeyboard()
                                },
                                modifier = Modifier.testTag("plugin_search_suggestion_$idx"),
                            )
                        }
                    }
                }
            }

            if (pluginSearchState.isLoadingInitial && pluginSearchState.isCurrentTabEmpty()) {
                item(key = "plugin_search_loading", contentType = "search_status") {
                    WeiloMochiTrackListSkeleton(
                        loading = true,
                        rowCount = 6,
                        showRankSlot = false,
                        showArtwork = true,
                        artworkSize = 46.dp,
                        artworkShape = if (activeDisplayItemType == PluginItemType.ARTIST) CircleShape else AmShapes.ArtworkThumb,
                        firstRowCircularArtwork = false,
                        showSubtitle = true,
                        showTrailingActionSlot = false,
                        rowMinHeight = 62.dp,
                        horizontalPadding = 20.dp,
                        verticalRowPadding = 8.dp,
                        itemSpacing = 12.dp,
                        dividerStartIndent = 78.dp,
                    )
                }
            } else if (pluginSearchState.errorMessage != null && pluginSearchState.isCurrentTabEmpty()) {
                item(key = "plugin_search_error", contentType = "search_status") {
                    MochiEmptyState(
                        title = stringResource(R.string.search_source_plugin),
                        message = pluginSearchState.errorMessage,
                        icon = {
                            WeiloMochiIcon(
                                spec = WeiloMochiIcons.AlertCircle,
                                size = 36.dp,
                                tint = colors.labelTertiary,
                            )
                        },
                        action = {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                val remediation = pluginSearchState.errorRemediation
                                if (remediation != null && onOpenPluginAuth != null) {
                                    val actionLabel = when (remediation) {
                                        PluginErrorRemediation.SIGN_IN ->
                                            stringResource(R.string.plugin_error_action_sign_in)
                                        PluginErrorRemediation.CONFIGURE_VARS ->
                                            stringResource(R.string.plugin_error_action_configure)
                                    }
                                    WeiloMochiButton(
                                        onClick = { onOpenPluginAuth(remediation.toInitialAuthTab()) },
                                        style = MochiButtonStyle.Filled,
                                        modifier = Modifier.testTag("plugin_search_remediate_btn"),
                                    ) {
                                        Text(
                                            text = actionLabel,
                                            style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                                            color = colors.onBrandPrimary,
                                        )
                                    }
                                }
                                WeiloMochiButton(
                                    onClick = {
                                        if (activeCustomTab != null) {
                                            onSelectPluginCustomSearchTab(activeCustomTab.id)
                                        } else {
                                            onSelectPluginSearchType(pluginSearchState.activeType)
                                        }
                                    },
                                    style = MochiButtonStyle.Tonal,
                                ) {
                                    Text(
                                        text = stringResource(R.string.plugin_home_retry),
                                        style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                                        color = colors.brandText,
                                    )
                                }
                            }
                        },
                        modifier = Modifier.padding(top = 24.dp),
                    )
                }
            } else if (pluginSearchState.hasLoadedCurrentTab() && pluginSearchState.isCurrentTabEmpty()) {
                item(key = "plugin_search_empty", contentType = "search_status") {
                    Text(
                        text = "未找到匹配「${pluginSearchState.query.ifBlank { searchQuery }}」的结果",
                        style = AmTheme.typography.subhead,
                        color = colors.labelSecondary,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
                    )
                }
            } else {
                val customTabResult = activeCustomTab?.let { pluginSearchState.customTabResults[it.id] }
                val keyPrefix = activeCustomTab?.let { "psr_ct_${it.id}" } ?: "psr"
                val songsForTab = if (activeCustomTab != null) {
                    customTabResult?.songs.orEmpty()
                } else {
                    pluginSearchState.songs
                }
                val episodesForTab = if (activeCustomTab != null) {
                    customTabResult?.songs.orEmpty()
                } else {
                    pluginSearchState.podcastEpisodes
                }
                val albumsForTab = if (activeCustomTab != null) {
                    customTabResult?.albums.orEmpty()
                } else {
                    pluginSearchState.albums
                }
                val artistsForTab = if (activeCustomTab != null) {
                    customTabResult?.artists.orEmpty()
                } else {
                    pluginSearchState.artists
                }
                val playlistsForTab = if (activeCustomTab != null) {
                    customTabResult?.playlists.orEmpty()
                } else {
                    pluginSearchState.playlists
                }
                val podcastsForTab = if (activeCustomTab != null) {
                    customTabResult?.podcasts.orEmpty()
                } else {
                    pluginSearchState.podcasts
                }

                when (activeDisplayItemType) {
                    PluginItemType.SONG -> pluginSearchSongItems(
                        songs = songsForTab,
                        keyPrefix = "${keyPrefix}_sg",
                        currentPlayingSongId = currentPlayingSongId,
                        isPlaying = isPlaying,
                        onTapSong = { song ->
                            dismissKeyboard()
                            onCommitSearch(searchQuery)
                            onPlaySong(song)
                        },
                        onPlayNextSong = onPlayNextSong,
                        onPlayLaterSong = onPlayLaterSong,
                        onDismissKeyboard = dismissKeyboard,
                    )

                    PluginItemType.PODCAST_EPISODE -> pluginSearchPodcastEpisodeItems(
                        episodes = episodesForTab,
                        keyPrefix = "${keyPrefix}_pe",
                        currentPlayingSongId = currentPlayingSongId,
                        isPlaying = isPlaying,
                        onTapEpisode = { episode ->
                            dismissKeyboard()
                            onCommitSearch(searchQuery)
                            onPlayPodcastEpisode(episode)
                        },
                        onPlayNextSong = onPlayNextSong,
                        onPlayLaterSong = onPlayLaterSong,
                        onDismissKeyboard = dismissKeyboard,
                    )

                    PluginItemType.ALBUM -> pluginSearchAlbumItems(
                        albums = albumsForTab,
                        keyPrefix = "${keyPrefix}_al",
                        onOpenAlbum = { album ->
                            dismissKeyboard()
                            onCommitSearch(searchQuery)
                            onOpenAlbum(album)
                        },
                        onPlayAlbumQuick = onPlayAlbumQuick,
                        onDismissKeyboard = dismissKeyboard,
                    )

                    PluginItemType.ARTIST -> pluginSearchArtistItems(
                        artists = artistsForTab,
                        keyPrefix = "${keyPrefix}_ar",
                        onOpenArtist = { artist ->
                            dismissKeyboard()
                            onCommitSearch(searchQuery)
                            onOpenArtist(artist)
                        },
                    )

                    PluginItemType.PLAYLIST -> pluginSearchPlaylistItems(
                        playlists = playlistsForTab,
                        keyPrefix = "${keyPrefix}_pl",
                        onOpenPlaylist = { playlist ->
                            dismissKeyboard()
                            onCommitSearch(searchQuery)
                            onOpenPlaylist(playlist)
                        },
                    )

                    PluginItemType.PODCAST -> pluginSearchPodcastItems(
                        podcasts = podcastsForTab,
                        keyPrefix = "${keyPrefix}_pc",
                        onOpenPodcast = { podcast ->
                            dismissKeyboard()
                            onCommitSearch(searchQuery)
                            onOpenPodcast(podcast)
                        },
                        onPlayPodcastLatest = { podcast ->
                            dismissKeyboard()
                            onCommitSearch(searchQuery)
                            onPlayPodcastLatest(podcast)
                        },
                        canToggleSubscribePodcast = canToggleSubscribePodcast,
                        isPodcastSubscribed = isPodcastSubscribed,
                        onToggleSubscribePodcast = onToggleSubscribePodcast,
                    )
                }

                if (!pluginSearchState.isCurrentTabEmpty()) {
                    item(key = "plugin_search_pagination_footer", contentType = "search_pagination_footer") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 16.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            when {
                                pluginSearchState.isLoadingMore -> {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        WeiloMochiActivityIndicator(size = 18.dp, color = colors.labelSecondary)
                                        Text(
                                            text = stringResource(R.string.search_loading_more),
                                            style = AmTheme.typography.caption1,
                                            color = colors.labelSecondary,
                                        )
                                    }
                                }

                                !pluginSearchState.isCurrentTabEnd() -> {
                                    WeiloMochiButton(
                                        onClick = onLoadMorePluginSearch,
                                        style = MochiButtonStyle.Tonal,
                                        modifier = Modifier.testTag("plugin_search_load_more"),
                                    ) {
                                        Text(
                                            text = stringResource(R.string.search_load_more),
                                            style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                                            color = colors.brandText,
                                        )
                                    }
                                }

                                else -> {
                                    Text(
                                        text = stringResource(R.string.search_no_more_results),
                                        style = AmTheme.typography.caption1,
                                        color = colors.labelTertiary,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        } else {
            item(key = "search_meta_row", contentType = "search_meta") {
                val sourceLabel = when (searchState.source) {
                    SearchSource.ONLINE_SUBSONIC -> "在线 search3"
                    SearchSource.OFFLINE_FTS -> "离线 FTS4"
                }
                val statusLabel = if (searchState.isLoading) "检索中…" else sourceLabel
                SearchSourceMetaRow(
                    sourceName = activeServer.name,
                    statusLabel = statusLabel,
                )
            }

            item(key = "search_filters_and_source", contentType = "search_filters") {
                val scopeLabels = remember { SearchScopeFilter.entries.map { it.label } }
                val selectedScopeIndex = SearchScopeFilter.entries.indexOf(scopeFilter).coerceAtLeast(0)
                WeiloMochiSegmentedControl(
                    items = scopeLabels,
                    selectedIndex = selectedScopeIndex,
                    onSelect = { idx ->
                        SearchScopeFilter.entries.getOrNull(idx)?.let(onScopeFilterChange)
                    },
                    height = 34.dp,
                    optionTestTag = { idx ->
                        "search_filter_${SearchScopeFilter.entries[idx].name.lowercase()}"
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 20.dp, bottom = 4.dp),
                )
            }

            if (searchState.isLoading) {
                item(key = "search_loading", contentType = "search_status") {
                    WeiloMochiTrackListSkeleton(
                        loading = true,
                        rowCount = 6,
                        showRankSlot = false,
                        showArtwork = true,
                        artworkSize = 46.dp,
                        artworkShape = if (scopeFilter == SearchScopeFilter.ARTISTS) CircleShape else AmShapes.ArtworkThumb,
                        firstRowCircularArtwork = scopeFilter == SearchScopeFilter.ALL,
                        showSubtitle = true,
                        showTrailingActionSlot = false,
                        rowMinHeight = 62.dp,
                        horizontalPadding = 20.dp,
                        verticalRowPadding = 8.dp,
                        itemSpacing = 12.dp,
                        dividerStartIndent = 78.dp,
                    )
                }
            } else if (searchState.results.isEmpty) {
                item(key = "search_empty", contentType = "search_status") {
                    Text(
                        text = "未找到匹配「${searchState.query}」的结果",
                        style = AmTheme.typography.subhead,
                        color = colors.labelSecondary,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
                    )
                }
            } else {
                val showArtists = scopeFilter == SearchScopeFilter.ALL || scopeFilter == SearchScopeFilter.ARTISTS
                if (showArtists && searchState.results.artists.isNotEmpty()) {
                    item(key = "search_artists_header", contentType = "section_header") {
                        Text(
                            text = "艺人",
                            style = AmTheme.typography.headline,
                            color = colors.labelPrimary,
                            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 4.dp),
                        )
                    }
                    itemsIndexed(
                        items = searchState.results.artists,
                        key = { _, a -> "sr_ar_${a.id}" },
                        contentType = { _, _ -> "search_artist_row" },
                    ) { index, artist ->
                        val artistRowInteraction = remember { MutableInteractionSource() }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weiloTrackRowPressFeedback(
                                    interactionSource = artistRowInteraction,
                                )
                                .clickable(
                                    interactionSource = artistRowInteraction,
                                    indication = null,
                                ) {
                                    dismissKeyboard()
                                    onCommitSearch(searchQuery)
                                    onOpenArtist(artist)
                                }
                                .padding(horizontal = 20.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            ArtistAvatarArtwork(
                                artist = artist,
                                tier = CoverArtTier.THUMBNAIL_240,
                                contentDescription = artist.name,
                                shape = CircleShape,
                                modifier = Modifier.size(44.dp),
                                placeholderContent = {
                                    Text(
                                        text = artist.name.take(1).uppercase(),
                                        style = AmTheme.typography.headline,
                                        color = colors.brandText,
                                    )
                                },
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = artist.name,
                                    style = AmTheme.typography.body,
                                    color = colors.labelPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "艺人 · ${artist.albumCount} 张专辑",
                                    style = AmTheme.typography.caption1,
                                    color = colors.labelSecondary,
                                )
                            }
                        }
                        if (index < searchState.results.artists.lastIndex) {
                            AmHairlineDivider(startIndent = 76.dp)
                        }
                    }
                }

                val showAlbums = scopeFilter == SearchScopeFilter.ALL || scopeFilter == SearchScopeFilter.ALBUMS
                if (showAlbums && searchState.results.albums.isNotEmpty()) {
                    item(key = "search_albums_header", contentType = "section_header") {
                        Text(
                            text = "专辑",
                            style = AmTheme.typography.headline,
                            color = colors.labelPrimary,
                            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 4.dp),
                        )
                    }
                    itemsIndexed(
                        items = searchState.results.albums,
                        key = { _, al -> "sr_al_${al.id}" },
                        contentType = { _, _ -> "search_album_row" },
                    ) { index, album ->
                        val coverCoordsRef = remember(album.id) { arrayOfNulls<LayoutCoordinates>(1) }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weiloTrackRowPressFeedback()
                                .amContextMenuAnchorTrigger(
                                    onTap = {
                                        dismissKeyboard()
                                        onCommitSearch(searchQuery)
                                        onOpenAlbum(album)
                                    },
                                    onOpenMenu = { anchorY, anchorBounds ->
                                        val artworkBounds = coverCoordsRef[0]
                                            ?.takeIf { it.isAttached }
                                            ?.unclippedBoundsInRoot()
                                            ?.takeIf { !it.isEmpty }
                                            ?: anchorBounds
                                        contextMenu?.showAlbumMenu(
                                            album = album,
                                            anchorYFraction = anchorY,
                                            anchorBoundsInRoot = anchorBounds,
                                            previewCard = AmContextMenuAlbumPreview(
                                                title = album.title,
                                                subtitle = album.displayArtist,
                                                coverRequest = SubsonicCoverRequest.from(album, CoverArtTier.THUMBNAIL_240),
                                                sourceArtworkBoundsInRoot = artworkBounds,
                                                sourceCornerRadiusDp = AmArtworkRadii.ListThumbDp,
                                                onPreviewClick = { _ ->
                                                    dismissKeyboard()
                                                    onCommitSearch(searchQuery)
                                                    onOpenAlbum(album)
                                                    false
                                                },
                                            ),
                                            onPlayNext = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_NEXT) },
                                            onPlayLater = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_LATER) },
                                            onOpenDetail = onOpenAlbum,
                                            onToggleFavorite = songActions::toggleStarAlbum,
                                            onAddToPlaylist = { target ->
                                                dismissKeyboard()
                                                playlistActions.addAlbum(target)
                                            },
                                            onGoToArtists = songActions::goToArtists,
                                        )
                                    },
                                )
                                .padding(horizontal = 20.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            AmCoverArtwork(
                                request = SubsonicCoverRequest.from(album, CoverArtTier.THUMBNAIL_240),
                                contentDescription = album.title,
                                shape = AmShapes.ArtworkThumb,
                                modifier = Modifier
                                    .size(46.dp)
                                    .onPlaced { coords ->
                                        if (coords.isAttached) {
                                            coverCoordsRef[0] = coords
                                        }
                                    },
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = album.title,
                                    style = AmTheme.typography.body.copy(fontWeight = FontWeight.Medium),
                                    color = colors.labelPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "专辑 · ${album.displayArtist}",
                                    style = AmTheme.typography.caption1,
                                    color = colors.labelSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        if (index < searchState.results.albums.lastIndex) {
                            AmHairlineDivider(startIndent = 78.dp)
                        }
                    }
                }

                val showSongs = scopeFilter == SearchScopeFilter.ALL || scopeFilter == SearchScopeFilter.SONGS
                if (showSongs && searchState.results.songs.isNotEmpty()) {
                    item(key = "search_songs_header", contentType = "section_header") {
                        Text(
                            text = "歌曲",
                            style = AmTheme.typography.headline,
                            color = colors.labelPrimary,
                            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 4.dp),
                        )
                    }
                    itemsIndexed(
                        items = searchState.results.songs,
                        key = { _, s -> "sr_sg_${s.id}" },
                        contentType = { _, _ -> "search_song_row" },
                    ) { index, song ->
                        val isCurrent = song.id == currentPlayingSongId
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weiloTrackRowPressFeedback()
                                .amContextMenuAnchorTrigger(
                                    onTap = {
                                        dismissKeyboard()
                                        onCommitSearch(searchQuery)
                                        onPlaySong(song)
                                    },
                                    onOpenMenu = { anchorY, anchorBounds ->
                                        contextMenu?.showSongMenu(
                                            song = song,
                                            anchorYFraction = anchorY,
                                            anchorBoundsInRoot = anchorBounds,
                                            onPlayNext = onPlayNextSong,
                                            onPlayLater = onPlayLaterSong,
                                            showQueueActions = true,
                                            onToggleStar = songActions::toggleStar,
                                            onAddToPlaylist = { target ->
                                                dismissKeyboard()
                                                playlistActions.add(listOf(target))
                                            },
                                            onGoToAlbum = songActions::goToAlbum,
                                            onGoToArtists = songActions::goToArtists,
                                            onShowMediaInfo = songActions::showMediaInfo,
                                        )
                                    },
                                )
                                .padding(horizontal = 20.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            AmCoverArtwork(
                                request = SubsonicCoverRequest.from(song, CoverArtTier.THUMBNAIL_240),
                                contentDescription = song.title,
                                shape = AmShapes.ArtworkThumb,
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
                                    text = "歌曲 · ${song.displayArtist}",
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
                        if (index < searchState.results.songs.lastIndex) {
                            AmHairlineDivider(startIndent = 76.dp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GenreBrowseCard(
    genre: Genre,
    coverRequest: SubsonicCoverRequest?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = GenreGradientPalettes[abs(genre.name.hashCode()) % GenreGradientPalettes.size]
    val cardInteractionSource = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .height(86.dp)
            .testTag("genre_card_${genre.name}")
            .weiloCardPressFeedback(shape = AmHardwareShapes.GridCard)
            .clip(AmHardwareShapes.GridCard)
            .background(
                Brush.linearGradient(
                    colors = listOf(palette.first, palette.second),
                ),
                AmHardwareShapes.GridCard,
            )
            .clickable(
                interactionSource = cardInteractionSource,
                indication = null,
                onClick = onClick,
            )
            .padding(start = 14.dp, end = 12.dp, top = 12.dp, bottom = 14.dp),
    ) {
        if (coverRequest != null) {
            AmCoverArtwork(
                request = coverRequest,
                contentDescription = null,
                shape = AmShapes.ArtworkThumb,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .offset(x = 12.dp, y = 10.dp)
                    .size(58.dp)
                    .graphicsLayer {
                        rotationZ = 18f
                    },
            )
        }
        Text(
            text = genre.name,
            style = AmTheme.typography.headline.copy(
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp,
            ),
            color = Color.White,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth(0.74f),
        )
    }
}

@Composable
private fun SearchSourceMetaRow(
    sourceName: String,
    statusLabel: String,
) {
    val colors = AmTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = sourceName,
            style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.Medium),
            color = colors.labelSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Box(
            modifier = Modifier
                .testTag("search_source_badge")
                .clip(AmHardwareShapes.Capsule)
                .background(colors.brandContainer, AmHardwareShapes.Capsule)
                .padding(horizontal = 10.dp, vertical = 3.dp),
            contentAlignment = Alignment.Center,
        ) {
            MochiBlurText(
                text = statusLabel,
                color = colors.brandText,
                style = AmTheme.typography.badgeMicro,
                maxLines = 1,
                transition = MochiBlurTransitions.Subtle,
                contentAlignment = Alignment.Center,
            )
        }
    }
}

private fun LazyListScope.pluginSearchSongItems(
    songs: List<Song>,
    keyPrefix: String,
    currentPlayingSongId: String?,
    isPlaying: Boolean,
    onTapSong: (Song) -> Unit,
    onPlayNextSong: (Song) -> Unit,
    onPlayLaterSong: (Song) -> Unit,
    onDismissKeyboard: () -> Unit,
) {
    itemsIndexed(
        items = songs,
        key = { idx, s -> "${keyPrefix}_${idx}_${s.id}" },
        contentType = { _, _ -> "search_song_row" },
    ) { index, song ->
        val colors = AmTheme.colors
        val contextMenu = LocalAmContextMenuState.current
        val playlistActions = LocalPlaylistActions.current
        val songActions = LocalSongActions.current
        val isCurrent = song.id == currentPlayingSongId
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .weiloTrackRowPressFeedback()
                .amContextMenuAnchorTrigger(
                    onTap = { onTapSong(song) },
                    onOpenMenu = { anchorY, anchorBounds ->
                        contextMenu?.showSongMenu(
                            song = song,
                            anchorYFraction = anchorY,
                            anchorBoundsInRoot = anchorBounds,
                            onPlayNext = onPlayNextSong,
                            onPlayLater = onPlayLaterSong,
                            showQueueActions = true,
                            onToggleStar = songActions::toggleStar,
                            onAddToPlaylist = { target ->
                                onDismissKeyboard()
                                playlistActions.add(listOf(target))
                            },
                            onGoToAlbum = songActions::goToAlbum,
                            onGoToPodcast = songActions::goToPodcast,
                            onGoToArtists = songActions::goToArtists,
                            onShowMediaInfo = songActions::showMediaInfo,
                        )
                    },
                )
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AmCoverArtwork(
                request = SubsonicCoverRequest.from(song, CoverArtTier.THUMBNAIL_240),
                contentDescription = song.title,
                shape = AmShapes.ArtworkThumb,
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
                val sub = buildString {
                    append(song.displayArtist)
                    val albumName = song.albumTitle?.trim().orEmpty()
                    if (albumName.isNotEmpty()) {
                        if (isNotEmpty()) append(" · ")
                        append(albumName)
                    }
                }.ifBlank { "歌曲" }
                Text(
                    text = sub,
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
        if (index < songs.lastIndex) {
            AmHairlineDivider(startIndent = 76.dp)
        }
    }
}

private fun LazyListScope.pluginSearchPodcastEpisodeItems(
    episodes: List<Song>,
    keyPrefix: String,
    currentPlayingSongId: String?,
    isPlaying: Boolean,
    onTapEpisode: (Song) -> Unit,
    onPlayNextSong: (Song) -> Unit,
    onPlayLaterSong: (Song) -> Unit,
    onDismissKeyboard: () -> Unit,
) {
    itemsIndexed(
        items = episodes,
        key = { idx, ep -> "${keyPrefix}_${idx}_${ep.id}" },
        contentType = { _, _ -> "search_podcast_episode_row" },
    ) { index, episode ->
        val colors = AmTheme.colors
        val contextMenu = LocalAmContextMenuState.current
        val playlistActions = LocalPlaylistActions.current
        val songActions = LocalSongActions.current
        val isCurrent = episode.id == currentPlayingSongId
        val openEpisodeMenu: (Float, androidx.compose.ui.geometry.Rect) -> Unit = { anchorY, anchorBounds ->
            contextMenu?.showSongMenu(
                song = episode,
                anchorYFraction = anchorY,
                anchorBoundsInRoot = anchorBounds,
                onPlayNext = onPlayNextSong,
                onPlayLater = onPlayLaterSong,
                showQueueActions = true,
                onToggleStar = songActions::toggleStar,
                onAddToPlaylist = { target ->
                    onDismissKeyboard()
                    playlistActions.add(listOf(target))
                },
                onGoToAlbum = songActions::goToAlbum,
                onGoToPodcast = songActions::goToPodcast,
                onGoToArtists = songActions::goToArtists,
                onShowMediaInfo = songActions::showMediaInfo,
            )
        }
        TrackSwipeActionRow(
            itemKey = "${keyPrefix}_${index}_${episode.id}",
            onPlayNext = { onPlayNextSong(episode) },
            onPlayLater = { onPlayLaterSong(episode) },
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.bgCanvas)
                    .weiloTrackRowPressFeedback()
                    .amContextMenuAnchorTrigger(
                        onTap = { onTapEpisode(episode) },
                        onOpenMenu = openEpisodeMenu,
                    )
                    .padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                AmCoverArtwork(
                    request = SubsonicCoverRequest.from(episode, CoverArtTier.THUMBNAIL_240),
                    contentDescription = episode.title,
                    shape = AmShapes.ArtworkThumb,
                    modifier = Modifier.size(46.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = episode.title,
                        style = AmTheme.typography.body.copy(
                            fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                        color = if (isCurrent) colors.brandText else colors.labelPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val meta = formatEpisodeMetaLine(
                        episode = episode,
                        includePodcastTitle = true,
                    ).ifBlank { episode.displayArtist.ifBlank { "播客单集" } }
                    Text(
                        text = meta,
                        style = AmTheme.typography.caption1,
                        color = colors.labelSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (isCurrent) {
                    AmNowPlayingEqualizerBars(isPlaying = isPlaying)
                }
                AmTrackMoreButton(
                    tint = colors.labelTertiary,
                    onOpenMenu = openEpisodeMenu,
                )
            }
        }
        if (index < episodes.lastIndex) {
            AmHairlineDivider(startIndent = 78.dp)
        }
    }
}

private fun LazyListScope.pluginSearchAlbumItems(
    albums: List<Album>,
    keyPrefix: String,
    onOpenAlbum: (Album) -> Unit,
    onPlayAlbumQuick: (Album, AlbumQuickPlayMode) -> Unit,
    onDismissKeyboard: () -> Unit,
) {
    itemsIndexed(
        items = albums,
        key = { idx, al -> "${keyPrefix}_${idx}_${al.id}" },
        contentType = { _, _ -> "search_album_row" },
    ) { index, album ->
        val colors = AmTheme.colors
        val contextMenu = LocalAmContextMenuState.current
        val playlistActions = LocalPlaylistActions.current
        val songActions = LocalSongActions.current
        val coverCoordsRef = remember(album.id) { arrayOfNulls<LayoutCoordinates>(1) }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .weiloTrackRowPressFeedback()
                .amContextMenuAnchorTrigger(
                    onTap = { onOpenAlbum(album) },
                    onOpenMenu = { anchorY, anchorBounds ->
                        val artworkBounds = coverCoordsRef[0]
                            ?.takeIf { it.isAttached }
                            ?.unclippedBoundsInRoot()
                            ?.takeIf { !it.isEmpty }
                            ?: anchorBounds
                        contextMenu?.showAlbumMenu(
                            album = album,
                            anchorYFraction = anchorY,
                            anchorBoundsInRoot = anchorBounds,
                            previewCard = AmContextMenuAlbumPreview(
                                title = album.title,
                                subtitle = album.displayArtist,
                                coverRequest = SubsonicCoverRequest.from(album, CoverArtTier.THUMBNAIL_240),
                                sourceArtworkBoundsInRoot = artworkBounds,
                                sourceCornerRadiusDp = AmArtworkRadii.ListThumbDp,
                                onPreviewClick = { _ ->
                                    onOpenAlbum(album)
                                    false
                                },
                            ),
                            onPlayNext = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_NEXT) },
                            onPlayLater = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_LATER) },
                            onOpenDetail = onOpenAlbum,
                            onToggleFavorite = songActions::toggleStarAlbum,
                            onAddToPlaylist = { target ->
                                onDismissKeyboard()
                                playlistActions.addAlbum(target)
                            },
                            onGoToArtists = songActions::goToArtists,
                        )
                    },
                )
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AmCoverArtwork(
                request = SubsonicCoverRequest.from(album, CoverArtTier.THUMBNAIL_240),
                contentDescription = album.title,
                shape = AmShapes.ArtworkThumb,
                modifier = Modifier
                    .size(46.dp)
                    .onPlaced { coords ->
                        if (coords.isAttached) {
                            coverCoordsRef[0] = coords
                        }
                    },
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = album.title,
                    style = AmTheme.typography.body.copy(fontWeight = FontWeight.Medium),
                    color = colors.labelPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "专辑 · ${album.displayArtist}",
                    style = AmTheme.typography.caption1,
                    color = colors.labelSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (index < albums.lastIndex) {
            AmHairlineDivider(startIndent = 78.dp)
        }
    }
}

private fun LazyListScope.pluginSearchArtistItems(
    artists: List<Artist>,
    keyPrefix: String,
    onOpenArtist: (Artist) -> Unit,
) {
    itemsIndexed(
        items = artists,
        key = { idx, a -> "${keyPrefix}_${idx}_${a.id}" },
        contentType = { _, _ -> "search_artist_row" },
    ) { index, artist ->
        val colors = AmTheme.colors
        val artistRowInteraction = remember { MutableInteractionSource() }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .weiloTrackRowPressFeedback(
                    interactionSource = artistRowInteraction,
                )
                .clickable(
                    interactionSource = artistRowInteraction,
                    indication = null,
                ) { onOpenArtist(artist) }
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ArtistAvatarArtwork(
                artist = artist,
                tier = CoverArtTier.THUMBNAIL_240,
                contentDescription = artist.name,
                shape = CircleShape,
                modifier = Modifier.size(44.dp),
                placeholderContent = {
                    Text(
                        text = artist.name.take(1).uppercase(),
                        style = AmTheme.typography.headline,
                        color = colors.brandText,
                    )
                },
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = artist.name,
                    style = AmTheme.typography.body,
                    color = colors.labelPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (artist.albumCount > 0) {
                        "艺人 · ${artist.albumCount} 张专辑"
                    } else {
                        "艺人"
                    },
                    style = AmTheme.typography.caption1,
                    color = colors.labelSecondary,
                )
            }
        }
        if (index < artists.lastIndex) {
            AmHairlineDivider(startIndent = 76.dp)
        }
    }
}

private fun LazyListScope.pluginSearchPlaylistItems(
    playlists: List<Playlist>,
    keyPrefix: String,
    onOpenPlaylist: (Playlist) -> Unit,
) {
    itemsIndexed(
        items = playlists,
        key = { idx, pl -> "${keyPrefix}_${idx}_${pl.id}" },
        contentType = { _, _ -> "search_playlist_row" },
    ) { index, playlist ->
        val colors = AmTheme.colors
        val playlistRowInteraction = remember { MutableInteractionSource() }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .weiloTrackRowPressFeedback(
                    interactionSource = playlistRowInteraction,
                )
                .clickable(
                    interactionSource = playlistRowInteraction,
                    indication = null,
                ) { onOpenPlaylist(playlist) }
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            PlaylistCoverArtwork(
                playlist = playlist,
                tier = CoverArtTier.THUMBNAIL_240,
                contentDescription = playlist.name,
                cornerRadius = AmArtworkRadii.ListThumbDp.dp,
                modifier = Modifier.size(46.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = playlist.name,
                    style = AmTheme.typography.body.copy(fontWeight = FontWeight.Medium),
                    color = colors.labelPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = HomeShelfItem.formatPlaylistShelfSubtitle(playlist),
                    style = AmTheme.typography.caption1,
                    color = colors.labelSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Image(
                painter = rememberVectorPainter(AmIcons.ChevronRight),
                contentDescription = null,
                colorFilter = ColorFilter.tint(colors.labelTertiary),
                modifier = Modifier.size(14.dp),
            )
        }
        if (index < playlists.lastIndex) {
            AmHairlineDivider(startIndent = 78.dp)
        }
    }
}

private fun LazyListScope.pluginSearchPodcastItems(
    podcasts: List<Podcast>,
    keyPrefix: String,
    onOpenPodcast: (Podcast) -> Unit,
    onPlayPodcastLatest: (Podcast) -> Unit,
    canToggleSubscribePodcast: (Podcast) -> Boolean,
    isPodcastSubscribed: (Podcast) -> Boolean,
    onToggleSubscribePodcast: ((Podcast) -> Unit)?,
) {
    itemsIndexed(
        items = podcasts,
        key = { idx, pc -> "${keyPrefix}_${idx}_${pc.id}" },
        contentType = { _, _ -> "search_podcast_row" },
    ) { index, podcast ->
        val colors = AmTheme.colors
        val contextMenu = LocalAmContextMenuState.current
        val coverCoordsRef = remember(podcast.id) { arrayOfNulls<LayoutCoordinates>(1) }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .weiloTrackRowPressFeedback()
                .amContextMenuAnchorTrigger(
                    onTap = { onOpenPodcast(podcast) },
                    onOpenMenu = { anchorY, anchorBounds ->
                        val artworkBounds = coverCoordsRef[0]
                            ?.takeIf { it.isAttached }
                            ?.unclippedBoundsInRoot()
                            ?.takeIf { !it.isEmpty }
                            ?: anchorBounds
                        contextMenu?.showPodcastMenu(
                            podcast = podcast,
                            anchorYFraction = anchorY,
                            anchorBoundsInRoot = anchorBounds,
                            accentColor = colors.brandPrimary,
                            previewCard = AmContextMenuAlbumPreview(
                                title = podcast.title,
                                subtitle = formatPodcastCompactMeta(podcast),
                                coverRequest = SubsonicCoverRequest.fromPodcast(podcast, CoverArtTier.THUMBNAIL_240),
                                sourceArtworkBoundsInRoot = artworkBounds,
                                sourceCornerRadiusDp = AmArtworkRadii.ListThumbDp,
                                onPreviewClick = { _ ->
                                    onOpenPodcast(podcast)
                                    false
                                },
                            ),
                            onPlayLatest = onPlayPodcastLatest,
                            onOpenDetail = onOpenPodcast,
                            canToggleSubscribe = canToggleSubscribePodcast(podcast),
                            isSubscribed = isPodcastSubscribed(podcast),
                            onToggleSubscribe = onToggleSubscribePodcast,
                        )
                    },
                )
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AmCoverArtwork(
                request = SubsonicCoverRequest.fromPodcast(podcast, CoverArtTier.THUMBNAIL_240),
                contentDescription = podcast.title,
                shape = AmShapes.ArtworkThumb,
                modifier = Modifier
                    .size(46.dp)
                    .onPlaced { coords ->
                        if (coords.isAttached) {
                            coverCoordsRef[0] = coords
                        }
                    },
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = podcast.title,
                    style = AmTheme.typography.body.copy(fontWeight = FontWeight.Medium),
                    color = colors.labelPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = formatPodcastSubtitle(podcast).ifBlank { "播客" },
                    style = AmTheme.typography.caption1,
                    color = colors.labelSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Image(
                painter = rememberVectorPainter(AmIcons.ChevronRight),
                contentDescription = null,
                colorFilter = ColorFilter.tint(colors.labelTertiary),
                modifier = Modifier.size(14.dp),
            )
        }
        if (index < podcasts.lastIndex) {
            AmHairlineDivider(startIndent = 78.dp)
        }
    }
}
