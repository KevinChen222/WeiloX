package com.amplayer.navidrome.ui.plugin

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
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import ui.feice.mochi.basic.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.RegisterAutomationScrollContainer
import com.amplayer.navidrome.automation.ui.computeOneBasedOccurrences
import com.amplayer.navidrome.automation.ui.pluginSectionItemEntryId
import com.amplayer.navidrome.automation.ui.uiAutomationTarget
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.core.contextmenu.amContextMenuAnchorTrigger
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.AmNowPlayingEqualizerBars
import com.amplayer.navidrome.core.designsystem.components.amTrackRowPressIndication
import com.amplayer.navidrome.core.designsystem.components.rememberAmHaptics
import com.amplayer.navidrome.core.designsystem.components.rememberLargeTitleCollapseState
import com.amplayer.navidrome.core.designsystem.cover.AmCoverArtwork
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.weiloMochiButtonColors
import com.amplayer.navidrome.core.designsystem.mochi.weiloTrackRowPressFeedback
import com.amplayer.navidrome.core.designsystem.theme.AmArtworkRadii
import com.amplayer.navidrome.core.designsystem.theme.AmHardwareShapes
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidmenu.liquidMenuPressAnticipation
import com.amplayer.navidrome.core.liquidmenu.rememberLiquidMenuPressAnticipationState
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.isPodcastEpisode
import com.amplayer.navidrome.core.source.PluginItemType
import com.amplayer.navidrome.core.source.PluginLibrarySectionSpec
import com.amplayer.navidrome.ui.AlbumQuickPlayMode
import com.amplayer.navidrome.ui.HomeShelfItem
import com.amplayer.navidrome.ui.LibraryGridAlbumCard
import com.amplayer.navidrome.ui.LibrarySubPageLargeTitle
import com.amplayer.navidrome.ui.LibrarySubPageScaffold
import com.amplayer.navidrome.ui.common.AmTrackMoreButton
import com.amplayer.navidrome.ui.common.ArtistAvatarArtwork
import com.amplayer.navidrome.ui.common.LocalCustomArtworkState
import com.amplayer.navidrome.ui.common.LocalSongActions
import com.amplayer.navidrome.ui.common.rateSongCallbackFor
import com.amplayer.navidrome.ui.common.PlaylistCoverArtwork
import com.amplayer.navidrome.ui.common.PluginAndPodcastIcons
import com.amplayer.navidrome.ui.common.TrackSwipeActionRow
import com.amplayer.navidrome.ui.common.captureEntityPreviewTriggerBounds
import com.amplayer.navidrome.ui.common.formatEpisodeMetaLine
import com.amplayer.navidrome.ui.common.resolveCachedPlaylistCoverPainter
import com.amplayer.navidrome.ui.common.resolvePlaylistCoverSignature
import com.amplayer.navidrome.ui.common.toPreviewCard
import com.amplayer.navidrome.ui.formatLibraryGridAlbumSubtitle
import com.amplayer.navidrome.ui.navigation.AlbumZoomAnchor
import com.amplayer.navidrome.ui.navigation.AnchorCardKey
import com.amplayer.navidrome.ui.navigation.BindDockScrollMinimization
import com.amplayer.navidrome.ui.navigation.LocalAnchorCardRegistry
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.ui.navigation.LocalMochiCardExpandParentRoute
import com.amplayer.navidrome.ui.navigation.LocalMochiCardExpandRegistry
import com.amplayer.navidrome.ui.navigation.MochiCardExpandKey
import com.amplayer.navidrome.ui.navigation.anchorCardSource
import com.amplayer.navidrome.ui.navigation.mochiCardExpandSource
import com.amplayer.navidrome.ui.playlists.LocalPlaylistActions
import com.amplayer.navidrome.ui.showAlbumMenu
import com.amplayer.navidrome.ui.showPlaylistMenu
import com.amplayer.navidrome.ui.showSongMenu
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiEmptyState
import ui.feice.mochi.basic.MochiRefreshIndicator
import ui.feice.mochi.basic.mochiRefreshHold
import ui.feice.mochi.basic.rememberMochiRefreshState
import ui.feice.mochi.effect.overscroll.rememberMochiOverscrollEffect

