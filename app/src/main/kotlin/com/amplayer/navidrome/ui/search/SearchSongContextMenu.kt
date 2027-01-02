package com.amplayer.navidrome.ui.search

import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.core.contextmenu.AmContextMenuState
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.ui.common.SongActions
import com.amplayer.navidrome.ui.common.rateSongCallbackFor
import com.amplayer.navidrome.ui.playlists.PlaylistActions
import com.amplayer.navidrome.ui.showSongMenu

/**
 * Shared song/episode context menu launcher for plugin search rows and catalog search rows.
 */
internal fun openSearchSongContextMenu(
    contextMenu: AmContextMenuState?,
    song: Song,
    anchorY: Float,
    anchorBounds: Rect,
    songActions: SongActions,
    playlistActions: PlaylistActions,
    onPlayNextSong: (Song) -> Unit,
    onPlayLaterSong: (Song) -> Unit,
    onDismissKeyboard: () -> Unit,
    includeGoToPodcast: Boolean = true,
) {
    contextMenu?.showSongMenu(
        song = song,
        anchorYFraction = anchorY,
        anchorBoundsInRoot = anchorBounds,
        onPlayNext = onPlayNextSong,
        onPlayLater = onPlayLaterSong,
        showQueueActions = true,
        onToggleStar = songActions::toggleStar,
        onAddToPlaylist = { target ->
            onDismissKeyboard()
            playlistActions.add(listOf(target))
        },
        onGoToAlbum = songActions::goToAlbum,
        onGoToPodcast = if (includeGoToPodcast) songActions::goToPodcast else null,
        onGoToArtists = songActions::goToArtists,
        onShowMediaInfo = songActions::showMediaInfo,
        onRateSong = songActions.rateSongCallbackFor(song),
    )
}
