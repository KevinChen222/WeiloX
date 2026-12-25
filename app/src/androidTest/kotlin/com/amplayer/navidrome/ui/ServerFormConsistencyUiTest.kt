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
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.components.AmSegmentedControl
import com.amplayer.navidrome.core.designsystem.components.AmSegmentedControlDefaults
import com.amplayer.navidrome.core.designsystem.theme.AmThemeMode
import com.amplayer.navidrome.core.designsystem.theme.AppleMusicTheme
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
    fun onboardingAndAddServerShareLocalFirstActionsInZhCn() {
        assertLocalFirstConsistencyForLocale(Locale.SIMPLIFIED_CHINESE)
    }

    @Test
    fun onboardingAndAddServerShareLocalFirstActionsInEn() {
        assertLocalFirstConsistencyForLocale(Locale.US)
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
    fun onboardingPluginImportSubStepDisplaysFileAndUrlOptionsWithoutCjkLeak() {
        val enContext = localizedContext(Locale.US)

        composeRule.setContent {
            LocalizedSurface(Locale.US) {
                OnboardingServerScreen(
                    savedServers = persistentListOf(),
                    formState = ServerFormUiState(),
                    onSubmitDraft = {},
                    onSelectSavedServer = {},
                    onConfirmTofuCert = {},
                    onDismissTofuCert = {},
                    onOpenLicenses = {},
                    backupImportContent = {},
                    initialStep = OnboardingStep.PLUGIN_IMPORT,
                )
            }
        }

        composeRule.onNodeWithTag("onboarding_plugin_import_page").assertIsDisplayed()
        composeRule.onNodeWithTag("onboarding_plugin_file_button")
            .assertIsDisplayed()
            .assertTextContains(enContext.getString(R.string.plugin_add_from_file), substring = true)
        composeRule.onNodeWithTag("onboarding_plugin_url_button")
            .assertIsDisplayed()
            .assertTextContains(enContext.getString(R.string.plugin_add_from_url), substring = true)
        assertNoCjkText("onboarding_plugin_import_page")
    }

    @Test
    fun onboardingSubmittingStateLocksPrimaryEntryActions() {
        composeRule.setContent {
            LocalizedSurface(Locale.US) {
                OnboardingServerScreen(
                    savedServers = persistentListOf(),
                    formState = ServerFormUiState(isSubmitting = true),
                    onSubmitDraft = {},
                    onSelectSavedServer = {},
                    onConfirmTofuCert = {},
                    onDismissTofuCert = {},
                    onOpenLicenses = {},
                    backupImportContent = {},
                    initialStep = OnboardingStep.HUB,
                )
            }
        }

        composeRule.onNodeWithTag("onboarding_local_folder_button").assertIsNotEnabled()
        composeRule.onNodeWithTag("onboarding_import_plugin_button").assertIsNotEnabled()
    }

    private fun assertLocalFirstConsistencyForLocale(locale: Locale) {
        val ctx = localizedContext(locale)
        val expectedLocal = ctx.getString(R.string.server_settings_add_source_local)
        val expectedPluginFile = ctx.getString(R.string.plugin_add_from_file)
        val expectedPluginUrl = ctx.getString(R.string.plugin_add_from_url)

        var showAddServer by mutableStateOf(false)
        composeRule.setContent {
            LocalizedSurface(locale) {
                if (showAddServer) {
                    AddServerScreen(
                        formState = ServerFormUiState(),
                        onBack = {},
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
                        initialStep = OnboardingStep.HUB,
                    )
                }
            }
        }

        // 1. Verify OnboardingServerScreen hub shows Local Folder as primary CTA above Plugin import.
        if (locale == Locale.US) {
            assertNoCjkText("onboarding_server_screen")
        }
        val localTop = composeRule.onNodeWithTag("onboarding_local_folder_button")
            .assertIsDisplayed()
            .fetchSemanticsNode().boundsInRoot.top
        val pluginTop = composeRule.onNodeWithTag("onboarding_import_plugin_button")
            .assertIsDisplayed()
            .fetchSemanticsNode().boundsInRoot.top
        assertTrue("Local folder CTA ($localTop) must appear above plugin import ($pluginTop)", localTop < pluginTop)

        // 2. Verify AddServerScreen presents Local Folder + Plugin File + Plugin URL with matching labels.
        composeRule.runOnIdle { showAddServer = true }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("add_server_local_folder_row")
            .performScrollTo()
            .assertTextContains(expectedLocal, substring = true)
        composeRule.onNodeWithTag("add_server_import_plugin_file_row")
            .performScrollTo()
            .assertTextContains(expectedPluginFile, substring = true)
        composeRule.onNodeWithTag("add_server_import_plugin_url_row")
            .performScrollTo()
            .assertTextContains(expectedPluginUrl, substring = true)
        if (locale == Locale.US) {
            assertNoCjkText("add_server_screen")
        }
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
