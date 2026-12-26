package com.amplayer.navidrome.core.lyrics.parser

import com.amplayer.navidrome.core.model.LyricLine
import com.amplayer.navidrome.core.model.LyricsTrack
import kotlinx.collections.immutable.toImmutableList

/**
 * Parser for SubRip (`.srt`) synchronized lyrics, supported natively by Navidrome 0.63+
 * and local sidecar files.
 *
 * Handles `HH:MM:SS,mmm --> HH:MM:SS,mmm` (as well as `.` decimals and optional WebVTT `MM:SS.mmm`
 * shorthand) and multi-line bilingual SRT blocks (first line primary, second line translation).
 */
class SrtLyricsParser : LyricsParser {

    override val format: LyricsFormat = LyricsFormat.SRT
    override val priority: Int = 25

    override fun canParse(rawText: String): Boolean = TIMECODE_RANGE_REGEX.containsMatchIn(rawText)

    override fun parse(
        rawText: String,
        context: LyricsParseContext,
    ): LyricsTrack? {
        val cleaned = rawText.trimStart('\uFEFF').replace("\r\n", "\n").replace('\r', '\n')
        val lines = cleaned.lines()
        val parsed = ArrayList<LyricLine>()

        var i = 0
        while (i < lines.size) {
            val match = TIMECODE_RANGE_REGEX.find(lines[i].trim())
            if (match == null) {
                i++
                continue
            }

            val startMs = parseSrtTimeMs(match.groupValues[1], match.groupValues[2], match.groupValues[3], match.groupValues[4])
            val endMs = parseSrtTimeMs(match.groupValues[5], match.groupValues[6], match.groupValues[7], match.groupValues[8])
                .coerceAtLeast(startMs)

            i++
            val cueLines = ArrayList<String>(2)
            while (i < lines.size) {
                val content = lines[i].trim()
                if (content.isEmpty()) {
                    i++
                    break
                }
                // Stop if the next cue starts without a blank separator line.
                if (TIMECODE_RANGE_REGEX.containsMatchIn(content)) break
                if (content.all { it.isDigit() } && i + 1 < lines.size && TIMECODE_RANGE_REGEX.containsMatchIn(lines[i + 1])) {
                    break
                }
                val strippedHtml = HTML_TAG_REGEX.replace(content, "").trim()
                if (strippedHtml.isNotEmpty()) {
                    cueLines.add(strippedHtml)
                }
                i++
            }

            if (cueLines.isEmpty()) continue
            val primary = cueLines[0]
            val translation = cueLines.getOrNull(1)
            val romanization = cueLines.getOrNull(2)
            parsed.add(
                LyricLine(
                    startTimeMs = startMs,
                    endTimeMs = endMs,
                    text = primary,
                    translation = translation,
                    romanization = romanization,
                ),
            )
        }

        if (parsed.isEmpty()) return null
        val sorted = parsed.sortedBy { it.startTimeMs }
        val normalized = LyricsRubyParser.extractTrackFurigana(
            LyricsBilingualSplitter.splitTrackLines(sorted),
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
            isSynced = true,
        )
    }

    private fun parseSrtTimeMs(hours: String, minutes: String, seconds: String, fraction: String): Long =
        LyricsTimestampUtil.toMillis(
            hours = hours.takeIf { it.isNotEmpty() }?.toLongOrNull() ?: 0L,
            minutes = minutes.toLongOrNull() ?: 0L,
            seconds = seconds.toLongOrNull() ?: 0L,
            fractionDigits = fraction,
        )

    companion object {
        private val TIMECODE_RANGE_REGEX = Regex(
            """(?:(\d{1,2}):)?(\d{1,2}):(\d{1,2})[.,](\d{1,3})\s*-->\s*(?:(\d{1,2}):)?(\d{1,2}):(\d{1,2})[.,](\d{1,3})""",
        )
        private val HTML_TAG_REGEX = Regex("""</?(?:i|b|u|font|c|v)[^>]*>""", RegexOption.IGNORE_CASE)
    }
}
