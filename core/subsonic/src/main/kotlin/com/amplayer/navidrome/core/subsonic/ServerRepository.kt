package com.amplayer.navidrome.core.subsonic

import com.amplayer.navidrome.core.model.OpenSubsonicCapabilities
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.flow.Flow

/**
 * Multi-server account store backed by DataStore Preferences and Keystore AES-256-GCM encrypted
 * credentials. Plaintext secrets are never persisted or logged.
 */
interface ServerRepository {
    val servers: Flow<ImmutableList<ServerConfig>>
    val activeServer: Flow<ServerConfig?>

    /**
     * Probes `getOpenSubsonicExtensions` + authenticated `ping` against [draft], then persists
     * the normalized server config and encrypted secret, setting it as the active server.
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

    /**
     * Immediately cancels all in-flight HTTP calls and evicts pooled TCP/TLS connections across
     * shared and streaming clients (executed off the main thread).
     */
    fun disconnectAllConnections() = Unit
}
