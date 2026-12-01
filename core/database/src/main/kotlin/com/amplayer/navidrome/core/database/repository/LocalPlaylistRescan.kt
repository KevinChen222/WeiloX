package com.amplayer.navidrome.core.database.repository

import androidx.sqlite.db.SimpleSQLiteQuery
import com.amplayer.navidrome.core.database.AmPlayerDatabase
import com.amplayer.navidrome.core.database.DEVICE_PLAYLIST_PREFIX
import com.amplayer.navidrome.core.database.dao.PlaylistDao
import com.amplayer.navidrome.core.database.entity.PlaylistEntity
import com.amplayer.navidrome.core.database.entity.PlaylistSongCrossRef
import com.amplayer.navidrome.core.model.Song

/** Read inside the catalog replacement transaction, before deleting any songs. */
internal fun AmPlayerDatabase.snapshotLocalDevicePlaylistTracks(serverId: String): Map<String, List<String>> =
    readLocalDevicePlaylistSnapshot(serverId) { sql, args, record ->
        query(SimpleSQLiteQuery(sql, args.toTypedArray())).use { cursor ->
            while (cursor.moveToNext()) {
                val songId = if (cursor.isNull(1)) null else cursor.getString(1)
                record(cursor.getString(0), songId)
            }
        }
    }

internal fun readLocalDevicePlaylistSnapshot(
    serverId: String,
    readRows: (sql: String, args: List<String>, record: (String, String?) -> Unit) -> Unit,
): Map<String, List<String>> {
    val tracksByPlaylist = linkedMapOf<String, MutableList<String>>()
    readRows(LOCAL_DEVICE_PLAYLIST_TRACKS, listOf(serverId, "$DEVICE_PLAYLIST_PREFIX*")) { playlistId, songId ->
        val tracks = tracksByPlaylist.getOrPut(playlistId) { mutableListOf() }
        if (songId != null) tracks.add(songId)
    }
    return tracksByPlaylist
}

// LEFT JOIN also includes empty playlists and rows left with stale counts by earlier scans.
private const val LOCAL_DEVICE_PLAYLIST_TRACKS = """
    SELECT playlist.id, ref.songId
    FROM playlists AS playlist
    LEFT JOIN playlist_song_cross_ref AS ref
        ON ref.serverId = playlist.serverId AND ref.playlistId = playlist.id
    WHERE playlist.serverId = ? AND playlist.id GLOB ?
    ORDER BY playlist.id, ref.position
"""

/** Restore only references to the refreshed catalog, with no user-edit timestamp changes. */
internal suspend fun PlaylistDao.restoreLocalDevicePlaylistTracks(
    serverId: String,
    snapshot: Map<String, List<String>>,
    scannedSongs: List<Song>,
) {
    if (snapshot.isEmpty()) return
    val songsById = scannedSongs.associateBy { it.id }
    for ((playlistId, songIds) in snapshot) {
        val playlist = checkNotNull(getPlaylist(serverId, playlistId))
        val (summary, refs) = rebuildLocalDevicePlaylist(playlist, songIds, songsById)
        if (summary != playlist) upsertPlaylist(summary)
        if (refs.isNotEmpty()) upsertPlaylistSongs(refs)
    }
}

internal data class LocalDevicePlaylistRebuild(
    val summary: PlaylistEntity,
    val refs: List<PlaylistSongCrossRef>,
)

internal fun rebuildLocalDevicePlaylist(
    playlist: PlaylistEntity,
    orderedSongIds: List<String>,
    songsById: Map<String, Song>,
): LocalDevicePlaylistRebuild {
    val tracks = orderedSongIds.distinct().mapNotNull(songsById::get)
    val summary = playlist.copy(
        songCount = tracks.size,
        // Match the seconds-per-track calculation used by RoomPlaylistStore writes.
        durationSec = tracks.sumOf { it.durationMs / 1_000L }.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
        coverArtId = tracks.firstNotNullOfOrNull { it.coverArtId },
    )
    val refs = tracks.mapIndexed { position, song ->
        PlaylistSongCrossRef(playlist.serverId, playlist.id, song.id, position)
    }
    return LocalDevicePlaylistRebuild(summary, refs)
}
