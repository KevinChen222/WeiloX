package com.amplayer.navidrome.core.lyrics.parser

import com.amplayer.navidrome.core.model.LyricLine
import com.amplayer.navidrome.core.model.LyricRubySpan
import com.amplayer.navidrome.core.model.LyricWord
import kotlinx.collections.immutable.toImmutableList

/**
 * Pure parser for inline Japanese bracket furigana such as full-width and half-width
 * kanji-plus-kana annotations.
 *
 * Strictly extracts verified kanji stem + kana reading pairs while preserving ordinary
 * parentheses, backing vocals, English/numeric annotations, musical cue labels, and
 * unannotated kanji verbatim.
 */
internal object LyricsRubyParser {

    internal data class ParsedRubyText(
        val baseText: String,
        val rubySpans: List<LyricRubySpan>,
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

    // Common Japanese musical/vocal cue markers written inside parentheses that must never be
    // treated as furigana readings even if immediately following a kanji character.
    private val NON_RUBY_MUSICAL_CUES: Set<String> = setOf(
        "\u30B3\u30FC\u30E9\u30B9", // chorus (katakana)
        "\u30CF\u30E2\u30EA", // harmony (katakana)
        "\u30BB\u30EA\u30D5", // spoken line (katakana)
        "\u30E9\u30C3\u30D7", // rap (katakana)
        "\u30BD\u30ED", // solo (katakana)
        "\u30E6\u30CB\u30BE\u30F3", // unison (katakana)
        "\u30A2\u30C9\u30EA\u30D6", // ad-lib (katakana)
        "\u30D5\u30A7\u30A4\u30AF", // fake/vocal run (katakana)
        "\u30B7\u30E3\u30A6\u30C8", // shout (katakana)
        "\u30A6\u30A3\u30B9\u30D1\u30FC", // whisper (katakana)
        "\u30A4\u30F3\u30C8\u30ED", // intro (katakana)
        "\u30A2\u30A6\u30C8\u30ED", // outro (katakana)
        "\u30D6\u30EC\u30A4\u30AF", // break (katakana)
        "\u30B5\u30D3", // chorus section (katakana)
        "\u30B3\u30FC\u30E9\u30B9\u30D1\u30FC\u30C8", // chorus part (katakana)
        "\u3053\u30FC\u3089\u3059", // chorus (hiragana)
        "\u306F\u3082\u308A", // harmony (hiragana)
        "\u305B\u308A\u3075", // spoken line (hiragana)
        "\u3055\u3073", // chorus section (hiragana)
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
            return line.copy(
                text = parsed.baseText,
                rubySpans = parsed.rubySpans.toImmutableList(),
                backgroundLines = updatedBg,
            )
        }

        val hasAnyParenInWords = line.words.any { containsParen(it.text) }
        if (!hasAnyParenInWords) {
            return if (updatedBg === line.backgroundLines) line else line.copy(backgroundLines = updatedBg)
        }

        val updatedWords = extractWordsFurigana(line.words)
        if (updatedWords === line.words) {
            return if (updatedBg === line.backgroundLines) line else line.copy(backgroundLines = updatedBg)
        }
        val rebuiltText = LyricsTimestampUtil.joinWordsText(updatedWords).ifEmpty { line.text }
        return line.copy(
            text = rebuiltText,
            words = updatedWords.toImmutableList(),
            backgroundLines = updatedBg,
        )
    }

