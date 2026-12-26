package com.amplayer.navidrome.core.lyrics.ui

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.core.lyrics.physics.LyricsSweepMath
import com.amplayer.navidrome.core.model.LyricLine

private const val RUBY_FONT_SCALE: Float = 0.42f
private const val RUBY_MIN_GAP_RATIO: Float = 0.28f
private const val RUBY_OVERHANG_NEIGHBOR_RATIO: Float = 0.45f
private const val RUBY_VERTICAL_GAP_RATIO: Float = 0.06f
private const val RUBY_INTER_ROW_CLEARANCE_RATIO: Float = 0.14f

@Immutable
internal data class PreparedKaraokeRuby(
    val text: String,
    val layout: TextLayoutResult,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
)

internal data class RubyRowSlotInput(
    val baseWidth: Float,
    val rubyWidth: Float,
    val autospaceAfter: Float = 0f,
)

internal data class PlacedRubyRowSlot(
    val baseX: Float,
    val rubyX: Float,
)

/**
 * Pure horizontal layout for a single visual row of base+ruby slots:
 * - Centers each ruby over its base span, sharing bounded overhang only into ruby-free neighbors.
 * - Strictly prevents adjacent rubies from colliding (`prevRubyRight + rubyMinGapPx <= nextRubyLeft`).
 * - Clamps overhanging rubies inside `[0, maxWidthPx]` at line start and line end.
 */
internal fun placeRubyRowHorizontally(
    slots: List<RubyRowSlotInput>,
    maxWidthPx: Float,
    isRightAligned: Boolean,
    rubyMinGapPx: Float,
): List<PlacedRubyRowSlot> {
    val n = slots.size
    if (n == 0) return emptyList()
    val safeMinGap = rubyMinGapPx.coerceAtLeast(0f)
    val baseX = FloatArray(n)
    val rubyX = FloatArray(n) { Float.NaN }
    var cursorX = 0f
    var lastRubyRight = Float.NEGATIVE_INFINITY

    for (i in 0 until n) {
        val slot = slots[i]
        val baseW = slot.baseWidth.coerceAtLeast(0f)
        val rubyW = slot.rubyWidth.coerceAtLeast(0f)
        val gapBefore = if (i > 0) slots[i - 1].autospaceAfter.coerceAtLeast(0f) else 0f

        if (rubyW <= 0f) {
            baseX[i] = cursorX + gapBefore
            cursorX = baseX[i] + baseW
            continue
        }

        val startX = cursorX + gapBefore
        val halfOverhang = ((rubyW - baseW) * 0.5f).coerceAtLeast(0f)
        val minAllowedRubyLeft = if (lastRubyRight.isFinite()) {
            maxOf(0f, lastRubyRight + safeMinGap)
        } else {
            0f
        }
        val prevHasNoRuby = i > 0 && slots[i - 1].rubyWidth <= 0f
        val leftSkyBudget = (startX - minAllowedRubyLeft).coerceAtLeast(0f)
        val safeLeftOverhang = if (prevHasNoRuby) {
            minOf(halfOverhang, leftSkyBudget, slots[i - 1].baseWidth * RUBY_OVERHANG_NEIGHBOR_RATIO)
        } else {
            0f
        }

        var placedBaseX = startX + (halfOverhang - safeLeftOverhang)
        var placedRubyX = placedBaseX + (baseW - rubyW) * 0.5f
        if (placedRubyX < minAllowedRubyLeft) {
            val shift = minAllowedRubyLeft - placedRubyX
            placedBaseX += shift
            placedRubyX += shift
        }

        baseX[i] = placedBaseX
        rubyX[i] = placedRubyX
        lastRubyRight = placedRubyX + rubyW

        val baseRight = placedBaseX + baseW
        val rubyRight = placedRubyX + rubyW
        val rightOverhang = (rubyRight - baseRight).coerceAtLeast(0f)
        val nextHasNoRuby = i + 1 < n && slots[i + 1].rubyWidth <= 0f
        val safeRightOverhang = if (nextHasNoRuby) {
            minOf(rightOverhang, slots[i + 1].baseWidth * RUBY_OVERHANG_NEIGHBOR_RATIO)
        } else {
            0f
        }
        cursorX = maxOf(baseRight, rubyRight - safeRightOverhang)
    }

    var minLeft = Float.POSITIVE_INFINITY
    var maxRight = 0f
    for (i in 0 until n) {
        minLeft = minOf(minLeft, baseX[i])
        maxRight = maxOf(maxRight, baseX[i] + slots[i].baseWidth.coerceAtLeast(0f))
        if (!rubyX[i].isNaN()) {
            minLeft = minOf(minLeft, rubyX[i])
            maxRight = maxOf(maxRight, rubyX[i] + slots[i].rubyWidth.coerceAtLeast(0f))
        }
    }
    if (isRightAligned && maxWidthPx > 0f) {
        val shift = (maxWidthPx - maxRight).coerceAtLeast(-minLeft)
        if (shift != 0f) {
            for (i in 0 until n) {
                baseX[i] += shift
                if (!rubyX[i].isNaN()) rubyX[i] += shift
            }
        }
    }

    if (maxWidthPx > 0f) {
        var nextRubyMinLeft = maxWidthPx
        for (i in n - 1 downTo 0) {
            if (rubyX[i].isNaN()) continue
            val rubyW = slots[i].rubyWidth.coerceAtLeast(0f)
            val maxAllowedLeft = (nextRubyMinLeft - rubyW).coerceAtLeast(0f)
            if (rubyX[i] > maxAllowedLeft) rubyX[i] = maxAllowedLeft
            if (rubyX[i] < 0f) rubyX[i] = 0f
            nextRubyMinLeft = (rubyX[i] - safeMinGap).coerceAtLeast(0f)
        }
    }

    return List(n) { idx -> PlacedRubyRowSlot(baseX = baseX[idx], rubyX = rubyX[idx]) }
}

