package com.amplayer.navidrome.core.subsonic

import com.amplayer.navidrome.core.model.ServerId
import javax.net.ssl.SSLException
import javax.net.ssl.SSLPeerUnverifiedException

/**
 * Subsonic / OpenSubsonic application-level error returned inside `subsonic-response.error`.
 */
class SubsonicApiException(
    val code: Int,
    override val message: String,
    val httpStatusCode: Int? = null,
) : Exception(message) {
    var retryAfterMs: Long? = null
        private set

    /** Actual responding endpoint for a routed read; absent when not attributable. */
    var routeId: String? = null
        internal set

    constructor(code: Int, message: String, httpStatusCode: Int?, retryAfterMs: Long?) :
        this(code, message, httpStatusCode) {
        this.retryAfterMs = retryAfterMs
    }

    val isAuthenticationError: Boolean
        get() = code == ERROR_WRONG_CREDENTIALS || code == ERROR_INVALID_API_KEY

    val isAuthorizationError: Boolean
        get() = code == ERROR_NOT_AUTHORIZED || httpStatusCode == 403

    companion object {
        const val ERROR_GENERIC = 0
        const val ERROR_MISSING_PARAMETER = 10
        const val ERROR_INCOMPATIBLE_CLIENT_PROTOCOL = 20
        const val ERROR_INCOMPATIBLE_SERVER_PROTOCOL = 30
        const val ERROR_WRONG_CREDENTIALS = 40
        const val ERROR_TOKEN_AUTH_NOT_SUPPORTED = 41
        const val ERROR_INVALID_API_KEY = 44
        const val ERROR_NOT_AUTHORIZED = 50
        const val ERROR_TRIAL_OVER = 60
        const val ERROR_NOT_FOUND = 70
    }
}

class ServerIdentityConflictException(
    val serverId: ServerId,
    reason: String,
) : IllegalArgumentException("Server identity could not be confirmed for ${serverId.value}: $reason")

/** No remote create was attempted. The caller can offer creation on this device. */
class PrivatePlaylistCreationUnsupportedException :
    UnsupportedOperationException("Private playlist creation is unavailable on this server")

/** The remote playlist's privacy could not be confirmed. A cleanup failure is retained as the cause. */
class PlaylistPrivacyException(
    val playlistId: String?,
    message: String,
    cause: Throwable? = null,
) : IllegalStateException(message, cause)

/**
 * Raised when a server presents an untrusted/self-signed TLS certificate that has not yet been
 * pinned by the user (Trust-On-First-Use).
 *
 * UI layers should present [sha256Fingerprint], [subject], and [issuer] for explicit user
 * confirmation, then retry with [ServerDraft.pinnedCertSha256] set to [sha256Fingerprint].
 */
class SelfSignedCertException(
    val sha256Fingerprint: String,
    val subject: String,
    val issuer: String,
    cause: Throwable,
) : SSLException(
    "Untrusted certificate for $subject (issuer=$issuer, sha256=$sha256Fingerprint)",
    cause,
)

/**
 * Raised when a server with an existing pinned certificate presents a different SHA-256
 * fingerprint. Connections must be rejected rather than silently re-pinned.
 */
class CertificatePinMismatchException(
    val expectedSha256Fingerprint: String,
    val actualSha256Fingerprint: String,
    val subject: String,
    cause: Throwable? = null,
) : SSLPeerUnverifiedException(
    "Pinned certificate fingerprint mismatch for $subject: expected=$expectedSha256Fingerprint, actual=$actualSha256Fingerprint",
) {
    init {
        if (cause != null) {
            initCause(cause)
        }
    }
}

/**
 * Raised when an `http://` server URL is used without [ServerDraft.allowInsecureHttp] enabled.
 */
class InsecureHttpNotAllowedException(
    val url: String,
) : IllegalArgumentException("Plaintext HTTP is not allowed unless allowInsecureHttp is enabled: $url")

/**
 * Raised when a server URL includes `?query` or `#fragment` components (for example, a web UI
 * login link such as `/app/#/login`).
 */
class InvalidServerUrlQueryOrFragmentException(
    val url: String,
) : IllegalArgumentException("Server URL must not contain query or fragment components: $url")

/**
 * Raised when a server's primary and fallback URLs resolve to duplicate endpoints.
 */
class DuplicateServerUrlsException(
    message: String = "Server URLs must be distinct",
) : IllegalArgumentException(message)

/**
 * Raised when two HTTPS endpoints targeting the same `host:port` configure incompatible TLS
 * pinning policies (for example, conflicting SHA-256 fingerprints or pinning mixed with system CA).
 */
class ConflictingCertificatePinException(
    val hostPort: String,
    message: String = "Conflicting certificate pin configured for $hostPort",
) : IllegalArgumentException(message)
