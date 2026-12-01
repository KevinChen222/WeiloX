package com.amplayer.navidrome.core.playback.lyrics

/**
 * Snapshot of live lyric context pushed to registered status bar / live-capsule sinks (M6.12).
 */
data class LiveLyricPayload(
    val lyricLine: String,
    val title: String? = null,
    val artist: String? = null,
    val isPlaying: Boolean = true,
)

/**
 * Open-Closed extensible sink for third-party / ROM status bar lyrics bridges
 * (Lyricon, SuperLyricApi, Lyric-Getter, Flyme Notification.ticker, OPPO ColorOS Fluid Cloud).
 */
interface StatusBarLyricsSink {
    val id: String

    fun onLyricUpdate(payload: LiveLyricPayload)

    fun onClear()
}
