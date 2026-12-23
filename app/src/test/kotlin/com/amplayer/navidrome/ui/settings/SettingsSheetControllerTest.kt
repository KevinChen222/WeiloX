package com.amplayer.navidrome.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        assertSame(controller.rootListState, controller.activeListState())

        controller.openSubPage(SettingsSubPage.HIFI_DSP)
        assertEquals(SettingsSubPage.HIFI_DSP, controller.activeSubPage)
        assertTrue(controller.subPageNavForward)
        assertSame(controller.hifiDspListState, controller.activeListState())

        controller.openSubPage(SettingsSubPage.CUSTOMIZATION)
        assertEquals(SettingsSubPage.CUSTOMIZATION, controller.activeSubPage)
        assertTrue(controller.subPageNavForward)
        assertSame(controller.personalizationListState, controller.activeListState())

        controller.openSubPage(SettingsSubPage.ADB_TEST_SESSION)
        assertEquals(SettingsSubPage.ADB_TEST_SESSION, controller.activeSubPage)
        assertSame(controller.adbTestSessionListState, controller.activeListState())

        controller.popToRoot()
        assertEquals(SettingsSubPage.ROOT, controller.activeSubPage)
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
    fun handleBackPopsSubPageBeforeDismissingSheet() {
        val controller = SettingsSheetController()
        var dismissedCount = 0

        controller.openSubPage(SettingsSubPage.HIFI_DSP)
        controller.handleBack { dismissedCount += 1 }
        assertEquals(SettingsSubPage.ROOT, controller.activeSubPage)
        assertEquals(0, dismissedCount)

        controller.handleBack { dismissedCount += 1 }
        assertEquals(1, dismissedCount)
    }
}
