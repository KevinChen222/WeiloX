package com.amplayer.navidrome.core.subsonic.storage

import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.EndpointNetworkScope
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.EndpointTlsMode
import com.amplayer.navidrome.core.model.OpenSubsonicCapabilities
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerEndpoint
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.subsonic.CredentialCipher
import com.amplayer.navidrome.core.subsonic.ServerBackupEntry
import com.amplayer.navidrome.core.subsonic.ServerIdentityConflictException
import com.amplayer.navidrome.core.subsonic.SubsonicUrlNormalizer
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableMap
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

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

/**
 * JSON persistence codec and backup identity validation helpers for [DataStoreServerRepository].
 */
internal class ServerStorageJsonCodec(
    private val json: Json,
) {
    fun decodeServers(rawJson: String?, strict: Boolean = false): ImmutableList<ServerConfig> {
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

    fun encodeServers(configs: List<ServerConfig>): String =
        json.encodeToString(
            PersistedServersEnvelope(
                servers = configs.map { it.toPersistedRecord() },
            ),
        )

    fun buildBackupEntries(
        configs: List<ServerConfig>,
        credentialCipher: CredentialCipher,
        encryptedCredentialFor: (ServerId) -> String?,
    ): List<ServerBackupEntry> {
        val activeId = (configs.firstOrNull { it.isActive } ?: configs.firstOrNull())?.id
        return configs.map { config ->
            val credential = if (!config.isSubsonic) {
                null
            } else {
                val encrypted = checkNotNull(encryptedCredentialFor(config.id)) {
                    "A saved server is missing its credential"
                }
                credentialCipher.decrypt(encrypted).also {
                    check(it.isNotBlank()) { "A saved server has a blank credential" }
                }
            }
            ServerBackupEntry(config.copy(isActive = config.id == activeId), credential)
        }
    }

    fun requireSameRemoteIdentity(existing: ServerConfig, candidate: ServerConfig) {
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

    fun validateImportedRemoteIdentities(
        current: List<ServerConfig>,
        imported: List<ServerBackupEntry>,
    ) {
        imported.forEach { entry ->
            current.firstOrNull { it.id == entry.config.id }
                ?.let { existing -> requireSameRemoteIdentity(existing, entry.config) }
        }
    }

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
}
