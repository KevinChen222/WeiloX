package com.amplayer.navidrome.core.pluginruntime.verifier

import com.amplayer.navidrome.core.pluginruntime.adapter.PluginInspectionAudit
import com.amplayer.navidrome.core.source.HostAllowlistMatcher
import com.amplayer.navidrome.core.source.PluginHostVersionComparator
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.PluginPreviewInfo
import com.amplayer.navidrome.core.source.PluginRequestPolicy
import com.amplayer.navidrome.core.source.PluginScrobblePolicy
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestCapabilityEntry
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestContractCheck
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestHookCatalog
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestLayer
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestRootCauseCategory
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestRunReport
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestRunStatus
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestStepReport
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestStepStatus
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestSuiteId

internal data class ActualPluginExports(
    val exportedHooks: Set<String>,
    val lxEnhancerActions: Set<String>,
    val hasLxRequestHandler: Boolean,
)

/**
 * Pure report builder translating offline QuickJS inspection audits and actual exported hooks
 * into the shared `:core:source` [PluginTestRunReport] schema.
 */
internal object PluginContractReportBuilder {

    fun buildContractReport(
        audit: PluginInspectionAudit,
        exports: ActualPluginExports,
        hostVersion: String,
        attemptedUrls: List<String>,
        startedAtMs: Long,
    ): PluginTestRunReport {
        val preview = audit.preview
        val requestId = "offline_contract_$startedAtMs"
        val runId = "ptf_offline_${preview.pluginId}"
        val steps = ArrayList<PluginTestStepReport>()

        steps += buildManifestAndPolicyStep(requestId, runId, preview, audit.extensionSpecErrors, hostVersion, attemptedUrls)
        steps += buildHostVersionStep(requestId, runId, preview, hostVersion)

        val capabilities = PluginTestHookCatalog.classifyCapabilities(
            pluginKind = preview.kind,
            exportedHooks = exports.exportedHooks,
            lxEnhancerActions = exports.lxEnhancerActions,
            grantedScopeWireNames = setOf(PluginTestHookCatalog.SCOPE_PLUGIN_TEST_READ),
            authLoggedIn = false,
            hasSeedData = false,
        )
        steps += buildCapabilitiesSummaryStep(requestId, runId, preview, capabilities, exports, hostVersion)
        for ((index, entry) in capabilities.withIndex()) {
            steps += buildHookContractStep(requestId, runId, index + 4, preview, entry, hostVersion)
        }

        val finishedAtMs = System.currentTimeMillis()
        val failedCount = steps.count { it.status == PluginTestStepStatus.FAILED }
        val status = if (failedCount > 0) PluginTestRunStatus.FAILED else PluginTestRunStatus.SUCCEEDED
        return PluginTestRunReport(
            requestId = requestId,
            runId = runId,
            pluginId = preview.pluginId,
            pluginName = preview.name,
            pluginVersion = preview.version,
            contentSha256 = preview.sha256Digest,
            hostVersion = hostVersion,
            suiteId = PluginTestSuiteId.COMPATIBILITY.wireName,
            status = status,
            startedAtEpochMs = startedAtMs,
            finishedAtEpochMs = finishedAtMs,
            durationMs = (finishedAtMs - startedAtMs).coerceAtLeast(0L),
            totalSteps = steps.size,
            passedSteps = steps.count { it.status == PluginTestStepStatus.PASSED },
            failedSteps = failedCount,
            skippedSteps = steps.count { it.status == PluginTestStepStatus.SKIPPED },
            blockedSteps = steps.count { it.status == PluginTestStepStatus.BLOCKED },
            cancelledSteps = steps.count { it.status == PluginTestStepStatus.CANCELLED },
            layerSummaries = PluginTestRunReport.summarizeLayers(steps),
            rootCauseCounts = PluginTestRunReport.summarizeRootCauses(steps),
            steps = steps,
        ).sanitized()
    }

    fun buildFailureReport(
        pluginId: String,
        hostVersion: String,
        startedAtMs: Long,
        failedStage: String,
        errorMessage: String,
        rootCause: PluginTestRootCauseCategory,
    ): PluginTestRunReport {
        val finishedAtMs = System.currentTimeMillis()
        val requestId = "offline_contract_$startedAtMs"
        val runId = "ptf_offline_$pluginId"
        val step = PluginTestStepReport(
            requestId = requestId,
            runId = runId,
            stepId = "step_1",
            caseId = "contract.manifest.validate",
            layer = PluginTestLayer.CONTRACT,
            status = PluginTestStepStatus.FAILED,
            pluginId = pluginId,
            hostVersion = hostVersion,
            expected = "plugin loads and passes offline contract inspection",
            actual = errorMessage,
            failedStage = failedStage,
            rootCauseCategory = rootCause,
        )
        val steps = listOf(step)
        return PluginTestRunReport(
            requestId = requestId,
            runId = runId,
            pluginId = pluginId,
            hostVersion = hostVersion,
            suiteId = PluginTestSuiteId.COMPATIBILITY.wireName,
            status = PluginTestRunStatus.FAILED,
            startedAtEpochMs = startedAtMs,
            finishedAtEpochMs = finishedAtMs,
            durationMs = (finishedAtMs - startedAtMs).coerceAtLeast(0L),
            totalSteps = 1,
            failedSteps = 1,
            layerSummaries = PluginTestRunReport.summarizeLayers(steps),
            rootCauseCounts = PluginTestRunReport.summarizeRootCauses(steps),
            steps = steps,
        ).sanitized()
    }

