package com.amplayer.navidrome.core.subsonic.model

import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf

/**
 * Single word or syllable segment from OpenSubsonic `songLyrics` v2 (`enhanced=true`).
 */
data class SubsonicLyricWord(
    val value: String,
    val startMs: Long? = null,
    val endMs: Long? = null,
)

/**
 * Single line inside a [SubsonicStructuredLyrics] track, supporting both OpenSubsonic v1
 * line timestamps and v2 enhanced word/syllable timing, end timestamp, and voice agent.
 */
data class SubsonicLyricLine(
    val value: String,
    val startMs: Long? = null,
    val endMs: Long? = null,
    val agent: String? = null,
    val words: ImmutableList<SubsonicLyricWord> = persistentListOf(),
) {
    val isWordSynced: Boolean
        get() = words.isNotEmpty()
}

/**
 * Structured lyrics track returned by OpenSubsonic `getLyricsBySongId`.
 */
data class SubsonicStructuredLyrics(
    val displayArtist: String? = null,
    val displayTitle: String? = null,
    val lang: String? = null,
    val offsetMs: Long = 0L,
    val synced: Boolean = false,
    val lines: ImmutableList<SubsonicLyricLine> = persistentListOf(),
    val kind: String? = null,
)

/**
 * Unstructured lyrics payload returned by legacy Subsonic `getLyrics`.
 */
data class SubsonicLegacyLyrics(
    val artist: String? = null,
    val title: String? = null,
    val value: String,
)
