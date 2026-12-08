package com.amplayer.navidrome.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.paging.compose.LazyPagingItems
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.core.contextmenu.amContextMenuAnchorTrigger
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.AmLargeTitleHeader
import com.amplayer.navidrome.core.designsystem.components.AmNowPlayingEqualizerBars
import com.amplayer.navidrome.core.designsystem.components.AmPillButton
import com.amplayer.navidrome.core.designsystem.components.AmPinnedGlassTopBar
import com.amplayer.navidrome.core.designsystem.components.AmTabDestination
import com.amplayer.navidrome.core.designsystem.components.AmTopChromeMetrics
import com.amplayer.navidrome.core.designsystem.components.AmTopProgressiveScrim
import com.amplayer.navidrome.core.designsystem.components.LocalAmBottomChromePadding
import com.amplayer.navidrome.core.designsystem.components.LocalAmBrowseBackdropAllowed
import com.amplayer.navidrome.core.designsystem.components.rememberAmHaptics
import com.amplayer.navidrome.core.designsystem.components.rememberLargeTitleCollapseState
import com.amplayer.navidrome.core.designsystem.cover.AmCoverArtwork
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.weiloMochiListColors
import com.amplayer.navidrome.core.designsystem.mochi.weiloTrackRowPressFeedback
import com.amplayer.navidrome.core.designsystem.theme.AmHardwareShapes
import com.amplayer.navidrome.core.designsystem.theme.AmMotion
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.rememberScaledMochiSpring
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import ui.feice.mochi.effect.overscroll.rememberMochiOverscrollEffect
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassButton
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassCircleButton
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassStyle
import com.amplayer.navidrome.core.liquidglass.components.liquidGlassSurface
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.AlbumSortComparators
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.LibraryAlbumSortOrder
import com.amplayer.navidrome.core.model.LibraryTechFilter
import com.amplayer.navidrome.core.model.LocalDirectoryListing
import com.amplayer.navidrome.core.model.LocalTechFacets
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerRouteRuntimeState
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.subsonic.model.AlbumListType
import com.amplayer.navidrome.data.LibraryAlbumViewMode
import com.amplayer.navidrome.data.LibraryCategoryKey
import com.amplayer.navidrome.local.LocalFolderManifestCodec
import com.amplayer.navidrome.local.LocalFolderStats
import com.amplayer.navidrome.ui.common.ArtistAvatarArtwork
import com.amplayer.navidrome.ui.common.LocalCustomArtworkController
import com.amplayer.navidrome.ui.common.LocalCustomArtworkState
import com.amplayer.navidrome.ui.common.PlaylistCoverArtwork
import com.amplayer.navidrome.ui.common.PlaylistCustomCoverPolicy
import com.amplayer.navidrome.ui.common.rememberCustomImagePicker
import com.amplayer.navidrome.ui.common.rememberWritablePlaylistIds
import com.amplayer.navidrome.core.model.LocalDirectorySortOrder
import com.amplayer.navidrome.ui.local.LocalFolderNavLocation
import com.amplayer.navidrome.ui.local.localFolderBrowserItems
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
import com.amplayer.navidrome.ui.playlists.storageLabel
import com.amplayer.navidrome.ui.server.QuickSourceSwitcherOverlay
import com.amplayer.navidrome.ui.server.SourceSwitcherTriggerPill
import kotlin.math.roundToInt
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import ui.feice.mochi.basic.MochiCheckbox
import ui.feice.mochi.basic.MochiCheckboxColors
import ui.feice.mochi.effect.shadow.drawMochiShadow
import ui.feice.mochi.list.MochiIndexBar
import ui.feice.mochi.list.MochiIndexBarDefaults
import ui.feice.mochi.list.MochiListDefaults
import ui.feice.mochi.shape.MochiRoundedRectangle
import ui.feice.mochi.theme.MochiTheme

enum class LibrarySubPage {
    ALL_ALBUMS,
    ALL_SONGS,
    ALL_ARTISTS,
    ALL_PLAYLISTS,
    ALL_GENRES,
    STARRED,
    MUSIC_FOLDERS,
    GENRE_ALBUMS,
}

