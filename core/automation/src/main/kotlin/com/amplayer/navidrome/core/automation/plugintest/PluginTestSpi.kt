package com.amplayer.navidrome.core.automation.plugintest

import com.amplayer.navidrome.core.source.PluginDiagnosticLogEntry
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.PluginPackageFormat
import com.amplayer.navidrome.core.source.PluginRawLyrics
import com.amplayer.navidrome.core.source.PluginScrobblePolicy
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestContractCheck
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestEntityKind
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestLayer
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestRootCauseCategory
import kotlinx.serialization.Serializable

/**
 * Secret-free summary of an installed plugin returned by [PluginTestRuntimeSpi.listInstalledPlugins].
 */
@Serializable
data class PluginTestPluginSummary(
    val pluginId: String,
    val serverId: String,
    val name: String,
    val version: String? = null,
    val kind: PluginKind = PluginKind.PRIMARY,
    val enabled: Boolean = true,
    val contentSha256: String? = null,
    val packageFormat: PluginPackageFormat = PluginPackageFormat.SINGLE_JS,
    val authLoggedIn: Boolean = false,
    val accountRef: String? = null,
    val attachedEnhancerId: String? = null,
    val rateLimitCooldownMs: Long = 0L,
    val packageId: String = pluginId.substringBefore('@'),
    val instanceId: String? = pluginId.substringAfter('@', "").takeIf { it.isNotEmpty() },
    val supportsMultiInstance: Boolean = false,
)

/**
 * Secret-free manifest, actual exported hook list, auth/rate-limit/cache state snapshot returned by
 * [PluginTestRuntimeSpi.inspectPlugin]. Never includes cookies, tokens, or plaintext `userVariables`.
 */
@Serializable
data class PluginTestInspectionSnapshot(
    val pluginId: String,
    val serverId: String,
    val name: String,
    val version: String? = null,
    val kind: PluginKind = PluginKind.PRIMARY,
    val enabled: Boolean = true,
    val contentSha256: String? = null,
    val hostVersion: String? = null,
    val minHostVersion: String? = null,
    val packageFormat: PluginPackageFormat = PluginPackageFormat.SINGLE_JS,
    val declaredDomains: List<String> = emptyList(),
    val networkPolicyAllowedHosts: List<String> = emptyList(),
    val allowPrivateNetwork: Boolean = false,
    val exportedHooks: Set<String> = emptySet(),
    val lxEnhancerActions: Set<String> = emptySet(),
    val supportedSearchTypes: Set<String> = emptySet(),
    val authLoggedIn: Boolean = false,
    val accountRef: String? = null,
    val authRevision: Long = 0L,
    val hasWebAuth: Boolean = false,
    val hasQrAuth: Boolean = false,
    val userVariablePresence: Map<String, Boolean> = emptyMap(),
    val rateLimitCooldownMs: Long = 0L,
    val rateLimitUnknownRecovery: Boolean = false,
    val cacheEntryCount: Int = 0,
    val manifestErrors: List<String> = emptyList(),
    val warnings: List<String> = emptyList(),
    val packageId: String = pluginId.substringBefore('@'),
    val instanceId: String? = pluginId.substringAfter('@', "").takeIf { it.isNotEmpty() },
    val supportsMultiInstance: Boolean = false,
    val supportsFullCatalogSync: Boolean = false,
    val supportsScrobble: Boolean = false,
    val scrobblePolicy: PluginScrobblePolicy = PluginScrobblePolicy.DEFAULT,
    val autoUpdatePreAuthorized: Boolean = false,
)

/**
 * Entity produced by a plugin hook execution; [sourcePayloadJson] is stored strictly inside
 * [PluginTestEntityRefCache] and never serialized back to automation callers.
 */
data class PluginTestProducedEntity(
    val kind: PluginTestEntityKind,
    val entityId: String,
    val title: String,
    val subtitle: String? = null,
    val sourcePayloadJson: String? = null,
) {
    override fun toString(): String =
        "PluginTestProducedEntity(kind=$kind, entityId=$entityId, hasPayload=${sourcePayloadJson != null})"
}

