package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.PluginShelfItem
import com.amplayer.navidrome.core.source.PluginSnapshotStorageController
import com.amplayer.navidrome.data.RecentlyPlayedContainerStorage
import com.amplayer.navidrome.ui.HomeShelfItem
import com.amplayer.navidrome.ui.ListenNowLoader
import com.amplayer.navidrome.ui.ListenNowSectionsState
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Records recently played parent containers (albums, playlists, podcasts) into in-memory shelf
 * state and durable per-server persistence:
 * - Plugin sources (`plugin:*`) use session/auth-revision-guarded [PluginSnapshotStorageController].
 * - Non-plugin sources (Local Folder, Subsonic) use per-[ServerId] [RecentlyPlayedContainerStorage].
 */
internal class RecentlyPlayedHistoryRecorder(
    private val scope: CoroutineScope,
    private val activeServer: StateFlow<ServerConfig?>,
    private val sessionCoordinator: ServerSessionCoordinator,
    private val listenNowSections: MutableStateFlow<ListenNowSectionsState>,
    private val pluginCoordinator: PluginLibraryCoordinator,
    private val snapshotStorage: PluginSnapshotStorageController?,
    private val containerStore: RecentlyPlayedContainerStorage? = null,
) {
    private data class PendingPluginRecentWrite(
        val serverId: ServerId,
        val epoch: Long,
        val expectedIdentity: PluginLibraryCoordinator.PluginRecentAccountIdentity,
        val expectedAuthRevision: Long?,
        val persist: suspend (PluginSnapshotStorageController) -> Unit,
    )

    private val recentPlayedItemsByServer = ConcurrentHashMap<ServerId, ImmutableList<HomeShelfItem>>()
    private val hydratedServers: MutableSet<ServerId> = ConcurrentHashMap.newKeySet()
    private val persistMutexByServer = ConcurrentHashMap<ServerId, Mutex>()
    private val pendingPluginWritesByServer = ConcurrentHashMap<ServerId, ConcurrentLinkedQueue<PendingPluginRecentWrite>>()
    private val activeHydrationJobs: MutableSet<Job> = ConcurrentHashMap.newKeySet()
    private val activePersistJobs: MutableSet<Job> = ConcurrentHashMap.newKeySet()

    fun restoreForServer(serverId: ServerId) {
        val inMemory = recentPlayedItemsByServer[serverId]
        if (!inMemory.isNullOrEmpty() && activeServer.value?.id == serverId) {
            listenNowSections.update { current ->
                if (current.recentItems == inMemory) current else current.copy(recentItems = inMemory)
            }
        }
        val store = containerStore ?: return
        if (serverId.isPluginId || hydratedServers.contains(serverId)) return
        val epoch = sessionCoordinator.currentEpoch()
        val job = scope.launch {
            runSuspendCatching {
                persistMutexFor(serverId).withLock {
                    if (!hydratedServers.contains(serverId)) {
                        val persisted = runSuspendCatching { store.load(serverId) }
                            .getOrDefault(persistentListOf())
                        var hadLiveBeforeHydrate = false
                        val merged = recentPlayedItemsByServer.compute(serverId) { _, existing ->
                            val live = existing.orEmpty()
                            hadLiveBeforeHydrate = live.isNotEmpty()
                            (live + persisted)
                                .distinctBy { it.stableKey }
                                .take(ListenNowLoader.HOME_SECTION_PAGE_SIZE)
                                .toImmutableList()
                        } ?: persistentListOf()
                        hydratedServers.add(serverId)
                        if (hadLiveBeforeHydrate && merged.isNotEmpty()) {
                            runSuspendCatching { store.save(serverId, merged) }
                        }
                    }
                }
                val resolved = recentPlayedItemsByServer[serverId].orEmpty().toImmutableList()
                if (resolved.isNotEmpty() &&
                    sessionCoordinator.isSessionCurrent(epoch, serverId) &&
                    activeServer.value?.id == serverId
                ) {
                    listenNowSections.update { current ->
                        if (current.recentItems == resolved) current else current.copy(recentItems = resolved)
                    }
                }
            }
        }
        activeHydrationJobs.add(job)
        job.invokeOnCompletion { activeHydrationJobs.remove(job) }
    }

    fun recordAlbum(album: Album) {
        val shelfItem = HomeShelfItem.Album(album = album)
        if (album.serverId.isPluginId) {
            pluginCoordinator.recordPluginRecentlyPlayedInMemory(album.serverId, shelfItem)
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
            pluginCoordinator.recordPluginRecentlyPlayedInMemory(playlist.serverId, shelfItem)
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
            pluginCoordinator.recordPluginRecentlyPlayedInMemory(serverId, shelfItem)
            launchPluginPersist(serverId) { storage ->
                storage.recordRecentlyPlayedPodcast(serverId, normalized)
            }
        } else {
            recordNonPluginItem(serverId, shelfItem)
        }
    }

    fun evictServer(serverId: ServerId) {
        recentPlayedItemsByServer.remove(serverId)
        hydratedServers.remove(serverId)
        persistMutexByServer.remove(serverId)
        pendingPluginWritesByServer.remove(serverId)?.clear()
        if (serverId.isPluginId) {
            pluginCoordinator.clearRecentPlayedTracking(serverId)
        }
        if (activeServer.value?.id == serverId) {
            listenNowSections.update { current ->
                if (current.recentItems.isEmpty()) current else current.copy(recentItems = persistentListOf())
            }
        }
    }

    fun cancelHydration() {
        val snapshot = activeHydrationJobs.toList()
        activeHydrationJobs.clear()
        snapshot.forEach { it.cancel() }
    }

    fun cancelAll() {
        cancelHydration()
        pendingPluginWritesByServer.values.forEach { it.clear() }
        pendingPluginWritesByServer.clear()
        val snapshot = activePersistJobs.toList()
        activePersistJobs.clear()
        snapshot.forEach { it.cancel() }
    }

    private fun persistMutexFor(serverId: ServerId): Mutex =
        persistMutexByServer.computeIfAbsent(serverId) { Mutex() }

    private fun launchPluginPersist(
        serverId: ServerId,
        persist: suspend (PluginSnapshotStorageController) -> Unit,
    ) {
        val storage = snapshotStorage ?: return
        val epoch = sessionCoordinator.currentEpoch()
        val expectedIdentity = pluginCoordinator.currentRecentAccountIdentity(serverId)
        val expectedAuthRevision = pluginCoordinator.pluginLibraryState.value
            .takeIf { it.serverId == serverId }
            ?.authRevision
        if (!sessionCoordinator.isSessionCurrent(epoch, serverId) ||
            !pluginCoordinator.isPluginRecentPersistAllowed(
                serverId = serverId,
                expectedIdentity = expectedIdentity,
                expectedAuthRevision = expectedAuthRevision,
            )
        ) {
            return
        }
        val queue = pendingPluginWritesByServer.computeIfAbsent(serverId) { ConcurrentLinkedQueue() }
        queue.add(
            PendingPluginRecentWrite(
                serverId = serverId,
                epoch = epoch,
                expectedIdentity = expectedIdentity,
                expectedAuthRevision = expectedAuthRevision,
                persist = persist,
            ),
        )
        val job = scope.launch {
            runSuspendCatching {
                pluginCoordinator.recentPlayedMutexFor(serverId).withLock {
                    while (true) {
                        val next = queue.poll() ?: break
                        val stillAllowed = sessionCoordinator.isSessionCurrent(next.epoch, next.serverId) &&
                            pluginCoordinator.isPluginRecentPersistAllowed(
                                serverId = next.serverId,
                                expectedIdentity = next.expectedIdentity,
                                expectedAuthRevision = next.expectedAuthRevision,
                            )
                        if (!stillAllowed) continue
                        runSuspendCatching { next.persist(storage) }
                    }
                }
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
        val store = containerStore ?: return
        val job = scope.launch {
            runSuspendCatching {
                persistMutexFor(serverId).withLock {
                    if (!hydratedServers.contains(serverId)) {
                        val persisted = runSuspendCatching { store.load(serverId) }
                            .getOrDefault(persistentListOf())
                        val merged = recentPlayedItemsByServer.compute(serverId) { _, existing ->
                            (existing.orEmpty() + persisted)
                                .distinctBy { it.stableKey }
                                .take(ListenNowLoader.HOME_SECTION_PAGE_SIZE)
                                .toImmutableList()
                        } ?: persistentListOf()
                        hydratedServers.add(serverId)
                        if (activeServer.value?.id == serverId) {
                            listenNowSections.update { current ->
                                if (current.recentItems == merged) current else current.copy(recentItems = merged)
                            }
                        }
                    }
                    val snapshot = recentPlayedItemsByServer[serverId] ?: return@withLock
                    store.save(serverId, snapshot)
                }
            }
        }
        activePersistJobs.add(job)
        job.invokeOnCompletion { activePersistJobs.remove(job) }
    }
}
