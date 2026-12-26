package com.amplayer.navidrome.core.lyrics.parser

import com.amplayer.navidrome.core.model.LyricLine
import com.amplayer.navidrome.core.model.LyricWord
import com.amplayer.navidrome.core.model.LyricsTrack
import com.amplayer.navidrome.core.model.VoiceAgent
import kotlin.math.abs
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList

/**
 * Parser for Enhanced word-synced LRC (ELRC: `[mm:ss.xx]<mm:ss.xx>word`) and standard LRC
 * (multi-timestamp expansion, `[offset:ms]`, duet prefixes `v1:`/`v2:`, and same-timestamp
 * translation/romanization merging).
 */
class ElrcLyricsParser : LyricsParser {

    override val format: LyricsFormat = LyricsFormat.ELRC
    override val priority: Int = 20

    override fun canParse(rawText: String): Boolean = LINE_TIMESTAMP_REGEX.containsMatchIn(rawText)

    override fun parse(
        rawText: String,
        context: LyricsParseContext,
    ): LyricsTrack? {
        var tagOffsetMs = 0L
        var title = context.displayTitle
        var artist = context.displayArtist
        var language = context.language
        val rawEntries = ArrayList<RawTimedEntry>()
        val explicitEndMarkers = ArrayList<Long>()

        for (rawLine in rawText.trimStart('\uFEFF').lineSequence()) {
            val line = rawLine.trimStart('\uFEFF').trim()
            if (line.isEmpty()) continue

            // Parse metadata tags such as [offset:250], [ti:Title], [ar:Artist], [la:en]
            META_TAG_REGEX.matchEntire(line)?.let { meta ->
                when (meta.groupValues[1].lowercase()) {
                    "offset" -> meta.groupValues[2].trim().toLongOrNull()?.let { tagOffsetMs = it }
                    "ti" -> title = meta.groupValues[2].trim().ifEmpty { title }
                    "ar" -> artist = meta.groupValues[2].trim().ifEmpty { artist }
                    "la", "lang" -> language = meta.groupValues[2].trim().ifEmpty { language }
                }
                continue
            }

            val timestamps = extractLeadingTimestamps(line)
            if (timestamps.isEmpty()) continue

            val contentStart = timestamps.last().range.last + 1
            val content = line.substring(contentStart).trim()

            if (content.isEmpty()) {
                // Blank timestamp lines act as explicit end-of-previous-line markers for interludes
                timestamps.forEach { explicitEndMarkers.add(it.timeMs) }
                continue
            }

            val (agent, strippedContent) = extractVoiceAgentPrefix(content)
            val hasAngleWordTags = WORD_TIMESTAMP_REGEX.containsMatchIn(strippedContent)
            val hasBracketWordTags = !hasAngleWordTags && LINE_TIMESTAMP_REGEX.containsMatchIn(strippedContent)

            for (ts in timestamps) {
                if (hasAngleWordTags || hasBracketWordTags) {
                    val words = if (hasAngleWordTags) {
                        parseEnhancedWords(strippedContent, ts.timeMs, WORD_TIMESTAMP_REGEX)
                    } else {
                        parseEnhancedWords(strippedContent, ts.timeMs, LINE_TIMESTAMP_REGEX)
                    }
                    val joinedText = LyricsTimestampUtil.joinWordsText(words)
                    if (joinedText.isNotEmpty()) {
                        rawEntries.add(
                            RawTimedEntry(
                                startTimeMs = ts.timeMs,
                                endTimeMs = words.lastOrNull()?.endTimeMs,
                                text = joinedText,
                                words = words,
                                voiceAgent = agent,
                                orderIndex = rawEntries.size,
                            ),
                        )
                    }
                } else {
                    rawEntries.add(
                        RawTimedEntry(
                            startTimeMs = ts.timeMs,
                            endTimeMs = null,
                            text = strippedContent,
                            words = emptyList(),
                            voiceAgent = agent,
                            orderIndex = rawEntries.size,
                        ),
                    )
                }
            }
        }

        if (rawEntries.isEmpty()) return null

        val sorted = rawEntries.sortedWith(compareBy<RawTimedEntry> { it.startTimeMs }.thenBy { it.orderIndex })
        val merged = mergeSimultaneousLines(sorted, explicitEndMarkers)
        val bilingual = LyricsBilingualSplitter.splitTrackLines(merged)
        val finalLines = LyricsRubyParser.extractTrackFurigana(
            fillMissingWordEndTimes(bilingual),
        ).toImmutableList()

        return LyricsTrack(
            songId = context.songId,
            serverId = context.serverId,
            lines = finalLines,
            source = context.source,
            language = language,
            displayTitle = title,
            displayArtist = artist,
            offsetMs = context.baseOffsetMs + tagOffsetMs,
            isSynced = true,
        )
    }

