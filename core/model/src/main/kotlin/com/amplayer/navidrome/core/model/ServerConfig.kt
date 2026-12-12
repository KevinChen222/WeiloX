package com.amplayer.navidrome.core.model

import java.net.URI
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.persistentMapOf

const val LOCAL_SERVER_ID_PREFIX: String = "local:"
const val PLUGIN_SERVER_ID_PREFIX: String = "plugin:"

/**
 * Strongly typed identifier for a configured Navidrome / OpenSubsonic server instance
 * or on-device local music folder library.
 */
@JvmInline
value class ServerId(val value: String) {
    init {
        require(value.isNotBlank()) { "ServerId must not be blank" }
    }

    val isLocalFolderId: Boolean
        get() = value.startsWith(LOCAL_PREFIX)

    val isPluginId: Boolean
        get() = value.startsWith(PLUGIN_PREFIX)

    val isSubsonicServerId: Boolean
        get() = !isLocalFolderId && !isPluginId

    val pluginIdOrNull: String?
        get() = if (isPluginId) value.removePrefix(PLUGIN_PREFIX).takeIf { it.isNotBlank() } else null

    companion object {
        const val LOCAL_PREFIX: String = LOCAL_SERVER_ID_PREFIX
        const val PLUGIN_PREFIX: String = PLUGIN_SERVER_ID_PREFIX

        fun forPlugin(pluginId: String): ServerId {
            val trimmed = pluginId.trim()
            require(trimmed.isNotEmpty()) { "Plugin id must not be blank" }
            require(':' !in trimmed) { "Plugin id must not contain ':'" }
            return ServerId("$PLUGIN_PREFIX$trimmed")
        }
    }
}

/**
 * Distinguishes remote Navidrome / OpenSubsonic servers, on-device local folder libraries,
 * and dynamically imported plugin audio sources.
 */
enum class ServerKind {
    SUBSONIC,
    LOCAL_FOLDER,
    PLUGIN,
}

/**
 * Authentication scheme negotiated with a Navidrome / OpenSubsonic server.
 *
 * Plaintext password query parameters (`p=`) are intentionally unsupported.
 */
enum class AuthMode {
    /** Standard Subsonic salted MD5 token (`t = md5(password + salt)`, `s = randomSalt`). */
    SUBSONIC_TOKEN_SALT,

    /** OpenSubsonic `apiKeyAuthentication` extension (`apiKey=...`). */
    OPEN_SUBSONIC_API_KEY,
}

/**
 * Feature capability matrix reported by `getOpenSubsonicExtensions` and `ping`.
 */
data class OpenSubsonicCapabilities(
    val isOpenSubsonic: Boolean = false,
    val serverType: String? = null,
    val serverVersion: String? = null,
    val apiVersion: String = DEFAULT_SUBSONIC_API_VERSION,
    val formPostVersion: Int? = null,
    val transcodeOffsetVersion: Int? = null,
    val songLyricsVersion: Int? = null,
    val apiKeyAuthenticationVersion: Int? = null,
    val supportedExtensions: ImmutableMap<String, ImmutableList<Int>> = persistentMapOf(),
) {
    val supportsFormPost: Boolean
        get() = (formPostVersion ?: 0) >= 1 || supportsExtension(EXT_FORM_POST, minVersion = 1)

    val supportsTranscodeOffset: Boolean
        get() = (transcodeOffsetVersion ?: 0) >= 1 || supportsExtension(EXT_TRANSCODE_OFFSET, minVersion = 1)

    val supportsSongLyrics: Boolean
        get() = (songLyricsVersion ?: 0) >= 1 || supportsExtension(EXT_SONG_LYRICS, minVersion = 1)

    val supportsEnhancedSongLyrics: Boolean
        get() = (songLyricsVersion ?: 0) >= 2 || supportsExtension(EXT_SONG_LYRICS, minVersion = 2)

    val supportsApiKeyAuth: Boolean
        get() = (apiKeyAuthenticationVersion ?: 0) >= 1 || supportsExtension(EXT_API_KEY_AUTH, minVersion = 1)

    fun supportsExtension(extensionName: String, minVersion: Int = 1): Boolean {
        val versions = supportedExtensions[extensionName] ?: return false
        return versions.any { it >= minVersion }
    }

    companion object {
        const val DEFAULT_SUBSONIC_API_VERSION = "1.16.1"
        const val EXT_FORM_POST = "formPost"
        const val EXT_TRANSCODE_OFFSET = "transcodeOffset"
        const val EXT_SONG_LYRICS = "songLyrics"
        const val EXT_API_KEY_AUTH = "apiKeyAuthentication"
    }
}

