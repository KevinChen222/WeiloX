package com.amplayer.navidrome.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.contextmenu.AmContextMenuAction
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.core.contextmenu.amContextMenuAnchorTrigger
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.AmNowPlayingEqualizerBars
import com.amplayer.navidrome.core.designsystem.components.AmPillButton
import com.amplayer.navidrome.core.designsystem.components.AmTopChromeMetrics
import com.amplayer.navidrome.core.designsystem.components.AmTopProgressiveScrim
import com.amplayer.navidrome.core.designsystem.components.LocalAmBottomChromePadding
import com.amplayer.navidrome.core.designsystem.components.LocalAmBrowseBackdropAllowed
import com.amplayer.navidrome.core.designsystem.components.rememberAmHaptics
import com.amplayer.navidrome.core.designsystem.components.rememberLargeTitleCollapseState
import com.amplayer.navidrome.core.designsystem.cover.AmCoverArtwork
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.motion.amElasticPullStretch
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.liquidglass.components.liquidGlassSurface
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.LibrarySongSortOrder
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.ui.navigation.BindDockScrollMinimization
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.ui.player.formatPlayerTime
import com.amplayer.navidrome.ui.playlists.LocalPlaylistActions
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList

private const val LIBRARY_SONGS_SORT_ACTION_PREFIX = "library_songs_sort_"
private const val LIBRARY_SONGS_ACTION_REFRESH = "library_songs_refresh"
private const val LIBRARY_SONGS_SORT_ANCHOR_ID = "library_songs_sort_menu"

