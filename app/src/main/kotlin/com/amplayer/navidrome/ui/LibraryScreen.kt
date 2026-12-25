package com.amplayer.navidrome.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.compose.LazyPagingItems
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.RegisterAutomationScrollContainer
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.automation.ui.uiAutomationTarget
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.core.designsystem.components.AmLargeTitleHeader
import com.amplayer.navidrome.core.designsystem.components.AmPillButton
import com.amplayer.navidrome.core.designsystem.components.AmPinnedGlassTopBar
import com.amplayer.navidrome.core.designsystem.components.AmTabDestination
import com.amplayer.navidrome.core.designsystem.components.AmTopChromeMetrics
import com.amplayer.navidrome.core.designsystem.components.LocalAmBottomChromePadding
import com.amplayer.navidrome.core.designsystem.components.LocalAmBrowseBackdropAllowed
import com.amplayer.navidrome.core.designsystem.components.rememberAmHaptics
import com.amplayer.navidrome.core.designsystem.components.rememberLargeTitleCollapseState
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.weiloTrackRowPressFeedback
import com.amplayer.navidrome.core.designsystem.theme.AmHardwareShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.LibraryAlbumSortOrder
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerRouteRuntimeState
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.PluginLibrarySectionSpec
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.data.LibraryCategoryKey
import com.amplayer.navidrome.ui.common.LocalSongActions
import com.amplayer.navidrome.ui.library.LibraryCategoryReorderCard
import com.amplayer.navidrome.ui.library.LibraryHeaderCollapseMetrics
import com.amplayer.navidrome.ui.library.PluginCustomLibrarySectionsCard
import com.amplayer.navidrome.ui.library.computeLibraryLargeHeaderSafeTranslationYPx
import com.amplayer.navidrome.ui.library.computeLibraryLargeHeaderTrailingAlpha
import com.amplayer.navidrome.ui.library.computeLibraryPinnedActionsAlpha
import com.amplayer.navidrome.ui.library.libraryRootCatalogRecentlyAddedGridItems
import com.amplayer.navidrome.ui.library.libraryRootPluginPreviewGridItems
import com.amplayer.navidrome.ui.library.mapPluginHiddenCategoryTokenMatrix
import com.amplayer.navidrome.ui.library.reorderLibraryCategoriesMatrix
import com.amplayer.navidrome.ui.library.resolveLibraryCategoryCountLabelMatrix
import com.amplayer.navidrome.ui.library.resolveLibraryCategoryDividerInsetMatrix
import com.amplayer.navidrome.ui.library.resolveLibraryDisplayedCategoriesMatrix
import com.amplayer.navidrome.ui.library.shouldCollectFullLibraryOverviewMatrix
import com.amplayer.navidrome.ui.navigation.AlbumZoomAnchor
import com.amplayer.navidrome.ui.navigation.AlbumZoomTopChromeKey
import com.amplayer.navidrome.ui.navigation.BindBrowseScrollAnchor
import com.amplayer.navidrome.ui.navigation.BindDockScrollMinimization
import com.amplayer.navidrome.ui.navigation.BrowseScrollAnchor
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomController
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomTopChromeKey
import com.amplayer.navidrome.ui.navigation.LocalAnchorCardRegistry
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.ui.navigation.LocalMochiCardExpandRegistry
import com.amplayer.navidrome.ui.navigation.RootTabReselectOutcome
import com.amplayer.navidrome.ui.navigation.albumZoomSourceTopChrome
import com.amplayer.navidrome.ui.navigation.rememberBrowseScrollAnchor
import com.amplayer.navidrome.ui.navigation.resolveRootTabReselectOutcome
import com.amplayer.navidrome.ui.navigation.smoothScrollToTop
import com.amplayer.navidrome.ui.playlists.LocalPlaylistActions
import com.amplayer.navidrome.ui.plugin.PluginLibrarySignInCard
import com.amplayer.navidrome.ui.plugin.PluginLibraryState
import com.amplayer.navidrome.ui.server.LegacyArchitectureUpgradeNoticeCard
import com.amplayer.navidrome.ui.server.QuickSourceSwitcherOverlay
import com.amplayer.navidrome.ui.server.SourceSwitcherTriggerPill
import com.amplayer.navidrome.ui.server.avatarInitial
import com.amplayer.navidrome.ui.server.rememberLegacyMigrationUiBridge
import com.amplayer.navidrome.ui.server.shouldShowLegacyUpgradeNotice
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import ui.feice.mochi.basic.Text
import ui.feice.mochi.basic.rememberMochiAnchoredMenuController
import ui.feice.mochi.effect.overscroll.rememberMochiOverscrollEffect
import ui.feice.mochi.list.rememberMochiReorderState

@Immutable
sealed interface LibrarySubPage {
    val name: String

