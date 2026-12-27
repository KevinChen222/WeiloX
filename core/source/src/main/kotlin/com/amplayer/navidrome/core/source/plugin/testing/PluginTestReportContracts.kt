package com.amplayer.navidrome.core.source.plugin.testing

import kotlinx.serialization.Serializable

/**
 * Redacted preview entry for an opaque entity ref emitted by a plugin test step.
 * Explicitly excludes `sourcePayloadJson`, URLs, tokens, and cookies.
 */
@Serializable
data class PluginTestEntityRefPreview(
    val ref: String,
    val type: String,
    val entityId: String,
) {
    fun sanitized(): PluginTestEntityRefPreview = copy(
        ref = PluginTestSanitizer.redactUrlsAndSecrets(ref),
        type = PluginTestSanitizer.redactUrlsAndSecrets(type),
        entityId = PluginTestSanitizer.redactUrlsAndSecrets(entityId),
    )
}

/**
 * Structured, privacy-redacted report for a single executed or skipped plugin test step.
 */
@Serializable
data class PluginTestStepReport(
    val requestId: String,
    val runId: String,
    val stepId: String,
    val caseId: String,
    val hookName: String? = null,
    val layer: PluginTestLayer,
    val status: PluginTestStepStatus,
    val pluginId: String,
    val pluginVersion: String? = null,
    val contentSha256: String? = null,
    val hostVersion: String? = null,
    val protocolVersion: Int = PLUGIN_TEST_PROTOCOL_VERSION,
    val sanitizedParams: Map<String, String> = emptyMap(),
    val expected: String? = null,
    val actual: String? = null,
    val durationMs: Long = 0L,
    val httpRequestCount: Int = 0,
    val retryCount: Int = 0,
    val networkError: String? = null,
    val httpStatus: Int? = null,
    val businessErrorCode: String? = null,
    val cacheHit: Boolean? = null,
    val cooldownState: String? = null,
    val entityCount: Int? = null,
    val emittedEntityRefs: List<String> = emptyList(),
    val emittedEntityPreview: List<PluginTestEntityRefPreview> = emptyList(),
    val contractChecks: List<PluginTestContractCheck> = emptyList(),
    val failedStage: String? = null,
    val rootCauseCategory: PluginTestRootCauseCategory? = null,
    val verifiableFixHints: List<String> = emptyList(),
    val logWindowStartMs: Long? = null,
    val logWindowEndMs: Long? = null,
    val diagnosticsArtifactUri: String? = null,
    val skipReason: String? = null,
) {
    fun sanitized(): PluginTestStepReport = copy(
        sanitizedParams = PluginTestSanitizer.sanitizeParams(sanitizedParams),
        expected = PluginTestSanitizer.sanitizeOptionalText(expected),
        actual = PluginTestSanitizer.sanitizeOptionalText(actual),
        networkError = PluginTestSanitizer.sanitizeOptionalText(networkError),
        cooldownState = PluginTestSanitizer.sanitizeOptionalText(cooldownState),
        emittedEntityPreview = emittedEntityPreview.map { it.sanitized() },
        contractChecks = contractChecks.map { check ->
            check.copy(
                expected = PluginTestSanitizer.sanitizeText(check.expected),
                actual = PluginTestSanitizer.sanitizeText(check.actual),
                message = PluginTestSanitizer.sanitizeOptionalText(check.message),
            )
        },
        failedStage = PluginTestSanitizer.sanitizeOptionalText(failedStage),
        verifiableFixHints = PluginTestSanitizer.sanitizeStringList(verifiableFixHints),
        skipReason = PluginTestSanitizer.sanitizeOptionalText(skipReason),
    )
}

/**
 * Aggregated pass/fail/skip/blocked counters for a single [PluginTestLayer].
 */
@Serializable
data class PluginTestLayerSummary(
    val layer: PluginTestLayer,
    val total: Int = 0,
    val passed: Int = 0,
    val failed: Int = 0,
    val skipped: Int = 0,
    val blocked: Int = 0,
    val cancelled: Int = 0,
)

/**
 * Complete, privacy-redacted report for an entire plugin test suite or declarative plan run.
 */
