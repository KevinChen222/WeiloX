package com.amplayer.navidrome.core.lyrics.provider

import com.amplayer.navidrome.core.model.LyricsSource
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.PluginLyricsResolver
import com.amplayer.navidrome.core.source.PluginRawLyrics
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
}
