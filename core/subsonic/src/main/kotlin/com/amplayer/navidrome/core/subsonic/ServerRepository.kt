package com.amplayer.navidrome.core.subsonic

import com.amplayer.navidrome.core.model.OpenSubsonicCapabilities
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.flow.Flow

/** A portable server config and its password or API key in memory during a backup transfer. */
data class ServerBackupEntry(val config: ServerConfig, val credential: String?) {
    override fun toString(): String = "ServerBackupEntry(id=${config.id}, credential=<redacted>)"
}

/**
 * Multi-server account store backed by DataStore Preferences and Keystore AES-256-GCM encrypted
 * credentials. Plaintext secrets are never persisted by the repository or logged.
 */
interface ServerRepository {
    val servers: Flow<ImmutableList<ServerConfig>>
    val activeServer: Flow<ServerConfig?>

    /** Runs the same validation and connection checks as save without writing the profile or credential. */
    suspend fun testServerConnection(draft: ServerDraft): Result<Unit> =
        Result.failure(UnsupportedOperationException("Server connection testing is unavailable"))

    /**
     * Probes `getOpenSubsonicExtensions` + authenticated `ping`, then persists the normalized
     * server config and encrypted credential. New servers become active. An edit ([ServerDraft.id]
     * provided) preserves the active selection and reuses the saved credential if [ServerDraft.secret]
     * is blank and the authentication mode is unchanged.
     */
    suspend fun testAndSaveServer(draft: ServerDraft): Result<ServerConfig>

    /**
     * Persists an on-device local music folder library as a server entry and sets it active,
     * storing no credentials and performing zero network requests.
     */
    suspend fun saveLocalFolderServer(
        name: String,
        folderUri: String,
        existingId: ServerId? = null,
    ): Result<ServerConfig>

    suspend fun setActiveServer(serverId: ServerId)

    suspend fun deleteServer(serverId: ServerId)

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
