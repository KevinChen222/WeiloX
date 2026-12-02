package com.amplayer.navidrome.core.subsonic

import com.amplayer.navidrome.core.subsonic.tls.CertificateFingerprint
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.URI

/** Validates portable backup records without network or storage access. */
fun validateServerBackup(entries: List<ServerBackupEntry>) {
    if (entries.isEmpty()) return
    require(entries.map { it.config.id }.toSet().size == entries.size) { "Backup contains duplicate server IDs" }
    require(entries.count { it.config.isActive } == 1) { "Backup must select exactly one active server" }
    for ((config, credential) in entries) {
        require(config.id.isLocalFolderId == config.isLocalFolder) { "Server ID and type do not match" }
        if (config.isLocalFolder) {
            require(credential == null) { "Local folders cannot have a server credential" }
            require(config.fallbackUrls.isEmpty() && config.fallbackUrl == null && config.pinnedCertSha256 == null) {
                "Invalid local folder configuration"
            }
            require(validLocalFolderSource(config.primaryUrl)) { "Invalid local folder source" }
        } else {
            require(!credential.isNullOrBlank()) { "Backup is missing a server credential" }
            val urls = listOf(config.primaryUrl) + config.fallbackUrls
            require(urls.all { validRemoteUrl(it, config.allowInsecureHttp) }) { "Invalid server URL in backup" }
            val normalized = urls.map { SubsonicUrlNormalizer.normalizeBaseUrl(it, config.allowInsecureHttp) }
            // Old v2 exports could contain a single alternate equivalent to the primary.
            val legacySingleFallback = config.fallbackUrls.size == 1 && config.fallbackUrls.first() == config.fallbackUrl
            require(legacySingleFallback || normalized.distinct().size == normalized.size) {
                "Backup contains duplicate server URLs"
            }
            config.pinnedCertSha256?.let { pin ->
                require(SHA256_HEX.matches(CertificateFingerprint.normalize(pin))) { "Invalid certificate fingerprint in backup" }
            }
        }
    }
}

private fun validRemoteUrl(url: String, allowInsecureHttp: Boolean): Boolean {
    val parsed = url.toHttpUrlOrNull() ?: return false
    return (allowInsecureHttp || parsed.isHttps) && parsed.username.isEmpty() && parsed.password.isEmpty() &&
        parsed.query == null && parsed.fragment == null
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
