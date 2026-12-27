package com.amplayer.navidrome.core.automation.plugintest

import com.amplayer.navidrome.core.automation.navigation.UiTargetParamSpec
import com.amplayer.navidrome.core.automation.registry.AutomationToolContributor
import com.amplayer.navidrome.core.automation.registry.AutomationToolDescriptor
import com.amplayer.navidrome.core.automation.registry.AutomationToolRequest
import com.amplayer.navidrome.core.automation.registry.AutomationToolResult
import com.amplayer.navidrome.core.automation.registry.ToolSideEffectLevel
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.source.PluginLogLevel
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestLayer
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestSuiteId

/**
 * Factory creating all 13 multibound [AutomationToolContributor] registrations so ADB
 * `--method invoke`, `/v1/tools`, and MCP `tools/list` + `tools/call` automatically expose every
 * `plugin.*` tool with machine-readable schemas, required scopes, and side-effect levels.
 */
object PluginTestToolContributors {

    private val SUITE_WIRE_NAMES: List<String> = PluginTestSuiteId.entries.map { it.wireName }
    private val LAYER_WIRE_NAMES: List<String> = PluginTestLayer.entries.map { it.wireName }
    private val LOG_LEVEL_NAMES: List<String> = PluginLogLevel.entries.map { it.name }

    private class DelegatingPluginTestTool(
        override val descriptor: AutomationToolDescriptor,
        private val dispatcher: PluginTestToolDispatcher,
    ) : AutomationToolContributor {
        override suspend fun invoke(request: AutomationToolRequest): AutomationToolResult =
            dispatcher.invoke(request)
    }

    fun pluginList(dispatcher: PluginTestToolDispatcher): AutomationToolContributor =
        DelegatingPluginTestTool(
            descriptor = AutomationToolDescriptor(
                id = PluginTestToolNames.PLUGIN_LIST,
                description = "List installed plugins with sanitized metadata, auth state, and rate-limit cooldown status",
                parametersSchema = emptyList(),
                returnSchema = "PluginListToolResponse",
                requiredScopes = listOf(AdbAutomationScope.PLUGIN_TEST_READ.wireName),
                sideEffectLevel = ToolSideEffectLevel.READ_ONLY.wireName,
            ),
            dispatcher = dispatcher,
        )

    fun pluginInspect(dispatcher: PluginTestToolDispatcher): AutomationToolContributor =
        DelegatingPluginTestTool(
            descriptor = AutomationToolDescriptor(
                id = PluginTestToolNames.PLUGIN_INSPECT,
                description = "Inspect a plugin's manifest, actual exported hooks, network policy, auth/rate-limit/cache state, and userVariable key presence (zero secrets)",
                parametersSchema = listOf(
                    param(PluginTestToolDispatcher.ARG_PLUGIN_ID, required = true, desc = "Target plugin identifier"),
                ),
                returnSchema = "PluginInspectToolResponse",
                requiredScopes = listOf(AdbAutomationScope.PLUGIN_TEST_READ.wireName),
                sideEffectLevel = ToolSideEffectLevel.READ_ONLY.wireName,
            ),
            dispatcher = dispatcher,
        )

    fun pluginCapabilities(dispatcher: PluginTestToolDispatcher): AutomationToolContributor =
        DelegatingPluginTestTool(
            descriptor = AutomationToolDescriptor(
                id = PluginTestToolNames.PLUGIN_CAPABILITIES,
                description = "Classify per-hook automated testability strictly from actual exported hooks, scopes, and auth state",
                parametersSchema = listOf(
                    param(PluginTestToolDispatcher.ARG_PLUGIN_ID, required = true, desc = "Target plugin identifier"),
                    param(PluginTestToolDispatcher.ARG_HAS_SEED_DATA, type = "bool", desc = "Whether caller provides seed entities/parameters"),
                ),
                returnSchema = "PluginCapabilitiesToolResponse",
                requiredScopes = listOf(AdbAutomationScope.PLUGIN_TEST_READ.wireName),
                sideEffectLevel = ToolSideEffectLevel.READ_ONLY.wireName,
            ),
            dispatcher = dispatcher,
        )

