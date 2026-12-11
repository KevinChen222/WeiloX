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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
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
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.contextmenu.AmContextMenuAction
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.core.contextmenu.amContextMenuAnchorTrigger
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.AmNowPlayingEqualizerBars
import com.amplayer.navidrome.core.designsystem.components.AmPinnedGlassTopBar
import com.amplayer.navidrome.core.designsystem.components.LocalAmBottomChromePadding
import com.amplayer.navidrome.core.designsystem.components.LocalAmBrowseBackdropAllowed
import com.amplayer.navidrome.core.database.isDevicePlaylist
import com.amplayer.navidrome.core.designsystem.components.amTrackRowPressIndication
import com.amplayer.navidrome.core.designsystem.components.rememberLargeTitleCollapseState
import com.amplayer.navidrome.core.designsystem.cover.AmCoverArtwork
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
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
import com.amplayer.navidrome.core.designsystem.theme.AmHardwareShapes
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassPalette
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.basic.MochiEmptyState
import ui.feice.mochi.list.MochiSwipeAction
import ui.feice.mochi.list.MochiSwipeRow
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.subsonic.model.PlaylistWithSongs
import com.amplayer.navidrome.ui.common.AmTrackMoreButton
import com.amplayer.navidrome.ui.common.LocalCustomArtworkController
import com.amplayer.navidrome.ui.common.LocalCustomArtworkState
import com.amplayer.navidrome.ui.common.PlaylistCoverArtwork
import com.amplayer.navidrome.ui.common.PlaylistCustomCoverPolicy
import com.amplayer.navidrome.ui.common.rememberCustomImagePicker
import com.amplayer.navidrome.ui.common.rememberWritablePlaylistIds
import com.amplayer.navidrome.ui.navigation.BindDockScrollMinimization
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomController
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.ui.common.LocalSongActions
import com.amplayer.navidrome.ui.playlists.LocalPlaylistActions
import com.amplayer.navidrome.ui.playlists.storageLabel
import com.amplayer.navidrome.ui.plugin.PluginAuthTab
import com.amplayer.navidrome.ui.plugin.PluginErrorRemediation
import com.amplayer.navidrome.ui.plugin.toInitialAuthTab
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList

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
    onRemoveSongFromPlaylist: ((Playlist, Song, Int) -> Unit)? = null,
    canEditPluginPlaylistTracks: Boolean = false,
    showPluginSubscribeAction: Boolean = false,
    isPluginPlaylistSubscribed: Boolean = false,
    onToggleSubscribePluginPlaylist: ((Playlist) -> Unit)? = null,
    canDeletePluginPlaylist: Boolean = false,
    onDeletePluginPlaylist: ((Playlist) -> Unit)? = null,
    canRenamePluginPlaylist: Boolean = false,
    onRenamePluginPlaylist: ((Playlist, String) -> Unit)? = null,
    canReorderPluginPlaylistTracks: Boolean = false,
    onReorderPluginPlaylistTrack: ((Playlist, Int, Int) -> Unit)? = null,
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
    val appMenuBackdrop = LocalLiquidBackdrop.current
    val playlistActions = LocalPlaylistActions.current
    val customArtworkState = LocalCustomArtworkState.current
    val customArtworkController = LocalCustomArtworkController.current
    val listState = rememberLazyListState()
    BindDockScrollMinimization(
        listState = listState,
        onScrollMinimizedChanged = onScrollMinimizedChanged,
        allowUpwardExpand = false,
    )
    val collapseState = rememberLargeTitleCollapseState(
        listState = listState,
        collapseStartDp = 150.dp,
        collapseEndDp = 230.dp,
        pinThresholdDp = 200.dp,
    )
    val playlistScrollBackdrop = rememberLiquidBackdrop()
    val browseBackdropAllowed = LocalAmBrowseBackdropAllowed.current
    val albumZoomController = LocalAlbumZoomController.current
    val isOccludedByAlbumZoom = albumZoomController != null &&
        albumZoomController.isActive &&
        albumZoomController.phase == JellyZoomPhase.SETTLED
    var isTopBarGlassVisible by remember { mutableStateOf(false) }
    val stageVisible = !isOccludedByAlbumZoom && browseBackdropAllowed()
    val topBarBackdropEnabled = (collapseState.isPinned || isTopBarGlassVisible) &&
        stageVisible

    val playlist = playlistDetail?.playlist ?: playlistSummary
    val songs = playlistDetail?.songs.orEmpty()
    val writablePlaylistIds = rememberWritablePlaylistIds(playlist?.serverId)
    val isWritablePlaylist = playlist != null &&
        PlaylistCustomCoverPolicy.canCustomizeCover(playlist, writablePlaylistIds)
    val isEditablePluginPlaylist = playlist != null &&
        playlist.serverId.isPluginId &&
        !playlist.isReadOnly &&
        canEditPluginPlaylistTracks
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
    val playlistMoreActions = remember(
        songs.isNotEmpty(),
        canCustomizeCover,
        hasCustomCover,
        customCoverLabel,
        resetCoverLabel,
        customCoverIcon,
        resetCoverIcon,
        showPluginSubscribeAction,
        isPluginPlaylistSubscribed,
        subscribePlaylistLabel,
        unsubscribePlaylistLabel,
        canRenamePluginPlaylist,
        renamePlaylistLabel,
        renameIcon,
        canDeletePluginPlaylist,
        deletePlaylistLabel,
        trashIcon,
        colors.brandPrimary,
    ) {
        buildPlaylistDetailMoreMenuActions(
            hasSongs = songs.isNotEmpty(),
            canCustomizeCover = canCustomizeCover,
            hasCustomCover = hasCustomCover,
            customCoverLabel = customCoverLabel,
            resetCoverLabel = resetCoverLabel,
            customCoverIcon = customCoverIcon,
            resetCoverIcon = resetCoverIcon,
            showSubscribeAction = showPluginSubscribeAction && onToggleSubscribePluginPlaylist != null,
            isSubscribed = isPluginPlaylistSubscribed,
            subscribeLabel = subscribePlaylistLabel,
            unsubscribeLabel = unsubscribePlaylistLabel,
            accentColor = colors.brandPrimary,
            canRenamePlaylist = canRenamePluginPlaylist && onRenamePluginPlaylist != null,
            renameLabel = renamePlaylistLabel,
            renameIcon = renameIcon,
            canDeletePlaylist = canDeletePluginPlaylist && onDeletePluginPlaylist != null,
            deleteLabel = deletePlaylistLabel,
            deleteIcon = trashIcon,
        )
    }
    val handlePlaylistMoreAction: (AmContextMenuAction) -> Unit = { action ->
        when (action.id) {
            PLAYLIST_MENU_ACTION_PLAY ->
                playlist?.takeIf { songs.isNotEmpty() }?.let { onPlayPlaylist(it, songs, 0, false) }
            PLAYLIST_MENU_ACTION_SHUFFLE ->
                playlist?.takeIf { songs.isNotEmpty() }?.let { onPlayPlaylist(it, songs, 0, true) }
            PLAYLIST_MENU_ACTION_TOGGLE_SUBSCRIBE ->
                playlist?.let { onToggleSubscribePluginPlaylist?.invoke(it) }
            PLAYLIST_MENU_ACTION_RENAME ->
                if (playlist != null && canRenamePluginPlaylist) {
                    renameDraftText = playlist.name
                    showRenamePlaylistDialog = true
                }
            PLAYLIST_MENU_ACTION_CUSTOM_COVER -> launchCoverPicker()
            PLAYLIST_MENU_ACTION_RESET_COVER ->
                playlist?.let { customArtworkController?.resetPlaylistCover(it.serverId, it.id) }
            PLAYLIST_MENU_ACTION_DELETE ->
                if (playlist != null && canDeletePluginPlaylist) {
                    showDeletePlaylistConfirm = true
                }
        }
    }

    CompositionLocalProvider(
        LocalLiquidGlassPalette provides null,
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
                    freezeRecording = { isNavTransitioning },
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
                    start = 20.dp,
                    end = 20.dp,
                    bottom = bottomClearance + 24.dp,
                ),
            ) {
                if (playlist != null) {
                    item(key = "playlist_hero") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .statusBarsPadding()
                                .padding(top = AmTheme.spacing.pinnedTopBarHeight + 10.dp, bottom = 14.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            val heroView = LocalView.current
                            var heroCoverBounds by remember { mutableStateOf<Rect?>(null) }
                            val coverClickable = canCustomizeCover || hasCustomCover
                            PlaylistCoverArtwork(
                                playlist = playlist,
                                tier = CoverArtTier.DETAIL_640,
                                contentDescription = playlist.name,
                                shape = AmShapes.ArtworkHero,
                                modifier = Modifier
                                    .size(220.dp)
                                    .testTag("playlist_detail_hero_artwork")
                                    .onGloballyPositioned { coords ->
                                        if (coords.isAttached) {
                                            heroCoverBounds = coords.boundsInRoot()
                                        }
                                    }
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
                                style = AmTheme.typography.title2,
                                color = colors.labelPrimary,
                                textAlign = TextAlign.Center,
                            )

                            Text(
                                text = "${playlist.storageLabel} · ${playlist.songCount} 首曲目",
                                style = AmTheme.typography.subhead,
                                color = colors.labelSecondary,
                            )

                            if (!playlist.comment.isNullOrBlank()) {
                                Text(
                                    text = playlist.comment!!,
                                    style = AmTheme.typography.subhead,
                                    color = colors.labelSecondary,
                                    textAlign = TextAlign.Center,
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
                                    modifier = Modifier
                                        .weight(1f)
                                        .semantics { contentDescription = "播放" },
                                ) {
                                    val playInk = if (actionEnabled) colors.onBrandPrimary else colors.labelTertiary
                                    Image(
                                        painter = rememberVectorPainter(AmIcons.Play),
                                        contentDescription = null,
                                        colorFilter = ColorFilter.tint(playInk),
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Text(
                                        text = "播放",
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
                                    modifier = Modifier
                                        .weight(1f)
                                        .semantics { contentDescription = "随机播放" },
                                ) {
                                    val shuffleInk = if (actionEnabled) colors.brandText else colors.labelTertiary
                                    Image(
                                        painter = rememberVectorPainter(AmIcons.Shuffle),
                                        contentDescription = null,
                                        colorFilter = ColorFilter.tint(shuffleInk),
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Text(
                                        text = "随机播放",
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
                            horizontalPadding = 0.dp,
                            verticalRowPadding = 8.dp,
                            itemSpacing = 10.dp,
                            dividerStartIndent = 54.dp,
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
                                                text = "重试",
                                                style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                                                color = colors.brandText,
                                            )
                                        }
                                    }
                                }
                            },
                            modifier = Modifier
                                .padding(top = 24.dp)
                                .testTag("playlist_detail_error_state"),
                        )
                    }
                } else if (songs.isNotEmpty() && playlist != null) {
                    itemsIndexed(
                        items = songs,
                        key = { index, song -> "${index}_${song.id}" },
                        contentType = { _, _ -> "playlist_track_row" },
                    ) { index, song ->
                        val isCurrent = song.id == currentPlayingSongId
                        val view = LocalView.current
                        val boundsHolder = remember { PlaylistTrackRowBoundsHolder() }
                        val rowInteraction = remember { MutableInteractionSource() }
                        val rowIndication = amTrackRowPressIndication()
                        val trackMenuAnchorId = "playlist_track_menu_${index}_${song.id}"
                        val openMenu: (Float, Rect?, String?) -> Unit = { anchorY, anchorBounds, anchorId ->
                            contextMenu?.showSongMenu(
                                song = song,
                                anchorYFraction = anchorY,
                                anchorBoundsInRoot = anchorBounds,
                                anchorId = anchorId,
                                isDarkSurface = colors.isDark,
                                backdrop = appMenuBackdrop,
                                context = context,
                                accentColor = colors.brandPrimary,
                                onPlayNext = onPlayNext,
                                onPlayLater = onPlayLater,
                                showQueueActions = true,
                                onToggleStar = onToggleStar,
                                onAddToPlaylist = { playlistActions.add(listOf(it)) },
                                onGoToAlbum = onGoToAlbum,
                                onGoToArtists = onGoToArtists,
                                onShowMediaInfo = onShowMediaInfo,
                                leadingActions = buildPlaylistTrackLeadingActions(
                                    songId = song.id,
                                    index = index,
                                    totalCount = songs.size,
                                    canReorder = canReorderPluginPlaylistTracks && onReorderPluginPlaylistTrack != null,
                                    canRemove = canRemovePlaylistSongs,
                                    moveUpLabel = moveUpTrackLabel,
                                    moveDownLabel = moveDownTrackLabel,
                                    removeLabel = removeSongLabel,
                                    moveUpIcon = moveUpIcon,
                                    moveDownIcon = moveDownIcon,
                                    removeIcon = trashIcon,
                                ),
                                onLeadingAction = { action ->
                                    when (action.id) {
                                        PLAYLIST_TRACK_ACTION_MOVE_UP ->
                                            if (index > 0) {
                                                onReorderPluginPlaylistTrack?.invoke(playlist, index, index - 1)
                                            }
                                        PLAYLIST_TRACK_ACTION_MOVE_DOWN ->
                                            if (index < songs.lastIndex) {
                                                onReorderPluginPlaylistTrack?.invoke(playlist, index, index + 1)
                                            }
                                        PLAYLIST_TRACK_ACTION_REMOVE ->
                                            onRemoveSongFromPlaylist?.invoke(playlist, song, index)
                                    }
                                },
                            )
                        }
                        val trackRowContent: @Composable () -> Unit = {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("playlist_track_row_${index}_${song.id}")
                                    .onGloballyPositioned { coords ->
                                        val bounds = coords.boundsInRoot()
                                        boundsHolder.boundsInRoot = bounds
                                        val rootHeight = view.height.coerceAtLeast(1).toFloat()
                                        val centerY = bounds.top + bounds.height * 0.5f
                                        boundsHolder.centerYFraction = (centerY / rootHeight).coerceIn(0.05f, 0.95f)
                                    },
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
                                            onLongClick = { openMenu(boundsHolder.centerYFraction, boundsHolder.boundsInRoot, null) },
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
                                    onOpenMenu = { anchorY, anchorBounds ->
                                        openMenu(anchorY, anchorBounds, trackMenuAnchorId)
                                    },
                                )
                            }
                        }
                        if (canRemovePlaylistSongs) {
                            val removeActions = remember(
                                playlist,
                                song,
                                index,
                                colors.destructive,
                                onRemoveSongFromPlaylist,
                            ) {
                                listOf(
                                    MochiSwipeAction(
                                        label = "移除",
                                        color = colors.destructive,
                                        contentColor = Color.White,
                                        removesRow = playlist.isDevicePlaylist,
                                        icon = { tint ->
                                            WeiloMochiIcon(
                                                spec = WeiloMochiIcons.Trash,
                                                tint = tint,
                                                size = 18.dp,
                                            )
                                        },
                                        onClick = { onRemoveSongFromPlaylist(playlist, song, index) },
                                    ),
                                )
                            }
                            MochiSwipeRow(
                                actions = removeActions,
                                leadingActions = emptyList(),
                                fullSwipe = true,
                                fullSwipeFraction = 0.6f,
                                background = colors.bgCanvas,
                                content = trackRowContent,
                            )
                        } else {
                            trackRowContent()
                        }
                        if (index < songs.lastIndex) {
                            AmHairlineDivider(startIndent = 54.dp)
                        }
                    }

                    item(key = "playlist_footer") {
                        val totalMin = (songs.sumOf { it.durationMs } / 60_000L).coerceAtLeast(1L)
                        Column(modifier = Modifier.padding(top = 14.dp)) {
                            AmHairlineDivider()
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = "${songs.size} 首歌曲 · 约 $totalMin 分钟",
                                style = AmTheme.typography.caption1.tabularNumbers,
                                color = colors.labelSecondary,
                            )
                        }
                    }
                }
            }
        }

        AmPinnedGlassTopBar(
            title = playlist?.name ?: "播放列表",
            visible = collapseState.isPinned,
            backdrop = playlistScrollBackdrop,
            canSampleBackdrop = { topBarBackdropEnabled },
            onGlassVisibleChanged = { isTopBarGlassVisible = it },
            onBackClick = onBack,
            backLabel = "返回",
            actions = {
                if (playlist != null && playlistMoreActions.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .testTag("playlist_detail_more")
                            .semantics {
                                role = Role.Button
                                contentDescription = moreContentDesc
                            }
                            .amContextMenuAnchorTrigger(
                                onTap = null,
                                isInScrollableContainer = false,
                                bloomShape = CircleShape,
                                anchorId = PLAYLIST_DETAIL_MORE_ANCHOR_ID,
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
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Image(
                            painter = rememberVectorPainter(WeiloMochiIcons.ellipsisHorizontal()),
                            contentDescription = null,
                            colorFilter = ColorFilter.tint(colors.brandPrimary),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            },
        )
    }
    if (playlist != null) {
        val submitRename: () -> Unit = {
            val trimmed = renameDraftText.trim()
            if (trimmed.isNotEmpty()) {
                showRenamePlaylistDialog = false
                if (trimmed != playlist.name) {
                    onRenamePluginPlaylist?.invoke(playlist, trimmed)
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
                        onDeletePluginPlaylist?.invoke(playlist)
                        onBack()
                    },
                ),
            ),
        )
    }
    }
}

