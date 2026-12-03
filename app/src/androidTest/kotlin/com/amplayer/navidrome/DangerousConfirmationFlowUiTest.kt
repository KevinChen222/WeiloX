package com.amplayer.navidrome

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.amplayer.navidrome.core.database.DownloadStatus
import com.amplayer.navidrome.core.database.OfflineDownloadRecord
import com.amplayer.navidrome.core.designsystem.theme.AmThemeMode
import com.amplayer.navidrome.core.designsystem.theme.AppleMusicTheme
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.local.LocalFolderScanStatus
import com.amplayer.navidrome.local.LocalFolderStats
import com.amplayer.navidrome.ui.ServerConfirmation
import com.amplayer.navidrome.ui.ServerConfirmationHost
import com.amplayer.navidrome.ui.ServerFormUiState
import com.amplayer.navidrome.ui.ServerManagementScreen
import com.amplayer.navidrome.ui.SettingsCenterScreen
import com.amplayer.navidrome.ui.downloads.DownloadItemUi
import com.amplayer.navidrome.ui.downloads.DownloadsScreen
import com.amplayer.navidrome.ui.downloads.StorageStatsSnapshot
import com.amplayer.navidrome.ui.local.ConfirmedLocalFolderRemoval
import com.amplayer.navidrome.ui.local.LocalFolderManagerCard
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Verifies Round 3 (R3-3) unified single-step dangerous confirmation flows across all 4 entry points:
 * 1. Settings -> Remove current music source (no duplicate AlertDialog, underlying semantics blocked)
 * 2. Local folder manager -> Remove folder (no duplicate AlertDialog, no premature 5s timeout error)
 * 3. Server management -> Delete server
 * 4. Downloads -> Clear all permanent offline tracks (local-only notice)
 *
 * Each entry point checks Cancel button, System Back, outside dismiss, busy `isSubmitting` disable,
 * and rapid double-tap confirm executing strictly once.
 */
@RunWith(AndroidJUnit4::class)
class DangerousConfirmationFlowUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun settingsRemoveMusicSourceUsesSingleConfirmationAndBlocksUnderlyingSemantics() {
        val activeServer = ServerConfig(
            id = ServerId("srv-settings"),
            name = "Home Navidrome",
            primaryUrl = "https://music.example.com",
            username = "alice",
        )
        var pendingSignOut by mutableStateOf(false)
        var isSubmitting by mutableStateOf(false)
        var confirmedCount = 0
        var settingsBackCount = 0

        composeRule.setContent {
            AppleMusicTheme(themeMode = AmThemeMode.LIGHT) {
                val backdrop = rememberLiquidBackdrop()
                ServerConfirmationHost(
                    modifier = Modifier.fillMaxSize(),
                    confirmation = if (pendingSignOut) ServerConfirmation.deleteLibrary(activeServer.name) else null,
                    backdrop = backdrop,
                    isSubmitting = isSubmitting,
                    onDismiss = { pendingSignOut = false },
                    onConfirm = {
                        pendingSignOut = false
                        confirmedCount += 1
                    },
                ) { confirmationVisible ->
                    SettingsCenterScreen(
                        activeServer = activeServer,
                        serverCount = 1,
                        themeMode = AmThemeMode.LIGHT,
                        playbackSettings = PlaybackSettings(),
                        onBack = { settingsBackCount += 1 },
                        onSelectThemeMode = {},
                        fontSection = {},
                        onUpdateWifiProfile = {},
                        onUpdateCellularProfile = {},
                        onUpdateReplayGainMode = {},
                        onUpdateReplayGainPreAmpDb = {},
                        onUpdateCrossfadeDurationSec = {},
                        onOpenServerManager = {},
                        onOpenLicenses = {},
                        onSignOut = { pendingSignOut = true },
                        backupSection = {},
                        modifier = Modifier.liquidGlassSource(backdrop, enabled = confirmationVisible),
                    )
                }
            }
        }

