package com.amplayer.navidrome.core.lyrics.parser

import com.amplayer.navidrome.core.model.LyricLine
import com.amplayer.navidrome.core.model.LyricWord
import com.amplayer.navidrome.core.source.PluginStructuredLyricLine
import com.amplayer.navidrome.core.source.PluginStructuredLyricWord
import kotlin.math.abs
import kotlinx.collections.immutable.toImmutableList
import org.w3c.dom.Element
import org.w3c.dom.Node

/**
 * Timed pronunciation token (such as Japanese romaji or Cantonese jyutping with tone digits)
 * extracted from TTML, YRC, ELRC, or structured plugin romanization tracks.
 */
internal data class TimedPronunciationSpan(
    val text: String,
    val startTimeMs: Long,
    val endTimeMs: Long,
    val hasTrailingSpace: Boolean = false,
)

/**
 * Aligns timed word-level romanization/jyutping spans onto primary [LyricWord] lists by timestamp
 * overlap, and falls back safely (`null`) when only unaligned whole-line romanization is available.
 */
internal object LyricsWordPronunciationAligner {

    private const val MAX_NEAREST_TOLERANCE_MS: Long = 220L
    private val WHITESPACE_REGEX = Regex("\\s+")
    private val YRC_LINE_REGEX = Regex("""^\[(\d+),(\d+)](.+)$""")
    private val YRC_WORD_REGEX = Regex("""\((\d+),(\d+)(?:,-?\d+)?\)(.*?)(?=\(\d+,\d+(?:,-?\d+)?\)|$)""")