private class PlaylistTrackRowBoundsHolder {
    var centerYFraction: Float = 0.45f
    var boundsInRoot: Rect? = null
}

private const val PLAYLIST_DETAIL_MORE_ANCHOR_ID = "playlist_detail_more_menu"
internal const val PLAYLIST_TRACK_ACTION_REMOVE = "playlist_track_remove"
internal const val PLAYLIST_TRACK_ACTION_MOVE_UP = "playlist_track_move_up"
internal const val PLAYLIST_TRACK_ACTION_MOVE_DOWN = "playlist_track_move_down"
internal const val PLAYLIST_MENU_ACTION_PLAY = "playlist_action_play"
internal const val PLAYLIST_MENU_ACTION_SHUFFLE = "playlist_action_shuffle"
internal const val PLAYLIST_MENU_ACTION_TOGGLE_SUBSCRIBE = "playlist_action_toggle_subscribe"
internal const val PLAYLIST_MENU_ACTION_RENAME = "playlist_action_rename"
internal const val PLAYLIST_MENU_ACTION_CUSTOM_COVER = "playlist_action_custom_cover"
internal const val PLAYLIST_MENU_ACTION_RESET_COVER = "playlist_action_reset_cover"
internal const val PLAYLIST_MENU_ACTION_DELETE = "playlist_action_delete"

