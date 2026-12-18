package com.amplayer.navidrome.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.SingletonImageLoader
import coil3.memory.MemoryCache
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.contextmenu.AmContextMenuAction
import com.amplayer.navidrome.core.contextmenu.AmContextMenuRequest
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.core.contextmenu.amContextMenuAnchorTrigger
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.AmLargeTitleCollapseState
import com.amplayer.navidrome.core.designsystem.components.AmNowPlayingEqualizerBars
import com.amplayer.navidrome.core.designsystem.components.AmTopChromeMetrics
import com.amplayer.navidrome.core.designsystem.components.AmTopProgressiveScrim
import com.amplayer.navidrome.core.designsystem.components.LocalAmBottomChromePadding
import com.amplayer.navidrome.core.designsystem.components.LocalAmBrowseBackdropAllowed
import com.amplayer.navidrome.core.designsystem.components.rememberLargeTitleCollapseState
import com.amplayer.navidrome.core.designsystem.cover.AmCoverArtwork
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.PreviewChromeOccluderZone
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButtonGroup
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiTrackListSkeleton
import com.amplayer.navidrome.core.designsystem.mochi.previewChromeCapsuleOccluder
import com.amplayer.navidrome.core.designsystem.mochi.weiloMochiButtonColors
import com.amplayer.navidrome.core.designsystem.mochi.weiloTrackRowPressFeedback
import com.amplayer.navidrome.core.designsystem.theme.AmArtworkRadii
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdropEffects
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdropHighlight
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdropShadow
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.isLiquidGlassLensSupportedShape
import com.amplayer.navidrome.core.liquidglass.optics.liquidBackdropSurface
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.physics.drawDualContrastGlassContour
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassEnvironment
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tuning.LocalLiquidGlassTuning
import com.amplayer.navidrome.core.liquidmenu.LocalLiquidMenuDragSession
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.QueueSourceType
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.PluginDailyRecommendSongs
import com.amplayer.navidrome.ui.common.AmTrackMoreButton
import com.amplayer.navidrome.ui.common.LocalSongActions
import com.amplayer.navidrome.ui.common.ShareMediaHelper
import com.amplayer.navidrome.ui.navigation.AlbumTileBoundsRef
import com.amplayer.navidrome.ui.navigation.AlbumZoomAnchor
import com.amplayer.navidrome.ui.navigation.AlbumZoomTopChromeKey
import com.amplayer.navidrome.ui.navigation.BindDockScrollMinimization
import com.amplayer.navidrome.ui.navigation.BrowseRoute
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomController
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomTopChromeKey
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.ui.navigation.albumZoomSourceArtwork
import com.amplayer.navidrome.ui.navigation.albumZoomSourceTopChrome
import com.amplayer.navidrome.ui.playlists.LocalPlaylistActions
import com.amplayer.navidrome.ui.plugin.PluginAuthTab
import com.amplayer.navidrome.ui.plugin.PluginErrorBanner
import com.amplayer.navidrome.ui.plugin.PluginLibraryState
import com.amplayer.navidrome.ui.plugin.withPluginLikedOverlay
import com.amplayer.navidrome.ui.server.displayName
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.collections.immutable.persistentListOf
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.Text as MochiText
import ui.feice.mochi.effect.overscroll.rememberMochiOverscrollEffect

internal fun ServerConfig.dailyRecommendationsRoute() =
    BrowseRoute.DailyRecommendations(id, dailyRecommendationFolderKey(this))

internal fun DailyRecommendationsUiState.isFor(scope: BrowseRoute.DailyRecommendations): Boolean =
    serverId == scope.serverId && folderKey == scope.folderKey

internal fun DailyRecommendationsUiState.forScope(
    scope: BrowseRoute.DailyRecommendations,
    currentGeneration: Long,
): DailyRecommendationsUiState = takeIf {
    it.isFor(scope) && it.sessionGeneration == currentGeneration &&
        it.songs.all { song -> song.serverId == scope.serverId } &&
        it.recommendedAlbums.all { album -> album.serverId == scope.serverId }
} ?: DailyRecommendationsUiState()