/**
 * Hoisted scroll states for every [LibrarySubPage] so navigating into an Album, Artist, Playlist,
 * or Genre and pressing Back resumes at the exact prior scroll offset.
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
    val foldersListState: LazyListState,
) {
    internal var lastAlbumSortOrder: LibraryAlbumSortOrder? = null
    internal var localReleaseYearSort: LibraryAlbumSortOrder? by mutableStateOf(null)
    internal var lastGenreName: String? = null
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
    val foldersListState = rememberLazyListState()
    return remember(
        albumsGridState,
        genreAlbumsGridState,
        songsListState,
        artistsListState,
        playlistsListState,
        genresListState,
        starredListState,
        foldersListState,
    ) {
        LibrarySubPageScrollStates(
            albumsGridState = albumsGridState,
            genreAlbumsGridState = genreAlbumsGridState,
            songsListState = songsListState,
            artistsListState = artistsListState,
            playlistsListState = playlistsListState,
            genresListState = genresListState,
            starredListState = starredListState,
            foldersListState = foldersListState,
        )
    }
}

private val AzLetters: List<Char> = ('A'..'Z').toList() + '#'
private val AzLabels: ImmutableList<String> = AzLetters.map { it.toString() }.toImmutableList()
private val LibraryCategoryCardCorner = 26.dp
private val LibraryEditCheckSlotWidth = 36.dp
private val LibraryEditDragHandleWidth = 40.dp

@Composable
fun LibraryRootScreen(
    activeServer: ServerConfig?,
    overview: LibraryOverviewState = LibraryOverviewState(),
    pagedAlbums: LazyPagingItems<Album>,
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
) {
    val colors = AmTheme.colors
    val density = LocalDensity.current
    val bottomClearance = LocalAmBottomChromePadding.current
    val isNavTransitioning = LocalIsNavTransitioning.current
    val contextMenu = LocalAmContextMenuState.current
    val playlistActions = LocalPlaylistActions.current
    val haptics = rememberAmHaptics()
    val collapseState = rememberLargeTitleCollapseState(listState)
    var editMode by remember { mutableStateOf(false) }

    val normalizedOrder = remember(categoryOrder) {
        LibraryCategoryKey.normalizeOrder(categoryOrder.map { it.name })
    }
    var workingCategoryOrder by remember(normalizedOrder, editMode) {
        mutableStateOf(normalizedOrder.toList())
    }
    var draggedCategory by remember { mutableStateOf<LibraryCategoryKey?>(null) }
    var draggedCategoryOffsetY by remember { mutableFloatStateOf(0f) }
    val categoryRowHeightPx = with(density) { AmTheme.spacing.libraryCategoryRowHeight.toPx() }.coerceAtLeast(1f)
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

    val displayedCategories = (if (editMode) {
        workingCategoryOrder
    } else {
        normalizedOrder.filterNot { it in hiddenCategories }
    }).let { list ->
        if (onOpenDownloads == null) list.filterNot { it == LibraryCategoryKey.DOWNLOADS } else list
    }

    val browseBackdropAllowed = LocalAmBrowseBackdropAllowed.current
    val albumZoomController = LocalAlbumZoomController.current
    val isOccludedByAlbumZoom = albumZoomController != null &&
        albumZoomController.isActive &&
        albumZoomController.phase == JellyZoomPhase.SETTLED
    val topBarBackdrop = rememberLiquidBackdrop()
    val switcherBackdrop = rememberLiquidBackdrop()
    var showSourceSwitcher by rememberSaveable { mutableStateOf(false) }
    val pinnedTopBarSamplingEnabled = collapseState.isPinned &&
        !isNavTransitioning &&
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
                .liquidGlassSource(switcherBackdrop, enabled = showSourceSwitcher),
        ) {
        LazyColumn(
            state = listState,
            userScrollEnabled = draggedCategory == null,
            overscrollEffect = if (draggedCategory != null) null else rootOverscroll,
            modifier = Modifier
                .fillMaxSize()
                .liquidGlassSource(
                    backdrop = topBarBackdrop,
                    enabled = pinnedTopBarSamplingEnabled,
                    onDrawOverlay = { backdropOriginInRoot ->
                        albumZoomController?.drawPatchedSourceArtworkInBackdrop(
                            key = rootTopChromeKey,
                            backdropOriginInRoot = backdropOriginInRoot,
                            drawScope = this,
                        )
                    },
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
                                        if (editMode) {
                                            draggedCategory = null
                                            draggedCategoryOffsetY = 0f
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
                // iOS 26 inset-grouped 26dp Mochi category card preserving live drag-to-reorder
                item(key = "library_categories_card") {
                    val listColors = weiloMochiListColors()
                    val cardContainerColor = if (colors.isDark) listColors.container else colors.bgGroupedPrimary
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
                    val liftedShadowLevel = MochiTheme.shadows.lifted
                    val resolvedLiftedShadow = remember(liftedShadowLevel, density, colors.isDark) {
                        liftedShadowLevel.resolve(density = density, dark = colors.isDark)
                    }
                    val liftedCornerRadiusPx = with(density) { 18.dp.toPx() }
                    val categoryCardShape: Shape = remember { MochiRoundedRectangle(MochiListDefaults.SectionCorner) }
                    val categoryCheckColors = remember(colors.brandPrimary, colors.onBrandPrimary, colors.labelTertiary) {
                        MochiCheckboxColors(
                            checked = colors.brandPrimary,
                            checkmark = colors.onBrandPrimary,
                            ring = colors.labelTertiary,
                        )
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 4.dp)
                            .background(cardContainerColor, categoryCardShape),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            displayedCategories.forEachIndexed { index, category ->
                                key("cat_${category.name}") {
                                    val isVisible = category !in hiddenCategories
                                    val canToggleVisibility = !isVisible || visibleCategoryCount > 1
                                    val isDraggingThis = editMode && draggedCategory == category
                                    val nextCategory = displayedCategories.getOrNull(index + 1)
                                    val isLastRow = index == displayedCategories.lastIndex
                                    val hideDividerForDrag = isLastRow ||
                                        isDraggingThis ||
                                        (editMode && nextCategory == draggedCategory)
                                    val dragScale by animateFloatAsState(
                                        targetValue = if (isDraggingThis) 1.02f else 1f,
                                        animationSpec = editControlSpring,
                                        label = "library_category_drag_scale",
                                    )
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
                                    val rowLabel = if (category == LibraryCategoryKey.DOWNLOADS && offlineMode) {
                                        "已下载（离线模式）"
                                    } else {
                                        category.label
                                    }
                                    val countLabel = resolveLibraryCategoryCountLabel(
                                        category = category,
                                        counts = counts,
                                        overview = overview,
                                        realAlbumCount = realAlbumCount,
                                        downloadedCount = downloadedCount,
                                        activeServer = activeServer,
                                    )
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .zIndex(if (isDraggingThis) 10f else 0f)
                                            .graphicsLayer {
                                                if (isDraggingThis) {
                                                    translationY = draggedCategoryOffsetY
                                                }
                                                scaleX = dragScale
                                                scaleY = dragScale
                                            }
                                            .then(
                                                if (isDraggingThis) {
                                                    Modifier.drawBehind {
                                                        drawMochiShadow(
                                                            rect = size.toRect(),
                                                            cornerRadius = liftedCornerRadiusPx,
                                                            shadow = resolvedLiftedShadow,
                                                            color = Color.Black,
                                                        )
                                                    }
                                                } else {
                                                    Modifier
                                                },
                                            ),
                                    ) {
                                        LibraryCategoryRow(
                                            icon = category.vectorIcon(),
                                            reorderIcon = hoistedReorderIcon,
                                            chevronIcon = hoistedChevronForward,
                                            label = rowLabel,
                                            countLabel = countLabel,
                                            editMode = editMode,
                                            editProgress = { editProgressState.value },
                                            isVisible = isVisible,
                                            canToggleVisibility = canToggleVisibility,
                                            checkColors = categoryCheckColors,
                                            rowShape = rowShape,
                                            draggedContainerColor = draggedRowContainerColor,
                                            isDragging = isDraggingThis,
                                            testTag = "library_cat_${category.name.lowercase()}",
                                            dragHandleTestTag = "library_cat_drag_${category.name.lowercase()}",
                                            onClick = {
                                                if (draggedCategory != null) return@LibraryCategoryRow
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
                                            onDragStart = {
                                                haptics.tick()
                                                draggedCategory = category
                                                draggedCategoryOffsetY = 0f
                                            },
                                            onDragDeltaY = { dy ->
                                                if (draggedCategory != category) return@LibraryCategoryRow
                                                draggedCategoryOffsetY += dy
                                                val threshold = categoryRowHeightPx * 0.5f
                                                var currentIndex = workingCategoryOrder.indexOf(category)
                                                while (
                                                    currentIndex in 0 until workingCategoryOrder.lastIndex &&
                                                    draggedCategoryOffsetY > threshold
                                                ) {
                                                    val updated = workingCategoryOrder.toMutableList()
                                                    val moved = updated.removeAt(currentIndex)
                                                    updated.add(currentIndex + 1, moved)
                                                    workingCategoryOrder = updated
                                                    draggedCategoryOffsetY -= categoryRowHeightPx
                                                    currentIndex += 1
                                                    haptics.tick()
                                                }
                                                while (currentIndex > 0 && draggedCategoryOffsetY < -threshold) {
                                                    val updated = workingCategoryOrder.toMutableList()
                                                    val moved = updated.removeAt(currentIndex)
                                                    updated.add(currentIndex - 1, moved)
                                                    workingCategoryOrder = updated
                                                    draggedCategoryOffsetY += categoryRowHeightPx
                                                    currentIndex -= 1
                                                    haptics.tick()
                                                }
                                            },
                                            onDragEnd = {
                                                if (draggedCategory == category) {
                                                    val committed = workingCategoryOrder.toList()
                                                    draggedCategory = null
                                                    draggedCategoryOffsetY = 0f
                                                    currentOnReorderCategories(committed)
                                                }
                                            },
                                        )
                                        if (!hideDividerForDrag) {
                                            AmHairlineDivider(
                                                startIndent = 56.dp + LibraryEditCheckSlotWidth * editProgressState.value,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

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
                        if (pagedAlbums.itemCount > 0) {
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

                val albumCount = pagedAlbums.itemCount
                val rowCount = (albumCount + 1) / 2
                items(
                    count = rowCount,
                    key = { rowIndex -> "lib_al_row_$rowIndex" },
                ) { rowIndex ->
                    val left = pagedAlbums.safeGet(rowIndex * 2)
                    val right = pagedAlbums.safeGet(rowIndex * 2 + 1)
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
                                onLongPress = { anchorY, anchorBounds, openDetail ->
                                    contextMenu?.showAlbumMenu(
                                        album = left,
                                        anchorYFraction = anchorY,
                                        anchorBoundsInRoot = anchorBounds,
                                        onAddToPlaylist = playlistActions::addAlbum,
                                        onPlayNext = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_NEXT) },
                                        onPlayLater = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_LATER) },
                                        onOpenDetail = openDetail,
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
                                onLongPress = { anchorY, anchorBounds, openDetail ->
                                    contextMenu?.showAlbumMenu(
                                        album = right,
                                        anchorYFraction = anchorY,
                                        anchorBoundsInRoot = anchorBounds,
                                        onAddToPlaylist = playlistActions::addAlbum,
                                        onPlayNext = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_NEXT) },
                                        onPlayLater = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_LATER) },
                                        onOpenDetail = openDetail,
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

        AmPinnedGlassTopBar(
            title = "资料库",
            visible = collapseState.isPinned,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .albumZoomSourceTopChrome(rootTopChromeKey),
            backdrop = topBarBackdrop,
            canSampleBackdrop = { pinnedTopBarSamplingEnabled },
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
        )
    }
    }
}

@Composable
fun LibrarySubPageScreen(
    subPage: LibrarySubPage,
    selectedGenreName: String?,
    activeServer: ServerConfig?,
    overview: LibraryOverviewState,
    selectedAlbumListType: AlbumListType,
    pagedAlbums: LazyPagingItems<Album>,
    pagedGenreAlbums: LazyPagingItems<Album>? = null,
    currentPlayingSongId: String?,
    isPlaying: Boolean,
    onBack: () -> Unit,
    onSelectAlbumListType: (AlbumListType) -> Unit,
    onOpenAlbum: (Album) -> Unit,
    onOpenAlbumWithAnchor: ((Album, AlbumZoomAnchor) -> Unit)? = null,
    onOpenArtist: (Artist) -> Unit,
    onOpenPlaylist: (Playlist) -> Unit,
    onOpenGenre: (String) -> Unit,
    onSelectMusicFolder: (String?) -> Unit,
    onPlayAlbumQuick: (Album, AlbumQuickPlayMode) -> Unit,
    onPlayPlaylistQuick: (Playlist, Boolean) -> Unit,
    onPlaySong: (Song) -> Unit,
    onPlaySingleSongOnly: ((Song) -> Unit)? = null,
    onPlayNextSong: (Song) -> Unit,
    onPlayLaterSong: (Song) -> Unit,
    onToggleStarSong: (Song) -> Unit,
    onGoToAlbum: (ServerId, String) -> Unit,
    onGoToArtists: (ServerId, ImmutableList<ArtistRef>) -> Unit,
    onShowMediaInfo: (Song) -> Unit,
    localFolders: ImmutableList<LocalFolderStats> = persistentListOf(),
    isLocalScanning: Boolean = false,
    onAddLocalFolder: (folderUri: String) -> Unit = {},
    onToggleLocalFolderEnabled: (folderUri: String, enabled: Boolean) -> Unit = { _, _ -> },
    onRemoveLocalFolder: (folderUri: String) -> Unit = {},
    onRescanActiveLocalFolder: () -> Unit = {},
    onScrollMinimizedChanged: (Boolean) -> Unit = {},
    handleSystemBack: Boolean = true,
    scrollStates: LibrarySubPageScrollStates = rememberLibrarySubPageScrollStates(),
    selectedAlbumSortOrder: LibraryAlbumSortOrder? = null,
    onSelectAlbumSortOrder: ((LibraryAlbumSortOrder) -> Unit)? = null,
    albumViewMode: LibraryAlbumViewMode = LibraryAlbumViewMode.GRID,
    onSelectAlbumViewMode: ((LibraryAlbumViewMode) -> Unit)? = null,
    localDirectoryListing: LocalDirectoryListing = LocalDirectoryListing(null, "", persistentListOf(), persistentListOf()),
    localFolderLocation: LocalFolderNavLocation = LocalFolderNavLocation(),
    localDirectorySortMode: LocalDirectorySortOrder = LocalDirectorySortOrder.Default,
    onSelectLocalFolderLocation: (LocalFolderNavLocation) -> Unit = {},
    onSetLocalDirectorySortMode: (LocalDirectorySortOrder) -> Unit = {},
    onLocateCurrentPlayingInLocalFolders: () -> Unit = {},
    onPlayLocalDirectory: (Boolean) -> Unit = {},
    onPlayLocalSongsAtIndex: (List<Song>, Int) -> Unit = { _, _ -> },
    onOpenLocalSourceManagement: () -> Unit = {},
    localTechFilter: LibraryTechFilter = LibraryTechFilter(),
    localTechFacets: LocalTechFacets = LocalTechFacets(),
    filteredLocalSongs: ImmutableList<Song> = persistentListOf(),
    onUpdateLocalTechFilter: (LibraryTechFilter) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    if (handleSystemBack) {
        BackHandler(onBack = onBack)
    }

    val colors = AmTheme.colors
    val bottomClearance = LocalAmBottomChromePadding.current
    val isNavTransitioning = LocalIsNavTransitioning.current
    val contextMenu = LocalAmContextMenuState.current
    val playlistActions = LocalPlaylistActions.current
    val customArtworkState = LocalCustomArtworkState.current
    val customArtworkController = LocalCustomArtworkController.current
    val createPlaylistServerId = activeServer?.id?.takeIf { subPage == LibrarySubPage.ALL_PLAYLISTS }
    val writablePlaylistIds = rememberWritablePlaylistIds(createPlaylistServerId)
    var pendingCoverServerId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingCoverPlaylistId by rememberSaveable { mutableStateOf<String?>(null) }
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
    val scope = rememberCoroutineScope()

    val activeGridState = when (subPage) {
        LibrarySubPage.ALL_ALBUMS -> scrollStates.albumsGridState
        LibrarySubPage.GENRE_ALBUMS -> scrollStates.genreAlbumsGridState
        else -> null
    }
    val activeListState = when (subPage) {
        LibrarySubPage.ALL_SONGS -> scrollStates.songsListState
        LibrarySubPage.ALL_ARTISTS -> scrollStates.artistsListState
        LibrarySubPage.ALL_PLAYLISTS -> scrollStates.playlistsListState
        LibrarySubPage.ALL_GENRES -> scrollStates.genresListState
        LibrarySubPage.STARRED -> scrollStates.starredListState
        LibrarySubPage.MUSIC_FOLDERS -> scrollStates.foldersListState
        LibrarySubPage.ALL_ALBUMS, LibrarySubPage.GENRE_ALBUMS -> null
    }

    if (activeGridState != null) {
        BindDockScrollMinimization(
            gridState = activeGridState,
            onScrollMinimizedChanged = onScrollMinimizedChanged,
            allowUpwardExpand = true,
        )
    } else if (activeListState != null) {
        BindDockScrollMinimization(
            listState = activeListState,
            onScrollMinimizedChanged = onScrollMinimizedChanged,
            allowUpwardExpand = true,
        )
    }

    val usesExternalAlbumSort = selectedAlbumSortOrder != null && onSelectAlbumSortOrder != null
    val effectiveAlbumSortOrder = when {
        usesExternalAlbumSort -> selectedAlbumSortOrder
        scrollStates.localReleaseYearSort != null -> scrollStates.localReleaseYearSort!!
        else -> selectedAlbumListType.toLibraryAlbumSortOrder()
    }
    val useLocalReleaseYearFallback = !usesExternalAlbumSort && effectiveAlbumSortOrder.isReleaseYearSort

    LaunchedEffect(subPage, effectiveAlbumSortOrder) {
        if (subPage == LibrarySubPage.ALL_ALBUMS) {
            val previous = scrollStates.lastAlbumSortOrder
            scrollStates.lastAlbumSortOrder = effectiveAlbumSortOrder
            if (previous != null && previous != effectiveAlbumSortOrder &&
                (scrollStates.albumsGridState.firstVisibleItemIndex > 0 ||
                    scrollStates.albumsGridState.firstVisibleItemScrollOffset > 0)
            ) {
                scrollStates.albumsGridState.scrollToItem(0)
            }
        }
    }

    LaunchedEffect(subPage, selectedGenreName) {
        if (subPage == LibrarySubPage.GENRE_ALBUMS) {
            val previous = scrollStates.lastGenreName
            scrollStates.lastGenreName = selectedGenreName
            if (previous != null && previous != selectedGenreName &&
                (scrollStates.genreAlbumsGridState.firstVisibleItemIndex > 0 ||
                    scrollStates.genreAlbumsGridState.firstVisibleItemScrollOffset > 0)
            ) {
                scrollStates.genreAlbumsGridState.scrollToItem(0)
            }
        }
    }

    val pageTitle = when (subPage) {
        LibrarySubPage.ALL_ALBUMS -> "专辑"
        LibrarySubPage.ALL_SONGS -> "单曲"
        LibrarySubPage.ALL_ARTISTS -> "艺人"
        LibrarySubPage.ALL_PLAYLISTS -> "播放列表"
        LibrarySubPage.ALL_GENRES -> "流派"
        LibrarySubPage.STARRED -> "红心挚爱"
        LibrarySubPage.MUSIC_FOLDERS -> "音乐文件夹"
        LibrarySubPage.GENRE_ALBUMS -> selectedGenreName ?: "流派专辑"
    }

    val sortedArtists = remember(subPage, overview.sortedArtists, overview.artists, overview.artistLetterIndexMap) {
        if (subPage != LibrarySubPage.ALL_ARTISTS) {
            emptyList()
        } else if (overview.artistLetterIndexMap.isNotEmpty() || overview.artists.isEmpty()) {
            // Fast path: pre-sorted off the UI thread in LibraryBrowseViewModel.
            overview.sortedArtists
        } else {
            overview.artists.sortedBy { it.name.lowercase() }
        }
    }

    val artistLetterIndexMap = remember(subPage, overview.artistLetterIndexMap, sortedArtists) {
        if (subPage != LibrarySubPage.ALL_ARTISTS) {
            emptyMap()
        } else if (overview.artistLetterIndexMap.isNotEmpty() || sortedArtists.isEmpty()) {
            overview.artistLetterIndexMap
        } else {
            buildLetterIndexMap(sortedArtists.map { it.name }, headerOffset = 0)
        }
    }

    val albumSnapshot = if (subPage == LibrarySubPage.ALL_ALBUMS) pagedAlbums.itemSnapshotList else null
    val fallbackReleaseYearAlbums = remember(
        subPage,
        useLocalReleaseYearFallback,
        albumSnapshot,
        effectiveAlbumSortOrder,
    ) {
        if (subPage == LibrarySubPage.ALL_ALBUMS && useLocalReleaseYearFallback && albumSnapshot != null) {
            AlbumSortComparators.sortByReleaseYear(
                albums = albumSnapshot.items,
                descending = effectiveAlbumSortOrder == LibraryAlbumSortOrder.RELEASE_YEAR_DESC,
            )
        } else {
            emptyList()
        }
    }
    val albumCount = when {
        subPage != LibrarySubPage.ALL_ALBUMS -> 0
        useLocalReleaseYearFallback -> fallbackReleaseYearAlbums.size
        else -> pagedAlbums.itemCount
    }
    val albumLetterIndexMap = remember(
        subPage,
        albumSnapshot,
        fallbackReleaseYearAlbums,
        useLocalReleaseYearFallback,
        effectiveAlbumSortOrder,
    ) {
        if (subPage != LibrarySubPage.ALL_ALBUMS) {
            emptyMap()
        } else {
            buildLibraryAlbumLetterIndexMap(
                useLocalReleaseYearFallback = useLocalReleaseYearFallback,
                fallbackReleaseYearAlbums = fallbackReleaseYearAlbums,
                albumSnapshot = albumSnapshot,
            )
        }
    }

    val showAzBar = subPage == LibrarySubPage.ALL_ARTISTS ||
        (subPage == LibrarySubPage.ALL_ALBUMS && effectiveAlbumSortOrder == LibraryAlbumSortOrder.ALPHABETICAL_BY_NAME)
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val topChromeClearance = statusBarTop + AmTopChromeMetrics.TopOffset + AmTopChromeMetrics.ControlRowHeight
    val contentPadding = PaddingValues(
        start = 20.dp,
        end = if (showAzBar) MochiIndexBarDefaults.Width + 6.dp else 20.dp,
        top = topChromeClearance + 10.dp,
        bottom = bottomClearance + 16.dp,
    )

    val collapseState = if (activeGridState != null) {
        rememberLargeTitleCollapseState(activeGridState)
    } else {
        rememberLargeTitleCollapseState(activeListState!!)
    }

    val browseBackdropAllowed = LocalAmBrowseBackdropAllowed.current
    val albumZoomController = LocalAlbumZoomController.current
    val isOccludedByAlbumZoom = albumZoomController != null &&
        albumZoomController.isActive &&
        albumZoomController.phase == JellyZoomPhase.SETTLED
    val topBarBackdrop = rememberLiquidBackdrop()
    val appMenuBackdrop = LocalLiquidBackdrop.current
    val haptics = rememberAmHaptics()
    val cornerGlassSpec = remember(colors.isDark) {
        resolveDetailCornerGlassSpec(isLightSurface = !colors.isDark)
    }
    val pinnedTopBarSamplingEnabled = !isNavTransitioning &&
        !isOccludedByAlbumZoom &&
        browseBackdropAllowed()

    val menuCheckmarkIcon = WeiloMochiIcons.checkmark()
    val playlistCustomCoverIcon = WeiloMochiIcons.image(selected = false)
    val playlistResetCoverIcon = WeiloMochiIcons.refresh()
    val openAlbumSortMenu: (Float, Rect) -> Unit = { anchorY, bounds ->
        haptics.tick()
        contextMenu?.show(
            header = null,
            actions = buildLibraryAlbumSortMenuActions(
                effectiveAlbumSortOrder = effectiveAlbumSortOrder,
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
                        val nextOrder = effectiveAlbumSortOrder.toggledReleaseYearOrder()
                        if (usesExternalAlbumSort && onSelectAlbumSortOrder != null) {
                            onSelectAlbumSortOrder(nextOrder)
                        } else {
                            scrollStates.localReleaseYearSort = nextOrder
                        }
                    }
                    is LibraryAlbumSortPill.ServerList -> {
                        if (usesExternalAlbumSort && onSelectAlbumSortOrder != null) {
                            onSelectAlbumSortOrder(pill.sortOrder)
                        } else {
                            scrollStates.localReleaseYearSort = null
                            onSelectAlbumListType(pill.type)
                        }
                    }
                    null -> Unit
                }
            },
        )
    }

    val subPageTopChromeKey = remember { AlbumZoomTopChromeKey() }

    CompositionLocalProvider(LocalAlbumZoomTopChromeKey provides subPageTopChromeKey) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .testTag("library_subpage_${subPage.name.lowercase()}")
            .background(colors.bgCanvas),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .liquidGlassSource(
                    backdrop = topBarBackdrop,
                    enabled = pinnedTopBarSamplingEnabled,
                    onDrawOverlay = { backdropOriginInRoot ->
                        albumZoomController?.drawPatchedSourceArtworkInBackdrop(
                            key = subPageTopChromeKey,
                            backdropOriginInRoot = backdropOriginInRoot,
                            drawScope = this,
                        )
                    },
                )
                .background(colors.bgCanvas),
        ) {
        if (activeGridState != null) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                state = activeGridState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = contentPadding,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                item(
                    key = "subpage_large_title",
                    span = { GridItemSpan(maxLineSpan) },
                ) {
                    Text(
                        text = pageTitle,
                        style = AmTheme.typography.largeTitle,
                        color = colors.labelPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.graphicsLayer {
                            alpha = collapseState.largeTitleAlpha().coerceIn(0f, 1f)
                        },
                    )
                }
                when (subPage) {
                    LibrarySubPage.ALL_ALBUMS -> {
                        libraryAllAlbumsGridItems(
                            colors = colors,
                            effectiveAlbumSortOrder = effectiveAlbumSortOrder,
                            usesExternalAlbumSort = usesExternalAlbumSort,
                            useLocalReleaseYearFallback = useLocalReleaseYearFallback,
                            albumCount = albumCount,
                            pagedAlbums = pagedAlbums,
                            fallbackReleaseYearAlbums = fallbackReleaseYearAlbums,
                            scrollStates = scrollStates,
                            isNavTransitioning = isNavTransitioning,
                            contextMenu = contextMenu,
                            playlistActions = playlistActions,
                            onSelectAlbumListType = onSelectAlbumListType,
                            onSelectAlbumSortOrder = onSelectAlbumSortOrder,
                            onOpenAlbum = onOpenAlbum,
                            onOpenAlbumWithAnchor = onOpenAlbumWithAnchor,
                            onPlayAlbumQuick = onPlayAlbumQuick,
                            onGoToArtists = onGoToArtists,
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
                                    onPlaySingleSongOnly = onPlaySingleSongOnly,
                                    onPlayNext = onPlayNextSong,
                                    onPlayLater = onPlayLaterSong,
                                    showQueueActions = true,
                                    onToggleStar = onToggleStarSong,
                                    onAddToPlaylist = { playlistActions.add(listOf(it)) },
                                    onGoToAlbum = onGoToAlbum,
                                    onGoToArtists = onGoToArtists,
                                    onShowMediaInfo = onShowMediaInfo,
                                )
                            },
                            albumViewMode = albumViewMode,
                        )
                    }

                    LibrarySubPage.GENRE_ALBUMS -> {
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
                            onGoToArtists = onGoToArtists,
                        )
                    }

                    else -> Unit
                }
            }
        } else if (activeListState != null) {
            val artistNameStyle = AmTheme.typography.body.copy(color = colors.labelPrimary)
            val artistCountStyle = AmTheme.typography.caption1.tabularNumbers.copy(color = colors.labelSecondary)
            val monogramStyle = AmTheme.typography.headline.copy(color = colors.brandText)
            val mergedLocalFolders = remember(subPage, activeServer?.isLocalFolder, activeServer?.primaryUrl, localFolders) {
                if (subPage == LibrarySubPage.MUSIC_FOLDERS && activeServer?.isLocalFolder == true) {
                    LocalFolderManifestCodec.mergeWithStats(
                        rawPrimaryUrl = activeServer.primaryUrl,
                        scannedStats = localFolders,
                    ).toImmutableList()
                } else {
                    persistentListOf()
                }
            }
            LazyColumn(
                state = activeListState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = contentPadding,
            ) {
                item(key = "subpage_large_title") {
                    Text(
                        text = pageTitle,
                        style = AmTheme.typography.largeTitle,
                        color = colors.labelPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .padding(bottom = 10.dp)
                            .graphicsLayer {
                                alpha = collapseState.largeTitleAlpha().coerceIn(0f, 1f)
                            },
                    )
                }
                when (subPage) {
                    LibrarySubPage.ALL_ARTISTS -> {
                    itemsIndexed(
                        items = sortedArtists,
                        key = { _, a -> a.id },
                        contentType = { _, _ -> "artist_row" },
                    ) { index, artist ->
                        val rowInteractionSource = remember { MutableInteractionSource() }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("artist_row_${artist.id}")
                                .clip(AmHardwareShapes.ListThumb)
                                .weiloTrackRowPressFeedback(
                                    shape = AmHardwareShapes.ListThumb,
                                    interactionSource = rowInteractionSource,
                                )
                                .clickable(
                                    interactionSource = rowInteractionSource,
                                    indication = null,
                                ) { onOpenArtist(artist) }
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
                                BasicText(
                                    text = "${artist.albumCount} 张专辑",
                                    style = artistCountStyle,
                                    maxLines = 1,
                                )
                            }
                        }
                        if (index < sortedArtists.lastIndex) {
                            AmHairlineDivider(startIndent = 58.dp)
                        }
                    }
                }

                LibrarySubPage.ALL_PLAYLISTS -> {
                    itemsIndexed(items = overview.playlists, key = { _, p -> p.id }) { index, playlist ->
                        val canCustomizeCover = customArtworkController != null &&
                            PlaylistCustomCoverPolicy.canCustomizeCover(playlist, writablePlaylistIds, activeServer)
                        val hasCustomCover = customArtworkState.hasPlaylistCover(playlist.serverId, playlist.id)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("playlist_row_${playlist.id}")
                                .clip(AmHardwareShapes.ListThumb)
                                .weiloTrackRowPressFeedback(shape = AmHardwareShapes.ListThumb)
                                .amContextMenuAnchorTrigger(
                                    onTap = { onOpenPlaylist(playlist) },
                                    onOpenMenu = { anchorY, anchorBounds ->
                                        contextMenu?.showPlaylistMenu(
                                            playlist = playlist,
                                            anchorYFraction = anchorY,
                                            anchorBoundsInRoot = anchorBounds,
                                            onPlayNow = { onPlayPlaylistQuick(it, false) },
                                            onShuffle = { onPlayPlaylistQuick(it, true) },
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
                                modifier = Modifier.size(48.dp),
                                placeholderContent = {
                                    Image(
                                        painter = rememberVectorPainter(AmIcons.MusicNote),
                                        contentDescription = null,
                                        colorFilter = ColorFilter.tint(colors.labelTertiary),
                                        modifier = Modifier.size(20.dp),
                                    )
                                },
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
                                    text = "${playlist.storageLabel} · ${playlist.songCount} 首曲目",
                                    style = AmTheme.typography.caption1.tabularNumbers,
                                    color = colors.labelSecondary,
                                )
                            }
                            Image(
                                painter = rememberVectorPainter(AmIcons.ChevronRight),
                                contentDescription = null,
                                colorFilter = ColorFilter.tint(colors.labelTertiary),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        if (index < overview.playlists.lastIndex) {
                            AmHairlineDivider(startIndent = 60.dp)
                        }
                    }
                }

                LibrarySubPage.ALL_GENRES -> {
                    itemsIndexed(items = overview.genres, key = { _, g -> g.name }) { index, genre ->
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
                        if (index < overview.genres.lastIndex) {
                            AmHairlineDivider()
                        }
                    }
                }

                LibrarySubPage.STARRED -> {
                    itemsIndexed(items = overview.starred.songs, key = { _, s -> s.id }) { index, song ->
                        val isCurrent = song.id == currentPlayingSongId
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(AmHardwareShapes.ListThumb)
                                .weiloTrackRowPressFeedback(shape = AmHardwareShapes.ListThumb)
                                .amContextMenuAnchorTrigger(
                                    onTap = { onPlaySong(song) },
                                    onOpenMenu = { anchorY, anchorBounds ->
                                        contextMenu?.showSongMenu(
                                            song = song,
                                            anchorYFraction = anchorY,
                                            anchorBoundsInRoot = anchorBounds,
                                            onPlaySingleSongOnly = onPlaySingleSongOnly,
                                            onPlayNext = onPlayNextSong,
                                            onPlayLater = onPlayLaterSong,
                                            showQueueActions = true,
                                            onToggleStar = onToggleStarSong,
                                            onAddToPlaylist = { playlistActions.add(listOf(it)) },
                                            onGoToAlbum = onGoToAlbum,
                                            onGoToArtists = onGoToArtists,
                                            onShowMediaInfo = onShowMediaInfo,
                                        )
                                    },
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
                            } else {
                                Image(
                                    painter = rememberVectorPainter(WeiloMochiIcons.heart(selected = false)),
                                    contentDescription = null,
                                    colorFilter = ColorFilter.tint(colors.brandPrimary.copy(alpha = 0.85f)),
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                        if (index < overview.starred.songs.lastIndex) {
                            AmHairlineDivider(startIndent = 54.dp)
                        }
                    }
                }

                LibrarySubPage.MUSIC_FOLDERS -> {
                    if (activeServer?.isLocalFolder == true) {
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
                                    onPlaySingleSongOnly = onPlaySingleSongOnly,
                                    onPlayNext = onPlayNextSong,
                                    onPlayLater = onPlayLaterSong,
                                    showQueueActions = true,
                                    onToggleStar = onToggleStarSong,
                                    onAddToPlaylist = { playlistActions.add(listOf(it)) },
                                    onGoToAlbum = onGoToAlbum,
                                    onGoToArtists = onGoToArtists,
                                    onShowMediaInfo = onShowMediaInfo,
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
                        items(items = overview.musicFolders, key = { it.id }) { folder ->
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

                else -> Unit
            }
        }
        }
        }

        // Right-edge iOS 26 MochiIndexBar (20dp width, systemGestureExclusion, side-offset Pop bubble + MochiBlurText)
        if (showAzBar) {
            val letterMap = if (subPage == LibrarySubPage.ALL_ARTISTS) artistLetterIndexMap else albumLetterIndexMap
            MochiIndexBar(
                labels = AzLabels,
                onSelect = { index ->
                    val letter = AzLetters.getOrNull(index) ?: return@MochiIndexBar
                    val targetIdx = resolveClosestIndex(letterMap, letter)
                    if (targetIdx != null) {
                        scope.launch {
                            when {
                                activeGridState != null -> activeGridState.scrollToItem(targetIdx)
                                activeListState != null -> activeListState.scrollToItem(targetIdx + 1)
                            }
                        }
                    }
                },
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .statusBarsPadding()
                    .padding(
                        top = AmTopChromeMetrics.TopOffset + AmTopChromeMetrics.ControlRowHeight,
                        bottom = bottomClearance,
                    )
                    .testTag("az_index_bar"),
            )
        }

        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .albumZoomSourceTopChrome(subPageTopChromeKey),
        ) {
            AmTopProgressiveScrim(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .height(topChromeClearance + 18.dp),
                baseColor = colors.bgCanvas,
                backdrop = topBarBackdrop,
                enableProgressiveBlur = pinnedTopBarSamplingEnabled,
            )

            DetailCornerTopBar(
                modifier = Modifier.align(Alignment.TopCenter),
            ) {
            DetailCornerBackButton(
                onClick = onBack,
                spec = cornerGlassSpec,
                iconTint = colors.labelPrimary,
                backdrop = topBarBackdrop,
                canSampleBackdrop = { pinnedTopBarSamplingEnabled },
                testTag = "library_subpage_back",
                modifier = Modifier.align(Alignment.CenterStart),
            )
            Text(
                text = pageTitle,
                style = AmTheme.typography.navInlineTitle,
                color = colors.labelPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .align(Alignment.Center)
                    .graphicsLayer {
                        alpha = (1f - collapseState.largeTitleAlpha()).coerceIn(0f, 1f)
                    },
            )
            when {
                subPage == LibrarySubPage.ALL_ALBUMS -> {
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .height(36.dp)
                            .testTag("library_albums_sort_button")
                            .liquidGlassSurface(
                                shape = AmShapes.Pill,
                                backdrop = topBarBackdrop,
                                canSampleBackdrop = { pinnedTopBarSamplingEnabled },
                            )
                            .amContextMenuAnchorTrigger(
                                onTap = null,
                                isInScrollableContainer = false,
                                bloomShape = AmShapes.Pill,
                                anchorId = LIBRARY_ALBUM_SORT_ANCHOR_ID,
                                onOpenMenuLabel = "排序：${effectiveAlbumSortOrder.pillLabel(selected = true)}",
                                onOpenMenu = openAlbumSortMenu,
                            )
                            .padding(horizontal = 13.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "排序 · ${effectiveAlbumSortOrder.pillLabel(selected = true)}",
                            style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.brandPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                createPlaylistServerId != null -> {
                    LiquidGlassCircleButton(
                        onClick = { playlistActions.create(createPlaylistServerId) },
                        contentDescription = "新建播放列表",
                        size = AmTopChromeMetrics.ControlRowHeight,
                        style = LiquidGlassStyle.CLEAR,
                        backdrop = topBarBackdrop,
                        canSampleBackdrop = { pinnedTopBarSamplingEnabled },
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
                subPage == LibrarySubPage.MUSIC_FOLDERS && activeServer?.isLocalFolder == true -> {
                    LiquidGlassButton(
                        onClick = onOpenLocalSourceManagement,
                        shape = AmShapes.Pill,
                        style = LiquidGlassStyle.CLEAR,
                        backdrop = topBarBackdrop,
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
            }
        }
        }
    }
    }
}

internal fun indexLetterFor(raw: String): Char {
    val ch = raw.trim().firstOrNull()?.uppercaseChar() ?: return '#'
    return if (ch in 'A'..'Z') ch else '#'
}

private fun buildLetterIndexMap(names: List<String>, headerOffset: Int): Map<Char, Int> {
    val result = mutableMapOf<Char, Int>()
    names.forEachIndexed { index, name ->
        val letter = indexLetterFor(name)
        if (letter !in result) {
            result[letter] = headerOffset + index
        }
    }
    return result
}

private fun resolveClosestIndex(map: Map<Char, Int>, letter: Char): Int? {
    map[letter]?.let { return it }
    val pos = AzLetters.indexOf(letter).coerceAtLeast(0)
    for (i in pos until AzLetters.size) {
        map[AzLetters[i]]?.let { return it }
    }
    for (i in pos downTo 0) {
        map[AzLetters[i]]?.let { return it }
    }
    return null
}

internal fun resolveLibraryCategoryCountLabel(
    category: LibraryCategoryKey,
    counts: LibraryCountsState?,
    overview: LibraryOverviewState,
    realAlbumCount: Int,
    downloadedCount: Int,
    activeServer: ServerConfig,
): String {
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
    }
}

internal fun shouldCollectFullLibraryOverview(
    subPage: LibrarySubPage,
    isLocalFolder: Boolean,
): Boolean = when (subPage) {
    LibrarySubPage.ALL_ARTISTS,
    LibrarySubPage.ALL_PLAYLISTS,
    LibrarySubPage.STARRED,
    -> true
    LibrarySubPage.MUSIC_FOLDERS -> !isLocalFolder
    LibrarySubPage.ALL_ALBUMS,
    LibrarySubPage.ALL_SONGS,
    LibrarySubPage.ALL_GENRES,
    LibrarySubPage.GENRE_ALBUMS,
    -> false
}

internal fun <T : Any> LazyPagingItems<T>.safeGet(index: Int): T? =
    if (index in 0 until itemCount) this[index] else null

@Composable
private fun LibraryCategoryRow(
    icon: ImageVector,
    reorderIcon: ImageVector,
    chevronIcon: ImageVector,
    label: String,
    countLabel: String,
    editMode: Boolean,
    editProgress: () -> Float,
    isVisible: Boolean,
    canToggleVisibility: Boolean,
    checkColors: MochiCheckboxColors,
    rowShape: Shape,
    draggedContainerColor: Color,
    testTag: String,
    onClick: () -> Unit,
    isDragging: Boolean = false,
    dragHandleTestTag: String? = null,
    onDragStart: (() -> Unit)? = null,
    onDragDeltaY: ((Float) -> Unit)? = null,
    onDragEnd: (() -> Unit)? = null,
) {
    val colors = AmTheme.colors
    val currentOnDragStart by rememberUpdatedState(onDragStart)
    val currentOnDragDeltaY by rememberUpdatedState(onDragDeltaY)
    val currentOnDragEnd by rememberUpdatedState(onDragEnd)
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

    val dragShape: Shape = remember { RoundedCornerShape(18.dp) }
    val activeShape = if (isDragging) dragShape else rowShape
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(AmTheme.spacing.libraryCategoryRowHeight)
            .clip(activeShape)
            .then(
                if (isDragging) {
                    Modifier.background(draggedContainerColor, dragShape)
                } else {
                    Modifier
                },
            )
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
                    .layout { measurable, constraints ->
                        val progress = editProgress().coerceIn(0f, 1f)
                        val w = (LibraryEditCheckSlotWidth.toPx() * progress).roundToInt().coerceAtLeast(0)
                        val placeable = measurable.measure(constraints.copy(minWidth = 0))
                        val h = placeable.height.coerceAtLeast(constraints.minHeight)
                        layout(w, h) {
                            placeable.place(0, (h - placeable.height) / 2)
                        }
                    }
                    .clipToBounds(),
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
        if (!editMode && countLabel.isNotEmpty() && countLabel != "0") {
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
        if (showEditSlots && onDragDeltaY != null) {
            Box(
                modifier = Modifier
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
                    }
                    .clipToBounds(),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Box(
                    modifier = Modifier
                        .size(width = LibraryEditDragHandleWidth, height = AmTheme.spacing.libraryCategoryRowHeight)
                        .then(
                            if (dragHandleTestTag != null) Modifier.testTag(dragHandleTestTag) else Modifier,
                        )
                        .pointerInput(testTag) {
                            detectDragGestures(
                                onDragStart = { currentOnDragStart?.invoke() },
                                onDrag = { change, dragAmount ->
                                    change.consume()
                                    currentOnDragDeltaY?.invoke(dragAmount.y)
                                },
                                onDragEnd = { currentOnDragEnd?.invoke() },
                                onDragCancel = { currentOnDragEnd?.invoke() },
                            )
                        }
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
private fun LibraryCategoryKey.vectorIcon(): ImageVector = when (this) {
    LibraryCategoryKey.DOWNLOADS -> WeiloMochiIcons.cloudDownload(selected = false)
    LibraryCategoryKey.PLAYLISTS -> AmIcons.QueueList
    LibraryCategoryKey.ARTISTS -> WeiloMochiIcons.people(selected = false)
    LibraryCategoryKey.ALBUMS -> AmIcons.Library
    LibraryCategoryKey.SONGS -> AmIcons.MusicNote
    LibraryCategoryKey.GENRES -> WeiloMochiIcons.musicalNotes(selected = false)
    LibraryCategoryKey.STARRED -> WeiloMochiIcons.heart(selected = false)
    LibraryCategoryKey.MUSIC_FOLDERS -> WeiloMochiIcons.folder(selected = false)
}