        fun openLogoutConfirmation() {
            composeRule.onNodeWithTag("settings_center_list").performScrollToKey("settings_sign_out")
            composeRule.onNodeWithTag("settings_logout_button").performClick()
            // Zero duplicate local AlertDialog: unified liquid confirmation opens directly.
            assertTrue(
                composeRule.onAllNodesWithText("移除当前音乐来源？").fetchSemanticsNodes().isEmpty(),
            )
            composeRule.onNodeWithTag("server_delete_confirmation").assertIsDisplayed()
            composeRule.onNodeWithTag("server_delete_warning").assertTextContains(activeServer.name, substring = true)
            // Underlying Settings controls are hidden from TalkBack while confirmation overlay is active.
            composeRule.onNodeWithTag("settings_done_button").assertDoesNotExist()
            composeRule.onNodeWithTag("settings_logout_button").assertDoesNotExist()
        }

        // 1. Cancel button leaves data untouched and restores underlying semantics.
        openLogoutConfirmation()
        composeRule.onNodeWithTag("server_delete_cancel").performClick()
        composeRule.onNodeWithTag("server_delete_confirmation").assertDoesNotExist()
        composeRule.onNodeWithTag("settings_done_button").assertIsDisplayed()
        composeRule.runOnIdle {
            assertEquals(0, confirmedCount)
            assertEquals(0, settingsBackCount)
        }

        // 2. System Back dismisses only the confirmation overlay without invoking Settings onBack.
        openLogoutConfirmation()
        composeRule.runOnUiThread {
            composeRule.activity.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.onNodeWithTag("server_delete_confirmation").assertDoesNotExist()
        composeRule.runOnIdle {
            assertEquals(0, confirmedCount)
            assertEquals(0, settingsBackCount)
        }

        // 3. Outside scrim click dismisses safely without mutating data.
        openLogoutConfirmation()
        composeRule.onNodeWithTag("server_delete_outside")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithTag("server_delete_confirmation").assertDoesNotExist()
        composeRule.runOnIdle { assertEquals(0, confirmedCount) }

        // 4. In-flight isSubmitting disables confirm; rapid double-tap once enabled fires strictly once.
        openLogoutConfirmation()
        composeRule.runOnIdle { isSubmitting = true }
        composeRule.onNodeWithTag("server_delete_confirm").assertIsNotEnabled()
        composeRule.runOnIdle { isSubmitting = false }
        composeRule.onNodeWithTag("server_delete_confirm").assertIsEnabled()

        composeRule.onNodeWithTag("server_delete_confirm").performTouchInput {
            click()
            advanceEventTime(20L)
            click()
        }
        composeRule.onNodeWithTag("server_delete_confirmation").assertDoesNotExist()
        composeRule.runOnIdle { assertEquals(1, confirmedCount) }
    }

