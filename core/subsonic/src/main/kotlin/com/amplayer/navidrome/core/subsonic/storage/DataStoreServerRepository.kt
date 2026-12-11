package com.amplayer.navidrome.core.subsonic.storage

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.EndpointHealthSnapshot
import com.amplayer.navidrome.core.model.EndpointNetworkScope
import com.amplayer.navidrome.core.model.EndpointProbeStatus
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.EndpointTlsMode
import com.amplayer.navidrome.core.model.OpenSubsonicCapabilities
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerEndpoint
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.model.ServerRouteRuntimeState
import com.amplayer.navidrome.core.subsonic.CredentialCipher
import com.amplayer.navidrome.core.subsonic.DuplicateServerUrlsException
import com.amplayer.navidrome.core.subsonic.ServerBackupEntry
import com.amplayer.navidrome.core.subsonic.ServerDraft
import com.amplayer.navidrome.core.subsonic.ServerIdentityConflictException
import com.amplayer.navidrome.core.subsonic.ServerRepository
import com.amplayer.navidrome.core.subsonic.SubsonicUrlNormalizer
import com.amplayer.navidrome.core.subsonic.deriveLegacyTopLevelPin
import com.amplayer.navidrome.core.subsonic.dto.SubsonicMappers
import com.amplayer.navidrome.core.subsonic.network.ServerEndpointResolver
import com.amplayer.navidrome.core.subsonic.network.SubsonicHttpExecutor
import com.amplayer.navidrome.core.subsonic.network.cancelQueuedSubsonicCalls
import com.amplayer.navidrome.core.subsonic.network.shareSubsonicRouteBudget
import com.amplayer.navidrome.core.subsonic.normalizeAndValidateServerBackup
import com.amplayer.navidrome.core.subsonic.tls.CertificateFingerprint
import com.amplayer.navidrome.core.subsonic.tls.TofuCertificateRegistry
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

@Serializable
private data class PersistedServersEnvelope(
    val servers: List<PersistedServerRecord> = emptyList(),
)

@Serializable
private data class PersistedCapabilitiesRecord(
    val isOpenSubsonic: Boolean = false,
    val serverType: String? = null,
    val serverVersion: String? = null,
    val apiVersion: String = OpenSubsonicCapabilities.DEFAULT_SUBSONIC_API_VERSION,
    val formPostVersion: Int? = null,
    val transcodeOffsetVersion: Int? = null,
    val songLyricsVersion: Int? = null,
    val apiKeyAuthenticationVersion: Int? = null,
    val supportedExtensions: Map<String, List<Int>> = emptyMap(),
)

@Serializable
private data class PersistedEndpointRecord(
    val id: String,
    val label: String = "",
    val url: String,
    val enabled: Boolean = true,
    val allowInsecureHttp: Boolean = false,
    val tlsMode: String = EndpointTlsMode.SYSTEM_DEFAULT.name,
    val pinnedCertSha256: String? = null,
    val networkScope: String = EndpointNetworkScope.ANY.name,
)

@Serializable
private data class PersistedServerRecord(
    val id: String,
    val name: String,
    val primaryUrl: String = "",
    val fallbackUrl: String? = null,
    val username: String = "",
    val authMode: String = AuthMode.SUBSONIC_TOKEN_SALT.name,
    val isActive: Boolean = false,
    val allowInsecureHttp: Boolean = false,
    val pinnedCertSha256: String? = null,
    val musicFolderId: String? = null,
    val capabilities: PersistedCapabilitiesRecord = PersistedCapabilitiesRecord(),
    val kind: String = ServerKind.SUBSONIC.name,
    val fallbackUrls: List<String>? = null,
    val endpoints: List<PersistedEndpointRecord>? = null,
    val routeMode: String = EndpointRouteMode.AUTO.name,
    val preferredEndpointId: String? = null,
    val backgroundCatalogSyncEnabled: Boolean = true,
)

