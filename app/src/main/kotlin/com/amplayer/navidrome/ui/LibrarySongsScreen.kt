package com.amplayer.navidrome.ui

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import ui.feice.mochi.basic.Text
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.weiloMochiButtonColors
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.RegisterAutomationScrollContainer
import com.amplayer.navidrome.core.contextmenu.AmContextMenuAction
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.AmNowPlayingEqualizerBars
import com.amplayer.navidrome.core.designsystem.components.AmPillButton
import com.amplayer.navidrome.core.designsystem.components.AmTopChromeMetrics
import com.amplayer.navidrome.core.designsystem.components.AmTopProgressiveScrim
import com.amplayer.navidrome.core.designsystem.components.LocalAmBottomChromePadding
import com.amplayer.navidrome.core.designsystem.components.LocalAmBrowseBackdropAllowed
import com.amplayer.navidrome.core.designsystem.components.LocalAmDockBackdropScrollSignal
import com.amplayer.navidrome.core.designsystem.components.amTrackRowPressIndication
import com.amplayer.navidrome.core.designsystem.components.rememberAmHaptics
import com.amplayer.navidrome.core.designsystem.components.rememberLargeTitleCollapseState
import com.amplayer.navidrome.core.designsystem.cover.AmCoverArtwork
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.theme.AmHardwareShapes
import com.amplayer.navidrome.core.designsystem.theme.AmMotion
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.LibrarySongSortOrder
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.ui.common.AmTrackMoreButton
import com.amplayer.navidrome.ui.common.LocalSongActions
import com.amplayer.navidrome.ui.common.RootTabLargeTitleMetrics
import com.amplayer.navidrome.ui.common.NoOpSongActions
import com.amplayer.navidrome.ui.common.TrackSwipeActionRow
import com.amplayer.navidrome.ui.common.rateSongCallbackFor
import com.amplayer.navidrome.ui.browse.LocalActiveSourceSupportsDownload
import com.amplayer.navidrome.ui.navigation.AlbumZoomTopChromeKey
import com.amplayer.navidrome.ui.navigation.BindDockScrollMinimization
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomTopChromeKey
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.ui.navigation.MochiCardExpandSharedSlot
import com.amplayer.navidrome.ui.navigation.RequestDockBackdropResampleOnChange
import com.amplayer.navidrome.ui.navigation.albumZoomSourceTopChrome
import com.amplayer.navidrome.ui.navigation.mochiCardExpandSharedTarget
import com.amplayer.navidrome.ui.player.formatPlayerTime
import com.amplayer.navidrome.ui.playlists.LocalPlaylistActions
import com.amplayer.navidrome.ui.plugin.PluginAuthTab
import com.amplayer.navidrome.ui.plugin.PluginErrorBanner
import com.amplayer.navidrome.ui.plugin.PluginErrorRemediation
import com.amplayer.navidrome.ui.common.compactLabelRes
import com.amplayer.navidrome.ui.common.labelRes
import com.amplayer.navidrome.ui.plugin.PluginLibrarySignInCard
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiEmptyState
import ui.feice.mochi.list.MochiIndexBar
import ui.feice.mochi.list.MochiIndexBarDefaults

private const val LIBRARY_SONGS_SORT_ACTION_PREFIX = "library_songs_sort_"
private const val LIBRARY_SONGS_ACTION_REFRESH = "library_songs_refresh"
private const val LIBRARY_SONGS_SORT_ANCHOR_ID = "library_songs_sort_menu"

internal fun buildLibrarySongsSortMenuActions(
    selectedSortOrder: LibrarySongSortOrder,
    activeTint: Color,
    canRefreshOnline: Boolean,
    context: android.content.Context? = AppContextMenuLocaleBridge.currentContext,
): ImmutableList<AmContextMenuAction> = buildList {
    LibrarySongSortOrder.entries.forEach { order ->
        val isSelected = order == selectedSortOrder
        add(
            AmContextMenuAction(
                id = "$LIBRARY_SONGS_SORT_ACTION_PREFIX${order.name}",
                label = context?.getString(order.labelRes()) ?: order.label,
                icon = AmIcons.MusicNote,
                isActive = isSelected,
                activeTint = activeTint,
                groupId = 0,
            ),
        )
    }
    if (canRefreshOnline) {
        add(
            AmContextMenuAction(
                id = LIBRARY_SONGS_ACTION_REFRESH,
                label = context?.getString(R.string.bm_library_songs_refresh_online) ?: "Refresh Online Library Songs",
                icon = AmIcons.QueueList,
                groupId = 1,
            ),
        )
    }
}.toImmutableList()

