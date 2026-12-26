package com.amplayer.navidrome.core.lyrics.parser

import com.amplayer.navidrome.core.model.LyricLine
import com.amplayer.navidrome.core.model.LyricRubySpan
import com.amplayer.navidrome.core.model.LyricWord
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList

/**
 * Pure parser for inline Japanese bracket furigana (full-width and half-width kanji-plus-kana
 * annotations) across both single-string lines and multi-token karaoke word streams (YRC/QRC/KRC/ELRC).
 *
 * Strictly extracts verified kanji stem + kana reading pairs while preserving ordinary parentheses,
 * backing vocals, English/numeric annotations, musical cue labels, and unannotated kanji verbatim.
 */
internal object LyricsRubyParser {

    internal data class ParsedRubyText(val baseText: String, val rubySpans: List<LyricRubySpan>)

    private data class CrossWordCloseMatch(
        val reading: String, val consumedFromQueue: Int, val closeCharIndex: Int,
        val closeWord: LyricWord, val maxPureReadingEndMs: Long,
    )

    private data class StemCollection(
        val removeFromOutStart: Int, val hadSpaceBeforeParen: Boolean, val prefixText: String,
        val stemStart: Int, val stemEnd: Int, val mergedStartMs: Long, val mergedEndMs: Long,
        val mergedRomanization: String?, val preservedRubySpans: List<LyricRubySpan>, val usesCurrentPrefix: Boolean,
    )

    private const val FULLWIDTH_OPEN: Char = '\uFF08'
    private const val FULLWIDTH_CLOSE: Char = '\uFF09'
    private const val FULLWIDTH_SPACE: Char = '\u3000'
    private const val PROLONGED_SOUND_MARK: Char = '\u30FC'
    private const val IDEOGRAPHIC_ITERATION: Char = '\u3005'
    private const val IDEOGRAPHIC_CLOSING: Char = '\u3006'
    private const val IDEOGRAPHIC_ZERO: Char = '\u3007'
    private const val SMALL_KA: Char = '\u30F5'
    private const val SMALL_KE: Char = '\u30F6'
    private const val MAX_READING_LENGTH: Int = 20

    // Common Japanese musical/vocal cue markers inside parentheses that must never be treated as furigana.
    private val NON_RUBY_MUSICAL_CUES: Set<String> = setOf(
        "\u30B3\u30FC\u30E9\u30B9", "\u30CF\u30E2\u30EA", "\u30BB\u30EA\u30D5", "\u30E9\u30C3\u30D7",
        "\u30BD\u30ED", "\u30E6\u30CB\u30BE\u30F3", "\u30A2\u30C9\u30EA\u30D6", "\u30D5\u30A7\u30A4\u30AF",
        "\u30B7\u30E3\u30A6\u30C8", "\u30A6\u30A3\u30B9\u30D1\u30FC", "\u30A4\u30F3\u30C8\u30ED", "\u30A2\u30A6\u30C8\u30ED",
        "\u30D6\u30EC\u30A4\u30AF", "\u30B5\u30D3", "\u30B3\u30FC\u30E9\u30B9\u30D1\u30FC\u30C8",
        "\u3053\u30FC\u3089\u3059", "\u306F\u3082\u308A", "\u305B\u308A\u3075", "\u3055\u3073",
    )

    fun extractTrackFurigana(lines: List<LyricLine>): List<LyricLine> {
        if (lines.isEmpty()) return lines
        var changed = false
        val out = ArrayList<LyricLine>(lines.size)
        for (line in lines) {
            val extracted = extractLineFurigana(line)
            if (extracted !== line) changed = true
            out.add(extracted)
        }
        return if (changed) out else lines
    }

