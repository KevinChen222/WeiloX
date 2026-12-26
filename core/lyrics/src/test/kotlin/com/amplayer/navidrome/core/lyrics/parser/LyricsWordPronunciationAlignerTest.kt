package com.amplayer.navidrome.core.lyrics.parser

import com.amplayer.navidrome.core.lyrics.data.LyricsTrackSerializer
import com.amplayer.navidrome.core.lyrics.provider.LyricsFetchOptions
import com.amplayer.navidrome.core.lyrics.provider.PluginLyricsProvider
import com.amplayer.navidrome.core.model.LyricLine
import com.amplayer.navidrome.core.model.LyricRubySpan
import com.amplayer.navidrome.core.model.LyricWord
import com.amplayer.navidrome.core.model.LyricsSource
import com.amplayer.navidrome.core.model.LyricsTrack
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.PluginLyricsResolver
import com.amplayer.navidrome.core.source.PluginRawLyrics
import com.amplayer.navidrome.core.source.PluginStructuredLyricLine
import com.amplayer.navidrome.core.source.PluginStructuredLyricTrack
import com.amplayer.navidrome.core.source.PluginStructuredLyricWord
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsWordPronunciationAlignerTest {

    private val serverId = ServerId.forPlugin("mf_synth")
    private val song = Song(id = "s-pron-1", serverId = serverId, title = "Song", displayArtist = "Artist")
    private val context = LyricsParseContext(
        songId = song.id,
        serverId = serverId,
        source = LyricsSource.AMLL_TTML_DB,
        injectInterludes = false,
    )

    @Test
    fun `ttml preserves child timed x-roman spans for cantonese jyutping tones and multi-syllable japanese romaji`() {
        val ttml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <tt xmlns="http://www.w3.org/ns/ttml"
                xmlns:ttm="http://www.w3.org/ns/ttml#metadata"
                xml:lang="yue">
              <body><div>
                <p begin="00:01.000" end="00:03.000">
                  <span begin="00:01.000" end="00:01.600">你</span><span begin="00:01.600" end="00:02.300">好</span><span begin="00:02.300" end="00:03.000">嗎</span>
                  <span ttm:role="x-roman">
                    <span begin="00:01.000" end="00:01.600">nei5 </span><span begin="00:01.600" end="00:02.300">hou2 </span><span begin="00:02.300" end="00:03.000">maa3</span>
                  </span>
                </p>
                <p begin="00:04.000" end="00:06.000">
                  <span begin="00:04.000" end="00:05.000">誰</span><span begin="00:05.000" end="00:06.000">か</span>
                  <span ttm:role="x-roman">
                    <span begin="00:04.000" end="00:04.500">da</span><span begin="00:04.500" end="00:05.000">re</span><span begin="00:05.000" end="00:06.000">ka</span>
                  </span>
                </p>
                <p begin="00:07.000" end="00:09.000">
                  <span begin="00:07.000" end="00:08.000">星</span><span begin="00:08.000" end="00:09.000">空</span>
                  <span ttm:role="x-roman">hoshizora</span>
                </p>
              </div></body>
            </tt>
        """.trimIndent()

        val track = TtmlLyricsParser().parse(ttml, context)
        assertNotNull(track)
        track!!
        assertTrue(track.hasRomanization)
        assertEquals(3, track.lines.size)

        val yueLine = track.lines[0]
        assertTrue(yueLine.hasWordRomanization)
        assertEquals("nei5 hou2 maa3", yueLine.romanization)
        assertEquals(listOf("nei5", "hou2", "maa3"), yueLine.words.map { it.romanization })

        val jaLine = track.lines[1]
        assertTrue(jaLine.hasWordRomanization)
        assertEquals(listOf("dare", "ka"), jaLine.words.map { it.romanization })

        // Line 3 has untimed whole-line x-roman only -> must fall back safely without force-splitting!
        val fallbackLine = track.lines[2]
        assertFalse(fallbackLine.hasWordRomanization)
        assertEquals("hoshizora", fallbackLine.romanization)
        assertTrue(fallbackLine.words.all { it.romanization == null })
    }

    @Test
    fun `ttml aligns timed metadata transliteration spans`() {
        val ttml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <tt xmlns="http://www.w3.org/ns/ttml"
                xmlns:itunes="http://music.apple.com/lyric-ttml-internal"
                xml:lang="ja">
              <head><metadata>
                <iTunesMetadata xmlns="http://music.apple.com/lyric-ttml-internal">
                  <transliterations>
                    <transliteration xml:lang="ja-Latn">
                      <text for="L1"><span begin="00:01.000" end="00:01.600">ko</span><span begin="00:01.600" end="00:02.000">i</span> <span begin="00:02.000" end="00:02.600">no</span></text>
                    </transliteration>
                  </transliterations>
                </iTunesMetadata>
              </metadata></head>
              <body><div>
                <p begin="00:01.000" end="00:02.600" itunes:key="L1">
                  <span begin="00:01.000" end="00:02.000">恋</span><span begin="00:02.000" end="00:02.600">の</span>
                </p>
              </div></body>
            </tt>
        """.trimIndent()

        val track = TtmlLyricsParser().parse(ttml, context)!!
        val line = track.lines.single()
        assertTrue(line.hasWordRomanization)
        assertEquals(listOf("koi", "no"), line.words.map { it.romanization })
    }

    @Test
    fun `normalizer aligns timed secondary romanization structuredTracks and yrc romanization while keeping line-only fallback`() = runBlocking {
        val resolver = object : PluginLyricsResolver {
            override suspend fun fetchRawLyrics(song: Song): PluginRawLyrics = PluginRawLyrics(
                structuredTracks = listOf(
                    PluginStructuredLyricTrack(
                        lang = "yue",
                        kind = "lyrics",
                        synced = true,
                        lines = listOf(
                            PluginStructuredLyricLine(
                                startMs = 1_000L,
                                endMs = 2_400L,
                                text = "你好",
                                words = listOf(
                                    PluginStructuredLyricWord(1_000L, 1_700L, "你"),
                                    PluginStructuredLyricWord(1_700L, 2_400L, "好"),
                                ),
                            ),
                            PluginStructuredLyricLine(
                                startMs = 3_000L,
                                endMs = 4_500L,
                                text = "世界",
                                words = listOf(
                                    PluginStructuredLyricWord(3_000L, 3_700L, "世"),
                                    PluginStructuredLyricWord(3_700L, 4_500L, "界"),
                                ),
                            ),
                        ),
                    ),
                    PluginStructuredLyricTrack(
                        lang = "yue-Latn",
                        kind = "romanization",
                        synced = true,
                        lines = listOf(
                            PluginStructuredLyricLine(
                                startMs = 1_000L,
                                endMs = 2_400L,
                                text = "nei5 hou2",
                                words = listOf(
                                    PluginStructuredLyricWord(1_000L, 1_700L, "nei5 "),
                                    PluginStructuredLyricWord(1_700L, 2_400L, "hou2"),
                                ),
                            ),
                            // Second line intentionally has NO word timestamps -> must stay whole-line fallback!
                            PluginStructuredLyricLine(
                                startMs = 3_000L,
                                endMs = 4_500L,
                                text = "sai3 gaai3",
                            ),
                        ),
                    ),
                ),
            )
        }

        val track = PluginLyricsProvider(resolver).fetch(song, LyricsFetchOptions())!!
        val lines = track.lines.filterNot { it.isInterlude }
        assertEquals(2, lines.size)

        assertTrue(lines[0].hasWordRomanization)
        assertEquals(listOf("nei5", "hou2"), lines[0].words.map { it.romanization })
        assertEquals("nei5 hou2", lines[0].romanization)

        assertFalse(lines[1].hasWordRomanization)
        assertEquals("sai3 gaai3", lines[1].romanization)
        assertTrue(lines[1].words.all { it.romanization == null })

        // Verify YRC raw romanization layer also aligns per-word cleanly.
        val yrcResolver = object : PluginLyricsResolver {
            override suspend fun fetchRawLyrics(song: Song): PluginRawLyrics = PluginRawLyrics(
                rawYrc = "[1000,1400](1000,700,0)你(1700,700,0)好",
                romanization = "[1000,1400](1000,700,0)nei5 (1700,700,0)hou2",
            )
        }
        val yrcTrack = PluginLyricsProvider(yrcResolver).fetch(song, LyricsFetchOptions())!!
        val yrcLine = yrcTrack.lines.first { !it.isInterlude }
        assertTrue(yrcLine.hasWordRomanization)
        assertEquals(listOf("nei5", "hou2"), yrcLine.words.map { it.romanization })
    }

    @Test
    fun `rejects misaligned or single-span romanization on multi-word lines safely`() {
        val primary = listOf(
            LyricWord("你", 1_000L, 1_500L),
            LyricWord("好", 1_500L, 2_000L),
            LyricWord("嗎", 2_000L, 2_500L),
        )
        // Single span covering the whole line must NOT be force-split or dumped onto one word.
        assertNull(
            LyricsWordPronunciationAligner.alignToWords(
                primary,
                listOf(TimedPronunciationSpan("nei5 hou2 maa3", 1_000L, 2_500L)),
            ),
        )
        // Completely non-overlapping timestamps must fall back safely.
        assertNull(
            LyricsWordPronunciationAligner.alignToWords(
                primary,
                listOf(
                    TimedPronunciationSpan("nei5", 8_000L, 8_500L),
                    TimedPronunciationSpan("hou2", 8_500L, 9_000L),
                ),
            ),
        )
    }

    @Test
    fun `serializer round-trips per-word romanization and ruby spans while decoding legacy cache payloads`() {
        val original = LyricsTrack(
            songId = song.id,
            serverId = serverId,
            source = LyricsSource.PLUGIN,
            language = "ja",
            isSynced = true,
            lines = persistentListOf(
                LyricLine(
                    startTimeMs = 1_000L,
                    endTimeMs = 2_600L,
                    text = "落ちても",
                    words = persistentListOf(
                        LyricWord(
                            text = "落ちても",
                            startTimeMs = 1_000L,
                            endTimeMs = 2_600L,
                            romanization = "ochitemo",
                            rubySpans = persistentListOf(LyricRubySpan(0, 1, "お")),
                        ),
                    ),
                    romanization = "ochitemo",
                ),
                LyricLine(
                    startTimeMs = 3_000L,
                    endTimeMs = 4_000L,
                    text = "誰か",
                    rubySpans = persistentListOf(LyricRubySpan(0, 1, "だれ")),
                ),
            ),
        )

        val encoded = LyricsTrackSerializer.encode(original)
        val decoded = LyricsTrackSerializer.decode(encoded, song.id, serverId)
        assertNotNull(decoded)
        assertEquals(original.lines, decoded!!.lines)
        assertTrue(decoded.hasRomanization)
        assertEquals("ochitemo", decoded.lines[0].words[0].romanization)
        assertEquals(listOf(LyricRubySpan(0, 1, "お")), decoded.lines[0].words[0].rubySpans)
        assertEquals(listOf(LyricRubySpan(0, 1, "だれ")), decoded.lines[1].rubySpans)

        // Legacy Room JSON payload lacking rm/rb fields on words and lines must decode cleanly.
        val legacyJson = """{"source":"PLUGIN","isSynced":true,"lines":[{"s":1000,"e":2000,"t":"Hello","w":[{"t":"Hello","s":1000,"e":2000}]}]}"""
        val legacy = LyricsTrackSerializer.decode(legacyJson, song.id, serverId)
        assertNotNull(legacy)
        assertEquals("Hello", legacy!!.lines.single().words.single().text)
        assertNull(legacy.lines.single().words.single().romanization)
        assertTrue(legacy.lines.single().words.single().rubySpans.isEmpty())
    }
}
