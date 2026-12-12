package com.amplayer.navidrome.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.paging.compose.LazyPagingItems
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.contextmenu.AmContextMenuAlbumPreview
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.AmLargeTitleHeader
import com.amplayer.navidrome.core.designsystem.components.AmPillButton
import com.amplayer.navidrome.core.designsystem.components.AmPinnedGlassTopBar
import com.amplayer.navidrome.core.designsystem.components.AmTabDestination
import com.amplayer.navidrome.core.designsystem.components.AmTopChromeMetrics
import com.amplayer.navidrome.core.designsystem.components.LocalAmBottomChromePadding
import com.amplayer.navidrome.core.designsystem.components.LocalAmBrowseBackdropAllowed
import com.amplayer.navidrome.core.designsystem.components.rememberAmHaptics
import com.amplayer.navidrome.core.designsystem.components.rememberLargeTitleCollapseState
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListCard
import com.amplayer.navidrome.core.designsystem.mochi.weiloMochiListColors
import com.amplayer.navidrome.core.designsystem.mochi.weiloTrackRowPressFeedback
import com.amplayer.navidrome.core.designsystem.theme.AmArtworkRadii
import com.amplayer.navidrome.core.designsystem.theme.AmHardwareShapes
import com.amplayer.navidrome.core.designsystem.theme.AmMotion
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.rememberScaledMochiSpring
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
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
import com.amplayer.navidrome.local.LocalFolderManifestCodec
import com.amplayer.navidrome.ui.common.LocalSongActions
import com.amplayer.navidrome.ui.common.pluginSectionIcon
import com.amplayer.navidrome.ui.common.podcast
import com.amplayer.navidrome.ui.navigation.AlbumZoomAnchor
import com.amplayer.navidrome.ui.navigation.AlbumZoomTopChromeKey
import com.amplayer.navidrome.ui.navigation.BindDockScrollMinimization
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomController
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomTopChromeKey
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.ui.navigation.RootTabReselectOutcome
import com.amplayer.navidrome.ui.navigation.albumZoomSourceTopChrome
import com.amplayer.navidrome.ui.navigation.resolveRootTabReselectOutcome
import com.amplayer.navidrome.ui.navigation.smoothScrollToTop
import com.amplayer.navidrome.ui.playlists.LocalPlaylistActions
import com.amplayer.navidrome.ui.plugin.PluginLibrarySignInCard
import com.amplayer.navidrome.ui.plugin.PluginLibraryState
import com.amplayer.navidrome.ui.plugin.PodcastGridCard
import com.amplayer.navidrome.ui.server.QuickSourceSwitcherOverlay
import com.amplayer.navidrome.ui.server.SourceSwitcherTriggerPill
import kotlin.math.roundToInt
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import ui.feice.mochi.basic.MochiBadge
import ui.feice.mochi.basic.MochiCheckbox
import ui.feice.mochi.basic.MochiCheckboxColors
import ui.feice.mochi.basic.rememberMochiAnchoredMenuController
import ui.feice.mochi.effect.overscroll.rememberMochiOverscrollEffect
import ui.feice.mochi.list.MochiListColors
import ui.feice.mochi.list.mochiListDivider
import ui.feice.mochi.list.mochiReorderable
import ui.feice.mochi.list.rememberMochiReorderState

@Immutable
sealed interface LibrarySubPage {
    val name: String

    data object ALL_ALBUMS : LibrarySubPage {
        override val name: String = "ALL_ALBUMS"
    }

    data object ALL_SONGS : LibrarySubPage {
        override val name: String = "ALL_SONGS"
    }

    data object ALL_ARTISTS : LibrarySubPage {
        override val name: String = "ALL_ARTISTS"
    }

    data object ALL_PLAYLISTS : LibrarySubPage {
        override val name: String = "ALL_PLAYLISTS"
    }

    data object ALL_GENRES : LibrarySubPage {
        override val name: String = "ALL_GENRES"
    }

    data object STARRED : LibrarySubPage {
        override val name: String = "STARRED"
    }

    data object MUSIC_FOLDERS : LibrarySubPage {
        override val name: String = "MUSIC_FOLDERS"
    }

    data object GENRE_ALBUMS : LibrarySubPage {
        override val name: String = "GENRE_ALBUMS"
    }

    data object ALL_PODCASTS : LibrarySubPage {
        override val name: String = "ALL_PODCASTS"
    }

    @Immutable
    data class CUSTOM_SECTION(val sectionId: String) : LibrarySubPage {
        override val name: String = "CUSTOM_SECTION:$sectionId"
    }
}

/**
 * Hoisted scroll states for every [LibrarySubPage] so navigating into an Album, Artist, Playlist,
 * Podcast, Custom Section, or Genre and pressing Back resumes at the exact prior scroll offset.
 */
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
    private val customSectionGridStates = LinkedHashMap<String, LazyGridState>()

    fun gridStateForCustomSection(sectionId: String): LazyGridState =
        customSectionGridStates.getOrPut(sectionId) { LazyGridState() }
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
    return remember(
        albumsGridState,
        genreAlbumsGridState,
        songsListState,
        artistsListState,
        playlistsListState,
        genresListState,
        starredListState,
        starredGridState,
        foldersListState,
        podcastsGridState,
    ) {
        LibrarySubPageScrollStates(
            albumsGridState = albumsGridState,
            genreAlbumsGridState = genreAlbumsGridState,
            songsListState = songsListState,
            artistsListState = artistsListState,
            playlistsListState = playlistsListState,
            genresListState = genresListState,
            starredListState = starredListState,
            starredGridState = starredGridState,
            foldersListState = foldersListState,
            podcastsGridState = podcastsGridState,
        )
    }
}