    fun extractLineFurigana(line: LyricLine): LyricLine {
        val updatedBg = if (line.backgroundLines.isEmpty()) {
            line.backgroundLines
        } else {
            val extractedBg = extractTrackFurigana(line.backgroundLines)
            if (extractedBg === line.backgroundLines) line.backgroundLines else extractedBg.toImmutableList()
        }

        if (line.words.isEmpty()) {
            if (line.rubySpans.isNotEmpty() || !containsParen(line.text)) {
                return if (updatedBg === line.backgroundLines) line else line.copy(backgroundLines = updatedBg)
            }
            val parsed = parseInlineFurigana(line.text)
            if (parsed.rubySpans.isEmpty()) {
                return if (updatedBg === line.backgroundLines) line else line.copy(backgroundLines = updatedBg)
            }
            return line.copy(text = parsed.baseText, rubySpans = parsed.rubySpans.toImmutableList(), backgroundLines = updatedBg)
        }

        if (line.words.none { containsParen(it.text) }) {
            return if (updatedBg === line.backgroundLines) line else line.copy(backgroundLines = updatedBg)
        }
        val updatedWords = extractWordsFurigana(line.words)
        if (updatedWords === line.words) {
            return if (updatedBg === line.backgroundLines) line else line.copy(backgroundLines = updatedBg)
        }
        val rebuiltText = LyricsTimestampUtil.joinWordsText(updatedWords).ifEmpty { line.text }
        return line.copy(text = rebuiltText, words = updatedWords.toImmutableList(), backgroundLines = updatedBg)
    }

    fun parseInlineFurigana(rawText: String): ParsedRubyText {
        if (!containsParen(rawText)) return ParsedRubyText(baseText = rawText, rubySpans = emptyList())
        val out = StringBuilder(rawText.length)
        val spans = ArrayList<LyricRubySpan>(4)
        var i = 0
        val length = rawText.length

        while (i < length) {
            val ch = rawText[i]
            val expectedClose = matchingCloseParen(ch)
            if (expectedClose != null) {
                val closeIdx = findClosingParen(rawText, i + 1, expectedClose)
                if (closeIdx > i + 1) {
                    val reading = rawText.substring(i + 1, closeIdx)
                    if (isValidFuriganaReading(reading)) {
                        val minStemStart = spans.lastOrNull()?.endIndex ?: 0
                        val stemEnd = trimTrailingInlineSpaces(out, minStemStart)
                        val hadLeadingSpace = stemEnd < out.length
                        val stemStart = findKanjiStemStart(out, minStemStart, stemEnd)
                        val stemLen = stemEnd - stemStart
                        if (stemLen > 0 && isPlausibleReadingLength(stemLen, reading.length)) {
                            if (hadLeadingSpace) out.setLength(stemEnd)
                            spans.add(LyricRubySpan(stemStart, stemEnd, reading))
                            i = closeIdx + 1
                            if (hadLeadingSpace && i + 1 < length && isInlineRubySpace(rawText[i]) && isJapaneseChar(rawText[i + 1])) {
                                i += 1
                            }
                            continue
                        }
                    }
                }
            }
            out.append(ch)
            i += 1
        }
        return if (spans.isEmpty()) ParsedRubyText(rawText, emptyList()) else ParsedRubyText(out.toString(), spans)
    }

