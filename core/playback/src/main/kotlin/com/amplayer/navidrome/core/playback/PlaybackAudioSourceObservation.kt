package com.amplayer.navidrome.core.playback

/** One playlist item owns this tag. Conflicting opens leave its source quality unknown. */
internal class PlaybackAudioSourceObservation {
    @Volatile
    var isSourceOriginal: Boolean? = null
        private set

    @Volatile
    var routedToStream: Boolean? = null
        private set

    private var hasOpened = false

    @Synchronized
    fun onOpened(original: Boolean?, stream: Boolean) {
        isSourceOriginal = if (!hasOpened || isSourceOriginal == original) original else null
        routedToStream = if (!hasOpened || routedToStream == stream) stream else null
        hasOpened = true
    }
}
