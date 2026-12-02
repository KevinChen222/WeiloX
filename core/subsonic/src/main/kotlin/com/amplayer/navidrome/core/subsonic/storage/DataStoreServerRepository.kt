package com.amplayer.navidrome.core.subsonic.storage

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.OpenSubsonicCapabilities
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.subsonic.CredentialCipher
import com.amplayer.navidrome.core.subsonic.DuplicateServerUrlsException
import com.amplayer.navidrome.core.subsonic.ServerBackupEntry
import com.amplayer.navidrome.core.subsonic.ServerDraft
import com.amplayer.navidrome.core.subsonic.ServerRepository
import com.amplayer.navidrome.core.subsonic.SubsonicUrlNormalizer
import com.amplayer.navidrome.core.subsonic.normalizeAndValidateServerBackup
import com.amplayer.navidrome.core.subsonic.dto.SubsonicMappers
import com.amplayer.navidrome.core.subsonic.network.ServerEndpointResolver
import com.amplayer.navidrome.core.subsonic.network.shareSubsonicRouteBudget
import com.amplayer.navidrome.core.subsonic.network.SubsonicHttpExecutor
import com.amplayer.navidrome.core.subsonic.network.cancelQueuedSubsonicCalls
import com.amplayer.navidrome.core.subsonic.tls.CertificateFingerprint
import com.amplayer.navidrome.core.subsonic.tls.TofuCertificateRegistry
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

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
private data class PersistedServerRecord(
    val id: String,
    val name: String,
    val primaryUrl: String,
    val fallbackUrl: String? = null,
    val username: String,
    val authMode: String = AuthMode.SUBSONIC_TOKEN_SALT.name,
    val isActive: Boolean = false,
    val allowInsecureHttp: Boolean = false,
    val pinnedCertSha256: String? = null,
    val musicFolderId: String? = null,
    val capabilities: PersistedCapabilitiesRecord = PersistedCapabilitiesRecord(),
    val kind: String = ServerKind.SUBSONIC.name,
    val fallbackUrls: List<String>? = null,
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
) : ServerRepository {

    private val probedServerIds = ConcurrentHashMap.newKeySet<ServerId>()

    override fun disconnectAllConnections() {
        val clients = listOfNotNull(sharedOkHttpClient, streamingOkHttpClient)
        if (clients.isEmpty()) return
        val executor = sharedOkHttpClient?.dispatcher?.executorService
            ?: streamingOkHttpClient?.dispatcher?.executorService
            ?: return
        runCatching {
            executor.execute {
                for (client in clients) {
                    runCatching { client.cancelQueuedSubsonicCalls() }
                }
                for (client in clients) {
                    runCatching { client.dispatcher.cancelAll() }
                    runCatching { client.connectionPool.evictAll() }
                }
            }
        }
    }

    override val servers: Flow<ImmutableList<ServerConfig>> = dataStore.data.map { prefs ->
        val configs = decodeServers(prefs[SERVERS_KEY])
        val remote = configs.filterNot { it.isLocalFolder }
        remote.forEach { sharedOkHttpClient?.shareSubsonicRouteBudget(it.primaryUrl, it.fallbackUrls) }
        certificateRegistry.syncServers(remote)
        configs
    }

    override val activeServer: Flow<ServerConfig?> = servers.map { list ->
        list.firstOrNull { it.isActive } ?: list.firstOrNull()
    }.distinctUntilChanged()

    override suspend fun testServerConnection(draft: ServerDraft): Result<Unit> =
        testServerDraft(draft, save = false).map { Unit }

    override suspend fun testAndSaveServer(draft: ServerDraft): Result<ServerConfig> =
        testServerDraft(draft, save = true)

    private suspend fun testServerDraft(draft: ServerDraft, save: Boolean): Result<ServerConfig> = withContext(Dispatchers.IO) {
        try {
            val trimmedName = draft.name.trim()
            val trimmedUsername = draft.username.trim()
            require(trimmedName.isNotBlank()) { "Server name must not be blank" }
            require(trimmedUsername.isNotBlank()) { "Username must not be blank" }

            val normalizedPrimary = SubsonicUrlNormalizer.normalizeBaseUrl(draft.primaryUrl, draft.allowInsecureHttp)
            val normalizedFallbacks = draft.fallbackUrls.map {
                SubsonicUrlNormalizer.normalizeBaseUrl(it, draft.allowInsecureHttp)
            }.toImmutableList()
            val urlsToPin = listOf(normalizedPrimary) + normalizedFallbacks
            val canonicalKeys = urlsToPin.map { url ->
                SubsonicUrlNormalizer.canonicalEndpointKey(url, draft.allowInsecureHttp)
            }
            if (canonicalKeys.distinct().size != canonicalKeys.size) {
                throw DuplicateServerUrlsException()
            }

            val serverId = draft.id ?: ServerId(UUID.randomUUID().toString())
            val secretKey = credentialKey(serverId)
            val replacementSecret = draft.secret.takeIf { it.isNotBlank() }
            val editSnapshot = if (draft.id != null) dataStore.data.first() else null
            val existingEncrypted = editSnapshot?.get(secretKey)
            editSnapshot?.let { prefs ->
                val existing = requireNotNull(decodeServers(prefs[SERVERS_KEY]).firstOrNull { it.id == serverId }) {
                    "Server to edit no longer exists"
                }
                require(!existing.isLocalFolder) { "Local folders cannot be edited as remote servers" }
                require(replacementSecret != null || existing.authMode == draft.authMode) {
                    "Changing the authentication mode requires a new credential"
                }
            }
            val resolvedSecret = replacementSecret ?: existingEncrypted?.let(credentialCipher::decrypt)
            require(!resolvedSecret.isNullOrBlank()) { "Server password or API key must not be blank" }

            val formattedPin = draft.pinnedCertSha256
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.let { CertificateFingerprint.formatColonHex(it) }

            val probeConfig = ServerConfig(
                id = serverId,
                name = trimmedName,
                primaryUrl = normalizedPrimary,
                fallbackUrl = normalizedFallbacks.firstOrNull(),
                fallbackUrls = normalizedFallbacks,
                username = trimmedUsername,
                authMode = draft.authMode,
                allowInsecureHttp = draft.allowInsecureHttp,
                pinnedCertSha256 = formattedPin,
            )
            val mergedCapabilities = certificateRegistry.withTemporaryPin(
                urls = urlsToPin,
                pinnedCertSha256 = formattedPin,
            ) {
                val probedExtensions = httpExecutor.probeOpenSubsonicExtensions(
                    baseUrl = normalizedPrimary,
                    fallbackUrls = normalizedFallbacks,
                    allowInsecureHttp = draft.allowInsecureHttp,
                    gracefulOnLegacyServer = true,
                    useTemporaryPin = false,
                )
                val pingResult = httpExecutor.ping(
                    server = probeConfig.copy(capabilities = probedExtensions),
                    secret = resolvedSecret,
                    syncServerPin = false,
                    routeServerId = if (save && draft.id == null) serverId else null,
                )
                SubsonicMappers.mergeCapabilitiesWithPing(probedExtensions, pingResult)
            }

            if (!save) return@withContext Result.success(probeConfig.copy(capabilities = mergedCapabilities))

            val encryptedReplacement = replacementSecret?.let(credentialCipher::encrypt)
            lateinit var savedConfig: ServerConfig

            dataStore.edit { prefs ->
                val existingList = decodeServers(prefs[SERVERS_KEY])
                val existing = existingList.firstOrNull { it.id == serverId }
                if (draft.id != null) {
                    check(existing != null && !existing.isLocalFolder) { "Server to edit no longer exists" }
                    if (encryptedReplacement == null) {
                        check(prefs[secretKey] == existingEncrypted && existing.authMode == draft.authMode) {
                            "Saved credential changed during the connection test"
                        }
                    }
                }
                savedConfig = probeConfig.copy(
                    isActive = existing?.isActive ?: true,
                    musicFolderId = existing?.musicFolderId,
                    capabilities = mergedCapabilities,
                )
                val updatedList = if (existing == null) {
                    existingList.map { it.copy(isActive = false) } + savedConfig
                } else {
                    existingList.map { if (it.id == serverId) savedConfig else it }
                }

                prefs[SERVERS_KEY] = encodeServers(updatedList)
                encryptedReplacement?.let { prefs[secretKey] = it }
            }

            if (draft.id != null) endpointResolver.invalidate(savedConfig.id)
            certificateRegistry.updateServer(savedConfig)
            probedServerIds.add(savedConfig.id)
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

            dataStore.edit { prefs ->
                val existingList = decodeServers(prefs[SERVERS_KEY])
                val updatedList = existingList
                    .filterNot { it.id == serverId }
                    .map { it.copy(isActive = false) } + savedConfig
                prefs[SERVERS_KEY] = encodeServers(updatedList)
            }

            Result.success(savedConfig)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    override suspend fun setActiveServer(serverId: ServerId) {
        dataStore.edit { prefs ->
            val current = decodeServers(prefs[SERVERS_KEY])
            if (current.none { it.id == serverId }) return@edit
            val updated = current.map { it.copy(isActive = it.id == serverId) }
            prefs[SERVERS_KEY] = encodeServers(updated)
        }
    }

    override suspend fun deleteServer(serverId: ServerId) {
        dataStore.edit { prefs ->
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
        certificateRegistry.removeServer(serverId)
        endpointResolver.invalidate(serverId)
        probedServerIds.remove(serverId)
    }

    override suspend fun updateMusicFolder(serverId: ServerId, folderId: String?) {
        val cleanedFolderId = folderId?.trim()?.takeIf { it.isNotEmpty() }
        dataStore.edit { prefs ->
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
    }

    override suspend fun updateCapabilities(
        serverId: ServerId,
        capabilities: OpenSubsonicCapabilities,
    ) {
        dataStore.edit { prefs ->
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
            val credential = if (config.isLocalFolder) {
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
        dataStore.edit { prefs ->
            val current = decodeServers(prefs[SERVERS_KEY], strict = true)
            replacesExistingServer = current.any { it.id in imported }
            val merged = normalizedEntries.map { it.config } + current.filterNot { it.id in imported }
            prefs[SERVERS_KEY] = encodeServers(merged.map { it.copy(isActive = it.id == activeId) })
            encryptedCredentials.forEach { (id, encrypted) ->
                val key = credentialKey(id)
                if (encrypted == null) prefs.remove(key) else prefs[key] = encrypted
            }
        }

        imported.forEach { (id, entry) ->
            endpointResolver.invalidate(id)
            probedServerIds.remove(id)
            if (entry.config.isLocalFolder) certificateRegistry.removeServer(id)
            else certificateRegistry.updateServer(entry.config)
        }
        if (replacesExistingServer) disconnectAllConnections()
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

    private fun PersistedServerRecord.toDomain(): ServerConfig = ServerConfig(
        id = ServerId(id),
        name = name,
        primaryUrl = primaryUrl,
        fallbackUrl = fallbackUrl,
        fallbackUrls = (fallbackUrls ?: listOfNotNull(fallbackUrl)).toImmutableList(),
        username = username,
        authMode = runCatching { AuthMode.valueOf(authMode) }.getOrDefault(AuthMode.SUBSONIC_TOKEN_SALT),
        isActive = isActive,
        allowInsecureHttp = allowInsecureHttp,
        pinnedCertSha256 = pinnedCertSha256,
        musicFolderId = musicFolderId,
        kind = runCatching { ServerKind.valueOf(kind) }.getOrDefault(ServerKind.SUBSONIC),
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
        val SERVERS_KEY = stringPreferencesKey("servers_v1")
        fun credentialKey(serverId: ServerId) = stringPreferencesKey("cred_${serverId.value}")
    }
}
