package com.amplayer.navidrome.core.network

import com.amplayer.navidrome.core.model.EndpointHealthSnapshot
import com.amplayer.navidrome.core.model.EndpointNetworkScope
import com.amplayer.navidrome.core.model.EndpointProbeStatus
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.ServerEndpoint
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerRouteRuntimeState

internal data class RecordedEndpointHealth(
    val snapshot: EndpointHealthSnapshot,
    val networkEpoch: Long,
    val fromExplicitProbe: Boolean,
)

internal data class FailoverStickiness(
    val fallbackEndpointId: String,
    val fallbackUrl: String,
    var cooldownUntilMs: Long,
    val networkEpoch: Long,
    val recoverySuccessCounts: MutableMap<String, Int> = LinkedHashMap(),
)

internal class ServerRouteRecord(
    var routeConfig: RegisteredRouteConfig? = null,
    var failover: FailoverStickiness? = null,
    var lastSucceededEndpointId: String? = null,
    var playbackEndpointId: String? = null,
    val healthByEndpoint: LinkedHashMap<String, RecordedEndpointHealth> = LinkedHashMap(),
    var updatedAtEpochMs: Long = 0L,
)

internal object ServerEndpointRanking {
    private const val PRIORITY_LATENCY_HYSTERESIS_MS: Long = 35L

    fun syncRouteConfig(
        record: ServerRouteRecord,
        config: RegisteredRouteConfig,
        now: Long,
    ) {
        record.routeConfig = config
        val validIds = config.endpoints.mapTo(HashSet()) { it.id }
        val enabledIds = config.endpoints.filter { it.enabled }.mapTo(HashSet()) { it.id }
        record.healthByEndpoint.keys.removeIf { it !in validIds }
        if (record.lastSucceededEndpointId !in enabledIds) {
            record.lastSucceededEndpointId = null
        }
        if (record.playbackEndpointId !in validIds) {
            record.playbackEndpointId = null
        }
        if (record.failover?.fallbackEndpointId !in enabledIds || config.routeMode == EndpointRouteMode.LOCK_PINNED) {
            record.failover = null
        }
        record.updatedAtEpochMs = now
    }

    fun orderedCandidateEndpoints(
        config: RegisteredRouteConfig,
        record: ServerRouteRecord,
        now: Long,
        networkEpoch: Long,
        currentNetworkScope: EndpointNetworkScope?,
        fallbackTtlMs: Long,
        healthFreshnessMs: Long,
    ): List<ServerEndpoint> {
        val enabled = config.endpoints.filter { it.enabled }
        if (enabled.isEmpty()) return emptyList()

        return when (config.routeMode) {
            EndpointRouteMode.LOCK_PINNED -> {
                val targetId = config.preferredEndpointId ?: enabled.first().id
                val locked = enabled.firstOrNull { it.id == targetId } ?: return emptyList()
                listOf(locked)
            }

            EndpointRouteMode.PREFER_PINNED -> {
                val preferred = enabled.firstOrNull { it.id == config.preferredEndpointId }
                val baseOrder = if (preferred != null) {
                    listOf(preferred) + enabled.filterNot { it.id == preferred.id }
                } else {
                    enabled
                }
                applyActiveFailoverOrder(baseOrder, record, now, networkEpoch)
            }

            EndpointRouteMode.AUTO -> {
                val scoped = filterByNetworkScope(enabled, currentNetworkScope)
                val failover = record.failover?.takeIf { it.networkEpoch == networkEpoch }
                if (failover != null) {
                    val sticky = scoped.firstOrNull { it.id == failover.fallbackEndpointId }
                    if (sticky != null && now < failover.cooldownUntilMs) {
                        val remaining = rankAutoEndpoints(
                            endpoints = scoped.filterNot { it.id == sticky.id },
                            record = record,
                            now = now,
                            networkEpoch = networkEpoch,
                            fallbackTtlMs = fallbackTtlMs,
                            healthFreshnessMs = healthFreshnessMs,
                            ignoreExpiredRuntimeFailures = false,
                        )
                        return listOf(sticky) + remaining
                    }
                    if (sticky != null && now >= failover.cooldownUntilMs) {
                        return rankAutoEndpoints(
                            endpoints = scoped,
                            record = record,
                            now = now,
                            networkEpoch = networkEpoch,
                            fallbackTtlMs = fallbackTtlMs,
                            healthFreshnessMs = healthFreshnessMs,
                            ignoreExpiredRuntimeFailures = true,
                        )
                    }
                }
                rankAutoEndpoints(
                    endpoints = scoped,
                    record = record,
                    now = now,
                    networkEpoch = networkEpoch,
                    fallbackTtlMs = fallbackTtlMs,
                    healthFreshnessMs = healthFreshnessMs,
                    ignoreExpiredRuntimeFailures = false,
                )
            }
        }
    }

