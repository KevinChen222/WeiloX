package com.amplayer.navidrome.core.playback.stream.sabr

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.HostAccessDecision
import com.amplayer.navidrome.core.source.HostAllowlistMatcher
import com.amplayer.navidrome.core.source.PluginDiagnosticRedactor
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginLocalHelperUnavailableException
import com.amplayer.navidrome.core.source.PluginOutboundUrlGuard
import com.amplayer.navidrome.core.source.PluginRequestHeaderKind
import com.amplayer.navidrome.core.source.PluginSabrAudioFormat
import com.amplayer.navidrome.core.source.PluginSabrConfig
import com.amplayer.navidrome.core.source.PluginSourceException
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.StreamMediaFormat
import com.amplayer.navidrome.core.subsonic.PluginOutboundBlockedException
import java.io.EOFException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import java.util.Base64
import java.util.Locale
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal class ValidatedSabrContextEntry(
    val type: Int,
    val value: ByteArray,
    val sendByDefault: Boolean,
)

internal class ValidatedSabrLaunchConfig(
    val videoId: String,
    val streamingUrl: HttpUrl,
    val activeHeaders: Map<String, String>,
    val ustreamerConfigBytes: ByteArray,
    val poTokenBytes: ByteArray?,
    val initialPlaybackCookie: ByteArray?,
    val initialContexts: List<ValidatedSabrContextEntry>,
    val expiresAtMs: Long?,
    val durationMs: Long?,
    val clientInfoProto: SabrClientInfoProto,
    val audioFormats: List<PluginSabrAudioFormat>,
)

/**
 * Pure outbound security, config decoding, redirect header sanitization, and failure mapping
 * for a SABR playback session.
 *
 * Security invariants:
 * - Enforces HTTPS-only (with an explicit test-only loopback flag unreachable from production DI).
 * - Rejects URLs containing userinfo (`user:pass@`).
 * - Validates [PluginOutboundUrlGuard.checkUrlAccess] BEFORE mutating any session URL.
 * - Strips every header matching [PluginDiagnosticRedactor.isSensitiveHeader] on cross-origin
 *   redirects and regenerates domain-scoped headers via [PluginOutboundUrlGuard.resolveDeclarativeHeaders].
 */
