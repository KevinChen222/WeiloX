package com.amplayer.navidrome.automation.ui

import androidx.activity.BackEventCompat
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsErrorCodes
import com.amplayer.navidrome.core.automation.navigation.UiNavActions
import com.amplayer.navidrome.core.automation.navigation.UiNavErrorCodes
import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.registry.TargetRegistry
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleGuard
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.playback.PlaybackUiState
import java.lang.reflect.Proxy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppAutomationEdgeBackInjectorTest {

    private sealed interface BackDispatchEvent {
        data class Started(val touchX: Float, val touchY: Float, val progress: Float, val swipeEdge: Int) : BackDispatchEvent
        data class Progressed(val touchX: Float, val touchY: Float, val progress: Float, val swipeEdge: Int) : BackDispatchEvent
        data object Commit : BackDispatchEvent
        data object Cancelled : BackDispatchEvent
    }

    private class RecordingBackDispatcher : SyntheticEdgeBackDispatcher {
        val events = mutableListOf<BackDispatchEvent>()

        override fun dispatchStarted(touchX: Float, touchY: Float, progress: Float, swipeEdge: Int): Boolean {
            events += BackDispatchEvent.Started(touchX, touchY, progress, swipeEdge)
            return true
        }

        override fun dispatchProgressed(touchX: Float, touchY: Float, progress: Float, swipeEdge: Int): Boolean {
            events += BackDispatchEvent.Progressed(touchX, touchY, progress, swipeEdge)
            return true
        }

        override fun dispatchCommit(): Boolean {
            events += BackDispatchEvent.Commit
            return true
        }

        override fun dispatchCancelled(): Boolean {
            events += BackDispatchEvent.Cancelled
            return true
        }
    }

    private fun newSessionAndGuard(
        scopes: Set<AdbAutomationScope> = setOf(AdbAutomationScope.UI_READ_NAV, AdbAutomationScope.UI_ACT),
        startSession: Boolean = true,
        foreground: Boolean = true,
        focused: Boolean = true,
    ): Pair<AdbAutomationSessionManager, AutomationLifecycleGuard> {
        val clock = MonotonicClock { 5_000L }
        val sessionManager = AdbAutomationSessionManager(clock)
        if (startSession) {
            sessionManager.startSession(scopes)
        }
        val guard = AutomationLifecycleGuard(sessionManager, clock)
        guard.onForegroundChanged(foreground)
        guard.onWindowFocusChanged(focused)
        return sessionManager to guard
    }

    @Test
    fun `validates edge_back default and bounded parameters`() {
        val defaults = AppAutomationEdgeBackInjector.parseEdgeBackGestureSpec(emptyMap()) as EdgeBackParseResult.Valid
        assertEquals(EdgeBackEdge.LEFT, defaults.spec.edge)
        assertEquals(EdgeBackGestureSpec.DEFAULT_START_Y_FRAC, defaults.spec.startYFrac, 1e-4f)
        assertEquals(EdgeBackGestureSpec.DEFAULT_PEAK_PROGRESS, defaults.spec.peakProgress, 1e-4f)
        assertEquals(DragGestureSpec.DEFAULT_DURATION_MS, defaults.spec.durationMs)
        assertEquals(0L, defaults.spec.holdMs)
        assertEquals(EdgeBackReleaseMode.COMMIT, defaults.spec.releaseMode)
        assertTrue(defaults.spec.settle)

        for (badParams in listOf(
            mapOf("edge" to "top"),
            mapOf("startYFrac" to "-0.1"),
            mapOf("startYFrac" to "1.1"),
            mapOf("startYFrac" to "NaN"),
            mapOf("peakProgress" to "0"),
            mapOf("peakProgress" to "1.05"),
            mapOf("durationMs" to "29"),
            mapOf("durationMs" to "3001"),
            mapOf("holdMs" to "-1"),
            mapOf("holdMs" to "1501"),
            mapOf("delayBeforeMs" to "-1"),
            mapOf("delayBeforeMs" to "5001"),
            mapOf("releaseMode" to "up"),
            mapOf("settle" to "maybe"),
        )) {
            val res = AppAutomationEdgeBackInjector.parseEdgeBackGestureSpec(badParams)
            assertTrue("Expected Invalid for $badParams", res is EdgeBackParseResult.Invalid)
            assertEquals(UiNavErrorCodes.INVALID_ARGUMENT, (res as EdgeBackParseResult.Invalid).errorCode)
        }
    }

    @Test
    fun `enforces security guard, unsupported target, and root-exit guard with zero dispatched events`() = runTest {
        val dispatcher = RecordingBackDispatcher()
        val (sessionManager, guard) = newSessionAndGuard()
        guard.enterSensitiveScreen("plugin_auth_web")

        val injector = AppAutomationEdgeBackInjector(
            sessionManager = sessionManager,
            lifecycleGuard = guard,
            viewportSizeProvider = { 1080f to 2340f },
            hasInAppBackConsumerProvider = { true },
            backDispatcher = dispatcher,
            awaitFrameNanos = { 0L },
        )

        val sensitiveRes = injector.executeEdgeBack("ui.viewport", emptyMap())
        assertFalse(sensitiveRes.ok)
        assertEquals(DiagnosticsErrorCodes.SENSITIVE_SCREEN_ACTIVE, sensitiveRes.errorCode)
        assertTrue(dispatcher.events.isEmpty())

        // Missing UI_ACT scope rejected
        val (readOnlySession, readOnlyGuard) = newSessionAndGuard(scopes = setOf(AdbAutomationScope.UI_READ_NAV))
        val readOnlyInjector = AppAutomationEdgeBackInjector(
            sessionManager = readOnlySession,
            lifecycleGuard = readOnlyGuard,
            viewportSizeProvider = { 1080f to 2340f },
            hasInAppBackConsumerProvider = { true },
            backDispatcher = dispatcher,
            awaitFrameNanos = { 0L },
        )
        val scopeDenied = readOnlyInjector.executeEdgeBack("ui.viewport", emptyMap())
        assertFalse(scopeDenied.ok)
        assertEquals(AutomationErrorCodes.SCOPE_DENIED, scopeDenied.errorCode)
        assertTrue(dispatcher.events.isEmpty())

        // Unsupported target rejected
        guard.exitSensitiveScreen("plugin_auth_web")
        val unsupported = injector.executeEdgeBack("settings.appearance", emptyMap())
        assertFalse(unsupported.ok)
        assertEquals(UiNavErrorCodes.UNSUPPORTED_ACTION, unsupported.errorCode)
        assertTrue(dispatcher.events.isEmpty())

        // Root-exit guard blocks dispatching when no in-app back consumer is active
        val rootInjector = AppAutomationEdgeBackInjector(
            sessionManager = sessionManager,
            lifecycleGuard = guard,
            viewportSizeProvider = { 1080f to 2340f },
            hasInAppBackConsumerProvider = { false },
            backDispatcher = dispatcher,
            awaitFrameNanos = { 0L },
        )
        val rootBlocked = rootInjector.executeEdgeBack("ui.viewport", emptyMap())
        assertFalse(rootBlocked.ok)
        assertEquals(UiNavErrorCodes.STEP_FAILED, rootBlocked.errorCode)
        assertTrue(dispatcher.events.isEmpty())
    }

    @Test
    fun `dispatches monotonic 120Hz predictive back commit and cancel streams for left and right edges`() = runTest {
        val (sessionManager, guard) = newSessionAndGuard()
        val dispatcher = RecordingBackDispatcher()
        var frameNanos = 1_000_000_000L
        var delayedMs = 0L

        val injector = AppAutomationEdgeBackInjector(
            sessionManager = sessionManager,
            lifecycleGuard = guard,
            viewportSizeProvider = { 1000f to 2000f },
            hasInAppBackConsumerProvider = { true },
            backDispatcher = dispatcher,
            awaitFrameNanos = {
                val cur = frameNanos
                frameNanos += 8_333_333L
                cur
            },
            delayProvider = { ms -> delayedMs += ms },
        )

        val commitRes = injector.executeEdgeBack(
            "ui.viewport",
            mapOf(
                "edge" to "left",
                "startYFrac" to "0.5",
                "peakProgress" to "0.45",
                "durationMs" to "40",
                "holdMs" to "16",
                "delayBeforeMs" to "12",
                "releaseMode" to "commit",
            ),
        )
        assertTrue(commitRes.ok)
        assertTrue(commitRes.actionExecuted)
        assertTrue(commitRes.mutationCommitted)
        assertEquals(12L, delayedMs)
        assertTrue(commitRes.value?.startsWith("edge_back:left:commit:steps=") == true)

        val started = dispatcher.events.first() as BackDispatchEvent.Started
        assertEquals(BackEventCompat.EDGE_LEFT, started.swipeEdge)
        assertEquals(10f, started.touchX, 0.1f)
        assertEquals(1000f, started.touchY, 0.1f)
        assertEquals(0f, started.progress, 1e-4f)
        assertEquals(BackDispatchEvent.Commit, dispatcher.events.last())

        val progresses = dispatcher.events.filterIsInstance<BackDispatchEvent.Progressed>()
        assertTrue(progresses.size >= 6)
        assertTrue(progresses.all { it.swipeEdge == BackEventCompat.EDGE_LEFT })
        for (i in 1 until progresses.size) {
            assertTrue(progresses[i].progress >= progresses[i - 1].progress - 1e-5f)
            assertTrue(progresses[i].touchX >= progresses[i - 1].touchX - 0.1f)
        }
        assertEquals(0.45f, progresses.last().progress, 0.01f)

        // Right-edge cancel stream
        dispatcher.events.clear()
        val cancelRes = injector.executeEdgeBack(
            "player.controls",
            mapOf(
                "edge" to "right",
                "peakProgress" to "0.35",
                "durationMs" to "32",
                "releaseMode" to "cancel",
            ),
        )
        assertTrue(cancelRes.ok)
        assertTrue(cancelRes.actionExecuted)
        assertFalse(cancelRes.mutationCommitted)
        assertTrue(cancelRes.value?.startsWith("edge_back:right:cancel:steps=") == true)
        assertEquals(BackEventCompat.EDGE_RIGHT, (dispatcher.events.first() as BackDispatchEvent.Started).swipeEdge)
        assertEquals(BackDispatchEvent.Cancelled, dispatcher.events.last())
    }

    @Test
    fun `aborts cleanly with dispatchCancelled when sensitive screen activates mid-gesture`() = runTest {
        val (sessionManager, guard) = newSessionAndGuard()
        val dispatcher = RecordingBackDispatcher()
        var frameNanos = 1_000_000_000L
        var frames = 0

        val injector = AppAutomationEdgeBackInjector(
            sessionManager = sessionManager,
            lifecycleGuard = guard,
            viewportSizeProvider = { 1080f to 2340f },
            hasInAppBackConsumerProvider = { true },
            backDispatcher = dispatcher,
            awaitFrameNanos = {
                frames += 1
                if (frames == 3) {
                    guard.enterSensitiveScreen("credential_input")
                }
                val cur = frameNanos
                frameNanos += 8_333_333L
                cur
            },
        )

        val res = injector.executeEdgeBack("ui.viewport", mapOf("durationMs" to "120"))
        assertFalse(res.ok)
        assertEquals(DiagnosticsErrorCodes.SENSITIVE_SCREEN_ACTIVE, res.errorCode)
        assertTrue(dispatcher.events.first() is BackDispatchEvent.Started)
        assertEquals(BackDispatchEvent.Cancelled, dispatcher.events.last())
    }

    @Test
    fun `AppUiAutomationActionExecutor routes edge_back to edgeBackInjectorProvider and fails cleanly when unbound`() = runTest {
        val registry = UiAutomationRegistry()
        val playback = fakePlaybackController()
        val targetRegistry = TargetRegistry.Empty
        val stepExecutor = AppUiAutomationStepExecutor(registry, playback, uiDispatcher = Dispatchers.Unconfined)
        val scrollExecutor = AppUiAutomationScrollExecutor(registry, playback)

        val unbound = AppUiAutomationActionExecutor(
            registry = registry,
            targetRegistry = targetRegistry,
            playbackController = playback,
            stepExecutor = stepExecutor,
            scrollExecutor = scrollExecutor,
            uiDispatcher = Dispatchers.Unconfined,
            edgeBackInjectorProvider = null,
        )
        val unboundRes = unbound.executeAction("ui.viewport", UiNavActions.EDGE_BACK, emptyMap())
        assertFalse(unboundRes.ok)
        assertEquals(UiNavErrorCodes.BRIDGE_UNAVAILABLE, unboundRes.errorCode)

        val (sessionManager, guard) = newSessionAndGuard()
        val dispatcher = RecordingBackDispatcher()
        var frameNanos = 1_000_000_000L
        val injector = AppAutomationEdgeBackInjector(
            sessionManager = sessionManager,
            lifecycleGuard = guard,
            viewportSizeProvider = { 1080f to 2340f },
            hasInAppBackConsumerProvider = { true },
            backDispatcher = dispatcher,
            awaitFrameNanos = {
                val cur = frameNanos
                frameNanos += 16_000_000L
                cur
            },
        )
        val bound = AppUiAutomationActionExecutor(
            registry = registry,
            targetRegistry = targetRegistry,
            playbackController = playback,
            stepExecutor = stepExecutor,
            scrollExecutor = scrollExecutor,
            uiDispatcher = Dispatchers.Unconfined,
            edgeBackInjectorProvider = { injector },
        )
        val okRes = bound.executeAction(
            targetId = "ui.viewport",
            action = UiNavActions.EDGE_BACK,
            params = mapOf("edge" to "left", "durationMs" to "32", "releaseMode" to "commit"),
        )
        assertTrue(okRes.ok)
        assertTrue(okRes.actionExecuted)
        assertEquals(BackDispatchEvent.Commit, dispatcher.events.last())
    }

    private fun fakePlaybackController(): PlaybackController {
        val stateFlow = MutableStateFlow(PlaybackUiState())
        return Proxy.newProxyInstance(
            PlaybackController::class.java.classLoader,
            arrayOf(PlaybackController::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getPlaybackState" -> stateFlow
                "getPodcastResumeCheckpoints" -> emptyFlow<Any>()
                "toString" -> "FakePlaybackController"
                "hashCode" -> 0
                "equals" -> false
                else -> when (method.returnType) {
                    java.lang.Boolean.TYPE -> false
                    java.lang.Integer.TYPE -> 0
                    java.lang.Long.TYPE -> 0L
                    java.lang.Float.TYPE -> 0f
                    else -> null
                }
            }
        } as PlaybackController
    }
}
