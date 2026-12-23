package com.amplayer.navidrome.core.automation

import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AutomationInterruptCategory
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleEvent
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleGuard
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomationLifecycleGuardTest {

    private class FakeClock(var nowMs: Long = 1_000L) : MonotonicClock {
        override fun elapsedRealtimeMillis(): Long = nowMs
    }

    @Test
    fun `user touch interrupts active navigation only and preserves user confirmation and session`() {
        val clock = FakeClock()
        val sessionManager = AdbAutomationSessionManager(clock)
        sessionManager.startSession(setOf(AdbAutomationScope.UI_READ_NAV, AdbAutomationScope.SCREENSHOTS))
        val guard = AutomationLifecycleGuard(sessionManager, clock)

        guard.onForegroundChanged(true)
        guard.onWindowFocusChanged(true)
        assertTrue(guard.isFastPathIdle())

        assertTrue(guard.beginNavigation("nav-1").allowed)
        assertTrue(guard.beginVisualCapture("cap-1").allowed)
        guard.beginAwaitingUserConfirmation("confirm-install-1")
        guard.recordCommittedMutation("mut-1")
        assertFalse(guard.isFastPathIdle())

        val events = guard.onUserTouchDown()
        assertEquals(1, events.size)
        assertEquals(AutomationInterruptCategory.NAVIGATION_INTERRUPTED, events.single().category)
        assertEquals(setOf("nav-1"), events.single().affectedRequestIds)

        // Confirmation, visual capture, committed mutation, and session all remain intact.
        val state = guard.state.value
        assertTrue(state.activeNavigationRequestIds.isEmpty())
        assertEquals(setOf("cap-1"), state.activeVisualCaptureRequestIds)
        assertEquals(1, state.awaitingUserConfirmationCount)
        assertEquals(setOf("confirm-install-1"), state.awaitingUserConfirmationRequestIds)
        assertEquals(setOf("mut-1"), state.committedMutationRequestIds)
        assertTrue(sessionManager.isSessionActive())

        // Subsequent user touch when no navigation is active takes fast path and emits nothing.
        assertTrue(guard.onUserTouchDown().isEmpty())
        assertEquals(1, guard.state.value.awaitingUserConfirmationCount)
        assertTrue(sessionManager.isSessionActive())
    }

    @Test
    fun `background focus loss and lock interrupt capture and navigation while preserving confirmation and committed mutations`() {
        val clock = FakeClock()
        val sessionManager = AdbAutomationSessionManager(clock)
        sessionManager.startSession(setOf(AdbAutomationScope.UI_READ_NAV, AdbAutomationScope.SCREENSHOTS))
        val guard = AutomationLifecycleGuard(sessionManager, clock)

        guard.onForegroundChanged(true)
        guard.onWindowFocusChanged(true)
        assertTrue(guard.beginNavigation("nav-bg").allowed)
        assertTrue(guard.beginVisualCapture("cap-bg").allowed)
        guard.beginAwaitingUserConfirmation("confirm-perm")
        guard.recordCommittedMutation("mut-committed")

        val bgEvents = guard.onForegroundChanged(false)
        val categories = bgEvents.map { it.category }.toSet()
        assertTrue(AutomationInterruptCategory.VISUAL_CAPTURE_INTERRUPTED in categories)
        assertTrue(AutomationInterruptCategory.NAVIGATION_INTERRUPTED in categories)
        assertTrue(AutomationInterruptCategory.AWAITING_USER_CONFIRMATION in categories)
        assertTrue(AutomationInterruptCategory.COMMITTED_MUTATION_PRESERVED in categories)
        assertFalse(AutomationInterruptCategory.SESSION_REVOKED in categories)

        // New nav/capture are blocked while backgrounded.
        assertFalse(guard.canStartNavigation().allowed)
        assertFalse(guard.canStartVisualCapture().allowed)
        assertEquals(setOf("confirm-perm"), guard.state.value.awaitingUserConfirmationRequestIds)
        assertEquals(setOf("mut-committed"), guard.state.value.committedMutationRequestIds)
        assertTrue(sessionManager.isSessionActive())

        // Restore foreground, then lose window focus (e.g., system permission dialog).
        guard.onForegroundChanged(true)
        assertTrue(guard.beginVisualCapture("cap-focus").allowed)
        val focusEvents = guard.onWindowFocusChanged(false)
        assertTrue(focusEvents.any { it.category == AutomationInterruptCategory.VISUAL_CAPTURE_INTERRUPTED })
        assertEquals(1, guard.state.value.awaitingUserConfirmationCount)

        // Lock device blocks capture & nav without revoking session.
        guard.onWindowFocusChanged(true)
        assertTrue(guard.beginNavigation("nav-lock").allowed)
        val lockEvents = guard.onKeyguardLockedChanged(true)
        assertTrue(lockEvents.any { it.category == AutomationInterruptCategory.NAVIGATION_INTERRUPTED })
        assertFalse(guard.canStartVisualCapture().allowed)
        assertTrue(sessionManager.isSessionActive())

        // Non-interactive screen blocks capture & nav.
        guard.onKeyguardLockedChanged(false)
        assertTrue(guard.canStartNavigation().allowed)
        guard.onInteractiveChanged(false)
        assertFalse(guard.canStartNavigation().allowed)
        assertFalse(guard.canStartVisualCapture().allowed)
    }

    @Test
    fun `sensitive screen interrupts and blocks visual capture only`() {
        val guard = AutomationLifecycleGuard.createForTesting(FakeClock())
        guard.onForegroundChanged(true)
        guard.onWindowFocusChanged(true)
        assertTrue(guard.beginVisualCapture("cap-1").allowed)
        assertTrue(guard.beginNavigation("nav-1").allowed)

        val events = guard.enterSensitiveScreen("backup_passphrase")
        assertEquals(1, events.size)
        assertEquals(AutomationInterruptCategory.VISUAL_CAPTURE_INTERRUPTED, events.single().category)
        assertFalse(guard.canStartVisualCapture().allowed)
        assertTrue(guard.canStartNavigation().allowed)
        assertEquals(setOf("nav-1"), guard.state.value.activeNavigationRequestIds)

        guard.exitSensitiveScreen("backup_passphrase")
        assertTrue(guard.canStartVisualCapture().allowed)
    }

    @Test
    fun `session revocation clears active operations and confirmations but preserves committed mutations`() {
        val clock = FakeClock()
        val sessionManager = AdbAutomationSessionManager(clock)
        sessionManager.startSession(setOf(AdbAutomationScope.UI_READ_NAV, AdbAutomationScope.SCREENSHOTS))
        val guard = AutomationLifecycleGuard(sessionManager, clock)
        val observed = mutableListOf<AutomationLifecycleEvent>()
        guard.addListener { observed += it }

        guard.onForegroundChanged(true)
        guard.onWindowFocusChanged(true)
        guard.beginNavigation("nav-1")
        guard.beginVisualCapture("cap-1")
        guard.beginAwaitingUserConfirmation("confirm-1")
        guard.recordCommittedMutation("mut-saved")
        observed.clear()

        sessionManager.revokeSession("user_revoked")

        assertTrue(observed.any { it.category == AutomationInterruptCategory.SESSION_REVOKED })
        assertTrue(observed.any { it.category == AutomationInterruptCategory.COMMITTED_MUTATION_PRESERVED })
        val state = guard.state.value
        assertTrue(state.activeNavigationRequestIds.isEmpty())
        assertTrue(state.activeVisualCaptureRequestIds.isEmpty())
        assertTrue(state.awaitingUserConfirmationRequestIds.isEmpty())
        assertEquals(setOf("mut-saved"), state.committedMutationRequestIds)
        assertTrue(guard.isFastPathIdle())
    }
}
