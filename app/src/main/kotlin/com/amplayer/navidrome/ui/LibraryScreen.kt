package com.amplayer.navidrome.ui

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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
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
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.AmLargeTitleHeader
import com.amplayer.navidrome.core.designsystem.components.AmPillButton
import com.amplayer.navidrome.core.designsystem.components.AmPinnedGlassTopBar
import com.amplayer.navidrome.core.designsystem.components.AmTabDestination
import com.amplayer.navidrome.core.designsystem.components.LocalAmBottomChromePadding
import com.amplayer.navidrome.core.designsystem.components.LocalAmBrowseBackdropAllowed
import com.amplayer.navidrome.core.designsystem.components.rememberAmHaptics
import com.amplayer.navidrome.core.designsystem.components.rememberLargeTitleCollapseState
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.weiloMochiListColors
import com.amplayer.navidrome.core.designsystem.mochi.weiloTrackRowPressFeedback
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
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerRouteRuntimeState
import com.amplayer.navidrome.data.LibraryCategoryKey
import com.amplayer.navidrome.local.LocalFolderManifestCodec
import com.amplayer.navidrome.ui.common.LocalSongActions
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
import com.amplayer.navidrome.ui.server.QuickSourceSwitcherOverlay
import com.amplayer.navidrome.ui.server.SourceSwitcherTriggerPill
import kotlin.math.roundToInt
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import ui.feice.mochi.basic.MochiCheckbox
import ui.feice.mochi.basic.MochiCheckboxColors
import ui.feice.mochi.effect.overscroll.rememberMochiOverscrollEffect
import ui.feice.mochi.effect.shadow.drawMochiShadow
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
    val starredGridState: LazyGridState,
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
    val starredGridState = rememberLazyGridState()
    val foldersListState = rememberLazyListState()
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
    val songActions = LocalSongActions.current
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
    var isTopBarGlassVisible by remember { mutableStateOf(false) }
    val pinnedTopBarSamplingEnabled = (collapseState.isPinned || isTopBarGlassVisible) &&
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
                                onLongPress = { anchorY, anchorBounds, openDetail ->
                                    contextMenu?.showAlbumMenu(
                                        album = right,
                                        anchorYFraction = anchorY,
                                        anchorBoundsInRoot = anchorBounds,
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

        AmPinnedGlassTopBar(
            title = "资料库",
            visible = collapseState.isPinned,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .albumZoomSourceTopChrome(rootTopChromeKey),
            backdrop = topBarBackdrop,
            canSampleBackdrop = { pinnedTopBarSamplingEnabled },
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
    -> true
    LibrarySubPage.MUSIC_FOLDERS -> !isLocalFolder
    LibrarySubPage.ALL_ALBUMS,
    LibrarySubPage.ALL_SONGS,
    LibrarySubPage.ALL_GENRES,
    LibrarySubPage.STARRED,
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
    LibraryCategoryKey.STARRED -> WeiloMochiIcons.star(selected = false)
    LibraryCategoryKey.MUSIC_FOLDERS -> WeiloMochiIcons.folder(selected = false)
}
