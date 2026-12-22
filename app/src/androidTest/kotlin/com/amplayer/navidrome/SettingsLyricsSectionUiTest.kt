package com.amplayer.navidrome

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.amplayer.navidrome.core.designsystem.theme.AmThemeMode
import com.amplayer.navidrome.core.designsystem.theme.AppleMusicTheme
import com.amplayer.navidrome.core.lyrics.data.LyricsPreferences
import com.amplayer.navidrome.ui.SettingsLyricsSection
import com.amplayer.navidrome.ui.settings.SettingsLyricsActions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsLyricsSectionUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun eachToggleTriggersOnlyItsCorrespondingActionOnce() {
        var lyricsPreferences by mutableStateOf(LyricsPreferences())
        var statusBarLyricsEnabled by mutableStateOf(false)
        var lockscreenLyricsEnabled by mutableStateOf(false)
        val events = mutableListOf<String>()

        val actions = SettingsLyricsActions(
            setShowTranslation = {
                events += "setShowTranslation:$it"
                lyricsPreferences = lyricsPreferences.copy(showTranslation = it)
            },
            setShowRomanization = {
                events += "setShowRomanization:$it"
                lyricsPreferences = lyricsPreferences.copy(showRomanization = it)
            },
            setInactiveLineBlurEnabled = {
                events += "setInactiveLineBlurEnabled:$it"
                lyricsPreferences = lyricsPreferences.copy(inactiveLineBlurEnabled = it)
            },
            setKeepScreenOn = {
                events += "setKeepScreenOn:$it"
                lyricsPreferences = lyricsPreferences.copy(keepScreenOn = it)
            },
            setStatusBarLyricsEnabled = {
                events += "setStatusBarLyricsEnabled:$it"
                statusBarLyricsEnabled = it
            },
            setLockscreenLyricsEnabled = {
                events += "setLockscreenLyricsEnabled:$it"
                lockscreenLyricsEnabled = it
            },
            setEnableLrcLib = {
                events += "setEnableLrcLib:$it"
                lyricsPreferences = lyricsPreferences.copy(enableLrcLib = it)
            },
            setEnableAmllTtmlDb = {
                events += "setEnableAmllTtmlDb:$it"
                lyricsPreferences = lyricsPreferences.copy(enableAmllTtmlDb = it)
            },
        )

        composeRule.setContent {
            AppleMusicTheme(themeMode = AmThemeMode.LIGHT) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState()),
                ) {
                    SettingsLyricsSection(
                        lyricsPreferences = lyricsPreferences,
                        statusBarLyricsEnabled = statusBarLyricsEnabled,
                        lockscreenLyricsEnabled = lockscreenLyricsEnabled,
                        actions = actions,
                    )
                }
            }
        }

        val cases = listOf(
            "settings_lyrics_show_translation" to "setShowTranslation:false",
            "settings_lyrics_show_romanization" to "setShowRomanization:true",
            "settings_lyrics_inactive_blur" to "setInactiveLineBlurEnabled:false",
            "settings_lyrics_keep_screen_on" to "setKeepScreenOn:true",
            "settings_statusbar_lyrics_switch" to "setStatusBarLyricsEnabled:true",
            "settings_lockscreen_lyrics_switch" to "setLockscreenLyricsEnabled:true",
            "settings_lyrics_enable_lrclib" to "setEnableLrcLib:true",
            "settings_lyrics_enable_amll" to "setEnableAmllTtmlDb:true",
        )

        val expectedEvents = mutableListOf<String>()
        for ((tag, expectedEvent) in cases) {
            composeRule.onNodeWithTag(tag).performScrollTo().performClick()
            composeRule.waitForIdle()
            expectedEvents += expectedEvent
            assertEquals(expectedEvents, events)
        }
    }

    @Test
    fun consecutiveTranslationAndRomanizationTogglesDoNotOverwriteEachOther() {
        var lyricsPreferences by mutableStateOf(
            LyricsPreferences(
                showTranslation = true,
                showRomanization = false,
            ),
        )

        composeRule.setContent {
            AppleMusicTheme(themeMode = AmThemeMode.LIGHT) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState()),
                ) {
                    SettingsLyricsSection(
                        lyricsPreferences = lyricsPreferences,
                        statusBarLyricsEnabled = false,
                        lockscreenLyricsEnabled = false,
                        actions = SettingsLyricsActions(
                            setShowTranslation = {
                                lyricsPreferences = lyricsPreferences.copy(showTranslation = it)
                            },
                            setShowRomanization = {
                                lyricsPreferences = lyricsPreferences.copy(showRomanization = it)
                            },
                        ),
                    )
                }
            }
        }

        val translationSwitch = composeRule.onNodeWithTag("settings_lyrics_show_translation")
        val romanizationSwitch = composeRule.onNodeWithTag("settings_lyrics_show_romanization")

        translationSwitch.performScrollTo().assertIsOn().performClick()
        romanizationSwitch.performScrollTo().assertIsOff().performClick()
        composeRule.waitForIdle()

        translationSwitch.assertIsOff()
        romanizationSwitch.assertIsOn()
        composeRule.runOnIdle {
            assertFalse(lyricsPreferences.showTranslation)
            assertTrue(lyricsPreferences.showRomanization)
        }
    }

    @Test
    fun recomposingWithNewActionsUsesNewCallbacksWithoutStaleCapture() {
        val firstCalls = mutableListOf<String>()
        val secondCalls = mutableListOf<String>()

        val firstActions = SettingsLyricsActions(
            setShowTranslation = { firstCalls += "translation:$it" },
            setShowRomanization = { firstCalls += "romanization:$it" },
            setInactiveLineBlurEnabled = { firstCalls += "blur:$it" },
            setKeepScreenOn = { firstCalls += "keepScreenOn:$it" },
            setStatusBarLyricsEnabled = { firstCalls += "statusBar:$it" },
            setLockscreenLyricsEnabled = { firstCalls += "lockscreen:$it" },
            setEnableLrcLib = { firstCalls += "lrclib:$it" },
            setEnableAmllTtmlDb = { firstCalls += "amll:$it" },
        )
        val secondActions = SettingsLyricsActions(
            setShowTranslation = { secondCalls += "translation:$it" },
            setShowRomanization = { secondCalls += "romanization:$it" },
            setInactiveLineBlurEnabled = { secondCalls += "blur:$it" },
            setKeepScreenOn = { secondCalls += "keepScreenOn:$it" },
            setStatusBarLyricsEnabled = { secondCalls += "statusBar:$it" },
            setLockscreenLyricsEnabled = { secondCalls += "lockscreen:$it" },
            setEnableLrcLib = { secondCalls += "lrclib:$it" },
            setEnableAmllTtmlDb = { secondCalls += "amll:$it" },
        )

        var activeActions by mutableStateOf(firstActions)

        composeRule.setContent {
            AppleMusicTheme(themeMode = AmThemeMode.LIGHT) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState()),
                ) {
                    SettingsLyricsSection(
                        lyricsPreferences = LyricsPreferences(),
                        statusBarLyricsEnabled = false,
                        lockscreenLyricsEnabled = false,
                        actions = activeActions,
                    )
                }
            }
        }

        composeRule.onNodeWithTag("settings_lyrics_show_translation").performScrollTo().performClick()
        composeRule.onNodeWithTag("settings_statusbar_lyrics_switch").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("translation:false", "statusBar:true"), firstCalls)
        assertTrue(secondCalls.isEmpty())

        composeRule.runOnIdle { activeActions = secondActions }
        composeRule.waitForIdle()

        val allTags = listOf(
            "settings_lyrics_show_translation" to "translation:false",
            "settings_lyrics_show_romanization" to "romanization:true",
            "settings_lyrics_inactive_blur" to "blur:false",
            "settings_lyrics_keep_screen_on" to "keepScreenOn:true",
            "settings_statusbar_lyrics_switch" to "statusBar:true",
            "settings_lockscreen_lyrics_switch" to "lockscreen:true",
            "settings_lyrics_enable_lrclib" to "lrclib:true",
            "settings_lyrics_enable_amll" to "amll:true",
        )
        for ((tag, _) in allTags) {
            composeRule.onNodeWithTag(tag).performScrollTo().performClick()
        }
        composeRule.waitForIdle()

        assertEquals(listOf("translation:false", "statusBar:true"), firstCalls)
        assertEquals(allTags.map { it.second }, secondCalls)
    }

    @Test
    fun remountingSectionPreservesLatestLyricsAndPlaybackToggleState() {
        var mounted by mutableStateOf(true)
        var lyricsPreferences by mutableStateOf(LyricsPreferences())
        var statusBarLyricsEnabled by mutableStateOf(false)
        var lockscreenLyricsEnabled by mutableStateOf(false)

        composeRule.setContent {
            AppleMusicTheme(themeMode = AmThemeMode.LIGHT) {
                if (mounted) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState()),
                    ) {
                        SettingsLyricsSection(
                            lyricsPreferences = lyricsPreferences,
                            statusBarLyricsEnabled = statusBarLyricsEnabled,
                            lockscreenLyricsEnabled = lockscreenLyricsEnabled,
                            actions = SettingsLyricsActions(
                                setShowTranslation = { lyricsPreferences = lyricsPreferences.copy(showTranslation = it) },
                                setShowRomanization = { lyricsPreferences = lyricsPreferences.copy(showRomanization = it) },
                                setInactiveLineBlurEnabled = {
                                    lyricsPreferences = lyricsPreferences.copy(inactiveLineBlurEnabled = it)
                                },
                                setKeepScreenOn = { lyricsPreferences = lyricsPreferences.copy(keepScreenOn = it) },
                                setStatusBarLyricsEnabled = { statusBarLyricsEnabled = it },
                                setLockscreenLyricsEnabled = { lockscreenLyricsEnabled = it },
                                setEnableLrcLib = { lyricsPreferences = lyricsPreferences.copy(enableLrcLib = it) },
                                setEnableAmllTtmlDb = { lyricsPreferences = lyricsPreferences.copy(enableAmllTtmlDb = it) },
                            ),
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithTag("settings_lyrics_show_translation").performScrollTo().performClick()
        composeRule.onNodeWithTag("settings_lyrics_show_romanization").performScrollTo().performClick()
        composeRule.onNodeWithTag("settings_statusbar_lyrics_switch").performScrollTo().performClick()
        composeRule.onNodeWithTag("settings_lockscreen_lyrics_switch").performScrollTo().performClick()
        composeRule.onNodeWithTag("settings_lyrics_enable_lrclib").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.runOnIdle { mounted = false }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_lyrics_show_translation").assertDoesNotExist()

        composeRule.runOnIdle { mounted = true }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("settings_lyrics_show_translation").performScrollTo().assertIsOff()
        composeRule.onNodeWithTag("settings_lyrics_show_romanization").performScrollTo().assertIsOn()
        composeRule.onNodeWithTag("settings_lyrics_inactive_blur").performScrollTo().assertIsOn()
        composeRule.onNodeWithTag("settings_lyrics_keep_screen_on").performScrollTo().assertIsOff()
        composeRule.onNodeWithTag("settings_statusbar_lyrics_switch").performScrollTo().assertIsOn()
        composeRule.onNodeWithTag("settings_lockscreen_lyrics_switch").performScrollTo().assertIsOn()
        composeRule.onNodeWithTag("settings_lyrics_enable_lrclib").performScrollTo().assertIsOn()
        composeRule.onNodeWithTag("settings_lyrics_enable_amll").performScrollTo().assertIsOff()
    }
}