internal class DataStoreServerRepository(
    private val dataStore: DataStore<Preferences>,
    private val credentialCipher: CredentialCipher,
    private val json: Json,
    private val certificateRegistry: TofuCertificateRegistry,
    private val endpointResolver: ServerEndpointResolver,
    private val httpExecutor: SubsonicHttpExecutor,
    private val sharedOkHttpClient: okhttp3.OkHttpClient? = null,
    private val streamingOkHttpClient: okhttp3.OkHttpClient? = null,
    private val pluginOkHttpClient: okhttp3.OkHttpClient? = null,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) : ServerRepository, java.io.Closeable {

    private val probedServerIds = ConcurrentHashMap.newKeySet<ServerId>()
    private val probeSemaphore = Semaphore(MAX_CONCURRENT_ENDPOINT_PROBES)
    private val syncLock = Any()
    private var hasSyncedSnapshot = false
    private var lastSyncedRawJson: String? = null
    private var lastSyncedConfigs: ImmutableList<ServerConfig> = persistentListOf()
    private val initialSyncDone = CompletableDeferred<Unit>()
    private val _registrySyncCount = AtomicInteger(0)

    internal val registrySyncCount: Int
        get() = _registrySyncCount.get()

    private val syncJob = scope.launch {
        try {
            dataStore.data.collect { prefs ->
                applyPersistedServers(prefs[SERVERS_KEY])
            }
        } finally {
            if (!initialSyncDone.isCompleted) {
                initialSyncDone.complete(Unit)
            }
        }
    }

    override fun close() {
        syncJob.cancel()
    }

    override val routeRuntimeStates: StateFlow<Map<ServerId, ServerRouteRuntimeState>>
        get() = endpointResolver.routeRuntimeStates

    override fun disconnectAllConnections() {
        val subsonicClients = listOfNotNull(sharedOkHttpClient, streamingOkHttpClient)
        val allClients = listOfNotNull(sharedOkHttpClient, streamingOkHttpClient, pluginOkHttpClient)
        if (allClients.isEmpty()) return
        val executor = sharedOkHttpClient?.dispatcher?.executorService
            ?: streamingOkHttpClient?.dispatcher?.executorService
            ?: pluginOkHttpClient?.dispatcher?.executorService
            ?: return
        runCatching {
            executor.execute {
                for (client in subsonicClients) {
                    runCatching { client.cancelQueuedSubsonicCalls() }
                }
                for (client in allClients) {
                    runCatching { client.dispatcher.cancelAll() }
                    runCatching { client.connectionPool.evictAll() }
                }
            }
        }
    }

    override val servers: Flow<ImmutableList<ServerConfig>> = dataStore.data
        .map { prefs ->
            initialSyncDone.await()
            decodeCachedServers(prefs[SERVERS_KEY])
        }
        .distinctUntilChanged()

    override val activeServer: Flow<ServerConfig?> = servers.map { list ->
        list.firstOrNull { it.isActive } ?: list.firstOrNull()
    }.distinctUntilChanged()

    private fun decodeCachedServers(rawJson: String?): ImmutableList<ServerConfig> =
        synchronized(syncLock) {
            if (hasSyncedSnapshot && rawJson == lastSyncedRawJson) {
                lastSyncedConfigs
            } else {
                decodeServers(rawJson)
            }
        }

    private fun applyPersistedServers(rawJson: String?) {
        synchronized(syncLock) {
            if (hasSyncedSnapshot && rawJson == lastSyncedRawJson) return
            val configs = decodeServers(rawJson)
            val remote = configs.filter { it.isSubsonic }
            remote.forEach(::shareServerRouteBudgets)
            certificateRegistry.syncServers(remote)
            endpointResolver.syncServers(remote)
            _registrySyncCount.incrementAndGet()
            lastSyncedRawJson = rawJson
            lastSyncedConfigs = configs
            hasSyncedSnapshot = true
            if (!initialSyncDone.isCompleted) {
                initialSyncDone.complete(Unit)
            }
        }
    }

    override suspend fun testServerConnection(draft: ServerDraft): Result<Unit> =
        processServerDraft(
            draft = draft,
            save = false,
            performProbe = true,
            activateImmediately = true,
        ).map { Unit }

    override suspend fun testAndSaveServer(draft: ServerDraft): Result<ServerConfig> =
        testAndSaveServer(draft, activateImmediately = true)

    override suspend fun testAndSaveServer(
        draft: ServerDraft,
        activateImmediately: Boolean,
    ): Result<ServerConfig> = processServerDraft(
        draft = draft,
        save = true,
        performProbe = true,
        activateImmediately = activateImmediately,
    )

    override suspend fun saveServer(
        draft: ServerDraft,
        activateImmediately: Boolean,
    ): Result<ServerConfig> = processServerDraft(
        draft = draft,
        save = true,
        performProbe = false,
        activateImmediately = activateImmediately,
    )

    override suspend fun updateServerRouteSelection(
        serverId: ServerId,
        routeMode: EndpointRouteMode,
        preferredEndpointId: String?,
    ): Result<ServerConfig> = withContext(Dispatchers.IO) {
        try {
            lateinit var updatedConfig: ServerConfig
            val committed = dataStore.edit { prefs ->
                val current = decodeServers(prefs[SERVERS_KEY])
                val existing = requireNotNull(current.firstOrNull { it.id == serverId }) {
                    "Server not found: ${serverId.value}"
                }
                require(existing.isSubsonic) { "Only Subsonic servers support endpoint route selection" }
                val resolvedEndpoints = existing.resolvedEndpoints()
                val effectivePreferred = validateAndNormalizePreferredEndpointId(
                    routeMode = routeMode,
                    preferredEndpointId = preferredEndpointId,
                    endpoints = resolvedEndpoints,
                )
                updatedConfig = existing.copy(
                    routeMode = routeMode,
                    preferredEndpointId = effectivePreferred,
                )
                val updatedList = current.map { if (it.id == serverId) updatedConfig else it }
                prefs[SERVERS_KEY] = encodeServers(updatedList)
            }
            endpointResolver.invalidate(serverId)
            applyPersistedServers(committed[SERVERS_KEY])
            Result.success(updatedConfig)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    override suspend fun updateEndpointPin(
        serverId: ServerId,
        endpointId: String,
        pinnedCertSha256: String?,
    ): Result<ServerConfig> = withContext(Dispatchers.IO) {
        try {
            val cleanedEndpointId = endpointId.trim()
            require(cleanedEndpointId.isNotEmpty()) { "Endpoint ID must not be blank" }
            val formattedPin = pinnedCertSha256
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.let { CertificateFingerprint.formatColonHex(it) }

            lateinit var updatedConfig: ServerConfig
            val committed = dataStore.edit { prefs ->
                val current = decodeServers(prefs[SERVERS_KEY])
                val existing = requireNotNull(current.firstOrNull { it.id == serverId }) {
                    "Server not found: ${serverId.value}"
                }
                require(existing.isSubsonic) { "Only Subsonic servers support TLS certificate pinning" }
                val currentEndpoints = existing.resolvedEndpoints()
                val targetIndex = currentEndpoints.indexOfFirst { it.id == cleanedEndpointId }
                require(targetIndex >= 0) { "Endpoint not found: $cleanedEndpointId" }

                val target = currentEndpoints[targetIndex]
                if (formattedPin != null) {
                    require(target.url.startsWith("https://", ignoreCase = true)) {
                        "Certificate pinning requires an HTTPS endpoint URL"
                    }
                }
                val updatedEndpoint = if (formattedPin != null) {
                    target.copy(
                        tlsMode = EndpointTlsMode.PINNED_SHA256,
                        pinnedCertSha256 = formattedPin,
                    )
                } else {
                    target.copy(
                        tlsMode = EndpointTlsMode.SYSTEM_DEFAULT,
                        pinnedCertSha256 = null,
                    )
                }
                val updatedEndpoints = currentEndpoints.toMutableList().apply {
                    set(targetIndex, updatedEndpoint)
                }.toList()
                updatedConfig = existing.copy(
                    endpoints = updatedEndpoints,
                    pinnedCertSha256 = deriveLegacyTopLevelPin(updatedEndpoints),
                )
                TofuCertificateRegistry.validateCrossServerPinConflicts(
                    candidate = updatedConfig,
                    otherServers = current,
                )
                val updatedList = current.map { if (it.id == serverId) updatedConfig else it }
                prefs[SERVERS_KEY] = encodeServers(updatedList)
            }
            applyPersistedServers(committed[SERVERS_KEY])
            Result.success(updatedConfig)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    override suspend fun probeServerEndpoints(
        serverId: ServerId,
        targetEndpointId: String?,
    ): Map<String, EndpointHealthSnapshot> = withContext(Dispatchers.IO) {
        val prefs = dataStore.data.first()
        val server = decodeServers(prefs[SERVERS_KEY]).firstOrNull { it.id == serverId }
            ?: return@withContext emptyMap()
        if (!server.isSubsonic) return@withContext emptyMap()

        val allEndpoints = server.resolvedEndpoints()
        val targets = selectProbeTargets(allEndpoints, targetEndpointId)
        if (targets.isEmpty()) return@withContext emptyMap()

        val secret = prefs[credentialKey(serverId)]?.let { encrypted ->
            runCatching { credentialCipher.decrypt(encrypted) }.getOrNull()
        }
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
            endpointResolver.recordEndpointHealthBatch(serverId, failures)
            return@withContext failures
        }

        shareServerRouteBudgets(server)
        targets.forEach { endpoint ->
            endpointResolver.recordEndpointHealth(
                serverId = serverId,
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
                        endpointResolver.recordEndpointHealth(serverId, snapshot)
                        endpoint.id to snapshot
                    }
                }
            }.awaitAll()
        }
        LinkedHashMap<String, EndpointHealthSnapshot>(results.size).apply {
            results.forEach { (id, snapshot) -> put(id, snapshot) }
        }
    }

    override suspend fun probeDraftEndpoints(
        draft: ServerDraft,
        targetEndpointId: String?,
    ): Map<String, EndpointHealthSnapshot> = withContext(Dispatchers.IO) {
        val rawEndpoints = extractRawDraftEndpoints(draft)
        val targets = selectProbeTargets(rawEndpoints, targetEndpointId)
        if (targets.isEmpty()) return@withContext emptyMap()

        val networkLabel = endpointResolver.currentNetworkTypeLabel()
        val trimmedUsername = draft.username.trim()
        val prefs = if (draft.id != null) dataStore.data.first() else null
        val existingServer = draft.id?.let { id ->
            prefs?.let { decodeServers(it[SERVERS_KEY]).firstOrNull { cfg -> cfg.id == id } }
        }
        val resolvedSecret = draft.secret.takeIf { it.isNotBlank() }
            ?: if (existingServer != null && existingServer.authMode == draft.authMode) {
                prefs?.get(credentialKey(existingServer.id))?.let { encrypted ->
                    runCatching { credentialCipher.decrypt(encrypted) }.getOrNull()
                }
            } else {
                null
            }

        if (trimmedUsername.isBlank() || resolvedSecret.isNullOrBlank()) {
            val now = System.currentTimeMillis()
            return@withContext LinkedHashMap<String, EndpointHealthSnapshot>(targets.size).apply {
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
            runCatching { SubsonicUrlNormalizer.normalizeBaseUrl(ep.url, ep.allowInsecureHttp) }.getOrNull()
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
        LinkedHashMap<String, EndpointHealthSnapshot>(results.size).apply {
            results.forEach { (id, snapshot) -> put(id, snapshot) }
        }
    }

    private suspend fun processServerDraft(
        draft: ServerDraft,
        save: Boolean,
        performProbe: Boolean,
        activateImmediately: Boolean,
    ): Result<ServerConfig> = withContext(Dispatchers.IO) {
        try {
            val serverId = draft.id ?: ServerId(UUID.randomUUID().toString())
            val probeConfig = normalizeDraftToConfig(draft, serverId)

            val secretKey = credentialKey(serverId)
            val replacementSecret = draft.secret.takeIf { it.isNotBlank() }
            val snapshotPrefs = dataStore.data.first()
            val snapshotServers = decodeServers(snapshotPrefs[SERVERS_KEY])
            val existingEncrypted = if (draft.id != null) snapshotPrefs[secretKey] else null
            val existingSnapshot = if (draft.id != null) {
                val found = requireNotNull(snapshotServers.firstOrNull { it.id == serverId }) {
                    "Server to edit no longer exists"
                }
                require(found.isSubsonic) { "Only Subsonic servers can be edited as remote servers" }
                require(replacementSecret != null || found.authMode == draft.authMode) {
                    "Changing the authentication mode requires a new credential"
                }
                found
            } else {
                null
            }
            existingSnapshot?.let { requireSameRemoteIdentity(it, probeConfig) }
            val resolvedSecret = replacementSecret ?: existingEncrypted?.let(credentialCipher::decrypt)
            require(!resolvedSecret.isNullOrBlank()) { "Server password or API key must not be blank" }

            TofuCertificateRegistry.validateCrossServerPinConflicts(
                candidate = probeConfig,
                otherServers = snapshotServers,
            )

            shareServerRouteBudgets(probeConfig)
            val mergedCapabilities = if (performProbe) {
                val isolatedClient = httpExecutor.createIsolatedHandshakeClient(probeConfig.resolvedEndpoints())
                try {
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
                        routeServerId = if (save && draft.id == null) serverId else null,
                        clientOverride = isolatedClient,
                    )
                    SubsonicMappers.mergeCapabilitiesWithPing(probedExtensions, pingResult)
                } finally {
                    runCatching { isolatedClient.connectionPool.evictAll() }
                }
            } else {
                existingSnapshot?.capabilities ?: OpenSubsonicCapabilities()
            }

            if (!save) return@withContext Result.success(probeConfig.copy(capabilities = mergedCapabilities))

            val encryptedReplacement = replacementSecret?.let(credentialCipher::encrypt)
            lateinit var savedConfig: ServerConfig

            val committed = dataStore.edit { prefs ->
                val existingList = decodeServers(prefs[SERVERS_KEY])
                val existing = existingList.firstOrNull { it.id == serverId }
                if (draft.id != null) {
                    check(existing != null && existing.isSubsonic) { "Server to edit no longer exists" }
                    requireSameRemoteIdentity(requireNotNull(existing), probeConfig)
                    if (encryptedReplacement == null) {
                        check(prefs[secretKey] == existingEncrypted && existing.authMode == draft.authMode) {
                            "Saved credential changed during the connection test"
                        }
                    }
                }
                val shouldActivate = if (existing == null) {
                    activateImmediately || existingList.isEmpty()
                } else {
                    existing.isActive
                }
                savedConfig = probeConfig.copy(
                    isActive = shouldActivate,
                    musicFolderId = existing?.musicFolderId,
                    capabilities = if (performProbe) mergedCapabilities else (existing?.capabilities ?: mergedCapabilities),
                )
                TofuCertificateRegistry.validateCrossServerPinConflicts(
                    candidate = savedConfig,
                    otherServers = existingList,
                )
                val updatedList = if (existing == null) {
                    if (shouldActivate) {
                        existingList.map { it.copy(isActive = false) } + savedConfig
                    } else {
                        existingList + savedConfig
                    }
                } else {
                    existingList.map { if (it.id == serverId) savedConfig else it }
                }

                prefs[SERVERS_KEY] = encodeServers(updatedList)
                encryptedReplacement?.let { prefs[secretKey] = it }
            }

            if (draft.id != null) endpointResolver.invalidate(savedConfig.id)
            applyPersistedServers(committed[SERVERS_KEY])
            if (performProbe) {
                probedServerIds.add(savedConfig.id)
            }
            Result.success(savedConfig)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    private fun normalizeDraftToConfig(draft: ServerDraft, serverId: ServerId): ServerConfig {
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

    private fun extractRawDraftEndpoints(draft: ServerDraft): List<ServerEndpoint> {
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

    private fun selectProbeTargets(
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

    private fun validateAndNormalizePreferredEndpointId(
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

    private fun shareServerRouteBudgets(server: ServerConfig) {
        if (!server.isSubsonic) return
        val urls = server.resolvedEndpoints().map { it.url }
        sharedOkHttpClient?.shareSubsonicRouteBudget(urls)
    }

    override suspend fun saveLocalFolderServer(
        name: String,
        folderUri: String,
        existingId: ServerId?,
    ): Result<ServerConfig> = withContext(Dispatchers.IO) {
        try {
            val trimmedName = name.trim()
            val trimmedUri = folderUri.trim()
            require(trimmedName.isNotBlank()) { "Server name must not be blank" }
            require(trimmedUri.isNotBlank()) { "Folder URI must not be blank" }

            val serverId = existingId ?: ServerId("${ServerId.LOCAL_PREFIX}${UUID.randomUUID()}")
            val savedConfig = ServerConfig(
                id = serverId,
                name = trimmedName,
                primaryUrl = trimmedUri,
                username = LOCAL_FOLDER_DEFAULT_USERNAME,
                kind = ServerKind.LOCAL_FOLDER,
                isActive = true,
            )

            val committed = dataStore.edit { prefs ->
                val existingList = decodeServers(prefs[SERVERS_KEY])
                val updatedList = existingList
                    .filterNot { it.id == serverId }
                    .map { it.copy(isActive = false) } + savedConfig
                prefs[SERVERS_KEY] = encodeServers(updatedList)
            }
            applyPersistedServers(committed[SERVERS_KEY])

            Result.success(savedConfig)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    override suspend fun savePluginServer(
        serverId: ServerId,
        name: String,
        activateImmediately: Boolean,
    ): Result<ServerConfig> = withContext(Dispatchers.IO) {
        try {
            val trimmedName = name.trim()
            require(serverId.isPluginId) { "Plugin server ID must start with '${ServerId.PLUGIN_PREFIX}'" }
            require(trimmedName.isNotBlank()) { "Plugin name must not be blank" }

            lateinit var savedConfig: ServerConfig
            val committed = dataStore.edit { prefs ->
                val existingList = decodeServers(prefs[SERVERS_KEY])
                val existing = existingList.firstOrNull { it.id == serverId }
                val shouldActivate = when {
                    activateImmediately -> true
                    existing != null -> existing.isActive
                    else -> existingList.isEmpty()
                }
                savedConfig = ServerConfig(
                    id = serverId,
                    name = trimmedName,
                    primaryUrl = "",
                    username = "",
                    kind = ServerKind.PLUGIN,
                    isActive = shouldActivate,
                    backgroundCatalogSyncEnabled = false,
                )
                val updatedList = if (existing == null) {
                    if (shouldActivate) {
                        existingList.map { it.copy(isActive = false) } + savedConfig
                    } else {
                        existingList + savedConfig
                    }
                } else {
                    existingList.map { item ->
                        when {
                            item.id == serverId -> savedConfig
                            shouldActivate -> item.copy(isActive = false)
                            else -> item
                        }
                    }
                }
                prefs[SERVERS_KEY] = encodeServers(updatedList)
                prefs.remove(credentialKey(serverId))
            }
            applyPersistedServers(committed[SERVERS_KEY])
            Result.success(savedConfig)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    override suspend fun setActiveServer(serverId: ServerId) {
        val committed = dataStore.edit { prefs ->
            val current = decodeServers(prefs[SERVERS_KEY])
            if (current.none { it.id == serverId }) return@edit
            val updated = current.map { it.copy(isActive = it.id == serverId) }
            prefs[SERVERS_KEY] = encodeServers(updated)
        }
        applyPersistedServers(committed[SERVERS_KEY])
    }

    override suspend fun deleteServer(serverId: ServerId) {
        val committed = dataStore.edit { prefs ->
            val current = decodeServers(prefs[SERVERS_KEY])
            val remaining = current.filterNot { it.id == serverId }
            val normalized = if (remaining.isNotEmpty() && remaining.none { it.isActive }) {
                remaining.mapIndexed { idx, item -> item.copy(isActive = idx == 0) }
            } else {
                remaining
            }
            prefs[SERVERS_KEY] = encodeServers(normalized)
            prefs.remove(credentialKey(serverId))
        }
        applyPersistedServers(committed[SERVERS_KEY])
        probedServerIds.remove(serverId)
    }

    override suspend fun updateMusicFolder(serverId: ServerId, folderId: String?) {
        val cleanedFolderId = folderId?.trim()?.takeIf { it.isNotEmpty() }
        val committed = dataStore.edit { prefs ->
            val current = decodeServers(prefs[SERVERS_KEY])
            val updated = current.map { config ->
                if (config.id == serverId) {
                    config.copy(musicFolderId = cleanedFolderId)
                } else {
                    config
                }
            }
            prefs[SERVERS_KEY] = encodeServers(updated)
        }
        applyPersistedServers(committed[SERVERS_KEY])
    }

    override suspend fun updateBackgroundCatalogSyncEnabled(
        serverId: ServerId,
        enabled: Boolean,
    ) {
        val committed = dataStore.edit { prefs ->
            val current = decodeServers(prefs[SERVERS_KEY])
            if (current.none { it.id == serverId }) return@edit
            val updated = current.map { config ->
                if (config.id == serverId) {
                    config.copy(backgroundCatalogSyncEnabled = enabled)
                } else {
                    config
                }
            }
            prefs[SERVERS_KEY] = encodeServers(updated)
        }
        applyPersistedServers(committed[SERVERS_KEY])
    }

    override suspend fun updateCapabilities(
        serverId: ServerId,
        capabilities: OpenSubsonicCapabilities,
    ) {
        val committed = dataStore.edit { prefs ->
            val current = decodeServers(prefs[SERVERS_KEY])
            if (current.none { it.id == serverId }) return@edit
            val updated = current.map { config ->
                if (config.id == serverId) {
                    config.copy(capabilities = capabilities)
                } else {
                    config
                }
            }
            prefs[SERVERS_KEY] = encodeServers(updated)
        }
        applyPersistedServers(committed[SERVERS_KEY])
        probedServerIds.add(serverId)
    }

    override fun hasProbedCapabilitiesInSession(serverId: ServerId): Boolean =
        probedServerIds.contains(serverId)

    override suspend fun getDecryptedSecret(serverId: ServerId): String? {
        val encrypted = dataStore.data.first()[credentialKey(serverId)] ?: return null
        return runCatching { credentialCipher.decrypt(encrypted) }.getOrNull()
    }

    override suspend fun exportBackupServers(): List<ServerBackupEntry> = withContext(Dispatchers.IO) {
        val prefs = dataStore.data.first()
        val configs = decodeServers(prefs[SERVERS_KEY], strict = true)
        val activeId = (configs.firstOrNull { it.isActive } ?: configs.firstOrNull())?.id
        configs.map { config ->
            val credential = if (!config.isSubsonic) {
                null
            } else {
                val encrypted = checkNotNull(prefs[credentialKey(config.id)]) {
                    "A saved server is missing its credential"
                }
                credentialCipher.decrypt(encrypted).also {
                    check(it.isNotBlank()) { "A saved server has a blank credential" }
                }
            }
            ServerBackupEntry(config.copy(isActive = config.id == activeId), credential)
        }
    }

    override suspend fun restoreBackupServers(entries: List<ServerBackupEntry>): Unit = withContext(Dispatchers.IO) {
        if (entries.isEmpty()) return@withContext

        val normalizedEntries = normalizeAndValidateServerBackup(entries)
        val imported = normalizedEntries.associateBy { it.config.id }
        val activeId = normalizedEntries.single { it.config.isActive }.config.id
        val encryptedCredentials = imported.mapValues { (_, entry) ->
            entry.credential?.let(credentialCipher::encrypt)
        }

        var replacesExistingServer = false
        val committed = dataStore.edit { prefs ->
            val current = decodeServers(prefs[SERVERS_KEY], strict = true)
            validateImportedRemoteIdentities(current, normalizedEntries)
            replacesExistingServer = current.any { it.id in imported }
            val merged = normalizedEntries.map { it.config } + current.filterNot { it.id in imported }
            TofuCertificateRegistry.validateBatchPinConflicts(merged)
            prefs[SERVERS_KEY] = encodeServers(merged.map { it.copy(isActive = it.id == activeId) })
            encryptedCredentials.forEach { (id, encrypted) ->
                val key = credentialKey(id)
                if (encrypted == null) prefs.remove(key) else prefs[key] = encrypted
            }
        }

        imported.keys.forEach { id ->
            endpointResolver.invalidate(id)
            probedServerIds.remove(id)
        }
        applyPersistedServers(committed[SERVERS_KEY])
        if (replacesExistingServer) disconnectAllConnections()
    }

    private fun requireSameRemoteIdentity(existing: ServerConfig, candidate: ServerConfig) {
        if (existing.kind != candidate.kind) {
            throw ServerIdentityConflictException(existing.id, "source kind differs")
        }
        if (existing.isLocalFolder) {
            if (existing.primaryUrl != candidate.primaryUrl) {
                throw ServerIdentityConflictException(existing.id, "local library differs")
            }
            return
        }
        if (existing.isPlugin) {
            return
        }
        if (existing.username != candidate.username) {
            throw ServerIdentityConflictException(existing.id, "account differs")
        }

        fun key(endpoint: ServerEndpoint) =
            SubsonicUrlNormalizer.canonicalEndpointKey(endpoint.url, endpoint.allowInsecureHttp)

        val existingEndpoints = existing.resolvedEndpoints()
        val existingRoutes = existingEndpoints.map(::key).toSet()
        val existingEnabledRoutes = existingEndpoints.filter { it.enabled }.map(::key).toSet()
        val primary = SubsonicUrlNormalizer.canonicalEndpointKey(candidate.primaryUrl, candidate.allowInsecureHttp)
        if (primary !in existingRoutes) {
            throw ServerIdentityConflictException(existing.id, "primary route does not match an existing route")
        }

        val enabled = candidate.resolvedEndpoints().filter { it.enabled }
        val identityRoutes = when (candidate.routeMode) {
            EndpointRouteMode.AUTO -> enabled
            EndpointRouteMode.PREFER_PINNED, EndpointRouteMode.LOCK_PINNED -> {
                val targetId = candidate.preferredEndpointId ?: enabled.firstOrNull()?.id
                enabled.filter { it.id == targetId }
            }
        }
        if (identityRoutes.none { key(it) in existingEnabledRoutes }) {
            throw ServerIdentityConflictException(existing.id, "no previously enabled route confirms the new selection")
        }
    }

    private fun validateImportedRemoteIdentities(
        current: List<ServerConfig>,
        imported: List<ServerBackupEntry>,
    ) {
        imported.forEach { entry ->
            current.firstOrNull { it.id == entry.config.id }
                ?.let { existing -> requireSameRemoteIdentity(existing, entry.config) }
        }
    }

    private fun decodeServers(rawJson: String?, strict: Boolean = false): ImmutableList<ServerConfig> {
        if (rawJson.isNullOrBlank()) return persistentListOf()
        val envelope = if (strict) {
            json.decodeFromString<PersistedServersEnvelope>(rawJson)
        } else {
            runCatching { json.decodeFromString<PersistedServersEnvelope>(rawJson) }.getOrNull()
                ?: return persistentListOf()
        }
        return envelope.servers.mapNotNull { record ->
            if (strict) record.toDomain() else runCatching { record.toDomain() }.getOrNull()
        }.toImmutableList()
    }

    private fun encodeServers(configs: List<ServerConfig>): String =
        json.encodeToString(
            PersistedServersEnvelope(
                servers = configs.map { it.toPersistedRecord() },
            ),
        )

    private fun PersistedEndpointRecord.toDomain(): ServerEndpoint = ServerEndpoint(
        id = id,
        label = label,
        url = url,
        enabled = enabled,
        allowInsecureHttp = allowInsecureHttp,
        tlsMode = runCatching { EndpointTlsMode.valueOf(tlsMode) }.getOrDefault(EndpointTlsMode.SYSTEM_DEFAULT),
        pinnedCertSha256 = pinnedCertSha256,
        networkScope = runCatching { EndpointNetworkScope.valueOf(networkScope) }
            .getOrDefault(EndpointNetworkScope.ANY),
    )

    private fun ServerEndpoint.toPersistedRecord(): PersistedEndpointRecord = PersistedEndpointRecord(
        id = id,
        label = label,
        url = url,
        enabled = enabled,
        allowInsecureHttp = allowInsecureHttp,
        tlsMode = tlsMode.name,
        pinnedCertSha256 = pinnedCertSha256,
        networkScope = networkScope.name,
    )

    private fun PersistedServerRecord.toDomain(): ServerConfig {
        val domainEndpoints = endpoints?.map { it.toDomain() }.orEmpty()
        val domainPrimary = if (domainEndpoints.isNotEmpty()) domainEndpoints.first().url else primaryUrl
        val domainFallbacks = if (domainEndpoints.isNotEmpty()) {
            domainEndpoints.drop(1).map { it.url }.toImmutableList()
        } else {
            (fallbackUrls ?: listOfNotNull(fallbackUrl)).toImmutableList()
        }
        val domainFallback = if (domainEndpoints.isNotEmpty()) domainFallbacks.firstOrNull() else fallbackUrl
        return ServerConfig(
            id = ServerId(id),
            name = name,
            primaryUrl = domainPrimary,
            fallbackUrl = domainFallback,
            fallbackUrls = domainFallbacks,
            username = username,
            authMode = runCatching { AuthMode.valueOf(authMode) }.getOrDefault(AuthMode.SUBSONIC_TOKEN_SALT),
            isActive = isActive,
            allowInsecureHttp = allowInsecureHttp,
            pinnedCertSha256 = pinnedCertSha256,
            musicFolderId = musicFolderId,
            kind = runCatching { ServerKind.valueOf(kind) }.getOrDefault(ServerKind.SUBSONIC),
            endpoints = domainEndpoints,
            routeMode = runCatching { EndpointRouteMode.valueOf(routeMode) }.getOrDefault(EndpointRouteMode.AUTO),
            preferredEndpointId = preferredEndpointId,
            backgroundCatalogSyncEnabled = backgroundCatalogSyncEnabled,
            capabilities = OpenSubsonicCapabilities(
                isOpenSubsonic = capabilities.isOpenSubsonic,
                serverType = capabilities.serverType,
                serverVersion = capabilities.serverVersion,
                apiVersion = capabilities.apiVersion,
                formPostVersion = capabilities.formPostVersion,
                transcodeOffsetVersion = capabilities.transcodeOffsetVersion,
                songLyricsVersion = capabilities.songLyricsVersion,
                apiKeyAuthenticationVersion = capabilities.apiKeyAuthenticationVersion,
                supportedExtensions = capabilities.supportedExtensions
                    .mapValues { it.value.toImmutableList() }
                    .toImmutableMap(),
            ),
        )
    }

    private fun ServerConfig.toPersistedRecord(): PersistedServerRecord = PersistedServerRecord(
        id = id.value,
        name = name,
        primaryUrl = primaryUrl,
        fallbackUrl = fallbackUrl,
        fallbackUrls = fallbackUrls,
        username = username,
        authMode = authMode.name,
        isActive = isActive,
        allowInsecureHttp = allowInsecureHttp,
        pinnedCertSha256 = pinnedCertSha256,
        musicFolderId = musicFolderId,
        kind = kind.name,
        endpoints = endpoints.takeIf { it.isNotEmpty() }?.map { it.toPersistedRecord() },
        routeMode = routeMode.name,
        preferredEndpointId = preferredEndpointId,
        backgroundCatalogSyncEnabled = backgroundCatalogSyncEnabled,
        capabilities = PersistedCapabilitiesRecord(
            isOpenSubsonic = capabilities.isOpenSubsonic,
            serverType = capabilities.serverType,
            serverVersion = capabilities.serverVersion,
            apiVersion = capabilities.apiVersion,
            formPostVersion = capabilities.formPostVersion,
            transcodeOffsetVersion = capabilities.transcodeOffsetVersion,
            songLyricsVersion = capabilities.songLyricsVersion,
            apiKeyAuthenticationVersion = capabilities.apiKeyAuthenticationVersion,
            supportedExtensions = capabilities.supportedExtensions.mapValues { it.value.toList() },
        ),
    )

    private companion object {
        const val LOCAL_FOLDER_DEFAULT_USERNAME: String = "本地音乐"
        const val MAX_CONCURRENT_ENDPOINT_PROBES: Int = 2
        val SERVERS_KEY = stringPreferencesKey("servers_v1")
        fun credentialKey(serverId: ServerId) = stringPreferencesKey("cred_${serverId.value}")
    }
}