    @Test
    fun localFolderRemovalAvoidsDoubleDialogAndSpuriousFiveSecondTimeout() {
        val folderUri = "content://com.android.externalstorage.documents/tree/primary%3AMusic"
        val folder = LocalFolderStats(
            uri = folderUri,
            displayName = "无损曲库",
            subtitlePath = "内部存储/Music/FLAC",
            enabled = true,
            songCount = 42,
            status = LocalFolderScanStatus.READY,
        )
        var folders by mutableStateOf(persistentListOf(folder))
        var pendingUri by mutableStateOf<String?>(null)
        var confirmedRemoval by mutableStateOf<ConfirmedLocalFolderRemoval?>(null)
        var nextConfirmId by mutableLongStateOf(0L)
        var removalExecutions = 0

        composeRule.setContent {
            AppleMusicTheme(themeMode = AmThemeMode.LIGHT) {
                val backdrop = rememberLiquidBackdrop()
                ServerConfirmationHost(
                    modifier = Modifier.fillMaxSize(),
                    confirmation = pendingUri?.let {
                        ServerConfirmation(
                            R.string.server_settings_delete_folder_title,
                            R.string.server_settings_delete_folder_body,
                            folder.displayName,
                        )
                    },
                    backdrop = backdrop,
                    onDismiss = { pendingUri = null },
                    onConfirm = {
                        val uri = pendingUri ?: return@ServerConfirmationHost
                        pendingUri = null
                        removalExecutions += 1
                        nextConfirmId += 1L
                        confirmedRemoval = ConfirmedLocalFolderRemoval(uri = uri, requestId = nextConfirmId)
                    },
                ) { confirmationVisible ->
                    LocalFolderManagerCard(
                        folders = folders,
                        isScanning = false,
                        onAddFolder = {},
                        onToggleFolderEnabled = { _, _ -> },
                        onRemoveFolder = { uri -> pendingUri = uri },
                        onRescan = {},
                        confirmedRemoval = confirmedRemoval,
                        modifier = Modifier.liquidGlassSource(backdrop, enabled = confirmationVisible),
                    )
                }
            }
        }

        val removeTag = "local_folder_remove_$folderUri"

        // 1. Tapping "移除此目录" opens single unified confirmation with ZERO local AlertDialog and ZERO pending timer.
        composeRule.onNodeWithTag(removeTag).performClick()
        composeRule.onNodeWithTag("local_folder_confirm_remove").assertDoesNotExist()
        composeRule.onNodeWithTag("server_delete_confirmation").assertIsDisplayed()
        composeRule.onNodeWithTag("local_folder_notice").assertDoesNotExist()

        // Wait past the 5s timeout threshold BEFORE cancelling; must NEVER trigger spurious timeout.
        composeRule.mainClock.advanceTimeBy(6_000L)
        composeRule.onNodeWithTag("server_delete_cancel").performClick()
        composeRule.onNodeWithTag("server_delete_confirmation").assertDoesNotExist()
        composeRule.mainClock.advanceTimeBy(6_000L)
        composeRule.onNodeWithTag("local_folder_notice").assertDoesNotExist()
        composeRule.onNodeWithTag(removeTag).assertIsEnabled()
        composeRule.runOnIdle {
            assertEquals(0, removalExecutions)
            assertEquals(1, folders.size)
        }

        // 2. System Back dismisses without mutating data or triggering timeout notice.
        composeRule.onNodeWithTag(removeTag).performClick()
        composeRule.onNodeWithTag("server_delete_confirmation").assertIsDisplayed()
        composeRule.runOnUiThread {
            composeRule.activity.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.onNodeWithTag("server_delete_confirmation").assertDoesNotExist()
        composeRule.mainClock.advanceTimeBy(6_000L)
        composeRule.onNodeWithTag("local_folder_notice").assertDoesNotExist()
        composeRule.runOnIdle { assertEquals(0, removalExecutions) }

        // 3. Outside dismiss cancels cleanly with zero timeout error.
        composeRule.onNodeWithTag(removeTag).performClick()
        composeRule.onNodeWithTag("server_delete_outside")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithTag("server_delete_confirmation").assertDoesNotExist()
        composeRule.mainClock.advanceTimeBy(6_000L)
        composeRule.onNodeWithTag("local_folder_notice").assertDoesNotExist()
        composeRule.runOnIdle { assertEquals(0, removalExecutions) }

        // 4. Rapid double-tap on confirm fires strictly once, enters pending only AFTER confirm, and clears when applied.
        composeRule.onNodeWithTag(removeTag).performClick()
        composeRule.onNodeWithTag("server_delete_confirm").performTouchInput {
            click()
            advanceEventTime(20L)
            click()
        }
        composeRule.onNodeWithTag("server_delete_confirmation").assertDoesNotExist()
        composeRule.runOnIdle { assertEquals(1, removalExecutions) }
        composeRule.onNodeWithTag("local_folder_notice").assertTextContains("正在等待目录更新", substring = true)

        // Simulate repository persistence completing before timeout.
        composeRule.runOnIdle { folders = persistentListOf() }
        composeRule.onNodeWithTag("local_folder_notice").assertDoesNotExist()
    }

    @Test
    fun serverManagementDeleteConfirmationHandlesCancelBackOutsideSubmittingAndDoubleTap() {
        val remote = ServerConfig(
            id = ServerId("remote-confirm-test"),
            name = "Studio Navidrome",
            primaryUrl = "https://studio.example.com",
            username = "listener",
        )
        var formState by mutableStateOf(ServerFormUiState())
        val deleted = mutableListOf<ServerId>()
        var backCount = 0

        composeRule.setContent {
            AppleMusicTheme(themeMode = AmThemeMode.LIGHT) {
                ServerManagementScreen(
                    servers = persistentListOf(remote),
                    activeServerId = remote.id,
                    formState = formState,
                    onBack = { backCount += 1 },
                    onSubmitDraft = { _, _ -> },
                    onConfirmTofuCert = {},
                    onDismissTofuCert = {},
                    onSelectServer = {},
                    onDeleteServer = { deleted += it },
                )
            }
        }

        val deleteTag = "server_delete_${remote.id.value}"

        // 1. Cancel button keeps server untouched.
        composeRule.onNodeWithTag(deleteTag).performClick()
        composeRule.onNodeWithTag("server_delete_confirmation").assertIsDisplayed()
        composeRule.onNodeWithTag("server_row_${remote.id.value}").assertDoesNotExist()
        composeRule.onNodeWithTag("server_delete_cancel").performClick()
        composeRule.onNodeWithTag("server_delete_confirmation").assertDoesNotExist()
        composeRule.runOnIdle {
            assertEquals(emptyList<ServerId>(), deleted)
            assertEquals(0, backCount)
        }

        // 2. System Back closes confirmation without triggering screen back.
        composeRule.onNodeWithTag(deleteTag).performClick()
        composeRule.onNodeWithTag("server_delete_confirmation").assertIsDisplayed()
        composeRule.runOnUiThread {
            composeRule.activity.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.onNodeWithTag("server_delete_confirmation").assertDoesNotExist()
        composeRule.runOnIdle {
            assertEquals(emptyList<ServerId>(), deleted)
            assertEquals(0, backCount)
        }

        // 3. Outside dismiss keeps server untouched.
        composeRule.onNodeWithTag(deleteTag).performClick()
        composeRule.onNodeWithTag("server_delete_outside")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithTag("server_delete_confirmation").assertDoesNotExist()
        composeRule.runOnIdle { assertEquals(emptyList<ServerId>(), deleted) }

        // 4. Busy isSubmitting disables confirm; rapid double-tap once idle executes strictly once.
        composeRule.onNodeWithTag(deleteTag).performClick()
        composeRule.runOnIdle { formState = ServerFormUiState(isSubmitting = true) }
        composeRule.onNodeWithTag("server_delete_confirm").assertIsNotEnabled()
        composeRule.runOnIdle { formState = ServerFormUiState(isSubmitting = false) }
        composeRule.onNodeWithTag("server_delete_confirm").assertIsEnabled()

        composeRule.onNodeWithTag("server_delete_confirm").performTouchInput {
            click()
            advanceEventTime(20L)
            click()
        }
        composeRule.onNodeWithTag("server_delete_confirmation").assertDoesNotExist()
        composeRule.runOnIdle { assertEquals(listOf(remote.id), deleted) }
    }

    @Test
    fun downloadsClearAllRequiresConfirmationExplainsLocalOnlyAndGuardsDoubleTap() {
        val serverId = ServerId("srv-downloads")
        val items = persistentListOf(
            DownloadItemUi(
                record = OfflineDownloadRecord(
                    serverId = serverId,
                    songId = "song-1",
                    localFilePath = "/offline/song-1.flac",
                    format = "flac",
                    status = DownloadStatus.COMPLETED,
                    bytesDownloaded = 24_000_000L,
                    totalBytes = 24_000_000L,
                ),
                title = "Nocturne in E-flat",
                artistName = "Studio Trio",
                albumTitle = "Night Sessions",
            ),
            DownloadItemUi(
                record = OfflineDownloadRecord(
                    serverId = serverId,
                    songId = "song-2",
                    localFilePath = "/offline/song-2.flac",
                    format = "flac",
                    status = DownloadStatus.COMPLETED,
                    bytesDownloaded = 18_000_000L,
                    totalBytes = 18_000_000L,
                ),
                title = "Dawn Prelude",
                artistName = "Studio Trio",
                albumTitle = "Night Sessions",
            ),
        )
        var isClearing by mutableStateOf(false)
        val clearCalls = mutableListOf<ServerId>()
        var backCalls = 0

        composeRule.setContent {
            AppleMusicTheme(themeMode = AmThemeMode.LIGHT) {
                DownloadsScreen(
                    activeServerId = serverId,
                    downloads = items,
                    storageStats = StorageStatsSnapshot(offlineDownloadsBytes = 42_000_000L),
                    playbackSettings = PlaybackSettings(),
                    onBack = { backCalls += 1 },
                    onSetOfflineMode = {},
                    onSetWifiOnlyDownloads = {},
                    onSetOfflineQuality = {},
                    onUpdateCacheQuotaMb = {},
                    onClearStreamCache = {},
                    onPauseDownload = { _, _ -> },
                    onResumeDownload = { _, _ -> },
                    onRetryDownload = { _, _ -> },
                    onDeleteDownload = { _, _ -> },
                    onDeleteAllDownloads = { clearCalls += it },
                    isClearingAllDownloads = isClearing,
                )
            }
        }

        fun openClearAllConfirmation() {
            composeRule.onNodeWithTag("downloads_list").performScrollToKey("downloads_queue_header")
            composeRule.onNodeWithTag("downloads_clear_all_button").performClick()
            composeRule.onNodeWithTag("server_delete_confirmation").assertIsDisplayed()
            composeRule.onNodeWithTag("server_delete_warning").assert(
                hasText("仅删除本机离线文件", substring = true) and
                    hasText("不会影响服务器上的原始文件", substring = true),
            )
            composeRule.onNodeWithTag("downloads_back").assertDoesNotExist()
        }

        // 1. Cancel button leaves downloads untouched.
        openClearAllConfirmation()
        composeRule.onNodeWithTag("server_delete_cancel").performClick()
        composeRule.onNodeWithTag("server_delete_confirmation").assertDoesNotExist()
        composeRule.runOnIdle {
            assertEquals(emptyList<ServerId>(), clearCalls)
            assertEquals(0, backCalls)
        }

        // 2. System Back dismisses only the confirmation overlay without exiting DownloadsScreen.
        openClearAllConfirmation()
        composeRule.runOnUiThread {
            composeRule.activity.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.onNodeWithTag("server_delete_confirmation").assertDoesNotExist()
        composeRule.runOnIdle {
            assertEquals(emptyList<ServerId>(), clearCalls)
            assertEquals(0, backCalls)
        }

        // 3. Outside dismiss cancels safely.
        openClearAllConfirmation()
        composeRule.onNodeWithTag("server_delete_outside")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithTag("server_delete_confirmation").assertDoesNotExist()
        composeRule.runOnIdle { assertEquals(emptyList<ServerId>(), clearCalls) }

        // 4. Busy isClearing disables confirm; rapid double-tap once enabled fires strictly once.
        openClearAllConfirmation()
        composeRule.runOnIdle { isClearing = true }
        composeRule.onNodeWithTag("server_delete_confirm").assertIsNotEnabled()
        composeRule.runOnIdle { isClearing = false }
        composeRule.onNodeWithTag("server_delete_confirm").assertIsEnabled()

        composeRule.onNodeWithTag("server_delete_confirm").performTouchInput {
            click()
            advanceEventTime(20L)
            click()
        }
        composeRule.onNodeWithTag("server_delete_confirmation").assertDoesNotExist()
        composeRule.runOnIdle { assertEquals(listOf(serverId), clearCalls) }
    }
}
