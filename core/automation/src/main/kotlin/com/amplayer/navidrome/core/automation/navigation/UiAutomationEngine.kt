package com.amplayer.navidrome.core.automation.navigation

import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.automation.protocol.AutomationRequestRegistry
import com.amplayer.navidrome.core.automation.protocol.MutationStatus
import com.amplayer.navidrome.core.automation.protocol.NavigationStatus
import com.amplayer.navidrome.core.automation.protocol.RequestLifecycleState
import com.amplayer.navidrome.core.automation.protocol.RequestRegistrationResult
import com.amplayer.navidrome.core.automation.registry.ActionRegistry
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.automation.registry.NavigationRegistry
import com.amplayer.navidrome.core.automation.registry.TargetRegistry
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AutomationInterruptCategory
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleEvent
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleGuard
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.automation.session.SelfElevationGuard
import com.amplayer.navidrome.core.automation.spi.UiAutomationHostBridge
import com.amplayer.navidrome.core.automation.spi.UiHostSnapshot
import com.amplayer.navidrome.core.automation.spi.UiTargetInspection
import com.amplayer.navidrome.core.automation.transport.AdbCallerGuard
import com.amplayer.navidrome.core.automation.transport.RequestIdValidationResult
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import java.util.Locale
import java.util.Optional
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.encodeToString

/**
 * Pure, 0-Compose UI navigation and action orchestrator enforcing serialized execution,
 * real-user touch and session revocation interruption, duplicate candidate disambiguation,
 * settle waits, and [SelfElevationGuard] boundaries.
 */