    fun pluginTestCatalog(dispatcher: PluginTestToolDispatcher): AutomationToolContributor =
        DelegatingPluginTestTool(
            descriptor = AutomationToolDescriptor(
                id = PluginTestToolNames.PLUGIN_TEST_CATALOG,
                description = "List all registered plugin test cases, built-in suites, and all 49 primary hooks + 2 LX enhancer actions",
                parametersSchema = listOf(
                    param(PluginTestToolDispatcher.ARG_SUITE, allowedValues = SUITE_WIRE_NAMES, desc = "Optional suite filter"),
                    param(PluginTestToolDispatcher.ARG_LAYER, allowedValues = LAYER_WIRE_NAMES, desc = "Optional test layer filter"),
                    param(PluginTestToolDispatcher.ARG_PLUGIN_KIND, allowedValues = listOf("PRIMARY", "LX_ENHANCER"), desc = "Optional plugin kind filter"),
                ),
                returnSchema = "PluginTestCatalogToolResponse",
                requiredScopes = listOf(AdbAutomationScope.PLUGIN_TEST_READ.wireName),
                sideEffectLevel = ToolSideEffectLevel.READ_ONLY.wireName,
            ),
            dispatcher = dispatcher,
        )

    fun pluginTestSchema(dispatcher: PluginTestToolDispatcher): AutomationToolContributor =
        DelegatingPluginTestTool(
            descriptor = AutomationToolDescriptor(
                id = PluginTestToolNames.PLUGIN_TEST_SCHEMA,
                description = "Return machine-readable JSON schemas for PluginDeclarativeTestPlan, PluginTestRunReport, layers, suites, and root-cause categories",
                parametersSchema = emptyList(),
                returnSchema = "PluginTestSchemaToolResponse",
                requiredScopes = listOf(AdbAutomationScope.PLUGIN_TEST_READ.wireName),
                sideEffectLevel = ToolSideEffectLevel.READ_ONLY.wireName,
            ),
            dispatcher = dispatcher,
        )

    fun pluginTestRun(dispatcher: PluginTestToolDispatcher): AutomationToolContributor =
        DelegatingPluginTestTool(
            descriptor = AutomationToolDescriptor(
                id = PluginTestToolNames.PLUGIN_TEST_RUN,
                description = "Execute a validated declarative JSON test plan or single registered test case with opaque entity ref chaining, flat param.<key> arguments, and strict scope enforcement",
                parametersSchema = listOf(
                    param(PluginTestToolDispatcher.ARG_PLAN_JSON, desc = "Serialized PluginDeclarativeTestPlan JSON object"),
                    param(PluginTestToolDispatcher.ARG_PLUGIN_ID, desc = "Target pluginId when executing a single registered caseId"),
                    param(PluginTestToolDispatcher.ARG_CASE_ID, desc = "Registered test caseId when planJson is omitted"),
                    param(PluginTestToolDispatcher.ARG_PARAMS_JSON, desc = "Optional sanitized JSON object of step parameters (flat param.<key> arguments are also supported)"),
                    param(PluginTestToolDispatcher.ARG_ENTITY_REF, desc = "Optional opaque cached entity ref handle"),
                    param(PluginTestToolDispatcher.ARG_QUERY, desc = "Optional search keyword parameter"),
                    param(PluginTestToolDispatcher.ARG_RESTORE_PLAYBACK_CONTEXT, type = "bool", desc = "Restore prior playback context after playback steps (default true)"),
                ),
                returnSchema = "PluginTestRunToolResponse",
                requiredScopes = listOf(AdbAutomationScope.PLUGIN_TEST_READ.wireName),
                sideEffectLevel = ToolSideEffectLevel.LOCAL_STATE.wireName,
            ),
            dispatcher = dispatcher,
        )

    fun pluginTestSuite(dispatcher: PluginTestToolDispatcher): AutomationToolContributor =
        DelegatingPluginTestTool(
            descriptor = AutomationToolDescriptor(
                id = PluginTestToolNames.PLUGIN_TEST_SUITE,
                description = "Execute a built-in plugin test suite (smoke, search, playback, lyrics, library, auth, compatibility, regression, full) serially with circuit-breaking and optional flat param.<key> seeds",
                parametersSchema = listOf(
                    param(PluginTestToolDispatcher.ARG_PLUGIN_ID, required = true, desc = "Target plugin identifier"),
                    param(PluginTestToolDispatcher.ARG_SUITE, allowedValues = SUITE_WIRE_NAMES, desc = "Built-in suite name (default smoke)"),
                    param(PluginTestToolDispatcher.ARG_LAYER, allowedValues = LAYER_WIRE_NAMES, desc = "Optional test layer filter"),
                    param(PluginTestToolDispatcher.ARG_PARAMS_JSON, desc = "Optional sanitized JSON object of seed parameters (flat param.<key> arguments are also supported)"),
                    param(PluginTestToolDispatcher.ARG_ENTITY_REF, desc = "Optional opaque cached entity ref handle"),
                    param(PluginTestToolDispatcher.ARG_QUERY, desc = "Optional search keyword"),
                    param(PluginTestToolDispatcher.ARG_RESTORE_PLAYBACK_CONTEXT, type = "bool", desc = "Restore playback state after playback tests (default true)"),
                    param(PluginTestToolDispatcher.ARG_STOP_ON_FIRST_FAILURE, type = "bool", desc = "Stop suite after first failed step (default false)"),
                    param(PluginTestToolDispatcher.ARG_MAX_HTTP_REQUESTS, type = "int", min = 1, max = 200, desc = "Per-run HTTP request budget (default 40)"),
                ),
                returnSchema = "PluginTestRunToolResponse",
                requiredScopes = listOf(AdbAutomationScope.PLUGIN_TEST_READ.wireName),
                sideEffectLevel = ToolSideEffectLevel.LOCAL_STATE.wireName,
            ),
            dispatcher = dispatcher,
        )

