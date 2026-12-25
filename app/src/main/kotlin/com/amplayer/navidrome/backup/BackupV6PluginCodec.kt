package com.amplayer.navidrome.backup

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.network.tls.TofuCertificateRegistry
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.PluginBackupEntry
import com.amplayer.navidrome.core.source.PluginEndpointListCodec
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginVariableType
import java.util.Locale
import kotlinx.serialization.Serializable

/**
 * Backup v6 per-instance plugin configuration record.
 *
 * By default exports strictly non-sensitive metadata (`endpointListJson` containing route mode,
 * endpoints, and TOFU SHA-256 fingerprints, plus non-secret declared variables such as `authMode`,
 * `username`, and `musicFolderId`). [selfHostedCredentials] is populated ONLY when the user
 * explicitly opts in via `includeSelfHostedPluginCredentials = true` AND the plugin declares an
 * `ENDPOINT_LIST` variable — cookies, `env.storage`, and third-party sessions are NEVER exported.
 */
@Serializable
data class BackupPluginInstanceConfig(
    val pluginId: String,
    val packageId: String,
    val instanceId: String? = null,
    val instanceName: String? = null,
    val endpointVariableKey: String = DEFAULT_ENDPOINT_VARIABLE_KEY,
    val endpointListJson: String? = null,
    val nonSecretVariables: Map<String, String> = emptyMap(),
    val selfHostedCredentials: Map<String, String> = emptyMap(),
) {
    override fun toString(): String =
        "BackupPluginInstanceConfig(pluginId=$pluginId, packageId=$packageId, hasCredentials=${selfHostedCredentials.isNotEmpty()})"

    companion object {
        const val DEFAULT_ENDPOINT_VARIABLE_KEY: String = "endpoints"
    }
}

/**
 * Backup v6 multi-instance plugin deduplication, strict-privacy instance config export/validation,
 * and cross-device canonical key computation.
 */
internal object BackupV6PluginCodec {
    private val ALLOWED_SELF_HOSTED_CREDENTIAL_KEYS: Set<String> = setOf("password", "apiKey")
    private val SAFE_EXACT_NON_SECRET_KEYS: Set<String> = setOf("authMode")
    private val FORBIDDEN_SECRET_SUBSTRINGS: List<String> = listOf(
        "cookie",
        "token",
        "secret",
        "password",
        "passwd",
        "apikey",
        "api_key",
        "session",
        "sabr",
        "bearer",
        "credential",
        "private",
        "storage",
        "auth",
    )

    fun isSelfHostedEndpointPlugin(plugin: InstalledPlugin): Boolean =
        plugin.authSpec.userVariables.any { it.effectiveType == PluginVariableType.ENDPOINT_LIST }

    /**
     * Deduplicates `localPackageBase64` and `localScriptSource` across sibling instances of the
     * same `packageId` so multi-instance v6 exports embed each local package body at most once.
     */
    fun deduplicateAndNormalizePluginEntries(
        entries: List<PluginBackupEntry>,
        includeLocalScripts: Boolean,
    ): List<PluginBackupEntry> {
        val seenPackageBodies = HashSet<String>(entries.size)
        return entries.map { entry ->
            val cleanPluginId = entry.pluginId.trim()
            val resolvedPackageId = entry.packageId?.trim()?.takeIf { it.isNotEmpty() }
                ?: cleanPluginId.substringBefore(ServerId.INSTANCE_SEPARATOR)
            val resolvedInstanceId = entry.instanceId?.trim()?.takeIf { it.isNotEmpty() }
                ?: cleanPluginId.substringAfter(ServerId.INSTANCE_SEPARATOR, "").takeIf { it.isNotEmpty() }
            val isMultiInstance = entry.supportsMultiInstance || resolvedInstanceId != null
            val resolvedInstanceName = entry.instanceName?.trim()?.takeIf { it.isNotEmpty() }
                ?: entry.name.trim().takeIf { isMultiInstance && it.isNotEmpty() }
            val keepLocalBody = includeLocalScripts &&
                entry.srcUrl.isNullOrBlank() &&
                seenPackageBodies.add(resolvedPackageId)

            entry.copy(
                pluginId = cleanPluginId,
                packageId = resolvedPackageId.takeIf { isMultiInstance },
                instanceId = resolvedInstanceId,
                instanceName = resolvedInstanceName,
                supportsMultiInstance = isMultiInstance,
                localScriptSource = if (keepLocalBody) entry.localScriptSource?.takeIf { it.isNotBlank() } else null,
                localPackageBase64 = if (keepLocalBody) entry.localPackageBase64?.trim()?.takeIf { it.isNotEmpty() } else null,
            )
        }
    }

