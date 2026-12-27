package com.amplayer.navidrome.core.automation.plugintest

import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.automation.registry.AutomationToolRequest
import com.amplayer.navidrome.core.automation.registry.AutomationToolResult
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AdbPreAuthSessionController
import com.amplayer.navidrome.core.automation.session.SelfElevationGuard
import com.amplayer.navidrome.core.automation.transport.AdbCallerGuard
import com.amplayer.navidrome.core.automation.transport.RequestIdValidationResult
import com.amplayer.navidrome.core.source.PluginDiagnosticLogger
import com.amplayer.navidrome.core.source.plugin.testing.PluginDeclarativeTestPlan
import com.amplayer.navidrome.core.source.plugin.testing.PluginDeclarativeTestStep
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestLayer
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestSuiteId
import java.util.Locale
import java.util.Optional
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Host-audited dispatcher for all 13 `plugin.*` testing and diagnostics tools, shared identically
 * by ADB `--method invoke` and loopback MCP `tools/call`.
 */
@Singleton
class PluginTestToolDispatcher private constructor(
    private val sessionManager: AdbAutomationSessionManager,
    preAuthController: AdbPreAuthSessionController?,
    caseRegistry: PluginTestCaseRegistry,
    private val runner: PluginTestRunner,
    runtimeSpi: PluginTestRuntimeSpi?,
    fallbackLogger: PluginDiagnosticLogger?,
) {
    @Inject
    constructor(
        sessionManager: AdbAutomationSessionManager,
        preAuthController: AdbPreAuthSessionController,
        caseRegistry: PluginTestCaseRegistry,
        runner: PluginTestRunner,
        optionalRuntimeSpi: Optional<PluginTestRuntimeSpi>,
        optionalDiagnosticLogger: Optional<PluginDiagnosticLogger>,
    ) : this(
        sessionManager = sessionManager,
        preAuthController = preAuthController,
        caseRegistry = caseRegistry,
        runner = runner,
        runtimeSpi = optionalRuntimeSpi.orElse(null),
        fallbackLogger = optionalDiagnosticLogger.orElse(null),
    )

    private val reads = PluginTestToolReadHandlers(
        preAuthController = preAuthController,
        caseRegistry = caseRegistry,
        runtimeSpi = runtimeSpi,
        fallbackLogger = fallbackLogger,
        entityRefCache = runner.cachedEntityRefs,
    )

    suspend fun invoke(request: AutomationToolRequest): AutomationToolResult {
        val tool = request.toolId.trim()
        val idCheck = AdbCallerGuard.validateRequestId(request.requestId)
        if (idCheck is RequestIdValidationResult.Invalid) {
            return reads.errorResult(request.requestId, idCheck.errorCode, idCheck.reason)
        }
        val reqId = (idCheck as RequestIdValidationResult.Valid).requestId
        val session = sessionManager.currentSnapshot()
        if (!session.isActive) {
            return reads.errorResult(reqId, AutomationErrorCodes.SESSION_INACTIVE, "ADB automation session is inactive or expired")
        }
        val elevation = SelfElevationGuard.checkAction(action = tool, target = tool, arguments = request.arguments)
        if (!elevation.allowed) {
            return reads.errorResult(
                reqId,
                elevation.errorCode ?: AutomationErrorCodes.SELF_ELEVATION_FORBIDDEN,
                elevation.reason ?: "Tool invocation violates self-elevation boundary",
            )
        }
        if (AdbAutomationScope.PLUGIN_TEST_READ !in session.grantedScopes) {
            return reads.errorResult(
                reqId,
                AutomationErrorCodes.SCOPE_DENIED,
                "Missing required scope: ${AdbAutomationScope.PLUGIN_TEST_READ.wireName}",
            )
        }

        return when (tool) {
            PluginTestToolNames.PLUGIN_LIST -> reads.handlePluginList(reqId)
            PluginTestToolNames.PLUGIN_INSPECT -> reads.handlePluginInspect(reqId, request.arguments)
            PluginTestToolNames.PLUGIN_CAPABILITIES -> reads.handlePluginCapabilities(reqId, request.arguments, session.grantedScopes)
            PluginTestToolNames.PLUGIN_TEST_CATALOG -> reads.handleTestCatalog(reqId, request.arguments)
            PluginTestToolNames.PLUGIN_TEST_SCHEMA -> reads.handleTestSchema(reqId)
            PluginTestToolNames.PLUGIN_TEST_RUN -> handleTestRun(reqId, request.arguments)
            PluginTestToolNames.PLUGIN_TEST_SUITE -> handleTestSuite(reqId, request.arguments)
            PluginTestToolNames.PLUGIN_TEST_STATUS -> handleTestStatus(reqId, request.arguments)
            PluginTestToolNames.PLUGIN_TEST_RESULT -> handleTestResult(reqId, request.arguments)
            PluginTestToolNames.PLUGIN_TEST_CANCEL -> handleTestCancel(reqId, request.arguments)
            PluginTestToolNames.PLUGIN_TEST_REPORT -> handleTestReport(reqId, request.arguments)
            PluginTestToolNames.PLUGIN_TEST_ENTITY_META -> reads.handleTestEntityMeta(reqId, request.arguments)
            PluginTestToolNames.PLUGIN_LOGS -> reads.handlePluginLogs(reqId, request.arguments)
            else -> reads.errorResult(reqId, AutomationErrorCodes.NOT_FOUND, "Unknown plugin test tool '$tool'")
        }
    }

    private suspend fun handleTestRun(requestId: String, args: Map<String, String>): AutomationToolResult {
        val rawPlan = args[ARG_PLAN_JSON]?.trim()?.takeIf { it.isNotEmpty() }
        val plan = if (rawPlan != null) {
            try {
                AutomationJson.decodeFromString<PluginDeclarativeTestPlan>(rawPlan)
            } catch (_: SerializationException) {
                return reads.errorResult(requestId, AutomationErrorCodes.BAD_REQUEST, "Invalid declarative 'planJson' payload")
            } catch (_: IllegalArgumentException) {
                return reads.errorResult(requestId, AutomationErrorCodes.BAD_REQUEST, "Invalid declarative 'planJson' payload")
            }
        } else {
            val pluginId = reads.requiredArg(args, ARG_PLUGIN_ID)
                ?: return reads.errorResult(requestId, AutomationErrorCodes.BAD_REQUEST, "Provide either 'planJson' or 'pluginId' + 'caseId'")
            val caseId = reads.requiredArg(args, ARG_CASE_ID)
                ?: return reads.errorResult(requestId, AutomationErrorCodes.BAD_REQUEST, "Missing required parameter 'caseId'")
            val params = parseOptionalParamsJson(args[ARG_PARAMS_JSON])
                ?: return reads.errorResult(requestId, AutomationErrorCodes.BAD_REQUEST, "Invalid 'paramsJson'; expected JSON object")
            val mergedParams = mergeFlatParams(args, params)
                ?: return reads.errorResult(requestId, AutomationErrorCodes.BAD_REQUEST, "Invalid flat parameter key after '$ARG_PARAM_PREFIX'")
            args[ARG_ENTITY_REF]?.trim()?.takeIf { it.isNotEmpty() }?.let { mergedParams["entityRef"] = it }
            args[ARG_QUERY]?.trim()?.takeIf { it.isNotEmpty() }?.let { mergedParams["query"] = it }
            val restorePlayback = !args[ARG_RESTORE_PLAYBACK_CONTEXT].equals("false", ignoreCase = true)
            PluginDeclarativeTestPlan(
                planId = "single_$requestId",
                pluginId = pluginId,
                restorePlaybackContext = restorePlayback,
                steps = listOf(PluginDeclarativeTestStep(stepId = "step_1", caseId = caseId, params = mergedParams)),
            )
        }
        return when (val outcome = runner.runDeclarativePlan(requestId = requestId, plan = plan)) {
            is PluginTestRunOutcome.Rejected -> reads.errorResult(requestId, outcome.errorCode, outcome.message)
            is PluginTestRunOutcome.Completed -> reads.okResult(
                AutomationJson.encodeToString(PluginTestRunToolResponse(requestId = requestId, report = outcome.report)),
            )
        }
    }

    private suspend fun handleTestSuite(requestId: String, args: Map<String, String>): AutomationToolResult {
        val pluginId = reads.requiredArg(args, ARG_PLUGIN_ID)
            ?: return reads.errorResult(requestId, AutomationErrorCodes.BAD_REQUEST, "Missing required parameter 'pluginId'")
        val rawSuite = args[ARG_SUITE]?.trim()?.takeIf { it.isNotEmpty() } ?: PluginTestSuiteId.SMOKE.wireName
        val suite = PluginTestSuiteId.fromWireName(rawSuite)
            ?: return reads.errorResult(requestId, AutomationErrorCodes.BAD_REQUEST, "Unknown test suite '$rawSuite'")
        val layer = args[ARG_LAYER]?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
            PluginTestLayer.fromWireName(raw)
                ?: return reads.errorResult(requestId, AutomationErrorCodes.BAD_REQUEST, "Unknown test layer '$raw'")
        }
        val seedParams = parseOptionalParamsJson(args[ARG_PARAMS_JSON])
            ?: return reads.errorResult(requestId, AutomationErrorCodes.BAD_REQUEST, "Invalid 'paramsJson'; expected JSON object")
        val mergedSeed = mergeFlatParams(args, seedParams)
            ?: return reads.errorResult(requestId, AutomationErrorCodes.BAD_REQUEST, "Invalid flat parameter key after '$ARG_PARAM_PREFIX'")
        args[ARG_ENTITY_REF]?.trim()?.takeIf { it.isNotEmpty() }?.let { mergedSeed["entityRef"] = it }
        args[ARG_QUERY]?.trim()?.takeIf { it.isNotEmpty() }?.let { mergedSeed["query"] = it }
        val restorePlayback = !args[ARG_RESTORE_PLAYBACK_CONTEXT].equals("false", ignoreCase = true)
        val stopOnFirstFailure = args[ARG_STOP_ON_FIRST_FAILURE].equals("true", ignoreCase = true)
        val maxHttp = args[ARG_MAX_HTTP_REQUESTS]?.toIntOrNull() ?: PluginDeclarativeTestPlan.DEFAULT_MAX_HTTP_REQUESTS

        return when (
            val outcome = runner.runSuite(
                requestId = requestId,
                pluginId = pluginId,
                suiteId = suite,
                layerFilter = layer,
                seedParams = mergedSeed,
                restorePlaybackContext = restorePlayback,
                maxHttpRequests = maxHttp,
                stopOnFirstFailure = stopOnFirstFailure,
            )
        ) {
            is PluginTestRunOutcome.Rejected -> reads.errorResult(requestId, outcome.errorCode, outcome.message)
            is PluginTestRunOutcome.Completed -> reads.okResult(
                AutomationJson.encodeToString(PluginTestRunToolResponse(requestId = requestId, report = outcome.report)),
            )
        }
    }

    private fun handleTestStatus(requestId: String, args: Map<String, String>): AutomationToolResult {
        val runKey = reads.requiredArg(args, ARG_RUN_ID) ?: reads.requiredArg(args, ARG_TARGET_REQUEST_ID)
            ?: return reads.errorResult(requestId, AutomationErrorCodes.BAD_REQUEST, "Missing required parameter 'runId'")
        val report = runner.findReport(runKey)
            ?: return reads.errorResult(requestId, AutomationErrorCodes.NOT_FOUND, "No plugin test run found for '$runKey'")
        reads.checkPluginCeiling(requestId, report.pluginId)?.let { return it }
        val response = PluginTestStatusToolResponse(
            requestId = requestId,
            runId = report.runId,
            runRequestId = report.requestId,
            pluginId = report.pluginId,
            status = report.status,
            totalSteps = report.totalSteps,
            passedSteps = report.passedSteps,
            failedSteps = report.failedSteps,
            skippedSteps = report.skippedSteps,
            blockedSteps = report.blockedSteps,
            cancelledSteps = report.cancelledSteps,
            circuitBroken = report.circuitBroken,
            circuitBreakReason = report.circuitBreakReason,
            durationMs = report.durationMs,
        )
        return reads.okResult(AutomationJson.encodeToString(response))
    }

    private fun handleTestResult(requestId: String, args: Map<String, String>): AutomationToolResult {
        val runKey = reads.requiredArg(args, ARG_RUN_ID) ?: reads.requiredArg(args, ARG_TARGET_REQUEST_ID)
            ?: return reads.errorResult(requestId, AutomationErrorCodes.BAD_REQUEST, "Missing required parameter 'runId'")
        val report = runner.findReport(runKey)
            ?: return reads.errorResult(requestId, AutomationErrorCodes.NOT_FOUND, "No plugin test run found for '$runKey'")
        reads.checkPluginCeiling(requestId, report.pluginId)?.let { return it }
        return reads.okResult(AutomationJson.encodeToString(PluginTestRunToolResponse(requestId = requestId, report = report)))
    }

    private fun handleTestCancel(requestId: String, args: Map<String, String>): AutomationToolResult {
        val runKey = reads.requiredArg(args, ARG_RUN_ID) ?: reads.requiredArg(args, ARG_TARGET_REQUEST_ID)
            ?: return reads.errorResult(requestId, AutomationErrorCodes.BAD_REQUEST, "Missing required parameter 'runId'")
        val existing = runner.findReport(runKey)
            ?: return reads.errorResult(requestId, AutomationErrorCodes.NOT_FOUND, "No plugin test run found for '$runKey'")
        reads.checkPluginCeiling(requestId, existing.pluginId)?.let { return it }
        val reason = args[ARG_REASON]?.trim()?.takeIf { it.isNotEmpty() } ?: "cancelled_by_caller"
        return when (val outcome = runner.cancelRun(runKey, reason)) {
            PluginTestCancelOutcome.NotFound ->
                reads.errorResult(requestId, AutomationErrorCodes.NOT_FOUND, "No plugin test run found for '$runKey'")
            is PluginTestCancelOutcome.AlreadyTerminal -> reads.okResult(
                AutomationJson.encodeToString(
                    PluginTestCancelToolResponse(
                        requestId = requestId,
                        runId = outcome.runId,
                        cancelled = false,
                        status = outcome.status,
                        message = "Test run '${outcome.runId}' already finished with status '${outcome.status.wireName}'",
                    ),
                ),
            )
            is PluginTestCancelOutcome.Cancelled -> reads.okResult(
                AutomationJson.encodeToString(
                    PluginTestCancelToolResponse(
                        requestId = requestId,
                        runId = outcome.runId,
                        cancelled = true,
                        status = outcome.report.status,
                        message = reason,
                    ),
                ),
            )
        }
    }

    private fun handleTestReport(requestId: String, args: Map<String, String>): AutomationToolResult {
        val runKey = reads.requiredArg(args, ARG_RUN_ID) ?: reads.requiredArg(args, ARG_TARGET_REQUEST_ID)
            ?: return reads.errorResult(requestId, AutomationErrorCodes.BAD_REQUEST, "Missing required parameter 'runId'")
        val report = runner.findReport(runKey)
            ?: return reads.errorResult(requestId, AutomationErrorCodes.NOT_FOUND, "No plugin test run found for '$runKey'")
        reads.checkPluginCeiling(requestId, report.pluginId)?.let { return it }
        val format = args[ARG_FORMAT]?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: "json"
        if (format != "json" && format != "markdown" && format != "both") {
            return reads.errorResult(requestId, AutomationErrorCodes.BAD_REQUEST, "Unsupported report format '$format'; expected json, markdown, or both")
        }
        val response = PluginTestReportToolResponse(
            requestId = requestId,
            format = format,
            runId = report.runId,
            markdownSummary = if (format == "markdown" || format == "both") PluginTestSchemaBuilder.formatMarkdownReport(report) else null,
            report = if (format == "json" || format == "both") report else null,
        )
        return reads.okResult(AutomationJson.encodeToString(response))
    }

    private fun mergeFlatParams(
        args: Map<String, String>,
        baseParams: Map<String, String>,
    ): LinkedHashMap<String, String>? {
        val merged = LinkedHashMap<String, String>(baseParams)
        for ((key, value) in args) {
            if (!key.startsWith(ARG_PARAM_PREFIX)) continue
            val paramKey = key.removePrefix(ARG_PARAM_PREFIX).trim()
            if (paramKey.isEmpty()) return null
            merged[paramKey] = value
        }
        return merged
    }

    private fun parseOptionalParamsJson(raw: String?): Map<String, String>? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return emptyMap()
        val parsed = try {
            AutomationJson.parseToJsonElement(trimmed)
        } catch (_: SerializationException) {
            return null
        } catch (_: IllegalArgumentException) {
            return null
        }
        val obj = parsed as? JsonObject ?: return null
        return buildMap(obj.size) {
            for ((k, v) in obj) {
                when (v) {
                    is JsonNull -> Unit
                    is JsonPrimitive -> put(k, v.content)
                    else -> put(k, v.toString())
                }
            }
        }
    }

    companion object {
        const val ARG_PLUGIN_ID: String = "pluginId"
        const val ARG_PLUGIN_KIND: String = "pluginKind"
        const val ARG_SUITE: String = "suite"
        const val ARG_LAYER: String = "layer"
        const val ARG_CASE_ID: String = "caseId"
        const val ARG_PLAN_JSON: String = "planJson"
        const val ARG_PARAMS_JSON: String = "paramsJson"
        const val ARG_PARAM_PREFIX: String = "param."
        const val ARG_ENTITY_REF: String = "entityRef"
        const val ARG_QUERY: String = "query"
        const val ARG_RUN_ID: String = "runId"
        const val ARG_TARGET_REQUEST_ID: String = "targetRequestId"
        const val ARG_FILTER_REQUEST_ID: String = "filterRequestId"
        const val ARG_LOG_REQUEST_ID: String = "requestId"
        const val ARG_REASON: String = "reason"
        const val ARG_FORMAT: String = "format"
        const val ARG_HAS_SEED_DATA: String = "hasSeedData"
        const val ARG_RESTORE_PLAYBACK_CONTEXT: String = "restorePlaybackContext"
        const val ARG_STOP_ON_FIRST_FAILURE: String = "stopOnFirstFailure"
        const val ARG_MAX_HTTP_REQUESTS: String = "maxHttpRequests"
        const val ARG_START_MS: String = "startMs"
        const val ARG_END_MS: String = "endMs"
        const val ARG_LIMIT: String = "limit"
        const val ARG_ORDER: String = "order"
        const val ARG_TAIL: String = "tail"
        const val ARG_MIN_LEVEL: String = "minLevel"
        const val ARG_CATEGORIES: String = "categories"
        const val ARG_EVENT: String = "event"
        const val ARG_SINCE_SEQ: String = "sinceSeq"

        fun createForTesting(
            sessionManager: AdbAutomationSessionManager,
            preAuthController: AdbPreAuthSessionController? = null,
            caseRegistry: PluginTestCaseRegistry,
            runner: PluginTestRunner,
            runtimeSpi: PluginTestRuntimeSpi? = null,
            fallbackLogger: PluginDiagnosticLogger? = null,
        ): PluginTestToolDispatcher = PluginTestToolDispatcher(
            sessionManager = sessionManager,
            preAuthController = preAuthController,
            caseRegistry = caseRegistry,
            runner = runner,
            runtimeSpi = runtimeSpi,
            fallbackLogger = fallbackLogger,
        )
    }
}
