package com.amplayer.navidrome.ui

import android.os.SystemClock
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.paging.compose.LazyPagingItems
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.compose.asPainter
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.amplayer.navidrome.core.designsystem.cover.resolveMemoryCacheHitForCandidates
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.contextmenu.AmContextMenuAlbumPreview
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.core.designsystem.components.AmLargeTitleCollapseState
import com.amplayer.navidrome.core.designsystem.components.AmLargeTitleHeader
import com.amplayer.navidrome.core.designsystem.components.AmPinnedGlassTopBar
import com.amplayer.navidrome.core.designsystem.components.AmTabDestination
import com.amplayer.navidrome.core.designsystem.components.AmTopChromeMetrics
import com.amplayer.navidrome.core.designsystem.components.LocalAmBottomChromePadding
import com.amplayer.navidrome.core.designsystem.components.LocalAmBrowseBackdropAllowed
import com.amplayer.navidrome.core.designsystem.components.rememberLargeTitleCollapseState
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.weiloCardPressFeedback
import com.amplayer.navidrome.core.designsystem.theme.AmArtworkRadii
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerRouteRuntimeState
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.isPodcastEpisode
import com.amplayer.navidrome.data.HomeSectionKey
import com.amplayer.navidrome.ui.common.LocalCustomArtworkState
import com.amplayer.navidrome.ui.common.LocalSongActions
import com.amplayer.navidrome.ui.common.fromPodcast
import com.amplayer.navidrome.ui.common.rateSongCallbackFor
import com.amplayer.navidrome.ui.home.HOME_HERO_CARD_ASPECT_RATIO
import com.amplayer.navidrome.ui.home.HomeCustomizeFooterButton
import com.amplayer.navidrome.ui.home.HomeDailyRecommendationsHeroCard
import com.amplayer.navidrome.ui.home.HomeHeroAlbumCardBottomBlurBackdrop
import com.amplayer.navidrome.ui.home.HomeHeroAlbumCardEditorialOverlay
import com.amplayer.navidrome.ui.home.HomeOfflineModeBanner
import com.amplayer.navidrome.ui.home.HomeShelfHorizontalCarousel
import com.amplayer.navidrome.ui.home.ListenNowHeroCarouselSection
import com.amplayer.navidrome.ui.home.PluginHomeEmptyOrErrorState
import com.amplayer.navidrome.ui.navigation.AlbumZoomAnchor
import com.amplayer.navidrome.ui.navigation.AlbumZoomEditorialOverlay
import com.amplayer.navidrome.ui.navigation.AlbumZoomTopChromeKey
import com.amplayer.navidrome.ui.navigation.AppShellNavigationState
import com.amplayer.navidrome.ui.navigation.BindDockScrollMinimization
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomController
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomTopChromeKey
import com.amplayer.navidrome.ui.navigation.LocalAnchorCardRegistry
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.ui.navigation.RootTabReselectOutcome
import com.amplayer.navidrome.ui.navigation.albumZoomSourceTopChrome
import com.amplayer.navidrome.ui.navigation.resolveRootTabReselectOutcome
import com.amplayer.navidrome.ui.navigation.smoothScrollToTop
import com.amplayer.navidrome.ui.playlists.LocalPlaylistActions
import com.amplayer.navidrome.ui.plugin.PluginAuthTab
import com.amplayer.navidrome.ui.plugin.PluginUiError
import java.io.File
import kotlin.math.ceil
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import ui.feice.mochi.basic.MochiRefreshIndicator
import ui.feice.mochi.basic.Text
import ui.feice.mochi.basic.mochiRefreshHold
import ui.feice.mochi.basic.rememberMochiRefreshState
import ui.feice.mochi.effect.elastic.MochiPressDefaults
import ui.feice.mochi.effect.overscroll.rememberMochiOverscrollEffect

