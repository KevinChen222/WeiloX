package com.amplayer.navidrome.core.pluginruntime.manager

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.network.ServerEndpointResolver
import com.amplayer.navidrome.core.network.budget.PerSourceTrafficBudget
import com.amplayer.navidrome.core.network.budget.SourceBudgetPolicy
import com.amplayer.navidrome.core.network.tls.TofuCertificateRegistry
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpProxy
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.PluginEffectiveNetworkPolicyRegistry
import com.amplayer.navidrome.core.source.PluginEndpointListCodec
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Production [PluginInstanceNetworkRegistrar] synchronizing per-instance TOFU certificate pins,
 * multi-endpoint routing tables, dynamic host allowlists, and cross-channel traffic budgets.
 */
class DefaultPluginInstanceNetworkRegistrar(
    private val certificateRegistry: TofuCertificateRegistry,
    private val endpointResolver: ServerEndpointResolver,
    private val httpProxy: PluginHttpProxy,
    private val effectivePolicyRegistry: PluginEffectiveNetworkPolicyRegistry,
    private val perSourceTrafficBudget: PerSourceTrafficBudget,
) : PluginInstanceNetworkRegistrar {

    override fun onInstanceRegisteredOrUpdated(
        plugin: InstalledPlugin,
        userVariables: Map<String, String>,
    ) {
        val endpointConfig = PluginEndpointListCodec.extractConfigFromVariables(plugin.authSpec, userVariables)
        val hosts = endpointConfig?.let {
            PluginEndpointListCodec.extractExactHosts(it, enabledOnly = false)
        }.orEmpty()
        val effectivePolicy = plugin.networkPolicy.resolveEffectiveForInstance(hosts)

        certificateRegistry.updateEndpointPins(plugin.serverId, endpointConfig?.endpoints.orEmpty())
        if (endpointConfig != null) {
            endpointResolver.registerEndpoints(plugin.serverId, endpointConfig)
        } else {
            endpointResolver.unregisterEndpoints(plugin.serverId)
        }
        httpProxy.updatePluginEffectiveNetworkPolicy(plugin.pluginId, effectivePolicy)
        effectivePolicyRegistry.update(plugin.pluginId, effectivePolicy)
        perSourceTrafficBudget.configure(
            plugin.serverId,
            SourceBudgetPolicy(
                maxConcurrent = plugin.requestPolicy.normalized().effectiveMaxConcurrentRequests,
            ),
        )
    }

    override fun onInstanceRemoved(
        pluginScopeKey: String,
        serverId: ServerId,
    ) {
        certificateRegistry.removeEndpointPins(serverId)
        endpointResolver.unregisterEndpoints(serverId)
        httpProxy.removePluginEffectiveNetworkPolicy(pluginScopeKey)
        effectivePolicyRegistry.remove(pluginScopeKey)
        perSourceTrafficBudget.remove(serverId)
    }

    override fun observeRouteChanges(
        scope: CoroutineScope,
        onRouteChanged: (ServerId) -> Unit,
    ) {
        scope.launch {
            val lastRouteByServer = ConcurrentHashMap<ServerId, Pair<String?, String?>>()
            endpointResolver.routeRuntimeStates.collect { states ->
                val activePluginServers = HashSet<ServerId>()
                for ((serverId, state) in states) {
                    if (!serverId.isPluginId) continue
                    activePluginServers.add(serverId)
                    val current = state.selectedEndpointId to state.activeEndpointId
                    val previous = lastRouteByServer.put(serverId, current)
                    if (previous != null && previous != current) {
                        onRouteChanged(serverId)
                    }
                }
                lastRouteByServer.keys.retainAll(activePluginServers)
            }
        }
    }
}
