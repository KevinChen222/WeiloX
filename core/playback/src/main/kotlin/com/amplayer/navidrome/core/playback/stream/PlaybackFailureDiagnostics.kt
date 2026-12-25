package com.amplayer.navidrome.core.playback.stream

import android.media.DeniedByServerException
import android.util.Log
import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceException
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.drm.UnsupportedDrmException
import androidx.media3.exoplayer.source.BehindLiveWindowException
import androidx.media3.exoplayer.source.UnrecognizedInputFormatException
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import com.amplayer.navidrome.core.playback.R
import com.amplayer.navidrome.core.playback.diagnostics.PlaybackDiagnosticsBridge
import com.amplayer.navidrome.core.playback.download.OfflineModeUnavailableException
import com.amplayer.navidrome.core.playback.media.dsd.DsdErrorClassifier
import com.amplayer.navidrome.core.playback.stream.drm.DrmNativeStageException
import com.amplayer.navidrome.core.playback.stream.drm.DrmOperationStage
import com.amplayer.navidrome.core.playback.stream.drm.MediaDrmErrorExtractor
import com.amplayer.navidrome.core.playback.stream.sabr.SabrErrorKind
import com.amplayer.navidrome.core.playback.stream.sabr.SabrSessionException
import com.amplayer.navidrome.core.source.PluginDiagnosticFailureSummary
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginLocalHelperUnavailableException
import com.amplayer.navidrome.core.source.PluginSourceException
import com.amplayer.navidrome.core.source.StreamMediaFormat
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import java.util.Locale
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlinx.coroutines.TimeoutCancellationException

internal typealias PlaybackStringResolver = (resId: Int, formatArgs: Array<out Any>) -> String

@UnstableApi
internal fun logPlaybackFailure(stage: String, error: Throwable, format: Format? = null) {
    if (DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_PLAYBACK)) PlaybackDiagnosticsBridge.recordFailureThrowable(error)
    Log.w("PlaybackEngine", playbackFailureDetails(stage, error, format))
}

@UnstableApi
internal fun playbackFailureDetails(stage: String, error: Throwable, format: Format? = null): String {
    val playbackError = error as? PlaybackException
    val dataSourceError = error as? DataSourceException
    val code = playbackError?.errorCode ?: dataSourceError?.reason
    val codeName = code?.let(PlaybackException::getErrorCodeName)
    val chain = MediaDrmErrorExtractor.walkCauseChain(error)
    val causes = chain.take(8).joinToString(" -> ") { it.javaClass.simpleName }
    val failedFormat = (error as? ExoPlaybackException)?.rendererFormat ?: format
    val mime = failedFormat?.sampleMimeType?.takeIf { MIME_TYPE.matches(it) }
    val kind = classifyPlaybackFailure(error)
    val phase = classifyPlaybackPhase(error)
    val drmStage = chain.firstOrNull { it is DrmCallbackStageException } as? DrmCallbackStageException
    val drmMeta = if (drmStage != null) {
        " netStage=${drmStage.networkStage.name} attempt=${drmStage.attempt} " +
            "elapsedMs=${drmStage.elapsedMs} httpStatus=${drmStage.httpStatusCode ?: "none"}"
    } else {
        ""
    }
    val drmNative = chain.firstOrNull { it is DrmNativeStageException } as? DrmNativeStageException
    val mediaDrmState = drmNative?.mediaDrmState ?: MediaDrmErrorExtractor.extract(error)
    val drmNativeMeta = buildString {
        if (drmNative != null) {
            append(" drmCid=").append(drmNative.correlationId)
            append(" drmStage=").append(drmNative.stage.wireName)
            append(" secLevel=").append(drmNative.sessionSecurityLevel.wireValue)
        }
        if (mediaDrmState != null) {
            append(' ').append(mediaDrmState.formatCompactDetails())
        }
    }
    val sabrErr = chain.firstOrNull { it is SabrSessionException } as? SabrSessionException
    val sabrMeta = if (sabrErr != null) {
        " sabrCid=${sabrErr.correlationId} sabrKind=${sabrErr.kind.name} sabrStage=${sabrErr.stage} " +
            "httpStatus=${sabrErr.httpStatus ?: "none"} sabrCode=${sabrErr.sabrErrorCode ?: "none"} " +
            "protection=${sabrErr.protectionStatus ?: "none"}"
    } else {
        ""
    }
    val adaptiveExpired = chain.firstOrNull { it is AdaptiveMediaUrlExpiredException } as? AdaptiveMediaUrlExpiredException
    val adaptiveMeta = if (adaptiveExpired != null) {
        " adaptiveFormat=${adaptiveExpired.streamFormat.wireKey} httpStatus=${adaptiveExpired.responseCode}"
    } else {
        ""
    }
    // Exception messages, stack traces and Format.toString() may include URLs or metadata.
    return "$stage phase=${phase.name} kind=$kind code=${code ?: "unknown"}(${codeName ?: "unknown"}) " +
        "cause=$causes$drmMeta$drmNativeMeta$sabrMeta$adaptiveMeta format=${mime ?: "unknown"} sampleRate=${failedFormat?.sampleRate ?: -1} " +
        "channels=${failedFormat?.channelCount ?: -1}"
}