internal fun shouldAutoScrollHeroToDailySlot(
    firstVisibleItemIndex: Int,
    firstVisibleItemScrollOffset: Int,
): Boolean = firstVisibleItemIndex <= 1 && firstVisibleItemScrollOffset == 0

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
    dailyRecommendationsLeadAlbumId: String? = null,
    dailyRecommendationsLeadCoverArtId: String? = null,
    recommendedHeroAlbums: ImmutableList<Album> = persistentListOf(),
    pluginHomeError: PluginUiError? = null,
    onOpenPluginAuth: ((PluginAuthTab?) -> Unit)? = null,
    homeSectionOrder: ImmutableList<HomeSectionKey> = HomeSectionKey.DefaultOrder,
    hiddenHomeSections: ImmutableSet<HomeSectionKey> = HomeSectionKey.DefaultHidden,
    pluginHomeSectionOrder: ImmutableList<String> = persistentListOf(),
    homePlaylists: ImmutableList<Playlist> = persistentListOf(),
    homeGenres: ImmutableList<Genre> = persistentListOf(),
    genreCoverArtIds: ImmutableMap<String, String> = persistentMapOf(),
    homeStarredSongs: ImmutableList<Song> = persistentListOf(),
    onOpenGenre: (String) -> Unit = {},
    onPlayArtistRadio: (Artist) -> Unit = {},
    onOpenCustomizeHome: (() -> Unit)? = null,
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
                onShare = songActions::shareAlbum,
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
        songActions,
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
                onShare = songActions::sharePlaylist,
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
        (Podcast) -> Unit,
        (Rect) -> Boolean,
        (@Composable BoxScope.(Painter?, () -> Float, () -> Float) -> Unit)?,
    ) -> Unit = remember(
        contextMenu,
        colors.isDark,
        colors.brandPrimary,
        onPlayPodcastLatest,
        canToggleSubscribePodcast,
        isPodcastSubscribed,
        onToggleSubscribePodcast,
    ) {
        { podcast, sourceKey, previewSubtitle, anchorY, anchorBounds, artworkBounds, coverArtTier, sourceCornerRadiusDp, onOpenDetail, onPreviewClick, heroOverlay ->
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
                    onPreviewClick = onPreviewClick,
                ),
                onPlayLatest = onPlayPodcastLatest,
                onOpenDetail = onOpenDetail,
                canToggleSubscribe = supportsSubscribe,
                isSubscribed = if (supportsSubscribe) isPodcastSubscribed(podcast) else false,
                onToggleSubscribe = onToggleSubscribePodcast,
            )
        }
    }
    val openCarouselPodcastMenu: (
        Podcast,
        String,
        String,
        Float,
        Rect,
        Rect,
        (Podcast) -> Unit,
        (Rect) -> Boolean,
    ) -> Unit = remember(openPodcastMenu) {
        { podcast, sourceKey, previewSubtitle, anchorY, anchorBounds, artworkBounds, onOpenDetail, onPreviewClick ->
            openPodcastMenu(
                podcast,
                sourceKey,
                previewSubtitle,
                anchorY,
                anchorBounds,
                artworkBounds,
                CoverArtTier.GRID_400,
                AmArtworkRadii.GridCardDp,
                onOpenDetail,
                onPreviewClick,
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
                            listState.smoothScrollToTop(viewportHeightFallbackPx = viewportHeightFallbackPx)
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
    val hasDailyHeroCard = dailyRecommendationsHeroCard != null
    val excludedLeadAlbumId = if (hasDailyHeroCard) dailyRecommendationsLeadAlbumId else null
    val excludedLeadCoverArtId = if (hasDailyHeroCard) dailyRecommendationsLeadCoverArtId else null
    val effectiveNewest = if (listenNow.newestAlbums.isNotEmpty()) listenNow.newestAlbums else pagedSnapshot
    val displayedHeroItems = remember(
        listenNow,
        effectiveNewest,
        recommendedHeroAlbums,
        excludedLeadAlbumId,
        excludedLeadCoverArtId,
    ) {
        resolveListenNowHeroItems(
            listenNow = listenNow,
            effectiveNewest = effectiveNewest,
            recommendedHeroAlbums = recommendedHeroAlbums,
            excludedLeadAlbumId = excludedLeadAlbumId,
            excludedLeadCoverArtId = excludedLeadCoverArtId,
        )
    }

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
        resolveEffectiveRecentShelfItems(
            recentRecordedItems = recentRecordedItems,
            listenNowRecentItems = listenNow.recentItems,
            listenNowRecentAlbums = listenNow.recentAlbums,
            recentHistory = recentHistory,
            recentAccountPlaylists = recentAccountPlaylists,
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
    val recentTitle = stringResource(R.string.bm_home_shelf_recent)
    val newestTitle = stringResource(R.string.bm_home_shelf_newest)
    val frequentTitle = stringResource(R.string.bm_home_shelf_frequent)
    val randomTitle = stringResource(R.string.bm_home_shelf_random)
    val randomSongsTitle = stringResource(R.string.home_section_random_songs)
    val randomArtistsTitle = stringResource(R.string.home_section_random_artists)
    val artistRadioTitle = stringResource(R.string.home_section_artist_radio)
    val playlistsTitle = stringResource(R.string.home_section_playlists)
    val genresTitle = stringResource(R.string.home_section_genres)
    val starredSongsTitle = stringResource(R.string.home_section_starred_songs)
    val displaySections = remember(
        activeServer.id,
        activeServer.isPlugin,
        listenNow,
        effectiveNewest,
        effectiveRecentShelfItems,
        favoritesTitle,
        recentTitle,
        newestTitle,
        frequentTitle,
        randomTitle,
        homeSectionOrder,
        hiddenHomeSections,
        pluginHomeSectionOrder,
        homePlaylists,
        homeGenres,
        genreCoverArtIds,
        homeStarredSongs,
        randomSongsTitle,
        randomArtistsTitle,
        artistRadioTitle,
        playlistsTitle,
        genresTitle,
        starredSongsTitle,
    ) {
        resolveListenNowDisplaySections(
            listenNow = listenNow,
            effectiveNewest = effectiveNewest,
            favoritesTitle = favoritesTitle,
            recentShelfItemsOverride = effectiveRecentShelfItems,
            recentTitle = recentTitle,
            newestTitle = newestTitle,
            frequentTitle = frequentTitle,
            randomTitle = randomTitle,
            sectionOrder = homeSectionOrder,
            hiddenSections = hiddenHomeSections,
            applySectionCustomization = !activeServer.isPlugin,
            pluginSectionOrder = if (activeServer.isPlugin) pluginHomeSectionOrder else emptyList(),
            playlists = homePlaylists,
            genres = homeGenres,
            genreCoverArtIds = genreCoverArtIds,
            starredSongs = homeStarredSongs,
            activeServerId = activeServer.id,
            randomSongsTitle = randomSongsTitle,
            randomArtistsTitle = randomArtistsTitle,
            artistRadioTitle = artistRadioTitle,
            playlistsTitle = playlistsTitle,
            genresTitle = genresTitle,
            starredSongsTitle = starredSongsTitle,
        )
    }

    val browseBackdropAllowed = LocalAmBrowseBackdropAllowed.current
    val isNavTransitioning = LocalIsNavTransitioning.current
    val albumZoomController = LocalAlbumZoomController.current
    val anchorRegistry = LocalAnchorCardRegistry.current
    val isOccludedByAlbumZoom = albumZoomController != null &&
        albumZoomController.isActive &&
        albumZoomController.phase == JellyZoomPhase.SETTLED
    val density = LocalDensity.current
    val statusBarInsets = WindowInsets.statusBars
    val topBarMaxRecordHeightProvider = remember(statusBarInsets, density) {
        {
            statusBarInsets.getTop(density) + with(density) {
                AmTopChromeMetrics.backdropMaxRecordContentHeight().roundToPx()
            }
        }
    }
    val topBarBackdrop = rememberLiquidBackdrop()
    var isTopBarGlassVisible by remember { mutableStateOf(false) }
    val topBarBackdropEnabled = (collapseState.isPinned || isTopBarGlassVisible) &&
        !isOccludedByAlbumZoom &&
        browseBackdropAllowed()
    val homeTopChromeKey = remember { AlbumZoomTopChromeKey(stableId = "listen_now_root") }
    val needsTopChromePatch = albumZoomController?.isActive == true ||
        anchorRegistry?.activeTopChromeKey == homeTopChromeKey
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
                        freezeRecording = {
                            isNavTransitioning &&
                                anchorRegistry?.activeTopChromeKey != homeTopChromeKey &&
                                anchorRegistry?.isActiveFlightClosing != true
                        },
                        onDrawOverlay = if (needsTopChromePatch) {
                            { backdropOriginInRoot ->
                                albumZoomController?.drawPatchedSourceArtworkInBackdrop(
                                    key = homeTopChromeKey,
                                    backdropOriginInRoot = backdropOriginInRoot,
                                    drawScope = this,
                                )
                                anchorRegistry?.drawPatchedAnchorCardInBackdrop(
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
                        title = stringResource(R.string.bm_home_title),
                        collapseState = collapseState,
                    )
                }

                if (offlineMode) {
                    item(key = "home_offline_banner", contentType = "offline_banner") {
                        HomeOfflineModeBanner(
                            hoistedChevronForward = hoistedChevronForward,
                            onOpenDownloads = onOpenDownloads,
                        )
                    }
                }

                if (dailyRecommendationsHeroCard != null || displayedHeroItems.isNotEmpty()) {
                    item(key = "hero_carousel", contentType = "hero_carousel") {
                        ListenNowHeroCarouselSection(
                            heroListState = scrollStates.hero,
                            displayedHeroItems = displayedHeroItems,
                            dailyRecommendationsHeroCard = dailyRecommendationsHeroCard,
                            hoistedMusicalNotes = hoistedMusicalNotes,
                            contextMenu = contextMenu,
                            playlistActions = playlistActions,
                            songActions = songActions,
                            onOpenAlbum = onOpenAlbum,
                            onOpenAlbumWithAnchor = onOpenAlbumWithAnchor,
                            onPlayAlbumQuick = onPlayAlbumQuick,
                            onOpenPlaylist = onOpenPlaylist,
                            onPlayPlaylistQuick = onPlayPlaylistQuick,
                            openPlaylistMenu = openPlaylistMenu,
                            onOpenPodcast = onOpenPodcast,
                            onPlayPodcastLatest = onPlayPodcastLatest,
                            openPodcastMenu = openPodcastMenu,
                            onPlaySong = onPlaySong,
                            onPlayPodcastEpisode = onPlayPodcastEpisode,
                            onOpenArtist = onOpenArtist,
                            onOpenGenre = onOpenGenre,
                            onPlayArtistRadio = onPlayArtistRadio,
                        )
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
                                            onShare = songActions::shareSong,
                                            onAddToPlaylist = { playlistActions.add(listOf(it)) },
                                            onGoToAlbum = songActions::goToAlbum,
                                            onGoToPodcast = songActions::goToPodcast,
                                            onGoToArtists = songActions::goToArtists,
                                            onShowMediaInfo = songActions::showMediaInfo,
                                            onRateSong = songActions.rateSongCallbackFor(song),
                                        )
                                    },
                                    onOpenArtist = onOpenArtist,
                                    onOpenGenre = onOpenGenre,
                                    onPlayArtistRadio = onPlayArtistRadio,
                                )
                            }
                        }
                    }
                }

                if (onOpenCustomizeHome != null && (!activeServer.isPlugin || displaySections.isNotEmpty())) {
                    item(key = "home_customize_footer", contentType = "home_customize_footer") {
                        HomeCustomizeFooterButton(onClick = onOpenCustomizeHome)
                    }
                }

                if (activeServer.isPlugin && dailyRecommendationsHeroCard == null && displayedHeroItems.isEmpty() && displaySections.isEmpty() && !isRefreshing) {
                    item(key = "plugin_home_empty", contentType = "plugin_home_empty") {
                        PluginHomeEmptyOrErrorState(
                            homeError = pluginHomeError,
                            onRefresh = onRefresh,
                            onOpenPluginAuth = onOpenPluginAuth,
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

@Composable
private fun ListenNowPinnedTopBar(
    collapseState: AmLargeTitleCollapseState,
    backdrop: LiquidBackdrop,
    canSampleBackdrop: () -> Boolean,
    onGlassVisibleChanged: ((Boolean) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    AmPinnedGlassTopBar(
        title = stringResource(R.string.bm_home_title),
        visible = collapseState.isPinned,
        modifier = modifier,
        backdrop = backdrop,
        canSampleBackdrop = canSampleBackdrop,
        onGlassVisibleChanged = onGlassVisibleChanged,
        useProgressiveScrim = true,
        showCollapsedTitle = false,
    )
}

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
    val context = LocalContext.current
    val path = LocalCustomAvatarPath.current?.takeIf { it.isNotBlank() }
    val avatar = remember(path) { path?.let(::File) }
    val avatarCacheKey = remember(path) { path?.let { "custom_user_avatar:$it" } }
    val syncAvatarHit = remember(context, avatarCacheKey) {
        avatarCacheKey?.let { key ->
            runCatching {
                resolveMemoryCacheHitForCandidates(
                    memoryCache = SingletonImageLoader.get(context).memoryCache,
                    candidateKeys = listOf(key),
                    exactKey = key,
                )
            }.getOrNull()
        }
    }
    val syncAvatarPainter = remember(context, syncAvatarHit) {
        syncAvatarHit?.image?.let { img -> runCatching { img.asPainter(context) }.getOrNull() }
    }
    var loaded by remember(avatarCacheKey, syncAvatarPainter) { mutableStateOf(syncAvatarPainter != null) }
    val avatarRequest = remember(context, avatar, avatarCacheKey, syncAvatarPainter) {
        if (avatar == null || avatarCacheKey == null || syncAvatarPainter != null) {
            null
        } else {
            ImageRequest.Builder(context)
                .data(avatar)
                .memoryCacheKey(avatarCacheKey)
                .crossfade(0)
                .build()
        }
    }
    val buttonSize = if (isCompact) 30.dp else 36.dp
    val avatarInteractionSource = remember { MutableInteractionSource() }
    val openSettingsDesc = stringResource(R.string.bm_home_open_settings_a11y)
    Box(
        modifier = modifier
            .size(buttonSize)
            .testTag("open_settings_avatar")
            .semantics { contentDescription = openSettingsDesc }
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
                style = TextStyle(
                    fontSize = if (isCompact) 13.sp else 15.sp,
                    fontWeight = FontWeight.Bold,
                ),
                color = Color.White,
            )
        }
        if (syncAvatarPainter != null) {
            Image(
                painter = syncAvatarPainter,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize(),
            )
        } else if (avatarRequest != null) {
            AsyncImage(
                model = avatarRequest,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize(),
                onSuccess = { loaded = true },
                onError = { loaded = false },
            )
        }
    }
}

internal const val HERO_CARD_ASPECT_RATIO: Float = HOME_HERO_CARD_ASPECT_RATIO

@Composable
internal fun HeroAlbumCardBottomBlurBackdrop(
    painter: Painter,
    blurEffect: RenderEffect?,
    modifier: Modifier = Modifier,
) = HomeHeroAlbumCardBottomBlurBackdrop(
    painter = painter,
    blurEffect = blurEffect,
    modifier = modifier,
)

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
) = HomeDailyRecommendationsHeroCard(
    leadSong = leadSong,
    eyebrow = eyebrow,
    title = title,
    subtitle = subtitle,
    bottomBlurEffect = bottomBlurEffect,
    placeholderIcon = placeholderIcon,
    onOpen = onOpen,
    modifier = modifier,
    enabled = enabled,
    onPlayClick = onPlayClick,
    openClickLabel = openClickLabel,
    playContentDescription = playContentDescription,
)

@Composable
internal fun HeroAlbumCardEditorialOverlay(
    overlay: AlbumZoomEditorialOverlay,
    modifier: Modifier = Modifier,
    onPlayClick: (() -> Unit)? = null,
    hasBlurBackdrop: Boolean = false,
    showPlayButton: Boolean = true,
    playContentDescription: String = stringResource(R.string.bm_home_play_album_a11y),
) = HomeHeroAlbumCardEditorialOverlay(
    overlay = overlay,
    modifier = modifier,
    onPlayClick = onPlayClick,
    hasBlurBackdrop = hasBlurBackdrop,
    showPlayButton = showPlayButton,
    playContentDescription = playContentDescription,
)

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