    private fun extractWordsFurigana(words: List<LyricWord>): List<LyricWord> {
        var changed = false
        val out = ArrayList<LyricWord>(words.size)
        val queue = ArrayDeque<LyricWord>(words)

        while (queue.isNotEmpty()) {
            var current = queue.removeFirst()
            var scanFrom = current.rubySpans.lastOrNull()?.endIndex ?: 0
            var emittedSeparately = false

            while (scanFrom < current.text.length) {
                val openIdx = findNextOpenParen(current.text, scanFrom)
                if (openIdx < 0) break
                val expectedClose = matchingCloseParen(current.text[openIdx]) ?: break
                val closeMatch = findCrossWordClose(current, openIdx, expectedClose, queue)
                if (closeMatch == null || !isValidFuriganaReading(closeMatch.reading)) {
                    scanFrom = openIdx + 1
                    continue
                }
                val stem = collectPrecedingKanjiStem(out, current, openIdx, closeMatch.reading.length)
                if (stem == null) {
                    scanFrom = openIdx + 1
                    continue
                }

                repeat(closeMatch.consumedFromQueue) { queue.removeFirst() }
                while (out.size > stem.removeFromOutStart) out.removeAt(out.lastIndex)

                val rawRemainder = closeMatch.closeWord.text.substring(closeMatch.closeCharIndex + 1)
                val remainderIsOnlySpace = rawRemainder.isNotEmpty() && isInlineSpaceOnly(rawRemainder)
                val remainder = when {
                    remainderIsOnlySpace -> ""
                    stem.hadSpaceBeforeParen && rawRemainder.length >= 2 &&
                        isInlineRubySpace(rawRemainder[0]) && isJapaneseChar(rawRemainder[1]) -> rawRemainder.substring(1)
                    else -> rawRemainder
                }
                val newRubySpans = (stem.preservedRubySpans + LyricRubySpan(stem.stemStart, stem.stemEnd, closeMatch.reading)).toImmutableList()
                changed = true

                if (closeMatch.consumedFromQueue == 0 && stem.usesCurrentPrefix) {
                    val trailingSpace = if (remainder.isEmpty()) {
                        resolveTrailingSpaceAfterStrip(stem.hadSpaceBeforeParen, current.isTrailingSpace || remainderIsOnlySpace, queue)
                    } else current.isTrailingSpace
                    current = current.copy(
                        text = stem.prefixText + remainder, startTimeMs = stem.mergedStartMs,
                        endTimeMs = maxOf(stem.mergedEndMs, current.endTimeMs, stem.mergedStartMs),
                        isTrailingSpace = trailingSpace, romanization = stem.mergedRomanization, rubySpans = newRubySpans,
                    )
                    scanFrom = stem.prefixText.length
                } else {
                    val mergedEnd = if (remainder.isEmpty()) {
                        maxOf(stem.mergedEndMs, closeMatch.maxPureReadingEndMs, closeMatch.closeWord.endTimeMs, stem.mergedStartMs)
                    } else {
                        maxOf(stem.mergedEndMs, closeMatch.maxPureReadingEndMs, stem.mergedStartMs)
                    }
                    val mergedTrailingSpace = if (remainder.isEmpty()) {
                        resolveTrailingSpaceAfterStrip(stem.hadSpaceBeforeParen, closeMatch.closeWord.isTrailingSpace || remainderIsOnlySpace, queue)
                    } else false
                    out.add(
                        LyricWord(
                            text = stem.prefixText, startTimeMs = stem.mergedStartMs, endTimeMs = mergedEnd,
                            isTrailingSpace = mergedTrailingSpace, romanization = stem.mergedRomanization, rubySpans = newRubySpans,
                        ),
                    )
                    if (remainder.isNotEmpty()) {
                        queue.addFirst(closeMatch.closeWord.copy(text = remainder, rubySpans = persistentListOf()))
                    }
                    emittedSeparately = true
                    break
                }
            }
            if (!emittedSeparately) out.add(current)
        }
        return if (changed) out else words
    }

    private fun findCrossWordClose(
        openWord: LyricWord, openIdx: Int, expectedClose: Char, queue: ArrayDeque<LyricWord>,
    ): CrossWordCloseMatch? {
        val reading = StringBuilder(8)
        for (i in (openIdx + 1) until openWord.text.length) {
            val ch = openWord.text[i]
            if (ch == expectedClose) {
                return if (reading.isEmpty()) null else CrossWordCloseMatch(reading.toString(), 0, i, openWord, 0L)
            }
            if (isDisallowedInsideParen(ch) || reading.length >= MAX_READING_LENGTH) return null
            reading.append(ch)
        }
        if (openWord.isTrailingSpace) {
            if (reading.length >= MAX_READING_LENGTH) return null
            reading.append(' ')
        }
        var maxPureReadingEndMs = openWord.endTimeMs
        for (qIdx in 0 until queue.size) {
            val tok = queue[qIdx]
            if (tok.rubySpans.isNotEmpty()) return null
            for (cIdx in tok.text.indices) {
                val ch = tok.text[cIdx]
                if (ch == expectedClose) {
                    return if (reading.isEmpty()) null else CrossWordCloseMatch(reading.toString(), qIdx + 1, cIdx, tok, maxPureReadingEndMs)
                }
                if (isDisallowedInsideParen(ch) || reading.length >= MAX_READING_LENGTH) return null
                reading.append(ch)
            }
            maxPureReadingEndMs = maxOf(maxPureReadingEndMs, tok.endTimeMs)
            if (tok.isTrailingSpace) {
                if (reading.length >= MAX_READING_LENGTH) return null
                reading.append(' ')
            }
        }
        return null
    }

