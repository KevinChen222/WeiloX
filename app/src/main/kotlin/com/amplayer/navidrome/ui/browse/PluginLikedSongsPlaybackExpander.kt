package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.PluginSnapshotStorageController
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import com.amplayer.navidrome.ui.plugin.PLUGIN_PLAYBACK_MAX_PAGES
import com.amplayer.navidrome.ui.plugin.PLUGIN_PLAYBACK_MAX_TRACKS
import com.amplayer.navidrome.ui.plugin.PluginLibraryState
import com.amplayer.navidrome.ui.plugin.PluginTrackListPaginationState
import com.amplayer.navidrome.ui.plugin.collectBoundedPluginSongs
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf

/**
 * Expands a `plugin:*` source's liked songs across bounded pages for playback while keeping
 * in-memory liked-song pagination state, page-1 snapshot persistence, and session/auth-revision
 * guards consistent across source switches and same-server re-logins.
 */
internal class PluginLikedSongsPlaybackExpander(
    private val sessionCoordinator: ServerSessionCoordinator,
    private val pluginCoordinator: PluginLibraryCoordinator,
    private val sourceRegistry: SourceRegistry?,
    private val snapshotStorage: PluginSnapshotStorageController?,
    private val clockMs: () -> Long,
) {
    suspend fun expandForPlayback(
        serverId: ServerId,
        epoch: Long,
        isSessionCurrent: () -> Boolean,
        expectedAuthRevision: Long? = pluginCoordinator.pluginLibraryState.value
            .takeIf { it.serverId == serverId }
            ?.authRevision,
    ): ImmutableList<Song> {
        fun isAuthCurrent(state: PluginLibraryState = pluginCoordinator.pluginLibraryState.value): Boolean =
            expectedAuthRevision == null || state.serverId != serverId || state.authRevision == expectedAuthRevision

        fun isCurrent(): Boolean = isSessionCurrent() && isAuthCurrent()

        val registry = sourceRegistry ?: return persistentListOf()
        pluginCoordinator.cancelLikedSongsJob()

        val currentState = pluginCoordinator.pluginLibraryState.value
        val startSongs: ImmutableList<Song>
        val startPagination: PluginTrackListPaginationState
        if (currentState.serverId == serverId &&
            currentState.likedSongs.isNotEmpty() &&
            currentState.likedSongsPage > 0
        ) {
            startSongs = currentState.likedSongs
            startPagination = PluginTrackListPaginationState(
                songsPage = currentState.likedSongsPage,
                songsIsEnd = currentState.likedSongsEnd,
                songsNextPage = if (currentState.likedSongsEnd) null else currentState.likedSongsPage + 1,
            )
        } else {
            val firstPage = runSuspendCatching {
                registry.getUserLikedSongs(serverId, page = 1).getOrThrow()
            }.getOrNull() ?: return persistentListOf()
            if (!isCurrent()) return persistentListOf()
            val savedAt = clockMs()
            var didCommit = false
            pluginCoordinator.updateState { cur ->
                if (cur.serverId == serverId &&
                    (expectedAuthRevision == null || cur.authRevision == expectedAuthRevision) &&
                    isSessionCurrent()
                ) {
                    didCommit = true
                    cur.mergeLikedSongsPage(firstPage, savedAtEpochMs = savedAt)
                } else {
                    didCommit = false
                    cur
                }
            }
            if (!didCommit || !isCurrent()) return persistentListOf()
            snapshotStorage?.let { storage ->
                runSuspendCatching { storage.saveUserLikedSongsSnapshot(serverId, firstPage) }
            }
            val updated = pluginCoordinator.pluginLibraryState.value
            startSongs = if (updated.serverId == serverId &&
                (expectedAuthRevision == null || updated.authRevision == expectedAuthRevision) &&
                updated.likedSongs.isNotEmpty()
            ) {
                updated.likedSongs
            } else {
                firstPage.items
            }
            val reachedEnd = firstPage.isEnd || firstPage.items.isEmpty()
            startPagination = PluginTrackListPaginationState(
                songsPage = firstPage.page.coerceAtLeast(1),
                songsIsEnd = reachedEnd,
                songsNextPage = if (reachedEnd) null else firstPage.page + 1,
            )
        }

        if (!isCurrent()) return persistentListOf()

        if (!startPagination.hasMoreSongs || startSongs.size >= PLUGIN_PLAYBACK_MAX_TRACKS) {
            return startSongs
        }

        pluginCoordinator.updateState { cur ->
            if (cur.serverId == serverId &&
                (expectedAuthRevision == null || cur.authRevision == expectedAuthRevision)
            ) {
                cur.copy(isLoadingLikedSongs = true)
            } else {
                cur
            }
        }
        try {
            val expanded = collectBoundedPluginSongs(
                initialSongs = startSongs,
                initialPagination = startPagination,
                maxPages = PLUGIN_PLAYBACK_MAX_PAGES,
                maxTracks = PLUGIN_PLAYBACK_MAX_TRACKS,
                isStillCurrent = ::isCurrent,
                fetchPage = { page ->
                    val res = registry.getUserLikedSongs(serverId, page = page)
                    res.onSuccess { pageResult ->
                        if (isCurrent()) {
                            pluginCoordinator.updateState { cur ->
                                if (cur.serverId == serverId &&
                                    (expectedAuthRevision == null || cur.authRevision == expectedAuthRevision)
                                ) {
                                    cur.mergeLikedSongsPage(pageResult)
                                } else {
                                    cur
                                }
                            }
                        }
                    }
                    res
                },
            )
            if (!isCurrent()) return persistentListOf()
            return expanded.songs
        } finally {
            if (sessionCoordinator.isSessionCurrent(epoch, serverId) && isAuthCurrent()) {
                pluginCoordinator.updateState { cur ->
                    if (cur.serverId == serverId &&
                        (expectedAuthRevision == null || cur.authRevision == expectedAuthRevision) &&
                        cur.isLoadingLikedSongs
                    ) {
                        cur.copy(isLoadingLikedSongs = false)
                    } else {
                        cur
                    }
                }
            }
        }
    }
}
