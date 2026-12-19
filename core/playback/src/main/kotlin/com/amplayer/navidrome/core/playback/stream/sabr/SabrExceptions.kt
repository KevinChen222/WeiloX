package com.amplayer.navidrome.core.playback.stream.sabr

import com.amplayer.navidrome.core.source.PluginErrorCode
import java.io.IOException

internal enum class SabrErrorKind {
    INVALID_CONFIG,
    UNSUPPORTED_FORMAT,
    AUTH_DENIED,
    ACCESS_DENIED,
    STREAM_PROTECTION_DENIED,
    RATE_LIMITED,
    SESSION_EXPIRED,
    RELOAD_FAILED,
    REDIRECT_BLOCKED,
    PROTOCOL_ERROR,
    NO_PROGRESS,
    NETWORK_ERROR,
}

/**
 * Redacted SABR session failure carrying non-secret diagnostic context (correlation ID, stage,
 * HTTP status, protocol error code, and mapped [PluginErrorCode]). Never includes raw streaming
 * URLs, query parameters, request/response headers, cookies, tokens, or opaque configs.
 */
internal class SabrSessionException(
    val kind: SabrErrorKind,
    val correlationId: String,
    val stage: String,
    val httpStatus: Int? = null,
    val sabrErrorType: String? = null,
    val sabrErrorCode: Int? = null,
    val protectionStatus: Int? = null,
    val mappedPluginErrorCode: PluginErrorCode? = defaultPluginErrorCodeFor(kind),
    val isRetryable: Boolean = false,
    detail: String? = null,
    cause: Throwable? = null,
) : IOException(
    buildString {
        append("SABR[cid=").append(correlationId)
        append(" kind=").append(kind.name)
        append(" stage=").append(stage)
        if (httpStatus != null) append(" http=").append(httpStatus)
        if (!sabrErrorType.isNullOrBlank()) append(" sabrType=").append(sabrErrorType)
        if (sabrErrorCode != null) append(" sabrCode=").append(sabrErrorCode)
        if (protectionStatus != null) append(" protection=").append(protectionStatus)
        append(']')
        if (!detail.isNullOrBlank()) {
            append(": ").append(detail)
        }
    },
    cause,
) {
    companion object {
        internal fun defaultPluginErrorCodeFor(kind: SabrErrorKind): PluginErrorCode? = when (kind) {
            SabrErrorKind.INVALID_CONFIG -> PluginErrorCode.INVALID_RESPONSE
            SabrErrorKind.UNSUPPORTED_FORMAT -> PluginErrorCode.UNSUPPORTED
            SabrErrorKind.AUTH_DENIED -> null
            SabrErrorKind.ACCESS_DENIED -> null
            SabrErrorKind.STREAM_PROTECTION_DENIED -> PluginErrorCode.STREAM_PROTECTION_REQUIRED
            SabrErrorKind.RATE_LIMITED -> PluginErrorCode.RATE_LIMITED
            SabrErrorKind.SESSION_EXPIRED -> null
            SabrErrorKind.RELOAD_FAILED -> PluginErrorCode.UNAVAILABLE
            SabrErrorKind.REDIRECT_BLOCKED -> PluginErrorCode.UNAVAILABLE
            SabrErrorKind.PROTOCOL_ERROR -> PluginErrorCode.INVALID_RESPONSE
            SabrErrorKind.NO_PROGRESS -> PluginErrorCode.UNAVAILABLE
            SabrErrorKind.NETWORK_ERROR -> PluginErrorCode.NETWORK
        }
    }
}
