package com.amplayer.navidrome.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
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
import com.amplayer.navidrome.core.designsystem.components.AmNowPlayingEqualizerBars
import com.amplayer.navidrome.core.designsystem.components.LocalAmBottomChromePadding
import com.amplayer.navidrome.core.designsystem.components.rememberLargeTitleCollapseState
import com.amplayer.navidrome.core.designsystem.cover.AmCoverArtwork
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButtonGroup
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIconButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiTrackListSkeleton
import com.amplayer.navidrome.core.designsystem.mochi.weiloTrackRowPressFeedback
import com.amplayer.navidrome.core.designsystem.theme.AmArtworkRadii
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.QueueSourceType
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.PluginDailyRecommendSongs
import com.amplayer.navidrome.ui.common.AmTrackMoreButton
import com.amplayer.navidrome.ui.common.ShareMediaHelper
import com.amplayer.navidrome.ui.navigation.AlbumTileBoundsRef
import com.amplayer.navidrome.ui.navigation.AlbumZoomAnchor
import com.amplayer.navidrome.ui.navigation.BindDockScrollMinimization
import com.amplayer.navidrome.ui.navigation.BrowseRoute
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.ui.navigation.albumZoomSourceArtwork
import com.amplayer.navidrome.ui.common.LocalSongActions
import com.amplayer.navidrome.ui.playlists.LocalPlaylistActions
import com.amplayer.navidrome.ui.plugin.PluginLibraryState
import com.amplayer.navidrome.ui.plugin.withPluginLikedOverlay
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import ui.feice.mochi.basic.MochiButtonStyle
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
        val artists = remember(state.songs) {
            state.songs
                .asSequence()
                .map { it.displayArtist.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .take(3)
                .joinToString("、")
        }
        val base = if (artists.isNotEmpty()) {
            "${state.songs.size} 首 · $artists"
        } else {
            "${state.songs.size} 首"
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
        val artists = remember(songs) {
            songs
                .asSequence()
                .map { it.displayArtist.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .take(3)
                .joinToString("、")
        }
        val base = if (artists.isNotEmpty()) {
            "${songs.size} 首 · $artists"
        } else {
            "${songs.size} 首"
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
) {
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

    val collapseState = rememberLargeTitleCollapseState(listState)
    val deferColdArtwork = LocalIsNavTransitioning.current
    val overscroll = rememberMochiOverscrollEffect()
    if (isExposed) BindDockScrollMinimization(listState, onScrollMinimizedChanged)

    val sourceContext = remember(activeServer.id, title) {
        QueueSourceContext(
            title = title,
            type = QueueSourceType.DAILY_RECOMMENDATIONS,
            sourceId = "plugin_daily:${activeServer.id.value}",
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(AmTheme.colors.bgCanvas)
            .statusBarsPadding(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WeiloMochiIconButton(
                onClick = onBack,
                contentDescription = stringResource(R.string.daily_recommendations_back),
                size = 48.dp,
                style = MochiButtonStyle.Text,
                modifier = Modifier.testTag("daily_recommendations_back"),
            ) {
                DailyIcon(WeiloMochiIcons.chevronBack(), Modifier.size(22.dp))
            }
            Text(
                text = if (collapseState.isPinned) title else "",
                style = AmTheme.typography.navInlineTitle,
                color = AmTheme.colors.labelPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            AmTrackMoreButton(
                tint = AmTheme.colors.labelPrimary,
                testTag = "daily_recommendations_more",
                contentDescription = overflowLabel,
                onClickLabel = overflowLabel,
                enabled = isExposed && !pluginLibrary.isLoadingDailySongs,
                isInScrollableContainer = false,
                onOpenMenu = { anchorY, anchorBounds ->
                    if (contextMenu != null && !pluginLibrary.isLoadingDailySongs) {
                        contextMenu.show(
                            actions = persistentListOf(
                                AmContextMenuAction("plugin_daily_refresh", refreshLabel, refreshIcon),
                            ),
                            anchorYFraction = anchorY,
                            anchorBoundsInRoot = anchorBounds,
                            onAction = { libraryBrowseViewModel.refreshPluginDailyRecommendations() },
                        )
                    }
                },
            )
        }
        LazyColumn(
            state = listState,
            overscrollEffect = overscroll,
            modifier = Modifier.fillMaxSize().testTag("daily_recommendations_detail"),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = LocalAmBottomChromePadding.current + 20.dp),
        ) {
            item(key = "daily_header", contentType = "daily_header") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 16.dp)) {
                    Text(title, style = AmTheme.typography.largeTitle, color = AmTheme.colors.labelPrimary)
                    DailyCaption(activeServer.name)
                    DailyCaption(subtitle)
                    if (pluginLibrary.isLoadingDailySongs && songs.isNotEmpty()) {
                        DailyCaption(stringResource(R.string.daily_recommendations_updating))
                    }
                    if (songs.isNotEmpty()) {
                        WeiloMochiButtonGroup(
                            modifier = Modifier.fillMaxWidth(),
                            spacing = 8.dp,
                        ) {
                            WeiloMochiButton(
                                onClick = {
                                    libraryBrowseViewModel.playSongs(
                                        songs = songs,
                                        startIndex = 0,
                                        sourceContext = sourceContext,
                                        shuffle = false,
                                    )
                                },
                                modifier = Modifier.weight(1f).testTag("daily_recommendations_play")
                                    .semantics { contentDescription = playDescription },
                                enabled = isExposed,
                                style = MochiButtonStyle.Tonal,
                                minHeight = 48.dp,
                            ) {
                                DailyIcon(AmIcons.Play, Modifier.size(14.dp))
                                Text(playLabel)
                            }
                            WeiloMochiButton(
                                onClick = {
                                    libraryBrowseViewModel.playSongs(
                                        songs = songs,
                                        startIndex = 0,
                                        sourceContext = sourceContext,
                                        shuffle = true,
                                    )
                                },
                                modifier = Modifier.weight(1f).testTag("daily_recommendations_shuffle")
                                    .semantics { contentDescription = shuffleDescription },
                                enabled = isExposed,
                                style = MochiButtonStyle.Tonal,
                                minHeight = 48.dp,
                            ) {
                                DailyIcon(AmIcons.Shuffle, Modifier.size(14.dp))
                                Text(shuffleLabel)
                            }
                        }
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
    val collapseState = rememberLargeTitleCollapseState(listState)
    val deferColdArtwork = LocalIsNavTransitioning.current
    val overscroll = rememberMochiOverscrollEffect()
    if (isExposed) BindDockScrollMinimization(listState, onScrollMinimizedChanged)
    Column(
        modifier = Modifier.fillMaxSize().background(AmTheme.colors.bgCanvas).statusBarsPadding(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WeiloMochiIconButton(
                onClick = onBack,
                contentDescription = stringResource(R.string.daily_recommendations_back),
                size = 48.dp,
                style = MochiButtonStyle.Text,
                modifier = Modifier.testTag("daily_recommendations_back"),
            ) {
                DailyIcon(WeiloMochiIcons.chevronBack(), Modifier.size(22.dp))
            }
            Text(
                text = if (collapseState.isPinned) title else "",
                style = AmTheme.typography.navInlineTitle,
                color = AmTheme.colors.labelPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            AmTrackMoreButton(
                tint = AmTheme.colors.labelPrimary,
                testTag = "daily_recommendations_more",
                contentDescription = overflowLabel,
                onClickLabel = overflowLabel,
                enabled = isExposed && state.isFor(route) && !state.refreshing,
                isInScrollableContainer = false,
                onOpenMenu = { anchorY, anchorBounds ->
                    if (canActOnPage() && contextMenu != null && !dailyViewModel.state.value.refreshing) {
                        contextMenu.show(
                            actions = persistentListOf(
                                AmContextMenuAction("daily_refresh", refreshLabel, refreshIcon),
                            ),
                            anchorYFraction = anchorY,
                            anchorBoundsInRoot = anchorBounds,
                            onAction = { if (canActOnPage()) dailyViewModel.refresh() },
                        )
                        menuOwner.request = contextMenu.currentRequest
                    }
                },
            )
        }
        LazyColumn(
            state = listState,
            overscrollEffect = overscroll,
            modifier = Modifier.fillMaxSize().testTag("daily_recommendations_detail"),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = LocalAmBottomChromePadding.current + 20.dp),
        ) {
            item(key = "daily_header", contentType = "daily_header") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 16.dp)) {
                    Text(title, style = AmTheme.typography.largeTitle, color = AmTheme.colors.labelPrimary)
                    if (state.isFor(route)) DailyCaption(activeServer.name)
                    status?.let { DailyCaption(it) }
                    if (state.refreshing && state.songs.isNotEmpty()) {
                        DailyCaption(stringResource(R.string.daily_recommendations_updating))
                    }
                    if (offlineMode && !activeServer.isLocalFolder) {
                        DailyCaption(stringResource(R.string.daily_recommendations_offline))
                    }
                    feedback?.let { DailyCaption(it) }
                    if (state.songs.isNotEmpty()) {
                        WeiloMochiButtonGroup(
                            modifier = Modifier.fillMaxWidth(),
                            spacing = 8.dp,
                        ) {
                            WeiloMochiButton(
                                onClick = { if (canActOnPage()) dailyViewModel.play(state, libraryBrowseViewModel) },
                                modifier = Modifier.weight(1f).testTag("daily_recommendations_play")
                                    .semantics { contentDescription = playDescription },
                                enabled = isExposed,
                                style = MochiButtonStyle.Tonal,
                                minHeight = 48.dp,
                            ) {
                                DailyIcon(AmIcons.Play, Modifier.size(14.dp))
                                Text(playLabel)
                            }
                            WeiloMochiButton(
                                onClick = { if (canActOnPage()) dailyViewModel.play(state, libraryBrowseViewModel, shuffle = true) },
                                modifier = Modifier.weight(1f).testTag("daily_recommendations_shuffle")
                                    .semantics { contentDescription = shuffleDescription },
                                enabled = isExposed,
                                style = MochiButtonStyle.Tonal,
                                minHeight = 48.dp,
                            ) {
                                DailyIcon(AmIcons.Shuffle, Modifier.size(14.dp))
                                Text(shuffleLabel)
                            }
                        }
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

private val DAILY_TRACK_RANK_SLOT_WIDTH = 22.dp
private val DAILY_TRACK_DIVIDER_START_INDENT = 70.dp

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
                    Text(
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
private fun DailyIcon(icon: ImageVector, modifier: Modifier) {
    Image(icon, contentDescription = null, modifier = modifier, colorFilter = ColorFilter.tint(AmTheme.colors.labelPrimary))
}

@Composable
private fun DailyCaption(text: String) {
    Text(text, style = AmTheme.typography.subhead, color = AmTheme.colors.labelSecondary)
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