@Composable
internal fun dailyRecommendationsHeroSubtitle(state: DailyRecommendationsUiState): String {
    if (state.songs.isNotEmpty()) {
        val listSep = stringResource(R.string.bm_list_separator)
        val artists = remember(state.songs, listSep) {
            state.songs
                .asSequence()
                .map { it.displayArtist.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .take(3)
                .joinToString(listSep)
        }
        val base = if (artists.isNotEmpty()) {
            stringResource(R.string.bm_daily_rec_count_with_artists, state.songs.size, artists)
        } else {
            stringResource(R.string.bm_daily_rec_count_only, state.songs.size)
        }
        return if (state.refreshing) {
            "$base · ${stringResource(R.string.daily_recommendations_updating)}"
        } else {
            base
        }
    }
    return recommendationStatus(state, showReadyDate = false)
        ?: stringResource(R.string.daily_recommendations_preview)
}

@Composable
internal fun pluginDailyRecommendationsHeroSubtitle(
    daily: PluginDailyRecommendSongs?,
    isLoading: Boolean,
): String {
    val songs = daily?.songs.orEmpty()
    if (songs.isNotEmpty()) {
        val listSep = stringResource(R.string.bm_list_separator)
        val artists = remember(songs, listSep) {
            songs
                .asSequence()
                .map { it.displayArtist.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .take(3)
                .joinToString(listSep)
        }
        val base = if (artists.isNotEmpty()) {
            stringResource(R.string.bm_daily_rec_count_with_artists, songs.size, artists)
        } else {
            stringResource(R.string.bm_daily_rec_count_only, songs.size)
        }
        return if (isLoading) {
            "$base · ${stringResource(R.string.daily_recommendations_updating)}"
        } else {
            base
        }
    }
    return if (isLoading) {
        stringResource(R.string.daily_recommendations_updating)
    } else {
        daily?.subtitle?.takeIf { it.isNotBlank() }
            ?: stringResource(R.string.plugin_daily_default_subtitle)
    }
}

internal fun shouldTriggerPluginDailyRecommendationsLoad(
    serverId: ServerId,
    pluginLibrary: PluginLibraryState,
): Boolean = pluginLibrary.serverId == serverId &&
    (!pluginLibrary.supportsUserAuth || pluginLibrary.isLoggedIn) &&
    pluginLibrary.capabilities.supportsDailyRecommendSongs &&
    pluginLibrary.dailySongs == null &&
    !pluginLibrary.isLoadingDailySongs &&
    pluginLibrary.dailySongsError == null

internal fun isPluginDailyMoreMenuEnabled(
    isExposed: Boolean,
): Boolean = isExposed

/**
 * Native Daily Recommendations screen fed purely from in-memory [PluginLibraryState.dailySongs]
 * (zero Room `DailyRecommendationStore` dependency) reusing the exact layout, buttons, track rows,
 * and context menus of [DailyRecommendationsRouteHost].
 */
@Composable
internal fun PluginDailyRecommendationsRouteHost(
    activeServer: ServerConfig,
    pluginLibrary: PluginLibraryState,
    libraryBrowseViewModel: LibraryBrowseViewModel,
    listState: LazyListState,
    isExposed: Boolean,
    onBack: () -> Unit,
    onOpenAlbum: (ServerId, String, String?, AlbumZoomAnchor?) -> Unit,
    onScrollMinimizedChanged: (Boolean) -> Unit,
    onOpenPluginAuth: ((PluginAuthTab?) -> Unit)? = null,
) {
    LaunchedEffect(
        activeServer.id,
        pluginLibrary.serverId,
        pluginLibrary.isLoggedIn,
        pluginLibrary.authRevision,
        pluginLibrary.capabilities.supportsDailyRecommendSongs,
    ) {
        if (shouldTriggerPluginDailyRecommendationsLoad(activeServer.id, pluginLibrary)) {
            libraryBrowseViewModel.refreshPluginDailyRecommendations()
        }
    }
    val trackIndicator by libraryBrowseViewModel.activeTrackIndicator.collectAsStateWithLifecycle()
    val contextMenu = LocalAmContextMenuState.current
    val context = LocalContext.current
    val playlistActions = LocalPlaylistActions.current
    val songActions = LocalSongActions.current
    val daily = pluginLibrary.dailySongs
    val songs = remember(daily?.songs, pluginLibrary.likedSongIds) {
        (daily?.songs ?: persistentListOf()).withPluginLikedOverlay(pluginLibrary.likedSongIds)
    }
    val reasons = daily?.reasonBySongId
    val title = daily?.title?.takeIf { it.isNotBlank() }
        ?: stringResource(R.string.daily_recommendations_queue_title)
    val subtitle = daily?.subtitle?.takeIf { it.isNotBlank() }
        ?: daily?.dateLabel?.takeIf { it.isNotBlank() }
        ?: stringResource(R.string.plugin_daily_default_subtitle)
    val refreshLabel = stringResource(R.string.daily_recommendations_refresh)
    val refreshIcon = WeiloMochiIcons.refresh()
    val overflowLabel = stringResource(R.string.daily_recommendations_options)
    val songMenuLabel = stringResource(R.string.daily_recommendations_song_options)
    val playLabel = stringResource(R.string.daily_recommendations_play)
    val shuffleLabel = stringResource(R.string.daily_recommendations_shuffle)
    val playDescription = stringResource(R.string.daily_recommendations_play_label)
    val shuffleDescription = stringResource(R.string.daily_recommendations_shuffle_label)

    val colors = AmTheme.colors
    val appMenuBackdrop = LocalLiquidBackdrop.current
    val deferColdArtwork = LocalIsNavTransitioning.current
    if (isExposed) BindDockScrollMinimization(listState, onScrollMinimizedChanged)

    val sourceContext = remember(activeServer.id, title) {
        QueueSourceContext(
            title = title,
            type = QueueSourceType.DAILY_RECOMMENDATIONS,
            sourceId = "plugin_daily:${activeServer.id.value}",
        )
    }

    val canOpenMoreMenu = isPluginDailyMoreMenuEnabled(isExposed)
    DailyRecommendationsGlassScaffold(
        title = title,
        listState = listState,
        onBack = onBack,
        moreEnabled = canOpenMoreMenu,
        moreContentDescription = overflowLabel,
        onOpenMoreMenu = { anchorY, anchorBounds ->
            if (contextMenu != null && canOpenMoreMenu) {
                contextMenu.show(
                    actions = persistentListOf(
                        AmContextMenuAction("plugin_daily_refresh", refreshLabel, refreshIcon),
                    ),
                    anchorYFraction = anchorY,
                    anchorBoundsInRoot = anchorBounds,
                    anchorId = DAILY_RECOMMENDATIONS_MORE_ANCHOR_ID,
                    isDarkSurface = colors.isDark,
                    backdrop = appMenuBackdrop,
                    onAction = { libraryBrowseViewModel.refreshPluginDailyRecommendations() },
                )
            }
        },
    ) { collapseState ->
        item(key = "daily_header", contentType = "daily_header") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 16.dp)) {
                MochiText(
                    text = title,
                    style = AmTheme.typography.largeTitle,
                    color = colors.labelPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    minFontScale = 0.85f,
                    modifier = Modifier.graphicsLayer {
                        alpha = collapseState.largeTitleAlpha().coerceIn(0f, 1f)
                    },
                )
                DailyCaption(activeServer.displayName())
                DailyCaption(subtitle)
                if (pluginLibrary.isLoadingDailySongs && songs.isNotEmpty()) {
                    DailyCaption(stringResource(R.string.daily_recommendations_updating))
                }
                if (songs.isNotEmpty()) {
                    DailyRecommendationsActionRow(
                        playLabel = playLabel,
                        shuffleLabel = shuffleLabel,
                        playDescription = playDescription,
                        shuffleDescription = shuffleDescription,
                        enabled = isExposed,
                        onPlay = {
                            libraryBrowseViewModel.playSongs(
                                songs = songs,
                                startIndex = 0,
                                sourceContext = sourceContext,
                                shuffle = false,
                            )
                        },
                        onShuffle = {
                            libraryBrowseViewModel.playSongs(
                                songs = songs,
                                startIndex = 0,
                                sourceContext = sourceContext,
                                shuffle = true,
                            )
                        },
                    )
                }
            }
        }
        if (songs.isEmpty() && pluginLibrary.isLoadingDailySongs) {
            item(key = "daily_loading_skeleton", contentType = "daily_loading_skeleton") {
                WeiloMochiTrackListSkeleton(
                    loading = true,
                    rowCount = 6,
                    showRankSlot = true,
                    rankSlotWidth = DAILY_TRACK_RANK_SLOT_WIDTH,
                    showArtwork = true,
                    artworkSize = 40.dp,
                    artworkShape = AmShapes.ArtworkThumb,
                    showSubtitle = true,
                    showTrailingActionSlot = true,
                    rowMinHeight = 52.dp,
                    horizontalPadding = 0.dp,
                    verticalRowPadding = 6.dp,
                    itemSpacing = 8.dp,
                    dividerStartIndent = DAILY_TRACK_DIVIDER_START_INDENT,
                )
            }
        } else if (songs.isEmpty() && !pluginLibrary.dailySongsError.isNullOrBlank()) {
            item(key = "plugin_daily_error") {
                PluginErrorBanner(
                    message = pluginLibrary.dailySongsError,
                    remediation = pluginLibrary.dailySongsRemediation,
                    onRetry = { libraryBrowseViewModel.refreshPluginDailyRecommendations() },
                    onOpenPluginAuth = onOpenPluginAuth,
                    modifier = Modifier.padding(horizontal = 0.dp, vertical = 12.dp),
                )
            }
        } else if (songs.isEmpty()) {
            item(key = "plugin_daily_empty") {
                DailyCaption(stringResource(R.string.daily_recommendations_empty))
            }
        } else {
            itemsIndexed(
                items = songs,
                key = { _, song -> "plugin_daily_track:${song.serverId.value}:${song.id}" },
                contentType = { _, _ -> "daily_track" },
            ) { index, song ->
                val sourceKey = "plugin_daily:${activeServer.id.value}:${song.id}"
                val artworkBounds = remember(sourceKey) { AlbumTileBoundsRef() }
                val cover = remember(song) { SubsonicCoverRequest.from(song, CoverArtTier.THUMBNAIL_240) }
                val reason = reasons?.get(song.id)?.takeIf { it.isNotBlank() }
                val trackSubtitle = remember(song.displayArtist, reason) {
                    if (reason != null) "${song.displayArtist} · $reason" else song.displayArtist
                }
                val openMenu: (Float, Rect) -> Unit = { anchorY, menuBounds ->
                    contextMenu?.showSongMenu(
                        song = song,
                        anchorYFraction = anchorY,
                        anchorBoundsInRoot = menuBounds,
                        isDarkSurface = colors.isDark,
                        backdrop = appMenuBackdrop,
                        accentColor = colors.brandPrimary,
                        showQueueActions = true,
                        onPlayNext = songActions::playNext,
                        onPlayLater = songActions::playLater,
                        onToggleStar = songActions::toggleStar,
                        onShare = { ShareMediaHelper.shareSong(context, it) },
                        onAddToPlaylist = { playlistActions.add(listOf(it)) },
                        onGoToAlbum = { srv, albumId ->
                            onOpenAlbum(srv, albumId, cover?.coverArtId, null)
                        },
                        onGoToArtists = songActions::goToArtists,
                        onShowMediaInfo = songActions::showMediaInfo,
                    )
                }
                val playbackIndicator = resolveDailyTrackIndicator(
                    songId = song.id,
                    activeTrack = trackIndicator,
                    animateWhenPlaying = isExposed,
                )
                DailyRecommendationTrackRow(
                    song = song,
                    rank = index + 1,
                    playbackIndicator = playbackIndicator,
                    cover = cover,
                    artworkModifier = Modifier.albumZoomSourceArtwork(sourceKey, artworkBounds),
                    menuLabel = songMenuLabel,
                    playLabel = playLabel,
                    enabled = isExposed,
                    deferColdArtwork = deferColdArtwork,
                    onPlay = {
                        libraryBrowseViewModel.playSongs(
                            songs = songs,
                            startIndex = index,
                            sourceContext = sourceContext,
                            shuffle = false,
                        )
                    },
                    onOpenMenu = openMenu,
                    subtitleOverride = trackSubtitle,
                )
                if (index < songs.lastIndex) AmHairlineDivider(startIndent = DAILY_TRACK_DIVIDER_START_INDENT)
            }
        }
    }
}