    private fun collectPrecedingKanjiStem(
        out: List<LyricWord>, current: LyricWord, openIdx: Int, readingLength: Int,
    ): StemCollection? {
        val minCurrentStart = current.rubySpans.lastOrNull()?.endIndex ?: 0
        val rawPrefix = current.text.substring(0, openIdx)
        val prefixTrimEnd = trimTrailingInlineSpaces(rawPrefix, minCurrentStart)

        if (prefixTrimEnd > minCurrentStart) {
            val hadSpace = prefixTrimEnd < rawPrefix.length
            val prefixPart = rawPrefix.substring(0, prefixTrimEnd)
            val canWalkOut = minCurrentStart == 0 && !isInlineRubySpace(rawPrefix[0]) &&
                allKanjiStemCandidates(rawPrefix, 0, prefixTrimEnd) && out.isNotEmpty() && canChainFromOutWord(out.last())
            if (!canWalkOut) {
                val stemStart = findKanjiStemStart(rawPrefix, minCurrentStart, prefixTrimEnd)
                val stemLen = prefixTrimEnd - stemStart
                if (stemLen <= 0 || !isPlausibleReadingLength(stemLen, readingLength)) return null
                return StemCollection(
                    out.size, hadSpace, prefixPart, stemStart, prefixTrimEnd,
                    current.startTimeMs, current.endTimeMs, current.romanization, current.rubySpans, true,
                )
            }
            return resolveOutStemCollection(
                out = out, lastOutIdx = out.lastIndex, lastOutEnd = out.last().text.length,
                suffixText = prefixPart, suffixWord = current, hadSpaceBeforeParen = hadSpace, readingLength = readingLength,
            )
        }

        if (minCurrentStart > 0 || out.isEmpty()) return null
        var lastNonSpaceIdx = out.lastIndex
        while (lastNonSpaceIdx >= 0 && out[lastNonSpaceIdx].rubySpans.isEmpty() && isInlineSpaceOnly(out[lastNonSpaceIdx].text)) {
            lastNonSpaceIdx -= 1
        }
        if (lastNonSpaceIdx < 0) return null
        val lastTok = out[lastNonSpaceIdx]
        val lastTokMinStart = lastTok.rubySpans.lastOrNull()?.endIndex ?: 0
        val lastTokTrimEnd = trimTrailingInlineSpaces(lastTok.text, lastTokMinStart)
        if (lastTokTrimEnd <= lastTokMinStart) return null
        val hadSpace = openIdx > 0 || lastNonSpaceIdx < out.lastIndex || lastTok.isTrailingSpace || lastTokTrimEnd < lastTok.text.length
        return resolveOutStemCollection(
            out = out, lastOutIdx = lastNonSpaceIdx, lastOutEnd = lastTokTrimEnd,
            suffixText = null, suffixWord = null, hadSpaceBeforeParen = hadSpace, readingLength = readingLength,
        )
    }