/**
 * Reusable 100%-Mochi screen for any plugin-declared [PluginLibrarySectionSpec] (for example a
 * user's cloud locker, saved voices, or custom curated collection).
 */
@Composable
internal fun PluginCustomLibrarySectionScreen(
    section: PluginLibrarySectionSpec,
    sectionState: PluginCustomLibrarySectionState,
    showPluginSignInPrompt: Boolean,
    currentPlayingSongId: String?,
    isPlaying: Boolean,
    canToggleSubscribePodcast: (Podcast) -> Boolean,
    isPodcastSubscribed: (Podcast) -> Boolean,
    onEnsureLoaded: (forceRefresh: Boolean) -> Unit,
    onLoadMore: () -> Unit,
    onPlaySongsAtIndex: (songs: List<Song>, startIndex: Int, shuffle: Boolean) -> Unit,
    onPlayPodcastEpisode: (Song) -> Unit,
    onOpenAlbum: (Album) -> Unit,
    onOpenAlbumWithAnchor: ((Album, AlbumZoomAnchor) -> Unit)? = null,
    onPlayAlbumQuick: (Album, AlbumQuickPlayMode) -> Unit,
    onOpenArtist: (Artist) -> Unit,
    onOpenPlaylist: (Playlist) -> Unit,
    onPlayPlaylistQuick: (Playlist, Boolean) -> Unit,
    onPlayPlaylistNext: ((Playlist) -> Unit)? = null,
    onPlayPlaylistLater: ((Playlist) -> Unit)? = null,
    onOpenPodcast: (Podcast) -> Unit,
    onPlayPodcastLatest: (Podcast) -> Unit,
    onToggleSubscribePodcast: ((Podcast) -> Unit)? = null,
    onOpenPluginAuth: ((PluginAuthTab?) -> Unit)? = null,
    onBack: () -> Unit,
    onScrollMinimizedChanged: (Boolean) -> Unit = {},
    handleSystemBack: Boolean = true,
    gridState: LazyGridState = rememberLazyGridState(),
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val latestOnEnsureLoaded by rememberUpdatedState(onEnsureLoaded)
    val latestOnLoadMore by rememberUpdatedState(onLoadMore)
    val latestIsLoading by rememberUpdatedState(sectionState.isLoading)

    LaunchedEffect(section.id) {
        latestOnEnsureLoaded(false)
    }

    LaunchedEffect(gridState, section.id, sectionState.page, sectionState.isEnd, sectionState.isLoading, showPluginSignInPrompt) {
        if (section.requiresAuth && showPluginSignInPrompt) return@LaunchedEffect
        if (sectionState.isEnd || sectionState.isLoading || sectionState.page <= 0) return@LaunchedEffect
        snapshotFlow {
            val info = gridState.layoutInfo
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            lastVisible to info.totalItemsCount
        }.distinctUntilChanged().collect { (lastVisible, total) ->
            val threshold = when (section.itemType) {
                PluginItemType.SONG, PluginItemType.PODCAST_EPISODE -> 10
                PluginItemType.ARTIST -> 8
                PluginItemType.ALBUM, PluginItemType.PLAYLIST, PluginItemType.PODCAST -> 4
            }
            if (total > 0 && lastVisible >= total - threshold) {
                latestOnLoadMore()
            }
        }
    }

    val overscroll = rememberMochiOverscrollEffect()
    val refreshState = rememberMochiRefreshState(
        overscroll = overscroll,
        onRefresh = {
            latestOnEnsureLoaded(true)
            withTimeoutOrNull(250L) {
                snapshotFlow { latestIsLoading }.first { it }
            }
            if (latestIsLoading) {
                withTimeoutOrNull(12_000L) {
                    snapshotFlow { latestIsLoading }.first { !it }
                }
            } else {
                delay(200L)
            }
        },
    )

    BindDockScrollMinimization(
        gridState = gridState,
        onScrollMinimizedChanged = onScrollMinimizedChanged,
        allowUpwardExpand = true,
    )
    val collapseState = rememberLargeTitleCollapseState(gridState)
    RegisterAutomationScrollContainer("plugin.library.section", aliasId = "plugin.library.section:${section.id}", gridState = gridState, collapseState = collapseState)

    LibrarySubPageScaffold(
        pageTitle = section.title,
        testTag = "library_subpage_custom_section_${section.id}",
        collapseState = collapseState,
        onBack = onBack,
        handleSystemBack = handleSystemBack,
        modifier = modifier,
    ) { contentPadding ->
        Box(modifier = Modifier.fillMaxSize()) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                state = gridState,
                overscrollEffect = overscroll,
                modifier = Modifier
                    .fillMaxSize()
                    .mochiRefreshHold(refreshState)
                    .testTag("custom_section_grid_${section.id}"),
                contentPadding = contentPadding,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalArrangement = Arrangement.spacedBy(0.dp),
            ) {
                item(key = "subpage_large_title", span = { GridItemSpan(maxLineSpan) }) {
                    Column(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        LibrarySubPageLargeTitle(title = section.title, collapseState = collapseState, bottomPadding = 0.dp)
                        val count = sectionState.displayCountFor(section.itemType)
                        val metaLine = buildString {
                            val sub = section.subtitle?.trim().orEmpty()
                            if (sub.isNotEmpty()) append(sub)
                            if (count > 0) {
                                if (isNotEmpty()) append(" · ")
                                append(stringResource(R.string.plugin_custom_section_items_count, count))
                            }
                        }
                        if (metaLine.isNotEmpty()) {
                            Text(
                                text = metaLine,
                                style = AmTheme.typography.subhead.tabularNumbers,
                                color = colors.labelSecondary,
                            )
                        }
                    }
                }

                pluginCustomLibrarySectionGridItems(
                    section = section,
                    sectionState = sectionState,
                    showPluginSignInPrompt = showPluginSignInPrompt,
                    currentPlayingSongId = currentPlayingSongId,
                    isPlaying = isPlaying,
                    canToggleSubscribePodcast = canToggleSubscribePodcast,
                    isPodcastSubscribed = isPodcastSubscribed,
                    onRetry = { latestOnEnsureLoaded(true) },
                    onPlaySongsAtIndex = onPlaySongsAtIndex,
                    onPlayPodcastEpisode = onPlayPodcastEpisode,
                    onOpenAlbum = onOpenAlbum,
                    onOpenAlbumWithAnchor = onOpenAlbumWithAnchor,
                    onPlayAlbumQuick = onPlayAlbumQuick,
                    onOpenArtist = onOpenArtist,
                    onOpenPlaylist = onOpenPlaylist,
                    onPlayPlaylistQuick = onPlayPlaylistQuick,
                    onPlayPlaylistNext = onPlayPlaylistNext,
                    onPlayPlaylistLater = onPlayPlaylistLater,
                    onOpenPodcast = onOpenPodcast,
                    onPlayPodcastLatest = onPlayPodcastLatest,
                    onToggleSubscribePodcast = onToggleSubscribePodcast,
                    onOpenPluginAuth = onOpenPluginAuth,
                )
            }

            MochiRefreshIndicator(
                state = refreshState,
                color = colors.brandPrimary,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = contentPadding.calculateTopPadding()),
            )
        }
    }
}

