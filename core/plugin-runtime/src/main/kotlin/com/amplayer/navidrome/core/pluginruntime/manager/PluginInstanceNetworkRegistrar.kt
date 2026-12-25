package com.amplayer.navidrome.core.pluginruntime.manager

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.InstalledPlugin
import kotlinx.coroutines.CoroutineScope

/**
 * Host lifecycle callback keeping per-instance network state (TOFU certificate pins, endpoint
 * routing tables, cross-channel traffic budgets, and dynamic host allowlists) synchronized with
 * plugin instance registration, upgrades, variable edits, and removal.
 */
interface PluginInstanceNetworkRegistrar {
    /**
     * Synchronizes host network state for [plugin] using its current decrypted [userVariables].
     * Invoked on boot hydration, install/upgrade, instance creation, and user-variable updates.
     */
    fun onInstanceRegisteredOrUpdated(
        plugin: InstalledPlugin,
        userVariables: Map<String, String>,
    )

    /**
     * Clears host network state when a plugin instance is deleted or its package is uninstalled.
     */
    fun onInstanceRemoved(
        pluginScopeKey: String,
        serverId: ServerId,
    )

    /**
     * Optional observer notifying [onRouteChanged] whenever a registered plugin instance switches
     * active/selected endpoints so per-server derived URL caches (e.g. cover art) invalidate.
     */
    fun observeRouteChanges(
        scope: CoroutineScope,
        onRouteChanged: (ServerId) -> Unit,
    ) = Unit
}

object NoOpPluginInstanceNetworkRegistrar : PluginInstanceNetworkRegistrar {
    override fun onInstanceRegisteredOrUpdated(
        plugin: InstalledPlugin,
        userVariables: Map<String, String>,
    ) = Unit

    override fun onInstanceRemoved(
        pluginScopeKey: String,
        serverId: ServerId,
    ) = Unit
}
