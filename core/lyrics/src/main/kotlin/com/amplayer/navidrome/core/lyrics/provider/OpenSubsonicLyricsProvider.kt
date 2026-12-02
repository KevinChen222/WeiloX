package com.amplayer.navidrome.core.lyrics.provider

import com.amplayer.navidrome.core.lyrics.parser.ElrcLyricsParser
import com.amplayer.navidrome.core.lyrics.parser.LyricsBilingualSplitter
import com.amplayer.navidrome.core.lyrics.parser.LyricsInterludeInjector
import com.amplayer.navidrome.core.lyrics.parser.LyricsParseContext
import com.amplayer.navidrome.core.lyrics.parser.LyricsParserRegistry
import com.amplayer.navidrome.core.lyrics.parser.LyricsTimestampUtil
import com.amplayer.navidrome.core.model.LyricLine
import com.amplayer.navidrome.core.model.LyricWord
import com.amplayer.navidrome.core.model.LyricsSource
import com.amplayer.navidrome.core.model.LyricsTrack
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.VoiceAgent
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import com.amplayer.navidrome.core.subsonic.SubsonicApiException
import com.amplayer.navidrome.core.subsonic.model.SubsonicLyricLine
import com.amplayer.navidrome.core.subsonic.model.SubsonicStructuredLyrics
import com.amplayer.navidrome.core.subsonic.network.SubsonicHttpStatusException
import kotlin.math.abs
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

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
        var structuredFailure: Exception? = null
        val structuredList = try {
            subsonicApiClient.getLyricsBySongId(serverId = song.serverId, songId = song.id)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            // Older servers may reject the structured endpoint while still supporting getLyrics.
            val endpointUnsupported = when (failure) {
                is SubsonicHttpStatusException -> failure.statusCode == 404 || failure.statusCode == 501
                is SubsonicApiException -> failure.code == SubsonicApiException.ERROR_NOT_FOUND ||
                    failure.code == SubsonicApiException.ERROR_INCOMPATIBLE_CLIENT_PROTOCOL ||
                    failure.code == SubsonicApiException.ERROR_INCOMPATIBLE_SERVER_PROTOCOL
                else -> false
            }
            if (!endpointUnsupported) structuredFailure = failure
            emptyList()
        }
        normalizeStructuredLyrics(song, structuredList)?.let { return it }

        currentCoroutineContext().ensureActive()
        val legacy = try {
            subsonicApiClient.getLyrics(
                serverId = song.serverId,
                artist = song.displayArtist,
                title = song.title,
            )
        } catch (failure: SubsonicApiException) {
            if (failure.code != SubsonicApiException.ERROR_NOT_FOUND) throw failure
            null
        }
        val track = legacy?.let {
            parserRegistry.parse(
                rawText = it.value,
                context = LyricsParseContext(
                    songId = song.id,
                    serverId = song.serverId,
                    source = LyricsSource.OPEN_SUBSONIC_LEGACY,
                    displayTitle = it.title ?: song.title,
                    displayArtist = it.artist ?: song.displayArtist,
                ),
            )
        }
        if (track == null && structuredFailure != null) throw structuredFailure
        return track
    }

    private val inlineElrcParser = ElrcLyricsParser()

    private fun normalizeStructuredLyrics(
        song: Song,
        tracks: List<SubsonicStructuredLyrics>,
    ): LyricsTrack? {
        val nonEmpty = tracks.filter { it.lines.isNotEmpty() }
        if (nonEmpty.isEmpty()) return null

        // Detect embedded raw TTML, raw LRC/ELRC (when packed into an unsynced track or complete
        // lines with `[mm:ss.xx]`), or SRT inside a single structured track payload.
        val primaryRaw = selectPrimaryTrack(nonEmpty)
        val secondaryTracks = nonEmpty.filter { it !== primaryRaw }
        val joinedRaw = primaryRaw.lines.joinToString("\n") { it.value }
        if (!primaryRaw.lines.any { it.isWordSynced } && shouldDelegateRawRichPayload(primaryRaw, joinedRaw)) {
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
                    injectInterludes = false,
                ),
            )
            // Never downgrade a synced structured track to unsynced plain text.
            if (parsed != null && !parsed.isEmpty && (!primaryRaw.synced || parsed.isSynced)) {
                val merged = mergeSecondaryTracks(
                    primaryTrack = primaryRaw,
                    primaryLines = parsed.lines,
                    secondaryTracks = secondaryTracks,
                    isSynced = parsed.isSynced,
                )
                val finalLines = if (parsed.isSynced) {
                    LyricsInterludeInjector.inject(merged)
                } else {
                    merged.toImmutableList()
                }
                return parsed.copy(lines = finalLines)
            }
        }

        val baseLines = convertTrackLines(primaryRaw)
        if (baseLines.isEmpty()) return null

        val mergedBilingual = mergeSecondaryTracks(
            primaryTrack = primaryRaw,
            primaryLines = baseLines,
            secondaryTracks = secondaryTracks,
            isSynced = primaryRaw.synced,
        )
        val splitBilingual = LyricsBilingualSplitter.splitTrackLines(mergedBilingual)

        val finalLines = if (primaryRaw.synced) {
            LyricsInterludeInjector.inject(splitBilingual)
        } else {
            splitBilingual.toImmutableList()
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
            val firstItem = rawLines[idx]
            val startMs = (firstItem.startMs ?: 0L).coerceAtLeast(0L)
            val agent = mapVoiceAgent(firstItem.agent)

            // Blank timed line acts as an explicit end-of-previous-line marker for interludes.
            if (firstItem.value.isBlank() && firstItem.words.isEmpty()) {
                val markerMs = firstItem.startMs
                if (track.synced && markerMs != null && result.isNotEmpty()) {
                    val prev = result.last()
                    if (prev.endTimeMs == null && markerMs >= prev.startTimeMs) {
                        result[result.lastIndex] = prev.copy(endTimeMs = markerMs)
                    }
                }
                idx += 1
                continue
            }

            // Collect consecutive same-timestamp, same-agent lines (original + translation + romanization).
            var groupEnd = idx + 1
            if (track.synced && firstItem.startMs != null) {
                while (groupEnd < rawLines.size) {
                    val candidate = rawLines[groupEnd]
                    val candStart = candidate.startMs ?: break
                    if (abs(candStart - startMs) > SAME_LINE_TOLERANCE_MS) break
                    if (mapVoiceAgent(candidate.agent) != agent) break
                    if (candidate.value.isBlank() && candidate.words.isEmpty()) break
                    groupEnd++
                }
            }

            val group = rawLines.subList(idx, groupEnd)
            val item = group.firstOrNull { it.isWordSynced } ?: group.first()
            var inlineTranslation: String? = null
            var inlineRomanization: String? = null
            for (extra in group) {
                if (extra === item) continue
                val extraText = extra.value.trim()
                if (extraText.isEmpty() || extraText == item.value.trim()) continue
                if (inlineTranslation == null) {
                    inlineTranslation = extraText
                } else if (inlineRomanization == null) {
                    inlineRomanization = extraText
                }
            }

            val nextLineStart = findNextChronologicalLineStart(
                rawLines = rawLines,
                fromIndex = groupEnd,
                currentStartMs = startMs,
                isBackground = agent == VoiceAgent.BACKGROUND,
            )

            // Support servers that strip leading `[mm:ss.xx]` into `line.start` but leave inline
            // `<mm:ss.xx>` ELRC word tags inside `line.value`.
            val words: ImmutableList<LyricWord>
            val text: String
            if (item.words.isNotEmpty()) {
                words = convertWords(item = item, lineStartMs = startMs, nextLineStartMs = nextLineStart)
                text = item.value.trim().ifEmpty { LyricsTimestampUtil.joinWordsText(words) }
            } else if (track.synced && INLINE_WORD_TAG_REGEX.containsMatchIn(item.value)) {
                val parsedWords = inlineElrcParser.parseInlineWordTimestamps(item.value, startMs)
                if (parsedWords.isNotEmpty()) {
                    val lastWord = parsedWords.last()
                    val cappedWords = if (nextLineStart != null && lastWord.endTimeMs > nextLineStart && nextLineStart >= lastWord.startTimeMs) {
                        parsedWords.dropLast(1) + lastWord.copy(endTimeMs = nextLineStart)
                    } else {
                        parsedWords
                    }
                    words = cappedWords.toImmutableList()
                    text = LyricsTimestampUtil.joinWordsText(cappedWords)
                } else {
                    words = persistentListOf()
                    text = item.value.trim()
                }
            } else {
                words = persistentListOf()
                text = item.value.trim()
            }

            val endMs = (item.endMs ?: words.lastOrNull()?.endTimeMs)?.coerceAtLeast(startMs)

            if (text.isEmpty() && words.isEmpty()) {
                idx = groupEnd
                continue
            }

            val line = LyricLine(
                startTimeMs = startMs,
                endTimeMs = endMs,
                text = text,
                words = words,
                translation = inlineTranslation,
                romanization = inlineRomanization,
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
                    idx = groupEnd
                    continue
                }
            }

            result.add(line)
            idx = groupEnd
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
        primaryTrack: SubsonicStructuredLyrics,
        primaryLines: List<LyricLine>,
        secondaryTracks: List<SubsonicStructuredLyrics>,
        isSynced: Boolean,
    ): List<LyricLine> {
        if (secondaryTracks.isEmpty()) return primaryLines
        val mutable = primaryLines.toMutableList()
        val primaryLang = normalizeLangCode(primaryTrack.lang)

        for (extra in secondaryTracks) {
            if (!isEligibleBilingualSecondaryTrack(primaryTrack, primaryLang, extra)) continue

            val isRoman = when (extra.kind?.lowercase()) {
                "pronunciation" -> true
                "translation" -> false
                else -> isLikelyRomanizationLang(extra.lang)
            }
            val offsetDeltaMs = extra.offsetMs - primaryTrack.offsetMs
            for (i in mutable.indices) {
                val target = mutable[i]
                val matchedText = findMatchingLineText(
                    extra = extra,
                    index = i,
                    startTimeMs = target.startTimeMs,
                    offsetDeltaMs = offsetDeltaMs,
                    isSynced = isSynced,
                ) ?: continue
                if (matchedText.equals(target.text, ignoreCase = true)) continue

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

    private fun isEligibleBilingualSecondaryTrack(
        primary: SubsonicStructuredLyrics,
        primaryLang: String?,
        extra: SubsonicStructuredLyrics,
    ): Boolean {
        val kind = extra.kind?.lowercase()
        if (kind == "translation" || kind == "pronunciation") return true
        // Never attach another `main` track (e.g. unsynced embedded fallback alongside synced sidecar)
        // as a translation layer.
        if (kind == "main") return false

        val extraLang = normalizeLangCode(extra.lang)
        // If primary is synced and extra is an unsynced track without an explicit distinct language,
        // it is usually a duplicate fallback rather than a translation.
        if (primary.synced && !extra.synced) {
            if (extraLang == null || extraLang == primaryLang) return false
        }
        // Two tracks with the exact same non-null language (and not romanization) are redundant main tracks.
        if (primaryLang != null && extraLang == primaryLang && !isLikelyRomanizationLang(extra.lang)) {
            return false
        }
        return true
    }

    private fun normalizeLangCode(raw: String?): String? {
        val norm = raw?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        if (norm == "xxx" || norm == "und" || norm == "unknown") return null
        return norm.substringBefore('-').substringBefore('_')
    }

    private fun findMatchingLineText(
        extra: SubsonicStructuredLyrics,
        index: Int,
        startTimeMs: Long,
        offsetDeltaMs: Long,
        isSynced: Boolean,
    ): String? {
        if (isSynced && extra.synced) {
            val byTime = extra.lines.minByOrNull { line ->
                val t = line.startMs ?: Long.MAX_VALUE
                if (t == Long.MAX_VALUE) Long.MAX_VALUE else abs((t + offsetDeltaMs) - startTimeMs)
            }
            val matchedStart = byTime?.startMs
            if (matchedStart != null && abs((matchedStart + offsetDeltaMs) - startTimeMs) <= BILINGUAL_MATCH_TOLERANCE_MS) {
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

    private fun shouldDelegateRawRichPayload(
        primary: SubsonicStructuredLyrics,
        joinedRaw: String,
    ): Boolean {
        val head = joinedRaw.trimStart().take(4096)
        if (head.contains("<tt", ignoreCase = true) && (head.startsWith("<") || head.startsWith("\uFEFF<"))) {
            return true
        }
        if (RAW_LRC_LINE_REGEX.containsMatchIn(head)) {
            return true
        }
        if (!primary.synced && SRT_ARROW_REGEX.containsMatchIn(head)) {
            return true
        }
        return false
    }

    companion object {
        const val PRIORITY: Int = 10
        private const val SAME_LINE_TOLERANCE_MS: Long = 20L
        private const val BILINGUAL_MATCH_TOLERANCE_MS: Long = 250L
        private val INLINE_WORD_TAG_REGEX = Regex("""<(?:(\d{1,2}):)?(\d{1,3}):(\d{1,2})(?:[.:,](\d{1,4}))?>""")
        private val RAW_LRC_LINE_REGEX = Regex("""(?m)^\s*\[(?:\d{1,2}:)?\d{1,3}:\d{1,2}(?:[.:,]\d{1,4})?]""")
        private val SRT_ARROW_REGEX = Regex("""(?:\d{1,2}:)?\d{1,2}:\d{1,2}[.,]\d{1,3}\s*-->\s*(?:\d{1,2}:)?\d{1,2}:\d{1,2}[.,]\d{1,3}""")
    }
}
