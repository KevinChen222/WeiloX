package com.amplayer.navidrome.core.database

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.PlaylistWithSongs

/** A manifest root identity is independent of the current access URI. */
data class LocalCatalogRoot(
    val id: String,
    val uri: String,
    val enabled: Boolean,
    val displayName: String = "",
)

data class LocalRootSnapshotStatus(
    val rootId: String,
    val songCount: Int,
    val pendingReconnect: Boolean,
    val lastScannedAtEpochMs: Long?,
    val configHash: String = "",
    val revisionHash: String = "",
)

data class LocalCatalogCounts(val songs: Int, val albums: Int, val artists: Int)

data class LocalRootPlaylist(
    val catalog: PlaylistWithSongs,
    val legacyId: String,
    val members: List<LocalPlaylistMember> = emptyList(),
)

/** Absolute references can link to already-indexed tracks in another watched root. */
sealed interface LocalPlaylistMember {
    data class Indexed(val scanId: String) : LocalPlaylistMember
    data class Absolute(val source: String) : LocalPlaylistMember
}

/** Supplied only after a complete enumeration and build. */
data class LocalRootCatalog(
    val songs: List<Song>,
    val albums: List<Album>,
    val playlists: List<LocalRootPlaylist>,
    val configHash: String = "",
    val revisionHash: String = "",
)
