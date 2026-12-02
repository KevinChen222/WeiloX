package com.amplayer.navidrome.core.subsonic

import com.amplayer.navidrome.core.subsonic.tls.CertificateFingerprint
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
 * server URLs and certificate fingerprints are canonicalized for storage.
 */
fun normalizeAndValidateServerBackup(entries: List<ServerBackupEntry>): List<ServerBackupEntry> {
    if (entries.isEmpty()) return emptyList()
    require(entries.map { it.config.id }.toSet().size == entries.size) { "Backup contains duplicate server IDs" }
    require(entries.count { it.config.isActive } == 1) { "Backup must select exactly one active server" }
    return entries.map { entry ->
        val (config, credential) = entry
        require(config.id.isLocalFolderId == config.isLocalFolder) { "Server ID and type do not match" }
        if (config.isLocalFolder) {
            require(credential == null) { "Local folders cannot have a server credential" }
            require(config.fallbackUrls.isEmpty() && config.fallbackUrl == null && config.pinnedCertSha256 == null) {
                "Invalid local folder configuration"
            }
            require(validLocalFolderSource(config.primaryUrl)) { "Invalid local folder source" }
            entry
        } else {
            require(!credential.isNullOrBlank()) { "Backup is missing a server credential" }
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
