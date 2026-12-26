package com.amplayer.navidrome.core.lyrics.ui

import com.amplayer.navidrome.core.model.LyricLine
import com.amplayer.navidrome.core.model.LyricRubySpan
import com.amplayer.navidrome.core.model.LyricWord
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KaraokeRubyLayoutTest {

    private fun measureBase(text: String): Float {
        var total = 0f
        var idx = 0
        while (idx < text.length) {
            val cp = Character.codePointAt(text, idx)
            total += when {
                Character.isWhitespace(cp) -> 8f
                isBreakableCjkCodePoint(cp) || cp >= 0x3000 -> 30f
                else -> 14f
            }
            idx += Character.charCount(cp)
        }
        return total
    }

    private fun measureRuby(text: String): Float {
        var total = 0f
        var idx = 0
        while (idx < text.length) {
            val cp = Character.codePointAt(text, idx)
            total += when {
                Character.isWhitespace(cp) -> 4f
                isBreakableCjkCodePoint(cp) || cp >= 0x3000 -> 13f
                else -> 11f
            }
            idx += Character.charCount(cp)
        }
        return total
    }

    @Test
    fun `expandLineToRubyTokens aligns furigana only over kanji stem and preserves exact karaoke timestamps`() {
        val line = LyricLine(
            startTimeMs = 1_000L,
            endTimeMs = 2_600L,
            text = "落ちても誰か",
            words = persistentListOf(
                LyricWord(
                    text = "落ちても",
                    startTimeMs = 1_000L,
                    endTimeMs = 2_200L,
                    rubySpans = persistentListOf(LyricRubySpan(0, 1, "お")),
                ),
                LyricWord(
                    text = "誰",
                    startTimeMs = 2_200L,
                    endTimeMs = 2_400L,
                    rubySpans = persistentListOf(LyricRubySpan(0, 1, "だれ")),
                ),
                LyricWord(text = "か", startTimeMs = 2_400L, endTimeMs = 2_600L),
            ),
        )

        val tokens = expandLineToRubyTokens(line, showWordRomanization = false, measureBaseWidth = ::measureBase)
        assertEquals(listOf("落", "ちても", "誰", "か"), tokens.map { it.text })
        assertEquals(listOf("お", null, "だれ", null), tokens.map { it.rubyText })

        // "落ちても" (4 equal-width CJK chars, 1000..2200ms) -> "落" gets 1000..1300, "ちても" gets 1300..2200,
        // and both share the parent word's lift start so the word lifts cohesively with zero drift.
        assertEquals(1_000L, tokens[0].startTimeMs)
        assertEquals(1_300L, tokens[0].endTimeMs)
        assertEquals(1_300L, tokens[1].startTimeMs)
        assertEquals(2_200L, tokens[1].endTimeMs)
        assertEquals(tokens[0].liftStartMs, tokens[1].liftStartMs)
        assertEquals(2_200L, tokens[2].startTimeMs)
        assertEquals(2_400L, tokens[2].endTimeMs)
    }

    @Test
    fun `toggling showRomanization off collapses ruby layout for latin pronunciation while preserving inline furigana`() {
        val jyutpingOnlyLine = LyricLine(
            startTimeMs = 1_000L,
            endTimeMs = 2_400L,
            text = "你好",
            words = persistentListOf(
                LyricWord("你", 1_000L, 1_700L, romanization = "nei5"),
                LyricWord("好", 1_700L, 2_400L, romanization = "hou2"),
            ),
            romanization = "nei5 hou2",
        )
        assertTrue(shouldUseRubyLayout(jyutpingOnlyLine, showWordRomanization = true))
        assertFalse(shouldUseRubyLayout(jyutpingOnlyLine, showWordRomanization = false))

        val bothLine = LyricLine(
            startTimeMs = 1_000L,
            endTimeMs = 2_000L,
            text = "誰",
            words = persistentListOf(
                LyricWord(
                    text = "誰",
                    startTimeMs = 1_000L,
                    endTimeMs = 2_000L,
                    romanization = "dare",
                    rubySpans = persistentListOf(LyricRubySpan(0, 1, "だれ")),
                ),
            ),
        )
        // Inline furigana stays active when showRomanization = false, while romaji shows when true.
        assertTrue(shouldUseRubyLayout(bothLine, showWordRomanization = false))
        val tokensOff = expandLineToRubyTokens(bothLine, showWordRomanization = false, measureBaseWidth = ::measureBase)
        val tokensOn = expandLineToRubyTokens(bothLine, showWordRomanization = true, measureBaseWidth = ::measureBase)
        assertEquals(listOf("だれ"), tokensOff.map { it.rubyText })
        assertEquals(listOf("dare"), tokensOn.map { it.rubyText })
    }

    @Test
    fun `line wrap carries ruby atomically with its base word and respects ruby slot width`() {
        val line = LyricLine(
            startTimeMs = 1_000L,
            endTimeMs = 3_000L,
            text = "你好嗎呀",
            words = persistentListOf(
                LyricWord("你", 1_000L, 1_500L, romanization = "nei5"), // ruby = 44px > base 30px
                LyricWord("好", 1_500L, 2_000L, romanization = "hou2"), // ruby = 44px
                LyricWord("嗎", 2_000L, 2_500L, romanization = "maa3"), // ruby = 44px
                LyricWord("呀", 2_500L, 3_000L, romanization = "aa3"), // ruby = 33px
            ),
        )
        val tokens = expandLineToRubyTokens(line, showWordRomanization = true, measureBaseWidth = ::measureBase)
        // Each slot = 44px, rubyMinGap = 6px -> 2 words = 44 + 6 + 44 = 94px <= 110px;
        // 3 words = 44 + 6 + 44 + 6 + 44 = 144px > 110px -> wraps atomically after word 2!
        val rows = wrapRubyTokens(
            tokens = tokens,
            maxWidthPx = 110f,
            measureBaseWidth = ::measureBase,
            measureRubyWidth = ::measureRuby,
            rubyMinGapPx = 6f,
        )
        assertEquals(2, rows.size)
        assertEquals(listOf("你" to "nei5", "好" to "hou2"), rows[0].map { it.text to it.rubyText })
        assertEquals(listOf("嗎" to "maa3", "呀" to "aa3"), rows[1].map { it.text to it.rubyText })
    }

    @Test
    fun `adjacent rubies never overlap and overhanging rubies clamp inside viewport edges`() {
        val slots = listOf(
            RubyRowSlotInput(baseWidth = 30f, rubyWidth = 44f), // nei5
            RubyRowSlotInput(baseWidth = 30f, rubyWidth = 48f), // hou2
            RubyRowSlotInput(baseWidth = 30f, rubyWidth = 52f), // maa3
        )
        val minGap = 6f
        val maxWidth = 180f

        val ltrPlaced = placeRubyRowHorizontally(slots, maxWidthPx = maxWidth, isRightAligned = false, rubyMinGapPx = minGap)
        for (i in ltrPlaced.indices) {
            val rubyLeft = ltrPlaced[i].rubyX
            val rubyRight = rubyLeft + slots[i].rubyWidth
            assertTrue("Ruby $i left=$rubyLeft must be >= 0", rubyLeft >= -1e-3f)
            assertTrue("Ruby $i right=$rubyRight must be <= $maxWidth", rubyRight <= maxWidth + 1e-3f)
            if (i > 0) {
                val prevRight = ltrPlaced[i - 1].rubyX + slots[i - 1].rubyWidth
                assertTrue(
                    "Ruby ${i - 1} right=$prevRight overlaps ruby $i left=$rubyLeft (minGap=$minGap)",
                    prevRight + minGap <= rubyLeft + 1e-3f,
                )
            }
        }

        // Right-aligned duet row must also clamp cleanly inside [0, maxWidth] with zero overlap.
        val rtlPlaced = placeRubyRowHorizontally(slots, maxWidthPx = maxWidth, isRightAligned = true, rubyMinGapPx = minGap)
        val lastRight = rtlPlaced.last().rubyX + slots.last().rubyWidth
        assertEquals(maxWidth, lastRight, 0.5f)
        for (i in rtlPlaced.indices) {
            assertTrue(rtlPlaced[i].rubyX >= -1e-3f)
            assertTrue(rtlPlaced[i].rubyX + slots[i].rubyWidth <= maxWidth + 1e-3f)
            if (i > 0) {
                val prevRight = rtlPlaced[i - 1].rubyX + slots[i - 1].rubyWidth
                assertTrue(prevRight + minGap <= rtlPlaced[i].rubyX + 1e-3f)
            }
        }
    }

    @Test
    fun `narrow furigana centers cleanly over kanji without distorting following okurigana spacing`() {
        // 落(お)ちても: base "落"=30, ruby "お"=13 (narrower than base); base "ちても"=90, no ruby.
        val slots = listOf(
            RubyRowSlotInput(baseWidth = 30f, rubyWidth = 13f),
            RubyRowSlotInput(baseWidth = 90f, rubyWidth = 0f),
        )
        val placed = placeRubyRowHorizontally(slots, maxWidthPx = 300f, isRightAligned = false, rubyMinGapPx = 4f)
        assertEquals(0f, placed[0].baseX, 0.01f)
        assertEquals((30f - 13f) * 0.5f, placed[0].rubyX, 0.01f)
        assertEquals(30f, placed[1].baseX, 0.01f)
        assertTrue(placed[1].rubyX.isNaN())
    }

    @Test
    fun `ruby sweep center stays C0 continuous and synchronized with word progress`() {
        val rubyWidth = 44f
        val feather = 20f

        // LTR: 0% -> -halfFeather (100% unsung), 50% -> rubyWidth/2, 100% -> rubyWidth + halfFeather (100% sung)
        assertEquals(-10f, computeRubySweepCenterX(rubyWidth, feather, 0f, isRtl = false), 0.01f)
        assertEquals(22f, computeRubySweepCenterX(rubyWidth, feather, 0.5f, isRtl = false), 0.01f)
        assertEquals(54f, computeRubySweepCenterX(rubyWidth, feather, 1f, isRtl = false), 0.01f)

        // RTL: symmetric reversal
        assertEquals(54f, computeRubySweepCenterX(rubyWidth, feather, 0f, isRtl = true), 0.01f)
        assertEquals(22f, computeRubySweepCenterX(rubyWidth, feather, 0.5f, isRtl = true), 0.01f)
        assertEquals(-10f, computeRubySweepCenterX(rubyWidth, feather, 1f, isRtl = true), 0.01f)
    }

    @Test
    fun `plain line with inline furigana expands multi-kanji spans atomically without losing plain text`() {
        val plainLine = LyricLine(
            startTimeMs = 2_000L,
            endTimeMs = 5_000L,
            text = "東京の夜",
            rubySpans = persistentListOf(
                LyricRubySpan(0, 2, "とうきょう"),
                LyricRubySpan(3, 4, "よる"),
            ),
        )
        assertFalse(plainLine.isWordSynced)
        assertTrue(shouldUseRubyLayout(plainLine, showWordRomanization = false))
        val tokens = expandLineToRubyTokens(plainLine, showWordRomanization = false, measureBaseWidth = ::measureBase)
        assertEquals(listOf("東京", "の", "夜"), tokens.map { it.text })
        assertEquals(listOf("とうきょう", null, "よる"), tokens.map { it.rubyText })
        assertNull(tokens[1].rubyText)
    }

    @Test
    fun `word-synced line with inline furigana AND whole-line romanization keeps furigana intact under both toggle states`() {
        val line = LyricLine(
            startTimeMs = 1_000L,
            endTimeMs = 3_000L,
            text = "最后のキスは",
            words = persistentListOf(
                LyricWord("最后", 1_000L, 1_700L, rubySpans = persistentListOf(LyricRubySpan(0, 2, "さいご"))),
                LyricWord("の", 1_700L, 1_900L),
                LyricWord("キ", 1_900L, 2_200L),
                LyricWord("ス", 2_200L, 2_600L),
                LyricWord("は", 2_600L, 3_000L),
            ),
            romanization = "sa i go no ki su wa",
        )
        assertTrue(line.hasInlineRuby)
        assertFalse(line.hasWordRomanization)
        assertTrue(shouldUseRubyLayout(line, showWordRomanization = false))
        assertTrue(shouldUseRubyLayout(line, showWordRomanization = true))

        val tokensOff = expandLineToRubyTokens(line, showWordRomanization = false, measureBaseWidth = ::measureBase)
        val tokensOn = expandLineToRubyTokens(line, showWordRomanization = true, measureBaseWidth = ::measureBase)
        assertEquals(listOf("最后", "の", "キ", "ス", "は"), tokensOff.map { it.text })
        assertEquals(listOf("さいご", null, null, null, null), tokensOff.map { it.rubyText })
        assertEquals(tokensOff, tokensOn)
    }
}
