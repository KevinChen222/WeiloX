package com.amplayer.navidrome.core.network

import com.amplayer.navidrome.core.model.EndpointHealthSnapshot
import com.amplayer.navidrome.core.model.EndpointNetworkScope
import com.amplayer.navidrome.core.model.EndpointProbeStatus
import com.amplayer.navidrome.core.model.EndpointRouteMode

/**
 * Locked state mutation helpers for [ServerEndpointResolver] health snapshots, failover
 * stickiness, and anti-flap recovery probation.
 */
internal object ServerEndpointHealthMutations {

    fun markEndpointSuccess(
        config: RegisteredRouteConfig,
        record: ServerRouteRecord,
        endpointId: String,
        latencyMs: Long?,
        now: Long,
        networkEpoch: Long,
        currentNetworkLabel: String?,
        currentNetworkScope: EndpointNetworkScope?,
        fallbackTtlMs: Long,
        recoverySuccessThreshold: Int,
    ) {
        val endpoint = config.endpoints.firstOrNull { it.id == endpointId } ?: return
        val previousLatency = record.healthByEndpoint[endpointId]?.snapshot?.latencyMs
        record.lastSucceededEndpointId = endpointId
        record.healthByEndpoint[endpointId] = RecordedEndpointHealth(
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

        if (config.routeMode == EndpointRouteMode.LOCK_PINNED) {
            record.failover = null
            return
        }

        val priorityList = ServerEndpointRanking.basePriorityEndpoints(config, currentNetworkScope)
        val priorityIndex = priorityList.indexOfFirst { it.id == endpointId }
        val activeFailover = record.failover?.takeIf { it.networkEpoch == networkEpoch }

        if (activeFailover != null) {
            if (activeFailover.fallbackEndpointId == endpointId) {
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

    fun markEndpointFailure(
        config: RegisteredRouteConfig?,
        record: ServerRouteRecord,
        endpointId: String,
        status: EndpointProbeStatus,
        errorDetail: String?,
        untrustedCertFingerprint: String?,
        untrustedCertSubject: String?,
        untrustedCertIssuer: String?,
        now: Long,
        networkEpoch: Long,
        currentNetworkLabel: String?,
        currentNetworkScope: EndpointNetworkScope?,
        fallbackTtlMs: Long,
        recoveryCooldownMs: Long,
    ) {
        record.healthByEndpoint[endpointId] = RecordedEndpointHealth(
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
            record.failover = null
            return
        }
        activeFailover.recoverySuccessCounts.remove(endpointId)
        val priorityList = config?.let {
            ServerEndpointRanking.basePriorityEndpoints(it, currentNetworkScope)
        }.orEmpty()
        val failedIdx = priorityList.indexOfFirst { it.id == endpointId }
        val stickyIdx = priorityList.indexOfFirst { it.id == activeFailover.fallbackEndpointId }
        if (failedIdx in 0 until stickyIdx) {
            activeFailover.cooldownUntilMs = now + maxOf(fallbackTtlMs, recoveryCooldownMs)
        }
    }

    fun recordExplicitHealth(
        record: ServerRouteRecord,
        snapshot: EndpointHealthSnapshot,
        now: Long,
        networkEpoch: Long,
        currentNetworkLabel: String?,
        currentNetworkScope: EndpointNetworkScope?,
        recoverySuccessThreshold: Int,
    ) {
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
        record.healthByEndpoint[snapshot.endpointId] = RecordedEndpointHealth(
            snapshot = normalizedSnapshot,
            networkEpoch = networkEpoch,
            fromExplicitProbe = true,
        )
        record.updatedAtEpochMs = now

        val config = record.routeConfig ?: return
        val activeFailover = record.failover?.takeIf { it.networkEpoch == networkEpoch } ?: return
        if (snapshot.status == EndpointProbeStatus.REACHABLE) {
            val priorityList = ServerEndpointRanking.basePriorityEndpoints(config, currentNetworkScope)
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
}
