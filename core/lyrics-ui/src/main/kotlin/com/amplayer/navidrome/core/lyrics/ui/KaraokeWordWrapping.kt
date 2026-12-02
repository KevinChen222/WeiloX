package com.amplayer.navidrome.core.lyrics.ui

import androidx.compose.ui.text.style.LineBreak
import com.amplayer.navidrome.core.lyrics.physics.LyricsPhysicsMath
import com.amplayer.navidrome.core.model.LyricWord

/**
 * Shared Compose [LineBreak] preset for all lyric text surfaces (plain/static lyrics, line-synced
 * lyrics, background vocals, romanization, translation, and share cards): wraps greedily on word
 * boundaries so whole words move to the next line intact while CJK text wraps naturally.
 */
internal val LyricsWordLineBreak: LineBreak = LineBreak(
    strategy = LineBreak.Strategy.Simple,
    strictness = LineBreak.Strictness.Normal,
    wordBreak = LineBreak.WordBreak.Default,
)

/**
 * Single karaoke token ready for layout measurement after word-boundary normalization and
 * oversized-token fallback splitting.
 */
internal data class WrappedKaraokeToken(
    val text: String,
    val startTimeMs: Long,
    val endTimeMs: Long,
    val isLongSyllable: Boolean,
)

private const val WIDTH_EPSILON_PX: Float = 1e-3f

/**
 * Pure Kotlin word-aware karaoke line wrapper:
 *
 * 1. Expands [words] into display tokens (adding trailing spaces from [LyricWord.isTrailingSpace]).
 *    If any single token exceeds [maxWidthPx], it is first split along word/CJK boundaries and only
 *    falls back to code-point-safe character splitting for indivisible words wider than [maxWidthPx].
 * 2. Groups contiguous non-whitespace word runs (e.g., syllable-split English words like
 *    `"beau"` + `"ti"` + `"ful"`, contractions like `"don"` + `"'"` + `"t"`, and attached
 *    punctuation) into atomic wrap units while preserving natural CJK character wrapping and
 *    kinsoku punctuation attachment.
 * 3. Packs atomic units into visual rows: if an entire unit does not fit in the remaining width of
 *    the current row, the whole unit moves to the next row. Trailing whitespace never forces a
 *    premature wrap and is trimmed at row boundaries so left- and right-aligned lines stay flush.
 */
