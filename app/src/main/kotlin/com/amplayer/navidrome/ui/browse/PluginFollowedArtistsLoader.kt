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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Manages paginated followed-artists loading, SWR page-1 disk snapshot persistence, and
 * session/token/auth-revision writeback guards for an active `plugin:*` source.
 */
internal class PluginFollowedArtistsLoader(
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
    private val failureBackoff = PluginLoaderFailureBackoff()

    fun ensureLoaded(force: Boolean = false) {
        val server = activeServer.value?.takeIf { it.isPlugin } ?: return
        val registry = sourceRegistry ?: return
        val state = readState()
        if (state.serverId != server.id || !state.isLoggedIn || !state.capabilities.supportsUserFollowedArtists) return
        if (force) {
            failureBackoff.clear()
        } else {
            val nowMs = clockMs()
            val favTtlMs = CacheRuntimePolicy.ttlMs(CacheResourceKind.FAVORITES_AND_PLAYLISTS)
            if (state.isFollowedArtistsFresh(nowMs, favTtlMs) ||
                state.isLoadingArtists ||
                failureBackoff.isCoolingDown(server.id, state.authRevision, nowMs)
            ) {
                return
            }
        }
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
        if (state.serverId != server.id || !state.isLoggedIn || !state.capabilities.supportsUserFollowedArtists) return
        if (state.isLoadingArtists || state.artistsEnd || state.artistsPage <= 0) return
        loadPage(
            serverId = server.id,
            page = state.artistsPage + 1,
            expectedAuthRevision = state.authRevision,
            registry = registry,
            force = false,
        )
    }

    fun cancel() {
        // Bump token before cancelling so in-flight or pre-body completion handlers treat themselves as stale.
        requestToken.incrementAndGet()
        activeJob?.cancel()
        activeJob = null
        failureBackoff.clear()
    }

    private fun clearLoadingIfCurrent(serverId: ServerId, token: Long) {
        if (requestToken.get() != token) return
        updateState { state ->
            if (state.serverId == serverId && state.isLoadingArtists) {
                state.copy(isLoadingArtists = false)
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
            it.serverId == serverId && it.authRevision == expectedAuthRevision && it.followedArtists.isNotEmpty()
        }
        updateState { cur ->
            if (cur.serverId == serverId &&
                cur.authRevision == expectedAuthRevision &&
                cur.isLoggedIn &&
                requestToken.get() == token
            ) {
                cur.copy(
                    isLoadingArtists = !hasHydrated || cur.isLoadingArtists,
                    followedArtistsError = null,
                    followedArtistsRemediation = null,
                )
            } else {
                cur
            }
        }
        val job = scope.launch {
            try {
                val res = runSuspendCatching {
                    registry.getUserFollowedArtists(serverId, page = page).getOrThrow()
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
                            cur.mergeFollowedArtistsPage(pageResult, savedAtEpochMs = savedAt)
                        } else {
                            didCommit = false
                            cur
                        }
                    }
                    if (page == 1 && didCommit) {
                        failureBackoff.clear()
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
                            runSuspendCatching { storage.saveUserFollowedArtistsSnapshot(serverId, pageResult) }
                        }
                    }
                }.onFailure { err ->
                    var didRecordError = false
                    updateState { cur ->
                        if (cur.serverId == serverId &&
                            cur.authRevision == expectedAuthRevision &&
                            cur.isLoggedIn &&
                            requestToken.get() == token &&
                            (currentAuthRevision?.invoke()?.let { it == expectedAuthRevision } ?: true)
                        ) {
                            didRecordError = true
                            cur.copy(
                                isLoadingArtists = false,
                                followedArtistsError = ErrorMessages.formatDetailLoadError(err, getString),
                                followedArtistsRemediation = resolvePluginErrorRemediation(err),
                            )
                        } else {
                            didRecordError = false
                            cur
                        }
                    }
                    if (page == 1 && didRecordError) {
                        failureBackoff.recordFailure(serverId, expectedAuthRevision, clockMs())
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