@Serializable
data class PluginTestRunReport(
    val protocolVersion: Int = PLUGIN_TEST_PROTOCOL_VERSION,
    val requestId: String,
    val runId: String,
    val pluginId: String,
    val pluginName: String? = null,
    val pluginVersion: String? = null,
    val contentSha256: String? = null,
    val hostVersion: String? = null,
    val suiteId: String? = null,
    val planId: String? = null,
    val status: PluginTestRunStatus,
    val startedAtEpochMs: Long,
    val finishedAtEpochMs: Long? = null,
    val durationMs: Long = 0L,
    val totalSteps: Int = 0,
    val passedSteps: Int = 0,
    val failedSteps: Int = 0,
    val skippedSteps: Int = 0,
    val blockedSteps: Int = 0,
    val cancelledSteps: Int = 0,
    val circuitBroken: Boolean = false,
    val circuitBreakReason: String? = null,
    val layerSummaries: List<PluginTestLayerSummary> = emptyList(),
    val rootCauseCounts: Map<String, Int> = emptyMap(),
    val steps: List<PluginTestStepReport> = emptyList(),
    val logWindowStartMs: Long? = null,
    val logWindowEndMs: Long? = null,
    val diagnosticsArtifactUri: String? = null,
) {
    fun sanitized(): PluginTestRunReport = copy(
        pluginName = PluginTestSanitizer.sanitizeOptionalText(pluginName),
        circuitBreakReason = PluginTestSanitizer.sanitizeOptionalText(circuitBreakReason),
        steps = steps.map { it.sanitized() },
    )

    companion object {
        fun summarizeLayers(steps: List<PluginTestStepReport>): List<PluginTestLayerSummary> =
            PluginTestLayer.entries.mapNotNull { layer ->
                val matching = steps.filter { it.layer == layer }
                if (matching.isEmpty()) {
                    null
                } else {
                    PluginTestLayerSummary(
                        layer = layer,
                        total = matching.size,
                        passed = matching.count { it.status == PluginTestStepStatus.PASSED },
                        failed = matching.count { it.status == PluginTestStepStatus.FAILED },
                        skipped = matching.count { it.status == PluginTestStepStatus.SKIPPED },
                        blocked = matching.count { it.status == PluginTestStepStatus.BLOCKED },
                        cancelled = matching.count { it.status == PluginTestStepStatus.CANCELLED },
                    )
                }
            }

        fun summarizeRootCauses(steps: List<PluginTestStepReport>): Map<String, Int> {
            val counts = LinkedHashMap<String, Int>()
            for (step in steps) {
                val category = step.rootCauseCategory ?: continue
                counts[category.wireName] = (counts[category.wireName] ?: 0) + 1
            }
            return counts
        }
    }
}

/**
 * Declarative assertion evaluated against a step's sanitized report fields.
 */
@Serializable
data class PluginDeclarativeTestAssertion(
    val field: String,
    val operator: String = "eq",
    val expected: String,
) {
    companion object {
        val ALLOWED_FIELDS: Set<String> = setOf(
            "status",
            "entityCount",
            "httpStatus",
            "businessErrorCode",
            "contractAllPassed",
            "cacheHit",
            "layer",
            "actual",
        )

        val ALLOWED_OPERATORS: Set<String> = setOf(
            "eq",
            "neq",
            "gte",
            "lte",
            "contains",
            "not_empty",
        )
    }
}

/**
 * Single step in a [PluginDeclarativeTestPlan] referencing a registered test case ID, sanitized
 * parameters, optional opaque entity ref bindings from earlier steps, and declarative assertions.
 */
@Serializable
data class PluginDeclarativeTestStep(
    val stepId: String,
    val caseId: String,
    val layer: PluginTestLayer? = null,
    val params: Map<String, String> = emptyMap(),
    val inputRefBindings: Map<String, String> = emptyMap(),
    val outputRefAlias: String? = null,
    val assertions: List<PluginDeclarativeTestAssertion> = emptyList(),
    val continueOnFailure: Boolean = false,
)

/**
 * Machine-validated declarative JSON test plan.
 * Strictly references registered host test case IDs and never allows arbitrary script execution.
 */
@Serializable
data class PluginDeclarativeTestPlan(
    val schemaVersion: Int = PLUGIN_TEST_PROTOCOL_VERSION,
    val planId: String,
    val pluginId: String,
    val description: String? = null,
    val stopOnFirstFailure: Boolean = false,
    val restorePlaybackContext: Boolean = true,
    val maxHttpRequests: Int = DEFAULT_MAX_HTTP_REQUESTS,
    val steps: List<PluginDeclarativeTestStep> = emptyList(),
) {
    companion object {
        const val DEFAULT_MAX_HTTP_REQUESTS: Int = 40
        const val MAX_ALLOWED_HTTP_REQUESTS: Int = 200
        const val MAX_ALLOWED_STEPS: Int = 64
    }
}
