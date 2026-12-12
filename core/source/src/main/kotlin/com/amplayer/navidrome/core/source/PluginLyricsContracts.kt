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
)

/**
 * Single structured lyric line returned directly as JSON by a plugin's `getLyric` hook
 * (`{ lines: [{ start, end, text, translation, words: [{ start, end, text }] }] }`).
 */
@Serializable
data class PluginStructuredLyricLine(
    val startMs: Long,
    val endMs: Long = startMs,
    val text: String = "",
    val translation: String? = null,
    val words: List<PluginStructuredLyricWord> = emptyList(),
)

/**
 * Raw unparsed or structured lyric payloads returned by a plugin source so `:core:lyrics` can
 * normalize them with its unified `LyricsParserRegistry` and `LyricsInterludeInjector` without
 * coupling `:core:plugin-runtime` to Room or parsers.
 */
data class PluginRawLyrics(
    val rawLrc: String? = null,
    val translation: String? = null,
    val rawYrc: String? = null,
    val sourceLabel: String? = null,
    val lines: List<PluginStructuredLyricLine> = emptyList(),
) {
    val isEmpty: Boolean
        get() = rawLrc.isNullOrBlank() &&
            translation.isNullOrBlank() &&
            rawYrc.isNullOrBlank() &&
            lines.isEmpty()
}

/**
 * Narrow bridge implemented by `:core:plugin-runtime` and consumed by `:core:lyrics`'s
 * `PluginLyricsProvider` so `:core:plugin-runtime` stays 0-Room and cycle-free.
 */
interface PluginLyricsResolver {
    suspend fun fetchRawLyrics(song: Song): PluginRawLyrics?
}
