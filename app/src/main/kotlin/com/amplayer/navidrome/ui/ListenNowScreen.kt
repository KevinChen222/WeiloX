package com.amplayer.navidrome.ui

import android.os.SystemClock
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.paging.compose.LazyPagingItems
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.compose.rememberAsyncImagePainter
import coil3.memory.MemoryCache
import java.io.File
import com.amplayer.navidrome.core.designsystem.components.AmLargeTitleCollapseState
import com.amplayer.navidrome.core.designsystem.components.AmLargeTitleHeader
import com.amplayer.navidrome.core.designsystem.components.AmPinnedGlassTopBar
import com.amplayer.navidrome.core.designsystem.components.AmTabDestination
import com.amplayer.navidrome.core.designsystem.components.LocalAmBottomChromePadding
import com.amplayer.navidrome.core.designsystem.components.LocalAmBrowseBackdropAllowed
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.core.contextmenu.amContextMenuAnchorTrigger
import com.amplayer.navidrome.core.designsystem.components.rememberLargeTitleCollapseState
import com.amplayer.navidrome.core.designsystem.cover.AmCoverArtwork
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.cover.toCoilImageRequest
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidglass.optics.rememberQuantizedBlurEffectPool
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerRouteRuntimeState
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.ui.navigation.AlbumTileBoundsRef
import com.amplayer.navidrome.ui.navigation.AlbumZoomAnchor
import com.amplayer.navidrome.ui.navigation.AlbumZoomEditorialOverlay
import com.amplayer.navidrome.ui.navigation.AlbumZoomTopChromeKey
import com.amplayer.navidrome.ui.navigation.AppShellNavigationState
import com.amplayer.navidrome.ui.navigation.BindDockScrollMinimization
import com.amplayer.navidrome.ui.navigation.HERO_BOTTOM_BLUR_MASK_ONSET_LOCAL_FRACTION
import com.amplayer.navidrome.ui.navigation.HERO_EDITORIAL_BLUR_RADIUS_DP
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomController
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomTopChromeKey
import com.amplayer.navidrome.ui.navigation.RootTabReselectOutcome
import com.amplayer.navidrome.ui.navigation.albumZoomSourceArtwork
import com.amplayer.navidrome.ui.navigation.albumZoomSourceTopChrome
import com.amplayer.navidrome.ui.navigation.computeHeroBottomBlurStripLayout
import com.amplayer.navidrome.ui.navigation.resolvePreferredMemoryCacheKey
import com.amplayer.navidrome.ui.navigation.resolveRootTabReselectOutcome
import com.amplayer.navidrome.ui.navigation.smoothScrollToTop
import com.amplayer.navidrome.ui.playlists.LocalPlaylistActions
import com.kyant.capsule.ContinuousRoundedRectangle
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/**
 * Hoisted scroll states for the Home ("主页") screen so returning from Album Detail preserves both
 * vertical position and every horizontal carousel's scroll offset ("为你精选" + all sections).
 */
@Stable
class ListenNowScrollStates(
    val vertical: LazyListState,
    val hero: LazyListState,
    val newest: LazyListState,
    val recent: LazyListState,
    val recentHistory: LazyListState,
    val frequent: LazyListState,
    val starred: LazyListState,
    val random: LazyListState,
)

@Composable
fun rememberListenNowScrollStates(): ListenNowScrollStates {
    val vertical = rememberLazyListState()
    val hero = rememberLazyListState()
    val newest = rememberLazyListState()
    val recent = rememberLazyListState()
    val recentHistory = rememberLazyListState()
    val frequent = rememberLazyListState()
    val starred = rememberLazyListState()
    val random = rememberLazyListState()
    return remember(vertical, hero, newest, recent, recentHistory, frequent, starred, random) {
        ListenNowScrollStates(
            vertical = vertical,
            hero = hero,
            newest = newest,
            recent = recent,
            recentHistory = recentHistory,
            frequent = frequent,
            starred = starred,
            random = random,
        )
    }
}

