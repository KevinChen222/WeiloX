package com.amplayer.navidrome.core.lyrics

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.PluginRawLyrics
import com.amplayer.navidrome.core.source.PluginStructuredLyricLine
import com.amplayer.navidrome.core.source.PluginStructuredLyricTrack
import com.amplayer.navidrome.core.source.PluginStructuredLyricWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginLyricsParseInspectorTest {

    private val testSong = Song(
        id = "song-lyrics-1",
        serverId = ServerId("plugin:demo_music"),
        title = "Demo Track",
        displayArtist = "Demo Artist",
    )

    @Test
    fun `parses standard LRC with bilingual translation through real host pipeline`() {
        val raw = PluginRawLyrics(
            rawLrc = """
                [00:01.00]Hello world
                [00:04.50]Second lyric line
            """.trimIndent(),
            translation = """
                [00:01.00]Translated first line
                [00:04.50]Translated second line
            """.trimIndent(),
        )

        val result = PluginLyricsParseInspector.parseRawLyrics(testSong, raw)

        assertTrue(result.ok)
        assertFalse(result.isEmptyResult)
        assertEquals("lrc", result.parserFormat)
        assertTrue(result.isSynced)
        assertFalse(result.isWordByWord)
        assertEquals(2, result.contentLineCount)
        assertEquals(0, result.wordTimedLineCount)
        assertTrue(result.hasTranslation)
        assertEquals(2, result.translatedLineCount)
        assertTrue(result.timestampAnomalies.isEmpty())
        assertNotNull(result.parsedTrack)
    }

    @Test
    fun `parses YRC word-by-word lyrics and reports word-timed line counts`() {
        val raw = PluginRawLyrics(
            rawYrc = """
                [1000,2000](1000,800,0)Hel(1800,1200,0)lo
                [3500,2000](3500,1000,0)World(4500,1000,0)!
            """.trimIndent(),
        )

        val result = PluginLyricsParseInspector.parseRawLyrics(testSong, raw)

        assertTrue(result.ok)
        assertEquals(PluginLyricsParseInspector.FORMAT_YRC, result.parserFormat)
        assertTrue(result.isSynced)
        assertTrue(result.isWordByWord)
        assertEquals(2, result.contentLineCount)
        assertEquals(2, result.wordTimedLineCount)
        assertTrue(result.timestampAnomalies.isEmpty())
    }

    @Test
    fun `parses structured word-timed lines with translation and detects word timestamp regressions`() {
        val validStructured = PluginRawLyrics(
            lines = listOf(
                PluginStructuredLyricLine(
                    startMs = 1_000L,
                    endMs = 3_000L,
                    text = "Hi there",
                    translation = "Greeting",
                    words = listOf(
                        PluginStructuredLyricWord(startMs = 1_000L, endMs = 1_500L, text = "Hi "),
                        PluginStructuredLyricWord(startMs = 1_500L, endMs = 3_000L, text = "there"),
                    ),
                ),
            ),
        )
        val validResult = PluginLyricsParseInspector.parseRawLyrics(testSong, validStructured)
        assertTrue(validResult.ok)
        assertEquals(PluginLyricsParseInspector.FORMAT_STRUCTURED_WORD, validResult.parserFormat)
        assertEquals(1, validResult.contentLineCount)
        assertEquals(1, validResult.wordTimedLineCount)
        assertTrue(validResult.hasTranslation)

        val anomalousStructured = PluginRawLyrics(
            lines = listOf(
                PluginStructuredLyricLine(
                    startMs = 5_000L,
                    endMs = 8_000L,
                    text = "Out of order",
                    words = listOf(
                        PluginStructuredLyricWord(startMs = 6_000L, endMs = 6_500L, text = "Out "),
                        PluginStructuredLyricWord(startMs = 5_200L, endMs = 5_600L, text = "of"),
                    ),
                ),
            ),
        )
        val anomalyResult = PluginLyricsParseInspector.parseRawLyrics(testSong, anomalousStructured)
        assertFalse(anomalyResult.ok)
        assertTrue(anomalyResult.timestampAnomalies.isNotEmpty())
        assertNotNull(anomalyResult.errorMessage)
    }

    @Test
    fun `parses TTML with romaji and translation via real parser registry`() {
        val ttml = """
            <tt xmlns="http://www.w3.org/ns/ttml" xmlns:ttm="http://www.w3.org/ns/ttml#metadata">
              <body>
                <div>
                  <p begin="00:00:01.000" end="00:00:04.000">
                    <span begin="00:00:01.000" end="00:00:02.000">Sora</span>
                    <span begin="00:00:02.000" end="00:00:04.000">Sky</span>
                    <span ttm:role="x-roman">sora sky</span>
                    <span ttm:role="x-translation">blue sky</span>
                  </p>
                </div>
              </body>
            </tt>
        """.trimIndent()

        val result = PluginLyricsParseInspector.parseRawText(testSong, ttml)

        assertTrue(result.ok)
        assertEquals("ttml", result.parserFormat)
        assertTrue(result.isWordByWord)
        assertEquals(1, result.contentLineCount)
        assertTrue(result.hasTranslation)
        assertTrue(result.hasRomanization)
        assertEquals(1, result.romanizedLineCount)
    }

    @Test
    fun `reports empty payloads and auto-routes raw YRC text probes`() {
        val emptyResult = PluginLyricsParseInspector.parseRawLyrics(testSong, PluginRawLyrics())
        assertFalse(emptyResult.ok)
        assertTrue(emptyResult.isEmptyResult)
        assertEquals(PluginLyricsParseInspector.FORMAT_EMPTY, emptyResult.parserFormat)
        assertNull(emptyResult.parsedTrack)

        val yrcProbe = PluginLyricsParseInspector.parseRawText(
            song = testSong,
            rawText = "[2000,1500](2000,500,0)A(2500,1000,0)B",
        )
        assertTrue(yrcProbe.ok)
        assertEquals(PluginLyricsParseInspector.FORMAT_YRC, yrcProbe.parserFormat)
        assertEquals(1, yrcProbe.wordTimedLineCount)
    }

    @Test
    fun `classifies multi-track structuredTracks and summarizes romanization and track count`() {
        val raw = PluginRawLyrics(
            structuredTracks = listOf(
                PluginStructuredLyricTrack(
                    lang = "ja",
                    kind = "lyrics",
                    synced = true,
                    lines = listOf(
                        PluginStructuredLyricLine(
                            startMs = 1_000L,
                            endMs = 2_500L,
                            text = "光",
                            words = listOf(PluginStructuredLyricWord(1_000L, 2_500L, "光")),
                        ),
                    ),
                ),
                PluginStructuredLyricTrack(
                    lang = "ja-Latn",
                    kind = "romanization",
                    synced = true,
                    lines = listOf(PluginStructuredLyricLine(startMs = 1_000L, text = "hikari")),
                ),
            ),
        )
        val result = PluginLyricsParseInspector.parseRawLyrics(testSong, raw)
        assertTrue(result.ok)
        assertEquals(PluginLyricsParseInspector.FORMAT_STRUCTURED_WORD, result.parserFormat)
        assertEquals(2, result.rawSummary.structuredTrackCount)
        assertTrue(result.rawSummary.hasRomanization)
        assertTrue(result.hasRomanization)
        assertEquals(1, result.romanizedLineCount)
    }
}
