package com.amplayer.navidrome.core.lyrics.provider

import com.amplayer.navidrome.core.lyrics.parser.LyricsInterludeInjector
import com.amplayer.navidrome.core.lyrics.parser.LyricsParseContext
import com.amplayer.navidrome.core.lyrics.parser.LyricsParserRegistry
import com.amplayer.navidrome.core.model.LyricLine
import com.amplayer.navidrome.core.model.LyricWord
import com.amplayer.navidrome.core.model.LyricsSource
import com.amplayer.navidrome.core.model.LyricsTrack
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.VoiceAgent
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import com.amplayer.navidrome.core.subsonic.model.SubsonicLyricLine
import com.amplayer.navidrome.core.subsonic.model.SubsonicStructuredLyrics
import kotlin.math.abs
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList

/**
 * Priority-10 lyrics provider backed by Navidrome / OpenSubsonic.
 *
 * 1. Calls `getLyricsBySongId` (`songLyrics` v1/v2 `structuredLyrics`), handling word-synced v2
 *    segments, duet voice agents, multi-track bilingual translation/romanization merging, and
 *    embedded raw TTML/ELRC payloads.
 * 2. Falls back gracefully to legacy `getLyrics(artist, title)` when structured lyrics are absent.
 */
class OpenSubsonicLyricsProvider(
    private val subsonicApiClient: SubsonicApiClient,
    private val parserRegistry: LyricsParserRegistry = LyricsParserRegistry(),
) : LyricsProvider {

    override val priority: Int = PRIORITY
    override val source: LyricsSource = LyricsSource.OPEN_SUBSONIC_STRUCTURED

    override suspend fun fetch(
        song: Song,
        options: LyricsFetchOptions,
    ): LyricsTrack? {
        if (song.serverId.isLocalFolderId) return null
        val structuredList = runCatching {
            subsonicApiClient.getLyricsBySongId(serverId = song.serverId, songId = song.id)
        }.getOrNull().orEmpty()

        if (structuredList.isNotEmpty()) {
            normalizeStructuredLyrics(song, structuredList)?.let { return it }
        }

        val legacy = runCatching {
            subsonicApiClient.getLyrics(
                serverId = song.serverId,
                artist = song.displayArtist,
                title = song.title,
            )
        }.getOrNull() ?: return null

        return parserRegistry.parse(
            rawText = legacy.value,
            context = LyricsParseContext(
                songId = song.id,
                serverId = song.serverId,
                source = LyricsSource.OPEN_SUBSONIC_LEGACY,
                displayTitle = legacy.title ?: song.title,
                displayArtist = legacy.artist ?: song.displayArtist,
            ),
        )
    }

    private fun normalizeStructuredLyrics(
        song: Song,
        tracks: List<SubsonicStructuredLyrics>,
    ): LyricsTrack? {
        val nonEmpty = tracks.filter { it.lines.isNotEmpty() }
        if (nonEmpty.isEmpty()) return null

        // Detect embedded raw TTML or ELRC packed inside a single structured track payload
        val primaryRaw = selectPrimaryTrack(nonEmpty)
        val joinedRaw = primaryRaw.lines.joinToString("\n") { it.value }
        if (!primaryRaw.lines.any { it.isWordSynced } && looksLikeRawRichFormat(joinedRaw)) {
            val parsed = parserRegistry.parse(
                rawText = joinedRaw,
                context = LyricsParseContext(
                    songId = song.id,
                    serverId = song.serverId,
                    source = LyricsSource.OPEN_SUBSONIC_STRUCTURED,
                    language = primaryRaw.lang,
                    displayTitle = primaryRaw.displayTitle ?: song.title,
                    displayArtist = primaryRaw.displayArtist ?: song.displayArtist,
                    baseOffsetMs = primaryRaw.offsetMs,
                ),
            )
            if (parsed != null && !parsed.isEmpty) return parsed
        }

        val secondaryTracks = nonEmpty.filter { it !== primaryRaw }
        val baseLines = convertTrackLines(primaryRaw)
        if (baseLines.isEmpty()) return null

        val mergedBilingual = mergeSecondaryTracks(
            primaryLines = baseLines,
            secondaryTracks = secondaryTracks,
            isSynced = primaryRaw.synced,
        )

        val finalLines = if (primaryRaw.synced) {
            LyricsInterludeInjector.inject(mergedBilingual)
        } else {
            mergedBilingual.toImmutableList()
        }

        return LyricsTrack(
            songId = song.id,
            serverId = song.serverId,
            lines = finalLines,
            source = LyricsSource.OPEN_SUBSONIC_STRUCTURED,
            language = primaryRaw.lang,
            displayTitle = primaryRaw.displayTitle ?: song.title,
            displayArtist = primaryRaw.displayArtist ?: song.displayArtist,
            offsetMs = primaryRaw.offsetMs,
            isSynced = primaryRaw.synced,
        )
    }

    private fun selectPrimaryTrack(tracks: List<SubsonicStructuredLyrics>): SubsonicStructuredLyrics =
        tracks.maxBy { track ->
            var score = 0
            when (track.kind?.lowercase()) {
                "main" -> score += 200
                "translation", "pronunciation" -> score -= 200
            }
            if (track.synced) score += 100
            if (track.lines.any { it.isWordSynced }) score += 50
            if (!isLikelyRomanizationLang(track.lang)) score += 10
            score
        }

    private fun convertTrackLines(track: SubsonicStructuredLyrics): List<LyricLine> {
        val rawLines = track.lines
        val result = ArrayList<LyricLine>(rawLines.size)
        var idx = 0

        while (idx < rawLines.size) {
            val item = rawLines[idx]
            val startMs = (item.startMs ?: 0L).coerceAtLeast(0L)
            val agent = mapVoiceAgent(item.agent)

            // Merge same-timestamp secondary translation line inside a single track
            var inlineTranslation: String? = null
            if (track.synced && idx + 1 < rawLines.size) {
                val next = rawLines[idx + 1]
                val nextStart = next.startMs
                val nextAgent = mapVoiceAgent(next.agent)
                if (nextStart != null &&
                    abs(nextStart - startMs) <= SAME_LINE_TOLERANCE_MS &&
                    nextAgent == agent &&
                    !next.isWordSynced &&
                    next.value.isNotBlank() &&
                    item.value.isNotBlank()
                ) {
                    inlineTranslation = next.value.trim()
                    idx += 1
                }
            }

            val nextLineStart = findNextChronologicalLineStart(
                rawLines = rawLines,
                fromIndex = idx + 1,
                currentStartMs = startMs,
                isBackground = agent == VoiceAgent.BACKGROUND,
            )
            val words = convertWords(item = item, lineStartMs = startMs, nextLineStartMs = nextLineStart)
            val endMs = (item.endMs ?: words.lastOrNull()?.endTimeMs)?.coerceAtLeast(startMs)
            val text = item.value.trim()

            if (text.isEmpty() && words.isEmpty()) {
                idx += 1
                continue
            }

            val line = LyricLine(
                startTimeMs = startMs,
                endTimeMs = endMs,
                text = text,
                words = words,
                translation = inlineTranslation,
                voiceAgent = agent,
                backgroundLines = persistentListOf(),
            )

            // Attach background vocal line to the preceding lead line when overlapping
            if (agent == VoiceAgent.BACKGROUND && result.isNotEmpty()) {
                val prev = result.last()
                val prevEnd = prev.endTimeMs ?: Long.MAX_VALUE
                if (startMs <= prevEnd + 400L) {
                    result[result.lastIndex] = prev.copy(
                        backgroundLines = (prev.backgroundLines + line).toImmutableList(),
                    )
                    idx += 1
                    continue
                }
            }

            result.add(line)
            idx += 1
        }
        return if (track.synced) result.sortedBy { it.startTimeMs } else result
    }

    private fun findNextChronologicalLineStart(
        rawLines: List<SubsonicLyricLine>,
        fromIndex: Int,
        currentStartMs: Long,
        isBackground: Boolean,
    ): Long? {
        for (i in fromIndex until rawLines.size) {
            val candidate = rawLines[i]
            val candidateStart = candidate.startMs ?: continue
            if (!isBackground && mapVoiceAgent(candidate.agent) == VoiceAgent.BACKGROUND) continue
            if (candidateStart > currentStartMs) return candidateStart
        }
        return null
    }

    private fun convertWords(
        item: SubsonicLyricLine,
        lineStartMs: Long,
        nextLineStartMs: Long?,
    ): ImmutableList<LyricWord> {
        if (item.words.isEmpty()) return persistentListOf()
        val list = ArrayList<LyricWord>(item.words.size)
        for (i in item.words.indices) {
            val w = item.words[i]
            val hasLeadingSpace = w.value.startsWith(" ") || w.value.startsWith("\t")
            val hasTrailingSpace = w.value.endsWith(" ") || w.value.endsWith("\t")
            val trimmed = w.value.trim()
            if (trimmed.isEmpty()) {
                if (list.isNotEmpty()) {
                    list[list.lastIndex] = list.last().copy(isTrailingSpace = true)
                }
                continue
            }
            if (hasLeadingSpace && list.isNotEmpty()) {
                list[list.lastIndex] = list.last().copy(isTrailingSpace = true)
            }
            val start = (w.startMs ?: lineStartMs).coerceAtLeast(0L)
            val nextWordStart = findNextWordStart(item.words, fromIndex = i + 1, minStartMs = start)
            val fallbackEnd = nextWordStart
                ?: item.endMs?.takeIf { it >= start }
                ?: nextLineStartMs?.takeIf { it > start }
                ?: (start + 450L)
            val end = (w.endMs ?: fallbackEnd).coerceAtLeast(start)
            list.add(
                LyricWord(
                    text = trimmed,
                    startTimeMs = start,
                    endTimeMs = end,
                    isTrailingSpace = hasTrailingSpace && i < item.words.lastIndex,
                ),
            )
        }
        if (list.isNotEmpty() && list.last().isTrailingSpace) {
            list[list.lastIndex] = list.last().copy(isTrailingSpace = false)
        }
        return list.toImmutableList()
    }

    private fun findNextWordStart(
        words: List<com.amplayer.navidrome.core.subsonic.model.SubsonicLyricWord>,
        fromIndex: Int,
        minStartMs: Long,
    ): Long? {
        for (i in fromIndex until words.size) {
            val candidateStart = words[i].startMs ?: continue
            if (candidateStart >= minStartMs) return candidateStart
        }
        return null
    }

    private fun mergeSecondaryTracks(
        primaryLines: List<LyricLine>,
        secondaryTracks: List<SubsonicStructuredLyrics>,
        isSynced: Boolean,
    ): List<LyricLine> {
        if (secondaryTracks.isEmpty()) return primaryLines
        val mutable = primaryLines.toMutableList()

        for (extra in secondaryTracks) {
            val isRoman = when (extra.kind?.lowercase()) {
                "pronunciation" -> true
                "translation" -> false
                else -> isLikelyRomanizationLang(extra.lang)
            }
            for (i in mutable.indices) {
                val target = mutable[i]
                val matchedText = findMatchingLineText(
                    extra = extra,
                    index = i,
                    startTimeMs = target.startTimeMs,
                    isSynced = isSynced,
                ) ?: continue

                if (isRoman && target.romanization.isNullOrBlank()) {
                    mutable[i] = target.copy(romanization = matchedText)
                } else if (target.translation.isNullOrBlank()) {
                    mutable[i] = target.copy(translation = matchedText)
                } else if (target.romanization.isNullOrBlank()) {
                    mutable[i] = target.copy(romanization = matchedText)
                }
            }
        }
        return mutable
    }

    private fun findMatchingLineText(
        extra: SubsonicStructuredLyrics,
        index: Int,
        startTimeMs: Long,
        isSynced: Boolean,
    ): String? {
        if (isSynced && extra.synced) {
            val byTime = extra.lines.minByOrNull { line ->
                val t = line.startMs ?: Long.MAX_VALUE
                abs(t - startTimeMs)
            }
            if (byTime?.startMs != null && abs(byTime.startMs!! - startTimeMs) <= BILINGUAL_MATCH_TOLERANCE_MS) {
                return byTime.value.trim().takeIf { it.isNotEmpty() }
            }
            return null
        }
        return extra.lines.getOrNull(index)?.value?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun mapVoiceAgent(rawAgent: String?): VoiceAgent {
        val norm = rawAgent?.trim()?.lowercase().orEmpty()
        return when {
            norm == "v2" || norm == "secondary" || norm == "duet" || norm == "voice" -> VoiceAgent.SECONDARY
            norm == "x-bg" || norm == "bg" || norm == "background" || norm.startsWith("__nd_bg__|") -> VoiceAgent.BACKGROUND
            norm == "group" || norm == "chorus" -> VoiceAgent.GROUP
            else -> VoiceAgent.PRIMARY
        }
    }

    private fun isLikelyRomanizationLang(lang: String?): Boolean {
        val norm = lang?.lowercase().orEmpty()
        return norm.contains("latn") || norm.contains("rom") || norm.contains("pinyin") || norm.contains("kana")
    }

    private fun looksLikeRawRichFormat(text: String): Boolean {
        val head = text.trimStart().take(256)
        return head.contains("<tt", ignoreCase = true) ||
            Regex("""<\d{1,2}:\d{2}[.:]\d{1,3}>""").containsMatchIn(head)
    }

    companion object {
        const val PRIORITY: Int = 10
        private const val SAME_LINE_TOLERANCE_MS: Long = 20L
        private const val BILINGUAL_MATCH_TOLERANCE_MS: Long = 120L
    }
}
