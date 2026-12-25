package com.amplayer.navidrome.automation.agent

import com.amplayer.navidrome.core.automation.agent.AgentBackendFailureKind
import com.amplayer.navidrome.core.automation.agent.AgentCreatePlaylistOutcome
import com.amplayer.navidrome.core.automation.agent.AgentModifyTracksOutcome
import com.amplayer.navidrome.core.automation.agent.AgentPlaylistMutationStatus
import com.amplayer.navidrome.core.automation.agent.AgentPlaylistSummary
import com.amplayer.navidrome.core.automation.agent.AgentPlaylistTracksPage
import com.amplayer.navidrome.core.automation.agent.AgentPlaylistsPage
import com.amplayer.navidrome.core.automation.agent.AgentResolvedTrack
import com.amplayer.navidrome.core.automation.agent.AgentSearchPage
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import kotlinx.coroutines.flow.first

internal const val LOCAL_SOURCE_KIND: String = "local_folder"
internal const val LOCAL_ACCOUNT_REF: String = "local"

/**
 * Pure local-folder catalog search and device playlist CRUD helpers for [AppAgentPlaylistBackend],
 * allowing 0-plugin Local-First automation without any remote or plugin dependency.
 */
internal object AppAgentLocalPlaylistSupport {

    suspend fun searchCatalog(
        libraryRepository: LibraryRepository?,
        serverId: ServerId,
        accountRef: String,
        query: String,
        page: Int,
        limit: Int,
        onCacheSong: (Song) -> Unit,
    ): AgentSearchPage {
        val repo = libraryRepository ?: return AgentSearchPage(
            page = page,
            limit = limit,
            failureKind = AgentBackendFailureKind.CAPABILITY_UNSUPPORTED,
            message = "Local library repository unavailable",
        )
        return runSuspendCatching {
            val allSongs = repo.observeAllSongs(serverId).first()
            val needle = query.trim()
            val matched = if (needle.isEmpty()) {
                allSongs
            } else {
                allSongs.filter { song ->
                    song.title.contains(needle, ignoreCase = true) ||
                        song.displayArtist.contains(needle, ignoreCase = true) ||
                        song.albumTitle?.contains(needle, ignoreCase = true) == true
                }
            }
            val safePage = page.coerceAtLeast(1)
            val safeLimit = limit.coerceAtLeast(1)
            val offset = (safePage - 1) * safeLimit
            val slice = if (offset >= matched.size) emptyList() else matched.subList(offset, minOf(offset + safeLimit, matched.size))
            slice.forEach(onCacheSong)
            AgentSearchPage(
                tracks = slice.map { it.toAgentResolvedTrack(serverId.value, accountRef) },
                page = safePage,
                limit = safeLimit,
                hasMore = offset + slice.size < matched.size,
            )
        }.getOrElse { err ->
            AgentSearchPage(
                page = page,
                limit = limit,
                failureKind = AgentBackendFailureKind.FAILED,
                message = err.message ?: "Local catalog search failed",
            )
        }
    }

    suspend fun listUserPlaylists(
        libraryRepository: LibraryRepository?,
        serverId: ServerId,
        accountRef: String,
        page: Int,
        limit: Int,
        onCachePlaylist: (Playlist) -> Unit,
    ): AgentPlaylistsPage {
        val repo = libraryRepository ?: return AgentPlaylistsPage(
            page = page,
            limit = limit,
            failureKind = AgentBackendFailureKind.CAPABILITY_UNSUPPORTED,
            message = "Local library repository unavailable",
        )
        return runSuspendCatching {
            val all = repo.observePlaylists(serverId).first()
            val safePage = page.coerceAtLeast(1)
            val safeLimit = limit.coerceAtLeast(1)
            val offset = (safePage - 1) * safeLimit
            val slice = if (offset >= all.size) emptyList() else all.subList(offset, minOf(offset + safeLimit, all.size))
            slice.forEach(onCachePlaylist)
            AgentPlaylistsPage(
                playlists = slice.map { pl ->
                    AgentPlaylistSummary(
                        playlistId = pl.id,
                        serverId = serverId.value,
                        accountRef = accountRef,
                        name = pl.name,
                        trackCount = pl.songCount,
                        isEditable = !pl.isReadOnly && !pl.isSmart,
                        description = pl.comment,
                    )
                },
                page = safePage,
                limit = safeLimit,
                hasMore = offset + slice.size < all.size,
            )
        }.getOrElse { err ->
            AgentPlaylistsPage(
                page = page,
                limit = limit,
                failureKind = AgentBackendFailureKind.FAILED,
                message = err.message ?: "Failed to list local playlists",
            )
        }
    }

    suspend fun getPlaylistTracks(
        libraryRepository: LibraryRepository?,
        serverId: ServerId,
        accountRef: String,
        playlistId: String,
        page: Int,
        limit: Int,
        onCachePlaylist: (Playlist) -> Unit,
        onCacheSong: (Song) -> Unit,
    ): AgentPlaylistTracksPage {
        val repo = libraryRepository ?: return AgentPlaylistTracksPage(
            playlistId = playlistId,
            page = page,
            limit = limit,
            failureKind = AgentBackendFailureKind.CAPABILITY_UNSUPPORTED,
            message = "Local library repository unavailable",
        )
        return runSuspendCatching {
            val detail = repo.getPlaylistDetail(serverId, playlistId)
                ?: return AgentPlaylistTracksPage(
                    playlistId = playlistId,
                    page = page,
                    limit = limit,
                    failureKind = AgentBackendFailureKind.FAILED,
                    message = "Local playlist '$playlistId' not found",
                )
            onCachePlaylist(detail.playlist)
            val safePage = page.coerceAtLeast(1)
            val safeLimit = limit.coerceAtLeast(1)
            val offset = (safePage - 1) * safeLimit
            val slice = if (offset >= detail.songs.size) {
                emptyList()
            } else {
                detail.songs.subList(offset, minOf(offset + safeLimit, detail.songs.size))
            }
            slice.forEach(onCacheSong)
            AgentPlaylistTracksPage(
                playlistId = detail.playlist.id,
                playlistName = detail.playlist.name,
                tracks = slice.map { it.toAgentResolvedTrack(serverId.value, accountRef) },
                page = safePage,
                limit = safeLimit,
                hasMore = offset + slice.size < detail.songs.size,
            )
        }.getOrElse { err ->
            AgentPlaylistTracksPage(
                playlistId = playlistId,
                page = page,
                limit = limit,
                failureKind = AgentBackendFailureKind.FAILED,
                message = err.message ?: "Failed to load local playlist tracks",
            )
        }
    }

