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
 * Manages paginated subscribed-podcasts loading, tracked episode-resume map reloads, SWR page-1
 * disk snapshot persistence, and session/token/auth-revision writeback guards for an active
 * `plugin:*` source.
 */
internal class PluginSubscribedPodcastsLoader(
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
    private var episodeResumeJob: Job? = null
    private val episodeResumeRequestToken = AtomicLong(0L)

    fun ensureLoaded(force: Boolean = false) {
        val server = activeServer.value?.takeIf { it.isPlugin } ?: return
        val registry = sourceRegistry ?: return
        val state = readState()
        if (state.serverId != server.id || !state.capabilities.supportsUserSubscribedPodcasts) return
        if (state.supportsUserAuth && !state.isLoggedIn) return
        val favTtlMs = CacheRuntimePolicy.ttlMs(CacheResourceKind.FAVORITES_AND_PLAYLISTS)
        if (!force && (state.isSubscribedPodcastsFresh(clockMs(), favTtlMs) || state.isLoadingSubscribedPodcasts)) return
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
        if (state.serverId != server.id || !state.capabilities.supportsUserSubscribedPodcasts) return
        if (state.supportsUserAuth && !state.isLoggedIn) return
        if (state.isLoadingSubscribedPodcasts || state.subscribedPodcastsEnd || state.subscribedPodcastsPage <= 0) return
        loadPage(
            serverId = server.id,
            page = state.subscribedPodcastsPage + 1,
            expectedAuthRevision = state.authRevision,
            registry = registry,
            force = false,
        )
    }

    fun refreshEpisodeResumeMapFromStorage(serverId: ServerId) {
        val storage = snapshotStorage ?: return
        if (!serverId.isPluginId) return
        val state = readState()
        if (state.serverId != serverId) return
        val epoch = sessionCoordinator.currentEpoch()
        val expectedAuthRevision = state.authRevision
        val resumeToken = episodeResumeRequestToken.incrementAndGet()
        episodeResumeJob?.cancel()
        episodeResumeJob = scope.launch {
            val resumeMap = runSuspendCatching {
                storage.loadEpisodeResumeMap(serverId)
            }.getOrNull().orEmpty()
            if (resumeMap.isEmpty()) return@launch
            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@launch
            if (episodeResumeRequestToken.get() != resumeToken) return@launch
            if (currentAuthRevision?.invoke()?.let { it != expectedAuthRevision } == true) return@launch
            updateState { cur ->
                if (cur.serverId == serverId &&
                    cur.authRevision == expectedAuthRevision &&
                    episodeResumeRequestToken.get() == resumeToken &&
                    (currentAuthRevision?.invoke()?.let { it == expectedAuthRevision } ?: true)
                ) {
                    cur.withEpisodeResumeMapMerged(resumeMap)
                } else {
                    cur
                }
            }
        }
    }

    fun cancelAll() {
        // Bump tokens before cancelling so in-flight or pre-body completion handlers treat themselves as stale.
        requestToken.incrementAndGet()
        episodeResumeRequestToken.incrementAndGet()
        activeJob?.cancel()
        activeJob = null
        episodeResumeJob?.cancel()
        episodeResumeJob = null
    }

    private fun clearLoadingIfCurrent(serverId: ServerId, token: Long) {
        if (requestToken.get() != token) return
        updateState { state ->
            if (state.serverId == serverId && state.isLoadingSubscribedPodcasts) {
                state.copy(isLoadingSubscribedPodcasts = false)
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
            it.serverId == serverId && it.authRevision == expectedAuthRevision && it.subscribedPodcasts.isNotEmpty()
        }
        updateState { cur ->
            if (cur.serverId == serverId &&
                cur.authRevision == expectedAuthRevision &&
                (!cur.supportsUserAuth || cur.isLoggedIn) &&
                requestToken.get() == token
            ) {
                cur.copy(
                    isLoadingSubscribedPodcasts = !hasHydrated || cur.isLoadingSubscribedPodcasts,
                    subscribedPodcastsError = null,
                    subscribedPodcastsRemediation = null,
                )
            } else {
                cur
            }
        }
        val job = scope.launch {
            try {
                val res = runSuspendCatching {
                    registry.getUserSubscribedPodcasts(serverId, page = page).getOrThrow()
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
                            (!cur.supportsUserAuth || cur.isLoggedIn) &&
                            requestToken.get() == token &&
                            (currentAuthRevision?.invoke()?.let { it == expectedAuthRevision } ?: true)
                        ) {
                            didCommit = true
                            cur.mergeSubscribedPodcastsPage(pageResult, savedAtEpochMs = savedAt)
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
                                (!it.supportsUserAuth || it.isLoggedIn)
                        } &&
                        (currentAuthRevision?.invoke()?.let { it == expectedAuthRevision } ?: true)
                    ) {
                        snapshotStorage?.let { storage ->
                            runSuspendCatching { storage.saveUserSubscribedPodcastsSnapshot(serverId, pageResult) }
                        }
                    }
                }.onFailure { err ->
                    updateState { cur ->
                        if (cur.serverId == serverId &&
                            cur.authRevision == expectedAuthRevision &&
                            (!cur.supportsUserAuth || cur.isLoggedIn) &&
                            requestToken.get() == token &&
                            (currentAuthRevision?.invoke()?.let { it == expectedAuthRevision } ?: true)
                        ) {
                            cur.copy(
                                isLoadingSubscribedPodcasts = false,
                                subscribedPodcastsError = ErrorMessages.formatDetailLoadError(err, getString),
                                subscribedPodcastsRemediation = resolvePluginErrorRemediation(err),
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
