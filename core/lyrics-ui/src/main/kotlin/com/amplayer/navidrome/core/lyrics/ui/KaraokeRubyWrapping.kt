package com.amplayer.navidrome.core.lyrics.ui

import com.amplayer.navidrome.core.lyrics.physics.LyricsPhysicsMath
import com.amplayer.navidrome.core.model.LyricLine
import com.amplayer.navidrome.core.model.LyricRubySpan
import com.amplayer.navidrome.core.model.LyricWord
import kotlin.math.roundToLong

private const val RUBY_WIDTH_EPSILON_PX: Float = 1e-3f

internal data class RubyWrappedToken(
    val text: String,
    val rubyText: String?,
    val startTimeMs: Long,
    val endTimeMs: Long,
    val liftStartMs: Long,
    val liftDurationMs: Long,
    val isLongSyllable: Boolean,
)

internal fun expandLineToRubyTokens(
    line: LyricLine,
    showWordRomanization: Boolean,
    measureBaseWidth: (String) -> Float,
    isLongSyllable: (LyricWord) -> Boolean = { LyricsPhysicsMath.isLongSyllable(it) },
): List<RubyWrappedToken> {
    if (!line.isWordSynced) {
        return expandPlainTextWithRubySpans(
            text = line.text,
            rubySpans = line.rubySpans,
            startTimeMs = line.startTimeMs,
            endTimeMs = line.endTimeMs ?: line.startTimeMs,
        )
    }

    val out = ArrayList<RubyWrappedToken>(line.words.size + 4)
    for (i in line.words.indices) {
        val word = line.words[i]
        val trailingSpace = if (word.isTrailingSpace && !word.text.endsWithSpaceChar() && i < line.words.lastIndex) {
            " "
        } else {
            ""
        }
        val fullDisplay = word.text + trailingSpace
        if (fullDisplay.isEmpty()) continue

        val isLong = isLongSyllable(word)
        val liftDur = LyricsPhysicsMath.karaokeLiftDurationMs(word.durationMs)
        val wordRoman = if (showWordRomanization) word.romanization?.trim()?.takeIf { it.isNotEmpty() } else null

        if (wordRoman != null) {
            out.add(
                RubyWrappedToken(
                    text = fullDisplay,
                    rubyText = wordRoman,
                    startTimeMs = word.startTimeMs,
                    endTimeMs = word.endTimeMs,
                    liftStartMs = word.startTimeMs,
                    liftDurationMs = liftDur,
                    isLongSyllable = isLong,
                ),
            )
            continue
        }

        val validSpans = sanitizeRubySpans(word.rubySpans, word.text.length)
        if (validSpans.isEmpty()) {
            out.add(
                RubyWrappedToken(
                    text = fullDisplay,
                    rubyText = null,
                    startTimeMs = word.startTimeMs,
                    endTimeMs = word.endTimeMs,
                    liftStartMs = word.startTimeMs,
                    liftDurationMs = liftDur,
                    isLongSyllable = isLong,
                ),
            )
            continue
        }

        val slices = sliceTextByRubySpans(word.text, validSpans, trailingSpace)
        val weights = FloatArray(slices.size) { idx ->
            measureBaseWidth(slices[idx].first).coerceAtLeast(0.01f)
        }
        val totalWeight = weights.sum().coerceAtLeast(0.01f)
        val duration = word.durationMs.coerceAtLeast(0L)
        var cumWeight = 0f
        var prevEnd = word.startTimeMs

        for (idx in slices.indices) {
            val (segText, segRuby) = slices[idx]
            val segStart = if (idx == 0) word.startTimeMs else prevEnd
            cumWeight += weights[idx]
            val segEnd = if (idx == slices.lastIndex) {
                word.endTimeMs
            } else {
                (word.startTimeMs + (duration.toDouble() * (cumWeight / totalWeight)).roundToLong())
                    .coerceIn(segStart, word.endTimeMs)
            }
            prevEnd = segEnd
            out.add(
                RubyWrappedToken(
                    text = segText,
                    rubyText = segRuby,
                    startTimeMs = segStart,
                    endTimeMs = segEnd,
                    liftStartMs = word.startTimeMs,
                    liftDurationMs = liftDur,
                    isLongSyllable = isLong,
                ),
            )
        }
    }
    return out
}

