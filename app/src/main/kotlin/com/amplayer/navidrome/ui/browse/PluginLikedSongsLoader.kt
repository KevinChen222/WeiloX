package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.CacheResourceKind
import com.amplayer.navidrome.core.model.CacheRuntimePolicy
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.PluginSnapshotStorageController
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import com.amplayer.navidrome.ui.common.ErrorMessages
import com.amplayer.navidrome.ui.plugin.PluginLibraryState
import com.amplayer.navidrome.ui.plugin.resolvePluginErrorRemediation
import java.util.concurrent.atomic.AtomicLong
import kotlinx.collections.immutable.toImmutableSet
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Manages paginated liked-songs loading, tracked liked-song ID overlay fetches, SWR page-1 disk
 * snapshot persistence, and session/token/auth-revision writeback guards for an active `plugin:*`
 * source.
 */
internal class PluginLikedSongsLoader(
    private val scope: CoroutineScope,
    private val activeServer: StateFlow<ServerConfig?>,
    private val sessionCoordinator: ServerSessionCoordinator,
    private val sourceRegistry: SourceRegistry?,
    private val snapshotStorage: PluginSnapshotStorageController?,
    private val readState: () -> PluginLibraryState,
    private val updateState: ((PluginLibraryState) -> PluginLibraryState) -> Unit,
    private val getString: (Int, Array<out Any>) -> String,
    private val clockMs: () -> Long,
    private val currentAuthRevision: (() -> Long?)? = null,
) {
    private var activeJob: Job? = null
    private val requestToken = AtomicLong(0L)
    private var likedSongIdsJob: Job? = null
    private val likedSongIdsRequestToken = AtomicLong(0L)

    fun ensureLoaded(force: Boolean = false) {
        val server = activeServer.value?.takeIf { it.isPlugin } ?: return
        val registry = sourceRegistry ?: return
        val state = readState()
        if (state.serverId != server.id || !state.isLoggedIn || !state.capabilities.supportsUserLikedSongs) return
        val favTtlMs = CacheRuntimePolicy.ttlMs(CacheResourceKind.FAVORITES_AND_PLAYLISTS)
        if (!force && (state.isLikedSongsFresh(clockMs(), favTtlMs) || state.isLoadingLikedSongs)) return
        loadPage(
            serverId = server.id,
            page = 1,
            expectedAuthRevision = state.authRevision,
            registry = registry,
            force = force,
        )
    }

    fun loadMore() {
        val server = activeServer.value?.takeIf { it.isPlugin } ?: return
        val registry = sourceRegistry ?: return
        val state = readState()
        if (state.serverId != server.id || !state.isLoggedIn || !state.capabilities.supportsUserLikedSongs) return
        if (state.isLoadingLikedSongs || state.likedSongsEnd || state.likedSongsPage <= 0) return
        loadPage(
            serverId = server.id,
            page = state.likedSongsPage + 1,
            expectedAuthRevision = state.authRevision,
            registry = registry,
            force = false,
        )
    }

    fun ensureLikedSongIdsLoaded(
        serverId: ServerId,
        epoch: Long,
        expectedAuthRevision: Long,
        force: Boolean,
    ) {
        val registry = sourceRegistry ?: return
        if (!force && likedSongIdsJob?.isActive == true) return
        val idsToken = likedSongIdsRequestToken.incrementAndGet()
        if (force) likedSongIdsJob?.cancel()
        val job = scope.launch {
            val res = runSuspendCatching {
                registry.getUserLikedSongIds(serverId).getOrThrow()
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@launch
            if (likedSongIdsRequestToken.get() != idsToken) return@launch
            if (currentAuthRevision?.invoke()?.let { it != expectedAuthRevision } == true) return@launch
            res.onSuccess { ids ->
                updateState { cur ->
                    if (cur.serverId == serverId &&
                        cur.authRevision == expectedAuthRevision &&
                        cur.isLoggedIn &&
                        likedSongIdsRequestToken.get() == idsToken &&
                        (currentAuthRevision?.invoke()?.let { it == expectedAuthRevision } ?: true)
                    ) {
                        cur.copy(
                            likedSongIds = (cur.likedSongIds + ids).toImmutableSet(),
                            hasLoadedLikedSongIds = true,
                        )
                    } else {
                        cur
                    }
                }
            }
        }
        likedSongIdsJob = job
    }

    fun cancelPageJob() {
        requestToken.incrementAndGet()
        activeJob?.cancel()
        activeJob = null
        updateState { state ->
            if (state.isLoadingLikedSongs) state.copy(isLoadingLikedSongs = false) else state
        }
    }

    fun cancelAll() {
        // Bump tokens before cancelling so in-flight or pre-body completion handlers treat themselves as stale.
        requestToken.incrementAndGet()
        likedSongIdsRequestToken.incrementAndGet()
        activeJob?.cancel()
        activeJob = null
        likedSongIdsJob?.cancel()
        likedSongIdsJob = null
    }

    private fun clearLoadingIfCurrent(serverId: ServerId, token: Long) {
        if (requestToken.get() != token) return
        updateState { state ->
            if (state.serverId == serverId && state.isLoadingLikedSongs) {
                state.copy(isLoadingLikedSongs = false)
            } else {
                state
            }
        }
    }

    private fun loadPage(
        serverId: ServerId,
        page: Int,
        expectedAuthRevision: Long,
        registry: SourceRegistry,
        force: Boolean,
    ) {
        val epoch = sessionCoordinator.currentEpoch()
        if (!force && activeJob?.isActive == true) return
        val token = requestToken.incrementAndGet()
        if (force) activeJob?.cancel()
        val hasHydrated = page == 1 && readState().let {
            it.serverId == serverId && it.authRevision == expectedAuthRevision && it.likedSongs.isNotEmpty()
        }
        updateState { cur ->
            if (cur.serverId == serverId &&
                cur.authRevision == expectedAuthRevision &&
                cur.isLoggedIn &&
                requestToken.get() == token
            ) {
                cur.copy(
                    isLoadingLikedSongs = !hasHydrated || cur.isLoadingLikedSongs,
                    likedSongsError = null,
                    likedSongsRemediation = null,
                )
            } else {
                cur
            }
        }
        val job = scope.launch {
            try {
                val res = runSuspendCatching {
                    registry.getUserLikedSongs(serverId, page = page).getOrThrow()
                }
                if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@launch
                if (requestToken.get() != token) return@launch
                if (currentAuthRevision?.invoke()?.let { it != expectedAuthRevision } == true) return@launch
                res.onSuccess { pageResult ->
                    val savedAt = if (page == 1) clockMs() else null
                    var didCommit = false
                    updateState { cur ->
                        if (cur.serverId == serverId &&
                            cur.authRevision == expectedAuthRevision &&
                            cur.isLoggedIn &&
                            requestToken.get() == token &&
                            (currentAuthRevision?.invoke()?.let { it == expectedAuthRevision } ?: true)
                        ) {
                            didCommit = true
                            cur.mergeLikedSongsPage(pageResult, savedAtEpochMs = savedAt)
                        } else {
                            didCommit = false
                            cur
                        }
                    }
                    if (page == 1 &&
                        didCommit &&
                        sessionCoordinator.isSessionCurrent(epoch, serverId) &&
                        requestToken.get() == token &&
                        readState().let {
                            it.serverId == serverId &&
                                it.authRevision == expectedAuthRevision &&
                                it.isLoggedIn
                        } &&
                        (currentAuthRevision?.invoke()?.let { it == expectedAuthRevision } ?: true)
                    ) {
                        snapshotStorage?.let { storage ->
                            runSuspendCatching { storage.saveUserLikedSongsSnapshot(serverId, pageResult) }
                        }
                    }
                }.onFailure { err ->
                    updateState { cur ->
                        if (cur.serverId == serverId &&
                            cur.authRevision == expectedAuthRevision &&
                            cur.isLoggedIn &&
                            requestToken.get() == token &&
                            (currentAuthRevision?.invoke()?.let { it == expectedAuthRevision } ?: true)
                        ) {
                            cur.copy(
                                isLoadingLikedSongs = false,
                                likedSongsError = ErrorMessages.formatDetailLoadError(err, getString),
                                likedSongsRemediation = resolvePluginErrorRemediation(err),
                            )
                        } else {
                            cur
                        }
                    }
                }
            } finally {
                clearLoadingIfCurrent(serverId, token)
            }
        }
        // Guarantees loading flag cleanup even if the job is cancelled before its coroutine body starts.
        job.invokeOnCompletion {
            clearLoadingIfCurrent(serverId, token)
        }
        activeJob = job
    }
}
