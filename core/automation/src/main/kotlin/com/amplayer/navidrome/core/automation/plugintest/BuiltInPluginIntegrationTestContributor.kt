package com.amplayer.navidrome.core.automation.plugintest

import com.amplayer.navidrome.core.automation.navigation.UiTargetParamSpec
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestHookCatalog
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestLayer
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestRootCauseCategory
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestStepStatus
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestSuiteId
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Built-in `@IntoSet` contributor providing [PluginTestLayer.INTEGRATION] cases correlating plugin
 * behavior with host UI consistency and optional diagnostics capture artifacts (`trace`/`shots`/`video`).
 */
@Singleton
class BuiltInPluginIntegrationTestContributor @Inject constructor() : PluginTestCaseContributor {

    override val contributorId: String = "builtin.plugin.integration"

    override fun cases(): List<PluginTestCaseDefinition> = listOf(
        integrationCase(
            caseId = CASE_INTEGRATION_UI_BROWSE,
            title = "UI browse & plugin data consistency",
            description = "Navigate to plugin browse surface and correlate rendered state with diagnostics trace",
            checkKind = "ui_browse_consistency",
            suites = setOf(PluginTestSuiteId.LIBRARY, PluginTestSuiteId.REGRESSION, PluginTestSuiteId.FULL),
            requiredScopes = setOf(
                AdbAutomationScope.PLUGIN_TEST_READ,
                AdbAutomationScope.UI_READ_NAV,
                AdbAutomationScope.DIAGNOSTICS,
            ),
        ),
        integrationCase(
            caseId = CASE_INTEGRATION_SEARCH_CONSISTENCY,
            title = "UI search & catalog data consistency",
            description = "Verify plugin search results match rendered UI state without data inconsistency",
            checkKind = "ui_search_consistency",
            suites = setOf(PluginTestSuiteId.SEARCH, PluginTestSuiteId.REGRESSION, PluginTestSuiteId.FULL),
            requiredScopes = setOf(
                AdbAutomationScope.PLUGIN_TEST_READ,
                AdbAutomationScope.UI_READ_NAV,
                AdbAutomationScope.DIAGNOSTICS,
            ),
        ),
        integrationCase(
            caseId = CASE_INTEGRATION_PLAYBACK_SYNC,
            title = "Playback, lyrics sync & UI diagnostics integration",
            description = "Correlate real playback state, lyrics synchronization, and diagnostics artifact capture",
            checkKind = "ui_playback_sync",
            suites = setOf(PluginTestSuiteId.PLAYBACK, PluginTestSuiteId.LYRICS, PluginTestSuiteId.FULL),
            requiredScopes = setOf(
                AdbAutomationScope.PLUGIN_TEST_READ,
                AdbAutomationScope.PLUGIN_TEST_PLAYBACK,
                AdbAutomationScope.UI_READ_NAV,
                AdbAutomationScope.DIAGNOSTICS,
            ),
        ),
        integrationCase(
            caseId = CASE_INTEGRATION_MULTI_INSTANCE_ISOLATION,
            title = "Multi-instance storage, cookie & endpoint isolation",
            description = "Verify env.storage, cookies, and endpoint routes remain isolated across distinct instances of the same package",
            checkKind = "multi_instance_isolation",
            suites = setOf(PluginTestSuiteId.COMPATIBILITY, PluginTestSuiteId.REGRESSION, PluginTestSuiteId.FULL),
            requiredScopes = setOf(AdbAutomationScope.PLUGIN_TEST_READ),
        ),
        integrationCase(
            caseId = CASE_INTEGRATION_TOFU_PIN_ENFORCEMENT,
            title = "Host TOFU pin enforcement for endpoint_list",
            description = "Verify host-managed TLS certificate pin mismatches fail closed across plugin HTTP and media clients",
            checkKind = "network_tofu_pin_enforcement",
            suites = setOf(PluginTestSuiteId.COMPATIBILITY, PluginTestSuiteId.REGRESSION, PluginTestSuiteId.FULL),
            requiredScopes = setOf(AdbAutomationScope.PLUGIN_TEST_READ),
        ),
        integrationCase(
            caseId = CASE_INTEGRATION_COVER_ART_RESOLUTION,
            title = "Dynamic cover art resolution & failover",
            description = "Verify opaque coverArtId resolution via getCoverArt produces valid HTTP(S) artwork candidates",
            checkKind = "media_cover_art_resolution",
            suites = setOf(PluginTestSuiteId.PLAYBACK, PluginTestSuiteId.REGRESSION, PluginTestSuiteId.FULL),
            requiredScopes = setOf(AdbAutomationScope.PLUGIN_TEST_READ),
        ),
        integrationCase(
            caseId = CASE_INTEGRATION_CATALOG_SYNC_SANITIZED,
            title = "Sanitized catalog mirror sync hygiene",
            description = "Verify syncCatalogPage output strips ephemeral URLs and credentials including apiKey before persistence",
            checkKind = "catalog_sync_page_sanitized",
            suites = setOf(PluginTestSuiteId.LIBRARY, PluginTestSuiteId.REGRESSION, PluginTestSuiteId.FULL),
            requiredScopes = setOf(AdbAutomationScope.PLUGIN_TEST_READ),
        ),
        integrationCase(
            caseId = CASE_INTEGRATION_PLAYLIST_PRIVACY_LOCK,
            title = "Playlist track replacement privacy lock",
            description = "Verify replacePlaylistTracks with enforcePrivateLock=true enforces private playlist guardrails",
            checkKind = "playlist_privacy_lock",
            suites = setOf(PluginTestSuiteId.LIBRARY, PluginTestSuiteId.REGRESSION, PluginTestSuiteId.FULL),
            requiredScopes = setOf(AdbAutomationScope.PLUGIN_TEST_READ, AdbAutomationScope.PLAYLIST_WRITE),
        ),
    )

