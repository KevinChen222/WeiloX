package com.amplayer.navidrome.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.subsonic.ServerDraft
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
    fun addServerEntryStaysAtTopAndBackRestoresListPosition() {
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
        composeRule.onNodeWithTag("add_server_button").assertIsDisplayed().performClick()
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
    fun tapSwitchesAndLongPressEditsWithoutSelecting() {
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
        val row = composeRule.onNodeWithTag("server_row_${server.id.value}")
        row.performSemanticsAction(SemanticsActions.OnLongClick)
        composeRule.onNodeWithTag("server_name_input").assertTextContains(server.name)
        composeRule.onNodeWithTag("server_secret_input").assertTextContains("")
        composeRule.runOnIdle { assertEquals(emptyList<ServerId>(), selected) }
        composeRule.onNodeWithTag("add_server_back_button").performClick()
        row.performClick()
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
            val delete = composeRule.onNodeWithTag("server_delete_${server.id.value}")
            delete.performClick()
            composeRule.onNodeWithTag("server_delete_confirmation").assertIsDisplayed()
            composeRule.onNodeWithTag("server_delete_warning").assertTextContains(server.name, substring = true)
            composeRule.onNodeWithTag("server_delete_warning").assert(
                hasText("不可恢复", substring = true) or hasText("cannot be undone", substring = true),
            )
            composeRule.onNodeWithTag("server_delete_confirm").assert(
                hasText("确认删除") or hasText("Confirm Delete"),
            )
            composeRule.runOnIdle { assertEquals(false, server.id in deleted) }
            composeRule.onNodeWithTag("server_delete_cancel").performClick()
            composeRule.onNodeWithTag("server_delete_confirmation").assertDoesNotExist()
            composeRule.runOnIdle { assertEquals(false, server.id in deleted) }
            delete.performClick()
            composeRule.onNodeWithTag("server_delete_confirm").performClick()
            composeRule.runOnIdle { assertEquals(true, server.id in deleted) }
        }
    }

    @Test
    fun editTestsWithoutSavingAndKeepsOnlyConfirmedFallbackChanges() {
        val server = sampleServer().copy(fallbackUrls = listOf("https://backup.example.com"))
        val tested = mutableListOf<ServerDraft>()
        val saved = mutableListOf<Pair<ServerDraft, ServerMusicFolderSelection?>>()
        composeRule.setContent {
            AddServerScreen(
                formState = ServerFormUiState(musicFolders = persistentListOf(MusicFolder("jazz", server.id, "Jazz"))),
                server = server,
                onBack = {},
                onSubmitDraft = { draft, folder -> saved += draft to folder },
                onTestDraft = { tested += it },
                onConfirmTofuCert = {},
                onDismissTofuCert = {},
            )
        }
        val firstFallback = composeRule.onNodeWithTag("server_fallback_url_input_0")
        firstFallback.performScrollTo().performTextReplacement("")
        composeRule.onNodeWithTag("server_save_button").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("server_test_button").performScrollTo().assertIsNotEnabled()
        firstFallback.performScrollTo().performTextReplacement(server.fallbackUrls.single())

        composeRule.onNodeWithTag("server_add_fallback_button").performScrollTo().performClick()
        composeRule.onNodeWithTag("server_fallback_url_input_1").performScrollTo()
            .performTextReplacement("https://alternate.example.com")
        val remove = composeRule.onNodeWithTag("server_remove_fallback_0")
        remove.performScrollTo().performClick()
        composeRule.onNodeWithTag("server_delete_cancel").performClick()
        composeRule.onNodeWithTag("server_fallback_url_input_0").assertTextContains("https://backup.example.com")
        remove.performClick()
        composeRule.onNodeWithTag("server_delete_confirm").performClick()
        composeRule.onNodeWithTag("server_fallback_url_input_1").assertDoesNotExist()
        composeRule.onNodeWithTag("server_auth_api_key").performScrollTo().performClick()
        composeRule.onNodeWithTag("server_secret_input").performScrollTo().performTextReplacement("test-key")
        composeRule.onNodeWithTag("server_allow_http_toggle").performScrollTo().performClick()
        composeRule.onNodeWithTag("server_music_folder_jazz").performScrollTo().performClick()
        composeRule.onNodeWithTag("server_test_button").performScrollTo().performClick()
        composeRule.runOnIdle {
            assertEquals(emptyList<Pair<ServerDraft, ServerMusicFolderSelection?>>(), saved)
            assertEquals(server.id, tested.single().id)
            assertEquals(listOf("https://alternate.example.com"), tested.single().fallbackUrls)
            assertEquals(AuthMode.OPEN_SUBSONIC_API_KEY, tested.single().authMode)
            assertEquals(true, tested.single().allowInsecureHttp)
        }
        composeRule.onNodeWithTag("server_save_button").performScrollTo().performClick()
        composeRule.runOnIdle { assertEquals(tested.single() to ServerMusicFolderSelection("jazz"), saved.single()) }
    }

    private fun sampleServer() = ServerConfig(
        id = ServerId("remote-test"),
        name = "Test Server",
        primaryUrl = "https://music.example.com",
        username = "listener",
    )

    @Test
    fun focusingCredentialBringsItIntoShortViewportAndSaveRemainsReachable() {
        composeRule.setContent {
            Box(
                Modifier
                    .height(300.dp)
                    .consumeWindowInsets(WindowInsets.systemBars.union(WindowInsets.ime)),
            ) {
                AddServerScreen(
                    formState = ServerFormUiState(),
                    onBack = {},
                    onSubmitDraft = { _, _ -> },
                    onConfirmTofuCert = {},
                    onDismissTofuCert = {},
                )
            }
        }

        val credential = composeRule.onNodeWithTag("server_secret_input")
        credential.assertIsNotDisplayed()
        credential.performSemanticsAction(SemanticsActions.RequestFocus) { requestFocus ->
            check(requestFocus())
        }
        credential.assertIsFocused().assertIsDisplayed()
        composeRule.onNodeWithTag("server_save_button").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun switchingAuthModeUpdatesSegmentedSelectionClearsSecretAndDismissesStaleError() {
        composeRule.setContent {
            AddServerScreen(
                formState = ServerFormUiState(errorMessage = "Authentication failed"),
                onBack = {},
                onSubmitDraft = { _, _ -> },
                onConfirmTofuCert = {},
                onDismissTofuCert = {},
            )
        }

        composeRule.onNodeWithTag("server_error_message").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("server_auth_password").performScrollTo().assertIsSelected()
        composeRule.onNodeWithTag("server_auth_api_key").performScrollTo().assertIsNotSelected()
        composeRule.onNodeWithTag("server_secret_input").performScrollTo().performTextReplacement("stale-password")
        composeRule.onNodeWithTag("server_error_message").assertDoesNotExist()

        composeRule.onNodeWithTag("server_auth_api_key").performScrollTo().performClick()
        composeRule.onNodeWithTag("server_auth_api_key").assertIsSelected()
        composeRule.onNodeWithTag("server_auth_password").assertIsNotSelected()
        composeRule.onNodeWithTag("server_secret_input").performScrollTo().assertTextContains("")
    }

    @Test
    fun submittingStateLocksAllAddServerFormControls() {
        composeRule.setContent {
            AddServerScreen(
                formState = ServerFormUiState(isSubmitting = true),
                onBack = {},
                onSubmitDraft = { _, _ -> },
                onConfirmTofuCert = {},
                onDismissTofuCert = {},
            )
        }

        composeRule.onNodeWithTag("server_name_input").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("server_url_input").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("server_username_input").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("server_auth_password").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("server_auth_api_key").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("server_secret_input").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("server_allow_http_toggle").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("server_test_button").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("server_save_button").performScrollTo().assertIsNotEnabled()
    }
}
