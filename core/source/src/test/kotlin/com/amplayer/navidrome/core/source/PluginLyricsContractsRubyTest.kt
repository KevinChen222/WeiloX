package com.amplayer.navidrome.core.source

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PluginLyricsContractsRubyTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `PluginStructuredLyricWord preserves optional romanization and ruby fields and stays backward compatible`() {
        val word = PluginStructuredLyricWord(
            startMs = 1_000L,
            endMs = 1_500L,
            text = "你",
            romanization = "nei5",
            ruby = null,
        )
        val encoded = json.encodeToString(PluginStructuredLyricWord.serializer(), word)
        val decoded = json.decodeFromString(PluginStructuredLyricWord.serializer(), encoded)
        assertEquals(word, decoded)
        assertEquals("nei5", decoded.romanization)
        assertNull(decoded.ruby)

        val legacyJson = """{"startMs":2000,"endMs":2600,"text":"誰"}"""
        val legacy = json.decodeFromString(PluginStructuredLyricWord.serializer(), legacyJson)
        assertEquals(2_000L, legacy.startMs)
        assertEquals(2_600L, legacy.endMs)
        assertEquals("誰", legacy.text)
        assertNull(legacy.romanization)
        assertNull(legacy.ruby)
    }
}