internal fun buildPlaylistTrackLeadingActions(
    songId: String,
    index: Int,
    totalCount: Int,
    canReorder: Boolean,
    canRemove: Boolean,
    moveUpLabel: String = "上移一位",
    moveDownLabel: String = "下移一位",
    removeLabel: String = "从歌单移除",
    moveUpIcon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    moveDownIcon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    removeIcon: androidx.compose.ui.graphics.vector.ImageVector? = null,
): List<AmContextMenuAction> = buildList {
    if (canReorder && totalCount > 1) {
        if (index > 0) {
            add(
                AmContextMenuAction(
                    id = PLAYLIST_TRACK_ACTION_MOVE_UP,
                    label = moveUpLabel,
                    icon = moveUpIcon,
                    groupId = -2,
                    testTag = "playlist_track_move_up_$songId",
                ),
            )
        }
        if (index < totalCount - 1) {
            add(
                AmContextMenuAction(
                    id = PLAYLIST_TRACK_ACTION_MOVE_DOWN,
                    label = moveDownLabel,
                    icon = moveDownIcon,
                    groupId = -2,
                    testTag = "playlist_track_move_down_$songId",
                ),
            )
        }
    }
    if (canRemove) {
        add(
            AmContextMenuAction(
                id = PLAYLIST_TRACK_ACTION_REMOVE,
                label = removeLabel,
                icon = removeIcon,
                isDestructive = true,
                groupId = -1,
                testTag = "playlist_track_remove_$songId",
            ),
        )
    }
}

