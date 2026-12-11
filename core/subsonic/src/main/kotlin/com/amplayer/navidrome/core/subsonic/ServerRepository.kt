package com.amplayer.navidrome.core.subsonic

import com.amplayer.navidrome.core.model.EndpointHealthSnapshot
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.OpenSubsonicCapabilities
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerRouteRuntimeState
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A portable server config and its password or API key in memory during a backup transfer. */
data class ServerBackupEntry(val config: ServerConfig, val credential: String?) {
    override fun toString(): String = "ServerBackupEntry(id=${config.id}, credential=<redacted>)"
}

private val EMPTY_ROUTE_RUNTIME_STATES: StateFlow<Map<ServerId, ServerRouteRuntimeState>> =
    MutableStateFlow<Map<ServerId, ServerRouteRuntimeState>>(emptyMap()).asStateFlow()

/**
 * Multi-server account store backed by DataStore Preferences and Keystore AES-256-GCM encrypted
 * credentials. Plaintext secrets are never persisted by the repository or logged.
 */
interface ServerRepository {
    val servers: Flow<ImmutableList<ServerConfig>>
    val activeServer: Flow<ServerConfig?>

    /** Live per-server routing and endpoint health snapshots. */
    val routeRuntimeStates: StateFlow<Map<ServerId, ServerRouteRuntimeState>>
        get() = EMPTY_ROUTE_RUNTIME_STATES

    /** Runs the same validation and connection checks as save without writing the profile or credential. */
    suspend fun testServerConnection(draft: ServerDraft): Result<Unit> =
        Result.failure(UnsupportedOperationException("Server connection testing is unavailable"))

    /**
     * Probes `getOpenSubsonicExtensions` + authenticated `ping`, then persists the normalized
     * server config and encrypted credential. New servers become active. An edit ([ServerDraft.id]
     * provided) preserves the active selection and reuses the saved credential if [ServerDraft.secret]
     * is blank and the authentication mode is unchanged.
     */
    suspend fun testAndSaveServer(draft: ServerDraft): Result<ServerConfig> =
        testAndSaveServer(draft, activateImmediately = true)

    /**
     * Variant of [testAndSaveServer] allowing newly added servers (when other servers already exist)
     * to be saved without immediately switching the active server ([activateImmediately] = `false`).
     */
    suspend fun testAndSaveServer(
        draft: ServerDraft,
        activateImmediately: Boolean,
    ): Result<ServerConfig> = testAndSaveServer(draft)

    /**
     * Validates and persists a server draft without performing a live connection handshake.
     * For new servers when another server already exists, [activateImmediately] controls whether
     * the new server becomes active immediately.
     */
    suspend fun saveServer(
        draft: ServerDraft,
        activateImmediately: Boolean = true,
    ): Result<ServerConfig> =
        Result.failure(UnsupportedOperationException("Saving server without probing is unavailable"))

    /**
     * Updates only a remote server's [routeMode] and [preferredEndpointId] in storage without
     * altering credentials, active server selection, or triggering cross-server session resets.
     */
    suspend fun updateServerRouteSelection(
        serverId: ServerId,
        routeMode: EndpointRouteMode,
        preferredEndpointId: String?,
    ): Result<ServerConfig> =
        Result.failure(UnsupportedOperationException("Updating server route selection is unavailable"))

    /**
     * Probes enabled endpoints (or a single [targetEndpointId]) of an existing server using
     * single-endpoint locked requests under the shared per-server concurrency budget.
     */
    suspend fun probeServerEndpoints(
        serverId: ServerId,
        targetEndpointId: String? = null,
    ): Map<String, EndpointHealthSnapshot> = emptyMap()

    /**
     * Probes enabled endpoints (or a single [targetEndpointId]) of a [ServerDraft] using isolated
     * TLS contexts and single-endpoint locked requests under the shared concurrency budget.
     */
    suspend fun probeDraftEndpoints(
        draft: ServerDraft,
        targetEndpointId: String? = null,
    ): Map<String, EndpointHealthSnapshot> = emptyMap()

    /**
     * Updates or clears the TOFU SHA-256 certificate pin for a single HTTPS endpoint on an existing
     * remote server.
     */
    suspend fun updateEndpointPin(
        serverId: ServerId,
        endpointId: String,
        pinnedCertSha256: String?,
    ): Result<ServerConfig> =
        Result.failure(UnsupportedOperationException("Updating endpoint certificate pin is unavailable"))

    /**
     * Persists an on-device local music folder library as a server entry and sets it active,
     * storing no credentials and performing zero network requests.
     */
    suspend fun saveLocalFolderServer(
        name: String,
        folderUri: String,
        existingId: ServerId? = null,
    ): Result<ServerConfig>

    /**
     * Persists or updates a dynamically imported plugin audio source (`serverId = "plugin:<id>"`),
     * requiring no Subsonic URL/username/credentials and performing zero network requests.
     */
    suspend fun savePluginServer(
        serverId: ServerId,
        name: String,
        activateImmediately: Boolean = false,
    ): Result<ServerConfig> =
        Result.failure(UnsupportedOperationException("Saving plugin server is unavailable"))

    suspend fun setActiveServer(serverId: ServerId)

    suspend fun deleteServer(serverId: ServerId)

    /**
     * Updates whether gentle background full-catalog sync runs automatically for [serverId].
     * Leaves credentials, active server selection, and active playback untouched.
     */
    suspend fun updateBackgroundCatalogSyncEnabled(
        serverId: ServerId,
        enabled: Boolean,
    ) {}

    suspend fun updateMusicFolder(serverId: ServerId, folderId: String?)

    suspend fun updateCapabilities(
        serverId: ServerId,
        capabilities: OpenSubsonicCapabilities,
    ) = Unit

    fun hasProbedCapabilitiesInSession(serverId: ServerId): Boolean = false

    suspend fun getDecryptedSecret(serverId: ServerId): String?

    /** Reads every config and its credential from one storage snapshot. */
    suspend fun exportBackupServers(): List<ServerBackupEntry> =
        error("Server backup export is unavailable")

    /** Merges by server ID and applies the imported active selection in one offline write. */
    suspend fun restoreBackupServers(entries: List<ServerBackupEntry>) {
        error("Server backup restore is unavailable")
    }

    /**
     * Immediately cancels all in-flight HTTP calls and evicts pooled TCP/TLS connections across
     * shared and streaming clients (executed off the main thread).
     */
    fun disconnectAllConnections() = Unit
}
