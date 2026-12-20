package com.amplayer.navidrome.core.database.repository

import androidx.room.withTransaction
import com.amplayer.navidrome.core.database.AmPlayerDatabase
import com.amplayer.navidrome.core.database.PlaylistAddResult
import com.amplayer.navidrome.core.database.dao.PlaylistDao
import com.amplayer.navidrome.core.database.dao.SongDao
import com.amplayer.navidrome.core.database.mapper.toArtistCrossRefs
import com.amplayer.navidrome.core.database.mapper.toDomain
import com.amplayer.navidrome.core.database.mapper.toEntity
import com.amplayer.navidrome.core.database.mapper.toGenreCrossRefs
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.PlaylistWithSongs
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

internal class RoomPlaylistStore(private val database: AmPlayerDatabase) {
    private val playlistDao = database.playlistDao()
    private val songDao = database.songDao()
    private val details = PlaylistDetailsStore(
        playlistDao = playlistDao,
        loadPlaylistSongs = { serverId, playlistId ->
            songDao.getSongsByPlaylist(serverId.value, playlistId).map { it.toDomain() }
        },
        loadSongsByIds = { serverId, ids -> songDao.getSongsByIds(serverId.value, ids).map { it.toDomain() } },
        persistSongs = songDao::persistSongs,
    )

    fun observeDetail(serverId: ServerId, playlistId: String): Flow<PlaylistWithSongs?> =
        database.invalidationTracker.createFlow(
            "playlists", "playlist_song_cross_ref", "songs", "song_artist_cross_ref", "song_genre_cross_ref",
        ).map { getDetail(serverId, playlistId) }.distinctUntilChanged()

    suspend fun getDetail(serverId: ServerId, playlistId: String): PlaylistWithSongs? =
        database.withTransaction { details.readDetail(serverId, playlistId) }

    suspend fun replaceRemoteList(serverId: ServerId, playlists: List<Playlist>) = database.withTransaction {
        playlistDao.replaceRemotePlaylistList(serverId, playlists)
    }

    suspend fun replaceRemoteDetail(detail: PlaylistWithSongs) = database.withTransaction {
        replaceRemoteDetailInTx(detail)
    }

    internal suspend fun replaceRemoteDetailInTx(detail: PlaylistWithSongs) {
        songDao.persistSongs(detail.playlist.serverId, detail.songs, preserveExistingMetadata = true)
        details.replaceDetail(detail)
    }

    suspend fun createDevice(serverId: ServerId, name: String, songs: List<Song>): PlaylistWithSongs =
        database.withTransaction { details.createDevice(serverId, name, songs) }

    suspend fun addToDevice(serverId: ServerId, playlistId: String, songs: List<Song>): PlaylistAddResult =
        database.withTransaction { details.addToDevice(serverId, playlistId, songs) }

    suspend fun removeFromDevice(
        serverId: ServerId,
        playlistId: String,
        songId: String,
        songIndex: Int,
    ): Boolean = database.withTransaction { details.removeFromDevice(serverId, playlistId, songId, songIndex) }

    suspend fun removeSongsFromDevice(
        serverId: ServerId,
        playlistId: String,
        songIds: List<String>,
    ): Int = database.withTransaction { details.removeSongsFromDevice(serverId, playlistId, songIds) }

    suspend fun getPlaylistIdsContainingAllSongs(
        serverId: ServerId,
        songIds: List<String>,
    ): Set<String> {
        val uniqueIds = songIds.asSequence()
            .map(::canonicalPlaylistSongId)
            .filter { it.isNotEmpty() }
            .distinct()
            .toList()
        if (uniqueIds.isEmpty()) return emptySet()
        val matchedByPlaylist = HashMap<String, MutableSet<String>>()
        uniqueIds.chunked(SQLITE_SAFE_IN_CLAUSE_LIMIT).forEach { chunk ->
            playlistDao.getPlaylistSongMembership(serverId.value, chunk).forEach { row ->
                matchedByPlaylist.getOrPut(row.playlistId) { HashSet() }
                    .add(canonicalPlaylistSongId(row.songId))
            }
        }
        return matchedByPlaylist.entries
            .asSequence()
            .filter { (_, found) -> found.size >= uniqueIds.size }
            .map { it.key }
            .toSet()
    }

    suspend fun getCachedPlaylistSongCounts(
        serverId: ServerId,
        playlistIds: List<String>,
    ): Map<String, Int> {
        val uniqueIds = playlistIds.filter { it.isNotBlank() }.distinct()
        if (uniqueIds.isEmpty()) return emptyMap()
        val counts = HashMap<String, Int>(uniqueIds.size)
        uniqueIds.chunked(SQLITE_SAFE_IN_CLAUSE_LIMIT).forEach { chunk ->
            playlistDao.getCachedSongCountsByPlaylistIds(serverId.value, chunk).forEach { row ->
                counts[row.playlistId] = row.cachedCount
            }
        }
        return counts
    }
}


/** Call within a Room transaction so list observers see the new snapshot atomically. */
internal suspend fun PlaylistDao.replaceRemotePlaylistList(serverId: ServerId, playlists: List<Playlist>) {
    val existingIds = getRemoteIds(serverId.value)
    val retainedIds = playlists.mapTo(HashSet()) { it.id }
    if (playlists.isNotEmpty()) upsertPlaylists(playlists.map { it.toEntity() })
    existingIds.filterNot { it in retainedIds }.chunked(SQLITE_SAFE_IN_CLAUSE_LIMIT).forEach { ids ->
        deleteRemoteByIds(serverId.value, ids)
    }
}

internal suspend fun SongDao.persistSongs(
    serverId: ServerId,
    songs: List<Song>,
    preserveExistingMetadata: Boolean = false,
) {
    if (songs.isEmpty()) return
    upsertSongsWithRefs(
        serverId = serverId.value,
        songs = songs.map { it.toEntity() },
        artistRefs = songs.flatMap { it.toArtistCrossRefs() },
        genreRefs = songs.flatMap { it.toGenreCrossRefs() },
        preserveExistingMetadata = preserveExistingMetadata,
    )
}
