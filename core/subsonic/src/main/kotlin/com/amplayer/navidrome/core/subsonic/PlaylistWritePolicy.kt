package com.amplayer.navidrome.core.subsonic

import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerConfig

enum class PlaylistWriteRestriction {
    SMART,
    READ_ONLY,
    NOT_OWNER,
}

/** The server's actual write response remains authoritative if metadata is incomplete or stale. */
fun Playlist.writeRestriction(username: String): PlaylistWriteRestriction? = when {
    isSmart -> PlaylistWriteRestriction.SMART
    isReadOnly -> PlaylistWriteRestriction.READ_ONLY
    owner.isNullOrBlank() || owner != username -> PlaylistWriteRestriction.NOT_OWNER
    else -> null
}

/** Navidrome creates private playlists by default. Subsonic does not specify that default. */
val ServerConfig.supportsPrivatePlaylistCreation: Boolean
    get() = !isLocalFolder && !id.isLocalFolderId && capabilities.serverType.equals("navidrome", ignoreCase = true)

/** Subsonic authorization failure or HTTP forbidden from a playlist operation. */
fun Throwable.isPlaylistPermissionDenied(): Boolean = this is SubsonicApiException && isAuthorizationError
