package com.amplayer.navidrome.core.lyrics.ui

import androidx.compose.runtime.Immutable
import com.amplayer.navidrome.core.model.LyricsTrack
import com.amplayer.navidrome.core.model.Song

/**
 * Immutable UI state snapshot consumed by [NowPlayingLyricsSlot] and host Now Playing chrome.
 */
@Immutable
data class LyricsUiState(
    val song: Song? = null,
    val track: LyricsTrack? = null,
    val userOffsetMs: Long = 0L,
    val isLoading: Boolean = false,
    val showTranslation: Boolean = true,
    val showRomanization: Boolean = false,
    val inactiveLineBlurEnabled: Boolean = true,
    val keepScreenOn: Boolean = false,
)
