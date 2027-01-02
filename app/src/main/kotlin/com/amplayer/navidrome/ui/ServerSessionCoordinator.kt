package com.amplayer.navidrome.ui

import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.network.ServerRepository
import com.amplayer.navidrome.local.LocalFolderLibraryManager
import com.amplayer.navidrome.local.LocalFolderScanSummary
import com.amplayer.navidrome.local.LocalFolderStats
import com.amplayer.navidrome.local.LocalScanMode
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow

internal interface LocalFolderSessionBridge {
    fun observeFolderStats(serverId: ServerId): Flow<List<LocalFolderStats>>
    suspend fun scanFolder(server: ServerConfig, force: Boolean): Result<LocalFolderScanSummary>
    suspend fun scanFolder(
        server: ServerConfig,
        mode: LocalScanMode,
        force: Boolean = (mode == LocalScanMode.FULL),
    ): Result<LocalFolderScanSummary> = scanFolder(server, force = force)
    fun startWatching(server: ServerConfig, onLibraryUpdated: suspend (LocalFolderScanSummary) -> Unit)
    fun stopWatching()
    fun clearServerCache(serverId: ServerId)
    fun releasePersistableReadPermission(folderUriOrManifest: String)
    fun releaseSingleFolderPermission(folderUri: String)
}

internal class DefaultLocalFolderSessionBridge(
    private val manager: LocalFolderLibraryManager,
) : LocalFolderSessionBridge {
    override fun observeFolderStats(serverId: ServerId): Flow<List<LocalFolderStats>> =
        manager.observeFolderStats(serverId)

    override suspend fun scanFolder(
        server: ServerConfig,
        force: Boolean,
    ): Result<LocalFolderScanSummary> = manager.scanFolder(
        server = server,
        force = force,
        mode = if (force) LocalScanMode.FULL else LocalScanMode.INCREMENTAL,
    )

    override suspend fun scanFolder(
        server: ServerConfig,
        mode: LocalScanMode,
        force: Boolean,
    ): Result<LocalFolderScanSummary> = manager.scanFolder(server, force = force, mode = mode)

    override fun startWatching(server: ServerConfig, onLibraryUpdated: suspend (LocalFolderScanSummary) -> Unit) =
        manager.startWatching(server, onLibraryUpdated)

    override fun stopWatching() = manager.stopWatching()

    override fun clearServerCache(serverId: ServerId) = manager.clearServerCache(serverId)

    override fun releasePersistableReadPermission(folderUriOrManifest: String) =
        manager.releasePersistableReadPermission(folderUriOrManifest)

    override fun releaseSingleFolderPermission(folderUri: String) =
        manager.releaseSingleFolderPermission(folderUri)
}

/**
 * Shared singleton session-epoch & server-switch isolation coordinator bridging
 * [ServerSessionViewModel] and [LibraryBrowseViewModel].
 *
 * Guarantees that switching servers (`A -> B`, `A -> Local`, `Local -> A`, or sign-out)
 * synchronously invalidates in-flight session epochs, cancels browse/detail refresh jobs,
 * stops local watchers, halts cross-server playback, and severs pooled HTTP/TLS sockets so
 * slow responses from a previous server can never overwrite the newly active server's state.
 */