@UnstableApi
internal fun buildPlaybackFailureDiagnosticSummary(
    error: Throwable,
    pluginId: String?,
    summaryMessage: String,
    timestampEpochMs: Long = System.currentTimeMillis(),
    recentSummary: PluginDiagnosticFailureSummary? = null,
): PluginDiagnosticFailureSummary {
    val chain = MediaDrmErrorExtractor.walkCauseChain(error)
    val playbackError = error as? PlaybackException
    val dataSourceError = error as? DataSourceException
    val code = playbackError?.errorCode ?: dataSourceError?.reason
    val codeName = code?.let(PlaybackException::getErrorCodeName)
    val phase = classifyPlaybackPhase(error)
    val kind = classifyPlaybackFailure(error)
    val drmNative = chain.firstOrNull { it is DrmNativeStageException } as? DrmNativeStageException
    val drmCallback = chain.firstOrNull { it is DrmCallbackStageException } as? DrmCallbackStageException
    val sabrErr = chain.firstOrNull { it is SabrSessionException } as? SabrSessionException
    val adaptiveExpired = chain.firstOrNull { it is AdaptiveMediaUrlExpiredException } as? AdaptiveMediaUrlExpiredException
    val mediaDrmState = drmNative?.mediaDrmState ?: MediaDrmErrorExtractor.extract(error)
    val isDrmPhase = phase == PlaybackFailurePhase.PROVISIONING || phase == PlaybackFailurePhase.LICENSE
    val carryOver = recentSummary?.takeIf {
        drmNative == null &&
            isDrmPhase &&
            it.pluginId == pluginId &&
            (timestampEpochMs - it.timestampEpochMs) in 0L..10_000L
    }
    val failureStage = drmNative?.stage?.wireName
        ?: drmCallback?.let {
            if (it.phase == DrmRequestPhase.PROVISIONING) {
                DrmOperationStage.PROVISION_HTTP.wireName
            } else {
                DrmOperationStage.LICENSE_HTTP.wireName
            }
        }
        ?: carryOver?.failureStage
        ?: sabrErr?.stage
        ?: adaptiveExpired?.let { "adaptive_${it.streamFormat.wireKey}_http_${it.responseCode}" }
    val frames = mediaDrmState?.redactedStackFrames
        ?.takeIf { it.isNotEmpty() }
        ?: carryOver?.redactedStackFrames?.takeIf { it.isNotEmpty() }
        ?: MediaDrmErrorExtractor.extractRedactedStackFrames(chain.lastOrNull() ?: error)
    return PluginDiagnosticFailureSummary(
        timestampEpochMs = timestampEpochMs,
        pluginId = pluginId,
        correlationId = drmNative?.correlationId ?: carryOver?.correlationId ?: sabrErr?.correlationId,
        phase = phase.name,
        failureKind = kind.name,
        media3ErrorCode = code,
        media3ErrorCodeName = codeName,
        drmScheme = drmNative?.scheme?.wireKey ?: carryOver?.drmScheme,
        sessionSecurityLevel = drmNative?.sessionSecurityLevel?.wireValue ?: carryOver?.sessionSecurityLevel,
        failureStage = failureStage,
        stageSequence = drmNative?.stageSequence?.takeIf { it.isNotEmpty() }
            ?: carryOver?.stageSequence.orEmpty(),
        mediaDrmDiagnosticInfo = mediaDrmState?.diagnosticInfo ?: carryOver?.mediaDrmDiagnosticInfo,
        mediaDrmErrorCode = mediaDrmState?.errorCode ?: carryOver?.mediaDrmErrorCode,
        mediaDrmVendorError = mediaDrmState?.vendorError ?: carryOver?.mediaDrmVendorError,
        mediaDrmOemError = mediaDrmState?.oemError ?: carryOver?.mediaDrmOemError,
        mediaDrmErrorContext = mediaDrmState?.errorContext ?: carryOver?.mediaDrmErrorContext,
        mediaDrmIsTransient = mediaDrmState?.isTransient ?: carryOver?.mediaDrmIsTransient,
        redactedStackFrames = frames,
        summaryMessage = summaryMessage,
    ).also { if (DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_PLAYBACK)) PlaybackDiagnosticsBridge.recordFailureSummary(it) }
}

