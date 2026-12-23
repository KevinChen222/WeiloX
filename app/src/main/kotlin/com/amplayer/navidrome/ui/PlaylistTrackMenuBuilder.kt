package com.amplayer.navidrome.ui

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import com.amplayer.navidrome.core.contextmenu.AmContextMenuAction
import com.amplayer.navidrome.core.contextmenu.AmContextMenuState
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloToastController
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.ui.common.SongActions
import com.amplayer.navidrome.ui.common.rateSongCallbackFor
import com.amplayer.navidrome.ui.playlists.PlaylistActions
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toImmutableList

@Immutable
data class PlaylistTrackDownloadState(
    val downloadedSongIds: ImmutableSet<String> = persistentSetOf(),
    val onDownloadSong: ((Song) -> Unit)? = null,
)

@Immutable
data class PlaylistPluginMutationState(
    val canEditTracks: Boolean = false,
    val showSubscribeAction: Boolean = false,
    val isSubscribed: Boolean = false,
    val onToggleSubscribe: ((Playlist) -> Unit)? = null,
    val canDelete: Boolean = false,
    val onDelete: ((Playlist) -> Unit)? = null,
    val canRename: Boolean = false,
    val onRename: ((Playlist, String) -> Unit)? = null,
    val canReorderTracks: Boolean = false,
    val onReorderTrack: ((Playlist, Int, Int) -> Unit)? = null,
)

internal data class PlaylistTrackMenuLabels(
    val moveUpLabel: String,
    val moveDownLabel: String,
    val removeLabel: String,
    val moveUpIcon: ImageVector,
    val moveDownIcon: ImageVector,
    val removeIcon: ImageVector,
)

internal data class PlaylistTrackMenuCallbacks(
    val onPlayNext: (Song) -> Unit,
    val onPlayLater: (Song) -> Unit,
    val onToggleStar: (Song) -> Unit,
    val onGoToAlbum: (ServerId, String) -> Unit,
    val onGoToArtists: (ServerId, ImmutableList<ArtistRef>) -> Unit,
    val onShowMediaInfo: (Song) -> Unit,
    val onRemoveSongFromPlaylist: ((Playlist, Song, Int) -> Unit)?,
    val onReorderTrack: ((Playlist, Int, Int) -> Unit)?,
)

internal fun playlistTrackMenuAnchorId(
    index: Int,
    songId: String,
): String = "playlist_track_menu_${index}_${songId}"

internal fun showPlaylistTrackContextMenu(
    contextMenu: AmContextMenuState?,
    playlist: Playlist,
    songs: List<Song>,
    index: Int,
    song: Song,
    anchorYFraction: Float,
    anchorBoundsInRoot: Rect?,
    anchorId: String?,
    isDarkSurface: Boolean,
    backdrop: LiquidBackdrop?,
    context: Context,
    toastController: WeiloToastController,
    accentColor: Color,
    songActions: SongActions,
    playlistActions: PlaylistActions,
    trackDownloadState: PlaylistTrackDownloadState,
    canReorderTracks: Boolean,
    canRemoveSongs: Boolean,
    labels: PlaylistTrackMenuLabels,
    callbacks: PlaylistTrackMenuCallbacks,
) {
    val isSongDownloaded = song.id in trackDownloadState.downloadedSongIds
    val downloadCallback = trackDownloadState.onDownloadSong
    val onDownload: ((Song) -> Unit)? = if (downloadCallback != null && !song.serverId.isLocalFolderId) {
        { target ->
            val outcome = resolveSongDownloadActionOutcome(
                isLocalFolder = target.serverId.isLocalFolderId,
                isDownloaded = target.id in trackDownloadState.downloadedSongIds,
                canDownload = true,
            )
            if (outcome == SongDownloadActionOutcome.START_DOWNLOAD) {
                downloadCallback(target)
            }
            outcome.showNotice(toastController, context)
        }
    } else {
        null
    }
    contextMenu?.showSongMenu(
        song = song,
        anchorYFraction = anchorYFraction,
        anchorBoundsInRoot = anchorBoundsInRoot,
        anchorId = anchorId,
        isDarkSurface = isDarkSurface,
        backdrop = backdrop,
        context = context,
        toastController = toastController,
        isDownloaded = isSongDownloaded,
        accentColor = accentColor,
        onPlayNext = callbacks.onPlayNext,
        onPlayLater = callbacks.onPlayLater,
        showQueueActions = true,
        onToggleStar = callbacks.onToggleStar,
        onDownload = onDownload,
        onShare = songActions::shareSong,
        onAddToPlaylist = { playlistActions.add(listOf(it)) },
        onGoToAlbum = callbacks.onGoToAlbum,
        onGoToArtists = callbacks.onGoToArtists,
        onShowMediaInfo = callbacks.onShowMediaInfo,
        onRateSong = songActions.rateSongCallbackFor(song),
        leadingActions = buildPlaylistTrackLeadingActions(
            songId = song.id,
            index = index,
            totalCount = songs.size,
            canReorder = canReorderTracks && callbacks.onReorderTrack != null,
            canRemove = canRemoveSongs,
            moveUpLabel = labels.moveUpLabel,
            moveDownLabel = labels.moveDownLabel,
            removeLabel = labels.removeLabel,
            moveUpIcon = labels.moveUpIcon,
            moveDownIcon = labels.moveDownIcon,
            removeIcon = labels.removeIcon,
        ),
        onLeadingAction = { action ->
            when (action.id) {
                PLAYLIST_TRACK_ACTION_MOVE_UP ->
                    if (index > 0) {
                        callbacks.onReorderTrack?.invoke(playlist, index, index - 1)
                    }
                PLAYLIST_TRACK_ACTION_MOVE_DOWN ->
                    if (index < songs.lastIndex) {
                        callbacks.onReorderTrack?.invoke(playlist, index, index + 1)
                    }
                PLAYLIST_TRACK_ACTION_REMOVE ->
                    callbacks.onRemoveSongFromPlaylist?.invoke(playlist, song, index)
            }
        },
    )
}

