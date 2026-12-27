package com.amplayer.navidrome.core.automation.plugintest

import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AdbPreAuthSessionController
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.source.PluginDiagnosticCorrelationScope
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.plugin.testing.PluginDeclarativeTestAssertion
import com.amplayer.navidrome.core.source.plugin.testing.PluginDeclarativeTestStep
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestContractCheck
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestEntityRefPreview
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestRootCauseCategory
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestRunReport
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestRunStatus
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestSanitizer
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestStepReport
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestStepStatus
import java.util.Locale
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Step execution, authorization, report aggregation, assertion evaluation, and circuit-break
 * helpers shared by [PluginTestRunner].
 */
internal object PluginTestRunnerSupport {

    const val CIRCUIT_RATE_LIMITED: String = "rate_limited"
    const val CIRCUIT_VERIFICATION_REQUIRED: String = "verification_required"
    const val CIRCUIT_AUTH_EXPIRED: String = "auth_expired"
    const val MAX_EMITTED_ENTITY_PREVIEW: Int = 5

    private fun extractBatchEntityRefs(itemsJson: String?): List<String> {
        val raw = itemsJson?.trim().orEmpty()
        if (raw.isEmpty()) return emptyList()
        val array = runCatching { AutomationJson.parseToJsonElement(raw) as? JsonArray }.getOrNull() ?: return emptyList()
        return buildList {
            for (elem in array) {
                val obj = elem as? JsonObject ?: continue
                val ref = (obj["entityRef"] as? JsonPrimitive)?.contentOrNull?.trim()
                if (!ref.isNullOrEmpty()) add(ref)
            }
        }
    }

    fun checkPluginTestAuthorization(
        pluginId: String,
        sessionManager: AdbAutomationSessionManager,
        preAuthController: AdbPreAuthSessionController?,
    ): PluginTestRunOutcome.Rejected? {
        if (pluginId.isEmpty()) {
            return PluginTestRunOutcome.Rejected(AutomationErrorCodes.BAD_REQUEST, "pluginId must not be blank")
        }
        val session = sessionManager.currentSnapshot()
        if (!session.isActive) {
            return PluginTestRunOutcome.Rejected(AutomationErrorCodes.SESSION_INACTIVE, "ADB automation session is inactive or expired")
        }
        if (AdbAutomationScope.PLUGIN_TEST_READ !in session.grantedScopes) {
            return PluginTestRunOutcome.Rejected(
                AutomationErrorCodes.SCOPE_DENIED,
                "Missing required scope: ${AdbAutomationScope.PLUGIN_TEST_READ.wireName}",
            )
        }
        if (preAuthController != null && !preAuthController.isPluginTestReadAuthorized(pluginId)) {
            return PluginTestRunOutcome.Rejected(
                AutomationErrorCodes.SCOPE_DENIED,
                "Plugin '$pluginId' is outside pre-authorized plugin test bounds",
            )
        }
        return null
    }

    fun checkStepAuthorization(
        definition: PluginTestCaseDefinition,
        inspection: PluginTestInspectionSnapshot,
        sessionManager: AdbAutomationSessionManager,
    ): String? {
        val session = sessionManager.currentSnapshot()
        val missing = definition.requiredScopes - session.grantedScopes
        if (missing.isNotEmpty()) {
            return "requires_extra_scope: missing ${missing.map { it.wireName }.sorted().joinToString(",")}"
        }
        val playlistOp = definition.requiresAccountPlaylistGrant
        if (playlistOp != null) {
            val acct = inspection.accountRef
            val allowed = !acct.isNullOrBlank() && sessionManager.isPlaylistOperationAllowed(
                serverId = inspection.serverId,
                accountRef = acct,
                operation = playlistOp,
            )
            if (!allowed) {
                return "requires_extra_scope: missing per-account playlist write grant"
            }
        }
        return null
    }

