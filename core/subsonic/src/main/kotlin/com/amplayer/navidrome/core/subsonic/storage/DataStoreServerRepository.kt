package com.amplayer.navidrome.core.subsonic.storage

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.EndpointHealthSnapshot
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.EndpointTlsMode
import com.amplayer.navidrome.core.model.OpenSubsonicCapabilities
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.model.ServerRouteRuntimeState
import com.amplayer.navidrome.core.subsonic.CredentialCipher
import com.amplayer.navidrome.core.subsonic.ServerBackupEntry
import com.amplayer.navidrome.core.subsonic.ServerDraft
import com.amplayer.navidrome.core.subsonic.ServerRepository
import com.amplayer.navidrome.core.subsonic.deriveLegacyTopLevelPin
import com.amplayer.navidrome.core.subsonic.network.ServerEndpointResolver
import com.amplayer.navidrome.core.subsonic.network.SubsonicHttpExecutor
import com.amplayer.navidrome.core.subsonic.network.cancelQueuedSubsonicCalls
import com.amplayer.navidrome.core.subsonic.normalizeAndValidateServerBackup
import com.amplayer.navidrome.core.subsonic.tls.CertificateFingerprint
import com.amplayer.navidrome.core.subsonic.tls.TofuCertificateRegistry
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

internal class DataStoreServerRepository(
    private val dataStore: DataStore<Preferences>,
    private val credentialCipher: CredentialCipher,
    json: Json,
    private val certificateRegistry: TofuCertificateRegistry,
    private val endpointResolver: ServerEndpointResolver,
    httpExecutor: SubsonicHttpExecutor,
    private val sharedOkHttpClient: okhttp3.OkHttpClient? = null,
    private val streamingOkHttpClient: okhttp3.OkHttpClient? = null,
    private val pluginOkHttpClient: okhttp3.OkHttpClient? = null,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) : ServerRepository, java.io.Closeable {

    private val jsonCodec = ServerStorageJsonCodec(json)
    private val probeHelper = ServerEndpointProbeHelper(
        endpointResolver = endpointResolver,
        httpExecutor = httpExecutor,
        sharedOkHttpClient = sharedOkHttpClient,
    )
    private val probedServerIds = ConcurrentHashMap.newKeySet<ServerId>()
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
            if (!initialSyncDone.isCompleted) initialSyncDone.complete(Unit)
        }
    }

    override fun close() {
        syncJob.cancel()
    }

    override val routeRuntimeStates: StateFlow<Map<ServerId, ServerRouteRuntimeState>>
        get() = endpointResolver.routeRuntimeStates

    override fun disconnectAllConnections() {
        val subsonicClients = listOfNotNull(sharedOkHttpClient, streamingOkHttpClient)
        if (subsonicClients.isEmpty()) return
        val executor = sharedOkHttpClient?.dispatcher?.executorService
            ?: streamingOkHttpClient?.dispatcher?.executorService
            ?: return
        runCatching {
            executor.execute {
                for (client in subsonicClients) {
                    runCatching { client.cancelQueuedSubsonicCalls() }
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
                jsonCodec.decodeServers(rawJson)
            }
        }

    private fun applyPersistedServers(rawJson: String?) {
        synchronized(syncLock) {
            if (hasSyncedSnapshot && rawJson == lastSyncedRawJson) return
            val configs = jsonCodec.decodeServers(rawJson)
            val remote = configs.filter { it.isSubsonic }
            remote.forEach(probeHelper::shareServerRouteBudgets)
            certificateRegistry.syncServers(remote)
            endpointResolver.syncServers(remote)
            _registrySyncCount.incrementAndGet()
            lastSyncedRawJson = rawJson
            lastSyncedConfigs = configs
            hasSyncedSnapshot = true
            if (!initialSyncDone.isCompleted) initialSyncDone.complete(Unit)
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
                val current = jsonCodec.decodeServers(prefs[SERVERS_KEY])
                val existing = requireNotNull(current.firstOrNull { it.id == serverId }) {
                    "Server not found: ${serverId.value}"
                }
                require(existing.isSubsonic) { "Only Subsonic servers support endpoint route selection" }
                val resolvedEndpoints = existing.resolvedEndpoints()
                val effectivePreferred = probeHelper.validateAndNormalizePreferredEndpointId(
                    routeMode = routeMode,
                    preferredEndpointId = preferredEndpointId,
                    endpoints = resolvedEndpoints,
                )
                updatedConfig = existing.copy(
                    routeMode = routeMode,
                    preferredEndpointId = effectivePreferred,
                )
                val updatedList = current.map { if (it.id == serverId) updatedConfig else it }
                prefs[SERVERS_KEY] = jsonCodec.encodeServers(updatedList)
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
                val current = jsonCodec.decodeServers(prefs[SERVERS_KEY])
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
                prefs[SERVERS_KEY] = jsonCodec.encodeServers(updatedList)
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
        val server = jsonCodec.decodeServers(prefs[SERVERS_KEY]).firstOrNull { it.id == serverId }
            ?: return@withContext emptyMap()
        if (!server.isSubsonic) return@withContext emptyMap()

        val allEndpoints = server.resolvedEndpoints()
        val targets = probeHelper.selectProbeTargets(allEndpoints, targetEndpointId)
        if (targets.isEmpty()) return@withContext emptyMap()

        val secret = prefs[credentialKey(serverId)]?.let { encrypted ->
            runSuspendCatching { credentialCipher.decrypt(encrypted) }.getOrNull()
        }
        probeHelper.probeServerEndpoints(
            server = server,
            allEndpoints = allEndpoints,
            targets = targets,
            secret = secret,
        )
    }

    override suspend fun probeDraftEndpoints(
        draft: ServerDraft,
        targetEndpointId: String?,
    ): Map<String, EndpointHealthSnapshot> = withContext(Dispatchers.IO) {
        val rawEndpoints = probeHelper.extractRawDraftEndpoints(draft)
        val targets = probeHelper.selectProbeTargets(rawEndpoints, targetEndpointId)
        if (targets.isEmpty()) return@withContext emptyMap()

        val prefs = if (draft.id != null) dataStore.data.first() else null
        val existingServer = draft.id?.let { id ->
            prefs?.let { jsonCodec.decodeServers(it[SERVERS_KEY]).firstOrNull { cfg -> cfg.id == id } }
        }
        val resolvedSecret = draft.secret.takeIf { it.isNotBlank() }
            ?: if (existingServer != null && existingServer.authMode == draft.authMode) {
                prefs?.get(credentialKey(existingServer.id))?.let { encrypted ->
                    runSuspendCatching { credentialCipher.decrypt(encrypted) }.getOrNull()
                }
            } else {
                null
            }

        probeHelper.probeDraftEndpoints(
            draft = draft,
            rawEndpoints = rawEndpoints,
            targets = targets,
            existingServer = existingServer,
            resolvedSecret = resolvedSecret,
        )
    }

    private suspend fun processServerDraft(
        draft: ServerDraft,
        save: Boolean,
        performProbe: Boolean,
        activateImmediately: Boolean,
    ): Result<ServerConfig> = withContext(Dispatchers.IO) {
        try {
            val serverId = draft.id ?: ServerId(UUID.randomUUID().toString())
            val probeConfig = probeHelper.normalizeDraftToConfig(draft, serverId)

            val secretKey = credentialKey(serverId)
            val replacementSecret = draft.secret.takeIf { it.isNotBlank() }
            val snapshotPrefs = dataStore.data.first()
            val snapshotServers = jsonCodec.decodeServers(snapshotPrefs[SERVERS_KEY])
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
            existingSnapshot?.let { jsonCodec.requireSameRemoteIdentity(it, probeConfig) }
            val resolvedSecret = replacementSecret ?: existingEncrypted?.let(credentialCipher::decrypt)
            require(!resolvedSecret.isNullOrBlank()) { "Server password or API key must not be blank" }

            TofuCertificateRegistry.validateCrossServerPinConflicts(
                candidate = probeConfig,
                otherServers = snapshotServers,
            )

            probeHelper.shareServerRouteBudgets(probeConfig)
            val mergedCapabilities = if (performProbe) {
                probeHelper.probeHandshakeCapabilities(
                    probeConfig = probeConfig,
                    resolvedSecret = resolvedSecret,
                    routeServerId = if (save && draft.id == null) serverId else null,
                )
            } else {
                existingSnapshot?.capabilities ?: OpenSubsonicCapabilities()
            }

            if (!save) return@withContext Result.success(probeConfig.copy(capabilities = mergedCapabilities))

            val encryptedReplacement = replacementSecret?.let(credentialCipher::encrypt)
            lateinit var savedConfig: ServerConfig

            val committed = dataStore.edit { prefs ->
                val existingList = jsonCodec.decodeServers(prefs[SERVERS_KEY])
                val existing = existingList.firstOrNull { it.id == serverId }
                if (draft.id != null) {
                    check(existing != null && existing.isSubsonic) { "Server to edit no longer exists" }
                    jsonCodec.requireSameRemoteIdentity(requireNotNull(existing), probeConfig)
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

                prefs[SERVERS_KEY] = jsonCodec.encodeServers(updatedList)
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
                val existingList = jsonCodec.decodeServers(prefs[SERVERS_KEY])
                val updatedList = existingList
                    .filterNot { it.id == serverId }
                    .map { it.copy(isActive = false) } + savedConfig
                prefs[SERVERS_KEY] = jsonCodec.encodeServers(updatedList)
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
                val existingList = jsonCodec.decodeServers(prefs[SERVERS_KEY])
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
                prefs[SERVERS_KEY] = jsonCodec.encodeServers(updatedList)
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
        updatePersistedServers { current ->
            if (current.none { it.id == serverId }) {
                null
            } else {
                current.map { it.copy(isActive = it.id == serverId) }
            }
        }
    }

    override suspend fun deleteServer(serverId: ServerId) {
        val committed = dataStore.edit { prefs ->
            val current = jsonCodec.decodeServers(prefs[SERVERS_KEY])
            val remaining = current.filterNot { it.id == serverId }
            val normalized = if (remaining.isNotEmpty() && remaining.none { it.isActive }) {
                remaining.mapIndexed { idx, item -> item.copy(isActive = idx == 0) }
            } else {
                remaining
            }
            prefs[SERVERS_KEY] = jsonCodec.encodeServers(normalized)
            prefs.remove(credentialKey(serverId))
        }
        applyPersistedServers(committed[SERVERS_KEY])
        probedServerIds.remove(serverId)
    }

    override suspend fun updateMusicFolder(serverId: ServerId, folderId: String?) {
        val cleanedFolderId = folderId?.trim()?.takeIf { it.isNotEmpty() }
        updatePersistedServers { current ->
            current.map { config ->
                if (config.id == serverId) config.copy(musicFolderId = cleanedFolderId) else config
            }
        }
    }

    override suspend fun updateBackgroundCatalogSyncEnabled(
        serverId: ServerId,
        enabled: Boolean,
    ) {
        updatePersistedServers { current ->
            if (current.none { it.id == serverId }) {
                null
            } else {
                current.map { config ->
                    if (config.id == serverId) config.copy(backgroundCatalogSyncEnabled = enabled) else config
                }
            }
        }
    }

    override suspend fun updateCapabilities(
        serverId: ServerId,
        capabilities: OpenSubsonicCapabilities,
    ) {
        updatePersistedServers { current ->
            if (current.none { it.id == serverId }) {
                null
            } else {
                current.map { config ->
                    if (config.id == serverId) config.copy(capabilities = capabilities) else config
                }
            }
        }
        probedServerIds.add(serverId)
    }

    private suspend fun updatePersistedServers(
        transform: (ImmutableList<ServerConfig>) -> List<ServerConfig>?,
    ) {
        val committed = dataStore.edit { prefs ->
            val current = jsonCodec.decodeServers(prefs[SERVERS_KEY])
            val updated = transform(current) ?: return@edit
            prefs[SERVERS_KEY] = jsonCodec.encodeServers(updated)
        }
        applyPersistedServers(committed[SERVERS_KEY])
    }

    override fun hasProbedCapabilitiesInSession(serverId: ServerId): Boolean =
        probedServerIds.contains(serverId)

    override suspend fun getDecryptedSecret(serverId: ServerId): String? {
        val encrypted = dataStore.data.first()[credentialKey(serverId)] ?: return null
        return runSuspendCatching { credentialCipher.decrypt(encrypted) }.getOrNull()
    }

    override suspend fun exportBackupServers(): List<ServerBackupEntry> = withContext(Dispatchers.IO) {
        val prefs = dataStore.data.first()
        val configs = jsonCodec.decodeServers(prefs[SERVERS_KEY], strict = true)
        jsonCodec.buildBackupEntries(
            configs = configs,
            credentialCipher = credentialCipher,
            encryptedCredentialFor = { id -> prefs[credentialKey(id)] },
        )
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
            val current = jsonCodec.decodeServers(prefs[SERVERS_KEY], strict = true)
            jsonCodec.validateImportedRemoteIdentities(current, normalizedEntries)
            replacesExistingServer = current.any { it.id in imported }
            val merged = normalizedEntries.map { it.config } + current.filterNot { it.id in imported }
            TofuCertificateRegistry.validateBatchPinConflicts(merged)
            prefs[SERVERS_KEY] = jsonCodec.encodeServers(merged.map { it.copy(isActive = it.id == activeId) })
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

    private companion object {
        const val LOCAL_FOLDER_DEFAULT_USERNAME: String = "本地音乐"
        val SERVERS_KEY = stringPreferencesKey("servers_v1")
        fun credentialKey(serverId: ServerId) = stringPreferencesKey("cred_${serverId.value}")
    }
}
