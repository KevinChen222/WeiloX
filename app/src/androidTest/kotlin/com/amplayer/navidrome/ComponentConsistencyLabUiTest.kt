package com.amplayer.navidrome

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.amplayer.navidrome.core.designsystem.theme.AmThemeMode
import com.amplayer.navidrome.core.designsystem.theme.AppleMusicTheme
import com.amplayer.navidrome.debug.motionlab.ComponentConsistencyLabScene
import com.amplayer.navidrome.debug.motionlab.ComponentConsistencyLabTags
import com.amplayer.navidrome.debug.motionlab.MotionLabScreen
import com.amplayer.navidrome.ui.AmM0Theme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ComponentConsistencyLabUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun motionLabScene7_collapsesPhysicsTunerAndReplacesContextMenuPlaceholderIcon() {
        composeRule.setContent {
            AmM0Theme(darkTheme = true) {
                AppleMusicTheme(themeMode = AmThemeMode.DARK) {
                    MotionLabScreen(onDismiss = {})
                }
            }
        }

        // Scene 0 starts with the K/ζ physics tuning panel visible
        composeRule.onNodeWithTag("motion_lab_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("motion_lab_physics_tuner").assertIsDisplayed()
        composeRule.onNodeWithTag("motion_lab_speed_100").assertIsDisplayed()

        // Scene 3 (Context Menu Lab) uses real AmIcons.MoreHorizontal instead of "•••" text
        composeRule.onNodeWithTag("motion_lab_scene_3").performScrollTo().performClick()
        composeRule.onNodeWithTag("motion_lab_context_menu_scene").assertIsDisplayed()
        composeRule.onNodeWithTag("motion_lab_physics_tuner").assertIsDisplayed()
        composeRule.onAllNodesWithText("•••").assertCountEquals(0)
        composeRule.onNodeWithContentDescription("更多").assertIsDisplayed().assertHasClickAction()

        // Scene 7 (index = 6) auto-collapses the K/ζ physics tuning panel
        composeRule.onNodeWithTag("motion_lab_scene_6").performScrollTo().performClick()
        composeRule.onNodeWithTag(ComponentConsistencyLabTags.SCENE_ROOT).assertIsDisplayed()
        composeRule.onAllNodesWithTag("motion_lab_physics_tuner").assertCountEquals(0)
        composeRule.onAllNodesWithTag("motion_lab_speed_100").assertCountEquals(0)

        // Switching back to Scene 0 restores the K/ζ physics tuning panel
        composeRule.onNodeWithTag("motion_lab_scene_0").performScrollTo().performClick()
        composeRule.onNodeWithTag("motion_lab_physics_tuner").assertIsDisplayed()
    }

    @Test
    fun consistencyScene_rendersAllFourGroupsAndHandlesAllFourTogglesWithoutCrash() {
        composeRule.setContent {
            AmM0Theme(darkTheme = true) {
                AppleMusicTheme(themeMode = AmThemeMode.DARK) {
                    ComponentConsistencyLabScene()
                }
            }
        }

        // Calibration backdrop & all 4 toggle chips render cleanly
        composeRule.onNodeWithTag(ComponentConsistencyLabTags.SCENE_ROOT).assertIsDisplayed()
        composeRule.onNodeWithTag(ComponentConsistencyLabTags.BACKDROP_CANVAS).assertIsDisplayed()
        composeRule.onNodeWithTag(ComponentConsistencyLabTags.CHIP_THEME)
            .assertIsDisplayed()
            .assertTextEquals("浅色")
        composeRule.onNodeWithTag(ComponentConsistencyLabTags.CHIP_BACKDROP)
            .assertIsDisplayed()
            .assertTextEquals("实时采样")
        composeRule.onNodeWithTag(ComponentConsistencyLabTags.CHIP_FONT_SCALE)
            .assertIsDisplayed()
            .assertTextEquals("字体 1.0x")
        composeRule.onNodeWithTag(ComponentConsistencyLabTags.CHIP_BACKDROP_ONLY)
            .assertIsDisplayed()

        // All 4 production component groups are mounted and reachable via smooth scroll
        composeRule.onNodeWithTag(ComponentConsistencyLabTags.GROUP_DETAIL_CORNER).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(ComponentConsistencyLabTags.DETAIL_BACK).assertIsDisplayed()
        composeRule.onNodeWithTag(ComponentConsistencyLabTags.DETAIL_PRIMARY_ACTION).assertIsDisplayed()
        composeRule.onNodeWithTag(ComponentConsistencyLabTags.DETAIL_MORE).assertIsDisplayed()

        composeRule.onNodeWithTag(ComponentConsistencyLabTags.GROUP_BOTTOM_CHROME).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(ComponentConsistencyLabTags.MINI_PLAYER_SLOT).assertIsDisplayed()
        composeRule.onNodeWithTag("mini_player_bar").assertIsDisplayed()
        composeRule.onNodeWithTag(ComponentConsistencyLabTags.TAB_BAR_SLOT).assertIsDisplayed()

        composeRule.onNodeWithTag(ComponentConsistencyLabTags.GROUP_CONTEXT_MENU).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(ComponentConsistencyLabTags.TRIGGER_SONG_MENU).assertIsDisplayed()
        composeRule.onNodeWithTag(ComponentConsistencyLabTags.TRIGGER_ALBUM_MENU).assertIsDisplayed()

        composeRule.onNodeWithTag(ComponentConsistencyLabTags.GROUP_TRACK_ROWS).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(ComponentConsistencyLabTags.ALBUM_ROW_NORMAL).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(ComponentConsistencyLabTags.ALBUM_ROW_PLAYING).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(ComponentConsistencyLabTags.ALBUM_ROW_MORE_PLAYING)
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertHasClickAction()
        composeRule.onNodeWithTag(ComponentConsistencyLabTags.PLAYLIST_ROW_NORMAL).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(ComponentConsistencyLabTags.PLAYLIST_ROW_PLAYING).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(ComponentConsistencyLabTags.PLAYLIST_ROW_MORE_PLAYING)
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertHasClickAction()

        // Toggle Theme (Light -> Dark), Backdrop (Live -> Static null), and Font Scale (1.0x -> 1.5x)
        composeRule.onNodeWithTag(ComponentConsistencyLabTags.CHIP_THEME).performClick()
        composeRule.onNodeWithTag(ComponentConsistencyLabTags.CHIP_THEME).assertTextEquals("深色")

        composeRule.onNodeWithTag(ComponentConsistencyLabTags.CHIP_BACKDROP).performClick()
        composeRule.onNodeWithTag(ComponentConsistencyLabTags.CHIP_BACKDROP).assertTextEquals("静态回退")

        composeRule.onNodeWithTag(ComponentConsistencyLabTags.CHIP_FONT_SCALE).performClick()
        composeRule.onNodeWithTag(ComponentConsistencyLabTags.CHIP_FONT_SCALE).assertTextEquals("字体 1.5x")

        // Verify combined Dark + Static + 1.5x state remains crash-free across scroll
        composeRule.onNodeWithTag(ComponentConsistencyLabTags.GROUP_DETAIL_CORNER).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(ComponentConsistencyLabTags.PLAYLIST_ROW_PLAYING).performScrollTo().assertIsDisplayed()

        // Toggle Backdrop-Only ON -> hides foreground showcase while keeping raw calibration backdrop
        composeRule.onNodeWithTag(ComponentConsistencyLabTags.CHIP_BACKDROP_ONLY).performClick()
        composeRule.onNodeWithTag(ComponentConsistencyLabTags.BACKDROP_CANVAS).assertIsDisplayed()
        composeRule.onAllNodesWithTag(ComponentConsistencyLabTags.SHOWCASE_CONTENT).assertCountEquals(0)

        // Rapid toggle back to Light + Live + 1.0x + Showcase visible
        composeRule.onNodeWithTag(ComponentConsistencyLabTags.CHIP_BACKDROP_ONLY).performClick()
        composeRule.onNodeWithTag(ComponentConsistencyLabTags.CHIP_THEME).performClick()
        composeRule.onNodeWithTag(ComponentConsistencyLabTags.CHIP_BACKDROP).performClick()
        composeRule.onNodeWithTag(ComponentConsistencyLabTags.CHIP_FONT_SCALE).performClick()

        composeRule.onNodeWithTag(ComponentConsistencyLabTags.SHOWCASE_CONTENT).assertIsDisplayed()
        composeRule.onNodeWithTag(ComponentConsistencyLabTags.CHIP_THEME).assertTextEquals("浅色")
        composeRule.onNodeWithTag(ComponentConsistencyLabTags.CHIP_BACKDROP).assertTextEquals("实时采样")
        composeRule.onNodeWithTag(ComponentConsistencyLabTags.CHIP_FONT_SCALE).assertTextEquals("字体 1.0x")
    }

    @Test
    fun consistencyScene_opensSongAlbumAndTrackMoreMenusCleanlyInLiveAndStaticModes() {
        composeRule.setContent {
            AmM0Theme(darkTheme = true) {
                AppleMusicTheme(themeMode = AmThemeMode.DARK) {
                    ComponentConsistencyLabScene()
                }
            }
        }

        // 1. Trigger real showSongMenu in Light + Live backdrop mode
        composeRule.onNodeWithTag(ComponentConsistencyLabTags.TRIGGER_SONG_MENU)
            .performScrollTo()
            .performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("am_context_menu_sheet").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("context_menu_action_add_to_playlist").assertIsDisplayed()
        composeRule.onNodeWithTag("context_menu_action_go_to_album").assertIsDisplayed()
        composeRule.onNodeWithTag("context_menu_action_play_next").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("am_context_menu_sheet").fetchSemanticsNodes().isEmpty()
        }

        // 2. Trigger real showAlbumMenu and verify real Play Later action
        composeRule.onNodeWithTag(ComponentConsistencyLabTags.TRIGGER_ALBUM_MENU)
            .performScrollTo()
            .performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("am_context_menu_sheet").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("context_menu_action_play_next").assertIsDisplayed()
        composeRule.onNodeWithTag("context_menu_action_play_later").assertIsDisplayed().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("am_context_menu_sheet").fetchSemanticsNodes().isEmpty()
        }

        // 3. Switch to Dark + Static fallback (backdrop = null) and open via real AmTrackMoreButton
        composeRule.onNodeWithTag(ComponentConsistencyLabTags.CHIP_THEME).performClick()
        composeRule.onNodeWithTag(ComponentConsistencyLabTags.CHIP_BACKDROP).performClick()
        composeRule.onNodeWithTag(ComponentConsistencyLabTags.PLAYLIST_ROW_MORE_PLAYING)
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("am_context_menu_sheet").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("context_menu_action_add_to_playlist").assertIsDisplayed()

        // Toggling Backdrop-Only while menu is open cleanly dismisses overlay without crash
        composeRule.onNodeWithTag(ComponentConsistencyLabTags.CHIP_BACKDROP_ONLY).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("am_context_menu_sheet").fetchSemanticsNodes().isEmpty()
        }
        composeRule.onNodeWithTag(ComponentConsistencyLabTags.BACKDROP_CANVAS).assertIsDisplayed()
    }
}