    data object ALL_ALBUMS : LibrarySubPage { override val name: String = "ALL_ALBUMS" }
    data object ALL_SONGS : LibrarySubPage { override val name: String = "ALL_SONGS" }
    data object ALL_ARTISTS : LibrarySubPage { override val name: String = "ALL_ARTISTS" }
    data object ALL_PLAYLISTS : LibrarySubPage { override val name: String = "ALL_PLAYLISTS" }
    data object ALL_GENRES : LibrarySubPage { override val name: String = "ALL_GENRES" }
    data object STARRED : LibrarySubPage { override val name: String = "STARRED" }
    data object MUSIC_FOLDERS : LibrarySubPage { override val name: String = "MUSIC_FOLDERS" }
    data object GENRE_ALBUMS : LibrarySubPage { override val name: String = "GENRE_ALBUMS" }
    data object ALL_PODCASTS : LibrarySubPage { override val name: String = "ALL_PODCASTS" }

    @Immutable
    data class GENRE_DETAIL(val genreName: String) : LibrarySubPage {
        override val name: String = "GENRE_DETAIL:$genreName"
    }

    @Immutable
    data class LOCAL_FOLDER(
        val rootId: String,
        val relativePath: String,
        val displayTitle: String,
    ) : LibrarySubPage {
        override val name: String = "LOCAL_FOLDER:$rootId:$relativePath"
    }

    @Immutable
    data class CUSTOM_SECTION(val sectionId: String) : LibrarySubPage {
        override val name: String = "CUSTOM_SECTION:$sectionId"
    }
}

@Stable
class LibrarySubPageScrollStates(
    val albumsGridState: LazyGridState,
    val genreAlbumsGridState: LazyGridState,
    val songsListState: LazyListState,
    val artistsListState: LazyListState,
    val playlistsListState: LazyListState,
    val genresListState: LazyListState,
    val starredListState: LazyListState,
    val starredGridState: LazyGridState,
    val foldersListState: LazyListState,
    val podcastsGridState: LazyGridState,
) {
    internal var lastAlbumSortOrder: LibraryAlbumSortOrder? = null
    internal var localReleaseYearSort: LibraryAlbumSortOrder? by mutableStateOf(null)
    internal var lastGenreName: String? = null
    internal val albumsScrollAnchor: BrowseScrollAnchor = BrowseScrollAnchor()
    internal val genreAlbumsScrollAnchor: BrowseScrollAnchor = BrowseScrollAnchor()
    private val customSectionGridStates = LinkedHashMap<String, LazyGridState>()
    private val localFolderListStates = LinkedHashMap<String, LazyListState>(16, 0.75f, true)
    private val genreAlbumsGridStates = LinkedHashMap<String, LazyGridState>(16, 0.75f, true)
    private val entryListStates = LinkedHashMap<Long, LazyListState>(MAX_NESTED_SCROLL_STATES, 0.75f, true)
    private val entryGridStates = LinkedHashMap<Long, LazyGridState>(MAX_NESTED_SCROLL_STATES, 0.75f, true)
    private val entryScrollAnchors = LinkedHashMap<Long, BrowseScrollAnchor>(MAX_NESTED_SCROLL_STATES, 0.75f, true)

    fun listStateForEntry(entryId: Long): LazyListState =
        entryListStates.getOrPut(entryId) { LazyListState() }.also {
            trimEntryMap(entryListStates, keepKey = entryId)
        }

    fun gridStateForEntry(entryId: Long): LazyGridState =
        entryGridStates.getOrPut(entryId) { LazyGridState() }.also {
            trimEntryMap(entryGridStates, keepKey = entryId)
        }

    fun scrollAnchorForEntry(entryId: Long): BrowseScrollAnchor =
        entryScrollAnchors.getOrPut(entryId) { BrowseScrollAnchor() }.also {
            trimEntryMap(entryScrollAnchors, keepKey = entryId)
        }

    /**
     * Retains only pushed Library sub-page scroll states still on the active back-stack (plus
     * [protectedEntryId] while its closing animation plays), so popping a sub-list or nested child
     * list and re-opening it always initializes cleanly at index 0 on Frame 0 while returning from
     * a deeper child preserves the parent's scroll offset.
     */
    fun retainEntries(
        activeEntryIds: Set<Long>,
        protectedEntryId: Long? = null,
    ) {
        pruneEntryMap(entryListStates, activeEntryIds, protectedEntryId)
        pruneEntryMap(entryGridStates, activeEntryIds, protectedEntryId)
        pruneEntryMap(entryScrollAnchors, activeEntryIds, protectedEntryId)
    }

    internal val trackedEntryListStateCount: Int
        get() = entryListStates.size

    internal val trackedEntryGridStateCount: Int
        get() = entryGridStates.size

    fun gridStateForCustomSection(sectionId: String): LazyGridState =
        customSectionGridStates.getOrPut(sectionId) { LazyGridState() }

    fun listStateForLocalFolder(rootId: String?, relativePath: String): LazyListState {
        if (rootId == null && relativePath.isEmpty()) return foldersListState
        val key = "${rootId.orEmpty()}|$relativePath"
        localFolderListStates[key]?.let { return it }
        if (localFolderListStates.size >= MAX_NESTED_SCROLL_STATES) {
            localFolderListStates.keys.firstOrNull()?.let { localFolderListStates.remove(it) }
        }
        return LazyListState().also { localFolderListStates[key] = it }
    }

    fun gridStateForGenre(genreName: String?): LazyGridState {
        val trimmed = genreName?.trim().orEmpty()
        if (trimmed.isEmpty()) return genreAlbumsGridState
        genreAlbumsGridStates[trimmed]?.let { return it }
        if (genreAlbumsGridStates.size >= MAX_NESTED_SCROLL_STATES) {
            genreAlbumsGridStates.keys.firstOrNull()?.let { genreAlbumsGridStates.remove(it) }
        }
        return LazyGridState().also { genreAlbumsGridStates[trimmed] = it }
    }

    private fun <V> trimEntryMap(map: LinkedHashMap<Long, V>, keepKey: Long) {
        while (map.size > MAX_NESTED_SCROLL_STATES) {
            val eldest = map.keys.firstOrNull { it != keepKey } ?: break
            map.remove(eldest)
        }
    }

    private fun <V> pruneEntryMap(
        map: LinkedHashMap<Long, V>,
        activeEntryIds: Set<Long>,
        protectedEntryId: Long?,
    ) {
        val iter = map.entries.iterator()
        while (iter.hasNext()) {
            val id = iter.next().key
            if (id !in activeEntryIds && id != protectedEntryId) {
                iter.remove()
            }
        }
    }

    private companion object {
        const val MAX_NESTED_SCROLL_STATES = 16
    }
}