    suspend fun executeSingleStep(
        requestId: String,
        runId: String,
        step: PluginDeclarativeTestStep,
        definition: PluginTestCaseDefinition,
        inspection: PluginTestInspectionSnapshot,
        aliasToRefId: MutableMap<String, String>,
        maxStepHttp: Int,
        clock: MonotonicClock,
        wallClockMs: () -> Long,
        entityRefCache: PluginTestEntityRefCache,
        runtimeSpi: PluginTestRuntimeSpi?,
        playbackSpi: PluginPlaybackTestSpi?,
        integrationSpi: PluginIntegrationTestSpi?,
    ): PluginTestStepReport {
        val mergedParams = LinkedHashMap<String, String>(step.params)
        for ((paramKey, alias) in step.inputRefBindings) {
            aliasToRefId[alias]?.let { mergedParams[paramKey] = it }
        }

        val resolvedEntity = when (
            val primary = resolveOptionalEntityRef(
                mergedParams["entityRef"], "Entity ref", requestId, runId, step, definition, inspection, entityRefCache,
            )
        ) {
            is RefResolution.Ok -> primary.entity
            is RefResolution.Failed -> return primary.report
        }
        val secondaryEntity = when (
            val secondary = resolveOptionalEntityRef(
                mergedParams["secondaryEntityRef"], "Secondary entity ref", requestId, runId, step, definition, inspection, entityRefCache,
            )
        ) {
            is RefResolution.Ok -> secondary.entity
            is RefResolution.Failed -> return secondary.report
        }
        val batchEntitiesByRef = LinkedHashMap<String, PluginTestCachedEntity>()
        resolvedEntity?.let { batchEntitiesByRef[it.refId] = it }
        secondaryEntity?.let { batchEntitiesByRef[it.refId] = it }
        for (refId in extractBatchEntityRefs(mergedParams["itemsJson"])) {
            if (refId in batchEntitiesByRef) continue
            when (
                val resolved = resolveOptionalEntityRef(
                    refId, "Batch entity ref", requestId, runId, step, definition, inspection, entityRefCache,
                )
            ) {
                is RefResolution.Ok -> resolved.entity?.let { batchEntitiesByRef[it.refId] = it }
                is RefResolution.Failed -> return resolved.report
            }
        }

        val stepStartWall = wallClockMs()
        val stepStartMono = clock.elapsedRealtimeMillis()
        val context = PluginTestCaseExecutionContext(
            requestId = requestId,
            runId = runId,
            stepId = step.stepId,
            inspection = inspection,
            params = mergedParams,
            resolvedEntity = resolvedEntity,
            secondaryEntity = secondaryEntity,
            resolvedEntitiesByRef = batchEntitiesByRef,
            maxHttpRequests = maxStepHttp,
            runtimeSpi = runtimeSpi,
            playbackSpi = playbackSpi,
            integrationSpi = integrationSpi,
            entityRefCache = entityRefCache,
        )
        val execOutcome = withContext(PluginDiagnosticCorrelationScope.asContextElement(requestId, step.stepId)) {
            runSuspendCatching { definition.executor(context) }
        }
        val stepEndWall = wallClockMs()
        val elapsedMs = (clock.elapsedRealtimeMillis() - stepStartMono).coerceAtLeast(0L)

        val result = execOutcome.getOrElse { err ->
            PluginTestCaseExecutionResult(
                status = PluginTestStepStatus.FAILED,
                actual = err.message ?: "Step execution threw unexpected error",
                durationMs = elapsedMs,
                failedStage = "step_exception",
                rootCauseCategory = PluginTestRootCauseCategory.UNVERIFIED_ROOT_CAUSE,
            )
        }

        val emittedSummaries = if (result.emittedEntities.isNotEmpty()) {
            entityRefCache.putAll(
                pluginId = inspection.pluginId,
                serverId = inspection.serverId,
                accountRef = inspection.accountRef,
                entities = result.emittedEntities,
                runId = runId,
            )
        } else {
            emptyList()
        }
        val emittedRefIds = emittedSummaries.map { it.refId }
        val emittedPreview = emittedSummaries
            .take(MAX_EMITTED_ENTITY_PREVIEW)
            .map { summary ->
                PluginTestEntityRefPreview(
                    ref = summary.refId,
                    type = summary.kind.wireName,
                    entityId = summary.entityId,
                ).sanitized()
            }
        val alias = step.outputRefAlias?.trim()?.takeIf { it.isNotEmpty() }
        if (alias != null && emittedRefIds.isNotEmpty()) {
            aliasToRefId[alias] = emittedRefIds.first()
        }

        val baseReport = PluginTestStepReport(
            requestId = requestId,
            runId = runId,
            stepId = step.stepId,
            caseId = definition.caseId,
            hookName = definition.hookName,
            layer = definition.layer,
            status = result.status,
            pluginId = inspection.pluginId,
            pluginVersion = inspection.version,
            contentSha256 = inspection.contentSha256,
            hostVersion = inspection.hostVersion,
            sanitizedParams = PluginTestSanitizer.sanitizeParams(mergedParams),
            expected = result.expected,
            actual = result.actual,
            durationMs = if (result.durationMs > 0L) result.durationMs else elapsedMs,
            httpRequestCount = result.httpRequestCount,
            retryCount = result.retryCount,
            networkError = result.networkError,
            httpStatus = result.httpStatus,
            businessErrorCode = result.businessErrorCode,
            cacheHit = result.cacheHit,
            cooldownState = result.cooldownState ?: result.retryAfterMs?.let { "cooldown_${it}ms" },
            entityCount = result.entityCount ?: if (emittedRefIds.isNotEmpty()) emittedRefIds.size else null,
            emittedEntityRefs = emittedRefIds,
            emittedEntityPreview = emittedPreview,
            contractChecks = result.contractChecks,
            failedStage = result.failedStage,
            rootCauseCategory = result.rootCauseCategory,
            verifiableFixHints = result.verifiableFixHints,
            logWindowStartMs = stepStartWall,
            logWindowEndMs = stepEndWall,
            diagnosticsArtifactUri = result.diagnosticsArtifactUri,
            skipReason = result.skipReason,
        )
        return applyDeclarativeAssertions(baseReport, step.assertions).sanitized()
    }

