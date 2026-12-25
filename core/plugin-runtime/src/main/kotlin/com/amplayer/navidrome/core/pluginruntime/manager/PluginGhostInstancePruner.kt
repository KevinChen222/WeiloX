package com.amplayer.navidrome.core.pluginruntime.manager

import com.amplayer.navidrome.core.source.InstalledPlugin

/**
 * Identifies unconfigured default `inst_*` placeholder instances for multi-instance packages
 * that should be pruned once at least one configured sibling instance exists for the same package.
 */
internal object PluginGhostInstancePruner {
    private const val AUTO_INSTANCE_PREFIX = "inst_"

    fun findPrunableGhostScopeKeys(
        packageRecord: InstalledPackageRecord,
        instances: List<InstalledPlugin>,
        userVariablesLookup: (String) -> Map<String, String>,
    ): List<String> {
        if (!packageRecord.supportsMultiInstance || instances.size < 2) return emptyList()
        val ghosts = ArrayList<String>()
        var hasConfiguredSibling = false
        for (inst in instances) {
            if (isUnconfiguredGhostPlaceholder(inst, packageRecord, userVariablesLookup)) {
                ghosts.add(inst.pluginId)
            } else {
                hasConfiguredSibling = true
            }
        }
        return if (hasConfiguredSibling) ghosts else emptyList()
    }

    fun isUnconfiguredGhostPlaceholder(
        instance: InstalledPlugin,
        packageRecord: InstalledPackageRecord,
        userVariablesLookup: (String) -> Map<String, String>,
    ): Boolean {
        val instId = instance.instanceId ?: return false
        if (!instId.startsWith(AUTO_INSTANCE_PREFIX)) return false
        if (instance.authState.loggedIn) return false
        if (instance.name != packageRecord.name) return false
        val vars = userVariablesLookup(instance.pluginId)
        return vars.values.none { it.isNotBlank() }
    }
}
