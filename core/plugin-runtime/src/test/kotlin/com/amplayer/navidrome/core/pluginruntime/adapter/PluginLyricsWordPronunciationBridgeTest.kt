package com.amplayer.navidrome.core.pluginruntime.adapter

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PluginLyricsWordPronunciationBridgeTest {

    @Test
    fun `parses optional per-word romanization jyutping and ruby furigana aliases in structured lyrics`() {
        val payload = Json.parseToJsonElement(
            """
            [
              {
                "startMs": 1000,
                "endMs": 2600,
                "words": [
                  { "startMs": 1000, "endMs": 1500, "text": "你", "jyutping": "nei5" },
                  { "startMs": 1500, "endMs": 2000, "text": "好", "romanization": "hou2" },
                  { "startMs": 2000, "endMs": 2600, "text": "誰", "romaji": "dare", "furigana": "だれ" }
                ]
              },
              {
                "startMs": 3000,
                "endMs": 4000,
                "words": [
                  { "startMs": 3000, "endMs": 4000, "text": "恋", "pronunciation": "koi", "ruby": "こい" }
                ]
              }
            ]
            """.trimIndent(),
        )

        val lines = PluginMediaParitySupport.parseStructuredLyricLines(payload)
        assertEquals(2, lines.size)

        val w0 = lines[0].words[0]
        assertEquals("你", w0.text)
        assertEquals("nei5", w0.romanization)
        assertNull(w0.ruby)

        val w1 = lines[0].words[1]
        assertEquals("好", w1.text)
        assertEquals("hou2", w1.romanization)

        val w2 = lines[0].words[2]
        assertEquals("誰", w2.text)
        assertEquals("dare", w2.romanization)
        assertEquals("だれ", w2.ruby)

        val w3 = lines[1].words[0]
        assertEquals("恋", w3.text)
        assertEquals("koi", w3.romanization)
        assertEquals("こい", w3.ruby)
    }
}
