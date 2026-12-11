package com.amplayer.navidrome.core.subsonic

import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.EndpointTlsMode
import com.amplayer.navidrome.core.model.ServerEndpoint
import com.amplayer.navidrome.core.subsonic.tls.CertificateFingerprint
import com.amplayer.navidrome.core.subsonic.tls.TofuCertificateRegistry
import kotlinx.collections.immutable.toImmutableList
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.URI

/** Validates portable backup records without network or storage access. */
fun validateServerBackup(entries: List<ServerBackupEntry>) {
    normalizeAndValidateServerBackup(entries)
}

/**
 * Validates portable backup records using [SubsonicUrlNormalizer] and returns entries whose remote
 * server URLs, multi-endpoint definitions, and certificate fingerprints are canonicalized for storage.
 */
fun normalizeAndValidateServerBackup(entries: List<ServerBackupEntry>): List<ServerBackupEntry> {
    if (entries.isEmpty()) return emptyList()
    require(entries.map { it.config.id }.toSet().size == entries.size) { "Backup contains duplicate server IDs" }
    require(entries.count { it.config.isActive } == 1) { "Backup must select exactly one active server" }
    val normalized = entries.map { entry ->
        val (config, credential) = entry
        require(config.id.isLocalFolderId == config.isLocalFolder) { "Server ID and type do not match" }
        require(config.id.isPluginId == config.isPlugin) { "Server ID and type do not match" }
        require(config.id.isSubsonicServerId == config.isSubsonic) { "Server ID and type do not match" }
        when {
            config.isLocalFolder -> {
                require(credential == null) { "Local folders cannot have a server credential" }
                require(
                    config.fallbackUrls.isEmpty() &&
                        config.fallbackUrl == null &&
                        config.pinnedCertSha256 == null &&
                        config.endpoints.isEmpty(),
                ) {
                    "Invalid local folder configuration"
                }
                require(validLocalFolderSource(config.primaryUrl)) { "Invalid local folder source" }
                entry
            }

            config.isPlugin -> {
                require(credential == null) { "Plugin sources cannot have a Subsonic server credential" }
                require(
                    config.fallbackUrls.isEmpty() &&
                        config.fallbackUrl == null &&
                        config.pinnedCertSha256 == null &&
                        config.endpoints.isEmpty(),
                ) {
                    "Invalid plugin source configuration"
                }
                entry.copy(
                    config = config.copy(
                        primaryUrl = config.primaryUrl.trim(),
                        username = config.username.trim(),
                        backgroundCatalogSyncEnabled = false,
                    ),
                )
            }

            else -> {
                require(!credential.isNullOrBlank()) { "Backup is missing a server credential" }
                if (config.endpoints.isNotEmpty()) {
                    val normalizedEndpoints = normalizeBackupEndpoints(config.endpoints)
                    val preferredId = normalizePreferredEndpointId(
                        routeMode = config.routeMode,
                        preferredEndpointId = config.preferredEndpointId,
                        endpoints = normalizedEndpoints,
                    )
                    val primaryUrl = normalizedEndpoints.first().url
                    val fallbackUrls = normalizedEndpoints.drop(1).map { it.url }.toImmutableList()
                    val legacyPin = deriveLegacyTopLevelPin(normalizedEndpoints)
                    entry.copy(
                        config = config.copy(
                            primaryUrl = primaryUrl,
                            fallbackUrl = fallbackUrls.firstOrNull(),
                            fallbackUrls = fallbackUrls,
                            allowInsecureHttp = normalizedEndpoints.any { it.allowInsecureHttp },
                            pinnedCertSha256 = legacyPin,
                            endpoints = normalizedEndpoints,
                            preferredEndpointId = preferredId,
                        ),
                    )
                } else {
                    val normalizedPrimary = SubsonicUrlNormalizer.normalizeBaseUrl(
                        rawUrl = config.primaryUrl,
                        allowInsecureHttp = config.allowInsecureHttp,
                    )
                    val normalizedFallbacks = config.fallbackUrls.map { fallback ->
                        SubsonicUrlNormalizer.normalizeBaseUrl(
                            rawUrl = fallback,
                            allowInsecureHttp = config.allowInsecureHttp,
                        )
                    }.toImmutableList()
                    val canonicalKeys = (listOf(normalizedPrimary) + normalizedFallbacks).map { url ->
                        SubsonicUrlNormalizer.canonicalEndpointKey(url, config.allowInsecureHttp)
                    }
                    // Old v2 exports could contain a single alternate equivalent to the primary.
                    val legacySingleFallback = config.fallbackUrls.size == 1 && config.fallbackUrls.first() == config.fallbackUrl
                    if (!legacySingleFallback && canonicalKeys.distinct().size != canonicalKeys.size) {
                        throw DuplicateServerUrlsException("Backup contains duplicate server URLs")
                    }
                    val formattedPin = config.pinnedCertSha256?.let { pin ->
                        val normalizedPin = CertificateFingerprint.normalize(pin)
                        require(SHA256_HEX.matches(normalizedPin)) { "Invalid certificate fingerprint in backup" }
                        CertificateFingerprint.formatColonHex(normalizedPin)
                    }
                    entry.copy(
                        config = config.copy(
                            primaryUrl = normalizedPrimary,
                            fallbackUrl = normalizedFallbacks.firstOrNull(),
                            fallbackUrls = normalizedFallbacks,
                            pinnedCertSha256 = formattedPin,
                        ),
                    )
                }
            }
        }
    }
    TofuCertificateRegistry.validateBatchPinConflicts(normalized.map { it.config })
    return normalized
}

