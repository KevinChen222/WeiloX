package com.amplayer.navidrome.core.lyrics

/**
 * Core lyrics data/parser module constants (pure Kotlin, zero UI dependency).
 */
object LyricsModuleContract {
    /** Minimum leading intro silence (ms) before the first lyric line to inject interlude dots. */
    const val INTERLUDE_THRESHOLD_MS: Long = 5_000L

    /** Minimum silence gap (ms) between consecutive lyric lines to inject interlude dots. */
    const val INTERLUDE_GAP_THRESHOLD_MS: Long = 6_000L

    /** Minimum user-configurable per-song timing offset in milliseconds (-2.0s). */
    const val MIN_USER_OFFSET_MS: Long = -2_000L

    /** Maximum user-configurable per-song timing offset in milliseconds (+2.0s). */
    const val MAX_USER_OFFSET_MS: Long = 2_000L

    /** Step size for timing offset fine-tuning controls (0.1s). */
    const val OFFSET_STEP_MS: Long = 100L

    /** Maximum number of consecutive lyric lines selectable for a share card. */
    const val MAX_SHARE_LINES: Int = 6
}