@Singleton
class ServerSessionCoordinator internal constructor(
    private val disconnectAllConnections: () -> Unit,
    private val stopLocalWatching: () -> Unit,
    private val currentPlaybackServerId: () -> ServerId?,
    private val stopAndClearPlaybackQueue: () -> Unit,
) {
    @Inject
    constructor(
        serverRepository: ServerRepository,
        playbackController: PlaybackController,
        localFolderLibraryManager: LocalFolderLibraryManager,
    ) : this(
        disconnectAllConnections = serverRepository::disconnectAllConnections,
        stopLocalWatching = localFolderLibraryManager::stopWatching,
        currentPlaybackServerId = { playbackController.playbackState.value.playbackQueueServerId() },
        stopAndClearPlaybackQueue = playbackController::stopAndClearQueue,
    )

    private val stateLock = Any()
    private var epochCounter: Long = 0L
    private var activeSessionServerId: ServerId? = null
    private val isolationListeners = CopyOnWriteArrayList<(ServerId?) -> Unit>()

    fun currentEpoch(): Long = synchronized(stateLock) { epochCounter }

    fun currentServerId(): ServerId? = synchronized(stateLock) { activeSessionServerId }

    fun isActiveServer(serverId: ServerId): Boolean = synchronized(stateLock) {
        activeSessionServerId == serverId
    }

    fun isSessionCurrent(epoch: Long, serverId: ServerId): Boolean = synchronized(stateLock) {
        epoch == epochCounter && activeSessionServerId == serverId
    }

    /**
     * Registers a synchronous callback invoked whenever a cross-server switch or sign-out
     * requires immediate cache/job isolation. Returns an unregister lambda for `onCleared()`.
     */
    fun registerIsolationListener(listener: (nextServerId: ServerId?) -> Unit): () -> Unit {
        isolationListeners.add(listener)
        return { isolationListeners.remove(listener) }
    }

    /**
     * Called proactively by [ServerSessionViewModel] before persisting a server switch or
     * deleting the currently active server so stale requests are invalidated immediately
     * and atomically transitioned to [nextServerId] without triggering a duplicate isolation
     * pass when DataStore emits the persisted server.
     */
    fun prepareSwitch(nextServerId: ServerId?): Long {
        val epoch = synchronized(stateLock) {
            epochCounter += 1L
            activeSessionServerId = nextServerId
            epochCounter
        }
        performIsolation(nextServerId)
        return epoch
    }

    /**
     * Called by [LibraryBrowseViewModel] when `ServerRepository.activeServer` emits a new
     * session key:
     * - Cross-server switch (`A -> B` or `A -> null` not already isolated by [prepareSwitch]):
     *   runs full isolation (listeners, cross-server playback stop, socket disconnect).
     * - Initial session attach (`null -> A`, e.g. cold start or post-delete fallback):
     *   preserves startup HTTP requests and cold-restored playback queues; only halts playback
     *   if a *different* non-null server was somehow active.
     * - Same-server update or already-prepared target (`A -> A`):
     *   advances epoch and resets only the active refresh job without tearing down sockets or
     *   playback.
     */
    fun activateServerSession(
        nextServerId: ServerId?,
        isLocalFolder: Boolean,
        onSameServerRefreshReset: () -> Unit,
    ): Long {
        val (previousServerId, epoch) = synchronized(stateLock) {
            val prev = activeSessionServerId
            epochCounter += 1L
            activeSessionServerId = nextServerId
            prev to epochCounter
        }

        when {
            previousServerId != null && previousServerId != nextServerId -> {
                performIsolation(nextServerId)
            }
            previousServerId == null && nextServerId != null -> {
                val playingServerId = currentPlaybackServerId()
                if (playingServerId != null && playingServerId != nextServerId) {
                    stopAndClearPlaybackQueue()
                }
                if (!isLocalFolder) {
                    stopLocalWatching()
                }
            }
            else -> {
                onSameServerRefreshReset()
                if (nextServerId == null || !isLocalFolder) {
                    stopLocalWatching()
                }
            }
        }
        return epoch
    }

    /** Rejects requests using the old settings of the active server while preserving its queue. */
    internal fun invalidateEditedServer(serverId: ServerId) {
        synchronized(stateLock) {
            if (activeSessionServerId != serverId) return
            epochCounter += 1L
        }
        isolationListeners.forEach { listener -> listener(serverId) }
        disconnectAllConnections()
    }

    private fun performIsolation(nextServerId: ServerId?) {
        stopLocalWatching()
        isolationListeners.forEach { listener -> listener(nextServerId) }
        val playingServerId = currentPlaybackServerId()
        if (playingServerId != null && playingServerId != nextServerId) {
            stopAndClearPlaybackQueue()
        }
        disconnectAllConnections()
    }
}

internal fun PlaybackUiState.playbackQueueServerId(): ServerId? =
    currentSong?.serverId
        ?: queueSnapshot.currentItem?.song?.serverId
        ?: queueSnapshot.items.firstOrNull()?.song?.serverId
