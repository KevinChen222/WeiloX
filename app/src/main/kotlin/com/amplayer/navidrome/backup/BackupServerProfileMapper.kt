package com.amplayer.navidrome.backup

import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.EndpointNetworkScope
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.EndpointTlsMode
import com.amplayer.navidrome.core.model.OpenSubsonicCapabilities
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerEndpoint
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.network.DuplicateServerUrlsException
import com.amplayer.navidrome.core.network.ServerBackupEntry
import com.amplayer.navidrome.core.network.ServerUrlNormalizer
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableMap

internal fun ServerBackupEntry.toBackupServerProfile(): BackupServerProfile {
    val isNonSubsonic = !config.isSubsonic
    val resolvedEndpoints = if (isNonSubsonic) emptyList() else config.resolvedEndpoints()
    val primaryUrl = if (isNonSubsonic) {
        config.primaryUrl
    } else {
        resolvedEndpoints.firstOrNull()?.url ?: config.primaryUrl
    }
    val resolvedFallbacks = if (isNonSubsonic) {
        emptyList()
    } else if (resolvedEndpoints.isNotEmpty()) {
        resolvedEndpoints.drop(1).map { it.url }
    } else {
        config.fallbackUrls.ifEmpty { listOfNotNull(config.fallbackUrl) }
    }
    val backupEndpoints = resolvedEndpoints.map { ep ->
        BackupServerEndpoint(
            id = ep.id,
            label = ep.label,
            url = ep.url,
            enabled = ep.enabled,
            allowInsecureHttp = ep.allowInsecureHttp,
            tlsModeName = encodeBackupEndpointTlsMode(ep.tlsMode),
            pinnedCertSha256 = ep.pinnedCertSha256,
            networkScopeName = encodeBackupEndpointNetworkScope(ep.networkScope),
        )
    }
    val compatAllowHttp = if (isNonSubsonic) false else resolvedEndpoints.any { it.allowInsecureHttp } || config.allowInsecureHttp
    val compatPin = if (isNonSubsonic) {
        null
    } else {
        deriveCompatTopLevelPin(resolvedEndpoints) ?: config.pinnedCertSha256.takeIf { resolvedEndpoints.isEmpty() }
    }
    return BackupServerProfile(
        name = config.name,
        primaryUrl = primaryUrl,
        fallbackUrl = resolvedFallbacks.firstOrNull(),
        fallbackUrls = resolvedFallbacks,
        username = config.username,
        authModeName = config.authMode.name,
        allowInsecureHttp = compatAllowHttp,
        id = config.id.value,
        kindName = config.kind.name,
        isActive = config.isActive,
        pinnedCertSha256 = compatPin,
        musicFolderId = config.musicFolderId,
        capabilities = config.capabilities.run {
            BackupServerCapabilities(
                isOpenSubsonic = isOpenSubsonic,
                serverType = serverType,
                serverVersion = serverVersion,
                apiVersion = apiVersion,
                formPostVersion = formPostVersion,
                transcodeOffsetVersion = transcodeOffsetVersion,
                songLyricsVersion = songLyricsVersion,
                apiKeyAuthenticationVersion = apiKeyAuthenticationVersion,
                supportedExtensions = supportedExtensions.mapValues { it.value.toList() },
            )
        },
        credential = credential,
        endpoints = backupEndpoints,
        routeModeName = encodeBackupRouteMode(config.routeMode),
        preferredEndpointId = config.preferredEndpointId,
        backgroundCatalogSyncEnabled = config.backgroundCatalogSyncEnabled,
    )
}

internal fun BackupServerProfile.effectiveBackupEndpoints(): List<BackupServerEndpoint> {
    if (endpoints.isNotEmpty()) return endpoints
    val fallbacks = fallbackUrls.ifEmpty { listOfNotNull(fallbackUrl) }
    val urls = listOf(primaryUrl) + fallbacks
    return urls.mapIndexed { idx, url ->
        val isHttps = url.trim().startsWith("https://", ignoreCase = true)
        val pin = pinnedCertSha256?.takeIf { isHttps && it.isNotBlank() }
        BackupServerEndpoint(
            id = if (idx == 0) "ep-primary" else "ep-fallback-$idx",
            label = "",
            url = url,
            enabled = true,
            allowInsecureHttp = allowInsecureHttp,
            tlsModeName = if (pin != null) EndpointTlsMode.PINNED_SHA256.name else EndpointTlsMode.SYSTEM_DEFAULT.name,
            pinnedCertSha256 = pin,
            networkScopeName = EndpointNetworkScope.ANY.name,
        )
    }
}

