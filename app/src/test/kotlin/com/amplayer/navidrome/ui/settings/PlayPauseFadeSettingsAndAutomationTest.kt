package com.amplayer.navidrome.ui.settings

import com.amplayer.navidrome.automation.AppAutomationStateProvider
import com.amplayer.navidrome.core.automation.navigation.UiNavActions
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlaybackUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayPauseFadeSettingsAndAutomationTest {

    @Test
    fun resolveAutomationFadeDurationMsSupportsNormalizedFractionAndDirectMs() {
        assertEquals(50, resolveAutomationFadeDurationMs(0.0f))
        assertEquals(550, resolveAutomationFadeDurationMs(0.5f))
        assertEquals(1_000, resolveAutomationFadeDurationMs(1.0f))
        assertEquals(200, resolveAutomationFadeDurationMs(200f))
        assertEquals(400, resolveAutomationFadeDurationMs(400f))
        assertEquals(200, resolveAutomationFadeDurationMs(224f))
        assertEquals(250, resolveAutomationFadeDurationMs(225f))
        assertEquals(50, resolveAutomationFadeDurationMs(10f))
        assertEquals(1_000, resolveAutomationFadeDurationMs(2_500f))
        assertEquals(PlaybackSettings.DEFAULT_PLAY_PAUSE_FADE_MS, resolveAutomationFadeDurationMs(Float.NaN))
        assertEquals(500, PlaybackSettings.DEFAULT_PLAY_PAUSE_FADE_MS)
        assertEquals(500, resolveAutomationFadeDurationMs(Float.NaN))
    }

    @Test
    fun settingsAutomationRegistersFadeTargetsAndNavigationEdges() {
        val contributor = SettingsAutomationContributor()
        val targetsById = contributor.targets().associateBy { it.id }
        val edgesByNode = contributor.edges().associateBy { it.nodeId }

        val toggle = targetsById[TARGET_PLAY_PAUSE_FADE_ENABLED]
        assertNotNull(toggle)
        assertEquals(AutomationTargetType.SWITCH.wireName, toggle!!.type)
        assertTrue(toggle.supportedVia.contains("settings.personalization"))

        val slider = targetsById[TARGET_PLAY_PAUSE_FADE_DURATION_MS]
        assertNotNull(slider)
        assertEquals(AutomationTargetType.SLIDER.wireName, slider!!.type)
        assertTrue(UiNavActions.SET_SLIDER in slider.supportedActions)
        assertEquals(0.0, slider.params.single().min!!, 0.0)
        assertEquals(1_000.0, slider.params.single().max!!, 0.0)

        val reset = targetsById[TARGET_PLAY_PAUSE_FADE_RESET]
        assertNotNull(reset)
        assertEquals(AutomationTargetType.BUTTON.wireName, reset!!.type)
        assertTrue(
            "Reset target description should reflect 500 ms default: ${reset.description}",
            reset.description.contains("500 ms"),
        )

        for (id in listOf(
            TARGET_PLAY_PAUSE_FADE_ENABLED,
            TARGET_PLAY_PAUSE_FADE_DURATION_MS,
            TARGET_PLAY_PAUSE_FADE_RESET,
        )) {
            assertEquals("settings.personalization", edgesByNode[id]?.parentId)
        }
    }

    @Test
    fun automationStateProviderExposesPlayPauseFadeExtras() {
        val provider = AppAutomationStateProvider(
            activeServerIdProvider = { null },
            sessionEpochProvider = { 1L },
            playbackStateProvider = {
                PlaybackUiState(
                    playPauseFadeEnabled = false,
                    playPauseFadeDurationMs = 450,
                    isPlayPauseFading = true,
                )
            },
            currentRouteProvider = { "settings.personalization" },
        )

        val extras = provider.currentHostState().extras
        assertEquals("false", extras[AppAutomationStateProvider.EXTRA_PLAY_PAUSE_FADE_ENABLED])
        assertEquals("450", extras[AppAutomationStateProvider.EXTRA_PLAY_PAUSE_FADE_DURATION_MS])
        assertEquals("true", extras[AppAutomationStateProvider.EXTRA_PLAY_PAUSE_FADING])
    }
}