internal enum class PlaybackFailurePhase {
    PROVISIONING,
    LICENSE,
    HLS,
    SABR,
    DECODER,
    SOURCE,
    OTHER,
}

internal enum class PlaybackFailureKind {
    LOCAL_HELPER_UNAVAILABLE,
    OFFLINE_UNAVAILABLE,
    DRM_PROVISIONING_TIMEOUT,
    DRM_PROVISIONING_NETWORK,
    DRM_PROVISIONING_TLS,
    DRM_PROVISIONING_FAILED,
    DRM_PROVISION_REQUEST_FAILED,
    DRM_PROVISION_RESPONSE_FAILED,
    DRM_SESSION_FAILED,
    DRM_SCHEME_UNSUPPORTED,
    DRM_LICENSE_DENIED,
    DRM_LICENSE_FAILED,
    SABR_STREAM_PROTECTION_DENIED,
    SABR_ACCESS_DENIED,
    SABR_SESSION_EXPIRED,
    SABR_PROTOCOL_ERROR,
    SABR_UNSUPPORTED_FORMAT,
    PLUGIN_AUTH_REQUIRED,
    PLUGIN_AUTH_EXPIRED,
    PLUGIN_VERIFICATION_REQUIRED,
    PLUGIN_SUBSCRIPTION_REQUIRED,
    PLUGIN_GEO_RESTRICTED,
    PLUGIN_RATE_LIMITED,
    HTTP_UNAUTHORIZED,
    HTTP_FORBIDDEN,
    HTTP_RATE_LIMITED,
    PLAYBACK_URL_EXPIRED,
    NETWORK_OFFLINE,
    NETWORK_TLS,
    CONTAINER_PROBE_FAILED,
    DECODER_FAILED,
    PLUGIN_ERROR,
    OTHER,
}

@UnstableApi
internal fun classifyPlaybackPluginErrorCode(error: Throwable): PluginErrorCode? {
    val chain = MediaDrmErrorExtractor.walkCauseChain(error)
    val pluginErr = chain.firstOrNull { it is PluginSourceException } as? PluginSourceException
    if (pluginErr != null) {
        return pluginErr.code
    }
    val sabrErr = chain.firstOrNull { it is SabrSessionException } as? SabrSessionException
    if (sabrErr != null) {
        return sabrErr.mappedPluginErrorCode
    }
    return null
}

