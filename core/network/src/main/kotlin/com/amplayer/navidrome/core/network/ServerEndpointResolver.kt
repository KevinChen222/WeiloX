package com.amplayer.navidrome.core.network

import com.amplayer.navidrome.core.model.EndpointHealthSnapshot
import com.amplayer.navidrome.core.model.EndpointNetworkScope
import com.amplayer.navidrome.core.model.EndpointProbeStatus
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerRouteRuntimeState
import com.amplayer.navidrome.core.source.PluginEndpointListConfig
import java.io.IOException
import javax.net.ssl.SSLException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * Multi-endpoint routing, failover, anti-flap recovery, and runtime health engine shared across
 * self-hosted plugin instances (`ENDPOINT_LIST`) and legacy remote servers.
 */
class ServerEndpointResolver(
    private val fallbackTtlMs: Long = DEFAULT_FALLBACK_TTL_MS,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val recoveryCooldownMs: Long = fallbackTtlMs,
    private val recoverySuccessThreshold: Int = DEFAULT_RECOVERY_SUCCESS_THRESHOLD,
    private val healthFreshnessMs: Long = DEFAULT_HEALTH_FRESHNESS_MS,
) {
    private val stateLock = Any()
    private val records = LinkedHashMap<ServerId, ServerRouteRecord>()
    private val legacyActiveFallbacks = LegacyFailoverCache(fallbackTtlMs = fallbackTtlMs, clockMs = clockMs)
    private val scrobbleRoutes = ScrobbleRouteTracker(fallbackTtlMs = fallbackTtlMs, clockMs = clockMs)

    private var networkEpoch: Long = 1L
    private var currentNetworkLabel: String? = null
    private var currentNetworkScope: EndpointNetworkScope? = null
    private var currentRouteInfo: NetworkRouteInfo = NetworkRouteInfo.UNKNOWN

    private val _routeRuntimeStates = MutableStateFlow<Map<ServerId, ServerRouteRuntimeState>>(emptyMap())
    val routeRuntimeStates: StateFlow<Map<ServerId, ServerRouteRuntimeState>> = _routeRuntimeStates.asStateFlow()

    fun currentNetworkTypeLabel(): String? = synchronized(stateLock) { currentNetworkLabel }

    fun currentNetworkTypeInfo(): NetworkRouteInfo = synchronized(stateLock) { currentRouteInfo }

    fun observeRouteState(serverId: ServerId): Flow<ServerRouteRuntimeState?> =
        routeRuntimeStates.map { it[serverId] }.distinctUntilChanged()

    /**
     * Records a network environment change without issuing any background probes. Previously
     * sampled endpoint health and failover stickiness are marked stale so the next real request
     * re-evaluates route ordering on the new network.
     */
    fun onNetworkChanged(
        networkTypeLabel: String?,
        transportScope: EndpointNetworkScope? = null,
        routeInfo: NetworkRouteInfo? = null,
    ) {
        val cleanedLabel = networkTypeLabel?.trim()?.takeIf { it.isNotEmpty() }
        val resolvedScope = transportScope ?: inferNetworkScope(cleanedLabel)
        val resolvedInfo = routeInfo ?: inferNetworkRouteInfo(cleanedLabel, resolvedScope)
        synchronized(stateLock) {
            if (cleanedLabel == currentNetworkLabel &&
                resolvedScope == currentNetworkScope &&
                resolvedInfo == currentRouteInfo
            ) {
                return
            }
            currentNetworkLabel = cleanedLabel
            currentNetworkScope = resolvedScope
            currentRouteInfo = resolvedInfo
            networkEpoch++
            val now = clockMs()
            records.values.forEach { record ->
                record.failover = null
                record.updatedAtEpochMs = now
            }
            legacyActiveFallbacks.clear()
            publishRuntimeStatesLocked()
        }
    }

    /** Registers or updates generic multi-endpoint configuration for any [ServerId] (including plugin instances). */
    fun registerEndpoints(serverId: ServerId, config: PluginEndpointListConfig) {
        if (serverId.isLocalFolderId) {
            unregisterEndpoints(serverId)
            return
        }
        synchronized(stateLock) {
            val record = records.getOrPut(serverId) { ServerRouteRecord() }
            ServerEndpointRanking.syncRouteConfig(
                record = record,
                config = RegisteredRouteConfig.fromPluginConfig(config),
                now = clockMs(),
            )
            publishRuntimeStatesLocked()
        }
    }

    /** Removes all registered endpoint state, failover stickiness, and health snapshots for [serverId]. */
    fun unregisterEndpoints(serverId: ServerId) {
        removeServer(serverId)
    }

    /** Returns ordered enabled candidate endpoints for any registered [serverId]. */
    fun orderedCandidateEndpoints(serverId: ServerId): List<ResolvedServerEndpoint> = synchronized(stateLock) {
        val record = records[serverId] ?: return emptyList()
        val config = record.routeConfig ?: return emptyList()
        ServerEndpointRanking.orderedCandidateEndpoints(
            config = config,
            record = record,
            now = clockMs(),
            networkEpoch = networkEpoch,
            currentNetworkScope = currentNetworkScope,
            fallbackTtlMs = fallbackTtlMs,
            healthFreshnessMs = healthFreshnessMs,
        ).map { it.toResolvedEndpoint() }
    }

    /** Matches an outbound request [url] back to its registered endpoint ID for [serverId], if any. */
    fun findEndpointIdForUrl(serverId: ServerId, url: String): String? = synchronized(stateLock) {
        val endpoints = records[serverId]?.routeConfig?.endpoints ?: return null
        matchRegisteredEndpointId(endpoints, url)
    }

    fun syncServers(servers: Collection<ServerConfig>) {
        synchronized(stateLock) {
            val remoteServers = servers.filterNot { it.isLocalFolder }
            val activeIds = remoteServers.mapTo(HashSet()) { it.id }
            val hasPluginServers = remoteServers.any { it.isPlugin }
            val removedIds = records.keys.filter { id ->
                id !in activeIds && (hasPluginServers || !id.isPluginId)
            }
            removedIds.forEach { id ->
                records.remove(id)
                legacyActiveFallbacks.remove(id)
                scrobbleRoutes.remove(id)
            }
            remoteServers.forEach { server ->
                val record = records.getOrPut(server.id) { ServerRouteRecord() }
                ServerEndpointRanking.syncRouteConfig(
                    record = record,
                    config = RegisteredRouteConfig.fromServerConfig(server),
                    now = clockMs(),
                )
            }
            publishRuntimeStatesLocked()
        }
    }

    fun syncServerConfig(server: ServerConfig) {
        if (server.isLocalFolder) {
            removeServer(server.id)
            return
        }
        synchronized(stateLock) {
            val record = records.getOrPut(server.id) { ServerRouteRecord() }
            ServerEndpointRanking.syncRouteConfig(
                record = record,
                config = RegisteredRouteConfig.fromServerConfig(server),
                now = clockMs(),
            )
            publishRuntimeStatesLocked()
        }
    }

    fun removeServer(serverId: ServerId) {
        synchronized(stateLock) {
            records.remove(serverId)
            legacyActiveFallbacks.remove(serverId)
            scrobbleRoutes.remove(serverId)
            publishRuntimeStatesLocked()
        }
    }

    fun orderedCandidateEndpoints(
        server: ServerConfig,
        recordServerState: Boolean = true,
    ): List<ResolvedServerEndpoint> {
        if (server.isLocalFolder) return emptyList()
        val routeConfig = RegisteredRouteConfig.fromServerConfig(server)
        return synchronized(stateLock) {
            val record = if (recordServerState) {
                records.getOrPut(server.id) { ServerRouteRecord() }.also { it.routeConfig = routeConfig }
            } else {
                ServerRouteRecord(routeConfig = routeConfig)
            }
            ServerEndpointRanking.orderedCandidateEndpoints(
                config = routeConfig,
                record = record,
                now = clockMs(),
                networkEpoch = networkEpoch,
                currentNetworkScope = currentNetworkScope,
                fallbackTtlMs = fallbackTtlMs,
                healthFreshnessMs = healthFreshnessMs,
            ).map { it.toResolvedEndpoint() }
        }
    }

    fun resolvePreferredEndpoint(server: ServerConfig): ResolvedServerEndpoint? =
        orderedCandidateEndpoints(server).firstOrNull()

    fun orderedCandidateUrls(server: ServerConfig): List<String> =
        orderedCandidateEndpoints(server).map { it.baseUrl }

    fun orderedCandidateUrls(serverId: ServerId?, primaryUrl: String, fallbackUrl: String?): List<String> =
        orderedCandidateUrls(serverId, primaryUrl, listOfNotNull(fallbackUrl))

    fun orderedCandidateUrls(
        serverId: ServerId?,
        primaryUrl: String,
        fallbackUrls: List<String>,
    ): List<String> = legacyActiveFallbacks.orderedUrls(serverId, primaryUrl, fallbackUrls)

    fun resolvePreferredBaseUrl(server: ServerConfig): String =
        resolvePreferredEndpoint(server)?.baseUrl ?: server.primaryUrl

    fun markEndpointSuccess(
        server: ServerConfig,
        endpointId: String,
        latencyMs: Long? = null,
    ) {
        if (server.isLocalFolder) return
        val routeConfig = RegisteredRouteConfig.fromServerConfig(server)
        synchronized(stateLock) {
            val record = records.getOrPut(server.id) { ServerRouteRecord() }
            record.routeConfig = routeConfig
            markEndpointSuccessLocked(routeConfig, record, endpointId, latencyMs)
            publishRuntimeStatesLocked()
        }
    }

    fun markEndpointSuccess(
        serverId: ServerId,
        endpointId: String,
        latencyMs: Long? = null,
    ) {
        if (serverId.isLocalFolderId || endpointId.isBlank()) return
        synchronized(stateLock) {
            val record = records[serverId] ?: return
            val config = record.routeConfig ?: return
            markEndpointSuccessLocked(config, record, endpointId, latencyMs)
            publishRuntimeStatesLocked()
        }
    }

    fun markEndpointFailure(
        server: ServerConfig,
        endpointId: String,
        status: EndpointProbeStatus = EndpointProbeStatus.UNREACHABLE,
        errorDetail: String? = null,
        untrustedCertFingerprint: String? = null,
        untrustedCertSubject: String? = null,
        untrustedCertIssuer: String? = null,
    ) {
        if (server.isLocalFolder) return
        val routeConfig = RegisteredRouteConfig.fromServerConfig(server)
        synchronized(stateLock) {
            val record = records.getOrPut(server.id) { ServerRouteRecord() }
            record.routeConfig = routeConfig
            markEndpointFailureLocked(
                config = routeConfig,
                record = record,
                endpointId = endpointId,
                status = status,
                errorDetail = errorDetail,
                untrustedCertFingerprint = untrustedCertFingerprint,
                untrustedCertSubject = untrustedCertSubject,
                untrustedCertIssuer = untrustedCertIssuer,
            )
            publishRuntimeStatesLocked()
        }
    }

    fun markEndpointFailure(
        serverId: ServerId,
        endpointId: String,
        status: EndpointProbeStatus = EndpointProbeStatus.UNREACHABLE,
        errorDetail: String? = null,
        untrustedCertFingerprint: String? = null,
        untrustedCertSubject: String? = null,
        untrustedCertIssuer: String? = null,
    ) {
        if (serverId.isLocalFolderId || endpointId.isBlank()) return
        synchronized(stateLock) {
            val record = records[serverId] ?: if (status == EndpointProbeStatus.CERT_UNTRUSTED) {
                records.getOrPut(serverId) { ServerRouteRecord() }
            } else {
                return
            }
            markEndpointFailureLocked(
                config = record.routeConfig,
                record = record,
                endpointId = endpointId,
                status = status,
                errorDetail = errorDetail,
                untrustedCertFingerprint = untrustedCertFingerprint,
                untrustedCertSubject = untrustedCertSubject,
                untrustedCertIssuer = untrustedCertIssuer,
            )
            publishRuntimeStatesLocked()
        }
    }

    fun markSuccess(serverId: ServerId?, primaryUrl: String, fallbackUrl: String?, succeededUrl: String) =
        markSuccess(serverId, primaryUrl, listOfNotNull(fallbackUrl), succeededUrl)

    fun markSuccess(serverId: ServerId?, primaryUrl: String, fallbackUrls: List<String>, succeededUrl: String) {
        if (serverId == null) return
        legacyActiveFallbacks.recordSuccess(serverId, primaryUrl, fallbackUrls, succeededUrl)
        synchronized(stateLock) {
            val record = records[serverId]
            val config = record?.routeConfig
            if (config != null) {
                val matched = config.endpoints.firstOrNull { it.url == succeededUrl }
                if (matched != null) {
                    markEndpointSuccessLocked(config, record, matched.id, latencyMs = null)
                    publishRuntimeStatesLocked()
                }
            }
        }
    }

    fun recordPlaybackEndpoint(serverId: ServerId, endpointId: String) {
        if (serverId.isLocalFolderId || endpointId.isBlank()) return
        synchronized(stateLock) {
            val record = records.getOrPut(serverId) { ServerRouteRecord() }
            record.playbackEndpointId = endpointId
            record.updatedAtEpochMs = clockMs()
            publishRuntimeStatesLocked()
        }
    }

    fun recordEndpointHealth(serverId: ServerId, snapshot: EndpointHealthSnapshot) {
        if (serverId.isLocalFolderId) return
        synchronized(stateLock) {
            val record = records.getOrPut(serverId) { ServerRouteRecord() }
            recordEndpointHealthLocked(record, snapshot)
            publishRuntimeStatesLocked()
        }
    }

    fun recordEndpointHealthBatch(serverId: ServerId, snapshots: Map<String, EndpointHealthSnapshot>) {
        if (serverId.isLocalFolderId || snapshots.isEmpty()) return
        synchronized(stateLock) {
            val record = records.getOrPut(serverId) { ServerRouteRecord() }
            snapshots.values.forEach { snapshot ->
                recordEndpointHealthLocked(record, snapshot)
            }
            publishRuntimeStatesLocked()
        }
    }

    fun resolveScrobbleRoute(server: ServerConfig): ScrobbleRoute? {
        if (server.isLocalFolder) return null
        val routeConfig = RegisteredRouteConfig.fromServerConfig(server)
        val eligible = synchronized(stateLock) {
            val record = records.getOrPut(server.id) { ServerRouteRecord() }
            record.routeConfig = routeConfig
            ServerEndpointRanking.basePriorityEndpoints(routeConfig, currentNetworkScope)
                .map { it.toResolvedEndpoint() }
        }
        return scrobbleRoutes.resolve(server.id, eligible, resolvePreferredEndpoint(server))
    }

    fun recordScrobbleResult(serverId: ServerId, route: ScrobbleRoute, succeeded: Boolean) {
        scrobbleRoutes.recordResult(serverId, route, succeeded)
    }

    fun invalidate(serverId: ServerId) {
        legacyActiveFallbacks.remove(serverId)
        scrobbleRoutes.remove(serverId)
        synchronized(stateLock) {
            val record = records[serverId]
            if (record != null) {
                record.failover = null
                record.updatedAtEpochMs = clockMs()
                publishRuntimeStatesLocked()
            }
        }
    }

    /**
     * Returns true when [throwable] represents a network/reachability IO failure eligible for
     * endpoint failover. TLS and certificate trust failures stop the request.
     */
    fun isFailoverEligible(throwable: Throwable): Boolean = throwable is IOException &&
        generateSequence<Throwable>(throwable) { it.cause }.none { it is SSLException }

    private fun markEndpointSuccessLocked(
        config: RegisteredRouteConfig,
        record: ServerRouteRecord,
        endpointId: String,
        latencyMs: Long?,
    ) {
        ServerEndpointHealthMutations.markEndpointSuccess(
            config = config,
            record = record,
            endpointId = endpointId,
            latencyMs = latencyMs,
            now = clockMs(),
            networkEpoch = networkEpoch,
            currentNetworkLabel = currentNetworkLabel,
            currentNetworkScope = currentNetworkScope,
            fallbackTtlMs = fallbackTtlMs,
            recoverySuccessThreshold = recoverySuccessThreshold,
        )
    }

    private fun markEndpointFailureLocked(
        config: RegisteredRouteConfig?,
        record: ServerRouteRecord,
        endpointId: String,
        status: EndpointProbeStatus,
        errorDetail: String?,
        untrustedCertFingerprint: String?,
        untrustedCertSubject: String?,
        untrustedCertIssuer: String?,
    ) {
        ServerEndpointHealthMutations.markEndpointFailure(
            config = config,
            record = record,
            endpointId = endpointId,
            status = status,
            errorDetail = errorDetail,
            untrustedCertFingerprint = untrustedCertFingerprint,
            untrustedCertSubject = untrustedCertSubject,
            untrustedCertIssuer = untrustedCertIssuer,
            now = clockMs(),
            networkEpoch = networkEpoch,
            currentNetworkLabel = currentNetworkLabel,
            currentNetworkScope = currentNetworkScope,
            fallbackTtlMs = fallbackTtlMs,
            recoveryCooldownMs = recoveryCooldownMs,
        )
    }

    private fun recordEndpointHealthLocked(
        record: ServerRouteRecord,
        snapshot: EndpointHealthSnapshot,
    ) {
        ServerEndpointHealthMutations.recordExplicitHealth(
            record = record,
            snapshot = snapshot,
            now = clockMs(),
            networkEpoch = networkEpoch,
            currentNetworkLabel = currentNetworkLabel,
            currentNetworkScope = currentNetworkScope,
            recoverySuccessThreshold = recoverySuccessThreshold,
        )
    }

    private fun publishRuntimeStatesLocked() {
        val now = clockMs()
        val snapshotMap = LinkedHashMap<ServerId, ServerRouteRuntimeState>(records.size)
        for ((serverId, record) in records) {
            snapshotMap[serverId] = ServerEndpointRanking.buildRuntimeState(
                serverId = serverId,
                record = record,
                now = now,
                networkEpoch = networkEpoch,
                currentNetworkScope = currentNetworkScope,
                fallbackTtlMs = fallbackTtlMs,
                healthFreshnessMs = healthFreshnessMs,
            )
        }
        _routeRuntimeStates.value = snapshotMap
    }

    companion object {
        const val DEFAULT_FALLBACK_TTL_MS: Long = 60_000L
        const val DEFAULT_RECOVERY_COOLDOWN_MS: Long = 60_000L
        const val DEFAULT_RECOVERY_SUCCESS_THRESHOLD: Int = 2
        const val DEFAULT_HEALTH_FRESHNESS_MS: Long = 120_000L

        internal fun inferNetworkScope(networkTypeLabel: String?): EndpointNetworkScope? =
            inferEndpointNetworkScope(networkTypeLabel)
    }
}