internal fun resolveLibrarySongSortOrderFromMenuAction(actionId: String): LibrarySongSortOrder? {
    if (!actionId.startsWith(LIBRARY_SONGS_SORT_ACTION_PREFIX)) return null
    val enumName = actionId.removePrefix(LIBRARY_SONGS_SORT_ACTION_PREFIX)
    return LibrarySongSortOrder.entries.firstOrNull { it.name == enumName }
}

internal const val PAGED_SONGS_PLAYBACK_WINDOW_MAX: Int = 200
internal const val LIBRARY_SONGS_HEADER_ITEM_COUNT: Int = 1

internal val LibrarySongsIndexLabels: ImmutableList<String> =
    (('A'..'Z').map { it.toString() } + "#").toImmutableList()

internal fun supportsLibrarySongsAlphabetIndex(sortOrder: LibrarySongSortOrder): Boolean =
    sortOrder == LibrarySongSortOrder.TITLE_ASC || sortOrder == LibrarySongSortOrder.ARTIST_ASC

internal fun resolveLibrarySongsListIndex(
    songOffset: Int,
    loadedItemCount: Int,
    headerItemCount: Int = LIBRARY_SONGS_HEADER_ITEM_COUNT,
): Int? {
    if (loadedItemCount <= 0) return null
    return headerItemCount + songOffset.coerceIn(0, loadedItemCount - 1)
}

@Immutable
internal data class PagedSongPlaybackWindow(
    val songs: List<Song>,
    val startIndex: Int,
)

internal fun buildPagedSongPlaybackWindow(
    loadedSongs: List<Song>,
    targetIndex: Int,
    maxWindowSize: Int = PAGED_SONGS_PLAYBACK_WINDOW_MAX,
): PagedSongPlaybackWindow? {
    if (loadedSongs.isEmpty()) return null
    val clampedTarget = targetIndex.coerceIn(0, loadedSongs.lastIndex)
    val limit = maxWindowSize.coerceAtLeast(1)
    if (loadedSongs.size <= limit) {
        return PagedSongPlaybackWindow(songs = loadedSongs, startIndex = clampedTarget)
    }
    val leadingContext = minOf(clampedTarget, limit / 4)
    var windowStart = (clampedTarget - leadingContext).coerceAtLeast(0)
    val windowEndExclusive = (windowStart + limit).coerceAtMost(loadedSongs.size)
    if (windowEndExclusive - windowStart < limit) {
        windowStart = (windowEndExclusive - limit).coerceAtLeast(0)
    }
    return PagedSongPlaybackWindow(
        songs = loadedSongs.subList(windowStart, windowEndExclusive),
        startIndex = clampedTarget - windowStart,
    )
}

