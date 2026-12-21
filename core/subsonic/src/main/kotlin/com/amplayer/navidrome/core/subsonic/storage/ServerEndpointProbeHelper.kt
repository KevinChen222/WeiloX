package com.amplayer.navidrome.core.subsonic.storage

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.EndpointHealthSnapshot
import com.amplayer.navidrome.core.model.EndpointNetworkScope
import com.amplayer.navidrome.core.model.EndpointProbeStatus
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.EndpointTlsMode
import com.amplayer.navidrome.core.model.OpenSubsonicCapabilities
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerEndpoint
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.subsonic.DuplicateServerUrlsException
import com.amplayer.navidrome.core.subsonic.ServerDraft
import com.amplayer.navidrome.core.subsonic.SubsonicUrlNormalizer
import com.amplayer.navidrome.core.subsonic.deriveLegacyTopLevelPin
import com.amplayer.navidrome.core.subsonic.dto.SubsonicMappers
import com.amplayer.navidrome.core.subsonic.network.ServerEndpointResolver
import com.amplayer.navidrome.core.subsonic.network.SubsonicHttpExecutor
import com.amplayer.navidrome.core.subsonic.network.shareSubsonicRouteBudget
import com.amplayer.navidrome.core.subsonic.tls.CertificateFingerprint
import com.amplayer.navidrome.core.subsonic.tls.TofuCertificateRegistry
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Endpoint probing, handshake capability detection, draft endpoint normalization, and route
 * health helpers for [DataStoreServerRepository].
 */