@Composable
fun rememberLibrarySubPageScrollStates(): LibrarySubPageScrollStates {
    val albumsGridState = rememberLazyGridState()
    val genreAlbumsGridState = rememberLazyGridState()
    val songsListState = rememberLazyListState()
    val artistsListState = rememberLazyListState()
    val playlistsListState = rememberLazyListState()
    val genresListState = rememberLazyListState()
    val starredListState = rememberLazyListState()
    val starredGridState = rememberLazyGridState()
    val foldersListState = rememberLazyListState()
    val podcastsGridState = rememberLazyGridState()
    return remember(albumsGridState, genreAlbumsGridState, songsListState, artistsListState, playlistsListState, genresListState, starredListState, starredGridState, foldersListState, podcastsGridState) {
        LibrarySubPageScrollStates(albumsGridState, genreAlbumsGridState, songsListState, artistsListState, playlistsListState, genresListState, starredListState, starredGridState, foldersListState, podcastsGridState)
    }
}

@Composable
fun LibraryRootScreen(
    activeServer: ServerConfig?,
    overview: LibraryOverviewState = LibraryOverviewState(),
    pagedAlbums: LazyPagingItems<Album>?,
    hiddenCategories: ImmutableSet<LibraryCategoryKey>,
    counts: LibraryCountsState? = null,
    realAlbumCount: Int = 0,
    categoryOrder: ImmutableList<LibraryCategoryKey> = LibraryCategoryKey.DefaultOrder,
    onReorderCategories: (List<LibraryCategoryKey>) -> Unit = {},
    onScrollMinimizedChanged: (Boolean) -> Unit = {},
    onOpenSettings: (() -> Unit)? = null,
    onToggleCategoryVisible: (LibraryCategoryKey) -> Unit,
    onOpenCategory: (LibraryCategoryKey) -> Unit,
    onOpenAlbum: (Album) -> Unit,
    onOpenAlbumWithAnchor: ((Album, AlbumZoomAnchor) -> Unit)? = null,
    onPlayAlbumQuick: (Album, AlbumQuickPlayMode) -> Unit,
    onGoToArtists: (ServerId, ImmutableList<ArtistRef>) -> Unit,
    onOpenServers: () -> Unit,
    offlineMode: Boolean = false,
    downloadedCount: Int = 0,
    onOpenDownloads: (() -> Unit)? = null,
    listState: LazyListState = rememberLazyListState(),
    modifier: Modifier = Modifier,
    servers: ImmutableList<ServerConfig> = persistentListOf(),
    routeRuntimeStates: Map<ServerId, ServerRouteRuntimeState> = emptyMap(),
    onSelectServer: (ServerId) -> Unit = {},
    onAddLocalFolder: (String) -> Unit = {},
    reselectEvents: Flow<AmTabDestination>? = null,
    installedPlugins: ImmutableList<InstalledPlugin> = persistentListOf(),
    pluginLibrary: PluginLibraryState? = null,
    onOpenPluginAuth: (() -> Unit)? = null,
    onOpenCustomLibrarySection: (PluginLibrarySectionSpec) -> Unit = {},
    onOpenPodcast: (Podcast) -> Unit = {},
    onPlayPodcastLatest: (Podcast) -> Unit = {},
    canToggleSubscribePodcast: (Podcast) -> Boolean = { false },
    isPodcastSubscribed: (Podcast) -> Boolean = { it.subscribed },
    onToggleSubscribePodcast: ((Podcast) -> Unit)? = null,
    scrollAnchor: BrowseScrollAnchor = rememberBrowseScrollAnchor(),
) {
    val colors = AmTheme.colors
    val density = LocalDensity.current
    val bottomClearance = LocalAmBottomChromePadding.current
    val isNavTransitioning = LocalIsNavTransitioning.current
    val contextMenu = LocalAmContextMenuState.current
    val playlistActions = LocalPlaylistActions.current
    val songActions = LocalSongActions.current
    val haptics = rememberAmHaptics()
    val collapseState = rememberLargeTitleCollapseState(
        listState = listState,
        collapseStartDp = LibraryHeaderCollapseMetrics.CollapseStartDp,
        collapseEndDp = LibraryHeaderCollapseMetrics.CollapseEndDp,
        pinThresholdDp = LibraryHeaderCollapseMetrics.PinThresholdDp,
    )
    RegisterAutomationScrollContainer(
        containerId = "library",
        listState = listState,
        scrollAnchor = scrollAnchor,
        collapseState = collapseState,
        collapseStartDp = LibraryHeaderCollapseMetrics.CollapseStartDp.value,
        pinThresholdDp = LibraryHeaderCollapseMetrics.PinThresholdDp.value,
        collapseEndDp = LibraryHeaderCollapseMetrics.CollapseEndDp.value,
    )
    val headerTopOffsetPx = with(density) { AmTopChromeMetrics.TopOffset.toPx() }
    val headerCollapseStartPx = with(density) { LibraryHeaderCollapseMetrics.CollapseStartDp.toPx() }
    val headerPinThresholdPx = with(density) { LibraryHeaderCollapseMetrics.PinThresholdDp.toPx() }
    val headerCollapseEndPx = with(density) { LibraryHeaderCollapseMetrics.CollapseEndDp.toPx() }
    val readHeaderScrollPx: () -> Float = remember(listState, headerCollapseEndPx, headerPinThresholdPx) {
        { if (listState.firstVisibleItemIndex == 0) listState.firstVisibleItemScrollOffset.toFloat() else headerCollapseEndPx + headerPinThresholdPx + 1f }
    }
    var editMode by remember { mutableStateOf(false) }

    val normalizedOrder = remember(categoryOrder) {
        LibraryCategoryKey.normalizeOrder(categoryOrder.map { it.name })
    }
    var workingCategoryOrder by remember { mutableStateOf(normalizedOrder.toList()) }
    var pendingCommittedOrder by remember { mutableStateOf<List<LibraryCategoryKey>?>(null) }
    LaunchedEffect(normalizedOrder, editMode) {
        if (pendingCommittedOrder != null && normalizedOrder == pendingCommittedOrder) {
            pendingCommittedOrder = null
        }
        if (!editMode && pendingCommittedOrder == null) {
            workingCategoryOrder = normalizedOrder.toList()
        }
    }
    val currentOnReorderCategories by rememberUpdatedState(onReorderCategories)

    val scrollToTopActiveRef = remember { BooleanArray(1) }
    val latestOnScrollMinimizedChanged by rememberUpdatedState(onScrollMinimizedChanged)
    val viewportHeightFallbackPx = with(density) { 800.dp.toPx() }

    BindDockScrollMinimization(
        listState = listState,
        onScrollMinimizedChanged = onScrollMinimizedChanged,
        allowUpwardExpand = true,
        suppressMinimizationProvider = { scrollToTopActiveRef[0] },
    )

    LaunchedEffect(reselectEvents, listState, viewportHeightFallbackPx) {
        if (reselectEvents == null) return@LaunchedEffect
        var scrollToTopJob: Job? = null
        reselectEvents.collect { tab ->
            if (tab != AmTabDestination.LIBRARY) return@collect
            when (
                resolveRootTabReselectOutcome(
                    tab = tab,
                    firstVisibleItemIndex = listState.firstVisibleItemIndex,
                    firstVisibleItemScrollOffset = listState.firstVisibleItemScrollOffset,
                    isScrollToTopInProgress = scrollToTopActiveRef[0],
                    isHomeRefreshing = false,
                )
            ) {
                RootTabReselectOutcome.SCROLL_TO_TOP -> {
                    scrollAnchor.clear()
                    scrollToTopActiveRef[0] = true
                    latestOnScrollMinimizedChanged(false)
                    scrollToTopJob?.cancel()
                    scrollToTopJob = launch {
                        try {
                            listState.smoothScrollToTop(viewportHeightFallbackPx = viewportHeightFallbackPx)
                            latestOnScrollMinimizedChanged(false)
                        } finally {
                            scrollToTopActiveRef[0] = false
                        }
                    }
                }
                RootTabReselectOutcome.REFRESH_HOME,
                RootTabReselectOutcome.NO_OP,
                -> Unit
            }
        }
    }

    val isPluginSource = activeServer?.isPlugin == true
    val scopedPluginLibrary = if (isPluginSource && pluginLibrary?.serverId == activeServer?.id) {
        pluginLibrary
    } else {
        null
    }
    val libraryAlbumRowCountHint = if (isPluginSource) {
        ((scopedPluginLibrary?.savedAlbums?.size ?: 0) + 1) / 2
    } else {
        ((pagedAlbums?.itemCount ?: 0) + 1) / 2
    }
    BindBrowseScrollAnchor(
        listState = listState,
        anchor = scrollAnchor,
        itemCountHint = libraryAlbumRowCountHint,
    )
    val openAlbumPreservingScroll: (Album) -> Unit = remember(onOpenAlbum, listState, scrollAnchor) {
        { album ->
            scrollAnchor.captureBeforeNavigation(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset)
            onOpenAlbum(album)
        }
    }
    val openAlbumWithAnchorPreservingScroll: ((Album, AlbumZoomAnchor) -> Unit)? = remember(onOpenAlbumWithAnchor, listState, scrollAnchor) {
        onOpenAlbumWithAnchor?.let { delegate ->
            { album, anchor ->
                scrollAnchor.captureBeforeNavigation(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset)
                delegate(album, anchor)
            }
        }
    }
    val supportsPodcasts = scopedPluginLibrary?.let {
        it.supportsPodcastFeature || it.subscribedPodcasts.isNotEmpty()
    } ?: false
    val pluginCustomSections = scopedPluginLibrary?.librarySections ?: persistentListOf()
    val displayedCategories = resolveLibraryDisplayedCategories(
        normalizedOrder = normalizedOrder,
        workingOrder = workingCategoryOrder,
        pendingCommittedOrder = pendingCommittedOrder,
        hiddenCategories = hiddenCategories,
        editMode = editMode,
        showDownloads = onOpenDownloads != null,
        isPluginSource = isPluginSource,
        supportsPodcasts = supportsPodcasts,
        pluginCapabilities = scopedPluginLibrary?.capabilities,
        pluginHiddenCategories = scopedPluginLibrary?.hiddenLibraryCategories.orEmpty(),
        hasFavoriteCustomSections = scopedPluginLibrary?.favoriteCustomSections?.isNotEmpty() == true,
    )
    val currentDisplayedCategories by rememberUpdatedState(displayedCategories)
    val reorderState = rememberMochiReorderState { from, to ->
        val updated = reorderLibraryCategories(workingCategoryOrder, currentDisplayedCategories, from, to) ?: return@rememberMochiReorderState
        workingCategoryOrder = updated
        pendingCommittedOrder = updated
        currentOnReorderCategories(updated)
    }

    val browseBackdropAllowed = LocalAmBrowseBackdropAllowed.current
    val albumZoomController = LocalAlbumZoomController.current
    val anchorRegistry = LocalAnchorCardRegistry.current
    val mochiCardRegistry = LocalMochiCardExpandRegistry.current
    val isOccludedByAlbumZoom = albumZoomController != null &&
        albumZoomController.isActive &&
        albumZoomController.phase == JellyZoomPhase.SETTLED
    val topBarBackdrop = rememberLiquidBackdrop()
    val statusBarInsets = WindowInsets.statusBars
    val topBarMaxRecordHeightProvider = remember(statusBarInsets, density) {
        {
            statusBarInsets.getTop(density) + with(density) {
                AmTopChromeMetrics.backdropMaxRecordContentHeight().roundToPx()
            }
        }
    }
    val switcherBackdrop = rememberLiquidBackdrop()
    val switcherController = rememberMochiAnchoredMenuController()
    var showSourceSwitcher by rememberSaveable { mutableStateOf(false) }
    val isSwitcherBackdropActive = showSourceSwitcher || switcherController.isOverlayMounted
    var isTopBarGlassVisible by remember { mutableStateOf(false) }
    val topBarBackdropEnabled = (collapseState.isPinned || isTopBarGlassVisible) &&
        !isOccludedByAlbumZoom &&
        browseBackdropAllowed()
    val switcherServers = remember(servers, activeServer) {
        when {
            servers.isNotEmpty() -> servers
            activeServer != null -> persistentListOf(activeServer)
            else -> persistentListOf()
        }
    }

    val rootTopChromeKey = remember { AlbumZoomTopChromeKey(stableId = "library_root") }
    val needsTopChromePatch = albumZoomController?.isActive == true ||
        anchorRegistry?.activeTopChromeKey == rootTopChromeKey
    val rootOverscroll = rememberMochiOverscrollEffect()
    val hoistedReorderIcon = WeiloMochiIcons.reorderThree()
    val hoistedChevronForward = WeiloMochiIcons.chevronForward()
    val activePluginMeta = remember(activeServer, installedPlugins) {
        activeServer?.takeIf { it.isPlugin }?.let { srv -> installedPlugins.firstOrNull { it.serverId == srv.id } }
    }
    val migrationBridge = rememberLegacyMigrationUiBridge()
    val pendingLegacyCount by migrationBridge.pendingLegacyCount.collectAsStateWithLifecycle()
    val showLegacyUpgradeNotice = shouldShowLegacyUpgradeNotice(activeServer?.isSubsonic == true, pendingLegacyCount)

    CompositionLocalProvider(LocalAlbumZoomTopChromeKey provides rootTopChromeKey) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .testTag("library_root_screen")
                .background(colors.bgCanvas),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .liquidGlassSource(
                        backdrop = switcherBackdrop,
                        enabled = isSwitcherBackdropActive,
                        freezeRecording = { !showSourceSwitcher && switcherController.isOverlayMounted },
                    ),
            ) {
                LazyColumn(
                    state = listState,
                    userScrollEnabled = !reorderState.isDragging,
                    overscrollEffect = if (reorderState.isDragging) null else rootOverscroll,
                    modifier = Modifier
                        .fillMaxSize()
                        .liquidGlassSource(
                            backdrop = topBarBackdrop,
                            enabled = topBarBackdropEnabled,
                            freezeRecording = {
                                isNavTransitioning && anchorRegistry?.activeTopChromeKey != rootTopChromeKey &&
                                    anchorRegistry?.isActiveFlightClosing != true &&
                                    mochiCardRegistry?.activeTopChromeKey != rootTopChromeKey &&
                                    mochiCardRegistry?.isActiveFlightClosing != true
                            },
                            onDrawOverlay = if (needsTopChromePatch) {
                                { backdropOriginInRoot ->
                                    albumZoomController?.drawPatchedSourceArtworkInBackdrop(
                                        key = rootTopChromeKey,
                                        backdropOriginInRoot = backdropOriginInRoot,
                                        drawScope = this,
                                    )
                                    anchorRegistry?.drawPatchedAnchorCardInBackdrop(
                                        key = rootTopChromeKey,
                                        backdropOriginInRoot = backdropOriginInRoot,
                                        drawScope = this,
                                    )
                                }
                            } else {
                                null
                            },
                            maxRecordHeightPxProvider = topBarMaxRecordHeightProvider,
                        )
                        .background(colors.bgCanvas)
                        .testTag("library_root_list"),
                    contentPadding = PaddingValues(bottom = bottomClearance + 16.dp),
                ) {
                    item(key = "library_large_header", contentType = "library_large_header") {
                        val libraryTitle = stringResource(R.string.bm_library_title)
                        Box(modifier = Modifier.fillMaxWidth().statusBarsPadding()) {
                            AmLargeTitleHeader(
                                title = libraryTitle,
                                collapseState = collapseState,
                                includeTopBarSpacer = false,
                                modifier = Modifier
                                    .graphicsLayer { translationY = computeLibraryLargeHeaderSafeTranslationYPx(readHeaderScrollPx(), headerTopOffsetPx) }
                                    .uiAutomationTarget("library.header.title", "header", libraryTitle, interactive = false),
                                trailingContent = {
                                    if (!collapseState.isPinned) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            modifier = Modifier.graphicsLayer { alpha = computeLibraryLargeHeaderTrailingAlpha(readHeaderScrollPx(), headerCollapseStartPx, headerPinThresholdPx) },
                                        ) {
                                            if (activeServer != null) {
                                                SourceSwitcherTriggerPill(
                                                    activeServer = activeServer,
                                                    runtimeState = routeRuntimeStates[activeServer.id],
                                                    pluginMeta = activePluginMeta,
                                                    onClick = { showSourceSwitcher = true },
                                                    isCompact = true,
                                                    modifier = Modifier.widthIn(max = 124.dp),
                                                )
                                            }
                                            val editToggleInteraction = remember { MutableInteractionSource() }
                                            val editLabel = stringResource(if (editMode) R.string.bm_done else R.string.bm_edit)
                                            val onToggleEdit: () -> Unit = {
                                                haptics.tick()
                                                if (!editMode) workingCategoryOrder = (pendingCommittedOrder ?: normalizedOrder).toList()
                                                editMode = !editMode
                                            }
                                            Text(
                                                text = editLabel, style = AmTheme.typography.headline, color = colors.brandText,
                                                modifier = Modifier.testTag("library_edit_toggle")
                                                    .automationTarget("library.edit", AutomationTargetType.BUTTON, label = editLabel, selected = editMode, onClick = onToggleEdit)
                                                    .clip(AmHardwareShapes.SearchField)
                                                    .weiloTrackRowPressFeedback(shape = AmHardwareShapes.SearchField, interactionSource = editToggleInteraction, tint = colors.brandPrimary)
                                                    .clickable(interactionSource = editToggleInteraction, indication = null, onClick = onToggleEdit)
                                                    .padding(horizontal = 6.dp, vertical = 6.dp),
                                            )
                                            if (activeServer != null && onOpenSettings != null) {
                                                UserAvatarButton(initial = activeServer.avatarInitial(),
                                                    onClick = onOpenSettings, isCompact = true)
                                            }
                                        }
                                    }
                                },
                            )
                        }
                    }

                    if (showLegacyUpgradeNotice) {
                        item(key = "library_legacy_upgrade_notice", contentType = "legacy_upgrade_notice") {
                            LegacyArchitectureUpgradeNoticeCard(
                                bridge = migrationBridge,
                                activeServerIsLegacy = activeServer?.isSubsonic == true,
                                onExportBackup = onOpenSettings ?: onOpenServers,
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                            )
                        }
                    }

                    if (activeServer == null) {
                        item(key = "library_empty_server", contentType = "library_empty_server") {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp, vertical = 32.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.bm_library_not_connected_title),
                                    style = AmTheme.typography.title3,
                                    color = colors.labelPrimary,
                                )
                                Text(
                                    text = stringResource(R.string.bm_library_not_connected_message),
                                    style = AmTheme.typography.subhead,
                                    color = colors.labelSecondary,
                                )
                                AmPillButton(
                                    text = stringResource(R.string.bm_library_connect_server_cta),
                                    onClick = onOpenServers,
                                )
                            }
                        }
                    } else {
                        if (displayedCategories.isNotEmpty()) {
                            item(key = "library_categories_card", contentType = "library_categories_card") {
                                LibraryCategoryReorderCard(
                                    displayedCategories = displayedCategories,
                                    hiddenCategories = hiddenCategories,
                                    editMode = editMode,
                                    offlineMode = offlineMode,
                                    reorderState = reorderState,
                                    hoistedReorderIcon = hoistedReorderIcon,
                                    hoistedChevronForward = hoistedChevronForward,
                                    counts = counts,
                                    overview = overview,
                                    realAlbumCount = realAlbumCount,
                                    downloadedCount = downloadedCount,
                                    activeServer = activeServer,
                                    scopedPluginLibrary = scopedPluginLibrary,
                                    onToggleCategoryVisible = onToggleCategoryVisible,
                                    onOpenDownloads = onOpenDownloads,
                                    onOpenCategory = onOpenCategory,
                                    onHapticTick = haptics::tick,
                                )
                            }
                        }

                        if (isPluginSource && pluginCustomSections.isNotEmpty()) {
                            item(key = "plugin_custom_library_sections_card", contentType = "plugin_custom_library_sections_card") {
                                PluginCustomLibrarySectionsCard(
                                    pluginCustomSections = pluginCustomSections,
                                    scopedPluginLibrary = scopedPluginLibrary,
                                    hoistedChevronForward = hoistedChevronForward,
                                    onOpenCustomLibrarySection = onOpenCustomLibrarySection,
                                    onHapticTick = haptics::tick,
                                )
                            }
                        }

                        if (isPluginSource && scopedPluginLibrary?.showSignInPrompt == true && onOpenPluginAuth != null) {
                            item(key = "plugin_library_signin", contentType = "plugin_library_signin") {
                                PluginLibrarySignInCard(
                                    onSignIn = onOpenPluginAuth,
                                    modifier = Modifier
                                        .padding(horizontal = 20.dp)
                                        .padding(top = 12.dp, bottom = 4.dp),
                                )
                            }
                        }

                        if (isPluginSource) {
                            libraryRootPluginPreviewGridItems(
                                colors = colors,
                                scopedPluginLibrary = scopedPluginLibrary,
                                supportsPodcasts = supportsPodcasts,
                                contextMenu = contextMenu,
                                playlistActions = playlistActions,
                                songActions = songActions,
                                onOpenCategory = onOpenCategory,
                                onOpenAlbum = openAlbumPreservingScroll,
                                onOpenAlbumWithAnchor = openAlbumWithAnchorPreservingScroll,
                                onPlayAlbumQuick = onPlayAlbumQuick,
                                onGoToArtists = onGoToArtists,
                                onOpenPodcast = onOpenPodcast,
                                onPlayPodcastLatest = onPlayPodcastLatest,
                                canToggleSubscribePodcast = canToggleSubscribePodcast,
                                isPodcastSubscribed = isPodcastSubscribed,
                                onToggleSubscribePodcast = onToggleSubscribePodcast,
                            )
                        } else {
                            libraryRootCatalogRecentlyAddedGridItems(
                                colors = colors,
                                pagedAlbums = pagedAlbums,
                                contextMenu = contextMenu,
                                playlistActions = playlistActions,
                                songActions = songActions,
                                onOpenCategory = onOpenCategory,
                                onOpenAlbum = openAlbumPreservingScroll,
                                onOpenAlbumWithAnchor = openAlbumWithAnchorPreservingScroll,
                                onPlayAlbumQuick = onPlayAlbumQuick,
                                onGoToArtists = onGoToArtists,
                            )
                        }
                    }
                }

                AmPinnedGlassTopBar(
                    title = stringResource(R.string.bm_library_title),
                    visible = collapseState.isPinned,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .albumZoomSourceTopChrome(rootTopChromeKey),
                    backdrop = topBarBackdrop,
                    canSampleBackdrop = { topBarBackdropEnabled },
                    onGlassVisibleChanged = { isTopBarGlassVisible = it },
                    useProgressiveScrim = true,
                    showCollapsedTitle = false,
                    actions = {
                        if (collapseState.isPinned && activeServer != null) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.graphicsLayer {
                                    alpha = computeLibraryPinnedActionsAlpha(readHeaderScrollPx(), headerPinThresholdPx, headerCollapseEndPx)
                                },
                            ) {
                                SourceSwitcherTriggerPill(
                                    activeServer = activeServer,
                                    runtimeState = routeRuntimeStates[activeServer.id],
                                    pluginMeta = activePluginMeta,
                                    onClick = { showSourceSwitcher = true },
                                    isCompact = true,
                                )
                                if (onOpenSettings != null) {
                                    UserAvatarButton(initial = activeServer.avatarInitial(), onClick = onOpenSettings, isCompact = true)
                                }
                            }
                        }
                    },
                )
            }

            QuickSourceSwitcherOverlay(
                visible = showSourceSwitcher,
                servers = switcherServers,
                activeServerId = activeServer?.id,
                routeRuntimeStates = routeRuntimeStates,
                backdrop = switcherBackdrop,
                onSelectServer = onSelectServer,
                onAddLocalFolder = onAddLocalFolder,
                onManageSources = onOpenServers,
                onDismiss = { showSourceSwitcher = false },
                installedPlugins = installedPlugins,
                controller = switcherController,
            )
        }
    }
}