private fun normalizeBackupEndpoints(endpoints: List<ServerEndpoint>): List<ServerEndpoint> {
    val seenIds = HashSet<String>(endpoints.size)
    val canonicalKeys = ArrayList<String>(endpoints.size)
    val result = endpoints.map { endpoint ->
        val id = endpoint.id.trim()
        require(id.isNotEmpty()) { "Backup endpoint ID must not be blank" }
        require(seenIds.add(id)) { "Backup contains duplicate endpoint IDs" }

        val normalizedUrl = SubsonicUrlNormalizer.normalizeBaseUrl(
            rawUrl = endpoint.url,
            allowInsecureHttp = endpoint.allowInsecureHttp,
        )
        canonicalKeys += SubsonicUrlNormalizer.canonicalEndpointKey(normalizedUrl, endpoint.allowInsecureHttp)
        val isHttps = normalizedUrl.startsWith("https://", ignoreCase = true)

        val (tlsMode, formattedPin) = when (endpoint.tlsMode) {
            EndpointTlsMode.PINNED_SHA256 -> {
                require(isHttps) { "Certificate pinning requires an HTTPS endpoint URL" }
                val rawPin = requireNotNull(endpoint.pinnedCertSha256?.takeIf { it.isNotBlank() }) {
                    "Pinned endpoint is missing its certificate fingerprint"
                }
                val normalizedPin = CertificateFingerprint.normalize(rawPin)
                require(SHA256_HEX.matches(normalizedPin)) { "Invalid certificate fingerprint in backup" }
                EndpointTlsMode.PINNED_SHA256 to CertificateFingerprint.formatColonHex(normalizedPin)
            }
            EndpointTlsMode.SYSTEM_DEFAULT -> EndpointTlsMode.SYSTEM_DEFAULT to null
        }

        endpoint.copy(
            id = id,
            label = endpoint.label.trim(),
            url = normalizedUrl,
            tlsMode = tlsMode,
            pinnedCertSha256 = formattedPin,
        )
    }
    if (canonicalKeys.distinct().size != canonicalKeys.size) {
        throw DuplicateServerUrlsException("Backup contains duplicate server URLs")
    }
    require(result.any { it.enabled }) { "Backup server must have at least one enabled endpoint" }
    TofuCertificateRegistry.validateServerEndpointPinConflicts(result)
    return result
}

private fun normalizePreferredEndpointId(
    routeMode: EndpointRouteMode,
    preferredEndpointId: String?,
    endpoints: List<ServerEndpoint>,
): String? {
    val cleaned = preferredEndpointId?.trim()?.takeIf { it.isNotEmpty() }
    return when (routeMode) {
        EndpointRouteMode.LOCK_PINNED -> {
            val target = cleaned ?: endpoints.first { it.enabled }.id
            require(endpoints.any { it.id == target && it.enabled }) {
                "Locked endpoint must reference an enabled endpoint"
            }
            target
        }
        EndpointRouteMode.PREFER_PINNED -> {
            if (cleaned != null) {
                require(endpoints.any { it.id == cleaned && it.enabled }) {
                    "Preferred endpoint must reference an enabled endpoint"
                }
            }
            cleaned ?: endpoints.first { it.enabled }.id
        }
        EndpointRouteMode.AUTO -> cleaned?.takeIf { id -> endpoints.any { it.id == id } }
    }
}

internal fun deriveLegacyTopLevelPin(endpoints: List<ServerEndpoint>): String? {
    val httpsEndpoints = endpoints.filter { it.url.startsWith("https://", ignoreCase = true) }
    if (httpsEndpoints.isEmpty()) return null
    val pins = httpsEndpoints.map { endpoint ->
        if (endpoint.hasPinnedCertificate) endpoint.pinnedCertSha256 else null
    }
    val single = pins.distinct().singleOrNull()
    return single
}

private const val LOCAL_FOLDER_MANIFEST_PREFIX = "local-folders-v1:"
private val SHA256_HEX = Regex("[0-9A-F]{64}")
private val folderJson = Json { ignoreUnknownKeys = true }

// Validate the scanner's portable folder source without depending on the scanner module.
@Serializable
private data class BackupLocalFolder(
    val uri: String,
    val displayName: String,
    val enabled: Boolean = true,
    val addedAtEpochMs: Long = 0L,
)

private fun validLocalFolderSource(source: String): Boolean {
    if (!source.startsWith(LOCAL_FOLDER_MANIFEST_PREFIX)) return validFolderLocation(source)
    val entries = runCatching {
        folderJson.decodeFromString<List<BackupLocalFolder>>(source.removePrefix(LOCAL_FOLDER_MANIFEST_PREFIX))
    }.getOrNull() ?: return false
    return entries.all { it.displayName.isNotBlank() && validFolderLocation(it.uri) }
}

private fun validFolderLocation(location: String): Boolean {
    if (location.startsWith('/')) return true
    val uri = runCatching { URI(location) }.getOrNull() ?: return false
    return when (uri.scheme) {
        "content" -> !uri.rawAuthority.isNullOrBlank() && !uri.rawPath.isNullOrBlank()
        "file" -> uri.rawPath?.startsWith('/') == true
        else -> false
    }
}
