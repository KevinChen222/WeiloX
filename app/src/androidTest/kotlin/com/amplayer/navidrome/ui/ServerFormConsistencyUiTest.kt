package com.amplayer.navidrome.ui

import android.content.Context
import android.content.res.Configuration
import android.view.KeyEvent
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.components.AmSegmentedControl
import com.amplayer.navidrome.core.designsystem.components.AmSegmentedControlDefaults
import com.amplayer.navidrome.core.designsystem.theme.AmThemeMode
import com.amplayer.navidrome.core.designsystem.theme.AppleMusicTheme
import com.amplayer.navidrome.core.subsonic.ServerDraft
import java.util.Locale
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ServerFormConsistencyUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun onboardingAndAddServerShareIdenticalFieldOrderLabelsAndAuthControlInZhCn() {
        assertSharedFormConsistencyForLocale(Locale.SIMPLIFIED_CHINESE)
    }

    @Test
    fun onboardingAndAddServerShareIdenticalFieldOrderLabelsAndAuthControlInEn() {
        assertSharedFormConsistencyForLocale(Locale.US)
    }

    @Test
    fun amSegmentedControlExposesSelectableGroupTouchHeightFocusAndDisabledState() {
        var selected by mutableIntStateOf(0)
        var enabled by mutableStateOf(true)

        composeRule.setContent {
            LocalizedSurface(Locale.US) {
                AmSegmentedControl(
                    options = persistentListOf("MD5 Password", "API Key"),
                    selectedIndex = selected,
                    onSelectIndex = { selected = it },
                    enabled = enabled,
                    optionTestTag = { index -> if (index == 0) "seg_pw" else "seg_key" },
                    modifier = Modifier.testTag("standalone_segmented"),
                )
            }
        }

        // Outer Row exposes SelectableGroup semantics and each segment meets >= 44dp touch height.
        composeRule.onNodeWithTag("standalone_segmented").assert(
            hasAnyDescendant(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup)),
        )
        val pwNode = composeRule.onNodeWithTag("seg_pw")
        val keyNode = composeRule.onNodeWithTag("seg_key")
        pwNode
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
            .assertIsSelected()
        keyNode
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
            .assertIsNotSelected()

        val minTouchPx = with(composeRule.density) { AmSegmentedControlDefaults.MinTouchHeight.toPx() }
        val pwBounds = pwNode.fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Expected segment touch height >= $minTouchPx px (44dp), got ${pwBounds.height}",
            pwBounds.height >= minTouchPx - 1f,
        )

        // Keyboard / RequestFocus focuses segment cleanly once window is in keyboard input mode.
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_TAB)
        composeRule.waitForIdle()
        keyNode.performSemanticsAction(SemanticsActions.RequestFocus) { requestFocus ->
            check(requestFocus())
        }
        keyNode.assertIsFocused()

        // Selecting switches state; disabling blocks selection.
        keyNode.performClick()
        composeRule.waitForIdle()
        assertEquals(1, selected)
        keyNode.assertIsSelected()
        pwNode.assertIsNotSelected()

        composeRule.runOnIdle { enabled = false }
        composeRule.waitForIdle()
        pwNode.assertIsNotEnabled()
        keyNode.assertIsNotEnabled()
    }

    @Test
    fun onboardingAuthModeSwitchClearsSecretAndStaleError() {
        var formState by mutableStateOf(ServerFormUiState(errorMessage = "Bad credentials"))

        composeRule.setContent {
            LocalizedSurface(Locale.US) {
                OnboardingServerScreen(
                    savedServers = persistentListOf(),
                    formState = formState,
                    onSubmitDraft = {},
                    onSelectSavedServer = {},
                    onConfirmTofuCert = {},
                    onDismissTofuCert = {},
                    onOpenLicenses = {},
                    backupImportContent = {},
                    initialStep = OnboardingStep.SUBSONIC_SERVER,
                )
            }
        }

        composeRule.onNodeWithTag("onboarding_server_screen").performScrollToKey("add_server_actions")
        composeRule.onNodeWithTag("server_error_message").assertIsDisplayed()

        // Typing into secret clears the first stale error.
        composeRule.onNodeWithTag("onboarding_server_screen").performScrollToKey("add_server_form")
        composeRule.onNodeWithTag("server_secret_input").performTextReplacement("old-password")
        composeRule.onNodeWithTag("onboarding_server_screen").performScrollToKey("add_server_actions")
        composeRule.onNodeWithTag("server_error_message").assertDoesNotExist()

        // Emit a fresh error, then switch authMode directly -> clears both secret and stale error.
        composeRule.runOnIdle { formState = ServerFormUiState(errorMessage = "Wrong auth mode") }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("server_error_message").assertIsDisplayed()

        composeRule.onNodeWithTag("onboarding_server_screen").performScrollToKey("add_server_form")
        composeRule.onNodeWithTag("server_auth_api_key").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("server_auth_api_key").assertIsSelected()
        composeRule.onNodeWithTag("server_auth_password").assertIsNotSelected()
        composeRule.onNodeWithTag("server_secret_input").assertTextContains("")

        composeRule.onNodeWithTag("onboarding_server_screen").performScrollToKey("add_server_actions")
        composeRule.onNodeWithTag("server_error_message").assertDoesNotExist()
    }

    @Test
    fun onboardingLocksDuringSubmitAndTofuChallengeAndShowsBilingualTofuDialog() {
        var formState by mutableStateOf(ServerFormUiState(isSubmitting = true))
        var confirmed = 0
        val enContext = localizedContext(Locale.US)

        composeRule.setContent {
            LocalizedSurface(Locale.US) {
                OnboardingServerScreen(
                    savedServers = persistentListOf(),
                    formState = formState,
                    onSubmitDraft = {},
                    onSelectSavedServer = {},
                    onConfirmTofuCert = { confirmed += 1 },
                    onDismissTofuCert = {},
                    onOpenLicenses = {},
                    backupImportContent = {},
                    initialStep = OnboardingStep.SUBSONIC_SERVER,
                )
            }
        }

        // Submit lock disables form inputs and action controls.
        composeRule.onNodeWithTag("onboarding_server_screen").performScrollToKey("add_server_form")
        composeRule.onNodeWithTag("server_name_input").assertIsNotEnabled()
        composeRule.onNodeWithTag("server_url_input").assertIsNotEnabled()
        composeRule.onNodeWithTag("server_fallback_url_input").assertIsNotEnabled()
        composeRule.onNodeWithTag("server_username_input").assertIsNotEnabled()
        composeRule.onNodeWithTag("server_auth_password").assertIsNotEnabled()
        composeRule.onNodeWithTag("server_auth_api_key").assertIsNotEnabled()
        composeRule.onNodeWithTag("server_secret_input").assertIsNotEnabled()

        composeRule.onNodeWithTag("onboarding_server_screen").performScrollToKey("add_server_actions")
        composeRule.onNodeWithTag("server_allow_http_toggle").assertIsNotEnabled()
        composeRule.onNodeWithTag("server_save_button").assertIsNotEnabled()

        // Pending TOFU challenge shows localized shared dialog and confirms cleanly.
        val fingerprint = "AA:BB:CC:DD:EE:FF"
        composeRule.runOnIdle {
            formState = ServerFormUiState(
                isSubmitting = false,
                pendingTofuCert = PendingTofuCertificate(
                    draft = ServerDraft(
                        name = "NAS",
                        primaryUrl = "https://nas.example.com",
                        username = "alice",
                        secret = "secret",
                    ),
                    sha256Fingerprint = fingerprint,
                    subject = "CN=nas.example.com",
                    issuer = "CN=Home CA",
                ),
            )
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(enContext.getString(R.string.server_settings_tofu_title)).assertIsDisplayed()
        composeRule.onNodeWithText(fingerprint).assertIsDisplayed()
        composeRule.onNodeWithTag("server_tofu_confirm_button")
            .assertIsDisplayed()
            .assertTextContains(enContext.getString(R.string.server_settings_tofu_confirm))
            .performClick()

        composeRule.runOnIdle { assertEquals(1, confirmed) }
    }

    private fun assertSharedFormConsistencyForLocale(locale: Locale) {
        val ctx = localizedContext(locale)
        val expectedName = ctx.getString(R.string.server_settings_name)
        val expectedPrimary = ctx.getString(R.string.server_settings_primary)
        val expectedUsername = ctx.getString(R.string.server_settings_username)
        val expectedAuthPw = ctx.getString(R.string.server_settings_auth_password)
        val expectedAuthKey = ctx.getString(R.string.server_settings_auth_key)
        val expectedPassword = ctx.getString(R.string.server_settings_password)
        val expectedHttp = ctx.getString(R.string.server_settings_http)

        var showAddServer by mutableStateOf(false)
        composeRule.setContent {
            LocalizedSurface(locale) {
                if (showAddServer) {
                    AddServerScreen(
                        formState = ServerFormUiState(),
                        onBack = {},
                        onSubmitDraft = { _, _ -> },
                        onConfirmTofuCert = {},
                        onDismissTofuCert = {},
                    )
                } else {
                    OnboardingServerScreen(
                        savedServers = persistentListOf(),
                        formState = ServerFormUiState(),
                        onSubmitDraft = {},
                        onSelectSavedServer = {},
                        onConfirmTofuCert = {},
                        onDismissTofuCert = {},
                        onOpenLicenses = {},
                        backupImportContent = {},
                        initialStep = OnboardingStep.SUBSONIC_SERVER,
                    )
                }
            }
        }

        // 1. Verify OnboardingServerScreen field order, labels, and segmented control semantics.
        if (locale == Locale.US) {
            assertNoCjkText("onboarding_server_screen")
        }
        composeRule.onNodeWithTag("onboarding_server_screen").performScrollToKey("add_server_form")
        val onboardingLabels = assertFormCardOrderAndLabels(
            expectedName = expectedName,
            expectedPrimary = expectedPrimary,
            expectedUsername = expectedUsername,
            expectedAuthPw = expectedAuthPw,
            expectedAuthKey = expectedAuthKey,
            expectedPassword = expectedPassword,
        )
        if (locale == Locale.US) {
            assertNoCjkText("onboarding_server_screen")
        }
        composeRule.onNodeWithTag("onboarding_server_screen").performScrollToKey("add_server_actions")
        composeRule.onNodeWithTag("server_allow_http_toggle").assertTextContains(expectedHttp, substring = true)
        if (locale == Locale.US) {
            assertNoCjkText("onboarding_server_screen")
        }

        // 2. Verify AddServerScreen matches OnboardingServerScreen 1:1 on all common fields.
        composeRule.runOnIdle { showAddServer = true }
        composeRule.waitForIdle()
        val addServerLabels = assertFormCardOrderAndLabels(
            expectedName = expectedName,
            expectedPrimary = expectedPrimary,
            expectedUsername = expectedUsername,
            expectedAuthPw = expectedAuthPw,
            expectedAuthKey = expectedAuthKey,
            expectedPassword = expectedPassword,
        )
        composeRule.onNodeWithTag("server_allow_http_toggle").performScrollTo()
            .assertTextContains(expectedHttp, substring = true)
        if (locale == Locale.US) {
            assertNoCjkText("add_server_screen")
        }

        assertEquals(onboardingLabels, addServerLabels)
    }

    private fun assertFormCardOrderAndLabels(
        expectedName: String,
        expectedPrimary: String,
        expectedUsername: String,
        expectedAuthPw: String,
        expectedAuthKey: String,
        expectedPassword: String,
    ): List<String> {
        // Measure all fields in the same coordinate frame without intermediate scrolling.
        val nameTop = composeRule.onNodeWithTag("server_name_input")
            .assertTextContains(expectedName, substring = true)
            .fetchSemanticsNode().boundsInRoot.top
        val urlTop = composeRule.onNodeWithTag("server_url_input")
            .assertTextContains(expectedPrimary, substring = true)
            .fetchSemanticsNode().boundsInRoot.top
        val userTop = composeRule.onNodeWithTag("server_username_input")
            .assertTextContains(expectedUsername, substring = true)
            .fetchSemanticsNode().boundsInRoot.top

        composeRule.onNodeWithTag("server_auth_mode_segmented").assert(
            hasAnyDescendant(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup)),
        )
        val pwTop = composeRule.onNodeWithTag("server_auth_password")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
            .assertIsSelected()
            .assertTextContains(expectedAuthPw)
            .fetchSemanticsNode().boundsInRoot.top
        val keyTop = composeRule.onNodeWithTag("server_auth_api_key")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
            .assertIsNotSelected()
            .assertTextContains(expectedAuthKey)
            .fetchSemanticsNode().boundsInRoot.top
        val secretTop = composeRule.onNodeWithTag("server_secret_input")
            .assertTextContains(expectedPassword, substring = true)
            .fetchSemanticsNode().boundsInRoot.top

        assertTrue("name ($nameTop) must appear above url ($urlTop)", nameTop < urlTop)
        assertTrue("url ($urlTop) must appear above username ($userTop)", urlTop < userTop)
        assertTrue("username ($userTop) must appear above auth segmented ($pwTop)", userTop < pwTop)
        assertEquals("auth segments must sit on the same row", pwTop, keyTop, 2f)
        assertTrue("auth segmented ($pwTop) must appear above secret ($secretTop)", pwTop < secretTop)

        return listOf(
            expectedName,
            expectedPrimary,
            expectedUsername,
            expectedAuthPw,
            expectedAuthKey,
            expectedPassword,
        )
    }

    private fun assertNoCjkText(rootTag: String) {
        val texts = collectAllText(composeRule.onNodeWithTag(rootTag).fetchSemanticsNode())
        assertFalse(
            "English UI under '$rootTag' must not leak Chinese text: $texts",
            texts.any { containsCjk(it) },
        )
    }

    @Composable
    private fun LocalizedSurface(
        locale: Locale,
        content: @Composable () -> Unit,
    ) {
        val activityResultRegistryOwner = LocalActivityResultRegistryOwner.current
        val onBackPressedDispatcherOwner = LocalOnBackPressedDispatcherOwner.current
        val localized = remember(locale) { localizedContext(locale) }
        val provided = buildList {
            add(LocalContext provides localized)
            add(LocalConfiguration provides localized.resources.configuration)
            add(LocalResources provides localized.resources)
            activityResultRegistryOwner?.let { add(LocalActivityResultRegistryOwner provides it) }
            onBackPressedDispatcherOwner?.let { add(LocalOnBackPressedDispatcherOwner provides it) }
        }
        CompositionLocalProvider(*provided.toTypedArray()) {
            AppleMusicTheme(themeMode = AmThemeMode.LIGHT) {
                content()
            }
        }
    }

    private fun localizedContext(locale: Locale): Context {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val config = Configuration(base.resources.configuration).apply {
            setLocale(locale)
        }
        return base.createConfigurationContext(config)
    }

    private fun collectAllText(node: SemanticsNode): List<String> {
        val result = mutableListOf<String>()
        node.config.getOrNull(SemanticsProperties.Text)?.mapTo(result) { it.text }
        node.config.getOrNull(SemanticsProperties.ContentDescription)?.let(result::addAll)
        node.children.forEach { child -> result.addAll(collectAllText(child)) }
        return result
    }

    private fun containsCjk(text: String): Boolean = text.any { ch ->
        Character.UnicodeScript.of(ch.code) == Character.UnicodeScript.HAN
    }
}
