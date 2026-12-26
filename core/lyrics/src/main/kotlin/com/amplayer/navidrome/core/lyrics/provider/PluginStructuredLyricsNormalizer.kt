package com.amplayer.navidrome.core.lyrics.provider

import com.amplayer.navidrome.core.lyrics.parser.ElrcLyricsParser
import com.amplayer.navidrome.core.lyrics.parser.LyricsBilingualSplitter
import com.amplayer.navidrome.core.lyrics.parser.LyricsInterludeInjector
import com.amplayer.navidrome.core.lyrics.parser.LyricsParseContext
import com.amplayer.navidrome.core.lyrics.parser.LyricsParserRegistry
import com.amplayer.navidrome.core.lyrics.parser.LyricsRubyParser
import com.amplayer.navidrome.core.lyrics.parser.LyricsTimestampUtil
import com.amplayer.navidrome.core.lyrics.parser.LyricsWordPronunciationAligner
import com.amplayer.navidrome.core.model.LyricLine
import com.amplayer.navidrome.core.model.LyricRubySpan
import com.amplayer.navidrome.core.model.LyricWord
import com.amplayer.navidrome.core.model.LyricsSource
import com.amplayer.navidrome.core.model.LyricsTrack
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.VoiceAgent
import com.amplayer.navidrome.core.source.PluginRawLyrics
import com.amplayer.navidrome.core.source.PluginStructuredLyricLine
import com.amplayer.navidrome.core.source.PluginStructuredLyricTrack
import com.amplayer.navidrome.core.source.PluginStructuredLyricWord
import java.util.Locale
import kotlin.math.abs
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList

/**
 * Normalizes single-track (`PluginRawLyrics.lines`) and multi-track
 * (`PluginRawLyrics.structuredTracks`) structured plugin lyrics into [LyricsTrack], matching
 * OpenSubsonic structured lyrics semantics: primary track selection, `offsetMs` shifting,
 * `VoiceAgent` / background-vocal attachment, inline ELRC `<mm:ss.xx>` parsing, embedded raw
 * TTML/LRC/SRT delegation, bilingual translation/romanization merging, and interlude injection.
 */
