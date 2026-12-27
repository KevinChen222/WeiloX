package com.amplayer.navidrome.core.automation.plugintest

import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AdbPreAuthSessionController
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.source.plugin.testing.PluginDeclarativeTestPlan
import com.amplayer.navidrome.core.source.plugin.testing.PluginDeclarativeTestStep
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestLayer
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestRootCauseCategory
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestRunReport
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestRunStatus
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestStepReport
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestStepStatus
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestSuiteId
import java.util.Optional
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Outcome returned when starting or running a plugin test suite or declarative plan.
 */
sealed interface PluginTestRunOutcome {
    data class Completed(val report: PluginTestRunReport) : PluginTestRunOutcome
    data class Rejected(val errorCode: String, val message: String) : PluginTestRunOutcome
}

/**
 * Outcome of cancelling an active or finished plugin test run.
 */
sealed interface PluginTestCancelOutcome {
    data class Cancelled(val runId: String, val requestId: String, val report: PluginTestRunReport) : PluginTestCancelOutcome
    data class AlreadyTerminal(val runId: String, val status: PluginTestRunStatus) : PluginTestCancelOutcome
    data object NotFound : PluginTestCancelOutcome
}

/**
 * Conservative serial orchestrator for plugin contract, runtime, and integration tests.
 *
 * Enforces scope ceilings, per-`pluginId` pre-auth bounds, immediate circuit-breaking on
 * `RATE_LIMITED` / `VERIFICATION_REQUIRED` / `AUTH_EXPIRED`, playback context snapshot/restore,
 * opaque entity ref chaining, cancellation by `runId` or `requestId`, and strict report redaction.
 */
