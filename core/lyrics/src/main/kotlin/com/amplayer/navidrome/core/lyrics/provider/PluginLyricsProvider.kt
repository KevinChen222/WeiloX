package com.amplayer.navidrome.core.lyrics.provider

import com.amplayer.navidrome.core.lyrics.parser.LyricsParseContext
import com.amplayer.navidrome.core.lyrics.parser.LyricsParserRegistry
import com.amplayer.navidrome.core.model.LyricLine
import com.amplayer.navidrome.core.model.LyricWord
import com.amplayer.navidrome.core.model.LyricsSource
import com.amplayer.navidrome.core.model.LyricsTrack
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.PluginLyricsResolver
import com.amplayer.navidrome.core.source.PluginRawLyrics
import kotlinx.collections.immutable.toImmutableList

/**
 * Priority-15 lyrics provider backed by the active plugin source's `getLyric` hook via
 * [PluginLyricsResolver].
 *
 * Parses multi-track structured payloads (`PluginRawLyrics.structuredTracks`), single-track
 * structured word-timed JSON (`PluginRawLyrics.lines`), word-by-word YRC
 * (`[lineStart,lineDur](wordStart,wordDur,0)word`), and standard LRC/ELRC/TTML/SRT via
 * [LyricsParserRegistry], then merges optional bilingual translation and romanization layers and
 * runs `LyricsInterludeInjector`.
 */