// Keep menu ownership local; do not dismiss an unrelated surface's newer global menu.
private class DailyMenuOwner {
    var request: AmContextMenuRequest? = null
}

@Composable
internal fun DailyRecommendationsRouteHost(
    activeServer: ServerConfig,
    route: BrowseRoute.DailyRecommendations,
    dailyViewModel: DailyRecommendationsViewModel,
    libraryBrowseViewModel: LibraryBrowseViewModel,
    offlineMode: Boolean,
    listState: LazyListState,
    isCurrentDetail: () -> Boolean,
    isExposed: Boolean,
    onBack: () -> Unit,
    onOpenAlbum: (ServerId, String, String?, AlbumZoomAnchor?) -> Unit,
    onScrollMinimizedChanged: (Boolean) -> Unit,
) {
    val observed by dailyViewModel.state.collectAsStateWithLifecycle()
    val state = observed.forScope(route, dailyViewModel.state.value.sessionGeneration)
    val trackIndicator by libraryBrowseViewModel.activeTrackIndicator.collectAsStateWithLifecycle()
    val contextMenu = LocalAmContextMenuState.current
    val context = LocalContext.current
    val playlistActions = LocalPlaylistActions.current
    val songActions = LocalSongActions.current
    val toastController = LocalWeiloToastController.current
    val menuOwner = remember(route) { DailyMenuOwner() }
    val trackIds = remember(state.songs) { state.songs.map { it.id } }
    DisposableEffect(contextMenu, menuOwner, state.sessionGeneration, state.day, state.revision, trackIds, isExposed) {
        onDispose {
            val ownedRequest = menuOwner.request
            if (ownedRequest != null && contextMenu != null &&
                (contextMenu.currentRequest == null || contextMenu.currentRequest === ownedRequest)
            ) {
                contextMenu.dismissImmediately()
            }
            menuOwner.request = null
        }
    }

    fun canActOnPage(): Boolean {
        val current = dailyViewModel.state.value
        return isCurrentDetail() && state.isFor(route) && current.isFor(route) &&
            current.sessionGeneration == state.sessionGeneration && current.day == state.day &&
            current.revision == state.revision
    }
    fun canActOnSong(song: Song) = canActOnPage() && dailyViewModel.canActOn(state, song)

    val refreshLabel = stringResource(R.string.daily_recommendations_refresh)
    val refreshIcon = WeiloMochiIcons.refresh()
    val notInterestedLabel = stringResource(R.string.daily_recommendations_not_interested)
    val notInterestedToast = stringResource(R.string.daily_recommendations_not_interested_toast)
    val notInterestedIcon = WeiloMochiIcons.remove()
    val overflowLabel = stringResource(R.string.daily_recommendations_options)
    val songMenuLabel = stringResource(R.string.daily_recommendations_song_options)
    val playLabel = stringResource(R.string.daily_recommendations_play)
    val shuffleLabel = stringResource(R.string.daily_recommendations_shuffle)
    val playDescription = stringResource(R.string.daily_recommendations_play_label)
    val shuffleDescription = stringResource(R.string.daily_recommendations_shuffle_label)
    val title = stringResource(R.string.daily_recommendations_queue_title)
    val status = recommendationStatus(state, showReadyDate = true)
    val feedback = state.message?.let { message ->
        when (message) {
            DailyRecommendationMessage.REFRESH_LIMIT -> stringResource(R.string.daily_recommendations_refresh_limit)
            DailyRecommendationMessage.NOTHING_NEW -> stringResource(R.string.daily_recommendations_nothing_new)
            DailyRecommendationMessage.OFFLINE_UNPLAYABLE -> stringResource(R.string.daily_recommendations_unplayable)
            DailyRecommendationMessage.UNAVAILABLE -> if (state.songs.isNotEmpty()) {
                stringResource(R.string.daily_recommendations_unavailable)
            } else null
            DailyRecommendationMessage.WAITING_FOR_CATALOG -> null
        }
    }
    val colors = AmTheme.colors
    val appMenuBackdrop = LocalLiquidBackdrop.current
    val deferColdArtwork = LocalIsNavTransitioning.current
    if (isExposed) BindDockScrollMinimization(listState, onScrollMinimizedChanged)
    DailyRecommendationsGlassScaffold(
        title = title,
        listState = listState,
        onBack = onBack,
        moreEnabled = isExposed && state.isFor(route) && !state.refreshing,
        moreContentDescription = overflowLabel,
        onOpenMoreMenu = { anchorY, anchorBounds ->
            if (canActOnPage() && contextMenu != null && !dailyViewModel.state.value.refreshing) {
                contextMenu.show(
                    actions = persistentListOf(
                        AmContextMenuAction("daily_refresh", refreshLabel, refreshIcon),
                    ),
                    anchorYFraction = anchorY,
                    anchorBoundsInRoot = anchorBounds,
                    anchorId = DAILY_RECOMMENDATIONS_MORE_ANCHOR_ID,
                    isDarkSurface = colors.isDark,
                    backdrop = appMenuBackdrop,
                    onAction = { if (canActOnPage()) dailyViewModel.refresh() },
                )
                menuOwner.request = contextMenu.currentRequest
            }
        },
    ) { collapseState ->
        item(key = "daily_header", contentType = "daily_header") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 16.dp)) {
                MochiText(
                    text = title,
                    style = AmTheme.typography.largeTitle,
                    color = colors.labelPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    minFontScale = 0.85f,
                    modifier = Modifier.graphicsLayer {
                        alpha = collapseState.largeTitleAlpha().coerceIn(0f, 1f)
                    },
                )
                if (state.isFor(route)) DailyCaption(activeServer.displayName())
                status?.let { DailyCaption(it) }
                if (state.refreshing && state.songs.isNotEmpty()) {
                    DailyCaption(stringResource(R.string.daily_recommendations_updating))
                }
                if (offlineMode && !activeServer.isLocalFolder) {
                    DailyCaption(stringResource(R.string.daily_recommendations_offline))
                }
                feedback?.let { DailyCaption(it) }
                if (state.songs.isNotEmpty()) {
                    DailyRecommendationsActionRow(
                        playLabel = playLabel,
                        shuffleLabel = shuffleLabel,
                        playDescription = playDescription,
                        shuffleDescription = shuffleDescription,
                        enabled = isExposed,
                        onPlay = { if (canActOnPage()) dailyViewModel.play(state, libraryBrowseViewModel) },
                        onShuffle = { if (canActOnPage()) dailyViewModel.play(state, libraryBrowseViewModel, shuffle = true) },
                    )
                }
            }
        }
        val isColdLoading = state.songs.isEmpty() && (
            state.refreshing ||
                (state.day == null && !state.ready && state.message == null)
            )
        if (isColdLoading) {
            item(key = "daily_loading_skeleton", contentType = "daily_loading_skeleton") {
                WeiloMochiTrackListSkeleton(
                    loading = true,
                    rowCount = 6,
                    showRankSlot = true,
                    rankSlotWidth = DAILY_TRACK_RANK_SLOT_WIDTH,
                    showArtwork = true,
                    artworkSize = 40.dp,
                    artworkShape = AmShapes.ArtworkThumb,
                    showSubtitle = true,
                    showTrailingActionSlot = true,
                    rowMinHeight = 52.dp,
                    horizontalPadding = 0.dp,
                    verticalRowPadding = 6.dp,
                    itemSpacing = 8.dp,
                    dividerStartIndent = DAILY_TRACK_DIVIDER_START_INDENT,
                )
            }
        }
        itemsIndexed(
            items = state.songs,
            key = { _, song -> "daily_track:${song.serverId.value}:${song.id}" },
            contentType = { _, _ -> "daily_track" },
        ) { index, song ->
            val sourceKey = "daily:${route.serverId.value}:${route.folderKey}:${song.id}"
            val artworkBounds = remember(sourceKey) { AlbumTileBoundsRef() }
            val cover = remember(song) { SubsonicCoverRequest.from(song, CoverArtTier.THUMBNAIL_240) }
            val openMenu: (Float, Rect) -> Unit = { anchorY, menuBounds ->
                if (canActOnSong(song) && contextMenu != null) {
                    contextMenu.showSongMenu(
                        song = song,
                        anchorYFraction = anchorY,
                        anchorBoundsInRoot = menuBounds,
                        isDarkSurface = colors.isDark,
                        backdrop = appMenuBackdrop,
                        accentColor = colors.brandPrimary,
                        showQueueActions = true,
                        onPlayNext = { if (canActOnSong(it)) dailyViewModel.enqueue(state, libraryBrowseViewModel, it, next = true) },
                        onPlayLater = { if (canActOnSong(it)) dailyViewModel.enqueue(state, libraryBrowseViewModel, it, next = false) },
                        onToggleStar = { if (canActOnSong(it)) songActions.toggleStar(it) },
                        onShare = { if (canActOnSong(it)) ShareMediaHelper.shareSong(context, it) },
                        onAddToPlaylist = { if (canActOnSong(it)) playlistActions.add(listOf(it)) },
                        onGoToAlbum = { serverId, albumId ->
                            if (canActOnSong(song)) {
                                val currentSong = dailyViewModel.state.value.songs.firstOrNull { it.id == song.id }
                                val hasMatchingThumbnail = cover != null && currentSong?.coverArtId == cover.coverArtId &&
                                    SingletonImageLoader.get(context).memoryCache?.get(MemoryCache.Key(cover.stableCacheKey)) != null
                                val anchor = if (hasMatchingThumbnail && artworkBounds.coordinates?.isAttached == true) {
                                    artworkBounds.toAnchor(sourceKey, AmArtworkRadii.ListThumbDp)
                                        ?.takeIf { it.visibleBoundsInRoot?.isEmpty == false }
                                } else null
                                onOpenAlbum(serverId, albumId, cover?.coverArtId, anchor)
                            }
                        },
                        onGoToArtists = { serverId, refs -> if (canActOnSong(song)) songActions.goToArtists(serverId, refs) },
                        onShowMediaInfo = { if (canActOnSong(it)) songActions.showMediaInfo(it) },
                        leadingActions = listOf(
                            AmContextMenuAction(
                                id = "daily_not_interested",
                                label = notInterestedLabel,
                                icon = notInterestedIcon,
                                isDestructive = true,
                                groupId = -1,
                                testTag = "daily_recommendations_not_interested",
                            ),
                        ),
                        onLeadingAction = { action ->
                            if (action.id == "daily_not_interested" && canActOnSong(song)) {
                                dailyViewModel.dislike(state, song)
                                (AppToastBridge.current ?: toastController).showInfo(notInterestedToast)
                            }
                        },
                    )
                    menuOwner.request = contextMenu.currentRequest
                }
            }
            val playbackIndicator = resolveDailyTrackIndicator(
                songId = song.id,
                activeTrack = trackIndicator,
                animateWhenPlaying = isExposed,
            )
            DailyRecommendationTrackRow(
                song = song,
                rank = index + 1,
                playbackIndicator = playbackIndicator,
                cover = cover,
                artworkModifier = Modifier.albumZoomSourceArtwork(sourceKey, artworkBounds),
                menuLabel = songMenuLabel,
                playLabel = playLabel,
                enabled = isExposed,
                deferColdArtwork = deferColdArtwork,
                onPlay = { if (canActOnSong(song)) dailyViewModel.play(state, libraryBrowseViewModel, songId = song.id) },
                onOpenMenu = openMenu,
            )
            if (index < state.songs.lastIndex) AmHairlineDivider(startIndent = DAILY_TRACK_DIVIDER_START_INDENT)
        }
    }
}

