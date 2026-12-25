package com.amplayer.navidrome.core.subsonic.storage

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.EndpointHealthSnapshot
import com.amplayer.navidrome.core.model.EndpointProbeStatus
import com.amplayer.navidrome.core.model.OpenSubsonicCapabilities
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerEndpoint
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerRouteRuntimeState
import com.amplayer.navidrome.core.network.ServerDraft
import com.amplayer.navidrome.core.network.ServerProbeDelegate
import com.amplayer.navidrome.core.network.shareSubsonicRouteBudget
import com.amplayer.navidrome.core.subsonic.SubsonicUrlNormalizer
import com.amplayer.navidrome.core.subsonic.dto.SubsonicMappers
import com.amplayer.navidrome.core.subsonic.network.ServerEndpointResolver
import com.amplayer.navidrome.core.subsonic.network.SubsonicHttpExecutor
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient

/**
 * OpenSubsonic implementation of [ServerProbeDelegate] performing single-endpoint health probes
 * and isolated handshake capability detection.
 */
internal class ServerEndpointProbeHelper(
    private val endpointResolver: ServerEndpointResolver,
    private val httpExecutor: SubsonicHttpExecutor,
    private val sharedOkHttpClient: OkHttpClient?,
) : ServerProbeDelegate {
    private val probeSemaphore = Semaphore(MAX_CONCURRENT_ENDPOINT_PROBES)

    override val routeRuntimeStates: StateFlow<Map<ServerId, ServerRouteRuntimeState>>
        get() = endpointResolver.routeRuntimeStates

    override fun syncServers(servers: Collection<ServerConfig>) {
        endpointResolver.syncServers(servers)
    }

    override fun invalidate(serverId: ServerId) {
        endpointResolver.invalidate(serverId)
    }

    override suspend fun probeServerEndpoints(
        server: ServerConfig,
        allEndpoints: List<ServerEndpoint>,
        targets: List<ServerEndpoint>,
        secret: String?,
    ): Map<String, EndpointHealthSnapshot> {
        val networkLabel = endpointResolver.currentNetworkTypeLabel()
        if (secret.isNullOrBlank()) {
            val now = System.currentTimeMillis()
            val failures = LinkedHashMap<String, EndpointHealthSnapshot>(targets.size)
            targets.forEach { ep ->
                val snap = EndpointHealthSnapshot(
                    endpointId = ep.id,
                    status = EndpointProbeStatus.AUTH_FAILED,
                    checkedAtEpochMs = now,
                    networkTypeLabel = networkLabel,
                    errorDetail = "Missing server credentials",
                )
                failures[ep.id] = snap
            }
            endpointResolver.recordEndpointHealthBatch(server.id, failures)
            return failures
        }

        shareServerRouteBudgets(server)
        targets.forEach { endpoint ->
            endpointResolver.recordEndpointHealth(
                serverId = server.id,
                snapshot = EndpointHealthSnapshot(
                    endpointId = endpoint.id,
                    status = EndpointProbeStatus.TESTING,
                    networkTypeLabel = networkLabel,
                ),
            )
        }

        val allUrls = allEndpoints.map { it.url }
        val results = coroutineScope {
            targets.map { endpoint ->
                async {
                    probeSemaphore.withPermit {
                        val snapshot = httpExecutor.probeSingleEndpoint(
                            endpoint = endpoint,
                            username = server.username,
                            secret = secret,
                            authMode = server.authMode,
                            capabilities = server.capabilities,
                            allServerUrls = allUrls,
                        )
                        endpointResolver.recordEndpointHealth(server.id, snapshot)
                        endpoint.id to snapshot
                    }
                }
            }.awaitAll()
        }
        return LinkedHashMap<String, EndpointHealthSnapshot>(results.size).apply {
            results.forEach { (id, snapshot) -> put(id, snapshot) }
        }
    }

    override suspend fun probeDraftEndpoints(
        draft: ServerDraft,
        rawEndpoints: List<ServerEndpoint>,
        targets: List<ServerEndpoint>,
        existingServer: ServerConfig?,
        resolvedSecret: String?,
    ): Map<String, EndpointHealthSnapshot> {
        val networkLabel = endpointResolver.currentNetworkTypeLabel()
        val trimmedUsername = draft.username.trim()
        if (trimmedUsername.isBlank() || resolvedSecret.isNullOrBlank()) {
            val now = System.currentTimeMillis()
            return LinkedHashMap<String, EndpointHealthSnapshot>(targets.size).apply {
                targets.forEach { endpoint ->
                    put(
                        endpoint.id,
                        EndpointHealthSnapshot(
                            endpointId = endpoint.id,
                            status = EndpointProbeStatus.AUTH_FAILED,
                            checkedAtEpochMs = now,
                            networkTypeLabel = networkLabel,
                            errorDetail = "Server username or credential is blank",
                        ),
                    )
                }
            }
        }

        val allUrls = rawEndpoints.mapNotNull { ep ->
            runSuspendCatching { SubsonicUrlNormalizer.normalizeBaseUrl(ep.url, ep.allowInsecureHttp) }.getOrNull()
        }
        sharedOkHttpClient?.shareSubsonicRouteBudget(allUrls)
        val capabilities = existingServer?.capabilities ?: OpenSubsonicCapabilities()

        val results = coroutineScope {
            targets.map { endpoint ->
                async {
                    probeSemaphore.withPermit {
                        val snapshot = httpExecutor.probeSingleEndpoint(
                            endpoint = endpoint,
                            username = trimmedUsername,
                            secret = resolvedSecret,
                            authMode = draft.authMode,
                            capabilities = capabilities,
                            allServerUrls = allUrls,
                        )
                        endpoint.id to snapshot
                    }
                }
            }.awaitAll()
        }
        return LinkedHashMap<String, EndpointHealthSnapshot>(results.size).apply {
            results.forEach { (id, snapshot) -> put(id, snapshot) }
        }
    }

    override suspend fun probeHandshakeCapabilities(
        probeConfig: ServerConfig,
        resolvedSecret: String,
        routeServerId: ServerId?,
    ): OpenSubsonicCapabilities {
        val isolatedClient = httpExecutor.createIsolatedHandshakeClient(probeConfig.resolvedEndpoints())
        return try {
            val probedExtensions = httpExecutor.probeOpenSubsonicExtensions(
                server = probeConfig,
                gracefulOnLegacyServer = true,
                clientOverride = isolatedClient,
                routeServerId = null,
            )
            val pingResult = httpExecutor.ping(
                server = probeConfig.copy(capabilities = probedExtensions),
                secret = resolvedSecret,
                syncServerPin = false,
                routeServerId = routeServerId,
                clientOverride = isolatedClient,
            )
            SubsonicMappers.mergeCapabilitiesWithPing(probedExtensions, pingResult)
        } finally {
            runSuspendCatching { isolatedClient.connectionPool.evictAll() }
        }
    }

    private fun shareServerRouteBudgets(server: ServerConfig) {
        if (!server.isSubsonic) return
        val urls = server.resolvedEndpoints().map { it.url }
        sharedOkHttpClient?.shareSubsonicRouteBudget(urls)
    }

    private companion object {
        const val MAX_CONCURRENT_ENDPOINT_PROBES: Int = 2
    }
}
