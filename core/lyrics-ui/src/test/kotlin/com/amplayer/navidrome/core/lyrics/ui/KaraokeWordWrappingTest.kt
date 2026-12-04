package com.amplayer.navidrome.core.lyrics.ui

import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.core.model.LyricWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KaraokeWordWrappingTest {

    /**
     * Deterministic monospace-like measurer:
     * - CJK/fullwidth code points = 20px
     * - Space = 6px
     * - Latin/ASCII/other code points = 10px
     */
    private fun measureFixedWidth(text: String): Float {
        var total = 0f
        var idx = 0
        while (idx < text.length) {
            val cp = Character.codePointAt(text, idx)
            total += when {
                Character.isWhitespace(cp) -> 6f
                isBreakableCjkCodePoint(cp) || cp >= 0x3000 -> 20f
                else -> 10f
            }
            idx += Character.charCount(cp)
        }
        return total
    }

    private fun word(
        text: String,
        startMs: Long = 0L,
        endMs: Long = 200L,
        trailingSpace: Boolean = false,
    ): LyricWord = LyricWord(
        text = text,
        startTimeMs = startMs,
        endTimeMs = endMs,
        isTrailingSpace = trailingSpace,
    )

    private fun List<List<WrappedKaraokeToken>>.asRowStrings(): List<String> =
        map { row -> row.joinToString(separator = "") { it.text } }

    @Test
    fun `english whole words wrap to next line intact when remaining space is insufficient`() {
        val words = listOf(
            word("Hello", 0, 200, trailingSpace = true),
            word("world", 200, 400, trailingSpace = true),
            word("tonight", 400, 700, trailingSpace = false),
        )
        // "Hello world" = 50 + 6 + 50 = 106px; "Hello world tonight" = 182px.
        val rows = wrapKaraokeWords(
            words = words,
            maxWidthPx = 120f,
            measureWidth = ::measureFixedWidth,
        )
        assertEquals(listOf("Hello world", "tonight"), rows.asRowStrings())
    }

    @Test
    fun `syllable-split english karaoke word moves as a single atomic unit onto next line`() {
        val words = listOf(
            word("Everything", 0, 300, trailingSpace = true),
            word("is", 300, 450, trailingSpace = true),
            word("beau", 450, 600, trailingSpace = false),
            word("ti", 600, 750, trailingSpace = false),
            word("ful", 750, 950, trailingSpace = true),
            word("now", 950, 1200, trailingSpace = false),
        )
        // Row 1 width budget = 180px:
        // "Everything is " = 100 + 6 + 20 + 6 = 132px; remaining = 48px.
        // "beau" (40px) alone WOULD have fit on row 1, but "beautiful" (90px) does NOT.
        // Entire "beautiful" must move to row 2 without splitting "beau" / "tiful".
        val rows = wrapKaraokeWords(
            words = words,
            maxWidthPx = 180f,
            measureWidth = ::measureFixedWidth,
        )
        assertEquals(listOf("Everything is", "beautiful now"), rows.asRowStrings())
        // Individual syllable timings on row 2 remain preserved for word-by-word sweep.
        assertEquals(listOf("beau", "ti", "ful ", "now"), rows[1].map { it.text })
        assertEquals(450L, rows[1][0].startTimeMs)
        assertEquals(600L, rows[1][1].startTimeMs)
        assertEquals(750L, rows[1][2].startTimeMs)
    }

    @Test
    fun `contractions hyphenated words and attached punctuation stay intact across wraps`() {
        val words = listOf(
            word("We", 0, 150, trailingSpace = true),
            word("don", 150, 300, trailingSpace = false),
            word("'", 300, 320, trailingSpace = false),
            word("t", 320, 420, trailingSpace = true),
            word("stop", 420, 600, trailingSpace = false),
            word(",", 600, 650, trailingSpace = true),
            word("rock", 650, 800, trailingSpace = false),
            word("-", 800, 820, trailingSpace = false),
            word("n", 820, 860, trailingSpace = false),
            word("-", 860, 880, trailingSpace = false),
            word("roll", 880, 1050, trailingSpace = false),
            word("!", 1050, 1100, trailingSpace = false),
        )
        // Row budget = 115px:
        // "We don't" = 20 + 6 + 50 = 76px; adding " stop," (+6 + 50 = 132px > 115px) wraps whole "stop,".
        // Row 2: "stop," = 50px; adding " rock-n-roll!" (+6 + 120 = 176px > 115px) wraps whole "rock-n-roll!"
        // Wait: "rock-n-roll!" = 120px > 115px, so test with 130px where "rock-n-roll!" fits on row 3.
        val rows = wrapKaraokeWords(
            words = words,
            maxWidthPx = 130f,
            measureWidth = ::measureFixedWidth,
        )
        assertEquals(listOf("We don't", "stop,", "rock-n-roll!"), rows.asRowStrings())
    }

    @Test
    fun `cjk lyrics wrap cleanly between characters while keeping punctuation attached`() {
        val chars = listOf("爱", "情", "，", "来", "得", "太", "快", "！")
        val words = chars.mapIndexed { idx, ch ->
            word(ch, startMs = idx * 200L, endMs = (idx + 1) * 200L, trailingSpace = false)
        }
        // Width = 50px -> fits 2 CJK chars (40px), NOT 3 (60px).
        // "爱" (20) fits; "情，" (40) together does not fit after "爱" (20 + 40 = 60 > 50),
        // so "情，" moves together to row 2 instead of stranding "，" at the start of row 2.
        val rows = wrapKaraokeWords(
            words = words,
            maxWidthPx = 50f,
            measureWidth = ::measureFixedWidth,
        )
        assertEquals(listOf("爱", "情，", "来得", "太", "快！"), rows.asRowStrings())
        rows.forEach { row ->
            val text = row.joinToString("") { it.text }
            assertFalse("Line must never start with closing punctuation: $text", text.startsWith("，") || text.startsWith("！"))
        }
    }

    @Test
    fun `cjk opening brackets never orphan at line end`() {
        val chars = listOf("爱", "「", "龙", "卷", "风", "」")
        val words = chars.mapIndexed { idx, ch ->
            word(ch, startMs = idx * 200L, endMs = (idx + 1) * 200L, trailingSpace = false)
        }
        // Width = 45px (2 CJK chars = 40px):
        // "爱" = 20px; "「龙" = 40px must move together to row 2 instead of leaving "「" alone at row 1 end.
        val rows = wrapKaraokeWords(
            words = words,
            maxWidthPx = 45f,
            measureWidth = ::measureFixedWidth,
        )
        assertEquals(listOf("爱", "「龙", "卷", "风」"), rows.asRowStrings())
    }

    @Test
    fun `cjk and english mixed line wraps cjk naturally without splitting english word`() {
        val words = listOf(
            word("我", 0, 150),
            word("的", 150, 300),
            word("be", 300, 400),
            word("au", 400, 500),
            word("ti", 500, 600),
            word("ful", 600, 750),
            word("世", 750, 900),
            word("界", 900, 1050),
        )
        // Width = 110px:
        // Balanced DP breaks cleanly at script boundaries ["我的", "beautiful", "世界"] instead of
        // stranding orphan "界" on row 3, while greedy packing fills row 2 to ["beautiful世", "界"].
        val balancedRows = wrapKaraokeWords(
            words = words,
            maxWidthPx = 110f,
            measureWidth = ::measureFixedWidth,
        )
        assertEquals(listOf("我的", "beautiful", "世界"), balancedRows.asRowStrings())

        val greedyRows = wrapKaraokeWords(
            words = words,
            maxWidthPx = 110f,
            measureWidth = ::measureFixedWidth,
            balanced = false,
        )
        assertEquals(listOf("我的", "beautiful世", "界"), greedyRows.asRowStrings())
    }

    @Test
    fun `japanese prolonged sound mark and small kana stay attached to preceding character`() {
        val words = listOf(
            word("き", 0, 100),
            word("み", 100, 200),
            word("ま", 200, 300),
            word("っ", 300, 400),
            word("て", 400, 500),
        )
        // Width = 60px (3 kana = 60px):
        // "き"(20) + "み"(20) = 40px; "まっ"(40px) moves together to row 2 rather than stranding "っ".
        val rows = wrapKaraokeWords(
            words = words,
            maxWidthPx = 60f,
            measureWidth = ::measureFixedWidth,
        )
        assertEquals(listOf("きみ", "まって"), rows.asRowStrings())
    }

    @Test
    fun `trailing space at line end does not cause premature wrap and is trimmed`() {
        val twoWords = listOf(
            word("Hello", 0, 200, trailingSpace = true),
            word("world", 200, 400, trailingSpace = true),
        )
        // "Hello world" visible width = 50 + 6 + 50 = 106px (with trailing space = 112px).
        // With maxWidthPx = 106f, "world" MUST still fit on row 1 and trim its trailing space.
        val singleRow = wrapKaraokeWords(
            words = twoWords,
            maxWidthPx = 106f,
            measureWidth = ::measureFixedWidth,
        )
        assertEquals(listOf("Hello world"), singleRow.asRowStrings())
        assertFalse(singleRow[0].last().text.endsWith(" "))

        val threeWords = twoWords + word("next", 400, 600, trailingSpace = false)
        val greedyRows = wrapKaraokeWords(
            words = threeWords,
            maxWidthPx = 106f,
            measureWidth = ::measureFixedWidth,
            balanced = false,
        )
        assertEquals(listOf("Hello world", "next"), greedyRows.asRowStrings())
        assertFalse(greedyRows[0].last().text.endsWith(" "))
    }

    @Test
    fun `standalone whitespace tokens and leading whitespace on wrapped lines are normalized`() {
        val words = listOf(
            word(" ", 0, 50),
            word("Hello", 50, 250),
            word(" ", 250, 300),
            word("world", 300, 500),
            word(" again", 500, 700),
        )
        // Width = 60px -> "Hello" (50), "world" (50), "again" (50) each on its own flush row.
        val rows = wrapKaraokeWords(
            words = words,
            maxWidthPx = 60f,
            measureWidth = ::measureFixedWidth,
        )
        assertEquals(listOf("Hello", "world", "again"), rows.asRowStrings())
        rows.forEach { row ->
            val joined = row.joinToString("") { it.text }
            assertEquals(joined.trim(), joined)
        }
    }

    @Test
    fun `oversized single word falls back to character break only after moving to fresh line`() {
        val words = listOf(
            word("Oh", 0, 200, trailingSpace = true),
            word("supercalifragilistic", 200, 2200, trailingSpace = false),
        )
        // Width = 80px (8 latin chars).
        // "Oh" (20px) stays on row 1; oversized 20-char word starts on fresh row 2 and splits 8 + 8 + 4.
        val rows = wrapKaraokeWords(
            words = words,
            maxWidthPx = 80f,
            measureWidth = ::measureFixedWidth,
        )
        assertEquals(listOf("Oh", "supercal", "ifragili", "stic"), rows.asRowStrings())
        // Proportional timestamps are strictly non-decreasing and cover [200..2200].
        val splitTokens = rows.drop(1).flatten()
        assertEquals(200L, splitTokens.first().startTimeMs)
        assertEquals(2200L, splitTokens.last().endTimeMs)
        for (i in 1 until splitTokens.size) {
            assertTrue(splitTokens[i].startTimeMs >= splitTokens[i - 1].startTimeMs)
            assertTrue(splitTokens[i].endTimeMs >= splitTokens[i].startTimeMs)
        }
    }

    @Test
    fun `oversized multi-syllable word moves to fresh line then breaks cleanly between syllables`() {
        val words = listOf(
            word("Oh", 0, 100, trailingSpace = true),
            word("su", 100, 200),
            word("per", 200, 300),
            word("ca", 300, 400),
            word("li", 400, 500),
            word("fra", 500, 600),
            word("gi", 600, 700),
            word("lis", 700, 800),
            word("tic", 800, 900, trailingSpace = true),
            word("!", 900, 950),
        )
        // Width = 70px (7 latin chars):
        // "Oh" stays on row 1; whole oversized word starts on row 2 and breaks at syllable boundaries.
        val rows = wrapKaraokeWords(
            words = words,
            maxWidthPx = 70f,
            measureWidth = ::measureFixedWidth,
        )
        assertEquals("Oh", rows[0].joinToString("") { it.text })
        for (row in rows) {
            val rowText = row.joinToString("") { it.text }
            assertTrue("Row '$rowText' exceeded maxWidthPx", measureFixedWidth(rowText) <= 70f)
        }
        assertEquals(
            "Ohsupercalifragilistic!",
            rows.joinToString("") { r -> r.joinToString("") { it.text.trim() } },
        )
    }

    @Test
    fun `oversized multi-word single token splits on word boundaries before character fallback`() {
        val words = listOf(
            word("in the middle of the night", 0, 2600, trailingSpace = false),
        )
        // Width = 100px: must split on spaces ("in the", "middle of", "the night"), NEVER mid-word.
        val rows = wrapKaraokeWords(
            words = words,
            maxWidthPx = 100f,
            measureWidth = ::measureFixedWidth,
        )
        assertEquals(listOf("in the", "middle of", "the night"), rows.asRowStrings())
    }

    @Test
    fun `oversized token containing supplementary emoji never tears UTF-16 surrogate pairs`() {
        val emoji = "\uD83C\uDFB5" // 🎵 (2 UTF-16 code units, 1 code point)
        val words = listOf(word(emoji.repeat(5), 0, 1000))
        // Each emoji = 20px, maxWidthPx = 45px -> 2 emojis per row (40px), never half a surrogate.
        val rows = wrapKaraokeWords(
            words = words,
            maxWidthPx = 45f,
            measureWidth = ::measureFixedWidth,
        )
        assertEquals(listOf(emoji + emoji, emoji + emoji, emoji), rows.asRowStrings())
        rows.flatten().forEach { token ->
            token.text.forEachIndexed { idx, ch ->
                if (Character.isHighSurrogate(ch)) {
                    assertTrue(idx + 1 < token.text.length && Character.isLowSurrogate(token.text[idx + 1]))
                }
            }
        }
    }

    @Test
    fun `empty words or non-positive width produce empty rows safely`() {
        assertTrue(wrapKaraokeWords(emptyList(), 200f, ::measureFixedWidth).isEmpty())
        assertTrue(wrapKaraokeWords(listOf(word("Hello")), 0f, ::measureFixedWidth).isEmpty())
        assertTrue(wrapKaraokeWords(listOf(word("Hello")), -10f, ::measureFixedWidth).isEmpty())
    }

    @Test
    fun `canBreakBetweenTokens enforces word integrity and cjk flexibility`() {
        assertFalse(canBreakBetweenTokens("beau", "ti"))
        assertFalse(canBreakBetweenTokens("don", "'"))
        assertFalse(canBreakBetweenTokens("'", "t"))
        assertFalse(canBreakBetweenTokens("world", ","))
        assertFalse(canBreakBetweenTokens("(", "yeah"))
        assertFalse(canBreakBetweenTokens("情", "，"))
        assertFalse(canBreakBetweenTokens("「", "龙"))
        assertFalse(canBreakBetweenTokens("ま", "っ"))

        assertTrue(canBreakBetweenTokens("hello ", "world"))
        assertTrue(canBreakBetweenTokens("hello", " world"))
        assertTrue(canBreakBetweenTokens("爱", "情"))
        assertTrue(canBreakBetweenTokens("的", "beautiful"))
        assertTrue(canBreakBetweenTokens("beautiful", "世"))
        assertTrue(canBreakBetweenTokens("，", "来"))
    }

    @Test
    fun `dp balanced wrapping eliminates trailing cjk orphan character`() {
        val chars = listOf("夜", "空", "中", "最", "亮", "的", "星")
        val words = chars.mapIndexed { idx, ch ->
            word(ch, startMs = idx * 200L, endMs = (idx + 1) * 200L)
        }
        // Width = 120px (fits 6 CJK chars). Greedy leaves a lone orphan ["夜空中最亮的", "星"];
        // balanced DP balances the two rows top-heavily into ["夜空中最", "亮的星"].
        val balancedRows = wrapKaraokeWords(
            words = words,
            maxWidthPx = 120f,
            measureWidth = ::measureFixedWidth,
            balanced = true,
        )
        assertEquals(listOf("夜空中最", "亮的星"), balancedRows.asRowStrings())

        val greedyRows = wrapKaraokeWords(
            words = words,
            maxWidthPx = 120f,
            measureWidth = ::measureFixedWidth,
            balanced = false,
        )
        assertEquals(listOf("夜空中最亮的", "星"), greedyRows.asRowStrings())
    }

    @Test
    fun `cjk latin autospace detection and annotated text insertion work cleanly`() {
        assertTrue(needsCjkLatinGap('的'.code, 'i'.code))
        assertTrue(needsCjkLatinGap('6'.code, '响'.code))
        assertTrue(needsCjkLatinGap('A'.code, '中'.code))
        assertTrue(needsCjkLatinGap('中'.code, '9'.code))
        assertFalse(needsCjkLatinGap('中'.code, '文'.code))
        assertFalse(needsCjkLatinGap('a'.code, 'b'.code))
        assertFalse(needsCjkLatinGap('中'.code, ' '.code))
        assertFalse(needsCjkLatinGap('中'.code, '，'.code))

        // Pure single-script strings take the zero-allocation fast path (null).
        assertNull(buildCjkLatinAutospacedText("夜空中最亮的星", 29.sp))
        assertNull(buildCjkLatinAutospacedText("Hello world 2026", 29.sp))

        val styled = buildCjkLatinAutospacedText("我的iPhone16响了", 29.sp)
        assertNotNull(styled)
        styled!!
        assertEquals("我的\u3000iPhone16\u3000响了", styled.text)
        assertEquals(2, styled.spanStyles.size)
        styled.spanStyles.forEach { range ->
            assertEquals(29f * CJK_LATIN_AUTOSPACE_EM, range.item.fontSize.value, 0.001f)
        }
    }

    @Test
    fun `autospace gap width is accounted for during wrapping so rows never overflow`() {
        val words = listOf(
            word("我", 0, 150),
            word("的", 150, 300),
            word("abc", 300, 600),
        )
        // "我的" = 40px, "abc" = 30px; with 4px CJK/Latin autospace gap total = 74px.
        val wrappedAt72 = wrapKaraokeWords(
            words = words,
            maxWidthPx = 72f,
            measureWidth = ::measureFixedWidth,
            autospaceGapPx = 4f,
        )
        assertEquals(listOf("我的", "abc"), wrappedAt72.asRowStrings())

        val singleRowAt74 = wrapKaraokeWords(
            words = words,
            maxWidthPx = 74f,
            measureWidth = ::measureFixedWidth,
            autospaceGapPx = 4f,
        )
        assertEquals(listOf("我的abc"), singleRowAt74.asRowStrings())
    }
}
