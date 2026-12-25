package com.amplayer.navidrome.core.source

import com.amplayer.navidrome.core.model.EndpointNetworkScope
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.EndpointTlsMode
import com.amplayer.navidrome.core.model.ServerEndpoint
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Host-managed multi-endpoint configuration persisted inside a plugin instance's encrypted
 * [PluginVariableType.ENDPOINT_LIST] user variable.
 */
data class PluginEndpointListConfig(
    val routeMode: EndpointRouteMode = EndpointRouteMode.AUTO,
    val preferredEndpointId: String? = null,
    val endpoints: List<ServerEndpoint> = emptyList(),
)

@Serializable
private data class PluginEndpointListEnvelopeDto(
    val version: Int = PluginEndpointListCodec.CURRENT_VERSION,
    val routeMode: String = EndpointRouteMode.AUTO.name,
    val preferredEndpointId: String? = null,
    val endpoints: List<PluginEndpointDto> = emptyList(),
)

@Serializable
private data class PluginEndpointDto(
    val id: String,
    val label: String = "",
    val url: String,
    val enabled: Boolean = true,
    val allowInsecureHttp: Boolean = false,
    val tlsMode: String = EndpointTlsMode.SYSTEM_DEFAULT.name,
    val pinnedCertSha256: String? = null,
    val networkScope: String = EndpointNetworkScope.ANY.name,
)

/**
 * Deterministic JSON codec and exact-host extractor for [PluginVariableType.ENDPOINT_LIST]
 * variables.
 */
