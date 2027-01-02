package com.amplayer.navidrome.automation.ui

import com.amplayer.navidrome.core.automation.navigation.UiNavActions
import com.amplayer.navidrome.core.automation.navigation.UiNavErrorCodes
import com.amplayer.navidrome.core.automation.navigation.UiNavigationPlanner
import com.amplayer.navidrome.core.automation.registry.NavigationRegistry
import com.amplayer.navidrome.core.automation.registry.TargetRegistry
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleGuard
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.automation.spi.UiHostSnapshot
import com.amplayer.navidrome.core.designsystem.theme.AmThemeMode
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.ui.settings.SettingsAutomationContributor
import java.lang.reflect.Proxy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsThemeModeAndBridgeAutomationTest {

    private fun fakePlaybackController(): PlaybackController {
        val state = MutableStateFlow(PlaybackUiState())
        return Proxy.newProxyInstance(
            PlaybackController::class.java.classLoader,
            arrayOf(PlaybackController::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getPlaybackState" -> state
                "getPodcastResumeCheckpoints" -> emptyFlow<Any>()
                else -> null
            }
        } as PlaybackController
    }

    @Test
    fun `SettingsAutomationContributor registers settings appearance to theme_mode edge and plans full path`() {
        val contributor = SettingsAutomationContributor()
        val edges = contributor.edges()
        val themeEdge = edges.firstOrNull { it.nodeId == SettingsAutomationContributor.TARGET_THEME_MODE }
        assertNotNull(themeEdge)
        assertEquals("settings.appearance", themeEdge!!.parentId)
        assertEquals(UiNavigationPlanner.STEP_SCROLL_TO_TARGET, themeEdge.entryAction)

        val targetRegistry = TargetRegistry.createForTesting(setOf(contributor))
        val navRegistry = NavigationRegistry.createForTesting(setOf(contributor))
        val plan = UiNavigationPlanner.plan(
            snapshot = UiHostSnapshot(revision = 1L, currentPage = "home", currentTab = "home"),
            targetId = SettingsAutomationContributor.TARGET_THEME_MODE,
            targetRegistry = targetRegistry,
            navigationRegistry = navRegistry,
        )
        assertTrue(plan.ok)
        assertTrue(plan.reachable)
        assertEquals(
            listOf(
                UiNavigationPlanner.STEP_OPEN_SETTINGS,
                UiNavigationPlanner.STEP_OPEN_SETTINGS_SUBPAGE,
                UiNavigationPlanner.STEP_SCROLL_TO_TARGET,
            ),
            plan.steps.map { it.action },
        )
        assertEquals("appearance", plan.steps[1].params["subPage"])
        assertEquals(SettingsAutomationContributor.TARGET_THEME_MODE, plan.steps[2].targetId)
    }

    @Test
    fun `themeMode inspection properties accurately report themeMode and isDarkTheme across all four modes`() {
        val darkProps = AppAutomationTouchInjector.buildThemeInspectionProperties(
            themeMode = AmThemeMode.DARK,
            systemDark = false,
            includeValue = true,
        )
        assertEquals("dark", darkProps["value"])
        assertEquals("dark", darkProps["themeMode"])
        assertEquals("true", darkProps["isDarkTheme"])

        val oledProps = AppAutomationTouchInjector.buildThemeInspectionProperties(
            themeMode = AmThemeMode.OLED_BLACK,
            systemDark = false,
            includeValue = true,
        )
        assertEquals("oled_black", oledProps["themeMode"])
        assertEquals("true", oledProps["isDarkTheme"])

        val lightProps = AppAutomationTouchInjector.buildThemeInspectionProperties(
            themeMode = AmThemeMode.LIGHT,
            systemDark = true,
            includeValue = true,
        )
        assertEquals("light", lightProps["themeMode"])
        assertEquals("false", lightProps["isDarkTheme"])

        val sysLight = AppAutomationTouchInjector.buildThemeInspectionProperties(
            themeMode = AmThemeMode.SYSTEM,
            systemDark = false,
            includeValue = false,
        )
        assertEquals("system", sysLight["themeMode"])
        assertEquals("false", sysLight["isDarkTheme"])

        val sysDark = AppAutomationTouchInjector.buildThemeInspectionProperties(
            themeMode = AmThemeMode.SYSTEM,
            systemDark = true,
            includeValue = false,
        )
        assertEquals("system", sysDark["themeMode"])
        assertEquals("true", sysDark["isDarkTheme"])
    }

    @Test
    fun `AppUiAutomationActionExecutor routes drag action to touchInjector and fails cleanly when unbound`() = runTest {
        val registry = UiAutomationRegistry()
        val playback = fakePlaybackController()
        val targetRegistry = TargetRegistry.createForTesting(setOf(SettingsAutomationContributor()))
        val stepExecutor = AppUiAutomationStepExecutor(registry, playback, uiDispatcher = Dispatchers.Unconfined)
        val scrollExecutor = AppUiAutomationScrollExecutor(registry, playback)

        val unboundExecutor = AppUiAutomationActionExecutor(
            registry = registry,
            targetRegistry = targetRegistry,
            playbackController = playback,
            stepExecutor = stepExecutor,
            scrollExecutor = scrollExecutor,
            uiDispatcher = Dispatchers.Unconfined,
            touchInjector = null,
        )
        val unboundDrag = unboundExecutor.executeAction(
            targetId = "ui.viewport",
            action = UiNavActions.DRAG,
            params = mapOf("startXFrac" to "0.5", "startYFrac" to "0.2", "endXFrac" to "0.5", "endYFrac" to "0.8"),
        )
        assertFalse(unboundDrag.ok)
        assertEquals(UiNavErrorCodes.BRIDGE_UNAVAILABLE, unboundDrag.errorCode)

        val clock = MonotonicClock { 1_000L }
        val sessionManager = AdbAutomationSessionManager(clock).apply {
            startSession(setOf(AdbAutomationScope.UI_READ_NAV, AdbAutomationScope.UI_ACT))
        }
        val guard = AutomationLifecycleGuard(sessionManager, clock).apply {
            onForegroundChanged(true)
            onWindowFocusChanged(true)
        }
        var dispatchedCount = 0
        var frameNanos = 1_000_000_000L
        val injector = AppAutomationTouchInjector(
            sessionManager = sessionManager,
            lifecycleGuard = guard,
            viewportSizeProvider = { 1080f to 2340f },
            eventDispatcher = { _, _, _, _, _ -> dispatchedCount += 1; true },
            awaitFrameNanos = {
                val cur = frameNanos
                frameNanos += 20_000_000L
                cur
            },
            uptimeMillisProvider = { 2_000L + dispatchedCount * 10L },
        )
        val boundExecutor = AppUiAutomationActionExecutor(
            registry = registry,
            targetRegistry = targetRegistry,
            playbackController = playback,
            stepExecutor = stepExecutor,
            scrollExecutor = scrollExecutor,
            uiDispatcher = Dispatchers.Unconfined,
            touchInjector = injector,
        )
        val dragOk = boundExecutor.executeAction(
            targetId = "player.controls",
            action = UiNavActions.DRAG,
            params = mapOf(
                "startXFrac" to "0.5",
                "startYFrac" to "0.25",
                "endXFrac" to "0.5",
                "endYFrac" to "0.75",
                "durationMs" to "40",
                "releaseMode" to "cancel",
            ),
        )
        assertTrue(dragOk.ok)
        assertTrue(dragOk.actionExecuted)
        assertTrue(dispatchedCount >= 4)
        assertTrue(dragOk.value?.startsWith("drag:cancel:") == true)
    }

    @Test
    fun `settings modal overlay does not occlude hifi_dsp peq controls while keeping home occluded`() {
        val registry = UiAutomationRegistry()
        assertFalse(
            isTargetOccludedByShellState(
                targetId = "hifi_dsp.peq.preamp.value",
                modalOverlay = com.amplayer.navidrome.ui.navigation.AppShellModalOverlay.SETTINGS,
                playerExpanded = false,
                activeMenuVisible = false,
                registry = registry,
            ),
        )
        assertFalse(
            isTargetOccludedByShellState(
                targetId = "hifi_dsp.peq.band.freq.value",
                modalOverlay = com.amplayer.navidrome.ui.navigation.AppShellModalOverlay.SETTINGS,
                playerExpanded = false,
                activeMenuVisible = false,
                registry = registry,
            ),
        )
        assertTrue(
            isTargetOccludedByShellState(
                targetId = "home.hero.card",
                modalOverlay = com.amplayer.navidrome.ui.navigation.AppShellModalOverlay.SETTINGS,
                playerExpanded = false,
                activeMenuVisible = false,
                registry = registry,
            ),
        )
    }
}
