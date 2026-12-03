package com.amplayer.navidrome.core.subsonic.network

import com.amplayer.navidrome.core.model.EndpointHealthSnapshot
import com.amplayer.navidrome.core.model.EndpointNetworkScope
import com.amplayer.navidrome.core.model.EndpointProbeStatus
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerEndpoint
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerRouteRuntimeState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SSLException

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
 * Multi-endpoint routing, failover, anti-flap recovery, and runtime health engine.
 *
 * Supports [EndpointRouteMode.AUTO], [EndpointRouteMode.PREFER_PINNED], and strict
 * [EndpointRouteMode.LOCK_PINNED] policies while preserving independent non-replaying
 * Scrobble route rotation.
 */
class ServerEndpointResolver(
    private val fallbackTtlMs: Long = DEFAULT_FALLBACK_TTL_MS,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val recoveryCooldownMs: Long = fallbackTtlMs,
    private val recoverySuccessThreshold: Int = DEFAULT_RECOVERY_SUCCESS_THRESHOLD,
    private val healthFreshnessMs: Long = DEFAULT_HEALTH_FRESHNESS_MS,
) {
    private data class CachedFailover(
        val urls: List<String>,
        val baseUrl: String,
        val expiresAtMs: Long,
    )

    private data class RecordedHealth(
        val snapshot: EndpointHealthSnapshot,
        val networkEpoch: Long,
        val fromExplicitProbe: Boolean,
    )

    private data class FailoverStickiness(
        val fallbackEndpointId: String,
        val fallbackUrl: String,
        var cooldownUntilMs: Long,
        val networkEpoch: Long,
        val recoverySuccessCounts: MutableMap<String, Int> = LinkedHashMap(),
    )

    private class ServerRouteRecord(
        var config: ServerConfig? = null,
        var failover: FailoverStickiness? = null,
        var lastSucceededEndpointId: String? = null,
        var playbackEndpointId: String? = null,
        val healthByEndpoint: LinkedHashMap<String, RecordedHealth> = LinkedHashMap(),
        var updatedAtEpochMs: Long = 0L,
    )

    // Scrobble routing is independent of reads and other writes. A failure hint survives
    // worker backoff; an endpoint confirmed by scrobble gets the normal preference TTL.
    internal data class ScrobbleRoute(
        val endpoints: List<ResolvedServerEndpoint>,
        val endpoint: ResolvedServerEndpoint,
        val expiresAtMs: Long?,
        val generation: Any = Any(),
    ) {
        val baseUrl: String
            get() = endpoint.baseUrl
    }

    private val stateLock = Any()
    private val records = LinkedHashMap<ServerId, ServerRouteRecord>()
    private val legacyActiveFallbacks = ConcurrentHashMap<ServerId, CachedFailover>()
    private val scrobbleRoutes = ConcurrentHashMap<ServerId, ScrobbleRoute>()

    private var networkEpoch: Long = 1L
    private var currentNetworkLabel: String? = null
    private var currentNetworkScope: EndpointNetworkScope? = null

    private val _routeRuntimeStates = MutableStateFlow<Map<ServerId, ServerRouteRuntimeState>>(emptyMap())
    val routeRuntimeStates: StateFlow<Map<ServerId, ServerRouteRuntimeState>> = _routeRuntimeStates.asStateFlow()

    fun currentNetworkTypeLabel(): String? = synchronized(stateLock) { currentNetworkLabel }

    /**
     * Records a network environment change without issuing any background probes. Previously
     * sampled endpoint health and failover stickiness are marked stale so the next real request
     * re-evaluates route ordering on the new network.
     */
    fun onNetworkChanged(
        networkTypeLabel: String?,
        transportScope: EndpointNetworkScope? = null,
    ) {
        val cleanedLabel = networkTypeLabel?.trim()?.takeIf { it.isNotEmpty() }
        val resolvedScope = transportScope ?: inferNetworkScope(cleanedLabel)
        synchronized(stateLock) {
            if (cleanedLabel == currentNetworkLabel && resolvedScope == currentNetworkScope) {
                return
            }
            currentNetworkLabel = cleanedLabel
            currentNetworkScope = resolvedScope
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

    fun syncServers(servers: Collection<ServerConfig>) {
        synchronized(stateLock) {
            val remoteServers = servers.filterNot { it.isLocalFolder }
            val activeIds = remoteServers.mapTo(HashSet()) { it.id }
            val removedIds = records.keys.filter { it !in activeIds }
            removedIds.forEach { id ->
                records.remove(id)
                legacyActiveFallbacks.remove(id)
                scrobbleRoutes.remove(id)
            }
            remoteServers.forEach { server ->
                syncServerConfigLocked(server)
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
            syncServerConfigLocked(server)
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
        return synchronized(stateLock) {
            val record = if (recordServerState) {
                records.getOrPut(server.id) { ServerRouteRecord() }.also { it.config = server }
            } else {
                ServerRouteRecord(config = server)
            }
            orderedCandidateEndpointsLocked(server, record, clockMs()).map { it.toResolved() }
        }
    }

    fun resolvePreferredEndpoint(server: ServerConfig): ResolvedServerEndpoint? =
        orderedCandidateEndpoints(server).firstOrNull()

    fun orderedCandidateUrls(server: ServerConfig): List<String> =
        orderedCandidateEndpoints(server).map { it.baseUrl }

    fun orderedCandidateUrls(serverId: ServerId?, primaryUrl: String, fallbackUrl: String?): List<String> =
        orderedCandidateUrls(serverId, primaryUrl, listOfNotNull(fallbackUrl))

    internal fun orderedCandidateUrls(
        serverId: ServerId?,
        primaryUrl: String,
        fallbackUrls: List<String>,
    ): List<String> {
        val urls = configuredUrls(primaryUrl, fallbackUrls)
        if (serverId == null) return urls
        val cached = legacyActiveFallbacks[serverId] ?: return urls
        if (cached.urls == urls && clockMs() < cached.expiresAtMs) {
            return listOf(cached.baseUrl) + urls.filterNot { it == cached.baseUrl }
        }
        legacyActiveFallbacks.remove(serverId, cached)
        return urls
    }

    fun resolvePreferredBaseUrl(server: ServerConfig): String =
        resolvePreferredEndpoint(server)?.baseUrl ?: server.primaryUrl

    fun markEndpointSuccess(
        server: ServerConfig,
        endpointId: String,
        latencyMs: Long? = null,
    ) {
        if (server.isLocalFolder) return
        synchronized(stateLock) {
            val record = records.getOrPut(server.id) { ServerRouteRecord() }
            record.config = server
            markEndpointSuccessLocked(server, record, endpointId, latencyMs)
            publishRuntimeStatesLocked()
        }
    }

    fun markEndpointSuccess(
        serverId: ServerId,
        endpointId: String,
        latencyMs: Long? = null,
    ) {
        synchronized(stateLock) {
            val record = records[serverId] ?: return
            val server = record.config ?: return
            markEndpointSuccessLocked(server, record, endpointId, latencyMs)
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
        synchronized(stateLock) {
            val record = records.getOrPut(server.id) { ServerRouteRecord() }
            record.config = server
            markEndpointFailureLocked(
                server = server,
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
        synchronized(stateLock) {
            val record = records[serverId] ?: return
            val server = record.config ?: return
            markEndpointFailureLocked(
                server = server,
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

    internal fun markSuccess(serverId: ServerId?, primaryUrl: String, fallbackUrls: List<String>, succeededUrl: String) {
        if (serverId == null) return
        if (succeededUrl == primaryUrl) {
            legacyActiveFallbacks.remove(serverId)
        } else if (succeededUrl in fallbackUrls) {
            legacyActiveFallbacks[serverId] = CachedFailover(
                urls = configuredUrls(primaryUrl, fallbackUrls),
                baseUrl = succeededUrl,
                expiresAtMs = clockMs() + fallbackTtlMs,
            )
        }
        synchronized(stateLock) {
            val record = records[serverId]
            val server = record?.config
            if (server != null) {
                val matched = server.resolvedEndpoints().firstOrNull { it.url == succeededUrl }
                if (matched != null) {
                    markEndpointSuccessLocked(server, record, matched.id, latencyMs = null)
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

    internal fun resolveScrobbleRoute(server: ServerConfig): ScrobbleRoute? {
        if (server.isLocalFolder) return null
        val eligible = synchronized(stateLock) {
            val record = records.getOrPut(server.id) { ServerRouteRecord() }
            record.config = server
            scrobbleEligibleEndpointsLocked(server)
        }
        if (eligible.size <= 1) {
            scrobbleRoutes.remove(server.id)
            return null
        }
        val preferred = resolvePreferredEndpoint(server)?.takeIf { p ->
            eligible.any { it.endpointId == p.endpointId }
        } ?: eligible.first()
        return scrobbleRoutes.compute(server.id) { _, route ->
            val now = clockMs()
            if (route != null && route.endpoints == eligible && (route.expiresAtMs == null || now < route.expiresAtMs)) {
                route
            } else {
                ScrobbleRoute(
                    endpoints = eligible,
                    endpoint = preferred,
                    expiresAtMs = now + fallbackTtlMs,
                )
            }
        }
    }

    internal fun recordScrobbleResult(serverId: ServerId, route: ScrobbleRoute, succeeded: Boolean) {
        scrobbleRoutes.computeIfPresent(serverId) { _, current ->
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

    private fun syncServerConfigLocked(server: ServerConfig) {
        val record = records.getOrPut(server.id) { ServerRouteRecord() }
        record.config = server
        val validIds = server.resolvedEndpoints().mapTo(HashSet()) { it.id }
        val enabledIds = server.resolvedEndpoints().filter { it.enabled }.mapTo(HashSet()) { it.id }
        record.healthByEndpoint.keys.removeIf { it !in validIds }
        if (record.lastSucceededEndpointId !in enabledIds) {
            record.lastSucceededEndpointId = null
        }
        if (record.playbackEndpointId !in validIds) {
            record.playbackEndpointId = null
        }
        if (record.failover?.fallbackEndpointId !in enabledIds || server.routeMode == EndpointRouteMode.LOCK_PINNED) {
            record.failover = null
        }
        record.updatedAtEpochMs = clockMs()
    }

    private fun orderedCandidateEndpointsLocked(
        server: ServerConfig,
        record: ServerRouteRecord,
        now: Long,
    ): List<ServerEndpoint> {
        val enabled = server.resolvedEndpoints().filter { it.enabled }
        if (enabled.isEmpty()) return emptyList()

        return when (server.routeMode) {
            EndpointRouteMode.LOCK_PINNED -> {
                val targetId = server.preferredEndpointId ?: enabled.first().id
                val locked = enabled.firstOrNull { it.id == targetId } ?: return emptyList()
                listOf(locked)
            }

            EndpointRouteMode.PREFER_PINNED -> {
                val preferred = enabled.firstOrNull { it.id == server.preferredEndpointId }
                val baseOrder = if (preferred != null) {
                    listOf(preferred) + enabled.filterNot { it.id == preferred.id }
                } else {
                    enabled
                }
                applyActiveFailoverOrder(baseOrder, record, now)
            }

            EndpointRouteMode.AUTO -> {
                val scoped = filterByNetworkScope(enabled, currentNetworkScope)
                val failover = record.failover?.takeIf { it.networkEpoch == networkEpoch }
                if (failover != null) {
                    val sticky = scoped.firstOrNull { it.id == failover.fallbackEndpointId }
                    if (sticky != null && now < failover.cooldownUntilMs) {
                        val remaining = rankAutoEndpointsLocked(
                            endpoints = scoped.filterNot { it.id == sticky.id },
                            record = record,
                            now = now,
                            ignoreExpiredRuntimeFailures = false,
                        )
                        return listOf(sticky) + remaining
                    }
                    if (sticky != null && now >= failover.cooldownUntilMs) {
                        // Cooldown elapsed: allow higher-priority endpoints to be probed while
                        // still keeping fresh explicit probe failures deprioritized.
                        return rankAutoEndpointsLocked(
                            endpoints = scoped,
                            record = record,
                            now = now,
                            ignoreExpiredRuntimeFailures = true,
                        )
                    }
                }
                rankAutoEndpointsLocked(
                    endpoints = scoped,
                    record = record,
                    now = now,
                    ignoreExpiredRuntimeFailures = false,
                )
            }
        }
    }

    private fun applyActiveFailoverOrder(
        baseOrder: List<ServerEndpoint>,
        record: ServerRouteRecord,
        now: Long,
    ): List<ServerEndpoint> {
        val failover = record.failover?.takeIf { it.networkEpoch == networkEpoch } ?: return baseOrder
        if (now >= failover.cooldownUntilMs) return baseOrder
        val sticky = baseOrder.firstOrNull { it.id == failover.fallbackEndpointId } ?: return baseOrder
        return listOf(sticky) + baseOrder.filterNot { it.id == sticky.id }
    }

    private fun rankAutoEndpointsLocked(
        endpoints: List<ServerEndpoint>,
        record: ServerRouteRecord,
        now: Long,
        ignoreExpiredRuntimeFailures: Boolean,
    ): List<ServerEndpoint> {
        if (endpoints.size <= 1) return endpoints

        val tiers = IntArray(endpoints.size)
        val latencies = arrayOfNulls<Long>(endpoints.size)
        var allReachableHaveLatency = true

        for (index in endpoints.indices) {
            val endpoint = endpoints[index]
            val recorded = record.healthByEndpoint[endpoint.id]
            val freshSnapshot = recorded?.takeIf { isHealthFresh(it, now, ignoreExpiredRuntimeFailures) }?.snapshot
            val tier = when (freshSnapshot?.status) {
                EndpointProbeStatus.REACHABLE -> 0
                null, EndpointProbeStatus.UNTESTED, EndpointProbeStatus.TESTING -> 1
                EndpointProbeStatus.RATE_LIMITED -> 2
                EndpointProbeStatus.UNREACHABLE,
                EndpointProbeStatus.CERT_UNTRUSTED,
                EndpointProbeStatus.AUTH_FAILED,
                -> 3
            }
            tiers[index] = tier
            if (tier == 0) {
                val lat = freshSnapshot?.latencyMs
                latencies[index] = lat
                if (lat == null) allReachableHaveLatency = false
            }
        }

        val indices = endpoints.indices.sortedWith(
            compareBy<Int>(
                { idx -> tiers[idx] },
                { idx ->
                    if (tiers[idx] == 0 && allReachableHaveLatency) {
                        (latencies[idx] ?: 0L) + idx.toLong() * PRIORITY_LATENCY_HYSTERESIS_MS
                    } else {
                        idx.toLong()
                    }
                },
                { idx -> idx },
            ),
        )
        return indices.map { endpoints[it] }
    }

    private fun isHealthFresh(
        recorded: RecordedHealth,
        now: Long,
        ignoreExpiredRuntimeFailures: Boolean,
    ): Boolean {
        if (recorded.networkEpoch != networkEpoch) return false
        val checkedAt = recorded.snapshot.checkedAtEpochMs ?: return false
        val ageMs = now - checkedAt
        if (ageMs < 0L) return false
        val maxAgeMs = if (recorded.fromExplicitProbe) healthFreshnessMs else fallbackTtlMs
        if (ageMs >= maxAgeMs) return false
        // When failover cooldown has elapsed, do not let recent traffic on the sticky fallback
        // mask higher-priority endpoints from being re-probed; only explicit user/health probes
        // continue to influence ranking during recovery.
        if (ignoreExpiredRuntimeFailures && !recorded.fromExplicitProbe) {
            return false
        }
        return true
    }

    private fun markEndpointSuccessLocked(
        server: ServerConfig,
        record: ServerRouteRecord,
        endpointId: String,
        latencyMs: Long?,
    ) {
        val now = clockMs()
        val resolved = server.resolvedEndpoints()
        val endpoint = resolved.firstOrNull { it.id == endpointId } ?: return
        val previousLatency = record.healthByEndpoint[endpointId]?.snapshot?.latencyMs
        record.lastSucceededEndpointId = endpointId
        record.healthByEndpoint[endpointId] = RecordedHealth(
            snapshot = EndpointHealthSnapshot(
                endpointId = endpointId,
                status = EndpointProbeStatus.REACHABLE,
                latencyMs = latencyMs ?: previousLatency,
                checkedAtEpochMs = now,
                networkTypeLabel = currentNetworkLabel,
                errorDetail = null,
            ),
            networkEpoch = networkEpoch,
            fromExplicitProbe = false,
        )
        record.updatedAtEpochMs = now

        if (server.routeMode == EndpointRouteMode.LOCK_PINNED) {
            record.failover = null
            return
        }

        val priorityList = basePriorityEndpointsLocked(server)
        val priorityIndex = priorityList.indexOfFirst { it.id == endpointId }
        val activeFailover = record.failover?.takeIf { it.networkEpoch == networkEpoch }

        if (activeFailover != null) {
            if (activeFailover.fallbackEndpointId == endpointId) {
                // Keep existing failover cooldown anchor so higher-priority endpoints are re-probed
                // once cooldown elapses even under continuous traffic.
                return
            }
            val stickyIndex = priorityList.indexOfFirst { it.id == activeFailover.fallbackEndpointId }
            if (priorityIndex in 0 until stickyIndex || stickyIndex < 0) {
                val count = (activeFailover.recoverySuccessCounts[endpointId] ?: 0) + 1
                activeFailover.recoverySuccessCounts[endpointId] = count
                if (now >= activeFailover.cooldownUntilMs && count >= recoverySuccessThreshold.coerceAtLeast(1)) {
                    record.failover = null
                }
            } else if (priorityIndex > stickyIndex) {
                // Failed over even further down the priority list.
                record.failover = FailoverStickiness(
                    fallbackEndpointId = endpointId,
                    fallbackUrl = endpoint.url,
                    cooldownUntilMs = now + fallbackTtlMs,
                    networkEpoch = networkEpoch,
                )
            }
        } else if (priorityIndex > 0) {
            record.failover = FailoverStickiness(
                fallbackEndpointId = endpointId,
                fallbackUrl = endpoint.url,
                cooldownUntilMs = now + fallbackTtlMs,
                networkEpoch = networkEpoch,
            )
        }
    }

    private fun markEndpointFailureLocked(
        server: ServerConfig,
        record: ServerRouteRecord,
        endpointId: String,
        status: EndpointProbeStatus,
        errorDetail: String?,
        untrustedCertFingerprint: String?,
        untrustedCertSubject: String?,
        untrustedCertIssuer: String?,
    ) {
        val now = clockMs()
        record.healthByEndpoint[endpointId] = RecordedHealth(
            snapshot = EndpointHealthSnapshot(
                endpointId = endpointId,
                status = status,
                latencyMs = null,
                checkedAtEpochMs = now,
                networkTypeLabel = currentNetworkLabel,
                errorDetail = errorDetail,
                untrustedCertFingerprint = untrustedCertFingerprint,
                untrustedCertSubject = untrustedCertSubject,
                untrustedCertIssuer = untrustedCertIssuer,
            ),
            networkEpoch = networkEpoch,
            fromExplicitProbe = false,
        )
        record.updatedAtEpochMs = now

        val activeFailover = record.failover?.takeIf { it.networkEpoch == networkEpoch } ?: return
        if (activeFailover.fallbackEndpointId == endpointId) {
            // The sticky fallback itself failed; clear stickiness so priority order is reconsidered.
            record.failover = null
            return
        }
        // A higher-priority endpoint failed during recovery probation: reset consecutive count
        // and re-arm cooldown to prevent ping-pong flapping.
        activeFailover.recoverySuccessCounts.remove(endpointId)
        val priorityList = basePriorityEndpointsLocked(server)
        val failedIdx = priorityList.indexOfFirst { it.id == endpointId }
        val stickyIdx = priorityList.indexOfFirst { it.id == activeFailover.fallbackEndpointId }
        if (failedIdx in 0 until stickyIdx) {
            activeFailover.cooldownUntilMs = now + maxOf(fallbackTtlMs, recoveryCooldownMs)
        }
    }

    private fun recordEndpointHealthLocked(
        record: ServerRouteRecord,
        snapshot: EndpointHealthSnapshot,
    ) {
        val now = clockMs()
        val isTerminalMeasurement = snapshot.status != EndpointProbeStatus.TESTING &&
            snapshot.status != EndpointProbeStatus.UNTESTED
        val normalizedSnapshot = if (isTerminalMeasurement && snapshot.checkedAtEpochMs == null) {
            snapshot.copy(
                checkedAtEpochMs = now,
                networkTypeLabel = snapshot.networkTypeLabel ?: currentNetworkLabel,
            )
        } else if (snapshot.networkTypeLabel == null && currentNetworkLabel != null) {
            snapshot.copy(networkTypeLabel = currentNetworkLabel)
        } else {
            snapshot
        }
        record.healthByEndpoint[snapshot.endpointId] = RecordedHealth(
            snapshot = normalizedSnapshot,
            networkEpoch = networkEpoch,
            fromExplicitProbe = true,
        )
        record.updatedAtEpochMs = now

        val server = record.config ?: return
        val activeFailover = record.failover?.takeIf { it.networkEpoch == networkEpoch } ?: return
        if (snapshot.status == EndpointProbeStatus.REACHABLE) {
            val priorityList = basePriorityEndpointsLocked(server)
            val probedIdx = priorityList.indexOfFirst { it.id == snapshot.endpointId }
            val stickyIdx = priorityList.indexOfFirst { it.id == activeFailover.fallbackEndpointId }
            if (probedIdx in 0 until stickyIdx && now >= activeFailover.cooldownUntilMs) {
                val count = (activeFailover.recoverySuccessCounts[snapshot.endpointId] ?: 0) + 1
                activeFailover.recoverySuccessCounts[snapshot.endpointId] = count
                if (count >= recoverySuccessThreshold.coerceAtLeast(1)) {
                    record.failover = null
                }
            }
        } else if (isTerminalMeasurement) {
            activeFailover.recoverySuccessCounts.remove(snapshot.endpointId)
        }
    }

    private fun basePriorityEndpointsLocked(server: ServerConfig): List<ServerEndpoint> {
        val enabled = server.resolvedEndpoints().filter { it.enabled }
        return when (server.routeMode) {
            EndpointRouteMode.LOCK_PINNED -> {
                val targetId = server.preferredEndpointId ?: enabled.firstOrNull()?.id
                enabled.filter { it.id == targetId }
            }
            EndpointRouteMode.PREFER_PINNED -> {
                val preferred = enabled.firstOrNull { it.id == server.preferredEndpointId }
                if (preferred != null) listOf(preferred) + enabled.filterNot { it.id == preferred.id } else enabled
            }
            EndpointRouteMode.AUTO -> filterByNetworkScope(enabled, currentNetworkScope)
        }
    }

    private fun scrobbleEligibleEndpointsLocked(server: ServerConfig): List<ResolvedServerEndpoint> =
        basePriorityEndpointsLocked(server).map { it.toResolved() }

    private fun publishRuntimeStatesLocked() {
        val now = clockMs()
        val snapshotMap = LinkedHashMap<ServerId, ServerRouteRuntimeState>(records.size)
        for ((serverId, record) in records) {
            val server = record.config
            val mode = server?.routeMode ?: EndpointRouteMode.AUTO
            val selectedId = server?.let { orderedCandidateEndpointsLocked(it, record, now).firstOrNull()?.id }
            val activeFailover = record.failover?.takeIf { it.networkEpoch == networkEpoch }
            val enabledIds = server?.resolvedEndpoints()?.filter { it.enabled }?.mapTo(HashSet()) { it.id }
            val activeId = when {
                mode == EndpointRouteMode.LOCK_PINNED -> selectedId
                activeFailover != null && (enabledIds == null || activeFailover.fallbackEndpointId in enabledIds) ->
                    activeFailover.fallbackEndpointId
                record.lastSucceededEndpointId != null &&
                    (enabledIds == null || record.lastSucceededEndpointId in enabledIds) ->
                    record.lastSucceededEndpointId
                else -> selectedId
            }
            val healthSnapshot = LinkedHashMap<String, EndpointHealthSnapshot>(record.healthByEndpoint.size)
            record.healthByEndpoint.forEach { (id, recorded) ->
                healthSnapshot[id] = recorded.snapshot
            }
            snapshotMap[serverId] = ServerRouteRuntimeState(
                serverId = serverId,
                mode = mode,
                selectedEndpointId = selectedId,
                activeEndpointId = activeId,
                lastSucceededEndpointId = record.lastSucceededEndpointId,
                playbackEndpointId = record.playbackEndpointId,
                endpointHealth = healthSnapshot,
                updatedAtEpochMs = record.updatedAtEpochMs,
            )
        }
        _routeRuntimeStates.value = snapshotMap
    }

    private fun filterByNetworkScope(
        enabled: List<ServerEndpoint>,
        scope: EndpointNetworkScope?,
    ): List<ServerEndpoint> {
        if (scope == null || scope == EndpointNetworkScope.ANY) return enabled
        val matched = enabled.filter { ep ->
            ep.networkScope == EndpointNetworkScope.ANY || ep.networkScope == scope
        }
        return matched.ifEmpty { enabled }
    }

    private fun configuredUrls(primaryUrl: String, fallbackUrls: List<String>): List<String> =
        (listOf(primaryUrl) + fallbackUrls.filter { it.isNotBlank() }).distinct()

    private fun ServerEndpoint.toResolved(): ResolvedServerEndpoint = ResolvedServerEndpoint(
        endpointId = id,
        baseUrl = url,
        allowInsecureHttp = allowInsecureHttp,
        label = effectiveLabel,
    )

    companion object {
        const val DEFAULT_FALLBACK_TTL_MS: Long = 60_000L
        const val DEFAULT_RECOVERY_COOLDOWN_MS: Long = 60_000L
        const val DEFAULT_RECOVERY_SUCCESS_THRESHOLD: Int = 2
        const val DEFAULT_HEALTH_FRESHNESS_MS: Long = 120_000L
        private const val PRIORITY_LATENCY_HYSTERESIS_MS: Long = 35L

        internal fun inferNetworkScope(networkTypeLabel: String?): EndpointNetworkScope? {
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
    }
}
