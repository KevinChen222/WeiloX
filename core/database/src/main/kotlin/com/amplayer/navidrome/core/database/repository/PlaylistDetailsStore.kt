package com.amplayer.navidrome.core.database.repository

import com.amplayer.navidrome.core.database.DEVICE_PLAYLIST_PREFIX
import com.amplayer.navidrome.core.database.PlaylistAddResult
import com.amplayer.navidrome.core.database.dao.PlaylistDao
import com.amplayer.navidrome.core.database.entity.PlaylistSongCrossRef
import com.amplayer.navidrome.core.database.isDevicePlaylistId
import com.amplayer.navidrome.core.database.mapper.toDomain
import com.amplayer.navidrome.core.database.mapper.toEntity
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.PlaylistWithSongs
import java.util.UUID
import kotlinx.collections.immutable.toImmutableList

private const val SONG_LOOKUP_BATCH_SIZE = 500

/** Playlist detail operations. The caller provides the transaction around each operation. */
internal class PlaylistDetailsStore(
    private val playlistDao: PlaylistDao,
    private val loadPlaylistSongs: suspend (ServerId, String) -> List<Song>,
    private val loadSongsByIds: suspend (ServerId, List<String>) -> List<Song>,
    private val persistSongs: suspend (ServerId, List<Song>) -> Unit,
) {
    suspend fun createDevice(serverId: ServerId, name: String, songs: List<Song>): PlaylistWithSongs {
        val normalizedName = name.trim()
        require(normalizedName.isNotEmpty()) { "Playlist name must not be blank" }
        val requested = validatedPlaylistSongs(serverId, songs)
        val now = System.currentTimeMillis()
        val playlist = Playlist(
            id = DEVICE_PLAYLIST_PREFIX + UUID.randomUUID(),
            serverId = serverId,
            name = normalizedName,
            createdAtEpochMs = now,
            changedAtEpochMs = now,
        )
        val tracks = useCachedSongs(serverId, requested)
        return PlaylistWithSongs(playlist.withTracks(tracks, now), tracks.toImmutableList()).also {
            replaceDetail(it)
        }
    }

    suspend fun addToDevice(serverId: ServerId, playlistId: String, songs: List<Song>): PlaylistAddResult {
        require(playlistId.isDevicePlaylistId()) { "Expected a device playlist ID" }
        val requested = validatedPlaylistSongs(serverId, songs)
        val current = readDetail(serverId, playlistId)
            ?: throw NoSuchElementException("Device playlist not found: $playlistId")
        val toAdd = missingPlaylistSongs(requested, current.songs)
        if (toAdd.isNotEmpty()) {
            val additions = useCachedSongs(serverId, toAdd)
            val now = System.currentTimeMillis()
            val tracks = (current.songs + additions).toImmutableList()
            replaceDetail(PlaylistWithSongs(current.playlist.withTracks(tracks, now), tracks))
        }
        return PlaylistAddResult(addedCount = toAdd.size, skippedCount = songs.size - toAdd.size)
    }

    suspend fun removeFromDevice(
        serverId: ServerId,
        playlistId: String,
        songId: String,
        songIndex: Int,
    ): Boolean {
        require(playlistId.isDevicePlaylistId()) { "Expected a device playlist ID" }
        require(songId.isNotBlank()) { "songId must not be blank" }
        val current = readDetail(serverId, playlistId)
            ?: throw NoSuchElementException("Device playlist not found: $playlistId")
        val resolvedIndex = resolvePlaylistRemovalIndex(current.songs, songId, songIndex)
        if (resolvedIndex < 0) return false
        val remaining = current.songs.toMutableList().apply { removeAt(resolvedIndex) }.toImmutableList()
        val now = System.currentTimeMillis()
        replaceDetail(PlaylistWithSongs(current.playlist.withTracks(remaining, now), remaining))
        return true
    }

    suspend fun removeSongsFromDevice(
        serverId: ServerId,
        playlistId: String,
        songIds: List<String>,
    ): Int {
        require(playlistId.isDevicePlaylistId()) { "Expected a device playlist ID" }
        val targetKeys = songIds.asSequence()
            .map(::canonicalPlaylistSongId)
            .filter { it.isNotEmpty() }
            .toSet()
        if (targetKeys.isEmpty()) return 0
        val current = readDetail(serverId, playlistId)
            ?: throw NoSuchElementException("Device playlist not found: $playlistId")
        val remaining = current.songs.filterNot { canonicalPlaylistSongId(it.id) in targetKeys }.toImmutableList()
        val removedCount = current.songs.size - remaining.size
        if (removedCount <= 0) return 0
        val now = System.currentTimeMillis()
        replaceDetail(PlaylistWithSongs(current.playlist.withTracks(remaining, now), remaining))
        return removedCount
    }

    suspend fun readDetail(serverId: ServerId, playlistId: String): PlaylistWithSongs? {
        val playlist = playlistDao.getPlaylist(serverId.value, playlistId)?.toDomain() ?: return null
        return PlaylistWithSongs(playlist, loadPlaylistSongs(serverId, playlistId).toImmutableList())
    }

    suspend fun replaceDetail(detail: PlaylistWithSongs) {
        val playlist = detail.playlist
        playlistDao.upsertPlaylist(playlist.toEntity())
        playlistDao.clearPlaylistSongs(playlist.serverId.value, playlist.id)
        if (detail.songs.isNotEmpty()) {
            playlistDao.upsertPlaylistSongs(detail.songs.mapIndexed { index, song ->
                PlaylistSongCrossRef(playlist.serverId.value, playlist.id, song.id, index)
            })
        }
    }

    private suspend fun useCachedSongs(serverId: ServerId, songs: List<Song>): List<Song> {
        // Playlist writes must not overwrite newer metadata such as the favorite flag in Room.
        val cached = songs.map { it.id }.chunked(SONG_LOOKUP_BATCH_SIZE).flatMap { ids ->
            loadSongsByIds(serverId, ids)
        }.associateBy { it.id }
        persistSongs(serverId, songs.filterNot { it.id in cached })
        return songs.map { cached[it.id] ?: it }
    }
}

private fun Playlist.withTracks(songs: List<Song>, changedAt: Long): Playlist = copy(
    songCount = songs.size,
    durationSec = (songs.sumOf { it.durationMs / 1_000L }).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
    coverArtId = songs.firstNotNullOfOrNull { it.coverArtId },
    changedAtEpochMs = changedAt,
)
