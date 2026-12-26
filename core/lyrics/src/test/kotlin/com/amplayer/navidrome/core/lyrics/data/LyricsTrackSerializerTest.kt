package com.amplayer.navidrome.core.lyrics.data

import com.amplayer.navidrome.core.model.LyricRubySpan
import com.amplayer.navidrome.core.model.LyricsSource
import com.amplayer.navidrome.core.model.ServerId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsTrackSerializerTest {

    private val serverId = ServerId("srv-cache-1")

    @Test
    fun `decode extracts furigana from legacy cached JSON without rubySpans and stays idempotent`() {
        val legacyPayload = """
            {
              "source": "LRCLIB",
              "isSynced": true,
              "lines": [
                {"s": 1000, "e": 4000, "t": "最后 （さいご） のキスは"},
                {"s": 4000, "e": 7000, "t": "誰（だれ）かを愛（あい）す (Yeah)"},
                {
                  "s": 7000,
                  "e": 10000,
                  "t": "最後 (さいご) のキスは",
                  "w": [
                    {"t": "最後", "s": 7000, "e": 7800, "sp": true},
                    {"t": "(さいご)", "s": 7800, "e": 8100, "sp": true},
                    {"t": "のキスは", "s": 8100, "e": 10000, "sp": false}
                  ]
                }
              ]
            }
        """.trimIndent()

        val decoded = LyricsTrackSerializer.decode(
            payload = legacyPayload,
            songId = "song-first-love",
            serverId = serverId,
        )
        assertNotNull(decoded)
        val track = decoded!!
        assertEquals(LyricsSource.LRCLIB, track.source)
        assertEquals(3, track.lines.size)

        assertEquals("最后のキスは", track.lines[0].text)
        assertEquals(listOf(LyricRubySpan(0, 2, "さいご")), track.lines[0].rubySpans)

        assertEquals("誰かを愛す (Yeah)", track.lines[1].text)
        assertEquals(
            listOf(LyricRubySpan(0, 1, "だれ"), LyricRubySpan(3, 4, "あい")),
            track.lines[1].rubySpans,
        )

        assertEquals("最後のキスは", track.lines[2].text)
        assertEquals(2, track.lines[2].words.size)
        assertEquals("最後", track.lines[2].words[0].text)
        assertEquals(listOf(LyricRubySpan(0, 2, "さいご")), track.lines[2].words[0].rubySpans)
        assertEquals("のキスは", track.lines[2].words[1].text)
        assertTrue(track.lines[2].words[1].rubySpans.isEmpty())

        val reEncoded = LyricsTrackSerializer.encode(track)
        val roundTripped = LyricsTrackSerializer.decode(
            payload = reEncoded,
            songId = "song-first-love",
            serverId = serverId,
        )
        assertEquals(track, roundTripped)
    }
}