internal enum class DailyTrackPlaybackIndicator {
    INACTIVE,
    PLAYING,
    PAUSED,
}

internal fun resolveDailyTrackIndicator(
    songId: String,
    activeTrack: ActiveTrackIndicator,
    animateWhenPlaying: Boolean = true,
): DailyTrackPlaybackIndicator = when {
    activeTrack.songId != songId -> DailyTrackPlaybackIndicator.INACTIVE
    activeTrack.isPlaying && animateWhenPlaying -> DailyTrackPlaybackIndicator.PLAYING
    else -> DailyTrackPlaybackIndicator.PAUSED
}

private const val DAILY_RECOMMENDATIONS_MORE_ANCHOR_ID = "daily_recommendations_more_menu"
private val DAILY_TRACK_RANK_SLOT_WIDTH = 22.dp
private val DAILY_TRACK_DIVIDER_START_INDENT = 70.dp

internal fun resolveDailyRecommendationsCornerGlassSpec(
    isDarkTheme: Boolean,
): DetailCornerGlassSpec = resolveDetailCornerGlassSpec(isLightSurface = !isDarkTheme)

@Composable
private fun DailyRecommendationsGlassScaffold(
    title: String,
    listState: LazyListState,
    onBack: () -> Unit,
    moreEnabled: Boolean,
    moreContentDescription: String,
    onOpenMoreMenu: (Float, Rect) -> Unit,
    content: LazyListScope.(collapseState: AmLargeTitleCollapseState) -> Unit,
) {
    val colors = AmTheme.colors
    val glassTier = LocalLiquidGlassTier.current
    val bottomClearance = LocalAmBottomChromePadding.current
    val isNavTransitioning = LocalIsNavTransitioning.current
    val browseBackdropAllowed = LocalAmBrowseBackdropAllowed.current
    val albumZoomController = LocalAlbumZoomController.current
    val isOccludedByAlbumZoom = albumZoomController != null &&
        albumZoomController.isActive &&
        albumZoomController.phase == JellyZoomPhase.SETTLED
    val topBarBackdrop = rememberLiquidBackdrop()
    val topBarBackdropEnabled = !isOccludedByAlbumZoom && browseBackdropAllowed()
    val dailyTopChromeKey = remember { AlbumZoomTopChromeKey() }
    val cornerGlassSpec = remember(colors.isDark) {
        resolveDailyRecommendationsCornerGlassSpec(colors.isDark)
    }
    val collapseState = rememberLargeTitleCollapseState(listState)
    val overscroll = rememberMochiOverscrollEffect()
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val topChromeClearance = statusBarTop + AmTopChromeMetrics.TopOffset + AmTopChromeMetrics.ControlRowHeight
    val backLabel = stringResource(R.string.daily_recommendations_back)

    CompositionLocalProvider(LocalAlbumZoomTopChromeKey provides dailyTopChromeKey) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.bgCanvas),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .liquidGlassSource(
                        backdrop = topBarBackdrop,
                        enabled = topBarBackdropEnabled,
                        freezeRecording = { isNavTransitioning },
                        onDrawOverlay = if (albumZoomController?.isActive == true) {
                            { backdropOriginInRoot ->
                                albumZoomController.drawPatchedSourceArtworkInBackdrop(
                                    key = dailyTopChromeKey,
                                    backdropOriginInRoot = backdropOriginInRoot,
                                    drawScope = this,
                                )
                            }
                        } else {
                            null
                        },
                    )
                    .background(colors.bgCanvas),
            ) {
                LazyColumn(
                    state = listState,
                    overscrollEffect = overscroll,
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("daily_recommendations_detail"),
                    contentPadding = PaddingValues(
                        start = 20.dp,
                        end = 20.dp,
                        top = topChromeClearance + 10.dp,
                        bottom = bottomClearance + 20.dp,
                    ),
                ) {
                    content(collapseState)
                }
            }

            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .albumZoomSourceTopChrome(dailyTopChromeKey),
            ) {
                AmTopProgressiveScrim(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .height(topChromeClearance + 18.dp),
                    baseColor = colors.bgCanvas,
                    backdrop = topBarBackdrop,
                    enableProgressiveBlur = topBarBackdropEnabled,
                )

                DetailCornerTopBar(
                    modifier = Modifier.align(Alignment.TopCenter),
                ) {
                    DetailCornerBackButton(
                        onClick = onBack,
                        spec = cornerGlassSpec,
                        iconTint = cornerGlassSpec.iconTint,
                        backdrop = topBarBackdrop,
                        glassTier = glassTier,
                        canSampleBackdrop = { topBarBackdropEnabled },
                        contentDescription = backLabel,
                        testTag = "daily_recommendations_back",
                        modifier = Modifier.align(Alignment.CenterStart),
                    )
                    MochiText(
                        text = title,
                        style = AmTheme.typography.navInlineTitle.copy(
                            textAlign = TextAlign.Center,
                        ),
                        color = colors.labelPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        minFontScale = 0.85f,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .fillMaxWidth(0.52f)
                            .graphicsLayer {
                                alpha = (1f - collapseState.largeTitleAlpha()).coerceIn(0f, 1f)
                            },
                    )
                    DailyCornerMoreButton(
                        spec = cornerGlassSpec,
                        iconTint = cornerGlassSpec.iconTint,
                        backdrop = topBarBackdrop,
                        glassTier = glassTier,
                        canSampleBackdrop = { topBarBackdropEnabled },
                        enabled = moreEnabled,
                        contentDescription = moreContentDescription,
                        anchorId = DAILY_RECOMMENDATIONS_MORE_ANCHOR_ID,
                        testTag = "daily_recommendations_more",
                        onOpenMenu = onOpenMoreMenu,
                        modifier = Modifier.align(Alignment.CenterEnd),
                    )
                }
            }
        }
    }
}

