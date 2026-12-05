package com.amplayer.navidrome.core.playback.lyrics

import com.amplayer.navidrome.core.model.LyricsTrack
import com.amplayer.navidrome.core.model.Song
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/**
 * Playback-layer snapshot of resolved lyrics for the active [Song].
 *
 * Kept UI-free and decoupled from `:core:lyrics` so `:core:playback` observes lyrics across
 * background/screen-off sessions without depending on the lyrics module or Compose.
 */
data class ExternalLyricsSnapshot(
    val track: LyricsTrack? = null,
    val userOffsetMs: Long = 0L,
    val showTranslation: Boolean = true,
)

/**
 * Application-scoped bridge implemented by `:app` to feed `:core:playback` with cached or
 * asynchronously loaded lyrics for platform metadata (e.g. ColorOS Fluid Cloud & Lockscreen).
 */
interface ExternalLyricsSource {
    fun observeLyrics(song: Song, allowOnline: Boolean): Flow<ExternalLyricsSnapshot>
}

/** Default no-op implementation used when no lyrics source is bound (e.g. isolated engine tests). */
object NoOpExternalLyricsSource : ExternalLyricsSource {
    override fun observeLyrics(song: Song, allowOnline: Boolean): Flow<ExternalLyricsSnapshot> = emptyFlow()
}
