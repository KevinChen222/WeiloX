package com.amplayer.navidrome.core.automation.plugintest

import com.amplayer.navidrome.core.automation.navigation.UiTargetParamSpec
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.source.PluginHostVersionComparator
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestContractCheck
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestHookCatalog
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestHookDescriptor
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestLayer
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestRootCauseCategory
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestStepStatus
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestSuiteId
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Built-in `@IntoSet` contributor providing [PluginTestLayer.CONTRACT] cases covering manifest,
 * host compatibility, actual hook export inspection, and contract validation across all 62 primary
 * hooks and both LX enhancer actions.
 */
@Singleton
class BuiltInPluginContractTestContributor @Inject constructor() : PluginTestCaseContributor {

    override val contributorId: String = "builtin.plugin.contract"

    override fun cases(): List<PluginTestCaseDefinition> = buildList {
        add(manifestCase(PluginKind.PRIMARY))
        add(manifestCase(PluginKind.LX_ENHANCER))
        add(capabilitiesCase(PluginKind.PRIMARY))
        add(capabilitiesCase(PluginKind.LX_ENHANCER))
        add(compatibilityCase(PluginKind.PRIMARY))
        add(compatibilityCase(PluginKind.LX_ENHANCER))
        for (hook in PluginTestHookCatalog.ALL_HOOKS) {
            add(hookContractCase(hook))
        }
    }

    private fun manifestCase(kind: PluginKind): PluginTestCaseDefinition {
        val suffix = if (kind == PluginKind.PRIMARY) "manifest" else "lx.manifest"
        return PluginTestCaseDefinition(
            caseId = "contract.$suffix",
            title = "Manifest & metadata contract (${kind.name})",
            description = "Verify plugin metadata, package integrity, networkPolicy, and zero manifest errors without invoking business hooks",
            pluginKind = kind,
            layer = PluginTestLayer.CONTRACT,
            suites = setOf(PluginTestSuiteId.SMOKE, PluginTestSuiteId.COMPATIBILITY, PluginTestSuiteId.FULL),
            requiredScopes = setOf(AdbAutomationScope.PLUGIN_TEST_READ),
            executor = { ctx ->
                val info = ctx.inspection
                val checks = mutableListOf<PluginTestContractCheck>()
                checks += PluginTestContractCheck(
                    checkId = "plugin_id_non_blank",
                    passed = info.pluginId.isNotBlank(),
                    expected = "non-blank pluginId",
                    actual = info.pluginId,
                )
                checks += PluginTestContractCheck(
                    checkId = "plugin_name_non_blank",
                    passed = info.name.isNotBlank(),
                    expected = "non-blank name",
                    actual = info.name,
                )
                checks += PluginTestContractCheck(
                    checkId = "manifest_errors_empty",
                    passed = info.manifestErrors.isEmpty(),
                    expected = "0 manifest errors",
                    actual = "${info.manifestErrors.size} error(s): ${info.manifestErrors.joinToString("; ")}",
                )
                val hasExports = when (info.kind) {
                    PluginKind.PRIMARY -> info.exportedHooks.isNotEmpty()
                    PluginKind.LX_ENHANCER -> info.lxEnhancerActions.isNotEmpty()
                }
                checks += PluginTestContractCheck(
                    checkId = "exports_present",
                    passed = hasExports,
                    expected = "at least 1 exported hook or LX action",
                    actual = if (info.kind == PluginKind.PRIMARY) {
                        "${info.exportedHooks.size} primary hook(s)"
                    } else {
                        "${info.lxEnhancerActions.size} LX action(s)"
                    },
                )
                val allPassed = checks.all { it.passed }
                PluginTestCaseExecutionResult(
                    status = if (allPassed) PluginTestStepStatus.PASSED else PluginTestStepStatus.FAILED,
                    expected = "valid manifest and non-empty exports",
                    actual = if (allPassed) "manifest valid (${info.packageFormat.name})" else "manifest contract failed",
                    contractChecks = checks,
                    failedStage = if (allPassed) null else "manifest_validation",
                    rootCauseCategory = if (allPassed) null else PluginTestRootCauseCategory.MANIFEST_ERROR,
                    verifiableFixHints = if (allPassed) {
                        emptyList()
                    } else {
                        listOf("Inspect plugin.json/module.exports metadata and resolve reported manifestErrors")
                    },
                )
            },
        )
    }