@UnstableApi
internal fun classifyPlaybackPhase(error: Throwable): PlaybackFailurePhase {
    val chain = MediaDrmErrorExtractor.walkCauseChain(error)
    val drmNative = chain.firstOrNull { it is DrmNativeStageException } as? DrmNativeStageException
    if (drmNative != null) {
        return when (drmNative.stage) {
            DrmOperationStage.GET_PROVISION_REQUEST,
            DrmOperationStage.PROVISION_HTTP,
            DrmOperationStage.PROVIDE_PROVISION_RESPONSE,
            -> PlaybackFailurePhase.PROVISIONING
            else -> PlaybackFailurePhase.LICENSE
        }
    }
    val drmStage = chain.firstOrNull { it is DrmCallbackStageException } as? DrmCallbackStageException
    if (drmStage != null) {
        return when (drmStage.phase) {
            DrmRequestPhase.PROVISIONING -> PlaybackFailurePhase.PROVISIONING
            DrmRequestPhase.LICENSE -> PlaybackFailurePhase.LICENSE
        }
    }
    val playbackError = error as? PlaybackException
    val code = playbackError?.errorCode
    if (code == PlaybackException.ERROR_CODE_DRM_PROVISIONING_FAILED) {
        return PlaybackFailurePhase.PROVISIONING
    }
    if (code != null && code in PlaybackException.ERROR_CODE_DRM_UNSPECIFIED..PlaybackException.ERROR_CODE_DRM_LICENSE_EXPIRED) {
        return PlaybackFailurePhase.LICENSE
    }
    if (chain.any { it is UnsupportedDrmException || it is DeniedByServerException }) {
        return PlaybackFailurePhase.LICENSE
    }
    if (code != null && code in PlaybackException.ERROR_CODE_DECODER_INIT_FAILED..PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED) {
        return PlaybackFailurePhase.DECODER
    }
    if (chain.any { it is SabrSessionException }) {
        return PlaybackFailurePhase.SABR
    }
    val adaptiveExpired = chain.firstOrNull { it is AdaptiveMediaUrlExpiredException } as? AdaptiveMediaUrlExpiredException
    if (adaptiveExpired?.streamFormat == StreamMediaFormat.HLS ||
        chain.any { it is BehindLiveWindowException || it.javaClass.simpleName.contains("Hls", ignoreCase = true) }
    ) {
        return PlaybackFailurePhase.HLS
    }
    if (code != null && code in PlaybackException.ERROR_CODE_IO_UNSPECIFIED..PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED) {
        return PlaybackFailurePhase.SOURCE
    }
    if (error is DataSourceException) {
        return PlaybackFailurePhase.SOURCE
    }
    return PlaybackFailurePhase.OTHER
}