internal class PluginStructuredLyricsNormalizer(
    private val parserRegistry: LyricsParserRegistry,
) {
    private val inlineElrcParser = ElrcLyricsParser()

    fun normalizeMultiTrack(song: Song, raw: PluginRawLyrics): LyricsTrack? {
        val nonEmpty = raw.structuredTracks.filter { it.lines.isNotEmpty() }
        if (nonEmpty.isEmpty()) return null

        val primaryRaw = selectPrimaryTrack(nonEmpty)
        val secondaryTracks = nonEmpty.filter { it !== primaryRaw }
        val primaryOffsetMs = primaryRaw.offsetMs + raw.offsetMs
        val joinedRaw = primaryRaw.lines.joinToString("\n") { it.text }
        val hasStructuredWords = primaryRaw.lines.any { it.words.isNotEmpty() }

        if (!hasStructuredWords && shouldDelegateRawRichPayload(primaryRaw, joinedRaw)) {
            val parsed = parserRegistry.parse(
                rawText = joinedRaw,
                context = LyricsParseContext(
                    songId = song.id,
                    serverId = song.serverId,
                    source = LyricsSource.PLUGIN,
                    language = primaryRaw.lang ?: raw.lang,
                    displayTitle = primaryRaw.displayTitle ?: song.title,
                    displayArtist = primaryRaw.displayArtist ?: song.displayArtist,
                    baseOffsetMs = primaryOffsetMs,
                    injectInterludes = false,
                ),
            )
            if (parsed != null && !parsed.isEmpty && (!primaryRaw.synced || parsed.isSynced)) {
                val shifted = if (primaryOffsetMs != 0L && parsed.isSynced) shiftLines(parsed.lines, primaryOffsetMs) else parsed.lines
                val merged = mergeSecondaryTracks(primaryRaw, shifted, secondaryTracks, raw.offsetMs, parsed.isSynced)
                return parsed.copy(source = LyricsSource.PLUGIN, offsetMs = 0L, lines = merged.toImmutableList())
            }
        }

        val baseLines = convertTrackLines(primaryRaw.lines, primaryRaw.synced, primaryOffsetMs)
        if (baseLines.isEmpty()) return null

        val mergedSecondary = mergeSecondaryTracks(primaryRaw, baseLines, secondaryTracks, raw.offsetMs, primaryRaw.synced)
        val splitBilingual = LyricsRubyParser.extractTrackFurigana(LyricsBilingualSplitter.splitTrackLines(mergedSecondary))
        return LyricsTrack(
            songId = song.id,
            serverId = song.serverId,
            lines = splitBilingual.toImmutableList(),
            source = LyricsSource.PLUGIN,
            language = primaryRaw.lang ?: raw.lang,
            displayTitle = primaryRaw.displayTitle ?: song.title,
            displayArtist = primaryRaw.displayArtist ?: song.displayArtist,
            offsetMs = 0L,
            isSynced = primaryRaw.synced,
        )
    }

    fun normalizeSingleTrackLines(
        song: Song,
        rawLines: List<PluginStructuredLyricLine>,
        offsetMs: Long = 0L,
        lang: String? = null,
    ): LyricsTrack? {
        if (rawLines.isEmpty()) return null
        val converted = LyricsRubyParser.extractTrackFurigana(convertTrackLines(rawLines, synced = true, offsetMs = offsetMs))
        if (converted.isEmpty()) return null
        return LyricsTrack(
            songId = song.id,
            serverId = song.serverId,
            lines = converted.toImmutableList(),
            source = LyricsSource.PLUGIN,
            language = lang,
            displayTitle = song.title,
            displayArtist = song.displayArtist,
            offsetMs = 0L,
            isSynced = true,
        )
    }

    fun finalizeTrack(track: LyricsTrack, raw: PluginRawLyrics, baseContext: LyricsParseContext): LyricsTrack {
        var lines: List<LyricLine> = LyricsRubyParser.extractTrackFurigana(track.lines)
        if (track.isSynced) {
            val extTranslation = raw.translation?.takeIf { it.isNotBlank() }?.let {
                LyricsWordPronunciationAligner.parseExternalLayerLines(it, parserRegistry, baseContext, ::shiftLines)
            }.orEmpty()
            if (extTranslation.isNotEmpty()) {
                lines = LyricsWordPronunciationAligner.mergeExternalLayer(lines, extTranslation, false, LAYER_MATCH_TOLERANCE_MS)
            }
            val extRomanization = raw.romanization?.takeIf { it.isNotBlank() }?.let {
                LyricsWordPronunciationAligner.parseExternalLayerLines(it, parserRegistry, baseContext, ::shiftLines)
            }.orEmpty()
            if (extRomanization.isNotEmpty()) {
                lines = LyricsWordPronunciationAligner.mergeExternalLayer(lines, extRomanization, true, LAYER_MATCH_TOLERANCE_MS)
            }
        }
        val finalLines = if (track.isSynced) LyricsInterludeInjector.inject(lines) else lines.toImmutableList()
        return track.copy(source = LyricsSource.PLUGIN, language = track.language ?: raw.lang, lines = finalLines)
    }

    fun shiftLines(lines: List<LyricLine>, offsetMs: Long): List<LyricLine> {
        if (offsetMs == 0L) return lines
        return lines.map { line ->
            val newStart = (line.startTimeMs + offsetMs).coerceAtLeast(0L)
            val newEnd = line.endTimeMs?.let { (it + offsetMs).coerceAtLeast(newStart) }
            val newWords = line.words.map { w ->
                val ws = (w.startTimeMs + offsetMs).coerceAtLeast(0L)
                w.copy(startTimeMs = ws, endTimeMs = (w.endTimeMs + offsetMs).coerceAtLeast(ws))
            }.toImmutableList()
            val newBg = if (line.backgroundLines.isEmpty()) persistentListOf() else shiftLines(line.backgroundLines, offsetMs).toImmutableList()
            line.copy(startTimeMs = newStart, endTimeMs = newEnd, words = newWords, backgroundLines = newBg)
        }
    }

    private fun selectPrimaryTrack(tracks: List<PluginStructuredLyricTrack>): PluginStructuredLyricTrack =
        tracks.maxBy { track ->
            var score = 0
            when (track.kind?.trim()?.lowercase(Locale.ROOT)) {
                "main", "lyrics" -> score += 200
                null, "" -> score += 150
                "translation", "romanization", "pronunciation" -> score -= 200
            }
            if (track.synced) score += 100
            if (track.lines.any { it.words.isNotEmpty() }) score += 50
            if (!isLikelyRomanizationLang(track.lang)) score += 10
            score += minOf(track.lines.count { it.text.isNotBlank() || it.words.isNotEmpty() }, 50)
            score
        }

    private fun convertTrackLines(
        rawLines: List<PluginStructuredLyricLine>,
        synced: Boolean,
        offsetMs: Long,
    ): List<LyricLine> {
        val result = ArrayList<LyricLine>(rawLines.size)
        var idx = 0
        while (idx < rawLines.size) {
            val firstItem = rawLines[idx]
            val rawStartMs = firstItem.startMs.coerceAtLeast(0L)
            val shiftedStartMs = (rawStartMs + offsetMs).coerceAtLeast(0L)
            val agent = mapVoiceAgent(firstItem.voiceAgent)

            if (firstItem.text.isBlank() && firstItem.words.isEmpty() && firstItem.backgroundLines.isEmpty()) {
                if (synced && result.isNotEmpty()) {
                    val prev = result.last()
                    if (prev.endTimeMs == null && shiftedStartMs >= prev.startTimeMs) {
                        result[result.lastIndex] = prev.copy(endTimeMs = shiftedStartMs)
                    }
                }
                idx += 1
                continue
            }

            var groupEnd = idx + 1
            if (synced) {
                while (groupEnd < rawLines.size) {
                    val cand = rawLines[groupEnd]
                    if (abs(cand.startMs.coerceAtLeast(0L) - rawStartMs) > SAME_LINE_TOLERANCE_MS) break
                    if (mapVoiceAgent(cand.voiceAgent) != agent) break
                    if (cand.text.isBlank() && cand.words.isEmpty()) break
                    if (cand.backgroundLines.isNotEmpty() || firstItem.backgroundLines.isNotEmpty()) break
                    groupEnd++
                }
            }

            val group = rawLines.subList(idx, groupEnd)
            val item = group.firstOrNull { it.words.isNotEmpty() } ?: group.first()
            var inlineTranslation = item.translation?.trim()?.takeIf { it.isNotEmpty() }
            var inlineRomanization = item.romanization?.trim()?.takeIf { it.isNotEmpty() }
            for (extra in group) {
                if (extra === item) continue
                val extraText = extra.text.trim()
                if (extraText.isEmpty() || extraText == item.text.trim()) continue
                if (inlineTranslation == null) {
                    inlineTranslation = extraText
                } else if (inlineRomanization == null) {
                    inlineRomanization = extraText
                }
            }

            val nextLineStartShifted = findNextChronologicalLineStart(
                rawLines = rawLines,
                fromIndex = groupEnd,
                currentStartMs = rawStartMs,
                isBackground = agent == VoiceAgent.BACKGROUND,
            )?.let { (it + offsetMs).coerceAtLeast(0L) }

            val converted = convertSingleLineContent(
                item, rawStartMs, shiftedStartMs, nextLineStartShifted, synced, offsetMs,
                agent, inlineTranslation, inlineRomanization,
            )
            if (converted == null) {
                idx = groupEnd
                continue
            }

            if (agent == VoiceAgent.BACKGROUND && result.isNotEmpty()) {
                val prev = result.last()
                val prevEnd = prev.endTimeMs ?: Long.MAX_VALUE
                if (shiftedStartMs <= prevEnd + BACKGROUND_OVERLAP_GRACE_MS) {
                    result[result.lastIndex] = prev.copy(backgroundLines = (prev.backgroundLines + converted).toImmutableList())
                    idx = groupEnd
                    continue
                }
            }

            result.add(converted)
            idx = groupEnd
        }
        return if (synced) result.sortedBy { it.startTimeMs } else result
    }

    private fun convertSingleLineContent(
        item: PluginStructuredLyricLine,
        rawStartMs: Long,
        shiftedStartMs: Long,
        nextLineStartShifted: Long?,
        synced: Boolean,
        offsetMs: Long,
        agent: VoiceAgent,
        translation: String?,
        romanization: String?,
    ): LyricLine? {
        val words: ImmutableList<LyricWord>
        val text: String
        if (item.words.isNotEmpty()) {
            words = convertWords(item.words, offsetMs)
            text = item.text.trim().ifEmpty { LyricsTimestampUtil.joinWordsText(words) }
        } else if (synced && INLINE_WORD_TAG_REGEX.containsMatchIn(item.text)) {
            val parsedWords = inlineElrcParser.parseInlineWordTimestamps(item.text, rawStartMs)
                .map { w ->
                    val ws = (w.startTimeMs + offsetMs).coerceAtLeast(0L)
                    val we = (w.endTimeMs + offsetMs).coerceAtLeast(ws)
                    w.copy(startTimeMs = ws, endTimeMs = we)
                }
            if (parsedWords.isNotEmpty()) {
                val lastWord = parsedWords.last()
                val capped = if (nextLineStartShifted != null && lastWord.endTimeMs > nextLineStartShifted && nextLineStartShifted >= lastWord.startTimeMs) {
                    parsedWords.dropLast(1) + lastWord.copy(endTimeMs = nextLineStartShifted)
                } else {
                    parsedWords
                }
                words = capped.toImmutableList()
                text = LyricsTimestampUtil.joinWordsText(capped)
            } else {
                words = persistentListOf()
                text = item.text.trim()
            }
        } else {
            words = persistentListOf()
            text = item.text.trim()
        }

        val explicitBg = item.backgroundLines.mapNotNull { bg ->
            val bgRawStart = bg.startMs.coerceAtLeast(0L)
            convertSingleLineContent(
                item = bg.copy(backgroundLines = emptyList()),
                rawStartMs = bgRawStart,
                shiftedStartMs = (bgRawStart + offsetMs).coerceAtLeast(0L),
                nextLineStartShifted = null,
                synced = synced,
                offsetMs = offsetMs,
                agent = VoiceAgent.BACKGROUND,
                translation = bg.translation?.trim()?.takeIf { it.isNotEmpty() },
                romanization = bg.romanization?.trim()?.takeIf { it.isNotEmpty() },
            )
        }.toImmutableList()

        if (text.isEmpty() && words.isEmpty() && explicitBg.isEmpty()) return null

        val explicitEnd = item.endMs.takeIf { it > rawStartMs }?.let { (it + offsetMs).coerceAtLeast(shiftedStartMs) }
        val computedEnd = listOfNotNull(explicitEnd, words.lastOrNull()?.endTimeMs).maxOrNull()?.coerceAtLeast(shiftedStartMs)

        return LyricLine(
            startTimeMs = shiftedStartMs,
            endTimeMs = computedEnd,
            text = text,
            words = words,
            translation = translation,
            romanization = romanization,
            voiceAgent = agent,
            backgroundLines = explicitBg,
        )
    }

    private fun convertWords(rawWords: List<PluginStructuredLyricWord>, offsetMs: Long): ImmutableList<LyricWord> {
        val words = ArrayList<LyricWord>(rawWords.size)
        for (srcWord in rawWords) {
            val rawToken = srcWord.text
            if (rawToken.isEmpty()) continue
            val hasLeadingSpace = rawToken.first().isWhitespace()
            val hasTrailingSpace = rawToken.last().isWhitespace()
            val trimmedToken = rawToken.trim()
            if (trimmedToken.isEmpty()) {
                if (words.isNotEmpty()) words[words.lastIndex] = words.last().copy(isTrailingSpace = true)
                continue
            }
            if (hasLeadingSpace && words.isNotEmpty()) {
                words[words.lastIndex] = words.last().copy(isTrailingSpace = true)
            }
            val wordStart = (srcWord.startMs.coerceAtLeast(0L) + offsetMs).coerceAtLeast(0L)
            val wordEnd = (srcWord.endMs.coerceAtLeast(srcWord.startMs.coerceAtLeast(0L)) + offsetMs).coerceAtLeast(wordStart)
            val rubySpans = srcWord.ruby?.trim()?.takeIf { it.isNotEmpty() }?.let {
                persistentListOf(LyricRubySpan(0, trimmedToken.length, it))
            } ?: persistentListOf()
            words.add(
                LyricWord(
                    text = trimmedToken,
                    startTimeMs = wordStart,
                    endTimeMs = wordEnd,
                    isTrailingSpace = hasTrailingSpace,
                    romanization = srcWord.romanization?.trim()?.takeIf { it.isNotEmpty() },
                    rubySpans = rubySpans,
                ),
            )
        }
        if (words.isNotEmpty() && words.last().isTrailingSpace) {
            words[words.lastIndex] = words.last().copy(isTrailingSpace = false)
        }
        return words.toImmutableList()
    }

    private fun mergeSecondaryTracks(
        primaryTrack: PluginStructuredLyricTrack,
        primaryLines: List<LyricLine>,
        secondaryTracks: List<PluginStructuredLyricTrack>,
        rawOffsetMs: Long,
        isSynced: Boolean,
    ): List<LyricLine> {
        if (secondaryTracks.isEmpty()) return primaryLines
        val mutable = primaryLines.toMutableList()
        val primaryLang = normalizeLangCode(primaryTrack.lang)
        for (extra in secondaryTracks) {
            if (!isEligibleSecondaryTrack(primaryTrack, primaryLang, extra)) continue
            val kind = extra.kind?.trim()?.lowercase(Locale.ROOT)
            val isRoman = when (kind) {
                "romanization", "pronunciation" -> true
                "translation" -> false
                else -> isLikelyRomanizationLang(extra.lang)
            }
            val extraOffsetMs = extra.offsetMs + rawOffsetMs
            for (i in mutable.indices) {
                val target = mutable[i]
                val matchedLine = findMatchingTrackLine(extra, i, target.startTimeMs, extraOffsetMs, isSynced) ?: continue
                val timedSpans = if (isRoman) LyricsWordPronunciationAligner.extractPluginLineSpans(matchedLine, extraOffsetMs, inlineElrcParser) else emptyList()
                val matchedText = matchedLine.text.trim().ifEmpty { LyricsWordPronunciationAligner.joinSpansText(timedSpans) }.takeIf { it.isNotEmpty() } ?: continue
                if (matchedText.equals(target.text, ignoreCase = true) && timedSpans.isEmpty()) continue
                if (isRoman) {
                    mutable[i] = LyricsWordPronunciationAligner.applyRomanizationToLine(target, timedSpans, matchedText)
                } else if (target.translation.isNullOrBlank()) {
                    mutable[i] = target.copy(translation = matchedText)
                } else if (target.romanization.isNullOrBlank()) {
                    mutable[i] = target.copy(romanization = matchedText)
                }
            }
        }
        return mutable
    }

    private fun isEligibleSecondaryTrack(
        primary: PluginStructuredLyricTrack,
        primaryLang: String?,
        extra: PluginStructuredLyricTrack,
    ): Boolean {
        val kind = extra.kind?.trim()?.lowercase(Locale.ROOT)
        if (kind == "translation" || kind == "romanization" || kind == "pronunciation") return true
        if (kind == "main" || kind == "lyrics") return false
        val extraLang = normalizeLangCode(extra.lang)
        if (primary.synced && !extra.synced && (extraLang == null || extraLang == primaryLang)) return false
        if (primaryLang != null && extraLang == primaryLang && !isLikelyRomanizationLang(extra.lang)) return false
        return true
    }

    private fun findMatchingTrackLine(
        extra: PluginStructuredLyricTrack,
        index: Int,
        targetStartMs: Long,
        extraOffsetMs: Long,
        isSynced: Boolean,
    ): PluginStructuredLyricLine? {
        if (isSynced && extra.synced) {
            val best = extra.lines.minByOrNull { line ->
                val adjusted = (line.startMs.coerceAtLeast(0L) + extraOffsetMs).coerceAtLeast(0L)
                abs(adjusted - targetStartMs)
            } ?: return null
            val bestStart = (best.startMs.coerceAtLeast(0L) + extraOffsetMs).coerceAtLeast(0L)
            return if (abs(bestStart - targetStartMs) <= LAYER_MATCH_TOLERANCE_MS) best else null
        }
        return extra.lines.getOrNull(index)
    }

    private fun findNextChronologicalLineStart(
        rawLines: List<PluginStructuredLyricLine>,
        fromIndex: Int,
        currentStartMs: Long,
        isBackground: Boolean,
    ): Long? {
        for (i in fromIndex until rawLines.size) {
            val cand = rawLines[i]
            val candStart = cand.startMs.coerceAtLeast(0L)
            if (!isBackground && mapVoiceAgent(cand.voiceAgent) == VoiceAgent.BACKGROUND) continue
            if (candStart > currentStartMs) return candStart
        }
        return null
    }

    private fun shouldDelegateRawRichPayload(
        primary: PluginStructuredLyricTrack,
        joinedRaw: String,
    ): Boolean {
        val head = joinedRaw.trimStart().take(4096)
        if (head.contains("<tt", ignoreCase = true) && (head.startsWith("<") || head.startsWith("\uFEFF<"))) return true
        if (RAW_LRC_LINE_REGEX.containsMatchIn(head)) return true
        if (!primary.synced && SRT_ARROW_REGEX.containsMatchIn(head)) return true
        return false
    }

    private fun normalizeLangCode(raw: String?): String? {
        val norm = raw?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
        if (norm == "xxx" || norm == "und" || norm == "unknown") return null
        return norm.substringBefore('-').substringBefore('_')
    }

    private fun isLikelyRomanizationLang(lang: String?): Boolean {
        val norm = lang?.lowercase(Locale.ROOT).orEmpty()
        return norm.contains("latn") || norm.contains("rom") || norm.contains("pinyin") || norm.contains("kana")
    }

    internal companion object {
        const val LAYER_MATCH_TOLERANCE_MS: Long = 600L
        private const val SAME_LINE_TOLERANCE_MS: Long = 20L
        private const val BACKGROUND_OVERLAP_GRACE_MS: Long = 400L
        private val INLINE_WORD_TAG_REGEX = Regex("""<(?:(\d{1,2}):)?(\d{1,3}):(\d{1,2})(?:[.:,](\d{1,4}))?>""")
        private val RAW_LRC_LINE_REGEX = Regex("""(?m)^\s*\[(?:\d{1,2}:)?\d{1,3}:\d{1,2}(?:[.:,]\d{1,4})?]""")
        private val SRT_ARROW_REGEX = Regex("""(?:\d{1,2}:)?\d{1,2}:\d{1,2}[.,]\d{1,3}\s*-->\s*(?:\d{1,2}:)?\d{1,2}:\d{1,2}[.,]\d{1,3}""")

        fun mapVoiceAgent(rawAgent: String?): VoiceAgent {
            val norm = rawAgent?.trim()?.lowercase(Locale.ROOT).orEmpty()
            return when {
                norm == "v2" || norm == "secondary" || norm == "duet" || norm == "voice" -> VoiceAgent.SECONDARY
                norm == "x-bg" || norm == "bg" || norm == "background" || norm.startsWith("__nd_bg__|") -> VoiceAgent.BACKGROUND
                norm == "group" || norm == "chorus" -> VoiceAgent.GROUP
                else -> VoiceAgent.PRIMARY
            }
        }
    }
}
