package com.amplayer.navidrome.core.playback.stream

import android.util.Log
import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceException
import androidx.media3.exoplayer.ExoPlaybackException
import com.amplayer.navidrome.core.playback.download.OfflineModeUnavailableException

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
    // Exception messages, stack traces and Format.toString() may include URLs or metadata.
    return "$stage code=${code ?: "unknown"}(${codeName ?: "unknown"}) cause=$causes " +
        "format=${mime ?: "unknown"} sampleRate=${failedFormat?.sampleRate ?: -1} channels=${failedFormat?.channelCount ?: -1}"
}

internal fun PlaybackException.safePlaybackMessage(): String =
    if (generateSequence<Throwable>(this) { it.cause }.take(8).any { it is OfflineModeUnavailableException }) {
        OfflineModeUnavailableException.DEFAULT_MESSAGE
    } else {
        errorCodeName
    }

private val MIME_TYPE = Regex("(?:audio|video|application)/[a-zA-Z0-9.+_-]{1,64}")
