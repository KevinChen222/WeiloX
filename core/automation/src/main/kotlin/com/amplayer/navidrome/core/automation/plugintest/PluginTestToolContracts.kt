package com.amplayer.navidrome.core.automation.plugintest

import com.amplayer.navidrome.core.source.PluginDiagnosticLogEntry
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.plugin.testing.PLUGIN_TEST_PROTOCOL_VERSION
import com.amplayer.navidrome.core.source.plugin.testing.PluginDeclarativeTestAssertion
import com.amplayer.navidrome.core.source.plugin.testing.PluginDeclarativeTestPlan
import com.amplayer.navidrome.core.source.plugin.testing.PluginHookAvailability
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestCapabilityEntry
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestLayer
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestRootCauseCategory
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestRunReport
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestRunStatus
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestSuiteId
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Canonical identifiers for all 13 host-audited plugin testing automation tools registered via
 * `@IntoSet AutomationToolContributor`.
 */
object PluginTestToolNames {
    const val PLUGIN_LIST: String = "plugin.list"
    const val PLUGIN_INSPECT: String = "plugin.inspect"
    const val PLUGIN_CAPABILITIES: String = "plugin.capabilities"
    const val PLUGIN_TEST_CATALOG: String = "plugin.test.catalog"
    const val PLUGIN_TEST_SCHEMA: String = "plugin.test.schema"
    const val PLUGIN_TEST_RUN: String = "plugin.test.run"
    const val PLUGIN_TEST_SUITE: String = "plugin.test.suite"
    const val PLUGIN_TEST_STATUS: String = "plugin.test.status"
    const val PLUGIN_TEST_RESULT: String = "plugin.test.result"
    const val PLUGIN_TEST_CANCEL: String = "plugin.test.cancel"
    const val PLUGIN_TEST_REPORT: String = "plugin.test.report"
    const val PLUGIN_TEST_ENTITY_META: String = "plugin.test.entity_meta"
    const val PLUGIN_LOGS: String = "plugin.logs"

    val ALL: Set<String> = linkedSetOf(
        PLUGIN_LIST,
        PLUGIN_INSPECT,
        PLUGIN_CAPABILITIES,
        PLUGIN_TEST_CATALOG,
        PLUGIN_TEST_SCHEMA,
        PLUGIN_TEST_RUN,
        PLUGIN_TEST_SUITE,
        PLUGIN_TEST_STATUS,
        PLUGIN_TEST_RESULT,
        PLUGIN_TEST_CANCEL,
        PLUGIN_TEST_REPORT,
        PLUGIN_TEST_ENTITY_META,
        PLUGIN_LOGS,
    )
}

@Serializable
data class PluginListToolResponse(
    val ok: Boolean = true,
    val protocolVersion: Int = PLUGIN_TEST_PROTOCOL_VERSION,
    val requestId: String,
    val preAuthCeilingActive: Boolean = false,
    val totalCount: Int,
    val plugins: List<PluginTestPluginSummary> = emptyList(),
)

@Serializable
data class PluginInspectToolResponse(
    val ok: Boolean = true,
    val protocolVersion: Int = PLUGIN_TEST_PROTOCOL_VERSION,
    val requestId: String,
    val plugin: PluginTestInspectionSnapshot,
)

@Serializable
data class PluginCapabilitiesToolResponse(
    val ok: Boolean = true,
    val protocolVersion: Int = PLUGIN_TEST_PROTOCOL_VERSION,
    val requestId: String,
    val pluginId: String,
    val pluginKind: PluginKind,
    val exportedHookCount: Int,
    val capabilities: List<PluginTestCapabilityEntry>,
)

@Serializable
data class PluginTestCatalogToolResponse(
    val ok: Boolean = true,
    val protocolVersion: Int = PLUGIN_TEST_PROTOCOL_VERSION,
    val requestId: String,
    val catalog: PluginTestCatalogSnapshotDto,
)

@Serializable
data class PluginTestSchemaToolResponse(
    val ok: Boolean = true,
    val protocolVersion: Int = PLUGIN_TEST_PROTOCOL_VERSION,
    val requestId: String,
    val schemaVersion: Int = PLUGIN_TEST_PROTOCOL_VERSION,
    val layers: List<String>,
    val suites: List<String>,
    val availabilityCategories: List<String>,
    val rootCauseCategories: List<String>,
    val declarativePlanSchemaJson: String,
    val reportSchemaJson: String,
)

