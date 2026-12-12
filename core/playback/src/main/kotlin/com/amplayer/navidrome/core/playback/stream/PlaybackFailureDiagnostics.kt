package com.amplayer.navidrome.core.playback.stream

import android.util.Log
import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceException
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.source.UnrecognizedInputFormatException
import com.amplayer.navidrome.core.playback.download.OfflineModeUnavailableException
import com.amplayer.navidrome.core.source.PluginLocalHelperUnavailableException
import com.amplayer.navidrome.core.source.PluginSourceException
import java.util.Locale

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
    val causes = generateSequence(error) { it.cause }.take(8).joinToString(" -> ") { it.javaClass.simpleName }
    val failedFormat = (error as? ExoPlaybackException)?.rendererFormat ?: format
    val mime = failedFormat?.sampleMimeType?.takeIf { MIME_TYPE.matches(it) }
    val kind = classifyPlaybackFailure(error)
    // Exception messages, stack traces and Format.toString() may include URLs or metadata.
    return "$stage kind=$kind code=${code ?: "unknown"}(${codeName ?: "unknown"}) cause=$causes " +
        "format=${mime ?: "unknown"} sampleRate=${failedFormat?.sampleRate ?: -1} channels=${failedFormat?.channelCount ?: -1}"
}

internal enum class PlaybackFailureKind {
    LOCAL_HELPER_UNAVAILABLE,
    CONTAINER_PROBE_FAILED,
    DECODER_FAILED,
    PLUGIN_ERROR,
    OFFLINE_UNAVAILABLE,
    OTHER,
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
    if (chain.any { it is PluginSourceException }) {
        return PlaybackFailureKind.PLUGIN_ERROR
    }
    if (chain.any { it is UnrecognizedInputFormatException }) {
        return PlaybackFailureKind.CONTAINER_PROBE_FAILED
    }
    val playbackError = error as? PlaybackException
    if (playbackError != null) {
        val code = playbackError.errorCode
        if (code == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
            code == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED
        ) {
            return PlaybackFailureKind.CONTAINER_PROBE_FAILED
        }
        if (code in PlaybackException.ERROR_CODE_DECODER_INIT_FAILED..PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED) {
            return PlaybackFailureKind.DECODER_FAILED
        }
    }
    return PlaybackFailureKind.OTHER
}

@UnstableApi
internal fun PlaybackException.safePlaybackMessage(
    languageTag: String = Locale.getDefault().language,
): String {
    val chain = generateSequence<Throwable>(this) { it.cause }.take(12).toList()
    val offlineErr = chain.firstOrNull { it is OfflineModeUnavailableException } as? OfflineModeUnavailableException
    if (offlineErr != null) {
        return offlineErr.message?.takeIf { it.isNotBlank() } ?: OfflineModeUnavailableException.DEFAULT_MESSAGE
    }
    if (chain.any { it is PluginLocalHelperUnavailableException }) {
        return PluginLocalHelperUnavailableException.localizedMessage(languageTag)
    }
    val pluginError = chain.firstOrNull { it is PluginSourceException } as? PluginSourceException
    if (pluginError != null) {
        val sanitized = pluginError.message?.trim()?.takeIf {
            it.isNotEmpty() && !it.equals(pluginError.code.name, ignoreCase = true) && !it.contains("http://") && !it.contains("https://")
        }
        if (sanitized != null) return sanitized
    }
    return errorCodeName
}

private val MIME_TYPE = Regex("(?:audio|video|application)/[a-zA-Z0-9.+_-]{1,64}")