/**
 * Pure, distraction-free iOS 26 Apple Music Home ("主页") screen:
 * - Zero technical debug chips or redundant refresh buttons.
 * - Large Title + top-right circular user avatar opening [SettingsCenterScreen].
 * - Free-scrolling Hero Carousel + Recently Added / Recently Played / Frequent / Starred / Random carousels.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ListenNowScreen(
    activeServer: ServerConfig,
    listenNow: ListenNowSectionsState,
    pagedAlbums: LazyPagingItems<Album>,
    recentHistory: ImmutableList<Song>,
    onScrollMinimizedChanged: (Boolean) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenAlbum: (Album) -> Unit,
    onOpenAlbumWithAnchor: ((Album, AlbumZoomAnchor) -> Unit)? = null,
    onPlayAlbumQuick: (Album, AlbumQuickPlayMode) -> Unit,
    onPlaySong: (Song) -> Unit,
    onPlayNextSong: (Song) -> Unit,
    onPlayLaterSong: (Song) -> Unit,
    onToggleStarSong: (Song) -> Unit,
    onGoToArtists: (ServerId, ImmutableList<ArtistRef>) -> Unit,
    onShowMediaInfo: (Song) -> Unit,
    offlineMode: Boolean = false,
    onOpenDownloads: (() -> Unit)? = null,
    isRefreshing: Boolean = false,
    onRefresh: () -> Unit = {},
    scrollStates: ListenNowScrollStates = rememberListenNowScrollStates(),
    listState: LazyListState = scrollStates.vertical,
    modifier: Modifier = Modifier,
    servers: ImmutableList<ServerConfig> = persistentListOf(),
    routeRuntimeStates: Map<ServerId, ServerRouteRuntimeState> = emptyMap(),
    onSelectServer: (ServerId) -> Unit = {},
    onAddLocalFolder: (String) -> Unit = {},
    onOpenServerManager: () -> Unit = {},
    reselectEvents: Flow<AmTabDestination>? = null,
) {
    val colors = AmTheme.colors
    val bottomClearance = LocalAmBottomChromePadding.current
    val contextMenu = LocalAmContextMenuState.current
    val playlistActions = LocalPlaylistActions.current
    val openAlbumMenu: (Album, Float, Rect) -> Unit = remember(
        contextMenu,
        onPlayAlbumQuick,
        onOpenAlbum,
        playlistActions,
        onGoToArtists,
    ) {
        { album, anchorY, anchorBounds ->
            contextMenu?.showAlbumMenu(
                album = album,
                anchorYFraction = anchorY,
                anchorBoundsInRoot = anchorBounds,
                onPlayNext = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_NEXT) },
                onPlayLater = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_LATER) },
                onOpenDetail = onOpenAlbum,
                onAddToPlaylist = playlistActions::addAlbum,
                onGoToArtists = onGoToArtists,
            )
        }
    }
    val openSongMenu: (Song, Float, Rect) -> Unit = remember(
        contextMenu,
        onPlayNextSong,
        onPlayLaterSong,
        onToggleStarSong,
        playlistActions,
        onGoToArtists,
        onShowMediaInfo,
    ) {
        { song, anchorY, anchorBounds ->
            contextMenu?.showSongMenu(
                song = song,
                anchorYFraction = anchorY,
                anchorBoundsInRoot = anchorBounds,
                onPlayNext = onPlayNextSong,
                onPlayLater = onPlayLaterSong,
                showQueueActions = true,
                onToggleStar = onToggleStarSong,
                onAddToPlaylist = { playlistActions.add(listOf(it)) },
                onGoToArtists = onGoToArtists,
                onShowMediaInfo = onShowMediaInfo,
            )
        }
    }
    val collapseState = rememberLargeTitleCollapseState(listState)
    val pullRefreshState = rememberPullToRefreshState()
    val scrollToTopActiveRef = remember { BooleanArray(1) }
    val latestIsRefreshing by rememberUpdatedState(isRefreshing)
    val latestOnRefresh by rememberUpdatedState(onRefresh)
    val latestOnScrollMinimizedChanged by rememberUpdatedState(onScrollMinimizedChanged)
    val viewportHeightFallbackPx = with(LocalDensity.current) { 800.dp.toPx() }

    BindDockScrollMinimization(
        listState = listState,
        onScrollMinimizedChanged = onScrollMinimizedChanged,
        suppressMinimizationProvider = { scrollToTopActiveRef[0] },
    )

    LaunchedEffect(reselectEvents, listState, viewportHeightFallbackPx) {
        if (reselectEvents == null) return@LaunchedEffect
        var scrollToTopJob: Job? = null
        var lastRefreshTriggerMs = Long.MIN_VALUE
        reselectEvents.collect { tab ->
            if (tab != AmTabDestination.LISTEN_NOW) return@collect
            val nowMs = SystemClock.uptimeMillis()
            val isOnCooldown = lastRefreshTriggerMs != Long.MIN_VALUE &&
                (nowMs - lastRefreshTriggerMs) in 0L..AppShellNavigationState.HOME_RESELECT_REFRESH_COOLDOWN_MS
            when (
                resolveRootTabReselectOutcome(
                    tab = tab,
                    firstVisibleItemIndex = listState.firstVisibleItemIndex,
                    firstVisibleItemScrollOffset = listState.firstVisibleItemScrollOffset,
                    isScrollToTopInProgress = scrollToTopActiveRef[0],
                    isHomeRefreshing = latestIsRefreshing,
                    isRefreshOnCooldown = isOnCooldown,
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
                RootTabReselectOutcome.REFRESH_HOME -> {
                    lastRefreshTriggerMs = nowMs
                    latestOnRefresh()
                }
                RootTabReselectOutcome.NO_OP -> Unit
            }
        }
    }

    val pagedSnapshot = remember(pagedAlbums.itemSnapshotList) {
        pagedAlbums.itemSnapshotList.items
            .take(12)
            .toImmutableList()
    }
    val effectiveNewest = if (listenNow.newestAlbums.isNotEmpty()) listenNow.newestAlbums else pagedSnapshot
    val effectiveHero = remember(listenNow.heroAlbums, effectiveNewest) {
        if (listenNow.heroAlbums.isNotEmpty()) {
            listenNow.heroAlbums
        } else {
            effectiveNewest.take(6).toImmutableList()
        }
    }

    val browseBackdropAllowed = LocalAmBrowseBackdropAllowed.current
    val homeTopChromeKey = remember { AlbumZoomTopChromeKey() }

    CompositionLocalProvider(LocalAlbumZoomTopChromeKey provides homeTopChromeKey) {
    Box(modifier = modifier.fillMaxSize()) {
    PullToRefreshBox(
        isRefreshing = isRefreshing,
        onRefresh = onRefresh,
        state = pullRefreshState,
        indicator = {
            PullToRefreshDefaults.Indicator(
                state = pullRefreshState,
                isRefreshing = isRefreshing,
                containerColor = colors.surfaceElevated,
                color = colors.brandPrimary,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 48.dp),
            )
        },
        modifier = Modifier
            .fillMaxSize()
            .background(colors.bgCanvas),
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .background(colors.bgCanvas)
                .testTag("m0_home_list"),
            contentPadding = PaddingValues(bottom = bottomClearance + 20.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            item(key = "large_header", contentType = "large_header") {
                AmLargeTitleHeader(
                    title = "主页",
                    collapseState = collapseState,
                )
            }

            if (offlineMode) {
                item(key = "home_offline_banner", contentType = "offline_banner") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp)
                            .testTag("home_offline_banner")
                            .clip(AmShapes.Pill)
                            .background(colors.brandContainer, AmShapes.Pill)
                            .clickable(enabled = onOpenDownloads != null) { onOpenDownloads?.invoke() }
                            .padding(horizontal = 18.dp, vertical = 9.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "纯离线模式已开启 · 仅播放本地已缓存曲目",
                            style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.brandPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "管理 ›",
                            style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.Bold),
                            color = colors.brandPrimary,
                        )
                    }
                }
            }

            if (effectiveHero.isNotEmpty()) {
                item(key = "hero_carousel", contentType = "hero_carousel") {
                    val heroDensity = LocalDensity.current
                    val heroBlurPool = rememberQuantizedBlurEffectPool(maxEntries = 4, stepPx = 2f)
                    val heroBottomBlurEffect = remember(heroBlurPool, heroDensity) {
                        heroBlurPool.getOrNullForRadiusPx(
                            with(heroDensity) { HERO_EDITORIAL_BLUR_RADIUS_DP.toPx() },
                        )
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            text = "为你精选",
                            style = AmTheme.typography.title2,
                            color = colors.labelPrimary,
                            modifier = Modifier.padding(horizontal = 20.dp),
                        )
                        LazyRow(
                            state = scrollStates.hero,
                            contentPadding = PaddingValues(horizontal = 20.dp),
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                            modifier = Modifier.testTag("listen_now_hero_carousel"),
                        ) {
                            items(
                                items = effectiveHero,
                                key = { "hero_${it.id}" },
                                contentType = { "hero_card" },
                            ) { album ->
                                val sourceKey = "listen_now_hero_${album.id}"
                                val boundsRef = remember(sourceKey) { AlbumTileBoundsRef() }
                                val editorialOverlay = remember(
                                    album.primaryGenre,
                                    album.title,
                                    album.displayArtist,
                                    album.year,
                                ) {
                                    AlbumZoomEditorialOverlay(
                                        genreLabel = album.primaryGenre?.uppercase() ?: "FEATURED",
                                        title = album.title,
                                        subtitle = buildString {
                                            append(album.displayArtist)
                                            album.year?.let { append(" · $it") }
                                        },
                                    )
                                }
                                HeroAlbumCard(
                                    album = album,
                                    editorialOverlay = editorialOverlay,
                                    bottomBlurEffect = heroBottomBlurEffect,
                                    sourceKey = sourceKey,
                                    boundsRef = boundsRef,
                                    onClick = {
                                        val anchor = boundsRef.toAnchor(
                                            sourceKey = sourceKey,
                                            cornerRadiusDp = 16f,
                                            editorialOverlay = editorialOverlay,
                                        )
                                        if (onOpenAlbumWithAnchor != null && anchor != null) {
                                            onOpenAlbumWithAnchor(album, anchor)
                                        } else {
                                            onOpenAlbum(album)
                                        }
                                    },
                                    onPlayClick = { onPlayAlbumQuick(album, AlbumQuickPlayMode.PLAY_NOW) },
                                    onLongPress = { anchorY, anchorBounds -> openAlbumMenu(album, anchorY, anchorBounds) },
                                )
                            }
                        }
                    }
                }
            }

            if (effectiveNewest.isNotEmpty()) {
                item(key = "section_newest", contentType = "album_carousel") {
                    AlbumHorizontalCarousel(
                        title = "最近添加",
                        albums = effectiveNewest,
                        testTagPrefix = "album_card_",
                        rowState = scrollStates.newest,
                        onOpenAlbum = onOpenAlbum,
                        onOpenAlbumWithAnchor = onOpenAlbumWithAnchor,
                        onAlbumLongPress = openAlbumMenu,
                    )
                }
            }

            if (listenNow.recentAlbums.isNotEmpty()) {
                item(key = "section_recent", contentType = "album_carousel") {
                    AlbumHorizontalCarousel(
                        title = "最近播放",
                        albums = listenNow.recentAlbums,
                        testTagPrefix = "recent_album_",
                        rowState = scrollStates.recent,
                        onOpenAlbum = onOpenAlbum,
                        onOpenAlbumWithAnchor = onOpenAlbumWithAnchor,
                        onAlbumLongPress = openAlbumMenu,
                    )
                }
            } else if (recentHistory.isNotEmpty()) {
                item(key = "section_recent_history", contentType = "recent_songs_carousel") {
                    RecentSongsCarousel(
                        songs = recentHistory,
                        rowState = scrollStates.recentHistory,
                        onPlaySong = onPlaySong,
                        onSongLongPress = openSongMenu,
                    )
                }
            }

            if (listenNow.frequentAlbums.isNotEmpty()) {
                item(key = "section_frequent", contentType = "album_carousel") {
                    AlbumHorizontalCarousel(
                        title = "常听精选",
                        albums = listenNow.frequentAlbums,
                        testTagPrefix = "frequent_album_",
                        rowState = scrollStates.frequent,
                        onOpenAlbum = onOpenAlbum,
                        onOpenAlbumWithAnchor = onOpenAlbumWithAnchor,
                        onAlbumLongPress = openAlbumMenu,
                    )
                }
            }

            if (listenNow.starredAlbums.isNotEmpty()) {
                item(key = "section_starred", contentType = "album_carousel") {
                    AlbumHorizontalCarousel(
                        title = "红心挚爱",
                        albums = listenNow.starredAlbums,
                        testTagPrefix = "starred_album_",
                        rowState = scrollStates.starred,
                        onOpenAlbum = onOpenAlbum,
                        onOpenAlbumWithAnchor = onOpenAlbumWithAnchor,
                        onAlbumLongPress = openAlbumMenu,
                    )
                }
            }

            if (listenNow.randomAlbums.isNotEmpty()) {
                item(key = "section_random", contentType = "album_carousel") {
                    AlbumHorizontalCarousel(
                        title = "随机漫游",
                        albums = listenNow.randomAlbums,
                        testTagPrefix = "random_album_",
                        rowState = scrollStates.random,
                        onOpenAlbum = onOpenAlbum,
                        onOpenAlbumWithAnchor = onOpenAlbumWithAnchor,
                        onAlbumLongPress = openAlbumMenu,
                    )
                }
            }
        }

        ListenNowPinnedTopBar(
            collapseState = collapseState,
            canSampleBackdrop = { browseBackdropAllowed() },
            modifier = Modifier
                .align(Alignment.TopCenter)
                .albumZoomSourceTopChrome(homeTopChromeKey),
        )
    }
    }
    }
}

/**
 * Isolated wrapper so reading [AmLargeTitleCollapseState.isPinned] at the 38.dp scroll crossing
 * only recomposes the pinned top bar and never recomposes [ListenNowScreen] or its [LazyColumn].
 */