    fun basePriorityEndpoints(
        config: RegisteredRouteConfig,
        currentNetworkScope: EndpointNetworkScope?,
    ): List<ServerEndpoint> {
        val enabled = config.endpoints.filter { it.enabled }
        return when (config.routeMode) {
            EndpointRouteMode.LOCK_PINNED -> {
                val targetId = config.preferredEndpointId ?: enabled.firstOrNull()?.id
                enabled.filter { it.id == targetId }
            }
            EndpointRouteMode.PREFER_PINNED -> {
                val preferred = enabled.firstOrNull { it.id == config.preferredEndpointId }
                if (preferred != null) listOf(preferred) + enabled.filterNot { it.id == preferred.id } else enabled
            }
            EndpointRouteMode.AUTO -> filterByNetworkScope(enabled, currentNetworkScope)
        }
    }

    fun buildRuntimeState(
        serverId: ServerId,
        record: ServerRouteRecord,
        now: Long,
        networkEpoch: Long,
        currentNetworkScope: EndpointNetworkScope?,
        fallbackTtlMs: Long,
        healthFreshnessMs: Long,
    ): ServerRouteRuntimeState {
        val config = record.routeConfig
        val mode = config?.routeMode ?: EndpointRouteMode.AUTO
        val selectedId = config?.let {
            orderedCandidateEndpoints(
                config = it,
                record = record,
                now = now,
                networkEpoch = networkEpoch,
                currentNetworkScope = currentNetworkScope,
                fallbackTtlMs = fallbackTtlMs,
                healthFreshnessMs = healthFreshnessMs,
            ).firstOrNull()?.id
        }
        val activeFailover = record.failover?.takeIf { it.networkEpoch == networkEpoch }
        val enabledIds = config?.endpoints?.filter { it.enabled }?.mapTo(HashSet()) { it.id }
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
        return ServerRouteRuntimeState(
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

    private fun applyActiveFailoverOrder(
        baseOrder: List<ServerEndpoint>,
        record: ServerRouteRecord,
        now: Long,
        networkEpoch: Long,
    ): List<ServerEndpoint> {
        val failover = record.failover?.takeIf { it.networkEpoch == networkEpoch } ?: return baseOrder
        if (now >= failover.cooldownUntilMs) return baseOrder
        val sticky = baseOrder.firstOrNull { it.id == failover.fallbackEndpointId } ?: return baseOrder
        return listOf(sticky) + baseOrder.filterNot { it.id == sticky.id }
    }

    private fun rankAutoEndpoints(
        endpoints: List<ServerEndpoint>,
        record: ServerRouteRecord,
        now: Long,
        networkEpoch: Long,
        fallbackTtlMs: Long,
        healthFreshnessMs: Long,
        ignoreExpiredRuntimeFailures: Boolean,
    ): List<ServerEndpoint> {
        if (endpoints.size <= 1) return endpoints

        val tiers = IntArray(endpoints.size)
        val latencies = arrayOfNulls<Long>(endpoints.size)
        var allReachableHaveLatency = true

        for (index in endpoints.indices) {
            val endpoint = endpoints[index]
            val recorded = record.healthByEndpoint[endpoint.id]
            val freshSnapshot = recorded?.takeIf {
                isHealthFresh(it, now, networkEpoch, fallbackTtlMs, healthFreshnessMs, ignoreExpiredRuntimeFailures)
            }?.snapshot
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
        recorded: RecordedEndpointHealth,
        now: Long,
        networkEpoch: Long,
        fallbackTtlMs: Long,
        healthFreshnessMs: Long,
        ignoreExpiredRuntimeFailures: Boolean,
    ): Boolean {
        if (recorded.networkEpoch != networkEpoch) return false
        val checkedAt = recorded.snapshot.checkedAtEpochMs ?: return false
        val ageMs = now - checkedAt
        if (ageMs < 0L) return false
        val maxAgeMs = if (recorded.fromExplicitProbe) healthFreshnessMs else fallbackTtlMs
        if (ageMs >= maxAgeMs) return false
        if (ignoreExpiredRuntimeFailures && !recorded.fromExplicitProbe) {
            return false
        }
        return true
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
}
