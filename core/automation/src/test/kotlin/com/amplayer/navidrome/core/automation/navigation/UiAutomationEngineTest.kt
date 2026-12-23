package com.amplayer.navidrome.core.automation.navigation

import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UiAutomationEngineTest {

    private class FakeClock(var nowMs: Long = 10_000L) : MonotonicClock {
        override fun elapsedRealtimeMillis(): Long = nowMs
    }

    private class FakeHostBridge(
        var snapshot: UiHostSnapshot = UiHostSnapshot(revision = 1L, currentPage = "home", currentTab = "home"),
    ) : UiAutomationHostBridge {
        val executedSteps = mutableListOf<UiNavStepSpec>()
        var settleCalls = 0
        var executedActionCalls = 0
        var onExecuteStep: (suspend (UiNavStepSpec) -> UiStepExecutionOutcome)? = null
        var onInspectTarget: (suspend (String, Map<String, String>) -> UiTargetInspection)? = null
        var onExecuteAction: (suspend (String, String, Map<String, String>) -> UiActionExecutionOutcome)? = null
        var visibleElements: List<UiVisibleElement> = emptyList()
        var childrenPage: UiChildrenPage = UiChildrenPage()

        override fun currentSnapshot(): UiHostSnapshot = snapshot
        override fun listVisibleElements(): List<UiVisibleElement> = visibleElements
        override suspend fun listChildren(parentId: String, params: Map<String, String>): UiChildrenPage = childrenPage

        override suspend fun executeStep(step: UiNavStepSpec): UiStepExecutionOutcome {
            executedSteps += step
            return onExecuteStep?.invoke(step) ?: UiStepExecutionOutcome(ok = true, newPage = step.to).also {
                snapshot = snapshot.copy(revision = snapshot.revision + 1L, currentPage = step.to)
            }
        }

        override suspend fun waitForSettled(timeoutMs: Long): Boolean {
            settleCalls++
            return true
        }

        override suspend fun inspectTarget(targetId: String, params: Map<String, String>): UiTargetInspection =
            onInspectTarget?.invoke(targetId, params)
                ?: UiTargetInspection(found = true, visible = true, enabled = true, settled = true, boundsDp = UiRectDp(10f, 20f, 110f, 70f))

        override suspend fun executeAction(targetId: String, action: String, params: Map<String, String>): UiActionExecutionOutcome {
            executedActionCalls++
            return onExecuteAction?.invoke(targetId, action, params)
                ?: UiActionExecutionOutcome(ok = true, actionExecuted = true, mutationCommitted = true)
        }
    }

    private fun newFixture(bridge: FakeHostBridge = FakeHostBridge()): Triple<UiAutomationEngine, AutomationLifecycleGuard, AdbAutomationSessionManager> {
        val clock = FakeClock()
        val sessionManager = AdbAutomationSessionManager(clock)
        sessionManager.startSession(setOf(AdbAutomationScope.UI_READ_NAV, AdbAutomationScope.UI_ACT))
        val guard = AutomationLifecycleGuard(sessionManager, clock)
        guard.onForegroundChanged(true)
        guard.onWindowFocusChanged(true)
        val registry = AutomationRequestRegistry.createForTesting(clock, sessionManager)
        val engine = UiAutomationEngine.createForTesting(sessionManager, guard, registry, bridge, clock)
        return Triple(engine, guard, sessionManager)
    }

    @Test
    fun `goto executes steps waits for settle strictly sets actionExecuted false and returns already_there on 0 steps`() = runTest {
        val bridge = FakeHostBridge(UiHostSnapshot(revision = 3L, currentPage = "home", currentTab = "home"))
        val (engine, _, _) = newFixture(bridge)

        val res = engine.goto("library.albums")
        assertTrue(res.ok)
        assertFalse(res.actionExecuted)
        assertEquals(UiNavStatuses.OK, res.status)
        assertEquals(UiNavStatuses.SUCCEEDED, res.navigationStatus)
        assertEquals(2, bridge.executedSteps.size)
        assertEquals(2, bridge.settleCalls)
        assertEquals("library.albums", res.page)
        assertTrue(res.visible)
        assertTrue(res.settled)

        bridge.snapshot = UiHostSnapshot(revision = 5L, currentPage = "library.albums", currentTab = "library")
        val already = engine.goto("library.albums")
        assertTrue(already.ok)
        assertFalse(already.actionExecuted)
        assertEquals(UiNavStatuses.ALREADY_THERE, already.status)
        assertTrue(already.steps.isEmpty())
    }

    @Test
    fun `goto resolves duplicate tracks via entryId then 1-based occurrence and returns ambiguous_target otherwise`() = runTest {
        val duplicates = listOf(
            UiCandidateItem(entryId = "entry-a", occurrence = 1, title = "Same Song", subtitle = "Album 1", index = 0),
            UiCandidateItem(entryId = "entry-b", occurrence = 2, title = "Same Song", subtitle = "Album 2", index = 4),
        )
        val bridge = FakeHostBridge(
            UiHostSnapshot(revision = 1L, currentPage = "library.playlist.detail", currentTab = "library", currentEntityId = "pl-1"),
        )
        bridge.onExecuteStep = { step ->
            val eid = step.params["entryId"]
            if (eid == null) {
                UiStepExecutionOutcome(ok = false, errorCode = UiNavErrorCodes.AMBIGUOUS_TARGET, candidates = duplicates)
            } else {
                UiStepExecutionOutcome(ok = true, newPage = step.to, entryId = eid)
            }
        }
        val (engine, _, _) = newFixture(bridge)

        // No entryId and no occurrence -> ambiguous_target with full candidates list, NEVER defaults to first.
        val ambiguous = engine.goto("library.playlist.track", mapOf("playlistId" to "pl-1", "title" to "Same Song"))
        assertFalse(ambiguous.ok)
        assertEquals(UiNavErrorCodes.AMBIGUOUS_TARGET, ambiguous.errorCode)
        assertEquals(2, ambiguous.candidates.size)

        // Explicit entryId resolves uniquely.
        val byEntry = engine.goto("library.playlist.track", mapOf("playlistId" to "pl-1", "title" to "Same Song", "entryId" to "entry-b"))
        assertTrue(byEntry.ok)
        assertEquals("entry-b", byEntry.entryId)
        assertFalse(byEntry.actionExecuted)

        // 1-based occurrence resolves uniquely to second entry.
        val byOccurrence = engine.goto("library.playlist.track", mapOf("playlistId" to "pl-1", "title" to "Same Song", "occurrence" to "2"))
        assertTrue(byOccurrence.ok)
        assertEquals("entry-b", byOccurrence.entryId)
    }

    @Test
    fun `act enforces SelfElevationGuard before touching UI and supports coords_only mode`() = runTest {
        val bridge = FakeHostBridge()
        val (engine, _, _) = newFixture(bridge)

        val forbidden = engine.act("settings.adb_test_session", mapOf("action" to "click"))
        assertFalse(forbidden.ok)
        assertEquals(AutomationErrorCodes.SELF_ELEVATION_FORBIDDEN, forbidden.errorCode)
        assertEquals(0, bridge.executedActionCalls)

        val coordsOnly = engine.act("player.controls", mapOf("action" to "click", "inputMode" to "coords_only"))
        assertTrue(coordsOnly.ok)
        assertFalse(coordsOnly.actionExecuted)
        assertEquals(UiExecutionMode.COORDS_RETURNED, coordsOnly.executionMode)
        assertEquals(UiRectDp(10f, 20f, 110f, 70f), coordsOnly.boundsDp)
        assertEquals(0, bridge.executedActionCalls)

        val semantic = engine.act("player.controls", mapOf("action" to "set_slider", "value" to "0.5"))
        assertTrue(semantic.ok)
        assertTrue(semantic.actionExecuted)
        assertEquals(UiExecutionMode.SEMANTIC_CALLBACK, semantic.executionMode)
        assertEquals(1, bridge.executedActionCalls)
    }

    @Test
    fun `mutex returns busy on concurrent operation and touch or session revocation cancels immediately`() = runTest {
        val stepEntered = CompletableDeferred<Unit>()
        val releaseStep = CompletableDeferred<Unit>()
        val bridge = FakeHostBridge(UiHostSnapshot(revision = 1L, currentPage = "home", currentTab = "home"))
        bridge.onExecuteStep = { step ->
            stepEntered.complete(Unit)
            releaseStep.await()
            UiStepExecutionOutcome(ok = true, newPage = step.to)
        }
        val (engine, guard, sessionManager) = newFixture(bridge)

        val firstOp = async { engine.goto("library.albums") }
        stepEntered.await()

        val busyRes = engine.goto("library.artists")
        assertFalse(busyRes.ok)
        assertEquals(UiNavErrorCodes.BUSY, busyRes.errorCode)
        assertEquals(UiNavStatuses.BUSY, busyRes.status)

        // Real user touch interrupts active navigation immediately.
        guard.onUserTouchDown()
        val interruptedRes = firstOp.await()
        assertFalse(interruptedRes.ok)
        assertEquals(UiNavStatuses.USER_INTERRUPTED, interruptedRes.navigationStatus)
        assertEquals(AutomationErrorCodes.LIFECYCLE_INTERRUPTED, interruptedRes.errorCode)

        // Session revocation cancels active navigation immediately.
        val step2Entered = CompletableDeferred<Unit>()
        bridge.onExecuteStep = {
            step2Entered.complete(Unit)
            delay(10_000L)
            UiStepExecutionOutcome(ok = true)
        }
        val secondOp = async { engine.goto("library.songs") }
        step2Entered.await()
        sessionManager.revokeSession("user_revoked")
        val revokedRes = secondOp.await()
        assertFalse(revokedRes.ok)
        assertEquals(UiNavStatuses.CANCELLED, revokedRes.navigationStatus)
        assertEquals(AutomationErrorCodes.SESSION_INACTIVE, revokedRes.errorCode)
    }

    @Test
    fun `waitFor and assertTarget evaluate live state accurately`() = runTest {
        val bridge = FakeHostBridge(UiHostSnapshot(revision = 2L, currentPage = "library.albums", currentTab = "library"))
        var inspectCount = 0
        bridge.onInspectTarget = { _, _ ->
            inspectCount++
            UiTargetInspection(
                found = true,
                visible = inspectCount >= 2,
                enabled = true,
                checked = true,
                settled = true,
                label = "Predictive Back",
            )
        }
        val (engine, _, _) = newFixture(bridge)

        val waitRes = engine.waitFor("settings.gestures.predictive_back", mapOf("condition" to "visible", "timeoutMs" to "500"))
        assertTrue(waitRes.ok)
        assertTrue(waitRes.met)

        val assertOk = engine.assertTarget(
            "settings.gestures.predictive_back",
            mapOf("visible" to "true", "checked" to "true", "label" to "Predictive Back"),
        )
        assertTrue(assertOk.ok)
        assertTrue(assertOk.okAssertion)
        assertEquals(3, assertOk.checks.size)

        val assertFail = engine.assertTarget("settings.gestures.predictive_back", mapOf("checked" to "false"))
        assertFalse(assertFail.ok)
        assertFalse(assertFail.okAssertion)
    }
}
