package com.amplayer.navidrome.core.network

import com.amplayer.navidrome.core.model.EndpointNetworkScope
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerEndpoint
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.PluginEndpointListConfig
import java.util.concurrent.ConcurrentHashMap
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Resolved server endpoint ready for HTTP request construction across REST, cover, stream,
 * and offline download channels.
 */
data class ResolvedServerEndpoint(
    val endpointId: String,
    val baseUrl: String,
    val allowInsecureHttp: Boolean,
    val label: String = "",
)

/**
 * Current device network transport summary exposed by [ServerEndpointResolver.currentNetworkTypeInfo].
 */
data class NetworkRouteInfo(
    val type: String = TYPE_UNKNOWN,
    val isMetered: Boolean = false,
    val label: String = "",
) {
    companion object {
        const val TYPE_WIFI: String = "wifi"
        const val TYPE_CELLULAR: String = "cellular"
        const val TYPE_VPN: String = "vpn"
        const val TYPE_ETHERNET: String = "ethernet"
        const val TYPE_OFFLINE: String = "offline"
        const val TYPE_UNKNOWN: String = "unknown"

        val UNKNOWN: NetworkRouteInfo = NetworkRouteInfo()
    }
}

/**
 * Scrobble routing handle kept independent from read/write endpoint failover so non-replaying
 * scrobble writes rotate only on reachability failure hints.
 */
data class ScrobbleRoute(
    val endpoints: List<ResolvedServerEndpoint>,
    val endpoint: ResolvedServerEndpoint,
    val expiresAtMs: Long?,
    val generation: Any = Any(),
) {
    val baseUrl: String
        get() = endpoint.baseUrl
}

internal data class RegisteredRouteConfig(
    val routeMode: EndpointRouteMode,
    val preferredEndpointId: String?,
    val endpoints: List<ServerEndpoint>,
) {
    companion object {
        fun fromServerConfig(server: ServerConfig): RegisteredRouteConfig = RegisteredRouteConfig(
            routeMode = server.routeMode,
            preferredEndpointId = server.preferredEndpointId,
            endpoints = server.resolvedEndpoints(),
        )

        fun fromPluginConfig(config: PluginEndpointListConfig): RegisteredRouteConfig = RegisteredRouteConfig(
            routeMode = config.routeMode,
            preferredEndpointId = config.preferredEndpointId,
            endpoints = config.endpoints,
        )
    }
}

internal fun ServerEndpoint.toResolvedEndpoint(): ResolvedServerEndpoint = ResolvedServerEndpoint(
    endpointId = id,
    baseUrl = url,
    allowInsecureHttp = allowInsecureHttp,
    label = effectiveLabel,
)

internal fun inferEndpointNetworkScope(networkTypeLabel: String?): EndpointNetworkScope? {
    val normalized = networkTypeLabel?.trim()?.lowercase() ?: return null
    if (normalized.isEmpty()) return null
    return when {
        "vpn" in normalized ||
            "tailscale" in normalized ||
            "wireguard" in normalized ||
            "zerotier" in normalized ||
            "组网" in normalized -> EndpointNetworkScope.VPN
        "wifi" in normalized ||
            "wi-fi" in normalized ||
            "lan" in normalized ||
            "ethernet" in normalized ||
            "局域网" in normalized -> EndpointNetworkScope.WIFI_OR_LAN
        "cell" in normalized ||
            "mobile" in normalized ||
            "5g" in normalized ||
            "4g" in normalized ||
            "lte" in normalized ||
            "移动" in normalized -> EndpointNetworkScope.CELLULAR
        else -> null
    }
}

internal fun inferNetworkRouteInfo(
    networkTypeLabel: String?,
    transportScope: EndpointNetworkScope?,
): NetworkRouteInfo {
    val label = networkTypeLabel?.trim().orEmpty()
    val lowered = label.lowercase()
    val type = when {
        transportScope == EndpointNetworkScope.VPN || "vpn" in lowered -> NetworkRouteInfo.TYPE_VPN
        transportScope == EndpointNetworkScope.CELLULAR || "cell" in lowered || "mobile" in lowered ->
            NetworkRouteInfo.TYPE_CELLULAR
        "ethernet" in lowered || "lan" in lowered || "局域网" in lowered -> NetworkRouteInfo.TYPE_ETHERNET
        transportScope == EndpointNetworkScope.WIFI_OR_LAN || "wifi" in lowered || "wi-fi" in lowered ->
            NetworkRouteInfo.TYPE_WIFI
        label.isEmpty() && transportScope == null -> NetworkRouteInfo.TYPE_UNKNOWN
        else -> NetworkRouteInfo.TYPE_UNKNOWN
    }
    return NetworkRouteInfo(
        type = type,
        isMetered = type == NetworkRouteInfo.TYPE_CELLULAR,
        label = label,
    )
}

