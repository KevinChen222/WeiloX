package com.amplayer.navidrome.core.automation.plugintest

import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AdbPreAuthSessionController
import com.amplayer.navidrome.core.automation.session.SelfElevationGuard
import com.amplayer.navidrome.core.source.plugin.testing.PLUGIN_TEST_PROTOCOL_VERSION
import com.amplayer.navidrome.core.source.plugin.testing.PluginDeclarativeTestAssertion
import com.amplayer.navidrome.core.source.plugin.testing.PluginDeclarativeTestPlan
import com.amplayer.navidrome.core.source.plugin.testing.PluginDeclarativeTestStep
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestSanitizer
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestStepReport
import java.util.Locale

/**
 * Validation result for a [PluginDeclarativeTestPlan].
 */
sealed interface PlanValidationResult {
    data class Valid(
        val plan: PluginDeclarativeTestPlan,
        val resolvedCases: List<Pair<PluginDeclarativeTestStep, PluginTestCaseDefinition>>,
    ) : PlanValidationResult

    data class Invalid(
        val errorCode: String,
        val message: String,
    ) : PlanValidationResult
}

/**
 * Enforces strict schema, security, and authorization validation on [PluginDeclarativeTestPlan].
 * Rejects unregistered case IDs, arbitrary code/file/network keys, forward/unknown ref bindings,
 * self-elevation tokens, and unauthorized scopes before a single step runs.
 */
object PluginTestPlanValidator {

    private val SAFE_ID_REGEX = Regex("^[A-Za-z0-9._-]{1,64}$")

    private val FORBIDDEN_EXECUTION_PARAM_KEYS: Set<String> = setOf(
        "__eval",
        "eval",
        "script",
        "code",
        "js",
        "javascript",
        "function",
        "fn",
        "filepath",
        "file_path",
        "localpath",
        "local_path",
        "rawurl",
        "raw_url",
        "arbitraryurl",
        "arbitrary_url",
        "shell",
        "command",
        "cmd",
    )

