package com.amplayer.navidrome.backup

import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.network.ServerBackupEntry
import com.amplayer.navidrome.core.network.ServerRepository
import com.amplayer.navidrome.core.network.tls.TofuCertificateRegistry
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.migration.LegacyMigrationIdMapper
import com.amplayer.navidrome.migration.LegacySubsonicMigrationPayloadBuilder
import com.amplayer.navidrome.migration.NAVIDROME_PACKAGE_ID

internal data class LegacySubsonicRestoreResult(
    val migratedServerIds: Map<ServerId, ServerId> = emptyMap(),
    val migratedServerNames: List<String> = emptyList(),
    val deferredServerNames: List<String> = emptyList(),
    val activatedPluginServerId: ServerId? = null,
)

/**
 * Restores legacy v1–v5 `SUBSONIC` server entries directly into `weilox.navidrome` multi-instance
 * plugin instances when the Navidrome plugin package is installed, or defers them cleanly without
 * blocking theme/audio/local-folder/other-plugin restoration when the plugin is absent.
 */
internal object BackupLegacySubsonicRestoreHelper {

    fun isNavidromePluginInstalled(pluginManager: PluginManager?): Boolean {
        if (pluginManager == null) return false
        if (pluginManager.installedPackages.value.any { it.packageId == NAVIDROME_PACKAGE_ID }) {
            return true
        }
        return pluginManager.installedPlugins.value.any { it.packageId == NAVIDROME_PACKAGE_ID }
    }

    suspend fun restoreLegacySubsonicServers(
        legacyEntries: List<ServerBackupEntry>,
        pluginManager: PluginManager?,
        serverRepository: ServerRepository,
        tofuCertificateRegistry: TofuCertificateRegistry?,
    ): LegacySubsonicRestoreResult {
        if (legacyEntries.isEmpty()) return LegacySubsonicRestoreResult()

        if (!isNavidromePluginInstalled(pluginManager)) {
            return LegacySubsonicRestoreResult(
                deferredServerNames = legacyEntries.map { it.config.name },
            )
        }

        val manager = requireNotNull(pluginManager)
        val migratedIds = LinkedHashMap<ServerId, ServerId>(legacyEntries.size)
        val migratedNames = ArrayList<String>(legacyEntries.size)
        var activatedId: ServerId? = null

        for (entry in legacyEntries) {
            val config = entry.config
            val instanceId = LegacyMigrationIdMapper.deterministicInstanceId(config.id)
            val targetServerId = ServerId.forPluginInstance(NAVIDROME_PACKAGE_ID, instanceId)
            val scopeKey = requireNotNull(targetServerId.pluginScopeKeyOrNull)
            val builtPayload = LegacySubsonicMigrationPayloadBuilder.build(config, entry.credential)

            val existing = manager.installedPlugins.value.firstOrNull { it.pluginId == scopeKey }
            if (existing != null) {
                manager.saveUserVariables(scopeKey, builtPayload.userVariables).getOrThrow()
            } else {
                manager.createInstance(
                    packageId = NAVIDROME_PACKAGE_ID,
                    instanceName = config.name,
                    instanceId = instanceId,
                    initialUserVariables = builtPayload.userVariables,
                ).getOrThrow()
            }

            tofuCertificateRegistry?.updateEndpointPins(targetServerId, builtPayload.resolvedEndpoints)
            serverRepository.savePluginServer(
                serverId = targetServerId,
                name = config.name,
                activateImmediately = config.isActive,
            ).getOrThrow()
            if (config.isActive) {
                activatedId = targetServerId
            }

            migratedIds[config.id] = targetServerId
            migratedNames += config.name
        }

        if (activatedId != null) {
            serverRepository.setActiveServer(activatedId)
        }

        return LegacySubsonicRestoreResult(
            migratedServerIds = migratedIds,
            migratedServerNames = migratedNames,
            activatedPluginServerId = activatedId,
        )
    }

    /**
     * Resolves the destination [ServerId] for a restored listening profile, supporting direct
     * legacy-to-Navidrome-plugin remaps from this restore pass as well as cross-device canonical
     * key matching against already-installed `ENDPOINT_LIST` plugin instances.
     */
    fun resolveListeningProfileTarget(
        profile: ValidatedListeningProfile,
        availableServers: List<ServerConfig>,
        migratedLegacyServerIds: Map<ServerId, ServerId>,
        pluginCanonicalKeysByServerId: Map<ServerId, Set<String>>,
    ): ServerId? {
        profile.serverId?.let { oldId ->
            migratedLegacyServerIds[oldId]?.let { return it }
        }
        BackupManager.resolveListeningProfileTargetServerId(
            profile = profile,
            targetServers = availableServers,
        )?.let { return it }

        val key = profile.canonicalServerKey ?: return null
        return pluginCanonicalKeysByServerId.entries
            .firstOrNull { (_, keys) -> key in keys }
            ?.key
    }
}