/**
 * Network environment applicability for an individual server endpoint.
 */
enum class EndpointNetworkScope(val displayName: String) {
    ANY("Any Network"),
    WIFI_OR_LAN("Wi-Fi / LAN"),
    CELLULAR("Cellular"),
    VPN("VPN / Mesh"),
}

/**
 * Route selection policy for a remote server with one or more endpoints.
 */
enum class EndpointRouteMode(val displayName: String) {
    AUTO("Auto Select"),
    PREFER_PINNED("Prefer Pinned"),
    LOCK_PINNED("Pinned Only"),
}

/**
 * TLS verification policy for an individual HTTPS server endpoint.
 */
enum class EndpointTlsMode {
    SYSTEM_DEFAULT,
    PINNED_SHA256,
}

/**
 * Individual connection endpoint belonging to a remote Navidrome / OpenSubsonic server.
 */
data class ServerEndpoint(
    val id: String,
    val label: String = "",
    val url: String,
    val enabled: Boolean = true,
    val allowInsecureHttp: Boolean = false,
    val tlsMode: EndpointTlsMode = EndpointTlsMode.SYSTEM_DEFAULT,
    val pinnedCertSha256: String? = null,
    val networkScope: EndpointNetworkScope = EndpointNetworkScope.ANY,
) {
    val hasPinnedCertificate: Boolean
        get() = tlsMode == EndpointTlsMode.PINNED_SHA256 && !pinnedCertSha256.isNullOrBlank()

    val effectiveLabel: String
        get() = label.trim().ifEmpty { extractReadableHostLabel(url) }
}

/**
 * Reachability and security classification produced by per-endpoint health checks.
 */
enum class EndpointProbeStatus {
    UNTESTED,
    TESTING,
    REACHABLE,
    AUTH_FAILED,
    CERT_UNTRUSTED,
    RATE_LIMITED,
    UNREACHABLE,
}

/**
 * Latest health measurement for a single server endpoint.
 */
data class EndpointHealthSnapshot(
    val endpointId: String,
    val status: EndpointProbeStatus = EndpointProbeStatus.UNTESTED,
    val latencyMs: Long? = null,
    val checkedAtEpochMs: Long? = null,
    val networkTypeLabel: String? = null,
    val errorDetail: String? = null,
    val untrustedCertFingerprint: String? = null,
    val untrustedCertSubject: String? = null,
    val untrustedCertIssuer: String? = null,
)

/**
 * Runtime routing snapshot exposed per server, separating next-request selection, active settled
 * endpoint, last successful endpoint, and the endpoint currently serving media playback.
 */
data class ServerRouteRuntimeState(
    val serverId: ServerId,
    val mode: EndpointRouteMode = EndpointRouteMode.AUTO,
    val selectedEndpointId: String? = null,
    val activeEndpointId: String? = null,
    val lastSucceededEndpointId: String? = null,
    val playbackEndpointId: String? = null,
    val endpointHealth: Map<String, EndpointHealthSnapshot> = emptyMap(),
    val updatedAtEpochMs: Long = 0L,
)

/**
 * Immutable connection configuration for a Navidrome / OpenSubsonic server.
 *
 * Credentials (passwords / API keys) are never held on this model and must remain
 * isolated inside Keystore-encrypted storage in the data layer.
 */