    fun validate(
        plan: PluginDeclarativeTestPlan,
        caseRegistry: PluginTestCaseRegistry,
        sessionManager: AdbAutomationSessionManager,
        preAuthController: AdbPreAuthSessionController?,
        inspection: PluginTestInspectionSnapshot? = null,
    ): PlanValidationResult {
        if (plan.schemaVersion != PLUGIN_TEST_PROTOCOL_VERSION) {
            return PlanValidationResult.Invalid(
                AutomationErrorCodes.BAD_REQUEST,
                "Unsupported plan schemaVersion=${plan.schemaVersion}; expected $PLUGIN_TEST_PROTOCOL_VERSION",
            )
        }
        if (!isSafeIdentifier(plan.planId)) {
            return PlanValidationResult.Invalid(
                AutomationErrorCodes.BAD_REQUEST,
                "Invalid planId '${plan.planId}'; must match ${SAFE_ID_REGEX.pattern}",
            )
        }
        val cleanPluginId = plan.pluginId.trim()
        if (cleanPluginId.isEmpty()) {
            return PlanValidationResult.Invalid(
                AutomationErrorCodes.BAD_REQUEST,
                "Declarative test plan requires a non-blank pluginId",
            )
        }
        if (plan.steps.isEmpty()) {
            return PlanValidationResult.Invalid(
                AutomationErrorCodes.BAD_REQUEST,
                "Declarative test plan must contain at least one step",
            )
        }
        if (plan.steps.size > PluginDeclarativeTestPlan.MAX_ALLOWED_STEPS) {
            return PlanValidationResult.Invalid(
                AutomationErrorCodes.BAD_REQUEST,
                "Declarative test plan exceeds maximum of ${PluginDeclarativeTestPlan.MAX_ALLOWED_STEPS} steps",
            )
        }
        if (plan.maxHttpRequests !in 1..PluginDeclarativeTestPlan.MAX_ALLOWED_HTTP_REQUESTS) {
            return PlanValidationResult.Invalid(
                AutomationErrorCodes.BAD_REQUEST,
                "maxHttpRequests must be within 1..${PluginDeclarativeTestPlan.MAX_ALLOWED_HTTP_REQUESTS}",
            )
        }

        val session = sessionManager.currentSnapshot()
        if (!session.isActive) {
            return PlanValidationResult.Invalid(
                AutomationErrorCodes.SESSION_INACTIVE,
                "ADB automation session is inactive or expired",
            )
        }
        if (AdbAutomationScope.PLUGIN_TEST_READ !in session.grantedScopes) {
            return PlanValidationResult.Invalid(
                AutomationErrorCodes.SCOPE_DENIED,
                "Missing required scope: ${AdbAutomationScope.PLUGIN_TEST_READ.wireName}",
            )
        }
        if (preAuthController != null && !preAuthController.isPluginTestReadAuthorized(cleanPluginId)) {
            return PlanValidationResult.Invalid(
                AutomationErrorCodes.SCOPE_DENIED,
                "Plugin '$cleanPluginId' is not authorized under current pre-authorization plugin test bounds",
            )
        }

        val seenStepIds = LinkedHashSet<String>(plan.steps.size)
        val emittedAliases = LinkedHashSet<String>()
        val resolved = ArrayList<Pair<PluginDeclarativeTestStep, PluginTestCaseDefinition>>(plan.steps.size)

        for (step in plan.steps) {
            if (!isSafeIdentifier(step.stepId)) {
                return PlanValidationResult.Invalid(
                    AutomationErrorCodes.BAD_REQUEST,
                    "Invalid stepId '${step.stepId}'",
                )
            }
            if (!seenStepIds.add(step.stepId)) {
                return PlanValidationResult.Invalid(
                    AutomationErrorCodes.BAD_REQUEST,
                    "Duplicate stepId '${step.stepId}' in plan '${plan.planId}'",
                )
            }
            val elevation = SelfElevationGuard.checkAction(
                action = step.caseId,
                target = step.caseId,
                arguments = step.params,
            )
            if (!elevation.allowed) {
                return PlanValidationResult.Invalid(
                    elevation.errorCode ?: AutomationErrorCodes.SELF_ELEVATION_FORBIDDEN,
                    elevation.reason ?: "Plan step '${step.stepId}' violates self-elevation boundary",
                )
            }
            val definition = caseRegistry.findCase(step.caseId) ?: return PlanValidationResult.Invalid(
                AutomationErrorCodes.BAD_REQUEST,
                "Unregistered test case '${step.caseId}' in step '${step.stepId}'",
            )
            val requestedLayer = step.layer
            if (requestedLayer != null && requestedLayer != definition.layer) {
                return PlanValidationResult.Invalid(
                    AutomationErrorCodes.BAD_REQUEST,
                    "Step '${step.stepId}' requested layer '${requestedLayer.wireName}' but case '${definition.caseId}' belongs to '${definition.layer.wireName}'",
                )
            }
            val missingScopes = definition.requiredScopes - session.grantedScopes
            if (missingScopes.isNotEmpty()) {
                val names = missingScopes.map { it.wireName }.sorted().joinToString(",")
                return PlanValidationResult.Invalid(
                    AutomationErrorCodes.SCOPE_DENIED,
                    "Step '${step.stepId}' (${definition.caseId}) missing required scope(s): $names",
                )
            }
            val playlistOp = definition.requiresAccountPlaylistGrant
            if (playlistOp != null && inspection != null) {
                val acct = inspection.accountRef
                val allowed = !acct.isNullOrBlank() && sessionManager.isPlaylistOperationAllowed(
                    serverId = inspection.serverId,
                    accountRef = acct,
                    operation = playlistOp,
                )
                if (!allowed) {
                    return PlanValidationResult.Invalid(
                        AutomationErrorCodes.SCOPE_DENIED,
                        "Step '${step.stepId}' (${definition.caseId}) requires an explicit per-account playlist write grant",
                    )
                }
            }
            validateParams(step.params, "step '${step.stepId}'")?.let { return it }
            for ((paramKey, alias) in step.inputRefBindings) {
                if (paramKey.isBlank() || alias.isBlank() || alias !in emittedAliases) {
                    return PlanValidationResult.Invalid(
                        AutomationErrorCodes.BAD_REQUEST,
                        "Step '${step.stepId}' references unknown or forward outputRefAlias '$alias'",
                    )
                }
            }
            for (assertion in step.assertions) {
                if (assertion.field !in PluginDeclarativeTestAssertion.ALLOWED_FIELDS) {
                    return PlanValidationResult.Invalid(
                        AutomationErrorCodes.BAD_REQUEST,
                        "Unsupported assertion field '${assertion.field}' in step '${step.stepId}'",
                    )
                }
                if (assertion.operator !in PluginDeclarativeTestAssertion.ALLOWED_OPERATORS) {
                    return PlanValidationResult.Invalid(
                        AutomationErrorCodes.BAD_REQUEST,
                        "Unsupported assertion operator '${assertion.operator}' in step '${step.stepId}'",
                    )
                }
            }
            val outputAlias = step.outputRefAlias?.trim()?.takeIf { it.isNotEmpty() }
            if (outputAlias != null) {
                if (!isSafeIdentifier(outputAlias)) {
                    return PlanValidationResult.Invalid(
                        AutomationErrorCodes.BAD_REQUEST,
                        "Invalid outputRefAlias '$outputAlias' in step '${step.stepId}'",
                    )
                }
                emittedAliases += outputAlias
            }
            resolved += step to definition
        }

        return PlanValidationResult.Valid(plan = plan.copy(pluginId = cleanPluginId), resolvedCases = resolved)
    }

