package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.ui.RouteDetailStateCache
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
 * Manages paginated recommended-podcasts loading and session/token/auth-revision writeback guards
 * for an active `plugin:*` source without disk snapshot persistence or login gating.
 */
internal class PluginRecommendPodcastsLoader(
    private val scope: CoroutineScope,
    private val activeServer: StateFlow<ServerConfig?>,
    private val sessionCoordinator: ServerSessionCoordinator,
    private val sourceRegistry: SourceRegistry?,
    private val readState: () -> PluginLibraryState,
    private val updateState: ((PluginLibraryState) -> PluginLibraryState) -> Unit,
    private val getString: (Int, Array<out Any>) -> String,
    private val currentAuthRevision: (() -> Long?)? = null,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private var activeJob: Job? = null
    private val requestToken = AtomicLong(0L)
    private val freshnessIndex = PluginSwrTimestampIndex<PluginListSwrKey>(clockMs = clockMs)

    fun ensureLoaded(force: Boolean = false) {
        val server = activeServer.value?.takeIf { it.isPlugin } ?: return
        val registry = sourceRegistry ?: return
        val state = readState()
        if (state.serverId != server.id || !state.capabilities.supportsRecommendPodcasts) return
        if (!force && (state.isLoadingRecommendPodcasts || activeJob?.isActive == true)) return
        val swrKey = PluginListSwrKey(server.id, state.authRevision, state.isLoggedIn, RECOMMEND_PODCASTS_LIST_ID)
        if (!force && state.recommendPodcastsPage > 0) {
            if (state.recommendPodcastsPage > 1 ||
                freshnessIndex.isFresh(swrKey, freshTtlMs = RouteDetailStateCache.FRESH_TTL_MS)
            ) {
                return
            }
        }
        loadPage(
            serverId = server.id,
            page = 1,
            expectedAuthRevision = state.authRevision,
            expectedLoggedIn = state.isLoggedIn,
            registry = registry,
            force = force,
        )
    }

    fun loadMore() {
        val server = activeServer.value?.takeIf { it.isPlugin } ?: return
        val registry = sourceRegistry ?: return
        val state = readState()
        if (state.serverId != server.id || !state.capabilities.supportsRecommendPodcasts) return
        if (state.isLoadingRecommendPodcasts || state.recommendPodcastsEnd || state.recommendPodcastsPage <= 0) return
        loadPage(
            serverId = server.id,
            page = state.recommendPodcastsPage + 1,
            expectedAuthRevision = state.authRevision,
            expectedLoggedIn = state.isLoggedIn,
            registry = registry,
            force = false,
        )
    }

    fun cancel() {
        // Bump token before cancelling so in-flight or pre-body completion handlers treat themselves as stale.
        requestToken.incrementAndGet()
        activeJob?.cancel()
        activeJob = null
        freshnessIndex.clear()
    }

    private fun clearLoadingIfCurrent(serverId: ServerId, token: Long) {
        if (requestToken.get() != token) return
        updateState { state ->
            if (state.serverId == serverId && state.isLoadingRecommendPodcasts) {
                state.copy(isLoadingRecommendPodcasts = false)
            } else {
                state
            }
        }
    }

    private fun loadPage(
        serverId: ServerId,
        page: Int,
        expectedAuthRevision: Long,
        expectedLoggedIn: Boolean,
        registry: SourceRegistry,
        force: Boolean,
    ) {
        val epoch = sessionCoordinator.currentEpoch()
        if (!force && activeJob?.isActive == true) return
        val token = requestToken.incrementAndGet()
        if (force) activeJob?.cancel()
        val hasHydrated = page == 1 && readState().let {
            it.serverId == serverId &&
                it.authRevision == expectedAuthRevision &&
                it.recommendPodcasts.isNotEmpty()
        }
        val showLoading = page > 1 || !hasHydrated || force
        if (showLoading) {
            updateState { cur ->
                if (cur.serverId == serverId &&
                    cur.authRevision == expectedAuthRevision &&
                    requestToken.get() == token
                ) {
                    cur.copy(
                        isLoadingRecommendPodcasts = true,
                        recommendPodcastsError = null,
                        recommendPodcastsRemediation = null,
                    )
                } else {
                    cur
                }
            }
        }
        val job = scope.launch {
            try {
                val res = runSuspendCatching {
                    registry.getRecommendPodcasts(serverId, page = page).getOrThrow()
                }
                if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@launch
                if (requestToken.get() != token) return@launch
                if (currentAuthRevision?.invoke()?.let { it != expectedAuthRevision } == true) return@launch
                res.onSuccess { pageResult ->
                    var didCommit = false
                    updateState { cur ->
                        if (cur.serverId == serverId &&
                            cur.authRevision == expectedAuthRevision &&
                            requestToken.get() == token &&
                            (currentAuthRevision?.invoke()?.let { it == expectedAuthRevision } ?: true)
                        ) {
                            if (!force && page == 1 && hasHydrated && pageResult.items.isEmpty()) {
                                cur
                            } else {
                                didCommit = true
                                cur.mergeRecommendPodcastsPage(pageResult)
                            }
                        } else {
                            cur
                        }
                    }
                    if (page == 1 && didCommit) {
                        freshnessIndex.record(
                            PluginListSwrKey(serverId, expectedAuthRevision, expectedLoggedIn, RECOMMEND_PODCASTS_LIST_ID),
                        )
                    }
                }.onFailure { err ->
                    if (!force && page == 1 && hasHydrated) return@onFailure
                    updateState { cur ->
                        if (cur.serverId == serverId &&
                            cur.authRevision == expectedAuthRevision &&
                            requestToken.get() == token &&
                            (currentAuthRevision?.invoke()?.let { it == expectedAuthRevision } ?: true)
                        ) {
                            cur.copy(
                                isLoadingRecommendPodcasts = false,
                                recommendPodcastsError = ErrorMessages.formatDetailLoadError(err, getString),
                                recommendPodcastsRemediation = resolvePluginErrorRemediation(err),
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

    companion object {
        private const val RECOMMEND_PODCASTS_LIST_ID = "recommend_podcasts"
    }
}
