package com.amplayer.navidrome.core.source

import com.amplayer.navidrome.core.model.Song
import kotlinx.serialization.Serializable

/**
 * Single timed word/syllable span inside a [PluginStructuredLyricLine] (millisecond timestamps).
 */
@Serializable
data class PluginStructuredLyricWord(
    val startMs: Long,
    val endMs: Long,
    val text: String,
    /** Optional toggleable per-word pronunciation (e.g. Japanese romaji or Cantonese jyutping with tones). */
    val romanization: String? = null,
    /** Optional inline ruby reading anchored to this word (e.g. Japanese kana furigana). */
    val ruby: String? = null,
)

/**
 * Single structured lyric line returned directly as JSON by a plugin's `getLyric` hook
 * (`{ lines: [{ start, end, text, translation, romanization, voiceAgent, words, backgroundLines }] }`).
 */
@Serializable
data class PluginStructuredLyricLine(
    val startMs: Long,
    val endMs: Long = startMs,
    val text: String = "",
    val translation: String? = null,
    val romanization: String? = null,
    /** Voice/role tag: "main" | "v1" | "secondary" | "v2" | "duet" | "bg" | "x-bg" | "chorus" | "group". */
    val voiceAgent: String? = null,
    val words: List<PluginStructuredLyricWord> = emptyList(),
    val backgroundLines: List<PluginStructuredLyricLine> = emptyList(),
)

/**
 * Multi-track structured lyric payload matching OpenSubsonic `getLyricsBySongId` (v1/v2) semantics,
 * allowing plugins to return separate primary, translation, and romanization tracks in one call.
 */
@Serializable
data class PluginStructuredLyricTrack(
    val lang: String? = null,
    /** Track kind: "lyrics" (default), "translation", or "romanization". */
    val kind: String? = null,
    val synced: Boolean = true,
    val offsetMs: Long = 0L,
    val displayTitle: String? = null,
    val displayArtist: String? = null,
    val lines: List<PluginStructuredLyricLine> = emptyList(),
)

/**
 * Raw unparsed or structured lyric payloads returned by a plugin source so `:core:lyrics` can
 * normalize them with its unified `LyricsParserRegistry` and `LyricsInterludeInjector` without
 * coupling `:core:plugin-runtime` to Room or parsers.
 */
data class PluginRawLyrics(
    val rawLrc: String? = null,
    val translation: String? = null,
    val romanization: String? = null,
    val rawYrc: String? = null,
    val sourceLabel: String? = null,
    val offsetMs: Long = 0L,
    val lang: String? = null,
    val lines: List<PluginStructuredLyricLine> = emptyList(),
    val structuredTracks: List<PluginStructuredLyricTrack> = emptyList(),
) {
    val isEmpty: Boolean
        get() = rawLrc.isNullOrBlank() &&
            translation.isNullOrBlank() &&
            romanization.isNullOrBlank() &&
            rawYrc.isNullOrBlank() &&
            lines.isEmpty() &&
            structuredTracks.none { it.lines.isNotEmpty() }
}

/**
 * Narrow bridge implemented by `:core:plugin-runtime` and consumed by `:core:lyrics`'s
 * `PluginLyricsProvider` so `:core:plugin-runtime` stays 0-Room and cycle-free.
 */
interface PluginLyricsResolver {
    suspend fun fetchRawLyrics(song: Song): PluginRawLyrics?
}
