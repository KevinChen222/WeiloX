package com.amplayer.navidrome.core.lyrics.provider

import com.amplayer.navidrome.core.model.LyricsSource
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.PluginLyricsResolver
import com.amplayer.navidrome.core.source.PluginRawLyrics
import com.amplayer.navidrome.core.source.PluginStructuredLyricLine
import com.amplayer.navidrome.core.source.PluginStructuredLyricWord
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginLyricsProviderTest {

    @Test
    fun `skips non-plugin servers and parses yrc with bilingual translation for plugin songs`() = runBlocking {
        val resolver = object : PluginLyricsResolver {
            override suspend fun fetchRawLyrics(song: Song): PluginRawLyrics = PluginRawLyrics(
                rawLrc = "[00:00.00]Hello world\n[00:04.00]Second line",
                translation = "[00:00.10]你好世界\n[00:04.05]第二行",
                rawYrc = """
                    {"t":0,"c":[{"tx":"Meta"}]}
                    [0,2500](0,1000,0)Hello (1000,1500,0)world
                    [4000,2000](4000,1000,0)Second (1000,1000,0)line
                """.trimIndent(),
                sourceLabel = "Synthetic",
            )
        }
        val provider = PluginLyricsProvider(resolver)

        val subsonicSong = Song(
            id = "s1",
            serverId = ServerId("srv-1"),
            title = "Subsonic Track",
            displayArtist = "Artist",
        )
        assertNull(provider.fetch(subsonicSong, LyricsFetchOptions()))

        val pluginSong = Song(
            id = "p1",
            serverId = ServerId.forPlugin("mf_synth"),
            title = "Plugin Track",
            displayArtist = "Artist",
        )
        val track = provider.fetch(pluginSong, LyricsFetchOptions())
        assertNotNull(track)
        assertEquals(LyricsSource.PLUGIN, track!!.source)
        assertTrue(track.isWordByWord)
        assertTrue(track.hasTranslation)

        val nonInterlude = track.lines.filterNot { it.isInterlude }
        assertEquals(2, nonInterlude.size)
        assertEquals("Hello world", nonInterlude[0].text)
        assertEquals("你好世界", nonInterlude[0].translation)
        assertEquals(2, nonInterlude[0].words.size)
        assertEquals("第二行", nonInterlude[1].translation)
    }

    @Test
    fun `falls back to lrc parsing via parser registry when yrc is absent`() = runBlocking {
        val resolver = object : PluginLyricsResolver {
            override suspend fun fetchRawLyrics(song: Song): PluginRawLyrics = PluginRawLyrics(
                rawLrc = "[00:01.00]Line A\n[00:05.00]Line B",
                translation = "[00:01.00]翻译 A\n[00:05.00]翻译 B",
            )
        }
        val provider = PluginLyricsProvider(resolver)
        val song = Song(
            id = "p2",
            serverId = ServerId.forPlugin("mf_synth"),
            title = "LRC Track",
            displayArtist = "Artist",
        )

        val track = provider.fetch(song, LyricsFetchOptions())
        assertNotNull(track)
        assertEquals(LyricsSource.PLUGIN, track!!.source)
        assertTrue(track.isSynced)
        assertEquals("翻译 A", track.lines.first { !it.isInterlude }.translation)
    }

    @Test
    fun `yrc parser preserves literal parentheses in ad-lib tokens and normalizes spacing`() = runBlocking {
        val resolver = object : PluginLyricsResolver {
            override suspend fun fetchRawLyrics(song: Song): PluginRawLyrics = PluginRawLyrics(
                rawYrc = """
                    {"t":0,"c":[{"tx":"Credit"}]}
                    [1000,3000](1000,500,0)Hey (1500,800,0)(Ooh) (2300,900,-1)yeah
                    [5000,2000](5000,600,0)(男)你(5600,600,0)好(6200,800,0)(合)
                    [8000,1500](8000,500,0)Stay(8500,50,0) (8550,600,0)here
                """.trimIndent(),
            )
        }
        val provider = PluginLyricsProvider(resolver)
        val song = Song(
            id = "p3",
            serverId = ServerId.forPlugin("mf_synth"),
            title = "Parentheses YRC Track",
            displayArtist = "Artist",
        )

        val track = provider.fetch(song, LyricsFetchOptions())
        assertNotNull(track)
        assertTrue(track!!.isWordByWord)

        val lines = track.lines.filterNot { it.isInterlude }
        assertEquals(3, lines.size)

        assertEquals("Hey (Ooh) yeah", lines[0].text)
        assertEquals(listOf("Hey", "(Ooh)", "yeah"), lines[0].words.map { it.text })
        assertTrue(lines[0].words[0].isTrailingSpace)
        assertTrue(lines[0].words[1].isTrailingSpace)
        assertEquals(false, lines[0].words[2].isTrailingSpace)

        assertEquals("(男)你好(合)", lines[1].text)
        assertEquals(listOf("(男)你", "好", "(合)"), lines[1].words.map { it.text })

        assertEquals("Stay here", lines[2].text)
        assertEquals(listOf("Stay", "here"), lines[2].words.map { it.text })
        assertTrue(lines[2].words[0].isTrailingSpace)
    }

    @Test
    fun `parses structured word-timed json lines with inline translations blank text synthesis and interludes`() = runBlocking {
        val resolver = object : PluginLyricsResolver {
            override suspend fun fetchRawLyrics(song: Song): PluginRawLyrics = PluginRawLyrics(
                lines = listOf(
                    // Blank text should be synthesized cleanly from words preserving trailing space.
                    PluginStructuredLyricLine(
                        startMs = 1_000L,
                        endMs = 3_000L,
                        text = "",
                        translation = "你好世界",
                        words = listOf(
                            PluginStructuredLyricWord(1_000L, 1_800L, "Hello "),
                            PluginStructuredLyricWord(1_800L, 3_000L, "world"),
                        ),
                    ),
                    // Large gap (> 12s) triggers LyricsInterludeInjector; CJK words join without extra space.
                    PluginStructuredLyricLine(
                        startMs = 20_000L,
                        endMs = 22_000L,
                        text = "   ",
                        translation = "Second line",
                        words = listOf(
                            PluginStructuredLyricWord(20_000L, 21_000L, "你"),
                            PluginStructuredLyricWord(21_000L, 22_000L, "好"),
                        ),
                    ),
                ),
                rawYrc = "[0,1000](0,1000,0)FallbackYrc",
                rawLrc = "[00:00.00]FallbackLrc",
            )
        }
        val provider = PluginLyricsProvider(resolver)
        val song = Song(
            id = "p4",
            serverId = ServerId.forPlugin("mf_synth"),
            title = "Structured Word-Timed Track",
            displayArtist = "Artist",
        )

        val track = provider.fetch(song, LyricsFetchOptions())
        assertNotNull(track)
        assertEquals(LyricsSource.PLUGIN, track!!.source)
        assertTrue(track.isSynced)
        assertTrue(track.isWordByWord)
        assertTrue(track.hasTranslation)
        assertTrue("Expected interlude injected across 17s gap", track.lines.any { it.isInterlude })

        val sungLines = track.lines.filterNot { it.isInterlude }
        assertEquals(2, sungLines.size)

        assertEquals("Hello world", sungLines[0].text)
        assertEquals("你好世界", sungLines[0].translation)
        assertEquals(1_000L, sungLines[0].startTimeMs)
        assertEquals(3_000L, sungLines[0].endTimeMs)
        assertEquals(listOf("Hello", "world"), sungLines[0].words.map { it.text })
        assertTrue(sungLines[0].words[0].isTrailingSpace)
        assertEquals(false, sungLines[0].words[1].isTrailingSpace)

        assertEquals("你好", sungLines[1].text)
        assertEquals("Second line", sungLines[1].translation)
        assertEquals(listOf("你", "好"), sungLines[1].words.map { it.text })
        assertEquals(false, sungLines[1].words[0].isTrailingSpace)
    }

    @Test
    fun `structured lines without inline translations merge external lrc translations and fall back cleanly`() = runBlocking {
        // 1. Structured word-timed lines without per-line translations merge raw.translation by timestamp.
        val mergedResolver = object : PluginLyricsResolver {
            override suspend fun fetchRawLyrics(song: Song): PluginRawLyrics = PluginRawLyrics(
                lines = listOf(
                    PluginStructuredLyricLine(
                        startMs = 2_000L,
                        endMs = 4_000L,
                        text = "Morning light",
                        words = listOf(
                            PluginStructuredLyricWord(2_000L, 3_000L, "Morning"),
                            PluginStructuredLyricWord(3_000L, 4_000L, " light"),
                        ),
                    ),
                ),
                translation = "[00:02.15]晨光",
            )
        }
        val song = Song(
            id = "p5",
            serverId = ServerId.forPlugin("mf_synth"),
            title = "Structured + External Translation",
            displayArtist = "Artist",
        )
        val mergedTrack = PluginLyricsProvider(mergedResolver).fetch(song, LyricsFetchOptions())
        assertNotNull(mergedTrack)
        val first = mergedTrack!!.lines.first { !it.isInterlude }
        assertEquals("Morning light", first.text)
        assertEquals("晨光", first.translation)
        assertTrue(first.words[0].isTrailingSpace)

        // 2. Line-only structured lines yield to word-timed YRC when both are supplied.
        val preferYrcResolver = object : PluginLyricsResolver {
            override suspend fun fetchRawLyrics(song: Song): PluginRawLyrics = PluginRawLyrics(
                lines = listOf(
                    PluginStructuredLyricLine(startMs = 1_000L, endMs = 2_000L, text = "Line only"),
                ),
                rawYrc = "[1000,1000](1000,500,0)Word (1500,500,0)timed",
            )
        }
        val yrcTrack = PluginLyricsProvider(preferYrcResolver).fetch(song, LyricsFetchOptions())
        assertNotNull(yrcTrack)
        assertTrue(yrcTrack!!.isWordByWord)
        assertEquals("Word timed", yrcTrack.lines.first { !it.isInterlude }.text)

        // 3. Blank/empty structured lines fall back cleanly to LRC.
        val fallbackLrcResolver = object : PluginLyricsResolver {
            override suspend fun fetchRawLyrics(song: Song): PluginRawLyrics = PluginRawLyrics(
                lines = listOf(
                    PluginStructuredLyricLine(startMs = 1_000L, endMs = 2_000L, text = "   "),
                ),
                rawLrc = "[00:03.00]Plain LRC fallback",
            )
        }
        val lrcTrack = PluginLyricsProvider(fallbackLrcResolver).fetch(song, LyricsFetchOptions())
        assertNotNull(lrcTrack)
        assertEquals("Plain LRC fallback", lrcTrack!!.lines.first { !it.isInterlude }.text)
    }
}