@Singleton
class UiAutomationEngine private constructor(
    private val sessionManager: AdbAutomationSessionManager,
    private val lifecycleGuard: AutomationLifecycleGuard,
    private val requestRegistry: AutomationRequestRegistry,
    private val hostBridge: UiAutomationHostBridge?,
    private val clock: MonotonicClock,
    private val targetRegistry: TargetRegistry = TargetRegistry.Empty,
    private val navigationRegistry: NavigationRegistry = NavigationRegistry.Empty,
    private val actionRegistry: ActionRegistry = ActionRegistry.Empty,
) {
    @Inject
    constructor(
        sessionManager: AdbAutomationSessionManager,
        lifecycleGuard: AutomationLifecycleGuard,
        requestRegistry: AutomationRequestRegistry,
        optionalHostBridge: Optional<UiAutomationHostBridge>,
        clock: MonotonicClock,
        targetRegistry: TargetRegistry,
        navigationRegistry: NavigationRegistry,
        actionRegistry: ActionRegistry,
    ) : this(
        sessionManager = sessionManager,
        lifecycleGuard = lifecycleGuard,
        requestRegistry = requestRegistry,
        hostBridge = optionalHostBridge.orElse(null),
        clock = clock,
        targetRegistry = targetRegistry,
        navigationRegistry = navigationRegistry,
        actionRegistry = actionRegistry,
    )

    private class ActiveOperation(
        val requestId: String,
        val job: Job,
        val interruptedCategory: AtomicReference<AutomationInterruptCategory?> = AtomicReference(null),
        val interruptedReason: AtomicReference<String?> = AtomicReference(null),
        val cancelledByCaller: AtomicBoolean = AtomicBoolean(false),
    )

    private val operationMutex = Mutex()
    private val requestSeq = AtomicLong(0L)
    private val activeOpRef = AtomicReference<ActiveOperation?>(null)

    init {
        lifecycleGuard.addListener(::onLifecycleEvent)
    }

    fun listTargets(
        query: String? = null,
        cursor: String? = null,
        limit: Int? = null,
    ): UiTargetsResponse {
        val snapshot = hostBridge?.currentSnapshot()
        val page = targetRegistry.queryTargets(
            query = query,
            cursor = cursor,
            pageSize = limit ?: UiTargetCatalogSpec.DEFAULT_PAGE_SIZE,
            snapshot = snapshot,
        )
        return UiTargetsResponse(
            revision = snapshot?.revision ?: 0L,
            totalCount = page.totalCount,
            nextCursor = page.nextCursor,
            targets = page.targets,
        )
    }

    fun describeTarget(targetId: String): UiTargetDetailResponse? {
        val snapshot = hostBridge?.currentSnapshot()
        val target = targetRegistry.findTarget(targetId, snapshot) ?: return null
        return UiTargetDetailResponse(revision = snapshot?.revision ?: 0L, target = target)
    }

    fun listVisible(): UiVisibleResponse {
        val snapshot = hostBridge?.currentSnapshot()
        return UiVisibleResponse(
            revision = snapshot?.revision ?: 0L,
            page = snapshot?.currentPage,
            activeOverlay = snapshot?.activeOverlay,
            elements = hostBridge?.listVisibleElements().orEmpty(),
        )
    }

    suspend fun listChildren(
        parentId: String,
        params: Map<String, String> = emptyMap(),
    ): UiChildrenResponse {
        val bridge = hostBridge ?: return UiChildrenResponse(ok = false, parentId = parentId, items = emptyList())
        val snapshot = bridge.currentSnapshot()
        return runSuspendCatching { bridge.listChildren(parentId, params) }.fold(
            onSuccess = { page ->
                UiChildrenResponse(
                    ok = true, revision = snapshot.revision, parentId = parentId,
                    loading = page.loading, nextCursor = page.nextCursor,
                    totalCount = page.totalCount, cachedCount = page.cachedCount,
                    isPartial = page.isPartial, items = page.items,
                )
            },
            onFailure = {
                UiChildrenResponse(ok = false, revision = snapshot.revision, parentId = parentId, items = emptyList())
            },
        )
    }

    fun plan(targetId: String, extras: Map<String, String> = emptyMap()): UiPlanResponse {
        val snapshot = hostBridge?.currentSnapshot() ?: UiHostSnapshot()
        val via = extras["via"]?.trim()?.takeIf { it.isNotEmpty() }
        val expectedRevision = extras["expectedRevision"]?.trim()?.toLongOrNull()
        return UiNavigationPlanner.plan(
            snapshot, targetId, extras, via, expectedRevision, targetRegistry, navigationRegistry,
        )
    }

    suspend fun goto(
        targetId: String,
        extras: Map<String, String> = emptyMap(),
        stepObserver: UiNavigationStepObserver? = null,
    ): UiNavigationResult {
        val readCheck = SelfElevationGuard.checkReadTarget(targetId)
        if (!readCheck.allowed) {
            return UiAutomationSupport.failureResult(
                targetId = targetId, args = extras,
                errorCode = readCheck.errorCode ?: AutomationErrorCodes.SELF_ELEVATION_FORBIDDEN,
                message = readCheck.reason ?: "Target read is forbidden",
            )
        }
        val bridge = hostBridge ?: return UiAutomationSupport.failureResult(
            targetId = targetId, args = extras,
            errorCode = UiNavErrorCodes.BRIDGE_UNAVAILABLE,
            message = "UI automation host bridge is not bound",
        )
        return runSerializedOperation("goto", targetId, extras, bridge) { requestId, initialSnapshot ->
            UiNavigationExecutor.executeGoto(
                requestId, targetId, extras, bridge, initialSnapshot, clock, targetRegistry, navigationRegistry, stepObserver,
            )
        }
    }

    suspend fun act(targetId: String, extras: Map<String, String> = emptyMap()): UiNavigationResult {
        val action = extras["action"]?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
            ?: UiNavActions.CLICK
        val elevationCheck = SelfElevationGuard.checkAction(action = action, target = targetId, arguments = extras)
        if (!elevationCheck.allowed) {
            return UiAutomationSupport.failureResult(
                targetId = targetId, args = extras,
                errorCode = elevationCheck.errorCode ?: AutomationErrorCodes.SELF_ELEVATION_FORBIDDEN,
                message = elevationCheck.reason ?: "Action violates self-elevation boundary",
            )
        }
        val descriptor = targetRegistry.findTarget(targetId)
        if (descriptor?.protectedFromMutation == true) {
            return UiAutomationSupport.failureResult(
                targetId = targetId, args = extras,
                errorCode = AutomationErrorCodes.SELF_ELEVATION_FORBIDDEN,
                message = "Target '$targetId' is protected against automation mutation",
            )
        }
        val targetType = AutomationTargetType.fromWireName(descriptor?.type) ?: AutomationTargetType.CUSTOM
        if (!actionRegistry.isActionSupported(targetId, targetType, action)) {
            return UiAutomationSupport.failureResult(
                targetId = targetId, args = extras,
                errorCode = UiNavErrorCodes.UNSUPPORTED_ACTION,
                message = "Unsupported UI action '$action'",
            )
        }
        val bridge = hostBridge ?: return UiAutomationSupport.failureResult(
            targetId = targetId, args = extras,
            errorCode = UiNavErrorCodes.BRIDGE_UNAVAILABLE,
            message = "UI automation host bridge is not bound",
        )
        return runSerializedOperation("act", targetId, extras, bridge) { requestId, initialSnapshot ->
            UiNavigationExecutor.executeAct(
                requestId, targetId, targetType, action, extras, bridge, initialSnapshot, actionRegistry,
            )
        }
    }

    suspend fun waitFor(
        targetId: String? = null,
        extras: Map<String, String> = emptyMap(),
    ): UiWaitResponse {
        val condition = extras["condition"]?.trim()?.takeIf { it.isNotEmpty() } ?: "visible"
        val bridge = hostBridge ?: return UiWaitResponse(
            ok = false, condition = condition, met = false, targetId = targetId,
            errorCode = UiNavErrorCodes.BRIDGE_UNAVAILABLE,
        )
        val timeoutMs = extras["timeoutMs"]?.trim()?.toLongOrNull()?.coerceIn(0L, MAX_WAIT_TIMEOUT_MS)
            ?: DEFAULT_WAIT_TIMEOUT_MS
        val pollMs = extras["pollIntervalMs"]?.trim()?.toLongOrNull()?.coerceIn(10L, MAX_POLL_INTERVAL_MS)
            ?: DEFAULT_POLL_INTERVAL_MS
        val startMs = clock.elapsedRealtimeMillis()

        var lastEval = WaitEval(met = false, expected = condition, actual = "pending")
        while (true) {
            if (!sessionManager.isSessionActive()) {
                return UiWaitResponse(
                    ok = false, condition = condition, met = false, targetId = targetId,
                    expected = lastEval.expected, actual = lastEval.actual,
                    waitedMs = (clock.elapsedRealtimeMillis() - startMs).coerceAtLeast(0L),
                    errorCode = AutomationErrorCodes.SESSION_INACTIVE,
                )
            }
            val snapshot = bridge.currentSnapshot()
            val inspection = if (!targetId.isNullOrBlank()) {
                runSuspendCatching { bridge.inspectTarget(targetId, extras) }.getOrNull()
            } else {
                null
            }
            lastEval = UiAutomationSupport.evaluateWaitCondition(condition, targetId, extras, snapshot, inspection)
            val waited = (clock.elapsedRealtimeMillis() - startMs).coerceAtLeast(0L)
            if (lastEval.met) {
                return UiWaitResponse(
                    ok = true, condition = condition, met = true, targetId = targetId,
                    expected = lastEval.expected, actual = lastEval.actual, waitedMs = waited,
                )
            }
            if (waited >= timeoutMs) {
                return UiWaitResponse(
                    ok = false, condition = condition, met = false, targetId = targetId,
                    expected = lastEval.expected, actual = lastEval.actual,
                    waitedMs = waited, errorCode = UiNavErrorCodes.TIMEOUT,
                )
            }
            delay(pollMs)
        }
    }

    suspend fun assertTarget(targetId: String, extras: Map<String, String> = emptyMap()): UiAssertResponse {
        val bridge = hostBridge ?: return UiAssertResponse(
            ok = false, okAssertion = false, targetId = targetId,
            checks = listOf(UiAssertCheck("bridge", "available", "unavailable", passed = false)),
        )
        val snapshot = bridge.currentSnapshot()
        val inspection = runSuspendCatching { bridge.inspectTarget(targetId, extras) }
            .getOrElse { UiTargetInspection(found = false) }
        val checks = UiAutomationSupport.evaluateAssertions(extras, snapshot, inspection)
        val passed = checks.isNotEmpty() && checks.all { it.passed }
        return UiAssertResponse(ok = passed, okAssertion = passed, targetId = targetId, checks = checks)
    }

    private suspend fun runSerializedOperation(
        operationPrefix: String,
        targetId: String,
        extras: Map<String, String>,
        bridge: UiAutomationHostBridge,
        block: suspend (requestId: String, initialSnapshot: UiHostSnapshot) -> Pair<UiNavigationResult, Boolean>,
    ): UiNavigationResult {
        val callerRequestId = extras["requestId"]?.trim()?.takeIf { it.isNotEmpty() }
        if (callerRequestId != null) {
            val validation = AdbCallerGuard.validateRequestId(callerRequestId)
            if (validation is RequestIdValidationResult.Invalid) {
                return UiAutomationSupport.failureResult(
                    targetId = targetId, args = extras,
                    errorCode = validation.errorCode, message = validation.reason,
                )
            }
        }
        if (!operationMutex.tryLock()) {
            return UiAutomationSupport.failureResult(
                requestId = callerRequestId, targetId = targetId, args = extras,
                status = UiNavStatuses.BUSY, errorCode = UiNavErrorCodes.BUSY,
                message = "Another UI automation operation is currently running",
            )
        }

        val requestId = callerRequestId ?: "$operationPrefix-${requestSeq.incrementAndGet()}"
        var navStarted = false
        try {
            val guardDecision = lifecycleGuard.beginNavigation(requestId)
            if (!guardDecision.allowed) {
                return UiAutomationSupport.failureResult(
                    requestId = requestId, targetId = targetId, args = extras,
                    status = UiNavStatuses.INTERRUPTED, navigationStatus = UiNavStatuses.INTERRUPTED,
                    errorCode = AutomationErrorCodes.LIFECYCLE_INTERRUPTED,
                    message = "Navigation blocked by lifecycle state: ${guardDecision.reason}",
                )
            }
            navStarted = true

            var opHolder: ActiveOperation? = null
            when (
                requestRegistry.register(requestId, "$operationPrefix:$targetId") {
                    opHolder?.let { op ->
                        op.cancelledByCaller.set(true)
                        op.job.cancel(CancellationException("cancelled_by_caller"))
                    }
                }
            ) {
                is RequestRegistrationResult.Conflict -> return UiAutomationSupport.failureResult(
                    requestId = requestId, targetId = targetId, args = extras,
                    errorCode = AutomationErrorCodes.REQUEST_CONFLICT, message = "Duplicate requestId '$requestId'",
                )
                is RequestRegistrationResult.CapacityExceeded -> return UiAutomationSupport.failureResult(
                    requestId = requestId, targetId = targetId, args = extras,
                    errorCode = AutomationErrorCodes.REGISTRY_FULL, message = "Automation request registry is full",
                )
                is RequestRegistrationResult.Registered -> Unit
            }

            requestRegistry.markRunning(requestId, navigationStatus = NavigationStatus.RUNNING)
            val initialSnapshot = bridge.currentSnapshot()
            var produced: Pair<UiNavigationResult, Boolean>? = null

            // supervisorScope isolates workerJob cancellation on touch/revocation so caller frames stay intact.
            supervisorScope {
                val workerJob = launch(start = CoroutineStart.LAZY) {
                    produced = runSuspendCatching { block(requestId, initialSnapshot) }.getOrElse { err ->
                        val cur = bridge.currentSnapshot()
                        UiAutomationSupport.failureResult(
                            requestId = requestId, targetId = targetId, args = extras,
                            from = initialSnapshot.currentPage, page = cur.currentPage, revision = cur.revision,
                            errorCode = AutomationErrorCodes.EXECUTION_FAILED,
                            message = err.message ?: "UI automation operation failed",
                        ) to false
                    }
                }
                val op = ActiveOperation(requestId = requestId, job = workerJob)
                opHolder = op
                activeOpRef.set(op)
                workerJob.start()
                workerJob.join()
            }

            val completedOp = activeOpRef.getAndSet(null)
            val interruptCategory = completedOp?.interruptedCategory?.get()
            val (result, mutationCommitted) = resolveTerminalOutcome(
                requestId, targetId, extras, initialSnapshot, bridge.currentSnapshot(), completedOp, produced,
            )
            recordRegistryOutcome(requestId, result, mutationCommitted, interruptCategory)
            return result
        } finally {
            activeOpRef.set(null)
            if (navStarted) lifecycleGuard.endNavigation(requestId)
            operationMutex.unlock()
        }
    }

    private fun resolveTerminalOutcome(
        requestId: String,
        targetId: String,
        extras: Map<String, String>,
        initialSnapshot: UiHostSnapshot,
        currentSnapshot: UiHostSnapshot,
        op: ActiveOperation?,
        produced: Pair<UiNavigationResult, Boolean>?,
    ): Pair<UiNavigationResult, Boolean> {
        val category = op?.interruptedCategory?.get()
        val reason = op?.interruptedReason?.get()
        val cancelledByCaller = op?.cancelledByCaller?.get() == true
        return when {
            category == AutomationInterruptCategory.NAVIGATION_INTERRUPTED -> {
                val navStatus = if (reason == AutomationLifecycleGuard.REASON_USER_TOUCH_DOWN) {
                    UiNavStatuses.USER_INTERRUPTED
                } else {
                    UiNavStatuses.CANCELLED
                }
                UiAutomationSupport.failureResult(
                    requestId = requestId, targetId = targetId, args = extras,
                    from = initialSnapshot.currentPage, page = currentSnapshot.currentPage,
                    revision = currentSnapshot.revision, status = navStatus, navigationStatus = navStatus,
                    errorCode = AutomationErrorCodes.LIFECYCLE_INTERRUPTED,
                    message = reason ?: "Navigation interrupted",
                ) to false
            }
            category == AutomationInterruptCategory.SESSION_REVOKED -> UiAutomationSupport.failureResult(
                requestId = requestId, targetId = targetId, args = extras,
                from = initialSnapshot.currentPage, page = currentSnapshot.currentPage,
                revision = currentSnapshot.revision, status = UiNavStatuses.CANCELLED,
                navigationStatus = UiNavStatuses.CANCELLED, errorCode = AutomationErrorCodes.SESSION_INACTIVE,
                message = reason ?: "Session revoked during navigation",
            ) to false
            cancelledByCaller || produced == null -> UiAutomationSupport.failureResult(
                requestId = requestId, targetId = targetId, args = extras,
                from = initialSnapshot.currentPage, page = currentSnapshot.currentPage,
                revision = currentSnapshot.revision, status = UiNavStatuses.CANCELLED,
                navigationStatus = UiNavStatuses.CANCELLED, errorCode = AutomationErrorCodes.LIFECYCLE_INTERRUPTED,
                message = "Operation cancelled",
            ) to false
            else -> produced
        }
    }

    private fun recordRegistryOutcome(
        requestId: String,
        result: UiNavigationResult,
        mutationCommitted: Boolean,
        interruptCategory: AutomationInterruptCategory?,
    ) {
        val resultJson = AutomationJson.encodeToString(result)
        if (result.ok) {
            val mutationStatus = if (mutationCommitted) {
                lifecycleGuard.recordCommittedMutation(requestId)
                MutationStatus.COMMITTED
            } else {
                MutationStatus.NONE
            }
            requestRegistry.completeSuccess(
                requestId = requestId, resultJson = resultJson,
                navigationStatus = NavigationStatus.SUCCEEDED, mutationStatus = mutationStatus,
            )
        } else {
            val state = when (result.navigationStatus) {
                UiNavStatuses.USER_INTERRUPTED -> RequestLifecycleState.INTERRUPTED
                UiNavStatuses.CANCELLED -> RequestLifecycleState.CANCELLED
                else -> RequestLifecycleState.FAILED
            }
            requestRegistry.completeFailure(
                requestId = requestId, errorCode = result.errorCode ?: UiNavErrorCodes.STEP_FAILED,
                message = result.message ?: "UI automation operation failed",
                resultJson = resultJson, state = state, interruptCategory = interruptCategory,
            )
        }
    }

    private fun onLifecycleEvent(event: AutomationLifecycleEvent) {
        val op = activeOpRef.get() ?: return
        val applies = event.affectedRequestIds.isEmpty() || op.requestId in event.affectedRequestIds
        if (!applies) return
        if (event.category == AutomationInterruptCategory.NAVIGATION_INTERRUPTED ||
            event.category == AutomationInterruptCategory.SESSION_REVOKED
        ) {
            op.interruptedCategory.compareAndSet(null, event.category)
            op.interruptedReason.compareAndSet(null, event.reason)
            op.job.cancel(CancellationException(event.reason))
        }
    }

    companion object {
        const val DEFAULT_WAIT_TIMEOUT_MS: Long = 5_000L
        const val MAX_WAIT_TIMEOUT_MS: Long = 30_000L
        const val DEFAULT_POLL_INTERVAL_MS: Long = 50L
        const val MAX_POLL_INTERVAL_MS: Long = 1_000L

        fun createForTesting(
            sessionManager: AdbAutomationSessionManager,
            lifecycleGuard: AutomationLifecycleGuard,
            requestRegistry: AutomationRequestRegistry,
            hostBridge: UiAutomationHostBridge?,
            clock: MonotonicClock,
            targetRegistry: TargetRegistry = TargetRegistry.Empty,
            navigationRegistry: NavigationRegistry = NavigationRegistry.Empty,
            actionRegistry: ActionRegistry = ActionRegistry.Empty,
        ): UiAutomationEngine = UiAutomationEngine(
            sessionManager, lifecycleGuard, requestRegistry, hostBridge, clock, targetRegistry, navigationRegistry, actionRegistry,
        )
    }
}
