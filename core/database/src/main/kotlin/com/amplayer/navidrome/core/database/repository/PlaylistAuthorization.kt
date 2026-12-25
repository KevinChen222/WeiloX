package com.amplayer.navidrome.core.database.repository

import com.amplayer.navidrome.core.database.isDevicePlaylistId
import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest

internal class PlaylistAuthorization(
    private val servers: Flow<List<ServerConfig>>,
    private val canWriteRemote: (ServerId) -> Boolean = { !it.isLocalFolderId },
    private val getPlaylistUsername: suspend (ServerId) -> String?,
) {
    fun observeWritablePlaylists(serverId: ServerId, playlists: Flow<List<Playlist>>): Flow<List<Playlist>> =
        combine(playlists, observeUsername(serverId)) { rows, username ->
            filterWritablePlaylists(rows, serverId, username, allowRemote = canWriteRemote(serverId))
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun observeUsername(serverId: ServerId): Flow<String?> = observeServer(serverId)
        .transformLatest { server ->
            if (server?.authMode == AuthMode.OPEN_SUBSONIC_API_KEY) emit(null)
            emit(resolveUsername(server))
        }
        .buffer(0)
        .distinctUntilChanged()

    suspend fun currentUsername(serverId: ServerId): String? {
        val configs = observeServer(serverId)
        val server = configs.first()
        val username = resolveUsername(server) ?: return null
        if (server?.authMode == AuthMode.OPEN_SUBSONIC_API_KEY && configs.first() != server) return null
        return username
    }

    private fun observeServer(serverId: ServerId): Flow<ServerConfig?> {
        if (!canWriteRemote(serverId)) return flowOf(null)
        return servers.map { configs -> configs.firstOrNull { it.id == serverId && !it.isLocalFolder } }
            .distinctUntilChanged()
            .catch { error ->
                if (error !is Exception || error is CancellationException) throw error
                emit(null)
            }
    }

    private suspend fun resolveUsername(server: ServerConfig?): String? = when (server?.authMode) {
        AuthMode.SUBSONIC_TOKEN_SALT -> server.username
        AuthMode.OPEN_SUBSONIC_API_KEY -> try {
            getPlaylistUsername(server.id)?.takeIf { it.isNotBlank() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        null -> null
    }
}

internal fun Playlist.isWritableBy(
    serverId: ServerId,
    username: String?,
    allowRemote: Boolean = !serverId.isLocalFolderId,
): Boolean =
    this.serverId == serverId && allowRemote && !id.isDevicePlaylistId() &&
        !username.isNullOrBlank() && owner == username && !isSmart && !isReadOnly

internal fun filterWritablePlaylists(
    playlists: List<Playlist>,
    serverId: ServerId,
    username: String?,
    allowRemote: Boolean = !serverId.isLocalFolderId,
): List<Playlist> =
    playlists.filter {
        it.serverId == serverId && (it.id.isDevicePlaylistId() || it.isWritableBy(serverId, username, allowRemote))
    }
