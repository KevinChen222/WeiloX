package com.amplayer.navidrome.local

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalScannerConfigTest {
    @Test
    fun `empty JSON restores all defaults`() {
        val config = Json.decodeFromString(LocalScannerConfig.serializer(), "{}")
        assertEquals(LocalScannerConfig(), config)
        assertEquals(
            listOf("/", "，", ",", "feat.", "&", "with", "×", ";"),
            config.artistSeparators,
        )
        assertEquals(
            listOf("/", "，", ",", "feat.", "&", "with", ";"),
            config.composerSeparators,
        )
        assertEquals(listOf("/", ","), config.genreSeparators)
        assertEquals(
            listOf(
                "AC/DC",
                "SOIL&\"PIMP\"SESSIONS",
                "Prince & The Revolution",
                "Tyler, The Creator",
                "Black Country, New Road",
            ),
            config.unsplitArtists,
        )
        assertEquals("AUTO", config.tagEncoding)
        assertTrue(config.m3uAlwaysUtf8)
        assertTrue(config.parseCue)
    }

    @Test
    fun `explicit empty lists and disabled switches survive serialization`() {
        val config = LocalScannerConfig(
            artistSeparators = emptyList(),
            composerSeparators = listOf(";"),
            genreSeparators = emptyList(),
            unsplitArtists = emptyList(),
            tagEncoding = "GB18030",
            m3uAlwaysUtf8 = false,
            parseCue = false,
        )
        val encoded = Json.encodeToString(LocalScannerConfig.serializer(), config)
        assertEquals(config, Json.decodeFromString(LocalScannerConfig.serializer(), encoded))
    }
}