internal fun matchRegisteredEndpointId(endpoints: List<ServerEndpoint>, url: String): String? {
    val target = url.trim().toHttpUrlOrNull() ?: return null
    var hostPortMatch: String? = null
    for (ep in endpoints) {
        val parsed = ep.url.trim().toHttpUrlOrNull() ?: continue
        if (!parsed.scheme.equals(target.scheme, ignoreCase = true) ||
            !parsed.host.equals(target.host, ignoreCase = true) ||
            parsed.port != target.port
        ) {
            continue
        }
        val basePath = parsed.encodedPath.trimEnd('/')
        val targetPath = target.encodedPath
        if (basePath.isEmpty() || targetPath == basePath || targetPath.startsWith("$basePath/")) {
            return ep.id
        }
        if (hostPortMatch == null) {
            hostPortMatch = ep.id
        }
    }
    return hostPortMatch
}

internal class ScrobbleRouteTracker(
    private val fallbackTtlMs: Long,
    private val clockMs: () -> Long,
) {
    private val routes = ConcurrentHashMap<ServerId, ScrobbleRoute>()

    fun resolve(
        serverId: ServerId,
        eligible: List<ResolvedServerEndpoint>,
        preferred: ResolvedServerEndpoint?,
    ): ScrobbleRoute? {
        if (eligible.size <= 1) {
            routes.remove(serverId)
            return null
        }
        val initial = preferred?.takeIf { p -> eligible.any { it.endpointId == p.endpointId } } ?: eligible.first()
        return routes.compute(serverId) { _, route ->
            val now = clockMs()
            if (route != null && route.endpoints == eligible && (route.expiresAtMs == null || now < route.expiresAtMs)) {
                route
            } else {
                ScrobbleRoute(
                    endpoints = eligible,
                    endpoint = initial,
                    expiresAtMs = now + fallbackTtlMs,
                )
            }
        }
    }

    fun recordResult(serverId: ServerId, route: ScrobbleRoute, succeeded: Boolean) {
        routes.computeIfPresent(serverId) { _, current ->
            if (current.generation !== route.generation) return@computeIfPresent current
            if (succeeded) {
                current.copy(expiresAtMs = clockMs() + fallbackTtlMs)
            } else {
                val currentIdx = current.endpoints.indexOfFirst { it.endpointId == current.endpoint.endpointId }
                    .let { if (it < 0) 0 else it }
                val nextIndex = (currentIdx + 1) % current.endpoints.size
                current.copy(
                    endpoint = current.endpoints[nextIndex],
                    expiresAtMs = null,
                    generation = Any(),
                )
            }
        }
    }

    fun remove(serverId: ServerId) {
        routes.remove(serverId)
    }
}

internal class LegacyFailoverCache(
    private val fallbackTtlMs: Long,
    private val clockMs: () -> Long,
) {
    private data class CachedFailover(
        val urls: List<String>,
        val baseUrl: String,
        val expiresAtMs: Long,
    )

    private val entries = ConcurrentHashMap<ServerId, CachedFailover>()

    fun orderedUrls(serverId: ServerId?, primaryUrl: String, fallbackUrls: List<String>): List<String> {
        val urls = configuredUrls(primaryUrl, fallbackUrls)
        if (serverId == null) return urls
        val cached = entries[serverId] ?: return urls
        if (cached.urls == urls && clockMs() < cached.expiresAtMs) {
            return listOf(cached.baseUrl) + urls.filterNot { it == cached.baseUrl }
        }
        entries.remove(serverId, cached)
        return urls
    }

    fun recordSuccess(serverId: ServerId, primaryUrl: String, fallbackUrls: List<String>, succeededUrl: String) {
        if (succeededUrl == primaryUrl) {
            entries.remove(serverId)
        } else if (succeededUrl in fallbackUrls) {
            entries[serverId] = CachedFailover(
                urls = configuredUrls(primaryUrl, fallbackUrls),
                baseUrl = succeededUrl,
                expiresAtMs = clockMs() + fallbackTtlMs,
            )
        }
    }

    fun remove(serverId: ServerId) {
        entries.remove(serverId)
    }

    fun clear() {
        entries.clear()
    }

    private fun configuredUrls(primaryUrl: String, fallbackUrls: List<String>): List<String> =
        (listOf(primaryUrl) + fallbackUrls.filter { it.isNotBlank() }).distinct()
}
