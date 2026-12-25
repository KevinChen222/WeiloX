package com.amplayer.navidrome.core.network

import com.amplayer.navidrome.core.model.ServerId
import javax.net.ssl.SSLException
import javax.net.ssl.SSLPeerUnverifiedException

class ServerIdentityConflictException(
    val serverId: ServerId,
    reason: String,
) : IllegalArgumentException("Server identity could not be confirmed for ${serverId.value}: $reason")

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