    /**
     * Extracts explicitly timed child `<span>` elements from a TTML `<span ttm:role="x-roman">`
     * or `<transliteration><text>` element. Returns an empty list when the element contains only
     * untimed line-level text so callers fall back safely to whole-line romanization.
     */
    fun extractTtmlTimedSpans(
        container: Element,
        fallbackLineEndMs: Long? = null,
    ): List<TimedPronunciationSpan> {
        val raw = ArrayList<RawTtmlSpan>()
        val children = container.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i)
            when (node.nodeType) {
                Node.TEXT_NODE -> {
                    if (node.textContent.orEmpty().any { it.isWhitespace() } && raw.isNotEmpty()) {
                        raw[raw.lastIndex] = raw.last().copy(hasTrailingSpace = true)
                    }
                }
                Node.ELEMENT_NODE -> {
                    val el = node as Element
                    if (!el.localOrTagName().equals("span", ignoreCase = true)) continue
                    if (el.attrByLocalName("role")?.equals("x-bg", ignoreCase = true) == true) continue
                    val begin = LyricsTimestampUtil.parseTtmlTimeMs(el.attrByLocalName("begin")) ?: continue
                    val end = LyricsTimestampUtil.parseTtmlTimeMs(el.attrByLocalName("end"))
                    val rawText = el.textContent.orEmpty()
                    val hasLeadingSpace = rawText.isNotEmpty() && rawText.first().isWhitespace()
                    val hasTrailingSpace = rawText.isNotEmpty() && rawText.last().isWhitespace()
                    val trimmed = rawText.replace(WHITESPACE_REGEX, " ").trim()
                    if (trimmed.isEmpty()) {
                        if (rawText.any { it.isWhitespace() } && raw.isNotEmpty()) {
                            raw[raw.lastIndex] = raw.last().copy(hasTrailingSpace = true)
                        }
                        continue
                    }
                    if (hasLeadingSpace && raw.isNotEmpty()) {
                        raw[raw.lastIndex] = raw.last().copy(hasTrailingSpace = true)
                    }
                    raw.add(
                        RawTtmlSpan(
                            text = trimmed,
                            startMs = begin,
                            explicitEndMs = end,
                            hasTrailingSpace = hasTrailingSpace,
                        ),
                    )
                }
            }
        }
        if (raw.isEmpty()) return emptyList()
        return raw.mapIndexed { idx, item ->
            val inferredEnd = item.explicitEndMs
                ?: raw.getOrNull(idx + 1)?.startMs
                ?: fallbackLineEndMs
                ?: item.startMs
            TimedPronunciationSpan(
                text = item.text,
                startTimeMs = item.startMs,
                endTimeMs = inferredEnd.coerceAtLeast(item.startMs),
                hasTrailingSpace = item.hasTrailingSpace && idx < raw.lastIndex,
            )
        }
    }

    fun fromLyricWords(words: List<LyricWord>): List<TimedPronunciationSpan> =
        words.mapNotNull { word ->
            val trimmed = word.text.replace(WHITESPACE_REGEX, " ").trim()
            if (trimmed.isEmpty()) {
                null
            } else {
                TimedPronunciationSpan(
                    text = trimmed,
                    startTimeMs = word.startTimeMs,
                    endTimeMs = word.endTimeMs,
                    hasTrailingSpace = word.isTrailingSpace,
                )
            }
        }

    fun fromPluginWords(
        words: List<PluginStructuredLyricWord>,
        offsetMs: Long,
    ): List<TimedPronunciationSpan> {
        if (words.isEmpty()) return emptyList()
        val out = ArrayList<TimedPronunciationSpan>(words.size)
        for (src in words) {
            val raw = src.text
            if (raw.isEmpty()) continue
            val hasLeadingSpace = raw.first().isWhitespace()
            val hasTrailingSpace = raw.last().isWhitespace()
            val trimmed = raw.replace(WHITESPACE_REGEX, " ").trim()
            if (trimmed.isEmpty()) {
                if (out.isNotEmpty()) out[out.lastIndex] = out.last().copy(hasTrailingSpace = true)
                continue
            }
            if (hasLeadingSpace && out.isNotEmpty()) {
                out[out.lastIndex] = out.last().copy(hasTrailingSpace = true)
            }
            val start = (src.startMs.coerceAtLeast(0L) + offsetMs).coerceAtLeast(0L)
            val end = (src.endMs.coerceAtLeast(src.startMs.coerceAtLeast(0L)) + offsetMs).coerceAtLeast(start)
            out.add(
                TimedPronunciationSpan(
                    text = trimmed,
                    startTimeMs = start,
                    endTimeMs = end,
                    hasTrailingSpace = hasTrailingSpace,
                ),
            )
        }
        if (out.isNotEmpty() && out.last().hasTrailingSpace) {
            out[out.lastIndex] = out.last().copy(hasTrailingSpace = false)
        }
        return out
    }

    fun extractPluginLineSpans(
        line: PluginStructuredLyricLine,
        offsetMs: Long,
        inlineElrcParser: ElrcLyricsParser,
    ): List<TimedPronunciationSpan> {
        if (line.words.isNotEmpty()) {
            return fromPluginWords(line.words, offsetMs)
        }
        val rawStartMs = line.startMs.coerceAtLeast(0L)
        val parsed = inlineElrcParser.parseInlineWordTimestamps(line.text, rawStartMs)
        if (parsed.isEmpty()) return emptyList()
        return parsed.map { w ->
            val ws = (w.startTimeMs + offsetMs).coerceAtLeast(0L)
            val we = (w.endTimeMs + offsetMs).coerceAtLeast(ws)
            TimedPronunciationSpan(w.text, ws, we, w.isTrailingSpace)
        }
    }

    fun parseExternalLayerLines(
        rawLayer: String,
        parserRegistry: LyricsParserRegistry,
        baseContext: LyricsParseContext,
        shiftFn: (List<LyricLine>, Long) -> List<LyricLine>,
    ): List<LyricLine> {
        val trimmed = rawLayer.trim()
        if (trimmed.isEmpty()) return emptyList()
        val yrcLines = parseYrcLines(trimmed)
        if (yrcLines.isNotEmpty()) {
            return if (baseContext.baseOffsetMs != 0L) shiftFn(yrcLines, baseContext.baseOffsetMs) else yrcLines
        }
        return parserRegistry.parse(trimmed, baseContext)?.lines.orEmpty()
    }

    fun applyRomanizationToLine(
        line: LyricLine,
        timedSpans: List<TimedPronunciationSpan>,
        fallbackText: String?,
    ): LyricLine {
        val aligned = if (line.words.isNotEmpty() && !line.hasWordRomanization && timedSpans.isNotEmpty()) {
            alignToWords(line.words, timedSpans)
        } else {
            null
        }
        val romanText = line.romanization ?: fallbackText?.trim()?.takeIf { it.isNotEmpty() }
            ?: if (timedSpans.isNotEmpty()) joinSpansText(timedSpans).takeIf { it.isNotEmpty() } else null
        return if (aligned == null && romanText == line.romanization) {
            line
        } else {
            line.copy(
                words = aligned?.toImmutableList() ?: line.words,
                romanization = romanText,
            )
        }
    }

    fun mergeExternalLayer(
        primary: List<LyricLine>,
        overlay: List<LyricLine>,
        isRomanization: Boolean,
        toleranceMs: Long,
    ): List<LyricLine> = primary.map { line ->
        val alreadySet = if (isRomanization) {
            !line.romanization.isNullOrBlank() && (line.hasWordRomanization || line.words.isEmpty())
        } else {
            !line.translation.isNullOrBlank()
        }
        if (alreadySet) return@map line
        val best = overlay.asSequence()
            .filter { it.text.isNotBlank() || it.words.isNotEmpty() }
            .minByOrNull { abs(it.startTimeMs - line.startTimeMs) }
        if (best != null && abs(best.startTimeMs - line.startTimeMs) <= toleranceMs) {
            if (isRomanization) {
                applyRomanizationToLine(line, fromLyricWords(best.words), best.text)
            } else {
                line.copy(translation = best.text.trim())
            }
        } else {
            line
        }
    }

    /**
     * Parses YRC word-timed lines (`[lineStart,lineDur](wordStart,wordDur,0)text`) into [LyricLine]s.
     */
    fun parseYrcLines(rawYrc: String): List<LyricLine> {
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
                    if (words.isNotEmpty()) words[words.lastIndex] = words.last().copy(isTrailingSpace = true)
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
            val fullText = if (words.isNotEmpty()) LyricsTimestampUtil.joinWordsText(words) else body.trim()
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
        lines.sortBy { it.startTimeMs }
        return lines
    }

    fun joinSpansText(spans: List<TimedPronunciationSpan>): String {
        if (spans.isEmpty()) return ""
        val sb = StringBuilder(spans.size * 6)
        for (i in spans.indices) {
            val span = spans[i]
            if (i > 0) {
                val prev = spans[i - 1]
                if (shouldInsertJoinSpace(prev, span)) sb.append(' ')
            }
            sb.append(span.text)
        }
        return sb.toString().trim()
    }

    /**
     * Aligns [spans] onto [primaryWords] by timestamp overlap.
     *
     * Returns `null` when alignment is unavailable or unreliable (for example, when a multi-word
     * line has only a single line-wide romanization span, or timestamps do not overlap) so callers
     * preserve whole-line romanization safely without blind whitespace/character splitting.
     */
    fun alignToWords(
        primaryWords: List<LyricWord>,
        spans: List<TimedPronunciationSpan>,
    ): List<LyricWord>? {
        if (primaryWords.isEmpty() || spans.isEmpty()) return null
        val validSpans = spans.mapNotNull { span ->
            val cleaned = span.text.replace(WHITESPACE_REGEX, " ").trim()
            if (cleaned.isEmpty()) null else span.copy(text = cleaned)
        }
        if (validSpans.isEmpty()) return null

        val contentIndices = primaryWords.indices.filter { !isPunctuationOnly(primaryWords[it].text) }
        val targetIndices = if (contentIndices.isNotEmpty()) contentIndices else primaryWords.indices.toList()
        val contentWordCount = targetIndices.size

        // Reject line-wide single span on multi-word lines so we never force-split or misplace.
        if (contentWordCount > 1 && validSpans.size <= 1) return null

        // Reject degenerate zero-duration spans all pinned to one identical timestamp.
        val firstStart = validSpans.first().startTimeMs
        if (contentWordCount > 1 && validSpans.size > 1 &&
            validSpans.all { it.startTimeMs == firstStart && it.endTimeMs == firstStart }
        ) {
            return null
        }

        val assignments = HashMap<Int, MutableList<TimedPronunciationSpan>>(targetIndices.size)
        var matchedSpanCount = 0
        var lastMatchedWordIdx = -1

        for (span in validSpans) {
            val matchedIdx = findBestWordIndex(
                primaryWords = primaryWords,
                targetIndices = targetIndices,
                span = span,
                lastMatchedWordIdx = lastMatchedWordIdx,
            )
            if (matchedIdx >= 0) {
                assignments.getOrPut(matchedIdx) { ArrayList(2) }.add(span)
                matchedSpanCount += 1
                if (matchedIdx > lastMatchedWordIdx) lastMatchedWordIdx = matchedIdx
            }
        }

        val matchedWordCount = assignments.size
        if (matchedWordCount == 0) return null
        if (contentWordCount >= 2 && matchedWordCount < 2) return null
        if (matchedWordCount * 2 < contentWordCount) return null
        if (matchedSpanCount * 5 < validSpans.size * 3) return null

        return primaryWords.mapIndexed { idx, word ->
            val matched = assignments[idx]
            if (matched.isNullOrEmpty() || word.hasRomanization) {
                word
            } else {
                word.copy(romanization = joinSpansText(matched))
            }
        }
    }

    private fun findBestWordIndex(
        primaryWords: List<LyricWord>,
        targetIndices: List<Int>,
        span: TimedPronunciationSpan,
        lastMatchedWordIdx: Int,
    ): Int {
        var bestIdx = -1
        var bestOverlap = 0L
        var bestStartDiff = Long.MAX_VALUE
        var bestMonotonic = false

        val spanHasDuration = span.endTimeMs > span.startTimeMs
        if (spanHasDuration) {
            for (idx in targetIndices) {
                val word = primaryWords[idx]
                val overlap = minOf(span.endTimeMs, word.endTimeMs) - maxOf(span.startTimeMs, word.startTimeMs)
                if (overlap <= 0L) continue
                val startDiff = abs(span.startTimeMs - word.startTimeMs)
                val isMonotonic = idx >= lastMatchedWordIdx
                val better = when {
                    overlap > bestOverlap -> true
                    overlap == bestOverlap && isMonotonic != bestMonotonic -> isMonotonic
                    overlap == bestOverlap && startDiff < bestStartDiff -> true
                    else -> false
                }
                if (better) {
                    bestIdx = idx
                    bestOverlap = overlap
                    bestStartDiff = startDiff
                    bestMonotonic = isMonotonic
                }
            }
            if (bestIdx >= 0) return bestIdx
        }

        // Fallback for point timestamps (duration == 0) or slight timing offset between tracks.
        var nearestIdx = -1
        var nearestDiff = Long.MAX_VALUE
        var nearestMonotonic = false
        for (idx in targetIndices) {
            val word = primaryWords[idx]
            val diff = abs(span.startTimeMs - word.startTimeMs)
            if (diff > MAX_NEAREST_TOLERANCE_MS) continue
            val isMonotonic = idx >= lastMatchedWordIdx
            val better = when {
                diff < nearestDiff -> true
                diff == nearestDiff && isMonotonic != nearestMonotonic -> isMonotonic
                else -> false
            }
            if (better) {
                nearestIdx = idx
                nearestDiff = diff
                nearestMonotonic = isMonotonic
            }
        }
        return nearestIdx
    }

    private fun shouldInsertJoinSpace(
        prev: TimedPronunciationSpan,
        next: TimedPronunciationSpan,
    ): Boolean {
        if (prev.hasTrailingSpace) return true
        val prevLast = prev.text.lastOrNull() ?: return false
        val nextFirst = next.text.firstOrNull() ?: return false
        return prevLast.isDigit() && nextFirst.isLetter()
    }

    private fun isPunctuationOnly(text: String): Boolean {
        val trimmed = text.trim()
        return trimmed.isNotEmpty() && trimmed.none { it.isLetterOrDigit() }
    }

    private data class RawTtmlSpan(
        val text: String,
        val startMs: Long,
        val explicitEndMs: Long?,
        val hasTrailingSpace: Boolean,
    )
}