@UnstableApi
internal fun classifyPlaybackFailure(error: Throwable): PlaybackFailureKind {
    val chain = MediaDrmErrorExtractor.walkCauseChain(error)
    if (chain.any { it is PluginLocalHelperUnavailableException }) {
        return PlaybackFailureKind.LOCAL_HELPER_UNAVAILABLE
    }
    if (chain.any { it is OfflineModeUnavailableException }) {
        return PlaybackFailureKind.OFFLINE_UNAVAILABLE
    }

    val playbackError = error as? PlaybackException
    val code = playbackError?.errorCode
    val drmStage = chain.firstOrNull { it is DrmCallbackStageException } as? DrmCallbackStageException
    val drmNative = chain.firstOrNull { it is DrmNativeStageException } as? DrmNativeStageException

    if (code == PlaybackException.ERROR_CODE_DRM_SCHEME_UNSUPPORTED ||
        chain.any { it is UnsupportedDrmException }
    ) {
        return PlaybackFailureKind.DRM_SCHEME_UNSUPPORTED
    }

    // Explicit native MediaDrm stage metadata always takes precedence over outer Media3 codes
    // (such as 6002 or 1004); never infer stage from bare 1004 or bare exception types alone.
    if (drmNative != null) {
        return when (drmNative.stage) {
            DrmOperationStage.GET_PROVISION_REQUEST -> PlaybackFailureKind.DRM_PROVISION_REQUEST_FAILED
            DrmOperationStage.PROVIDE_PROVISION_RESPONSE -> PlaybackFailureKind.DRM_PROVISION_RESPONSE_FAILED
            DrmOperationStage.PROVIDE_KEY_RESPONSE -> if (chain.any { it is DeniedByServerException }) {
                PlaybackFailureKind.DRM_LICENSE_DENIED
            } else {
                PlaybackFailureKind.DRM_SESSION_FAILED
            }
            DrmOperationStage.OPEN_SESSION,
            DrmOperationStage.GET_KEY_REQUEST,
            DrmOperationStage.CREATE_CRYPTO_CONFIG,
            DrmOperationStage.INIT_DRM,
            DrmOperationStage.CLOSE_SESSION,
            DrmOperationStage.RELEASE,
            -> PlaybackFailureKind.DRM_SESSION_FAILED
            DrmOperationStage.PROVISION_HTTP -> PlaybackFailureKind.DRM_PROVISIONING_FAILED
            DrmOperationStage.LICENSE_HTTP -> PlaybackFailureKind.DRM_LICENSE_FAILED
        }
    }

    if (code == PlaybackException.ERROR_CODE_DRM_PROVISIONING_FAILED ||
        drmStage?.phase == DrmRequestPhase.PROVISIONING
    ) {
        return when {
            hasTlsCertificateCause(chain) -> PlaybackFailureKind.DRM_PROVISIONING_TLS
            hasTimeoutCause(chain) -> PlaybackFailureKind.DRM_PROVISIONING_TIMEOUT
            hasNetworkUnreachableCause(chain) -> PlaybackFailureKind.DRM_PROVISIONING_NETWORK
            else -> PlaybackFailureKind.DRM_PROVISIONING_FAILED
        }
    }

    val isDrmLicenseError = drmStage?.phase == DrmRequestPhase.LICENSE ||
        code == PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED ||
        code == PlaybackException.ERROR_CODE_DRM_DISALLOWED_OPERATION ||
        code == PlaybackException.ERROR_CODE_DRM_DEVICE_REVOKED ||
        code == PlaybackException.ERROR_CODE_DRM_LICENSE_EXPIRED ||
        code == PlaybackException.ERROR_CODE_DRM_SYSTEM_ERROR ||
        code == PlaybackException.ERROR_CODE_DRM_CONTENT_ERROR ||
        code == PlaybackException.ERROR_CODE_DRM_UNSPECIFIED ||
        chain.any { it is DeniedByServerException }

    if (isDrmLicenseError) {
        val pluginError = chain.firstOrNull { it is PluginSourceException } as? PluginSourceException
        val isDenied = code == PlaybackException.ERROR_CODE_DRM_DISALLOWED_OPERATION ||
            code == PlaybackException.ERROR_CODE_DRM_DEVICE_REVOKED ||
            code == PlaybackException.ERROR_CODE_DRM_LICENSE_EXPIRED ||
            drmStage?.httpStatusCode == 401 ||
            drmStage?.httpStatusCode == 403 ||
            chain.any { it is DeniedByServerException } ||
            pluginError?.code in DENIED_PLUGIN_ERROR_CODES
        return if (isDenied) {
            PlaybackFailureKind.DRM_LICENSE_DENIED
        } else {
            PlaybackFailureKind.DRM_LICENSE_FAILED
        }
    }

    val sabrError = chain.firstOrNull { it is SabrSessionException } as? SabrSessionException
    if (sabrError != null) {
        val nestedPlugin = chain.firstOrNull { it is PluginSourceException } as? PluginSourceException
        if (nestedPlugin != null) {
            return classifyPluginErrorCode(nestedPlugin.code)
        }
        return when (sabrError.kind) {
            SabrErrorKind.STREAM_PROTECTION_DENIED -> PlaybackFailureKind.SABR_STREAM_PROTECTION_DENIED
            SabrErrorKind.ACCESS_DENIED -> PlaybackFailureKind.SABR_ACCESS_DENIED
            SabrErrorKind.AUTH_DENIED -> PlaybackFailureKind.HTTP_UNAUTHORIZED
            SabrErrorKind.SESSION_EXPIRED -> PlaybackFailureKind.SABR_SESSION_EXPIRED
            SabrErrorKind.RATE_LIMITED -> PlaybackFailureKind.HTTP_RATE_LIMITED
            SabrErrorKind.UNSUPPORTED_FORMAT -> PlaybackFailureKind.SABR_UNSUPPORTED_FORMAT
            SabrErrorKind.NETWORK_ERROR -> when {
                hasTlsCertificateCause(chain) -> PlaybackFailureKind.NETWORK_TLS
                hasNetworkUnreachableCause(chain) -> PlaybackFailureKind.NETWORK_OFFLINE
                else -> PlaybackFailureKind.SABR_PROTOCOL_ERROR
            }
            SabrErrorKind.INVALID_CONFIG,
            SabrErrorKind.RELOAD_FAILED,
            SabrErrorKind.REDIRECT_BLOCKED,
            SabrErrorKind.PROTOCOL_ERROR,
            SabrErrorKind.NO_PROGRESS,
            -> PlaybackFailureKind.SABR_PROTOCOL_ERROR
        }
    }

    val pluginError = chain.firstOrNull { it is PluginSourceException } as? PluginSourceException
    if (pluginError != null) {
        return classifyPluginErrorCode(pluginError.code)
    }
    val adaptiveExpired = chain.firstOrNull { it is AdaptiveMediaUrlExpiredException } as? AdaptiveMediaUrlExpiredException
    if (adaptiveExpired != null) {
        return if (adaptiveExpired.responseCode == 403) {
            PlaybackFailureKind.HTTP_FORBIDDEN
        } else {
            PlaybackFailureKind.PLAYBACK_URL_EXPIRED
        }
    }
    if (chain.any { it is UnrecognizedInputFormatException }) {
        return PlaybackFailureKind.CONTAINER_PROBE_FAILED
    }
    if (code != null) {
        if (code == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
            code == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED
        ) {
            return PlaybackFailureKind.CONTAINER_PROBE_FAILED
        }
        if (code in PlaybackException.ERROR_CODE_DECODER_INIT_FAILED..PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED) {
            return PlaybackFailureKind.DECODER_FAILED
        }
    }
    if (hasTlsCertificateCause(chain)) {
        return PlaybackFailureKind.NETWORK_TLS
    }
    if (code == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
        hasNetworkUnreachableCause(chain)
    ) {
        return PlaybackFailureKind.NETWORK_OFFLINE
    }
    return PlaybackFailureKind.OTHER
}

