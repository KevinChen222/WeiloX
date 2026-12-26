package com.amplayer.navidrome.core.lyrics.parser

import com.amplayer.navidrome.core.model.LyricLine
import com.amplayer.navidrome.core.model.LyricRubySpan
import com.amplayer.navidrome.core.model.LyricWord
import com.amplayer.navidrome.core.model.LyricsSource
import com.amplayer.navidrome.core.model.ServerId
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsRubyParserTest {

    private val context = LyricsParseContext(
        songId = "song-jp-1",
        serverId = ServerId("srv-1"),
        source = LyricsSource.LRCLIB,
        injectInterludes = false,
    )

    @Test
    fun `parses full-width and half-width kanji furigana and aligns ruby only over kanji stem`() {
        val fullWidth = LyricsRubyParser.parseInlineFurigana("誰（だれ）かを恋（こい）して落（お）ちても")
        assertEquals("誰かを恋して落ちても", fullWidth.baseText)
        assertEquals(
            listOf(
                LyricRubySpan(0, 1, "だれ"),
                LyricRubySpan(3, 4, "こい"),
                LyricRubySpan(6, 7, "お"),
            ),
            fullWidth.rubySpans,
        )

        val halfWidth = LyricsRubyParser.parseInlineFurigana("落(お)ちても誰(だれ)か")
        assertEquals("落ちても誰か", halfWidth.baseText)
        assertEquals(
            listOf(
                LyricRubySpan(0, 1, "お"),
                LyricRubySpan(4, 5, "だれ"),
            ),
            halfWidth.rubySpans,
        )
    }

    @Test
    fun `parses multi-kanji compounds iteration marks and katakana ateji furigana`() {
        val compound = LyricsRubyParser.parseInlineFurigana("東京（とうきょう）の星空（ほしぞら）を見上（みあ）げて")
        assertEquals("東京の星空を見上げて", compound.baseText)
        assertEquals(
            listOf(
                LyricRubySpan(0, 2, "とうきょう"),
                LyricRubySpan(3, 5, "ほしぞら"),
                LyricRubySpan(6, 8, "みあ"),
            ),
            compound.rubySpans,
        )

        val special = LyricsRubyParser.parseInlineFurigana("日々（ひび）と一ヶ月（いっかげつ）の地球（アース）")
        assertEquals("日々と一ヶ月の地球", special.baseText)
        assertEquals(
            listOf(
                LyricRubySpan(0, 2, "ひび"),
                LyricRubySpan(3, 6, "いっかげつ"),
                LyricRubySpan(7, 9, "アース"),
            ),
            special.rubySpans,
        )
    }

    @Test
    fun `preserves ordinary parentheses backing vocals musical cues and unannotated kanji verbatim`() {
        val cases = listOf(
            "Hello (Yeah) (Ooh)",
            "君と歌う（合唱）",
            "（コーラス）君の歌",
            "夢（コーラス）",
            "夢 （コーラス）",
            "最後 (Yeah)",
            "恋の季節（1番）",
            "Repeat (2x)",
            "誰（だれ)",
            "誰（だ（れ））",
            "未注音漢字そのまま",
        )
        for (raw in cases) {
            val parsed = LyricsRubyParser.parseInlineFurigana(raw)
            assertEquals("Expected verbatim text for '$raw'", raw, parsed.baseText)
            assertTrue("Expected no ruby spans for '$raw'", parsed.rubySpans.isEmpty())
        }

        val mixed = LyricsRubyParser.parseInlineFurigana("（コーラス）誰（だれ）かを想（おも）う (Yeah)")
        assertEquals("（コーラス）誰かを想う (Yeah)", mixed.baseText)
        assertEquals(
            listOf(
                LyricRubySpan(6, 7, "だれ"),
                LyricRubySpan(9, 10, "おも"),
            ),
            mixed.rubySpans,
        )
    }

    @Test
    fun `preserves exact karaoke word timestamps for within-word and cross-word furigana`() {
        val withinWordLine = LyricLine(
            startTimeMs = 1_000L,
            endTimeMs = 3_200L,
            text = "落（お）ちても誰（だれ）か",
            words = persistentListOf(
                LyricWord("落（お）ちても", 1_000L, 2_200L),
                LyricWord("誰（だれ）", 2_200L, 2_800L),
                LyricWord("か", 2_800L, 3_200L),
            ),
        )
        val extracted = LyricsRubyParser.extractLineFurigana(withinWordLine)
        assertEquals("落ちても誰か", extracted.text)
        assertEquals(3, extracted.words.size)
        assertEquals("落ちても", extracted.words[0].text)
        assertEquals(1_000L, extracted.words[0].startTimeMs)
        assertEquals(2_200L, extracted.words[0].endTimeMs)
        assertEquals(listOf(LyricRubySpan(0, 1, "お")), extracted.words[0].rubySpans)
        assertEquals("誰", extracted.words[1].text)
        assertEquals(2_200L, extracted.words[1].startTimeMs)
        assertEquals(2_800L, extracted.words[1].endTimeMs)
        assertEquals(listOf(LyricRubySpan(0, 1, "だれ")), extracted.words[1].rubySpans)
        assertEquals("か", extracted.words[2].text)
        assertTrue(extracted.words[2].rubySpans.isEmpty())

        val crossWordLine = LyricLine(
            startTimeMs = 1_000L,
            endTimeMs = 2_400L,
            text = "落（お）ちても",
            words = persistentListOf(
                LyricWord("落", 1_000L, 1_400L),
                LyricWord("（お）", 1_400L, 1_450L),
                LyricWord("ちても", 1_450L, 2_400L),
            ),
        )
        val crossExtracted = LyricsRubyParser.extractLineFurigana(crossWordLine)
        assertEquals("落ちても", crossExtracted.text)
        assertEquals(2, crossExtracted.words.size)
        assertEquals("落", crossExtracted.words[0].text)
        assertEquals(1_000L, crossExtracted.words[0].startTimeMs)
        assertEquals(1_450L, crossExtracted.words[0].endTimeMs)
        assertEquals(listOf(LyricRubySpan(0, 1, "お")), crossExtracted.words[0].rubySpans)
        assertEquals("ちても", crossExtracted.words[1].text)
        assertEquals(1_450L, crossExtracted.words[1].startTimeMs)
        assertEquals(2_400L, crossExtracted.words[1].endTimeMs)
    }

    @Test
    fun `works across plain LRC ELRC and SRT parsers without turning plain lines into word-synced lines`() {
        val registry = LyricsParserRegistry()

        val plainTrack = registry.parse("誰（だれ）かを愛（あい）す\n(Yeah)", context)
        assertNotNull(plainTrack)
        assertFalse(plainTrack!!.isWordByWord)
        assertEquals("誰かを愛す", plainTrack.lines[0].text)
        assertEquals(listOf(LyricRubySpan(0, 1, "だれ"), LyricRubySpan(3, 4, "あい")), plainTrack.lines[0].rubySpans)
        assertEquals("(Yeah)", plainTrack.lines[1].text)
        assertTrue(plainTrack.lines[1].rubySpans.isEmpty())

        val elrc = "[00:01.00]<00:01.00>落（お）ちても<00:02.00>恋（こい）<00:02.80>"
        val elrcTrack = registry.parse(elrc, context)
        assertNotNull(elrcTrack)
        assertTrue(elrcTrack!!.isWordByWord)
        val line = elrcTrack.lines.single()
        assertEquals("落ちても恋", line.text)
        assertEquals(2, line.words.size)
        assertEquals(listOf(LyricRubySpan(0, 1, "お")), line.words[0].rubySpans)
        assertEquals(listOf(LyricRubySpan(0, 1, "こい")), line.words[1].rubySpans)
    }

    @Test
    fun `parses spaced ASCII and fullwidth furigana while preserving English word spacing`() {
        val fullWidthSpaced = LyricsRubyParser.parseInlineFurigana("最后 （さいご） のキスは")
        assertEquals("最后のキスは", fullWidthSpaced.baseText)
        assertEquals(listOf(LyricRubySpan(0, 2, "さいご")), fullWidthSpaced.rubySpans)

        val halfWidthSpaced = LyricsRubyParser.parseInlineFurigana("最後 (さいご) のキスは")
        assertEquals("最後のキスは", halfWidthSpaced.baseText)
        assertEquals(listOf(LyricRubySpan(0, 2, "さいご")), halfWidthSpaced.rubySpans)

        val fullwidthSpace = LyricsRubyParser.parseInlineFurigana("最後\u3000（さいご）\u3000のキスは")
        assertEquals("最後のキスは", fullwidthSpace.baseText)
        assertEquals(listOf(LyricRubySpan(0, 2, "さいご")), fullwidthSpace.rubySpans)

        val trailingKanji = LyricsRubyParser.parseInlineFurigana("誰 （だれ）")
        assertEquals("誰", trailingKanji.baseText)
        assertEquals(listOf(LyricRubySpan(0, 1, "だれ")), trailingKanji.rubySpans)

        val beforeEnglish = LyricsRubyParser.parseInlineFurigana("最后 （さいご） Kiss (Yeah)")
        assertEquals("最后 Kiss (Yeah)", beforeEnglish.baseText)
        assertEquals(listOf(LyricRubySpan(0, 2, "さいご")), beforeEnglish.rubySpans)

        val spacedCrossWordLine = LyricLine(
            startTimeMs = 1_000L,
            endTimeMs = 3_000L,
            text = "最后 （さいご） のキスは",
            words = persistentListOf(
                LyricWord("最后", 1_000L, 1_500L, isTrailingSpace = true),
                LyricWord("（さいご）", 1_500L, 1_700L, isTrailingSpace = true),
                LyricWord("のキスは", 1_700L, 3_000L),
            ),
        )
        val extractedWords = LyricsRubyParser.extractLineFurigana(spacedCrossWordLine)
        assertEquals("最后のキスは", extractedWords.text)
        assertEquals(2, extractedWords.words.size)
        assertEquals("最后", extractedWords.words[0].text)
        assertFalse(extractedWords.words[0].isTrailingSpace)
        assertEquals(listOf(LyricRubySpan(0, 2, "さいご")), extractedWords.words[0].rubySpans)
        assertEquals("のキスは", extractedWords.words[1].text)
    }
}