@Composable
private fun ListenNowPinnedTopBar(
    collapseState: AmLargeTitleCollapseState,
    canSampleBackdrop: () -> Boolean,
    modifier: Modifier = Modifier,
) {
    AmPinnedGlassTopBar(
        title = "主页",
        visible = collapseState.isPinned,
        modifier = modifier,
        backdrop = null,
        canSampleBackdrop = canSampleBackdrop,
        useProgressiveScrim = true,
        showCollapsedTitle = false,
    )
}

internal val LocalCustomAvatarPath = compositionLocalOf<String?> { null }

@Composable
internal fun UserAvatarButton(
    initial: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isCompact: Boolean = false,
) {
    val colors = AmTheme.colors
    val path = LocalCustomAvatarPath.current
    val avatar = remember(path) { path?.takeIf { it.isNotBlank() }?.let(::File) }
    var loaded by remember(avatar) { mutableStateOf(false) }
    val buttonSize = if (isCompact) 30.dp else 36.dp
    Box(
        modifier = modifier
            .size(buttonSize)
            .testTag("open_settings_avatar")
            .semantics { contentDescription = "打开设置中心" }
            .clip(CircleShape)
            .background(
                Brush.linearGradient(
                    colors = listOf(colors.brandPrimary, Color(0xFFFF6A7D)),
                ),
                CircleShape,
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (!loaded) {
            Text(
                text = initial,
                fontSize = if (isCompact) 13.sp else 15.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
            )
        }
        if (avatar != null) {
            AsyncImage(
                model = avatar,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize(),
                onSuccess = { loaded = true },
                onError = { loaded = false },
            )
        }
    }
}

private val HeroCardShape = ContinuousRoundedRectangle(16.dp)

/**
 * Strip-local `BlendMode.DstIn` feather mask for [HeroAlbumCardBottomBlurBackdrop].
 * Inside the bottom 54% strip (`y ∈ [0.46H, 1.00H]`), keeps `alpha = 0f` across the top `22%`
 * (`~38dp >= 3.8×10dp` blur radius) so `Shader.TileMode.CLAMP` never produces a horizontal seam,
 * then feathers smoothly into full blur behind the bottom ~1/4 editorial metadata row.
 */
internal val HeroEditorialBottomBlurMaskBrush = Brush.verticalGradient(
    0.00f to Color.Transparent,
    HERO_BOTTOM_BLUR_MASK_ONSET_LOCAL_FRACTION to Color.Transparent,
    0.37f to Color.Black.copy(alpha = 0.36f),
    0.52f to Color.Black.copy(alpha = 0.80f),
    0.70f to Color.Black,
    1.00f to Color.Black,
)

private val HeroEditorialScrimBrushWithBlur = Brush.verticalGradient(
    0.0f to Color.Transparent,
    0.45f to Color.Black.copy(alpha = 0.34f),
    1.0f to Color.Black.copy(alpha = 0.68f),
)
private val HeroEditorialScrimBrushNoBlur = Brush.verticalGradient(
    0.0f to Color.Transparent,
    0.22f to Color.Black.copy(alpha = 0.22f),
    0.58f to Color.Black.copy(alpha = 0.60f),
    1.0f to Color.Black.copy(alpha = 0.86f),
)

/**
 * Shared pixel-identical bottom editorial Gaussian blur strip used by both resting [HeroAlbumCard]
 * and `AlbumZoomTransitionHost` Sub-layer C3 so open Frame-0 and close landing handoff exhibit
 * zero pixel delta, zero horizontal clamp seam, and hardware-cached 120Hz scrolling.
 */
@Composable
internal fun HeroAlbumCardBottomBlurBackdrop(
    painter: Painter,
    blurEffect: RenderEffect?,
    modifier: Modifier = Modifier,
) {
    if (blurEffect == null) return
    BoxWithConstraints(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.BottomCenter,
    ) {
        val fullWidthPx = constraints.maxWidth.coerceAtLeast(1)
        val fullHeightPx = constraints.maxHeight.coerceAtLeast(1)
        val stripLayout = computeHeroBottomBlurStripLayout(fullHeightPx = fullHeightPx)
        val density = LocalDensity.current
        val stripWidthDp = with(density) { fullWidthPx.toDp() }
        val stripHeightDp = with(density) { stripLayout.stripHeightPx.toDp() }

        Box(
            modifier = Modifier
                .size(width = stripWidthDp, height = stripHeightDp)
                .graphicsLayer {
                    compositingStrategy = CompositingStrategy.Offscreen
                }
                .drawWithContent {
                    drawContent()
                    drawRect(
                        brush = HeroEditorialBottomBlurMaskBrush,
                        blendMode = BlendMode.DstIn,
                    )
                },
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clipToBounds()
                    .graphicsLayer {
                        renderEffect = blurEffect
                    },
            ) {
                Image(
                    painter = painter,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.layout { measurable, _ ->
                        val placeable = measurable.measure(
                            Constraints.fixed(fullWidthPx, fullHeightPx),
                        )
                        layout(fullWidthPx, stripLayout.stripHeightPx) {
                            placeable.place(x = 0, y = stripLayout.childOffsetYPx)
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun HeroAlbumCard(
    album: Album,
    editorialOverlay: AlbumZoomEditorialOverlay,
    bottomBlurEffect: RenderEffect?,
    sourceKey: String,
    boundsRef: AlbumTileBoundsRef,
    onClick: () -> Unit,
    onPlayClick: () -> Unit,
    onLongPress: (Float, Rect) -> Unit,
) {
    val colors = AmTheme.colors
    val context = LocalContext.current
    val zoomController = LocalAlbumZoomController.current
    val coverRequest = remember(album) {
        SubsonicCoverRequest.from(album, CoverArtTier.DETAIL_640)
    }
    val isMemoryCached = remember(context, coverRequest) {
        if (coverRequest == null) {
            false
        } else {
            runCatching {
                val memCache = SingletonImageLoader.get(context).memoryCache ?: return@remember false
                val targetKey = coverRequest.stableCacheKey
                memCache[MemoryCache.Key(targetKey)] != null ||
                    resolvePreferredMemoryCacheKey(
                        candidateKeys = listOf(targetKey),
                        availableKeys = memCache.keys,
                        keyNameOf = { it.key },
                        isExactEmptyExtras = { it.extras.isEmpty() },
                        pixelAreaOf = { key ->
                            val img = memCache[key]?.image
                            if (img != null) img.width.toLong() * img.height.toLong() else -1L
                        },
                    ) != null
            }.getOrDefault(false)
        }
    }
    val imageRequest = remember(context, coverRequest, isMemoryCached) {
        coverRequest?.toCoilImageRequest(
            context = context,
            crossfadeMillis = if (isMemoryCached) 0 else 180,
        )
    }
    var isCoverLoaded by remember(coverRequest) { mutableStateOf(isMemoryCached) }
    val coverPainter = rememberAsyncImagePainter(
        model = imageRequest,
        contentScale = ContentScale.Crop,
        onSuccess = { state ->
            isCoverLoaded = true
            zoomController?.registerSourceCoverPainter(sourceKey, state.painter)
        },
        onError = {
            isCoverLoaded = false
            zoomController?.registerSourceCoverPainter(sourceKey, null)
        },
    )
    // Seamless full-bleed cover card without redundant outer border (eliminates top hairline seam)
    Box(
        modifier = Modifier
            .width(272.dp)
            .height(320.dp)
            .albumZoomSourceArtwork(sourceKey = sourceKey, boundsRef = boundsRef)
            .clip(HeroCardShape)
            .background(colors.artworkPlaceholder, HeroCardShape)
            .amContextMenuAnchorTrigger(
                onTap = onClick,
                onOpenMenu = onLongPress,
            ),
    ) {
        if (!isCoverLoaded) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                Text(text = "♫", fontSize = 54.sp, color = colors.labelTertiary)
            }
        }
        if (imageRequest != null) {
            Image(
                painter = coverPainter,
                contentDescription = album.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            HeroAlbumCardBottomBlurBackdrop(
                painter = coverPainter,
                blurEffect = bottomBlurEffect,
                modifier = Modifier.fillMaxSize(),
            )
        }

        HeroAlbumCardEditorialOverlay(
            overlay = editorialOverlay,
            onPlayClick = onPlayClick,
            hasBlurBackdrop = bottomBlurEffect != null && imageRequest != null,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}

@Composable
internal fun HeroAlbumCardEditorialOverlay(
    overlay: AlbumZoomEditorialOverlay,
    modifier: Modifier = Modifier,
    onPlayClick: (() -> Unit)? = null,
    hasBlurBackdrop: Boolean = false,
) {
    val scrimBrush = if (hasBlurBackdrop) {
        HeroEditorialScrimBrushWithBlur
    } else {
        HeroEditorialScrimBrushNoBlur
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(scrimBrush)
            .padding(horizontal = 18.dp, vertical = 16.dp),
    ) {
        Row(
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = overlay.genreLabel,
                    style = AmTheme.typography.badgeMicro,
                    color = Color.White.copy(alpha = 0.72f),
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = overlay.title,
                    style = AmTheme.typography.title3,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = overlay.subtitle,
                    style = AmTheme.typography.subhead,
                    color = Color.White.copy(alpha = 0.78f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(modifier = Modifier.width(10.dp))
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.22f), CircleShape)
                    .then(
                        if (onPlayClick != null) Modifier.clickable(onClick = onPlayClick) else Modifier,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "▶",
                    fontSize = 14.sp,
                    color = Color.White,
                )
            }
        }
    }
}

@Composable
private fun AlbumHorizontalCarousel(
    title: String,
    albums: ImmutableList<Album>,
    testTagPrefix: String,
    rowState: LazyListState,
    onOpenAlbum: (Album) -> Unit,
    onOpenAlbumWithAnchor: ((Album, AlbumZoomAnchor) -> Unit)? = null,
    onAlbumLongPress: (Album, Float, Rect) -> Unit,
) {
    val colors = AmTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = title,
            style = AmTheme.typography.title2,
            color = colors.labelPrimary,
            modifier = Modifier.padding(horizontal = 20.dp),
        )
        LazyRow(
            state = rowState,
            contentPadding = PaddingValues(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            items(
                items = albums,
                key = { "${testTagPrefix}${it.id}" },
                contentType = { "album_card" },
            ) { album ->
                val sourceKey = "${testTagPrefix}${album.id}"
                val boundsRef = remember(sourceKey) { AlbumTileBoundsRef() }
                Column(
                    modifier = Modifier
                        .width(156.dp)
                        .testTag(sourceKey)
                        .amContextMenuAnchorTrigger(
                            onTap = {
                                val anchor = boundsRef.toAnchor(
                                    sourceKey = sourceKey,
                                    cornerRadiusDp = 10f,
                                )
                                if (onOpenAlbumWithAnchor != null && anchor != null) {
                                    onOpenAlbumWithAnchor(album, anchor)
                                } else {
                                    onOpenAlbum(album)
                                }
                            },
                            onOpenMenu = { anchorY, anchorBounds -> onAlbumLongPress(album, anchorY, anchorBounds) },
                        ),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val albumCoverRequest = remember(album) {
                        SubsonicCoverRequest.from(album, CoverArtTier.GRID_400)
                    }
                    AmCoverArtwork(
                        request = albumCoverRequest,
                        contentDescription = album.title,
                        shape = AmShapes.ArtworkCard,
                        modifier = Modifier
                            .size(156.dp)
                            .albumZoomSourceArtwork(sourceKey = sourceKey, boundsRef = boundsRef),
                        placeholderContent = {
                            Text(text = "♫", fontSize = 28.sp, color = colors.labelTertiary)
                        },
                    )
                    Text(
                        text = album.title,
                        style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.Medium),
                        color = colors.labelPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = album.displayArtist,
                        style = AmTheme.typography.caption1,
                        color = colors.labelSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun RecentSongsCarousel(
    songs: ImmutableList<Song>,
    rowState: LazyListState,
    onPlaySong: (Song) -> Unit,
    onSongLongPress: (Song, Float, Rect) -> Unit,
) {
    val colors = AmTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = "最近播放",
            style = AmTheme.typography.title2,
            color = colors.labelPrimary,
            modifier = Modifier.padding(horizontal = 20.dp),
        )
        val uniqueRecentSongs = remember(songs) { songs.distinctBy { it.id }.take(12) }
        LazyRow(
            state = rowState,
            contentPadding = PaddingValues(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            items(
                items = uniqueRecentSongs,
                key = { "hist_${it.id}" },
                contentType = { "recent_song_card" },
            ) { song ->
                Column(
                    modifier = Modifier
                        .width(136.dp)
                        .amContextMenuAnchorTrigger(
                            onTap = { onPlaySong(song) },
                            onOpenMenu = { anchorY, anchorBounds -> onSongLongPress(song, anchorY, anchorBounds) },
                        ),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val songCoverRequest = remember(song) {
                        SubsonicCoverRequest.from(song, CoverArtTier.THUMBNAIL_240)
                    }
                    AmCoverArtwork(
                        request = songCoverRequest,
                        contentDescription = song.title,
                        shape = AmShapes.ArtworkCard,
                        modifier = Modifier.size(136.dp),
                        placeholderContent = {
                            Text(text = "♫", fontSize = 24.sp, color = colors.labelTertiary)
                        },
                    )
                    Text(
                        text = song.title,
                        style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.Medium),
                        color = colors.labelPrimary,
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
            }
        }
    }
}
