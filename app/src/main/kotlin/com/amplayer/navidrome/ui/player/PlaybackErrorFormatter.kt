package com.amplayer.navidrome.ui.player

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.amplayer.navidrome.R

private val RAW_MEDIA3_ERROR_CODE_PATTERN = Regex("^ERROR_CODE_[A-Z0-9_]+$")

/**
 * Maps raw Media3 `PlaybackException` enum names (such as `ERROR_CODE_IO_UNSPECIFIED`) to
 * localized user-facing string resources. Returns `null` when [rawMessage] is already a
 * human-readable message that should be displayed as-is.
 */
@StringRes
internal fun resolvePlaybackErrorStringRes(rawMessage: String): Int? {
    val normalized = rawMessage.trim()
    if (normalized.isEmpty()) return null
    return when (normalized) {
        "ERROR_CODE_IO_FILE_NOT_FOUND" -> R.string.playback_banner_error_io_file_not_found
        "ERROR_CODE_IO_NO_PERMISSION" -> R.string.playback_banner_error_io_no_permission
        "ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE" -> R.string.playback_banner_error_io_read_range
        "ERROR_CODE_IO_NETWORK_CONNECTION_FAILED" -> R.string.playback_banner_error_network_failed
        "ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT",
        "ERROR_CODE_TIMEOUT",
        -> R.string.playback_banner_error_timeout
        "ERROR_CODE_IO_BAD_HTTP_STATUS",
        "ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE",
        "ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED",
        -> R.string.playback_banner_error_http_error
        "ERROR_CODE_IO_UNSPECIFIED" -> R.string.playback_banner_error_io_generic
        "ERROR_CODE_DSD_DST_UNSUPPORTED" -> R.string.playback_banner_error_dsd_dst_unsupported
        "ERROR_CODE_DSD_MALFORMED" -> R.string.playback_banner_error_dsd_malformed
        "ERROR_CODE_SACD_ENCRYPTED" -> R.string.playback_banner_error_sacd_encrypted
        "ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED",
        "ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED",
        -> R.string.playback_banner_error_format_unsupported
        "ERROR_CODE_PARSING_CONTAINER_MALFORMED",
        "ERROR_CODE_PARSING_MANIFEST_MALFORMED",
        -> R.string.playback_banner_error_format_malformed
        "ERROR_CODE_DECODER_INIT_FAILED",
        "ERROR_CODE_DECODER_QUERY_FAILED",
        "ERROR_CODE_DECODING_FAILED",
        "ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES",
        "ERROR_CODE_DECODING_FORMAT_UNSUPPORTED",
        "ERROR_CODE_DECODING_RESOURCES_RECLAIMED",
        -> R.string.playback_banner_error_decoder_failed
        "ERROR_CODE_AUDIO_TRACK_INIT_FAILED",
        "ERROR_CODE_AUDIO_TRACK_WRITE_FAILED",
        "ERROR_CODE_AUDIO_TRACK_OFFLOAD_WRITE_FAILED",
        "ERROR_CODE_AUDIO_TRACK_OFFLOAD_INIT_FAILED",
        -> R.string.playback_banner_error_audio_output_failed
        else -> when {
            normalized.startsWith("ERROR_CODE_DRM_") -> R.string.playback_banner_error_drm_failed
            normalized.startsWith("ERROR_CODE_IO_") -> R.string.playback_banner_error_io_generic
            normalized.startsWith("ERROR_CODE_PARSING_") -> R.string.playback_banner_error_format_malformed
            normalized.startsWith("ERROR_CODE_DECOD") -> R.string.playback_banner_error_decoder_failed
            normalized.startsWith("ERROR_CODE_AUDIO_TRACK_") -> R.string.playback_banner_error_audio_output_failed
            RAW_MEDIA3_ERROR_CODE_PATTERN.matches(normalized) -> R.string.playback_banner_error_generic
            else -> null
        }
    }
}

internal fun formatPlaybackErrorMessage(
    rawMessage: String,
    resolveString: (Int) -> String,
): String {
    val resId = resolvePlaybackErrorStringRes(rawMessage) ?: return rawMessage
    return resolveString(resId)
}

@Composable
internal fun formatPlaybackErrorMessage(rawMessage: String): String {
    val resId = resolvePlaybackErrorStringRes(rawMessage) ?: return rawMessage
    return stringResource(resId)
}
