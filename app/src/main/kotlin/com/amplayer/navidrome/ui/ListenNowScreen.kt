package com.amplayer.navidrome.ui

import android.os.SystemClock
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.CompositingStrategy as LayerCompositingStrategy
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.ScaleFactor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.paging.compose.LazyPagingItems
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.compose.rememberAsyncImagePainter
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import coil3.request.crossfade
import java.io.File
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.AmLargeTitleCollapseState
import com.amplayer.navidrome.core.designsystem.components.AmLargeTitleHeader
import com.amplayer.navidrome.core.designsystem.components.AmPinnedGlassTopBar
import com.amplayer.navidrome.core.designsystem.components.AmTabDestination
import com.amplayer.navidrome.core.designsystem.components.AmTopChromeMetrics
import com.amplayer.navidrome.core.designsystem.components.LocalAmBottomChromePadding
import com.amplayer.navidrome.core.designsystem.components.LocalAmBrowseBackdropAllowed
import com.amplayer.navidrome.core.contextmenu.AM_CONTEXT_MENU_PREVIEW_ARTWORK_CORNER_DP
import com.amplayer.navidrome.core.contextmenu.AmContextMenuAlbumPreview
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.core.contextmenu.amContextMenuAnchorTrigger
import com.amplayer.navidrome.core.contextmenu.resolveAmContextMenuPreviewScrimAlpha
import com.amplayer.navidrome.core.designsystem.components.rememberLargeTitleCollapseState
import com.amplayer.navidrome.core.designsystem.cover.AmCoverArtwork
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.cover.toCoilImageRequest
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.weiloCardPressFeedback
import com.amplayer.navidrome.core.designsystem.mochi.weiloTrackRowPressFeedback
import com.amplayer.navidrome.core.designsystem.theme.AmArtworkRadii
import com.amplayer.navidrome.core.designsystem.theme.AmHardwareShapes
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiEmptyState
import ui.feice.mochi.effect.elastic.MochiPressDefaults
import ui.feice.mochi.effect.mask.MochiSmoothGradient
import ui.feice.mochi.effect.overscroll.mochiContainedScroll
import ui.feice.mochi.effect.overscroll.rememberMochiOverscrollEffect
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassCircleButton
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassStyle
import com.amplayer.navidrome.core.liquidglass.components.resolveDynamicButtonTints
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.rememberQuantizedBlurEffectPool
import com.amplayer.navidrome.core.liquidglass.physics.drawDualContrastGlassContour
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassEnvironment
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassPalette
import com.amplayer.navidrome.core.liquidglass.tuning.LocalLiquidGlassTuning
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerRouteRuntimeState
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.isPodcastEpisode
import com.amplayer.navidrome.ui.navigation.AlbumTileBoundsRef
import com.amplayer.navidrome.ui.navigation.AlbumZoomAnchor
import com.amplayer.navidrome.ui.navigation.AlbumZoomEditorialOverlay
import com.amplayer.navidrome.ui.navigation.withFloatingPreviewOpening
import com.amplayer.navidrome.ui.navigation.AlbumZoomTopChromeKey
import com.amplayer.navidrome.ui.navigation.AppShellNavigationState
import com.amplayer.navidrome.ui.navigation.BindDockScrollMinimization
import com.amplayer.navidrome.ui.navigation.HERO_BOTTOM_BLUR_MASK_ONSET_LOCAL_FRACTION
import com.amplayer.navidrome.ui.navigation.HERO_EDITORIAL_BLUR_DOWNSCALE
import com.amplayer.navidrome.ui.navigation.HERO_EDITORIAL_BLUR_RADIUS_DP
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomController
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomTopChromeKey
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.ui.navigation.RootTabReselectOutcome
import com.amplayer.navidrome.ui.navigation.albumZoomSourceArtwork
import com.amplayer.navidrome.ui.navigation.albumZoomSourceTopChrome
import com.amplayer.navidrome.ui.navigation.computeHeroBottomBlurStripLayout
import com.amplayer.navidrome.ui.navigation.resolveRootTabReselectOutcome
import com.amplayer.navidrome.ui.navigation.smoothScrollToTop
import com.amplayer.navidrome.ui.common.ArtistAvatarArtwork
import com.amplayer.navidrome.ui.common.LocalCustomArtworkState
import com.amplayer.navidrome.ui.common.LocalSongActions
import com.amplayer.navidrome.ui.common.PlaylistCoverArtwork
import com.amplayer.navidrome.ui.common.fromPodcast
import com.amplayer.navidrome.ui.common.podcast
import com.amplayer.navidrome.ui.playlists.LocalPlaylistActions
import com.amplayer.navidrome.ui.plugin.PluginAuthTab
import com.amplayer.navidrome.ui.plugin.PluginErrorRemediation
import com.amplayer.navidrome.ui.plugin.PluginUiError
import com.amplayer.navidrome.ui.plugin.toInitialAuthTab
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import ui.feice.mochi.basic.MochiRefreshIndicator
import ui.feice.mochi.basic.mochiRefreshHold
import ui.feice.mochi.basic.rememberMochiRefreshState

/**
 * Hoisted scroll states for the Home ("主页") screen so returning from Album / Playlist Detail
 * preserves both vertical position and every horizontal carousel's scroll offset ("为你精选",
 * built-in sections, and dynamic [HomeSectionSpec] shelves).
 */
internal fun shouldAutoScrollHeroToDailySlot(
    firstVisibleItemIndex: Int,
    firstVisibleItemScrollOffset: Int,
): Boolean = firstVisibleItemIndex <= 1 && firstVisibleItemScrollOffset == 0

/**
 * Returns `true` when the leading item of Home "最近播放" changes to a different playlist/album
 * on the same active server, indicating a newly played collection was prepended to index 0 and
 * the keyed horizontal `LazyRow` should snap back to index 0 instead of staying anchored on the
 * shifted prior first item.
 */
internal fun shouldAutoScrollRecentToHead(
    previousServerId: ServerId?,
    previousHeadKey: String?,
    currentServerId: ServerId,
    currentHeadKey: String?,
): Boolean = previousServerId == currentServerId &&
    previousHeadKey != null &&
    currentHeadKey != null &&
    previousHeadKey != currentHeadKey

@Stable
class ListenNowScrollStates(
    val vertical: LazyListState = LazyListState(),
    val hero: LazyListState = LazyListState(),
    val recentHistory: LazyListState = LazyListState(),
    initialSections: Map<String, LazyListState> = emptyMap(),
) {
    internal var lastHasDailyHeroCard: Boolean = false
    internal var lastRecentServerId: ServerId? = null
    internal var lastRecentHeadKey: String? = null
    private val sectionStates = HashMap<String, LazyListState>(initialSections)

    val newest: LazyListState get() = sectionState(ListenNowSectionIds.NEWEST)
    val recent: LazyListState get() = sectionState(ListenNowSectionIds.RECENT)
    val frequent: LazyListState get() = sectionState(ListenNowSectionIds.FREQUENT)
    val starred: LazyListState get() = sectionState(ListenNowSectionIds.STARRED)
    val random: LazyListState get() = sectionState(ListenNowSectionIds.RANDOM)

    fun sectionState(sectionId: String): LazyListState =
        sectionStates.getOrPut(sectionId) { LazyListState() }
}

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
            recentHistory = recentHistory,
            initialSections = mapOf(
                ListenNowSectionIds.NEWEST to newest,
                ListenNowSectionIds.RECENT to recent,
                ListenNowSectionIds.FREQUENT to frequent,
                ListenNowSectionIds.STARRED to starred,
                ListenNowSectionIds.RANDOM to random,
            ),
        )
    }
}

/**
 * Pure, distraction-free iOS 26 Apple Music Home ("主页") screen:
 * - Zero technical debug chips or redundant refresh buttons.
 * - Large Title + top-right circular user avatar opening [SettingsCenterScreen].
 * - Free-scrolling Hero Carousel + Recently Played / Recently Added / Frequent / Starred / Random carousels.
 */
