package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.PluginLibrarySectionSpec
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import com.amplayer.navidrome.ui.common.ErrorMessages
import com.amplayer.navidrome.ui.plugin.PluginLibraryState
import com.amplayer.navidrome.ui.plugin.resolvePluginErrorRemediation
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Manages per-section paginated custom library loading with thread-safe job/token tracking and
 * session/auth-revision writeback guards for an active `plugin:*` source.
 */
internal class PluginCustomSectionsLoader(
    private val scope: CoroutineScope,
    private val activeServer: StateFlow<ServerConfig?>,
    private val sessionCoordinator: ServerSessionCoordinator,
    private val sourceRegistry: SourceRegistry?,
    private val readState: () -> PluginLibraryState,
    private val updateState: ((PluginLibraryState) -> PluginLibraryState) -> Unit,
    private val getString: (Int, Array<out Any>) -> String,
    private val currentAuthRevision: (() -> Long?)? = null,
) {
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val requestTokens = ConcurrentHashMap<String, AtomicLong>()

    fun ensureLoaded(
        section: PluginLibrarySectionSpec,
        force: Boolean = false,
    ) {
        val server = activeServer.value?.takeIf { it.isPlugin } ?: return
        val registry = sourceRegistry ?: return
        val state = readState()
        if (state.serverId != server.id) return
        if (section.requiresAuth && state.supportsUserAuth && !state.isLoggedIn) return
        val existing = state.customSectionState(section.id)
        if (!force && (existing.page > 0 || existing.isLoading)) return
        loadPage(
            serverId = server.id,
            section = section,
            page = 1,
            expectedAuthRevision = state.authRevision,
            registry = registry,
            force = force,
        )
    }

    fun loadMore(section: PluginLibrarySectionSpec) {
        val server = activeServer.value?.takeIf { it.isPlugin } ?: return
        val registry = sourceRegistry ?: return
        val state = readState()
        if (state.serverId != server.id) return
        if (section.requiresAuth && state.supportsUserAuth && !state.isLoggedIn) return
        val existing = state.customSectionState(section.id)
        if (existing.isLoading || existing.isEnd || existing.page <= 0) return
        loadPage(
            serverId = server.id,
            section = section,
            page = existing.page + 1,
            expectedAuthRevision = state.authRevision,
            registry = registry,
            force = false,
        )
    }

    fun cancelAll() {
        // Bump every section token before cancelling so in-flight or pre-body completions treat themselves as stale.
        requestTokens.values.forEach { it.incrementAndGet() }
        val snapshot = activeJobs.values.toList()
        activeJobs.clear()
        snapshot.forEach { it.cancel() }
    }

    private fun nextToken(sectionId: String): Long =
        requestTokens.computeIfAbsent(sectionId) { AtomicLong(0L) }.incrementAndGet()

    private fun isCurrentToken(sectionId: String, token: Long): Boolean =
        requestTokens[sectionId]?.get() == token

    private fun clearLoadingIfCurrent(serverId: ServerId, sectionId: String, token: Long) {
        if (!isCurrentToken(sectionId, token)) return
        updateState { state ->
            if (state.serverId == serverId && state.customSections[sectionId]?.isLoading == true) {
                state.withCustomSectionLoading(sectionId, false)
            } else {
                state
            }
        }
    }

    private fun loadPage(
        serverId: ServerId,
        section: PluginLibrarySectionSpec,
        page: Int,
        expectedAuthRevision: Long,
        registry: SourceRegistry,
        force: Boolean,
    ) {
        val epoch = sessionCoordinator.currentEpoch()
        val existingJob = activeJobs[section.id]
        if (!force && existingJob?.isActive == true) return
        val token = nextToken(section.id)
        if (force) existingJob?.cancel()
        updateState { cur ->
            if (cur.serverId == serverId &&
                cur.authRevision == expectedAuthRevision &&
                (!section.requiresAuth || !cur.supportsUserAuth || cur.isLoggedIn) &&
                isCurrentToken(section.id, token)
            ) {
                cur.withCustomSectionLoading(section.id, true)
            } else {
                cur
            }
        }
        val job = scope.launch {
            try {
                val res = runSuspendCatching {
                    registry.getLibrarySectionItems(serverId, section, page = page).getOrThrow()
                }
                if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@launch
                if (!isCurrentToken(section.id, token)) return@launch
                if (currentAuthRevision?.invoke()?.let { it != expectedAuthRevision } == true) return@launch
                res.onSuccess { pageResult ->
                    updateState { cur ->
                        if (cur.serverId == serverId &&
                            cur.authRevision == expectedAuthRevision &&
                            (!section.requiresAuth || !cur.supportsUserAuth || cur.isLoggedIn) &&
                            isCurrentToken(section.id, token) &&
                            (currentAuthRevision?.invoke()?.let { it == expectedAuthRevision } ?: true)
                        ) {
                            cur.mergeCustomSectionPage(section, pageResult)
                        } else {
                            cur
                        }
                    }
                }.onFailure { err ->
                    updateState { cur ->
                        if (cur.serverId == serverId &&
                            cur.authRevision == expectedAuthRevision &&
                            (!section.requiresAuth || !cur.supportsUserAuth || cur.isLoggedIn) &&
                            isCurrentToken(section.id, token) &&
                            (currentAuthRevision?.invoke()?.let { it == expectedAuthRevision } ?: true)
                        ) {
                            cur.withCustomSectionError(
                                sectionId = section.id,
                                message = ErrorMessages.formatDetailLoadError(err, getString),
                                remediation = resolvePluginErrorRemediation(err),
                            )
                        } else {
                            cur
                        }
                    }
                }
            } finally {
                clearLoadingIfCurrent(serverId, section.id, token)
            }
        }
        if (isCurrentToken(section.id, token)) {
            activeJobs[section.id] = job
        } else {
            job.cancel()
        }
        // Guarantees map and loading-flag cleanup even if the job is cancelled before its coroutine body starts.
        job.invokeOnCompletion {
            activeJobs.remove(section.id, job)
            clearLoadingIfCurrent(serverId, section.id, token)
        }
    }
}
