package com.amplayer.navidrome.core.subsonic

import com.amplayer.navidrome.core.subsonic.network.SubsonicHttpStatusException

/**
 * [routeId] is the actual configured endpoint ID, meaningful only within the server ID and
 * configuration revision used for this call. It is not a URL or a prediction of the next route.
 * Discard results on a configuration/lifecycle change. [retryAfterMs] also applies to successes;
 * zero means stop this chain and use at least the caller's default cooldown.
 */
data class SubsonicRouteResult<out T>(
    val value: T,
    val routeId: String?,
    val retryAfterMs: Long? = null,
) {
    internal fun <R> map(transform: (T) -> R): SubsonicRouteResult<R> =
        SubsonicRouteResult(transform(value), routeId, retryAfterMs)
}

/** Explicit route-local capability failure. Never infer it from text, empty results or a missing ID. */
fun Throwable.unsupportedSubsonicRouteId(): String? = when (this) {
    is SubsonicApiException -> routeId?.takeIf {
        retryAfterMs == null && !isAuthenticationError && !isAuthorizationError &&
            code != SubsonicApiException.ERROR_TOKEN_AUTH_NOT_SUPPORTED &&
            code != SubsonicApiException.ERROR_NOT_FOUND &&
            (httpStatusCode == 501 || httpStatusCode == null &&
                (code == SubsonicApiException.ERROR_INCOMPATIBLE_CLIENT_PROTOCOL ||
                    code == SubsonicApiException.ERROR_INCOMPATIBLE_SERVER_PROTOCOL))
    }
    is SubsonicHttpStatusException -> routeId?.takeIf { retryAfterMs == null && statusCode == 501 }
    else -> null
}
