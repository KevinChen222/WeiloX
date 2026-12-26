package com.amplayer.navidrome.core.lyrics.ui

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Constraints
import com.amplayer.navidrome.core.lyrics.physics.LyricsPhysicsMath
import com.amplayer.navidrome.core.lyrics.physics.LyricsSweepMath
import com.amplayer.navidrome.core.model.LyricLine

@Immutable
internal data class PreparedKaraokeWord(
    val text: String,
    val startTimeMs: Long,
    val endTimeMs: Long,
    val sweepStartMs: Long,
    val sweepEndMs: Long,
    val liftStartMs: Long,
    val liftDurationMs: Long,
    val layout: TextLayoutResult,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val isLongSyllable: Boolean,
    val ruby: PreparedKaraokeRuby? = null,
)

@Immutable
internal data class PreparedKaraokeRow(
    val words: List<PreparedKaraokeWord>,
    val chronologicalWords: List<PreparedKaraokeWord>,
    val minX: Float,
    val maxX: Float,
    val firstWordStartMs: Long,
    val lastWordEndMs: Long,
    val earliestAnimStartMs: Long,
    val latestLiftSettleMs: Long,
    val liftedLayerBounds: Rect,
) {
    val totalWidth: Float
        get() = (maxX - minX).coerceAtLeast(0f)
}

@Immutable
internal data class PreparedKaraokeLine(
    val rows: List<PreparedKaraokeRow>,
    val totalHeightPx: Float,
    val isRtl: Boolean,
    val earliestAnimStartMs: Long = Long.MAX_VALUE,
    val latestAnimEndMs: Long = Long.MIN_VALUE,
    val hasRuby: Boolean = false,
)

/**
 * Returns `true` when any character in [text] has strong RTL directionality.
 */
internal fun containsRtlCharacters(text: String): Boolean = text.any { ch ->
    when (Character.getDirectionality(ch)) {
        Character.DIRECTIONALITY_RIGHT_TO_LEFT,
        Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC,
        Character.DIRECTIONALITY_RIGHT_TO_LEFT_EMBEDDING,
        Character.DIRECTIONALITY_RIGHT_TO_LEFT_OVERRIDE,
        -> true
        else -> false
    }
}

private fun isPunctuationOnly(text: String): Boolean {
    val trimmed = text.trim()
    return trimmed.isNotEmpty() && trimmed.none { it.isLetterOrDigit() }
}

private data class MeasuredWordToken(
    val text: String,
    val startTimeMs: Long,
    val endTimeMs: Long,
    val sweepStartMs: Long,
    val sweepEndMs: Long,
    val layout: TextLayoutResult,
    val isLongSyllable: Boolean,
)

/**
 * Measures and wraps word-synced [LyricLine] syllables into visual rows once per width/style so
 * per-frame karaoke rendering performs zero text re-measurement and sweeps continuously even
 * across slightly overlapping TTML/ELRC word spans.
 */
