package com.amplayer.navidrome.core.model

import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf

/**
 * Vocalist role used for Apple Music duet alignment and background vocal styling.
 */
enum class VoiceAgent {
    /** Main vocalist, left-aligned. */
    PRIMARY,

    /** Duet / secondary vocalist (`ttm:agent="v2"`), right-aligned. */
    SECONDARY,

    /** Background / ad-lib vocals rendered subtly below the primary line. */
    BACKGROUND,

    /** Chorus / multiple vocalists singing together. */
    GROUP,
}

/**
 * Provenance of a resolved [LyricsTrack], ordered by client lookup priority.
 */
enum class LyricsSource {
    /** Navidrome OpenSubsonic `getLyricsBySongId` (v1/v2 `structuredLyrics`). */
    OPEN_SUBSONIC_STRUCTURED,

    /** Legacy Subsonic `getLyrics` fallback. */
    OPEN_SUBSONIC_LEGACY,

    /** Embedded tag extracted from a downloaded local audio file. */
    EMBEDDED_TAG,

    /** Optional online TTML fetch from `amll-dev/amll-ttml-db` (CC0-1.0, never bundled). */
    AMLL_TTML_DB,

    /** Optional online fallback from LRCLIB. */
    LRCLIB,

    /** Lyrics resolved dynamically by an installed plugin audio source. */
    PLUGIN,

    /** Previously cached lyrics loaded from local Room storage. */
    LOCAL_CACHE,
}

/**
 * Ruby annotation (such as inline Japanese furigana) anchored to UTF-16 range
 * `[startIndex, endIndex)` inside a [LyricLine.text] or [LyricWord.text].
 */
data class LyricRubySpan(
    val startIndex: Int,
    val endIndex: Int,
    val text: String,
) {
    init {
        require(startIndex >= 0) { "LyricRubySpan startIndex must be >= 0" }
        require(endIndex > startIndex) { "LyricRubySpan endIndex ($endIndex) must be > startIndex ($startIndex)" }
        require(text.isNotBlank()) { "LyricRubySpan text must not be blank" }
    }
}

/**
 * Single timed syllable or word span inside a word-synced [LyricLine].
 */
data class LyricWord(
    val text: String,
    val startTimeMs: Long,
    val endTimeMs: Long,
    val isTrailingSpace: Boolean = false,
    val romanization: String? = null,
    val rubySpans: ImmutableList<LyricRubySpan> = persistentListOf(),
) {
    init {
        require(startTimeMs >= 0L) { "LyricWord startTimeMs must be >= 0" }
        require(endTimeMs >= startTimeMs) { "LyricWord endTimeMs ($endTimeMs) must be >= startTimeMs ($startTimeMs)" }
    }

    val durationMs: Long
        get() = endTimeMs - startTimeMs

    val hasRomanization: Boolean
        get() = !romanization.isNullOrBlank()

    val hasRuby: Boolean
        get() = rubySpans.isNotEmpty()
}

/**
 * Single lyric line supporting both line-level sync and syllable/word-level sweep sync,
 * plus optional bilingual translation, romanization, duet agent, background lines, and ruby spans.
 */
data class LyricLine(
    val startTimeMs: Long,
    val endTimeMs: Long? = null,
    val text: String,
    val words: ImmutableList<LyricWord> = persistentListOf(),
    val translation: String? = null,
    val romanization: String? = null,
    val voiceAgent: VoiceAgent = VoiceAgent.PRIMARY,
    val backgroundLines: ImmutableList<LyricLine> = persistentListOf(),
    val rubySpans: ImmutableList<LyricRubySpan> = persistentListOf(),
) {
    init {
        require(startTimeMs >= 0L) { "LyricLine startTimeMs must be >= 0" }
        require(endTimeMs == null || endTimeMs >= startTimeMs) {
            "LyricLine endTimeMs ($endTimeMs) must be null or >= startTimeMs ($startTimeMs)"
        }
    }

    val isWordSynced: Boolean
        get() = words.isNotEmpty()

    val isInterlude: Boolean
        get() = text.isBlank() && words.isEmpty()

    val hasWordRomanization: Boolean
        get() = words.any { it.hasRomanization }

    val hasInlineRuby: Boolean
        get() = rubySpans.isNotEmpty() || words.any { it.hasRuby }
}

/**
 * Complete normalized lyrics track for a [Song], ready for `:core:lyrics` rendering.
 */
data class LyricsTrack(
    val songId: String,
    val serverId: ServerId,
    val lines: ImmutableList<LyricLine> = persistentListOf(),
    val source: LyricsSource,
    val language: String? = null,
    val displayTitle: String? = null,
    val displayArtist: String? = null,
    val offsetMs: Long = 0L,
    val isSynced: Boolean = false,
) {
    init {
        require(songId.isNotBlank()) { "LyricsTrack songId must not be blank" }
    }

    val isEmpty: Boolean
        get() = lines.isEmpty()

    val isWordByWord: Boolean
        get() = isSynced && lines.any { it.isWordSynced }

    val hasDuet: Boolean
        get() = lines.any { it.voiceAgent == VoiceAgent.SECONDARY }

    val hasTranslation: Boolean
        get() = lines.any { !it.translation.isNullOrBlank() }

    val hasRomanization: Boolean
        get() = lines.any { line ->
            !line.romanization.isNullOrBlank() ||
                line.hasWordRomanization ||
                line.backgroundLines.any { !it.romanization.isNullOrBlank() || it.hasWordRomanization }
        }

    /**
     * Finds the active line index for a playback position (in ms) using binary search on
     * chronologically ordered [lines], applying [offsetMs]. Returns `-1` when unsynced,
     * empty, or before the first lyric timestamp.
     */
    fun activeLineIndexAt(positionMs: Long): Int {
        if (!isSynced || lines.isEmpty()) return -1
        val adjustedPositionMs = positionMs + offsetMs
        if (adjustedPositionMs < lines.first().startTimeMs) return -1

        var low = 0
        var high = lines.lastIndex
        var result = -1
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (lines[mid].startTimeMs <= adjustedPositionMs) {
                result = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return result
    }
}
