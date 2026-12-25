package com.amplayer.navidrome.core.network.storage

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.EndpointTlsMode
import com.amplayer.navidrome.core.model.OpenSubsonicCapabilities
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.network.CredentialCipher
import com.amplayer.navidrome.core.network.ServerDraft
import com.amplayer.navidrome.core.network.ServerProbeDelegate
import com.amplayer.navidrome.core.network.deriveLegacyTopLevelPin
import com.amplayer.navidrome.core.network.shareSubsonicRouteBudget
import com.amplayer.navidrome.core.network.tls.CertificateFingerprint
import com.amplayer.navidrome.core.network.tls.TofuCertificateRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.util.UUID

/**
 * Remote server draft validation, handshake probing, route selection, and TLS pin mutations
 * extracted from [DataStoreServerRepository].
 */
internal class DataStoreServerRemoteOps(
    private val dataStore: DataStore<Preferences>,
    private val credentialCipher: CredentialCipher,
    private val jsonCodec: ServerStorageJsonCodec,
    private val probeDelegate: ServerProbeDelegate,
    private val sharedOkHttpClient: OkHttpClient?,
    private val applyPersistedServers: (String?) -> Unit,
    private val markProbedInSession: (ServerId) -> Unit,
) {
    suspend fun updateServerRouteSelection(
        serverId: ServerId,
        routeMode: EndpointRouteMode,
        preferredEndpointId: String?,
    ): Result<ServerConfig> = withContext(Dispatchers.IO) {
        try {
            lateinit var updatedConfig: ServerConfig
            val committed = dataStore.edit { prefs ->
                val current = jsonCodec.decodeServers(prefs[DataStoreServerRepository.SERVERS_KEY])
                val existing = requireNotNull(current.firstOrNull { it.id == serverId }) {
                    "Server not found: ${serverId.value}"
                }
                require(existing.isSubsonic) { "Only Subsonic servers support endpoint route selection" }
                val resolvedEndpoints = existing.resolvedEndpoints()
                val effectivePreferred = ServerDraftNormalizer.validateAndNormalizePreferredEndpointId(
                    routeMode = routeMode,
                    preferredEndpointId = preferredEndpointId,
                    endpoints = resolvedEndpoints,
                )
                updatedConfig = existing.copy(
                    routeMode = routeMode,
                    preferredEndpointId = effectivePreferred,
                )
                val updatedList = current.map { if (it.id == serverId) updatedConfig else it }
                prefs[DataStoreServerRepository.SERVERS_KEY] = jsonCodec.encodeServers(updatedList)
            }
            probeDelegate.invalidate(serverId)
            applyPersistedServers(committed[DataStoreServerRepository.SERVERS_KEY])
            Result.success(updatedConfig)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    suspend fun updateEndpointPin(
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
                val current = jsonCodec.decodeServers(prefs[DataStoreServerRepository.SERVERS_KEY])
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
                prefs[DataStoreServerRepository.SERVERS_KEY] = jsonCodec.encodeServers(updatedList)
            }
            applyPersistedServers(committed[DataStoreServerRepository.SERVERS_KEY])
            Result.success(updatedConfig)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    suspend fun processServerDraft(
        draft: ServerDraft,
        save: Boolean,
        performProbe: Boolean,
        activateImmediately: Boolean,
    ): Result<ServerConfig> = withContext(Dispatchers.IO) {
        try {
            val serverId = draft.id ?: ServerId(UUID.randomUUID().toString())
            val probeConfig = ServerDraftNormalizer.normalizeDraftToConfig(draft, serverId)

            val secretKey = DataStoreServerRepository.credentialKey(serverId)
            val replacementSecret = draft.secret.takeIf { it.isNotBlank() }
            val snapshotPrefs = dataStore.data.first()
            val snapshotServers = jsonCodec.decodeServers(snapshotPrefs[DataStoreServerRepository.SERVERS_KEY])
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

            shareServerRouteBudgets(probeConfig)
            val mergedCapabilities = if (performProbe) {
                probeDelegate.probeHandshakeCapabilities(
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
                val existingList = jsonCodec.decodeServers(prefs[DataStoreServerRepository.SERVERS_KEY])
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

                prefs[DataStoreServerRepository.SERVERS_KEY] = jsonCodec.encodeServers(updatedList)
                encryptedReplacement?.let { prefs[secretKey] = it }
            }

            if (draft.id != null) probeDelegate.invalidate(savedConfig.id)
            applyPersistedServers(committed[DataStoreServerRepository.SERVERS_KEY])
            if (performProbe) {
                markProbedInSession(savedConfig.id)
            }
            Result.success(savedConfig)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    fun shareServerRouteBudgets(server: ServerConfig) {
        if (!server.isSubsonic) return
        val urls = server.resolvedEndpoints().map { it.url }
        sharedOkHttpClient?.shareSubsonicRouteBudget(urls)
    }
}
