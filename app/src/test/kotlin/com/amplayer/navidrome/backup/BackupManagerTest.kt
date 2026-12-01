package com.amplayer.navidrome.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupManagerTest {

    @Test
    fun roundTripPreservesNonSensitiveSettingsAndServerProfiles() {
        val original = AmPlayerBackupPayload(
            exportedAtEpochMs = 1_735_000_000_000L,
            themeModeName = "OLED_BLACK",
            glassTierName = "ULTRA_LIQUID_GLASS",
            wifiProfileKey = "raw:0",
            cellularProfileKey = "opus:160",
            replayGainModeName = "ALBUM",
            replayGainPreAmpDb = -1.5,
            crossfadeDurationSec = 6,
            lyricsShowTranslation = true,
            lyricsShowRomanization = true,
            lyricsEnableLrcLib = true,
            lyricsEnableAmllTtmlDb = false,
            servers = listOf(
                BackupServerProfile(
                    name = "Home NAS",
                    primaryUrl = "https://nas.local:4533",
                    username = "listener",
                    authModeName = "SUBSONIC_TOKEN_SALT",
                ),
            ),
        )

        val encoded = BackupManager.encode(original)
        val decoded = BackupManager.decode(encoded).getOrThrow()
        assertEquals(original, decoded)
        assertTrue(!encoded.contains("password", ignoreCase = true))
        assertTrue(!encoded.contains("secret", ignoreCase = true))
    }

    @Test
    fun futureUnsupportedSchemaVersionFailsGracefully() {
        val invalid = """{"schemaVersion":99,"themeModeName":"LIGHT"}"""
        assertTrue(BackupManager.decode(invalid).isFailure)
    }

    @Test
    fun legacyBackupWithRemovedCoverBlurKeysDecodesCleanly() {
        val legacyJson = """
            {
              "schemaVersion": 1,
              "exportedAtEpochMs": 1735000000000,
              "themeModeName": "LIGHT",
              "glassTierName": "ULTRA_LIQUID_GLASS",
              "backdropStyleName": "COVER_BLUR",
              "albumBackdropBlurEnabled": true,
              "albumBackdropBlurRadiusDp": 36.0
            }
        """.trimIndent()
        val decoded = BackupManager.decode(legacyJson).getOrThrow()
        assertEquals("LIGHT", decoded.themeModeName)
        assertEquals("ULTRA_LIQUID_GLASS", decoded.glassTierName)
    }
}