internal fun wrapRubyTokens(
    tokens: List<RubyWrappedToken>,
    maxWidthPx: Float,
    measureBaseWidth: (String) -> Float,
    measureRubyWidth: (String) -> Float,
    rubyMinGapPx: Float,
    autospaceGapPx: Float = 0f,
): List<List<RubyWrappedToken>> {
    if (tokens.isEmpty() || maxWidthPx <= 1f) return emptyList()
    val safeAutoGap = autospaceGapPx.coerceAtLeast(0f)
    val safeRubyGap = rubyMinGapPx.coerceAtLeast(0f)

    val expanded = ArrayList<RubyWrappedToken>(tokens.size)
    for (token in tokens) {
        if (token.rubyText != null) {
            expanded.add(token)
        } else {
            val vis = token.text.trimEnd()
            val visW = if (vis.isEmpty()) 0f else measureBaseWidth(vis)
            if (visW <= maxWidthPx + RUBY_WIDTH_EPSILON_PX || vis.isEmpty()) {
                expanded.add(token)
            } else {
                splitOversizedPlainRubyToken(token, expanded)
            }
        }
    }

    val groups = groupRubyAtomicUnits(expanded)
    if (groups.isEmpty()) return emptyList()

    val rows = ArrayList<List<RubyWrappedToken>>(2)
    var currentRow = ArrayList<RubyWrappedToken>()
    var currentRowWidth = 0f

    fun flushRow() {
        val trimmed = trimTrailingRubyRow(currentRow)
        if (trimmed.isNotEmpty()) rows.add(trimmed)
        currentRow = ArrayList()
        currentRowWidth = 0f
    }

    fun tokenGap(left: RubyWrappedToken, right: RubyWrappedToken): Float =
        computeInterTokenGap(left, right, measureBaseWidth, measureRubyWidth, safeRubyGap, safeAutoGap)

    fun placeGroupOnEmpty(rawGroup: List<RubyWrappedToken>) {
        val group = trimLeadingRubyGroup(rawGroup)
        if (group.isEmpty()) return
        val (fullW, visW) = measureRubyGroupWidth(group, measureBaseWidth, measureRubyWidth, safeRubyGap, safeAutoGap)
        if (visW <= maxWidthPx + RUBY_WIDTH_EPSILON_PX || group.size == 1) {
            currentRow.addAll(group)
            currentRowWidth = fullW
            return
        }
        for (tok in group) {
            if (currentRow.isEmpty()) {
                val clean = tok.trimStartText() ?: continue
                currentRow.add(clean)
                currentRowWidth = tokenSlotWidth(clean, measureBaseWidth, measureRubyWidth, trimEnd = false)
            } else {
                val gap = tokenGap(currentRow.last(), tok)
                val tokVisW = tokenSlotWidth(tok, measureBaseWidth, measureRubyWidth, trimEnd = true)
                if (currentRowWidth + gap + tokVisW > maxWidthPx + RUBY_WIDTH_EPSILON_PX) {
                    flushRow()
                    val clean = tok.trimStartText() ?: continue
                    currentRow.add(clean)
                    currentRowWidth = tokenSlotWidth(clean, measureBaseWidth, measureRubyWidth, trimEnd = false)
                } else {
                    currentRow.add(tok)
                    currentRowWidth += gap + tokenSlotWidth(tok, measureBaseWidth, measureRubyWidth, trimEnd = false)
                }
            }
        }
    }

    for (group in groups) {
        if (currentRow.isEmpty()) {
            placeGroupOnEmpty(group)
            continue
        }
        val gap = tokenGap(currentRow.last(), group.first())
        val (fullW, visW) = measureRubyGroupWidth(group, measureBaseWidth, measureRubyWidth, safeRubyGap, safeAutoGap)
        if (currentRowWidth + gap + visW <= maxWidthPx + RUBY_WIDTH_EPSILON_PX) {
            currentRow.addAll(group)
            currentRowWidth += gap + fullW
        } else {
            flushRow()
            placeGroupOnEmpty(group)
        }
    }
    if (currentRow.isNotEmpty()) flushRow()
    return rows
}