    private fun integrationCase(
        caseId: String,
        title: String,
        description: String,
        checkKind: String,
        suites: Set<PluginTestSuiteId>,
        requiredScopes: Set<AdbAutomationScope>,
    ): PluginTestCaseDefinition = PluginTestCaseDefinition(
        caseId = caseId,
        title = title,
        description = description,
        pluginKind = PluginKind.PRIMARY,
        layer = PluginTestLayer.INTEGRATION,
        suites = suites,
        requiredScopes = requiredScopes,
        parameterSpecs = listOf(
            UiTargetParamSpec(
                name = "capture",
                type = "string",
                required = false,
                allowedValues = listOf("trace", "shots", "video"),
                description = "Optional diagnostics capture mode",
            ),
        ),
        executor = { ctx -> executeIntegrationCheck(ctx, checkKind) },
    )

    private suspend fun executeIntegrationCheck(
        ctx: PluginTestCaseExecutionContext,
        checkKind: String,
    ): PluginTestCaseExecutionResult {
        val integrationSpi = ctx.integrationSpi ?: return PluginTestCaseExecutionResult(
            status = PluginTestStepStatus.BLOCKED,
            failedStage = "integration_spi_missing",
            actual = "PluginIntegrationTestSpi is not bound in host",
            rootCauseCategory = PluginTestRootCauseCategory.UNVERIFIED_ROOT_CAUSE,
        )
        val captureMode = ctx.params["capture"]?.trim()?.takeIf { it.isNotEmpty() } ?: "trace"
        val outcome = integrationSpi.runIntegrationCheck(
            PluginIntegrationCheckRequest(
                requestId = ctx.requestId,
                runId = ctx.runId,
                stepId = ctx.stepId,
                pluginId = ctx.inspection.pluginId,
                serverId = ctx.inspection.serverId,
                checkKind = checkKind,
                captureMode = captureMode,
                params = ctx.params,
            ),
        )
        val passed = outcome.ok && outcome.uiConsistent && outcome.contractChecks.all { it.passed }
        val rootCause = if (passed) {
            null
        } else {
            outcome.rootCauseCategory ?: PluginTestHookCatalog.classifyRootCause(
                businessErrorCode = outcome.errorCode,
                failedStage = outcome.failedStage ?: checkKind,
                uiInconsistencyDetected = !outcome.uiConsistent,
            )
        }
        return PluginTestCaseExecutionResult(
            status = if (passed) PluginTestStepStatus.PASSED else PluginTestStepStatus.FAILED,
            expected = "uiConsistent=true",
            actual = outcome.message ?: outcome.observations.joinToString("; ").ifBlank { "uiConsistent=${outcome.uiConsistent}" },
            durationMs = outcome.durationMs,
            businessErrorCode = outcome.errorCode,
            contractChecks = outcome.contractChecks,
            failedStage = if (passed) null else (outcome.failedStage ?: checkKind),
            rootCauseCategory = rootCause,
            verifiableFixHints = outcome.verifiableFixHints,
            diagnosticsArtifactUri = outcome.diagnosticsArtifactUri,
        )
    }

    companion object {
        const val CASE_INTEGRATION_UI_BROWSE: String = "integration.ui.plugin_browse"
        const val CASE_INTEGRATION_SEARCH_CONSISTENCY: String = "integration.ui.search_consistency"
        const val CASE_INTEGRATION_PLAYBACK_SYNC: String = "integration.ui.playback_sync"
        const val CASE_INTEGRATION_MULTI_INSTANCE_ISOLATION: String = "integration.multi_instance.isolation"
        const val CASE_INTEGRATION_TOFU_PIN_ENFORCEMENT: String = "integration.network.tofu_pin_enforcement"
        const val CASE_INTEGRATION_COVER_ART_RESOLUTION: String = "integration.media.cover_art_resolution"
        const val CASE_INTEGRATION_CATALOG_SYNC_SANITIZED: String = "integration.catalog.sync_page_sanitized"
        const val CASE_INTEGRATION_PLAYLIST_PRIVACY_LOCK: String = "integration.playlist.privacy_lock"
    }
}