@Composable
private fun DailyCornerMoreButton(
    spec: DetailCornerGlassSpec,
    iconTint: Color,
    backdrop: LiquidBackdrop?,
    glassTier: LiquidGlassTier,
    canSampleBackdrop: () -> Boolean,
    enabled: Boolean,
    contentDescription: String,
    anchorId: String,
    testTag: String,
    onOpenMenu: (Float, Rect) -> Unit,
    modifier: Modifier = Modifier,
) {
    val dragSession = LocalLiquidMenuDragSession.current
    val glassEnv = LocalLiquidGlassEnvironment.current
    val tuning = LocalLiquidGlassTuning.current
    val pressHighlightTuning = tuning.pressHighlight
    val buttonOptics = tuning.optics.buttonDefault
    val lensSupported = remember { isLiquidGlassLensSupportedShape(CircleShape) }
    val currentCanSample by rememberUpdatedState(canSampleBackdrop)

    Box(
        modifier = modifier
            .size(DetailCornerChromeMetrics.ControlHeight)
            .previewChromeCapsuleOccluder(
                zone = PreviewChromeOccluderZone.TOP_CAPSULE,
                alphaProvider = { dragSession?.triggerVisibilityAlpha(anchorId) ?: 1f },
            )
            .testTag(testTag)
            .semantics {
                role = Role.Button
                this.contentDescription = contentDescription
            }
            .graphicsLayer {
                val sourceAlpha = dragSession?.triggerVisibilityAlpha(anchorId) ?: 1f
                alpha = (if (enabled) 1f else 0.45f) * sourceAlpha
            }
            .amContextMenuAnchorTrigger(
                onTap = null,
                enabled = enabled,
                isInScrollableContainer = false,
                bloomShape = CircleShape,
                anchorId = anchorId,
                onOpenMenuLabel = contentDescription,
                onOpenMenu = onOpenMenu,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .matchParentSize()
                .liquidBackdropSurface(
                    backdrop = backdrop,
                    shape = { CircleShape },
                    glassTier = glassTier,
                    effects = { _ ->
                        val isFullyHidden =
                            (dragSession?.triggerVisibilityAlpha(anchorId) ?: 1f) <= 0.001f
                        if (isFullyHidden || !currentCanSample()) {
                            LiquidBackdropEffects.Disabled
                        } else {
                            LiquidBackdropEffects(
                                blurRadiusPx = buttonOptics.blurRadius.toPx(),
                                refractionHeightPx = buttonOptics.refractionHeight.toPx(),
                                refractionAmountPx = buttonOptics.refractionAmount.toPx(),
                                depthEffect = buttonOptics.depthEffect,
                                chromaticAberration = buttonOptics.chromaticAberration,
                                applyVibrancy = buttonOptics.vibrancy,
                                faceRecipe = resolveDetailCornerFaceRecipe(
                                    lightSurfaceWeight = spec.lightSurfaceWeight,
                                    isOled = glassEnv.isOled,
                                ),
                            )
                        }
                    },
                    highlight = {
                        val isFullyHidden =
                            (dragSession?.triggerVisibilityAlpha(anchorId) ?: 1f) <= 0.001f
                        if (isFullyHidden || !lensSupported || !currentCanSample()) {
                            null
                        } else {
                            LiquidBackdropHighlight(
                                width = 0.65.dp,
                                blurRadius = 0.6.dp,
                                alpha = computeDetailCornerPressHighlightAlpha(
                                    lightSurfaceWeight = spec.lightSurfaceWeight,
                                    boost = 0f,
                                    tuning = pressHighlightTuning,
                                ),
                                color = Color.White.copy(
                                    alpha = computeDetailCornerPressHighlightColorAlpha(
                                        lightSurfaceWeight = spec.lightSurfaceWeight,
                                        tuning = pressHighlightTuning,
                                    ),
                                ),
                                angle = 45f,
                                falloff = 1.15f,
                            )
                        }
                    },
                    shadow = {
                        val sourceAlpha = dragSession?.triggerVisibilityAlpha(anchorId) ?: 1f
                        if (sourceAlpha < 0.999f) {
                            return@liquidBackdropSurface null
                        }
                        LiquidBackdropShadow(
                            radius = 8.dp,
                            color = Color.Black.copy(
                                alpha = computeDetailCornerShadowAlpha(
                                    spec = spec,
                                    boost = 0f,
                                ),
                            ),
                            alpha = 1f,
                        )
                    },
                    canSampleBackdrop = {
                        currentCanSample() &&
                            (dragSession?.triggerVisibilityAlpha(anchorId) ?: 1f) > 0.001f
                    },
                    onDrawSurface = {
                        if (spec.secondaryScrim.alpha > 0.001f) {
                            drawRect(color = spec.secondaryScrim)
                        }
                        if (spec.primaryFill.alpha > 0.001f) {
                            drawRect(color = spec.primaryFill)
                        }
                    },
                    onDrawFront = {
                        drawDualContrastGlassContour(
                            shape = CircleShape,
                            isLightSurface = spec.isLightSurface,
                            edgeBoost = 0f,
                            tuning = pressHighlightTuning,
                            lightSurfaceWeight = spec.lightSurfaceWeight,
                        )
                    },
                    fallback = {
                        this
                            .clip(CircleShape)
                            .drawWithContent {
                                if (spec.fallbackSecondaryScrim.alpha > 0.001f) {
                                    drawRect(color = spec.fallbackSecondaryScrim)
                                }
                                if (spec.fallbackPrimaryFill.alpha > 0.001f) {
                                    drawRect(color = spec.fallbackPrimaryFill)
                                }
                                drawContent()
                                drawDualContrastGlassContour(
                                    shape = CircleShape,
                                    isLightSurface = spec.isLightSurface,
                                    edgeBoost = 0f,
                                    tuning = pressHighlightTuning,
                                    lightSurfaceWeight = spec.lightSurfaceWeight,
                                )
                            }
                    },
                ),
        )
        Image(
            painter = rememberVectorPainter(WeiloMochiIcons.ellipsisHorizontal()),
            contentDescription = null,
            colorFilter = ColorFilter.tint(iconTint),
            modifier = Modifier.size(DetailCornerChromeMetrics.MoreIconSize),
        )
    }
}