private fun expandPlainTextWithRubySpans(
    text: String,
    rubySpans: List<LyricRubySpan>,
    startTimeMs: Long,
    endTimeMs: Long,
): List<RubyWrappedToken> {
    val validSpans = sanitizeRubySpans(rubySpans, text.length)
    val out = ArrayList<RubyWrappedToken>(validSpans.size * 3 + 2)
    var cursor = 0
    for (span in validSpans) {
        if (span.startIndex > cursor) {
            emitPlainSegments(text.substring(cursor, span.startIndex), startTimeMs, endTimeMs, out)
        }
        out.add(
            RubyWrappedToken(
                text = text.substring(span.startIndex, span.endIndex),
                rubyText = span.text,
                startTimeMs = startTimeMs,
                endTimeMs = endTimeMs,
                liftStartMs = startTimeMs,
                liftDurationMs = 0L,
                isLongSyllable = false,
            ),
        )
        cursor = span.endIndex
    }
    if (cursor < text.length) emitPlainSegments(text.substring(cursor), startTimeMs, endTimeMs, out)
    return out
}

private fun emitPlainSegments(
    slice: String,
    startTimeMs: Long,
    endTimeMs: Long,
    out: MutableList<RubyWrappedToken>,
) {
    for (range in splitTextIntoAtomicSegments(slice)) {
        val seg = slice.substring(range.first, range.last + 1)
        if (seg.isEmpty()) continue
        out.add(
            RubyWrappedToken(
                text = seg,
                rubyText = null,
                startTimeMs = startTimeMs,
                endTimeMs = endTimeMs,
                liftStartMs = startTimeMs,
                liftDurationMs = 0L,
                isLongSyllable = false,
            ),
        )
    }
}

private fun sanitizeRubySpans(spans: List<LyricRubySpan>, textLength: Int): List<LyricRubySpan> {
    if (spans.isEmpty() || textLength <= 0) return emptyList()
    val sorted = spans.filter { it.startIndex >= 0 && it.endIndex <= textLength && it.endIndex > it.startIndex }
        .sortedBy { it.startIndex }
    val out = ArrayList<LyricRubySpan>(sorted.size)
    var prevEnd = 0
    for (span in sorted) {
        if (span.startIndex >= prevEnd) {
            out.add(span)
            prevEnd = span.endIndex
        }
    }
    return out
}

private fun sliceTextByRubySpans(
    text: String,
    spans: List<LyricRubySpan>,
    trailingSpace: String,
): List<Pair<String, String?>> {
    val out = ArrayList<Pair<String, String?>>(spans.size * 2 + 1)
    var cursor = 0
    for (span in spans) {
        if (span.startIndex > cursor) out.add(text.substring(cursor, span.startIndex) to null)
        out.add(text.substring(span.startIndex, span.endIndex) to span.text)
        cursor = span.endIndex
    }
    if (cursor < text.length) out.add(text.substring(cursor) to null)
    if (trailingSpace.isNotEmpty() && out.isNotEmpty()) {
        val last = out.last()
        out[out.lastIndex] = (last.first + trailingSpace) to last.second
    }
    return out
}

private fun groupRubyAtomicUnits(tokens: List<RubyWrappedToken>): List<List<RubyWrappedToken>> {
    val groups = ArrayList<MutableList<RubyWrappedToken>>(tokens.size)
    for (tok in tokens) {
        if (tok.text.isBlank() && tok.rubyText == null) {
            if (groups.isNotEmpty()) groups.last().add(tok)
            continue
        }
        if (groups.isEmpty()) {
            groups.add(mutableListOf(tok))
        } else {
            val prev = groups.last().last()
            if (canBreakBetweenTokens(prev.text, tok.text)) {
                groups.add(mutableListOf(tok))
            } else {
                groups.last().add(tok)
            }
        }
    }
    return groups
}

private fun tokenSlotWidth(
    tok: RubyWrappedToken,
    measureBaseWidth: (String) -> Float,
    measureRubyWidth: (String) -> Float,
    trimEnd: Boolean,
): Float {
    val text = if (trimEnd) tok.text.trimEnd() else tok.text
    val baseW = if (text.isEmpty()) 0f else measureBaseWidth(text)
    val rubyW = tok.rubyText?.let(measureRubyWidth) ?: 0f
    return maxOf(baseW, rubyW)
}

