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
}
