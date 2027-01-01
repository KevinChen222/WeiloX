package com.amplayer.navidrome.automation.ui

import com.amplayer.navidrome.automation.AppAutomationStateProvider
import com.amplayer.navidrome.core.automation.navigation.UiNavActions
import com.amplayer.navidrome.core.automation.navigation.UiNavErrorCodes
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.ui.player.PlayerAutomationContributor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerAndLyricsAutomationIssue68Test {

    @Test
    fun `state provider exposes lyrics toggles and capability flags in host snapshot details`() {
        val provider = AppAutomationStateProvider(
            activeServerIdProvider = { ServerId("local:local-1") },
            sessionEpochProvider = { 3L },
            playbackStateProvider = { PlaybackUiState(isPlaying = true) },
            currentRouteProvider = { "player.lyrics" },
            activeOverlayProvider = { "player" },
            lyricsTelemetryProvider = {
                AutomationLyricsTelemetry(
                    offsetMs = 200L,
                    blurEnabled = false,
                    immersive = true,
                    showTranslation = true,
                    showRomanization = false,
                    hasTranslation = true,
                    hasRomanization = true,
                    hasFurigana = true,
                )
            },
        )

        val host = provider.currentHostState()
        val details = requireNotNull(host.details)
        assertEquals(200L, details.lyricsOffsetMs)
        assertEquals(false, details.lyricsBlurEnabled)
        assertEquals(true, details.lyricsImmersive)
        assertEquals(true, details.lyricsShowTranslation)
        assertEquals(false, details.lyricsShowRomanization)
        assertEquals(true, details.lyricsHasTranslation)
        assertEquals(true, details.lyricsHasRomanization)
        assertEquals(true, details.lyricsHasFurigana)
    }

    @Test
    fun `player collapse handler matches dismiss on player and player collapse and fails cleanly when detached`() = runBlocking {
        assertTrue(PlayerAutomationCollapseHandler.shouldHandle("player", UiNavActions.DISMISS))
        assertTrue(PlayerAutomationCollapseHandler.shouldHandle("player.collapse", UiNavActions.DISMISS))
        assertFalse(PlayerAutomationCollapseHandler.shouldHandle("player", UiNavActions.CLICK))
        assertFalse(PlayerAutomationCollapseHandler.shouldHandle("player.lyrics.share", UiNavActions.DISMISS))

        val detached = PlayerAutomationCollapseHandler.handleDismiss(
            registry = UiAutomationRegistry(),
            targetId = "player",
            params = mapOf("mode" to "back"),
            uiDispatcher = Dispatchers.Unconfined,
        )
        assertFalse(detached.ok)
        assertEquals(UiNavErrorCodes.BRIDGE_UNAVAILABLE, detached.errorCode)
    }

    @Test
    fun `player contributor and bridge target sets include collapse toggles and share overlay targets`() {
        val contributor = PlayerAutomationContributor()
        val playerTarget = contributor.targets().first { it.id == "player" }
        val shareTarget = contributor.targets().first { it.id == "player.lyrics.share" }
        assertTrue(UiNavActions.DISMISS in playerTarget.supportedActions)
        assertTrue(UiNavActions.DISMISS in shareTarget.supportedActions)

        val expectedBridgeIds = listOf(
            "player.collapse",
            "player.lyrics.toggle_translation",
            "player.lyrics.toggle_romanization",
            "player.lyrics.share.sheet",
            "player.lyrics.share.close",
            "player.lyrics.share.selector",
            "player.lyrics.share.line",
            "player.lyrics.share.theme",
            "player.lyrics.share.toggle_translation",
            "player.lyrics.share.save_gallery",
            "player.lyrics.share.system_send",
            "player.lyrics.share.status",
            "player.subview.header.current",
            "player.subview.header.more",
        )
        for (id in expectedBridgeIds) {
            assertTrue("Expected '$id' in PLAYER_TARGET_IDS", id in AppUiAutomationHostBridge.PLAYER_TARGET_IDS)
        }
    }

    @Test
    fun `state provider exposes themeMode animated artwork preferences and effectiveReduceMotion in hostExtras`() {
        val provider = AppAutomationStateProvider(
            activeServerIdProvider = { ServerId("local:local-1") },
            sessionEpochProvider = { 5L },
            playbackStateProvider = { PlaybackUiState() },
            currentRouteProvider = { "home" },
            themeModeProvider = { "oled_black" },
            animatedArtworkPrefsProvider = {
                com.amplayer.navidrome.data.AnimatedArtworkPrefsSnapshot(
                    enabled = true,
                    wifiOnly = false,
                    externalSourceEnabled = true,
                )
            },
            effectiveReduceMotionProvider = { true },
        )

        val extras = provider.currentHostState().extras
        assertEquals("oled_black", extras[AppAutomationStateProvider.EXTRA_THEME_MODE])
        assertEquals("true", extras[AppAutomationStateProvider.EXTRA_ANIMATED_ARTWORK_ENABLED])
        assertEquals("false", extras[AppAutomationStateProvider.EXTRA_ANIMATED_ARTWORK_WIFI_ONLY])
        assertEquals("true", extras[AppAutomationStateProvider.EXTRA_ANIMATED_ARTWORK_EXTERNAL_ENABLED])
        assertEquals("true", extras[AppAutomationStateProvider.EXTRA_EFFECTIVE_REDUCE_MOTION])
    }
}