internal fun wrapKaraokeWords(
    words: List<LyricWord>,
    maxWidthPx: Float,
    measureWidth: (String) -> Float,
    isLongSyllable: (LyricWord) -> Boolean = { LyricsPhysicsMath.isLongSyllable(it) },
): List<List<WrappedKaraokeToken>> {
    if (words.isEmpty() || maxWidthPx <= 1f) return emptyList()

    val normalizedTokens = ArrayList<WrappedKaraokeToken>(words.size)
    for (i in words.indices) {
        val word = words[i]
        val displayText = buildString {
            append(word.text)
            if (word.isTrailingSpace && !word.text.endsWithWhitespace() && i < words.lastIndex) {
                append(' ')
            }
        }
        if (displayText.isEmpty()) continue

        val isLong = isLongSyllable(word)
        val visibleText = displayText.trimEnd()
        val visibleWidth = if (visibleText.isEmpty()) 0f else measureWidth(visibleText)

        if (visibleWidth <= maxWidthPx + WIDTH_EPSILON_PX || visibleText.isEmpty() || displayText.codePointCountCompat() <= 1) {
            normalizedTokens.add(
                WrappedKaraokeToken(
                    text = displayText,
                    startTimeMs = word.startTimeMs,
                    endTimeMs = word.endTimeMs,
                    isLongSyllable = isLong,
                ),
            )
        } else {
            splitOversizedWordToken(
                displayText = displayText,
                word = word,
                maxWidthPx = maxWidthPx,
                measureWidth = measureWidth,
                isLong = isLong,
                out = normalizedTokens,
            )
        }
    }

    if (normalizedTokens.isEmpty()) return emptyList()

    val atomicGroups = groupTokensIntoAtomicUnits(normalizedTokens)
    if (atomicGroups.isEmpty()) return emptyList()

    val packedRows = ArrayList<List<WrappedKaraokeToken>>(2)
    var currentRow = ArrayList<WrappedKaraokeToken>()
    var currentRowWidth = 0f

    fun flushCurrentRow() {
        val trimmed = trimTrailingWhitespaceOfRow(currentRow)
        if (trimmed.isNotEmpty()) {
            packedRows.add(trimmed)
        }
        currentRow = ArrayList()
        currentRowWidth = 0f
    }

    fun placeGroupOnEmptyRow(rawGroup: List<WrappedKaraokeToken>) {
        val group = trimLeadingWhitespaceOfGroup(rawGroup)
        if (group.isEmpty()) return

        val widths = measureGroupWidths(group, measureWidth)
        if (widths.visibleWidth <= maxWidthPx + WIDTH_EPSILON_PX || group.size == 1) {
            currentRow.addAll(group)
            currentRowWidth = widths.fullWidth
            return
        }

        // Single indivisible multi-token word exceeds the entire line width: pack syllable-by-syllable
        // on the fresh line rather than overflowing past maxWidthPx.
        for (token in group) {
            if (currentRow.isEmpty()) {
                val cleanedText = token.text.trimStart()
                if (cleanedText.isEmpty()) continue
                val cleanedToken = if (cleanedText == token.text) token else token.copy(text = cleanedText)
                currentRow.add(cleanedToken)
                currentRowWidth = measureWidth(cleanedToken.text)
            } else {
                val tokenVisibleText = token.text.trimEnd()
                val tokenVisibleWidth = if (tokenVisibleText.isEmpty()) 0f else measureWidth(tokenVisibleText)
                if (currentRowWidth + tokenVisibleWidth > maxWidthPx + WIDTH_EPSILON_PX) {
                    flushCurrentRow()
                    val cleanedText = token.text.trimStart()
                    if (cleanedText.isEmpty()) continue
                    val cleanedToken = if (cleanedText == token.text) token else token.copy(text = cleanedText)
                    currentRow.add(cleanedToken)
                    currentRowWidth = measureWidth(cleanedToken.text)
                } else {
                    currentRow.add(token)
                    currentRowWidth += measureWidth(token.text)
                }
            }
        }
    }

    for (group in atomicGroups) {
        if (currentRow.isEmpty()) {
            placeGroupOnEmptyRow(group)
            continue
        }

        val widths = measureGroupWidths(group, measureWidth)
        if (currentRowWidth + widths.visibleWidth <= maxWidthPx + WIDTH_EPSILON_PX) {
            currentRow.addAll(group)
            currentRowWidth += widths.fullWidth
        } else {
            flushCurrentRow()
            placeGroupOnEmptyRow(group)
        }
    }

    if (currentRow.isNotEmpty()) {
        flushCurrentRow()
    }

    return packedRows
}

internal fun canBreakBetweenTokens(prevText: String, nextText: String): Boolean {
    if (prevText.isEmpty() || nextText.isEmpty()) return true
    val prevLastCp = prevText.lastCodePoint()
    val nextFirstCp = nextText.firstCodePoint()
    if (Character.isWhitespace(prevLastCp) || Character.isWhitespace(nextFirstCp)) {
        return true
    }
    return canBreakBetweenNonWhitespaceCodePoints(prevLastCp, nextFirstCp)
}

internal fun canBreakBetweenNonWhitespaceCodePoints(prevCp: Int, nextCp: Int): Boolean {
    if (isLineStartProhibited(nextCp)) return false
    if (isLineEndProhibited(prevCp)) return false
    return isBreakableCjkCodePoint(prevCp) || isBreakableCjkCodePoint(nextCp)
}

internal fun isBreakableCjkCodePoint(cp: Int): Boolean {
    if (isLineStartProhibited(cp) || isLineEndProhibited(cp)) return false
    return when (Character.UnicodeScript.of(cp)) {
        Character.UnicodeScript.HAN,
        Character.UnicodeScript.HIRAGANA,
        Character.UnicodeScript.KATAKANA,
        Character.UnicodeScript.BOPOMOFO,
        -> true
        else -> false
    }
}