    suspend fun createPlaylist(
        libraryRepository: LibraryRepository?,
        serverId: ServerId,
        name: String,
        initialTracks: List<AgentResolvedTrack>,
        onCachePlaylist: (Playlist) -> Unit,
    ): AgentCreatePlaylistOutcome {
        val repo = libraryRepository ?: return AgentCreatePlaylistOutcome(
            status = AgentPlaylistMutationStatus.FAILED,
            name = name,
            failedSongIds = initialTracks.map { it.songId },
            message = "Local library repository unavailable",
        )
        val songs = initialTracks.map { it.toDomainSong(serverId) }
        return runSuspendCatching { repo.createDevicePlaylist(serverId, name, songs).getOrThrow() }.fold(
            onSuccess = { created ->
                onCachePlaylist(created.playlist)
                val addedIds = created.songs.map { it.id }
                AgentCreatePlaylistOutcome(
                    status = AgentPlaylistMutationStatus.CREATED,
                    playlistId = created.playlist.id,
                    name = created.playlist.name,
                    addedSongIds = addedIds,
                )
            },
            onFailure = { err ->
                AgentCreatePlaylistOutcome(
                    status = AgentPlaylistMutationStatus.FAILED,
                    name = name,
                    failedSongIds = initialTracks.map { it.songId },
                    message = err.message ?: "Failed to create local playlist",
                )
            },
        )
    }

    suspend fun modifyPlaylistTracks(
        libraryRepository: LibraryRepository?,
        serverId: ServerId,
        playlistId: String,
        addTracks: List<AgentResolvedTrack>,
        removeSongIds: List<String>,
    ): AgentModifyTracksOutcome {
        val repo = libraryRepository ?: return AgentModifyTracksOutcome(
            status = AgentPlaylistMutationStatus.FAILED,
            playlistId = playlistId,
            failedSongIds = addTracks.map { it.songId } + removeSongIds,
            message = "Local library repository unavailable",
        )
        val detail = runSuspendCatching { repo.getPlaylistDetail(serverId, playlistId) }.getOrNull()
        val playlistName = detail?.playlist?.name ?: playlistId
        if (detail != null && (detail.playlist.isReadOnly || detail.playlist.isSmart)) {
            return AgentModifyTracksOutcome(
                status = AgentPlaylistMutationStatus.FAILED,
                playlistId = playlistId,
                name = playlistName,
                failedSongIds = addTracks.map { it.songId } + removeSongIds,
                message = "Local playlist '$playlistId' is read-only",
            )
        }
        val existingIds = detail?.songs?.mapTo(HashSet()) { it.id }.orEmpty()
        val addedSongIds = ArrayList<String>()
        val skippedSongIds = ArrayList<String>()
        val removedSongIds = ArrayList<String>()
        val failedSongIds = ArrayList<String>()

        if (addTracks.isNotEmpty()) {
            val addSongs = addTracks.map { it.toDomainSong(serverId) }
            val addRes = runSuspendCatching { repo.addSongsToDevicePlaylist(serverId, playlistId, addSongs).getOrThrow() }
            if (addRes.isSuccess) {
                for (track in addTracks) {
                    if (track.songId in existingIds) skippedSongIds += track.songId else addedSongIds += track.songId
                }
            } else {
                failedSongIds += addTracks.map { it.songId }
                return AgentModifyTracksOutcome(
                    status = AgentPlaylistMutationStatus.FAILED,
                    playlistId = playlistId,
                    name = playlistName,
                    failedSongIds = failedSongIds + removeSongIds,
                    message = addRes.exceptionOrNull()?.message ?: "Failed to add local tracks",
                )
            }
        }
        val cleanRemovals = removeSongIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (cleanRemovals.isNotEmpty()) {
            val removeRes = runSuspendCatching {
                repo.removeSongsFromDevicePlaylist(serverId, playlistId, cleanRemovals).getOrThrow()
            }
            if (removeRes.isSuccess) {
                removedSongIds += cleanRemovals
            } else {
                failedSongIds += cleanRemovals
                val status = if (addedSongIds.isNotEmpty()) {
                    AgentPlaylistMutationStatus.PARTIAL
                } else {
                    AgentPlaylistMutationStatus.FAILED
                }
                return AgentModifyTracksOutcome(
                    status = status,
                    playlistId = playlistId,
                    name = playlistName,
                    addedSongIds = addedSongIds,
                    skippedSongIds = skippedSongIds,
                    failedSongIds = failedSongIds,
                    message = removeRes.exceptionOrNull()?.message ?: "Failed to remove local tracks",
                )
            }
        }
        return AgentModifyTracksOutcome(
            status = AgentPlaylistMutationStatus.COMPLETED,
            playlistId = playlistId,
            name = playlistName,
            addedSongIds = addedSongIds,
            skippedSongIds = skippedSongIds,
            removedSongIds = removedSongIds,
        )
    }
}
