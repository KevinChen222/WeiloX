package com.amplayer.navidrome.core.database.repository

import com.amplayer.navidrome.core.database.OnlinePlaylistSyncException
import com.amplayer.navidrome.core.database.PlaylistAddResult
import com.amplayer.navidrome.core.database.isDevicePlaylistId
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.PlaylistWithSongs
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

internal data class PlaylistAppendSnapshot(
    val current: PlaylistWithSongs,
    val addedSongIds: List<String>,
)

internal class OnlinePlaylistSync(
    private val loadPlaylists: suspend (ServerId) -> List<Playlist>,
    private val loadPlaylist: suspend (ServerId, String) -> PlaylistWithSongs,
    private val createPlaylist: suspend (ServerId, String, List<String>) -> PlaylistWithSongs,
    private val appendMissingSongs: suspend (ServerId, String, List<String>) -> PlaylistAppendSnapshot,
    private val removePlaylistSongIndex: suspend (ServerId, String, Int) -> Unit = { _, _, _ ->
        throw UnsupportedOperationException("Online playlist song removal unavailable")
    },
    private val removePlaylistSongIndexes: suspend (ServerId, String, List<Int>) -> Unit = { serverId, playlistId, indexes ->
        indexes.sortedDescending().forEach { index ->
            removePlaylistSongIndex(serverId, playlistId, index)
        }
    },
    private val replaceList: suspend (ServerId, List<Playlist>) -> Unit,
    private val replaceDetail: suspend (PlaylistWithSongs) -> Unit,
    private val currentGeneration: () -> Long = { 0L },
    private val currentCatalogGeneration: (ServerId) -> Long = { 0L },
    private val commitListWithGeneration: (suspend (ServerId, List<Playlist>, Long, Long) -> Unit)? = null,
    private val commitDetailWithGeneration: (suspend (PlaylistWithSongs, Long, Long) -> Unit)? = null,
    private val canSyncRemote: (ServerId) -> Boolean = { !it.isLocalFolderId },
) {
    private val serverLocks = ConcurrentHashMap<ServerId, Mutex>()

    // Serialize the read, deduplication and write together, including their Room commits.
    suspend fun <T> withServerLock(serverId: ServerId, block: suspend () -> T): T =
        serverLocks.computeIfAbsent(serverId) { Mutex() }.withLock { block() }

    suspend fun refreshList(serverId: ServerId) = withServerLock(serverId) {
        val startGen = currentGeneration()
        val startCatalogGen = currentCatalogGeneration(serverId)
        val playlists = loadPlaylists(serverId)
        check(playlists.all { it.serverId == serverId }) { "Playlist list belongs to a different server" }
        val remote = playlists.filterNot { it.id.isDevicePlaylistId() }
        commitListWithGeneration?.invoke(serverId, remote, startGen, startCatalogGen) ?: replaceList(serverId, remote)
    }

    suspend fun refreshDetail(serverId: ServerId, playlistId: String): PlaylistWithSongs =
        withServerLock(serverId) {
            val startGen = currentGeneration()
            val startCatalogGen = currentCatalogGeneration(serverId)
            readDetail(serverId, playlistId).also { detail ->
                commitDetailWithGeneration?.invoke(detail, startGen, startCatalogGen) ?: replaceDetail(detail)
            }
        }

    suspend fun create(serverId: ServerId, name: String, songs: List<Song>): PlaylistWithSongs {
        require(canSyncRemote(serverId)) { "Expected an online server" }
        val normalizedName = name.trim()
        require(normalizedName.isNotEmpty()) { "Playlist name must not be blank" }
        val songIds = validatedPlaylistSongs(serverId, songs).map { it.id }
        return withServerLock(serverId) {
            val created = createPlaylist(serverId, normalizedName, songIds)
            val playlistId = created.playlist.id
            syncAfterWrite(playlistId) {
                validateDetail(serverId, playlistId, created)
                // Some servers return only the new playlist's metadata on creation.
                val detail = if (created.songs.size < created.playlist.songCount || !created.containsSongs(songIds)) {
                    readDetail(serverId, playlistId)
                } else {
                    created
                }
                check(detail.containsSongs(songIds)) { "Created playlist is missing requested songs" }
                replaceDetail(detail)
                detail
            }
        }
    }

    suspend fun add(serverId: ServerId, playlistId: String, songs: List<Song>): PlaylistAddResult {
        require(canSyncRemote(serverId)) { "Expected an online server" }
        val requested = validatedPlaylistSongs(serverId, songs)
        return withServerLock(serverId) {
            requireOnlinePlaylistId(playlistId)
            val (current, toAdd) = appendMissingSongs(serverId, playlistId, requested.map { it.id })
            if (toAdd.isEmpty()) {
                validateDetail(serverId, playlistId, current)
                replaceDetail(current)
            } else {
                syncAfterWrite(playlistId) {
                    val detail = readDetail(serverId, playlistId)
                    check(detail.containsSongs(toAdd)) { "Updated playlist is missing newly added songs" }
                    replaceDetail(detail)
                }
            }
            PlaylistAddResult(addedCount = toAdd.size, skippedCount = songs.size - toAdd.size)
        }
    }

    suspend fun remove(
        serverId: ServerId,
        playlistId: String,
        songId: String,
        songIndex: Int,
    ): Boolean {
        require(canSyncRemote(serverId)) { "Expected an online server" }
        require(songId.isNotBlank()) { "songId must not be blank" }
        return withServerLock(serverId) {
            requireOnlinePlaylistId(playlistId)
            val current = readDetail(serverId, playlistId)
            val resolvedIndex = resolvePlaylistRemovalIndex(current.songs, songId, songIndex)
            if (resolvedIndex < 0) {
                replaceDetail(current)
                return@withServerLock false
            }
            removePlaylistSongIndex(serverId, playlistId, resolvedIndex)
            syncAfterWrite(playlistId) {
                val detail = readDetail(serverId, playlistId)
                replaceDetail(detail)
            }
            true
        }
    }

    suspend fun removeSongs(
        serverId: ServerId,
        playlistId: String,
        songIds: List<String>,
    ): Int {
        require(canSyncRemote(serverId)) { "Expected an online server" }
        val targetKeys = songIds.asSequence()
            .map(::canonicalPlaylistSongId)
            .filter { it.isNotEmpty() }
            .toSet()
        if (targetKeys.isEmpty()) return 0
        return withServerLock(serverId) {
            requireOnlinePlaylistId(playlistId)
            val current = readDetail(serverId, playlistId)
            val matchingIndexes = current.songs.mapIndexedNotNull { index, song ->
                index.takeIf { canonicalPlaylistSongId(song.id) in targetKeys }
            }.sortedDescending()
            if (matchingIndexes.isEmpty()) {
                replaceDetail(current)
                return@withServerLock 0
            }
            removePlaylistSongIndexes(serverId, playlistId, matchingIndexes)
            syncAfterWrite(playlistId) {
                val detail = readDetail(serverId, playlistId)
                replaceDetail(detail)
            }
            matchingIndexes.size
        }
    }

    private suspend fun readDetail(serverId: ServerId, playlistId: String): PlaylistWithSongs {
        requireOnlinePlaylistId(playlistId)
        val raw = loadPlaylist(serverId, playlistId)
        return normalizeAndValidateDetail(serverId, playlistId, raw)
    }

    private fun validateDetail(serverId: ServerId, playlistId: String, detail: PlaylistWithSongs) {
        normalizeAndValidateDetail(serverId, playlistId, detail)
    }

    private fun normalizeAndValidateDetail(
        serverId: ServerId,
        playlistId: String,
        detail: PlaylistWithSongs,
    ): PlaylistWithSongs {
        requireOnlinePlaylistId(playlistId)
        val normalizedId = detail.playlist.id.trim()
        check(
            (normalizedId == playlistId.trim() || normalizedId.equals(playlistId.trim(), ignoreCase = true)) &&
                detail.playlist.serverId == serverId &&
                detail.songs.all { it.serverId == serverId },
        ) { "Playlist detail does not match the requested server and ID" }
        return if (detail.playlist.id == playlistId) {
            detail
        } else {
            detail.copy(playlist = detail.playlist.copy(id = playlistId))
        }
    }

    private inline fun <T> syncAfterWrite(playlistId: String, block: () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw OnlinePlaylistSyncException(playlistId, e)
    }
}

