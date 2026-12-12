package com.amplayer.navidrome.ui.plugin

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.subsonic.ServerRepository
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import com.amplayer.navidrome.util.runCatchingCancellable
import java.util.Optional
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Host-process singleton keeping [ServerRepository] `ServerKind.PLUGIN` entries reconciled with
 * enabled primary plugins in [PluginManager.installedPlugins], including pruning orphaned plugin
 * server entries whose plugin is missing or disabled.
 *
 * Started strictly from `AmPlayerApp.onCreate()` after the `Process.isIsolated()` guard so the
 * `:source_sandbox` isolated process never touches DataStore or Hilt singletons.
 */
@Singleton
class PluginServerSyncBridge internal constructor(
    private val pluginManager: PluginManager?,
    private val serverRepository: ServerRepository,
    private val sessionCoordinator: ServerSessionCoordinator,
    externalScope: CoroutineScope? = null,
) {
    @Inject
    constructor(
        optionalPluginManager: Optional<PluginManager>,
        serverRepository: ServerRepository,
        sessionCoordinator: ServerSessionCoordinator,
    ) : this(
        pluginManager = optionalPluginManager.orElse(null),
        serverRepository = serverRepository,
        sessionCoordinator = sessionCoordinator,
    )

    private val scope: CoroutineScope = externalScope ?: CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val started = AtomicBoolean(false)
    private var collectJob: Job? = null

    fun start() {
        val manager = pluginManager ?: return
        if (!started.compareAndSet(false, true)) return
        collectJob = scope.launch {
            manager.installedPlugins.collect { plugins ->
                reconcile(plugins)
            }
        }
    }

    internal suspend fun reconcile(plugins: List<InstalledPlugin>) {
        val currentServers = runCatchingCancellable { serverRepository.servers.first() }
            .getOrElse { return }
        val existingById = currentServers.associateBy { it.id }
        val validPrimaryIds = HashSet<ServerId>()

        for (plugin in plugins) {
            if (!plugin.isPrimarySource || !plugin.enabled) continue
            validPrimaryIds += plugin.serverId
            val existing = existingById[plugin.serverId]
            if (existing == null || existing.name != plugin.name) {
                runCatchingCancellable {
                    serverRepository.savePluginServer(
                        serverId = plugin.serverId,
                        name = plugin.name,
                        activateImmediately = false,
                    )
                }
            }
        }

        val orphanPluginServers = currentServers.filter { server ->
            server.isPlugin && server.id !in validPrimaryIds
        }
        if (orphanPluginServers.isEmpty()) return

        for (orphan in orphanPluginServers) {
            val latestServers = runCatchingCancellable { serverRepository.servers.first() }
                .getOrDefault(currentServers)
            if (latestServers.none { it.id == orphan.id }) continue
            val activeId = runCatchingCancellable { serverRepository.activeServer.first()?.id }
                .getOrNull()
            if (activeId == orphan.id) {
                val fallback = latestServers.firstOrNull { candidate ->
                    candidate.id != orphan.id && (!candidate.isPlugin || candidate.id in validPrimaryIds)
                }?.id
                sessionCoordinator.prepareSwitch(fallback)
            }
            runCatchingCancellable { serverRepository.deleteServer(orphan.id) }
        }
    }
}