internal fun BackupServerProfile.toV2CompatibleProfile(
    selectedEndpoints: List<BackupServerEndpoint>,
): BackupServerProfile {
    val primary = selectedEndpoints.first()
    val fallbacks = selectedEndpoints.drop(1).map { it.url }
    val allowHttp = selectedEndpoints.any { it.allowInsecureHttp }
    val pin = selectedEndpoints.firstOrNull {
        it.tlsModeName == EndpointTlsMode.PINNED_SHA256.name && !it.pinnedCertSha256.isNullOrBlank()
    }?.pinnedCertSha256
    return copy(
        primaryUrl = primary.url,
        fallbackUrl = fallbacks.firstOrNull(),
        fallbackUrls = fallbacks,
        allowInsecureHttp = allowHttp,
        pinnedCertSha256 = pin,
        endpoints = emptyList(),
        routeModeName = EndpointRouteMode.AUTO.name,
        preferredEndpointId = null,
    )
}

internal fun BackupServerProfile.toServerBackupEntry(schemaVersion: Int): ServerBackupEntry {
    val resolvedKind = requireNotNull(ServerKind.entries.find { it.name == kindName }) {
        "Unsupported backup server type"
    }
    val resolvedAuth = requireNotNull(AuthMode.entries.find { it.name == authModeName }) {
        "Unsupported backup server authentication mode"
    }
    val serverId = ServerId(requireNotNull(id) { "Backup is missing a server ID" })

    if (resolvedKind == ServerKind.LOCAL_FOLDER || resolvedKind == ServerKind.PLUGIN) {
        val resolvedFallbacks = fallbackUrls.ifEmpty { listOfNotNull(fallbackUrl) }.toImmutableList()
        return ServerBackupEntry(
            config = ServerConfig(
                id = serverId,
                name = name,
                primaryUrl = primaryUrl,
                fallbackUrl = resolvedFallbacks.firstOrNull(),
                fallbackUrls = resolvedFallbacks,
                username = username,
                authMode = resolvedAuth,
                kind = resolvedKind,
                isActive = isActive,
                allowInsecureHttp = allowInsecureHttp,
                pinnedCertSha256 = pinnedCertSha256,
                musicFolderId = musicFolderId,
                capabilities = capabilities.toDomain(),
                backgroundCatalogSyncEnabled = if (resolvedKind == ServerKind.PLUGIN) false else backgroundCatalogSyncEnabled,
            ),
            credential = credential,
        )
    }

    val routeMode = if (schemaVersion >= AmPlayerBackupPayload.V3_SCHEMA_VERSION) {
        decodeBackupRouteMode(routeModeName)
    } else {
        EndpointRouteMode.AUTO
    }

    if (endpoints.isNotEmpty()) {
        val seenIds = HashSet<String>(endpoints.size)
        val canonicalKeys = mutableListOf<String>()
        val normalizedEndpoints = endpoints.map { ep ->
            val cleanId = ep.id.trim()
            require(cleanId.isNotEmpty()) { "Backup endpoint ID must not be blank" }
            require(seenIds.add(cleanId)) { "Backup contains duplicate endpoint IDs" }
            val tlsMode = decodeBackupEndpointTlsMode(ep.tlsModeName)
            val networkScope = decodeBackupEndpointNetworkScope(ep.networkScopeName)
            val normalizedUrl = ServerUrlNormalizer.normalizeBaseUrl(
                rawUrl = ep.url,
                allowInsecureHttp = ep.allowInsecureHttp,
            )
            canonicalKeys += ServerUrlNormalizer.canonicalEndpointKey(
                rawUrl = normalizedUrl,
                allowInsecureHttp = ep.allowInsecureHttp,
            )
            val formattedPin = when (tlsMode) {
                EndpointTlsMode.PINNED_SHA256 -> {
                    require(normalizedUrl.startsWith("https://", ignoreCase = true)) {
                        "Certificate pinning requires an HTTPS endpoint URL"
                    }
                    val rawPin = requireNotNull(ep.pinnedCertSha256?.takeIf { it.isNotBlank() }) {
                        "Pinned TLS endpoint is missing its certificate fingerprint"
                    }
                    BackupManager.normalizeBackupPin(rawPin)
                }
                EndpointTlsMode.SYSTEM_DEFAULT -> null
            }
            ServerEndpoint(
                id = cleanId,
                label = ep.label.trim(),
                url = normalizedUrl,
                enabled = ep.enabled,
                allowInsecureHttp = ep.allowInsecureHttp,
                tlsMode = tlsMode,
                pinnedCertSha256 = formattedPin,
                networkScope = networkScope,
            )
        }
        require(normalizedEndpoints.any { it.enabled }) { "Backup server must have at least one enabled endpoint" }
        if (canonicalKeys.distinct().size != canonicalKeys.size) {
            throw DuplicateServerUrlsException("Backup contains duplicate server URLs")
        }
        val cleanPreferredId = preferredEndpointId?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanPreferredId != null) {
            require(normalizedEndpoints.any { it.id == cleanPreferredId }) {
                "Backup preferredEndpointId does not match any server endpoint"
            }
        }
        val compatPrimary = normalizedEndpoints.first().url
        val compatFallbacks = normalizedEndpoints.drop(1).map { it.url }.toImmutableList()
        val compatAllowHttp = normalizedEndpoints.any { it.allowInsecureHttp }
        val compatPin = deriveCompatTopLevelPin(normalizedEndpoints)

        return ServerBackupEntry(
            config = ServerConfig(
                id = serverId,
                name = name,
                primaryUrl = compatPrimary,
                fallbackUrl = compatFallbacks.firstOrNull(),
                fallbackUrls = compatFallbacks,
                username = username,
                authMode = resolvedAuth,
                kind = resolvedKind,
                isActive = isActive,
                allowInsecureHttp = compatAllowHttp,
                pinnedCertSha256 = compatPin,
                musicFolderId = musicFolderId,
                capabilities = capabilities.toDomain(),
                endpoints = normalizedEndpoints,
                routeMode = routeMode,
                preferredEndpointId = cleanPreferredId,
                backgroundCatalogSyncEnabled = backgroundCatalogSyncEnabled,
            ),
            credential = credential,
        )
    }

    val resolvedFallbacks = fallbackUrls.ifEmpty { listOfNotNull(fallbackUrl) }.toImmutableList()
    return ServerBackupEntry(
        config = ServerConfig(
            id = serverId,
            name = name,
            primaryUrl = primaryUrl,
            fallbackUrl = resolvedFallbacks.firstOrNull(),
            fallbackUrls = resolvedFallbacks,
            username = username,
            authMode = resolvedAuth,
            kind = resolvedKind,
            isActive = isActive,
            allowInsecureHttp = allowInsecureHttp,
            pinnedCertSha256 = pinnedCertSha256,
            musicFolderId = musicFolderId,
            capabilities = capabilities.toDomain(),
            routeMode = routeMode,
            preferredEndpointId = preferredEndpointId?.trim()?.takeIf { it.isNotEmpty() },
            backgroundCatalogSyncEnabled = backgroundCatalogSyncEnabled,
        ),
        credential = credential,
    )
}

private fun deriveCompatTopLevelPin(endpoints: List<ServerEndpoint>): String? {
    val httpsEndpoints = endpoints.filter { it.url.startsWith("https://", ignoreCase = true) }
    if (httpsEndpoints.isEmpty()) return null
    val pins = httpsEndpoints.map { ep -> if (ep.hasPinnedCertificate) ep.pinnedCertSha256 else null }
    return pins.distinct().singleOrNull()
}

private fun BackupServerCapabilities.toDomain(): OpenSubsonicCapabilities = OpenSubsonicCapabilities(
    isOpenSubsonic = isOpenSubsonic,
    serverType = serverType,
    serverVersion = serverVersion,
    apiVersion = apiVersion,
    formPostVersion = formPostVersion,
    transcodeOffsetVersion = transcodeOffsetVersion,
    songLyricsVersion = songLyricsVersion,
    apiKeyAuthenticationVersion = apiKeyAuthenticationVersion,
    supportedExtensions = supportedExtensions.mapValues { it.value.toImmutableList() }.toImmutableMap(),
)