    private fun buildManifestAndPolicyStep(
        requestId: String,
        runId: String,
        preview: PluginPreviewInfo,
        extensionErrors: List<String>,
        hostVersion: String,
        attemptedUrls: List<String>,
    ): PluginTestStepReport {
        val policy = preview.requestPolicy
        val scrobblePolicy = preview.scrobblePolicy
        val scrobbleBoundsOk = scrobblePolicy.maxBatchSize in PluginScrobblePolicy.MIN_BATCH_SIZE..PluginScrobblePolicy.MAX_BATCH_SIZE &&
            scrobblePolicy.minListenSeconds in PluginScrobblePolicy.MIN_LISTEN_SECONDS..PluginScrobblePolicy.MAX_LISTEN_SECONDS &&
            scrobblePolicy.minListenRatio in PluginScrobblePolicy.MIN_LISTEN_RATIO..PluginScrobblePolicy.MAX_LISTEN_RATIO &&
            scrobblePolicy.podcastProgressIntervalSec in
            PluginScrobblePolicy.MIN_PODCAST_PROGRESS_INTERVAL_SEC..PluginScrobblePolicy.MAX_PODCAST_PROGRESS_INTERVAL_SEC
        val batchSizeOk = policy.maxPlaylistBatchSize == null ||
            policy.maxPlaylistBatchSize in PluginRequestPolicy.MIN_PLAYLIST_BATCH_SIZE..PluginRequestPolicy.MAX_PLAYLIST_BATCH_SIZE
        val netHosts = preview.networkPolicy.allowedHosts
        val uncoveredDomains = if (netHosts.isEmpty()) {
            emptyList()
        } else {
            preview.declaredDomains.filterNot { HostAllowlistMatcher.matchesAnyPattern(it, netHosts, allowWildcardAll = true) }
        }
        val checks = listOf(
            PluginTestContractCheck("manifest_identity", preview.pluginId.isNotBlank() && preview.name.isNotBlank(), "non-blank id/name", "${preview.pluginId}/${preview.name}"),
            PluginTestContractCheck("extension_specs_valid", extensionErrors.isEmpty(), "0 extension spec errors", "${extensionErrors.size} errors"),
            PluginTestContractCheck("request_policy_bounds", policy.maxConcurrentRequests in 1..8 && batchSizeOk, "valid requestPolicy bounds", "maxConcurrent=${policy.maxConcurrentRequests}, maxPlaylistBatchSize=${policy.maxPlaylistBatchSize ?: "default(25)"}"),
            PluginTestContractCheck("scrobble_policy_bounds", scrobbleBoundsOk, "valid scrobblePolicy bounds", "timing=${scrobblePolicy.submissionTiming.wireKey}, maxBatchSize=${scrobblePolicy.effectiveMaxBatchSize}, podcastProgress=${scrobblePolicy.supportsPodcastProgress}"),
            PluginTestContractCheck("cache_policies_resolved", true, "resolved url/byte cache policies", "url=${preview.defaultUrlCachePolicy.name}, audioByte=${preview.defaultAudioByteCachePolicy.name}"),
            PluginTestContractCheck("network_policy_scope", true, "declared networkPolicy inspected", "allowedHosts=${netHosts.size}, deriveFromEndpoints=${preview.networkPolicy.deriveHostsFromEndpointVariables}, multiInstance=${preview.supportsMultiInstance}, uncovered=${uncoveredDomains.size}, offlineHttpBlocked=${attemptedUrls.size}"),
        )
        val passed = checks.all { it.passed }
        return PluginTestStepReport(
            requestId = requestId,
            runId = runId,
            stepId = "step_1",
            caseId = "contract.manifest.validate",
            layer = PluginTestLayer.CONTRACT,
            status = if (passed) PluginTestStepStatus.PASSED else PluginTestStepStatus.FAILED,
            pluginId = preview.pluginId,
            pluginVersion = preview.version,
            contentSha256 = preview.sha256Digest,
            hostVersion = hostVersion,
            expected = "valid manifest, extension specs, and policies",
            actual = if (passed) "manifest ok (warnings=${preview.warnings.size})" else extensionErrors.joinToString("; "),
            contractChecks = checks,
            failedStage = if (passed) null else "manifest_validation",
            rootCauseCategory = if (passed) null else PluginTestRootCauseCategory.MANIFEST_ERROR,
            verifiableFixHints = if (passed) emptyList() else extensionErrors,
        )
    }