@Composable
fun ListenNowScreen(
    activeServer: ServerConfig,
    listenNow: ListenNowSectionsState,
    pagedAlbums: LazyPagingItems<Album>?,
    recentHistory: ImmutableList<Song>,
    onScrollMinimizedChanged: (Boolean) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenAlbum: (Album) -> Unit,
    onOpenAlbumWithAnchor: ((Album, AlbumZoomAnchor) -> Unit)? = null,
    onPlayAlbumQuick: (Album, AlbumQuickPlayMode) -> Unit,
    onPlaySong: (Song) -> Unit,
    onOpenPlaylist: (Playlist) -> Unit = {},
    onPlayPlaylistQuick: (Playlist) -> Unit = {},
    onShufflePlaylistQuick: (Playlist) -> Unit = onPlayPlaylistQuick,
    onPlayPlaylistNext: ((Playlist) -> Unit)? = null,
    onPlayPlaylistLater: ((Playlist) -> Unit)? = null,
    canToggleSubscribePlaylist: (Playlist) -> Boolean = { false },
    isPlaylistSubscribed: (Playlist) -> Boolean = { false },
    onToggleSubscribePlaylist: ((Playlist) -> Unit)? = null,
    onOpenPodcast: (Podcast) -> Unit = {},
    onPlayPodcastLatest: (Podcast) -> Unit = {},
    canToggleSubscribePodcast: (Podcast) -> Boolean = { false },
    isPodcastSubscribed: (Podcast) -> Boolean = { it.subscribed },
    onToggleSubscribePodcast: ((Podcast) -> Unit)? = null,
    onPlayPodcastEpisode: (Song) -> Unit = onPlaySong,
    onOpenArtist: (Artist) -> Unit = {},
    recentAccountPlaylists: ImmutableList<Playlist> = persistentListOf(),
    recentRecordedItems: ImmutableList<HomeShelfItem> = persistentListOf(),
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
    dailyRecommendationsHeroCard: (@Composable (bottomBlurEffect: RenderEffect?, placeholderIcon: ImageVector) -> Unit)? = null,
    recommendedHeroAlbums: ImmutableList<Album> = persistentListOf(),
    pluginHomeError: PluginUiError? = null,
    onOpenPluginAuth: ((PluginAuthTab?) -> Unit)? = null,
) {
    val colors = AmTheme.colors
    val bottomClearance = LocalAmBottomChromePadding.current
    val contextMenu = LocalAmContextMenuState.current
    val playlistActions = LocalPlaylistActions.current
    val songActions = LocalSongActions.current
    val openAlbumMenu: (Album, Float, Rect, Rect, CoverArtTier, Float, (Rect) -> Boolean) -> Unit = remember(
        contextMenu,
        onPlayAlbumQuick,
        onOpenAlbum,
        playlistActions,
        songActions,
    ) {
        { album, anchorY, anchorBounds, artworkBounds, coverArtTier, sourceCornerRadiusDp, onPreviewClick ->
            contextMenu?.showAlbumMenu(
                album = album,
                anchorYFraction = anchorY,
                anchorBoundsInRoot = anchorBounds,
                previewCard = AmContextMenuAlbumPreview(
                    title = album.title,
                    subtitle = album.displayArtist,
                    coverRequest = SubsonicCoverRequest.from(album, coverArtTier),
                    sourceArtworkBoundsInRoot = artworkBounds,
                    sourceCornerRadiusDp = sourceCornerRadiusDp,
                    onPreviewClick = onPreviewClick,
                ),
                onPlayNext = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_NEXT) },
                onPlayLater = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_LATER) },
                onOpenDetail = onOpenAlbum,
                onToggleFavorite = songActions::toggleStarAlbum,
                onAddToPlaylist = playlistActions::addAlbum,
                onGoToArtists = songActions::goToArtists,
            )
        }
    }
    val openCarouselAlbumMenu: (Album, Float, Rect, Rect, (Rect) -> Boolean) -> Unit = remember(openAlbumMenu) {
        { album, anchorY, anchorBounds, artworkBounds, onPreviewClick ->
            openAlbumMenu(
                album,
                anchorY,
                anchorBounds,
                artworkBounds,
                CoverArtTier.GRID_400,
                AmArtworkRadii.GridCardDp,
                onPreviewClick,
            )
        }
    }
    val customArtworkState = LocalCustomArtworkState.current
    val subscribePlaylistLabel = stringResource(R.string.plugin_playlist_action_subscribe)
    val unsubscribePlaylistLabel = stringResource(R.string.plugin_playlist_action_unsubscribe)
    val openPlaylistMenu: (
        Playlist,
        String,
        String,
        Float,
        Rect,
        Rect,
        CoverArtTier,
        Float,
        (@Composable BoxScope.(Painter?, () -> Float, () -> Float) -> Unit)?,
    ) -> Unit = remember(
        contextMenu,
        colors.isDark,
        colors.brandPrimary,
        customArtworkState,
        subscribePlaylistLabel,
        unsubscribePlaylistLabel,
        onPlayPlaylistQuick,
        onShufflePlaylistQuick,
        onPlayPlaylistNext,
        onPlayPlaylistLater,
        onOpenPlaylist,
        canToggleSubscribePlaylist,
        isPlaylistSubscribed,
        onToggleSubscribePlaylist,
    ) {
        { playlist, sourceKey, previewSubtitle, anchorY, anchorBounds, artworkBounds, coverArtTier, sourceCornerRadiusDp, heroOverlay ->
            val supportsSubscribe = canToggleSubscribePlaylist(playlist) && onToggleSubscribePlaylist != null
            contextMenu?.showPlaylistMenu(
                playlist = playlist,
                anchorYFraction = anchorY,
                anchorBoundsInRoot = anchorBounds,
                anchorId = sourceKey,
                isDarkSurface = colors.isDark,
                accentColor = colors.brandPrimary,
                previewCard = AmContextMenuAlbumPreview(
                    title = playlist.name,
                    subtitle = previewSubtitle,
                    coverRequest = SubsonicCoverRequest.from(playlist, coverArtTier),
                    customCoverFilePath = customArtworkState.playlistCoverPath(playlist.serverId, playlist.id),
                    sourceArtworkBoundsInRoot = artworkBounds,
                    sourceCornerRadiusDp = sourceCornerRadiusDp,
                    openStartPressScale = if (heroOverlay != null) MochiPressDefaults.Scale else 1f,
                    heroOverlayContent = heroOverlay,
                    onPreviewClick = { _ ->
                        onOpenPlaylist(playlist)
                        false
                    },
                ),
                onPlayNow = onPlayPlaylistQuick,
                onShuffle = onShufflePlaylistQuick,
                onPlayNext = onPlayPlaylistNext,
                onPlayLater = onPlayPlaylistLater,
                onOpenDetail = onOpenPlaylist,
                canToggleSubscribe = supportsSubscribe,
                isSubscribed = if (supportsSubscribe) isPlaylistSubscribed(playlist) else false,
                subscribeLabel = subscribePlaylistLabel,
                unsubscribeLabel = unsubscribePlaylistLabel,
                onToggleSubscribe = onToggleSubscribePlaylist,
            )
        }
    }
    val openCarouselPlaylistMenu: (Playlist, String, String, Float, Rect, Rect) -> Unit = remember(openPlaylistMenu) {
        { playlist, sourceKey, previewSubtitle, anchorY, anchorBounds, artworkBounds ->
            openPlaylistMenu(
                playlist,
                sourceKey,
                previewSubtitle,
                anchorY,
                anchorBounds,
                artworkBounds,
                CoverArtTier.GRID_400,
                AmArtworkRadii.GridCardDp,
                null,
            )
        }
    }
    val openPodcastMenu: (
        Podcast,
        String,
        String,
        Float,
        Rect,
        Rect,
        CoverArtTier,
        Float,
        (@Composable BoxScope.(Painter?, () -> Float, () -> Float) -> Unit)?,
    ) -> Unit = remember(
        contextMenu,
        colors.isDark,
        colors.brandPrimary,
        onPlayPodcastLatest,
        onOpenPodcast,
        canToggleSubscribePodcast,
        isPodcastSubscribed,
        onToggleSubscribePodcast,
    ) {
        { podcast, sourceKey, previewSubtitle, anchorY, anchorBounds, artworkBounds, coverArtTier, sourceCornerRadiusDp, heroOverlay ->
            val supportsSubscribe = canToggleSubscribePodcast(podcast) && onToggleSubscribePodcast != null
            contextMenu?.showPodcastMenu(
                podcast = podcast,
                anchorYFraction = anchorY,
                anchorBoundsInRoot = anchorBounds,
                anchorId = sourceKey,
                isDarkSurface = colors.isDark,
                accentColor = colors.brandPrimary,
                previewCard = AmContextMenuAlbumPreview(
                    title = podcast.title,
                    subtitle = previewSubtitle,
                    coverRequest = SubsonicCoverRequest.fromPodcast(podcast, coverArtTier),
                    sourceArtworkBoundsInRoot = artworkBounds,
                    sourceCornerRadiusDp = sourceCornerRadiusDp,
                    openStartPressScale = if (heroOverlay != null) MochiPressDefaults.Scale else 1f,
                    heroOverlayContent = heroOverlay,
                    onPreviewClick = { _ ->
                        onOpenPodcast(podcast)
                        false
                    },
                ),
                onPlayLatest = onPlayPodcastLatest,
                onOpenDetail = onOpenPodcast,
                canToggleSubscribe = supportsSubscribe,
                isSubscribed = if (supportsSubscribe) isPodcastSubscribed(podcast) else false,
                onToggleSubscribe = onToggleSubscribePodcast,
            )
        }
    }
    val openCarouselPodcastMenu: (Podcast, String, String, Float, Rect, Rect) -> Unit = remember(openPodcastMenu) {
        { podcast, sourceKey, previewSubtitle, anchorY, anchorBounds, artworkBounds ->
            openPodcastMenu(
                podcast,
                sourceKey,
                previewSubtitle,
                anchorY,
                anchorBounds,
                artworkBounds,
                CoverArtTier.GRID_400,
                AmArtworkRadii.GridCardDp,
                null,
            )
        }
    }
    val collapseState = rememberLargeTitleCollapseState(listState)
    val scrollToTopActiveRef = remember { BooleanArray(1) }
    val latestIsRefreshing by rememberUpdatedState(isRefreshing)
    val latestOnRefresh by rememberUpdatedState(onRefresh)
    val latestOnScrollMinimizedChanged by rememberUpdatedState(onScrollMinimizedChanged)
    val viewportHeightFallbackPx = with(LocalDensity.current) { 800.dp.toPx() }
    val overscroll = rememberMochiOverscrollEffect()
    val refreshState = rememberMochiRefreshState(
        overscroll = overscroll,
        listState = listState,
        onRefresh = {
            latestOnRefresh()
            withTimeoutOrNull(250L) {
                snapshotFlow { latestIsRefreshing }.first { it }
            }
            if (latestIsRefreshing) {
                withTimeoutOrNull(15_000L) {
                    snapshotFlow { latestIsRefreshing }.first { !it }
                }
            } else {
                delay(250L)
            }
        },
    )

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
                    isHomeRefreshing = latestIsRefreshing || refreshState.isRefreshing,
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

    val pagedSnapshot = remember(pagedAlbums?.itemSnapshotList) {
        pagedAlbums?.itemSnapshotList?.items
            ?.take(12)
            ?.toImmutableList()
            ?: persistentListOf()
    }
    val effectiveNewest = if (listenNow.newestAlbums.isNotEmpty()) listenNow.newestAlbums else pagedSnapshot
    val displayedHeroItems = remember(listenNow, effectiveNewest, recommendedHeroAlbums) {
        resolveListenNowHeroItems(
            listenNow = listenNow,
            effectiveNewest = effectiveNewest,
            recommendedHeroAlbums = recommendedHeroAlbums,
        )
    }

    val hasDailyHeroCard = dailyRecommendationsHeroCard != null
    LaunchedEffect(activeServer.id, hasDailyHeroCard) {
        val transitionedToDaily = hasDailyHeroCard && !scrollStates.lastHasDailyHeroCard
        scrollStates.lastHasDailyHeroCard = hasDailyHeroCard
        if (transitionedToDaily) {
            if (
                shouldAutoScrollHeroToDailySlot(
                    firstVisibleItemIndex = scrollStates.hero.firstVisibleItemIndex,
                    firstVisibleItemScrollOffset = scrollStates.hero.firstVisibleItemScrollOffset,
                )
            ) {
                scrollStates.hero.scrollToItem(0)
            }
            withFrameNanos { }
            if (
                shouldAutoScrollHeroToDailySlot(
                    firstVisibleItemIndex = scrollStates.hero.firstVisibleItemIndex,
                    firstVisibleItemScrollOffset = scrollStates.hero.firstVisibleItemScrollOffset,
                ) &&
                scrollStates.hero.firstVisibleItemIndex > 0
            ) {
                scrollStates.hero.scrollToItem(0)
            }
        }
    }

    val favoritesTitle = stringResource(R.string.favorites_title)
    val effectiveRecentShelfItems = remember(
        recentRecordedItems,
        listenNow.recentItems,
        listenNow.recentAlbums,
        recentHistory,
        recentAccountPlaylists,
    ) {
        val combinedRecorded = when {
            recentRecordedItems.isNotEmpty() && listenNow.recentItems.isNotEmpty() ->
                (recentRecordedItems + listenNow.recentItems).distinctBy { it.stableKey }
            recentRecordedItems.isNotEmpty() -> recentRecordedItems
            else -> listenNow.recentItems
        }
        buildHomeRecentlyPlayedShelfItems(
            recordedRecentItems = combinedRecorded,
            recentAlbums = listenNow.recentAlbums,
            recentSongs = recentHistory,
            accountPlaylists = recentAccountPlaylists,
        )
    }
    val recentHeadKey = effectiveRecentShelfItems.firstOrNull()?.stableKey
    LaunchedEffect(activeServer.id, recentHeadKey) {
        val shouldScrollToHead = shouldAutoScrollRecentToHead(
            previousServerId = scrollStates.lastRecentServerId,
            previousHeadKey = scrollStates.lastRecentHeadKey,
            currentServerId = activeServer.id,
            currentHeadKey = recentHeadKey,
        )
        if (scrollStates.lastRecentServerId != activeServer.id) {
            scrollStates.lastRecentServerId = activeServer.id
            scrollStates.lastRecentHeadKey = recentHeadKey
        } else if (recentHeadKey != null) {
            scrollStates.lastRecentHeadKey = recentHeadKey
        }
        if (shouldScrollToHead) {
            scrollStates.recent.scrollToItem(0)
            withFrameNanos { }
            if (
                scrollStates.recent.firstVisibleItemIndex > 0 ||
                scrollStates.recent.firstVisibleItemScrollOffset > 0
            ) {
                scrollStates.recent.scrollToItem(0)
            }
        }
    }
    val displaySections = remember(
        listenNow,
        effectiveNewest,
        effectiveRecentShelfItems,
        favoritesTitle,
    ) {
        resolveListenNowDisplaySections(
            listenNow = listenNow,
            effectiveNewest = effectiveNewest,
            favoritesTitle = favoritesTitle,
            recentShelfItemsOverride = effectiveRecentShelfItems,
        )
    }

    val browseBackdropAllowed = LocalAmBrowseBackdropAllowed.current
    val isNavTransitioning = LocalIsNavTransitioning.current
    val albumZoomController = LocalAlbumZoomController.current
    val isOccludedByAlbumZoom = albumZoomController != null &&
        albumZoomController.isActive &&
        albumZoomController.phase == JellyZoomPhase.SETTLED
    val density = LocalDensity.current
    val statusBarInsets = WindowInsets.statusBars
    val topBarMaxRecordHeightProvider = remember(statusBarInsets, density) {
        {
            statusBarInsets.getTop(density) + with(density) {
                (AmTopChromeMetrics.TopOffset + AmTopChromeMetrics.ControlRowHeight + 64.dp).roundToPx()
            }
        }
    }
    val topBarBackdrop = rememberLiquidBackdrop()
    var isTopBarGlassVisible by remember { mutableStateOf(false) }
    val topBarBackdropEnabled = (collapseState.isPinned || isTopBarGlassVisible) &&
        !isOccludedByAlbumZoom &&
        browseBackdropAllowed()
    val homeTopChromeKey = remember { AlbumZoomTopChromeKey() }
    val hoistedChevronForward = WeiloMochiIcons.chevronForward()
    val hoistedMusicalNotes = WeiloMochiIcons.musicalNotes(selected = false)

    CompositionLocalProvider(LocalAlbumZoomTopChromeKey provides homeTopChromeKey) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(colors.bgCanvas),
    ) {
        LazyColumn(
            state = listState,
            overscrollEffect = overscroll,
            modifier = Modifier
                .fillMaxSize()
                .liquidGlassSource(
                    backdrop = topBarBackdrop,
                    enabled = topBarBackdropEnabled,
                    freezeRecording = { isNavTransitioning },
                    onDrawOverlay = if (albumZoomController?.isActive == true) {
                        { backdropOriginInRoot ->
                            albumZoomController.drawPatchedSourceArtworkInBackdrop(
                                key = homeTopChromeKey,
                                backdropOriginInRoot = backdropOriginInRoot,
                                drawScope = this,
                            )
                        }
                    } else {
                        null
                    },
                    maxRecordHeightPxProvider = topBarMaxRecordHeightProvider,
                )
                .mochiRefreshHold(refreshState)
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
                    val bannerInteractionSource = remember { MutableInteractionSource() }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp)
                            .testTag("home_offline_banner")
                            .clip(AmHardwareShapes.Capsule)
                            .background(colors.brandContainer, AmHardwareShapes.Capsule)
                            .weiloTrackRowPressFeedback(
                                shape = AmHardwareShapes.Capsule,
                                interactionSource = bannerInteractionSource,
                                tint = colors.brandPrimary,
                                enabled = onOpenDownloads != null,
                            )
                            .clickable(
                                interactionSource = bannerInteractionSource,
                                indication = null,
                                enabled = onOpenDownloads != null,
                            ) { onOpenDownloads?.invoke() }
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
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = "管理",
                                style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.Bold),
                                color = colors.brandPrimary,
                            )
                            Image(
                                painter = rememberVectorPainter(hoistedChevronForward),
                                contentDescription = null,
                                colorFilter = ColorFilter.tint(colors.brandPrimary),
                                modifier = Modifier.size(12.dp),
                            )
                        }
                    }
                }
            }

            if (dailyRecommendationsHeroCard != null || displayedHeroItems.isNotEmpty()) {
                item(key = "hero_carousel", contentType = "hero_carousel") {
                    val heroDensity = LocalDensity.current
                    val heroBlurPool = rememberQuantizedBlurEffectPool(maxEntries = 4, stepPx = 2f)
                    val heroBottomBlurEffect = remember(heroBlurPool, heroDensity) {
                        heroBlurPool.getOrNullForRadiusPx(
                            with(heroDensity) {
                                (HERO_EDITORIAL_BLUR_RADIUS_DP * HERO_EDITORIAL_BLUR_DOWNSCALE).toPx()
                            },
                        )
                    }
                    val heroRowOverscroll = rememberMochiOverscrollEffect()
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            text = "为你精选",
                            style = AmTheme.typography.title2,
                            color = colors.labelPrimary,
                            modifier = Modifier.padding(horizontal = 20.dp),
                        )
                        LazyRow(
                            state = scrollStates.hero,
                            overscrollEffect = heroRowOverscroll,
                            contentPadding = PaddingValues(horizontal = 20.dp),
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                            modifier = Modifier
                                .mochiContainedScroll(heroRowOverscroll)
                                .testTag("listen_now_hero_carousel"),
                        ) {
                            if (dailyRecommendationsHeroCard != null) {
                                item(
                                    key = "hero_daily_recommendations",
                                    contentType = "hero_daily_recommendations",
                                ) {
                                    dailyRecommendationsHeroCard(heroBottomBlurEffect, hoistedMusicalNotes)
                                }
                            }
                            items(
                                items = displayedHeroItems,
                                key = { item ->
                                    when (item) {
                                        is HomeShelfItem.Album -> "hero_${item.album.id}"
                                        is HomeShelfItem.Playlist -> "hero_playlist_${item.playlist.id}"
                                        is HomeShelfItem.Podcast -> "hero_podcast_${item.podcast.id}"
                                        is HomeShelfItem.SongItem -> "hero_song_${item.song.id}"
                                        is HomeShelfItem.ArtistItem -> "hero_artist_${item.artist.id}"
                                    }
                                },
                                contentType = { item ->
                                    when (item) {
                                        is HomeShelfItem.Album -> "hero_card"
                                        is HomeShelfItem.Playlist -> "hero_playlist_card"
                                        is HomeShelfItem.Podcast -> "hero_podcast_card"
                                        is HomeShelfItem.SongItem -> "hero_song_card"
                                        is HomeShelfItem.ArtistItem -> "hero_artist_card"
                                    }
                                },
                            ) { item ->
                                when (item) {
                                    is HomeShelfItem.Album -> {
                                        val album = item.album
                                        val sourceKey = "listen_now_hero_${album.id}"
                                        val boundsRef = remember(sourceKey) { AlbumTileBoundsRef() }
                                        val editorialOverlay = remember(item) { item.toHeroEditorialOverlay() }
                                        val onHeroClick = remember(
                                            album,
                                            sourceKey,
                                            boundsRef,
                                            editorialOverlay,
                                            onOpenAlbumWithAnchor,
                                            onOpenAlbum,
                                        ) {
                                            {
                                                val anchor = boundsRef.toAnchor(
                                                    sourceKey = sourceKey,
                                                    cornerRadiusDp = AmArtworkRadii.HeroCardDp,
                                                    editorialOverlay = editorialOverlay,
                                                )
                                                if (onOpenAlbumWithAnchor != null && anchor != null) {
                                                    onOpenAlbumWithAnchor(album, anchor)
                                                } else {
                                                    onOpenAlbum(album)
                                                }
                                            }
                                        }
                                        val onHeroPlay = remember(album, onPlayAlbumQuick) {
                                            { onPlayAlbumQuick(album, AlbumQuickPlayMode.PLAY_NOW) }
                                        }
                                        val onHeroLongPress: (Float, Rect) -> Unit = remember(
                                            album,
                                            sourceKey,
                                            editorialOverlay,
                                            heroBottomBlurEffect,
                                            colors.isDark,
                                            contextMenu,
                                            onPlayAlbumQuick,
                                            onOpenAlbum,
                                            onOpenAlbumWithAnchor,
                                            playlistActions,
                                            songActions,
                                            boundsRef,
                                        ) {
                                            { anchorY: Float, anchorBounds: Rect ->
                                                val artworkBounds = boundsRef.currentUnclippedBoundsInRoot() ?: anchorBounds
                                                val previewSubtitle = editorialOverlay.subtitle
                                                contextMenu?.showAlbumMenu(
                                                    album = album,
                                                    anchorYFraction = anchorY,
                                                    anchorBoundsInRoot = anchorBounds,
                                                    anchorId = sourceKey,
                                                    previewCard = AmContextMenuAlbumPreview(
                                                        title = album.title,
                                                        subtitle = previewSubtitle,
                                                        coverRequest = SubsonicCoverRequest.from(album, CoverArtTier.DETAIL_640),
                                                        sourceArtworkBoundsInRoot = artworkBounds,
                                                        sourceCornerRadiusDp = AmArtworkRadii.HeroCardDp,
                                                        openStartPressScale = MochiPressDefaults.Scale,
                                                        heroOverlayContent = { painter, _, _ ->
                                                            if (painter != null && heroBottomBlurEffect != null) {
                                                                HeroAlbumCardBottomBlurBackdrop(
                                                                    painter = painter,
                                                                    blurEffect = heroBottomBlurEffect,
                                                                    modifier = Modifier.fillMaxSize(),
                                                                )
                                                            }
                                                            HeroAlbumCardEditorialOverlay(
                                                                overlay = editorialOverlay,
                                                                onPlayClick = null,
                                                                hasBlurBackdrop = heroBottomBlurEffect != null && painter != null,
                                                                modifier = Modifier.align(Alignment.BottomCenter),
                                                            )
                                                        },
                                                        onPreviewClick = { liveArtworkBounds ->
                                                            val anchor = boundsRef.toAnchor(
                                                                sourceKey = sourceKey,
                                                                cornerRadiusDp = AmArtworkRadii.HeroCardDp,
                                                                editorialOverlay = editorialOverlay,
                                                            )?.withFloatingPreviewOpening(
                                                                liveArtworkBoundsInRoot = liveArtworkBounds,
                                                                cornerRadiusDp = AM_CONTEXT_MENU_PREVIEW_ARTWORK_CORNER_DP,
                                                                scrimAlpha = resolveAmContextMenuPreviewScrimAlpha(
                                                                    isDarkSurface = colors.isDark,
                                                                ),
                                                            )
                                                            if (onOpenAlbumWithAnchor != null && anchor != null) {
                                                                onOpenAlbumWithAnchor(album, anchor)
                                                                true
                                                            } else {
                                                                onOpenAlbum(album)
                                                                false
                                                            }
                                                        },
                                                    ),
                                                    onPlayNext = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_NEXT) },
                                                    onPlayLater = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_LATER) },
                                                    onOpenDetail = onOpenAlbum,
                                                    onToggleFavorite = songActions::toggleStarAlbum,
                                                    onAddToPlaylist = playlistActions::addAlbum,
                                                    onGoToArtists = songActions::goToArtists,
                                                )
                                            }
                                        }
                                        HeroAlbumCard(
                                            album = album,
                                            editorialOverlay = editorialOverlay,
                                            bottomBlurEffect = heroBottomBlurEffect,
                                            placeholderIcon = hoistedMusicalNotes,
                                            sourceKey = sourceKey,
                                            boundsRef = boundsRef,
                                            onClick = onHeroClick,
                                            onPlayClick = onHeroPlay,
                                            onLongPress = onHeroLongPress,
                                        )
                                    }

                                    is HomeShelfItem.Playlist -> {
                                        val playlist = item.playlist
                                        val sourceKey = "listen_now_hero_playlist_${playlist.id}"
                                        val boundsRef = remember(sourceKey) { AlbumTileBoundsRef() }
                                        val editorialOverlay = remember(item) { item.toHeroEditorialOverlay() }
                                        val onHeroClick = remember(playlist, onOpenPlaylist) {
                                            { onOpenPlaylist(playlist) }
                                        }
                                        val onHeroPlay = remember(playlist, onPlayPlaylistQuick) {
                                            { onPlayPlaylistQuick(playlist) }
                                        }
                                        val onHeroLongPress: (Float, Rect) -> Unit = remember(
                                            playlist,
                                            sourceKey,
                                            editorialOverlay,
                                            heroBottomBlurEffect,
                                            openPlaylistMenu,
                                            boundsRef,
                                        ) {
                                            { anchorY: Float, anchorBounds: Rect ->
                                                val artworkBounds = boundsRef.currentUnclippedBoundsInRoot() ?: anchorBounds
                                                openPlaylistMenu(
                                                    playlist,
                                                    sourceKey,
                                                    editorialOverlay.subtitle,
                                                    anchorY,
                                                    anchorBounds,
                                                    artworkBounds,
                                                    CoverArtTier.DETAIL_640,
                                                    AmArtworkRadii.HeroCardDp,
                                                ) { painter, _, _ ->
                                                    if (painter != null && heroBottomBlurEffect != null) {
                                                        HeroAlbumCardBottomBlurBackdrop(
                                                            painter = painter,
                                                            blurEffect = heroBottomBlurEffect,
                                                            modifier = Modifier.fillMaxSize(),
                                                        )
                                                    }
                                                    HeroAlbumCardEditorialOverlay(
                                                        overlay = editorialOverlay,
                                                        onPlayClick = null,
                                                        hasBlurBackdrop = heroBottomBlurEffect != null && painter != null,
                                                        playContentDescription = "播放歌单",
                                                        modifier = Modifier.align(Alignment.BottomCenter),
                                                    )
                                                }
                                            }
                                        }
                                        HeroPlaylistCard(
                                            playlist = playlist,
                                            editorialOverlay = editorialOverlay,
                                            bottomBlurEffect = heroBottomBlurEffect,
                                            placeholderIcon = hoistedMusicalNotes,
                                            sourceKey = sourceKey,
                                            boundsRef = boundsRef,
                                            onClick = onHeroClick,
                                            onPlayClick = onHeroPlay,
                                            onLongPress = onHeroLongPress,
                                        )
                                    }

                                    is HomeShelfItem.Podcast -> {
                                        val podcast = item.podcast
                                        val sourceKey = "listen_now_hero_podcast_${podcast.id}"
                                        val boundsRef = remember(sourceKey) { AlbumTileBoundsRef() }
                                        val editorialOverlay = remember(item) { item.toHeroEditorialOverlay() }
                                        val podcastIcon = WeiloMochiIcons.podcast(selected = false)
                                        HeroGenericArtworkCard(
                                            coverRequest = remember(podcast) {
                                                SubsonicCoverRequest.fromPodcast(podcast, CoverArtTier.DETAIL_640)
                                            },
                                            testTag = "hero_podcast_${podcast.id}",
                                            editorialOverlay = editorialOverlay,
                                            bottomBlurEffect = heroBottomBlurEffect,
                                            placeholderIcon = podcastIcon,
                                            sourceKey = sourceKey,
                                            boundsRef = boundsRef,
                                            playContentDescription = "播放最新播客",
                                            onClick = { onOpenPodcast(podcast) },
                                            onPlayClick = { onPlayPodcastLatest(podcast) },
                                            onLongPress = { anchorY, anchorBounds ->
                                                val artworkBounds = boundsRef.currentUnclippedBoundsInRoot() ?: anchorBounds
                                                openPodcastMenu(
                                                    podcast,
                                                    sourceKey,
                                                    editorialOverlay.subtitle,
                                                    anchorY,
                                                    anchorBounds,
                                                    artworkBounds,
                                                    CoverArtTier.DETAIL_640,
                                                    AmArtworkRadii.HeroCardDp,
                                                ) { painter, _, _ ->
                                                    if (painter != null && heroBottomBlurEffect != null) {
                                                        HeroAlbumCardBottomBlurBackdrop(
                                                            painter = painter,
                                                            blurEffect = heroBottomBlurEffect,
                                                            modifier = Modifier.fillMaxSize(),
                                                        )
                                                    }
                                                    HeroAlbumCardEditorialOverlay(
                                                        overlay = editorialOverlay,
                                                        onPlayClick = null,
                                                        hasBlurBackdrop = heroBottomBlurEffect != null && painter != null,
                                                        playContentDescription = "播放最新播客",
                                                        modifier = Modifier.align(Alignment.BottomCenter),
                                                    )
                                                }
                                            },
                                        )
                                    }

                                    is HomeShelfItem.SongItem -> {
                                        val song = item.song
                                        val sourceKey = "listen_now_hero_song_${song.id}"
                                        val boundsRef = remember(sourceKey) { AlbumTileBoundsRef() }
                                        val editorialOverlay = remember(item) { item.toHeroEditorialOverlay() }
                                        val triggerPlay = {
                                            if (song.isPodcastEpisode) onPlayPodcastEpisode(song) else onPlaySong(song)
                                        }
                                        HeroGenericArtworkCard(
                                            coverRequest = remember(song) {
                                                SubsonicCoverRequest.from(song, CoverArtTier.DETAIL_640)
                                            },
                                            testTag = "hero_song_${song.id}",
                                            editorialOverlay = editorialOverlay,
                                            bottomBlurEffect = heroBottomBlurEffect,
                                            placeholderIcon = hoistedMusicalNotes,
                                            sourceKey = sourceKey,
                                            boundsRef = boundsRef,
                                            playContentDescription = "播放曲目",
                                            onClick = triggerPlay,
                                            onPlayClick = triggerPlay,
                                            onLongPress = { anchorY, anchorBounds ->
                                                contextMenu?.showSongMenu(
                                                    song = song,
                                                    anchorYFraction = anchorY,
                                                    anchorBoundsInRoot = anchorBounds,
                                                    onPlayNext = songActions::playNext,
                                                    onPlayLater = songActions::playLater,
                                                    showQueueActions = true,
                                                    onToggleStar = songActions::toggleStar,
                                                    onAddToPlaylist = { playlistActions.add(listOf(it)) },
                                                    onGoToAlbum = songActions::goToAlbum,
                                                    onGoToPodcast = songActions::goToPodcast,
                                                    onGoToArtists = songActions::goToArtists,
                                                    onShowMediaInfo = songActions::showMediaInfo,
                                                )
                                            },
                                        )
                                    }

                                    is HomeShelfItem.ArtistItem -> {
                                        val artist = item.artist
                                        val sourceKey = "listen_now_hero_artist_${artist.id}"
                                        val boundsRef = remember(sourceKey) { AlbumTileBoundsRef() }
                                        val editorialOverlay = remember(item) { item.toHeroEditorialOverlay() }
                                        HeroGenericArtworkCard(
                                            coverRequest = remember(artist) {
                                                artist.coverArtId?.takeIf { it.isNotBlank() }?.let { artId ->
                                                    SubsonicCoverRequest(artist.serverId, artId, CoverArtTier.DETAIL_640)
                                                }
                                            },
                                            testTag = "hero_artist_${artist.id}",
                                            editorialOverlay = editorialOverlay,
                                            bottomBlurEffect = heroBottomBlurEffect,
                                            placeholderIcon = WeiloMochiIcons.people(selected = false),
                                            sourceKey = sourceKey,
                                            boundsRef = boundsRef,
                                            playContentDescription = "打开艺人",
                                            onClick = { onOpenArtist(artist) },
                                            onPlayClick = null,
                                            onLongPress = null,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            displaySections.forEach { section ->
                when (section) {
                    is ListenNowDisplaySection.Shelf -> {
                        val spec = section.spec
                        item(key = section.key, contentType = "home_shelf_carousel") {
                            HomeShelfHorizontalCarousel(
                                section = spec,
                                rowState = scrollStates.sectionState(spec.id),
                                onOpenAlbum = onOpenAlbum,
                                onOpenAlbumWithAnchor = onOpenAlbumWithAnchor,
                                onAlbumLongPress = openCarouselAlbumMenu,
                                onOpenPlaylist = onOpenPlaylist,
                                onPlaylistLongPress = openCarouselPlaylistMenu,
                                onOpenPodcast = onOpenPodcast,
                                onPodcastLongPress = openCarouselPodcastMenu,
                                onPlaySong = { song ->
                                    if (song.isPodcastEpisode) onPlayPodcastEpisode(song) else onPlaySong(song)
                                },
                                onSongLongPress = { song, anchorY, anchorBounds ->
                                    contextMenu?.showSongMenu(
                                        song = song,
                                        anchorYFraction = anchorY,
                                        anchorBoundsInRoot = anchorBounds,
                                        onPlayNext = songActions::playNext,
                                        onPlayLater = songActions::playLater,
                                        showQueueActions = true,
                                        onToggleStar = songActions::toggleStar,
                                        onAddToPlaylist = { playlistActions.add(listOf(it)) },
                                        onGoToAlbum = songActions::goToAlbum,
                                        onGoToPodcast = songActions::goToPodcast,
                                        onGoToArtists = songActions::goToArtists,
                                        onShowMediaInfo = songActions::showMediaInfo,
                                    )
                                },
                                onOpenArtist = onOpenArtist,
                            )
                        }
                    }
                }
            }

            if (activeServer.isPlugin && dailyRecommendationsHeroCard == null && displayedHeroItems.isEmpty() && displaySections.isEmpty() && !isRefreshing) {
                item(key = "plugin_home_empty", contentType = "plugin_home_empty") {
                    val homeError = pluginHomeError
                    MochiEmptyState(
                        title = if (homeError != null) {
                            stringResource(R.string.plugin_home_error_title)
                        } else {
                            stringResource(R.string.plugin_home_empty_title)
                        },
                        message = homeError?.message ?: stringResource(R.string.plugin_home_empty_body),
                        icon = {
                            WeiloMochiIcon(
                                spec = if (homeError != null) WeiloMochiIcons.AlertCircle else WeiloMochiIcons.ExtensionPuzzle,
                                size = 40.dp,
                                tint = colors.labelTertiary,
                            )
                        },
                        action = {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                val remediation = homeError?.remediation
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
                                        modifier = Modifier.testTag("plugin_home_remediate_btn"),
                                    ) {
                                        Text(
                                            text = actionLabel,
                                            style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                                            color = colors.onBrandPrimary,
                                        )
                                    }
                                }
                                WeiloMochiButton(
                                    onClick = onRefresh,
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
                        modifier = Modifier
                            .padding(top = 48.dp)
                            .testTag("plugin_home_empty_state"),
                    )
                }
            }
        }

        ListenNowPinnedTopBar(
            collapseState = collapseState,
            backdrop = topBarBackdrop,
            canSampleBackdrop = { topBarBackdropEnabled },
            onGlassVisibleChanged = { isTopBarGlassVisible = it },
            modifier = Modifier
                .align(Alignment.TopCenter)
                .albumZoomSourceTopChrome(homeTopChromeKey),
        )

        MochiRefreshIndicator(
            state = refreshState,
            color = colors.brandPrimary,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = AmTopChromeMetrics.TopOffset),
        )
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
    backdrop: LiquidBackdrop,
    canSampleBackdrop: () -> Boolean,
    onGlassVisibleChanged: ((Boolean) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    AmPinnedGlassTopBar(
        title = "主页",
        visible = collapseState.isPinned,
        modifier = modifier,
        backdrop = backdrop,
        canSampleBackdrop = canSampleBackdrop,
        onGlassVisibleChanged = onGlassVisibleChanged,
        useProgressiveScrim = true,
        showCollapsedTitle = false,
    )
}