    internal fun parseInlineWordTimestamps(content: String, lineStartMs: Long): List<LyricWord> {
        val regex = when {
            WORD_TIMESTAMP_REGEX.containsMatchIn(content) -> WORD_TIMESTAMP_REGEX
            LINE_TIMESTAMP_REGEX.containsMatchIn(content) -> LINE_TIMESTAMP_REGEX
            else -> return emptyList()
        }
        return parseEnhancedWords(content, lineStartMs, regex)
    }

    private fun extractLeadingTimestamps(line: String): List<MatchedTimestamp> {
        val list = ArrayList<MatchedTimestamp>(2)
        var cursor = 0
        while (cursor < line.length) {
            val match = LINE_TIMESTAMP_REGEX.matchAt(line, cursor) ?: break
            val timeMs = matchToMillis(match)
            list.add(MatchedTimestamp(timeMs = timeMs, range = match.range))
            cursor = match.range.last + 1
            while (cursor < line.length && line[cursor] == ' ') cursor++
        }
        return list
    }

    private fun extractVoiceAgentPrefix(content: String): Pair<VoiceAgent, String> {
        val match = VOICE_PREFIX_REGEX.matchAt(content, 0) ?: return VoiceAgent.PRIMARY to content
        val agent = when (match.groupValues[1].lowercase()) {
            "v2" -> VoiceAgent.SECONDARY
            "bg" -> VoiceAgent.BACKGROUND
            else -> VoiceAgent.PRIMARY
        }
        return agent to content.substring(match.range.last + 1).trimStart()
    }

