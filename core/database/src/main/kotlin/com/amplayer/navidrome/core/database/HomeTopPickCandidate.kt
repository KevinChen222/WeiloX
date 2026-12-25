package com.amplayer.navidrome.core.database

import com.amplayer.navidrome.core.model.Album

/**
 * Aggregated Room album record and listening/rating signals used for real-time Home
 * "Top Picks for You" multi-dimensional scoring without auxiliary recommendation tables.
 */
data class HomeTopPickAlbumCandidate(
    val album: Album,
    val ratedSongCount: Int = 0,
    val ratingSum: Int = 0,
    val highRatedSongCount: Int = 0,
    val lowRatedSongCount: Int = 0,
    val starredSongCount: Int = 0,
    val trackedSongCount: Int = 0,
    val songPlayCountSum: Long = 0L,
    val recent30dEffectivePlays: Int = 0,
    val recent24hPlays: Int = 0,
    val lastPlayedAtEpochMs: Long? = null,
)