/**
 * Shared [LazyGridScope] item renderer for [PluginLibrarySectionSpec], reused by both
 * [PluginCustomLibrarySectionScreen] and [com.amplayer.navidrome.ui.LibraryStarredScreen] when a
 * custom section opts into `showInFavorites = true`.
 */
internal fun LazyGridScope.pluginCustomLibrarySectionGridItems(
    section: PluginLibrarySectionSpec,
    sectionState: PluginCustomLibrarySectionState,
    showPluginSignInPrompt: Boolean,
    currentPlayingSongId: String?,
    isPlaying: Boolean,
    canToggleSubscribePodcast: (Podcast) -> Boolean,
    isPodcastSubscribed: (Podcast) -> Boolean,
    onRetry: () -> Unit,
    onPlaySongsAtIndex: (songs: List<Song>, startIndex: Int, shuffle: Boolean) -> Unit,
    onPlayPodcastEpisode: (Song) -> Unit,
    onOpenAlbum: (Album) -> Unit,
    onOpenAlbumWithAnchor: ((Album, AlbumZoomAnchor) -> Unit)? = null,
    onPlayAlbumQuick: (Album, AlbumQuickPlayMode) -> Unit,
    onOpenArtist: (Artist) -> Unit,
    onOpenPlaylist: (Playlist) -> Unit,
    onPlayPlaylistQuick: (Playlist, Boolean) -> Unit,
    onPlayPlaylistNext: ((Playlist) -> Unit)? = null,
    onPlayPlaylistLater: ((Playlist) -> Unit)? = null,
    onOpenPodcast: (Podcast) -> Unit,
    onPlayPodcastLatest: (Podcast) -> Unit,
    onToggleSubscribePodcast: ((Podcast) -> Unit)? = null,
    onOpenPluginAuth: ((PluginAuthTab?) -> Unit)? = null,
) {
    val isEmpty = sectionState.isEmptyFor(section.itemType)

    if (section.requiresAuth && showPluginSignInPrompt && onOpenPluginAuth != null) {
        item(key = "custom_sec_signin_${section.id}", span = { GridItemSpan(maxLineSpan) }) {
            PluginLibrarySignInCard(onSignIn = { onOpenPluginAuth(null) }, modifier = Modifier.padding(top = 6.dp))
        }
        return
    }

    if (isEmpty && sectionState.isLoading) {
        item(
            key = "custom_sec_loading_${section.id}",
            span = { GridItemSpan(maxLineSpan) },
        ) {
            val colors = AmTheme.colors
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 48.dp),
                contentAlignment = Alignment.Center,
            ) {
                WeiloMochiActivityIndicator(
                    size = 24.dp,
                    color = colors.brandPrimary,
                )
            }
        }
        return
    }

    if (isEmpty && sectionState.errorMessage != null) {
        item(
            key = "custom_sec_error_${section.id}",
            span = { GridItemSpan(maxLineSpan) },
        ) {
            val colors = AmTheme.colors
            MochiEmptyState(
                title = section.title,
                message = sectionState.errorMessage,
                icon = {
                    WeiloMochiIcon(
                        spec = WeiloMochiIcons.AlertCircle,
                        size = 38.dp,
                        tint = colors.labelTertiary,
                    )
                },
                action = {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val remediation = sectionState.errorRemediation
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
                            ) {
                                Text(
                                    text = actionLabel,
                                    style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.onBrandPrimary,
                                )
                            }
                        }
                        WeiloMochiButton(
                            onClick = onRetry,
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
                modifier = Modifier.padding(top = 24.dp),
            )
        }
        return
    }

    if (isEmpty) {
        item(
            key = "custom_sec_empty_${section.id}",
            span = { GridItemSpan(maxLineSpan) },
        ) {
            MochiEmptyState(
                title = stringResource(R.string.plugin_custom_section_empty_title),
                message = stringResource(R.string.plugin_custom_section_empty_message),
                icon = {
                    WeiloMochiIcon(
                        spec = PluginAndPodcastIcons.specForSectionToken(section.safeIcon),
                        selected = false,
                        size = 40.dp,
                    )
                },
                modifier = Modifier
                    .padding(top = 24.dp)
                    .testTag("custom_section_empty_${section.id}"),
            )
        }
        return
    }

    when (section.itemType) {
        PluginItemType.SONG, PluginItemType.PODCAST_EPISODE -> {
            val tracks = sectionState.songs
            if (section.supportsPlayAll && tracks.isNotEmpty()) {
                item(
                    key = "custom_sec_play_actions_${section.id}",
                    span = { GridItemSpan(maxLineSpan) },
                ) {
                    val haptics = rememberAmHaptics()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CustomSectionActionButton(
                            label = stringResource(R.string.favorites_play_all),
                            icon = AmIcons.Play,
                            testTag = "custom_sec_play_all_${section.id}",
                            onClick = {
                                haptics.tick()
                                onPlaySongsAtIndex(tracks, 0, false)
                            },
                            modifier = Modifier.weight(1f),
                        )
                        CustomSectionActionButton(
                            label = stringResource(R.string.favorites_shuffle_all),
                            icon = AmIcons.Shuffle,
                            testTag = "custom_sec_shuffle_all_${section.id}",
                            onClick = {
                                haptics.tick()
                                onPlaySongsAtIndex(tracks, 0, true)
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            val trackOccurrences = computeOneBasedOccurrences(tracks.map { it.id })
            gridItemsIndexed(
                items = tracks,
                key = { idx, song -> "csec_${section.id}_tr_${idx}_${song.id}" },
                span = { _, _ -> GridItemSpan(maxLineSpan) },
                contentType = { _, _ -> "custom_section_track_row" },
            ) { index, song ->
                val itemEntryId = pluginSectionItemEntryId(index, song.id)
                val itemOcc = trackOccurrences.getOrElse(index) { 1 }
                val colors = AmTheme.colors
                val contextMenu = LocalAmContextMenuState.current
                val playlistActions = LocalPlaylistActions.current
                val songActions = LocalSongActions.current
                val appMenuBackdrop = LocalLiquidBackdrop.current
                val isNavTransitioning = LocalIsNavTransitioning.current
                val isCurrent = song.id == currentPlayingSongId
                val openMenu: (Float, Rect) -> Unit = { anchorY, anchorBounds ->
                    contextMenu?.showSongMenu(
                        song = song,
                        anchorYFraction = anchorY,
                        anchorBoundsInRoot = anchorBounds,
                        isDarkSurface = colors.isDark,
                        backdrop = appMenuBackdrop,
                        accentColor = colors.brandPrimary,
                        onPlaySingleSongOnly = songActions::playSingleSongOnly,
                        onPlayNext = songActions::playNext,
                        onPlayLater = songActions::playLater,
                        showQueueActions = true,
                        onToggleStar = songActions::toggleStar,
                        onAddToPlaylist = { playlistActions.add(listOf(it)) },
                        onGoToAlbum = songActions::goToAlbum,
                        onGoToPodcast = songActions::goToPodcast,
                        onGoToArtists = songActions::goToArtists,
                        onShowMediaInfo = songActions::showMediaInfo,
                        onRateSong = songActions.rateSongCallbackFor(song),
                    )
                }
                Column(modifier = Modifier.fillMaxWidth()) {
                    TrackSwipeActionRow(
                        itemKey = "csec_${section.id}_${index}_${song.id}",
                        song = song,
                        onPlayNext = { songActions.playNext(song) },
                        onPlayLater = { songActions.playLater(song) },
                        onAddToPlaylist = { playlistActions.add(listOf(song)) },
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().background(colors.bgCanvas)
                                .uiAutomationTarget("plugin.library.section.item", "listitem", song.title, song.id, itemEntryId, itemOcc, onClick = {
                                    if (section.itemType == PluginItemType.PODCAST_EPISODE || song.isPodcastEpisode) onPlayPodcastEpisode(song)
                                    else onPlaySongsAtIndex(tracks, index, false)
                                })
                                .testTag("custom_section_track_${song.id}"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            val rowInteraction = remember { MutableInteractionSource() }
                            val rowIndication = amTrackRowPressIndication()
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(AmHardwareShapes.ListThumb)
                                    .clickable(
                                        interactionSource = rowInteraction,
                                        indication = rowIndication,
                                        onClick = {
                                            if (section.itemType == PluginItemType.PODCAST_EPISODE || song.isPodcastEpisode) {
                                                onPlayPodcastEpisode(song)
                                            } else {
                                                onPlaySongsAtIndex(tracks, index, false)
                                            }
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
                                    val subtitle = if (section.itemType == PluginItemType.PODCAST_EPISODE || song.isPodcastEpisode) {
                                        formatEpisodeMetaLine(song, includePodcastTitle = true)
                                            .ifBlank { song.displayArtist }
                                    } else {
                                        buildString {
                                            append(song.displayArtist)
                                            val album = song.albumTitle?.trim().orEmpty()
                                            if (album.isNotEmpty()) {
                                                if (isNotEmpty()) append(" · ")
                                                append(album)
                                            }
                                        }
                                    }
                                    if (subtitle.isNotEmpty()) {
                                        Text(
                                            text = subtitle,
                                            style = AmTheme.typography.caption1,
                                            color = colors.labelSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                if (isCurrent) {
                                    AmNowPlayingEqualizerBars(isPlaying = isPlaying)
                                }
                            }
                            AmTrackMoreButton(
                                tint = colors.labelSecondary,
                                anchorId = itemEntryId,
                                modifier = Modifier.uiAutomationTarget(
                                    "plugin.library.section.item.more", "button", song.title, song.id, itemEntryId, itemOcc,
                                    onClick = { openMenu(0.5f, Rect.Zero) },
                                ),
                                onOpenMenu = openMenu,
                            )
                        }
                    }
                    if (index < tracks.lastIndex) {
                        AmHairlineDivider(startIndent = 54.dp)
                    }
                }
            }
        }

        PluginItemType.ALBUM -> {
            gridItems(
                items = sectionState.albums,
                key = { album -> "csec_${section.id}_al_${album.id}" },
                contentType = { "custom_section_album_card" },
            ) { album ->
                val colors = AmTheme.colors
                val contextMenu = LocalAmContextMenuState.current
                val playlistActions = LocalPlaylistActions.current
                val songActions = LocalSongActions.current
                val appMenuBackdrop = LocalLiquidBackdrop.current
                val isNavTransitioning = LocalIsNavTransitioning.current
                val sourceKey = "custom_sec_${section.id}_al_${album.id}"
                LibraryGridAlbumCard(
                    album = album,
                    sourceKey = sourceKey,
                    onOpenAlbum = onOpenAlbum,
                    onOpenAlbumWithAnchor = onOpenAlbumWithAnchor,
                    deferColdLoad = isNavTransitioning,
                    onLongPress = { triggerBounds, openDetail, openFromPreview ->
                        contextMenu?.showAlbumMenu(
                            album = album,
                            anchorYFraction = triggerBounds.anchorY,
                            anchorBoundsInRoot = triggerBounds.restingAnchorBounds,
                            anchorId = sourceKey,
                            isDarkSurface = colors.isDark,
                            backdrop = appMenuBackdrop,
                            accentColor = colors.brandPrimary,
                            previewCard = triggerBounds.toPreviewCard(
                                title = album.title,
                                subtitle = formatLibraryGridAlbumSubtitle(album),
                                coverRequest = SubsonicCoverRequest.from(album, CoverArtTier.GRID_400),
                                sourceCornerRadiusDp = AmArtworkRadii.GridCardDp,
                                onPreviewClick = openFromPreview,
                            ),
                            onAddToPlaylist = playlistActions::addAlbum,
                            onPlayNext = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_NEXT) },
                            onPlayLater = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_LATER) },
                            onOpenDetail = openDetail,
                            onToggleFavorite = songActions::toggleStarAlbum,
                            onGoToArtists = songActions::goToArtists,
                        )
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 16.dp),
                )
            }
        }

        PluginItemType.PLAYLIST -> {
            gridItems(
                items = sectionState.playlists,
                key = { playlist -> "csec_${section.id}_pl_${playlist.id}" },
                contentType = { "custom_section_playlist_card" },
            ) { playlist ->
                PluginPlaylistGridCard(
                    playlist = playlist,
                    sourceKey = "custom_sec_${section.id}_pl_${playlist.id}",
                    onOpenPlaylist = onOpenPlaylist,
                    onPlayPlaylistQuick = onPlayPlaylistQuick,
                    onPlayPlaylistNext = onPlayPlaylistNext,
                    onPlayPlaylistLater = onPlayPlaylistLater,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 16.dp),
                )
            }
        }

        PluginItemType.PODCAST -> {
            gridItems(
                items = sectionState.podcasts,
                key = { podcast -> "csec_${section.id}_pc_${podcast.id}" },
                contentType = { "custom_section_podcast_card" },
            ) { podcast ->
                val isNavTransitioning = LocalIsNavTransitioning.current
                PodcastGridCard(
                    podcast = podcast,
                    sourceKey = "custom_sec_${section.id}_pc_${podcast.id}",
                    onOpenPodcast = onOpenPodcast,
                    onPlayPodcastLatest = onPlayPodcastLatest,
                    canToggleSubscribe = canToggleSubscribePodcast(podcast),
                    isSubscribed = isPodcastSubscribed(podcast),
                    onToggleSubscribe = onToggleSubscribePodcast,
                    deferColdLoad = isNavTransitioning,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 16.dp),
                )
            }
        }

        PluginItemType.ARTIST -> {
            gridItemsIndexed(
                items = sectionState.artists,
                key = { idx, artist -> "csec_${section.id}_ar_${idx}_${artist.id}" },
                span = { _, _ -> GridItemSpan(maxLineSpan) },
                contentType = { _, _ -> "custom_section_artist_row" },
            ) { index, artist ->
                val colors = AmTheme.colors
                val isNavTransitioning = LocalIsNavTransitioning.current
                val mochiCardRegistry = LocalMochiCardExpandRegistry.current
                val parentRoute = LocalMochiCardExpandParentRoute.current
                val rowInteraction = remember { MutableInteractionSource() }
                val artistExpandKey = remember(artist.serverId, artist.id) { MochiCardExpandKey.ArtistRow(artist.serverId, artist.id) }
                val artistSourceId = "csec_${section.id}_ar_${index}_${artist.id}"
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .mochiCardExpandSource(artistExpandKey, artistSourceId, 14.dp, colors.bgCanvas)
                            .clip(AmHardwareShapes.ListThumb)
                            .weiloTrackRowPressFeedback(shape = AmHardwareShapes.ListThumb, interactionSource = rowInteraction)
                            .clickable(interactionSource = rowInteraction, indication = null) {
                                mochiCardRegistry?.selectSourceForNextTransition(artistExpandKey, parentRoute, artistSourceId)
                                onOpenArtist(artist)
                            }
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        ArtistAvatarArtwork(
                            artist = artist, tier = CoverArtTier.THUMBNAIL_240, contentDescription = artist.name,
                            shape = CircleShape, deferColdLoad = isNavTransitioning, modifier = Modifier.size(46.dp),
                            placeholderContent = { BasicText(text = artist.name.take(1).uppercase(), style = AmTheme.typography.headline.copy(color = colors.brandText)) },
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(text = artist.name, style = AmTheme.typography.body, color = colors.labelPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (artist.albumCount > 0) {
                                Text(text = stringResource(R.string.plugin_artist_albums_count, artist.albumCount), style = AmTheme.typography.caption1.tabularNumbers, color = colors.labelSecondary, maxLines = 1)
                            }
                        }
                    }
                    if (index < sectionState.artists.lastIndex) { AmHairlineDivider(startIndent = 58.dp) }
                }
            }
        }
    }

    if (sectionState.isLoading && !isEmpty) {
        item(
            key = "custom_sec_append_loading_${section.id}",
            span = { GridItemSpan(maxLineSpan) },
        ) {
            val colors = AmTheme.colors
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

@Composable
private fun PluginPlaylistGridCard(
    playlist: Playlist,
    sourceKey: String,
    onOpenPlaylist: (Playlist) -> Unit,
    onPlayPlaylistQuick: (Playlist, Boolean) -> Unit,
    onPlayPlaylistNext: ((Playlist) -> Unit)?,
    onPlayPlaylistLater: ((Playlist) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val context = LocalContext.current
    val contextMenu = LocalAmContextMenuState.current
    val songActions = LocalSongActions.current
    val appMenuBackdrop = LocalLiquidBackdrop.current
    val anchorRegistry = LocalAnchorCardRegistry.current
    val isNavTransitioning = LocalIsNavTransitioning.current
    val customCoverPath = LocalCustomArtworkState.current
        .playlistCoverPath(playlist.serverId, playlist.id)
    val anchorKey = remember(playlist.serverId, playlist.id) {
        AnchorCardKey.Playlist(playlist.serverId, playlist.id)
    }
    val coverSignature = remember(playlist.serverId, playlist.id, playlist.coverArtId, customCoverPath) {
        resolvePlaylistCoverSignature(playlist, customCoverPath)
    }
    val cachedBridgePainter = remember(context, playlist.serverId, playlist.id, playlist.coverArtId, customCoverPath) {
        resolveCachedPlaylistCoverPainter(
            context = context,
            playlist = playlist,
            customCoverPath = customCoverPath,
            preferredTier = CoverArtTier.GRID_400,
        )
    }
    var loadedPainter by remember(playlist.serverId, playlist.id, playlist.coverArtId, customCoverPath) {
        mutableStateOf<Painter?>(null)
    }
    val effectiveBridgePainter = loadedPainter ?: cachedBridgePainter
    LaunchedEffect(anchorRegistry, anchorKey, sourceKey, effectiveBridgePainter, coverSignature) {
        anchorRegistry?.updateSourceCoverSignature(anchorKey, coverSignature, sourceId = sourceKey)
        anchorRegistry?.updatePainter(anchorKey, effectiveBridgePainter, sourceId = sourceKey)
    }
    val coverCoordsRef = remember(sourceKey) { arrayOfNulls<LayoutCoordinates>(1) }
    val anticipationState = rememberLiquidMenuPressAnticipationState()
    val subtitle = remember(playlist.songCount, playlist.owner, playlist.comment) {
        HomeShelfItem.formatPlaylistShelfSubtitle(playlist)
    }

    Column(
        modifier = modifier
            .testTag("custom_section_playlist_card_${playlist.id}")
            .amContextMenuAnchorTrigger(
                onTap = {
                    anchorRegistry?.selectSourceForNextTransition(anchorKey, sourceKey)
                    onOpenPlaylist(playlist)
                },
                anchorId = sourceKey,
                anticipationState = anticipationState,
                onOpenMenu = { anchorY, anchorBounds ->
                    anchorRegistry?.selectSourceForNextTransition(anchorKey, sourceKey)
                    val triggerBounds = captureEntityPreviewTriggerBounds(
                        anchorY, anchorBounds, coverCoordsRef[0], anticipationState, squareFallbackFromTop = true,
                    )
                    contextMenu?.showPlaylistMenu(
                        playlist = playlist,
                        anchorYFraction = triggerBounds.anchorY,
                        anchorBoundsInRoot = triggerBounds.restingAnchorBounds,
                        anchorId = sourceKey,
                        isDarkSurface = colors.isDark,
                        backdrop = appMenuBackdrop,
                        accentColor = colors.brandPrimary,
                        previewCard = triggerBounds.toPreviewCard(
                            title = playlist.name,
                            subtitle = subtitle,
                            coverRequest = SubsonicCoverRequest.from(playlist, CoverArtTier.GRID_400),
                            customCoverFilePath = customCoverPath,
                            sourceCornerRadiusDp = AmArtworkRadii.GridCardDp,
                            onPreviewClick = { _ -> onOpenPlaylist(playlist); false },
                        ),
                        onPlayNow = { onPlayPlaylistQuick(it, false) },
                        onShuffle = { onPlayPlaylistQuick(it, true) },
                        onPlayNext = onPlayPlaylistNext,
                        onPlayLater = onPlayPlaylistLater,
                        onOpenDetail = onOpenPlaylist,
                        onShare = songActions::sharePlaylist,
                    )
                },
            ),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        PlaylistCoverArtwork(
            playlist = playlist,
            tier = CoverArtTier.GRID_400,
            contentDescription = playlist.name,
            cornerRadius = AmArtworkRadii.GridCardDp.dp,
            deferColdLoad = isNavTransitioning,
            onPainterLoaded = { painter ->
                loadedPainter = painter
                anchorRegistry?.updatePainter(anchorKey, painter, sourceId = sourceKey)
            },
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .anchorCardSource(
                    key = anchorKey,
                    cornerRadiusDp = AmArtworkRadii.GridCardDp.dp,
                    isHeroCard = true,
                    hasEditorialBridge = false,
                    sourceId = sourceKey,
                )
                .onPlaced { coords -> if (coords.isAttached) coverCoordsRef[0] = coords }
                .liquidMenuPressAnticipation(anticipationState, AmArtworkRadii.GridCardShape, colors.isDark),
        )
        Text(
            text = playlist.name,
            style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
            color = colors.labelPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (subtitle.isNotEmpty()) {
            Text(
                text = subtitle,
                style = AmTheme.typography.caption1,
                color = colors.labelSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun CustomSectionActionButton(
    label: String,
    icon: ImageVector,
    testTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val baseTonal = weiloMochiButtonColors(style = MochiButtonStyle.Tonal)
    WeiloMochiButton(
        onClick = onClick,
        style = MochiButtonStyle.Tonal,
        colors = baseTonal.copy(container = colors.surfaceElevated),
        minHeight = 46.dp,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        modifier = modifier.testTag(testTag),
    ) {
        Image(
            painter = rememberVectorPainter(icon),
            contentDescription = null,
            colorFilter = ColorFilter.tint(colors.brandText),
            modifier = Modifier.size(16.dp),
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = label,
            style = AmTheme.typography.headline.copy(fontWeight = FontWeight.SemiBold),
            color = colors.brandText,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