    suspend fun exportInstanceConfigs(
        pluginManager: PluginManager,
        includeSelfHostedPluginCredentials: Boolean,
    ): List<BackupPluginInstanceConfig> {
        val installed = pluginManager.installedPlugins.value
        if (installed.isEmpty()) return emptyList()

        return buildList {
            for (plugin in installed) {
                val declaredVars = plugin.authSpec.userVariables
                if (declaredVars.isEmpty()) continue
                val stored = runSuspendCatching {
                    pluginManager.getUserVariables(plugin.pluginId)
                }.getOrDefault(emptyMap())
                if (stored.isEmpty()) continue

                val endpointSpec = declaredVars.firstOrNull {
                    it.effectiveType == PluginVariableType.ENDPOINT_LIST
                }
                val isSelfHosted = endpointSpec != null
                val sanitizedEndpointJson = endpointSpec?.let { spec ->
                    PluginEndpointListCodec.decodeOrNull(stored[spec.key])
                        ?.takeIf { it.endpoints.isNotEmpty() }
                        ?.let(PluginEndpointListCodec::encode)
                }

                val nonSecret = LinkedHashMap<String, String>()
                val credentials = LinkedHashMap<String, String>()
                for (spec in declaredVars) {
                    val key = spec.key.trim()
                    val rawValue = stored[key]?.takeIf { it.isNotBlank() } ?: continue
                    when {
                        spec.effectiveType == PluginVariableType.ENDPOINT_LIST -> Unit
                        spec.secret || spec.effectiveType == PluginVariableType.PASSWORD -> {
                            if (includeSelfHostedPluginCredentials && isSelfHosted && key in ALLOWED_SELF_HOSTED_CREDENTIAL_KEYS) {
                                credentials[key] = rawValue
                            }
                        }
                        isSafeNonSecretVariableKey(key) -> {
                            nonSecret[key] = rawValue.trim()
                        }
                    }
                }

                if (sanitizedEndpointJson != null || nonSecret.isNotEmpty() || credentials.isNotEmpty()) {
                    add(
                        BackupPluginInstanceConfig(
                            pluginId = plugin.pluginId,
                            packageId = plugin.packageId,
                            instanceId = plugin.instanceId,
                            instanceName = plugin.name.takeIf { plugin.instanceId != null },
                            endpointVariableKey = endpointSpec?.key ?: BackupPluginInstanceConfig.DEFAULT_ENDPOINT_VARIABLE_KEY,
                            endpointListJson = sanitizedEndpointJson,
                            nonSecretVariables = nonSecret,
                            selfHostedCredentials = credentials,
                        ),
                    )
                }
            }
        }
    }

