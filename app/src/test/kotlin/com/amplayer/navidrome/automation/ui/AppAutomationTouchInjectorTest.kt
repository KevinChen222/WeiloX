package com.amplayer.navidrome.automation.ui

import android.view.MotionEvent
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsErrorCodes
import com.amplayer.navidrome.core.automation.navigation.UiNavErrorCodes
import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleGuard
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppAutomationTouchInjectorTest {

    private data class DispatchedEvent(
        val downTimeMs: Long,
        val eventTimeMs: Long,
        val action: Int,
        val x: Float,
        val y: Float,
        val syntheticFlagDuringDispatch: Boolean,
    )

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
    fun `validates normalized drag fraction bounds duration hold delay releaseMode and settle`() {
        val missing = AppAutomationTouchInjector.parseDragGestureSpec(mapOf("startXFrac" to "0.5"))
        assertTrue(missing is DragGestureParseResult.Invalid)
        assertEquals(UiNavErrorCodes.MISSING_REQUIRED_PARAM, (missing as DragGestureParseResult.Invalid).errorCode)

        val base = mapOf(
            "startXFrac" to "0.5",
            "startYFrac" to "0.25",
            "endXFrac" to "0.5",
            "endYFrac" to "0.75",
        )
        val validDefault = AppAutomationTouchInjector.parseDragGestureSpec(base) as DragGestureParseResult.Valid
        assertEquals(DragGestureSpec.DEFAULT_DURATION_MS, validDefault.spec.durationMs)
        assertEquals(0L, validDefault.spec.holdMs)
        assertEquals(TouchReleaseMode.UP, validDefault.spec.releaseMode)
        assertTrue(validDefault.spec.settle)

        for (badParams in listOf(
            base + ("startXFrac" to "-0.01"),
            base + ("endYFrac" to "1.01"),
            base + ("startYFrac" to "NaN"),
            base + ("durationMs" to "29"),
            base + ("durationMs" to "3001"),
            base + ("holdMs" to "-1"),
            base + ("holdMs" to "1501"),
            base + ("delayBeforeMs" to "-5"),
            base + ("delayBeforeMs" to "5001"),
            base + ("releaseMode" to "fling"),
            base + ("settle" to "maybe"),
        )) {
            val res = AppAutomationTouchInjector.parseDragGestureSpec(badParams)
            assertTrue("Expected Invalid for $badParams", res is DragGestureParseResult.Invalid)
            assertEquals(UiNavErrorCodes.INVALID_ARGUMENT, (res as DragGestureParseResult.Invalid).errorCode)
        }
    }

    @Test
    fun `rejects touch injection on sensitive screens or without UI_ACT scope and dispatches zero events`() = runTest {
        val events = mutableListOf<DispatchedEvent>()
        val (sessionManager, guard) = newSessionAndGuard()
        guard.enterSensitiveScreen("plugin_auth_web")

        val injector = AppAutomationTouchInjector(
            sessionManager = sessionManager,
            lifecycleGuard = guard,
            viewportSizeProvider = { 1080f to 2340f },
            eventDispatcher = { dt, et, action, x, y ->
                events += DispatchedEvent(dt, et, action, x, y, AppAutomationTouchInjector.isDispatchingSyntheticTouch)
                true
            },
            awaitFrameNanos = { 0L },
            uptimeMillisProvider = { 1_000L },
        )

        val validDrag = mapOf(
            "startXFrac" to "0.5", "startYFrac" to "0.3",
            "endXFrac" to "0.5", "endYFrac" to "0.8",
            "durationMs" to "60",
        )
        val sensitiveRes = injector.executeDrag("ui.viewport", validDrag)
        assertFalse(sensitiveRes.ok)
        assertEquals(DiagnosticsErrorCodes.SENSITIVE_SCREEN_ACTIVE, sensitiveRes.errorCode)
        assertTrue(events.isEmpty())

        // Missing UI_ACT scope is strictly rejected.
        val (readOnlySession, readOnlyGuard) = newSessionAndGuard(scopes = setOf(AdbAutomationScope.UI_READ_NAV))
        val readOnlyInjector = AppAutomationTouchInjector(
            sessionManager = readOnlySession,
            lifecycleGuard = readOnlyGuard,
            viewportSizeProvider = { 1080f to 2340f },
            eventDispatcher = { dt, et, action, x, y ->
                events += DispatchedEvent(dt, et, action, x, y, AppAutomationTouchInjector.isDispatchingSyntheticTouch)
                true
            },
            awaitFrameNanos = { 0L },
            uptimeMillisProvider = { 1_000L },
        )
        val scopeDenied = readOnlyInjector.executeDrag("ui.viewport", validDrag)
        assertFalse(scopeDenied.ok)
        assertEquals(AutomationErrorCodes.SCOPE_DENIED, scopeDenied.errorCode)
        assertTrue(events.isEmpty())

        // Unsupported target rejected.
        guard.exitSensitiveScreen("plugin_auth_web")
        val badTarget = injector.executeDrag("settings.appearance", validDrag)
        assertFalse(badTarget.ok)
        assertEquals(UiNavErrorCodes.UNSUPPORTED_ACTION, badTarget.errorCode)
        assertTrue(events.isEmpty())
    }

    @Test
    fun `dispatches monotonic 120Hz MotionEvent stream with holdMs releaseMode and synthetic touch isolation`() = runTest {
        val (sessionManager, guard) = newSessionAndGuard()
        val events = mutableListOf<DispatchedEvent>()
        var frameNanos = 1_000_000_000L
        var uptimeMs = 10_000L
        var delayedMs = 0L

        val injector = AppAutomationTouchInjector(
            sessionManager = sessionManager,
            lifecycleGuard = guard,
            viewportSizeProvider = { 1000f to 2000f },
            eventDispatcher = { dt, et, action, x, y ->
                events += DispatchedEvent(dt, et, action, x, y, AppAutomationTouchInjector.isDispatchingSyntheticTouch)
                true
            },
            awaitFrameNanos = {
                // Between frames synthetic touch flag must be false so real human touch still preempts!
                assertFalse(AppAutomationTouchInjector.isDispatchingSyntheticTouch)
                val next = frameNanos
                frameNanos += 8_333_333L // 120Hz step
                uptimeMs += 8L
                next
            },
            uptimeMillisProvider = { uptimeMs },
            delayProvider = { ms -> delayedMs += ms },
        )

        val res = injector.executeDrag(
            "library.album.detail",
            mapOf(
                "startXFrac" to "0.5",
                "startYFrac" to "0.2",
                "endXFrac" to "0.5",
                "endYFrac" to "0.6",
                "durationMs" to "40",
                "holdMs" to "24",
                "delayBeforeMs" to "15",
                "releaseMode" to "up",
            ),
        )

        assertTrue(res.ok)
        assertTrue(res.actionExecuted)
        assertEquals(15L, delayedMs)
        assertFalse(AppAutomationTouchInjector.isDispatchingSyntheticTouch)
        assertTrue(events.size >= 8)
        assertEquals(MotionEvent.ACTION_DOWN, events.first().action)
        assertEquals(500f, events.first().x, 0.01f)
        assertEquals(400f, events.first().y, 0.01f)
        assertEquals(MotionEvent.ACTION_UP, events.last().action)
        assertEquals(500f, events.last().x, 0.01f)
        assertEquals(1200f, events.last().y, 0.01f)

        // All synthetic dispatches had the guard flag enabled and strictly monotonic eventTime.
        assertTrue(events.all { it.syntheticFlagDuringDispatch })
        val downTime = events.first().downTimeMs
        assertTrue(events.all { it.downTimeMs == downTime })
        for (i in 1 until events.size) {
            assertTrue(
                "Expected strictly monotonic eventTime at index $i",
                events[i].eventTimeMs > events[i - 1].eventTimeMs,
            )
        }
        // Hold frames at end coordinates produced stationary moves before ACTION_UP.
        val movesBeforeUp = events.drop(1).dropLast(1)
        assertTrue(movesBeforeUp.all { it.action == MotionEvent.ACTION_MOVE })
        assertTrue(movesBeforeUp.count { it.x == 500f && it.y == 1200f } >= 2)
    }

    @Test
    fun `aborts cleanly with ACTION_CANCEL when sensitive screen activates mid-drag`() = runTest {
        val (sessionManager, guard) = newSessionAndGuard()
        val events = mutableListOf<DispatchedEvent>()
        var frameNanos = 1_000_000_000L
        var frames = 0

        val injector = AppAutomationTouchInjector(
            sessionManager = sessionManager,
            lifecycleGuard = guard,
            viewportSizeProvider = { 1080f to 2400f },
            eventDispatcher = { dt, et, action, x, y ->
                events += DispatchedEvent(dt, et, action, x, y, AppAutomationTouchInjector.isDispatchingSyntheticTouch)
                true
            },
            awaitFrameNanos = {
                frames += 1
                if (frames == 3) {
                    guard.enterSensitiveScreen("credential_input")
                }
                val current = frameNanos
                frameNanos += 8_333_333L
                current
            },
            uptimeMillisProvider = { 5_000L + frames * 8L },
        )

        val res = injector.executeDrag(
            "ui.viewport",
            mapOf(
                "startXFrac" to "0.5", "startYFrac" to "0.2",
                "endXFrac" to "0.5", "endYFrac" to "0.8",
                "durationMs" to "200",
            ),
        )

        assertFalse(res.ok)
        assertEquals(DiagnosticsErrorCodes.SENSITIVE_SCREEN_ACTIVE, res.errorCode)
        assertEquals(MotionEvent.ACTION_DOWN, events.first().action)
        assertEquals(MotionEvent.ACTION_CANCEL, events.last().action)
        assertFalse(AppAutomationTouchInjector.isDispatchingSyntheticTouch)
    }
}
