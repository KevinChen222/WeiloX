package com.amplayer.navidrome.core.automation.capture

import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsErrorCodes
import com.amplayer.navidrome.core.automation.navigation.UiAutomationEngine
import com.amplayer.navidrome.core.automation.navigation.UiNavStepSpec
import com.amplayer.navidrome.core.automation.navigation.UiVisibleElement
import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.protocol.AutomationRequestRegistry
import com.amplayer.navidrome.core.automation.protocol.MutationStatus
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
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class DiagnosticsSessionCoordinatorLifecycleTest {

    @get:Rule
    val tempFolder: TemporaryFolder = TemporaryFolder()

    private class FakeClock(var nowMs: Long = 10_000L) : MonotonicClock {
        override fun elapsedRealtimeMillis(): Long = nowMs
    }

    @Before
    fun setUp() {
        DiagnosticsGate.reset()
    }

    @After
    fun tearDown() {
        DiagnosticsGate.reset()
    }

    @Test
    fun `start distinguishes running aborted and finalized sessions and prepare enforces Decision 2 reuse rules`() = runTest {
        val clock = FakeClock()
        val sessionManager = AdbAutomationSessionManager(clock)
        sessionManager.startSession(
            setOf(AdbAutomationScope.UI_READ_NAV, AdbAutomationScope.DIAGNOSTICS, AdbAutomationScope.SCREENRECORD),
        )
        val guard = AutomationLifecycleGuard(sessionManager, clock).apply {
            onForegroundChanged(true)
            onWindowFocusChanged(true)
            onKeyguardLockedChanged(false)
            onInteractiveChanged(true)
        }
        val registry = AutomationRequestRegistry.createForTesting(clock, sessionManager)
        val stepGate = CompletableDeferred<Unit>()
        var blockOnStep = false
        val bridge = object : UiAutomationHostBridge {
            override fun currentSnapshot() = UiHostSnapshot(revision = 1L, currentPage = "home", currentTab = "home")
            override fun listVisibleElements() = emptyList<UiVisibleElement>()
            override suspend fun listChildren(parentId: String, params: Map<String, String>) = UiChildrenPage()
            override suspend fun executeStep(step: UiNavStepSpec): UiStepExecutionOutcome {
                if (blockOnStep) stepGate.await()
                return UiStepExecutionOutcome(ok = true, newPage = step.to)
            }
            override suspend fun waitForSettled(timeoutMs: Long) = true
            override suspend fun inspectTarget(targetId: String, params: Map<String, String>) =
                UiTargetInspection(found = true, visible = true, enabled = true, settled = true)
            override suspend fun executeAction(targetId: String, action: String, params: Map<String, String>) =
                UiActionExecutionOutcome(ok = true, actionExecuted = true)
        }
        val packager = StreamingDiagnosticsZipPackager.createForTesting(File(tempFolder.root, "diag_lc"), clock)
        val engine = UiAutomationEngine.createForTesting(sessionManager, guard, registry, bridge, clock)
        val coordinator = DiagnosticsSessionCoordinator.createForTesting(
            sessionManager = sessionManager,
            lifecycleGuard = guard,
            requestRegistry = registry,
            uiEngine = engine,
            zipPackager = packager,
            clock = clock,
            videoDependencies = VideoCaptureDependencies(screenrecordProbe = ScreenrecordAvailabilityProbe { true }),
        )

        // 1. Active PREPARED session rejects duplicate prepare with diagnostics_session_already_active.
        val prep1 = coordinator.prepare("library.albums", mapOf("capture" to "trace", "requestId" to "req-reuse-1"))
        assertTrue(prep1 is DiagnosticsPrepareOutcome.Ready)
        val dupActive = coordinator.prepare("library.albums", mapOf("capture" to "trace", "requestId" to "req-reuse-1"))
        assertTrue(dupActive is DiagnosticsPrepareOutcome.Denied)
        assertEquals(409, (dupActive as DiagnosticsPrepareOutcome.Denied).statusCode)
        assertEquals(DiagnosticsErrorCodes.SESSION_ALREADY_ACTIVE, dupActive.errorCode)

        // 2. While RUNNING, start returns diagnostics_session_already_started and prepare returns diagnostics_session_already_active.
        blockOnStep = true
        val runningStart = async { coordinator.start("req-reuse-1") }
        runCurrent()
        val startWhileRunning = coordinator.start("req-reuse-1")
        assertTrue(startWhileRunning is DiagnosticsStartOutcome.Denied)
        assertEquals(DiagnosticsErrorCodes.SESSION_ALREADY_STARTED, (startWhileRunning as DiagnosticsStartOutcome.Denied).errorCode)
        val prepWhileRunning = coordinator.prepare("library.albums", mapOf("capture" to "trace", "requestId" to "req-reuse-1"))
        assertTrue(prepWhileRunning is DiagnosticsPrepareOutcome.Denied)
        assertEquals(DiagnosticsErrorCodes.SESSION_ALREADY_ACTIVE, (prepWhileRunning as DiagnosticsPrepareOutcome.Denied).errorCode)

        // Complete the run -> FINALIZED.
        blockOnStep = false
        stepGate.complete(Unit)
        assertTrue(runningStart.await() is DiagnosticsStartOutcome.Completed)

        // 3. start() on FINALIZED returns diagnostics_session_finalized.
        val startFinalized = coordinator.start("req-reuse-1")
        assertTrue(startFinalized is DiagnosticsStartOutcome.Denied)
        assertEquals(409, (startFinalized as DiagnosticsStartOutcome.Denied).statusCode)
        assertEquals(DiagnosticsErrorCodes.SESSION_FINALIZED, startFinalized.errorCode)

        // 4. Re-prepare on FINALIZED non-committed session auto-cleans and succeeds, and start() succeeds too!
        val rePrepFinalized = coordinator.prepare("library.albums", mapOf("capture" to "trace", "requestId" to "req-reuse-1"))
        assertTrue("Expected re-prepare on finalized non-committed session to succeed: $rePrepFinalized", rePrepFinalized is DiagnosticsPrepareOutcome.Ready)
        val reStart = coordinator.start("req-reuse-1")
        assertTrue(reStart is DiagnosticsStartOutcome.Completed)

        // 5. Aborted session: start() returns diagnostics_session_aborted; re-prepare auto-cleans and succeeds.
        val prepAbort = coordinator.prepare("library.albums", mapOf("capture" to "video", "requestId" to "req-abort-1"))
        assertTrue(prepAbort is DiagnosticsPrepareOutcome.Ready)
        coordinator.cancelSession("req-abort-1", "test_abort")
        val startAborted = coordinator.start("req-abort-1")
        assertTrue(startAborted is DiagnosticsStartOutcome.Denied)
        assertEquals(409, (startAborted as DiagnosticsStartOutcome.Denied).statusCode)
        assertEquals(DiagnosticsErrorCodes.SESSION_ABORTED, startAborted.errorCode)
        val rePrepAborted = coordinator.prepare("library.albums", mapOf("capture" to "video", "requestId" to "req-abort-1"))
        assertTrue("Expected re-prepare on aborted session to succeed: $rePrepAborted", rePrepAborted is DiagnosticsPrepareOutcome.Ready)

        // 6. Finalized session whose requestRegistry entry has committedMutation == true rejects re-prepare with 409 request_conflict.
        val prepCommitted = coordinator.prepare(null, mapOf("capture" to "trace", "requestId" to "req-committed-1"))
        assertTrue(prepCommitted is DiagnosticsPrepareOutcome.Ready)
        registry.register("req-committed-1", "act:mutation")
        registry.completeSuccess("req-committed-1", """{"ok":true}""", mutationStatus = MutationStatus.COMMITTED)
        coordinator.cancelSession("req-committed-1", "done")
        val rePrepCommitted = coordinator.prepare(null, mapOf("capture" to "trace", "requestId" to "req-committed-1"))
        assertTrue(rePrepCommitted is DiagnosticsPrepareOutcome.Denied)
        assertEquals(409, (rePrepCommitted as DiagnosticsPrepareOutcome.Denied).statusCode)
        assertEquals(AutomationErrorCodes.REQUEST_CONFLICT, rePrepCommitted.errorCode)
    }

    @Test
    fun `prepare and start treat action extra as act session requiring UI_ACT and executing bridge action`() = runTest {
        assertTrue(DiagnosticsActExecution.isActSession(mapOf("method" to "act")))
        assertTrue(DiagnosticsActExecution.isActSession(mapOf("action" to "click")))
        assertTrue(!DiagnosticsActExecution.isActSession(emptyMap()))
        assertTrue(!DiagnosticsActExecution.isActSession(mapOf("action" to "   ")))

        val clock = FakeClock()
        val sessionManager = AdbAutomationSessionManager(clock)
        sessionManager.startSession(setOf(AdbAutomationScope.UI_READ_NAV, AdbAutomationScope.SCREENRECORD))
        val guard = AutomationLifecycleGuard(sessionManager, clock).apply {
            onForegroundChanged(true)
            onWindowFocusChanged(true)
            onKeyguardLockedChanged(false)
            onInteractiveChanged(true)
        }
        val registry = AutomationRequestRegistry.createForTesting(clock, sessionManager)
        var actedTarget: String? = null
        var actedAction: String? = null
        var gotoStepCount = 0
        val bridge = object : UiAutomationHostBridge {
            override fun currentSnapshot() = UiHostSnapshot(
                revision = 3L,
                currentPage = "library.album.detail",
                currentTab = "library",
                currentEntityId = "alb-1",
                activeOverlay = "library.album.detail",
            )
            override fun listVisibleElements() = emptyList<UiVisibleElement>()
            override suspend fun listChildren(parentId: String, params: Map<String, String>) = UiChildrenPage()
            override suspend fun executeStep(step: UiNavStepSpec): UiStepExecutionOutcome {
                gotoStepCount += 1
                return UiStepExecutionOutcome(ok = true, newPage = step.to)
            }
            override suspend fun waitForSettled(timeoutMs: Long) = true
            override suspend fun inspectTarget(targetId: String, params: Map<String, String>) =
                UiTargetInspection(found = true, visible = true, enabled = true, settled = true)
            override suspend fun executeAction(targetId: String, action: String, params: Map<String, String>): UiActionExecutionOutcome {
                actedTarget = targetId
                actedAction = action
                return UiActionExecutionOutcome(ok = true, actionExecuted = true, visible = true, enabled = true)
            }
        }
        val packager = StreamingDiagnosticsZipPackager.createForTesting(File(tempFolder.root, "diag_act_prep"), clock)
        val engine = UiAutomationEngine.createForTesting(sessionManager, guard, registry, bridge, clock)
        val coordinator = DiagnosticsSessionCoordinator.createForTesting(
            sessionManager = sessionManager,
            lifecycleGuard = guard,
            requestRegistry = registry,
            uiEngine = engine,
            zipPackager = packager,
            clock = clock,
            videoDependencies = VideoCaptureDependencies(screenrecordProbe = ScreenrecordAvailabilityProbe { true }),
        )

        // Missing UI_ACT must be denied even when UI_READ_NAV + SCREENRECORD are granted.
        val deniedNoActScope = coordinator.prepare(
            targetId = "library.album.detail.back",
            extras = mapOf("capture" to "video", "action" to "click", "requestId" to "req-act-vid-1"),
        )
        assertTrue(deniedNoActScope is DiagnosticsPrepareOutcome.Denied)
        assertEquals(403, (deniedNoActScope as DiagnosticsPrepareOutcome.Denied).statusCode)
        assertEquals(AutomationErrorCodes.SCOPE_DENIED, deniedNoActScope.errorCode)
        assertTrue(deniedNoActScope.message.contains("ui_act"))

        // Granting UI_ACT + SCREENRECORD (without UI_READ_NAV) allows prepare + start to execute act:click.
        sessionManager.startSession(setOf(AdbAutomationScope.UI_ACT, AdbAutomationScope.SCREENRECORD))
        val prepared = coordinator.prepare(
            targetId = "library.album.detail.back",
            extras = mapOf("capture" to "video", "action" to "click", "requestId" to "req-act-vid-2"),
        )
        assertTrue("Expected prepare with action=click to succeed: $prepared", prepared is DiagnosticsPrepareOutcome.Ready)

        val started = coordinator.start("req-act-vid-2")
        assertTrue("Expected start to complete: $started", started is DiagnosticsStartOutcome.Completed)
        assertTrue((started as DiagnosticsStartOutcome.Completed).response.ok)
        assertEquals("library.album.detail.back", actedTarget)
        assertEquals("click", actedAction)
        assertEquals(0, gotoStepCount)
    }
}