    private fun parseEnhancedWords(
        content: String,
        lineStartMs: Long,
        tagRegex: Regex = WORD_TIMESTAMP_REGEX,
    ): List<LyricWord> {
        val matches = tagRegex.findAll(content).toList()
        if (matches.isEmpty()) return emptyList()
        val matchTimesMs = LongArray(matches.size) { index -> matchToMillis(matches[index]) }

        val result = ArrayList<LyricWord>(matches.size + 1)

        // Preserve any leading word placed between `[mm:ss.xx]` and the first inline `<mm:ss.xx>` tag
        // (common A2 Enhanced LRC convention: `[00:10.00]Hello <00:10.50>world<00:11.00>`).
        if (matches[0].range.first > 0) {
            val prefixRaw = content.substring(0, matches[0].range.first)
            val prefixTrailingSpace = prefixRaw.endsWith(" ") || prefixRaw.endsWith("\t")
            val prefixTrimmed = prefixRaw.trim()
            if (prefixTrimmed.isNotEmpty()) {
                val firstTagMs = matchTimesMs[0].coerceAtLeast(lineStartMs)
                result.add(
                    LyricWord(
                        text = prefixTrimmed,
                        startTimeMs = lineStartMs,
                        endTimeMs = firstTagMs,
                        isTrailingSpace = prefixTrailingSpace,
                    ),
                )
            }
        }

        for (i in matches.indices) {
            val current = matches[i]
            val wordStartMs = matchTimesMs[i].coerceAtLeast(lineStartMs)
            val textStart = current.range.last + 1
            val textEnd = if (i + 1 < matches.size) matches[i + 1].range.first else content.length
            val rawSegment = content.substring(textStart, textEnd)
            val hasLeadingSpace = rawSegment.startsWith(" ") || rawSegment.startsWith("\t")
            val hasTrailingSpace = rawSegment.endsWith(" ") || rawSegment.endsWith("\t")
            val trimmed = rawSegment.trim()

            // A trailing closing timestamp (e.g. `<00:15.50>` at end of line) sets previous word's endTimeMs
            if (trimmed.isEmpty()) {
                if (result.isNotEmpty()) {
                    val prev = result.last()
                    result[result.lastIndex] = prev.copy(
                        endTimeMs = wordStartMs.coerceAtLeast(prev.startTimeMs),
                        isTrailingSpace = prev.isTrailingSpace || (hasLeadingSpace && i < matches.lastIndex),
                    )
                }
                continue
            }

            if (hasLeadingSpace && result.isNotEmpty()) {
                result[result.lastIndex] = result.last().copy(isTrailingSpace = true)
            }

            val nextStartMs = if (i + 1 < matches.size) {
                matchTimesMs[i + 1].coerceAtLeast(wordStartMs)
            } else {
                wordStartMs + DEFAULT_FINAL_WORD_DURATION_MS
            }

            result.add(
                LyricWord(
                    text = trimmed,
                    startTimeMs = wordStartMs,
                    endTimeMs = nextStartMs,
                    isTrailingSpace = hasTrailingSpace && i < matches.lastIndex,
                ),
            )
        }
        if (result.isNotEmpty() && result.last().isTrailingSpace) {
            result[result.lastIndex] = result.last().copy(isTrailingSpace = false)
        }
        return result
    }

    private fun mergeSimultaneousLines(
        entries: List<RawTimedEntry>,
        explicitEndMarkers: List<Long>,
    ): List<LyricLine> {
        val merged = ArrayList<LyricLine>(entries.size)
        val sortedMarkers = explicitEndMarkers.sorted()
        var i = 0
        while (i < entries.size) {
            val primary = entries[i]
            val sameTimeGroup = ArrayList<RawTimedEntry>(3).apply { add(primary) }
            var j = i + 1
            while (j < entries.size && abs(entries[j].startTimeMs - primary.startTimeMs) <= SAME_TIMESTAMP_TOLERANCE_MS) {
                sameTimeGroup.add(entries[j])
                j++
            }

            // If entries at the same timestamp have distinct duet agents (v1 + v2), keep them separate
            val distinctAgents = sameTimeGroup.map { it.voiceAgent }.toSet()
            if (distinctAgents.size > 1 && sameTimeGroup.none { it.voiceAgent == VoiceAgent.BACKGROUND }) {
                for (entry in sameTimeGroup) {
                    merged.add(entry.toLyricLine(findExplicitEnd(entry.startTimeMs, sortedMarkers)))
                }
            } else {
                val main = sameTimeGroup.firstOrNull { it.words.isNotEmpty() } ?: sameTimeGroup.first()
                val extras = sameTimeGroup.filter { it !== main }
                var translation: String? = null
                var romanization: String? = null
                var romanWords: List<LyricWord> = emptyList()
                val backgrounds = ArrayList<LyricLine>()

                for (extra in extras) {
                    when {
                        extra.voiceAgent == VoiceAgent.BACKGROUND -> {
                            backgrounds.add(extra.toLyricLine(null))
                        }
                        translation == null -> translation = extra.text
                        romanization == null -> {
                            romanization = extra.text
                            romanWords = extra.words
                        }
                    }
                }

                val explicitEnd = findExplicitEnd(main.startTimeMs, sortedMarkers)
                val endMs = (main.endTimeMs ?: explicitEnd)?.coerceAtLeast(main.startTimeMs)
                val alignedWords = if (main.words.isNotEmpty() && romanWords.isNotEmpty()) {
                    LyricsWordPronunciationAligner.alignToWords(
                        main.words,
                        LyricsWordPronunciationAligner.fromLyricWords(romanWords),
                    ) ?: main.words
                } else {
                    main.words
                }
                merged.add(
                    LyricLine(
                        startTimeMs = main.startTimeMs,
                        endTimeMs = endMs,
                        text = main.text,
                        words = alignedWords.toImmutableList(),
                        translation = translation,
                        romanization = romanization,
                        voiceAgent = main.voiceAgent,
                        backgroundLines = backgrounds.toImmutableList(),
                    ),
                )
            }
            i = j
        }
        return merged
    }