private fun computeInterTokenGap(
    left: RubyWrappedToken,
    right: RubyWrappedToken,
    measureBaseWidth: (String) -> Float,
    measureRubyWidth: (String) -> Float,
    rubyMinGapPx: Float,
    autospaceGapPx: Float,
): Float {
    val autoGap = if (autospaceGapPx > 0f && needsCjkLatinGapBetweenTexts(left.text, right.text)) autospaceGapPx else 0f
    if (left.rubyText == null || right.rubyText == null) return autoGap
    val leftBase = measureBaseWidth(left.text)
    val leftRuby = measureRubyWidth(left.rubyText)
    val rightBase = measureBaseWidth(right.text)
    val rightRuby = measureRubyWidth(right.rubyText)
    val leftMargin = (maxOf(leftBase, leftRuby) - leftRuby) * 0.5f
    val rightMargin = (maxOf(rightBase, rightRuby) - rightRuby) * 0.5f
    val extra = (rubyMinGapPx - (leftMargin + autoGap + rightMargin)).coerceAtLeast(0f)
    return autoGap + extra
}

private fun measureRubyGroupWidth(
    group: List<RubyWrappedToken>,
    measureBaseWidth: (String) -> Float,
    measureRubyWidth: (String) -> Float,
    rubyMinGapPx: Float,
    autospaceGapPx: Float,
): Pair<Float, Float> {
    var full = 0f
    var visible = 0f
    for (i in group.indices) {
        val gap = if (i > 0) computeInterTokenGap(group[i - 1], group[i], measureBaseWidth, measureRubyWidth, rubyMinGapPx, autospaceGapPx) else 0f
        val fw = tokenSlotWidth(group[i], measureBaseWidth, measureRubyWidth, trimEnd = false)
        val vw = if (i == group.lastIndex) tokenSlotWidth(group[i], measureBaseWidth, measureRubyWidth, trimEnd = true) else fw
        full += gap + fw
        visible += gap + vw
    }
    return full to visible
}

private fun trimLeadingRubyGroup(group: List<RubyWrappedToken>): List<RubyWrappedToken> {
    val firstIdx = group.indexOfFirst { !it.text.isBlank() || it.rubyText != null }
    if (firstIdx < 0) return emptyList()
    val first = group[firstIdx].trimStartText()
    val out = ArrayList<RubyWrappedToken>(group.size - firstIdx)
    if (first != null) out.add(first)
    for (i in (firstIdx + 1) until group.size) out.add(group[i])
    return out
}

private fun trimTrailingRubyRow(row: List<RubyWrappedToken>): List<RubyWrappedToken> {
    val lastIdx = row.indexOfLast { !it.text.isBlank() || it.rubyText != null }
    if (lastIdx < 0) return emptyList()
    val out = ArrayList<RubyWrappedToken>(lastIdx + 1)
    for (i in 0 until lastIdx) out.add(row[i])
    val last = row[lastIdx]
    val trimmed = last.text.trimEnd()
    if (trimmed.isNotEmpty() || last.rubyText != null) {
        out.add(if (trimmed.length == last.text.length) last else last.copy(text = trimmed))
    }
    return out
}

private fun RubyWrappedToken.trimStartText(): RubyWrappedToken? {
    val trimmed = text.trimStart()
    return when {
        trimmed.isEmpty() && rubyText == null -> null
        trimmed.length == text.length -> this
        else -> copy(text = trimmed)
    }
}

private fun splitOversizedPlainRubyToken(
    token: RubyWrappedToken,
    out: MutableList<RubyWrappedToken>,
) {
    val totalLen = token.text.length.coerceAtLeast(1)
    val dur = (token.endTimeMs - token.startTimeMs).coerceAtLeast(0L)
    for (range in splitTextIntoAtomicSegments(token.text)) {
        val start = range.first
        val end = range.last + 1
        val seg = token.text.substring(start, end)
        val segStart = token.startTimeMs + (dur * start) / totalLen
        val segEnd = (token.startTimeMs + (dur * end) / totalLen).coerceAtLeast(segStart)
        out.add(token.copy(text = seg, startTimeMs = segStart, endTimeMs = segEnd))
    }
}

private fun String.endsWithSpaceChar(): Boolean =
    isNotEmpty() && Character.isWhitespace(Character.codePointBefore(this, length))
