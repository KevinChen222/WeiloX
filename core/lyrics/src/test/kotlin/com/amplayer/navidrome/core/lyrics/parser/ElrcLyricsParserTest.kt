package com.amplayer.navidrome.core.lyrics.parser

import com.amplayer.navidrome.core.model.LyricsSource
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.VoiceAgent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ElrcLyricsParserTest {

    private val parser = ElrcLyricsParser()
    private val registry = LyricsParserRegistry()
    private val context = LyricsParseContext(
        songId = "song-elrc-1",
        serverId = ServerId("srv-1"),
        source = LyricsSource.LRCLIB,
        injectInterludes = false,
    )

    @Test
    fun parsesEnhancedWordSyncedElrcAndOffsetTag() {
        val elrc = """
            [ti:Starlight]
            [ar:Muse]
            [offset:250]
            [00:08.00]<00:08.00>Far <00:08.60>away <00:09.80>
            [00:10.50]v2:<00:10.50>This <00:11.00>ship <00:11.80>has <00:12.40>taken <00:13.20>me
        """.trimIndent()

        assertTrue(parser.canParse(elrc))
        val track = parser.parse(elrc, context)
        assertNotNull(track)
        track!!

        assertEquals("Starlight", track.displayTitle)
        assertEquals("Muse", track.displayArtist)
        assertEquals(250L, track.offsetMs)
        assertTrue(track.isSynced)
        assertTrue(track.isWordByWord)
        assertTrue(track.hasDuet)
        assertEquals(2, track.lines.size)

        val first = track.lines[0]
        assertEquals("Far away", first.text)
        assertEquals(2, first.words.size)
        assertEquals(8_000L, first.words[0].startTimeMs)
        assertEquals(8_600L, first.words[0].endTimeMs)
        assertEquals(9_800L, first.words[1].endTimeMs)

        val second = track.lines[1]
        assertEquals(VoiceAgent.SECONDARY, second.voiceAgent)
        assertEquals("This ship has taken me", second.text)
        assertEquals(5, second.words.size)
    }

    @Test
    fun expandsMultiTimestampLrcAndMergesSameTimestampTranslations() {
        val lrc = """
            [00:12.00][00:42.00]Hold you in my arms
            [00:12.00]把你拥入怀中
            [00:42.00]把你拥入怀中
            [00:20.00]Second verse line
        """.trimIndent()

        val track = parser.parse(lrc, context)
        assertNotNull(track)
        track!!

        assertEquals(3, track.lines.size)
        assertEquals(12_000L, track.lines[0].startTimeMs)
        assertEquals("Hold you in my arms", track.lines[0].text)
        assertEquals("把你拥入怀中", track.lines[0].translation)

        assertEquals(20_000L, track.lines[1].startTimeMs)
        assertEquals("Second verse line", track.lines[1].text)

        assertEquals(42_000L, track.lines[2].startTimeMs)
        assertEquals("Hold you in my arms", track.lines[2].text)
        assertEquals("把你拥入怀中", track.lines[2].translation)
    }

    @Test
    fun registryFallsBackToPlainLyricsForUntimedText() {
        val plain = "Line one without timestamps\n\nLine two without timestamps"
        val track = registry.parse(plain, context)
        assertNotNull(track)
        track!!

        assertFalse(track.isSynced)
        assertEquals(2, track.lines.size)
        assertEquals("Line one without timestamps", track.lines[0].text)
        assertEquals("Line two without timestamps", track.lines[1].text)
    }
}