internal fun resolveLibraryCategoryCountLabel(
    category: LibraryCategoryKey, counts: LibraryCountsState?, overview: LibraryOverviewState,
    realAlbumCount: Int, downloadedCount: Int, activeServer: ServerConfig, pluginLibrary: PluginLibraryState? = null,
): String = resolveLibraryCategoryCountLabelMatrix(category, counts, overview, realAlbumCount, downloadedCount, activeServer, pluginLibrary)

internal fun shouldCollectFullLibraryOverview(subPage: LibrarySubPage, isLocalFolder: Boolean): Boolean =
    shouldCollectFullLibraryOverviewMatrix(subPage, isLocalFolder)

internal fun mapPluginHiddenCategoryToken(token: String): LibraryCategoryKey? = mapPluginHiddenCategoryTokenMatrix(token)

internal fun resolveLibraryDisplayedCategories(
    normalizedOrder: List<LibraryCategoryKey>, workingOrder: List<LibraryCategoryKey>, pendingCommittedOrder: List<LibraryCategoryKey>?,
    hiddenCategories: Set<LibraryCategoryKey>, editMode: Boolean, showDownloads: Boolean,
    isPluginSource: Boolean = false, supportsPodcasts: Boolean = false, pluginCapabilities: SourceCapabilities? = null,
    pluginHiddenCategories: List<String> = emptyList(), hasFavoriteCustomSections: Boolean = false,
): List<LibraryCategoryKey> = resolveLibraryDisplayedCategoriesMatrix(
    normalizedOrder, workingOrder, pendingCommittedOrder, hiddenCategories, editMode, showDownloads,
    isPluginSource, supportsPodcasts, pluginCapabilities, pluginHiddenCategories, hasFavoriteCustomSections,
)

internal fun reorderLibraryCategories(
    workingOrder: List<LibraryCategoryKey>, displayedOrder: List<LibraryCategoryKey>, fromIndex: Int, toIndex: Int,
): List<LibraryCategoryKey>? = reorderLibraryCategoriesMatrix(workingOrder, displayedOrder, fromIndex, toIndex)

internal fun resolveLibraryCategoryDividerInset(editMode: Boolean): Dp = resolveLibraryCategoryDividerInsetMatrix(editMode)

internal fun <T : Any> LazyPagingItems<T>.safeGet(index: Int): T? = if (index in 0 until itemCount) this[index] else null