    fun validateInstanceConfigs(payload: AmPlayerBackupPayload): List<BackupPluginInstanceConfig> {
        if (payload.schemaVersion < AmPlayerBackupPayload.CURRENT_SCHEMA_VERSION || payload.pluginInstanceConfigs.isEmpty()) {
            return emptyList()
        }
        val seenIds = HashSet<String>(payload.pluginInstanceConfigs.size)
        return payload.pluginInstanceConfigs.map { config ->
            val cleanPluginId = config.pluginId.trim()
            val cleanPackageId = config.packageId.trim()
            require(cleanPluginId.isNotEmpty()) { "Backup pluginInstanceConfig pluginId must not be blank" }
            require(cleanPackageId.isNotEmpty()) { "Backup pluginInstanceConfig packageId must not be blank" }
            require(seenIds.add(cleanPluginId)) { "Backup contains duplicate pluginInstanceConfig entries" }

            val cleanEndpointKey = config.endpointVariableKey.trim()
                .ifEmpty { BackupPluginInstanceConfig.DEFAULT_ENDPOINT_VARIABLE_KEY }
            val normalizedEndpointJson = config.endpointListJson?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
                val decoded = requireNotNull(PluginEndpointListCodec.decodeOrNull(raw)) {
                    "Backup pluginInstanceConfig contains malformed endpointListJson"
                }
                PluginEndpointListCodec.encode(decoded)
            }

            val validatedNonSecret = LinkedHashMap<String, String>(config.nonSecretVariables.size)
            for ((rawKey, rawValue) in config.nonSecretVariables) {
                val key = rawKey.trim()
                require(key.isNotEmpty() && isSafeNonSecretVariableKey(key)) {
                    "Backup pluginInstanceConfig contains disallowed non-secret variable key"
                }
                if (rawValue.isNotBlank()) {
                    validatedNonSecret[key] = rawValue.trim()
                }
            }

            val validatedCredentials = LinkedHashMap<String, String>(config.selfHostedCredentials.size)
            if (config.selfHostedCredentials.isNotEmpty()) {
                require(normalizedEndpointJson != null) {
                    "Backup pluginInstanceConfig credentials require an endpointListJson configuration"
                }
                for ((rawKey, rawValue) in config.selfHostedCredentials) {
                    val key = rawKey.trim()
                    require(key in ALLOWED_SELF_HOSTED_CREDENTIAL_KEYS) {
                        "Backup pluginInstanceConfig contains disallowed credential key"
                    }
                    if (rawValue.isNotBlank()) {
                        validatedCredentials[key] = rawValue
                    }
                }
            }

            BackupPluginInstanceConfig(
                pluginId = cleanPluginId,
                packageId = cleanPackageId,
                instanceId = config.instanceId?.trim()?.takeIf { it.isNotEmpty() },
                instanceName = config.instanceName?.trim()?.takeIf { it.isNotEmpty() },
                endpointVariableKey = cleanEndpointKey,
                endpointListJson = normalizedEndpointJson,
                nonSecretVariables = validatedNonSecret,
                selfHostedCredentials = validatedCredentials,
            )
        }
    }

    suspend fun restoreInstanceConfigs(
        configs: List<BackupPluginInstanceConfig>,
        pluginManager: PluginManager,
        tofuCertificateRegistry: TofuCertificateRegistry?,
    ): Int {
        if (configs.isEmpty()) return 0
        val installedById = pluginManager.installedPlugins.value.associateBy { it.pluginId }
        var restored = 0
        for (config in configs) {
            val installed = installedById[config.pluginId] ?: continue
            val existingVars = runSuspendCatching {
                pluginManager.getUserVariables(installed.pluginId)
            }.getOrDefault(emptyMap())

            val merged = LinkedHashMap<String, String>(existingVars)
            config.endpointListJson?.let { encoded ->
                merged[config.endpointVariableKey] = encoded
                val decoded = PluginEndpointListCodec.decodeOrNull(encoded)
                if (decoded != null && decoded.endpoints.isNotEmpty()) {
                    tofuCertificateRegistry?.updateEndpointPins(installed.serverId, decoded.endpoints)
                }
            }
            merged.putAll(config.nonSecretVariables)
            merged.putAll(config.selfHostedCredentials)

            if (merged.isNotEmpty()) {
                pluginManager.saveUserVariables(installed.pluginId, merged).getOrThrow()
                restored++
            }
        }
        return restored
    }

    suspend fun computeCanonicalKeysByPluginServer(
        pluginManager: PluginManager?,
    ): Map<ServerId, Set<String>> {
        if (pluginManager == null) return emptyMap()
        val result = LinkedHashMap<ServerId, Set<String>>()
        for (plugin in pluginManager.installedPlugins.value) {
            if (!plugin.isPrimarySource) continue
            val vars = runSuspendCatching {
                pluginManager.getUserVariables(plugin.pluginId)
            }.getOrDefault(emptyMap())
            val keys = extractCanonicalKeysFromVariables(vars)
            if (keys.isNotEmpty()) {
                result[plugin.serverId] = keys
            }
        }
        return result
    }

    suspend fun computePrimaryCanonicalKeyForPlugin(
        pluginManager: PluginManager?,
        serverId: ServerId,
    ): String? {
        if (pluginManager == null || !serverId.isPluginId) return null
        val scopeKey = serverId.pluginScopeKeyOrNull ?: return null
        val vars = runSuspendCatching {
            pluginManager.getUserVariables(scopeKey)
        }.getOrDefault(emptyMap())
        return extractCanonicalKeysFromVariables(vars).firstOrNull()
    }

    private fun extractCanonicalKeysFromVariables(vars: Map<String, String>): Set<String> {
        val username = vars["username"]?.trim()?.takeIf { it.isNotEmpty() } ?: return emptySet()
        val endpointConfig = PluginEndpointListCodec.decodeOrNull(vars[BackupPluginInstanceConfig.DEFAULT_ENDPOINT_VARIABLE_KEY])
            ?: return emptySet()
        return endpointConfig.endpoints
            .mapNotNull { ep ->
                BackupSectionMigrators.computeCanonicalServerKey(
                    kind = ServerKind.SUBSONIC,
                    primaryUrl = ep.url,
                    username = username,
                )
            }
            .toSet()
    }

    internal fun isSafeNonSecretVariableKey(key: String): Boolean {
        val trimmed = key.trim()
        if (trimmed.isEmpty()) return false
        if (trimmed in SAFE_EXACT_NON_SECRET_KEYS) return true
        val lower = trimmed.lowercase(Locale.ROOT)
        return FORBIDDEN_SECRET_SUBSTRINGS.none { forbidden -> forbidden in lower }
    }
}
