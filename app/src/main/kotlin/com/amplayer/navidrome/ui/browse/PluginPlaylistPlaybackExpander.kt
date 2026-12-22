package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.core.subsonic.model.PlaylistWithSongs
import com.amplayer.navidrome.ui.DetailRouteKey
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import com.amplayer.navidrome.ui.plugin.PLUGIN_PLAYBACK_MAX_PAGES
import com.amplayer.navidrome.ui.plugin.PLUGIN_PLAYBACK_MAX_TRACKS
import com.amplayer.navidrome.ui.plugin.PluginTrackListPaginationState
import com.amplayer.navidrome.ui.plugin.collectBoundedPluginSongs
import com.amplayer.navidrome.ui.plugin.resolveSyncedPluginPlaylistSongCount
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList

/**
 * Expands a remote `plugin:*` playlist across bounded track pages for playback while keeping
 * detail-cache pagination state, synced playlist song counts, and session/auth-revision guards
 * consistent across source switches and same-server re-logins.
 */
internal class PluginPlaylistPlaybackExpander(
    private val sessionCoordinator: ServerSessionCoordinator,
    private val detailCoordinator: DetailRouteCoordinator,
    private val pluginCoordinator: PluginLibraryCoordinator,
    private val sourceRegistry: SourceRegistry?,
) {
    suspend fun expandForPlayback(
        playlist: Playlist,
        initialSongs: List<Song>?,
        epoch: Long,
        isSessionCurrent: () -> Boolean,
        expectedAuthRevision: Long? = pluginCoordinator.pluginLibraryState.value
            .takeIf { it.serverId == playlist.serverId }
            ?.authRevision,
    ): PlaylistWithSongs? {
        fun isAuthCurrent(): Boolean =
            expectedAuthRevision == null ||
                pluginCoordinator.pluginLibraryState.value.let {
                    it.serverId != playlist.serverId || it.authRevision == expectedAuthRevision
                }

        fun isCurrent(): Boolean = isSessionCurrent() && isAuthCurrent()

        val registry = sourceRegistry
            ?: return initialSongs?.let { PlaylistWithSongs(playlist = playlist, songs = it.toImmutableList()) }
        val key = DetailRouteKey(serverId = playlist.serverId, entityId = playlist.id)
        detailCoordinator.cancelPlaylistSongsLoadMore(key)

        val cachedDetail = detailCoordinator.playlistDetailCache.snapshot(key, PlaylistWithSongs::playlist).detail
        val cachedPagination = detailCoordinator.playlistPaginationSnapshot(key)

        var resolvedPlaylist: Playlist
        val startSongs: ImmutableList<Song>
        val startPagination: PluginTrackListPaginationState
        if (initialSongs != null) {
            resolvedPlaylist = cachedDetail?.playlist ?: playlist
            startSongs = if (cachedDetail != null && cachedDetail.songs.size >= initialSongs.size) {
                cachedDetail.songs
            } else {
                initialSongs.toImmutableList()
            }
            startPagination = cachedPagination ?: PluginTrackListPaginationState(songsPage = 1, songsIsEnd = true)
        } else if (cachedDetail != null && cachedDetail.songs.isNotEmpty() && cachedPagination != null) {
            resolvedPlaylist = cachedDetail.playlist
            startSongs = cachedDetail.songs
            startPagination = cachedPagination
        } else {
            val firstPage = runSuspendCatching {
                registry.getPlaylistDetail(playlist.serverId, playlist, page = 1).getOrThrow()
            }.getOrNull() ?: return null
            if (!isCurrent()) return null
            startSongs = firstPage.songs
            startPagination = PluginTrackListPaginationState.fromInitialPlaylistDetail(firstPage)
            val isFirstPageComplete = startPagination.songsIsEnd &&
                (firstPage.songsIsEnd || firstPage.songs.isNotEmpty() || firstPage.playlist.songCount == 0)
            val libraryKnownCount = pluginCoordinator.pluginLibraryState.value
                .knownPlaylistSongCount(playlist.serverId, playlist.id) ?: 0
            val syncedCount = resolveSyncedPluginPlaylistSongCount(
                existingCount = maxOf(playlist.songCount, libraryKnownCount),
                reportedCount = firstPage.playlist.songCount,
                loadedCount = firstPage.songs.size,
                isPaginationComplete = isFirstPageComplete,
            )
            resolvedPlaylist = firstPage.playlist.copy(songCount = syncedCount)
            detailCoordinator.playlistDetailCache.putDetail(
                key = key,
                detail = PlaylistWithSongs(playlist = resolvedPlaylist, songs = startSongs),
                extractSummary = PlaylistWithSongs::playlist,
            )
            detailCoordinator.updatePlaylistPaginationState(key) { startPagination }
            pluginCoordinator.syncPlaylistSongCount(
                serverId = playlist.serverId,
                playlistId = playlist.id,
                songCount = syncedCount,
                isComplete = isFirstPageComplete,
                expectedAuthRevision = expectedAuthRevision,
            )
        }

        if (!isCurrent()) return null

        if (!startPagination.hasMoreSongs || startSongs.size >= PLUGIN_PLAYBACK_MAX_TRACKS) {
            if (startPagination.songsIsEnd && startSongs.isNotEmpty()) {
                val syncedCount = resolveSyncedPluginPlaylistSongCount(
                    existingCount = resolvedPlaylist.songCount,
                    reportedCount = resolvedPlaylist.songCount,
                    loadedCount = startSongs.size,
                    isPaginationComplete = true,
                )
                if (resolvedPlaylist.songCount != syncedCount) {
                    resolvedPlaylist = resolvedPlaylist.copy(songCount = syncedCount)
                }
                pluginCoordinator.syncPlaylistSongCount(
                    serverId = playlist.serverId,
                    playlistId = playlist.id,
                    songCount = syncedCount,
                    isComplete = true,
                    expectedAuthRevision = expectedAuthRevision,
                )
            }
            return PlaylistWithSongs(playlist = resolvedPlaylist, songs = startSongs)
        }

        detailCoordinator.updatePlaylistPaginationState(key) {
            it.copy(isLoadingMoreSongs = true, songsLoadMoreError = null)
        }
        try {
            val expanded = collectBoundedPluginSongs(
                initialSongs = startSongs,
                initialPagination = startPagination,
                maxPages = PLUGIN_PLAYBACK_MAX_PAGES,
                maxTracks = PLUGIN_PLAYBACK_MAX_TRACKS,
                isStillCurrent = ::isCurrent,
                fetchPage = { page ->
                    registry.getPlaylistSongs(
                        serverId = playlist.serverId,
                        playlist = resolvedPlaylist,
                        page = page,
                    )
                },
                onPageMerged = { merged, nextPagination ->
                    if (!isCurrent()) return@collectBoundedPluginSongs
                    val libraryKnownCount = pluginCoordinator.pluginLibraryState.value
                        .knownPlaylistSongCount(playlist.serverId, playlist.id) ?: 0
                    val updatedCount = resolveSyncedPluginPlaylistSongCount(
                        existingCount = maxOf(resolvedPlaylist.songCount, libraryKnownCount),
                        reportedCount = resolvedPlaylist.songCount,
                        loadedCount = merged.size,
                        isPaginationComplete = nextPagination.songsIsEnd,
                    )
                    resolvedPlaylist = resolvedPlaylist.copy(songCount = updatedCount)
                    detailCoordinator.playlistDetailCache.putDetail(
                        key = key,
                        detail = PlaylistWithSongs(playlist = resolvedPlaylist, songs = merged),
                        extractSummary = PlaylistWithSongs::playlist,
                    )
                    pluginCoordinator.syncPlaylistSongCount(
                        serverId = playlist.serverId,
                        playlistId = playlist.id,
                        songCount = updatedCount,
                        isComplete = nextPagination.songsIsEnd,
                        expectedAuthRevision = expectedAuthRevision,
                    )
                    val keepSpinning = nextPagination.hasMoreSongs &&
                        nextPagination.songsPage < PLUGIN_PLAYBACK_MAX_PAGES &&
                        merged.size < PLUGIN_PLAYBACK_MAX_TRACKS
                    detailCoordinator.updatePlaylistPaginationState(key) {
                        nextPagination.copy(isLoadingMoreSongs = keepSpinning)
                    }
                },
            )
            if (!isCurrent()) return null
            return PlaylistWithSongs(playlist = resolvedPlaylist, songs = expanded.songs)
        } finally {
            if (sessionCoordinator.isSessionCurrent(epoch, playlist.serverId) && isAuthCurrent()) {
                detailCoordinator.updatePlaylistPaginationState(key) {
                    if (it.isLoadingMoreSongs) it.copy(isLoadingMoreSongs = false) else it
                }
            }
        }
    }
}