internal class SabrOutboundSecurity(
    private val serverId: ServerId,
    private val correlationId: String,
    private val outboundUrlGuard: PluginOutboundUrlGuard = PluginOutboundUrlGuard.DEFAULT,
    private val allowLoopbackHttpForTests: Boolean = false,
) {
    fun validateLaunchConfig(
        resolved: ResolvedStreamMedia,
        stagePrefix: String,
        failureKindOnInvalid: SabrErrorKind = SabrErrorKind.INVALID_CONFIG,
    ): ValidatedSabrLaunchConfig {
        val sabr = resolved.sabr
        if (resolved.effectiveStreamFormat != StreamMediaFormat.SABR || sabr == null || resolved.drm != null) {
            throw SabrSessionException(
                kind = failureKindOnInvalid,
                correlationId = correlationId,
                stage = stagePrefix,
                detail = "Unsupported SABR configuration (format=${resolved.effectiveStreamFormat.wireKey}, drm=${resolved.drm != null})",
            )
        }
        val parsedUrl = validateOutboundUrl(
            rawUrl = resolved.uri,
            stage = "${stagePrefix}_url",
            isRedirect = false,
        )
        val ustreamerConfigBytes = decodeBoundedBase64(
            raw = sabr.videoPlaybackUstreamerConfigBase64,
            maxDecodedBytes = PluginSabrConfig.MAX_USTREAMER_CONFIG_DECODED_BYTES,
            fieldName = "ustreamerConfig",
        )
        val poTokenBytes = sabr.poTokenBase64?.let {
            decodeBoundedBase64(it, PluginSabrConfig.MAX_PO_TOKEN_DECODED_BYTES, "poToken")
        }
        val initialCookie = sabr.initialPlaybackCookieBase64?.let {
            decodeBoundedBase64(it, PluginSabrConfig.MAX_PLAYBACK_COOKIE_DECODED_BYTES, "playbackCookie")
        }
        val initialContexts = sabr.initialSabrContexts.map { entry ->
            ValidatedSabrContextEntry(
                type = entry.type,
                value = decodeBoundedBase64(
                    raw = entry.valueBase64,
                    maxDecodedBytes = PluginSabrConfig.MAX_SABR_CONTEXT_DECODED_BYTES,
                    fieldName = "sabrContext",
                ),
                sendByDefault = entry.sendByDefault,
            )
        }
        return ValidatedSabrLaunchConfig(
            videoId = sabr.videoId,
            streamingUrl = parsedUrl,
            activeHeaders = sanitizeInitialHeaders(resolved.headers),
            ustreamerConfigBytes = ustreamerConfigBytes,
            poTokenBytes = poTokenBytes,
            initialPlaybackCookie = initialCookie,
            initialContexts = initialContexts,
            expiresAtMs = resolved.expiresAtMs ?: parseExpireQueryParamMs(parsedUrl),
            durationMs = sabr.durationMs,
            clientInfoProto = SabrClientInfoProto(
                clientName = sabr.clientInfo.clientName,
                clientVersion = sabr.clientInfo.clientVersion,
                hl = sabr.clientInfo.hl,
                deviceMake = sabr.clientInfo.deviceMake,
                deviceModel = sabr.clientInfo.deviceModel,
                osName = sabr.clientInfo.osName,
                osVersion = sabr.clientInfo.osVersion,
            ),
            audioFormats = sabr.audioFormats,
        )
    }

    fun validateOutboundUrl(
        rawUrl: String,
        stage: String,
        isRedirect: Boolean,
    ): HttpUrl {
        val parsed = rawUrl.trim().toHttpUrlOrNull() ?: throw SabrSessionException(
            kind = if (isRedirect) SabrErrorKind.REDIRECT_BLOCKED else SabrErrorKind.INVALID_CONFIG,
            correlationId = correlationId,
            stage = stage,
            detail = "Invalid SABR URL syntax",
        )
        if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) {
            throw SabrSessionException(
                kind = if (isRedirect) SabrErrorKind.REDIRECT_BLOCKED else SabrErrorKind.INVALID_CONFIG,
                correlationId = correlationId,
                stage = stage,
                detail = "SABR URL must not contain userinfo",
            )
        }
        val scheme = parsed.scheme.lowercase(Locale.ROOT)
        val allowCleartextLoopback = allowLoopbackHttpForTests &&
            scheme == "http" &&
            HostAllowlistMatcher.isLoopbackHost(parsed.host)
        if (scheme != "https" && !allowCleartextLoopback) {
            throw SabrSessionException(
                kind = if (isRedirect) SabrErrorKind.REDIRECT_BLOCKED else SabrErrorKind.INVALID_CONFIG,
                correlationId = correlationId,
                stage = stage,
                detail = "SABR endpoint must use HTTPS",
            )
        }
        val decision = outboundUrlGuard.checkUrlAccess(
            serverId = serverId,
            scheme = parsed.scheme,
            host = parsed.host,
            port = parsed.port,
        )
        if (decision != HostAccessDecision.ALLOWED) {
            throw SabrSessionException(
                kind = SabrErrorKind.REDIRECT_BLOCKED,
                correlationId = correlationId,
                stage = stage,
                detail = "Outbound SABR URL blocked by network policy ($decision)",
                cause = PluginOutboundBlockedException(
                    serverId = serverId,
                    decision = decision,
                    message = "Outbound SABR URL blocked ($decision)",
                ),
            )
        }
        return parsed
    }

    fun buildRedirectHeaders(
        currentHeaders: Map<String, String>,
        sameOrigin: Boolean,
        targetUrl: String,
    ): Map<String, String> {
        if (sameOrigin) return currentHeaders
        val stripped = LinkedHashMap<String, String>()
        for ((k, v) in currentHeaders) {
            if (!PluginDiagnosticRedactor.isSensitiveHeader(k)) {
                stripped[k] = v
            }
        }
        val declarative = outboundUrlGuard.resolveDeclarativeHeaders(
            serverId = serverId,
            targetUrl = targetUrl,
            kind = PluginRequestHeaderKind.AUDIO,
        )
        for ((k, v) in declarative) {
            if (k.isNotBlank() && !k.equals(INTERNAL_SERVER_ID_HEADER, ignoreCase = true)) {
                stripped[k] = v
            }
        }
        return stripped
    }

    fun decodeBoundedBase64(
        raw: String,
        maxDecodedBytes: Int,
        fieldName: String,
    ): ByteArray {
        val normalized = buildString(raw.length) {
            for (ch in raw) {
                if (ch.isWhitespace()) continue
                when (ch) {
                    '-' -> append('+')
                    '_' -> append('/')
                    else -> append(ch)
                }
            }
        }
        if (normalized.isEmpty()) {
            throw SabrSessionException(
                kind = SabrErrorKind.INVALID_CONFIG,
                correlationId = correlationId,
                stage = "decode_$fieldName",
                detail = "Empty Base64 payload for $fieldName",
            )
        }
        val mod = normalized.length % 4
        if (mod == 1) {
            throw SabrSessionException(
                kind = SabrErrorKind.INVALID_CONFIG,
                correlationId = correlationId,
                stage = "decode_$fieldName",
                detail = "Malformed Base64 payload length for $fieldName",
            )
        }
        val padded = when (mod) {
            2 -> "$normalized=="
            3 -> "$normalized="
            else -> normalized
        }
        val decoded = try {
            Base64.getDecoder().decode(padded)
        } catch (e: IllegalArgumentException) {
            throw SabrSessionException(
                kind = SabrErrorKind.INVALID_CONFIG,
                correlationId = correlationId,
                stage = "decode_$fieldName",
                detail = "Malformed Base64 payload for $fieldName",
                cause = e,
            )
        }
        if (decoded.isEmpty() || decoded.size > maxDecodedBytes) {
            throw SabrSessionException(
                kind = SabrErrorKind.INVALID_CONFIG,
                correlationId = correlationId,
                stage = "decode_$fieldName",
                detail = "Decoded $fieldName size (${decoded.size}) outside 1..$maxDecodedBytes",
            )
        }
        return decoded
    }

    fun mapReloadFailure(error: Throwable): SabrSessionException {
        if (error is SabrSessionException) return error
        val pluginErr = generateSequence(error) { it.cause }.filterIsInstance<PluginSourceException>().firstOrNull()
        if (pluginErr != null) {
            val kind = when (pluginErr.code) {
                PluginErrorCode.AUTH_REQUIRED,
                PluginErrorCode.AUTH_EXPIRED,
                PluginErrorCode.VERIFICATION_REQUIRED,
                -> SabrErrorKind.AUTH_DENIED
                PluginErrorCode.STREAM_PROTECTION_REQUIRED -> SabrErrorKind.STREAM_PROTECTION_DENIED
                PluginErrorCode.RATE_LIMITED -> SabrErrorKind.RATE_LIMITED
                PluginErrorCode.UNSUPPORTED -> SabrErrorKind.UNSUPPORTED_FORMAT
                else -> SabrErrorKind.RELOAD_FAILED
            }
            return SabrSessionException(
                kind = kind,
                correlationId = correlationId,
                stage = "reload",
                httpStatus = pluginErr.httpStatus,
                mappedPluginErrorCode = pluginErr.code,
                detail = "SABR reload rejected by plugin (${pluginErr.code.name})",
                cause = pluginErr,
            )
        }
        return SabrSessionException(
            kind = SabrErrorKind.RELOAD_FAILED,
            correlationId = correlationId,
            stage = "reload",
            detail = "SABR reload failed (${error.javaClass.simpleName})",
            cause = error,
        )
    }

    fun mapFatalThrowable(error: Throwable, stage: String): SabrSessionException {
        if (error is SabrSessionException) return error
        val chain = generateSequence(error) { it.cause }.take(12).toList()
        if (chain.any { it is PluginOutboundBlockedException }) {
            return SabrSessionException(
                kind = SabrErrorKind.REDIRECT_BLOCKED,
                correlationId = correlationId,
                stage = stage,
                detail = "Outbound SABR request blocked by security policy",
                cause = error,
            )
        }
        if (chain.any { it is UmpParseException || it is SabrProtoDecodeException }) {
            return SabrSessionException(
                kind = SabrErrorKind.PROTOCOL_ERROR,
                correlationId = correlationId,
                stage = "ump_parse",
                detail = error.message ?: "Malformed SABR UMP/protobuf stream",
                cause = error,
            )
        }
        val pluginErr = chain.firstOrNull { it is PluginSourceException } as? PluginSourceException
        if (pluginErr != null) {
            return SabrSessionException(
                kind = SabrErrorKind.PROTOCOL_ERROR,
                correlationId = correlationId,
                stage = stage,
                mappedPluginErrorCode = pluginErr.code,
                detail = "Plugin error (${pluginErr.code.name})",
                cause = pluginErr,
            )
        }
        return SabrSessionException(
            kind = SabrErrorKind.NETWORK_ERROR,
            correlationId = correlationId,
            stage = stage,
            detail = "SABR transport failure (${error.javaClass.simpleName})",
            cause = error,
        )
    }

    companion object {
        internal const val INTERNAL_SERVER_ID_HEADER: String = "X-WeiloX-Internal-Server-Id"

        fun originKey(url: HttpUrl): String =
            "${url.scheme.lowercase(Locale.ROOT)}://${url.host.lowercase(Locale.ROOT)}:${url.port}"

        fun sanitizeInitialHeaders(headers: Map<String, String>): Map<String, String> {
            if (headers.isEmpty()) return emptyMap()
            val cleaned = LinkedHashMap<String, String>(headers.size)
            for ((k, v) in headers) {
                if (k.isBlank()) continue
                if (k.equals(INTERNAL_SERVER_ID_HEADER, ignoreCase = true)) continue
                cleaned[k] = v
            }
            return cleaned
        }

        fun parseExpireQueryParamMs(url: HttpUrl): Long? {
            val raw = url.queryParameter("expire")?.trim()?.toLongOrNull() ?: return null
            if (raw <= 0L) return null
            return raw * 1_000L
        }

        fun classifySabrErrorKind(err: SabrErrorProto): SabrErrorKind {
            val typeUpper = err.type.trim().uppercase(Locale.ROOT)
            return when {
                "AUTH" in typeUpper || "LOGIN" in typeUpper || "UNAUTHORIZED" in typeUpper -> SabrErrorKind.AUTH_DENIED
                "FORBIDDEN" in typeUpper || "ACCESS_DENIED" in typeUpper -> SabrErrorKind.ACCESS_DENIED
                "PROTECT" in typeUpper || "ATTEST" in typeUpper || "BOT" in typeUpper -> SabrErrorKind.STREAM_PROTECTION_DENIED
                "RATE" in typeUpper || "THROTTL" in typeUpper -> SabrErrorKind.RATE_LIMITED
                "EXPIRE" in typeUpper -> SabrErrorKind.SESSION_EXPIRED
                else -> SabrErrorKind.PROTOCOL_ERROR
            }
        }

        fun isRetryableTransportError(error: Throwable): Boolean {
            val chain = generateSequence(error) { it.cause }.take(12).toList()
            if (chain.any {
                    it is PluginOutboundBlockedException ||
                        it is PluginLocalHelperUnavailableException ||
                        it is PluginSourceException ||
                        it is UmpParseException ||
                        it is SabrProtoDecodeException ||
                        it is CertificateException ||
                        it is CertPathValidatorException ||
                        it is SSLPeerUnverifiedException
                }
            ) {
                return false
            }
            val hasTimeoutOrEof = chain.any {
                it is SocketTimeoutException || it is InterruptedIOException || it is EOFException
            }
            if (chain.any { it is SSLHandshakeException } && !hasTimeoutOrEof) {
                return false
            }
            return chain.any {
                it is SocketTimeoutException ||
                    it is ConnectException ||
                    it is UnknownHostException ||
                    it is NoRouteToHostException ||
                    it is SocketException ||
                    it is EOFException
            }
        }
    }
}
