package com.amplayer.navidrome.core.lyrics.provider

import com.amplayer.navidrome.core.lyrics.parser.LyricsInterludeInjector
import com.amplayer.navidrome.core.lyrics.parser.LyricsParseContext
import com.amplayer.navidrome.core.lyrics.parser.LyricsParserRegistry
import com.amplayer.navidrome.core.model.LyricLine
import com.amplayer.navidrome.core.model.LyricWord
import com.amplayer.navidrome.core.model.LyricsSource
import com.amplayer.navidrome.core.model.LyricsTrack
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.PluginLyricsResolver
import com.amplayer.navidrome.core.source.PluginRawLyrics
import com.amplayer.navidrome.core.source.PluginStructuredLyricLine
import kotlin.math.abs
import kotlinx.collections.immutable.toImmutableList

/**
 * Priority-15 lyrics provider backed by the active plugin source's `getLyric` hook via
 * [PluginLyricsResolver].
 *
 * Parses structured word-timed JSON (`PluginRawLyrics.lines`), word-by-word YRC
 * (`[lineStart,lineDur](wordStart,wordDur,0)word`), and standard LRC/ELRC/TTML via
 * [LyricsParserRegistry], then merges optional bilingual translation lines by nearest timestamp
 * and runs [LyricsInterludeInjector].
 */
class PluginLyricsProvider(
    private val pluginLyricsResolver: PluginLyricsResolver?,
    private val parserRegistry: LyricsParserRegistry = LyricsParserRegistry(),
) : LyricsProvider {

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
            displayTitle = song.title,
            displayArtist = song.displayArtist,
            injectInterludes = false,
        )

        val structuredTrack = raw.lines
            .takeIf { it.isNotEmpty() }
            ?.let { parseStructuredTrack(song, it) }

        val primaryTrack = when {
            structuredTrack != null && structuredTrack.isWordByWord -> structuredTrack
            else -> raw.rawYrc
                ?.takeIf { it.isNotBlank() }
                ?.let { parseYrcTrack(song, it) }
                ?: structuredTrack
                ?: raw.rawLrc
                    ?.takeIf { it.isNotBlank() }
                    ?.let { parserRegistry.parse(it, baseContext) }
                ?: return null
        }

        val translationLines = raw.translation
            ?.takeIf { it.isNotBlank() }
            ?.let { parserRegistry.parse(it, baseContext)?.lines }
            .orEmpty()

        val mergedLines = if (translationLines.isNotEmpty() && primaryTrack.isSynced) {
            mergeTranslations(primaryTrack.lines, translationLines)
        } else {
            primaryTrack.lines
        }

        val finalLines = if (primaryTrack.isSynced) {
            LyricsInterludeInjector.inject(mergedLines)
        } else {
            mergedLines
        }

        return primaryTrack.copy(
            source = LyricsSource.PLUGIN,
            lines = finalLines,
        )
    }

    private fun parseStructuredTrack(
        song: Song,
        structuredLines: List<PluginStructuredLyricLine>,
    ): LyricsTrack? {
        val lines = ArrayList<LyricLine>(structuredLines.size)
        for (srcLine in structuredLines) {
            val lineStart = srcLine.startMs.coerceAtLeast(0L)
            val words = ArrayList<LyricWord>(srcLine.words.size)
            for (srcWord in srcLine.words) {
                val rawToken = srcWord.text
                if (rawToken.isEmpty()) continue
                val hasLeadingSpace = rawToken.first().isWhitespace()
                val hasTrailingSpace = rawToken.last().isWhitespace()
                val trimmedToken = rawToken.trim()

                if (trimmedToken.isEmpty()) {
                    if (words.isNotEmpty()) {
                        words[words.lastIndex] = words.last().copy(isTrailingSpace = true)
                    }
                    continue
                }

                if (hasLeadingSpace && words.isNotEmpty()) {
                    words[words.lastIndex] = words.last().copy(isTrailingSpace = true)
                }

                val wordStart = srcWord.startMs.coerceAtLeast(0L)
                val wordEnd = srcWord.endMs.coerceAtLeast(wordStart)
                words.add(
                    LyricWord(
                        text = trimmedToken,
                        startTimeMs = wordStart,
                        endTimeMs = wordEnd,
                        isTrailingSpace = hasTrailingSpace,
                    ),
                )
            }
            if (words.isNotEmpty() && words.last().isTrailingSpace) {
                words[words.lastIndex] = words.last().copy(isTrailingSpace = false)
            }

            val fullText = srcLine.text.trim().ifEmpty {
                if (words.isNotEmpty()) {
                    buildString {
                        words.forEachIndexed { idx, word ->
                            append(word.text)
                            if (word.isTrailingSpace && idx < words.lastIndex) append(' ')
                        }
                    }.trim()
                } else {
                    ""
                }
            }
            if (fullText.isEmpty()) continue

            val explicitEnd = srcLine.endMs.takeIf { it > lineStart }
            val lastWordEnd = words.lastOrNull()?.endTimeMs
            val computedEnd = listOfNotNull(explicitEnd, lastWordEnd)
                .maxOrNull()
                ?.coerceAtLeast(lineStart)

            lines.add(
                LyricLine(
                    startTimeMs = lineStart,
                    endTimeMs = computedEnd,
                    text = fullText,
                    words = words.toImmutableList(),
                    translation = srcLine.translation?.trim()?.takeIf { it.isNotEmpty() },
                ),
            )
        }
        if (lines.isEmpty()) return null
        lines.sortBy { it.startTimeMs }
        return LyricsTrack(
            songId = song.id,
            serverId = song.serverId,
            lines = lines.toImmutableList(),
            source = LyricsSource.PLUGIN,
            displayTitle = song.title,
            displayArtist = song.displayArtist,
            isSynced = true,
        )
    }

    private fun parseYrcTrack(song: Song, rawYrc: String): LyricsTrack? {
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
        return LyricsTrack(
            songId = song.id,
            serverId = song.serverId,
            lines = lines.toImmutableList(),
            source = LyricsSource.PLUGIN,
            displayTitle = song.title,
            displayArtist = song.displayArtist,
            isSynced = true,
        )
    }

    private fun mergeTranslations(
        primary: List<LyricLine>,
        translations: List<LyricLine>,
    ) = primary.map { line ->
        if (!line.translation.isNullOrBlank()) return@map line
        val best = translations
            .asSequence()
            .filter { it.text.isNotBlank() }
            .minByOrNull { abs(it.startTimeMs - line.startTimeMs) }
        if (best != null && abs(best.startTimeMs - line.startTimeMs) <= TRANSLATION_MATCH_TOLERANCE_MS) {
            line.copy(translation = best.text.trim())
        } else {
            line
        }
    }.toImmutableList()

    companion object {
        const val PRIORITY: Int = 15
        private const val TRANSLATION_MATCH_TOLERANCE_MS: Long = 600L
        private val YRC_LINE_REGEX = Regex("""^\[(\d+),(\d+)](.+)$""")
        private val YRC_WORD_REGEX = Regex("""\((\d+),(\d+)(?:,-?\d+)?\)(.*?)(?=\(\d+,\d+(?:,-?\d+)?\)|$)""")
    }
}