    fun applyDeclarativeAssertions(
        report: PluginTestStepReport,
        assertions: List<PluginDeclarativeTestAssertion>,
    ): PluginTestStepReport {
        if (assertions.isEmpty()) return report
        val failures = PluginTestPlanValidator.evaluateAssertions(report, assertions)
        if (failures.isEmpty()) return report
        val extraChecks = failures.mapIndexed { idx, msg ->
            PluginTestContractCheck("assertion_${idx + 1}", passed = false, expected = "assertion satisfied", actual = msg)
        }
        return report.copy(
            status = PluginTestStepStatus.FAILED,
            contractChecks = report.contractChecks + extraChecks,
            failedStage = report.failedStage ?: "declarative_assertion",
            rootCauseCategory = report.rootCauseCategory ?: PluginTestRootCauseCategory.CONTRACT_MISMATCH,
        )
    }

    fun detectCircuitBreakReason(step: PluginTestStepReport): String? {
        val code = step.businessErrorCode?.trim()?.uppercase(Locale.ROOT).orEmpty()
        return when {
            code == PluginErrorCode.RATE_LIMITED.name || step.httpStatus == 429 ||
                step.rootCauseCategory == PluginTestRootCauseCategory.RATE_LIMITED -> CIRCUIT_RATE_LIMITED
            code == PluginErrorCode.VERIFICATION_REQUIRED.name -> CIRCUIT_VERIFICATION_REQUIRED
            code == PluginErrorCode.AUTH_EXPIRED.name -> CIRCUIT_AUTH_EXPIRED
            else -> null
        }
    }

    fun rootCauseForCircuitReason(reason: String?): PluginTestRootCauseCategory = when (reason) {
        CIRCUIT_RATE_LIMITED -> PluginTestRootCauseCategory.RATE_LIMITED
        CIRCUIT_VERIFICATION_REQUIRED, CIRCUIT_AUTH_EXPIRED -> PluginTestRootCauseCategory.AUTH_EXPIRED_OR_MISSING
        else -> PluginTestRootCauseCategory.UNVERIFIED_ROOT_CAUSE
    }

    fun computeRunStatus(
        cancelled: Boolean,
        circuitBroken: Boolean,
        steps: List<PluginTestStepReport>,
    ): PluginTestRunStatus = when {
        cancelled -> PluginTestRunStatus.CANCELLED
        circuitBroken -> if (steps.any { it.status == PluginTestStepStatus.PASSED }) {
            PluginTestRunStatus.PARTIAL
        } else {
            PluginTestRunStatus.FAILED
        }
        steps.any { it.status == PluginTestStepStatus.FAILED } -> if (steps.any { it.status == PluginTestStepStatus.PASSED }) {
            PluginTestRunStatus.PARTIAL
        } else {
            PluginTestRunStatus.FAILED
        }
        else -> PluginTestRunStatus.SUCCEEDED
    }

    fun buildRunReport(
        base: PluginTestRunReport,
        steps: List<PluginTestStepReport>,
        status: PluginTestRunStatus,
        finishedAtWall: Long?,
        durationMs: Long,
        circuitBroken: Boolean,
        circuitBreakReason: String?,
    ): PluginTestRunReport = base.copy(
        status = status,
        finishedAtEpochMs = finishedAtWall,
        durationMs = durationMs,
        totalSteps = steps.size.coerceAtLeast(base.totalSteps),
        passedSteps = steps.count { it.status == PluginTestStepStatus.PASSED },
        failedSteps = steps.count { it.status == PluginTestStepStatus.FAILED },
        skippedSteps = steps.count { it.status == PluginTestStepStatus.SKIPPED },
        blockedSteps = steps.count { it.status == PluginTestStepStatus.BLOCKED },
        cancelledSteps = steps.count { it.status == PluginTestStepStatus.CANCELLED },
        circuitBroken = circuitBroken,
        circuitBreakReason = circuitBreakReason,
        layerSummaries = PluginTestRunReport.summarizeLayers(steps),
        rootCauseCounts = PluginTestRunReport.summarizeRootCauses(steps),
        steps = steps,
        logWindowEndMs = finishedAtWall,
        diagnosticsArtifactUri = steps.firstNotNullOfOrNull { it.diagnosticsArtifactUri },
    ).sanitized()