    fun parseInlineFurigana(rawText: String): ParsedRubyText {
        if (!containsParen(rawText)) {
            return ParsedRubyText(baseText = rawText, rubySpans = emptyList())
        }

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
                            if (hadLeadingSpace) {
                                out.setLength(stemEnd)
                            }
                            spans.add(
                                LyricRubySpan(
                                    startIndex = stemStart,
                                    endIndex = stemEnd,
                                    text = reading,
                                ),
                            )
                            i = closeIdx + 1
                            if (
                                hadLeadingSpace &&
                                i + 1 < length &&
                                isInlineRubySpace(rawText[i]) &&
                                isJapaneseChar(rawText[i + 1])
                            ) {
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

        return if (spans.isEmpty()) {
            ParsedRubyText(baseText = rawText, rubySpans = emptyList())
        } else {
            ParsedRubyText(baseText = out.toString(), rubySpans = spans)
        }
    }

    private fun extractWordsFurigana(words: List<LyricWord>): List<LyricWord> {
        var changed = false
        val out = ArrayList<LyricWord>(words.size)

        for (wordIndex in words.indices) {
            var currentWord = words[wordIndex]

            // Handle furigana placed at the start of a token following a kanji word, with or
            // without an intervening space (e.g. token 0 = kanji, token 1 = "(reading)").
            if (out.isNotEmpty() && currentWord.text.isNotEmpty()) {
                val openIdx = countLeadingInlineSpaces(currentWord.text)
                if (openIdx < currentWord.text.length) {
                    val expectedClose = matchingCloseParen(currentWord.text[openIdx])
                    if (expectedClose != null) {
                        val closeIdx = findClosingParen(currentWord.text, openIdx + 1, expectedClose)
                        if (closeIdx > openIdx + 1) {
                            val reading = currentWord.text.substring(openIdx + 1, closeIdx)
                            val prev = out.last()
                            val minStemStart = prev.rubySpans.lastOrNull()?.endIndex ?: 0
                            val stemEnd = trimTrailingInlineSpaces(prev.text, minStemStart)
                            val hadPrevTrailingSpace = stemEnd < prev.text.length
                            val hadSpaceBeforeParen = prev.isTrailingSpace || openIdx > 0 || hadPrevTrailingSpace
                            val stemStart = findKanjiStemStart(prev.text, minStemStart, stemEnd)
                            val stemLen = stemEnd - stemStart
                            if (stemLen > 0 && isValidFuriganaReading(reading) && isPlausibleReadingLength(stemLen, reading.length)) {
                                val newSpan = LyricRubySpan(stemStart, stemEnd, reading)
                                val rawRemainder = currentWord.text.substring(closeIdx + 1)
                                val remainder = if (
                                    hadSpaceBeforeParen &&
                                    rawRemainder.length >= 2 &&
                                    isInlineRubySpace(rawRemainder[0]) &&
                                    isJapaneseChar(rawRemainder[1])
                                ) {
                                    rawRemainder.substring(1)
                                } else {
                                    rawRemainder
                                }
                                val mergedText = if (hadPrevTrailingSpace) prev.text.substring(0, stemEnd) else prev.text
                                val mergedEnd = if (remainder.isEmpty()) {
                                    maxOf(prev.endTimeMs, currentWord.endTimeMs)
                                } else {
                                    prev.endTimeMs
                                }
                                val nextFirstChar = words.getOrNull(wordIndex + 1)?.text?.firstOrNull()
                                val mergedTrailingSpace = if (remainder.isEmpty()) {
                                    if (
                                        hadSpaceBeforeParen &&
                                        currentWord.isTrailingSpace &&
                                        nextFirstChar != null &&
                                        isJapaneseChar(nextFirstChar)
                                    ) {
                                        false
                                    } else {
                                        currentWord.isTrailingSpace
                                    }
                                } else {
                                    false
                                }
                                out[out.lastIndex] = prev.copy(
                                    text = mergedText,
                                    endTimeMs = mergedEnd,
                                    isTrailingSpace = mergedTrailingSpace,
                                    rubySpans = (prev.rubySpans + newSpan).toImmutableList(),
                                )
                                changed = true
                                if (remainder.isEmpty()) {
                                    continue
                                }
                                currentWord = currentWord.copy(text = remainder)
                            }
                        }
                    }
                }
            }

            if (currentWord.rubySpans.isEmpty() && containsParen(currentWord.text)) {
                val parsed = parseInlineFurigana(currentWord.text)
                if (parsed.rubySpans.isNotEmpty()) {
                    changed = true
                    out.add(
                        currentWord.copy(
                            text = parsed.baseText,
                            rubySpans = parsed.rubySpans.toImmutableList(),
                        ),
                    )
                    continue
                }
            }
            out.add(currentWord)
        }

        return if (changed) out else words
    }

    private fun containsParen(text: String): Boolean {
        for (i in text.indices) {
            val ch = text[i]
            if (ch == '(' || ch == FULLWIDTH_OPEN) return true
        }
        return false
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
            if (ch == '(' || ch == ')' || ch == FULLWIDTH_OPEN || ch == FULLWIDTH_CLOSE || ch == '\n' || ch == '\r') {
                return -1
            }
        }
        return -1
    }

    private fun isValidFuriganaReading(reading: String): Boolean {
        if (reading.isEmpty() || reading.length > MAX_READING_LENGTH) return false
        if (reading in NON_RUBY_MUSICAL_CUES) return false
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
                idx < endIndex &&
                idx - 1 > minStart &&
                isHanIdeograph(text[idx - 2]) &&
                isHanIdeograph(text[idx])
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
        while (idx > minStart && isInlineRubySpace(text[idx - 1])) {
            idx -= 1
        }
        return idx
    }

    private fun countLeadingInlineSpaces(text: CharSequence): Int {
        var idx = 0
        while (idx < text.length && isInlineRubySpace(text[idx])) {
            idx += 1
        }
        return idx
    }

    private fun isInlineRubySpace(ch: Char): Boolean = ch == ' ' || ch == FULLWIDTH_SPACE

    private fun isJapaneseChar(ch: Char): Boolean =
        isHiragana(ch) ||
            isKatakana(ch) ||
            isHanIdeograph(ch) ||
            ch == PROLONGED_SOUND_MARK ||
            ch == IDEOGRAPHIC_ITERATION ||
            ch == IDEOGRAPHIC_CLOSING ||
            ch == IDEOGRAPHIC_ZERO

    private fun isPlausibleReadingLength(kanjiCount: Int, readingLength: Int): Boolean =
        readingLength <= minOf(MAX_READING_LENGTH, kanjiCount * 5 + 1)

    private fun isHanIdeograph(ch: Char): Boolean {
        val code = ch.code
        return code in 0x4E00..0x9FFF || code in 0x3400..0x4DBF || code in 0xF900..0xFAFF
    }

    private fun isHiragana(ch: Char): Boolean {
        val code = ch.code
        return code in 0x3041..0x3096 || code in 0x309D..0x309E
    }

    private fun isKatakana(ch: Char): Boolean {
        val code = ch.code
        return code in 0x30A1..0x30FA || code in 0x30FD..0x30FE
    }
}