@Composable
private fun DailyRecommendationsActionRow(
    playLabel: String,
    shuffleLabel: String,
    playDescription: String,
    shuffleDescription: String,
    enabled: Boolean,
    onPlay: () -> Unit,
    onShuffle: () -> Unit,
) {
    val colors = AmTheme.colors
    val baseTonal = weiloMochiButtonColors(style = MochiButtonStyle.Tonal)
    val shuffleColors = remember(
        baseTonal,
        colors.brandContainer,
        colors.brandText,
        colors.brandPrimary,
    ) {
        baseTonal.copy(
            container = colors.brandContainer,
            content = colors.brandText,
            glow = colors.brandPrimary.copy(alpha = 0.22f),
        )
    }
    val playInk = if (enabled) colors.onBrandPrimary else colors.labelTertiary
    val shuffleInk = if (enabled) colors.brandText else colors.labelTertiary
    WeiloMochiButtonGroup(
        modifier = Modifier.fillMaxWidth(),
        spacing = 12.dp,
    ) {
        WeiloMochiButton(
            onClick = onPlay,
            modifier = Modifier
                .weight(1f)
                .testTag("daily_recommendations_play")
                .semantics { contentDescription = playDescription },
            enabled = enabled,
            style = MochiButtonStyle.Filled,
            yieldToScroll = true,
            minHeight = 48.dp,
        ) {
            DailyIcon(AmIcons.Play, Modifier.size(16.dp), tint = playInk)
            MochiText(text = playLabel, style = AmTheme.typography.headline, color = playInk)
        }
        WeiloMochiButton(
            onClick = onShuffle,
            modifier = Modifier
                .weight(1f)
                .testTag("daily_recommendations_shuffle")
                .semantics { contentDescription = shuffleDescription },
            enabled = enabled,
            style = MochiButtonStyle.Tonal,
            colors = shuffleColors,
            yieldToScroll = true,
            minHeight = 48.dp,
        ) {
            DailyIcon(AmIcons.Shuffle, Modifier.size(16.dp), tint = shuffleInk)
            MochiText(text = shuffleLabel, style = AmTheme.typography.headline, color = shuffleInk)
        }
    }
}

