package com.amplayer.navidrome.core.playback

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import androidx.media3.exoplayer.ExoPlaybackException
import com.amplayer.navidrome.core.playback.cache.PlaybackStreamRequest

internal const val MEDIA_CODEC_AUDIO_RENDERER = "MediaCodecAudioRenderer"
internal const val FFMPEG_AUDIO_RENDERER = "FfmpegAudioRenderer"

/** Written on the application looper and read by the playback thread's track selector. */
@UnstableApi
internal class AudioDecoderRetryState {
    private data class Attempt(val queueItemId: String, val format: Format)

    @Volatile
    private var attempt: Attempt? = null

    fun formatFor(queueItemId: String): Format? = attempt?.takeIf { it.queueItemId == queueItemId }?.format

    fun tryBegin(queueItemId: String, format: Format): Boolean {
        if (attempt?.queueItemId == queueItemId) return false
        attempt = Attempt(queueItemId, format)
        return true
    }

    fun onCurrentItem(queueItemId: String?) {
        if (attempt?.queueItemId != queueItemId) attempt = null
    }
}

@UnstableApi
internal fun PlaybackException.ffmpegRetryFormat(): Format? {
    val error = this as? ExoPlaybackException ?: return null
    if (error.suppressed.filterIsInstance<ExoPlaybackException>().any {
            !isRetryableAudioDecoderError(it.type, it.rendererName, it.errorCode)
        }
    ) return null
    return resolveFfmpegRetryFormat(error.type, error.rendererName, error.errorCode, error.rendererFormat, ::ffmpegSupportsMime)
}

@UnstableApi
internal fun resolveFfmpegRetryFormat(
    type: Int,
    rendererName: String?,
    errorCode: Int,
    format: Format?,
    supportsMime: (String) -> Boolean,
): Format? {
    if (!isRetryableAudioDecoderError(type, rendererName, errorCode) || format == null) return null
    if (format.drmInitData != null || format.cryptoType != C.CRYPTO_TYPE_NONE) return null
    return format.takeIf { it.sampleMimeType?.let(supportsMime) == true }
}

@UnstableApi
private fun isRetryableAudioDecoderError(type: Int, rendererName: String?, errorCode: Int): Boolean =
    type == ExoPlaybackException.TYPE_RENDERER && rendererName == MEDIA_CODEC_AUDIO_RENDERER &&
        when (errorCode) {
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED -> true
            else -> false
        }

private fun ffmpegSupportsMime(mime: String): Boolean = try {
    FfmpegLibrary.isAvailable() && FfmpegLibrary.supportsFormat(mime)
} catch (_: LinkageError) {
    false
}

internal data class AudioDecoderRetryPosition(val playerPositionMs: Long, val newTimeOffsetSec: Int? = null)

internal fun audioDecoderRetryPosition(
    playerPositionMs: Long,
    request: PlaybackStreamRequest?,
    routedToStream: Boolean,
    supportsTranscodeOffset: Boolean,
): AudioDecoderRetryPosition {
    val relativePositionMs = playerPositionMs.coerceAtLeast(0L)
    if (request == null || !routedToStream || request.transcodeProfile.isOriginalStream ||
        (!supportsTranscodeOffset && !request.isOffsetStream)
    ) return AudioDecoderRetryPosition(relativePositionMs)

    val oldOffsetSec = request.timeOffsetSec ?: 0
    val absolutePositionMs = oldOffsetSec.toLong() * 1_000L + relativePositionMs
    val offsetSec = (absolutePositionMs / 1_000L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    if (offsetSec == oldOffsetSec) return AudioDecoderRetryPosition(relativePositionMs)
    return AudioDecoderRetryPosition(absolutePositionMs - offsetSec.toLong() * 1_000L, offsetSec)
}
