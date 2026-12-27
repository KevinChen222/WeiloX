package com.amplayer.navidrome.core.playback.cache

import androidx.media3.common.util.UnstableApi
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.PluginManager
import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Observes plugin authentication, account-scope transitions, and removals so the isolated
 * [EncryptedSegmentCacheController] and [NextTrackDrmPrewarmer] automatically purge stale
 * ciphertext segments on logout, account switch, or uninstall without wiping a signed-in user's
 * segments during normal cold-start auth hydration.
 */
@UnstableApi
internal class EncryptedSegmentCacheLifecycleObserver(
    private val controller: EncryptedSegmentCacheController,
    private val drmPrewarmer: NextTrackDrmPrewarmer? = null,
    installedPluginsFlow: StateFlow<List<InstalledPlugin>>? = null,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    externalScope: CoroutineScope? = null,
) : Closeable {

    private data class ObservedScope(
        val loggedIn: Boolean,
        val accountScopeHash: String,
    )

    private val ownsScope = externalScope == null
    private val scope = externalScope ?: CoroutineScope(SupervisorJob() + ioDispatcher)
    private val observedByServer = ConcurrentHashMap<ServerId, ObservedScope>()
    private var observerJob: Job? = null

    init {
        if (installedPluginsFlow != null) {
            seedInitialScopes(installedPluginsFlow.value)
            observerJob = scope.launch {
                installedPluginsFlow.collect { plugins ->
                    reconcileInstalledPlugins(plugins)
                }
            }
        }
    }

    private fun seedInitialScopes(plugins: List<InstalledPlugin>) {
        for (plugin in plugins) {
            observedByServer[plugin.serverId] = ObservedScope(
                loggedIn = plugin.authState.loggedIn,
                accountScopeHash = EncryptedHlsSegmentCacheKeyFactory.computeAccountScopeHash(plugin.authState),
            )
        }
    }

    internal suspend fun reconcileInstalledPlugins(plugins: List<InstalledPlugin>) {
        val currentIds = HashSet<ServerId>(plugins.size)
        for (plugin in plugins) {
            val serverId = plugin.serverId
            currentIds.add(serverId)
            val next = ObservedScope(
                loggedIn = plugin.authState.loggedIn,
                accountScopeHash = EncryptedHlsSegmentCacheKeyFactory.computeAccountScopeHash(plugin.authState),
            )
            val previous = observedByServer.put(serverId, next) ?: continue
            when {
                // Explicit logout: purge the entire server bucket and release any prewarmed DRM slot.
                previous.loggedIn && !next.loggedIn -> {
                    drmPrewarmer?.releaseForServer(serverId, "logout")
                    controller.clearServer(serverId)
                }
                // Account switch (or provisional guest -> concrete account): purge the previous scope
                // while leaving the newly active account's bucket intact.
                previous.accountScopeHash != next.accountScopeHash -> {
                    drmPrewarmer?.releaseForServer(serverId, "account_scope_changed")
                    controller.clearScope(serverId, previous.accountScopeHash)
                }
            }
        }

        val removedServers = observedByServer.keys.filter { it !in currentIds }
        for (removed in removedServers) {
            observedByServer.remove(removed)
            drmPrewarmer?.releaseForServer(removed, "plugin_removed")
            controller.clearServer(removed)
        }
    }

    internal fun ensureStarted() {
        // Instantiating this observer starts installedPlugins collection in init.
    }

    override fun close() {
        observerJob?.cancel()
        observerJob = null
        if (ownsScope) {
            scope.cancel()
        }
    }

    companion object {
        fun resolveAccountScopeHash(
            pluginManager: PluginManager?,
            serverId: ServerId,
        ): String {
            val plugin = pluginManager?.installedPlugins?.value?.firstOrNull { it.serverId == serverId }
            return EncryptedHlsSegmentCacheKeyFactory.computeAccountScopeHash(plugin?.authState)
        }
    }
}
