package com.amplayer.navidrome.ui.library

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.RegisterAutomationScrollContainer
import com.amplayer.navidrome.core.contextmenu.AmContextMenuAlbumPreview
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.core.database.isDevicePlaylist
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.rememberLargeTitleCollapseState
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiConfirmationDialog
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDialog
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDialogTextField
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.rememberWeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.weiloDialogAction
import com.amplayer.navidrome.core.designsystem.theme.AmArtworkRadii
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.ui.DetailCornerCircleButton
import com.amplayer.navidrome.ui.LibrarySubPageLargeTitle
import com.amplayer.navidrome.ui.LibrarySubPageScaffold
import com.amplayer.navidrome.ui.resolveDetailCornerGlassSpec
import com.amplayer.navidrome.ui.common.LocalCustomArtworkController
import com.amplayer.navidrome.ui.common.LocalCustomArtworkState
import com.amplayer.navidrome.ui.common.LocalSongActions
import com.amplayer.navidrome.ui.common.PlaylistCustomCoverPolicy
import com.amplayer.navidrome.ui.common.rememberCustomImagePicker
import com.amplayer.navidrome.ui.common.rememberWritablePlaylistIds
import com.amplayer.navidrome.ui.navigation.BindDockScrollMinimization
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.ui.playlists.LocalPlaylistActions
import com.amplayer.navidrome.ui.playlists.storageLabel
import com.amplayer.navidrome.ui.plugin.PluginAuthTab
import com.amplayer.navidrome.ui.plugin.PluginErrorBanner
import com.amplayer.navidrome.ui.plugin.PluginLibrarySignInCard
import com.amplayer.navidrome.ui.plugin.PluginLibraryState
import com.amplayer.navidrome.ui.showPlaylistMenu
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.flow.distinctUntilChanged
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.basic.Text