private fun requireOnlinePlaylistId(playlistId: String) {
    require(playlistId.isNotBlank() && !playlistId.isDevicePlaylistId()) { "Expected an online playlist ID" }
}

private fun PlaylistWithSongs.containsSongs(ids: List<String>): Boolean =
    ids.isEmpty() || songs.mapTo(HashSet()) { it.id }.containsAll(ids)

internal fun canonicalPlaylistSongId(songId: String): String = songId.trim()

internal fun validatedPlaylistSongs(serverId: ServerId, songs: List<Song>): List<Song> {
    require(songs.all { it.serverId == serverId }) { "All songs must belong to the playlist's server" }
    return songs.distinctBy { canonicalPlaylistSongId(it.id) }
}

internal fun missingPlaylistSongs(requested: List<Song>, existing: List<Song>): List<Song> {
    val existingIds = existing.mapTo(HashSet(existing.size)) { canonicalPlaylistSongId(it.id) }
    return requested.filter { existingIds.add(canonicalPlaylistSongId(it.id)) }
}

internal fun resolvePlaylistRemovalIndex(
    songs: List<Song>,
    songId: String,
    preferredIndex: Int,
): Int {
    val canonicalTarget = canonicalPlaylistSongId(songId)
    return if (preferredIndex in songs.indices && canonicalPlaylistSongId(songs[preferredIndex].id) == canonicalTarget) {
        preferredIndex
    } else {
        songs.indexOfFirst { canonicalPlaylistSongId(it.id) == canonicalTarget }
    }
}