class PluginLyricsProvider(
    private val pluginLyricsResolver: PluginLyricsResolver?,
    private val parserRegistry: LyricsParserRegistry = LyricsParserRegistry(),
) : LyricsProvider {

    private val structuredNormalizer = PluginStructuredLyricsNormalizer(parserRegistry)

    override val priority: Int = PRIORITY
    override val source: LyricsSource = LyricsSource.PLUGIN

    override suspend fun fetch(
        song: Song,
        options: LyricsFetchOptions,
    ): LyricsTrack? {
        if (!song.serverId.isPluginId) return null
        val resolver = pluginLyricsResolver ?: return null
        val raw = resolver.fetchRawLyrics(song) ?: return null
        if (raw.isEmpty) return null
        return parsePluginLyrics(song, raw)
    }

    internal fun parsePluginLyrics(song: Song, raw: PluginRawLyrics): LyricsTrack? {
        val baseContext = LyricsParseContext(
            songId = song.id,
            serverId = song.serverId,
            source = LyricsSource.PLUGIN,
            language = raw.lang,
            displayTitle = song.title,
            displayArtist = song.displayArtist,
            baseOffsetMs = raw.offsetMs,
            injectInterludes = false,
        )

        val multiTrack = raw.structuredTracks
            .takeIf { tracks -> tracks.any { it.lines.isNotEmpty() } }
            ?.let { structuredNormalizer.normalizeMultiTrack(song, raw) }
        if (multiTrack != null) {
            return structuredNormalizer.finalizeTrack(multiTrack, raw, baseContext)
        }

        val structuredTrack = raw.lines
            .takeIf { it.isNotEmpty() }
            ?.let { structuredNormalizer.normalizeSingleTrackLines(song, it, raw.offsetMs, raw.lang) }

        val primaryTrack = when {
            structuredTrack != null && structuredTrack.isWordByWord -> structuredTrack
            else -> raw.rawYrc
                ?.takeIf { it.isNotBlank() }
                ?.let { parseYrcTrack(song, it, raw.offsetMs, raw.lang) }
                ?: structuredTrack
                ?: raw.rawLrc
                    ?.takeIf { it.isNotBlank() }
                    ?.let { parserRegistry.parse(it, baseContext) }
                    ?.let { parsed ->
                        if (raw.offsetMs != 0L && parsed.isSynced) {
                            parsed.copy(
                                lines = structuredNormalizer.shiftLines(parsed.lines, raw.offsetMs).toImmutableList(),
                                offsetMs = 0L,
                            )
                        } else {
                            parsed
                        }
                    }
                ?: return null
        }

        return structuredNormalizer.finalizeTrack(primaryTrack, raw, baseContext)
    }

    private fun parseYrcTrack(
        song: Song,
        rawYrc: String,
        offsetMs: Long = 0L,
        lang: String? = null,
    ): LyricsTrack? {
        val lines = ArrayList<LyricLine>()
        for (rawLine in rawYrc.lineSequence()) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("{")) continue
            val lineMatch = YRC_LINE_REGEX.matchEntire(trimmed) ?: continue
            val lineStart = lineMatch.groupValues[1].toLongOrNull()?.coerceAtLeast(0L) ?: continue
            val lineDur = lineMatch.groupValues[2].toLongOrNull()?.coerceAtLeast(0L) ?: 0L
            val body = lineMatch.groupValues[3]

            val words = ArrayList<LyricWord>()
            YRC_WORD_REGEX.findAll(body).forEach { wMatch ->
                val wordStart = wMatch.groupValues[1].toLongOrNull()?.coerceAtLeast(0L) ?: return@forEach
                val wordDur = wMatch.groupValues[2].toLongOrNull()?.coerceAtLeast(0L) ?: 0L
                val rawToken = wMatch.groupValues[3]
                if (rawToken.isEmpty()) return@forEach

                val hasLeadingSpace = rawToken.first().isWhitespace()
                val hasTrailingSpace = rawToken.last().isWhitespace()
                val trimmedToken = rawToken.trim()

                if (trimmedToken.isEmpty()) {
                    if (words.isNotEmpty()) {
                        words[words.lastIndex] = words.last().copy(isTrailingSpace = true)
                    }
                    return@forEach
                }

                if (hasLeadingSpace && words.isNotEmpty()) {
                    words[words.lastIndex] = words.last().copy(isTrailingSpace = true)
                }

                words.add(
                    LyricWord(
                        text = trimmedToken,
                        startTimeMs = wordStart,
                        endTimeMs = wordStart + wordDur,
                        isTrailingSpace = hasTrailingSpace,
                    ),
                )
            }
            if (words.isNotEmpty() && words.last().isTrailingSpace) {
                words[words.lastIndex] = words.last().copy(isTrailingSpace = false)
            }
            val fullText = if (words.isNotEmpty()) {
                buildString {
                    words.forEachIndexed { idx, w ->
                        append(w.text)
                        if (w.isTrailingSpace && idx < words.lastIndex) append(' ')
                    }
                }.trim()
            } else {
                body.trim()
            }
            if (fullText.isEmpty()) continue
            val lastWordEnd = words.lastOrNull()?.endTimeMs
            val computedEnd = listOfNotNull((lineStart + lineDur).takeIf { lineDur > 0L }, lastWordEnd)
                .maxOrNull()
                ?.coerceAtLeast(lineStart)
            lines.add(
                LyricLine(
                    startTimeMs = lineStart,
                    endTimeMs = computedEnd,
                    text = fullText,
                    words = words.toImmutableList(),
                ),
            )
        }
        if (lines.isEmpty()) return null
        lines.sortBy { it.startTimeMs }
        val shifted = if (offsetMs != 0L) structuredNormalizer.shiftLines(lines, offsetMs) else lines
        return LyricsTrack(
            songId = song.id,
            serverId = song.serverId,
            lines = shifted.toImmutableList(),
            source = LyricsSource.PLUGIN,
            language = lang,
            displayTitle = song.title,
            displayArtist = song.displayArtist,
            isSynced = true,
        )
    }

    companion object {
        const val PRIORITY: Int = 15
        private val YRC_LINE_REGEX = Regex("""^\[(\d+),(\d+)](.+)$""")
        private val YRC_WORD_REGEX = Regex("""\((\d+),(\d+)(?:,-?\d+)?\)(.*?)(?=\(\d+,\d+(?:,-?\d+)?\)|$)""")
    }
}