internal fun buildPreparedKaraokeLine(
    line: LyricLine,
    textMeasurer: TextMeasurer,
    textStyle: TextStyle,
    maxWidthPx: Float,
    isRightAligned: Boolean,
    topHeadroomPx: Float,
    maxLiftPx: Float,
    glowOutsetPx: Float,
    autospaceGapPx: Float = 0f,
    showWordRomanization: Boolean = false,
): PreparedKaraokeLine {
    if (shouldUseRubyLayout(line, showWordRomanization)) {
        return buildPreparedRubyLine(
            line = line,
            textMeasurer = textMeasurer,
            textStyle = textStyle,
            maxWidthPx = maxWidthPx,
            isRightAligned = isRightAligned,
            topHeadroomPx = topHeadroomPx,
            maxLiftPx = maxLiftPx,
            glowOutsetPx = glowOutsetPx,
            autospaceGapPx = autospaceGapPx,
            showWordRomanization = showWordRomanization,
        )
    }
    if (!line.isWordSynced || maxWidthPx <= 1f) {
        return PreparedKaraokeLine(rows = emptyList(), totalHeightPx = 0f, isRtl = false)
    }

    val safeAutospaceGapPx = autospaceGapPx.coerceAtLeast(0f)
    val contentStyle = textStyle.copy(
        textDirection = TextDirection.Content,
        lineBreak = LyricsWordLineBreak,
        hyphens = Hyphens.None,
    )
    val isRtl = line.words.any { containsRtlCharacters(it.text) }
    val layoutCache = HashMap<String, TextLayoutResult>(line.words.size * 2)
    fun measureCachedLayout(text: String): TextLayoutResult = layoutCache.getOrPut(text) {
        val autospaced = if (safeAutospaceGapPx > 0f) {
            buildCjkLatinAutospacedText(text, contentStyle.fontSize)
        } else {
            null
        }
        if (autospaced != null) {
            textMeasurer.measure(
                text = autospaced,
                style = contentStyle,
                maxLines = 1,
                constraints = Constraints(maxWidth = Int.MAX_VALUE),
            )
        } else {
            textMeasurer.measure(
                text = text,
                style = contentStyle,
                maxLines = 1,
                constraints = Constraints(maxWidth = Int.MAX_VALUE),
            )
        }
    }

    val wrappedRows = wrapKaraokeWords(
        words = line.words,
        maxWidthPx = maxWidthPx,
        measureWidth = { text ->
            if (text.isEmpty()) 0f else measureCachedLayout(text).size.width.toFloat()
        },
        balanced = true,
        autospaceGapPx = safeAutospaceGapPx,
    )
    if (wrappedRows.isEmpty()) {
        return PreparedKaraokeLine(rows = emptyList(), totalHeightPx = 0f, isRtl = isRtl)
    }

    // Sanitize consecutive sweep spans in chronological order across all wrapped rows before
    // visual RTL reversal so sweeping stays gap-free and monotonic.
    val chronologicalSpans = ArrayList<Pair<Long, Long>>(wrappedRows.sumOf { it.size })
    for (row in wrappedRows) {
        for (token in row) {
            chronologicalSpans.add(token.startTimeMs to token.endTimeMs)
        }
    }
    val sanitizedSpans = LyricsSweepMath.sanitizeSweepSpans(chronologicalSpans)

    val packedRows = ArrayList<List<MeasuredWordToken>>(wrappedRows.size)
    var spanCursor = 0
    for (row in wrappedRows) {
        val measuredRow = ArrayList<MeasuredWordToken>(row.size)
        for (token in row) {
            val span = sanitizedSpans[spanCursor++]
            measuredRow.add(
                MeasuredWordToken(
                    text = token.text,
                    startTimeMs = token.startTimeMs,
                    endTimeMs = token.endTimeMs,
                    sweepStartMs = span.startMs,
                    sweepEndMs = span.endMs,
                    layout = measureCachedLayout(token.text),
                    isLongSyllable = token.isLongSyllable,
                ),
            )
        }
        packedRows.add(measuredRow)
    }

    val lineStepHeight = textMeasurer.measure("M", contentStyle).size.height.toFloat().coerceAtLeast(1f)
    val preparedRows = ArrayList<PreparedKaraokeRow>(packedRows.size)
    var cursorY = topHeadroomPx
    var previousNonPunctStartMs: Long? = null
    var previousNonPunctDurationMs: Long? = null
    var lineEarliestAnim = Long.MAX_VALUE
    var lineLatestAnim = Long.MIN_VALUE

    for (rowTokens in packedRows) {
        // Compute lift timing in logical chronological order before visual RTL reversal.
        val liftStarts = LongArray(rowTokens.size)
        val liftDurations = LongArray(rowTokens.size)
        for (i in rowTokens.indices) {
            val token = rowTokens[i]
            val tokenLiftDurationMs = LyricsPhysicsMath.karaokeLiftDurationMs(token.endTimeMs - token.startTimeMs)
            if (isPunctuationOnly(token.text)) {
                liftStarts[i] = previousNonPunctStartMs ?: token.startTimeMs
                liftDurations[i] = previousNonPunctDurationMs ?: tokenLiftDurationMs
            } else {
                previousNonPunctStartMs = token.startTimeMs
                previousNonPunctDurationMs = tokenLiftDurationMs
                liftStarts[i] = token.startTimeMs
                liftDurations[i] = tokenLiftDurationMs
            }
        }

        val rowHeight = rowTokens.maxOfOrNull { it.layout.size.height.toFloat() }
            ?.coerceAtLeast(lineStepHeight) ?: lineStepHeight
        val visualOrderIndices = if (isRtl) {
            IntArray(rowTokens.size) { rowTokens.lastIndex - it }
        } else {
            IntArray(rowTokens.size) { it }
        }
        val visualGapsAfter = FloatArray(visualOrderIndices.size) { pos ->
            if (safeAutospaceGapPx > 0f && pos + 1 < visualOrderIndices.size) {
                val leftTok = rowTokens[visualOrderIndices[pos]]
                val rightTok = rowTokens[visualOrderIndices[pos + 1]]
                if (needsCjkLatinGapBetweenTexts(leftTok.text, rightTok.text)) safeAutospaceGapPx else 0f
            } else {
                0f
            }
        }
        val rawRowWidth = rowTokens.sumOf { it.layout.size.width.toDouble() }.toFloat() +
            visualGapsAfter.sum()
        val rowStartX = if (isRightAligned) {
            (maxWidthPx - rawRowWidth).coerceAtLeast(0f)
        } else {
            0f
        }

        val words = ArrayList<PreparedKaraokeWord>(rowTokens.size)
        var cursorX = rowStartX
        var firstStart = Long.MAX_VALUE
        var lastEnd = Long.MIN_VALUE
        var earliestAnim = Long.MAX_VALUE
        var latestLiftSettle = Long.MIN_VALUE

        for (visualPos in visualOrderIndices.indices) {
            val logicalIdx = visualOrderIndices[visualPos]
            val token = rowTokens[logicalIdx]
            val liftStart = liftStarts[logicalIdx]
            val liftDuration = liftDurations[logicalIdx]
            val w = token.layout.size.width.toFloat()
            val h = token.layout.size.height.toFloat()
            words.add(
                PreparedKaraokeWord(
                    text = token.text,
                    startTimeMs = token.startTimeMs,
                    endTimeMs = token.endTimeMs,
                    sweepStartMs = token.sweepStartMs,
                    sweepEndMs = token.sweepEndMs,
                    liftStartMs = liftStart,
                    liftDurationMs = liftDuration,
                    layout = token.layout,
                    x = cursorX,
                    y = cursorY,
                    width = w,
                    height = h,
                    isLongSyllable = token.isLongSyllable,
                ),
            )
            cursorX += w + visualGapsAfter[visualPos]
            firstStart = minOf(firstStart, token.sweepStartMs)
            lastEnd = maxOf(lastEnd, token.sweepEndMs)
            earliestAnim = minOf(earliestAnim, token.startTimeMs, token.sweepStartMs, liftStart)
            latestLiftSettle = if (maxLiftPx > 0f) {
                maxOf(
                    latestLiftSettle,
                    token.endTimeMs,
                    token.sweepEndMs,
                    liftStart + liftDuration,
                )
            } else {
                maxOf(
                    latestLiftSettle,
                    token.endTimeMs,
                    token.sweepEndMs,
                )
            }
        }

        val chronologicalWords = if (isRtl) words.asReversed() else words
        val minX = words.minOf { it.x }
        val maxX = words.maxOf { it.x + it.width }
        val bounds = Rect(
            left = minX - glowOutsetPx,
            top = cursorY - maxLiftPx - glowOutsetPx,
            right = maxX + glowOutsetPx,
            bottom = cursorY + rowHeight + glowOutsetPx,
        )
        preparedRows.add(
            PreparedKaraokeRow(
                words = words,
                chronologicalWords = chronologicalWords,
                minX = minX,
                maxX = maxX,
                firstWordStartMs = firstStart,
                lastWordEndMs = lastEnd,
                earliestAnimStartMs = earliestAnim,
                latestLiftSettleMs = latestLiftSettle,
                liftedLayerBounds = bounds,
            ),
        )
        lineEarliestAnim = minOf(lineEarliestAnim, earliestAnim)
        lineLatestAnim = maxOf(lineLatestAnim, latestLiftSettle)
        cursorY += rowHeight
    }

    return PreparedKaraokeLine(
        rows = preparedRows,
        totalHeightPx = cursorY + topHeadroomPx * 0.35f,
        isRtl = isRtl,
        earliestAnimStartMs = lineEarliestAnim,
        latestAnimEndMs = lineLatestAnim,
    )
}
