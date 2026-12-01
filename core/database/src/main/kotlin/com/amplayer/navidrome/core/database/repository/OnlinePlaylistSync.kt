package com.amplayer.navidrome.core.database.repository

import com.amplayer.navidrome.core.database.OnlinePlaylistSyncException
import com.amplayer.navidrome.core.database.PlaylistAddResult
import com.amplayer.navidrome.core.database.isDevicePlaylistId
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.subsonic.SubsonicApiException
import com.amplayer.navidrome.core.subsonic.model.PlaylistWithSongs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

internal class OnlinePlaylistSync(
    private val loadPlaylists: suspend (ServerId) -> List<Playlist>,
    private val loadPlaylist: suspend (ServerId, String) -> PlaylistWithSongs,
    private val createPlaylist: suspend (ServerId, String, List<String>) -> PlaylistWithSongs,
    private val appendSongs: suspend (ServerId, String, List<String>) -> Unit,
    private val resolveUsername: suspend (ServerId) -> String?,
    private val replaceList: suspend (ServerId, List<Playlist>) -> Unit,
    private val replaceDetail: suspend (PlaylistWithSongs) -> Unit,
) {
    private val serverLocks = ConcurrentHashMap<ServerId, Mutex>()

    // Serialize the read, deduplication and write together, including their Room commits.
    suspend fun <T> withServerLock(serverId: ServerId, block: suspend () -> T): T =
        serverLocks.computeIfAbsent(serverId) { Mutex() }.withLock { block() }

    suspend fun refreshList(serverId: ServerId) = withServerLock(serverId) {
        val playlists = loadPlaylists(serverId)
        check(playlists.all { it.serverId == serverId }) { "Playlist list belongs to a different server" }
        replaceList(serverId, playlists.filterNot { it.id.isDevicePlaylistId() })
    }

    suspend fun refreshDetail(serverId: ServerId, playlistId: String): PlaylistWithSongs =
        withServerLock(serverId) { readDetail(serverId, playlistId).also { replaceDetail(it) } }

    suspend fun create(serverId: ServerId, name: String, songs: List<Song>): PlaylistWithSongs {
        require(!serverId.isLocalFolderId) { "Expected an online server" }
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
        require(!serverId.isLocalFolderId) { "Expected an online server" }
        val requested = validatedPlaylistSongs(serverId, songs)
        return withServerLock(serverId) {
            requireOnlinePlaylistId(playlistId)
            val username = resolveUsername(serverId) ?: throw playlistPermissionDenied()
            val current = readDetail(serverId, playlistId)
            if (!current.playlist.isWritableBy(serverId, username)) throw playlistPermissionDenied()

            val toAdd = missingPlaylistSongs(requested, current.songs).map { it.id }
            if (toAdd.isEmpty()) {
                replaceDetail(current)
            } else {
                appendSongs(serverId, playlistId, toAdd)
                syncAfterWrite(playlistId) {
                    val detail = readDetail(serverId, playlistId)
                    check(detail.containsSongs(toAdd)) { "Updated playlist is missing newly added songs" }
                    replaceDetail(detail)
                }
            }
            PlaylistAddResult(addedCount = toAdd.size, skippedCount = songs.size - toAdd.size)
        }
    }

    private suspend fun readDetail(serverId: ServerId, playlistId: String): PlaylistWithSongs {
        requireOnlinePlaylistId(playlistId)
        return loadPlaylist(serverId, playlistId).also { validateDetail(serverId, playlistId, it) }
    }

    private fun validateDetail(serverId: ServerId, playlistId: String, detail: PlaylistWithSongs) {
        requireOnlinePlaylistId(playlistId)
        check(detail.playlist.id == playlistId && detail.playlist.serverId == serverId &&
            detail.songs.all { it.serverId == serverId }
        ) { "Playlist detail does not match the requested server and ID" }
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

private fun playlistPermissionDenied(): SubsonicApiException =
    SubsonicApiException(SubsonicApiException.ERROR_NOT_AUTHORIZED, "Playlist is not writable by this account")

internal fun validatedPlaylistSongs(serverId: ServerId, songs: List<Song>): List<Song> {
    require(songs.all { it.serverId == serverId }) { "All songs must belong to the playlist's server" }
    return songs.distinctBy { it.id }
}

internal fun missingPlaylistSongs(requested: List<Song>, existing: List<Song>): List<Song> {
    val existingIds = existing.mapTo(HashSet()) { it.id }
    return requested.filter { existingIds.add(it.id) }
}