@Composable
fun LibrarySongsScreen(
    activeServer: ServerConfig?,
    pagedSongs: LazyPagingItems<Song>?,
    totalSongCount: Int,
    selectedSortOrder: LibrarySongSortOrder,
    isRefreshing: Boolean,
    currentPlayingSongId: String?,
    isPlaying: Boolean,
    onBack: () -> Unit,
    onSelectSortOrder: (LibrarySongSortOrder) -> Unit,
    onRefreshSongs: () -> Unit,
    onPlaySongsAtIndex: (songs: List<Song>, startIndex: Int, shuffle: Boolean) -> Unit,
    onFindSongIndexForInitial: suspend (String) -> Int? = { null },
    onScrollMinimizedChanged: (Boolean) -> Unit = {},
    handleSystemBack: Boolean = true,
    listState: LazyListState = rememberLazyListState(),
    pluginSongs: ImmutableList<Song>? = null,
    pluginShowSignInPrompt: Boolean = false,
    pluginHasMore: Boolean = false,
    pluginErrorMessage: String? = null,
    pluginErrorRemediation: PluginErrorRemediation? = null,
    onRetryPluginSongs: (() -> Unit)? = null,
    onOpenPluginAuth: (() -> Unit)? = null,
    onOpenPluginAuthWithTab: ((PluginAuthTab?) -> Unit)? = onOpenPluginAuth?.let { fn -> { _ -> fn() } },
    onLoadMorePluginSongs: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    if (handleSystemBack) {
        BackHandler(onBack = onBack)
    }

    val colors = AmTheme.colors
    val context = LocalContext.current
    val view = LocalView.current
    val haptics = rememberAmHaptics()
    val bottomClearance = LocalAmBottomChromePadding.current
    val isNavTransitioning = LocalIsNavTransitioning.current
    val contextMenu = LocalAmContextMenuState.current
    val appMenuBackdrop = LocalLiquidBackdrop.current
    val playlistActions = LocalPlaylistActions.current
    val songActions = LocalSongActions.current
    val toastController = LocalWeiloToastController.current
    val sourceSupportsDownload = LocalActiveSourceSupportsDownload.current
    val canDownloadSongs = activeServer != null && !activeServer.isLocalFolder && sourceSupportsDownload && songActions !== NoOpSongActions
    val browseBackdropAllowed = LocalAmBrowseBackdropAllowed.current
    val dockBackdropScrollSignal = LocalAmDockBackdropScrollSignal.current

    BindDockScrollMinimization(listState = listState, onScrollMinimizedChanged = onScrollMinimizedChanged, allowUpwardExpand = true)
    RequestDockBackdropResampleOnChange(selectedSortOrder)

    val collapseState = rememberLargeTitleCollapseState(listState)
    RegisterAutomationScrollContainer("library.songs", listState = listState, collapseState = collapseState)
    val density = LocalDensity.current
    val isRootTab = LocalLibrarySubPageIsRootTab.current
    val topBarBackdrop = rememberLiquidBackdrop()
    val cornerGlassSpec = remember(colors.isDark) {
        resolveDetailCornerGlassSpec(isLightSurface = !colors.isDark)
    }

    var lastSortOrder by remember { mutableStateOf(selectedSortOrder) }
    LaunchedEffect(selectedSortOrder) {
        if (lastSortOrder != selectedSortOrder) {
            lastSortOrder = selectedSortOrder
            if (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0) {
                listState.scrollToItem(0)
            }
        }
    }

    val isPluginMode = pluginSongs != null
    val hasTrailingSortAction = !isPluginMode
    val topBarScrimAlphaState = animateFloatAsState(
        targetValue = if (isRootTab && !collapseState.isPinned) 0f else 1f,
        animationSpec = AmMotion.SoftFadeSpring,
        label = "library_songs_top_scrim_alpha",
    )
    val isTopBarScrimVisible by remember(topBarScrimAlphaState) {
        derivedStateOf { topBarScrimAlphaState.value > LibrarySubPageMetrics.TopScrimVisibilityThreshold }
    }
    val topBarBackdropEnabled = shouldEnableLibrarySubPageTopBarBackdrop(
        isRootTab = isRootTab,
        hasTrailingAction = hasTrailingSortAction,
        isPinned = collapseState.isPinned,
        isScrimVisible = isTopBarScrimVisible,
        isOccludedByAlbumZoom = false,
        browseBackdropAllowed = browseBackdropAllowed(),
    )
    val canRefreshOnline = activeServer != null && !activeServer.isLocalFolder && !isPluginMode
    val pagedItemCount = pagedSongs?.itemCount ?: 0
    val loadedCount = if (isPluginMode) pluginSongs.size else pagedItemCount
    val displaySongCount = maxOf(totalSongCount, loadedCount)
    val isInitialPagingLoad = !isPluginMode && loadedCount == 0 && pagedSongs?.loadState?.refresh is LoadState.Loading
    val showLoadingIndicator = isRefreshing || isInitialPagingLoad
    val showAlphabetIndexBar = !isPluginMode && supportsLibrarySongsAlphabetIndex(selectedSortOrder) && loadedCount > 0

    LaunchedEffect(listState, isPluginMode, pluginHasMore, isRefreshing, loadedCount) {
        if (!isPluginMode || !pluginHasMore || isRefreshing) return@LaunchedEffect
        snapshotFlow {
            val info = listState.layoutInfo
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            lastVisible to info.totalItemsCount
        }.distinctUntilChanged().collect { (lastVisible, total) ->
            if (total > 0 && lastVisible >= total - 16) {
                onLoadMorePluginSongs()
            }
        }
    }

    val scope = rememberCoroutineScope()
    val initialOffsetCache = remember(activeServer?.id, selectedSortOrder, displaySongCount) {
        mutableMapOf<String, Int?>() }
    var pendingJumpJob by remember { mutableStateOf<Job?>(null) }

    fun jumpToInitial(letter: String) {
        if (initialOffsetCache.containsKey(letter)) {
            pendingJumpJob?.cancel()
            val cachedOffset = initialOffsetCache[letter] ?: return
            val targetListIndex = resolveLibrarySongsListIndex(
                songOffset = cachedOffset,
                loadedItemCount = pagedSongs?.itemCount ?: 0,
            ) ?: return
            pendingJumpJob = scope.launch {
                listState.scrollToItem(targetListIndex)
                dockBackdropScrollSignal?.requestSettledSample()
            }
            return
        }
        pendingJumpJob?.cancel()
        pendingJumpJob = scope.launch {
            val resolvedOffset = onFindSongIndexForInitial(letter)
            initialOffsetCache[letter] = resolvedOffset
            val targetListIndex = resolvedOffset?.let { offset ->
                resolveLibrarySongsListIndex(
                    songOffset = offset,
                    loadedItemCount = pagedSongs?.itemCount ?: 0,
                )
            } ?: return@launch
            listState.scrollToItem(targetListIndex)
            dockBackdropScrollSignal?.requestSettledSample()
        }
    }

    fun launchPlaybackWindow(targetIndex: Int, targetSong: Song?, shuffle: Boolean) {
        val loadedItems = if (isPluginMode) pluginSongs else pagedSongs?.itemSnapshotList?.items.orEmpty()
        if (loadedItems.isEmpty()) {
            if (targetSong != null) {
                onPlaySongsAtIndex(listOf(targetSong), 0, shuffle)
            }
            return
        }
        val resolvedIndex = if (
            targetSong != null &&
            loadedItems.getOrNull(targetIndex)?.id != targetSong.id
        ) {
            loadedItems.indexOfFirst { it.id == targetSong.id }.takeIf { it >= 0 } ?: targetIndex
        } else {
            targetIndex
        }
        if (isPluginMode) {
            onPlaySongsAtIndex(loadedItems, resolvedIndex.coerceIn(0, loadedItems.lastIndex), shuffle)
            return
        }
        val window = buildPagedSongPlaybackWindow(
            loadedSongs = loadedItems,
            targetIndex = resolvedIndex,
        ) ?: return
        onPlaySongsAtIndex(window.songs, window.startIndex, shuffle)
    }

    val openSortMenu: (Float, Rect) -> Unit = { anchorY, bounds ->
        haptics.tick()
        contextMenu?.show(
            header = null,
            actions = buildLibrarySongsSortMenuActions(
                selectedSortOrder = selectedSortOrder,
                activeTint = colors.brandPrimary,
                canRefreshOnline = canRefreshOnline,
            ),
            anchorYFraction = anchorY,
            anchorBoundsInRoot = bounds,
            anchorId = LIBRARY_SONGS_SORT_ANCHOR_ID,
            isDarkSurface = colors.isDark,
            ambientPalette = null,
            backdrop = appMenuBackdrop,
            onAction = { action ->
                when (action.id) {
                    LIBRARY_SONGS_ACTION_REFRESH -> onRefreshSongs()
                    else -> resolveLibrarySongSortOrderFromMenuAction(action.id)?.let(onSelectSortOrder)
                }
            },
        )
    }

    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val topBarTopOffset = RootTabLargeTitleMetrics.topOffsetFor(isRootTab)
    val topChromeClearance = statusBarTop + topBarTopOffset + AmTopChromeMetrics.ControlRowHeight
    val songsTopChromeKey = remember { AlbumZoomTopChromeKey() }
    val rowStartPadding = LibrarySubPageMetrics.HorizontalPadding
    val indexBarReserve = if (showAlphabetIndexBar) MochiIndexBarDefaults.Width else 0.dp
    val rowEndPadding = if (showAlphabetIndexBar) LibrarySubPageMetrics.AzBarEndExtraGap else LibrarySubPageMetrics.HorizontalPadding
    val totalEndPadding = indexBarReserve + rowEndPadding
    val contentPadding = PaddingValues(
        top = computeLibrarySubPageTopContentPadding(
            statusBarTop = statusBarTop,
            isRootTab = isRootTab,
        ),
        bottom = bottomClearance + LibrarySubPageMetrics.BottomClearanceExtra,
    )
    var trailingSortWidthPx by remember(isRootTab, hasTrailingSortAction) {
        mutableIntStateOf(
            if (isRootTab && hasTrailingSortAction) {
                with(density) { DetailCornerChromeMetrics.ControlHeight.roundToPx() }
            } else {
                0
            },
        )
    }
    val rootTabTitleTrailingClearance = computeLibraryRootTabTitleEndPadding(
        isRootTab = isRootTab,
        trailingActionWidth = if (isRootTab && hasTrailingSortAction) {
            with(density) { trailingSortWidthPx.toDp() }
        } else {
            0.dp
        },
        contentPaddingEnd = totalEndPadding,
    )

    val topBarMaxRecordHeightProvider = rememberTopChromeBackdropMaxRecordHeightPxProvider()
    androidx.compose.runtime.CompositionLocalProvider(
        LocalAlbumZoomTopChromeKey provides songsTopChromeKey,
        LocalLibraryRootTabTrailingClearanceDp provides rootTabTitleTrailingClearance,
    ) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .testTag("library_subpage_all_songs")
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
                .testTag("library_songs_list"),
            contentPadding = contentPadding,
        ) {
            item(key = "library_songs_header") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = rowStartPadding, end = totalEndPadding, bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    val compactSortLabel = stringResource(selectedSortOrder.compactLabelRes())
                    val songsLargeTitle = stringResource(R.string.bm_library_songs_title)
                    LibrarySubPageLargeTitle(
                        title = songsLargeTitle,
                        collapseState = collapseState,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = if (isPluginMode) {
                                stringResource(R.string.bm_library_songs_liked_count, displaySongCount)
                            } else {
                                stringResource(R.string.bm_library_songs_count_sorted, displaySongCount, compactSortLabel)
                            },
                            style = AmTheme.typography.subhead.tabularNumbers,
                            color = colors.labelSecondary,
                            modifier = Modifier.testTag("library_songs_summary"),
                        )
                        if (showLoadingIndicator) {
                            WeiloMochiActivityIndicator(
                                size = 16.dp,
                                color = colors.brandPrimary,
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        LibrarySongsActionButton(
                            label = stringResource(R.string.bm_play_all),
                            icon = AmIcons.Play,
                            enabled = loadedCount > 0,
                            testTag = "library_songs_play_all",
                            onClick = {
                                haptics.tick()
                                launchPlaybackWindow(targetIndex = 0, targetSong = null, shuffle = false)
                            },
                            modifier = Modifier.weight(1f),
                        )
                        LibrarySongsActionButton(
                            label = stringResource(R.string.bm_shuffle),
                            icon = AmIcons.Shuffle,
                            enabled = loadedCount > 0,
                            testTag = "library_songs_shuffle_all",
                            onClick = {
                                haptics.tick()
                                launchPlaybackWindow(targetIndex = 0, targetSong = null, shuffle = true)
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            if (loadedCount == 0) {
                item(key = "library_songs_empty") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = rowStartPadding, end = totalEndPadding),
                    ) {
                    if (isPluginMode && pluginShowSignInPrompt && onOpenPluginAuth != null) {
                        PluginLibrarySignInCard(
                            onSignIn = onOpenPluginAuth,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    } else if (isPluginMode && !showLoadingIndicator && pluginErrorMessage != null) {
                        PluginErrorBanner(
                            message = pluginErrorMessage,
                            remediation = pluginErrorRemediation,
                            onRetry = onRetryPluginSongs,
                            onOpenPluginAuth = onOpenPluginAuthWithTab,
                            modifier = Modifier.padding(top = 12.dp),
                        )
                    } else if (isPluginMode && !showLoadingIndicator) {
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
                    } else {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 44.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            if (showLoadingIndicator) {
                                WeiloMochiActivityIndicator(
                                    size = 22.dp,
                                    color = colors.brandPrimary,
                                )
                                Text(
                                    text = stringResource(
                                        if (isPluginMode) R.string.plugin_library_loading else R.string.bm_library_songs_loading,
                                    ),
                                    style = AmTheme.typography.subhead,
                                    color = colors.labelSecondary,
                                )
                            } else {
                                Text(
                                    text = stringResource(
                                        if (canRefreshOnline) R.string.bm_library_songs_empty_online else R.string.bm_library_songs_empty_local,
                                    ),
                                    style = AmTheme.typography.headline,
                                    color = colors.labelPrimary,
                                )
                                if (canRefreshOnline) {
                                    Text(
                                        text = stringResource(R.string.bm_library_songs_sync_hint),
                                        style = AmTheme.typography.subhead,
                                        color = colors.labelSecondary,
                                    )
                                    AmPillButton(
                                        text = stringResource(R.string.bm_library_songs_refresh_cta),
                                        onClick = onRefreshSongs,
                                        modifier = Modifier.testTag("library_songs_empty_refresh"),
                                    )
                                }
                            }
                        }
                    }
                    }
                }
            } else {
                items(
                    count = loadedCount,
                    key = { index ->
                        if (isPluginMode) {
                            pluginSongs.getOrNull(index)?.let { "plugin_${it.serverId.value}_${it.id}" }
                                ?: "plugin_song_oob_$index"
                        } else if (pagedSongs != null && index in 0 until pagedSongs.itemCount) {
                            pagedSongs.peek(index)?.let { "${it.serverId.value}_${it.id}" }
                                ?: "song_placeholder_$index"
                        } else {
                            "song_oob_$index"
                        }
                    },
                    contentType = { index ->
                        if (isPluginMode) {
                            "library_song_row"
                        } else if (pagedSongs != null && index in 0 until pagedSongs.itemCount && pagedSongs.peek(index) != null) {
                            "library_song_row"
                        } else {
                            "library_song_placeholder"
                        }
                    },
                ) { index ->
                    val song = if (isPluginMode) {
                        pluginSongs.getOrNull(index)
                    } else {
                        pagedSongs?.safeGet(index)
                    }
                    if (song == null) {
                        LibrarySongPlaceholderRow(
                            surfaceColor = colors.surfaceElevated,
                            modifier = Modifier.padding(start = rowStartPadding, end = totalEndPadding),
                        )
                        if (index < loadedCount - 1) {
                            AmHairlineDivider(
                                startIndent = rowStartPadding + 54.dp,
                                endIndent = totalEndPadding,
                            )
                        }
                        return@items
                    }
                    val isCurrent = song.id == currentPlayingSongId
                    val subtitle = remember(song.displayArtist, song.albumTitle) {
                        val album = song.albumTitle?.takeIf { it.isNotBlank() }
                        if (album != null) "${song.displayArtist} · $album" else song.displayArtist
                    }
                    val openSongMenu: (Float, Rect?) -> Unit = { anchorY, anchorBounds ->
                        contextMenu?.showSongMenu(
                            song = song, anchorYFraction = anchorY, anchorBoundsInRoot = anchorBounds, context = context,
                            onPlaySingleSongOnly = songActions::playSingleSongOnly, onPlayNext = songActions::playNext,
                            onPlayLater = songActions::playLater, showQueueActions = true, onToggleStar = songActions::toggleStar,
                            onDownload = if (canDownloadSongs && !song.serverId.isLocalFolderId) {
                                { target ->
                                    val outcome = resolveSongDownloadActionOutcome(false, isDownloaded = false, canDownload = true)
                                    if (outcome == SongDownloadActionOutcome.START_DOWNLOAD) songActions.downloadSong(target)
                                    outcome.showNotice(toastController, context)
                                }
                            } else null,
                            onAddToPlaylist = { playlistActions.add(listOf(it)) }, onGoToAlbum = songActions::goToAlbum,
                            onGoToArtists = songActions::goToArtists, onShowMediaInfo = songActions::showMediaInfo,
                            onRateSong = songActions.rateSongCallbackFor(song),
                        )
                    }

                    val swipeRowKey = if (isPluginMode) {
                        "library_plugin_song_${song.serverId.value}_${index}_${song.id}"
                    } else {
                        "library_song_${song.serverId.value}_${index}_${song.id}"
                    }
                    TrackSwipeActionRow(
                        itemKey = swipeRowKey,
                        song = song,
                        onPlayNext = { songActions.playNext(song) },
                        onPlayLater = { songActions.playLater(song) },
                        onToggleFavorite = { songActions.toggleStar(song) },
                        onAddToPlaylist = { playlistActions.add(listOf(song)) },
                        modifier = Modifier.padding(end = indexBarReserve),
                    ) {
                        val rowInteraction = remember { MutableInteractionSource() }
                        val rowIndication = amTrackRowPressIndication(tint = colors.labelPrimary, alpha = 0.11f)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("library_song_row_${song.id}")
                                .padding(start = rowStartPadding, end = rowEndPadding),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(AmShapes.ArtworkCard)
                                    .clickable(
                                        interactionSource = rowInteraction,
                                        indication = rowIndication,
                                        onClick = {
                                            haptics.tick()
                                            launchPlaybackWindow(
                                                targetIndex = index,
                                                targetSong = song,
                                                shuffle = false,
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
                                        text = subtitle,
                                        style = AmTheme.typography.caption1,
                                        color = colors.labelSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (isCurrent) {
                                    AmNowPlayingEqualizerBars(isPlaying = isPlaying)
                                } else if (song.durationMs > 0L) {
                                    Text(
                                        text = formatPlayerTime(song.durationMs),
                                        style = AmTheme.typography.caption1.tabularNumbers,
                                        color = colors.labelTertiary,
                                    )
                                }
                            }
                            val moreActionsLabel = stringResource(R.string.bm_more_actions)
                            AmTrackMoreButton(
                                tint = colors.labelSecondary,
                                onOpenMenu = { anchorY, anchorBounds ->
                                    haptics.tick()
                                    openSongMenu(anchorY, anchorBounds)
                                },
                                testTag = "library_song_more_${song.id}",
                                contentDescription = moreActionsLabel,
                                onClickLabel = moreActionsLabel,
                            )
                        }
                    }
                    if (index < loadedCount - 1) {
                        AmHairlineDivider(
                            startIndent = rowStartPadding + 54.dp,
                            endIndent = totalEndPadding,
                        )
                    }
                }
                if ((!isPluginMode && pagedSongs?.loadState?.append is LoadState.Loading) ||
                    (isPluginMode && isRefreshing && loadedCount > 0)
                ) {
                    item(key = "library_songs_append_loading") {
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

        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .albumZoomSourceTopChrome(songsTopChromeKey),
        ) {
            AmTopProgressiveScrim(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .height(topChromeClearance + AmTopChromeMetrics.ProgressiveScrimOverhang),
                baseColor = colors.bgCanvas,
                alphaProvider = if (isRootTab) {
                    { topBarScrimAlphaState.value }
                } else {
                    { 1f }
                },
                backdrop = topBarBackdrop,
                enableProgressiveBlur = topBarBackdropEnabled,
                canSampleBackdrop = { topBarBackdropEnabled },
            )

            if (!isRootTab || hasTrailingSortAction) {
                DetailCornerTopBar(modifier = Modifier.align(Alignment.TopCenter), topOffset = topBarTopOffset) {
                    if (!isRootTab) {
                        DetailCornerBackButton(
                            onClick = onBack,
                            spec = cornerGlassSpec,
                            iconTint = colors.labelPrimary,
                            backdrop = topBarBackdrop,
                            canSampleBackdrop = { topBarBackdropEnabled },
                            testTag = "library_songs_back",
                            modifier = Modifier.align(Alignment.CenterStart),
                        )
                        val songsInlineTitle = stringResource(R.string.bm_library_songs_title)
                        Text(
                            text = songsInlineTitle,
                            style = AmTheme.typography.navInlineTitle,
                            color = colors.labelPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .align(Alignment.Center)
                                .mochiCardExpandSharedTarget(
                                    slot = MochiCardExpandSharedSlot.TITLE,
                                    isInlineTopBarTitle = true,
                                )
                                .graphicsLayer {
                                    alpha = (1f - collapseState.largeTitleAlpha()).coerceIn(0f, 1f)
                                },
                        )
                    }
                    if (hasTrailingSortAction) {
                        val topBarSortLabel = stringResource(selectedSortOrder.compactLabelRes())
                        DetailCornerMenuPillButton(
                            spec = cornerGlassSpec,
                            backdrop = topBarBackdrop,
                            anchorId = LIBRARY_SONGS_SORT_ANCHOR_ID,
                            contentDescription = stringResource(R.string.bm_library_sort_a11y, topBarSortLabel),
                            testTag = "library_songs_sort_button",
                            onOpenMenu = openSortMenu,
                            canSampleBackdrop = { topBarBackdropEnabled },
                            modifier = Modifier
                                .align(Alignment.CenterEnd)
                                .onSizeChanged { size ->
                                    if (isRootTab && size.width != trailingSortWidthPx) {
                                        trailingSortWidthPx = size.width
                                    }
                                },
                        ) {
                            Text(
                                text = stringResource(R.string.bm_library_sort_pill, topBarSortLabel),
                                style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.brandPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
        if (showAlphabetIndexBar) {
            MochiIndexBar(
                labels = LibrarySongsIndexLabels,
                onSelect = { labelIndex ->
                    val letter = LibrarySongsIndexLabels.getOrNull(labelIndex) ?: return@MochiIndexBar
                    jumpToInitial(letter)
                },
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(top = topChromeClearance + 8.dp, bottom = bottomClearance + 8.dp)
                    .testTag("az_index_bar"),
            )
        }
    }
    }
}

@Composable
private fun LibrarySongPlaceholderRow(
    surfaceColor: Color,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(60.dp)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(AmHardwareShapes.ListThumb)
                .background(surfaceColor),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(0.56f)
                    .height(14.dp)
                    .clip(AmHardwareShapes.Badge)
                    .background(surfaceColor),
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth(0.36f)
                    .height(11.dp)
                    .clip(AmHardwareShapes.Badge)
                    .background(surfaceColor.copy(alpha = 0.72f)),
            )
        }
    }
}

@Composable
private fun LibrarySongsActionButton(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    enabled: Boolean,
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
            disabledContainer = colors.surfaceElevated.copy(alpha = 0.65f),
            disabledContent = colors.labelTertiary,
        )
    }
    val contentColor = if (enabled) colors.brandPrimary else colors.labelTertiary
    WeiloMochiButton(
        onClick = onClick,
        modifier = modifier.testTag(testTag),
        enabled = enabled,
        style = MochiButtonStyle.Tonal,
        minHeight = 44.dp,
        contentPadding = PaddingValues(horizontal = 16.dp),
        colors = buttonColors,
    ) {
        Image(
            painter = rememberVectorPainter(icon),
            contentDescription = null,
            colorFilter = ColorFilter.tint(contentColor),
            modifier = Modifier.size(16.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = label,
            style = AmTheme.typography.headline,
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