internal fun isLineStartProhibited(cp: Int): Boolean = when (cp) {
    // ASCII & Latin closing/trailing punctuation
    ','.code, '.'.code, '!'.code, '?'.code, ';'.code, ':'.code,
    ')'.code, ']'.code, '}'.code, '%'.code,
    // Typographic closing/trailing punctuation & dashes
    0x2019, // ’
    0x201D, // ”
    0x00BB, // »
    0x203A, // ›
    0x2026, // …
    0x2014, // —
    0x2013, // –
    0x00B0, // °
    0x2030, // ‰
    0x00B7, // ·
    0x30FB, // ・
    0x30FC, // ー
    0x301C, // 〜
    0xFF5E, // ～
    // CJK / fullwidth closing & trailing punctuation
    0x3001, // 、
    0x3002, // 。
    0xFF0C, // ，
    0xFF0E, // ．
    0xFF01, // ！
    0xFF1F, // ？
    0xFF1B, // ；
    0xFF1A, // ：
    0xFF09, // ）
    0x3011, // 】
    0x300B, // 》
    0x3009, // 〉
    0x300D, // 」
    0x300F, // 』
    0x3015, // 〕
    0xFF5D, // ｝
    0xFF05, // ％
    // Japanese small kana & iteration marks
    0x3041, 0x3043, 0x3045, 0x3047, 0x3049, 0x3063, 0x3083, 0x3085, 0x3087, 0x308E, 0x3095, 0x3096,
    0x30A1, 0x30A3, 0x30A5, 0x30A7, 0x30A9, 0x30C3, 0x30E3, 0x30E5, 0x30E7, 0x30EE, 0x30F5, 0x30F6,
    0x3005, 0x309D, 0x309E, 0x30FD, 0x30FE,
    -> true
    else -> false
}

internal fun isLineEndProhibited(cp: Int): Boolean = when (cp) {
    // ASCII & Latin opening punctuation
    '('.code, '['.code, '{'.code,
    0x2018, // ‘
    0x201C, // “
    0x00AB, // «
    0x2039, // ‹
    0x00A1, // ¡
    0x00BF, // ¿
    // CJK / fullwidth opening punctuation
    0xFF08, // （
    0x3010, // 【
    0x300A, // 《
    0x3008, // 〈
    0x300C, // 「
    0x300E, // 『
    0x3014, // 〔
    0xFF5B, // ｛
    -> true
    else -> false
}

internal fun splitTextIntoAtomicSegments(text: String): List<IntRange> {
    if (text.isEmpty()) return emptyList()
    val segments = ArrayList<IntRange>(4)
    var segStart = 0
    var prevCp = Character.codePointAt(text, 0)
    var idx = Character.charCount(prevCp)

    while (idx < text.length) {
        val currCp = Character.codePointAt(text, idx)
        val shouldBreak = when {
            Character.isWhitespace(currCp) -> false
            Character.isWhitespace(prevCp) -> true
            else -> canBreakBetweenNonWhitespaceCodePoints(prevCp, currCp)
        }
        if (shouldBreak) {
            segments.add(segStart until idx)
            segStart = idx
        }
        prevCp = currCp
        idx += Character.charCount(currCp)
    }
    if (segStart < text.length) {
        segments.add(segStart until text.length)
    }
    return segments
}

private fun groupTokensIntoAtomicUnits(
    tokens: List<WrappedKaraokeToken>,
): List<List<WrappedKaraokeToken>> {
    val groups = ArrayList<MutableList<WrappedKaraokeToken>>(tokens.size)
    for (token in tokens) {
        if (token.text.isBlank()) {
            if (groups.isNotEmpty()) {
                groups.last().add(token)
            }
            continue
        }
        if (groups.isEmpty()) {
            groups.add(mutableListOf(token))
        } else {
            val prevGroup = groups.last()
            val prevToken = prevGroup.last()
            if (canBreakBetweenTokens(prevToken.text, token.text)) {
                groups.add(mutableListOf(token))
            } else {
                prevGroup.add(token)
            }
        }
    }
    return groups
}

private data class GroupWidths(
    val fullWidth: Float,
    val visibleWidth: Float,
)

private fun measureGroupWidths(
    group: List<WrappedKaraokeToken>,
    measureWidth: (String) -> Float,
): GroupWidths {
    var full = 0f
    var lastNonBlankIdx = -1
    for (i in group.indices) {
        if (!group[i].text.isBlank()) {
            lastNonBlankIdx = i
        }
    }
    if (lastNonBlankIdx < 0) {
        for (token in group) full += measureWidth(token.text)
        return GroupWidths(fullWidth = full, visibleWidth = 0f)
    }

    var visible = 0f
    for (i in group.indices) {
        val text = group[i].text
        val w = measureWidth(text)
        full += w
        if (i < lastNonBlankIdx) {
            visible += w
        } else if (i == lastNonBlankIdx) {
            val trimmed = text.trimEnd()
            visible += if (trimmed.length == text.length) w else measureWidth(trimmed)
        }
    }
    return GroupWidths(fullWidth = full, visibleWidth = visible)
}

