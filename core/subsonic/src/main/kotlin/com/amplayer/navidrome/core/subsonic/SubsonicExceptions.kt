package com.amplayer.navidrome.core.subsonic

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

/** No remote create was attempted. The caller can offer creation on this device. */
class PrivatePlaylistCreationUnsupportedException :
    UnsupportedOperationException("Private playlist creation is unavailable on this server")

/** The remote playlist's privacy could not be confirmed. A cleanup failure is retained as the cause. */
class PlaylistPrivacyException(
    val playlistId: String?,
    message: String,
    cause: Throwable? = null,
) : IllegalStateException(message, cause)