@Composable
internal fun LibraryPlaylistsScreen(
    activeServer: ServerConfig?,
    playlists: ImmutableList<Playlist>,
    onBack: () -> Unit,
    onOpenPlaylist: (Playlist) -> Unit,
    onPlayPlaylistQuick: (Playlist, Boolean) -> Unit,
    onPlayPlaylistNext: ((Playlist) -> Unit)? = null,
    onPlayPlaylistLater: ((Playlist) -> Unit)? = null,
    onScrollMinimizedChanged: (Boolean) -> Unit = {},
    handleSystemBack: Boolean = true,
    listState: LazyListState = rememberLazyListState(),
    pluginLibrary: PluginLibraryState? = null,
    onOpenPluginAuth: (() -> Unit)? = null,
    onOpenPluginAuthWithTab: ((PluginAuthTab?) -> Unit)? = onOpenPluginAuth?.let { fn -> { _ -> fn() } },
    onRetryPluginPlaylists: (() -> Unit)? = null,
    onLoadMorePluginPlaylists: () -> Unit = {},
    onUnsubscribePluginPlaylist: ((Playlist) -> Unit)? = null,
    onRenamePluginPlaylist: ((Playlist, String) -> Unit)? = null,
    onDeletePluginPlaylist: ((Playlist) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val isNavTransitioning = LocalIsNavTransitioning.current
    val contextMenu = LocalAmContextMenuState.current
    val appMenuBackdrop = LocalLiquidBackdrop.current
    val playlistActions = LocalPlaylistActions.current
    val songActions = LocalSongActions.current
    val customArtworkState = LocalCustomArtworkState.current
    val customArtworkController = LocalCustomArtworkController.current
    val createPlaylistServerId = activeServer?.id
    val writablePlaylistIds = rememberWritablePlaylistIds(createPlaylistServerId)
    val isPluginSource = activeServer?.isPlugin == true
    val scopedPluginLibrary = if (isPluginSource && pluginLibrary?.serverId == activeServer?.id) {
        pluginLibrary
    } else {
        null
    }

    var pendingCoverServerId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingCoverPlaylistId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingDeletePlaylist by remember { mutableStateOf<Playlist?>(null) }
    var pendingRenamePlaylist by remember { mutableStateOf<Playlist?>(null) }
    var renameDraftText by remember { mutableStateOf("") }
    val launchPlaylistCoverPicker = rememberCustomImagePicker { uri ->
        val srvId = pendingCoverServerId?.takeIf { it.isNotBlank() }?.let(::ServerId)
        val plId = pendingCoverPlaylistId?.takeIf { it.isNotBlank() }
        pendingCoverServerId = null
        pendingCoverPlaylistId = null
        if (srvId != null && plId != null) {
            customArtworkController?.importPlaylistCover(srvId, plId, uri)
        }
    }
    val customPlaylistCoverLabel = stringResource(R.string.custom_playlist_cover_action)
    val resetPlaylistCoverLabel = stringResource(R.string.reset_playlist_cover_action)
    val subscribePlaylistLabel = stringResource(R.string.plugin_playlist_action_subscribe)
    val unsubscribePlaylistLabel = stringResource(R.string.plugin_playlist_action_unsubscribe)
    val renamePlaylistLabel = stringResource(R.string.plugin_playlist_action_rename)
    val deletePlaylistLabel = stringResource(R.string.plugin_playlist_action_delete)
    val playlistCustomCoverIcon = WeiloMochiIcons.image(selected = false)
    val playlistResetCoverIcon = WeiloMochiIcons.refresh()
    val playlistRenameIcon = rememberWeiloMochiIcon(WeiloMochiIcons.Edit, selected = false)
    val playlistDeleteIcon = WeiloMochiIcons.trash(selected = false)
    val likedHeartIcon = WeiloMochiIcons.heart(selected = true)

    BindDockScrollMinimization(
        listState = listState, onScrollMinimizedChanged = onScrollMinimizedChanged,
        allowUpwardExpand = true,
    )
    val collapseState = rememberLargeTitleCollapseState(listState)
    RegisterAutomationScrollContainer("library.playlists", listState = listState, collapseState = collapseState)

    LaunchedEffect(listState, isPluginSource, scopedPluginLibrary?.isLoggedIn, scopedPluginLibrary?.createdPlaylists?.size, scopedPluginLibrary?.subscribedPlaylists?.size, scopedPluginLibrary?.playlistsEnd, scopedPluginLibrary?.isLoadingPlaylists) {
        if (!isPluginSource || scopedPluginLibrary == null) return@LaunchedEffect
        if (!scopedPluginLibrary.isLoggedIn || scopedPluginLibrary.playlistsEnd || scopedPluginLibrary.isLoadingPlaylists) {
            return@LaunchedEffect
        }
        snapshotFlow {
            val info = listState.layoutInfo
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            lastVisible to info.totalItemsCount
        }.distinctUntilChanged().collect { (lastVisible, total) ->
            if (total > 0 && lastVisible >= total - 8) {
                onLoadMorePluginPlaylists()
            }
        }
    }

    val canCreatePlaylist = createPlaylistServerId != null
    val deviceOnlyPlaylists = remember(isPluginSource, playlists) {
        if (isPluginSource) playlists.filter { it.isDevicePlaylist } else emptyList()
    }

    val playlistsTitle = stringResource(R.string.bm_library_playlists_title)
    LibrarySubPageScaffold(
        pageTitle = playlistsTitle,
        testTag = "library_subpage_all_playlists",
        collapseState = collapseState,
        onBack = onBack,
        handleSystemBack = handleSystemBack,
        trailingTopBarAction = if (canCreatePlaylist) {
            { topBarBackdrop, canSampleBackdrop ->
                val cornerGlassSpec = remember(colors.isDark) {
                    resolveDetailCornerGlassSpec(isLightSurface = !colors.isDark)
                }
                DetailCornerCircleButton(
                    onClick = { playlistActions.create(createPlaylistServerId) },
                    spec = cornerGlassSpec,
                    backdrop = topBarBackdrop,
                    contentDescription = stringResource(R.string.bm_library_new_playlist_a11y),
                    testTag = "library_create_playlist",
                    canSampleBackdrop = canSampleBackdrop,
                    modifier = Modifier.align(Alignment.CenterEnd),
                ) {
                    Image(
                        painter = rememberVectorPainter(AmIcons.Plus),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(colors.brandPrimary),
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        } else {
            null
        },
        modifier = modifier,
    ) { contentPadding ->
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = contentPadding,
        ) {
            item(key = "subpage_large_title") {
                LibrarySubPageLargeTitle(
                    title = playlistsTitle,
                    collapseState = collapseState,
                    bottomPadding = 10.dp,
                )
            }
            if (isPluginSource) {
                val hasAccountPlaylists = scopedPluginLibrary?.hasAnyAccountPlaylists == true
                when {
                    scopedPluginLibrary?.showSignInPrompt == true && onOpenPluginAuth != null -> {
                        item(key = "plugin_playlists_signin") {
                            PluginLibrarySignInCard(
                                onSignIn = onOpenPluginAuth,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                    }

                    scopedPluginLibrary?.isLoadingPlaylists == true && !hasAccountPlaylists && deviceOnlyPlaylists.isEmpty() -> {
                        item(key = "plugin_playlists_loading") {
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
                    }

                    scopedPluginLibrary?.playlistsError != null && !hasAccountPlaylists -> {
                        item(key = "plugin_playlists_error") {
                            PluginErrorBanner(
                                message = scopedPluginLibrary.playlistsError,
                                remediation = scopedPluginLibrary.playlistsRemediation,
                                onRetry = onRetryPluginPlaylists,
                                onOpenPluginAuth = onOpenPluginAuthWithTab,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                    }

                    !hasAccountPlaylists && deviceOnlyPlaylists.isEmpty() -> {
                        item(key = "plugin_playlists_empty") {
                            LibraryEmptyStatePlaceholder(
                                title = stringResource(R.string.plugin_library_empty_title),
                                message = stringResource(R.string.plugin_library_empty_body),
                                iconSpec = WeiloMochiIcons.Heart,
                                testTag = "plugin_playlists_empty",
                            )
                        }
                    }

                    hasAccountPlaylists && scopedPluginLibrary != null -> {
                        val likedPlaylist = scopedPluginLibrary.likedPlaylist
                        if (likedPlaylist != null) {
                            item(key = "plugin_playlist_liked_${likedPlaylist.id}") {
                                val sourceKey = "library_plugin_liked_${likedPlaylist.id}"
                                val likedSubtitle = buildString {
                                    append(stringResource(R.string.plugin_playlists_liked_badge))
                                    if (likedPlaylist.songCount > 0) {
                                        append(pluralStringResource(R.plurals.bm_playlist_liked_tracks_suffix_plural, likedPlaylist.songCount, likedPlaylist.songCount))
                                    }
                                }
                                LibraryPlaylistRow(
                                    playlist = likedPlaylist,
                                    sourceKey = sourceKey,
                                    subtitleText = likedSubtitle,
                                    isNavTransitioning = isNavTransitioning,
                                    leadingBadgeIcon = likedHeartIcon,
                                    onTap = { onOpenPlaylist(likedPlaylist) },
                                    onOpenMenu = { anchorY, anchorBounds, artworkBounds ->
                                        contextMenu?.showPlaylistMenu(
                                            playlist = likedPlaylist,
                                            anchorYFraction = anchorY,
                                            anchorBoundsInRoot = anchorBounds,
                                            anchorId = sourceKey,
                                            isDarkSurface = colors.isDark,
                                            backdrop = appMenuBackdrop,
                                            accentColor = colors.brandPrimary,
                                            previewCard = AmContextMenuAlbumPreview(
                                                title = likedPlaylist.name,
                                                subtitle = likedSubtitle,
                                                coverRequest = SubsonicCoverRequest.from(likedPlaylist, CoverArtTier.THUMBNAIL_240),
                                                customCoverFilePath = customArtworkState.playlistCoverPath(likedPlaylist.serverId, likedPlaylist.id),
                                                sourceArtworkBoundsInRoot = artworkBounds,
                                                sourceCornerRadiusDp = AmArtworkRadii.ListThumbDp,
                                                onPreviewClick = { _ ->
                                                    onOpenPlaylist(likedPlaylist)
                                                    false
                                                },
                                            ),
                                            onPlayNow = { onPlayPlaylistQuick(it, false) },
                                            onShuffle = { onPlayPlaylistQuick(it, true) },
                                            onPlayNext = onPlayPlaylistNext,
                                            onPlayLater = onPlayPlaylistLater,
                                            onOpenDetail = onOpenPlaylist,
                                            onShare = songActions::sharePlaylist,
                                        )
                                    },
                                )
                            }
                        }

                        if (scopedPluginLibrary.createdPlaylists.isNotEmpty()) {
                            item(key = "plugin_playlists_created_header") {
                                Text(
                                    text = stringResource(R.string.plugin_playlists_section_created),
                                    style = AmTheme.typography.headline.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.labelSecondary,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 18.dp, bottom = 6.dp)
                                        .testTag("plugin_playlists_created_header"),
                                )
                            }
                            itemsIndexed(
                                items = scopedPluginLibrary.createdPlaylists,
                                key = { _, p -> "plugin_created_${p.id}" },
                                contentType = { _, _ -> "library_playlist_row" },
                            ) { index, playlist ->
                                val sourceKey = "library_plugin_created_${playlist.id}"
                                val subtitle = pluralStringResource(R.plurals.bm_tracks_count_plural, playlist.songCount, playlist.songCount)
                                val canRename = scopedPluginLibrary.capabilities.supportsPlaylistRename && onRenamePluginPlaylist != null
                                val canDelete = scopedPluginLibrary.capabilities.supportsPlaylistDelete &&
                                    onDeletePluginPlaylist != null
                                LibraryPlaylistRow(
                                    playlist = playlist,
                                    sourceKey = sourceKey,
                                    subtitleText = subtitle,
                                    isNavTransitioning = isNavTransitioning,
                                    onTap = { onOpenPlaylist(playlist) },
                                    onOpenMenu = { anchorY, anchorBounds, artworkBounds ->
                                        contextMenu?.showPlaylistMenu(
                                            playlist = playlist,
                                            anchorYFraction = anchorY,
                                            anchorBoundsInRoot = anchorBounds,
                                            anchorId = sourceKey,
                                            isDarkSurface = colors.isDark,
                                            backdrop = appMenuBackdrop,
                                            accentColor = colors.brandPrimary,
                                            previewCard = AmContextMenuAlbumPreview(
                                                title = playlist.name,
                                                subtitle = subtitle,
                                                coverRequest = SubsonicCoverRequest.from(playlist, CoverArtTier.THUMBNAIL_240),
                                                customCoverFilePath = customArtworkState.playlistCoverPath(playlist.serverId, playlist.id),
                                                sourceArtworkBoundsInRoot = artworkBounds,
                                                sourceCornerRadiusDp = AmArtworkRadii.ListThumbDp,
                                                onPreviewClick = { _ ->
                                                    onOpenPlaylist(playlist)
                                                    false
                                                },
                                            ),
                                            onPlayNow = { onPlayPlaylistQuick(it, false) },
                                            onShuffle = { onPlayPlaylistQuick(it, true) },
                                            onPlayNext = onPlayPlaylistNext,
                                            onPlayLater = onPlayPlaylistLater,
                                            onOpenDetail = onOpenPlaylist,
                                            onShare = songActions::sharePlaylist,
                                            canRename = canRename,
                                            renameLabel = renamePlaylistLabel,
                                            renameIcon = playlistRenameIcon,
                                            onRename = { target ->
                                                renameDraftText = target.name
                                                pendingRenamePlaylist = target
                                            },
                                            canDelete = canDelete,
                                            deleteLabel = deletePlaylistLabel,
                                            deleteIcon = playlistDeleteIcon,
                                            onDelete = { target -> pendingDeletePlaylist = target },
                                        )
                                    },
                                )
                                if (index < scopedPluginLibrary.createdPlaylists.lastIndex) {
                                    AmHairlineDivider(startIndent = 60.dp)
                                }
                            }
                        }

                        if (scopedPluginLibrary.subscribedPlaylists.isNotEmpty()) {
                            item(key = "plugin_playlists_subscribed_header") {
                                Text(
                                    text = stringResource(R.string.plugin_playlists_section_subscribed),
                                    style = AmTheme.typography.headline.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.labelSecondary,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 18.dp, bottom = 6.dp)
                                        .testTag("plugin_playlists_subscribed_header"),
                                )
                            }
                            itemsIndexed(
                                items = scopedPluginLibrary.subscribedPlaylists,
                                key = { _, p -> "plugin_subscribed_${p.id}" },
                                contentType = { _, _ -> "library_playlist_row" },
                            ) { index, playlist ->
                                val sourceKey = "library_plugin_subscribed_${playlist.id}"
                                val subtitle = pluralStringResource(R.plurals.bm_tracks_count_plural, playlist.songCount, playlist.songCount)
                                val canUnsubscribe = scopedPluginLibrary.capabilities.supportsCollectionSaveMutation &&
                                    onUnsubscribePluginPlaylist != null
                                LibraryPlaylistRow(
                                    playlist = playlist,
                                    sourceKey = sourceKey,
                                    subtitleText = subtitle,
                                    isNavTransitioning = isNavTransitioning,
                                    onTap = { onOpenPlaylist(playlist) },
                                    onOpenMenu = { anchorY, anchorBounds, artworkBounds ->
                                        contextMenu?.showPlaylistMenu(
                                            playlist = playlist,
                                            anchorYFraction = anchorY,
                                            anchorBoundsInRoot = anchorBounds,
                                            anchorId = sourceKey,
                                            isDarkSurface = colors.isDark,
                                            backdrop = appMenuBackdrop,
                                            accentColor = colors.brandPrimary,
                                            previewCard = AmContextMenuAlbumPreview(
                                                title = playlist.name,
                                                subtitle = subtitle,
                                                coverRequest = SubsonicCoverRequest.from(playlist, CoverArtTier.THUMBNAIL_240),
                                                customCoverFilePath = customArtworkState.playlistCoverPath(playlist.serverId, playlist.id),
                                                sourceArtworkBoundsInRoot = artworkBounds,
                                                sourceCornerRadiusDp = AmArtworkRadii.ListThumbDp,
                                                onPreviewClick = { _ ->
                                                    onOpenPlaylist(playlist)
                                                    false
                                                },
                                            ),
                                            onPlayNow = { onPlayPlaylistQuick(it, false) },
                                            onShuffle = { onPlayPlaylistQuick(it, true) },
                                            onPlayNext = onPlayPlaylistNext,
                                            onPlayLater = onPlayPlaylistLater,
                                            onOpenDetail = onOpenPlaylist,
                                            onShare = songActions::sharePlaylist,
                                            canToggleSubscribe = canUnsubscribe,
                                            isSubscribed = true,
                                            subscribeLabel = subscribePlaylistLabel,
                                            unsubscribeLabel = unsubscribePlaylistLabel,
                                            onToggleSubscribe = onUnsubscribePluginPlaylist,
                                        )
                                    },
                                )
                                if (index < scopedPluginLibrary.subscribedPlaylists.lastIndex) {
                                    AmHairlineDivider(startIndent = 60.dp)
                                }
                            }
                        }

                        if (scopedPluginLibrary.isLoadingPlaylists) {
                            item(key = "plugin_playlists_append_loading") {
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
                }
                if (deviceOnlyPlaylists.isNotEmpty()) {
                    item(key = "plugin_playlists_device_header") {
                        Text(
                            text = stringResource(R.string.bm_playlist_storage_device),
                            style = AmTheme.typography.headline.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.labelSecondary,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 18.dp, bottom = 6.dp)
                                .testTag("plugin_playlists_device_header"),
                        )
                    }
                    itemsIndexed(
                        items = deviceOnlyPlaylists,
                        key = { _, p -> "plugin_device_${p.id}" },
                        contentType = { _, _ -> "library_playlist_row" },
                    ) { index, playlist ->
                        val sourceKey = "library_playlist_${playlist.id}"
                        val storageLabel = stringResource(
                            when {
                                playlist.isDevicePlaylist -> R.string.bm_playlist_storage_device
                                playlist.serverId.isLocalFolderId -> R.string.bm_playlist_storage_m3u
                                playlist.serverId.isPluginId -> R.string.bm_playlist_storage_plugin
                                playlist.isPublic -> R.string.bm_playlist_storage_server_public
                                else -> R.string.bm_playlist_storage_server
                            },
                        )
                        val subtitle = pluralStringResource(R.plurals.bm_playlist_storage_tracks_plural, playlist.songCount, storageLabel, playlist.songCount)
                        val canCustomizeCover = customArtworkController != null &&
                            PlaylistCustomCoverPolicy.canCustomizeCover(playlist, writablePlaylistIds, activeServer)
                        val hasCustomCover = customArtworkState.hasPlaylistCover(playlist.serverId, playlist.id)
                        LibraryPlaylistRow(
                            playlist = playlist,
                            sourceKey = sourceKey,
                            subtitleText = subtitle,
                            isNavTransitioning = isNavTransitioning,
                            onTap = { onOpenPlaylist(playlist) },
                            onOpenMenu = { anchorY, anchorBounds, artworkBounds ->
                                contextMenu?.showPlaylistMenu(
                                    playlist = playlist,
                                    anchorYFraction = anchorY,
                                    anchorBoundsInRoot = anchorBounds,
                                    anchorId = sourceKey,
                                    isDarkSurface = colors.isDark,
                                    backdrop = appMenuBackdrop,
                                    accentColor = colors.brandPrimary,
                                    previewCard = AmContextMenuAlbumPreview(
                                        title = playlist.name,
                                        subtitle = subtitle,
                                        coverRequest = SubsonicCoverRequest.from(playlist, CoverArtTier.THUMBNAIL_240),
                                        customCoverFilePath = customArtworkState.playlistCoverPath(playlist.serverId, playlist.id),
                                        sourceArtworkBoundsInRoot = artworkBounds,
                                        sourceCornerRadiusDp = AmArtworkRadii.ListThumbDp,
                                        onPreviewClick = { _ ->
                                            onOpenPlaylist(playlist)
                                            false
                                        },
                                    ),
                                    onPlayNow = { onPlayPlaylistQuick(it, false) },
                                    onShuffle = { onPlayPlaylistQuick(it, true) },
                                    onPlayNext = onPlayPlaylistNext,
                                    onPlayLater = onPlayPlaylistLater,
                                    onOpenDetail = onOpenPlaylist,
                                    onShare = songActions::sharePlaylist,
                                    canCustomizeCover = canCustomizeCover,
                                    hasCustomCover = hasCustomCover,
                                    customCoverLabel = customPlaylistCoverLabel,
                                    resetCoverLabel = resetPlaylistCoverLabel,
                                    customCoverIcon = playlistCustomCoverIcon,
                                    resetCoverIcon = playlistResetCoverIcon,
                                    onCustomizeCover = { target ->
                                        pendingCoverServerId = target.serverId.value
                                        pendingCoverPlaylistId = target.id
                                        launchPlaylistCoverPicker()
                                    },
                                    onResetCover = { target ->
                                        customArtworkController?.resetPlaylistCover(target.serverId, target.id)
                                    },
                                )
                            },
                        )
                        if (index < deviceOnlyPlaylists.lastIndex) {
                            AmHairlineDivider(startIndent = 60.dp)
                        }
                    }
                }
            } else if (playlists.isEmpty()) {
                item(key = "library_playlists_empty") {
                    LibraryEmptyStatePlaceholder(
                        title = stringResource(R.string.bm_library_playlists_empty_title),
                        message = stringResource(R.string.bm_library_playlists_empty_message),
                        iconSpec = WeiloMochiIcons.ListView,
                        testTag = "library_playlists_empty",
                    )
                }
            } else {
                itemsIndexed(
                    items = playlists,
                    key = { _, p -> p.id },
                    contentType = { _, _ -> "library_playlist_row" },
                ) { index, playlist ->
                    val sourceKey = "library_playlist_${playlist.id}"
                    val storageLabel = stringResource(
                        when {
                            playlist.isDevicePlaylist -> R.string.bm_playlist_storage_device
                            playlist.serverId.isLocalFolderId -> R.string.bm_playlist_storage_m3u
                            playlist.serverId.isPluginId -> R.string.bm_playlist_storage_plugin
                            playlist.isPublic -> R.string.bm_playlist_storage_server_public
                            else -> R.string.bm_playlist_storage_server
                        },
                    )
                    val subtitle = pluralStringResource(R.plurals.bm_playlist_storage_tracks_plural, playlist.songCount, storageLabel, playlist.songCount)
                    val canCustomizeCover = customArtworkController != null &&
                        PlaylistCustomCoverPolicy.canCustomizeCover(playlist, writablePlaylistIds, activeServer)
                    val hasCustomCover = customArtworkState.hasPlaylistCover(playlist.serverId, playlist.id)
                    LibraryPlaylistRow(
                        playlist = playlist,
                        sourceKey = sourceKey,
                        subtitleText = subtitle,
                        isNavTransitioning = isNavTransitioning,
                        onTap = { onOpenPlaylist(playlist) },
                        onOpenMenu = { anchorY, anchorBounds, artworkBounds ->
                            contextMenu?.showPlaylistMenu(
                                playlist = playlist,
                                anchorYFraction = anchorY,
                                anchorBoundsInRoot = anchorBounds,
                                anchorId = sourceKey,
                                isDarkSurface = colors.isDark,
                                backdrop = appMenuBackdrop,
                                accentColor = colors.brandPrimary,
                                previewCard = AmContextMenuAlbumPreview(
                                    title = playlist.name,
                                    subtitle = subtitle,
                                    coverRequest = SubsonicCoverRequest.from(playlist, CoverArtTier.THUMBNAIL_240),
                                    customCoverFilePath = customArtworkState.playlistCoverPath(playlist.serverId, playlist.id),
                                    sourceArtworkBoundsInRoot = artworkBounds,
                                    sourceCornerRadiusDp = AmArtworkRadii.ListThumbDp,
                                    onPreviewClick = { _ ->
                                        onOpenPlaylist(playlist)
                                        false
                                    },
                                ),
                                onPlayNow = { onPlayPlaylistQuick(it, false) },
                                onShuffle = { onPlayPlaylistQuick(it, true) },
                                onPlayNext = onPlayPlaylistNext,
                                onPlayLater = onPlayPlaylistLater,
                                onOpenDetail = onOpenPlaylist,
                                onShare = songActions::sharePlaylist,
                                canCustomizeCover = canCustomizeCover,
                                hasCustomCover = hasCustomCover,
                                customCoverLabel = customPlaylistCoverLabel,
                                resetCoverLabel = resetPlaylistCoverLabel,
                                customCoverIcon = playlistCustomCoverIcon,
                                resetCoverIcon = playlistResetCoverIcon,
                                onCustomizeCover = { target ->
                                    pendingCoverServerId = target.serverId.value
                                    pendingCoverPlaylistId = target.id
                                    launchPlaylistCoverPicker()
                                },
                                onResetCover = { target ->
                                    customArtworkController?.resetPlaylistCover(target.serverId, target.id)
                                },
                            )
                        },
                    )
                    if (index < playlists.lastIndex) {
                        AmHairlineDivider(startIndent = 60.dp)
                    }
                }
            }
        }
    }

    val renameTarget = pendingRenamePlaylist
    if (renameTarget != null) {
        val submitRename: () -> Unit = {
            val trimmed = renameDraftText.trim()
            if (trimmed.isNotEmpty()) {
                pendingRenamePlaylist = null
                if (trimmed != renameTarget.name) {
                    onRenamePluginPlaylist?.invoke(renameTarget, trimmed)
                }
            }
        }
        WeiloMochiDialog(
            visible = true,
            onDismissRequest = { pendingRenamePlaylist = null },
            title = stringResource(R.string.plugin_playlist_rename_title),
            modifier = Modifier.testTag("library_plugin_playlist_rename_dialog"),
            actions = listOf(
                weiloDialogAction(
                    label = stringResource(R.string.server_settings_cancel),
                    role = MochiDialogActionRole.Cancel,
                    onClick = { pendingRenamePlaylist = null },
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
                modifier = Modifier.testTag("library_plugin_playlist_rename_field"),
            )
        }
    }

    val deleteTarget = pendingDeletePlaylist
    if (deleteTarget != null) {
        WeiloMochiConfirmationDialog(
            visible = true,
            onDismissRequest = { pendingDeletePlaylist = null },
            title = stringResource(R.string.plugin_playlist_delete_confirm_title),
            message = stringResource(R.string.plugin_playlist_delete_confirm_body, deleteTarget.name),
            actions = listOf(
                weiloDialogAction(
                    label = stringResource(R.string.server_settings_cancel),
                    role = MochiDialogActionRole.Cancel,
                ),
                weiloDialogAction(
                    label = deletePlaylistLabel,
                    role = MochiDialogActionRole.Destructive,
                    onClick = {
                        pendingDeletePlaylist = null
                        onDeletePluginPlaylist?.invoke(deleteTarget)
                    },
                ),
            ),
        )
    }
}