internal const val PLAYLIST_TRACK_ACTION_REMOVE = "playlist_track_remove"
internal const val PLAYLIST_TRACK_ACTION_MOVE_UP = "playlist_track_move_up"
internal const val PLAYLIST_TRACK_ACTION_MOVE_DOWN = "playlist_track_move_down"
internal const val PLAYLIST_MENU_ACTION_PLAY = "playlist_action_play"
internal const val PLAYLIST_MENU_ACTION_SHUFFLE = "playlist_action_shuffle"
internal const val PLAYLIST_MENU_ACTION_SHARE = "playlist_action_share"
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
    moveUpLabel: String = "Move Up",
    moveDownLabel: String = "Move Down",
    removeLabel: String = "Remove from Playlist",
    moveUpIcon: ImageVector? = null,
    moveDownIcon: ImageVector? = null,
    removeIcon: ImageVector? = null,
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
    customCoverIcon: ImageVector? = null,
    resetCoverIcon: ImageVector? = null,
    showSubscribeAction: Boolean = false,
    isSubscribed: Boolean = false,
    subscribeLabel: String = "Save Playlist",
    unsubscribeLabel: String = "Remove Saved Playlist",
    accentColor: Color? = null,
    canRenamePlaylist: Boolean = false,
    renameLabel: String = "Rename Playlist",
    renameIcon: ImageVector? = null,
    canDeletePlaylist: Boolean = false,
    deleteLabel: String = "Delete Playlist",
    deleteIcon: ImageVector? = null,
    playLabel: String = "Play Now",
    shuffleLabel: String = "Shuffle",
    includeShare: Boolean = false,
    shareLabel: String = "Share",
): ImmutableList<AmContextMenuAction> = buildList {
    if (hasSongs) {
        add(
            AmContextMenuAction(
                id = PLAYLIST_MENU_ACTION_PLAY,
                label = playLabel,
                icon = AmIcons.Play,
                groupId = 0,
            ),
        )
        add(
            AmContextMenuAction(
                id = PLAYLIST_MENU_ACTION_SHUFFLE,
                label = shuffleLabel,
                icon = AmIcons.Shuffle,
                groupId = 0,
            ),
        )
    }
    if (includeShare) {
        add(
            AmContextMenuAction(
                id = PLAYLIST_MENU_ACTION_SHARE,
                label = shareLabel,
                icon = AmIcons.Share,
                groupId = 1,
                testTag = "playlist_menu_share",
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