    fun evaluateAssertions(
        stepReport: PluginTestStepReport,
        assertions: List<PluginDeclarativeTestAssertion>,
    ): List<String> {
        if (assertions.isEmpty()) return emptyList()
        val failures = mutableListOf<String>()
        for (assertion in assertions) {
            val actualValue: String? = when (assertion.field) {
                "status" -> stepReport.status.wireName
                "entityCount" -> stepReport.entityCount?.toString()
                "httpStatus" -> stepReport.httpStatus?.toString()
                "businessErrorCode" -> stepReport.businessErrorCode
                "contractAllPassed" -> stepReport.contractChecks.all { it.passed }.toString()
                "cacheHit" -> stepReport.cacheHit?.toString()
                "layer" -> stepReport.layer.wireName
                "actual" -> stepReport.actual
                else -> null
            }
            val passed = when (assertion.operator) {
                "eq" -> actualValue == assertion.expected
                "neq" -> actualValue != assertion.expected
                "gte" -> (actualValue?.toDoubleOrNull() ?: Double.NEGATIVE_INFINITY) >=
                    (assertion.expected.toDoubleOrNull() ?: Double.POSITIVE_INFINITY)
                "lte" -> (actualValue?.toDoubleOrNull() ?: Double.POSITIVE_INFINITY) <=
                    (assertion.expected.toDoubleOrNull() ?: Double.NEGATIVE_INFINITY)
                "contains" -> actualValue?.contains(assertion.expected, ignoreCase = true) == true
                "not_empty" -> !actualValue.isNullOrBlank()
                else -> false
            }
            if (!passed) {
                failures += "Assertion failed: ${assertion.field} ${assertion.operator} '${assertion.expected}' (actual='${actualValue ?: "null"}')"
            }
        }
        return failures
    }

    /**
     * Validates a caller-supplied parameter map against [SelfElevationGuard], forbidden execution
     * keys, and sensitive credential/payload keys.
     */
    fun validateParams(
        params: Map<String, String>,
        contextLabel: String,
    ): PlanValidationResult.Invalid? {
        if (params.isEmpty()) return null
        val elevation = SelfElevationGuard.checkAction(
            action = "plugin_test_params",
            target = "plugin_test_params",
            arguments = params,
        )
        if (!elevation.allowed) {
            return PlanValidationResult.Invalid(
                elevation.errorCode ?: AutomationErrorCodes.SELF_ELEVATION_FORBIDDEN,
                elevation.reason ?: "Parameters in $contextLabel violate self-elevation boundary",
            )
        }
        for ((key, _) in params) {
            val normalizedKey = key.trim().lowercase(Locale.ROOT)
            if (normalizedKey in FORBIDDEN_EXECUTION_PARAM_KEYS || PluginTestSanitizer.isSensitiveParamKey(key)) {
                return PlanValidationResult.Invalid(
                    AutomationErrorCodes.BAD_REQUEST,
                    "Forbidden or sensitive parameter '$key' is not allowed in $contextLabel",
                )
            }
        }
        return null
    }

    private fun isSafeIdentifier(raw: String): Boolean {
        val trimmed = raw.trim()
        return SAFE_ID_REGEX.matches(trimmed) && trimmed != "." && trimmed != ".."
    }
}