    private fun resolveOutStemCollection(
        out: List<LyricWord>, lastOutIdx: Int, lastOutEnd: Int, suffixText: String?,
        suffixWord: LyricWord?, hadSpaceBeforeParen: Boolean, readingLength: Int,
    ): StemCollection? {
        val lastTok = out[lastOutIdx]
        val lastTokMinStart = lastTok.rubySpans.lastOrNull()?.endIndex ?: 0
        var candFirst = if (suffixText != null) {
            walkBackKanjiOutTokens(out, lastOutIdx)
        } else if (
            lastTokMinStart == 0 && !isInlineRubySpace(lastTok.text[0]) &&
            allKanjiStemCandidates(lastTok.text, 0, lastOutEnd) &&
            lastOutIdx > 0 && canChainFromOutWord(out[lastOutIdx - 1])
        ) {
            walkBackKanjiOutTokens(out, lastOutIdx - 1)
        } else {
            lastOutIdx
        }

        val combined = StringBuilder(16).apply {
            for (i in candFirst until lastOutIdx) append(out[i].text)
            append(lastTok.text, 0, lastOutEnd)
            if (suffixText != null) append(suffixText)
        }.toString()
        val minStart = out[candFirst].rubySpans.lastOrNull()?.endIndex ?: 0
        val stemStartInCombined = findKanjiStemStart(combined, minStart, combined.length)
        val stemLen = combined.length - stemStartInCombined
        if (stemLen <= 0 || !isPlausibleReadingLength(stemLen, readingLength)) return null

        val maxTrimIdx = if (suffixText != null) lastOutIdx else lastOutIdx - 1
        var droppedLen = 0
        while (candFirst <= maxTrimIdx && droppedLen + out[candFirst].text.length <= stemStartInCombined) {
            droppedLen += out[candFirst].text.length
            candFirst += 1
        }
        val mergedText = combined.substring(droppedLen)
        val noOutMerged = suffixWord != null && candFirst > lastOutIdx
        val mergedStartMs = if (noOutMerged) suffixWord.startTimeMs else out[candFirst].startTimeMs
        val mergedEndMs = when {
            noOutMerged -> suffixWord.endTimeMs
            suffixWord != null -> maxOf(lastTok.endTimeMs, suffixWord.endTimeMs, mergedStartMs)
            else -> maxOf(lastTok.endTimeMs, mergedStartMs)
        }
        val mergedRoman = if (noOutMerged) suffixWord.romanization else joinRomanizations(out, candFirst, lastOutIdx, suffixWord?.romanization)
        val preservedSpans = if (noOutMerged) suffixWord.rubySpans else out[candFirst].rubySpans
        return StemCollection(
            removeFromOutStart = candFirst, hadSpaceBeforeParen = hadSpaceBeforeParen, prefixText = mergedText,
            stemStart = stemStartInCombined - droppedLen, stemEnd = mergedText.length, mergedStartMs = mergedStartMs,
            mergedEndMs = mergedEndMs, mergedRomanization = mergedRoman, preservedRubySpans = preservedSpans,
            usesCurrentPrefix = suffixWord != null,
        )
    }

    private fun walkBackKanjiOutTokens(out: List<LyricWord>, startIdx: Int): Int {
        var idx = startIdx
        while (idx > 0) {
            val tok = out[idx]
            if ((tok.rubySpans.lastOrNull()?.endIndex ?: 0) > 0 || !allKanjiStemCandidates(tok.text, 0, tok.text.length)) break
            if (!canChainFromOutWord(out[idx - 1])) break
            idx -= 1
        }
        return idx
    }

    private fun canChainFromOutWord(word: LyricWord): Boolean =
        !word.isTrailingSpace && word.text.isNotEmpty() &&
            (word.rubySpans.lastOrNull()?.endIndex ?: 0) < word.text.length &&
            isKanjiStemCandidateChar(word.text.last())

    private fun joinRomanizations(out: List<LyricWord>, fromIdx: Int, toIdx: Int, extra: String?): String? {
        var sb: StringBuilder? = null
        fun appendPart(raw: String?) {
            val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return
            val target = sb ?: StringBuilder(trimmed.length * 2).also { sb = it }
            if (target.isNotEmpty()) target.append(' ')
            target.append(trimmed)
        }
        for (i in fromIdx..toIdx) appendPart(out[i].romanization)
        appendPart(extra)
        return sb?.toString()
    }

    private fun resolveTrailingSpaceAfterStrip(
        hadSpaceBeforeParen: Boolean, rawTrailingSpace: Boolean, queue: ArrayDeque<LyricWord>,
    ): Boolean {
        if (!hadSpaceBeforeParen) return rawTrailingSpace
        val next = queue.firstOrNull() ?: return rawTrailingSpace
        if (rawTrailingSpace) {
            val firstChar = next.text.firstOrNull()
            return !(firstChar != null && isJapaneseChar(firstChar))
        }
        if (next.rubySpans.isEmpty() && isInlineSpaceOnly(next.text)) {
            if (queue.getOrNull(1)?.text?.firstOrNull()?.let(::isJapaneseChar) == true) queue.removeFirst()
        } else if (next.rubySpans.isEmpty() && next.text.length >= 2 && isInlineRubySpace(next.text[0]) && isJapaneseChar(next.text[1])) {
            queue[0] = next.copy(text = next.text.substring(1))
        }
        return false
    }

    private fun containsParen(text: String): Boolean = findNextOpenParen(text, 0) >= 0

    private fun findNextOpenParen(text: String, fromIndex: Int): Int {
        for (i in fromIndex until text.length) {
            if (text[i] == '(' || text[i] == FULLWIDTH_OPEN) return i
        }
        return -1
    }