private fun trimLeadingWhitespaceOfGroup(
    group: List<WrappedKaraokeToken>,
): List<WrappedKaraokeToken> {
    if (group.isEmpty()) return emptyList()
    var firstIdx = 0
    while (firstIdx < group.size && group[firstIdx].text.isBlank()) {
        firstIdx++
    }
    if (firstIdx >= group.size) return emptyList()

    val first = group[firstIdx]
    val trimmedText = first.text.trimStart()
    if (firstIdx == 0 && trimmedText.length == first.text.length) {
        return group
    }
    val out = ArrayList<WrappedKaraokeToken>(group.size - firstIdx)
    if (trimmedText.isNotEmpty()) {
        out.add(first.copy(text = trimmedText))
    }
    for (i in (firstIdx + 1) until group.size) {
        out.add(group[i])
    }
    return out
}

private fun trimTrailingWhitespaceOfRow(
    row: List<WrappedKaraokeToken>,
): List<WrappedKaraokeToken> {
    if (row.isEmpty()) return emptyList()
    var lastIdx = row.lastIndex
    while (lastIdx >= 0 && row[lastIdx].text.isBlank()) {
        lastIdx--
    }
    if (lastIdx < 0) return emptyList()

    val last = row[lastIdx]
    val trimmedText = last.text.trimEnd()
    if (lastIdx == row.lastIndex && trimmedText.length == last.text.length) {
        return row
    }
    val out = ArrayList<WrappedKaraokeToken>(lastIdx + 1)
    for (i in 0 until lastIdx) {
        out.add(row[i])
    }
    if (trimmedText.isNotEmpty()) {
        out.add(last.copy(text = trimmedText))
    }
    return out
}

private fun splitOversizedWordToken(
    displayText: String,
    word: LyricWord,
    maxWidthPx: Float,
    measureWidth: (String) -> Float,
    isLong: Boolean,
    out: MutableList<WrappedKaraokeToken>,
) {
    val totalChars = displayText.length.coerceAtLeast(1)
    val duration = (word.endTimeMs - word.startTimeMs).coerceAtLeast(0L)

    fun emitSlice(startIdx: Int, endIdx: Int) {
        val sliceText = displayText.substring(startIdx, endIdx)
        if (sliceText.isEmpty()) return
        val segStartMs = word.startTimeMs + (duration * startIdx) / totalChars
        val segEndMs = (word.startTimeMs + (duration * endIdx) / totalChars).coerceAtLeast(segStartMs)
        out.add(
            WrappedKaraokeToken(
                text = sliceText,
                startTimeMs = segStartMs,
                endTimeMs = segEndMs,
                isLongSyllable = isLong,
            ),
        )
    }

    val segments = splitTextIntoAtomicSegments(displayText)
    for (range in segments) {
        val segStart = range.first
        val segEnd = range.last + 1
        val segText = displayText.substring(segStart, segEnd)
        val segVisible = segText.trimEnd()
        val segVisibleWidth = if (segVisible.isEmpty()) 0f else measureWidth(segVisible)

        if (segVisibleWidth <= maxWidthPx + WIDTH_EPSILON_PX || segVisible.isEmpty() || segText.codePointCountCompat() <= 1) {
            emitSlice(segStart, segEnd)
        } else {
            // Single indivisible word still exceeds maxWidthPx: fall back to code-point-safe
            // character splitting so we never overflow the viewport or tear UTF-16 surrogate pairs.
            var cursor = segStart
            while (cursor < segEnd) {
                var end = cursor + Character.charCount(Character.codePointAt(displayText, cursor))
                while (end < segEnd) {
                    val nextEnd = end + Character.charCount(Character.codePointAt(displayText, end))
                    val candidateVisible = displayText.substring(cursor, nextEnd).trimEnd()
                    val candidateWidth = if (candidateVisible.isEmpty()) 0f else measureWidth(candidateVisible)
                    if (candidateWidth > maxWidthPx + WIDTH_EPSILON_PX) break
                    end = nextEnd
                }
                emitSlice(cursor, end)
                cursor = end
            }
        }
    }
}

private fun String.endsWithWhitespace(): Boolean =
    isNotEmpty() && Character.isWhitespace(lastCodePoint())

private fun String.firstCodePoint(): Int = Character.codePointAt(this, 0)

private fun String.lastCodePoint(): Int = Character.codePointBefore(this, length)

private fun String.codePointCountCompat(): Int = Character.codePointCount(this, 0, length)