internal fun buildLibrarySongsSortMenuActions(
    selectedSortOrder: LibrarySongSortOrder,
    activeTint: Color,
    canRefreshOnline: Boolean,
): ImmutableList<AmContextMenuAction> = buildList {
    LibrarySongSortOrder.entries.forEach { order ->
        val isSelected = order == selectedSortOrder
        add(
            AmContextMenuAction(
                id = "$LIBRARY_SONGS_SORT_ACTION_PREFIX${order.name}",
                label = order.label,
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
                label = "刷新在线曲库单曲",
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
    pagedSongs: LazyPagingItems<Song>,
    totalSongCount: Int,
    selectedSortOrder: LibrarySongSortOrder,
    isRefreshing: Boolean,
    currentPlayingSongId: String?,
    isPlaying: Boolean,
    onBack: () -> Unit,
    onSelectSortOrder: (LibrarySongSortOrder) -> Unit,
    onRefreshSongs: () -> Unit,
    onPlaySongsAtIndex: (songs: List<Song>, startIndex: Int, shuffle: Boolean) -> Unit,
    onPlaySingleSongOnly: (Song) -> Unit,
    onPlayNextSong: (Song) -> Unit,
    onPlayLaterSong: (Song) -> Unit,
    onToggleStarSong: (Song) -> Unit,
    onGoToAlbum: (ServerId, String) -> Unit,
    onGoToArtists: (ServerId, ImmutableList<ArtistRef>) -> Unit,
    onShowMediaInfo: (Song) -> Unit,
    onScrollMinimizedChanged: (Boolean) -> Unit = {},
    handleSystemBack: Boolean = true,
    listState: LazyListState = rememberLazyListState(),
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
    val browseBackdropAllowed = LocalAmBrowseBackdropAllowed.current

    BindDockScrollMinimization(
        listState = listState,
        onScrollMinimizedChanged = onScrollMinimizedChanged,
        allowUpwardExpand = true,
    )

    val collapseState = rememberLargeTitleCollapseState(listState)
    val topBarBackdrop = rememberLiquidBackdrop()
    val pinnedTopBarSamplingEnabled = !isNavTransitioning && browseBackdropAllowed()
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

    val canRefreshOnline = activeServer != null && !activeServer.isLocalFolder
    val loadedCount = pagedSongs.itemCount
    val displaySongCount = maxOf(totalSongCount, loadedCount)
    val isInitialPagingLoad = loadedCount == 0 && pagedSongs.loadState.refresh is LoadState.Loading
    val showLoadingIndicator = isRefreshing || isInitialPagingLoad

    fun launchPlaybackWindow(targetIndex: Int, targetSong: Song?, shuffle: Boolean) {
        val loadedItems = pagedSongs.itemSnapshotList.items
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
    val topChromeClearance = statusBarTop + AmTopChromeMetrics.TopOffset + AmTopChromeMetrics.ControlRowHeight
    val contentPadding = PaddingValues(
        start = 20.dp,
        end = 20.dp,
        top = topChromeClearance + 10.dp,
        bottom = bottomClearance + 16.dp,
    )

    Box(
        modifier = modifier
            .fillMaxSize()
            .testTag("library_subpage_all_songs")
            .background(colors.bgCanvas)
            .nestedScroll(collapseState.overscrollConnection),
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .liquidGlassSource(topBarBackdrop, enabled = pinnedTopBarSamplingEnabled)
                .background(colors.bgCanvas)
                .amElasticPullStretch(collapseState.pullOverscrollPx)
                .testTag("library_songs_list"),
            contentPadding = contentPadding,
        ) {
            item(key = "library_songs_header") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = "单曲",
                        style = AmTheme.typography.largeTitle,
                        color = colors.labelPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.graphicsLayer {
                            alpha = collapseState.largeTitleAlpha().coerceIn(0f, 1f)
                        },
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "$displaySongCount 首单曲 · ${selectedSortOrder.compactLabel}",
                            style = AmTheme.typography.subhead.tabularNumbers,
                            color = colors.labelSecondary,
                            modifier = Modifier.testTag("library_songs_summary"),
                        )
                        if (showLoadingIndicator) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = colors.brandPrimary,
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        LibrarySongsActionButton(
                            label = "播放全部",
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
                            label = "随机播放",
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
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 44.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (showLoadingIndicator) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(22.dp),
                                strokeWidth = 2.dp,
                                color = colors.brandPrimary,
                            )
                            Text(
                                text = "正在加载曲库单曲…",
                                style = AmTheme.typography.subhead,
                                color = colors.labelSecondary,
                            )
                        } else {
                            Text(
                                text = if (canRefreshOnline) "暂无已索引单曲" else "当前资料库暂无单曲",
                                style = AmTheme.typography.headline,
                                color = colors.labelPrimary,
                            )
                            if (canRefreshOnline) {
                                Text(
                                    text = "点击下方按钮从服务器同步全部单曲到本地索引。",
                                    style = AmTheme.typography.subhead,
                                    color = colors.labelSecondary,
                                )
                                AmPillButton(
                                    text = "刷新单曲",
                                    onClick = onRefreshSongs,
                                    modifier = Modifier.testTag("library_songs_empty_refresh"),
                                )
                            }
                        }
                    }
                }
            } else {
                items(
                    count = loadedCount,
                    key = { index ->
                        if (index in 0 until pagedSongs.itemCount) {
                            pagedSongs.peek(index)?.let { "${it.serverId.value}_${it.id}" }
                                ?: "song_placeholder_$index"
                        } else {
                            "song_oob_$index"
                        }
                    },
                    contentType = { "library_song_row" },
                ) { index ->
                    val song = pagedSongs.safeGet(index) ?: return@items
                    val isCurrent = song.id == currentPlayingSongId
                    val subtitle = remember(song.displayArtist, song.albumTitle) {
                        val album = song.albumTitle?.takeIf { it.isNotBlank() }
                        if (album != null) "${song.displayArtist} · $album" else song.displayArtist
                    }
                    val openSongMenu: (Float, Rect?) -> Unit = { anchorY, anchorBounds ->
                        contextMenu?.showSongMenu(
                            song = song,
                            anchorYFraction = anchorY,
                            anchorBoundsInRoot = anchorBounds,
                            context = context,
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
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("library_song_row_${song.id}")
                            .amContextMenuAnchorTrigger(
                                onTap = {
                                    haptics.tick()
                                    launchPlaybackWindow(
                                        targetIndex = index,
                                        targetSong = song,
                                        shuffle = false,
                                    )
                                },
                                onOpenMenu = { anchorY, anchorBounds -> openSongMenu(anchorY, anchorBounds) },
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
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .testTag("library_song_more_${song.id}")
                                .amContextMenuAnchorTrigger(
                                    onTap = null,
                                    isInScrollableContainer = true,
                                    bloomShape = CircleShape,
                                    onOpenMenuLabel = "更多操作",
                                    onOpenMenu = { anchorY, anchorBounds ->
                                        haptics.tick()
                                        openSongMenu(anchorY, anchorBounds)
                                    },
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Image(
                                painter = rememberVectorPainter(AmIcons.MoreHorizontal),
                                contentDescription = "更多操作",
                                colorFilter = ColorFilter.tint(colors.labelSecondary),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    if (index < loadedCount - 1) {
                        AmHairlineDivider(startIndent = 54.dp)
                    }
                }
                if (pagedSongs.loadState.append is LoadState.Loading) {
                    item(key = "library_songs_append_loading") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 16.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                                color = colors.brandPrimary,
                            )
                        }
                    }
                }
            }
        }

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
                testTag = "library_songs_back",
                modifier = Modifier.align(Alignment.CenterStart),
            )
            Text(
                text = "单曲",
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
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .height(36.dp)
                    .testTag("library_songs_sort_button")
                    .liquidGlassSurface(
                        shape = AmShapes.Pill,
                        backdrop = topBarBackdrop,
                        canSampleBackdrop = { pinnedTopBarSamplingEnabled },
                    )
                    .amContextMenuAnchorTrigger(
                        onTap = null,
                        isInScrollableContainer = false,
                        bloomShape = AmShapes.Pill,
                        anchorId = LIBRARY_SONGS_SORT_ANCHOR_ID,
                        onOpenMenuLabel = "排序：${selectedSortOrder.compactLabel}",
                        onOpenMenu = openSortMenu,
                    )
                    .padding(horizontal = 13.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "排序 · ${selectedSortOrder.compactLabel}",
                    style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.brandPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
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
    val contentColor = if (enabled) colors.brandPrimary else colors.labelTertiary
    Row(
        modifier = modifier
            .height(44.dp)
            .testTag(testTag)
            .clip(AmShapes.Pill)
            .background(colors.surfaceElevated, AmShapes.Pill)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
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
