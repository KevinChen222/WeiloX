package com.amplayer.navidrome.core.lyrics.ui

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Constraints
import com.amplayer.navidrome.core.lyrics.physics.LyricsPhysicsMath
import com.amplayer.navidrome.core.lyrics.physics.LyricsSweepMath
import com.amplayer.navidrome.core.model.LyricLine
import com.amplayer.navidrome.core.model.LyricWord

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
)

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

internal data class PreparedKaraokeLine(
    val rows: List<PreparedKaraokeRow>,
    val totalHeightPx: Float,
    val isRtl: Boolean,
    val earliestAnimStartMs: Long = Long.MAX_VALUE,
    val latestAnimEndMs: Long = Long.MIN_VALUE,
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
): PreparedKaraokeLine {
    if (!line.isWordSynced || maxWidthPx <= 1f) {
        return PreparedKaraokeLine(rows = emptyList(), totalHeightPx = 0f, isRtl = false)
    }

    val contentStyle = textStyle.copy(textDirection = TextDirection.Content)
    val isRtl = line.words.any { containsRtlCharacters(it.text) }
    val rawTokens = ArrayList<MeasuredWordToken>(line.words.size)

    for (i in line.words.indices) {
        val word = line.words[i]
        val displayText = buildString {
            append(word.text)
            if (word.isTrailingSpace && !word.text.endsWith(" ") && i < line.words.lastIndex) {
                append(' ')
            }
        }
        if (displayText.isEmpty()) continue

        val singleMeasured = textMeasurer.measure(
            text = displayText,
            style = contentStyle,
            maxLines = 1,
            constraints = Constraints(maxWidth = Int.MAX_VALUE),
        )
        if (singleMeasured.size.width <= maxWidthPx || displayText.length <= 1) {
            rawTokens.add(
                MeasuredWordToken(
                    text = displayText,
                    startTimeMs = word.startTimeMs,
                    endTimeMs = word.endTimeMs,
                    sweepStartMs = word.startTimeMs,
                    sweepEndMs = word.endTimeMs,
                    layout = singleMeasured,
                    isLongSyllable = LyricsPhysicsMath.isLongSyllable(word),
                ),
            )
        } else {
            splitOversizedToken(
                text = displayText,
                word = word,
                textMeasurer = textMeasurer,
                style = contentStyle,
                maxWidthPx = maxWidthPx,
                out = rawTokens,
            )
        }
    }

    if (rawTokens.isEmpty()) {
        return PreparedKaraokeLine(rows = emptyList(), totalHeightPx = 0f, isRtl = isRtl)
    }

    // Sanitize consecutive sweep spans in chronological order before visual row packing & RTL reversal.
    val sanitizedSpans = LyricsSweepMath.sanitizeSweepSpans(
        rawTokens.map { it.startTimeMs to it.endTimeMs },
    )
    for (i in rawTokens.indices) {
        val span = sanitizedSpans[i]
        val token = rawTokens[i]
        if (token.sweepStartMs != span.startMs || token.sweepEndMs != span.endMs) {
            rawTokens[i] = token.copy(sweepStartMs = span.startMs, sweepEndMs = span.endMs)
        }
    }

    val packedRows = ArrayList<MutableList<MeasuredWordToken>>(2)
    var currentRow = ArrayList<MeasuredWordToken>()
    var currentRowWidth = 0f

    for (token in rawTokens) {
        val tokenWidth = token.layout.size.width.toFloat()
        if (currentRow.isNotEmpty() && currentRowWidth + tokenWidth > maxWidthPx) {
            packedRows.add(currentRow)
            currentRow = ArrayList()
            currentRowWidth = 0f
        }
        currentRow.add(token)
        currentRowWidth += tokenWidth
    }
    if (currentRow.isNotEmpty()) {
        packedRows.add(currentRow)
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
        val rawRowWidth = rowTokens.sumOf { it.layout.size.width.toDouble() }.toFloat()
        val rowStartX = if (isRightAligned) {
            (maxWidthPx - rawRowWidth).coerceAtLeast(0f)
        } else {
            0f
        }

        val visualOrderIndices = if (isRtl) {
            IntArray(rowTokens.size) { rowTokens.lastIndex - it }
        } else {
            IntArray(rowTokens.size) { it }
        }

        val words = ArrayList<PreparedKaraokeWord>(rowTokens.size)
        var cursorX = rowStartX
        var firstStart = Long.MAX_VALUE
        var lastEnd = Long.MIN_VALUE
        var earliestAnim = Long.MAX_VALUE
        var latestLiftSettle = Long.MIN_VALUE

        for (logicalIdx in visualOrderIndices) {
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
            cursorX += w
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

private fun splitOversizedToken(
    text: String,
    word: LyricWord,
    textMeasurer: TextMeasurer,
    style: TextStyle,
    maxWidthPx: Float,
    out: MutableList<MeasuredWordToken>,
) {
    val totalChars = text.length.coerceAtLeast(1)
    val duration = (word.endTimeMs - word.startTimeMs).coerceAtLeast(0L)
    val isLong = LyricsPhysicsMath.isLongSyllable(word)

    var startIdx = 0
    while (startIdx < totalChars) {
        var endIdx = startIdx + 1
        var bestLayout = textMeasurer.measure(
            text = text.substring(startIdx, endIdx),
            style = style,
            maxLines = 1,
            constraints = Constraints(maxWidth = Int.MAX_VALUE),
        )
        while (endIdx < totalChars) {
            val candidate = textMeasurer.measure(
                text = text.substring(startIdx, endIdx + 1),
                style = style,
                maxLines = 1,
                constraints = Constraints(maxWidth = Int.MAX_VALUE),
            )
            if (candidate.size.width > maxWidthPx) break
            bestLayout = candidate
            endIdx++
        }

        val segStartMs = word.startTimeMs + (duration * startIdx) / totalChars
        val segEndMs = word.startTimeMs + (duration * endIdx) / totalChars
        out.add(
            MeasuredWordToken(
                text = text.substring(startIdx, endIdx),
                startTimeMs = segStartMs,
                endTimeMs = segEndMs.coerceAtLeast(segStartMs),
                sweepStartMs = segStartMs,
                sweepEndMs = segEndMs.coerceAtLeast(segStartMs),
                layout = bestLayout,
                isLongSyllable = isLong,
            ),
        )
        startIdx = endIdx
    }
}
