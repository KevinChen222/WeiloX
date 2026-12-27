package com.amplayer.navidrome.core.automation.plugintest

import com.amplayer.navidrome.core.automation.navigation.UiTargetParamSpec
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.PlaylistScopeOperation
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
import kotlinx.serialization.Serializable

/**
 * Execution context handed to each registered [PluginTestCaseDefinition].
 */
data class PluginTestCaseExecutionContext(
    val requestId: String,
    val runId: String,
    val stepId: String,
    val inspection: PluginTestInspectionSnapshot,
    val params: Map<String, String>,
    val resolvedEntity: PluginTestCachedEntity?,
    val secondaryEntity: PluginTestCachedEntity?,
    val resolvedEntitiesByRef: Map<String, PluginTestCachedEntity> = emptyMap(),
    val maxHttpRequests: Int,
    val runtimeSpi: PluginTestRuntimeSpi?,
    val playbackSpi: PluginPlaybackTestSpi?,
    val integrationSpi: PluginIntegrationTestSpi?,
    val entityRefCache: PluginTestEntityRefCache,
)

/**
 * Structured execution result returned by a [PluginTestCaseDefinition].
 */
data class PluginTestCaseExecutionResult(
    val status: PluginTestStepStatus,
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
    val retryAfterMs: Long? = null,
    val unknownRecovery: Boolean = false,
    val entityCount: Int? = null,
    val emittedEntities: List<PluginTestProducedEntity> = emptyList(),
    val contractChecks: List<PluginTestContractCheck> = emptyList(),
    val failedStage: String? = null,
    val rootCauseCategory: PluginTestRootCauseCategory? = null,
    val verifiableFixHints: List<String> = emptyList(),
    val diagnosticsArtifactUri: String? = null,
    val skipReason: String? = null,
)

/**
 * Self-describing test case registered via `@IntoSet` [PluginTestCaseContributor].
 */
data class PluginTestCaseDefinition(
    val caseId: String,
    val title: String,
    val description: String,
    val hookName: String? = null,
    val pluginKind: PluginKind = PluginKind.PRIMARY,
    val layer: PluginTestLayer,
    val suites: Set<PluginTestSuiteId>,
    val requiredScopes: Set<AdbAutomationScope> = setOf(AdbAutomationScope.PLUGIN_TEST_READ),
    val requiresSeedData: Boolean = false,
    val requiresAuth: Boolean = false,
    val requiresHumanInteraction: Boolean = false,
    val isMutation: Boolean = false,
    val requiresAccountPlaylistGrant: PlaylistScopeOperation? = null,
    val parameterSpecs: List<UiTargetParamSpec> = emptyList(),
    val executor: suspend (PluginTestCaseExecutionContext) -> PluginTestCaseExecutionResult,
) {
    init {
        require(caseId.isNotBlank()) { "caseId must not be blank" }
        require(title.isNotBlank()) { "title must not be blank" }
    }

    fun toSummaryDto(): PluginTestCaseSummaryDto = PluginTestCaseSummaryDto(
        caseId = caseId,
        title = title,
        description = description,
        hookName = hookName,
        pluginKind = pluginKind,
        layer = layer,
        suites = suites.map { it.wireName }.sorted(),
        requiredScopes = requiredScopes.map { it.wireName }.sorted(),
        requiresSeedData = requiresSeedData,
        requiresAuth = requiresAuth,
        requiresHumanInteraction = requiresHumanInteraction,
        isMutation = isMutation,
        parameters = parameterSpecs,
    )
}

/**
 * Multibound SPI (`@IntoSet`) enabling any module or feature to contribute plugin test cases
 * without editing [PluginTestRunner] or [PluginTestCaseRegistry].
 */
interface PluginTestCaseContributor {
    val contributorId: String
    fun cases(): List<PluginTestCaseDefinition>
}

@Serializable
data class PluginTestCaseSummaryDto(
    val caseId: String,
    val title: String,
    val description: String,
    val hookName: String? = null,
    val pluginKind: PluginKind = PluginKind.PRIMARY,
    val layer: PluginTestLayer,
    val suites: List<String> = emptyList(),
    val requiredScopes: List<String> = emptyList(),
    val requiresSeedData: Boolean = false,
    val requiresAuth: Boolean = false,
    val requiresHumanInteraction: Boolean = false,
    val isMutation: Boolean = false,
    val parameters: List<UiTargetParamSpec> = emptyList(),
)