@Singleton
class PluginTestRunner private constructor(
    private val sessionManager: AdbAutomationSessionManager,
    private val preAuthController: AdbPreAuthSessionController?,
    private val caseRegistry: PluginTestCaseRegistry,
    private val entityRefCache: PluginTestEntityRefCache,
    private val clock: MonotonicClock,
    private val wallClockMs: () -> Long,
    private val runtimeSpi: PluginTestRuntimeSpi?,
    private val playbackSpi: PluginPlaybackTestSpi?,
    private val integrationSpi: PluginIntegrationTestSpi?,
    private val maxRetainedRuns: Int,
) {
    @Inject
    constructor(
        sessionManager: AdbAutomationSessionManager,
        preAuthController: AdbPreAuthSessionController,
        caseRegistry: PluginTestCaseRegistry,
        entityRefCache: PluginTestEntityRefCache,
        clock: MonotonicClock,
        optionalRuntimeSpi: Optional<PluginTestRuntimeSpi>,
        optionalPlaybackSpi: Optional<PluginPlaybackTestSpi>,
        optionalIntegrationSpi: Optional<PluginIntegrationTestSpi>,
    ) : this(
        sessionManager = sessionManager,
        preAuthController = preAuthController,
        caseRegistry = caseRegistry,
        entityRefCache = entityRefCache,
        clock = clock,
        wallClockMs = { System.currentTimeMillis() },
        runtimeSpi = optionalRuntimeSpi.orElse(null),
        playbackSpi = optionalPlaybackSpi.orElse(null),
        integrationSpi = optionalIntegrationSpi.orElse(null),
        maxRetainedRuns = DEFAULT_MAX_RETAINED_RUNS,
    )

    init {
        sessionManager.addRevocationListener { event ->
            cancelAllActiveRuns(reason = event.reason)
        }
    }

    private class TrackedRun(
        val runId: String,
        val requestId: String,
        val pluginId: String,
        @Volatile var job: Job? = null,
        @Volatile var cancelled: Boolean = false,
        @Volatile var cancelReason: String? = null,
        @Volatile var report: PluginTestRunReport,
    )

    private val serialMutex = Mutex()
    private val storeLock = Any()
    private val runSeq = AtomicLong(0L)
    private val runsById = LinkedHashMap<String, TrackedRun>()
    private val runIdByRequestId = LinkedHashMap<String, String>()

    internal val cachedEntityRefs: PluginTestEntityRefCache
        get() = entityRefCache

    suspend fun runSuite(
        requestId: String,
        pluginId: String,
        suiteId: PluginTestSuiteId,
        layerFilter: PluginTestLayer? = null,
        seedParams: Map<String, String> = emptyMap(),
        restorePlaybackContext: Boolean = true,
        maxHttpRequests: Int = PluginDeclarativeTestPlan.DEFAULT_MAX_HTTP_REQUESTS,
        stopOnFirstFailure: Boolean = false,
    ): PluginTestRunOutcome {
        val cleanPluginId = pluginId.trim()
        checkPluginTestAuthorization(cleanPluginId)?.let { return it }
        PluginTestPlanValidator.validateParams(seedParams, "suite '${suiteId.wireName}'")?.let { invalid ->
            return PluginTestRunOutcome.Rejected(invalid.errorCode, invalid.message)
        }

        val inspection = inspectTargetPlugin(cleanPluginId)
            ?: return PluginTestRunOutcome.Rejected(
                AutomationErrorCodes.NOT_FOUND,
                if (runtimeSpi == null) "PluginTestRuntimeSpi is not registered" else "Plugin '$cleanPluginId' not found",
            )

        val cases = caseRegistry.casesForSuite(suiteId, inspection.kind, layerFilter)
        if (cases.isEmpty()) {
            return PluginTestRunOutcome.Rejected(
                AutomationErrorCodes.NOT_FOUND,
                "No test cases registered for suite '${suiteId.wireName}' and kind '${inspection.kind.name}'",
            )
        }

        val steps = cases.mapIndexed { idx, def ->
            PluginDeclarativeTestStep(
                stepId = "step_${idx + 1}",
                caseId = def.caseId,
                layer = def.layer,
                params = seedParams,
            ) to def
        }
        return executePlanInternal(
            requestId = requestId,
            inspection = inspection,
            suiteId = suiteId.wireName,
            planId = null,
            resolvedSteps = steps,
            restorePlaybackContext = restorePlaybackContext,
            maxHttpRequests = maxHttpRequests.coerceIn(1, PluginDeclarativeTestPlan.MAX_ALLOWED_HTTP_REQUESTS),
            stopOnFirstFailure = stopOnFirstFailure,
            skipUnauthorizedCases = true,
        )
    }

    suspend fun runDeclarativePlan(
        requestId: String,
        plan: PluginDeclarativeTestPlan,
    ): PluginTestRunOutcome {
        val cleanPluginId = plan.pluginId.trim()
        checkPluginTestAuthorization(cleanPluginId)?.let { return it }

        val inspection = inspectTargetPlugin(cleanPluginId)
            ?: return PluginTestRunOutcome.Rejected(
                AutomationErrorCodes.NOT_FOUND,
                if (runtimeSpi == null) "PluginTestRuntimeSpi is not registered" else "Plugin '$cleanPluginId' not found",
            )

        return when (
            val validation = PluginTestPlanValidator.validate(
                plan = plan,
                caseRegistry = caseRegistry,
                sessionManager = sessionManager,
                preAuthController = preAuthController,
                inspection = inspection,
            )
        ) {
            is PlanValidationResult.Invalid -> PluginTestRunOutcome.Rejected(validation.errorCode, validation.message)
            is PlanValidationResult.Valid -> executePlanInternal(
                requestId = requestId,
                inspection = inspection,
                suiteId = null,
                planId = validation.plan.planId,
                resolvedSteps = validation.resolvedCases,
                restorePlaybackContext = validation.plan.restorePlaybackContext,
                maxHttpRequests = validation.plan.maxHttpRequests,
                stopOnFirstFailure = validation.plan.stopOnFirstFailure,
                skipUnauthorizedCases = false,
            )
        }
    }

    fun findReport(runIdOrRequestId: String): PluginTestRunReport? {
        val key = runIdOrRequestId.trim()
        if (key.isEmpty()) return null
        return synchronized(storeLock) {
            val resolvedId = if (key in runsById) key else runIdByRequestId[key]
            resolvedId?.let { runsById[it]?.report }
        }
    }

    fun listRecentReports(limit: Int = 20): List<PluginTestRunReport> = synchronized(storeLock) {
        runsById.values.map { it.report }.asReversed().take(limit.coerceIn(1, maxRetainedRuns))
    }

    fun cancelRun(runIdOrRequestId: String, reason: String = "cancelled_by_caller"): PluginTestCancelOutcome {
        val key = runIdOrRequestId.trim()
        val cleanReason = reason.trim().ifEmpty { "cancelled_by_caller" }
        var jobToCancel: Job? = null
        var runIdToInvalidate: String? = null
        val outcome = synchronized(storeLock) {
            val resolvedId = if (key in runsById) key else runIdByRequestId[key]
            val tracked = resolvedId?.let(runsById::get) ?: return@synchronized PluginTestCancelOutcome.NotFound
            if (tracked.report.status.isTerminal) {
                return@synchronized PluginTestCancelOutcome.AlreadyTerminal(tracked.runId, tracked.report.status)
            }
            tracked.cancelled = true
            tracked.cancelReason = cleanReason
            jobToCancel = tracked.job
            runIdToInvalidate = tracked.runId
            val updated = tracked.report.copy(
                status = PluginTestRunStatus.CANCELLED,
                finishedAtEpochMs = wallClockMs(),
                circuitBreakReason = cleanReason,
            ).sanitized()
            tracked.report = updated
            PluginTestCancelOutcome.Cancelled(tracked.runId, tracked.requestId, updated)
        }
        runIdToInvalidate?.let { entityRefCache.invalidateRun(it) }
        jobToCancel?.cancel(CancellationException(cleanReason))
        return outcome
    }

    fun cancelAllActiveRuns(reason: String = "session_revoked") {
        val activeIds = synchronized(storeLock) {
            runsById.values.filterNot { it.report.status.isTerminal }.map { it.runId }
        }
        for (id in activeIds) {
            cancelRun(id, reason)
        }
    }

    private suspend fun executePlanInternal(
        requestId: String,
        inspection: PluginTestInspectionSnapshot,
        suiteId: String?,
        planId: String?,
        resolvedSteps: List<Pair<PluginDeclarativeTestStep, PluginTestCaseDefinition>>,
        restorePlaybackContext: Boolean,
        maxHttpRequests: Int,
        stopOnFirstFailure: Boolean,
        skipUnauthorizedCases: Boolean,
    ): PluginTestRunOutcome = serialMutex.withLock {
        val runId = "ptf_${runSeq.incrementAndGet()}"
        val startedAtWall = wallClockMs()
        val startedAtMono = clock.elapsedRealtimeMillis()
        val initialReport = PluginTestRunReport(
            requestId = requestId,
            runId = runId,
            pluginId = inspection.pluginId,
            pluginName = inspection.name,
            pluginVersion = inspection.version,
            contentSha256 = inspection.contentSha256,
            hostVersion = inspection.hostVersion,
            suiteId = suiteId,
            planId = planId,
            status = PluginTestRunStatus.RUNNING,
            startedAtEpochMs = startedAtWall,
            totalSteps = resolvedSteps.size,
            logWindowStartMs = startedAtWall,
        )
        val tracked = TrackedRun(
            runId = runId,
            requestId = requestId,
            pluginId = inspection.pluginId,
            job = null,
            report = initialReport,
        )
        registerTrackedRun(tracked)

        val needsPlayback = resolvedSteps.any { (_, def) ->
            AdbAutomationScope.PLUGIN_TEST_PLAYBACK in def.requiredScopes && def.hookName != "scrobble"
        }
        val playbackSnapshot = if (needsPlayback && restorePlaybackContext && playbackSpi != null) {
            runSuspendCatching { playbackSpi.capturePlaybackContext() }.getOrNull()
        } else {
            null
        }

        val stepReports = ArrayList<PluginTestStepReport>(resolvedSteps.size)
        val aliasToRefId = LinkedHashMap<String, String>()
        var remainingHttpBudget = maxHttpRequests
        var circuitBroken = inspection.rateLimitCooldownMs > 0L
        var circuitBreakReason: String? = if (circuitBroken) CIRCUIT_RATE_LIMITED else null
        var stoppedEarly = false

        try {
            coroutineScope {
                val worker = launch(start = CoroutineStart.LAZY) {
                    for ((step, definition) in resolvedSteps) {
                        if (tracked.cancelled || !sessionManager.isSessionActive()) {
                            stepReports += PluginTestRunnerSupport.cancelledStepReport(
                                requestId, runId, step, definition, inspection, tracked.cancelReason ?: "session_revoked",
                            )
                            continue
                        }
                        if (circuitBroken) {
                            stepReports += PluginTestRunnerSupport.blockedStepReport(
                                requestId, runId, step, definition, inspection,
                                "Circuit broken: $circuitBreakReason",
                                PluginTestRunnerSupport.rootCauseForCircuitReason(circuitBreakReason),
                            )
                            continue
                        }
                        if (stoppedEarly) {
                            stepReports += PluginTestRunnerSupport.skippedStepReport(
                                requestId, runId, step, definition, inspection, "Stopped after earlier step failure",
                            )
                            continue
                        }
                        val authBlocker = checkStepAuthorization(definition, inspection)
                        if (authBlocker != null) {
                            stepReports += if (skipUnauthorizedCases) {
                                PluginTestRunnerSupport.blockedStepReport(requestId, runId, step, definition, inspection, authBlocker, null)
                            } else {
                                PluginTestRunnerSupport.failedStepReport(
                                    requestId, runId, step, definition, inspection, authBlocker, "authorization",
                                    PluginTestRootCauseCategory.UNVERIFIED_ROOT_CAUSE,
                                )
                            }
                            continue
                        }

                        val stepReport = PluginTestRunnerSupport.executeSingleStep(
                            requestId = requestId,
                            runId = runId,
                            step = step,
                            definition = definition,
                            inspection = inspection,
                            aliasToRefId = aliasToRefId,
                            maxStepHttp = remainingHttpBudget.coerceAtMost(PluginTestHookExecutionRequest.DEFAULT_STEP_HTTP_BUDGET).coerceAtLeast(0),
                            clock = clock,
                            wallClockMs = wallClockMs,
                            entityRefCache = entityRefCache,
                            runtimeSpi = runtimeSpi,
                            playbackSpi = playbackSpi,
                            integrationSpi = integrationSpi,
                        )
                        remainingHttpBudget = (remainingHttpBudget - stepReport.httpRequestCount).coerceAtLeast(0)
                        stepReports += stepReport

                        PluginTestRunnerSupport.detectCircuitBreakReason(stepReport)?.let { reason ->
                            circuitBroken = true
                            circuitBreakReason = reason
                        }
                        if (stepReport.status == PluginTestStepStatus.FAILED && stopOnFirstFailure && !step.continueOnFailure) {
                            stoppedEarly = true
                        }
                        updateTrackedReport(
                            tracked,
                            PluginTestRunnerSupport.buildRunReport(
                                base = initialReport,
                                steps = stepReports,
                                status = PluginTestRunStatus.RUNNING,
                                finishedAtWall = null,
                                durationMs = (clock.elapsedRealtimeMillis() - startedAtMono).coerceAtLeast(0L),
                                circuitBroken = circuitBroken,
                                circuitBreakReason = circuitBreakReason,
                            ),
                        )
                    }
                }
                tracked.job = worker
                if (tracked.cancelled) {
                    worker.cancel(CancellationException(tracked.cancelReason ?: "cancelled_by_caller"))
                } else {
                    worker.start()
                }
                worker.join()
            }
            if (tracked.cancelled && stepReports.size < resolvedSteps.size) {
                val reason = tracked.cancelReason ?: "cancelled_by_caller"
                for (index in stepReports.size until resolvedSteps.size) {
                    val (step, definition) = resolvedSteps[index]
                    stepReports += PluginTestRunnerSupport.cancelledStepReport(
                        requestId, runId, step, definition, inspection, reason,
                    )
                }
            }
        } finally {
            if (playbackSnapshot != null && playbackSpi != null) {
                withContext(NonCancellable) {
                    runSuspendCatching { playbackSpi.restorePlaybackContext(playbackSnapshot) }
                }
            }
            if (tracked.cancelled) {
                entityRefCache.invalidateRun(runId)
            }
        }

        val finishedAtWall = wallClockMs()
        val durationMs = (clock.elapsedRealtimeMillis() - startedAtMono).coerceAtLeast(0L)
        val finalStatus = PluginTestRunnerSupport.computeRunStatus(tracked.cancelled, circuitBroken, stepReports)
        val finalReport = PluginTestRunnerSupport.buildRunReport(
            base = initialReport,
            steps = stepReports,
            status = finalStatus,
            finishedAtWall = finishedAtWall,
            durationMs = durationMs,
            circuitBroken = circuitBroken,
            circuitBreakReason = circuitBreakReason ?: tracked.cancelReason,
        )
        updateTrackedReport(tracked, finalReport)
        PluginTestRunOutcome.Completed(finalReport)
    }

    private fun checkPluginTestAuthorization(pluginId: String): PluginTestRunOutcome.Rejected? =
        PluginTestRunnerSupport.checkPluginTestAuthorization(pluginId, sessionManager, preAuthController)

    private fun checkStepAuthorization(
        definition: PluginTestCaseDefinition,
        inspection: PluginTestInspectionSnapshot,
    ): String? = PluginTestRunnerSupport.checkStepAuthorization(definition, inspection, sessionManager)

    private suspend fun inspectTargetPlugin(pluginId: String): PluginTestInspectionSnapshot? {
        val spi = runtimeSpi ?: return null
        return runSuspendCatching { spi.inspectPlugin(pluginId) }.getOrNull()
    }

    private fun registerTrackedRun(tracked: TrackedRun) {
        synchronized(storeLock) {
            runsById[tracked.runId] = tracked
            runIdByRequestId[tracked.requestId] = tracked.runId
            val iter = runsById.entries.iterator()
            while (runsById.size > maxRetainedRuns && iter.hasNext()) {
                val oldest = iter.next().value
                if (oldest.report.status.isTerminal) {
                    iter.remove()
                    runIdByRequestId.remove(oldest.requestId)
                } else {
                    break
                }
            }
        }
    }

    private fun updateTrackedReport(tracked: TrackedRun, updated: PluginTestRunReport) {
        synchronized(storeLock) {
            tracked.report = updated
        }
    }

    companion object {
        const val CIRCUIT_RATE_LIMITED: String = PluginTestRunnerSupport.CIRCUIT_RATE_LIMITED
        const val CIRCUIT_VERIFICATION_REQUIRED: String = PluginTestRunnerSupport.CIRCUIT_VERIFICATION_REQUIRED
        const val CIRCUIT_AUTH_EXPIRED: String = PluginTestRunnerSupport.CIRCUIT_AUTH_EXPIRED
        const val DEFAULT_MAX_RETAINED_RUNS: Int = 32

        fun createForTesting(
            sessionManager: AdbAutomationSessionManager,
            preAuthController: AdbPreAuthSessionController? = null,
            caseRegistry: PluginTestCaseRegistry,
            entityRefCache: PluginTestEntityRefCache,
            clock: MonotonicClock,
            wallClockMs: () -> Long = { System.currentTimeMillis() },
            runtimeSpi: PluginTestRuntimeSpi? = null,
            playbackSpi: PluginPlaybackTestSpi? = null,
            integrationSpi: PluginIntegrationTestSpi? = null,
            maxRetainedRuns: Int = DEFAULT_MAX_RETAINED_RUNS,
        ): PluginTestRunner = PluginTestRunner(
            sessionManager = sessionManager,
            preAuthController = preAuthController,
            caseRegistry = caseRegistry,
            entityRefCache = entityRefCache,
            clock = clock,
            wallClockMs = wallClockMs,
            runtimeSpi = runtimeSpi,
            playbackSpi = playbackSpi,
            integrationSpi = integrationSpi,
            maxRetainedRuns = maxRetainedRuns,
        )
    }
}