@Composable
private fun DailyRecommendationTrackRow(
    song: Song,
    rank: Int,
    playbackIndicator: DailyTrackPlaybackIndicator,
    cover: SubsonicCoverRequest?,
    artworkModifier: Modifier,
    menuLabel: String,
    playLabel: String,
    enabled: Boolean,
    deferColdArtwork: Boolean,
    onPlay: () -> Unit,
    onOpenMenu: (Float, Rect) -> Unit,
    subtitleOverride: String? = null,
) {
    val colors = AmTheme.colors
    val isCurrent = playbackIndicator != DailyTrackPlaybackIndicator.INACTIVE
    val isPlaying = playbackIndicator == DailyTrackPlaybackIndicator.PLAYING
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 52.dp)
                .testTag("daily_track_${song.id}")
                .weiloTrackRowPressFeedback(shape = AmShapes.ArtworkCard, tint = colors.labelPrimary, alpha = 0.11f)
                .amContextMenuAnchorTrigger(
                    onTap = onPlay,
                    onTapLabel = playLabel,
                    onOpenMenuLabel = menuLabel,
                    enabled = enabled,
                    mergeDescendants = true,
                    onOpenMenu = onOpenMenu,
                )
                .padding(end = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier.width(DAILY_TRACK_RANK_SLOT_WIDTH),
                contentAlignment = Alignment.Center,
            ) {
                if (isCurrent) {
                    AmNowPlayingEqualizerBars(
                        isPlaying = isPlaying,
                        barColor = colors.brandPrimary,
                        modifier = Modifier
                            .semantics(mergeDescendants = true) {}
                            .testTag("now_playing_equalizer"),
                    )
                } else {
                    MochiText(
                        text = "$rank",
                        style = AmTheme.typography.caption1.tabularNumbers,
                        color = colors.labelSecondary,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
            AmCoverArtwork(
                request = cover,
                contentDescription = null,
                shape = AmShapes.ArtworkThumb,
                deferColdLoad = deferColdArtwork,
                modifier = artworkModifier.size(40.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                MochiText(
                    text = song.title,
                    style = AmTheme.typography.body.copy(
                        fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                    ),
                    color = if (isCurrent) colors.brandText else colors.labelPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                MochiText(
                    text = subtitleOverride ?: song.displayArtist,
                    style = AmTheme.typography.caption1,
                    color = colors.labelSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        AmTrackMoreButton(
            tint = colors.labelSecondary,
            onOpenMenu = onOpenMenu,
            contentDescription = menuLabel,
            onClickLabel = menuLabel,
            enabled = enabled,
            testTag = "daily_track_more_${song.id}",
        )
    }
}

@Composable
private fun DailyIcon(
    icon: ImageVector,
    modifier: Modifier,
    tint: Color = AmTheme.colors.labelPrimary,
) {
    Image(icon, contentDescription = null, modifier = modifier, colorFilter = ColorFilter.tint(tint))
}

@Composable
private fun DailyCaption(text: String) {
    MochiText(text = text, style = AmTheme.typography.subhead, color = AmTheme.colors.labelSecondary)
}

@Composable
internal fun recommendationStatus(state: DailyRecommendationsUiState, showReadyDate: Boolean): String? {
    val day = state.day
    if (state.songs.isNotEmpty() && day != null && (state.previous || showReadyDate)) {
        val locale = LocalConfiguration.current.locales[0]
        val date = remember(day, locale) { LocalDate.ofEpochDay(day).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)) }
        return if (state.previous) stringResource(R.string.daily_recommendations_previous_date, date) else date
    }
    return when {
        state.songs.isNotEmpty() -> null
        state.refreshing -> stringResource(R.string.daily_recommendations_updating)
        state.message == DailyRecommendationMessage.WAITING_FOR_CATALOG -> stringResource(R.string.daily_recommendations_waiting)
        state.message == DailyRecommendationMessage.UNAVAILABLE -> stringResource(R.string.daily_recommendations_unavailable)
        state.day != null || state.ready -> stringResource(R.string.daily_recommendations_empty)
        else -> stringResource(R.string.daily_recommendations_loading)
    }
}
