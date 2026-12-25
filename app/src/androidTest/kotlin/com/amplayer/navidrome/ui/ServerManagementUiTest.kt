package com.amplayer.navidrome.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.source.InstalledPluginPackage
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ServerManagementUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun addSourceEntryStaysAtTopAndBackRestoresListPosition() {
        val listState = LazyListState()
        var exits = 0
        val servers = List(25) { index ->
            ServerConfig(
                id = ServerId("server-$index"),
                name = "Server $index",
                primaryUrl = "https://music.example.com",
                username = "listener",
            )
        }.toImmutableList()
        composeRule.setContent {
            ServerManagementScreen(
                servers = servers,
                activeServerId = null,
                formState = ServerFormUiState(),
                onBack = { exits++ },
                onSubmitDraft = { _, _, _, _ -> },
                onConfirmTofuCert = {},
                onDismissTofuCert = {},
                onSelectServer = {},
                onDeleteServer = {},
                listState = listState,
            )
        }

        val list = composeRule.onNodeWithTag("server_management_list")
        list.performScrollToKey("server-12")
        val savedPosition = composeRule.runOnIdle {
            listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset
        }

        // Top floating Add Source action stays pinned above the scrolled list.
        composeRule.onNodeWithTag("add_source_button").assertIsDisplayed()

        // Opening a source detail sub-page and navigating back preserves list scroll position.
        composeRule.onNodeWithTag("server_row_server-12").performClick()
        composeRule.onNodeWithTag("add_server_screen").assertIsDisplayed()
        list.assertDoesNotExist()

        composeRule.onNodeWithTag("add_server_back_button").performClick()
        list.assertIsDisplayed()
        composeRule.runOnIdle {
            assertEquals(savedPosition, listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset)
            assertEquals(0, exits)
        }
        composeRule.onNodeWithTag("server_back_button").performClick()
        composeRule.runOnIdle { assertEquals(1, exits) }
    }

    @Test
    fun tapRowOpensReadOnlyLegacyViewAndSwitchButtonSelectsServer() {
        val server = sampleServer()
        val selected = mutableListOf<ServerId>()
        composeRule.setContent {
            ServerManagementScreen(
                servers = persistentListOf(server),
                activeServerId = null,
                formState = ServerFormUiState(),
                onBack = {},
                onSubmitDraft = { _, _, _, _ -> },
                onConfirmTofuCert = {},
                onDismissTofuCert = {},
                onSelectServer = { selected += it },
                onDeleteServer = {},
            )
        }
        composeRule.onNodeWithTag("server_row_${server.id.value}").performClick()
        composeRule.onNodeWithTag("add_server_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("server_edit_delete_button").performScrollTo().assertIsDisplayed()
        composeRule.runOnIdle { assertEquals(emptyList<ServerId>(), selected) }

        composeRule.onNodeWithTag("add_server_back_button").performClick()
        composeRule.onNodeWithTag("server_switch_${server.id.value}").performClick()
        composeRule.runOnIdle { assertEquals(listOf(server.id), selected) }
    }

    @Test
    fun deleteRequiresNamedConfirmationForRemoteAndLocalLibraries() {
        val remote = sampleServer()
        val local = ServerConfig(
            id = ServerId("local:test"),
            name = "Local Test Music",
            primaryUrl = "content://example.test/tree/music",
            username = "local",
            kind = ServerKind.LOCAL_FOLDER,
        )
        val deleted = mutableListOf<ServerId>()
        composeRule.setContent {
            ServerManagementScreen(
                servers = persistentListOf(remote, local),
                activeServerId = remote.id,
                formState = ServerFormUiState(),
                onBack = {},
                onSubmitDraft = { _, _, _, _ -> },
                onConfirmTofuCert = {},
                onDismissTofuCert = {},
                onSelectServer = {},
                onDeleteServer = { deleted += it },
            )
        }
        for (server in listOf(remote, local)) {
            composeRule.onNodeWithTag("server_row_${server.id.value}").performClick()
            val delete = composeRule.onNodeWithTag("server_edit_delete_button").performScrollTo()
            delete.performClick()
            val dialog = composeRule.onNodeWithTag("server_delete_confirmation").assertIsDisplayed()
            dialog.assert(hasAnyDescendant(hasText(server.name, substring = true)))
            dialog.assert(
                hasAnyDescendant(hasText("不可恢复", substring = true)) or
                    hasAnyDescendant(hasText("cannot be undone", substring = true)),
            )
            val confirmButton = composeRule.onNode(
                hasAnyDescendant(hasText("确认删除") or hasText("Confirm Delete")) and
                    SemanticsMatcher.keyIsDefined(SemanticsActions.OnLongClick),
            ).assertIsDisplayed()
            val cancelButton = composeRule.onNode(
                hasText("取消") or hasText("Cancel"),
            ).assertIsDisplayed()
            composeRule.runOnIdle { assertEquals(false, server.id in deleted) }

            cancelButton.performClick()
            composeRule.onNodeWithTag("server_delete_confirmation").assertDoesNotExist()
            composeRule.runOnIdle { assertEquals(false, server.id in deleted) }

            delete.performClick()
            composeRule.onNodeWithTag("server_delete_confirmation").assertIsDisplayed()
            composeRule.onNode(
                hasAnyDescendant(hasText("确认删除") or hasText("Confirm Delete")) and
                    SemanticsMatcher.keyIsDefined(SemanticsActions.OnLongClick),
            ).performSemanticsAction(SemanticsActions.OnLongClick)
            composeRule.waitForIdle()
            composeRule.runOnIdle { assertEquals(true, server.id in deleted) }

            // Return to list after confirming deletion in detail view.
            val backTag = if (server.isLocalFolder) "local_source_back_button" else "add_server_back_button"
            if (composeRule.onAllNodes(hasTestTag(backTag)).fetchSemanticsNodes().isNotEmpty()) {
                composeRule.onNodeWithTag(backTag).performClick()
            }
        }
    }

    @Test
    fun addServerScreenDispatchesLocalFolderPluginImportAndMultiInstanceCallbacks() {
        var localClicks = 0
        var fileClicks = 0
        var urlClicks = 0
        val instancePkgClicks = mutableListOf<String>()
        val navidromePkg = InstalledPluginPackage(
            packageId = "weilox.navidrome",
            name = "Navidrome",
            version = "1.0.0",
            supportsMultiInstance = true,
        )
        composeRule.setContent {
            AddServerScreen(
                formState = ServerFormUiState(),
                onBack = {},
                onAddLocalFolder = { localClicks++ },
                onImportPluginFile = { fileClicks++ },
                onImportPluginUrl = { urlClicks++ },
                multiInstancePackages = persistentListOf(navidromePkg),
                onAddPluginInstance = { instancePkgClicks += it.packageId },
            )
        }

        composeRule.onNodeWithTag("add_server_local_folder_row").performScrollTo().performClick()
        composeRule.onNodeWithTag("add_server_plugin_instance_weilox.navidrome").performScrollTo().performClick()
        composeRule.onNodeWithTag("add_server_import_plugin_file_row").performScrollTo().performClick()
        composeRule.onNodeWithTag("add_server_import_plugin_url_row").performScrollTo().performClick()

        composeRule.runOnIdle {
            assertEquals(1, localClicks)
            assertEquals(listOf("weilox.navidrome"), instancePkgClicks)
            assertEquals(1, fileClicks)
            assertEquals(1, urlClicks)
        }
    }

    @Test
    fun legacyServerScreenIsReadOnlyAndRequiresConfirmationBeforeDeletion() {
        val server = sampleServer()
        var deleted = 0
        composeRule.setContent {
            AddServerScreen(
                formState = ServerFormUiState(),
                server = server,
                onBack = {},
                onDelete = { deleted++ },
            )
        }

        val delete = composeRule.onNodeWithTag("server_edit_delete_button").performScrollTo()
        delete.performClick()
        composeRule.onNodeWithTag("server_delete_confirmation").assertIsDisplayed()
        composeRule.onNode(hasText("取消") or hasText("Cancel")).performClick()
        composeRule.runOnIdle { assertEquals(0, deleted) }

        delete.performClick()
        composeRule.onNodeWithTag("server_delete_confirmation").assertIsDisplayed()
        composeRule.onNode(
            hasAnyDescendant(hasText("确认删除") or hasText("Confirm Delete")) and
                SemanticsMatcher.keyIsDefined(SemanticsActions.OnLongClick),
        ).performSemanticsAction(SemanticsActions.OnLongClick)
        composeRule.waitForIdle()
        composeRule.runOnIdle { assertEquals(1, deleted) }
    }

    @Test
    fun submittingStateLocksAllAddServerControls() {
        composeRule.setContent {
            AddServerScreen(
                formState = ServerFormUiState(isSubmitting = true),
                onBack = {},
            )
        }

        composeRule.onNodeWithTag("add_server_local_folder_row").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("add_server_import_plugin_file_row").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("add_server_import_plugin_url_row").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("add_server_back_button").assertIsNotEnabled()
    }

    private fun sampleServer() = ServerConfig(
        id = ServerId("remote-test"),
        name = "Test Server",
        primaryUrl = "https://music.example.com",
        username = "listener",
    )
}