@UnstableApi
internal fun PlaybackException.safePlaybackMessage(
    languageTag: String = Locale.getDefault().language,
    resolveString: PlaybackStringResolver? = null,
): String {
    val chain = MediaDrmErrorExtractor.walkCauseChain(this)
    (chain.firstOrNull { it is OfflineModeUnavailableException } as? OfflineModeUnavailableException)?.let {
        return it.message?.takeIf(String::isNotBlank) ?: OfflineModeUnavailableException.DEFAULT_MESSAGE
    }
    if (chain.any { it is PluginLocalHelperUnavailableException }) return PluginLocalHelperUnavailableException.localizedMessage(languageTag)
    DsdErrorClassifier.classifyCauseChain(chain)?.let { return it }

    fun text(resId: Int, fallback: String, vararg args: Any): String =
        resolveString?.let { resolver ->
            runCatching { resolver(resId, args) }.getOrNull()?.takeIf { it.isNotBlank() }
        } ?: fallback

    return when (classifyPlaybackFailure(this)) {
        PlaybackFailureKind.DRM_PROVISIONING_TIMEOUT -> text(
            R.string.playback_error_drm_provisioning_timeout,
            "Device DRM verification timed out. Switch networks and retry (6002).",
        )
        PlaybackFailureKind.DRM_PROVISIONING_NETWORK -> text(
            R.string.playback_error_drm_provisioning_network,
            "Network unavailable for device DRM verification. Check your connection and retry (6002).",
        )
        PlaybackFailureKind.DRM_PROVISIONING_TLS -> text(
            R.string.playback_error_drm_provisioning_tls,
            "Secure connection certificate check failed during device DRM verification. Check system time or network and retry (6002).",
        )
        PlaybackFailureKind.DRM_PROVISIONING_FAILED -> text(
            R.string.playback_error_drm_provisioning_failed,
            "Device DRM verification failed. Switch networks or retry later (6002).",
        )
        PlaybackFailureKind.DRM_PROVISION_REQUEST_FAILED -> text(
            R.string.playback_error_drm_provision_request_failed,
            "Device DRM module failed to create an activation request. Restart the device or retry later.",
        )
        PlaybackFailureKind.DRM_PROVISION_RESPONSE_FAILED -> text(
            R.string.playback_error_drm_provision_response_failed,
            "Device DRM module could not apply the activation response. Check device integrity or retry later.",
        )
        PlaybackFailureKind.DRM_SESSION_FAILED -> text(
            R.string.playback_error_drm_session_failed,
            "Device DRM session initialization failed ($errorCode). Please retry playback.",
            errorCode,
        )
        PlaybackFailureKind.DRM_SCHEME_UNSUPPORTED -> text(
            R.string.playback_error_drm_scheme_unsupported,
            "This device does not support the DRM scheme required for this track ($errorCode).",
            errorCode,
        )
        PlaybackFailureKind.DRM_LICENSE_DENIED -> text(
            R.string.playback_error_drm_license_denied,
            "Track DRM authorization was denied. Check account access and retry ($errorCode).",
            errorCode,
        )
        PlaybackFailureKind.DRM_LICENSE_FAILED -> text(
            R.string.playback_error_drm_license_failed,
            "Failed to acquire track DRM license. Please retry later ($errorCode).",
            errorCode,
        )
        PlaybackFailureKind.SABR_STREAM_PROTECTION_DENIED -> text(
            R.string.playback_error_sabr_stream_protection,
            "Playback was rejected by upstream stream protection. Re-sign in or retry later.",
        )
        PlaybackFailureKind.SABR_ACCESS_DENIED -> text(
            R.string.playback_error_sabr_access_denied,
            "The media server rejected this playback request. Please try again later.",
        )
        PlaybackFailureKind.SABR_SESSION_EXPIRED -> text(
            R.string.playback_error_sabr_session_expired,
            "Streaming session expired. Please retry playback.",
        )
        PlaybackFailureKind.SABR_PROTOCOL_ERROR -> text(
            R.string.playback_error_sabr_protocol_failed,
            "Failed to stream adaptive audio from this source. Please retry.",
        )
        PlaybackFailureKind.SABR_UNSUPPORTED_FORMAT -> text(
            R.string.playback_error_sabr_unsupported_format,
            "No supported audio format is available for this track.",
        )
        PlaybackFailureKind.PLUGIN_AUTH_REQUIRED -> text(
            R.string.playback_error_plugin_auth_required,
            "Sign in to this plugin source to play this track.",
        )
        PlaybackFailureKind.PLUGIN_AUTH_EXPIRED -> text(
            R.string.playback_error_plugin_auth_expired,
            "Your plugin sign-in session expired. Please sign in again.",
        )
        PlaybackFailureKind.PLUGIN_VERIFICATION_REQUIRED -> text(
            R.string.playback_error_plugin_verification_required,
            "Additional account verification is required by this source. Open sign-in to verify.",
        )
        PlaybackFailureKind.PLUGIN_SUBSCRIPTION_REQUIRED -> text(
            R.string.playback_error_plugin_subscription_required,
            "This track requires an eligible subscription on this source.",
        )
        PlaybackFailureKind.PLUGIN_GEO_RESTRICTED -> text(
            R.string.playback_error_plugin_geo_restricted,
            "This track is not available in your current region.",
        )
        PlaybackFailureKind.PLUGIN_RATE_LIMITED -> text(
            R.string.playback_error_plugin_rate_limited,
            "Too many requests to this source. Please wait a moment and retry.",
        )
        PlaybackFailureKind.HTTP_UNAUTHORIZED -> text(
            R.string.playback_error_http_unauthorized,
            "The media server did not authorize this playback request (HTTP 401). Please retry later.",
        )
        PlaybackFailureKind.HTTP_FORBIDDEN -> text(
            R.string.playback_error_http_forbidden,
            "Audio stream request was rejected by upstream (HTTP 403). Please retry or re-sign in.",
        )
        PlaybackFailureKind.HTTP_RATE_LIMITED -> text(
            R.string.playback_error_http_rate_limited,
            "The media server is rate limiting playback requests. Please wait a moment and retry.",
        )
        PlaybackFailureKind.PLAYBACK_URL_EXPIRED -> {
            val statusCode = (chain.firstOrNull { it is AdaptiveMediaUrlExpiredException } as? AdaptiveMediaUrlExpiredException)
                ?.responseCode
                ?: 410
            text(
                R.string.playback_error_stream_url_expired,
                "Audio stream link expired (HTTP $statusCode). Please retry playback.",
                statusCode,
            )
        }
        PlaybackFailureKind.NETWORK_TLS -> text(
            R.string.playback_error_network_tls,
            "Secure connection certificate check failed. Check system time or network and retry ($errorCode).",
            errorCode,
        )
        PlaybackFailureKind.NETWORK_OFFLINE -> text(
            R.string.playback_error_network_offline,
            "Network connection unavailable. Check your connection and retry ($errorCode).",
            errorCode,
        )
        PlaybackFailureKind.PLUGIN_ERROR -> {
            val pluginError = chain.firstOrNull { it is PluginSourceException } as? PluginSourceException
            val sanitized = pluginError?.message?.trim()?.takeIf {
                it.isNotEmpty() &&
                    !it.equals(pluginError.code.name, ignoreCase = true) &&
                    !it.contains("http://") &&
                    !it.contains("https://")
            }
            sanitized ?: errorCodeName
        }
        else -> errorCodeName
    }
}

