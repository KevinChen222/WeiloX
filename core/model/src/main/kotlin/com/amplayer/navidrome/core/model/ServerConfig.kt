package com.amplayer.navidrome.core.model

import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.persistentMapOf

const val LOCAL_SERVER_ID_PREFIX: String = "local:"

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

    companion object {
        const val LOCAL_PREFIX: String = LOCAL_SERVER_ID_PREFIX
    }
}

/**
 * Distinguishes remote Navidrome / OpenSubsonic servers from on-device local folder libraries.
 */
enum class ServerKind {
    SUBSONIC,
    LOCAL_FOLDER,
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
 * Immutable connection configuration for a Navidrome / OpenSubsonic server.
 *
 * Credentials (passwords / API keys) are never held on this model and must remain
 * isolated inside Keystore-encrypted storage in the data layer.
 */
data class ServerConfig(
    val id: ServerId,
    val name: String,
    val primaryUrl: String,
    /** Legacy single fallback. Use [fallbackUrls] for routing and editing. */
    val fallbackUrl: String? = null,
    val username: String,
    val authMode: AuthMode = AuthMode.SUBSONIC_TOKEN_SALT,
    val isActive: Boolean = false,
    val allowInsecureHttp: Boolean = false,
    val pinnedCertSha256: String? = null,
    val musicFolderId: String? = null,
    val capabilities: OpenSubsonicCapabilities = OpenSubsonicCapabilities(),
    val kind: ServerKind = ServerKind.SUBSONIC,
    val fallbackUrls: List<String> = listOfNotNull(fallbackUrl),
) {
    init {
        require(name.isNotBlank()) { "Server name must not be blank" }
        require(primaryUrl.isNotBlank()) { "Primary server URL must not be blank" }
        require(username.isNotBlank()) { "Username must not be blank" }
        require(fallbackUrl == null || fallbackUrl.isNotBlank()) {
            "Fallback server URL must be null or non-blank"
        }
        require(fallbackUrls.none { it.isBlank() }) { "Fallback server URLs must not be blank" }
        require(pinnedCertSha256 == null || pinnedCertSha256.isNotBlank()) {
            "Pinned certificate SHA-256 fingerprint must be null or non-blank"
        }
    }

    val isLocalFolder: Boolean
        get() = kind == ServerKind.LOCAL_FOLDER

    val hasFallbackUrl: Boolean
        get() = fallbackUrls.isNotEmpty()

    val hasPinnedCertificate: Boolean
        get() = pinnedCertSha256 != null
}
