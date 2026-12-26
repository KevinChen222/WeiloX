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

    @Test
    fun `extracts multi-token cross-word YRC QRC KRC furigana across char and syllable splits`() {
        fun timedWords(vararg tokens: String, stepMs: Long = 100L) =
            tokens.mapIndexed { idx, t -> LyricWord(t, 1_000L + idx * stepMs, 1_000L + (idx + 1) * stepMs) }

        // 1. Char-by-char NetEase YRC: ["最", "后", "（", "さ", "い", "ご", "）", "の", "キ", "ス", "は"]
        val charByChar = LyricLine(
            startTimeMs = 1_000L,
            endTimeMs = 2_100L,
            text = "最后（さいご）のキスは",
            words = persistentListOf(*timedWords("最", "后", "（", "さ", "い", "ご", "）", "の", "キ", "ス", "は").toTypedArray()),
        )
        val extracted1 = LyricsRubyParser.extractLineFurigana(charByChar)
        assertEquals("最后のキスは", extracted1.text)
        assertEquals(listOf("最后", "の", "キ", "ス", "は"), extracted1.words.map { it.text })
        assertEquals(1_000L, extracted1.words[0].startTimeMs)
        assertEquals(1_700L, extracted1.words[0].endTimeMs)
        assertEquals(listOf(LyricRubySpan(0, 2, "さいご")), extracted1.words[0].rubySpans)

        // 2. Explicit space tokens around multi-token furigana: ["最", "后", " ", "（", "さ", "い", "ご", "）", " ", "の"]
        val explicitSpaced = LyricLine(
            startTimeMs = 1_000L,
            endTimeMs = 2_000L,
            text = "最后 （さいご） の",
            words = persistentListOf(*timedWords("最", "后", " ", "（", "さ", "い", "ご", "）", " ", "の").toTypedArray()),
        )
        val extracted2 = LyricsRubyParser.extractLineFurigana(explicitSpaced)
        assertEquals("最后の", extracted2.text)
        assertEquals(listOf("最后", "の"), extracted2.words.map { it.text })
        assertFalse(extracted2.words[0].isTrailingSpace)
        assertEquals(1_000L, extracted2.words[0].startTimeMs)
        assertEquals(1_800L, extracted2.words[0].endTimeMs)
        assertEquals(listOf(LyricRubySpan(0, 2, "さいご")), extracted2.words[0].rubySpans)

        // 3. Syllable-grouped parens: ["苦", "（に", "が）", "く", "て", "せ", "つ", "な", "い", "香", "（か", "お）", "り"]
        val syllableGrouped = LyricLine(
            startTimeMs = 1_000L,
            endTimeMs = 2_300L,
            text = "苦（にが）くてせつない香（かお）り",
            words = persistentListOf(
                *timedWords("苦", "（に", "が）", "く", "て", "せ", "つ", "な", "い", "香", "（か", "お）", "り").toTypedArray(),
            ),
        )
        val extracted3 = LyricsRubyParser.extractLineFurigana(syllableGrouped)
        assertEquals("苦くてせつない香り", extracted3.text)
        assertEquals(listOf("苦", "く", "て", "せ", "つ", "な", "い", "香", "り"), extracted3.words.map { it.text })
        assertEquals(listOf(LyricRubySpan(0, 1, "にが")), extracted3.words[0].rubySpans)
        assertEquals(1_000L, extracted3.words[0].startTimeMs)
        assertEquals(1_300L, extracted3.words[0].endTimeMs)
        assertEquals(listOf(LyricRubySpan(0, 1, "かお")), extracted3.words[7].rubySpans)
        assertEquals(1_900L, extracted3.words[7].startTimeMs)
        assertEquals(2_200L, extracted3.words[7].endTimeMs)

        // 4. Multi-kanji compounds + syllable-split readings: ["明", "日", "（あ", "し", "た）", "の", "今", "頃", "（い", "ま", "ご", "ろ）", "に", "は"]
        val compounds = LyricLine(
            startTimeMs = 1_000L,
            endTimeMs = 2_400L,
            text = "明日（あした）の今頃（いまごろ）には",
            words = persistentListOf(
                *timedWords("明", "日", "（あ", "し", "た）", "の", "今", "頃", "（い", "ま", "ご", "ろ）", "に", "は").toTypedArray(),
            ),
        )
        val extracted4 = LyricsRubyParser.extractLineFurigana(compounds)
        assertEquals("明日の今頃には", extracted4.text)
        assertEquals(listOf("明日", "の", "今頃", "に", "は"), extracted4.words.map { it.text })
        assertEquals(listOf(LyricRubySpan(0, 2, "あした")), extracted4.words[0].rubySpans)
        assertEquals(1_000L, extracted4.words[0].startTimeMs)
        assertEquals(1_500L, extracted4.words[0].endTimeMs)
        assertEquals(listOf(LyricRubySpan(0, 2, "いまごろ")), extracted4.words[2].rubySpans)
        assertEquals(1_600L, extracted4.words[2].startTimeMs)
        assertEquals(2_200L, extracted4.words[2].endTimeMs)

        // 5. Open paren attached to kanji token & remainder after close paren: ["苦（", "に", "が）く", "て"]
        val gluedBothEnds = LyricLine(
            startTimeMs = 1_000L,
            endTimeMs = 1_400L,
            text = "苦（にが）くて",
            words = persistentListOf(*timedWords("苦（", "に", "が）く", "て").toTypedArray()),
        )
        val extracted5 = LyricsRubyParser.extractLineFurigana(gluedBothEnds)
        assertEquals("苦くて", extracted5.text)
        assertEquals(listOf("苦", "く", "て"), extracted5.words.map { it.text })
        assertEquals(listOf(LyricRubySpan(0, 1, "にが")), extracted5.words[0].rubySpans)
        assertEquals(1_000L, extracted5.words[0].startTimeMs)
        assertEquals(1_200L, extracted5.words[0].endTimeMs)
        assertEquals(1_200L, extracted5.words[1].startTimeMs)
        assertEquals(1_300L, extracted5.words[1].endTimeMs)
    }

    @Test
    fun `preserves multi-token non-furigana parens musical cues and English word spacing verbatim`() {
        fun timedWords(vararg tokens: String, stepMs: Long = 100L) =
            tokens.mapIndexed { idx, t -> LyricWord(t, 1_000L + idx * stepMs, 1_000L + (idx + 1) * stepMs) }

        val yeahTokens = timedWords("(", "Y", "e", "a", "h", ")")
        val yeahLine = LyricLine(1_000L, 1_600L, "(Yeah)", words = persistentListOf(*yeahTokens.toTypedArray()))
        val yeahOut = LyricsRubyParser.extractLineFurigana(yeahLine)
        assertEquals("(Yeah)", yeahOut.text)
        assertEquals(listOf("(", "Y", "e", "a", "h", ")"), yeahOut.words.map { it.text })
        assertFalse(yeahOut.hasInlineRuby)

        val chorusTokens = timedWords("夢", "（", "コ", "ー", "ラ", "ス", "）")
        val chorusLine = LyricLine(1_000L, 1_700L, "夢（コーラス）", words = persistentListOf(*chorusTokens.toTypedArray()))
        val chorusOut = LyricsRubyParser.extractLineFurigana(chorusLine)
        assertEquals("夢（コーラス）", chorusOut.text)
        assertEquals(listOf("夢", "（", "コ", "ー", "ラ", "ス", "）"), chorusOut.words.map { it.text })
        assertFalse(chorusOut.hasInlineRuby)

        val standaloneChorus = timedWords("（", "コ", "ー", "ラ", "ス", "）")
        val standaloneLine = LyricLine(1_000L, 1_600L, "（コーラス）", words = persistentListOf(*standaloneChorus.toTypedArray()))
        val standaloneOut = LyricsRubyParser.extractLineFurigana(standaloneLine)
        assertEquals("（コーラス）", standaloneOut.text)
        assertFalse(standaloneOut.hasInlineRuby)

        // Spaced multi-token furigana before English preserves space before English
        val beforeEnglish = LyricLine(
            startTimeMs = 1_000L,
            endTimeMs = 2_000L,
            text = "最后 （さいご） Kiss",
            words = persistentListOf(*timedWords("最", "后", " ", "（", "さ", "い", "ご", "）", " ", "Kiss").toTypedArray()),
        )
        val beforeEnglishOut = LyricsRubyParser.extractLineFurigana(beforeEnglish)
        assertEquals("最后 Kiss", beforeEnglishOut.text)
        assertEquals(listOf(LyricRubySpan(0, 2, "さいご")), beforeEnglishOut.words[0].rubySpans)

        // End-to-end NetEase raw YRC payload parsing + furigana extraction (compact & spaced)
        val rawYrc = """
            [18000,4500](18000,300,0)最(18300,300,0)后(18600,0,0)（(18600,100,0)さ(18700,100,0)い(18800,100,0)ご(18900,0,0)）(18900,300,0)の(19200,300,0)キ(19500,300,0)ス(19800,300,0)は
            [23000,4000](23000,300,0)最(23300,300,0)后 (23600,0,0)（(23600,100,0)さ(23700,100,0)い(23800,100,0)ご(23900,0,0)） (23900,300,0)の
        """.trimIndent()
        val yrcLines = LyricsRubyParser.extractTrackFurigana(LyricsWordPronunciationAligner.parseYrcLines(rawYrc))
        assertEquals(2, yrcLines.size)
        assertEquals("最后のキスは", yrcLines[0].text)
        assertEquals(listOf("最后", "の", "キ", "ス", "は"), yrcLines[0].words.map { it.text })
        assertEquals(listOf(LyricRubySpan(0, 2, "さいご")), yrcLines[0].words[0].rubySpans)
        assertEquals(18_000L, yrcLines[0].words[0].startTimeMs)
        assertEquals(18_900L, yrcLines[0].words[0].endTimeMs)
        assertEquals("最后の", yrcLines[1].text)
        assertEquals(listOf("最后", "の"), yrcLines[1].words.map { it.text })
        assertFalse(yrcLines[1].words[0].isTrailingSpace)
        assertEquals(listOf(LyricRubySpan(0, 2, "さいご")), yrcLines[1].words[0].rubySpans)
    }
}
