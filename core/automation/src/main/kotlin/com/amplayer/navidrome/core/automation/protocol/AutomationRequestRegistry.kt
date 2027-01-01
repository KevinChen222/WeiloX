package com.amplayer.navidrome.core.automation.protocol

import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AutomationInterruptCategory
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import java.util.Optional
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString

/**
 * Bounded in-memory automation request tracker with duplicate `requestId` conflict detection,
 * bounded read-only result waiting, monotonic TTL eviction, and committed-mutation preservation.
 */
@Singleton
class AutomationRequestRegistry private constructor(
    private val clock: MonotonicClock,
    private val committedMutationRecorder: CommittedMutationRecorder,
    private val maxEntries: Int,
    private val terminalTtlMs: Long,
    private val maxResultBytes: Int,
) {
    @Inject
    constructor(
        clock: MonotonicClock,
        sessionManager: AdbAutomationSessionManager,
        optionalRecorder: Optional<CommittedMutationRecorder>,
    ) : this(
        clock = clock,
        committedMutationRecorder = optionalRecorder.orElse(NoOpCommittedMutationRecorder),
        maxEntries = DEFAULT_MAX_ENTRIES,
        terminalTtlMs = DEFAULT_TERMINAL_TTL_MS,
        maxResultBytes = DEFAULT_MAX_RESULT_BYTES,
    ) {
        sessionManager.addRevocationListener { event -> onSessionRevoked(event.reason) }
    }

    private class RequestEntry(
        val requestId: String,
        val operation: String,
        val createdAtElapsedMs: Long,
        var updatedAtElapsedMs: Long,
        var completedAtElapsedMs: Long? = null,
        var state: RequestLifecycleState = RequestLifecycleState.ACCEPTED,
        var navigationStatus: NavigationStatus = NavigationStatus.IDLE,
        var captureStatus: CaptureStatus = CaptureStatus.IDLE,
        var mutationStatus: MutationStatus = MutationStatus.NONE,
        var interruptCategory: AutomationInterruptCategory? = null,
        var resultJson: String? = null,
        var errorCode: String? = null,
        var message: String? = null,
        var onCancel: (() -> Unit)? = null,
        val resultDeferred: CompletableDeferred<String> = CompletableDeferred(),
    ) {
        fun isCommitted(): Boolean =
            mutationStatus == MutationStatus.COMMITTED || mutationStatus == MutationStatus.COMMITTED_PRESERVED

        fun toSummary(): AutomationRequestSummary = AutomationRequestSummary(
            requestId = requestId,
            operation = operation,
            state = state,
            navigationStatus = navigationStatus,
            captureStatus = captureStatus,
            mutationStatus = mutationStatus,
            interruptCategory = interruptCategory?.wireName,
            createdAtElapsedMs = createdAtElapsedMs,
            updatedAtElapsedMs = updatedAtElapsedMs,
            hasResult = resultJson != null,
            errorCode = errorCode,
            message = message,
        )
    }

    private val lock = Any()
    private val entries = LinkedHashMap<String, RequestEntry>()

    fun register(
        requestId: String,
        operation: String,
        onCancel: (() -> Unit)? = null,
    ): RequestRegistrationResult {
        require(requestId.isNotBlank()) { "requestId must not be blank" }
        require(operation.isNotBlank()) { "operation must not be blank" }
        return synchronized(lock) {
            val now = clock.elapsedRealtimeMillis()
            evictExpiredLocked(now)
            entries[requestId]?.let { return@synchronized RequestRegistrationResult.Conflict(it.toSummary()) }
            if (entries.size >= maxEntries && !evictOneTerminalLocked()) {
                return@synchronized RequestRegistrationResult.CapacityExceeded(maxEntries)
            }
            val entry = RequestEntry(
                requestId = requestId,
                operation = operation,
                createdAtElapsedMs = now,
                updatedAtElapsedMs = now,
                onCancel = onCancel,
            )
            entries[requestId] = entry
            RequestRegistrationResult.Registered(entry.toSummary())
        }
    }

    fun markRunning(
        requestId: String,
        navigationStatus: NavigationStatus = NavigationStatus.IDLE,
        captureStatus: CaptureStatus = CaptureStatus.IDLE,
        mutationStatus: MutationStatus = MutationStatus.NONE,
    ): AutomationRequestSummary? = synchronized(lock) {
        val now = clock.elapsedRealtimeMillis()
        evictExpiredLocked(now)
        val entry = entries[requestId] ?: return@synchronized null
        if (entry.state.isTerminal) return@synchronized entry.toSummary()
        entry.state = RequestLifecycleState.RUNNING
        entry.navigationStatus = navigationStatus
        entry.captureStatus = captureStatus
        entry.mutationStatus = mutationStatus
        entry.updatedAtElapsedMs = now
        entry.toSummary()
    }

    fun markAwaitingUserConfirmation(
        requestId: String,
        message: String? = null,
    ): AutomationRequestSummary? = synchronized(lock) {
        val now = clock.elapsedRealtimeMillis()
        evictExpiredLocked(now)
        val entry = entries[requestId] ?: return@synchronized null
        if (entry.state.isTerminal) return@synchronized entry.toSummary()
        entry.state = RequestLifecycleState.AWAITING_USER_CONFIRMATION
        entry.mutationStatus = MutationStatus.AWAITING_CONFIRMATION
        entry.interruptCategory = AutomationInterruptCategory.AWAITING_USER_CONFIRMATION
        entry.message = message
        entry.updatedAtElapsedMs = now
        entry.toSummary()
    }

    fun completeSuccess(
        requestId: String,
        resultJson: String,
        navigationStatus: NavigationStatus = NavigationStatus.IDLE,
        captureStatus: CaptureStatus = CaptureStatus.IDLE,
        mutationStatus: MutationStatus = MutationStatus.NONE,
        committedTargetKind: String? = null,
        committedSanitizedSummary: String? = null,
    ): AutomationRequestSummary? {
        var mutationRecord: CommittedMutationRecord? = null
        val summary = synchronized(lock) {
            val now = clock.elapsedRealtimeMillis()
            evictExpiredLocked(now)
            val entry = entries[requestId] ?: return@synchronized null
            if (entry.state.isTerminal) return@synchronized entry.toSummary()

            val boundedJson = enforceBoundedResult(requestId, resultJson)
            entry.state = if (boundedJson.oversized) RequestLifecycleState.FAILED else RequestLifecycleState.SUCCEEDED
            entry.navigationStatus = navigationStatus
            entry.captureStatus = captureStatus
            entry.mutationStatus = mutationStatus
            entry.interruptCategory = if (mutationStatus == MutationStatus.COMMITTED) {
                AutomationInterruptCategory.COMMITTED_MUTATION_PRESERVED
            } else {
                null
            }
            entry.errorCode = if (boundedJson.oversized) AutomationErrorCodes.RESULT_TOO_LARGE else null
            entry.message = if (boundedJson.oversized) "Result payload exceeded $maxResultBytes bytes" else null
            entry.resultJson = boundedJson.json
            entry.updatedAtElapsedMs = now
            entry.completedAtElapsedMs = now
            entry.onCancel = null
            entry.resultDeferred.complete(boundedJson.json)

            if (mutationStatus == MutationStatus.COMMITTED) {
                mutationRecord = CommittedMutationRecord(
                    requestId = entry.requestId,
                    operation = entry.operation,
                    targetKind = committedTargetKind?.takeIf { it.isNotBlank() } ?: "unknown",
                    committedAtElapsedMs = now,
                    sanitizedSummary = committedSanitizedSummary?.takeIf { it.isNotBlank() } ?: entry.operation,
                )
            }
            entry.toSummary()
        }
        mutationRecord?.let(committedMutationRecorder::recordCommittedMutation)
        return summary
    }

    fun completeFailure(
        requestId: String,
        errorCode: String,
        message: String,
        resultJson: String? = null,
        state: RequestLifecycleState = RequestLifecycleState.FAILED,
        interruptCategory: AutomationInterruptCategory? = null,
    ): AutomationRequestSummary? = synchronized(lock) {
        val now = clock.elapsedRealtimeMillis()
        evictExpiredLocked(now)
        val entry = entries[requestId] ?: return@synchronized null
        if (entry.isCommitted()) {
            entry.mutationStatus = MutationStatus.COMMITTED_PRESERVED
            entry.interruptCategory = AutomationInterruptCategory.COMMITTED_MUTATION_PRESERVED
            entry.updatedAtElapsedMs = now
            return@synchronized entry.toSummary()
        }
        if (entry.state.isTerminal) return@synchronized entry.toSummary()

        val payload = resultJson ?: encodeErrorPayload(errorCode, message, requestId, interruptCategory)
        val boundedJson = enforceBoundedResult(requestId, payload)
        entry.state = if (state.isTerminal) state else RequestLifecycleState.FAILED
        entry.errorCode = errorCode
        entry.message = message
        entry.interruptCategory = interruptCategory
        entry.resultJson = boundedJson.json
        entry.updatedAtElapsedMs = now
        entry.completedAtElapsedMs = now
        entry.onCancel = null
        entry.resultDeferred.complete(boundedJson.json)
        entry.toSummary()
    }

    fun cancel(
        requestId: String,
        reason: String = "cancelled_by_caller",
        allowCancelConfirmation: Boolean = false,
    ): CancelRequestOutcome {
        var cancelCallback: (() -> Unit)? = null
        val outcome = synchronized(lock) {
            val now = clock.elapsedRealtimeMillis()
            evictExpiredLocked(now)
            val entry = entries[requestId] ?: return@synchronized CancelRequestOutcome.NotFound

            if (entry.isCommitted()) {
                entry.mutationStatus = MutationStatus.COMMITTED_PRESERVED
                entry.interruptCategory = AutomationInterruptCategory.COMMITTED_MUTATION_PRESERVED
                entry.updatedAtElapsedMs = now
                return@synchronized CancelRequestOutcome.PreservedCommitted(entry.toSummary())
            }
            if (entry.state == RequestLifecycleState.AWAITING_USER_CONFIRMATION && !allowCancelConfirmation) {
                return@synchronized CancelRequestOutcome.AwaitingConfirmationPreserved(entry.toSummary())
            }
            if (entry.state.isTerminal) {
                return@synchronized CancelRequestOutcome.AlreadyTerminal(entry.toSummary())
            }

            cancelCallback = entry.onCancel
            entry.onCancel = null
            entry.state = RequestLifecycleState.CANCELLED
            if (entry.navigationStatus == NavigationStatus.RUNNING) {
                entry.navigationStatus = NavigationStatus.CANCELLED
            }
            entry.errorCode = AutomationErrorCodes.LIFECYCLE_INTERRUPTED
            entry.message = reason
            val payload = encodeErrorPayload(AutomationErrorCodes.LIFECYCLE_INTERRUPTED, reason, requestId, null)
            entry.resultJson = payload
            entry.updatedAtElapsedMs = now
            entry.completedAtElapsedMs = now
            entry.resultDeferred.complete(payload)
            CancelRequestOutcome.Cancelled(entry.toSummary())
        }
        cancelCallback?.invoke()
        return outcome
    }

    fun onSessionRevoked(reason: String) {
        val callbacks = mutableListOf<() -> Unit>()
        synchronized(lock) {
            val now = clock.elapsedRealtimeMillis()
            evictExpiredLocked(now)
            for (entry in entries.values) {
                if (entry.isCommitted()) {
                    entry.mutationStatus = MutationStatus.COMMITTED_PRESERVED
                    entry.interruptCategory = AutomationInterruptCategory.COMMITTED_MUTATION_PRESERVED
                    entry.updatedAtElapsedMs = now
                    continue
                }
                if (entry.state.isTerminal) continue
                entry.onCancel?.let(callbacks::add)
                entry.onCancel = null
                entry.state = RequestLifecycleState.INTERRUPTED
                entry.interruptCategory = AutomationInterruptCategory.SESSION_REVOKED
                entry.errorCode = AutomationErrorCodes.SESSION_INACTIVE
                entry.message = reason
                val payload = encodeErrorPayload(
                    AutomationErrorCodes.SESSION_INACTIVE,
                    reason,
                    entry.requestId,
                    AutomationInterruptCategory.SESSION_REVOKED,
                )
                entry.resultJson = payload
                entry.updatedAtElapsedMs = now
                entry.completedAtElapsedMs = now
                entry.resultDeferred.complete(payload)
            }
        }
        callbacks.forEach { it.invoke() }
    }

    fun getSummary(requestId: String): AutomationRequestSummary? = synchronized(lock) {
        evictExpiredLocked(clock.elapsedRealtimeMillis())
        entries[requestId]?.toSummary()
    }

    /**
     * Releases a terminal entry that never committed a mutation so read-only diagnostics sessions
     * can safely clean up and re-prepare an aborted or finalized `requestId`.
     */
    fun releaseNonCommittedTerminal(requestId: String): Boolean = synchronized(lock) {
        evictExpiredLocked(clock.elapsedRealtimeMillis())
        val entry = entries[requestId] ?: return@synchronized true
        if (!entry.state.isTerminal || entry.isCommitted()) return@synchronized false
        entries.remove(requestId)
        true
    }

    fun listRequests(limit: Int = DEFAULT_LIST_LIMIT): List<AutomationRequestSummary> {
        val boundedLimit = limit.coerceIn(1, maxEntries)
        return synchronized(lock) {
            evictExpiredLocked(clock.elapsedRealtimeMillis())
            entries.values.asSequence().map { it.toSummary() }.toList().asReversed().take(boundedLimit)
        }
    }

    fun activeCount(): Int = synchronized(lock) {
        evictExpiredLocked(clock.elapsedRealtimeMillis())
        entries.values.count { !it.state.isTerminal }
    }

    /**
     * Bounded read-only await for a request's result JSON.
     * Never mutates request state when [timeoutMs] elapses before completion.
     */
    suspend fun awaitResultJson(
        requestId: String,
        timeoutMs: Long = 0L,
    ): AwaitResultOutcome {
        val deferred: CompletableDeferred<String>
        synchronized(lock) {
            evictExpiredLocked(clock.elapsedRealtimeMillis())
            val entry = entries[requestId] ?: return AwaitResultOutcome.NotFound
            val existingResult = entry.resultJson
            if (existingResult != null) return AwaitResultOutcome.Ready(existingResult, entry.toSummary())
            if (timeoutMs <= 0L) return AwaitResultOutcome.Pending(entry.toSummary())
            deferred = entry.resultDeferred
        }

        val completedJson = withTimeoutOrNull(timeoutMs.coerceIn(1L, MAX_AWAIT_TIMEOUT_MS)) {
            deferred.await()
        }

        return synchronized(lock) {
            evictExpiredLocked(clock.elapsedRealtimeMillis())
            val entry = entries[requestId] ?: return@synchronized AwaitResultOutcome.NotFound
            val finalJson = completedJson ?: entry.resultJson
            if (finalJson != null) {
                AwaitResultOutcome.Ready(finalJson, entry.toSummary())
            } else {
                AwaitResultOutcome.Pending(entry.toSummary())
            }
        }
    }

    private fun evictExpiredLocked(now: Long) {
        val iterator = entries.entries.iterator()
        while (iterator.hasNext()) {
            val completedAt = iterator.next().value.completedAtElapsedMs ?: continue
            if (now - completedAt >= terminalTtlMs) iterator.remove()
        }
    }

    private fun evictOneTerminalLocked(): Boolean {
        val nonCommittedKey = entries.entries.firstOrNull { (_, e) -> e.state.isTerminal && !e.isCommitted() }?.key
        if (nonCommittedKey != null) {
            entries.remove(nonCommittedKey)
            return true
        }
        val anyTerminalKey = entries.entries.firstOrNull { (_, e) -> e.state.isTerminal }?.key ?: return false
        entries.remove(anyTerminalKey)
        return true
    }

    private data class BoundedPayload(val json: String, val oversized: Boolean)

    private fun enforceBoundedResult(requestId: String, rawJson: String): BoundedPayload {
        if (rawJson.toByteArray(Charsets.UTF_8).size <= maxResultBytes) {
            return BoundedPayload(json = rawJson, oversized = false)
        }
        val fallback = encodeErrorPayload(
            errorCode = AutomationErrorCodes.RESULT_TOO_LARGE,
            message = "Result payload exceeded $maxResultBytes bytes",
            requestId = requestId,
            category = null,
        )
        return BoundedPayload(json = fallback, oversized = true)
    }

    private fun encodeErrorPayload(
        errorCode: String,
        message: String,
        requestId: String?,
        category: AutomationInterruptCategory?,
    ): String = AutomationJson.encodeToString(
        AutomationErrorResponse(
            errorCode = errorCode,
            message = message,
            requestId = requestId,
            category = category?.wireName,
        ),
    )

    companion object {
        const val DEFAULT_MAX_ENTRIES: Int = 128
        const val DEFAULT_LIST_LIMIT: Int = 64
        const val DEFAULT_TERMINAL_TTL_MS: Long = 5L * 60_000L
        const val DEFAULT_MAX_RESULT_BYTES: Int = 256 * 1024
        const val MAX_AWAIT_TIMEOUT_MS: Long = 10_000L

        fun createForTesting(
            clock: MonotonicClock,
            sessionManager: AdbAutomationSessionManager? = null,
            committedMutationRecorder: CommittedMutationRecorder = NoOpCommittedMutationRecorder,
            maxEntries: Int = DEFAULT_MAX_ENTRIES,
            terminalTtlMs: Long = DEFAULT_TERMINAL_TTL_MS,
            maxResultBytes: Int = DEFAULT_MAX_RESULT_BYTES,
        ): AutomationRequestRegistry {
            val registry = AutomationRequestRegistry(
                clock = clock,
                committedMutationRecorder = committedMutationRecorder,
                maxEntries = maxEntries,
                terminalTtlMs = terminalTtlMs,
                maxResultBytes = maxResultBytes,
            )
            sessionManager?.addRevocationListener { event -> registry.onSessionRevoked(event.reason) }
            return registry
        }
    }
}
