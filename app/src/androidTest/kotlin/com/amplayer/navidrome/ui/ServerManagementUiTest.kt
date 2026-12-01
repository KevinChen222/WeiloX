package com.amplayer.navidrome.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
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
                onSubmitDraft = {},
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
    fun focusingCredentialBringsItIntoShortViewportAndSaveRemainsReachable() {
        composeRule.setContent {
            Box(Modifier.height(300.dp)) {
                AddServerScreen(
                    formState = ServerFormUiState(),
                    onBack = {},
                    onSubmitDraft = {},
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
}
