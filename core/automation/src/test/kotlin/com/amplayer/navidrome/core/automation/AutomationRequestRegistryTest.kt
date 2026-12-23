package com.amplayer.navidrome.core.automation

import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.protocol.AutomationRequestRegistry
import com.amplayer.navidrome.core.automation.protocol.AwaitResultOutcome
import com.amplayer.navidrome.core.automation.protocol.CancelRequestOutcome
import com.amplayer.navidrome.core.automation.protocol.CommittedMutationRecord
import com.amplayer.navidrome.core.automation.protocol.CommittedMutationRecorder
import com.amplayer.navidrome.core.automation.protocol.MutationStatus
import com.amplayer.navidrome.core.automation.protocol.RequestLifecycleState
import com.amplayer.navidrome.core.automation.protocol.RequestRegistrationResult
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomationRequestRegistryTest {

    private class FakeClock(var nowMs: Long = 1_000L) : MonotonicClock {
        override fun elapsedRealtimeMillis(): Long = nowMs
    }

    @Test
    fun `detects duplicate requestId conflict and evicts terminal entries after TTL`() {
        val clock = FakeClock(nowMs = 1_000L)
        val registry = AutomationRequestRegistry.createForTesting(
            clock = clock,
            terminalTtlMs = 10_000L,
        )

        assertTrue(registry.register("req-1", "act:navigate") is RequestRegistrationResult.Registered)
        val conflict = registry.register("req-1", "act:navigate")
        assertTrue(conflict is RequestRegistrationResult.Conflict)

        registry.completeSuccess("req-1", """{"ok":true}""")
        assertNotNull(registry.getSummary("req-1"))

        // Still within TTL -> still conflicts.
        clock.nowMs = 10_999L
        assertTrue(registry.register("req-1", "act:navigate") is RequestRegistrationResult.Conflict)

        // Past TTL -> evicted and requestId may be registered anew.
        clock.nowMs = 11_000L
        assertNull(registry.getSummary("req-1"))
        assertTrue(registry.register("req-1", "act:navigate") is RequestRegistrationResult.Registered)
    }

    @Test
    fun `awaitResultJson is bounded read-only and returns ready when completed asynchronously`() = runTest {
        val clock = FakeClock()
        val registry = AutomationRequestRegistry.createForTesting(clock = clock)
        registry.register("req-async", "act:capture")
        registry.markRunning("req-async")

        // Timeout returns Pending without mutating state.
        val pending = registry.awaitResultJson("req-async", timeoutMs = 20L)
        assertTrue(pending is AwaitResultOutcome.Pending)
        assertEquals(RequestLifecycleState.RUNNING, registry.getSummary("req-async")?.state)

        // Complete asynchronously while awaiting.
        val waiter = async { registry.awaitResultJson("req-async", timeoutMs = 1_000L) }
        delay(10L)
        registry.completeSuccess("req-async", """{"ok":true,"captured":true}""")
        val ready = waiter.await()
        assertTrue(ready is AwaitResultOutcome.Ready)
        assertEquals("""{"ok":true,"captured":true}""", (ready as AwaitResultOutcome.Ready).resultJson)
    }

    @Test
    fun `committed mutations invoke recorder and are preserved across cancel and session revocation`() {
        val clock = FakeClock(nowMs = 2_000L)
        val sessionManager = AdbAutomationSessionManager(clock)
        sessionManager.startSession(setOf(AdbAutomationScope.PLAYLIST_WRITE))

        val recorded = mutableListOf<CommittedMutationRecord>()
        val recorder = CommittedMutationRecorder { recorded += it }
        val registry = AutomationRequestRegistry.createForTesting(
            clock = clock,
            sessionManager = sessionManager,
            committedMutationRecorder = recorder,
        )

        registry.register("mut-1", "act:playlist.create")
        registry.markRunning("mut-1", mutationStatus = MutationStatus.PENDING)
        registry.completeSuccess(
            requestId = "mut-1",
            resultJson = """{"ok":true,"playlistId":"pl-7"}""",
            mutationStatus = MutationStatus.COMMITTED,
            committedTargetKind = "playlist",
            committedSanitizedSummary = "created playlist pl-7",
        )

        assertEquals(1, recorded.size)
        assertEquals("mut-1", recorded.single().requestId)
        assertEquals("playlist", recorded.single().targetKind)

        val cancelOutcome = registry.cancel("mut-1")
        assertTrue(cancelOutcome is CancelRequestOutcome.PreservedCommitted)

        // Register a separate running request and an awaiting confirmation request, then revoke session.
        registry.register("run-1", "act:navigate")
        registry.markRunning("run-1")
        registry.register("confirm-1", "act:plugin.update")
        registry.markAwaitingUserConfirmation("confirm-1", "Waiting for user")

        // Normal caller cancel preserves awaiting user confirmation.
        assertTrue(registry.cancel("confirm-1") is CancelRequestOutcome.AwaitingConfirmationPreserved)

        // Session revocation interrupts running and awaiting requests but preserves committed mut-1.
        sessionManager.revokeSession("user_revoked")
        assertEquals(RequestLifecycleState.INTERRUPTED, registry.getSummary("run-1")?.state)
        assertEquals(RequestLifecycleState.INTERRUPTED, registry.getSummary("confirm-1")?.state)
        assertEquals(RequestLifecycleState.SUCCEEDED, registry.getSummary("mut-1")?.state)
        assertEquals(MutationStatus.COMMITTED_PRESERVED, registry.getSummary("mut-1")?.mutationStatus)
    }

    @Test
    fun `enforces maxEntries capacity and oversized result payload bound`() {
        val clock = FakeClock()
        val registry = AutomationRequestRegistry.createForTesting(
            clock = clock,
            maxEntries = 2,
            maxResultBytes = 64,
        )

        assertTrue(registry.register("r1", "op") is RequestRegistrationResult.Registered)
        assertTrue(registry.register("r2", "op") is RequestRegistrationResult.Registered)
        // Both active -> capacity exceeded.
        assertTrue(registry.register("r3", "op") is RequestRegistrationResult.CapacityExceeded)

        // Oversized payload fails cleanly with bounded error JSON.
        val summary = registry.completeSuccess("r1", """{"data":"${"x".repeat(200)}"}""")
        assertEquals(RequestLifecycleState.FAILED, summary?.state)
        assertEquals(AutomationErrorCodes.RESULT_TOO_LARGE, summary?.errorCode)

        // Now r1 is terminal, so r3 evicts r1 and registers cleanly.
        assertTrue(registry.register("r3", "op") is RequestRegistrationResult.Registered)
        assertNull(registry.getSummary("r1"))
    }
}
