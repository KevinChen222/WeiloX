package com.amplayer.navidrome

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.amplayer.navidrome.core.designsystem.theme.AmThemeMode
import com.amplayer.navidrome.core.designsystem.theme.AppleMusicTheme
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.ui.settings.PlaybackSettingsSection
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class DirectPlaybackSettingsUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun togglingDirectHidesBypassedControlsAndRestoresTheSavedDuration() {
        var settings by mutableStateOf(PlaybackSettings(crossfadeDurationSec = 3))
        compose.setContent {
            AppleMusicTheme(themeMode = AmThemeMode.LIGHT) {
                PlaybackSettingsSection(settings, {}, {}, {}, onDirectBypass = { enabled ->
                    settings = settings.copy(directBypass = enabled)
                })
            }
        }
        val direct = compose.onNodeWithTag("settings_direct_bypass")
        direct.assertIsOff().performClick()
        direct.assertIsOn()
        compose.onNodeWithTag("settings_crossfade_slider").assertDoesNotExist()
        direct.performClick().assertIsOff()
        compose.onNodeWithTag("settings_crossfade_slider").assertExists()
        compose.runOnIdle { assertEquals(3, settings.crossfadeDurationSec) }
    }
}
