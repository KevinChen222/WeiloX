package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.PluginShelfItem
import com.amplayer.navidrome.core.source.PluginSnapshotStorageController
import com.amplayer.navidrome.ui.HomeShelfItem
import com.amplayer.navidrome.ui.ListenNowLoader
import com.amplayer.navidrome.ui.ListenNowSectionsState
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import java.util.concurrent.ConcurrentHashMap
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Records recently played albums, playlists, and podcasts into in-memory shelf state and
 * session/auth-revision-guarded plugin snapshot persistence, with per-server isolation for
 * non-plugin sources.
 */
internal class RecentlyPlayedHistoryRecorder(
    private val scope: CoroutineScope,
    private val activeServer: StateFlow<ServerConfig?>,
    private val sessionCoordinator: ServerSessionCoordinator,
    private val listenNowSections: MutableStateFlow<ListenNowSectionsState>,
    private val pluginCoordinator: PluginLibraryCoordinator,
    private val snapshotStorage: PluginSnapshotStorageController?,
) {
    private val recentPlayedItemsByServer = ConcurrentHashMap<ServerId, ImmutableList<HomeShelfItem>>()
    private val activePersistJobs: MutableSet<Job> = ConcurrentHashMap.newKeySet()

    fun restoreForServer(serverId: ServerId) {
        val recorded = recentPlayedItemsByServer[serverId] ?: return
        if (recorded.isEmpty()) return
        listenNowSections.update { current ->
            if (current.recentItems == recorded) current else current.copy(recentItems = recorded)
        }
    }

    fun recordAlbum(album: Album) {
        val shelfItem = HomeShelfItem.Album(album = album)
        if (album.serverId.isPluginId) {
            pluginCoordinator.updateState { state ->
                if (state.serverId == album.serverId) state.withRecentlyPlayedItem(shelfItem) else state
            }
            launchPluginPersist(album.serverId) { storage ->
                storage.recordRecentlyPlayedItem(album.serverId, PluginShelfItem.AlbumItem(album = album))
            }
        } else {
            recordNonPluginItem(album.serverId, shelfItem)
        }
    }

    fun recordPlaylist(playlist: Playlist) {
        val shelfItem = HomeShelfItem.Playlist(playlist = playlist, eyebrow = "")
        if (playlist.serverId.isPluginId) {
            pluginCoordinator.updateState { state ->
                if (state.serverId == playlist.serverId) state.withRecentlyPlayedItem(shelfItem) else state
            }
            launchPluginPersist(playlist.serverId) { storage ->
                storage.recordRecentlyPlayedItem(
                    playlist.serverId,
                    PluginShelfItem.PlaylistItem(playlist = playlist),
                )
            }
        } else {
            recordNonPluginItem(playlist.serverId, shelfItem)
        }
    }

    fun recordPodcast(podcast: Podcast) {
        val serverId = podcast.serverId ?: activeServer.value?.id ?: return
        val normalized = if (podcast.serverId == null) podcast.copy(serverId = serverId) else podcast
        val shelfItem = HomeShelfItem.Podcast(podcast = normalized, serverId = serverId, eyebrow = "")
        if (serverId.isPluginId) {
            pluginCoordinator.updateState { state ->
                if (state.serverId == serverId) state.withRecentlyPlayedItem(shelfItem) else state
            }
            launchPluginPersist(serverId) { storage ->
                storage.recordRecentlyPlayedPodcast(serverId, normalized)
            }
        } else {
            recordNonPluginItem(serverId, shelfItem)
        }
    }

    fun cancelAll() {
        val snapshot = activePersistJobs.toList()
        activePersistJobs.clear()
        snapshot.forEach { it.cancel() }
    }

    private fun launchPluginPersist(
        serverId: ServerId,
        persist: suspend (PluginSnapshotStorageController) -> Unit,
    ) {
        val storage = snapshotStorage ?: return
        val epoch = sessionCoordinator.currentEpoch()
        val expectedAuthRevision = pluginCoordinator.pluginLibraryState.value
            .takeIf { it.serverId == serverId }
            ?.authRevision
        val isCurrent: () -> Boolean = {
            sessionCoordinator.isSessionCurrent(epoch, serverId) &&
                (expectedAuthRevision == null ||
                    pluginCoordinator.pluginLibraryState.value.let {
                        it.serverId != serverId || it.authRevision == expectedAuthRevision
                    })
        }
        if (!isCurrent()) return
        val job = scope.launch {
            runSuspendCatching {
                if (!isCurrent()) return@runSuspendCatching
                persist(storage)
            }
        }
        activePersistJobs.add(job)
        job.invokeOnCompletion {
            activePersistJobs.remove(job)
        }
    }

    private fun recordNonPluginItem(
        serverId: ServerId,
        shelfItem: HomeShelfItem,
    ) {
        val updated = recentPlayedItemsByServer.compute(serverId) { _, existing ->
            (listOf(shelfItem) + existing.orEmpty().filterNot { it.stableKey == shelfItem.stableKey })
                .take(ListenNowLoader.HOME_SECTION_PAGE_SIZE)
                .toImmutableList()
        } ?: return
        if (activeServer.value?.id == serverId) {
            listenNowSections.update { current ->
                if (current.recentItems == updated) current else current.copy(recentItems = updated)
            }
        }
    }
}