internal class ServerEndpointProbeHelper(
    private val endpointResolver: ServerEndpointResolver,
    private val httpExecutor: SubsonicHttpExecutor,
    private val sharedOkHttpClient: okhttp3.OkHttpClient?,
) {
    private val probeSemaphore = Semaphore(MAX_CONCURRENT_ENDPOINT_PROBES)

    suspend fun probeServerEndpoints(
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

    suspend fun probeDraftEndpoints(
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

    suspend fun probeHandshakeCapabilities(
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

    fun normalizeDraftToConfig(draft: ServerDraft, serverId: ServerId): ServerConfig {
        val trimmedName = draft.name.trim()
        val trimmedUsername = draft.username.trim()
        require(trimmedName.isNotBlank()) { "Server name must not be blank" }
        require(trimmedUsername.isNotBlank()) { "Username must not be blank" }

        val normalizedEndpoints = if (draft.endpoints.isNotEmpty()) {
            normalizeDraftEndpoints(draft.endpoints)
        } else {
            val normalizedPrimary = SubsonicUrlNormalizer.normalizeBaseUrl(draft.primaryUrl, draft.allowInsecureHttp)
            val normalizedFallbacks = draft.fallbackUrls.map {
                SubsonicUrlNormalizer.normalizeBaseUrl(it, draft.allowInsecureHttp)
            }
            val urls = listOf(normalizedPrimary) + normalizedFallbacks
            val canonicalKeys = urls.map { url ->
                SubsonicUrlNormalizer.canonicalEndpointKey(url, draft.allowInsecureHttp)
            }
            if (canonicalKeys.distinct().size != canonicalKeys.size) {
                throw DuplicateServerUrlsException()
            }
            val formattedPin = draft.pinnedCertSha256
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.let { CertificateFingerprint.formatColonHex(it) }
            urls.mapIndexed { index, url ->
                val isHttps = url.startsWith("https://", ignoreCase = true)
                val usePin = isHttps && formattedPin != null
                ServerEndpoint(
                    id = if (index == 0) ServerConfig.PRIMARY_ENDPOINT_ID else "${ServerConfig.FALLBACK_ENDPOINT_ID_PREFIX}$index",
                    label = "",
                    url = url,
                    enabled = true,
                    allowInsecureHttp = draft.allowInsecureHttp,
                    tlsMode = if (usePin) EndpointTlsMode.PINNED_SHA256 else EndpointTlsMode.SYSTEM_DEFAULT,
                    pinnedCertSha256 = if (usePin) formattedPin else null,
                    networkScope = EndpointNetworkScope.ANY,
                )
            }
        }

        require(normalizedEndpoints.any { it.enabled }) { "At least one server endpoint must be enabled" }
        TofuCertificateRegistry.validateServerEndpointPinConflicts(normalizedEndpoints)

        val effectivePreferred = validateAndNormalizePreferredEndpointId(
            routeMode = draft.routeMode,
            preferredEndpointId = draft.preferredEndpointId,
            endpoints = normalizedEndpoints,
        )
        val primaryUrl = normalizedEndpoints.first().url
        val fallbackUrls = normalizedEndpoints.drop(1).map { it.url }.toImmutableList()
        val legacyTopLevelPin = if (draft.endpoints.isNotEmpty()) {
            deriveLegacyTopLevelPin(normalizedEndpoints)
        } else {
            draft.pinnedCertSha256?.trim()?.takeIf { it.isNotEmpty() }?.let { CertificateFingerprint.formatColonHex(it) }
        }
        val legacyAllowHttp = if (draft.endpoints.isNotEmpty()) {
            normalizedEndpoints.any { it.allowInsecureHttp }
        } else {
            draft.allowInsecureHttp
        }

        return ServerConfig(
            id = serverId,
            name = trimmedName,
            primaryUrl = primaryUrl,
            fallbackUrl = fallbackUrls.firstOrNull(),
            fallbackUrls = fallbackUrls,
            username = trimmedUsername,
            authMode = draft.authMode,
            allowInsecureHttp = legacyAllowHttp,
            pinnedCertSha256 = legacyTopLevelPin,
            endpoints = normalizedEndpoints,
            routeMode = draft.routeMode,
            preferredEndpointId = effectivePreferred,
            backgroundCatalogSyncEnabled = draft.backgroundCatalogSyncEnabled,
        )
    }

    fun extractRawDraftEndpoints(draft: ServerDraft): List<ServerEndpoint> {
        if (draft.endpoints.isNotEmpty()) {
            return draft.endpoints.mapIndexed { index, endpoint ->
                val id = endpoint.id.trim().ifEmpty {
                    if (index == 0) ServerConfig.PRIMARY_ENDPOINT_ID else "${ServerConfig.FALLBACK_ENDPOINT_ID_PREFIX}$index"
                }
                endpoint.copy(id = id)
            }
        }
        val urls = (listOf(draft.primaryUrl) + draft.fallbackUrls).filter { it.isNotBlank() }
        val pin = draft.pinnedCertSha256?.trim()?.takeIf { it.isNotEmpty() }
        return urls.mapIndexed { index, url ->
            val isHttps = url.trim().startsWith("https://", ignoreCase = true)
            val usePin = isHttps && pin != null
            ServerEndpoint(
                id = if (index == 0) ServerConfig.PRIMARY_ENDPOINT_ID else "${ServerConfig.FALLBACK_ENDPOINT_ID_PREFIX}$index",
                url = url.trim(),
                enabled = true,
                allowInsecureHttp = draft.allowInsecureHttp,
                tlsMode = if (usePin) EndpointTlsMode.PINNED_SHA256 else EndpointTlsMode.SYSTEM_DEFAULT,
                pinnedCertSha256 = if (usePin) pin else null,
                networkScope = EndpointNetworkScope.ANY,
            )
        }
    }

    fun selectProbeTargets(
        endpoints: List<ServerEndpoint>,
        targetEndpointId: String?,
    ): List<ServerEndpoint> {
        val cleanedTarget = targetEndpointId?.trim()?.takeIf { it.isNotEmpty() }
        return if (cleanedTarget != null) {
            endpoints.filter { it.id == cleanedTarget }
        } else {
            endpoints.filter { it.enabled }
        }
    }

    fun validateAndNormalizePreferredEndpointId(
        routeMode: EndpointRouteMode,
        preferredEndpointId: String?,
        endpoints: List<ServerEndpoint>,
    ): String? {
        val cleaned = preferredEndpointId?.trim()?.takeIf { it.isNotEmpty() }
        return when (routeMode) {
            EndpointRouteMode.LOCK_PINNED -> {
                val target = cleaned ?: endpoints.firstOrNull { it.enabled }?.id
                require(target != null && endpoints.any { it.id == target && it.enabled }) {
                    "Locked endpoint must reference an enabled endpoint"
                }
                target
            }
            EndpointRouteMode.PREFER_PINNED -> {
                if (cleaned != null) {
                    require(endpoints.any { it.id == cleaned && it.enabled }) {
                        "Preferred endpoint must reference an enabled endpoint"
                    }
                    cleaned
                } else {
                    endpoints.firstOrNull { it.enabled }?.id
                }
            }
            EndpointRouteMode.AUTO -> cleaned?.takeIf { id -> endpoints.any { it.id == id } }
        }
    }

    fun shareServerRouteBudgets(server: ServerConfig) {
        if (!server.isSubsonic) return
        val urls = server.resolvedEndpoints().map { it.url }
        sharedOkHttpClient?.shareSubsonicRouteBudget(urls)
    }

    private fun normalizeDraftEndpoints(rawEndpoints: List<ServerEndpoint>): List<ServerEndpoint> {
        val seenIds = HashSet<String>(rawEndpoints.size)
        val canonicalKeys = ArrayList<String>(rawEndpoints.size)
        val normalized = rawEndpoints.mapIndexed { index, endpoint ->
            val id = endpoint.id.trim().ifEmpty {
                if (index == 0) ServerConfig.PRIMARY_ENDPOINT_ID else "${ServerConfig.FALLBACK_ENDPOINT_ID_PREFIX}$index"
            }
            require(seenIds.add(id)) { "Server endpoint IDs must be unique: $id" }
            val normalizedUrl = SubsonicUrlNormalizer.normalizeBaseUrl(
                rawUrl = endpoint.url,
                allowInsecureHttp = endpoint.allowInsecureHttp,
            )
            canonicalKeys += SubsonicUrlNormalizer.canonicalEndpointKey(normalizedUrl, endpoint.allowInsecureHttp)
            val isHttps = normalizedUrl.startsWith("https://", ignoreCase = true)
            val formattedPin = if (isHttps && endpoint.tlsMode == EndpointTlsMode.PINNED_SHA256) {
                endpoint.pinnedCertSha256?.trim()?.takeIf { it.isNotEmpty() }?.let { CertificateFingerprint.formatColonHex(it) }
            } else {
                null
            }
            val effectiveTlsMode = if (formattedPin != null) {
                EndpointTlsMode.PINNED_SHA256
            } else {
                EndpointTlsMode.SYSTEM_DEFAULT
            }
            endpoint.copy(
                id = id,
                label = endpoint.label.trim(),
                url = normalizedUrl,
                tlsMode = effectiveTlsMode,
                pinnedCertSha256 = formattedPin,
            )
        }
        if (canonicalKeys.distinct().size != canonicalKeys.size) {
            throw DuplicateServerUrlsException()
        }
        return normalized
    }

    private companion object {
        const val MAX_CONCURRENT_ENDPOINT_PROBES: Int = 2
    }
}