    private fun findExplicitEnd(startMs: Long, sortedMarkers: List<Long>): Long? {
        for (marker in sortedMarkers) {
            if (marker > startMs) return marker
        }
        return null
    }

    private fun fillMissingWordEndTimes(lines: List<LyricLine>): List<LyricLine> {
        if (lines.isEmpty()) return lines
        return lines.mapIndexed { idx, line ->
            val nextStart = lines.getOrNull(idx + 1)?.startTimeMs
            if (line.words.isEmpty() || nextStart == null) {
                line
            } else {
                val lastWord = line.words.last()
                if (lastWord.endTimeMs > nextStart && nextStart >= lastWord.startTimeMs) {
                    val updatedWords = line.words.dropLast(1) + lastWord.copy(endTimeMs = nextStart)
                    line.copy(
                        words = updatedWords.toImmutableList(),
                        endTimeMs = nextStart,
                    )
                } else {
                    line
                }
            }
        }
    }

    private fun matchToMillis(match: MatchResult): Long {
        val groups = match.groups
        val g1 = groups[1]?.value.orEmpty()
        val g2 = groups[2]?.value.orEmpty()
        val g3 = groups[3]?.value.orEmpty()
        val g4 = groups[4]?.value.orEmpty()
        return if (g1.isNotEmpty()) {
            LyricsTimestampUtil.toMillis(
                hours = g1.toLong(),
                minutes = g2.toLong(),
                seconds = g3.toLong(),
                fractionDigits = g4,
            )
        } else {
            LyricsTimestampUtil.toMillis(
                minutes = g2.toLong(),
                seconds = g3.toLong(),
                fractionDigits = g4,
            )
        }
    }

    private data class MatchedTimestamp(val timeMs: Long, val range: IntRange)

    private data class RawTimedEntry(
        val startTimeMs: Long,
        val endTimeMs: Long?,
        val text: String,
        val words: List<LyricWord>,
        val voiceAgent: VoiceAgent,
        val orderIndex: Int,
    ) {
        fun toLyricLine(fallbackEndMs: Long?): LyricLine {
            val resolvedEnd = (endTimeMs ?: fallbackEndMs)?.coerceAtLeast(startTimeMs)
            return LyricLine(
                startTimeMs = startTimeMs,
                endTimeMs = resolvedEnd,
                text = text,
                words = words.toImmutableList(),
                voiceAgent = voiceAgent,
                backgroundLines = persistentListOf(),
            )
        }
    }

    companion object {
        private const val SAME_TIMESTAMP_TOLERANCE_MS: Long = 20L
        private const val DEFAULT_FINAL_WORD_DURATION_MS: Long = 600L

        private val LINE_TIMESTAMP_REGEX = Regex("""\[(?:(\d{1,2}):)?(\d{1,3}):(\d{1,2})(?:[.:,](\d{1,4}))?]""")
        private val WORD_TIMESTAMP_REGEX = Regex("""<(?:(\d{1,2}):)?(\d{1,3}):(\d{1,2})(?:[.:,](\d{1,4}))?>""")
        private val META_TAG_REGEX = Regex("""^\[(offset|ti|ar|al|by|length|re|ve|la|lang|id|hash|sign|qq|total):(.*)]$""", RegexOption.IGNORE_CASE)
        private val VOICE_PREFIX_REGEX = Regex("""^(v1|v2|bg):\s*""", RegexOption.IGNORE_CASE)
    }
}