    private fun matchingCloseParen(open: Char): Char? = when (open) {
        '(' -> ')'
        FULLWIDTH_OPEN -> FULLWIDTH_CLOSE
        else -> null
    }

    private fun findClosingParen(text: String, startIndex: Int, expectedClose: Char): Int {
        for (i in startIndex until text.length) {
            val ch = text[i]
            if (ch == expectedClose) return i
            if (isDisallowedInsideParen(ch)) return -1
        }
        return -1
    }

    private fun isDisallowedInsideParen(ch: Char): Boolean =
        ch == '(' || ch == ')' || ch == FULLWIDTH_OPEN || ch == FULLWIDTH_CLOSE || ch == '\n' || ch == '\r'

    private fun isValidFuriganaReading(reading: String): Boolean {
        if (reading.isEmpty() || reading.length > MAX_READING_LENGTH || reading in NON_RUBY_MUSICAL_CUES) return false
        var hasKanaLetter = false
        for (i in reading.indices) {
            val ch = reading[i]
            when {
                isHiragana(ch) || isKatakana(ch) -> hasKanaLetter = true
                ch == PROLONGED_SOUND_MARK -> Unit
                else -> return false
            }
        }
        return hasKanaLetter
    }

    private fun findKanjiStemStart(text: CharSequence, minStart: Int, endIndex: Int = text.length): Int {
        var idx = endIndex
        var hasHanIdeograph = false
        while (idx > minStart) {
            val ch = text[idx - 1]
            if (isHanIdeograph(ch)) {
                hasHanIdeograph = true
                idx -= 1
            } else if (ch == IDEOGRAPHIC_ITERATION || ch == IDEOGRAPHIC_CLOSING || ch == IDEOGRAPHIC_ZERO) {
                idx -= 1
            } else if (
                (ch == SMALL_KE || ch == SMALL_KA) &&
                idx < endIndex && idx - 1 > minStart &&
                isHanIdeograph(text[idx - 2]) && isHanIdeograph(text[idx])
            ) {
                idx -= 1
            } else {
                break
            }
        }
        return if (hasHanIdeograph) idx else endIndex
    }

    private fun trimTrailingInlineSpaces(text: CharSequence, minStart: Int): Int {
        var idx = text.length
        while (idx > minStart && isInlineRubySpace(text[idx - 1])) idx -= 1
        return idx
    }

    private fun isInlineRubySpace(ch: Char): Boolean = ch == ' ' || ch == FULLWIDTH_SPACE

    private fun isInlineSpaceOnly(text: String): Boolean = text.isNotEmpty() && text.all(::isInlineRubySpace)

    private fun isKanjiStemCandidateChar(ch: Char): Boolean =
        isHanIdeograph(ch) || ch == IDEOGRAPHIC_ITERATION || ch == IDEOGRAPHIC_CLOSING ||
            ch == IDEOGRAPHIC_ZERO || ch == SMALL_KE || ch == SMALL_KA

    private fun allKanjiStemCandidates(text: CharSequence, start: Int, end: Int): Boolean {
        if (start >= end) return false
        for (i in start until end) if (!isKanjiStemCandidateChar(text[i])) return false
        return true
    }

    private fun isJapaneseChar(ch: Char): Boolean =
        isHiragana(ch) || isKatakana(ch) || isHanIdeograph(ch) ||
            ch == PROLONGED_SOUND_MARK || ch == IDEOGRAPHIC_ITERATION ||
            ch == IDEOGRAPHIC_CLOSING || ch == IDEOGRAPHIC_ZERO

    private fun isPlausibleReadingLength(kanjiCount: Int, readingLength: Int): Boolean =
        readingLength <= minOf(MAX_READING_LENGTH, kanjiCount * 5 + 1)

    private fun isHanIdeograph(ch: Char): Boolean =
        ch.code in 0x4E00..0x9FFF || ch.code in 0x3400..0x4DBF || ch.code in 0xF900..0xFAFF

    private fun isHiragana(ch: Char): Boolean = ch.code in 0x3041..0x3096 || ch.code in 0x309D..0x309E

    private fun isKatakana(ch: Char): Boolean = ch.code in 0x30A1..0x30FA || ch.code in 0x30FD..0x30FE
}