    fun pluginTestStatus(dispatcher: PluginTestToolDispatcher): AutomationToolContributor =
        DelegatingPluginTestTool(
            descriptor = AutomationToolDescriptor(
                id = PluginTestToolNames.PLUGIN_TEST_STATUS,
                description = "Check live or terminal status and step counters of a plugin test run by runId or requestId",
                parametersSchema = listOf(
                    param(PluginTestToolDispatcher.ARG_RUN_ID, desc = "Run identifier (or requestId of the run)"),
                    param(PluginTestToolDispatcher.ARG_TARGET_REQUEST_ID, desc = "Alias for runId lookup by original requestId"),
                ),
                returnSchema = "PluginTestStatusToolResponse",
                requiredScopes = listOf(AdbAutomationScope.PLUGIN_TEST_READ.wireName),
                sideEffectLevel = ToolSideEffectLevel.READ_ONLY.wireName,
            ),
            dispatcher = dispatcher,
        )

    fun pluginTestResult(dispatcher: PluginTestToolDispatcher): AutomationToolContributor =
        DelegatingPluginTestTool(
            descriptor = AutomationToolDescriptor(
                id = PluginTestToolNames.PLUGIN_TEST_RESULT,
                description = "Retrieve the full sanitized PluginTestRunReport for a plugin test run",
                parametersSchema = listOf(
                    param(PluginTestToolDispatcher.ARG_RUN_ID, desc = "Run identifier (or original requestId)"),
                    param(PluginTestToolDispatcher.ARG_TARGET_REQUEST_ID, desc = "Alias for runId lookup by original requestId"),
                ),
                returnSchema = "PluginTestRunToolResponse",
                requiredScopes = listOf(AdbAutomationScope.PLUGIN_TEST_READ.wireName),
                sideEffectLevel = ToolSideEffectLevel.READ_ONLY.wireName,
            ),
            dispatcher = dispatcher,
        )

    fun pluginTestCancel(dispatcher: PluginTestToolDispatcher): AutomationToolContributor =
        DelegatingPluginTestTool(
            descriptor = AutomationToolDescriptor(
                id = PluginTestToolNames.PLUGIN_TEST_CANCEL,
                description = "Cancel an in-flight plugin test run by runId or requestId and invalidate its cached entity refs",
                parametersSchema = listOf(
                    param(PluginTestToolDispatcher.ARG_RUN_ID, desc = "Run identifier (or original requestId)"),
                    param(PluginTestToolDispatcher.ARG_TARGET_REQUEST_ID, desc = "Alias for runId lookup by original requestId"),
                    param(PluginTestToolDispatcher.ARG_REASON, desc = "Optional cancellation reason"),
                ),
                returnSchema = "PluginTestCancelToolResponse",
                requiredScopes = listOf(AdbAutomationScope.PLUGIN_TEST_READ.wireName),
                sideEffectLevel = ToolSideEffectLevel.LOCAL_STATE.wireName,
            ),
            dispatcher = dispatcher,
        )

    fun pluginTestReport(dispatcher: PluginTestToolDispatcher): AutomationToolContributor =
        DelegatingPluginTestTool(
            descriptor = AutomationToolDescriptor(
                id = PluginTestToolNames.PLUGIN_TEST_REPORT,
                description = "Export a structured JSON and/or Markdown plugin test report with root-cause summary",
                parametersSchema = listOf(
                    param(PluginTestToolDispatcher.ARG_RUN_ID, desc = "Run identifier (or original requestId)"),
                    param(PluginTestToolDispatcher.ARG_TARGET_REQUEST_ID, desc = "Alias for runId lookup by original requestId"),
                    param(PluginTestToolDispatcher.ARG_FORMAT, allowedValues = listOf("json", "markdown", "both"), desc = "Output format (default json)"),
                ),
                returnSchema = "PluginTestReportToolResponse",
                requiredScopes = listOf(AdbAutomationScope.PLUGIN_TEST_READ.wireName),
                sideEffectLevel = ToolSideEffectLevel.READ_ONLY.wireName,
            ),
            dispatcher = dispatcher,
        )