@Serializable
data class PluginTestSuiteSummaryDto(
    val suiteId: String,
    val description: String,
    val caseCount: Int,
    val caseIds: List<String>,
)

@Serializable
data class PluginTestCatalogSnapshotDto(
    val totalCases: Int,
    val totalHooks: Int,
    val primaryHookCount: Int,
    val lxEnhancerActionCount: Int,
    val suites: List<PluginTestSuiteSummaryDto>,
    val hooks: List<PluginTestHookDescriptor>,
    val cases: List<PluginTestCaseSummaryDto>,
)

/**
 * Central distributed registry collecting all `@IntoSet` [PluginTestCaseContributor] instances.
 */
@Singleton
class PluginTestCaseRegistry @Inject constructor(
    contributors: Set<@JvmSuppressWildcards PluginTestCaseContributor>,
) {
    private val casesById: Map<String, PluginTestCaseDefinition> = buildMap {
        contributors.sortedBy { it.contributorId }.forEach { contributor ->
            contributor.cases().forEach { definition ->
                val cleanId = definition.caseId.trim()
                if (cleanId.isNotEmpty()) {
                    put(cleanId, definition.copy(caseId = cleanId))
                }
            }
        }
    }

    private val orderedCases: List<PluginTestCaseDefinition> = casesById.values.sortedBy { it.caseId }

    fun findCase(caseId: String): PluginTestCaseDefinition? = casesById[caseId.trim()]

    fun listCases(
        suiteId: PluginTestSuiteId? = null,
        layer: PluginTestLayer? = null,
        pluginKind: PluginKind? = null,
        hookName: String? = null,
    ): List<PluginTestCaseDefinition> {
        val cleanHook = hookName?.trim()?.takeIf { it.isNotEmpty() }
        return orderedCases.filter { def ->
            (suiteId == null || suiteId in def.suites) &&
                (layer == null || def.layer == layer) &&
                (pluginKind == null || def.pluginKind == pluginKind) &&
                (cleanHook == null || def.hookName == cleanHook)
        }
    }

    fun casesForSuite(
        suiteId: PluginTestSuiteId,
        pluginKind: PluginKind,
        layerFilter: PluginTestLayer? = null,
    ): List<PluginTestCaseDefinition> {
        val matching = listCases(suiteId = suiteId, layer = layerFilter, pluginKind = pluginKind)
        // Execute CONTRACT checks first, then RUNTIME, then INTEGRATION for clean failure isolation.
        return matching.sortedWith(compareBy<PluginTestCaseDefinition> { it.layer.ordinal }.thenBy { it.caseId })
    }

    fun toCatalogSnapshot(
        suiteId: PluginTestSuiteId? = null,
        layer: PluginTestLayer? = null,
        pluginKind: PluginKind? = null,
    ): PluginTestCatalogSnapshotDto {
        val filtered = listCases(suiteId = suiteId, layer = layer, pluginKind = pluginKind)
        val suiteDtos = PluginTestSuiteId.entries.map { suite ->
            val suiteCases = orderedCases.filter { suite in it.suites }
            PluginTestSuiteSummaryDto(
                suiteId = suite.wireName,
                description = suite.description,
                caseCount = suiteCases.size,
                caseIds = suiteCases.map { it.caseId },
            )
        }
        return PluginTestCatalogSnapshotDto(
            totalCases = filtered.size,
            totalHooks = PluginTestHookCatalog.ALL_HOOKS.size,
            primaryHookCount = PluginTestHookCatalog.PRIMARY_HOOKS.size,
            lxEnhancerActionCount = PluginTestHookCatalog.LX_ENHANCER_ACTIONS.size,
            suites = suiteDtos,
            hooks = PluginTestHookCatalog.ALL_HOOKS,
            cases = filtered.map { it.toSummaryDto() },
        )
    }

    companion object {
        fun createForTesting(
            contributors: Set<PluginTestCaseContributor> = emptySet(),
        ): PluginTestCaseRegistry = PluginTestCaseRegistry(contributors)
    }
}
