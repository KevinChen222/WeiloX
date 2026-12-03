package com.amplayer.navidrome.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.paging.compose.LazyPagingItems
import coil3.compose.AsyncImage
import java.io.File
import com.amplayer.navidrome.core.designsystem.components.AmLargeTitleHeader
import com.amplayer.navidrome.core.designsystem.components.AmPinnedGlassTopBar
import com.amplayer.navidrome.core.designsystem.components.LocalAmBottomChromePadding
import com.amplayer.navidrome.core.designsystem.components.LocalAmBrowseBackdropAllowed
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.core.contextmenu.amContextMenuTrigger
import com.amplayer.navidrome.core.designsystem.components.rememberLargeTitleCollapseState
import com.amplayer.navidrome.core.designsystem.cover.AmCoverArtwork
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerRouteRuntimeState
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.ui.navigation.AlbumTileBoundsRef
import com.amplayer.navidrome.ui.navigation.AlbumZoomAnchor
import com.amplayer.navidrome.ui.navigation.AlbumZoomEditorialOverlay
import com.amplayer.navidrome.ui.navigation.BindDockScrollMinimization
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomController
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomTopOcclusionPx
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.ui.navigation.albumZoomSourceArtwork
import com.amplayer.navidrome.ui.playlists.LocalPlaylistActions
import com.amplayer.navidrome.ui.server.QuickSourceSwitcherOverlay
import com.amplayer.navidrome.ui.server.SourceSwitcherTriggerPill
import com.kyant.capsule.ContinuousRoundedRectangle
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList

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
) {
    val colors = AmTheme.colors
    val bottomClearance = LocalAmBottomChromePadding.current
    val contextMenu = LocalAmContextMenuState.current
    val playlistActions = LocalPlaylistActions.current
    val openAlbumMenu: (Album, Float) -> Unit = { album, anchorY ->
        contextMenu?.showAlbumMenu(
            album = album,
            anchorYFraction = anchorY,
            onPlayNext = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_NEXT) },
            onPlayLater = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_LATER) },
            onOpenDetail = onOpenAlbum,
            onAddToPlaylist = playlistActions::addAlbum,
            onGoToArtists = onGoToArtists,
        )
    }
    val collapseState = rememberLargeTitleCollapseState(listState)
    val pullRefreshState = rememberPullToRefreshState()

    BindDockScrollMinimization(
        listState = listState,
        onScrollMinimizedChanged = onScrollMinimizedChanged,
    )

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

    val avatarInitial = activeServer.username.trim().take(1).uppercase().ifEmpty { "A" }
    val pinnedTopBarBottomPx = remember { mutableFloatStateOf(0f) }
    val isNavTransitioning = LocalIsNavTransitioning.current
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
        if (servers.isNotEmpty()) servers else persistentListOf(activeServer)
    }

    CompositionLocalProvider(
        LocalAlbumZoomTopOcclusionPx provides {
            if (collapseState.isPinned) pinnedTopBarBottomPx.floatValue else 0f
        },
    ) {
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
            .liquidGlassSource(switcherBackdrop, enabled = showSourceSwitcher)
            .background(colors.bgCanvas),
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .liquidGlassSource(topBarBackdrop, enabled = pinnedTopBarSamplingEnabled)
                .background(colors.bgCanvas)
                .testTag("m0_home_list"),
            contentPadding = PaddingValues(bottom = bottomClearance + 20.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            item(key = "large_header") {
                AmLargeTitleHeader(
                    title = "主页",
                    collapseState = collapseState,
                    trailingContent = {
                        SourceSwitcherTriggerPill(
                            activeServer = activeServer,
                            runtimeState = routeRuntimeStates[activeServer.id],
                            onClick = { showSourceSwitcher = true },
                        )
                        UserAvatarButton(
                            initial = avatarInitial,
                            onClick = onOpenSettings,
                        )
                    },
                )
            }

            if (offlineMode) {
                item(key = "home_offline_banner") {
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
                item(key = "hero_carousel") {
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
                            items(items = effectiveHero, key = { "hero_${it.id}" }) { album ->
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
                                    onLongPress = { anchorY -> openAlbumMenu(album, anchorY) },
                                )
                            }
                        }
                    }
                }
            }

            if (effectiveNewest.isNotEmpty()) {
                item(key = "section_newest") {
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
                item(key = "section_recent") {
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
                item(key = "section_recent_history") {
                    RecentSongsCarousel(
                        songs = recentHistory,
                        rowState = scrollStates.recentHistory,
                        onPlaySong = onPlaySong,
                        onSongLongPress = { song, anchorY ->
                            contextMenu?.showSongMenu(
                                song = song,
                                anchorYFraction = anchorY,
                                onPlayNext = onPlayNextSong,
                                onPlayLater = onPlayLaterSong,
                                showQueueActions = true,
                                onToggleStar = onToggleStarSong,
                                onAddToPlaylist = { playlistActions.add(listOf(it)) },
                                onGoToArtists = onGoToArtists,
                                onShowMediaInfo = onShowMediaInfo,
                            )
                        },
                    )
                }
            }

            if (listenNow.frequentAlbums.isNotEmpty()) {
                item(key = "section_frequent") {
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
                item(key = "section_starred") {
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
                item(key = "section_random") {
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

        AmPinnedGlassTopBar(
            title = "主页",
            visible = collapseState.isPinned,
            backdrop = topBarBackdrop,
            canSampleBackdrop = { pinnedTopBarSamplingEnabled },
            onGlassVisibleChanged = { isTopBarGlassVisible = it },
            modifier = Modifier.onGloballyPositioned { coords ->
                if (coords.isAttached) {
                    pinnedTopBarBottomPx.floatValue = coords.boundsInRoot().bottom
                }
            },
            actions = {
                if (collapseState.isPinned) {
                    SourceSwitcherTriggerPill(
                        activeServer = activeServer,
                        runtimeState = routeRuntimeStates[activeServer.id],
                        onClick = { showSourceSwitcher = true },
                        isCompact = true,
                    )
                    UserAvatarButton(
                        initial = avatarInitial,
                        onClick = onOpenSettings,
                        isCompact = true,
                    )
                }
            },
        )
    }

    QuickSourceSwitcherOverlay(
        visible = showSourceSwitcher,
        servers = switcherServers,
        activeServerId = activeServer.id,
        routeRuntimeStates = routeRuntimeStates,
        backdrop = switcherBackdrop,
        onSelectServer = onSelectServer,
        onAddLocalFolder = onAddLocalFolder,
        onManageSources = onOpenServerManager,
        onDismiss = { showSourceSwitcher = false },
    )
    }
    }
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

@Composable
private fun HeroAlbumCard(
    album: Album,
    editorialOverlay: AlbumZoomEditorialOverlay,
    sourceKey: String,
    boundsRef: AlbumTileBoundsRef,
    onClick: () -> Unit,
    onPlayClick: () -> Unit,
    onLongPress: (Float) -> Unit,
) {
    val colors = AmTheme.colors
    val heroShape = remember { RoundedCornerShape(16.dp) }
    val coverRequest = remember(album) {
        SubsonicCoverRequest.from(album, CoverArtTier.DETAIL_640)
    }
    // Seamless full-bleed cover card without redundant outer border (eliminates top hairline seam)
    Box(
        modifier = Modifier
            .width(272.dp)
            .height(320.dp)
            .albumZoomSourceArtwork(sourceKey = sourceKey, boundsRef = boundsRef)
            .clip(heroShape)
            .background(colors.artworkPlaceholder, heroShape)
            .amContextMenuTrigger(
                onTap = onClick,
                onOpenMenu = onLongPress,
            ),
    ) {
        AmCoverArtwork(
            request = coverRequest,
            contentDescription = album.title,
            shape = heroShape,
            enforceSquare = false,
            modifier = Modifier.fillMaxSize(),
            placeholderContent = {
                Text(text = "♫", fontSize = 54.sp, color = colors.labelTertiary)
            },
        )

        HeroAlbumCardEditorialOverlay(
            overlay = editorialOverlay,
            onPlayClick = onPlayClick,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}

@Composable
internal fun HeroAlbumCardEditorialOverlay(
    overlay: AlbumZoomEditorialOverlay,
    modifier: Modifier = Modifier,
    onPlayClick: (() -> Unit)? = null,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        Color.Transparent,
                        Color.Black.copy(alpha = 0.60f),
                        Color.Black.copy(alpha = 0.88f),
                    ),
                ),
            )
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
    onAlbumLongPress: (Album, Float) -> Unit,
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
            items(items = albums, key = { "${testTagPrefix}${it.id}" }) { album ->
                val sourceKey = "${testTagPrefix}${album.id}"
                val boundsRef = remember(sourceKey) { AlbumTileBoundsRef() }
                Column(
                    modifier = Modifier
                        .width(156.dp)
                        .testTag(sourceKey)
                        .amContextMenuTrigger(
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
                            onOpenMenu = { anchorY -> onAlbumLongPress(album, anchorY) },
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
    onSongLongPress: (Song, Float) -> Unit,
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
            items(items = uniqueRecentSongs, key = { "hist_${it.id}" }) { song ->
                Column(
                    modifier = Modifier
                        .width(136.dp)
                        .amContextMenuTrigger(
                            onTap = { onPlaySong(song) },
                            onOpenMenu = { anchorY -> onSongLongPress(song, anchorY) },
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