    fun pluginTestEntityMeta(dispatcher: PluginTestToolDispatcher): AutomationToolContributor =
        DelegatingPluginTestTool(
            descriptor = AutomationToolDescriptor(
                id = PluginTestToolNames.PLUGIN_TEST_ENTITY_META,
                description = "Read redacted metadata for a cached opaque entityRef (excludes sourcePayloadJson, URLs, tokens, and cookies)",
                parametersSchema = listOf(
                    param(PluginTestToolDispatcher.ARG_ENTITY_REF, required = true, desc = "Opaque cached entity ref handle (e.g. ref_1)"),
                ),
                returnSchema = "PluginTestEntityMetaToolResponse",
                requiredScopes = listOf(AdbAutomationScope.PLUGIN_TEST_READ.wireName),
                sideEffectLevel = ToolSideEffectLevel.READ_ONLY.wireName,
            ),
            dispatcher = dispatcher,
        )

    fun pluginLogs(dispatcher: PluginTestToolDispatcher): AutomationToolContributor =
        DelegatingPluginTestTool(
            descriptor = AutomationToolDescriptor(
                id = PluginTestToolNames.PLUGIN_LOGS,
                description = "Query privacy-redacted plugin and playback diagnostic logs (newest-first by default) with level, category, event, correlation, and sequence cursor filters",
                parametersSchema = listOf(
                    param(PluginTestToolDispatcher.ARG_PLUGIN_ID, desc = "Optional plugin identifier filter"),
                    param(PluginTestToolDispatcher.ARG_START_MS, type = "int", desc = "Optional inclusive epoch-ms window start"),
                    param(PluginTestToolDispatcher.ARG_END_MS, type = "int", desc = "Optional inclusive epoch-ms window end"),
                    param(PluginTestToolDispatcher.ARG_LIMIT, type = "int", min = 1, max = 1000, desc = "Maximum entries to return (default 200)"),
                    param(PluginTestToolDispatcher.ARG_ORDER, allowedValues = listOf("desc", "asc"), desc = "Return ordering: desc (newest-first, default) or asc"),
                    param(PluginTestToolDispatcher.ARG_TAIL, type = "bool", desc = "Select newest matching window when truncated (default true)"),
                    param(PluginTestToolDispatcher.ARG_MIN_LEVEL, allowedValues = LOG_LEVEL_NAMES, desc = "Minimum severity level filter (DEBUG|INFO|WARN|ERROR)"),
                    param(PluginTestToolDispatcher.ARG_CATEGORIES, desc = "Comma-separated PluginLogCategory names (e.g. PLAYBACK,HTTP)"),
                    param(PluginTestToolDispatcher.ARG_EVENT, desc = "Case-insensitive event name substring filter"),
                    param(PluginTestToolDispatcher.ARG_TARGET_REQUEST_ID, desc = "Optional log correlation requestId filter (alias: filterRequestId)"),
                    param(PluginTestToolDispatcher.ARG_SINCE_SEQ, type = "int", desc = "Return only entries with sequence number strictly greater than sinceSeq"),
                ),
                returnSchema = "PluginLogsToolResponse",
                requiredScopes = listOf(AdbAutomationScope.PLUGIN_TEST_READ.wireName),
                sideEffectLevel = ToolSideEffectLevel.READ_ONLY.wireName,
            ),
            dispatcher = dispatcher,
        )

    fun createAll(dispatcher: PluginTestToolDispatcher): Set<AutomationToolContributor> = linkedSetOf(
        pluginList(dispatcher),
        pluginInspect(dispatcher),
        pluginCapabilities(dispatcher),
        pluginTestCatalog(dispatcher),
        pluginTestSchema(dispatcher),
        pluginTestRun(dispatcher),
        pluginTestSuite(dispatcher),
        pluginTestStatus(dispatcher),
        pluginTestResult(dispatcher),
        pluginTestCancel(dispatcher),
        pluginTestReport(dispatcher),
        pluginTestEntityMeta(dispatcher),
        pluginLogs(dispatcher),
    )

    private fun param(
        name: String,
        type: String = "string",
        required: Boolean = false,
        allowedValues: List<String> = emptyList(),
        min: Int? = null,
        max: Int? = null,
        desc: String = "",
    ): UiTargetParamSpec = UiTargetParamSpec(
        name = name,
        type = type,
        required = required,
        allowedValues = allowedValues,
        min = min?.toDouble(),
        max = max?.toDouble(),
        description = desc,
    )
}