    private fun buildHostVersionStep(
        requestId: String,
        runId: String,
        preview: PluginPreviewInfo,
        hostVersion: String,
    ): PluginTestStepReport {
        val compatible = PluginHostVersionComparator.isHostCompatible(preview.minHostVersion, hostVersion)
        return PluginTestStepReport(
            requestId = requestId,
            runId = runId,
            stepId = "step_2",
            caseId = "contract.compatibility.min_host_version",
            layer = PluginTestLayer.CONTRACT,
            status = if (compatible) PluginTestStepStatus.PASSED else PluginTestStepStatus.FAILED,
            pluginId = preview.pluginId,
            pluginVersion = preview.version,
            contentSha256 = preview.sha256Digest,
            hostVersion = hostVersion,
            expected = "hostVersion >= ${preview.minHostVersion ?: "any"}",
            actual = "hostVersion=$hostVersion, minHostVersion=${preview.minHostVersion ?: "none"}",
            contractChecks = listOf(
                PluginTestContractCheck("min_host_version_compatible", compatible, "compatible=true", "compatible=$compatible"),
            ),
            failedStage = if (compatible) null else "host_version_check",
            rootCauseCategory = if (compatible) null else PluginTestRootCauseCategory.MANIFEST_ERROR,
            verifiableFixHints = if (compatible) emptyList() else listOf("Require host >= ${preview.minHostVersion} or lower minHostVersion"),
        )
    }

    private fun buildCapabilitiesSummaryStep(
        requestId: String,
        runId: String,
        preview: PluginPreviewInfo,
        capabilities: List<PluginTestCapabilityEntry>,
        exports: ActualPluginExports,
        hostVersion: String,
    ): PluginTestStepReport {
        val exportedCount = capabilities.count { it.exported }
        val lxOk = preview.kind != PluginKind.LX_ENHANCER || exports.hasLxRequestHandler
        val passed = exportedCount > 0 && lxOk
        return PluginTestStepReport(
            requestId = requestId,
            runId = runId,
            stepId = "step_3",
            caseId = "contract.capabilities.classify",
            layer = PluginTestLayer.CONTRACT,
            status = if (passed) PluginTestStepStatus.PASSED else PluginTestStepStatus.FAILED,
            pluginId = preview.pluginId,
            pluginVersion = preview.version,
            contentSha256 = preview.sha256Digest,
            hostVersion = hostVersion,
            expected = ">= 1 exported hook/action",
            actual = "exported=$exportedCount/${capabilities.size}",
            entityCount = exportedCount,
            contractChecks = listOf(
                PluginTestContractCheck("exported_hooks_non_empty", exportedCount > 0, ">= 1 hook", "$exportedCount/${capabilities.size}"),
                PluginTestContractCheck("lx_request_handler_registered", lxOk, "lxHandlerOk=true", "lxHandlerOk=$lxOk"),
            ),
            failedStage = if (passed) null else "capability_classification",
            rootCauseCategory = if (passed) null else PluginTestRootCauseCategory.CONTRACT_MISMATCH,
        )
    }

    private fun buildHookContractStep(
        requestId: String,
        runId: String,
        stepNumber: Int,
        preview: PluginPreviewInfo,
        entry: PluginTestCapabilityEntry,
        hostVersion: String,
    ): PluginTestStepReport {
        val caseId = if (preview.kind == PluginKind.LX_ENHANCER) "contract.${entry.hookName}" else "contract.hook.${entry.hookName}"
        return if (!entry.exported) {
            PluginTestStepReport(
                requestId = requestId,
                runId = runId,
                stepId = "step_$stepNumber",
                caseId = caseId,
                hookName = entry.hookName,
                layer = PluginTestLayer.CONTRACT,
                status = PluginTestStepStatus.SKIPPED,
                pluginId = preview.pluginId,
                pluginVersion = preview.version,
                contentSha256 = preview.sha256Digest,
                hostVersion = hostVersion,
                skipReason = "${entry.availability.wireName}: ${entry.reason}",
            )
        } else {
            PluginTestStepReport(
                requestId = requestId,
                runId = runId,
                stepId = "step_$stepNumber",
                caseId = caseId,
                hookName = entry.hookName,
                layer = PluginTestLayer.CONTRACT,
                status = PluginTestStepStatus.PASSED,
                pluginId = preview.pluginId,
                pluginVersion = preview.version,
                contentSha256 = preview.sha256Digest,
                hostVersion = hostVersion,
                expected = "hook '${entry.hookName}' exported",
                actual = "exported=true (${entry.availability.wireName})",
                contractChecks = listOf(
                    PluginTestContractCheck("hook_exported", true, "exported=true", "exported=true"),
                ),
            )
        }
    }
}
