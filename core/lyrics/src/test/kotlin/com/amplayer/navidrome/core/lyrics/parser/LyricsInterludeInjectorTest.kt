package com.amplayer.navidrome.core.lyrics.parser

import com.amplayer.navidrome.core.model.LyricLine
import com.amplayer.navidrome.core.model.VoiceAgent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsInterludeInjectorTest {

    @Test
    fun injectsIntroAndInterLineInterludesAtConfiguredThresholds() {
        val input = listOf(
            LyricLine(startTimeMs = 6_000L, endTimeMs = 10_000L, text = "First line", voiceAgent = VoiceAgent.PRIMARY),
            LyricLine(startTimeMs = 15_500L, endTimeMs = 18_000L, text = "Gap < 6s", voiceAgent = VoiceAgent.PRIMARY),
            LyricLine(startTimeMs = 25_000L, endTimeMs = 29_000L, text = "Gap >= 6s", voiceAgent = VoiceAgent.SECONDARY),
        )

        val result = LyricsInterludeInjector.inject(input)
        assertEquals(5, result.size)

        // Leading intro interlude [0, 6000]
        assertTrue(result[0].isInterlude)
        assertEquals(0L, result[0].startTimeMs)
        assertEquals(6_000L, result[0].endTimeMs)
        assertEquals(VoiceAgent.PRIMARY, result[0].voiceAgent)

        assertEquals("First line", result[1].text)
        assertEquals("Gap < 6s", result[2].text)

        // Mid-song interlude [18000, 25000] aligned with next vocalist (SECONDARY)
        assertTrue(result[3].isInterlude)
        assertEquals(18_000L, result[3].startTimeMs)
        assertEquals(25_000L, result[3].endTimeMs)
        assertEquals(VoiceAgent.SECONDARY, result[3].voiceAgent)

        assertEquals("Gap >= 6s", result[4].text)
    }

    @Test
    fun skipsIntroInterludeWhenFirstLineStartsBefore5000ms() {
        val input = listOf(
            LyricLine(startTimeMs = 4_999L, endTimeMs = 8_000L, text = "Quick start"),
            LyricLine(startTimeMs = 11_000L, endTimeMs = 14_000L, text = "Next line"),
        )

        val result = LyricsInterludeInjector.inject(input)
        assertEquals(2, result.size)
        assertFalse(result[0].isInterlude)
        assertFalse(result[1].isInterlude)
    }

    @Test
    fun handlesEmptyListAndAvoidsDuplicateConsecutiveInterludes() {
        assertTrue(LyricsInterludeInjector.inject(emptyList()).isEmpty())

        val preExisting = listOf(
            LyricLine(startTimeMs = 0L, endTimeMs = 6_000L, text = ""),
            LyricLine(startTimeMs = 1_000L, endTimeMs = 6_000L, text = ""),
            LyricLine(startTimeMs = 6_000L, endTimeMs = 9_000L, text = "Verse"),
        )
        val result = LyricsInterludeInjector.inject(preExisting)
        assertEquals(2, result.size)
        assertTrue(result[0].isInterlude)
        assertEquals("Verse", result[1].text)
    }
}
