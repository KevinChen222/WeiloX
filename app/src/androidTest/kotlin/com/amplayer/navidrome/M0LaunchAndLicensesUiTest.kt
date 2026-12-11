package com.amplayer.navidrome

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class M0LaunchAndLicensesUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun freshLaunchDisplaysMinimalNavidromeOnboarding() {
        val expectedWelcome = composeRule.activity.getString(
            R.string.welcome_to_app,
            composeRule.activity.getString(R.string.app_name),
        )
        composeRule.onNodeWithTag("onboarding_server_screen").assertIsDisplayed()
        composeRule.onNodeWithText(expectedWelcome).assertIsDisplayed()
        composeRule.onNodeWithTag("onboarding_connect_server_button").assertIsDisplayed()
        composeRule.onNodeWithTag("onboarding_import_plugin_button").assertIsDisplayed()
        composeRule.onNodeWithTag("onboarding_local_folder_button").assertIsDisplayed()
        composeRule.onNodeWithTag("onboarding_backup_import").assertIsDisplayed()

        // Entering Subsonic server setup reveals the shared server form cleanly
        composeRule.onNodeWithTag("onboarding_connect_server_button").performClick()
        composeRule.onNodeWithTag("server_url_input").assertIsDisplayed()
        composeRule.onNodeWithTag("server_auth_password").assertIsDisplayed()
        composeRule.onNodeWithTag("server_auth_api_key").assertIsDisplayed()
        composeRule.onNodeWithTag("onboarding_server_back_button").performClick()
        composeRule.onNodeWithTag("onboarding_connect_server_button").assertIsDisplayed()
    }

    @Test
    fun openSourceLicensesScreenLoadsAboutLibrariesEntries() {
        composeRule.onNodeWithTag("onboarding_server_screen").performScrollToKey("onboarding_footer")
        composeRule.onNodeWithTag("open_licenses_button").performClick()

        composeRule.onNodeWithText("开源许可与致谢").assertIsDisplayed()
        composeRule.onNodeWithText("GPL-3.0-or-later").assertIsDisplayed()
        composeRule.onNodeWithTag("about_libraries_list").assertIsDisplayed()

        // produceLibraries(R.raw.aboutlibraries) parses generated JSON asynchronously
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule
                .onAllNodesWithText("Apache", substring = true)
                .fetchSemanticsNodes()
                .isNotEmpty()
        }

        composeRule.onNodeWithTag("licenses_back").performClick()
        composeRule.onNodeWithTag("onboarding_server_screen").assertIsDisplayed()
    }

    @Test
    fun debugPerfHudExistsAndTogglesExpandCollapse() {
        composeRule.onNodeWithTag("debug_perf_hud").assertIsDisplayed()

        // Tap collapsed pill to expand HUD details
        composeRule.onNodeWithTag("debug_perf_hud").performClick()
        composeRule.onNodeWithText("PERF HUD · 120Hz (8.33ms)").assertIsDisplayed()
        composeRule.onNodeWithText("RESET").assertIsDisplayed()

        // Tap header text inside HUD container (avoiding RESET button) to collapse back
        composeRule.onNodeWithText("PERF HUD · 120Hz (8.33ms)").performClick()
        composeRule.onNodeWithText("PERF HUD · 120Hz (8.33ms)").assertDoesNotExist()
        composeRule.onNodeWithTag("debug_perf_hud").assertIsDisplayed()
    }
}