internal fun shouldUseRubyLayout(
    line: LyricLine,
    showWordRomanization: Boolean,
): Boolean = if (line.isWordSynced) {
    line.hasInlineRuby || (showWordRomanization && line.hasWordRomanization)
} else {
    line.rubySpans.isNotEmpty()
}

internal fun createRubyTextStyle(baseStyle: TextStyle): TextStyle {
    val baseSp = if (baseStyle.fontSize.isSpecified && baseStyle.fontSize.value > 0f) {
        baseStyle.fontSize.value
    } else {
        29f
    }
    val minRubySp = if (baseSp >= 22f) 11.5f else 9.5f
    val rubySp = (baseSp * RUBY_FONT_SCALE).coerceAtLeast(minRubySp)
    return baseStyle.copy(
        fontSize = rubySp.sp,
        fontWeight = FontWeight.SemiBold,
        lineHeight = 1.12.em,
        letterSpacing = 0.sp,
        textDirection = TextDirection.Content,
        lineBreak = LyricsWordLineBreak,
        hyphens = Hyphens.None,
    )
}

internal fun buildPreparedRubyLine(
    line: LyricLine,
    textMeasurer: TextMeasurer,
    textStyle: TextStyle,
    maxWidthPx: Float,
    isRightAligned: Boolean,
    topHeadroomPx: Float,
    maxLiftPx: Float,
    glowOutsetPx: Float,
    autospaceGapPx: Float,
    showWordRomanization: Boolean,
): PreparedKaraokeLine {
    if (maxWidthPx <= 1f) {
        return PreparedKaraokeLine(rows = emptyList(), totalHeightPx = 0f, isRtl = false)
    }
    val safeAutoGap = autospaceGapPx.coerceAtLeast(0f)
    val contentStyle = textStyle.copy(
        textDirection = TextDirection.Content,
        lineBreak = LyricsWordLineBreak,
        hyphens = Hyphens.None,
    )
    val rubyStyle = createRubyTextStyle(contentStyle)
    val isRtl = containsRtlCharacters(line.text) || line.words.any { containsRtlCharacters(it.text) }

    val baseCache = HashMap<String, TextLayoutResult>(maxOf(line.words.size, 8) * 2)
    val rubyCache = HashMap<String, TextLayoutResult>(maxOf(line.words.size, 8))
    fun measureBase(text: String): TextLayoutResult = baseCache.getOrPut(text) {
        val autospaced = if (safeAutoGap > 0f) buildCjkLatinAutospacedText(text, contentStyle.fontSize) else null
        if (autospaced != null) {
            textMeasurer.measure(autospaced, contentStyle, maxLines = 1, constraints = Constraints(maxWidth = Int.MAX_VALUE))
        } else {
            textMeasurer.measure(text, contentStyle, maxLines = 1, constraints = Constraints(maxWidth = Int.MAX_VALUE))
        }
    }
    fun measureRuby(text: String): TextLayoutResult = rubyCache.getOrPut(text) {
        textMeasurer.measure(text, rubyStyle, maxLines = 1, constraints = Constraints(maxWidth = Int.MAX_VALUE))
    }

    val sampleBaseH = textMeasurer.measure("M", contentStyle).size.height.toFloat().coerceAtLeast(1f)
    val sampleRubyH = textMeasurer.measure("M", rubyStyle).size.height.toFloat().coerceAtLeast(1f)
    val rubyMinGapPx = (sampleRubyH * RUBY_MIN_GAP_RATIO).coerceIn(2f, 8f)
    val rubyVertGapPx = (sampleBaseH * RUBY_VERTICAL_GAP_RATIO).coerceIn(1f, 4f)
    val interRowRubyClearancePx = (sampleBaseH * RUBY_INTER_ROW_CLEARANCE_RATIO).coerceIn(2f, 10f)

    val expandedTokens = expandLineToRubyTokens(
        line = line,
        showWordRomanization = showWordRomanization,
        measureBaseWidth = { text -> if (text.isEmpty()) 0f else measureBase(text).size.width.toFloat() },
    )
    val wrappedRows = wrapRubyTokens(
        tokens = expandedTokens,
        maxWidthPx = maxWidthPx,
        measureBaseWidth = { text -> if (text.isEmpty()) 0f else measureBase(text).size.width.toFloat() },
        measureRubyWidth = { text -> if (text.isEmpty()) 0f else measureRuby(text).size.width.toFloat() },
        rubyMinGapPx = rubyMinGapPx,
        autospaceGapPx = safeAutoGap,
    )
    if (wrappedRows.isEmpty()) {
        return PreparedKaraokeLine(rows = emptyList(), totalHeightPx = 0f, isRtl = isRtl)
    }

    val rawSpans = ArrayList<Pair<Long, Long>>(wrappedRows.sumOf { it.size })
    for (row in wrappedRows) {
        for (tok in row) rawSpans.add(tok.startTimeMs to tok.endTimeMs)
    }
    val sanitizedSpans = LyricsSweepMath.sanitizeSweepSpans(rawSpans)

    val preparedRows = ArrayList<PreparedKaraokeRow>(wrappedRows.size)
    var spanCursor = 0
    var cursorY = topHeadroomPx
    var lineEarliestAnim = Long.MAX_VALUE
    var lineLatestAnim = Long.MIN_VALUE
    var anyRuby = false

    for (rowIdx in wrappedRows.indices) {
        val rowTokens = wrappedRows[rowIdx]
        val rowSpans = Array(rowTokens.size) { sanitizedSpans[spanCursor++] }
        val baseLayouts = Array(rowTokens.size) { idx -> measureBase(rowTokens[idx].text) }
        val rubyLayouts = Array(rowTokens.size) { idx -> rowTokens[idx].rubyText?.let(::measureRuby) }

        val rowMaxRubyH = rubyLayouts.maxOfOrNull { it?.size?.height?.toFloat() ?: 0f } ?: 0f
        val rowHasRuby = rowMaxRubyH > 0f
        if (rowHasRuby) anyRuby = true
        if (rowIdx > 0 && rowHasRuby) cursorY += interRowRubyClearancePx

        val rowRubyBandH = if (rowHasRuby) rowMaxRubyH + rubyVertGapPx else 0f
        val rowBaseH = baseLayouts.maxOfOrNull { it.size.height.toFloat() }?.coerceAtLeast(sampleBaseH) ?: sampleBaseH
        val rowBaseY = cursorY + rowRubyBandH

        val visualIndices = if (isRtl) IntArray(rowTokens.size) { rowTokens.lastIndex - it } else IntArray(rowTokens.size) { it }
        val slotInputs = List(visualIndices.size) { pos ->
            val logical = visualIndices[pos]
            val gapAfter = if (safeAutoGap > 0f && pos + 1 < visualIndices.size) {
                val nextLogical = visualIndices[pos + 1]
                if (needsCjkLatinGapBetweenTexts(rowTokens[logical].text, rowTokens[nextLogical].text)) safeAutoGap else 0f
            } else {
                0f
            }
            RubyRowSlotInput(
                baseWidth = baseLayouts[logical].size.width.toFloat(),
                rubyWidth = rubyLayouts[logical]?.size?.width?.toFloat() ?: 0f,
                autospaceAfter = gapAfter,
            )
        }
        val placed = placeRubyRowHorizontally(slotInputs, maxWidthPx, isRightAligned, rubyMinGapPx)

        val words = ArrayList<PreparedKaraokeWord>(rowTokens.size)
        var firstStart = Long.MAX_VALUE
        var lastEnd = Long.MIN_VALUE
        var earliestAnim = Long.MAX_VALUE
        var latestLiftSettle = Long.MIN_VALUE

        for (pos in visualIndices.indices) {
            val logical = visualIndices[pos]
            val tok = rowTokens[logical]
            val span = rowSpans[logical]
            val bLayout = baseLayouts[logical]
            val rLayout = rubyLayouts[logical]
            val coords = placed[pos]
            val rubyObj = if (rLayout != null && tok.rubyText != null && !coords.rubyX.isNaN()) {
                val rw = rLayout.size.width.toFloat()
                val rh = rLayout.size.height.toFloat()
                PreparedKaraokeRuby(
                    text = tok.rubyText,
                    layout = rLayout,
                    x = coords.rubyX,
                    y = cursorY + (rowMaxRubyH - rh),
                    width = rw,
                    height = rh,
                )
            } else {
                null
            }
            words.add(
                PreparedKaraokeWord(
                    text = tok.text,
                    startTimeMs = tok.startTimeMs,
                    endTimeMs = tok.endTimeMs,
                    sweepStartMs = span.startMs,
                    sweepEndMs = span.endMs,
                    liftStartMs = tok.liftStartMs,
                    liftDurationMs = tok.liftDurationMs,
                    layout = bLayout,
                    x = coords.baseX,
                    y = rowBaseY,
                    width = bLayout.size.width.toFloat(),
                    height = bLayout.size.height.toFloat(),
                    isLongSyllable = tok.isLongSyllable,
                    ruby = rubyObj,
                ),
            )
            firstStart = minOf(firstStart, span.startMs)
            lastEnd = maxOf(lastEnd, span.endMs)
            earliestAnim = minOf(earliestAnim, tok.startTimeMs, span.startMs, tok.liftStartMs)
            latestLiftSettle = if (maxLiftPx > 0f) {
                maxOf(latestLiftSettle, tok.endTimeMs, span.endMs, tok.liftStartMs + tok.liftDurationMs)
            } else {
                maxOf(latestLiftSettle, tok.endTimeMs, span.endMs)
            }
        }

        val chronoWords = if (isRtl) words.asReversed() else words
        val minX = words.minOf { it.x }
        val maxX = words.maxOf { it.x + it.width }
        val layerMinX = words.minOf { w -> minOf(w.x, w.ruby?.x ?: w.x) }
        val layerMaxX = words.maxOf { w -> maxOf(w.x + w.width, w.ruby?.let { it.x + it.width } ?: (w.x + w.width)) }
        preparedRows.add(
            PreparedKaraokeRow(
                words = words,
                chronologicalWords = chronoWords,
                minX = minX,
                maxX = maxX,
                firstWordStartMs = firstStart,
                lastWordEndMs = lastEnd,
                earliestAnimStartMs = earliestAnim,
                latestLiftSettleMs = latestLiftSettle,
                liftedLayerBounds = Rect(
                    left = layerMinX - glowOutsetPx,
                    top = cursorY - maxLiftPx - glowOutsetPx,
                    right = layerMaxX + glowOutsetPx,
                    bottom = rowBaseY + rowBaseH + glowOutsetPx,
                ),
            ),
        )
        lineEarliestAnim = minOf(lineEarliestAnim, earliestAnim)
        lineLatestAnim = maxOf(lineLatestAnim, latestLiftSettle)
        cursorY = rowBaseY + rowBaseH
    }

    return PreparedKaraokeLine(
        rows = preparedRows,
        totalHeightPx = cursorY + topHeadroomPx * 0.35f,
        isRtl = isRtl,
        earliestAnimStartMs = lineEarliestAnim,
        latestAnimEndMs = lineLatestAnim,
        hasRuby = anyRuby,
    )
}
