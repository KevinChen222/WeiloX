package com.amplayer.navidrome

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsToggleable
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.amplayer.navidrome.core.designsystem.theme.AmThemeMode
import com.amplayer.navidrome.core.designsystem.theme.AppleMusicTheme
import com.amplayer.navidrome.core.miniplayer.MiniPlayerBar
import com.amplayer.navidrome.core.miniplayer.MiniPlayerChromeSpec
import com.amplayer.navidrome.core.miniplayer.MiniPlayerUiData
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.local.LocalFolderScanStatus
import com.amplayer.navidrome.local.LocalFolderStats
import com.amplayer.navidrome.ui.downloads.DownloadsScreen
import com.amplayer.navidrome.ui.downloads.StorageStatsSnapshot
import com.amplayer.navidrome.ui.local.LocalFolderItemRow
import com.amplayer.navidrome.ui.player.NowPlayingTransportRow
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MiniPlayerAndSettingsA11yUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun miniPlayerCoordinateTapsHitSingleButtonSwallowGapTapAndExpandOnTitleArea() {
        var playClicks = 0
        var nextClicks = 0
        var expandClicks = 0

        composeRule.setContent {
            AppleMusicTheme(themeMode = AmThemeMode.LIGHT) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 16.dp, vertical = 24.dp),
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    MiniPlayerBar(
                        state = MiniPlayerUiData(
                            title = "First Love",
                            artist = "Utada Hikaru",
                            coverRequest = null,
                            isPlaying = false,
                            isBuffering = false,
                            hasNext = true,
                        ),
                        onPlayPauseClick = { playClicks += 1 },
                        onNextClick = { nextClicks += 1 },
                        onClick = { expandClicks += 1 },
                        blurEnabled = false,
                        backdrop = null,
                        compactMode = false,
                        modifier = Modifier.width(360.dp),
                    )
                }
            }
        }

        val barBounds = composeRule.onNodeWithTag("mini_player_bar").fetchSemanticsNode().boundsInRoot
        val playBounds = composeRule.onNodeWithTag("mini_player_play_pause").fetchSemanticsNode().boundsInRoot
        val nextBounds = composeRule.onNodeWithTag("mini_player_next").fetchSemanticsNode().boundsInRoot

        // Play/Pause and Next hit heights match full 44dp bar height.
        val expectedBarHeightPx = with(composeRule.density) { MiniPlayerChromeSpec.COMPACT_BAR_HEIGHT_DP.dp.toPx() }
        assertEquals(expectedBarHeightPx, barBounds.height, 2f)
        assertEquals(barBounds.height, playBounds.height, 2f)
        assertEquals(barBounds.height, nextBounds.height, 2f)

        // Exact 5dp gap sits cleanly between Play/Pause and Next.
        val gapPx = nextBounds.left - playBounds.right
        val expectedGapPx = with(composeRule.density) { MiniPlayerChromeSpec.PLAY_TO_NEXT_GAP_DP.dp.toPx() }
        assertTrue("Expected positive 5dp gap between Play and Next, got $gapPx px", gapPx > 0f)
        assertEquals(expectedGapPx, gapPx, 2f)

        fun tapRoot(x: Float, y: Float) {
            val local = Offset(x - barBounds.left, y - barBounds.top)
            composeRule.onNodeWithTag("mini_player_bar").performTouchInput { click(local) }
            composeRule.waitForIdle()
        }

        // 1. Play/Pause center
        tapRoot(playBounds.center.x, playBounds.center.y)
        assertEquals(1, playClicks)
        assertEquals(0, nextClicks)
        assertEquals(0, expandClicks)

        // 2. Play/Pause top inner edge (proves 44dp full bar hit height)
        tapRoot(playBounds.center.x, playBounds.top + 2f)
        assertEquals(2, playClicks)
        assertEquals(0, nextClicks)
        assertEquals(0, expandClicks)

        // 3. Play/Pause right inner edge (no cross-trigger to Next or expand)
        tapRoot(playBounds.right - 2f, playBounds.center.y)
        assertEquals(3, playClicks)
        assertEquals(0, nextClicks)
        assertEquals(0, expandClicks)

        // 4. Next left inner edge (no cross-trigger to Play/Pause or expand)
        tapRoot(nextBounds.left + 2f, nextBounds.center.y)
        assertEquals(3, playClicks)
        assertEquals(1, nextClicks)
        assertEquals(0, expandClicks)

        // 5. Next center
        tapRoot(nextBounds.center.x, nextBounds.center.y)
        assertEquals(3, playClicks)
        assertEquals(2, nextClicks)
        assertEquals(0, expandClicks)

        // 6. Midpoint, top, and bottom of the 5dp gap -> swallowed (no expand, no play, no next)
        val gapMidX = (playBounds.right + nextBounds.left) * 0.5f
        tapRoot(gapMidX, playBounds.center.y)
        tapRoot(gapMidX, barBounds.top + 3f)
        tapRoot(gapMidX, barBounds.bottom - 3f)
        assertEquals(3, playClicks)
        assertEquals(2, nextClicks)
        assertEquals(0, expandClicks)

        // 7. Title area tap still expands full-screen player normally
        tapRoot(barBounds.left + barBounds.width * 0.30f, barBounds.center.y)
        assertEquals(3, playClicks)
        assertEquals(2, nextClicks)
        assertEquals(1, expandClicks)
    }

    @Test
    fun miniPlayerFastVerticalDragOnButtonExpandsWithoutTogglingAndArbitratesHorizontalDrag() {
        var playClicks = 0
        var nextClicks = 0
        var prevClicks = 0
        var expandClicks = 0
        var dragStarts = 0
        var dragEnds = 0
        var totalDragDeltaY = 0f

        composeRule.setContent {
            AppleMusicTheme(themeMode = AmThemeMode.LIGHT) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 16.dp, vertical = 32.dp),
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    MiniPlayerBar(
                        state = MiniPlayerUiData(
                            title = "Automatic",
                            artist = "Utada Hikaru",
                            coverRequest = null,
                            isPlaying = true,
                            isBuffering = false,
                            hasNext = true,
                        ),
                        onPlayPauseClick = { playClicks += 1 },
                        onNextClick = { nextClicks += 1 },
                        onPreviousClick = { prevClicks += 1 },
                        onClick = { expandClicks += 1 },
                        onDragStart = { dragStarts += 1 },
                        onDragDelta = { dy -> totalDragDeltaY += dy },
                        onDragEnd = { dragEnds += 1 },
                        blurEnabled = false,
                        backdrop = null,
                        compactMode = false,
                        modifier = Modifier.width(360.dp),
                    )
                }
            }
        }

        val barBounds = composeRule.onNodeWithTag("mini_player_bar").fetchSemanticsNode().boundsInRoot
        val playBounds = composeRule.onNodeWithTag("mini_player_play_pause").fetchSemanticsNode().boundsInRoot
        val nextBounds = composeRule.onNodeWithTag("mini_player_next").fetchSemanticsNode().boundsInRoot

        fun toBarLocal(rootX: Float, rootY: Float): Offset = Offset(rootX - barBounds.left, rootY - barBounds.top)

        val upwardTravelPx = minOf(
            with(composeRule.density) { 120.dp.toPx() },
            (barBounds.top - 16f).coerceAtLeast(80f),
        )

        // 1. Fast upward vertical drag (<130ms, |dy| > |dx|*1.25) starting on Play/Pause expands
        //    player without toggling playback.
        val playLocal = toBarLocal(playBounds.center.x, playBounds.center.y)
        composeRule.onNodeWithTag("mini_player_bar").performTouchInput {
            swipe(
                start = playLocal,
                end = Offset(playLocal.x, playLocal.y - upwardTravelPx),
                durationMillis = 80L,
            )
        }
        composeRule.waitForIdle()
        assertEquals(1, dragStarts)
        assertEquals(1, dragEnds)
        assertTrue("Expected upward vertical drag delta < -40px, got $totalDragDeltaY", totalDragDeltaY < -40f)
        assertEquals(0, playClicks)
        assertEquals(0, nextClicks)
        assertEquals(0, expandClicks)

        // 2. Fast upward vertical drag starting on Next button also expands without skipping.
        val nextLocal = toBarLocal(nextBounds.center.x, nextBounds.center.y)
        composeRule.onNodeWithTag("mini_player_bar").performTouchInput {
            swipe(
                start = nextLocal,
                end = Offset(nextLocal.x, nextLocal.y - upwardTravelPx),
                durationMillis = 80L,
            )
        }
        composeRule.waitForIdle()
        assertEquals(2, dragStarts)
        assertEquals(2, dragEnds)
        assertEquals(0, playClicks)
        assertEquals(0, nextClicks)
        assertEquals(0, expandClicks)

        // 3. Horizontal drag starting on Play/Pause locks child LOCK_GLASS_DRAG and consumes pointer,
        //    so parent bar must NOT simultaneously trigger track skip or expand.
        val horizontalButtonPullPx = minOf(
            with(composeRule.density) { 100.dp.toPx() },
            (playLocal.x - 8f).coerceAtLeast(60f),
        )
        composeRule.onNodeWithTag("mini_player_bar").performTouchInput {
            swipe(
                start = playLocal,
                end = Offset(playLocal.x - horizontalButtonPullPx, playLocal.y),
                durationMillis = 120L,
            )
        }
        composeRule.waitForIdle()
        assertEquals(0, nextClicks)
        assertEquals(0, prevClicks)
        assertEquals(0, playClicks)
        assertEquals(2, dragStarts)
        assertEquals(0, expandClicks)

        // 4. Horizontal swipe starting on the bar title area still triggers skip-next cleanly.
        val titleStart = Offset(barBounds.width * 0.55f, barBounds.height * 0.5f)
        val titleEnd = Offset(barBounds.width * 0.05f, barBounds.height * 0.5f)
        composeRule.onNodeWithTag("mini_player_bar").performTouchInput {
            swipe(
                start = titleStart,
                end = titleEnd,
                durationMillis = 120L,
            )
        }
        composeRule.waitForIdle()
        assertEquals(1, nextClicks)
        assertEquals(0, playClicks)
        assertEquals(2, dragStarts)
        assertEquals(0, expandClicks)
    }

    @Test
    fun miniPlayerAndNowPlayingTransportButtonsAvoidTalkBackDuplicateDescriptions() {
        var isPlaying by mutableStateOf(false)

        composeRule.setContent {
            AppleMusicTheme(themeMode = AmThemeMode.DARK) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(24.dp),
                ) {
                    MiniPlayerBar(
                        state = MiniPlayerUiData(
                            title = "Hikari",
                            artist = "Utada Hikaru",
                            coverRequest = null,
                            isPlaying = isPlaying,
                            isBuffering = false,
                            hasNext = true,
                        ),
                        onPlayPauseClick = {},
                        onNextClick = {},
                        onClick = {},
                        blurEnabled = false,
                        backdrop = null,
                        compactMode = false,
                    )
                    NowPlayingTransportRow(
                        isPlaying = isPlaying,
                        onSkipPrevious = {},
                        onTogglePlayPause = {},
                        onSkipNext = {},
                    )
                }
            }
        }

        fun assertSingleUniqueDescription(tag: String, expected: String) {
            val mergedNode = composeRule.onNodeWithTag(tag).fetchSemanticsNode()
            assertEquals(Role.Button, mergedNode.config.getOrNull(SemanticsProperties.Role))
            val mergedDescriptions = mergedNode.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
            assertEquals(
                "Merged node '$tag' should announce '$expected' exactly once, got $mergedDescriptions",
                listOf(expected),
                mergedDescriptions,
            )

            // Also verify no inner decorative icon in the unmerged subtree repeats ContentDescription.
            val unmergedRoot = composeRule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
            val allSubtreeDescriptions = collectContentDescriptions(unmergedRoot)
            assertEquals(
                "Unmerged subtree '$tag' must contain '$expected' exactly once, got $allSubtreeDescriptions",
                listOf(expected),
                allSubtreeDescriptions,
            )
        }

        // Paused state
        assertSingleUniqueDescription("mini_player_play_pause", "播放")
        assertSingleUniqueDescription("mini_player_next", "下一曲")
        assertSingleUniqueDescription("now_playing_prev", "上一曲")
        assertSingleUniqueDescription("now_playing_play_pause", "播放")
        assertSingleUniqueDescription("now_playing_next", "下一曲")

        // Playing state
        composeRule.runOnIdle { isPlaying = true }
        composeRule.waitForIdle()
        assertSingleUniqueDescription("mini_player_play_pause", "暂停")
        assertSingleUniqueDescription("mini_player_next", "下一曲")
        assertSingleUniqueDescription("now_playing_prev", "上一曲")
        assertSingleUniqueDescription("now_playing_play_pause", "暂停")
        assertSingleUniqueDescription("now_playing_next", "下一曲")
    }

    @Test
    fun localFolderItemRowProvidesAccessibleRemoveTargetAndNamedSwitch() {
        var folderEnabled by mutableStateOf(true)
        var removeClicks = 0

        composeRule.setContent {
            AppleMusicTheme(themeMode = AmThemeMode.LIGHT) {
                Box(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                    LocalFolderItemRow(
                        folder = LocalFolderStats(
                            uri = "content://com.android.externalstorage.documents/tree/primary%3AMusic",
                            displayName = "无损曲库",
                            subtitlePath = "内部存储/Music/FLAC",
                            enabled = folderEnabled,
                            songCount = 128,
                            status = LocalFolderScanStatus.READY,
                        ),
                        onToggleEnabled = { folderEnabled = it },
                        onRemove = { removeClicks += 1 },
                        actionsEnabled = true,
                        isScanning = false,
                    )
                }
            }
        }

        // 1. "移除此目录" has Role.Button, click action, and >= 48dp touch height.
        val removeNodeInteraction = composeRule.onNodeWithText("移除此目录")
        removeNodeInteraction
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertHasClickAction()

        val removeBounds = removeNodeInteraction.fetchSemanticsNode().boundsInRoot
        val minTouchHeightPx = with(composeRule.density) { 48.dp.toPx() }
        assertTrue(
            "Expected '移除此目录' height >= $minTouchHeightPx px (48dp), got ${removeBounds.height} px",
            removeBounds.height >= minTouchHeightPx - 1f,
        )

        removeNodeInteraction.performClick()
        composeRule.waitForIdle()
        assertEquals(1, removeClicks)

        // 2. Right-hand Switch exposes Role.Switch and includes folder display name in contentDescription.
        val switchMatcher = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch)
        val switchInteraction = composeRule.onNode(switchMatcher)
        switchInteraction
            .assertIsDisplayed()
            .assertIsToggleable()
            .assertIsOn()

        val switchDescriptions = switchInteraction
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsProperties.ContentDescription)
            .orEmpty()
        assertTrue(
            "Switch contentDescription should contain folder displayName '无损曲库', got $switchDescriptions",
            switchDescriptions.any { it.contains("无损曲库") },
        )

        switchInteraction.performClick()
        composeRule.waitForIdle()
        switchInteraction.assertIsOff()
    }

    @Test
    fun downloadsScreenToggleRowsMatchWholeRowSwitchPattern() {
        var settings by mutableStateOf(
            PlaybackSettings(
                offlineMode = false,
                wifiOnlyDownloads = true,
            ),
        )

        composeRule.setContent {
            AppleMusicTheme(themeMode = AmThemeMode.LIGHT) {
                DownloadsScreen(
                    activeServerId = ServerId("srv-1"),
                    downloads = persistentListOf(),
                    storageStats = StorageStatsSnapshot(),
                    playbackSettings = settings,
                    onBack = {},
                    onSetOfflineMode = { settings = settings.copy(offlineMode = it) },
                    onSetWifiOnlyDownloads = { settings = settings.copy(wifiOnlyDownloads = it) },
                    onSetOfflineQuality = {},
                    onUpdateCacheQuotaMb = {},
                    onClearStreamCache = {},
                    onPauseDownload = { _, _ -> },
                    onResumeDownload = { _, _ -> },
                    onRetryDownload = { _, _ -> },
                    onDeleteDownload = { _, _ -> },
                    onDeleteAllDownloads = {},
                )
            }
        }

        // Exactly two Switch semantic nodes exist (whole-row toggleables; inner Switch visuals cleared).
        composeRule
            .onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            .assertCountEquals(2)

        // 1. Pure Offline Mode whole-row switch
        val offlineRow = composeRule.onNodeWithTag("downloads_offline_mode_switch")
        offlineRow
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            .assertIsToggleable()
            .assertIsOff()
        val offlineTexts = offlineRow.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text).orEmpty()
        assertTrue(
            "Expected merged offline row text to include '纯离线模式', got $offlineTexts",
            offlineTexts.any { it.text == "纯离线模式" },
        )
        offlineRow.performClick()
        composeRule.waitForIdle()
        offlineRow.assertIsOn()

        // 2. Wi-Fi Only Downloads whole-row switch
        val wifiRow = composeRule.onNodeWithTag("downloads_wifi_only_switch")
        wifiRow
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            .assertIsToggleable()
            .assertIsOn()
        val wifiTexts = wifiRow.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text).orEmpty()
        assertTrue(
            "Expected merged Wi-Fi row text to include '仅在 Wi-Fi 下下载', got $wifiTexts",
            wifiTexts.any { it.text == "仅在 Wi-Fi 下下载" },
        )
        wifiRow.performClick()
        composeRule.waitForIdle()
        wifiRow.assertIsOff()
    }

    private fun collectContentDescriptions(node: SemanticsNode): List<String> {
        val result = mutableListOf<String>()
        node.config.getOrNull(SemanticsProperties.ContentDescription)?.let(result::addAll)
        node.children.forEach { child ->
            result.addAll(collectContentDescriptions(child))
        }
        return result
    }
}
