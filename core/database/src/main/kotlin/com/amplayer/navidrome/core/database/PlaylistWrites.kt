package com.amplayer.navidrome.core.database

import com.amplayer.navidrome.core.model.Playlist

internal const val DEVICE_PLAYLIST_PREFIX = "device-playlist:"
internal const val SCANNED_PLAYLIST_PREFIX = "local-m3u:"

internal fun String.isDevicePlaylistId(): Boolean = startsWith(DEVICE_PLAYLIST_PREFIX)

/** True for a playlist whose entries are stored only in this app's Room database. */
val Playlist.isDevicePlaylist: Boolean
    get() = id.isDevicePlaylistId()

data class PlaylistAddResult(val addedCount: Int, val skippedCount: Int)

/** The server acknowledged a write, but its resulting state could not be synchronized to Room. */
class OnlinePlaylistSyncException(val playlistId: String, cause: Throwable) :
    IllegalStateException("Playlist was written on the server but could not be synchronized", cause)