    fun skippedStepReport(
        requestId: String,
        runId: String,
        step: PluginDeclarativeTestStep,
        def: PluginTestCaseDefinition,
        inspection: PluginTestInspectionSnapshot,
        reason: String,
    ): PluginTestStepReport = PluginTestStepReport(
        requestId = requestId, runId = runId, stepId = step.stepId, caseId = def.caseId, hookName = def.hookName,
        layer = def.layer, status = PluginTestStepStatus.SKIPPED, pluginId = inspection.pluginId,
        pluginVersion = inspection.version, contentSha256 = inspection.contentSha256, hostVersion = inspection.hostVersion,
        skipReason = reason,
    ).sanitized()

    fun blockedStepReport(
        requestId: String,
        runId: String,
        step: PluginDeclarativeTestStep,
        def: PluginTestCaseDefinition,
        inspection: PluginTestInspectionSnapshot,
        reason: String,
        rootCause: PluginTestRootCauseCategory?,
    ): PluginTestStepReport = PluginTestStepReport(
        requestId = requestId, runId = runId, stepId = step.stepId, caseId = def.caseId, hookName = def.hookName,
        layer = def.layer, status = PluginTestStepStatus.BLOCKED, pluginId = inspection.pluginId,
        pluginVersion = inspection.version, contentSha256 = inspection.contentSha256, hostVersion = inspection.hostVersion,
        skipReason = reason, rootCauseCategory = rootCause,
    ).sanitized()

    fun cancelledStepReport(
        requestId: String,
        runId: String,
        step: PluginDeclarativeTestStep,
        def: PluginTestCaseDefinition,
        inspection: PluginTestInspectionSnapshot,
        reason: String,
    ): PluginTestStepReport = PluginTestStepReport(
        requestId = requestId, runId = runId, stepId = step.stepId, caseId = def.caseId, hookName = def.hookName,
        layer = def.layer, status = PluginTestStepStatus.CANCELLED, pluginId = inspection.pluginId,
        pluginVersion = inspection.version, contentSha256 = inspection.contentSha256, hostVersion = inspection.hostVersion,
        skipReason = reason,
    ).sanitized()

    fun failedStepReport(
        requestId: String,
        runId: String,
        step: PluginDeclarativeTestStep,
        def: PluginTestCaseDefinition,
        inspection: PluginTestInspectionSnapshot,
        message: String,
        stage: String,
        rootCause: PluginTestRootCauseCategory,
    ): PluginTestStepReport = PluginTestStepReport(
        requestId = requestId, runId = runId, stepId = step.stepId, caseId = def.caseId, hookName = def.hookName,
        layer = def.layer, status = PluginTestStepStatus.FAILED, pluginId = inspection.pluginId,
        pluginVersion = inspection.version, contentSha256 = inspection.contentSha256, hostVersion = inspection.hostVersion,
        actual = message, failedStage = stage, rootCauseCategory = rootCause,
    ).sanitized()

    private sealed interface RefResolution {
        data class Ok(val entity: PluginTestCachedEntity?) : RefResolution
        data class Failed(val report: PluginTestStepReport) : RefResolution
    }

    private fun resolveOptionalEntityRef(
        rawRefId: String?,
        label: String,
        requestId: String,
        runId: String,
        step: PluginDeclarativeTestStep,
        definition: PluginTestCaseDefinition,
        inspection: PluginTestInspectionSnapshot,
        entityRefCache: PluginTestEntityRefCache,
    ): RefResolution {
        val refId = rawRefId?.trim()?.takeIf { it.isNotEmpty() } ?: return RefResolution.Ok(null)
        return when (val lookup = entityRefCache.resolve(inspection.pluginId, inspection.serverId, inspection.accountRef, refId)) {
            is EntityRefLookupResult.Found -> RefResolution.Ok(lookup.entity)
            is EntityRefLookupResult.ScopeMismatch -> RefResolution.Failed(
                failedStepReport(
                    requestId, runId, step, definition, inspection,
                    "$label '$refId' belongs to a different plugin/server/account scope",
                    "entity_ref_isolation", PluginTestRootCauseCategory.CONTRACT_MISMATCH,
                ),
            )
            is EntityRefLookupResult.Expired -> RefResolution.Failed(
                failedStepReport(
                    requestId, runId, step, definition, inspection,
                    "$label '$refId' expired in host cache",
                    "entity_ref_expired", PluginTestRootCauseCategory.STALE_CACHE_INTERFERENCE,
                ),
            )
            is EntityRefLookupResult.Unknown -> RefResolution.Failed(
                failedStepReport(
                    requestId, runId, step, definition, inspection,
                    "$label '$refId' was not found in host cache",
                    "entity_ref_unknown", PluginTestRootCauseCategory.CONTRACT_MISMATCH,
                ),
            )
        }
    }
}