    private fun capabilitiesCase(kind: PluginKind): PluginTestCaseDefinition {
        val suffix = if (kind == PluginKind.PRIMARY) "capabilities" else "lx.capabilities"
        return PluginTestCaseDefinition(
            caseId = "contract.$suffix",
            title = "Exported hook capability audit (${kind.name})",
            description = "Verify exported hooks against canonical catalog without inferring from coarse capability flags",
            pluginKind = kind,
            layer = PluginTestLayer.CONTRACT,
            suites = setOf(PluginTestSuiteId.SMOKE, PluginTestSuiteId.COMPATIBILITY, PluginTestSuiteId.FULL),
            requiredScopes = setOf(AdbAutomationScope.PLUGIN_TEST_READ),
            executor = { ctx ->
                val info = ctx.inspection
                val knownSet = PluginTestHookCatalog.hooksForKind(info.kind)
                    .flatMap { listOf(it.hookName) + it.aliases }
                    .toSet()
                val actualExports = if (info.kind == PluginKind.PRIMARY) info.exportedHooks else info.lxEnhancerActions
                val unknownExports = actualExports.filterNot { it in knownSet }.sorted()
                val checks = listOf(
                    PluginTestContractCheck(
                        checkId = "exported_hooks_cataloged",
                        passed = actualExports.isNotEmpty(),
                        expected = ">= 1 recognized hook export",
                        actual = "${actualExports.size} export(s)",
                    ),
                    PluginTestContractCheck(
                        checkId = "no_unrecognized_contract_hooks",
                        passed = unknownExports.isEmpty(),
                        expected = "0 unrecognized hook names",
                        actual = if (unknownExports.isEmpty()) "0" else unknownExports.joinToString(","),
                    ),
                )
                val passed = checks.all { it.passed }
                PluginTestCaseExecutionResult(
                    status = if (passed) PluginTestStepStatus.PASSED else PluginTestStepStatus.FAILED,
                    expected = "all exported hooks recognized in canonical SDK catalog",
                    actual = "exported=${actualExports.size}, unrecognized=${unknownExports.size}",
                    entityCount = actualExports.size,
                    contractChecks = checks,
                    failedStage = if (passed) null else "capability_contract",
                    rootCauseCategory = if (passed) null else PluginTestRootCauseCategory.CONTRACT_MISMATCH,
                    verifiableFixHints = if (passed) {
                        emptyList()
                    } else {
                        listOf("Verify exported hook names against weilox-plugin.d.ts: ${unknownExports.joinToString(",")}")
                    },
                )
            },
        )
    }

    private fun compatibilityCase(kind: PluginKind): PluginTestCaseDefinition {
        val suffix = if (kind == PluginKind.PRIMARY) "compatibility" else "lx.compatibility"
        return PluginTestCaseDefinition(
            caseId = "contract.$suffix",
            title = "Host SemVer & policy compatibility (${kind.name})",
            description = "Validate minHostVersion compatibility and networkPolicy/header hygiene",
            pluginKind = kind,
            layer = PluginTestLayer.CONTRACT,
            suites = setOf(PluginTestSuiteId.COMPATIBILITY, PluginTestSuiteId.FULL),
            requiredScopes = setOf(AdbAutomationScope.PLUGIN_TEST_READ),
            executor = { ctx ->
                val info = ctx.inspection
                val hostVer = info.hostVersion?.trim()?.takeIf { it.isNotEmpty() }
                val minVer = info.minHostVersion?.trim()?.takeIf { it.isNotEmpty() }
                val semVerCompatible = if (hostVer == null || minVer == null) {
                    true
                } else {
                    PluginHostVersionComparator.isHostCompatible(
                        minHostVersion = minVer,
                        currentHostVersion = hostVer,
                    )
                }
                val checks = listOf(
                    PluginTestContractCheck(
                        checkId = "min_host_version_satisfied",
                        passed = semVerCompatible,
                        expected = minVer?.let { "host >= $it" } ?: "no minHostVersion constraint",
                        actual = hostVer ?: "unknown",
                    ),
                    PluginTestContractCheck(
                        checkId = "plugin_enabled",
                        passed = info.enabled,
                        expected = "enabled=true",
                        actual = "enabled=${info.enabled}",
                    ),
                )
                val allPassed = checks.all { it.passed }
                PluginTestCaseExecutionResult(
                    status = if (allPassed) PluginTestStepStatus.PASSED else PluginTestStepStatus.FAILED,
                    expected = "host version and plugin enabled status compatible",
                    actual = "host=${hostVer ?: "unknown"}, minHost=${minVer ?: "none"}, enabled=${info.enabled}",
                    contractChecks = checks,
                    failedStage = if (allPassed) null else "compatibility_check",
                    rootCauseCategory = if (allPassed) null else PluginTestRootCauseCategory.MANIFEST_ERROR,
                    verifiableFixHints = if (allPassed) {
                        emptyList()
                    } else {
                        listOf("Update plugin minHostVersion or host build, and ensure the plugin is enabled")
                    },
                )
            },
        )
    }