object PluginEndpointListCodec {
    const val CURRENT_VERSION: Int = 1

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
        coerceInputValues = true
    }

    /** Encodes [config] into its canonical versioned JSON string representation. */
    fun encode(config: PluginEndpointListConfig): String {
        val seenIds = LinkedHashSet<String>()
        val dtoEndpoints = ArrayList<PluginEndpointDto>(config.endpoints.size)
        for (endpoint in config.endpoints) {
            val cleanId = endpoint.id.trim()
            val cleanUrl = endpoint.url.trim()
            if (cleanId.isEmpty() || cleanUrl.isEmpty() || !seenIds.add(cleanId)) continue
            dtoEndpoints.add(
                PluginEndpointDto(
                    id = cleanId,
                    label = endpoint.label.trim(),
                    url = cleanUrl,
                    enabled = endpoint.enabled,
                    allowInsecureHttp = endpoint.allowInsecureHttp,
                    tlsMode = endpoint.tlsMode.name,
                    pinnedCertSha256 = endpoint.pinnedCertSha256?.trim()?.takeIf { it.isNotEmpty() },
                    networkScope = endpoint.networkScope.name,
                ),
            )
        }
        val cleanPreferred = config.preferredEndpointId?.trim()?.takeIf { it.isNotEmpty() }
        val envelope = PluginEndpointListEnvelopeDto(
            version = CURRENT_VERSION,
            routeMode = config.routeMode.name,
            preferredEndpointId = cleanPreferred,
            endpoints = dtoEndpoints,
        )
        return json.encodeToString(PluginEndpointListEnvelopeDto.serializer(), envelope)
    }

    /**
     * Tolerantly decodes [rawJson] into [PluginEndpointListConfig], returning `null` when
     * [rawJson] is null, blank, or malformed.
     */
    fun decodeOrNull(rawJson: String?): PluginEndpointListConfig? {
        val trimmed = rawJson?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val dto = runCatching {
            json.decodeFromString(PluginEndpointListEnvelopeDto.serializer(), trimmed)
        }.getOrNull() ?: return null

        val routeMode = parseRouteMode(dto.routeMode)
        val seenIds = LinkedHashSet<String>()
        val endpoints = ArrayList<ServerEndpoint>(dto.endpoints.size)
        for (ep in dto.endpoints) {
            val cleanId = ep.id.trim()
            val cleanUrl = ep.url.trim()
            if (cleanId.isEmpty() || cleanUrl.isEmpty() || !seenIds.add(cleanId)) continue
            endpoints.add(
                ServerEndpoint(
                    id = cleanId,
                    label = ep.label.trim(),
                    url = cleanUrl,
                    enabled = ep.enabled,
                    allowInsecureHttp = ep.allowInsecureHttp,
                    tlsMode = parseTlsMode(ep.tlsMode),
                    pinnedCertSha256 = ep.pinnedCertSha256?.trim()?.takeIf { it.isNotEmpty() },
                    networkScope = parseNetworkScope(ep.networkScope),
                ),
            )
        }
        val preferred = dto.preferredEndpointId?.trim()?.takeIf { it.isNotEmpty() && it in seenIds }
        return PluginEndpointListConfig(
            routeMode = routeMode,
            preferredEndpointId = preferred,
            endpoints = endpoints,
        )
    }

    /**
     * Extracts exact lowercase hostnames from all configured (or only enabled) endpoints in
     * [config]. Wildcard patterns are rejected and IPv6 brackets are stripped for host matching.
     */
    fun extractExactHosts(
        config: PluginEndpointListConfig,
        enabledOnly: Boolean = false,
    ): Set<String> {
        val hosts = LinkedHashSet<String>()
        for (endpoint in config.endpoints) {
            if (enabledOnly && !endpoint.enabled) continue
            val host = HostAllowlistMatcher.extractHost(endpoint.url) ?: continue
            if ('*' in host) continue
            val validated = HostAllowlistMatcher.normalizePattern(host, allowWildcardAll = false)
                ?.takeUnless { it.startsWith("*.") }
                ?: continue
            hosts.add(validated)
        }
        return hosts
    }

    /**
     * Decodes all [PluginVariableType.ENDPOINT_LIST] variables declared in [authSpec] from
     * [userVariables], returning the merged [PluginEndpointListConfig] or `null` when none are
     * populated.
     */
    fun extractConfigFromVariables(
        authSpec: PluginAuthSpec,
        userVariables: Map<String, String>,
    ): PluginEndpointListConfig? {
        val endpointSpecs = authSpec.userVariables.filter { it.effectiveType == PluginVariableType.ENDPOINT_LIST }
        if (endpointSpecs.isEmpty()) return null
        val decoded = endpointSpecs.mapNotNull { spec -> decodeOrNull(userVariables[spec.key]) }
        if (decoded.isEmpty()) return null
        if (decoded.size == 1) return decoded.first()

        val first = decoded.first()
        val seenIds = LinkedHashSet<String>()
        val mergedEndpoints = ArrayList<ServerEndpoint>()
        for (cfg in decoded) {
            for (ep in cfg.endpoints) {
                if (seenIds.add(ep.id)) {
                    mergedEndpoints.add(ep)
                }
            }
        }
        return PluginEndpointListConfig(
            routeMode = first.routeMode,
            preferredEndpointId = first.preferredEndpointId?.takeIf { it in seenIds },
            endpoints = mergedEndpoints,
        )
    }

    /**
     * Extracts all exact lowercase hostnames across every [PluginVariableType.ENDPOINT_LIST]
     * variable declared in [authSpec].
     */
    fun extractExactHostsFromVariables(
        authSpec: PluginAuthSpec,
        userVariables: Map<String, String>,
        enabledOnly: Boolean = false,
    ): Set<String> {
        val config = extractConfigFromVariables(authSpec, userVariables) ?: return emptySet()
        return extractExactHosts(config, enabledOnly = enabledOnly)
    }

    private fun parseRouteMode(raw: String?): EndpointRouteMode {
        val clean = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return EndpointRouteMode.AUTO
        return EndpointRouteMode.entries.firstOrNull { it.name.equals(clean, ignoreCase = true) }
            ?: EndpointRouteMode.AUTO
    }

    private fun parseTlsMode(raw: String?): EndpointTlsMode {
        val clean = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return EndpointTlsMode.SYSTEM_DEFAULT
        return EndpointTlsMode.entries.firstOrNull { it.name.equals(clean, ignoreCase = true) }
            ?: EndpointTlsMode.SYSTEM_DEFAULT
    }

    private fun parseNetworkScope(raw: String?): EndpointNetworkScope {
        val clean = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return EndpointNetworkScope.ANY
        return EndpointNetworkScope.entries.firstOrNull { it.name.equals(clean, ignoreCase = true) }
            ?: EndpointNetworkScope.ANY
    }
}
