package com.amplayer.navidrome.ui.common

import android.content.Context
import com.amplayer.navidrome.R
import com.amplayer.navidrome.ui.menuStr
import com.amplayer.navidrome.ui.resolveMenuContext

private const val MAX_SONG_RATING_STARS = 5

/**
 * Formats a `1..5` rating as a 5-character star bar (e.g. `4 -> "★★★★☆"`), or an empty string
 * when unrated (`null` or outside `1..5`).
 */
internal fun formatSongRatingStars(rating: Int?): String {
    val active = rating?.takeIf { it in 1..MAX_SONG_RATING_STARS } ?: return ""
    return buildString(MAX_SONG_RATING_STARS) {
        repeat(active) { append('★') }
        repeat(MAX_SONG_RATING_STARS - active) { append('☆') }
    }
}

/**
 * Formats the context-menu subtitle for a song's current rating: `★★★★☆` when rated, or localized
 * `"Not Rated"` / `"未评分"` when unrated.
 */
internal fun formatSongRatingSubtitle(
    rating: Int?,
    context: Context? = null,
): String {
    val stars = formatSongRatingStars(rating)
    if (stars.isNotEmpty()) return stars
    val ctx = resolveMenuContext(context)
    return ctx.menuStr(R.string.song_rating_unrated, "Not Rated")
}

/**
 * Computes the next rating (`0..5`) when tapping [tappedStar] (`1..5`). Tapping the currently
 * active star clears the rating back to `0`.
 */
internal fun resolveNextSongRating(
    currentRating: Int?,
    tappedStar: Int,
): Int {
    val clamped = tappedStar.coerceIn(1, MAX_SONG_RATING_STARS)
    return if (currentRating == clamped) 0 else clamped
}
