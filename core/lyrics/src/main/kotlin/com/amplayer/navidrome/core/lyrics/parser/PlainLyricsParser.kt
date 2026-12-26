package com.amplayer.navidrome.core.lyrics.parser

import com.amplayer.navidrome.core.model.LyricLine
import com.amplayer.navidrome.core.model.LyricsTrack
import kotlinx.collections.immutable.toImmutableList

/**
 * Fallback parser for unsynced plain-text lyrics.
 */
class PlainLyricsParser : LyricsParser {

    override val format: LyricsFormat = LyricsFormat.PLAIN
    override val priority: Int = 100

    override fun canParse(rawText: String): Boolean = rawText.isNotBlank()

    override fun parse(
        rawText: String,
        context: LyricsParseContext,
    ): LyricsTrack? {
        val lines = rawText.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { text ->
                LyricLine(
                    startTimeMs = 0L,
                    endTimeMs = null,
                    text = text,
                )
            }
            .toList()

        if (lines.isEmpty()) return null
        val normalized = LyricsRubyParser.extractTrackFurigana(
            LyricsBilingualSplitter.splitTrackLines(lines),
        ).toImmutableList()

        return LyricsTrack(
            songId = context.songId,
            serverId = context.serverId,
            lines = normalized,
            source = context.source,
            language = context.language,
            displayTitle = context.displayTitle,
            displayArtist = context.displayArtist,
            offsetMs = context.baseOffsetMs,
            isSynced = false,
        )
    }
}
