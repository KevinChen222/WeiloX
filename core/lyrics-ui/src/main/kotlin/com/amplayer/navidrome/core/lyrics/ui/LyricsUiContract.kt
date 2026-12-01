package com.amplayer.navidrome.core.lyrics.ui

/**
 * UI-layer constants governing lyrics timing-offset controls and share-card selection bounds.
 */
object LyricsUiContract {
    /** Minimum user-configurable per-song timing offset in milliseconds (-2.0s). */
    const val MIN_USER_OFFSET_MS: Long = -2_000L

    /** Maximum user-configurable per-song timing offset in milliseconds (+2.0s). */
    const val MAX_USER_OFFSET_MS: Long = 2_000L

    /** Step size for timing offset fine-tuning controls (0.1s). */
    const val OFFSET_STEP_MS: Long = 100L

    /** Maximum number of consecutive lyric lines selectable for a share card. */
    const val MAX_SHARE_LINES: Int = 6
}