/**
 * Ordered content carousels below "为你精选" on the Home ("主页") screen.
 * Recently Played (`RECENT_ALBUMS`, containing strictly Albums & Playlists) sits directly under
 * the Hero carousel, followed by Recently Added (`NEWEST`) and the remaining discovery shelves.
 */
internal enum class ListenNowSection {
    RECENT_ALBUMS,
    NEWEST,
    FREQUENT,
    STARRED,
    RANDOM,
}

internal fun resolveListenNowSectionOrder(
    hasRecentItems: Boolean,
    hasNewestAlbums: Boolean,
    hasFrequentAlbums: Boolean,
    hasStarredAlbums: Boolean,
    hasRandomAlbums: Boolean,
): List<ListenNowSection> = buildList(capacity = 5) {
    if (hasRecentItems) add(ListenNowSection.RECENT_ALBUMS)
    if (hasNewestAlbums) add(ListenNowSection.NEWEST)
    if (hasFrequentAlbums) add(ListenNowSection.FREQUENT)
    if (hasStarredAlbums) add(ListenNowSection.STARRED)
    if (hasRandomAlbums) add(ListenNowSection.RANDOM)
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
    val avatarInteractionSource = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .size(buttonSize)
            .testTag("open_settings_avatar")
            .semantics { contentDescription = "打开设置中心" }
            .weiloCardPressFeedback(shape = CircleShape)
            .clip(CircleShape)
            .background(
                Brush.linearGradient(
                    colors = listOf(colors.brandPrimary, Color(0xFFFF6A7D)),
                ),
                CircleShape,
            )
            .clickable(
                interactionSource = avatarInteractionSource,
                indication = null,
                onClick = onClick,
            ),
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

private const val HERO_CARD_WIDTH_DP: Float = 272f
private const val HERO_CARD_HEIGHT_DP: Float = 320f
internal const val HERO_CARD_ASPECT_RATIO: Float = HERO_CARD_WIDTH_DP / HERO_CARD_HEIGHT_DP

private val HeroCardShape get() = AmHardwareShapes.HeroCard
private val HomeArtworkCardShape get() = AmHardwareShapes.GridCard

/**
 * Strip-local `BlendMode.DstIn` feather mask for [HeroAlbumCardBottomBlurBackdrop].
 * Inside the bottom 54% strip (`y ∈ [0.46H, 1.00H]`), keeps `alpha = 0f` across the top `22%`
 * (`~38dp >= 3.8×10dp` blur radius) so `Shader.TileMode.CLAMP` never produces a horizontal seam,
 * then feathers with `MochiSmoothGradient.smoothstep` S-curve stops into full blur behind the
 * bottom ~1/4 editorial metadata row.
 */
internal val HeroEditorialBottomBlurMaskBrush: Brush = run {
    val rampStart = HERO_BOTTOM_BLUR_MASK_ONSET_LOCAL_FRACTION
    val rampEnd = 0.70f
    val rampSteps = 12
    val stops = ArrayList<Pair<Float, Color>>(rampSteps + 3).apply {
        add(0.00f to Color.Transparent)
        for (i in 0..rampSteps) {
            val t = i / rampSteps.toFloat()
            val pos = rampStart + (rampEnd - rampStart) * t
            add(pos to Color.Black.copy(alpha = MochiSmoothGradient.smoothstep(t)))
        }
        add(1.00f to Color.Black)
    }
    Brush.verticalGradient(colorStops = stops.toTypedArray())
}

private val HeroEditorialScrimBrushWithBlur: Brush = MochiSmoothGradient.vertical(
    from = Color.Transparent,
    to = Color.Black.copy(alpha = 0.68f),
    startY = 0f,
    endY = Float.POSITIVE_INFINITY,
)
private val HeroEditorialScrimBrushNoBlur: Brush = MochiSmoothGradient.vertical(
    from = Color.Transparent,
    to = Color.Black.copy(alpha = 0.86f),
    startY = 0f,
    endY = Float.POSITIVE_INFINITY,
)

private class HeroBlurStripCacheState {
    var widthPx: Int = 0
    var heightPx: Int = 0
    var painter: Painter? = null
    var blurEffect: RenderEffect? = null
    var intrinsicSize: Size = Size.Unspecified
    var halfWidthPx: Int = 0
    var halfStripHeightPx: Int = 0
    var stripHeightPx: Int = 0
    var isValid: Boolean = false
}

/**
 * Shared pixel-identical bottom editorial Gaussian blur strip used by both resting [HeroAlbumCard]
 * and `AlbumZoomTransitionHost` Sub-layer C3.
 *
 * Pre-renders the `0.5x` Nyquist-exact blurred + `DstIn`-feathered bottom strip ONCE per cover
 * load into a hardware-cached offscreen [androidx.compose.ui.graphics.layer.GraphicsLayer] (with
 * zero `BoxWithConstraints` subcomposition), so every 120Hz horizontal/vertical scroll frame blits
 * a single cached GPU texture with zero live blur or `DstIn` shader overhead.
 */
@Composable
internal fun HeroAlbumCardBottomBlurBackdrop(
    painter: Painter,
    blurEffect: RenderEffect?,
    modifier: Modifier = Modifier,
) {
    if (blurEffect == null) return
    val blurSourceLayer = rememberGraphicsLayer()
    val maskedStripLayer = rememberGraphicsLayer()
    val cacheState = remember { HeroBlurStripCacheState() }
    Box(
        modifier = modifier
            .fillMaxSize()
            .drawBehind {
                val fullWidthPx = size.width.roundToInt()
                val fullHeightPx = size.height.roundToInt()
                if (fullWidthPx <= 0 || fullHeightPx <= 0) return@drawBehind
                val intrinsic = painter.intrinsicSize
                if (
                    !cacheState.isValid ||
                    cacheState.widthPx != fullWidthPx ||
                    cacheState.heightPx != fullHeightPx ||
                    cacheState.painter !== painter ||
                    cacheState.blurEffect !== blurEffect ||
                    cacheState.intrinsicSize != intrinsic
                ) {
                    val stripLayout = computeHeroBottomBlurStripLayout(fullHeightPx = fullHeightPx)
                    val halfW = (fullWidthPx * HERO_EDITORIAL_BLUR_DOWNSCALE)
                        .roundToInt()
                        .coerceAtLeast(1)
                    val halfFullH = (fullHeightPx * HERO_EDITORIAL_BLUR_DOWNSCALE)
                        .roundToInt()
                        .coerceAtLeast(1)
                    val halfStripH = (stripLayout.stripHeightPx * HERO_EDITORIAL_BLUR_DOWNSCALE)
                        .roundToInt()
                        .coerceAtLeast(1)
                    val halfChildOffsetY = stripLayout.childOffsetYPx * HERO_EDITORIAL_BLUR_DOWNSCALE

                    val dstSize = Size(halfW.toFloat(), halfFullH.toFloat())
                    val scaleFactor = if (intrinsic.isSpecified && intrinsic.width > 0f && intrinsic.height > 0f) {
                        ContentScale.Crop.computeScaleFactor(intrinsic, dstSize)
                    } else {
                        ScaleFactor(1f, 1f)
                    }
                    val drawW = if (intrinsic.isSpecified && intrinsic.width > 0f) {
                        intrinsic.width * scaleFactor.scaleX
                    } else {
                        dstSize.width
                    }
                    val drawH = if (intrinsic.isSpecified && intrinsic.height > 0f) {
                        intrinsic.height * scaleFactor.scaleY
                    } else {
                        dstSize.height
                    }
                    val dx = (dstSize.width - drawW) * 0.5f
                    val dy = halfChildOffsetY + (dstSize.height - drawH) * 0.5f

                    blurSourceLayer.compositingStrategy = LayerCompositingStrategy.Offscreen
                    blurSourceLayer.clip = true
                    blurSourceLayer.renderEffect = blurEffect
                    blurSourceLayer.record(size = IntSize(halfW, halfStripH)) {
                        with(painter) {
                            translate(left = dx, top = dy) {
                                draw(size = Size(drawW, drawH))
                            }
                        }
                    }

                    maskedStripLayer.compositingStrategy = LayerCompositingStrategy.Offscreen
                    maskedStripLayer.record(size = IntSize(halfW, halfStripH)) {
                        drawLayer(blurSourceLayer)
                        drawRect(
                            brush = HeroEditorialBottomBlurMaskBrush,
                            blendMode = BlendMode.DstIn,
                        )
                    }

                    cacheState.widthPx = fullWidthPx
                    cacheState.heightPx = fullHeightPx
                    cacheState.painter = painter
                    cacheState.blurEffect = blurEffect
                    cacheState.intrinsicSize = intrinsic
                    cacheState.halfWidthPx = halfW
                    cacheState.halfStripHeightPx = halfStripH
                    cacheState.stripHeightPx = stripLayout.stripHeightPx
                    cacheState.isValid = true
                }

                if (cacheState.isValid && cacheState.halfWidthPx > 0 && cacheState.halfStripHeightPx > 0) {
                    val topY = (size.height - cacheState.stripHeightPx.toFloat()).coerceAtLeast(0f)
                    translate(left = 0f, top = topY) {
                        scale(
                            scaleX = size.width / cacheState.halfWidthPx.toFloat(),
                            scaleY = cacheState.stripHeightPx.toFloat() / cacheState.halfStripHeightPx.toFloat(),
                            pivot = Offset.Zero,
                        ) {
                            drawLayer(maskedStripLayer)
                        }
                    }
                }
            },
    )
}

@Composable
private fun HeroAlbumCard(
    album: Album,
    editorialOverlay: AlbumZoomEditorialOverlay,
    bottomBlurEffect: RenderEffect?,
    placeholderIcon: ImageVector,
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
                SingletonImageLoader.get(context).memoryCache
                    ?.get(MemoryCache.Key(coverRequest.stableCacheKey)) != null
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
    var loadedCoverPainter by remember(coverRequest) { mutableStateOf<Painter?>(null) }
    val coverPainter = rememberAsyncImagePainter(
        model = imageRequest,
        contentScale = ContentScale.Crop,
        onSuccess = { state ->
            isCoverLoaded = true
            loadedCoverPainter = state.painter
            zoomController?.registerSourceCoverPainter(sourceKey, state.painter)
        },
        onError = {
            isCoverLoaded = false
            loadedCoverPainter = null
            zoomController?.registerSourceCoverPainter(sourceKey, null)
        },
    )
    // Seamless full-bleed cover card without redundant outer border (eliminates top hairline seam).
    // amContextMenuAnchorTrigger wraps press feedback, clip, and background so hiding the source
    // slot during floating-preview lift never leaves an exposed artworkPlaceholder slab behind.
    Box(
        modifier = Modifier
            .width(HERO_CARD_WIDTH_DP.dp)
            .height(HERO_CARD_HEIGHT_DP.dp)
            .albumZoomSourceArtwork(sourceKey = sourceKey, boundsRef = boundsRef)
            .amContextMenuAnchorTrigger(
                onTap = onClick,
                anchorId = sourceKey,
                onOpenMenu = onLongPress,
            )
            .weiloCardPressFeedback(shape = HeroCardShape, follow = 0.dp)
            .clip(HeroCardShape)
            .background(colors.artworkPlaceholder, HeroCardShape),
    ) {
        if (!isCoverLoaded) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clearAndSetSemantics {},
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    painter = rememberVectorPainter(placeholderIcon),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(colors.labelTertiary),
                    modifier = Modifier.size(54.dp),
                )
            }
        }
        val blurBackdropPainter = loadedCoverPainter ?: coverPainter.takeIf { isMemoryCached }
        if (imageRequest != null) {
            Image(
                painter = coverPainter,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            if (blurBackdropPainter != null) {
                HeroAlbumCardBottomBlurBackdrop(
                    painter = blurBackdropPainter,
                    blurEffect = bottomBlurEffect,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        HeroAlbumCardEditorialOverlay(
            overlay = editorialOverlay,
            onPlayClick = onPlayClick,
            hasBlurBackdrop = bottomBlurEffect != null && blurBackdropPainter != null,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}

@Composable
private fun HeroPlaylistCard(
    playlist: Playlist,
    editorialOverlay: AlbumZoomEditorialOverlay,
    bottomBlurEffect: RenderEffect?,
    placeholderIcon: ImageVector,
    sourceKey: String,
    boundsRef: AlbumTileBoundsRef,
    onClick: () -> Unit,
    onPlayClick: () -> Unit,
    onLongPress: (Float, Rect) -> Unit,
) {
    val colors = AmTheme.colors
    val context = LocalContext.current
    val customCoverPath = LocalCustomArtworkState.current
        .playlistCoverPath(playlist.serverId, playlist.id)
        ?.takeIf { it.isNotBlank() }
    var customCoverFailed by remember(customCoverPath) { mutableStateOf(false) }
    val activeCustomPath = customCoverPath.takeUnless { customCoverFailed }
    val coverRequest = remember(playlist) {
        SubsonicCoverRequest.from(playlist, CoverArtTier.DETAIL_640)
    }
    val cacheKey = remember(activeCustomPath, coverRequest) {
        when {
            activeCustomPath != null -> "custom_artwork:${CoverArtTier.DETAIL_640.name}:$activeCustomPath"
            coverRequest != null -> coverRequest.stableCacheKey
            else -> null
        }
    }
    val isMemoryCached = remember(context, cacheKey) {
        if (cacheKey == null) {
            false
        } else {
            runCatching {
                SingletonImageLoader.get(context).memoryCache
                    ?.get(MemoryCache.Key(cacheKey)) != null
            }.getOrDefault(false)
        }
    }
    val imageRequest = remember(context, activeCustomPath, coverRequest, cacheKey, isMemoryCached) {
        when {
            activeCustomPath != null -> ImageRequest.Builder(context)
                .data(File(activeCustomPath))
                .memoryCacheKey(cacheKey)
                .crossfade(0)
                .build()
            coverRequest != null -> coverRequest.toCoilImageRequest(
                context = context,
                crossfadeMillis = if (isMemoryCached) 0 else 180,
            )
            else -> null
        }
    }
    var isCoverLoaded by remember(cacheKey) { mutableStateOf(isMemoryCached) }
    var loadedCoverPainter by remember(cacheKey) { mutableStateOf<Painter?>(null) }
    val coverPainter = rememberAsyncImagePainter(
        model = imageRequest,
        contentScale = ContentScale.Crop,
        onSuccess = { state ->
            isCoverLoaded = true
            loadedCoverPainter = state.painter
        },
        onError = {
            isCoverLoaded = false
            loadedCoverPainter = null
            if (activeCustomPath != null) {
                customCoverFailed = true
            }
        },
    )

    Box(
        modifier = Modifier
            .width(HERO_CARD_WIDTH_DP.dp)
            .height(HERO_CARD_HEIGHT_DP.dp)
            .testTag("hero_playlist_${playlist.id}")
            .albumZoomSourceArtwork(sourceKey = sourceKey, boundsRef = boundsRef)
            .amContextMenuAnchorTrigger(
                onTap = onClick,
                anchorId = sourceKey,
                onOpenMenu = onLongPress,
            )
            .weiloCardPressFeedback(shape = HeroCardShape, follow = 0.dp)
            .clip(HeroCardShape)
            .background(colors.artworkPlaceholder, HeroCardShape),
    ) {
        if (!isCoverLoaded) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clearAndSetSemantics {},
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    painter = rememberVectorPainter(placeholderIcon),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(colors.labelTertiary),
                    modifier = Modifier.size(54.dp),
                )
            }
        }
        val blurBackdropPainter = loadedCoverPainter ?: coverPainter.takeIf { isMemoryCached }
        if (imageRequest != null) {
            Image(
                painter = coverPainter,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            if (blurBackdropPainter != null) {
                HeroAlbumCardBottomBlurBackdrop(
                    painter = blurBackdropPainter,
                    blurEffect = bottomBlurEffect,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        HeroAlbumCardEditorialOverlay(
            overlay = editorialOverlay,
            onPlayClick = onPlayClick,
            hasBlurBackdrop = bottomBlurEffect != null && blurBackdropPainter != null,
            playContentDescription = "播放歌单",
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}

@Composable
private fun HeroGenericArtworkCard(
    coverRequest: SubsonicCoverRequest?,
    testTag: String,
    editorialOverlay: AlbumZoomEditorialOverlay,
    bottomBlurEffect: RenderEffect?,
    placeholderIcon: ImageVector,
    sourceKey: String,
    boundsRef: AlbumTileBoundsRef,
    playContentDescription: String,
    onClick: () -> Unit,
    onPlayClick: (() -> Unit)?,
    onLongPress: ((Float, Rect) -> Unit)?,
) {
    val colors = AmTheme.colors
    val context = LocalContext.current
    val cacheKey = coverRequest?.stableCacheKey
    val isMemoryCached = remember(context, cacheKey) {
        if (cacheKey == null) {
            false
        } else {
            runCatching {
                SingletonImageLoader.get(context).memoryCache
                    ?.get(MemoryCache.Key(cacheKey)) != null
            }.getOrDefault(false)
        }
    }
    val imageRequest = remember(context, coverRequest, isMemoryCached) {
        coverRequest?.toCoilImageRequest(
            context = context,
            crossfadeMillis = if (isMemoryCached) 0 else 180,
        )
    }
    var isCoverLoaded by remember(cacheKey) { mutableStateOf(isMemoryCached) }
    var loadedCoverPainter by remember(cacheKey) { mutableStateOf<Painter?>(null) }
    val coverPainter = rememberAsyncImagePainter(
        model = imageRequest,
        contentScale = ContentScale.Crop,
        onSuccess = { state ->
            isCoverLoaded = true
            loadedCoverPainter = state.painter
        },
        onError = {
            isCoverLoaded = false
            loadedCoverPainter = null
        },
    )
    val tapModifier = if (onLongPress != null) {
        Modifier.amContextMenuAnchorTrigger(
            onTap = onClick,
            anchorId = sourceKey,
            onOpenMenu = onLongPress,
        )
    } else {
        val interaction = remember { MutableInteractionSource() }
        Modifier.clickable(
            interactionSource = interaction,
            indication = null,
            onClick = onClick,
        )
    }
    Box(
        modifier = Modifier
            .width(HERO_CARD_WIDTH_DP.dp)
            .height(HERO_CARD_HEIGHT_DP.dp)
            .testTag(testTag)
            .albumZoomSourceArtwork(sourceKey = sourceKey, boundsRef = boundsRef)
            .then(tapModifier)
            .weiloCardPressFeedback(shape = HeroCardShape, follow = 0.dp)
            .clip(HeroCardShape)
            .background(colors.artworkPlaceholder, HeroCardShape),
    ) {
        if (!isCoverLoaded) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clearAndSetSemantics {},
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    painter = rememberVectorPainter(placeholderIcon),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(colors.labelTertiary),
                    modifier = Modifier.size(54.dp),
                )
            }
        }
        val blurBackdropPainter = loadedCoverPainter ?: coverPainter.takeIf { isMemoryCached }
        if (imageRequest != null) {
            Image(
                painter = coverPainter,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            if (blurBackdropPainter != null) {
                HeroAlbumCardBottomBlurBackdrop(
                    painter = blurBackdropPainter,
                    blurEffect = bottomBlurEffect,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        HeroAlbumCardEditorialOverlay(
            overlay = editorialOverlay,
            onPlayClick = onPlayClick,
            hasBlurBackdrop = bottomBlurEffect != null && blurBackdropPainter != null,
            playContentDescription = playContentDescription,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}

@Composable
internal fun DailyRecommendationsHeroCard(
    leadSong: Song?,
    eyebrow: String,
    title: String,
    subtitle: String,
    bottomBlurEffect: RenderEffect?,
    placeholderIcon: ImageVector,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onPlayClick: (() -> Unit)? = null,
    openClickLabel: String = stringResource(R.string.daily_recommendations_open),
    playContentDescription: String = stringResource(R.string.daily_recommendations_play_label),
) {
    val colors = AmTheme.colors
    val context = LocalContext.current
    val coverRequest = remember(leadSong) {
        leadSong?.let { SubsonicCoverRequest.from(it, CoverArtTier.DETAIL_640) }
    }
    val isMemoryCached = remember(context, coverRequest) {
        if (coverRequest == null) {
            false
        } else {
            runCatching {
                SingletonImageLoader.get(context).memoryCache
                    ?.get(MemoryCache.Key(coverRequest.stableCacheKey)) != null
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
    var loadedCoverPainter by remember(coverRequest) { mutableStateOf<Painter?>(null) }
    val coverPainter = rememberAsyncImagePainter(
        model = imageRequest,
        contentScale = ContentScale.Crop,
        onSuccess = { state ->
            isCoverLoaded = true
            loadedCoverPainter = state.painter
        },
        onError = {
            isCoverLoaded = false
            loadedCoverPainter = null
        },
    )
    val editorialOverlay = remember(eyebrow, title, subtitle) {
        AlbumZoomEditorialOverlay(
            genreLabel = eyebrow,
            title = title,
            subtitle = subtitle,
        )
    }
    val editorialPlaceholderBrush = remember(colors.brandPrimary) {
        Brush.verticalGradient(
            colors = listOf(
                colors.brandPrimary.copy(alpha = 0.42f).compositeOver(Color(0xFF1A1A20)),
                colors.brandPrimary.copy(alpha = 0.16f).compositeOver(Color(0xFF141418)),
                Color(0xFF0E0E12),
            ),
        )
    }
    val cardInteractionSource = remember { MutableInteractionSource() }
    val effectivePlayClick = onPlayClick.takeIf { enabled && leadSong != null }

    Box(
        modifier = modifier
            .width(272.dp)
            .height(320.dp)
            .testTag("daily_recommendations_home_card")
            .weiloCardPressFeedback(shape = HeroCardShape, enabled = enabled)
            .clip(HeroCardShape)
            .background(editorialPlaceholderBrush, HeroCardShape)
            .clickable(
                interactionSource = cardInteractionSource,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClickLabel = openClickLabel,
                onClick = onOpen,
            ),
    ) {
        if (leadSong == null || !isCoverLoaded) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(bottom = 52.dp)
                    .clearAndSetSemantics {},
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    painter = rememberVectorPainter(placeholderIcon),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(Color.White.copy(alpha = 0.42f)),
                    modifier = Modifier.size(54.dp),
                )
            }
        }
        val blurBackdropPainter = if (leadSong != null) {
            loadedCoverPainter ?: coverPainter.takeIf { isMemoryCached }
        } else {
            null
        }
        if (imageRequest != null) {
            Image(
                painter = coverPainter,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            if (blurBackdropPainter != null) {
                HeroAlbumCardBottomBlurBackdrop(
                    painter = blurBackdropPainter,
                    blurEffect = bottomBlurEffect,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        HeroAlbumCardEditorialOverlay(
            overlay = editorialOverlay,
            onPlayClick = effectivePlayClick,
            hasBlurBackdrop = bottomBlurEffect != null && blurBackdropPainter != null,
            showPlayButton = effectivePlayClick != null,
            playContentDescription = playContentDescription,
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
    showPlayButton: Boolean = true,
    playContentDescription: String = "播放专辑",
) {
    val typography = AmTheme.typography
    val genreStyle = remember(typography) {
        typography.badgeMicro.copy(color = Color.White.copy(alpha = 0.72f))
    }
    val titleStyle = remember(typography) {
        typography.title3.copy(color = Color.White)
    }
    val subtitleStyle = remember(typography) {
        typography.subhead.copy(color = Color.White.copy(alpha = 0.78f))
    }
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
            Column(
                modifier = Modifier
                    .weight(1f)
                    .semantics(mergeDescendants = true) {},
            ) {
                if (overlay.genreLabel.isNotBlank()) {
                    BasicText(
                        text = overlay.genreLabel,
                        style = genreStyle,
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                }
                BasicText(
                    text = overlay.title,
                    style = titleStyle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                BasicText(
                    text = overlay.subtitle,
                    style = subtitleStyle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (showPlayButton) {
                Spacer(modifier = Modifier.width(10.dp))
                if (onPlayClick != null) {
                    LiquidGlassCircleButton(
                        onClick = onPlayClick,
                        contentDescription = playContentDescription,
                        size = 36.dp,
                        style = LiquidGlassStyle.ON_ARTWORK,
                        tintColor = Color.White.copy(alpha = 0.22f),
                        backdrop = null,
                    ) {
                        Image(
                            painter = rememberVectorPainter(AmIcons.Play),
                            contentDescription = null,
                            colorFilter = ColorFilter.tint(Color.White),
                            modifier = Modifier
                                .size(15.dp)
                                .offset(x = 1.dp),
                        )
                    }
                } else {
                    val env = LocalLiquidGlassEnvironment.current
                    val glassPalette = LocalLiquidGlassPalette.current
                    val highlightTuning = LocalLiquidGlassTuning.current.pressHighlight
                    val buttonTints = remember(glassPalette, env.isDark, env.defaultBrandAccent) {
                        resolveDynamicButtonTints(
                            style = LiquidGlassStyle.ON_ARTWORK,
                            tintColor = Color.White.copy(alpha = 0.22f),
                            palette = glassPalette,
                            isDark = env.isDark,
                            defaultBrandAccent = env.defaultBrandAccent,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .drawWithContent {
                                if (buttonTints.secondaryScrim.alpha > 0.001f) {
                                    drawRect(color = buttonTints.secondaryScrim)
                                }
                                drawRect(color = buttonTints.primaryFill)
                                drawContent()
                                drawDualContrastGlassContour(
                                    shape = CircleShape,
                                    isLightSurface = false,
                                    edgeBoost = 0f,
                                    tuning = highlightTuning,
                                    lightSurfaceWeight = 0f,
                                )
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Image(
                            painter = rememberVectorPainter(AmIcons.Play),
                            contentDescription = null,
                            colorFilter = ColorFilter.tint(Color.White),
                            modifier = Modifier
                                .size(15.dp)
                                .offset(x = 1.dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Script-invariant vertical layout metrics for horizontal Home carousels ([HomeShelfHorizontalCarousel]
 * and [RecentSongsCarousel]).
 *
 * Locking single-line text metrics (`includeFontPadding = false`, [LineHeightStyle.Trim.None],
 * [LineHeightStyle.Mode.Tight]) together with explicit per-slot and carousel-row heights keeps the
 * `LazyRow` cross-axis height constant regardless of whether visible cards use Latin or taller CJK
 * fallback fonts.
 */
@Immutable
internal data class HomeCarouselCardLayoutMetrics(
    val coverSize: Dp,
    val verticalSpacing: Dp,
    val titleSlotHeight: Dp,
    val artistSlotHeight: Dp,
    val rowHeight: Dp,
)

internal object HomeCarouselCardSpec {
    val AlbumCoverSize: Dp = 156.dp
    val RecentSongCoverSize: Dp = 136.dp
    val VerticalSpacing: Dp = 6.dp
    private val FallbackTitleLineHeight: TextUnit = 19.sp
    private val FallbackArtistLineHeight: TextUnit = 16.sp

    val TextPlatformStyle: PlatformTextStyle = PlatformTextStyle(includeFontPadding = false)
    val TextLineHeightStyle: LineHeightStyle = LineHeightStyle(
        alignment = LineHeightStyle.Alignment.Center,
        trim = LineHeightStyle.Trim.None,
        mode = LineHeightStyle.Mode.Tight,
    )

    fun resolveTitleTextStyle(
        baseStyle: TextStyle,
        color: Color,
    ): TextStyle = baseStyle.copy(
        fontWeight = FontWeight.Medium,
        color = color,
        platformStyle = TextPlatformStyle,
        lineHeightStyle = TextLineHeightStyle,
    )

    fun resolveArtistTextStyle(
        baseStyle: TextStyle,
        color: Color,
    ): TextStyle = baseStyle.copy(
        color = color,
        platformStyle = TextPlatformStyle,
        lineHeightStyle = TextLineHeightStyle,
    )

    fun computeMetrics(
        coverSize: Dp,
        titleLineHeight: TextUnit,
        artistLineHeight: TextUnit,
        density: Density,
        verticalSpacing: Dp = VerticalSpacing,
    ): HomeCarouselCardLayoutMetrics = with(density) {
        val safeTitleLineHeight = if (titleLineHeight.isSp) titleLineHeight else FallbackTitleLineHeight
        val safeArtistLineHeight = if (artistLineHeight.isSp) artistLineHeight else FallbackArtistLineHeight
        val coverPx = coverSize.roundToPx()
        val spacingPx = verticalSpacing.roundToPx()
        val titleSlotPx = ceil(safeTitleLineHeight.toPx()).toInt().coerceAtLeast(1)
        val artistSlotPx = ceil(safeArtistLineHeight.toPx()).toInt().coerceAtLeast(1)
        val rowHeightPx = coverPx + spacingPx + titleSlotPx + spacingPx + artistSlotPx
        HomeCarouselCardLayoutMetrics(
            coverSize = coverSize,
            verticalSpacing = verticalSpacing,
            titleSlotHeight = titleSlotPx.toDp(),
            artistSlotHeight = artistSlotPx.toDp(),
            rowHeight = rowHeightPx.toDp(),
        )
    }
}

@Composable
private fun HomeCarouselSingleLineText(
    text: String,
    style: TextStyle,
    slotHeight: Dp,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(slotHeight),
        contentAlignment = Alignment.CenterStart,
    ) {
        BasicText(
            text = text,
            style = style,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                .wrapContentHeight(
                    align = Alignment.CenterVertically,
                    unbounded = true,
                ),
        )
    }
}

@Composable
private fun HomeShelfHorizontalCarousel(
    section: HomeSectionSpec,
    rowState: LazyListState,
    onOpenAlbum: (Album) -> Unit,
    onOpenAlbumWithAnchor: ((Album, AlbumZoomAnchor) -> Unit)? = null,
    onAlbumLongPress: (Album, Float, Rect, Rect, (Rect) -> Boolean) -> Unit,
    onOpenPlaylist: (Playlist) -> Unit,
    onPlaylistLongPress: (Playlist, String, String, Float, Rect, Rect) -> Unit,
    onOpenPodcast: (Podcast) -> Unit = {},
    onPodcastLongPress: (Podcast, String, String, Float, Rect, Rect) -> Unit = { _, _, _, _, _, _ -> },
    onPlaySong: (Song) -> Unit = {},
    onSongLongPress: (Song, Float, Rect) -> Unit = { _, _, _ -> },
    onOpenArtist: (Artist) -> Unit = {},
) {
    val colors = AmTheme.colors
    val typography = AmTheme.typography
    val density = LocalDensity.current
    val sectionTitleStyle = remember(typography, colors.labelPrimary) {
        typography.title2.copy(color = colors.labelPrimary)
    }
    val sectionSubtitleStyle = remember(typography, colors.labelSecondary) {
        typography.subhead.copy(color = colors.labelSecondary)
    }
    val cardTitleStyle = remember(typography, colors.labelPrimary) {
        HomeCarouselCardSpec.resolveTitleTextStyle(typography.subhead, colors.labelPrimary)
    }
    val cardArtistStyle = remember(typography, colors.labelSecondary) {
        HomeCarouselCardSpec.resolveArtistTextStyle(typography.caption1, colors.labelSecondary)
    }
    val cardMetrics = remember(density, cardTitleStyle.lineHeight, cardArtistStyle.lineHeight) {
        HomeCarouselCardSpec.computeMetrics(
            coverSize = HomeCarouselCardSpec.AlbumCoverSize,
            titleLineHeight = cardTitleStyle.lineHeight,
            artistLineHeight = cardArtistStyle.lineHeight,
            density = density,
        )
    }
    val placeholderIcon = WeiloMochiIcons.musicalNotes(selected = false)
    val podcastPlaceholderIcon = WeiloMochiIcons.podcast(selected = false)
    val cardPlaceholder: @Composable () -> Unit = remember(placeholderIcon, colors.labelTertiary) {
        {
            Image(
                painter = rememberVectorPainter(placeholderIcon),
                contentDescription = null,
                colorFilter = ColorFilter.tint(colors.labelTertiary),
                modifier = Modifier
                    .size(28.dp)
                    .clearAndSetSemantics {},
            )
        }
    }
    val podcastCardPlaceholder: @Composable () -> Unit = remember(podcastPlaceholderIcon, colors.labelTertiary) {
        {
            Image(
                painter = rememberVectorPainter(podcastPlaceholderIcon),
                contentDescription = null,
                colorFilter = ColorFilter.tint(colors.labelTertiary),
                modifier = Modifier
                    .size(28.dp)
                    .clearAndSetSemantics {},
            )
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(
            modifier = Modifier.padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            BasicText(
                text = section.title,
                style = sectionTitleStyle,
            )
            val sectionSub = section.subtitle?.trim().orEmpty()
            if (sectionSub.isNotEmpty()) {
                BasicText(
                    text = sectionSub,
                    style = sectionSubtitleStyle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        val rowOverscroll = rememberMochiOverscrollEffect()
        LazyRow(
            state = rowState,
            overscrollEffect = rowOverscroll,
            modifier = Modifier
                .height(cardMetrics.rowHeight)
                .mochiContainedScroll(rowOverscroll),
            contentPadding = PaddingValues(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            items(
                items = section.items,
                key = { item ->
                    when (item) {
                        is HomeShelfItem.Album -> "${section.testTagPrefix}${item.album.id}"
                        is HomeShelfItem.Playlist -> "${section.testTagPrefix}playlist_${item.playlist.id}"
                        is HomeShelfItem.Podcast -> "${section.testTagPrefix}podcast_${item.podcast.id}"
                        is HomeShelfItem.SongItem -> "${section.testTagPrefix}song_${item.song.id}"
                        is HomeShelfItem.ArtistItem -> "${section.testTagPrefix}artist_${item.artist.id}"
                    }
                },
                contentType = { item ->
                    when (item) {
                        is HomeShelfItem.Album -> "album_card"
                        is HomeShelfItem.Playlist -> "playlist_card"
                        is HomeShelfItem.Podcast -> "podcast_card"
                        is HomeShelfItem.SongItem -> "song_card"
                        is HomeShelfItem.ArtistItem -> "artist_card"
                    }
                },
            ) { item ->
                when (item) {
                    is HomeShelfItem.Album -> {
                        val album = item.album
                        val sourceKey = remember(section.testTagPrefix, album.id) {
                            "${section.testTagPrefix}${album.id}"
                        }
                        val boundsRef = remember(sourceKey) { AlbumTileBoundsRef() }
                        val onTapCard = remember(album, sourceKey, boundsRef, onOpenAlbumWithAnchor, onOpenAlbum) {
                            {
                                val anchor = boundsRef.toAnchor(
                                    sourceKey = sourceKey,
                                    cornerRadiusDp = AmArtworkRadii.GridCardDp,
                                )
                                if (onOpenAlbumWithAnchor != null && anchor != null) {
                                    onOpenAlbumWithAnchor(album, anchor)
                                } else {
                                    onOpenAlbum(album)
                                }
                            }
                        }
                        val onOpenCardMenu = remember(
                            album,
                            sourceKey,
                            onAlbumLongPress,
                            boundsRef,
                            onOpenAlbumWithAnchor,
                            onOpenAlbum,
                        ) {
                            { anchorY: Float, anchorBounds: Rect ->
                                val artworkBounds = boundsRef.currentUnclippedBoundsInRoot()
                                    ?: Rect(
                                        anchorBounds.left,
                                        anchorBounds.top,
                                        anchorBounds.right,
                                        anchorBounds.top + anchorBounds.width,
                                    )
                                onAlbumLongPress(album, anchorY, anchorBounds, artworkBounds) { liveArtworkBounds ->
                                    val anchor = boundsRef.toAnchor(
                                        sourceKey = sourceKey,
                                        cornerRadiusDp = AmArtworkRadii.GridCardDp,
                                    )?.withFloatingPreviewOpening(
                                        liveArtworkBoundsInRoot = liveArtworkBounds,
                                        cornerRadiusDp = AM_CONTEXT_MENU_PREVIEW_ARTWORK_CORNER_DP,
                                    )
                                    if (onOpenAlbumWithAnchor != null && anchor != null) {
                                        onOpenAlbumWithAnchor(album, anchor)
                                        true
                                    } else {
                                        onOpenAlbum(album)
                                        false
                                    }
                                }
                            }
                        }
                        Column(
                            modifier = Modifier
                                .width(cardMetrics.coverSize)
                                .height(cardMetrics.rowHeight)
                                .testTag(sourceKey)
                                .amContextMenuAnchorTrigger(
                                    onTap = onTapCard,
                                    mergeDescendants = true,
                                    onOpenMenu = onOpenCardMenu,
                                ),
                            verticalArrangement = Arrangement.spacedBy(cardMetrics.verticalSpacing),
                        ) {
                            val albumCoverRequest = remember(album) {
                                SubsonicCoverRequest.from(album, CoverArtTier.GRID_400)
                            }
                            AmCoverArtwork(
                                request = albumCoverRequest,
                                contentDescription = null,
                                shape = HomeArtworkCardShape,
                                modifier = Modifier
                                    .size(cardMetrics.coverSize)
                                    .albumZoomSourceArtwork(sourceKey = sourceKey, boundsRef = boundsRef)
                                    .weiloCardPressFeedback(shape = HomeArtworkCardShape),
                                placeholderContent = cardPlaceholder,
                            )
                            HomeCarouselSingleLineText(
                                text = item.title,
                                style = cardTitleStyle,
                                slotHeight = cardMetrics.titleSlotHeight,
                            )
                            HomeCarouselSingleLineText(
                                text = item.subtitle,
                                style = cardArtistStyle,
                                slotHeight = cardMetrics.artistSlotHeight,
                            )
                        }
                    }

                    is HomeShelfItem.Playlist -> {
                        val playlist = item.playlist
                        val sourceKey = remember(section.testTagPrefix, playlist.id) {
                            "${section.testTagPrefix}playlist_${playlist.id}"
                        }
                        val boundsRef = remember(sourceKey) { AlbumTileBoundsRef() }
                        val onTapPlaylist = remember(playlist, onOpenPlaylist) {
                            { onOpenPlaylist(playlist) }
                        }
                        val onOpenPlaylistCardMenu = remember(playlist, sourceKey, item.subtitle, onPlaylistLongPress, boundsRef) {
                            { anchorY: Float, anchorBounds: Rect ->
                                val artworkBounds = boundsRef.currentUnclippedBoundsInRoot()
                                    ?: Rect(
                                        anchorBounds.left,
                                        anchorBounds.top,
                                        anchorBounds.right,
                                        anchorBounds.top + anchorBounds.width,
                                    )
                                onPlaylistLongPress(
                                    playlist,
                                    sourceKey,
                                    item.subtitle,
                                    anchorY,
                                    anchorBounds,
                                    artworkBounds,
                                )
                            }
                        }
                        Column(
                            modifier = Modifier
                                .width(cardMetrics.coverSize)
                                .height(cardMetrics.rowHeight)
                                .testTag(sourceKey)
                                .amContextMenuAnchorTrigger(
                                    onTap = onTapPlaylist,
                                    anchorId = sourceKey,
                                    mergeDescendants = true,
                                    onOpenMenu = onOpenPlaylistCardMenu,
                                ),
                            verticalArrangement = Arrangement.spacedBy(cardMetrics.verticalSpacing),
                        ) {
                            PlaylistCoverArtwork(
                                playlist = playlist,
                                tier = CoverArtTier.GRID_400,
                                contentDescription = null,
                                shape = HomeArtworkCardShape,
                                modifier = Modifier
                                    .size(cardMetrics.coverSize)
                                    .albumZoomSourceArtwork(sourceKey = sourceKey, boundsRef = boundsRef)
                                    .weiloCardPressFeedback(shape = HomeArtworkCardShape),
                                placeholderContent = cardPlaceholder,
                            )
                            HomeCarouselSingleLineText(
                                text = item.title,
                                style = cardTitleStyle,
                                slotHeight = cardMetrics.titleSlotHeight,
                            )
                            HomeCarouselSingleLineText(
                                text = item.subtitle,
                                style = cardArtistStyle,
                                slotHeight = cardMetrics.artistSlotHeight,
                            )
                        }
                    }

                    is HomeShelfItem.Podcast -> {
                        val podcast = item.podcast
                        val sourceKey = remember(section.testTagPrefix, podcast.id) {
                            "${section.testTagPrefix}podcast_${podcast.id}"
                        }
                        val boundsRef = remember(sourceKey) { AlbumTileBoundsRef() }
                        Column(
                            modifier = Modifier
                                .width(cardMetrics.coverSize)
                                .height(cardMetrics.rowHeight)
                                .testTag(sourceKey)
                                .amContextMenuAnchorTrigger(
                                    onTap = { onOpenPodcast(podcast) },
                                    anchorId = sourceKey,
                                    mergeDescendants = true,
                                    onOpenMenu = { anchorY, anchorBounds ->
                                        val artworkBounds = boundsRef.currentUnclippedBoundsInRoot()
                                            ?: Rect(
                                                anchorBounds.left,
                                                anchorBounds.top,
                                                anchorBounds.right,
                                                anchorBounds.top + anchorBounds.width,
                                            )
                                        onPodcastLongPress(
                                            podcast,
                                            sourceKey,
                                            item.subtitle,
                                            anchorY,
                                            anchorBounds,
                                            artworkBounds,
                                        )
                                    },
                                ),
                            verticalArrangement = Arrangement.spacedBy(cardMetrics.verticalSpacing),
                        ) {
                            val podcastCoverRequest = remember(podcast) {
                                SubsonicCoverRequest.fromPodcast(podcast, CoverArtTier.GRID_400)
                            }
                            AmCoverArtwork(
                                request = podcastCoverRequest,
                                contentDescription = null,
                                shape = HomeArtworkCardShape,
                                modifier = Modifier
                                    .size(cardMetrics.coverSize)
                                    .albumZoomSourceArtwork(sourceKey = sourceKey, boundsRef = boundsRef)
                                    .weiloCardPressFeedback(shape = HomeArtworkCardShape),
                                placeholderContent = podcastCardPlaceholder,
                            )
                            HomeCarouselSingleLineText(
                                text = item.title,
                                style = cardTitleStyle,
                                slotHeight = cardMetrics.titleSlotHeight,
                            )
                            HomeCarouselSingleLineText(
                                text = item.subtitle,
                                style = cardArtistStyle,
                                slotHeight = cardMetrics.artistSlotHeight,
                            )
                        }
                    }

                    is HomeShelfItem.SongItem -> {
                        val song = item.song
                        val sourceKey = remember(section.testTagPrefix, song.id) {
                            "${section.testTagPrefix}song_${song.id}"
                        }
                        Column(
                            modifier = Modifier
                                .width(cardMetrics.coverSize)
                                .height(cardMetrics.rowHeight)
                                .testTag(sourceKey)
                                .amContextMenuAnchorTrigger(
                                    onTap = { onPlaySong(song) },
                                    anchorId = sourceKey,
                                    mergeDescendants = true,
                                    onOpenMenu = { anchorY, anchorBounds ->
                                        onSongLongPress(song, anchorY, anchorBounds)
                                    },
                                ),
                            verticalArrangement = Arrangement.spacedBy(cardMetrics.verticalSpacing),
                        ) {
                            val songCoverRequest = remember(song) {
                                SubsonicCoverRequest.from(song, CoverArtTier.GRID_400)
                            }
                            AmCoverArtwork(
                                request = songCoverRequest,
                                contentDescription = null,
                                shape = HomeArtworkCardShape,
                                modifier = Modifier
                                    .size(cardMetrics.coverSize)
                                    .weiloCardPressFeedback(shape = HomeArtworkCardShape),
                                placeholderContent = cardPlaceholder,
                            )
                            HomeCarouselSingleLineText(
                                text = item.title,
                                style = cardTitleStyle,
                                slotHeight = cardMetrics.titleSlotHeight,
                            )
                            HomeCarouselSingleLineText(
                                text = item.subtitle,
                                style = cardArtistStyle,
                                slotHeight = cardMetrics.artistSlotHeight,
                            )
                        }
                    }

                    is HomeShelfItem.ArtistItem -> {
                        val artist = item.artist
                        val sourceKey = remember(section.testTagPrefix, artist.id) {
                            "${section.testTagPrefix}artist_${artist.id}"
                        }
                        val cardInteraction = remember { MutableInteractionSource() }
                        Column(
                            modifier = Modifier
                                .width(cardMetrics.coverSize)
                                .height(cardMetrics.rowHeight)
                                .testTag(sourceKey)
                                .clickable(
                                    interactionSource = cardInteraction,
                                    indication = null,
                                ) { onOpenArtist(artist) },
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(cardMetrics.verticalSpacing),
                        ) {
                            ArtistAvatarArtwork(
                                artist = artist,
                                tier = CoverArtTier.GRID_400,
                                contentDescription = artist.name,
                                shape = CircleShape,
                                modifier = Modifier
                                    .size(cardMetrics.coverSize)
                                    .weiloCardPressFeedback(shape = CircleShape),
                                placeholderContent = {
                                    Text(
                                        text = artist.name.take(1).uppercase(),
                                        style = AmTheme.typography.title1,
                                        color = colors.brandText,
                                    )
                                },
                            )
                            HomeCarouselSingleLineText(
                                text = item.title,
                                style = cardTitleStyle,
                                slotHeight = cardMetrics.titleSlotHeight,
                            )
                            HomeCarouselSingleLineText(
                                text = item.subtitle,
                                style = cardArtistStyle,
                                slotHeight = cardMetrics.artistSlotHeight,
                            )
                        }
                    }
                }
            }
        }
    }
}