/**
 * Request envelope passed to [PluginTestRuntimeSpi.executeHook].
 */
data class PluginTestHookExecutionRequest(
    val requestId: String,
    val runId: String,
    val stepId: String,
    val pluginId: String,
    val serverId: String,
    val accountRef: String?,
    val hookName: String,
    val layer: PluginTestLayer,
    val params: Map<String, String> = emptyMap(),
    val resolvedEntity: PluginTestCachedEntity? = null,
    val secondaryEntity: PluginTestCachedEntity? = null,
    val resolvedEntitiesByRef: Map<String, PluginTestCachedEntity> = emptyMap(),
    val maxHttpRequests: Int = DEFAULT_STEP_HTTP_BUDGET,
    val bypassCache: Boolean = false,
) {
    companion object {
        const val DEFAULT_STEP_HTTP_BUDGET: Int = 8
    }
}

/**
 * Optional lyrics probe payload handed from runtime execution to [PluginPlaybackTestSpi] for
 * host-side lyrics parser verification.
 */
data class PluginTestLyricProbe(
    val hasStructuredLines: Boolean = false,
    val hasRawYrc: Boolean = false,
    val hasRawLrc: Boolean = false,
    val hasTranslation: Boolean = false,
    val rawLyricText: String? = null,
    val translationText: String? = null,
    val rawLyrics: PluginRawLyrics? = null,
)

/**
 * Sanitized outcome returned by [PluginTestRuntimeSpi.executeHook].
 */
data class PluginTestHookExecutionOutcome(
    val ok: Boolean,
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
    val lyricProbe: PluginTestLyricProbe? = null,
)

/**
 * Narrow SPI bound via `@BindsOptionalOf` in `:core:automation` and implemented by `:app` to
 * inspect installed plugins, execute contract/runtime hook probes, and query redacted logs.
 */
interface PluginTestRuntimeSpi {
    suspend fun listInstalledPlugins(): List<PluginTestPluginSummary>

    suspend fun inspectPlugin(pluginId: String): PluginTestInspectionSnapshot?

    suspend fun executeHook(request: PluginTestHookExecutionRequest): PluginTestHookExecutionOutcome

    suspend fun queryRedactedLogs(
        pluginId: String? = null,
        startEpochMs: Long? = null,
        endEpochMs: Long? = null,
        limit: Int = DEFAULT_LOG_LIMIT,
    ): List<PluginDiagnosticLogEntry>

    suspend fun queryRedactedLogsSnapshot(
        pluginId: String? = null,
        startEpochMs: Long? = null,
        endEpochMs: Long? = null,
    ): List<PluginDiagnosticLogEntry> = queryRedactedLogs(
        pluginId = pluginId,
        startEpochMs = startEpochMs,
        endEpochMs = endEpochMs,
        limit = MAX_LOG_LIMIT,
    )

    companion object {
        const val DEFAULT_LOG_LIMIT: Int = 200
        const val MAX_LOG_LIMIT: Int = 1_000
    }
}

/**
 * Opaque host playback snapshot captured before playback testing and restored afterward.
 */
data class PluginPlaybackContextSnapshot(
    val snapshotId: String,
    val wasPlaying: Boolean,
    val queueSize: Int,
    val currentSongId: String? = null,
    val positionMs: Long = 0L,
)

/**
 * Request envelope passed to [PluginPlaybackTestSpi.testTrackPlayback].
 */
data class PluginPlaybackTestRequest(
    val requestId: String,
    val runId: String,
    val stepId: String,
    val pluginId: String,
    val serverId: String,
    val resolvedTrack: PluginTestCachedEntity,
    val seekTargetMs: Long? = null,
    val verifyPauseResume: Boolean = true,
    val verifyLyricsSync: Boolean = false,
    val muteDuringTest: Boolean = false,
    val timeoutMs: Long = DEFAULT_PLAYBACK_TIMEOUT_MS,
) {
    companion object {
        const val DEFAULT_PLAYBACK_TIMEOUT_MS: Long = 15_000L
    }
}

