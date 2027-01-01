package com.amplayer.navidrome.core.automation.navigation

import com.amplayer.navidrome.core.automation.registry.ActionRegistry
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.automation.registry.NavigationRegistry
import com.amplayer.navidrome.core.automation.registry.TargetRegistry
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.automation.spi.UiAutomationHostBridge
import com.amplayer.navidrome.core.automation.spi.UiHostSnapshot
import com.amplayer.navidrome.core.automation.spi.UiStepExecutionOutcome
import java.util.Locale

/**
 * Optional lifecycle observer receiving step boundaries and settle checkpoints during `goto`.
 */
interface UiNavigationStepObserver {
    suspend fun onBeforeNavigation(requestId: String, targetId: String, snapshot: UiHostSnapshot) {}

    suspend fun onStepStarted(requestId: String, step: UiNavStepSpec, snapshot: UiHostSnapshot) {}

    suspend fun onStepCompleted(
        requestId: String,
        step: UiNavStepSpec,
        record: UiNavStepRecord,
        settled: Boolean,
        snapshot: UiHostSnapshot,
    ) {}

    suspend fun onStepFailed(
        requestId: String,
        step: UiNavStepSpec,
        errorCode: String?,
        snapshot: UiHostSnapshot,
    ) {}

    suspend fun onNavigationTargetStable(
        requestId: String,
        targetId: String,
        snapshot: UiHostSnapshot,
        extras: Map<String, String>,
    ) {}
}

/**
 * Executes planned `goto` step sequences and `act` actions against [UiAutomationHostBridge],
 * enforcing settle waits, duplicate candidate disambiguation, and `coords_only` inspection.
 */
internal object UiNavigationExecutor {