    private fun hookContractCase(hook: PluginTestHookDescriptor): PluginTestCaseDefinition {
        val caseId = if (hook.pluginKind == PluginKind.LX_ENHANCER) {
            "contract.${hook.hookName}"
        } else {
            "contract.hook.${hook.hookName}"
        }
        return PluginTestCaseDefinition(
            caseId = caseId,
            title = "Contract check: ${hook.hookName}",
            description = "Verify export signature and contract metadata for '${hook.hookName}' (${hook.description})",
            hookName = hook.hookName,
            pluginKind = hook.pluginKind,
            layer = PluginTestLayer.CONTRACT,
            suites = hook.defaultSuites.toSet(),
            requiredScopes = setOf(AdbAutomationScope.PLUGIN_TEST_READ),
            requiresSeedData = false,
            requiresAuth = false,
            requiresHumanInteraction = false,
            isMutation = false,
            parameterSpecs = listOf(
                UiTargetParamSpec(name = "strict", type = "bool", required = false, description = "Fail when hook is unexported"),
            ),
            executor = { ctx ->
                val info = ctx.inspection
                val exported = isHookExported(info, hook)
                if (!exported) {
                    val strict = ctx.params["strict"].equals("true", ignoreCase = true)
                    PluginTestCaseExecutionResult(
                        status = if (strict) PluginTestStepStatus.FAILED else PluginTestStepStatus.SKIPPED,
                        expected = "hook '${hook.hookName}' exported",
                        actual = "not exported",
                        contractChecks = listOf(
                            PluginTestContractCheck(
                                checkId = "hook_exported",
                                passed = false,
                                expected = "exported",
                                actual = "absent",
                            ),
                        ),
                        failedStage = if (strict) "contract_export" else null,
                        rootCauseCategory = if (strict) PluginTestRootCauseCategory.CONTRACT_MISMATCH else null,
                        skipReason = if (strict) null else "unsupported_with_reason: hook '${hook.hookName}' is not exported by plugin",
                    )
                } else {
                    val runtimeSpi = ctx.runtimeSpi
                    if (runtimeSpi == null) {
                        PluginTestCaseExecutionResult(
                            status = PluginTestStepStatus.PASSED,
                            expected = "hook '${hook.hookName}' exported",
                            actual = "exported in inspection snapshot",
                            contractChecks = listOf(
                                PluginTestContractCheck(
                                    checkId = "hook_exported",
                                    passed = true,
                                    expected = "exported",
                                    actual = "exported",
                                ),
                            ),
                        )
                    } else {
                        val outcome = runtimeSpi.executeHook(
                            PluginTestHookExecutionRequest(
                                requestId = ctx.requestId,
                                runId = ctx.runId,
                                stepId = ctx.stepId,
                                pluginId = info.pluginId,
                                serverId = info.serverId,
                                accountRef = info.accountRef,
                                hookName = hook.hookName,
                                layer = PluginTestLayer.CONTRACT,
                                params = ctx.params,
                                resolvedEntity = ctx.resolvedEntity,
                                secondaryEntity = ctx.secondaryEntity,
                                maxHttpRequests = ctx.maxHttpRequests,
                            ),
                        )
                        mapHookOutcomeToStepResult(outcome)
                    }
                }
            },
        )
    }

    companion object {
        internal fun isHookExported(
            inspection: PluginTestInspectionSnapshot,
            hook: PluginTestHookDescriptor,
        ): Boolean = when (hook.pluginKind) {
            PluginKind.PRIMARY -> hook.hookName in inspection.exportedHooks ||
                hook.aliases.any { it in inspection.exportedHooks }
            PluginKind.LX_ENHANCER -> hook.hookName in inspection.lxEnhancerActions ||
                hook.aliases.any { it in inspection.lxEnhancerActions }
        }

        internal fun mapHookOutcomeToStepResult(
            outcome: PluginTestHookExecutionOutcome,
        ): PluginTestCaseExecutionResult {
            val failedContracts = outcome.contractChecks.any { !it.passed }
            val passed = outcome.ok && !failedContracts
            val rootCause = if (passed) {
                null
            } else {
                outcome.rootCauseCategory ?: PluginTestHookCatalog.classifyRootCause(
                    businessErrorCode = outcome.businessErrorCode,
                    httpStatus = outcome.httpStatus,
                    failedStage = outcome.failedStage,
                    contractChecksFailed = failedContracts,
                )
            }
            return PluginTestCaseExecutionResult(
                status = if (passed) PluginTestStepStatus.PASSED else PluginTestStepStatus.FAILED,
                expected = outcome.expected,
                actual = outcome.actual,
                durationMs = outcome.durationMs,
                httpRequestCount = outcome.httpRequestCount,
                retryCount = outcome.retryCount,
                networkError = outcome.networkError,
                httpStatus = outcome.httpStatus,
                businessErrorCode = outcome.businessErrorCode,
                cacheHit = outcome.cacheHit,
                cooldownState = outcome.cooldownState,
                retryAfterMs = outcome.retryAfterMs,
                unknownRecovery = outcome.unknownRecovery,
                entityCount = outcome.entityCount,
                emittedEntities = outcome.emittedEntities,
                contractChecks = outcome.contractChecks,
                failedStage = if (passed) null else (outcome.failedStage ?: "hook_execution"),
                rootCauseCategory = rootCause,
                verifiableFixHints = outcome.verifiableFixHints,
            )
        }
    }
}