private fun hasTimeoutCause(chain: List<Throwable>): Boolean =
    chain.any { it is SocketTimeoutException || it is InterruptedIOException || it is TimeoutCancellationException }

private fun hasNetworkUnreachableCause(chain: List<Throwable>): Boolean =
    chain.any { it is UnknownHostException || it is ConnectException || it is NoRouteToHostException || it is SocketException }

private fun hasTlsCertificateCause(chain: List<Throwable>): Boolean {
    if (chain.any {
            it is CertificateException ||
                it is CertPathValidatorException ||
                it is SSLPeerUnverifiedException
        }
    ) {
        return true
    }
    if (hasTimeoutCause(chain)) return false
    return chain.any { it is SSLHandshakeException || it is SSLException }
}

private fun classifyPluginErrorCode(code: PluginErrorCode): PlaybackFailureKind = when (code) {
    PluginErrorCode.AUTH_REQUIRED -> PlaybackFailureKind.PLUGIN_AUTH_REQUIRED
    PluginErrorCode.AUTH_EXPIRED -> PlaybackFailureKind.PLUGIN_AUTH_EXPIRED
    PluginErrorCode.VERIFICATION_REQUIRED -> PlaybackFailureKind.PLUGIN_VERIFICATION_REQUIRED
    PluginErrorCode.SUBSCRIPTION_REQUIRED -> PlaybackFailureKind.PLUGIN_SUBSCRIPTION_REQUIRED
    PluginErrorCode.GEO_RESTRICTED -> PlaybackFailureKind.PLUGIN_GEO_RESTRICTED
    PluginErrorCode.RATE_LIMITED -> PlaybackFailureKind.PLUGIN_RATE_LIMITED
    PluginErrorCode.STREAM_PROTECTION_REQUIRED -> PlaybackFailureKind.SABR_STREAM_PROTECTION_DENIED
    else -> PlaybackFailureKind.PLUGIN_ERROR
}

private val DENIED_PLUGIN_ERROR_CODES: Set<PluginErrorCode> = setOf(
    PluginErrorCode.AUTH_REQUIRED,
    PluginErrorCode.AUTH_EXPIRED,
    PluginErrorCode.VERIFICATION_REQUIRED,
    PluginErrorCode.SETUP_REQUIRED,
)

private val MIME_TYPE = Regex("(?:audio|video|application)/[a-zA-Z0-9.+_-]{1,64}")