data class ServerConfig(
    val id: ServerId,
    val name: String,
    val primaryUrl: String = "",
    /** Legacy single fallback. Use [endpoints] (or legacy [fallbackUrls]) for routing and editing. */
    val fallbackUrl: String? = null,
    val username: String = "",
    val authMode: AuthMode = AuthMode.SUBSONIC_TOKEN_SALT,
    val isActive: Boolean = false,
    val allowInsecureHttp: Boolean = false,
    val pinnedCertSha256: String? = null,
    val musicFolderId: String? = null,
    val capabilities: OpenSubsonicCapabilities = OpenSubsonicCapabilities(),
    val kind: ServerKind = ServerKind.SUBSONIC,
    val fallbackUrls: List<String> = listOfNotNull(fallbackUrl),
    val endpoints: List<ServerEndpoint> = emptyList(),
    val routeMode: EndpointRouteMode = EndpointRouteMode.AUTO,
    val preferredEndpointId: String? = null,
    val backgroundCatalogSyncEnabled: Boolean = true,
) {
    init {
        require(name.isNotBlank()) { "Server name must not be blank" }
        if (kind != ServerKind.PLUGIN) {
            require(primaryUrl.isNotBlank()) { "Primary server URL must not be blank" }
            require(username.isNotBlank()) { "Username must not be blank" }
        }
        require(fallbackUrl == null || fallbackUrl.isNotBlank()) {
            "Fallback server URL must be null or non-blank"
        }
        require(fallbackUrls.none { it.isBlank() }) { "Fallback server URLs must not be blank" }
        require(pinnedCertSha256 == null || pinnedCertSha256.isNotBlank()) {
            "Pinned certificate SHA-256 fingerprint must be null or non-blank"
        }
        require(endpoints.none { it.id.isBlank() || it.url.isBlank() }) {
            "Server endpoints must have non-blank IDs and URLs"
        }
        require(endpoints.map { it.id }.distinct().size == endpoints.size) {
            "Server endpoint IDs must be unique"
        }
        require(preferredEndpointId == null || preferredEndpointId.isNotBlank()) {
            "Preferred endpoint ID must be null or non-blank"
        }
    }

    val isSubsonic: Boolean
        get() = kind == ServerKind.SUBSONIC

    val isLocalFolder: Boolean
        get() = kind == ServerKind.LOCAL_FOLDER

    val isPlugin: Boolean
        get() = kind == ServerKind.PLUGIN

    val hasFallbackUrl: Boolean
        get() = fallbackUrls.isNotEmpty() || endpoints.size > 1

    val hasPinnedCertificate: Boolean
        get() = pinnedCertSha256 != null || endpoints.any { it.hasPinnedCertificate }

    /**
     * Returns explicit [endpoints] when configured; otherwise synthesizes a deterministic ordered
     * endpoint list from [primaryUrl] and [fallbackUrls] (falling back to [fallbackUrl] when empty),
     * inheriting [allowInsecureHttp] and applying [pinnedCertSha256] only to HTTPS routes.
     */
    fun resolvedEndpoints(): List<ServerEndpoint> {
        if (endpoints.isNotEmpty()) return endpoints
        if (!isSubsonic) return emptyList()
        val rawFallbacks = fallbackUrls.ifEmpty { listOfNotNull(fallbackUrl) }
            .filter { it.isNotBlank() }
        val orderedUrls = (listOf(primaryUrl) + rawFallbacks).distinct()
        val normalizedPin = pinnedCertSha256?.takeIf { it.isNotBlank() }
        return orderedUrls.mapIndexed { index, url ->
            val isHttps = url.trim().startsWith("https://", ignoreCase = true)
            val usePin = isHttps && normalizedPin != null
            ServerEndpoint(
                id = if (index == 0) PRIMARY_ENDPOINT_ID else "$FALLBACK_ENDPOINT_ID_PREFIX$index",
                label = "",
                url = url,
                enabled = true,
                allowInsecureHttp = allowInsecureHttp,
                tlsMode = if (usePin) EndpointTlsMode.PINNED_SHA256 else EndpointTlsMode.SYSTEM_DEFAULT,
                pinnedCertSha256 = if (usePin) normalizedPin else null,
                networkScope = EndpointNetworkScope.ANY,
            )
        }
    }

    companion object {
        const val PRIMARY_ENDPOINT_ID: String = "ep-primary"
        const val FALLBACK_ENDPOINT_ID_PREFIX: String = "ep-fallback-"
    }
}

private fun extractReadableHostLabel(rawUrl: String): String {
    val trimmed = rawUrl.trim()
    if (trimmed.isEmpty()) return ""
    val uri = runCatching { URI(trimmed) }.getOrNull()
    val scheme = uri?.scheme?.lowercase()
    val host = uri?.host?.takeIf { it.isNotBlank() }
    if (host != null) {
        val port = uri.port
        val isDefaultPort = (scheme == "https" && port == 443) || (scheme == "http" && port == 80)
        return if (port > 0 && !isDefaultPort) "$host:$port" else host
    }
    val authority = uri?.rawAuthority
        ?.substringAfterLast('@')
        ?.takeIf { it.isNotBlank() }
    if (authority != null) return authority
    return trimmed
        .substringAfter("://", missingDelimiterValue = trimmed)
        .substringBefore('/')
        .substringBefore('?')
        .substringBefore('#')
        .substringAfterLast('@')
        .trim()
        .ifEmpty { trimmed }
}