/**
 * Real playback verification outcome (strictly decoupled from stream URL resolution).
 * Never carries DRM keys, license payloads, or protected media bytes.
 */
data class PluginPlaybackTestOutcome(
    val ok: Boolean,
    val streamFormat: String? = null,
    val resolvedQuality: String? = null,
    val bufferingObserved: Boolean = false,
    val playingObserved: Boolean = false,
    val pauseResumeVerified: Boolean = false,
    val seekVerified: Boolean = false,
    val positionProgressedMs: Long = 0L,
    val lyricsLineCount: Int? = null,
    val lyricsSyncVerified: Boolean = false,
    val durationMs: Long = 0L,
    val httpRequestCount: Int = 0,
    val retryCount: Int = 0,
    val httpStatus: Int? = null,
    val businessErrorCode: String? = null,
    val playbackErrorCode: String? = null,
    val failedStage: String? = null,
    val rootCauseCategory: PluginTestRootCauseCategory? = null,
    val actual: String? = null,
    val contractChecks: List<PluginTestContractCheck> = emptyList(),
    val verifiableFixHints: List<String> = emptyList(),
)

/**
 * Request envelope for verifying host-side lyrics parser output against a plugin lyric probe.
 */
data class PluginLyricsParseTestRequest(
    val pluginId: String,
    val trackId: String,
    val lyricProbe: PluginTestLyricProbe,
)

/**
 * Host-side lyrics parser verification outcome.
 */
data class PluginLyricsParseTestOutcome(
    val ok: Boolean,
    val parsedLineCount: Int = 0,
    val wordTimedLineCount: Int = 0,
    val hasTranslation: Boolean = false,
    val parserFormat: String? = null,
    val errorMessage: String? = null,
    val contractChecks: List<PluginTestContractCheck> = emptyList(),
)

/**
 * Narrow SPI bound via `@BindsOptionalOf` in `:core:automation` and implemented by `:app` to
 * drive real playback verification with context restore and host lyrics parser inspection.
 */
interface PluginPlaybackTestSpi {
    suspend fun capturePlaybackContext(): PluginPlaybackContextSnapshot?

    suspend fun restorePlaybackContext(snapshot: PluginPlaybackContextSnapshot): Boolean

    suspend fun testTrackPlayback(request: PluginPlaybackTestRequest): PluginPlaybackTestOutcome

    suspend fun inspectLyricsParse(request: PluginLyricsParseTestRequest): PluginLyricsParseTestOutcome
}

/**
 * Request envelope for optional UI and diagnostics integration checks (`trace`/`shots`/`video`).
 */
data class PluginIntegrationCheckRequest(
    val requestId: String,
    val runId: String,
    val stepId: String,
    val pluginId: String,
    val serverId: String,
    val checkKind: String,
    val captureMode: String = "trace",
    val params: Map<String, String> = emptyMap(),
)

/**
 * Outcome returned by [PluginIntegrationTestSpi.runIntegrationCheck].
 */
data class PluginIntegrationCheckOutcome(
    val ok: Boolean,
    val uiConsistent: Boolean = true,
    val diagnosticsArtifactUri: String? = null,
    val durationMs: Long = 0L,
    val observations: List<String> = emptyList(),
    val contractChecks: List<PluginTestContractCheck> = emptyList(),
    val failedStage: String? = null,
    val rootCauseCategory: PluginTestRootCauseCategory? = null,
    val errorCode: String? = null,
    val message: String? = null,
    val verifiableFixHints: List<String> = emptyList(),
)

/**
 * Narrow optional SPI bound via `@BindsOptionalOf` in `:core:automation` for integration-layer
 * UI and diagnostics bundle linkage.
 */
interface PluginIntegrationTestSpi {
    suspend fun runIntegrationCheck(request: PluginIntegrationCheckRequest): PluginIntegrationCheckOutcome
}