    suspend fun executeGoto(
        requestId: String,
        targetId: String,
        extras: Map<String, String>,
        bridge: UiAutomationHostBridge,
        initialSnapshot: UiHostSnapshot,
        clock: MonotonicClock,
        targetRegistry: TargetRegistry = TargetRegistry.Empty,
        navigationRegistry: NavigationRegistry = NavigationRegistry.Empty,
        stepObserver: UiNavigationStepObserver? = null,
    ): Pair<UiNavigationResult, Boolean> {
        val via = extras["via"]?.trim()?.takeIf { it.isNotEmpty() }
        val expectedRevision = extras["expectedRevision"]?.trim()?.toLongOrNull()
        val plan = UiNavigationPlanner.plan(
            initialSnapshot, targetId, extras, via, expectedRevision, targetRegistry, navigationRegistry,
        )
        if (!plan.reachable) {
            return UiAutomationSupport.failureResult(
                requestId = requestId, targetId = targetId, args = extras,
                from = initialSnapshot.currentPage, page = initialSnapshot.currentPage,
                revision = initialSnapshot.revision,
                errorCode = plan.blockerCode ?: UiNavErrorCodes.STEP_FAILED,
                message = plan.blockerReason ?: "Target '$targetId' is unreachable",
            ) to false
        }

        val effectiveArgs = LinkedHashMap(extras)
        var resolvedEntryId = effectiveArgs["entryId"]?.trim()?.takeIf { it.isNotEmpty() }

        if (plan.steps.isEmpty()) {
            stepObserver?.onBeforeNavigation(requestId, targetId, initialSnapshot)
            val inspection = bridge.inspectTarget(targetId, effectiveArgs)
            val err = UiAutomationSupport.checkDisambiguation(
                requestId, targetId, effectiveArgs, initialSnapshot, inspection.candidates,
            ) { resolved ->
                resolved.entryId?.let {
                    resolvedEntryId = it
                    effectiveArgs["entryId"] = it
                }
            }
            if (err != null) return err to false
            stepObserver?.onNavigationTargetStable(requestId, targetId, initialSnapshot, effectiveArgs)
            return UiNavigationResult(
                requestId = requestId, ok = true, status = UiNavStatuses.ALREADY_THERE,
                navigationStatus = UiNavStatuses.SUCCEEDED, revision = initialSnapshot.revision,
                from = initialSnapshot.currentPage, page = initialSnapshot.currentPage,
                targetId = targetId, args = effectiveArgs,
                visible = inspection.visible, enabled = inspection.enabled,
                settled = inspection.settled && initialSnapshot.settled,
                settleReason = inspection.settleReason ?: initialSnapshot.settleReason,
                actionExecuted = false, executionMode = UiExecutionMode.SEMANTIC_CALLBACK,
                actualAlignErrorDp = inspection.actualAlignErrorDp,
                entryId = resolvedEntryId ?: inspection.entryId,
                menuOwner = inspection.menuOwner ?: initialSnapshot.openMenuOwner,
                boundsDp = inspection.boundsDp,
                albumZoomUsed = inspection.properties["albumZoomUsed"]?.toBooleanStrictOrNull(),
            ) to false
        }

        val waitForSettled = parseBooleanExtra(extras["waitForSettled"], default = true)
        val settleTimeoutMs = extras["settleTimeoutMs"]?.trim()?.toLongOrNull()
            ?.coerceIn(50L, UiAutomationEngine.MAX_WAIT_TIMEOUT_MS)
            ?: UiAutomationHostBridge.DEFAULT_SETTLE_TIMEOUT_MS
        val records = mutableListOf<UiNavStepRecord>()
        var lastAlignErrorDp: Float? = null
        var lastEntryId: String? = resolvedEntryId
        var lastMenuOwner: String? = null
        var lastBoundsDp: UiRectDp? = null
        var lastSettled = true
        var lastSettleReason: String? = null

        stepObserver?.onBeforeNavigation(requestId, targetId, initialSnapshot)
        for ((stepIdx, step) in plan.steps.withIndex()) {
            val stepParams = LinkedHashMap(step.params)
            if (lastEntryId != null && "entryId" !in stepParams) stepParams["entryId"] = lastEntryId
            val startMs = clock.elapsedRealtimeMillis()
            var stepSpec = step.copy(params = stepParams)
            stepObserver?.onStepStarted(requestId, stepSpec, bridge.currentSnapshot())
            var outcome = executePlannedStep(stepSpec, navigationRegistry, bridge)

            if (!outcome.ok && outcome.candidates.size > 1) {
                when (val res = UiAutomationSupport.resolveDuplicateCandidate(outcome.candidates, effectiveArgs)) {
                    is CandidateResolution.Resolved -> {
                        val candidateEntryId = res.candidate.entryId
                        if (candidateEntryId != null && stepSpec.params["entryId"] != candidateEntryId) {
                            lastEntryId = candidateEntryId
                            effectiveArgs["entryId"] = candidateEntryId
                            stepSpec = stepSpec.copy(params = stepSpec.params + ("entryId" to candidateEntryId))
                            outcome = executePlannedStep(stepSpec, navigationRegistry, bridge)
                        }
                    }
                    is CandidateResolution.Ambiguous -> return UiAutomationSupport.ambiguousResult(
                        requestId, targetId, effectiveArgs, initialSnapshot, bridge.currentSnapshot(),
                        records, step.step, res.candidates,
                    ) to false
                    is CandidateResolution.NotFound -> {
                        val cur = bridge.currentSnapshot()
                        return UiAutomationSupport.failureResult(
                            requestId = requestId, targetId = targetId, args = effectiveArgs,
                            from = initialSnapshot.currentPage, page = cur.currentPage, revision = cur.revision,
                            steps = records, failedStep = step.step, candidates = res.candidates,
                            errorCode = UiNavErrorCodes.TARGET_NOT_FOUND, message = res.reason,
                        ) to false
                    }
                    CandidateResolution.None -> Unit
                }
            }

            if (!outcome.ok) {
                val cur = bridge.currentSnapshot()
                stepObserver?.onStepFailed(requestId, stepSpec, outcome.errorCode, cur)
                return UiAutomationSupport.failureResult(
                    requestId = requestId, targetId = targetId, args = effectiveArgs,
                    from = initialSnapshot.currentPage, page = cur.currentPage, revision = cur.revision,
                    steps = records, failedStep = step.step, candidates = outcome.candidates,
                    errorCode = outcome.errorCode ?: UiNavErrorCodes.STEP_FAILED,
                    message = outcome.message ?: "Navigation step ${step.step} (${step.action}) failed",
                ) to false
            }

            val isFinalStep = stepIdx == plan.steps.lastIndex
            val (stepSettled, stepSettleReason) = if (!waitForSettled && isFinalStep) {
                false to SETTLE_REASON_SKIPPED
            } else {
                bridge.waitForSettledWithReason(settleTimeoutMs)
            }
            lastSettled = stepSettled
            lastSettleReason = stepSettleReason
            val stepRecord = UiNavStepRecord(
                step = step.step, action = step.action, from = step.from,
                to = outcome.newPage ?: step.to,
                durationMs = (clock.elapsedRealtimeMillis() - startMs).coerceAtLeast(0L),
                executionMode = outcome.executionMode,
            )
            records += stepRecord
            stepObserver?.onStepCompleted(requestId, stepSpec, stepRecord, lastSettled, bridge.currentSnapshot())
            outcome.actualAlignErrorDp?.let { lastAlignErrorDp = it }
            outcome.entryId?.let {
                lastEntryId = it
                effectiveArgs["entryId"] = it
            }
            outcome.menuOwner?.let { lastMenuOwner = it }
            outcome.boundsDp?.let { lastBoundsDp = it }
        }

        val finalSnapshot = bridge.currentSnapshot()
        val inspection = bridge.inspectTarget(targetId, effectiveArgs)
        val finalErr = UiAutomationSupport.checkDisambiguation(
            requestId, targetId, effectiveArgs, finalSnapshot, inspection.candidates, records,
        ) { resolved -> resolved.entryId?.let { lastEntryId = it } }
        if (finalErr != null) return finalErr to false
        stepObserver?.onNavigationTargetStable(requestId, targetId, finalSnapshot, effectiveArgs)

        return UiNavigationResult(
            requestId = requestId, ok = true, status = UiNavStatuses.OK,
            navigationStatus = UiNavStatuses.SUCCEEDED, revision = finalSnapshot.revision,
            from = initialSnapshot.currentPage, page = finalSnapshot.currentPage,
            targetId = targetId, args = effectiveArgs, steps = records,
            visible = inspection.visible, enabled = inspection.enabled,
            settled = inspection.settled && lastSettled && finalSnapshot.settled,
            settleReason = lastSettleReason ?: inspection.settleReason ?: finalSnapshot.settleReason,
            actionExecuted = false,
            executionMode = records.lastOrNull()?.executionMode ?: UiExecutionMode.SEMANTIC_CALLBACK,
            actualAlignErrorDp = inspection.actualAlignErrorDp ?: lastAlignErrorDp,
            entryId = lastEntryId ?: inspection.entryId,
            menuOwner = inspection.menuOwner ?: lastMenuOwner ?: finalSnapshot.openMenuOwner,
            boundsDp = inspection.boundsDp ?: lastBoundsDp,
            albumZoomUsed = inspection.properties["albumZoomUsed"]?.toBooleanStrictOrNull(),
        ) to false
    }

