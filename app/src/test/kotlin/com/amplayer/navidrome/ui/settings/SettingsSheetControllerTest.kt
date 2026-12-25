package com.amplayer.navidrome.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSheetControllerTest {

    @Test
    fun openSubPageAndPopToRootUpdateNavigationStateAndActiveListState() {
        val observedPages = mutableListOf<SettingsSubPage>()
        val controller = SettingsSheetController(
            onSubPageChanged = { observedPages += it },
        )

        assertEquals(SettingsSubPage.ROOT, controller.activeSubPage)
        assertNull(controller.parentSubPage)
        assertSame(controller.rootListState, controller.activeListState())

        controller.openSubPage(SettingsSubPage.HIFI_DSP)
        assertEquals(SettingsSubPage.HIFI_DSP, controller.activeSubPage)
        assertEquals(SettingsSubPage.PLAYBACK_AUDIO, controller.parentSubPage)
        assertTrue(controller.subPageNavForward)
        assertSame(controller.hifiDspListState, controller.activeListState())

        controller.openSubPage(SettingsSubPage.CUSTOMIZATION)
        assertEquals(SettingsSubPage.CUSTOMIZATION, controller.activeSubPage)
        assertEquals(SettingsSubPage.APPEARANCE, controller.parentSubPage)
        assertTrue(controller.subPageNavForward)
        assertSame(controller.personalizationListState, controller.activeListState())

        controller.openSubPage(SettingsSubPage.ADB_TEST_SESSION)
        assertEquals(SettingsSubPage.ADB_TEST_SESSION, controller.activeSubPage)
        assertEquals(SettingsSubPage.ROOT, controller.parentSubPage)
        assertSame(controller.adbTestSessionListState, controller.activeListState())

        controller.popToRoot()
        assertEquals(SettingsSubPage.ROOT, controller.activeSubPage)
        assertNull(controller.parentSubPage)
        assertFalse(controller.subPageNavForward)
        assertSame(controller.rootListState, controller.activeListState())

        assertEquals(
            listOf(
                SettingsSubPage.HIFI_DSP,
                SettingsSubPage.CUSTOMIZATION,
                SettingsSubPage.ADB_TEST_SESSION,
                SettingsSubPage.ROOT,
            ),
            observedPages,
        )
    }

    @Test
    fun handleBackPopsStepByStepFromLevel3ToLevel2ToRootBeforeDismissingSheet() {
        val controller = SettingsSheetController()
        var dismissedCount = 0

        controller.openSubPage(SettingsSubPage.PLAYBACK_AUDIO)
        val playbackListState = controller.activeListState()
        assertEquals(listOf(SettingsSubPage.ROOT, SettingsSubPage.PLAYBACK_AUDIO), controller.backStack)

        controller.openSubPage(SettingsSubPage.HIFI_DSP)
        assertEquals(
            listOf(SettingsSubPage.ROOT, SettingsSubPage.PLAYBACK_AUDIO, SettingsSubPage.HIFI_DSP),
            controller.backStack,
        )
        assertEquals(SettingsSubPage.PLAYBACK_AUDIO, controller.parentSubPage)

        // Step 1: L3 -> L2, preserving L2 LazyListState instance
        controller.handleBack { dismissedCount += 1 }
        assertEquals(SettingsSubPage.PLAYBACK_AUDIO, controller.activeSubPage)
        assertEquals(SettingsSubPage.ROOT, controller.parentSubPage)
        assertFalse(controller.subPageNavForward)
        assertSame(playbackListState, controller.activeListState())
        assertEquals(0, dismissedCount)

        // Step 2: L2 -> L1 (ROOT), preserving rootListState instance
        controller.handleBack { dismissedCount += 1 }
        assertEquals(SettingsSubPage.ROOT, controller.activeSubPage)
        assertNull(controller.parentSubPage)
        assertFalse(controller.subPageNavForward)
        assertSame(controller.rootListState, controller.activeListState())
        assertEquals(0, dismissedCount)

        // Step 3: ROOT -> dismiss sheet
        controller.handleBack { dismissedCount += 1 }
        assertEquals(1, dismissedCount)
    }

    @Test
    fun adbChildPagesPopToAdbSessionOverviewThenRootAndEnforceProtectedFlag() {
        val controller = SettingsSheetController()
        val adbChildren = listOf(
            SettingsSubPage.ADB_PREAUTH_PERMISSIONS,
            SettingsSubPage.ADB_PLUGIN_TEST_SCOPE,
            SettingsSubPage.ADB_MCP_BRIDGE,
            SettingsSubPage.ADB_PLAYLIST_GRANTS,
        )
        for (child in adbChildren) {
            assertTrue("Expected $child to be protectedFromMutation", child.protectedFromMutation)
            assertTrue(
                "Expected $child routeId to stay under settings.adb_test_session prefix",
                child.routeId!!.startsWith("settings.adb_test_session."),
            )
            controller.openSubPage(child)
            assertEquals(
                listOf(SettingsSubPage.ROOT, SettingsSubPage.ADB_TEST_SESSION, child),
                controller.backStack,
            )
            assertTrue(controller.popBack())
            assertEquals(SettingsSubPage.ADB_TEST_SESSION, controller.activeSubPage)
            assertSame(controller.adbTestSessionListState, controller.activeListState())
            assertTrue(controller.popBack())
            assertEquals(SettingsSubPage.ROOT, controller.activeSubPage)
        }
    }

    @Test
    fun everySettingsSubPageRespectsMaxDepthThreeAndRoundTripsFromParam() {
        for (page in SettingsSubPage.entries) {
            val stack = page.canonicalStack()
            assertTrue("Stack for $page must start at ROOT", stack.first() == SettingsSubPage.ROOT)
            assertTrue("Stack for $page must end at $page", stack.last() == page)
            assertTrue("Stack depth for $page must be <= 3 (L1->L2->L3), got ${stack.size}", stack.size <= 3)
            assertEquals(
                "Round-trip failed for $page (${page.subPageParam})",
                page,
                SettingsSubPage.fromSubPageParam(page.subPageParam),
            )
            if (page.routeId != null) {
                assertEquals(
                    "Full routeId parse failed for $page (${page.routeId})",
                    page,
                    SettingsSubPage.fromSubPageParam(page.routeId),
                )
            }
        }
    }

    @Test
    fun markDismissedResetsToRootOnNextOpenWhileNonDismissReturnPreservesSubPage() {
        val controller = SettingsSheetController()
        controller.openSubPage(SettingsSubPage.HIFI_DSP)
        assertEquals(SettingsSubPage.HIFI_DSP, controller.activeSubPage)

        // Leaving temporarily (e.g., to Downloads / Licenses / Servers) does not call markDismissed()
        controller.consumePendingResetOnOpen()
        assertEquals(SettingsSubPage.HIFI_DSP, controller.activeSubPage)
        assertEquals(
            listOf(SettingsSubPage.ROOT, SettingsSubPage.PLAYBACK_AUDIO, SettingsSubPage.HIFI_DSP),
            controller.backStack,
        )

        // Full sheet dismiss defers reset until next open so exit animation stays on current page
        controller.markDismissed()
        assertEquals(SettingsSubPage.HIFI_DSP, controller.activeSubPage)

        controller.consumePendingResetOnOpen()
        assertEquals(SettingsSubPage.ROOT, controller.activeSubPage)
        assertEquals(listOf(SettingsSubPage.ROOT), controller.backStack)

        // Immediate openSubPage clears pending reset so direct automation jump is not wiped
        controller.openSubPage(SettingsSubPage.OFFLINE_STORAGE)
        controller.markDismissed()
        controller.openSubPage(SettingsSubPage.BACKUP_RESTORE)
        controller.consumePendingResetOnOpen()
        assertEquals(SettingsSubPage.BACKUP_RESTORE, controller.activeSubPage)
    }

    @Test
    fun settingsAutomationContributorPlansBackupExportAndImportThroughBackupSubPage() {
        val contributor = SettingsAutomationContributor()
        val targetRegistry = com.amplayer.navidrome.core.automation.registry.TargetRegistry.createForTesting(setOf(contributor))
        val navRegistry = com.amplayer.navidrome.core.automation.registry.NavigationRegistry.createForTesting(setOf(contributor))

        for (backupTarget in listOf("settings.backup.export", "settings.backup.import")) {
            val fromHome = com.amplayer.navidrome.core.automation.navigation.UiNavigationPlanner.plan(
                snapshot = com.amplayer.navidrome.core.automation.spi.UiHostSnapshot(
                    currentPage = "home",
                    currentTab = "home",
                ),
                targetId = backupTarget,
                targetRegistry = targetRegistry,
                navigationRegistry = navRegistry,
            )
            assertTrue("Expected $backupTarget reachable from home, got ${fromHome.blockerReason}", fromHome.reachable)
            assertEquals(
                listOf(
                    com.amplayer.navidrome.core.automation.navigation.UiNavigationPlanner.STEP_OPEN_SETTINGS,
                    com.amplayer.navidrome.core.automation.navigation.UiNavigationPlanner.STEP_OPEN_SETTINGS_SUBPAGE,
                    com.amplayer.navidrome.core.automation.navigation.UiNavigationPlanner.STEP_SCROLL_TO_TARGET,
                ),
                fromHome.steps.map { it.action },
            )
            assertEquals("settings.backup", fromHome.steps[1].to)
            assertEquals("backup", fromHome.steps[1].params["subPage"])
            assertEquals(backupTarget, fromHome.steps.last().to)

            val fromBackup = com.amplayer.navidrome.core.automation.navigation.UiNavigationPlanner.plan(
                snapshot = com.amplayer.navidrome.core.automation.spi.UiHostSnapshot(
                    currentPage = "settings.backup",
                    isSettingsOpen = true,
                    settingsSubPage = "settings.backup",
                ),
                targetId = backupTarget,
                targetRegistry = targetRegistry,
                navigationRegistry = navRegistry,
            )
            assertTrue(fromBackup.reachable)
            assertEquals(
                listOf(com.amplayer.navidrome.core.automation.navigation.UiNavigationPlanner.STEP_SCROLL_TO_TARGET),
                fromBackup.steps.map { it.action },
            )
        }
    }

    @Test
    fun adbTestSessionTargetsHaveSingleRegistrationPerPageAndStaySelfElevationProtected() {
        val adbPages = listOf(
            SettingsSubPage.ADB_TEST_SESSION,
            SettingsSubPage.ADB_PREAUTH_PERMISSIONS,
            SettingsSubPage.ADB_PLUGIN_TEST_SCOPE,
            SettingsSubPage.ADB_MCP_BRIDGE,
            SettingsSubPage.ADB_PLAYLIST_GRANTS,
        )
        val registry = com.amplayer.navidrome.automation.ui.UiAutomationRegistry()
        val rect = androidx.compose.ui.geometry.Rect(0f, 0f, 1080f, 2400f)

        // Simulate retained parent (ROOT or ADB_TEST_SESSION) + active ADB destination page:
        // Only each destination page registers its settings.adb_test_session* targetId (no entry-row collision).
        val tokens = adbPages.map { page ->
            val token = registry.nextToken()
            registry.registerTarget(
                com.amplayer.navidrome.automation.ui.RegisteredUiTarget(
                    token = token,
                    targetId = page.automationPageId,
                    role = "region",
                    label = page.name,
                    dataId = null,
                    entryId = null,
                    occurrence = null,
                    enabled = true,
                    checked = null,
                    selected = null,
                    interactive = false,
                    onClick = null,
                    onLongClick = null,
                    onSetSlider = null,
                    onInputText = null,
                    initialBoundsPx = rect,
                ),
            )
            token
        }
        try {
            for (page in adbPages) {
                val id = page.automationPageId
                val matches = registry.findTargetsById(id)
                assertEquals("Expected unambiguous single registration for $id", 1, matches.size)
                assertFalse("Expected $id to be non-interactive", matches.single().interactive)
                val guardResult = com.amplayer.navidrome.core.automation.session.SelfElevationGuard
                    .checkAction(action = "click", target = id)
                assertFalse("Expected SelfElevationGuard to block mutations on $id", guardResult.allowed)
                assertEquals(
                    com.amplayer.navidrome.core.automation.session.SelfElevationGuard.ERROR_CODE_SELF_ELEVATION_FORBIDDEN,
                    guardResult.errorCode,
                )
            }
        } finally {
            tokens.forEach(registry::unregisterTarget)
        }

        // Source-level regression guard: entry rows in SettingsHomeContent and AdbTestSessionSettingsPage
        // must never register duplicate automationTargetId for settings.adb_test_session* pages.
        val repoRoot = com.amplayer.navidrome.hygiene.KotlinHygieneScanner.resolveRepoRoot()
        val homeSource = repoRoot.resolve("app/src/main/kotlin/com/amplayer/navidrome/ui/settings/SettingsHomeContent.kt").readText()
        val adbOverviewSource = repoRoot.resolve("app/src/main/kotlin/com/amplayer/navidrome/ui/settings/AdbTestSessionSettingsPage.kt").readText()
        assertFalse(
            "SettingsHomeContent must not register duplicate automationTargetId for settings.adb_test_session",
            homeSource.contains("automationTargetId = \"settings.adb_test_session\""),
        )
        for (child in adbPages.drop(1)) {
            assertFalse(
                "AdbTestSessionSettingsPage entry row must not register duplicate automationTargetId for ${child.name}",
                adbOverviewSource.contains("automationTargetId = SettingsSubPage.${child.name}.automationPageId"),
            )
        }
    }
}