@Serializable
data class PluginTestRunToolResponse(
    val ok: Boolean = true,
    val protocolVersion: Int = PLUGIN_TEST_PROTOCOL_VERSION,
    val requestId: String,
    val report: PluginTestRunReport,
)

@Serializable
data class PluginTestStatusToolResponse(
    val ok: Boolean = true,
    val protocolVersion: Int = PLUGIN_TEST_PROTOCOL_VERSION,
    val requestId: String,
    val runId: String,
    val runRequestId: String,
    val pluginId: String,
    val status: PluginTestRunStatus,
    val totalSteps: Int,
    val passedSteps: Int,
    val failedSteps: Int,
    val skippedSteps: Int,
    val blockedSteps: Int,
    val cancelledSteps: Int,
    val circuitBroken: Boolean,
    val circuitBreakReason: String? = null,
    val durationMs: Long,
)

@Serializable
data class PluginTestCancelToolResponse(
    val ok: Boolean = true,
    val protocolVersion: Int = PLUGIN_TEST_PROTOCOL_VERSION,
    val requestId: String,
    val runId: String,
    val cancelled: Boolean,
    val status: PluginTestRunStatus,
    val message: String,
)

@Serializable
data class PluginTestReportToolResponse(
    val ok: Boolean = true,
    val protocolVersion: Int = PLUGIN_TEST_PROTOCOL_VERSION,
    val requestId: String,
    val format: String,
    val runId: String,
    val markdownSummary: String? = null,
    val report: PluginTestRunReport? = null,
)

@Serializable
data class PluginTestEntityMetaToolResponse(
    val ok: Boolean = true,
    val protocolVersion: Int = PLUGIN_TEST_PROTOCOL_VERSION,
    val requestId: String,
    val ref: String,
    val type: String,
    val entityId: String,
    val pluginId: String,
    val serverId: String,
    val title: String? = null,
    val subtitle: String? = null,
    val hasSourcePayload: Boolean = false,
    val runId: String? = null,
    val remainingTtlMs: Long = 0L,
)

@Serializable
data class PluginLogsToolResponse(
    val ok: Boolean = true,
    val protocolVersion: Int = PLUGIN_TEST_PROTOCOL_VERSION,
    val requestId: String,
    val pluginId: String? = null,
    val order: String = "desc",
    val totalCount: Int,
    val nextSeq: Long? = null,
    val truncated: Boolean = false,
    val entries: List<PluginDiagnosticLogEntry> = emptyList(),
)

/**
 * Generates machine-readable Draft-07 JSON schemas for declarative plans and test reports, plus
 * concise Markdown summaries for `plugin.test.report`.
 */
object PluginTestSchemaBuilder {

    fun buildSchemaResponse(requestId: String): PluginTestSchemaToolResponse =
        PluginTestSchemaToolResponse(
            requestId = requestId,
            layers = PluginTestLayer.entries.map { it.wireName },
            suites = PluginTestSuiteId.entries.map { it.wireName },
            availabilityCategories = PluginHookAvailability.entries.map { it.wireName },
            rootCauseCategories = PluginTestRootCauseCategory.entries.map { it.wireName },
            declarativePlanSchemaJson = buildDeclarativePlanSchema(),
            reportSchemaJson = buildReportSchema(),
        )

    fun formatMarkdownReport(report: PluginTestRunReport): String = buildString {
        appendLine("# Plugin Test Report: ${report.pluginId}")
        appendLine("- runId: `${report.runId}` | requestId: `${report.requestId}`")
        appendLine("- status: `${report.status.wireName}` | durationMs: `${report.durationMs}`")
        appendLine("- version: `${report.pluginVersion ?: "unknown"}` | sha256: `${report.contentSha256?.take(12) ?: "unknown"}`")
        appendLine(
            "- steps: total=${report.totalSteps}, passed=${report.passedSteps}, failed=${report.failedSteps}, " +
                "skipped=${report.skippedSteps}, blocked=${report.blockedSteps}, cancelled=${report.cancelledSteps}",
        )
        if (report.circuitBroken) {
            appendLine("- circuitBroken: `true` (${report.circuitBreakReason ?: "unknown"})")
        }
        if (report.layerSummaries.isNotEmpty()) {
            appendLine("## Layers")
            for (summary in report.layerSummaries) {
                appendLine(
                    "- `${summary.layer.wireName}`: passed=${summary.passed}/${summary.total}, " +
                        "failed=${summary.failed}, skipped=${summary.skipped}, blocked=${summary.blocked}",
                )
            }
        }
        if (report.rootCauseCounts.isNotEmpty()) {
            appendLine("## Root Causes")
            for ((cause, count) in report.rootCauseCounts) {
                appendLine("- `$cause`: $count")
            }
        }
        appendLine("## Steps")
        for (step in report.steps) {
            val causeSuffix = step.rootCauseCategory?.let { " rootCause=`${it.wireName}`" }.orEmpty()
            val detail = step.skipReason ?: step.actual ?: ""
            appendLine("- `[${step.status.wireName}]` `${step.stepId}` (`${step.caseId}`, `${step.layer.wireName}`)$causeSuffix $detail".trim())
        }
    }

