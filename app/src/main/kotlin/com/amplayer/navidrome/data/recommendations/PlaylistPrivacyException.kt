package com.amplayer.navidrome.data.recommendations

/**
 * Thrown when a hidden recommendation playlist's private visibility cannot be confirmed or was
 * flipped public by the server. Any lock-back cleanup failure is retained as [cause].
 */
class PlaylistPrivacyException(
    val playlistId: String?,
    message: String,
    cause: Throwable? = null,
) : IllegalStateException(message, cause)