    suspend fun executeAct(
        requestId: String,
        targetId: String,
        targetType: AutomationTargetType,
        action: String,
        extras: Map<String, String>,
        bridge: UiAutomationHostBridge,
        initialSnapshot: UiHostSnapshot,
        actionRegistry: ActionRegistry = ActionRegistry.Empty,
    ): Pair<UiNavigationResult, Boolean> {
        val expectedRevision = extras["expectedRevision"]?.trim()?.toLongOrNull()
        if (expectedRevision != null && expectedRevision != initialSnapshot.revision) {
            return UiAutomationSupport.failureResult(
                requestId = requestId, targetId = targetId, args = extras,
                from = initialSnapshot.currentPage, page = initialSnapshot.currentPage,
                revision = initialSnapshot.revision, errorCode = UiNavErrorCodes.STALE_TARGET,
                message = "Expected revision $expectedRevision does not match live revision ${initialSnapshot.revision}",
            ) to false
        }

        val inputMode = extras["inputMode"]?.trim()?.lowercase(Locale.ROOT) ?: "semantic"
        val effectiveArgs = LinkedHashMap(extras)
        var resolvedEntryId = effectiveArgs["entryId"]?.trim()?.takeIf { it.isNotEmpty() }

        if (inputMode == "coords_only") {
            val inspection = bridge.inspectTarget(targetId, effectiveArgs)
            val err = UiAutomationSupport.checkDisambiguation(
                requestId, targetId, effectiveArgs, initialSnapshot, inspection.candidates,
            ) { resolved -> resolved.entryId?.let { resolvedEntryId = it } }
            if (err != null) return err to false
            if (!inspection.found || inspection.boundsDp == null || inspection.boundsDp.isEmpty) {
                return UiAutomationSupport.failureResult(
                    requestId = requestId, targetId = targetId, args = effectiveArgs,
                    from = initialSnapshot.currentPage, page = initialSnapshot.currentPage,
                    revision = initialSnapshot.revision, errorCode = UiNavErrorCodes.TARGET_NOT_FOUND,
                    message = "Target '$targetId' has no visible bounds for coords_only mode",
                ) to false
            }
            return UiNavigationResult(
                requestId = requestId, ok = true, status = UiNavStatuses.COORDS_RETURNED,
                navigationStatus = UiNavStatuses.SUCCEEDED, revision = initialSnapshot.revision,
                from = initialSnapshot.currentPage, page = initialSnapshot.currentPage,
                targetId = targetId, args = effectiveArgs,
                visible = inspection.visible, enabled = inspection.enabled,
                settled = inspection.settled && initialSnapshot.settled,
                settleReason = inspection.settleReason ?: initialSnapshot.settleReason,
                actionExecuted = false, executionMode = UiExecutionMode.COORDS_RETURNED,
                entryId = resolvedEntryId ?: inspection.entryId,
                menuOwner = inspection.menuOwner ?: initialSnapshot.openMenuOwner,
                boundsDp = inspection.boundsDp,
            ) to false
        }

        val adapter = actionRegistry.findAdapter(targetId, targetType, action)
        val outcome = if (adapter != null) {
            adapter.execute(targetId, action, effectiveArgs)
        } else {
            bridge.executeAction(targetId, action, effectiveArgs)
        }
        if (!outcome.ok && outcome.candidates.size > 1) {
            val cur = bridge.currentSnapshot()
            return when (val res = UiAutomationSupport.resolveDuplicateCandidate(outcome.candidates, effectiveArgs)) {
                is CandidateResolution.Ambiguous -> UiAutomationSupport.ambiguousResult(
                    requestId, targetId, effectiveArgs, initialSnapshot, cur, emptyList(), null, res.candidates,
                ) to false
                is CandidateResolution.NotFound -> UiAutomationSupport.failureResult(
                    requestId = requestId, targetId = targetId, args = effectiveArgs,
                    from = initialSnapshot.currentPage, page = cur.currentPage, revision = cur.revision,
                    candidates = res.candidates, errorCode = UiNavErrorCodes.TARGET_NOT_FOUND, message = res.reason,
                ) to false
                else -> UiAutomationSupport.failureResult(
                    requestId = requestId, targetId = targetId, args = effectiveArgs,
                    from = initialSnapshot.currentPage, page = cur.currentPage, revision = cur.revision,
                    candidates = outcome.candidates, errorCode = outcome.errorCode ?: UiNavErrorCodes.STEP_FAILED,
                    message = outcome.message ?: "Action '$action' on '$targetId' failed",
                ) to false
            }
        }

        val shouldSettle = parseBooleanExtra(extras["settle"] ?: extras["waitForSettled"], default = true)
        val (settled, settleReason) = when {
            !outcome.ok -> false to null
            !shouldSettle -> false to SETTLE_REASON_SKIPPED
            else -> bridge.waitForSettledWithReason()
        }
        val finalSnapshot = bridge.currentSnapshot()
        return UiNavigationResult(
            requestId = requestId, ok = outcome.ok,
            status = if (outcome.ok) UiNavStatuses.OK else (outcome.errorCode ?: UiNavErrorCodes.STEP_FAILED),
            navigationStatus = if (outcome.ok) UiNavStatuses.SUCCEEDED else UiNavStatuses.FAILED,
            revision = finalSnapshot.revision, from = initialSnapshot.currentPage, page = finalSnapshot.currentPage,
            targetId = targetId, args = effectiveArgs,
            visible = outcome.visible ?: outcome.ok,
            enabled = outcome.enabled ?: outcome.ok,
            checked = outcome.checked,
            selected = outcome.selected,
            value = outcome.value,
            settled = settled && finalSnapshot.settled,
            settleReason = settleReason ?: finalSnapshot.settleReason,
            actionExecuted = outcome.actionExecuted,
            executionMode = outcome.executionMode, entryId = outcome.entryId ?: resolvedEntryId,
            menuOwner = outcome.menuOwner ?: finalSnapshot.openMenuOwner,
            candidates = outcome.candidates, boundsDp = outcome.boundsDp,
            errorCode = outcome.errorCode, message = outcome.message,
        ) to outcome.mutationCommitted
    }

    private suspend fun executePlannedStep(
        step: UiNavStepSpec,
        navigationRegistry: NavigationRegistry,
        bridge: UiAutomationHostBridge,
    ): UiStepExecutionOutcome {
        val handler = navigationRegistry.findStepHandler(step)
        return if (handler != null) handler.execute(step) else bridge.executeStep(step)
    }

    internal fun parseBooleanExtra(raw: String?, default: Boolean): Boolean =
        when (raw?.trim()?.lowercase(Locale.ROOT)) {
            null, "" -> default
            "false", "0", "no" -> false
            "true", "1", "yes" -> true
            else -> default
        }

    private const val SETTLE_REASON_SKIPPED: String = "skipped_by_caller"
}