    private fun buildDeclarativePlanSchema(): String = buildJsonObject {
        put("\$schema", "http://json-schema.org/draft-07/schema#")
        put("title", "PluginDeclarativeTestPlan")
        put("type", "object")
        put("required", buildJsonArray { add(JsonPrimitive("planId")); add(JsonPrimitive("pluginId")); add(JsonPrimitive("steps")) })
        put("properties", buildJsonObject {
            put("schemaVersion", buildJsonObject { put("type", "integer"); put("const", PLUGIN_TEST_PROTOCOL_VERSION) })
            put("planId", buildJsonObject { put("type", "string") })
            put("pluginId", buildJsonObject { put("type", "string") })
            put("description", buildJsonObject { put("type", "string") })
            put("stopOnFirstFailure", buildJsonObject { put("type", "boolean") })
            put("restorePlaybackContext", buildJsonObject { put("type", "boolean") })
            put("maxHttpRequests", buildJsonObject {
                put("type", "integer")
                put("minimum", 1)
                put("maximum", PluginDeclarativeTestPlan.MAX_ALLOWED_HTTP_REQUESTS)
            })
            put("steps", buildJsonObject {
                put("type", "array")
                put("minItems", 1)
                put("maxItems", PluginDeclarativeTestPlan.MAX_ALLOWED_STEPS)
                put("items", buildJsonObject {
                    put("type", "object")
                    put("required", buildJsonArray { add(JsonPrimitive("stepId")); add(JsonPrimitive("caseId")) })
                    put("properties", buildJsonObject {
                        put("stepId", buildJsonObject { put("type", "string") })
                        put("caseId", buildJsonObject { put("type", "string") })
                        put("layer", buildJsonObject {
                            put("type", "string")
                            put("enum", buildJsonArray { PluginTestLayer.entries.forEach { add(JsonPrimitive(it.wireName)) } })
                        })
                        put("params", buildJsonObject { put("type", "object") })
                        put("inputRefBindings", buildJsonObject { put("type", "object") })
                        put("outputRefAlias", buildJsonObject { put("type", "string") })
                        put("continueOnFailure", buildJsonObject { put("type", "boolean") })
                        put("assertions", buildJsonObject {
                            put("type", "array")
                            put("items", buildJsonObject {
                                put("type", "object")
                                put("properties", buildJsonObject {
                                    put("field", buildJsonObject {
                                        put("type", "string")
                                        put("enum", buildJsonArray {
                                            PluginDeclarativeTestAssertion.ALLOWED_FIELDS.sorted().forEach { add(JsonPrimitive(it)) }
                                        })
                                    })
                                    put("operator", buildJsonObject {
                                        put("type", "string")
                                        put("enum", buildJsonArray {
                                            PluginDeclarativeTestAssertion.ALLOWED_OPERATORS.sorted().forEach { add(JsonPrimitive(it)) }
                                        })
                                    })
                                    put("expected", buildJsonObject { put("type", "string") })
                                })
                            })
                        })
                    })
                })
            })
        })
    }.toString()

    private fun buildReportSchema(): String = buildJsonObject {
        put("\$schema", "http://json-schema.org/draft-07/schema#")
        put("title", "PluginTestRunReport")
        put("type", "object")
        put("properties", buildJsonObject {
            put("protocolVersion", buildJsonObject { put("type", "integer") })
            put("requestId", buildJsonObject { put("type", "string") })
            put("runId", buildJsonObject { put("type", "string") })
            put("pluginId", buildJsonObject { put("type", "string") })
            put("status", buildJsonObject {
                put("type", "string")
                put("enum", buildJsonArray { PluginTestRunStatus.entries.forEach { add(JsonPrimitive(it.wireName)) } })
            })
            put("rootCauseCategory", buildJsonObject {
                put("type", "string")
                put("enum", buildJsonArray { PluginTestRootCauseCategory.entries.forEach { add(JsonPrimitive(it.wireName)) } })
            })
        })
    }.toString()
}
