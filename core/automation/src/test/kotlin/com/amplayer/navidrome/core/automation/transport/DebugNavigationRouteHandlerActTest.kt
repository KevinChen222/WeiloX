package com.amplayer.navidrome.core.automation.transport

import com.amplayer.navidrome.core.automation.navigation.UiAutomationEngine
import com.amplayer.navidrome.core.automation.navigation.UiNavStepSpec
import com.amplayer.navidrome.core.automation.navigation.UiNavigationResult
import com.amplayer.navidrome.core.automation.navigation.UiVisibleElement
import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.protocol.AutomationErrorResponse
import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.automation.protocol.AutomationRequestRegistry
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleGuard
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.automation.spi.UiActionExecutionOutcome
import com.amplayer.navidrome.core.automation.spi.UiAutomationHostBridge
import com.amplayer.navidrome.core.automation.spi.UiChildrenPage
import com.amplayer.navidrome.core.automation.spi.UiHostSnapshot
import com.amplayer.navidrome.core.automation.spi.UiStepExecutionOutcome
import com.amplayer.navidrome.core.automation.spi.UiTargetInspection
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DebugNavigationRouteHandlerActTest {

    private class RecordingBridge : UiAutomationHostBridge {
        var lastTargetId: String? = null
        var lastAction: String? = null
        private var snap = UiHostSnapshot(revision = 1L, currentPage = "library.albums", currentTab = "library")

        override fun currentSnapshot(): UiHostSnapshot = snap
        override fun listVisibleElements(): List<UiVisibleElement> = emptyList()
        override suspend fun listChildren(parentId: String, params: Map<String, String>): UiChildrenPage = UiChildrenPage()
        override suspend fun executeStep(step: UiNavStepSpec): UiStepExecutionOutcome =
            UiStepExecutionOutcome(ok = true, newPage = step.to)
        override suspend fun waitForSettled(timeoutMs: Long): Boolean = true
        override suspend fun inspectTarget(targetId: String, params: Map<String, String>): UiTargetInspection =
            UiTargetInspection(found = true, visible = true, enabled = true, settled = true)

        override suspend fun executeAction(
            targetId: String,
            action: String,
            params: Map<String, String>,
        ): UiActionExecutionOutcome {
            lastTargetId = targetId
            lastAction = action
            return UiActionExecutionOutcome(ok = true, actionExecuted = true)
        }
    }

    private fun createFixture(): Triple<DebugNavigationRouteHandler, DebugProviderDispatcher, RecordingBridge> {
        val clock = MonotonicClock { 5_000L }
        val sessionManager = AdbAutomationSessionManager(clock).apply {
            startSession(setOf(AdbAutomationScope.UI_READ_NAV, AdbAutomationScope.UI_ACT))
        }
        val guard = AutomationLifecycleGuard(sessionManager, clock).apply {
            onForegroundChanged(true)
            onWindowFocusChanged(true)
        }
        val registry = AutomationRequestRegistry.createForTesting(clock, sessionManager)
        val bridge = RecordingBridge()
        val engine = UiAutomationEngine.createForTesting(sessionManager, guard, registry, bridge, clock)
        val navHandler = DebugNavigationRouteHandler(sessionManager, engine)
        val dispatcher = DebugProviderDispatcher.createForTesting(
            sessionManager = sessionManager,
            lifecycleGuard = guard,
            requestRegistry = registry,
            navigationRouteHandler = navHandler,
        )
        return Triple(navHandler, dispatcher, bridge)
    }

    @Test
    fun `handleAct falls back to extras targetId when arg is omitted and defaults blank action to click`() = runTest {
        val (navHandler, dispatcher, bridge) = createFixture()

        val directRes = navHandler.handleAct(
            target = null,
            action = "",
            extras = mapOf("targetId" to "library.albums"),
        )
        assertTrue(directRes.ok)
        assertEquals("library.albums", bridge.lastTargetId)
        assertEquals("click", bridge.lastAction)
        assertTrue(AutomationJson.decodeFromString<UiNavigationResult>(directRes.json).actionExecuted)

        // End-to-end through DebugProviderDispatcher when --arg is omitted and --extra targetId + --extra action are passed.
        val dispatched = dispatcher.dispatchCall(
            method = "act",
            arg = null,
            extras = mapOf("targetId" to "library.albums", "action" to "click"),
        )
        assertTrue(dispatched.ok)
        assertEquals("library.albums", bridge.lastTargetId)
        assertEquals("click", bridge.lastAction)
    }

    @Test
    fun `handleAct returns explicit arg hint when neither target nor extras targetId is supplied`() = runTest {
        val (navHandler, _, _) = createFixture()

        val missing = navHandler.handleAct(
            target = null,
            action = "click",
            extras = emptyMap(),
        )
        assertFalse(missing.ok)
        assertEquals(AutomationErrorCodes.BAD_REQUEST, missing.errorCode)
        val error = AutomationJson.decodeFromString<AutomationErrorResponse>(missing.json)
        assertTrue("Error message must instruct --arg <targetId>: ${error.message}", error.message.contains("--arg <targetId>"))
    }

    @Test
    fun `handleAct targetId fallback still enforces SelfElevationGuard on protected targets`() = runTest {
        val (navHandler, _, _) = createFixture()

        val blocked = navHandler.handleAct(
            target = null,
            action = "click",
            extras = mapOf("targetId" to "settings.adb_test_session"),
        )
        assertFalse(blocked.ok)
        assertEquals(AutomationErrorCodes.SELF_ELEVATION_FORBIDDEN, blocked.errorCode)
    }
}
