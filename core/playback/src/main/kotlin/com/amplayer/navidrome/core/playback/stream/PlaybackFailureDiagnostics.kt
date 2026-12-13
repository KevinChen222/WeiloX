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
import com.amplayer.navidrome.core.playback.R
import com.amplayer.navidrome.core.playback.download.OfflineModeUnavailableException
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
    Log.w("PlaybackEngine", playbackFailureDetails(stage, error, format))
}

@UnstableApi
internal fun playbackFailureDetails(stage: String, error: Throwable, format: Format? = null): String {
    val playbackError = error as? PlaybackException
    val dataSourceError = error as? DataSourceException
    val code = playbackError?.errorCode ?: dataSourceError?.reason
    val codeName = code?.let(PlaybackException::getErrorCodeName)
    val chain = generateSequence(error) { it.cause }.take(12).toList()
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
    // Exception messages, stack traces and Format.toString() may include URLs or metadata.
    return "$stage phase=${phase.name} kind=$kind code=${code ?: "unknown"}(${codeName ?: "unknown"}) " +
        "cause=$causes$drmMeta format=${mime ?: "unknown"} sampleRate=${failedFormat?.sampleRate ?: -1} " +
        "channels=${failedFormat?.channelCount ?: -1}"
}

internal enum class PlaybackFailurePhase {
    PROVISIONING,
    LICENSE,
    HLS,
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
    DRM_SCHEME_UNSUPPORTED,
    DRM_LICENSE_DENIED,
    DRM_LICENSE_FAILED,
    NETWORK_OFFLINE,
    NETWORK_TLS,
    CONTAINER_PROBE_FAILED,
    DECODER_FAILED,
    PLUGIN_ERROR,
    OTHER,
}

@UnstableApi
internal fun classifyPlaybackPhase(error: Throwable): PlaybackFailurePhase {
    val chain = generateSequence(error) { it.cause }.take(12).toList()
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
    val chain = generateSequence(error) { it.cause }.take(12).toList()
    if (chain.any { it is PluginLocalHelperUnavailableException }) {
        return PlaybackFailureKind.LOCAL_HELPER_UNAVAILABLE
    }
    if (chain.any { it is OfflineModeUnavailableException }) {
        return PlaybackFailureKind.OFFLINE_UNAVAILABLE
    }

    val playbackError = error as? PlaybackException
    val code = playbackError?.errorCode
    val drmStage = chain.firstOrNull { it is DrmCallbackStageException } as? DrmCallbackStageException

    if (code == PlaybackException.ERROR_CODE_DRM_SCHEME_UNSUPPORTED ||
        chain.any { it is UnsupportedDrmException }
    ) {
        return PlaybackFailureKind.DRM_SCHEME_UNSUPPORTED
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

    if (chain.any { it is PluginSourceException }) {
        return PlaybackFailureKind.PLUGIN_ERROR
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
    val chain = generateSequence<Throwable>(this) { it.cause }.take(12).toList()
    val offlineErr = chain.firstOrNull { it is OfflineModeUnavailableException } as? OfflineModeUnavailableException
    if (offlineErr != null) {
        return offlineErr.message?.takeIf { it.isNotBlank() } ?: OfflineModeUnavailableException.DEFAULT_MESSAGE
    }
    if (chain.any { it is PluginLocalHelperUnavailableException }) {
        return PluginLocalHelperUnavailableException.localizedMessage(languageTag)
    }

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
    chain.any {
        it is SocketTimeoutException ||
            it is InterruptedIOException ||
            it is TimeoutCancellationException
    }

private fun hasNetworkUnreachableCause(chain: List<Throwable>): Boolean =
    chain.any {
        it is UnknownHostException ||
            it is ConnectException ||
            it is NoRouteToHostException ||
            it is SocketException
    }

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

private val DENIED_PLUGIN_ERROR_CODES: Set<PluginErrorCode> = setOf(
    PluginErrorCode.AUTH_REQUIRED,
    PluginErrorCode.AUTH_EXPIRED,
    PluginErrorCode.SETUP_REQUIRED,
)

private val MIME_TYPE = Regex("(?:audio|video|application)/[a-zA-Z0-9.+_-]{1,64}")