internal fun buildPlaylistDetailMoreMenuActions(
    hasSongs: Boolean,
    canCustomizeCover: Boolean,
    hasCustomCover: Boolean,
    customCoverLabel: String,
    resetCoverLabel: String,
    customCoverIcon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    resetCoverIcon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    showSubscribeAction: Boolean = false,
    isSubscribed: Boolean = false,
    subscribeLabel: String = "收藏歌单",
    unsubscribeLabel: String = "取消收藏歌单",
    accentColor: Color? = null,
    canRenamePlaylist: Boolean = false,
    renameLabel: String = "重命名歌单",
    renameIcon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    canDeletePlaylist: Boolean = false,
    deleteLabel: String = "删除歌单",
    deleteIcon: androidx.compose.ui.graphics.vector.ImageVector? = null,
): ImmutableList<AmContextMenuAction> = buildList {
    if (hasSongs) {
        add(
            AmContextMenuAction(
                id = PLAYLIST_MENU_ACTION_PLAY,
                label = "立即播放",
                icon = AmIcons.Play,
                groupId = 0,
            ),
        )
        add(
            AmContextMenuAction(
                id = PLAYLIST_MENU_ACTION_SHUFFLE,
                label = "随机播放",
                icon = AmIcons.Shuffle,
                groupId = 0,
            ),
        )
    }
    if (showSubscribeAction) {
        add(
            AmContextMenuAction(
                id = PLAYLIST_MENU_ACTION_TOGGLE_SUBSCRIBE,
                label = if (isSubscribed) unsubscribeLabel else subscribeLabel,
                icon = if (isSubscribed) AmIcons.StarFilled else AmIcons.StarOutline,
                isActive = isSubscribed,
                activeTint = accentColor,
                groupId = 1,
                testTag = "playlist_menu_toggle_subscribe",
            ),
        )
    }
    if (canRenamePlaylist) {
        add(
            AmContextMenuAction(
                id = PLAYLIST_MENU_ACTION_RENAME,
                label = renameLabel,
                icon = renameIcon,
                groupId = 1,
                testTag = "playlist_menu_rename",
            ),
        )
    }
    if (canCustomizeCover) {
        add(
            AmContextMenuAction(
                id = PLAYLIST_MENU_ACTION_CUSTOM_COVER,
                label = customCoverLabel,
                icon = customCoverIcon,
                groupId = 1,
                testTag = "playlist_menu_custom_cover",
            ),
        )
    }
    if (hasCustomCover) {
        add(
            AmContextMenuAction(
                id = PLAYLIST_MENU_ACTION_RESET_COVER,
                label = resetCoverLabel,
                icon = resetCoverIcon,
                isDestructive = true,
                groupId = 1,
                testTag = "playlist_menu_reset_cover",
            ),
        )
    }
    if (canDeletePlaylist) {
        add(
            AmContextMenuAction(
                id = PLAYLIST_MENU_ACTION_DELETE,
                label = deleteLabel,
                icon = deleteIcon,
                isDestructive = true,
                groupId = 2,
                testTag = "playlist_menu_delete",
            ),
        )
    }
}.toImmutableList()
