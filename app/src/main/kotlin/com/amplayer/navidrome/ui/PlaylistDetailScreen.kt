package com.amplayer.navidrome.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import ui.feice.mochi.basic.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.RegisterAutomationScrollContainer
import com.amplayer.navidrome.automation.ui.computeOneBasedOccurrences
import com.amplayer.navidrome.automation.ui.uiAutomationTarget
import com.amplayer.navidrome.core.contextmenu.AmContextMenuAction
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.core.database.isDevicePlaylist
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.AmNowPlayingEqualizerBars
import com.amplayer.navidrome.core.designsystem.components.AmTopChromeMetrics
import com.amplayer.navidrome.core.designsystem.components.AmTopProgressiveScrim
import com.amplayer.navidrome.core.designsystem.components.LocalAmBottomChromePadding
import com.amplayer.navidrome.core.designsystem.components.LocalAmBrowseBackdropAllowed
import com.amplayer.navidrome.core.designsystem.components.amTrackRowPressIndication
import com.amplayer.navidrome.core.designsystem.components.rememberLargeTitleCollapseState
import com.amplayer.navidrome.core.designsystem.cover.AmCoverArtwork
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButtonGroup
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiConfirmationDialog
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDialog
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDialogTextField
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiTrackListSkeleton
import com.amplayer.navidrome.core.designsystem.mochi.rememberWeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.weiloCardPressFeedback
import com.amplayer.navidrome.core.designsystem.mochi.weiloDialogAction
import com.amplayer.navidrome.core.designsystem.mochi.weiloMochiButtonColors
import com.amplayer.navidrome.core.designsystem.mochi.weiloTrackRowPressFeedback
import com.amplayer.navidrome.core.designsystem.theme.AmArtworkRadii
import com.amplayer.navidrome.core.designsystem.theme.AmHardwareShapes
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import androidx.compose.runtime.derivedStateOf
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassPalette
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassTier
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.basic.MochiEmptyState
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.PlaylistWithSongs
import com.amplayer.navidrome.ui.common.AmTrackMoreButton
import com.amplayer.navidrome.ui.common.TrackSwipeActionRow
import com.amplayer.navidrome.ui.common.LocalCustomArtworkController
import com.amplayer.navidrome.ui.common.LocalCustomArtworkState
import com.amplayer.navidrome.ui.common.PlaylistCoverArtwork
import com.amplayer.navidrome.ui.common.PlaylistCustomCoverPolicy
import com.amplayer.navidrome.ui.common.rememberCustomImagePicker
import com.amplayer.navidrome.ui.common.rememberWritablePlaylistIds
import com.amplayer.navidrome.ui.common.resolvePlaylistCoverSignature
import com.amplayer.navidrome.ui.navigation.AlbumZoomTopChromeKey
import com.amplayer.navidrome.ui.navigation.AnchorCardKey
import com.amplayer.navidrome.ui.navigation.BindDockScrollMinimization
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomController
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomTopChromeKey
import com.amplayer.navidrome.ui.navigation.LocalAnchorCardRegistry
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.ui.navigation.LocalMochiCardExpandRegistry
import com.amplayer.navidrome.ui.navigation.MochiCardExpandKey
import com.amplayer.navidrome.ui.navigation.MochiCardExpandSharedSlot
import com.amplayer.navidrome.ui.navigation.albumZoomSourceTopChrome
import com.amplayer.navidrome.ui.navigation.shouldFreezeSourceTopChromeBackdropForTransitions
import com.amplayer.navidrome.ui.navigation.shouldSuppressSourceTopChromeBackdropForAlbumZoom
import com.amplayer.navidrome.ui.navigation.mochiCardExpandSharedTarget
import com.amplayer.navidrome.ui.common.LocalSongActions
import com.amplayer.navidrome.ui.playlists.LocalPlaylistActions
import com.amplayer.navidrome.ui.plugin.PluginAuthTab
import com.amplayer.navidrome.ui.plugin.PluginErrorRemediation
import com.amplayer.navidrome.ui.plugin.toInitialAuthTab
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.flow.distinctUntilChanged

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PlaylistDetailScreen(
    playlistSummary: Playlist?,
    playlistDetail: PlaylistWithSongs?,
    isLoading: Boolean,
    currentPlayingSongId: String?,
    isPlaying: Boolean,
    onBack: () -> Unit,
    onPlayPlaylist: (Playlist, List<Song>, startIndex: Int, shuffle: Boolean) -> Unit,
    onPlayNext: (Song) -> Unit = LocalSongActions.current::playNext,
    onPlayLater: (Song) -> Unit = LocalSongActions.current::playLater,
    onToggleStar: (Song) -> Unit = LocalSongActions.current::toggleStar,
    onGoToAlbum: (ServerId, String) -> Unit = LocalSongActions.current::goToAlbum,
    onGoToArtists: (ServerId, ImmutableList<ArtistRef>) -> Unit = LocalSongActions.current::goToArtists,
    onShowMediaInfo: (Song) -> Unit = LocalSongActions.current::showMediaInfo,
    onScrollMinimizedChanged: (Boolean) -> Unit = {},
    handleSystemBack: Boolean = true,
    listState: LazyListState = rememberLazyListState(),
    hasMoreSongs: Boolean = false,
    isLoadingMoreSongs: Boolean = false,
    loadMoreSongsError: String? = null,
    onLoadMoreSongs: (() -> Unit)? = null,
    onRemoveSongFromPlaylist: ((Playlist, Song, Int) -> Unit)? = null,
    pluginMutations: PlaylistPluginMutationState = PlaylistPluginMutationState(),
    trackDownloadState: PlaylistTrackDownloadState = PlaylistTrackDownloadState(),
    errorMessage: String? = null,
    errorRemediation: PluginErrorRemediation? = null,
    onRetry: (() -> Unit)? = null,
    onOpenPluginAuth: ((PluginAuthTab?) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    if (handleSystemBack) {
        BackHandler(onBack = onBack)
    }

    val colors = AmTheme.colors
    val context = LocalContext.current
    val isNavTransitioning = LocalIsNavTransitioning.current
    val bottomClearance = LocalAmBottomChromePadding.current
    val contextMenu = LocalAmContextMenuState.current
    val toastController = LocalWeiloToastController.current
    val appMenuBackdrop = LocalLiquidBackdrop.current
    val playlistActions = LocalPlaylistActions.current
    val songActions = LocalSongActions.current
    val customArtworkState = LocalCustomArtworkState.current
    val customArtworkController = LocalCustomArtworkController.current
    BindDockScrollMinimization(
        listState = listState,
        onScrollMinimizedChanged = onScrollMinimizedChanged,
        allowUpwardExpand = false,
    )
    val collapseState = rememberLargeTitleCollapseState(listState, 150.dp, 230.dp, 200.dp)
    RegisterAutomationScrollContainer("library.playlist.detail", listState = listState, collapseState = collapseState, collapseStartDp = 150f, pinThresholdDp = 200f, collapseEndDp = 230f)
    val playlistScrollBackdrop = rememberLiquidBackdrop()
    val browseBackdropAllowed = LocalAmBrowseBackdropAllowed.current
    val albumZoomController = LocalAlbumZoomController.current
    val isOccludedByAlbumZoom by remember(albumZoomController) { derivedStateOf { shouldSuppressSourceTopChromeBackdropForAlbumZoom(albumZoomController) } }
    val topBarBackdropEnabled = !isOccludedByAlbumZoom && browseBackdropAllowed()
    val cornerGlassSpec = remember(colors.isDark) {
        resolveDetailCornerGlassSpec(isLightSurface = !colors.isDark)
    }
    val glassTier = LocalLiquidGlassTier.current
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val topChromeClearance = statusBarTop + AmTopChromeMetrics.TopOffset + AmTopChromeMetrics.ControlRowHeight
    val playlistTopChromeKey = remember { AlbumZoomTopChromeKey() }

    val playlist = playlistDetail?.playlist ?: playlistSummary
    val songs = playlistDetail?.songs.orEmpty()
    val anchorRegistry = LocalAnchorCardRegistry.current
    val customCoverPath = playlist?.let {
        customArtworkState.playlistCoverPath(it.serverId, it.id)
    }
    val detailCoverSignature = remember(playlist?.serverId, playlist?.id, playlist?.coverArtId, customCoverPath) {
        playlist?.let { resolvePlaylistCoverSignature(it, customCoverPath) }
    }
    LaunchedEffect(anchorRegistry, playlist?.serverId, playlist?.id, detailCoverSignature) {
        val currentPlaylist = playlist ?: return@LaunchedEffect
        anchorRegistry?.updateDestinationCoverSignature(
            AnchorCardKey.Playlist(currentPlaylist.serverId, currentPlaylist.id),
            detailCoverSignature,
        )
    }
    // Defer mid-open cover swaps until the opening spring settles so a late network detail payload
    // with a different coverArtId never flashes inside the flying hero card.
    val initialHadDetail = remember(playlist?.serverId, playlist?.id) { playlistDetail != null }
    val heroCoverPlaylist = if (
        isNavTransitioning &&
        !initialHadDetail &&
        playlistSummary != null &&
        playlist != null &&
        playlistSummary.coverArtId != playlist.coverArtId
    ) {
        playlistSummary
    } else {
        playlist
    }

    val latestOnLoadMoreSongs by rememberUpdatedState(onLoadMoreSongs)
    val latestHasMoreSongs by rememberUpdatedState(hasMoreSongs)
    val latestIsLoadingMoreSongs by rememberUpdatedState(isLoadingMoreSongs)
    val latestLoadMoreSongsError by rememberUpdatedState(loadMoreSongsError)
    LaunchedEffect(listState, hasMoreSongs, isLoadingMoreSongs, loadMoreSongsError, songs.size) {
        if (!hasMoreSongs || isLoadingMoreSongs || loadMoreSongsError != null || onLoadMoreSongs == null) {
            return@LaunchedEffect
        }
        snapshotFlow {
            val layout = listState.layoutInfo
            val lastVisible = layout.visibleItemsInfo.lastOrNull()?.index ?: -1
            lastVisible to layout.totalItemsCount
        }.distinctUntilChanged().collect { (lastVisible, total) ->
            if (
                total > 0 &&
                lastVisible >= total - PLAYLIST_LOAD_MORE_PREFETCH_THRESHOLD &&
                latestHasMoreSongs &&
                !latestIsLoadingMoreSongs &&
                latestLoadMoreSongsError == null
            ) {
                latestOnLoadMoreSongs?.invoke()
            }
        }
    }
    val writablePlaylistIds = rememberWritablePlaylistIds(playlist?.serverId)
    val isWritablePlaylist = playlist != null &&
        PlaylistCustomCoverPolicy.canCustomizeCover(playlist, writablePlaylistIds)
    val isEditablePluginPlaylist = playlist != null &&
        playlist.serverId.isPluginId &&
        !playlist.isReadOnly &&
        pluginMutations.canEditTracks
    val canCustomizeCover = isWritablePlaylist && customArtworkController != null
    val canRemovePlaylistSongs = (isWritablePlaylist || isEditablePluginPlaylist) && onRemoveSongFromPlaylist != null
    val hasCustomCover = playlist != null &&
        customArtworkState.hasPlaylistCover(playlist.serverId, playlist.id)
    var showDeletePlaylistConfirm by remember(playlist?.id) { mutableStateOf(false) }
    var showRenamePlaylistDialog by remember(playlist?.id) { mutableStateOf(false) }
    var renameDraftText by remember(playlist?.id) { mutableStateOf("") }
    val launchCoverPicker = rememberCustomImagePicker { uri ->
        playlist?.let { target ->
            customArtworkController?.importPlaylistCover(target.serverId, target.id, uri)
        }
    }
    val customCoverLabel = stringResource(R.string.custom_playlist_cover_action)
    val resetCoverLabel = stringResource(R.string.reset_playlist_cover_action)
    val subscribePlaylistLabel = stringResource(R.string.plugin_playlist_action_subscribe)
    val unsubscribePlaylistLabel = stringResource(R.string.plugin_playlist_action_unsubscribe)
    val renamePlaylistLabel = stringResource(R.string.plugin_playlist_action_rename)
    val deletePlaylistLabel = stringResource(R.string.plugin_playlist_action_delete)
    val removeSongLabel = stringResource(R.string.plugin_playlist_remove_song)
    val moveUpTrackLabel = stringResource(R.string.plugin_playlist_track_move_up)
    val moveDownTrackLabel = stringResource(R.string.plugin_playlist_track_move_down)
    val moreContentDesc = stringResource(R.string.playlist_more_content_desc)
    val customCoverIcon = WeiloMochiIcons.image(selected = false)
    val resetCoverIcon = WeiloMochiIcons.refresh()
    val renameIcon = rememberWeiloMochiIcon(WeiloMochiIcons.Edit, selected = false)
    val trashIcon = WeiloMochiIcons.trash(selected = false)
    val moveUpIcon = WeiloMochiIcons.chevronUp()
    val moveDownIcon = WeiloMochiIcons.chevronDown()
    val trackMenuLabels = remember(moveUpTrackLabel, moveDownTrackLabel, removeSongLabel, moveUpIcon, moveDownIcon, trashIcon) {
        PlaylistTrackMenuLabels(moveUpTrackLabel, moveDownTrackLabel, removeSongLabel, moveUpIcon, moveDownIcon, trashIcon)
    }
    val trackMenuCallbacks = PlaylistTrackMenuCallbacks(
        onPlayNext = onPlayNext,
        onPlayLater = onPlayLater,
        onToggleStar = onToggleStar,
        onGoToAlbum = onGoToAlbum,
        onGoToArtists = onGoToArtists,
        onShowMediaInfo = onShowMediaInfo,
        onRemoveSongFromPlaylist = onRemoveSongFromPlaylist,
        onReorderTrack = pluginMutations.onReorderTrack,
    )
    val playNowActionLabel = stringResource(R.string.bm_play_now)
    val shuffleActionLabel = stringResource(R.string.bm_shuffle)
    val shareActionLabel = stringResource(R.string.bm_share)
    val playlistMoreActions = remember(
        songs.isNotEmpty(),
        canCustomizeCover,
        hasCustomCover,
        customCoverLabel,
        resetCoverLabel,
        customCoverIcon,
        resetCoverIcon,
        pluginMutations,
        subscribePlaylistLabel,
        unsubscribePlaylistLabel,
        renamePlaylistLabel,
        renameIcon,
        deletePlaylistLabel,
        trashIcon,
        colors.brandPrimary,
        playNowActionLabel,
        shuffleActionLabel,
        shareActionLabel,
    ) {
        buildPlaylistDetailMoreMenuActions(
            hasSongs = songs.isNotEmpty(),
            canCustomizeCover = canCustomizeCover,
            hasCustomCover = hasCustomCover,
            customCoverLabel = customCoverLabel,
            resetCoverLabel = resetCoverLabel,
            customCoverIcon = customCoverIcon,
            resetCoverIcon = resetCoverIcon,
            showSubscribeAction = pluginMutations.showSubscribeAction && pluginMutations.onToggleSubscribe != null,
            isSubscribed = pluginMutations.isSubscribed,
            subscribeLabel = subscribePlaylistLabel,
            unsubscribeLabel = unsubscribePlaylistLabel,
            accentColor = colors.brandPrimary,
            canRenamePlaylist = pluginMutations.canRename && pluginMutations.onRename != null,
            renameLabel = renamePlaylistLabel,
            renameIcon = renameIcon,
            canDeletePlaylist = pluginMutations.canDelete && pluginMutations.onDelete != null,
            deleteLabel = deletePlaylistLabel,
            deleteIcon = trashIcon,
            playLabel = playNowActionLabel,
            shuffleLabel = shuffleActionLabel,
            includeShare = true,
            shareLabel = shareActionLabel,
        )
    }
    val handlePlaylistMoreAction: (AmContextMenuAction) -> Unit = { action ->
        when (action.id) {
            PLAYLIST_MENU_ACTION_PLAY ->
                playlist?.takeIf { songs.isNotEmpty() }?.let { onPlayPlaylist(it, songs, 0, false) }
            PLAYLIST_MENU_ACTION_SHUFFLE ->
                playlist?.takeIf { songs.isNotEmpty() }?.let { onPlayPlaylist(it, songs, 0, true) }
            PLAYLIST_MENU_ACTION_SHARE ->
                playlist?.let(songActions::sharePlaylist)
            PLAYLIST_MENU_ACTION_TOGGLE_SUBSCRIBE ->
                playlist?.let { pluginMutations.onToggleSubscribe?.invoke(it) }
            PLAYLIST_MENU_ACTION_RENAME ->
                if (playlist != null && pluginMutations.canRename) {
                    renameDraftText = playlist.name
                    showRenamePlaylistDialog = true
                }
            PLAYLIST_MENU_ACTION_CUSTOM_COVER -> launchCoverPicker()
            PLAYLIST_MENU_ACTION_RESET_COVER ->
                playlist?.let { customArtworkController?.resetPlaylistCover(it.serverId, it.id) }
            PLAYLIST_MENU_ACTION_DELETE ->
                if (playlist != null && pluginMutations.canDelete) {
                    showDeletePlaylistConfirm = true
                }
        }
    }

    val topBarMaxRecordHeightProvider = rememberTopChromeBackdropMaxRecordHeightPxProvider()
    CompositionLocalProvider(
        LocalLiquidGlassPalette provides null,
        LocalAlbumZoomTopChromeKey provides playlistTopChromeKey,
    ) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .testTag("playlist_detail_screen"),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .liquidGlassSource(
                    backdrop = playlistScrollBackdrop,
                    enabled = topBarBackdropEnabled,
                    freezeRecording = { shouldFreezeSourceTopChromeBackdropForTransitions(isNavTransitioning, albumZoomController?.shouldFreezeSourceTopChromeBackdrop(playlistTopChromeKey) == true) },
                    onDrawOverlay = if (albumZoomController?.isActive == true) {
                        { backdropOriginInRoot ->
                            albumZoomController.drawPatchedSourceArtworkInBackdrop(
                                key = playlistTopChromeKey,
                                backdropOriginInRoot = backdropOriginInRoot,
                                drawScope = this,
                            )
                        }
                    } else {
                        null
                    },
                    maxRecordHeightPxProvider = topBarMaxRecordHeightProvider,
                ),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(colors.bgCanvas),
            )

            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("playlist_detail_list"),
                contentPadding = PaddingValues(
                    bottom = bottomClearance + 24.dp,
                ),
            ) {
                if (playlist != null) {
                    item(key = "playlist_hero") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .statusBarsPadding()
                                .padding(
                                    start = PLAYLIST_CONTENT_HORIZONTAL_PADDING,
                                    end = PLAYLIST_CONTENT_HORIZONTAL_PADDING,
                                    top = AmTopChromeMetrics.TopOffset + AmTopChromeMetrics.ControlRowHeight + 10.dp,
                                    bottom = 14.dp,
                                ),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            val heroView = LocalView.current
                            var heroCoverBounds by remember { mutableStateOf<Rect?>(null) }
                            val coverClickable = canCustomizeCover || hasCustomCover
                            val mochiCardRegistry = LocalMochiCardExpandRegistry.current
                            val heroMochiKey = remember(playlist.serverId, playlist.id) { MochiCardExpandKey.PlaylistRow(playlist.serverId, playlist.id) }
                            val heroAnchorBridgePainter = remember(anchorRegistry, mochiCardRegistry, playlist.serverId, playlist.id) {
                                anchorRegistry?.resolvePainter(AnchorCardKey.Playlist(playlist.serverId, playlist.id)) ?: mochiCardRegistry?.resolveCoverPainter(heroMochiKey)
                            }
                            PlaylistCoverArtwork(
                                playlist = heroCoverPlaylist ?: playlist, tier = CoverArtTier.DETAIL_640, contentDescription = playlist.name, shape = AmShapes.ArtworkHero,
                                deferColdLoad = isNavTransitioning, retainPreviousOnRequestChange = true, initialPainter = heroAnchorBridgePainter,
                                modifier = Modifier
                                    .size(220.dp)
                                    .mochiCardExpandSharedTarget(MochiCardExpandSharedSlot.COVER, AmArtworkRadii.DetailHeroDp.dp, explicitKey = heroMochiKey)
                                    .testTag("playlist_detail_hero_artwork")
                                    .onGloballyPositioned { coords -> if (coords.isAttached) heroCoverBounds = coords.boundsInRoot() }
                                    .then(
                                        if (coverClickable) {
                                            val heroCoverInteraction = remember { MutableInteractionSource() }
                                            Modifier
                                                .weiloCardPressFeedback(shape = AmHardwareShapes.DetailHero)
                                                .clip(AmHardwareShapes.DetailHero)
                                                .clickable(
                                                    interactionSource = heroCoverInteraction,
                                                    indication = null,
                                                    role = Role.Button,
                                                ) {
                                                if (canCustomizeCover && !hasCustomCover) {
                                                    launchCoverPicker()
                                                } else {
                                                    val coverActions = buildPlaylistDetailMoreMenuActions(
                                                        hasSongs = false,
                                                        canCustomizeCover = canCustomizeCover,
                                                        hasCustomCover = hasCustomCover,
                                                        customCoverLabel = customCoverLabel,
                                                        resetCoverLabel = resetCoverLabel,
                                                    )
                                                    if (coverActions.isNotEmpty()) {
                                                        val bounds = heroCoverBounds
                                                        val rootHeight = heroView.height.coerceAtLeast(1).toFloat()
                                                        val anchorY = bounds?.let {
                                                            (it.center.y / rootHeight).coerceIn(0.05f, 0.95f)
                                                        } ?: 0.35f
                                                        contextMenu?.show(
                                                            header = null,
                                                            actions = coverActions,
                                                            anchorYFraction = anchorY,
                                                            anchorBoundsInRoot = bounds,
                                                            isDarkSurface = colors.isDark,
                                                            ambientPalette = null,
                                                            backdrop = appMenuBackdrop,
                                                            onAction = handlePlaylistMoreAction,
                                                        )
                                                    }
                                                }
                                            }
                                        } else {
                                            Modifier
                                        },
                                    ),
                                placeholderContent = {
                                    Image(
                                        painter = rememberVectorPainter(WeiloMochiIcons.musicalNotes(selected = false)),
                                        contentDescription = null,
                                        colorFilter = ColorFilter.tint(colors.labelTertiary),
                                        modifier = Modifier.size(52.dp),
                                    )
                                },
                            )

                            Spacer(modifier = Modifier.height(4.dp))

                            Text(
                                text = playlist.name,
                                style = AmTheme.typography.title2.copy(textAlign = TextAlign.Center),
                                color = colors.labelPrimary,
                            )

                            val displayedTrackCount = maxOf(playlist.songCount, songs.size)
                            val localizedStorage = stringResource(
                                when {
                                    playlist.isDevicePlaylist -> R.string.bm_playlist_storage_device
                                    playlist.serverId.isLocalFolderId -> R.string.bm_playlist_storage_m3u
                                    playlist.serverId.isPluginId -> R.string.bm_playlist_storage_plugin
                                    playlist.isPublic -> R.string.bm_playlist_storage_server_public
                                    else -> R.string.bm_playlist_storage_server
                                },
                            )
                            Text(
                                text = pluralStringResource(
                                    R.plurals.bm_playlist_storage_tracks_plural, displayedTrackCount,
                                    localizedStorage, displayedTrackCount,
                                ),
                                style = AmTheme.typography.subhead,
                                color = colors.labelSecondary,
                            )

                            if (!playlist.comment.isNullOrBlank()) {
                                Text(
                                    text = playlist.comment!!,
                                    style = AmTheme.typography.subhead.copy(textAlign = TextAlign.Center),
                                    color = colors.labelSecondary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }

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
                            val actionEnabled = songs.isNotEmpty()
                            val playLabel = stringResource(R.string.bm_play)
                            val shuffleLabel = stringResource(R.string.bm_shuffle)
                            WeiloMochiButtonGroup(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 6.dp),
                                spacing = 12.dp,
                            ) {
                                WeiloMochiButton(
                                    onClick = { onPlayPlaylist(playlist, songs, 0, false) },
                                    enabled = actionEnabled,
                                    style = MochiButtonStyle.Filled,
                                    yieldToScroll = true,
                                    minHeight = 48.dp,
                                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                                    modifier = Modifier.weight(1f)
                                        .uiAutomationTarget("library.playlist.detail.play", label = playLabel, enabled = actionEnabled, onClick = { onPlayPlaylist(playlist, songs, 0, false) })
                                        .semantics { contentDescription = playLabel },
                                ) {
                                    val playInk = if (actionEnabled) colors.onBrandPrimary else colors.labelTertiary
                                    Image(
                                        painter = rememberVectorPainter(AmIcons.Play),
                                        contentDescription = null,
                                        colorFilter = ColorFilter.tint(playInk),
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Text(
                                        text = playLabel,
                                        style = AmTheme.typography.headline,
                                        color = playInk,
                                    )
                                }

                                WeiloMochiButton(
                                    onClick = { onPlayPlaylist(playlist, songs, 0, true) },
                                    enabled = actionEnabled,
                                    style = MochiButtonStyle.Tonal,
                                    colors = shuffleColors,
                                    yieldToScroll = true,
                                    minHeight = 48.dp,
                                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                                    modifier = Modifier.weight(1f)
                                        .uiAutomationTarget("library.playlist.detail.shuffle", label = shuffleLabel, enabled = actionEnabled, onClick = { onPlayPlaylist(playlist, songs, 0, true) })
                                        .semantics { contentDescription = shuffleLabel },
                                ) {
                                    val shuffleInk = if (actionEnabled) colors.brandText else colors.labelTertiary
                                    Image(
                                        painter = rememberVectorPainter(AmIcons.Shuffle),
                                        contentDescription = null,
                                        colorFilter = ColorFilter.tint(shuffleInk),
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Text(
                                        text = shuffleLabel,
                                        style = AmTheme.typography.headline,
                                        color = shuffleInk,
                                    )
                                }
                            }
                        }
                    }
                }

                if (isLoading && songs.isEmpty()) {
                    item(key = "playlist_loading") {
                        WeiloMochiTrackListSkeleton(
                            loading = true,
                            rowCount = 6,
                            showRankSlot = false,
                            showArtwork = true,
                            artworkSize = 44.dp,
                            artworkShape = AmShapes.ArtworkThumb,
                            showSubtitle = true,
                            showTrailingActionSlot = true,
                            rowMinHeight = 60.dp,
                            horizontalPadding = PLAYLIST_CONTENT_HORIZONTAL_PADDING,
                            verticalRowPadding = 8.dp,
                            itemSpacing = 10.dp,
                            dividerStartIndent = PLAYLIST_CONTENT_HORIZONTAL_PADDING + 54.dp,
                            dividerEndIndent = PLAYLIST_CONTENT_HORIZONTAL_PADDING,
                        )
                    }
                } else if (!errorMessage.isNullOrBlank() && songs.isEmpty()) {
                    item(key = "playlist_error") {
                        MochiEmptyState(
                            title = stringResource(R.string.playlist_detail_load_failed),
                            message = errorMessage,
                            icon = {
                                WeiloMochiIcon(
                                    spec = WeiloMochiIcons.AlertCircle,
                                    size = 36.dp,
                                    tint = colors.labelTertiary,
                                )
                            },
                            action = {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (errorRemediation != null && onOpenPluginAuth != null) {
                                        val remediationLabel = when (errorRemediation) {
                                            PluginErrorRemediation.SIGN_IN ->
                                                stringResource(R.string.plugin_error_action_sign_in)
                                            PluginErrorRemediation.CONFIGURE_VARS ->
                                                stringResource(R.string.plugin_error_action_configure)
                                        }
                                        WeiloMochiButton(
                                            onClick = { onOpenPluginAuth(errorRemediation.toInitialAuthTab()) },
                                            style = MochiButtonStyle.Filled,
                                            modifier = Modifier.testTag("playlist_detail_remediate_btn"),
                                        ) {
                                            Text(
                                                text = remediationLabel,
                                                style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                                                color = colors.onBrandPrimary,
                                            )
                                        }
                                    }
                                    if (onRetry != null) {
                                        WeiloMochiButton(
                                            onClick = onRetry,
                                            style = MochiButtonStyle.Tonal,
                                            modifier = Modifier.testTag("playlist_detail_retry_btn"),
                                        ) {
                                            Text(
                                                text = stringResource(R.string.bm_retry),
                                                style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                                                color = colors.brandText,
                                            )
                                        }
                                    }
                                }
                            },
                            modifier = Modifier
                                .padding(
                                    start = PLAYLIST_CONTENT_HORIZONTAL_PADDING,
                                    end = PLAYLIST_CONTENT_HORIZONTAL_PADDING,
                                    top = 24.dp,
                                )
                                .testTag("playlist_detail_error_state"),
                        )
                    }
                } else if (songs.isNotEmpty() && playlist != null) {
                    val songOccurrences = computeOneBasedOccurrences(songs.map { it.id })
                    itemsIndexed(
                        items = songs,
                        key = { index, song -> "${index}_${song.id}" },
                        contentType = { _, _ -> "playlist_track_row" },
                    ) { index, song ->
                        val trackOccurrence = songOccurrences.getOrElse(index) { 1 }
                        val isCurrent = song.id == currentPlayingSongId
                        val songActions = LocalSongActions.current
                        val view = LocalView.current
                        val boundsHolder = remember { PlaylistTrackRowBoundsHolder() }
                        val rowInteraction = remember { MutableInteractionSource() }
                        val rowIndication = amTrackRowPressIndication()
                        val trackMenuAnchorId = playlistTrackMenuAnchorId(index, song.id)
                        val openMenu: (Float, Rect?, String?) -> Unit = { anchorY, anchorBounds, anchorId ->
                            showPlaylistTrackContextMenu(
                                contextMenu = contextMenu,
                                playlist = playlist,
                                songs = songs,
                                index = index,
                                song = song,
                                anchorYFraction = anchorY,
                                anchorBoundsInRoot = anchorBounds,
                                anchorId = anchorId,
                                isDarkSurface = colors.isDark,
                                backdrop = appMenuBackdrop,
                                context = context,
                                toastController = toastController,
                                accentColor = colors.brandPrimary,
                                songActions = songActions,
                                playlistActions = playlistActions,
                                trackDownloadState = trackDownloadState,
                                canReorderTracks = pluginMutations.canReorderTracks,
                                canRemoveSongs = canRemovePlaylistSongs,
                                labels = trackMenuLabels,
                                callbacks = trackMenuCallbacks,
                            )
                        }
                        val trackRowKey = "${index}_${song.id}"
                        val trackRowContent: @Composable () -> Unit = {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = PLAYLIST_CONTENT_HORIZONTAL_PADDING)
                                    .testTag("playlist_track_row_${index}_${song.id}")
                                    .uiAutomationTarget(
                                        targetId = "library.playlist.track", role = "listitem", label = song.title,
                                        dataId = song.id, entryId = trackRowKey, occurrence = trackOccurrence,
                                        onClick = { onPlayPlaylist(playlist, songs, index, false) },
                                    )
                                    .onGloballyPositioned { coords -> boundsHolder.coordinates = coords },
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                // Keep row tap/long-press separate from the trailing `•••` trigger so
                                // combinedClickable (Main pass) never intercepts liquidMenuTrigger's Final-pass UP.
                                Row(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(AmHardwareShapes.SearchField)
                                        .weiloTrackRowPressFeedback(shape = AmHardwareShapes.SearchField)
                                        .combinedClickable(
                                            interactionSource = rowInteraction,
                                            indication = rowIndication,
                                            onClick = { onPlayPlaylist(playlist, songs, index, false) },
                                            onLongClick = {
                                                val (fraction, bounds) = boundsHolder.resolve(view.height)
                                                openMenu(fraction, bounds, null)
                                            },
                                        )
                                        .padding(vertical = 8.dp)
                                        .padding(end = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    AmCoverArtwork(
                                        request = SubsonicCoverRequest.from(song, CoverArtTier.THUMBNAIL_240),
                                        contentDescription = song.title,
                                        shape = AmShapes.ArtworkThumb,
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
                                            text = song.displayArtist,
                                            style = AmTheme.typography.caption1,
                                            color = colors.labelSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    if (isCurrent) {
                                        AmNowPlayingEqualizerBars(isPlaying = isPlaying)
                                    }
                                }
                                AmTrackMoreButton(
                                    tint = colors.labelSecondary,
                                    anchorId = trackMenuAnchorId,
                                    testTag = trackMenuAnchorId,
                                    modifier = Modifier.uiAutomationTarget(
                                        targetId = "library.playlist.track.more", role = "button", label = moreContentDesc,
                                        dataId = song.id, entryId = trackRowKey, occurrence = trackOccurrence,
                                        onClick = { val (f, b) = boundsHolder.resolve(view.height); openMenu(f, b, trackMenuAnchorId) },
                                    ),
                                    onOpenMenu = { anchorY, anchorBounds -> openMenu(anchorY, anchorBounds, trackMenuAnchorId) },
                                )
                            }
                        }
                        val downloadSong = trackDownloadState.onDownloadSong
                        TrackSwipeActionRow(
                            itemKey = trackRowKey,
                            song = song,
                            onPlayNext = { onPlayNext(song) },
                            onPlayLater = { onPlayLater(song) },
                            onToggleFavorite = { onToggleStar(song) },
                            onAddToPlaylist = { playlistActions.add(listOf(song)) },
                            onDownloadOffline = downloadSong?.let { download -> { download(song) } },
                            isDownloadSupported = downloadSong != null && !song.serverId.isLocalFolderId,
                            idleIconTint = colors.labelPrimary.copy(alpha = 0.72f),
                            armedIconTint = colors.brandPrimary,
                        ) {
                            trackRowContent()
                        }
                        if (index < songs.lastIndex) {
                            AmHairlineDivider(
                                startIndent = PLAYLIST_CONTENT_HORIZONTAL_PADDING + 54.dp,
                                endIndent = PLAYLIST_CONTENT_HORIZONTAL_PADDING,
                            )
                        }
                    }

                    item(key = "playlist_footer") {
                        val totalDurationMs = remember(songs) { songs.sumOf { it.durationMs } }
                        val totalMin = (totalDurationMs / 60_000L).coerceAtLeast(1L)
                        val reportedTotalCount = maxOf(playlist.songCount, songs.size)
                        val footerButtonColors = weiloMochiButtonColors(style = MochiButtonStyle.Tonal).copy(
                            container = colors.surfaceElevated,
                            content = colors.brandText,
                            glow = colors.brandPrimary.copy(alpha = 0.18f),
                        )
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(
                                    start = PLAYLIST_CONTENT_HORIZONTAL_PADDING,
                                    end = PLAYLIST_CONTENT_HORIZONTAL_PADDING,
                                    top = 14.dp,
                                )
                                .testTag("playlist_detail_pagination_footer"),
                        ) {
                            AmHairlineDivider()
                            Spacer(modifier = Modifier.height(12.dp))
                            when {
                                isLoadingMoreSongs -> {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 8.dp),
                                        horizontalArrangement = Arrangement.Center,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        WeiloMochiActivityIndicator(
                                            size = 16.dp,
                                            color = colors.brandPrimary,
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = if (reportedTotalCount > songs.size) {
                                                stringResource(
                                                    R.string.playlist_songs_loading_more_progress,
                                                    songs.size,
                                                    reportedTotalCount,
                                                )
                                            } else {
                                                stringResource(R.string.playlist_songs_loading_more)
                                            },
                                            style = AmTheme.typography.caption1.tabularNumbers,
                                            color = colors.labelSecondary,
                                        )
                                    }
                                }

                                hasMoreSongs && onLoadMoreSongs != null -> {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 6.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        if (!loadMoreSongsError.isNullOrBlank()) {
                                            Text(
                                                text = loadMoreSongsError,
                                                style = AmTheme.typography.caption1.copy(textAlign = TextAlign.Center),
                                                color = colors.labelSecondary,
                                            )
                                        }
                                        WeiloMochiButton(
                                            onClick = onLoadMoreSongs,
                                            style = MochiButtonStyle.Tonal,
                                            colors = footerButtonColors,
                                            yieldToScroll = true,
                                            minHeight = 40.dp,
                                            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
                                            modifier = Modifier.testTag("playlist_load_more_songs_btn"),
                                        ) {
                                            Text(
                                                text = stringResource(
                                                    if (!loadMoreSongsError.isNullOrBlank()) {
                                                        R.string.playlist_songs_retry_load_more
                                                    } else {
                                                        R.string.playlist_songs_load_more
                                                    },
                                                ),
                                                style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                                                color = colors.brandText,
                                            )
                                        }
                                    }
                                }

                                else -> {
                                    Text(
                                        text = if (totalDurationMs > 0L) {
                                            stringResource(
                                                R.string.playlist_songs_all_loaded_with_duration,
                                                songs.size,
                                                totalMin,
                                            )
                                        } else {
                                            stringResource(R.string.playlist_songs_all_loaded, songs.size)
                                        },
                                        style = AmTheme.typography.caption1.tabularNumbers,
                                        color = colors.labelSecondary,
                                        modifier = Modifier.testTag("playlist_all_loaded_caption"),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .albumZoomSourceTopChrome(playlistTopChromeKey),
        ) {
            AmTopProgressiveScrim(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .height(topChromeClearance + AmTopChromeMetrics.ProgressiveScrimOverhang),
                baseColor = colors.bgCanvas,
                backdrop = playlistScrollBackdrop,
                enableProgressiveBlur = topBarBackdropEnabled,
            )

            DetailCornerTopBar(
                modifier = Modifier.align(Alignment.TopCenter),
            ) {
                DetailCornerBackButton(
                    onClick = onBack,
                    spec = cornerGlassSpec,
                    iconTint = cornerGlassSpec.iconTint,
                    backdrop = playlistScrollBackdrop,
                    glassTier = glassTier,
                    canSampleBackdrop = { topBarBackdropEnabled },
                    contentDescription = stringResource(R.string.bm_back),
                    testTag = "playlist_detail_back",
                    modifier = Modifier.align(Alignment.CenterStart),
                )
                Text(
                    text = playlist?.name ?: stringResource(R.string.bm_library_playlists_title),
                    style = AmTheme.typography.navInlineTitle.copy(
                        textAlign = TextAlign.Center,
                    ),
                    color = colors.labelPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .fillMaxWidth(0.54f)
                        .graphicsLayer {
                            alpha = (1f - collapseState.largeTitleAlpha()).coerceIn(0f, 1f)
                        },
                )
                if (playlist != null && playlistMoreActions.isNotEmpty()) {
                    DetailCornerMoreButton(
                        spec = cornerGlassSpec,
                        iconTint = cornerGlassSpec.iconTint,
                        backdrop = playlistScrollBackdrop,
                        glassTier = glassTier,
                        canSampleBackdrop = { topBarBackdropEnabled },
                        contentDescription = moreContentDesc,
                        anchorId = PLAYLIST_DETAIL_MORE_ANCHOR_ID,
                        testTag = "playlist_detail_more",
                        onOpenMenu = { anchorY, anchorBounds ->
                            contextMenu?.show(
                                header = null,
                                actions = playlistMoreActions,
                                anchorYFraction = anchorY,
                                anchorBoundsInRoot = anchorBounds,
                                anchorId = PLAYLIST_DETAIL_MORE_ANCHOR_ID,
                                isDarkSurface = colors.isDark,
                                ambientPalette = null,
                                backdrop = appMenuBackdrop,
                                onAction = handlePlaylistMoreAction,
                            )
                        },
                        modifier = Modifier.align(Alignment.CenterEnd),
                    )
                }
            }
        }
    }
    if (playlist != null) {
        val submitRename: () -> Unit = {
            val trimmed = renameDraftText.trim()
            if (trimmed.isNotEmpty()) {
                showRenamePlaylistDialog = false
                if (trimmed != playlist.name) {
                    pluginMutations.onRename?.invoke(playlist, trimmed)
                }
            }
        }
        WeiloMochiDialog(
            visible = showRenamePlaylistDialog,
            onDismissRequest = { showRenamePlaylistDialog = false },
            title = stringResource(R.string.plugin_playlist_rename_title),
            modifier = Modifier.testTag("plugin_playlist_rename_dialog"),
            actions = listOf(
                weiloDialogAction(
                    label = stringResource(R.string.server_settings_cancel),
                    role = MochiDialogActionRole.Cancel,
                    onClick = { showRenamePlaylistDialog = false },
                ),
                weiloDialogAction(
                    label = stringResource(R.string.plugin_playlist_rename_confirm),
                    role = MochiDialogActionRole.Primary,
                    enabled = renameDraftText.trim().isNotEmpty(),
                    onClick = submitRename,
                ),
            ),
        ) {
            WeiloMochiDialogTextField(
                value = renameDraftText,
                onValueChange = { renameDraftText = it },
                placeholder = stringResource(R.string.plugin_playlist_rename_placeholder),
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submitRename() }),
                modifier = Modifier.testTag("plugin_playlist_rename_field"),
            )
        }

        WeiloMochiConfirmationDialog(
            visible = showDeletePlaylistConfirm,
            onDismissRequest = { showDeletePlaylistConfirm = false },
            title = stringResource(R.string.plugin_playlist_delete_confirm_title),
            message = stringResource(R.string.plugin_playlist_delete_confirm_body, playlist.name),
            actions = listOf(
                weiloDialogAction(
                    label = stringResource(R.string.server_settings_cancel),
                    role = MochiDialogActionRole.Cancel,
                ),
                weiloDialogAction(
                    label = deletePlaylistLabel,
                    role = MochiDialogActionRole.Destructive,
                    onClick = {
                        showDeletePlaylistConfirm = false
                        pluginMutations.onDelete?.invoke(playlist)
                        onBack()
                    },
                ),
            ),
        )
    }
    }
}

private class PlaylistTrackRowBoundsHolder {
    var coordinates: LayoutCoordinates? = null

    fun resolve(rootHeightPx: Int): Pair<Float, Rect?> {
        val attached = coordinates?.takeIf { it.isAttached } ?: return 0.45f to null
        val bounds = attached.boundsInRoot()
        val rootHeight = rootHeightPx.coerceAtLeast(1).toFloat()
        val centerY = bounds.top + bounds.height * 0.5f
        val fraction = (centerY / rootHeight).coerceIn(0.05f, 0.95f)
        return fraction to bounds
    }
}

private val PLAYLIST_CONTENT_HORIZONTAL_PADDING = 20.dp
private const val PLAYLIST_LOAD_MORE_PREFETCH_THRESHOLD = 18
private const val PLAYLIST_DETAIL_MORE_ANCHOR_ID = "playlist_detail_more_menu"