private val LibraryCategoryCardCorner = 26.dp
private val LibraryEditCheckSlotWidth = 36.dp
private val LibraryEditDragHandleWidth = 40.dp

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
) {
    val colors = AmTheme.colors
    val density = LocalDensity.current
    val bottomClearance = LocalAmBottomChromePadding.current
    val isNavTransitioning = LocalIsNavTransitioning.current
    val contextMenu = LocalAmContextMenuState.current
    val playlistActions = LocalPlaylistActions.current
    val songActions = LocalSongActions.current
    val haptics = rememberAmHaptics()
    val collapseState = rememberLargeTitleCollapseState(listState)
    var editMode by remember { mutableStateOf(false) }

    val normalizedOrder = remember(categoryOrder) {
        LibraryCategoryKey.normalizeOrder(categoryOrder.map { it.name })
    }
    var workingCategoryOrder by remember {
        mutableStateOf(normalizedOrder.toList())
    }
    var pendingCommittedOrder by remember {
        mutableStateOf<List<LibraryCategoryKey>?>(null)
    }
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
                    scrollToTopActiveRef[0] = true
                    latestOnScrollMinimizedChanged(false)
                    scrollToTopJob?.cancel()
                    scrollToTopJob = launch {
                        try {
                            listState.smoothScrollToTop(
                                viewportHeightFallbackPx = viewportHeightFallbackPx,
                            )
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
        val updated = reorderLibraryCategories(
            workingOrder = workingCategoryOrder,
            displayedOrder = currentDisplayedCategories,
            fromIndex = from,
            toIndex = to,
        ) ?: return@rememberMochiReorderState
        workingCategoryOrder = updated
        pendingCommittedOrder = updated
        currentOnReorderCategories(updated)
    }

    val browseBackdropAllowed = LocalAmBrowseBackdropAllowed.current
    val albumZoomController = LocalAlbumZoomController.current
    val isOccludedByAlbumZoom = albumZoomController != null &&
        albumZoomController.isActive &&
        albumZoomController.phase == JellyZoomPhase.SETTLED
    val topBarBackdrop = rememberLiquidBackdrop()
    val statusBarInsets = WindowInsets.statusBars
    val topBarMaxRecordHeightProvider = remember(statusBarInsets, density) {
        {
            statusBarInsets.getTop(density) + with(density) {
                (AmTopChromeMetrics.TopOffset + AmTopChromeMetrics.ControlRowHeight + 64.dp).roundToPx()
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

    val rootTopChromeKey = remember { AlbumZoomTopChromeKey() }
    val rootOverscroll = rememberMochiOverscrollEffect()
    val hoistedReorderIcon = WeiloMochiIcons.reorderThree()
    val hoistedChevronForward = WeiloMochiIcons.chevronForward()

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
                    freezeRecording = { isNavTransitioning },
                    onDrawOverlay = if (albumZoomController?.isActive == true) {
                        { backdropOriginInRoot ->
                            albumZoomController.drawPatchedSourceArtworkInBackdrop(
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
            item(key = "library_large_header") {
                AmLargeTitleHeader(
                    title = "资料库",
                    collapseState = collapseState,
                    trailingContent = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (activeServer != null) {
                                SourceSwitcherTriggerPill(
                                    activeServer = activeServer,
                                    runtimeState = routeRuntimeStates[activeServer.id],
                                    onClick = { showSourceSwitcher = true },
                                    isCompact = true,
                                    modifier = Modifier.widthIn(max = 104.dp),
                                )
                            }
                            val editToggleInteraction = remember { MutableInteractionSource() }
                            Text(
                                text = if (editMode) "完成" else "编辑",
                                style = AmTheme.typography.headline,
                                color = colors.brandText,
                                modifier = Modifier
                                    .testTag("library_edit_toggle")
                                    .clip(AmHardwareShapes.SearchField)
                                    .weiloTrackRowPressFeedback(
                                        shape = AmHardwareShapes.SearchField,
                                        interactionSource = editToggleInteraction,
                                        tint = colors.brandPrimary,
                                    )
                                    .clickable(
                                        interactionSource = editToggleInteraction,
                                        indication = null,
                                    ) {
                                        haptics.tick()
                                        if (!editMode) {
                                            workingCategoryOrder = (pendingCommittedOrder ?: normalizedOrder).toList()
                                        }
                                        editMode = !editMode
                                    }
                                    .padding(horizontal = 6.dp, vertical = 6.dp),
                            )
                            if (activeServer != null && onOpenSettings != null) {
                                UserAvatarButton(
                                    initial = activeServer.username.take(1).uppercase().ifBlank { "A" },
                                    onClick = onOpenSettings,
                                    isCompact = true,
                                )
                            }
                        }
                    },
                )
            }

            if (activeServer == null) {
                item(key = "library_empty_server") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = "尚未连接 Navidrome 曲库",
                            style = AmTheme.typography.title3,
                            color = colors.labelPrimary,
                        )
                        Text(
                            text = "添加你的自建 Navidrome 或 OpenSubsonic 服务器后，即可离线优先浏览全部专辑、艺人、歌单与收藏。",
                            style = AmTheme.typography.subhead,
                            color = colors.labelSecondary,
                        )
                        AmPillButton(
                            text = "连接 Navidrome 服务器",
                            onClick = onOpenServers,
                        )
                    }
                }
            } else {
                // iOS 26 inset-grouped 26dp Mochi category card with MochiReorder long-press drag-to-reorder
                if (displayedCategories.isNotEmpty()) {
                item(key = "library_categories_card") {
                    val listColors = weiloMochiListColors()
                    val cardContainerColor = if (colors.isDark) listColors.container else colors.bgGroupedPrimary
                    val cardListColors = remember(listColors, cardContainerColor) {
                        if (listColors.container == cardContainerColor) {
                            listColors
                        } else {
                            MochiListColors(
                                container = cardContainerColor,
                                content = listColors.content,
                                secondary = listColors.secondary,
                                divider = listColors.divider,
                                highlight = listColors.highlight,
                                accent = listColors.accent,
                                destructive = listColors.destructive,
                                chevron = listColors.chevron,
                            )
                        }
                    }
                    val draggedRowContainerColor = if (colors.isDark) colors.surfaceElevated else colors.surfaceCard
                    val visibleCategoryCount = remember(displayedCategories, hiddenCategories) {
                        displayedCategories.count { it !in hiddenCategories }
                    }
                    val editControlSpring = rememberScaledMochiSpring(AmMotion.Control)
                    val editProgressState = animateFloatAsState(
                        targetValue = if (editMode) 1f else 0f,
                        animationSpec = editControlSpring,
                        label = "library_category_edit_progress",
                    )
                    val dividerInset = resolveLibraryCategoryDividerInset(editMode)
                    val categoryCheckColors = remember(colors.brandPrimary, colors.onBrandPrimary, colors.labelTertiary) {
                        MochiCheckboxColors(
                            checked = colors.brandPrimary,
                            checkmark = colors.onBrandPrimary,
                            ring = colors.labelTertiary,
                        )
                    }

                    WeiloMochiListCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 4.dp),
                        showDividers = !reorderState.isDragging,
                        animateHeight = false,
                        colors = cardListColors,
                    ) {
                        displayedCategories.forEachIndexed { index, category ->
                            key("cat_${category.name}") {
                                // 每行持有独立的 ListItemInfo，避免 MochiListCard 在布局阶段跨行互相覆写边距/圆角标记
                                val rowDividerModifier = remember(dividerInset) {
                                    Modifier.mochiListDivider(dividerInset)
                                }
                                val isVisible = category !in hiddenCategories
                                val canToggleVisibility = !isVisible || visibleCategoryCount > 1
                                val isDraggingThis = editMode && reorderState.draggingKey == category
                                val rowShape: Shape = remember(index, displayedCategories.size) {
                                    when {
                                        displayedCategories.size == 1 -> AmHardwareShapes.SettingsSectionCard
                                        index == 0 -> RoundedCornerShape(
                                            topStart = LibraryCategoryCardCorner,
                                            topEnd = LibraryCategoryCardCorner,
                                        )
                                        index == displayedCategories.lastIndex -> RoundedCornerShape(
                                            bottomStart = LibraryCategoryCardCorner,
                                            bottomEnd = LibraryCategoryCardCorner,
                                        )
                                        else -> RectangleShape
                                    }
                                }
                                val rowLabel = when {
                                    category == LibraryCategoryKey.DOWNLOADS && offlineMode -> "已下载（离线模式）"
                                    category == LibraryCategoryKey.STARRED -> stringResource(R.string.favorites_title)
                                    else -> category.label
                                }
                                val countLabel = resolveLibraryCategoryCountLabel(
                                    category = category,
                                    counts = counts,
                                    overview = overview,
                                    realAlbumCount = realAlbumCount,
                                    downloadedCount = downloadedCount,
                                    activeServer = activeServer,
                                    pluginLibrary = scopedPluginLibrary,
                                )
                                LibraryCategoryRow(
                                    icon = category.vectorIcon(),
                                    reorderIcon = hoistedReorderIcon,
                                    chevronIcon = hoistedChevronForward,
                                    label = rowLabel,
                                    countLabel = countLabel,
                                    showCountAsBadge = category == LibraryCategoryKey.DOWNLOADS,
                                    editMode = editMode,
                                    editProgress = { editProgressState.value },
                                    isVisible = isVisible,
                                    canToggleVisibility = canToggleVisibility,
                                    checkColors = categoryCheckColors,
                                    rowShape = rowShape,
                                    isDragging = isDraggingThis,
                                    testTag = "library_cat_${category.name.lowercase()}",
                                    dragHandleTestTag = "library_cat_drag_${category.name.lowercase()}",
                                    // 保持 mochiReorderable 常驻并切换 enabled，避免进入编辑态时动态插入 LayoutModifierNode
                                    // 导致原有外层 coordinator 残留旧行偏移（造成行 Y 坐标翻倍溢出卡片）
                                    modifier = rowDividerModifier.mochiReorderable(
                                        state = reorderState,
                                        key = category,
                                        index = index,
                                        liftedColor = draggedRowContainerColor,
                                        enabled = editMode,
                                    ),
                                    onClick = {
                                        if (reorderState.isDragging) return@LibraryCategoryRow
                                        if (editMode) {
                                            if (canToggleVisibility) {
                                                haptics.tick()
                                                onToggleCategoryVisible(category)
                                            }
                                        } else {
                                            haptics.tick()
                                            if (category == LibraryCategoryKey.DOWNLOADS) {
                                                onOpenDownloads?.invoke()
                                            } else {
                                                onOpenCategory(category)
                                            }
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
                }

                if (isPluginSource && pluginCustomSections.isNotEmpty()) {
                    item(key = "plugin_custom_library_sections_card") {
                        val listColors = weiloMochiListColors()
                        val cardContainerColor = if (colors.isDark) listColors.container else colors.bgGroupedPrimary
                        val cardListColors = remember(listColors, cardContainerColor) {
                            if (listColors.container == cardContainerColor) {
                                listColors
                            } else {
                                MochiListColors(
                                    container = cardContainerColor,
                                    content = listColors.content,
                                    secondary = listColors.secondary,
                                    divider = listColors.divider,
                                    highlight = listColors.highlight,
                                    accent = listColors.accent,
                                    destructive = listColors.destructive,
                                    chevron = listColors.chevron,
                                )
                            }
                        }
                        WeiloMochiListCard(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp)
                                .padding(top = 12.dp, bottom = 4.dp)
                                .testTag("plugin_custom_sections_card"),
                            showDividers = true,
                            animateHeight = false,
                            colors = cardListColors,
                        ) {
                            pluginCustomSections.forEachIndexed { index, section ->
                                key("custom_sec_${section.id}") {
                                    val rowDividerModifier = remember {
                                        Modifier.mochiListDivider(56.dp)
                                    }
                                    val rowShape: Shape = remember(index, pluginCustomSections.size) {
                                        when {
                                            pluginCustomSections.size == 1 -> AmHardwareShapes.SettingsSectionCard
                                            index == 0 -> RoundedCornerShape(
                                                topStart = LibraryCategoryCardCorner,
                                                topEnd = LibraryCategoryCardCorner,
                                            )
                                            index == pluginCustomSections.lastIndex -> RoundedCornerShape(
                                                bottomStart = LibraryCategoryCardCorner,
                                                bottomEnd = LibraryCategoryCardCorner,
                                            )
                                            else -> RectangleShape
                                        }
                                    }
                                    val cachedCount = scopedPluginLibrary?.customSections?.get(section.id)
                                        ?.displayCountFor(section.itemType) ?: 0
                                    PluginCustomLibrarySectionRow(
                                        icon = WeiloMochiIcons.pluginSectionIcon(section.safeIcon, selected = false),
                                        chevronIcon = hoistedChevronForward,
                                        title = section.title,
                                        subtitle = section.subtitle,
                                        countLabel = cachedCount.takeIf { it > 0 }?.toString().orEmpty(),
                                        rowShape = rowShape,
                                        testTag = "library_custom_section_${section.id}",
                                        modifier = rowDividerModifier,
                                        onClick = {
                                            haptics.tick()
                                            onOpenCustomLibrarySection(section)
                                        },
                                    )
                                }
                            }
                        }
                    }
                }

                if (isPluginSource && scopedPluginLibrary?.showSignInPrompt == true && onOpenPluginAuth != null) {
                    item(key = "plugin_library_signin") {
                        PluginLibrarySignInCard(
                            onSignIn = onOpenPluginAuth,
                            modifier = Modifier
                                .padding(horizontal = 20.dp)
                                .padding(top = 12.dp, bottom = 4.dp),
                        )
                    }
                }

                if (isPluginSource) {
                    val pluginAlbums = scopedPluginLibrary?.savedAlbums ?: persistentListOf()
                    val albumsHiddenByPlugin = scopedPluginLibrary?.hiddenLibraryCategories
                        ?.any { it.equals("albums", ignoreCase = true) } == true
                    val showPluginAlbumsSection = scopedPluginLibrary?.showSignInPrompt != true &&
                        !albumsHiddenByPlugin &&
                        (scopedPluginLibrary?.capabilities?.supportsUserSavedAlbums == true || pluginAlbums.isNotEmpty())
                    val pluginPodcasts = scopedPluginLibrary?.subscribedPodcasts ?: persistentListOf()
                    val podcastsHiddenByPlugin = scopedPluginLibrary?.hiddenLibraryCategories
                        ?.any { it.equals("podcasts", ignoreCase = true) } == true
                    val showPluginPodcastsSection = supportsPodcasts &&
                        !podcastsHiddenByPlugin &&
                        scopedPluginLibrary?.showSignInPrompt != true &&
                        pluginPodcasts.isNotEmpty()
                    if (showPluginPodcastsSection) {
                        item(key = "library_subscribed_podcasts_title") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp)
                                    .padding(top = 22.dp, bottom = 12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.Bottom,
                            ) {
                                Text(
                                    text = stringResource(R.string.podcast_subscribed_title),
                                    style = AmTheme.typography.title2,
                                    color = colors.labelPrimary,
                                )
                                val seeAllInteraction = remember { MutableInteractionSource() }
                                Text(
                                    text = "查看全部",
                                    style = AmTheme.typography.subhead,
                                    color = colors.brandText,
                                    modifier = Modifier
                                        .clip(AmHardwareShapes.SearchField)
                                        .weiloTrackRowPressFeedback(
                                            shape = AmHardwareShapes.SearchField,
                                            interactionSource = seeAllInteraction,
                                            tint = colors.brandPrimary,
                                        )
                                        .clickable(
                                            interactionSource = seeAllInteraction,
                                            indication = null,
                                        ) {
                                            onOpenCategory(LibraryCategoryKey.PODCASTS)
                                        }
                                        .padding(horizontal = 4.dp, vertical = 2.dp),
                                )
                            }
                        }
                        val podcastRowCount = (pluginPodcasts.take(6).size + 1) / 2
                        items(
                            count = podcastRowCount,
                            key = { rowIndex -> "lib_plugin_pc_row_$rowIndex" },
                        ) { rowIndex ->
                            val left = pluginPodcasts.getOrNull(rowIndex * 2)
                            val right = pluginPodcasts.getOrNull(rowIndex * 2 + 1)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp)
                                    .padding(bottom = 16.dp),
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                if (left != null) {
                                    PodcastGridCard(
                                        podcast = left,
                                        sourceKey = "library_root_podcast_${left.id}",
                                        onOpenPodcast = onOpenPodcast,
                                        onPlayPodcastLatest = onPlayPodcastLatest,
                                        canToggleSubscribe = canToggleSubscribePodcast(left),
                                        isSubscribed = isPodcastSubscribed(left),
                                        onToggleSubscribe = onToggleSubscribePodcast,
                                        modifier = Modifier.weight(1f),
                                    )
                                } else {
                                    Spacer(modifier = Modifier.weight(1f))
                                }
                                if (right != null) {
                                    PodcastGridCard(
                                        podcast = right,
                                        sourceKey = "library_root_podcast_${right.id}",
                                        onOpenPodcast = onOpenPodcast,
                                        onPlayPodcastLatest = onPlayPodcastLatest,
                                        canToggleSubscribe = canToggleSubscribePodcast(right),
                                        isSubscribed = isPodcastSubscribed(right),
                                        onToggleSubscribe = onToggleSubscribePodcast,
                                        modifier = Modifier.weight(1f),
                                    )
                                } else {
                                    Spacer(modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    }
                    if (showPluginAlbumsSection) {
                        item(key = "library_recently_added_title") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp)
                                    .padding(top = 22.dp, bottom = 12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.Bottom,
                            ) {
                                Text(
                                    text = stringResource(R.string.plugin_library_saved_albums_title),
                                    style = AmTheme.typography.title2,
                                    color = colors.labelPrimary,
                                )
                                if (pluginAlbums.isNotEmpty()) {
                                    val seeAllInteraction = remember { MutableInteractionSource() }
                                    Text(
                                        text = "查看全部",
                                        style = AmTheme.typography.subhead,
                                        color = colors.brandText,
                                        modifier = Modifier
                                            .clip(AmHardwareShapes.SearchField)
                                            .weiloTrackRowPressFeedback(
                                                shape = AmHardwareShapes.SearchField,
                                                interactionSource = seeAllInteraction,
                                                tint = colors.brandPrimary,
                                            )
                                            .clickable(
                                                interactionSource = seeAllInteraction,
                                                indication = null,
                                            ) {
                                                onOpenCategory(LibraryCategoryKey.ALBUMS)
                                            }
                                            .padding(horizontal = 4.dp, vertical = 2.dp),
                                    )
                                }
                            }
                        }

                        if (scopedPluginLibrary?.isLoadingAlbums == true && pluginAlbums.isEmpty()) {
                            item(key = "plugin_library_albums_loading") {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 24.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    WeiloMochiActivityIndicator(
                                        size = 20.dp,
                                        color = colors.brandPrimary,
                                    )
                                }
                            }
                        }

                        val pluginRowCount = (pluginAlbums.size + 1) / 2
                        items(
                            count = pluginRowCount,
                            key = { rowIndex -> "lib_plugin_al_row_$rowIndex" },
                        ) { rowIndex ->
                            val left = pluginAlbums.getOrNull(rowIndex * 2)
                            val right = pluginAlbums.getOrNull(rowIndex * 2 + 1)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp)
                                    .padding(bottom = 16.dp),
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                if (left != null) {
                                    LibraryGridAlbumCard(
                                        album = left,
                                        sourceKey = "library_root_plugin_${left.id}",
                                        onOpenAlbum = onOpenAlbum,
                                        onOpenAlbumWithAnchor = onOpenAlbumWithAnchor,
                                        onLongPress = { anchorY, anchorBounds, artworkBounds, openDetail, openFromPreview ->
                                            contextMenu?.showAlbumMenu(
                                                album = left,
                                                anchorYFraction = anchorY,
                                                anchorBoundsInRoot = anchorBounds,
                                                previewCard = AmContextMenuAlbumPreview(
                                                    title = left.title,
                                                    subtitle = formatLibraryGridAlbumSubtitle(left),
                                                    coverRequest = SubsonicCoverRequest.from(left, CoverArtTier.GRID_400),
                                                    sourceArtworkBoundsInRoot = artworkBounds,
                                                    sourceCornerRadiusDp = AmArtworkRadii.GridCardDp,
                                                    onPreviewClick = openFromPreview,
                                                ),
                                                onAddToPlaylist = playlistActions::addAlbum,
                                                onPlayNext = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_NEXT) },
                                                onPlayLater = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_LATER) },
                                                onOpenDetail = openDetail,
                                                onToggleFavorite = songActions::toggleStarAlbum,
                                                onGoToArtists = onGoToArtists,
                                            )
                                        },
                                        modifier = Modifier.weight(1f),
                                    )
                                } else {
                                    Spacer(modifier = Modifier.weight(1f))
                                }
                                if (right != null) {
                                    LibraryGridAlbumCard(
                                        album = right,
                                        sourceKey = "library_root_plugin_${right.id}",
                                        onOpenAlbum = onOpenAlbum,
                                        onOpenAlbumWithAnchor = onOpenAlbumWithAnchor,
                                        onLongPress = { anchorY, anchorBounds, artworkBounds, openDetail, openFromPreview ->
                                            contextMenu?.showAlbumMenu(
                                                album = right,
                                                anchorYFraction = anchorY,
                                                anchorBoundsInRoot = anchorBounds,
                                                previewCard = AmContextMenuAlbumPreview(
                                                    title = right.title,
                                                    subtitle = formatLibraryGridAlbumSubtitle(right),
                                                    coverRequest = SubsonicCoverRequest.from(right, CoverArtTier.GRID_400),
                                                    sourceArtworkBoundsInRoot = artworkBounds,
                                                    sourceCornerRadiusDp = AmArtworkRadii.GridCardDp,
                                                    onPreviewClick = openFromPreview,
                                                ),
                                                onAddToPlaylist = playlistActions::addAlbum,
                                                onPlayNext = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_NEXT) },
                                                onPlayLater = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_LATER) },
                                                onOpenDetail = openDetail,
                                                onToggleFavorite = songActions::toggleStarAlbum,
                                                onGoToArtists = onGoToArtists,
                                            )
                                        },
                                        modifier = Modifier.weight(1f),
                                    )
                                } else {
                                    Spacer(modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    }
                } else {
                // Recently Added 2-column G2 Squircle Album Grid
                item(key = "library_recently_added_title") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp)
                            .padding(top = 22.dp, bottom = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.Bottom,
                    ) {
                        Text(
                            text = "最近添加",
                            style = AmTheme.typography.title2,
                            color = colors.labelPrimary,
                        )
                        if ((pagedAlbums?.itemCount ?: 0) > 0) {
                            val seeAllInteraction = remember { MutableInteractionSource() }
                            Text(
                                text = "查看全部",
                                style = AmTheme.typography.subhead,
                                color = colors.brandText,
                                modifier = Modifier
                                    .clip(AmHardwareShapes.SearchField)
                                    .weiloTrackRowPressFeedback(
                                        shape = AmHardwareShapes.SearchField,
                                        interactionSource = seeAllInteraction,
                                        tint = colors.brandPrimary,
                                    )
                                    .clickable(
                                        interactionSource = seeAllInteraction,
                                        indication = null,
                                    ) {
                                        onOpenCategory(LibraryCategoryKey.ALBUMS)
                                    }
                                    .padding(horizontal = 4.dp, vertical = 2.dp),
                            )
                        }
                    }
                }

                val albumCount = pagedAlbums?.itemCount ?: 0
                val rowCount = (albumCount + 1) / 2
                items(
                    count = rowCount,
                    key = { rowIndex -> "lib_al_row_$rowIndex" },
                ) { rowIndex ->
                    val left = pagedAlbums?.safeGet(rowIndex * 2)
                    val right = pagedAlbums?.safeGet(rowIndex * 2 + 1)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp)
                            .padding(bottom = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        if (left != null) {
                            LibraryGridAlbumCard(
                                album = left,
                                sourceKey = "library_root_recent_${left.id}",
                                onOpenAlbum = onOpenAlbum,
                                onOpenAlbumWithAnchor = onOpenAlbumWithAnchor,
                                onLongPress = { anchorY, anchorBounds, artworkBounds, openDetail, openFromPreview ->
                                    contextMenu?.showAlbumMenu(
                                        album = left,
                                        anchorYFraction = anchorY,
                                        anchorBoundsInRoot = anchorBounds,
                                        previewCard = AmContextMenuAlbumPreview(
                                            title = left.title,
                                            subtitle = formatLibraryGridAlbumSubtitle(left),
                                            coverRequest = SubsonicCoverRequest.from(left, CoverArtTier.GRID_400),
                                            sourceArtworkBoundsInRoot = artworkBounds,
                                            sourceCornerRadiusDp = AmArtworkRadii.GridCardDp,
                                            onPreviewClick = openFromPreview,
                                        ),
                                        onAddToPlaylist = playlistActions::addAlbum,
                                        onPlayNext = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_NEXT) },
                                        onPlayLater = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_LATER) },
                                        onOpenDetail = openDetail,
                                        onToggleFavorite = songActions::toggleStarAlbum,
                                        onGoToArtists = onGoToArtists,
                                    )
                                },
                                modifier = Modifier.weight(1f),
                            )
                        } else {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                        if (right != null) {
                            LibraryGridAlbumCard(
                                album = right,
                                sourceKey = "library_root_recent_${right.id}",
                                onOpenAlbum = onOpenAlbum,
                                onOpenAlbumWithAnchor = onOpenAlbumWithAnchor,
                                onLongPress = { anchorY, anchorBounds, artworkBounds, openDetail, openFromPreview ->
                                    contextMenu?.showAlbumMenu(
                                        album = right,
                                        anchorYFraction = anchorY,
                                        anchorBoundsInRoot = anchorBounds,
                                        previewCard = AmContextMenuAlbumPreview(
                                            title = right.title,
                                            subtitle = formatLibraryGridAlbumSubtitle(right),
                                            coverRequest = SubsonicCoverRequest.from(right, CoverArtTier.GRID_400),
                                            sourceArtworkBoundsInRoot = artworkBounds,
                                            sourceCornerRadiusDp = AmArtworkRadii.GridCardDp,
                                            onPreviewClick = openFromPreview,
                                        ),
                                        onAddToPlaylist = playlistActions::addAlbum,
                                        onPlayNext = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_NEXT) },
                                        onPlayLater = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_LATER) },
                                        onOpenDetail = openDetail,
                                        onToggleFavorite = songActions::toggleStarAlbum,
                                        onGoToArtists = onGoToArtists,
                                    )
                                },
                                modifier = Modifier.weight(1f),
                            )
                        } else {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
                }
            }
        }

        AmPinnedGlassTopBar(
            title = "资料库",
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
                    SourceSwitcherTriggerPill(
                        activeServer = activeServer,
                        runtimeState = routeRuntimeStates[activeServer.id],
                        onClick = { showSourceSwitcher = true },
                        isCompact = true,
                    )
                    if (onOpenSettings != null) {
                        UserAvatarButton(
                            initial = activeServer.username.take(1).uppercase().ifBlank { "A" },
                            onClick = onOpenSettings,
                            isCompact = true,
                        )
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
    category: LibraryCategoryKey,
    counts: LibraryCountsState?,
    overview: LibraryOverviewState,
    realAlbumCount: Int,
    downloadedCount: Int,
    activeServer: ServerConfig,
    pluginLibrary: PluginLibraryState? = null,
): String {
    if (activeServer.isPlugin) {
        val scoped = pluginLibrary?.takeIf { it.serverId == activeServer.id }
        return when (category) {
            LibraryCategoryKey.DOWNLOADS -> downloadedCount.takeIf { it > 0 }?.toString().orEmpty()
            LibraryCategoryKey.PLAYLISTS -> {
                val total = (scoped?.totalPlaylistCount ?: 0) + (counts?.playlistCount ?: 0)
                total.takeIf { it > 0 }?.toString().orEmpty()
            }
            LibraryCategoryKey.ARTISTS -> scoped?.followedArtists?.size?.takeIf { it > 0 }?.toString().orEmpty()
            LibraryCategoryKey.ALBUMS -> scoped?.savedAlbums?.size?.takeIf { it > 0 }?.toString().orEmpty()
            LibraryCategoryKey.SONGS -> scoped?.effectiveLikedSongCount?.takeIf { it > 0 }?.toString().orEmpty()
            LibraryCategoryKey.STARRED -> scoped?.totalStarredCount?.takeIf { it > 0 }?.toString().orEmpty()
            LibraryCategoryKey.PODCASTS -> scoped?.subscribedPodcasts?.size?.takeIf { it > 0 }?.toString().orEmpty()
            LibraryCategoryKey.GENRES,
            LibraryCategoryKey.MUSIC_FOLDERS,
            -> ""
        }
    }
    val effectiveAlbumCount = if (realAlbumCount > 0) realAlbumCount else (counts?.albumCount ?: 0)
    return when (category) {
        LibraryCategoryKey.DOWNLOADS -> downloadedCount.takeIf { it > 0 }?.toString().orEmpty()
        LibraryCategoryKey.PLAYLISTS -> (counts?.playlistCount ?: overview.playlists.size).toString()
        LibraryCategoryKey.ARTISTS -> (counts?.artistCount ?: overview.artists.size).toString()
        LibraryCategoryKey.ALBUMS -> effectiveAlbumCount.takeIf { it > 0 }?.toString().orEmpty()
        LibraryCategoryKey.SONGS -> (counts?.songCount ?: overview.songCount).takeIf { it > 0 }?.toString().orEmpty()
        LibraryCategoryKey.GENRES -> (counts?.genreCount ?: overview.genres.size).toString()
        LibraryCategoryKey.STARRED -> (
            counts?.starredCount ?: (
                overview.starred.albums.size +
                    overview.starred.artists.size +
                    overview.starred.songs.size
                )
            ).toString()
        LibraryCategoryKey.MUSIC_FOLDERS -> if (activeServer.isLocalFolder) {
            LocalFolderManifestCodec.decode(activeServer.primaryUrl).size.toString()
        } else {
            (counts?.musicFolderCount ?: overview.musicFolders.size).toString()
        }
        LibraryCategoryKey.PODCASTS -> ""
    }
}

internal fun shouldCollectFullLibraryOverview(
    subPage: LibrarySubPage,
    isLocalFolder: Boolean,
): Boolean = when (subPage) {
    LibrarySubPage.ALL_ARTISTS,
    LibrarySubPage.ALL_PLAYLISTS,
    -> true
    LibrarySubPage.MUSIC_FOLDERS -> !isLocalFolder
    LibrarySubPage.ALL_ALBUMS,
    LibrarySubPage.ALL_SONGS,
    LibrarySubPage.ALL_GENRES,
    LibrarySubPage.STARRED,
    LibrarySubPage.GENRE_ALBUMS,
    LibrarySubPage.ALL_PODCASTS,
    is LibrarySubPage.CUSTOM_SECTION,
    -> false
}

internal fun mapPluginHiddenCategoryToken(token: String): LibraryCategoryKey? =
    when (token.trim().lowercase()) {
        "playlists" -> LibraryCategoryKey.PLAYLISTS
        "favorites" -> LibraryCategoryKey.STARRED
        "songs" -> LibraryCategoryKey.SONGS
        "albums" -> LibraryCategoryKey.ALBUMS
        "artists" -> LibraryCategoryKey.ARTISTS
        "podcasts" -> LibraryCategoryKey.PODCASTS
        else -> null
    }

internal fun resolveLibraryDisplayedCategories(
    normalizedOrder: List<LibraryCategoryKey>,
    workingOrder: List<LibraryCategoryKey>,
    pendingCommittedOrder: List<LibraryCategoryKey>?,
    hiddenCategories: Set<LibraryCategoryKey>,
    editMode: Boolean,
    showDownloads: Boolean,
    isPluginSource: Boolean = false,
    supportsPodcasts: Boolean = false,
    pluginCapabilities: SourceCapabilities? = null,
    pluginHiddenCategories: List<String> = emptyList(),
    hasFavoriteCustomSections: Boolean = false,
): List<LibraryCategoryKey> {
    val base = if (editMode) {
        workingOrder
    } else {
        (pendingCommittedOrder ?: normalizedOrder).filterNot { it in hiddenCategories }
    }
    val withoutDownloads = if (showDownloads) base else base.filterNot { it == LibraryCategoryKey.DOWNLOADS }
    val podcastAvailable = supportsPodcasts || (
        pluginCapabilities != null && (
            pluginCapabilities.supportsPodcasts ||
                pluginCapabilities.supportsUserSubscribedPodcasts ||
                pluginCapabilities.supportsRecommendPodcasts
            )
        )
    val withoutUnavailablePodcasts = if (podcastAvailable) {
        withoutDownloads
    } else {
        withoutDownloads.filterNot { it == LibraryCategoryKey.PODCASTS }
    }
    if (!isPluginSource) {
        return withoutUnavailablePodcasts
    }
    val pluginExplicitlyHidden = pluginHiddenCategories.mapNotNull(::mapPluginHiddenCategoryToken).toSet()
    return withoutUnavailablePodcasts.filterNot { key ->
        if (key == LibraryCategoryKey.GENRES || key == LibraryCategoryKey.MUSIC_FOLDERS) return@filterNot true
        if (key in pluginExplicitlyHidden) return@filterNot true
        val caps = pluginCapabilities ?: return@filterNot false
        when (key) {
            LibraryCategoryKey.PLAYLISTS -> false
            LibraryCategoryKey.SONGS -> !caps.supportsUserLikedSongs
            LibraryCategoryKey.ALBUMS -> !caps.supportsUserSavedAlbums
            LibraryCategoryKey.ARTISTS -> !caps.supportsUserFollowedArtists
            LibraryCategoryKey.PODCASTS -> !podcastAvailable
            LibraryCategoryKey.STARRED -> !(
                caps.supportsUserLikedSongs ||
                    caps.supportsUserSavedAlbums ||
                    caps.supportsUserFollowedArtists ||
                    caps.supportsUserSubscribedPodcasts ||
                    hasFavoriteCustomSections
                )
            LibraryCategoryKey.DOWNLOADS -> false
            LibraryCategoryKey.GENRES,
            LibraryCategoryKey.MUSIC_FOLDERS,
            -> true
        }
    }
}

internal fun reorderLibraryCategories(
    workingOrder: List<LibraryCategoryKey>,
    displayedOrder: List<LibraryCategoryKey>,
    fromIndex: Int,
    toIndex: Int,
): List<LibraryCategoryKey>? {
    if (fromIndex == toIndex) return null
    val movedItem = displayedOrder.getOrNull(fromIndex) ?: return null
    val targetItem = displayedOrder.getOrNull(toIndex) ?: return null
    if (movedItem == targetItem) return null
    val updated = workingOrder.toMutableList()
    val oldIndex = updated.indexOf(movedItem)
    val newIndex = updated.indexOf(targetItem)
    if (oldIndex < 0 || newIndex < 0 || oldIndex == newIndex) return null
    updated.removeAt(oldIndex)
    updated.add(newIndex, movedItem)
    return updated
}

internal fun resolveLibraryCategoryDividerInset(editMode: Boolean): Dp =
    if (editMode) 56.dp + LibraryEditCheckSlotWidth else 56.dp

internal fun <T : Any> LazyPagingItems<T>.safeGet(index: Int): T? =
    if (index in 0 until itemCount) this[index] else null

@Composable
private fun LibraryCategoryRow(
    icon: ImageVector,
    reorderIcon: ImageVector,
    chevronIcon: ImageVector,
    label: String,
    countLabel: String,
    showCountAsBadge: Boolean,
    editMode: Boolean,
    editProgress: () -> Float,
    isVisible: Boolean,
    canToggleVisibility: Boolean,
    checkColors: MochiCheckboxColors,
    rowShape: Shape,
    testTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isDragging: Boolean = false,
    dragHandleTestTag: String? = null,
) {
    val colors = AmTheme.colors
    val rowInteractionSource = remember { MutableInteractionSource() }
    val showEditSlots by remember(editMode) {
        derivedStateOf { editMode || editProgress() > 0.001f }
    }
    val bounceSpring = rememberScaledMochiSpring(AmMotion.Bounce)
    val checkBounceScale = remember { Animatable(1f) }
    var previousVisible by remember { mutableStateOf(isVisible) }
    LaunchedEffect(isVisible, editMode) {
        if (editMode && isVisible && !previousVisible) {
            checkBounceScale.snapTo(0.84f)
            checkBounceScale.animateTo(1f, bounceSpring)
        }
        previousVisible = isVisible
    }

    val dragShape: Shape = remember { RoundedCornerShape(12.dp) }
    val activeShape = if (isDragging) dragShape else rowShape
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(AmTheme.spacing.libraryCategoryRowHeight)
            .clip(activeShape)
            .weiloTrackRowPressFeedback(
                shape = activeShape,
                interactionSource = rowInteractionSource,
                enabled = !isDragging,
            )
            .testTag(testTag)
            .clickable(
                interactionSource = rowInteractionSource,
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showEditSlots) {
            Box(
                modifier = Modifier
                    .clipToBounds()
                    .layout { measurable, constraints ->
                        val progress = editProgress().coerceIn(0f, 1f)
                        val w = (LibraryEditCheckSlotWidth.toPx() * progress).roundToInt().coerceAtLeast(0)
                        val placeable = measurable.measure(constraints.copy(minWidth = 0))
                        val h = placeable.height.coerceAtLeast(constraints.minHeight)
                        layout(w, h) {
                            placeable.place(0, (h - placeable.height) / 2)
                        }
                    },
                contentAlignment = Alignment.CenterStart,
            ) {
                MochiCheckbox(
                    checked = isVisible,
                    onCheckedChange = null,
                    enabled = canToggleVisibility,
                    colors = checkColors,
                    modifier = Modifier.graphicsLayer {
                        val p = editProgress().coerceIn(0f, 1f)
                        val s = checkBounceScale.value * (0.85f + 0.15f * p)
                        alpha = p
                        scaleX = s
                        scaleY = s
                    },
                )
            }
        }

        Box(
            modifier = Modifier.size(28.dp),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                painter = rememberVectorPainter(icon),
                contentDescription = null,
                colorFilter = ColorFilter.tint(colors.brandPrimary),
                modifier = Modifier.size(22.dp),
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = label,
            style = AmTheme.typography.title3.copy(
                fontSize = 19.sp,
                fontWeight = FontWeight.Normal,
            ),
            color = colors.labelPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (showCountAsBadge) {
            val badgeText = if (!editMode && countLabel.isNotEmpty() && countLabel != "0") {
                countLabel
            } else {
                null
            }
            MochiBadge(
                text = badgeText,
                color = colors.brandPrimary,
                contentColor = colors.onBrandPrimary,
                modifier = Modifier
                    .padding(end = 6.dp)
                    .testTag("${testTag}_badge"),
            )
        } else if (!editMode && countLabel.isNotEmpty() && countLabel != "0") {
            Text(
                text = countLabel,
                style = AmTheme.typography.subhead.tabularNumbers,
                color = colors.labelSecondary,
                modifier = Modifier.graphicsLayer {
                    alpha = (1f - editProgress()).coerceIn(0f, 1f)
                },
            )
            Spacer(modifier = Modifier.width(6.dp))
        }
        if (showEditSlots) {
            Box(
                modifier = Modifier
                    .clipToBounds()
                    .layout { measurable, constraints ->
                        val progress = editProgress().coerceIn(0f, 1f)
                        val w = (LibraryEditDragHandleWidth.toPx() * progress).roundToInt().coerceAtLeast(0)
                        val placeable = measurable.measure(
                            constraints.copy(
                                minWidth = 0,
                                maxWidth = LibraryEditDragHandleWidth.roundToPx().coerceAtLeast(1),
                            ),
                        )
                        val h = placeable.height.coerceAtLeast(constraints.minHeight)
                        layout(w, h) {
                            placeable.place(w - placeable.width, (h - placeable.height) / 2)
                        }
                    },
                contentAlignment = Alignment.CenterEnd,
            ) {
                Box(
                    modifier = Modifier
                        .size(width = LibraryEditDragHandleWidth, height = AmTheme.spacing.libraryCategoryRowHeight)
                        .then(
                            if (dragHandleTestTag != null) Modifier.testTag(dragHandleTestTag) else Modifier,
                        )
                        .graphicsLayer {
                            alpha = editProgress().coerceIn(0f, 1f)
                        },
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    Image(
                        painter = rememberVectorPainter(reorderIcon),
                        contentDescription = "拖动排序",
                        colorFilter = ColorFilter.tint(
                            if (isDragging) colors.brandPrimary else colors.labelTertiary,
                        ),
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
        if (!editMode) {
            Image(
                painter = rememberVectorPainter(chevronIcon),
                contentDescription = null,
                colorFilter = ColorFilter.tint(colors.labelTertiary),
                modifier = Modifier
                    .size(16.dp)
                    .graphicsLayer {
                        alpha = (1f - editProgress()).coerceIn(0f, 1f)
                    },
            )
        }
    }
}

@Composable
private fun PluginCustomLibrarySectionRow(
    icon: ImageVector,
    chevronIcon: ImageVector,
    title: String,
    subtitle: String?,
    countLabel: String,
    rowShape: Shape,
    testTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val rowInteractionSource = remember { MutableInteractionSource() }
    val hasSubtitle = !subtitle.isNullOrBlank()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(if (hasSubtitle) 60.dp else AmTheme.spacing.libraryCategoryRowHeight)
            .clip(rowShape)
            .weiloTrackRowPressFeedback(
                shape = rowShape,
                interactionSource = rowInteractionSource,
            )
            .testTag(testTag)
            .clickable(
                interactionSource = rowInteractionSource,
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier.size(28.dp),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                painter = rememberVectorPainter(icon),
                contentDescription = null,
                colorFilter = ColorFilter.tint(colors.brandPrimary),
                modifier = Modifier.size(22.dp),
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = AmTheme.typography.title3.copy(
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Normal,
                ),
                color = colors.labelPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (hasSubtitle) {
                Text(
                    text = subtitle.orEmpty(),
                    style = AmTheme.typography.caption1,
                    color = colors.labelSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (countLabel.isNotEmpty() && countLabel != "0") {
            Text(
                text = countLabel,
                style = AmTheme.typography.subhead.tabularNumbers,
                color = colors.labelSecondary,
            )
            Spacer(modifier = Modifier.width(6.dp))
        }
        Image(
            painter = rememberVectorPainter(chevronIcon),
            contentDescription = null,
            colorFilter = ColorFilter.tint(colors.labelTertiary),
            modifier = Modifier.size(16.dp),
        )
    }
}

@Composable
private fun LibraryCategoryKey.vectorIcon(): ImageVector = when (this) {
    LibraryCategoryKey.DOWNLOADS -> WeiloMochiIcons.cloudDownload(selected = false)
    LibraryCategoryKey.PLAYLISTS -> AmIcons.QueueList
    LibraryCategoryKey.ARTISTS -> WeiloMochiIcons.people(selected = false)
    LibraryCategoryKey.ALBUMS -> AmIcons.Library
    LibraryCategoryKey.SONGS -> AmIcons.MusicNote
    LibraryCategoryKey.GENRES -> WeiloMochiIcons.musicalNotes(selected = false)
    LibraryCategoryKey.STARRED -> WeiloMochiIcons.star(selected = false)
    LibraryCategoryKey.MUSIC_FOLDERS -> WeiloMochiIcons.folder(selected = false)
    LibraryCategoryKey.PODCASTS -> WeiloMochiIcons.podcast(selected = false)
}
