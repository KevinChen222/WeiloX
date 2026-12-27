package com.amplayer.navidrome.core.automation.plugintest

import com.amplayer.navidrome.core.automation.navigation.UiTargetParamSpec
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.PlaylistScopeOperation
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.ScrobbleEndReason
import com.amplayer.navidrome.core.source.ScrobbleEventType
import com.amplayer.navidrome.core.source.ScrobbleMediaType
import com.amplayer.navidrome.core.source.ScrobbleSourceType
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
 * Built-in `@IntoSet` contributor providing [PluginTestLayer.RUNTIME] cases for all 62 primary
 * hooks and both LX enhancer actions, plus decoupled real playback verification, host lyrics
 * parsing verification, cache-bypass regression, and chained opaque entity flow tests.
 */
@Singleton
class BuiltInPluginRuntimeTestContributor @Inject constructor() : PluginTestCaseContributor {

    override val contributorId: String = "builtin.plugin.runtime"

    override fun cases(): List<PluginTestCaseDefinition> = buildList {
        for (hook in PluginTestHookCatalog.ALL_HOOKS) {
            add(runtimeHookCase(hook))
        }
        add(realPlaybackE2eCase())
        add(lyricsParseVerificationCase())
        add(cacheIsolationRegressionCase())
    }

    private fun runtimeHookCase(hook: PluginTestHookDescriptor): PluginTestCaseDefinition {
        val caseId = if (hook.pluginKind == PluginKind.LX_ENHANCER) {
            "runtime.${hook.hookName}"
        } else {
            "runtime.hook.${hook.hookName}"
        }
        val scopes = LinkedHashSet<AdbAutomationScope>().apply {
            add(AdbAutomationScope.PLUGIN_TEST_READ)
            AdbAutomationScope.fromWireName(hook.requiredScopeWireName)?.let(::add)
        }
        val playlistOp = if (hook.requiredScopeWireName == PluginTestHookCatalog.SCOPE_PLAYLIST_WRITE) {
            PlaylistScopeOperation.WRITE
        } else {
            null
        }
        return PluginTestCaseDefinition(
            caseId = caseId,
            title = "Runtime hook: ${hook.hookName}",
            description = "Execute '${hook.hookName}' in sandbox runtime and verify business output (${hook.description})",
            hookName = hook.hookName,
            pluginKind = hook.pluginKind,
            layer = PluginTestLayer.RUNTIME,
            suites = hook.defaultSuites.toSet(),
            requiredScopes = scopes,
            requiresSeedData = hook.requiresSeedData,
            requiresAuth = hook.requiresAuth,
            requiresHumanInteraction = hook.requiresHumanInteraction,
            isMutation = hook.isMutation,
            requiresAccountPlaylistGrant = playlistOp,
            parameterSpecs = buildHookParams(hook),
            executor = { ctx -> executeRuntimeHook(ctx, hook) },
        )
    }

    private suspend fun executeRuntimeHook(
        ctx: PluginTestCaseExecutionContext,
        hook: PluginTestHookDescriptor,
    ): PluginTestCaseExecutionResult {
        val info = ctx.inspection
        if (!BuiltInPluginContractTestContributor.isHookExported(info, hook)) {
            return PluginTestCaseExecutionResult(
                status = PluginTestStepStatus.SKIPPED,
                skipReason = "unsupported_with_reason: hook '${hook.hookName}' is not exported by plugin",
            )
        }
        if (hook.requiresHumanInteraction) {
            return PluginTestCaseExecutionResult(
                status = PluginTestStepStatus.BLOCKED,
                skipReason = "requires_human_interaction: hook '${hook.hookName}' requires direct user interaction",
            )
        }
        if (hook.requiresAuth && !info.authLoggedIn) {
            return PluginTestCaseExecutionResult(
                status = PluginTestStepStatus.BLOCKED,
                skipReason = "requires_human_interaction: hook '${hook.hookName}' requires an authenticated plugin account",
                rootCauseCategory = PluginTestRootCauseCategory.AUTH_EXPIRED_OR_MISSING,
            )
        }
        if (hook.requiresSeedData && ctx.resolvedEntity == null && !hasSeedParams(ctx.params)) {
            return PluginTestCaseExecutionResult(
                status = PluginTestStepStatus.SKIPPED,
                skipReason = "requires_seed_data: provide entityRef or explicit seed parameters for '${hook.hookName}'",
            )
        }
        val runtimeSpi = ctx.runtimeSpi ?: return PluginTestCaseExecutionResult(
            status = PluginTestStepStatus.BLOCKED,
            failedStage = "runtime_spi_missing",
            actual = "PluginTestRuntimeSpi is not bound in host",
            rootCauseCategory = PluginTestRootCauseCategory.UNVERIFIED_ROOT_CAUSE,
        )
        val bypassCache = ctx.params["bypassCache"].equals("true", ignoreCase = true)
        val outcome = runtimeSpi.executeHook(
            PluginTestHookExecutionRequest(
                requestId = ctx.requestId,
                runId = ctx.runId,
                stepId = ctx.stepId,
                pluginId = info.pluginId,
                serverId = info.serverId,
                accountRef = info.accountRef,
                hookName = hook.hookName,
                layer = PluginTestLayer.RUNTIME,
                params = ctx.params,
                resolvedEntity = ctx.resolvedEntity,
                secondaryEntity = ctx.secondaryEntity,
                resolvedEntitiesByRef = ctx.resolvedEntitiesByRef,
                maxHttpRequests = ctx.maxHttpRequests,
                bypassCache = bypassCache,
            ),
        )
        return BuiltInPluginContractTestContributor.mapHookOutcomeToStepResult(outcome)
    }

    private fun realPlaybackE2eCase(): PluginTestCaseDefinition = PluginTestCaseDefinition(
        caseId = CASE_RUNTIME_PLAYBACK_E2E,
        title = "Real playback E2E verification",
        description = "Play a resolved track through host PlaybackController, verify buffering/playing/pause/resume/seek, and restore playback context",
        hookName = "getMediaSource",
        pluginKind = PluginKind.PRIMARY,
        layer = PluginTestLayer.RUNTIME,
        suites = setOf(PluginTestSuiteId.PLAYBACK, PluginTestSuiteId.REGRESSION, PluginTestSuiteId.FULL),
        requiredScopes = setOf(AdbAutomationScope.PLUGIN_TEST_READ, AdbAutomationScope.PLUGIN_TEST_PLAYBACK),
        requiresSeedData = true,
        parameterSpecs = listOf(
            UiTargetParamSpec("entityRef", "string", required = true, description = "Opaque cached song ref handle"),
            UiTargetParamSpec("seekTargetMs", "int", required = false, description = "Optional seek target position in ms"),
            UiTargetParamSpec("verifyPauseResume", "bool", required = false, description = "Verify pause/resume transition (default true)"),
            UiTargetParamSpec("verifyLyricsSync", "bool", required = false, description = "Verify lyrics sync during playback"),
            UiTargetParamSpec("muteDuringTest", "bool", required = false, description = "Mute STREAM_MUSIC volume during test and restore original volume afterward (default false)"),
        ),
        executor = ::executeRealPlayback,
    )

    private suspend fun executeRealPlayback(ctx: PluginTestCaseExecutionContext): PluginTestCaseExecutionResult {
        val track = ctx.resolvedEntity ?: return PluginTestCaseExecutionResult(
            status = PluginTestStepStatus.SKIPPED,
            skipReason = "requires_seed_data: resolve a song entityRef before running real playback verification",
        )
        val playbackSpi = ctx.playbackSpi ?: return PluginTestCaseExecutionResult(
            status = PluginTestStepStatus.BLOCKED,
            failedStage = "playback_spi_missing",
            actual = "PluginPlaybackTestSpi is not bound in host",
            rootCauseCategory = PluginTestRootCauseCategory.UNVERIFIED_ROOT_CAUSE,
        )
        val seekTargetMs = ctx.params["seekTargetMs"]?.toLongOrNull()?.takeIf { it >= 0L }
        val verifyPauseResume = !ctx.params["verifyPauseResume"].equals("false", ignoreCase = true)
        val verifyLyricsSync = ctx.params["verifyLyricsSync"].equals("true", ignoreCase = true)
        val muteDuringTest = ctx.params["muteDuringTest"].equals("true", ignoreCase = true)
        val outcome = playbackSpi.testTrackPlayback(
            PluginPlaybackTestRequest(
                requestId = ctx.requestId,
                runId = ctx.runId,
                stepId = ctx.stepId,
                pluginId = ctx.inspection.pluginId,
                serverId = ctx.inspection.serverId,
                resolvedTrack = track,
                seekTargetMs = seekTargetMs,
                verifyPauseResume = verifyPauseResume,
                verifyLyricsSync = verifyLyricsSync,
                muteDuringTest = muteDuringTest,
            ),
        )
        val failedChecks = outcome.contractChecks.any { !it.passed }
        val passed = outcome.ok && outcome.playingObserved && !failedChecks
        val rootCause = if (passed) {
            null
        } else {
            outcome.rootCauseCategory ?: PluginTestHookCatalog.classifyRootCause(
                businessErrorCode = outcome.businessErrorCode ?: outcome.playbackErrorCode,
                httpStatus = outcome.httpStatus,
                failedStage = outcome.failedStage ?: "playback_engine",
                contractChecksFailed = failedChecks,
                playbackEngineFailed = !outcome.playingObserved || outcome.playbackErrorCode != null,
            )
        }
        return PluginTestCaseExecutionResult(
            status = if (passed) PluginTestStepStatus.PASSED else PluginTestStepStatus.FAILED,
            expected = "playingObserved=true with real audio progression",
            actual = outcome.actual ?: "format=${outcome.streamFormat}, playing=${outcome.playingObserved}, progressedMs=${outcome.positionProgressedMs}",
            durationMs = outcome.durationMs,
            httpRequestCount = outcome.httpRequestCount,
            retryCount = outcome.retryCount,
            httpStatus = outcome.httpStatus,
            businessErrorCode = outcome.businessErrorCode ?: outcome.playbackErrorCode,
            contractChecks = outcome.contractChecks + listOf(
                PluginTestContractCheck(
                    checkId = "playback_observed_playing",
                    passed = outcome.playingObserved,
                    expected = "playingObserved=true",
                    actual = "playingObserved=${outcome.playingObserved}",
                ),
            ),
            failedStage = if (passed) null else (outcome.failedStage ?: "playback_engine"),
            rootCauseCategory = rootCause,
            verifiableFixHints = outcome.verifiableFixHints,
        )
    }

    private fun lyricsParseVerificationCase(): PluginTestCaseDefinition = PluginTestCaseDefinition(
        caseId = CASE_RUNTIME_LYRICS_PARSE,
        title = "Lyrics fetch & host parser verification",
        description = "Fetch lyrics via getLyric and validate host lyrics parser produces valid timed lines",
        hookName = "getLyric",
        pluginKind = PluginKind.PRIMARY,
        layer = PluginTestLayer.RUNTIME,
        suites = setOf(PluginTestSuiteId.LYRICS, PluginTestSuiteId.REGRESSION, PluginTestSuiteId.FULL),
        requiredScopes = setOf(AdbAutomationScope.PLUGIN_TEST_READ),
        requiresSeedData = true,
        parameterSpecs = listOf(
            UiTargetParamSpec("entityRef", "string", required = true, description = "Opaque cached song ref handle"),
        ),
        executor = ::executeLyricsParse,
    )

    private suspend fun executeLyricsParse(ctx: PluginTestCaseExecutionContext): PluginTestCaseExecutionResult {
        val track = ctx.resolvedEntity ?: return PluginTestCaseExecutionResult(
            status = PluginTestStepStatus.SKIPPED,
            skipReason = "requires_seed_data: resolve a song entityRef before running lyrics parse verification",
        )
        val runtimeSpi = ctx.runtimeSpi ?: return PluginTestCaseExecutionResult(
            status = PluginTestStepStatus.BLOCKED,
            failedStage = "runtime_spi_missing",
            rootCauseCategory = PluginTestRootCauseCategory.UNVERIFIED_ROOT_CAUSE,
        )
        val hookOutcome = runtimeSpi.executeHook(
            PluginTestHookExecutionRequest(
                requestId = ctx.requestId,
                runId = ctx.runId,
                stepId = ctx.stepId,
                pluginId = ctx.inspection.pluginId,
                serverId = ctx.inspection.serverId,
                accountRef = ctx.inspection.accountRef,
                hookName = "getLyric",
                layer = PluginTestLayer.RUNTIME,
                params = ctx.params,
                resolvedEntity = track,
                maxHttpRequests = ctx.maxHttpRequests,
            ),
        )
        if (!hookOutcome.ok) {
            return BuiltInPluginContractTestContributor.mapHookOutcomeToStepResult(hookOutcome)
        }
        val probe = hookOutcome.lyricProbe
        val playbackSpi = ctx.playbackSpi
        if (probe == null || playbackSpi == null) {
            return BuiltInPluginContractTestContributor.mapHookOutcomeToStepResult(hookOutcome)
        }
        val parseOutcome = playbackSpi.inspectLyricsParse(
            PluginLyricsParseTestRequest(
                pluginId = ctx.inspection.pluginId,
                trackId = track.entityId,
                lyricProbe = probe,
            ),
        )
        val passed = parseOutcome.ok && parseOutcome.parsedLineCount > 0
        return PluginTestCaseExecutionResult(
            status = if (passed) PluginTestStepStatus.PASSED else PluginTestStepStatus.FAILED,
            expected = "host lyrics parser produces >= 1 line",
            actual = "format=${parseOutcome.parserFormat}, lines=${parseOutcome.parsedLineCount}, wordTimed=${parseOutcome.wordTimedLineCount}",
            durationMs = hookOutcome.durationMs,
            httpRequestCount = hookOutcome.httpRequestCount,
            retryCount = hookOutcome.retryCount,
            entityCount = parseOutcome.parsedLineCount,
            contractChecks = hookOutcome.contractChecks + parseOutcome.contractChecks,
            failedStage = if (passed) null else "host_lyrics_parse",
            rootCauseCategory = if (passed) null else PluginTestRootCauseCategory.HOST_PARSE_FAILURE,
            verifiableFixHints = if (passed) {
                emptyList()
            } else {
                listOfNotNull(parseOutcome.errorMessage, "Check structured lines/YRC/LRC timestamp formatting returned by getLyric")
            },
        )
    }

    private fun cacheIsolationRegressionCase(): PluginTestCaseDefinition = PluginTestCaseDefinition(
        caseId = CASE_RUNTIME_CACHE_ISOLATION,
        title = "Cache bypass & stale cache isolation check",
        description = "Execute search with bypassCache=true and verify fresh response is not served from stale cache",
        hookName = "search",
        pluginKind = PluginKind.PRIMARY,
        layer = PluginTestLayer.RUNTIME,
        suites = setOf(PluginTestSuiteId.REGRESSION, PluginTestSuiteId.FULL),
        requiredScopes = setOf(AdbAutomationScope.PLUGIN_TEST_READ),
        parameterSpecs = listOf(
            UiTargetParamSpec("query", "string", required = false, description = "Search keyword (default 'test')"),
            UiTargetParamSpec("type", "string", required = false, description = "Search type (default 'music')"),
        ),
        executor = ::executeCacheIsolation,
    )

    private suspend fun executeCacheIsolation(ctx: PluginTestCaseExecutionContext): PluginTestCaseExecutionResult {
        val info = ctx.inspection
        if ("search" !in info.exportedHooks) {
            return PluginTestCaseExecutionResult(
                status = PluginTestStepStatus.SKIPPED,
                skipReason = "unsupported_with_reason: plugin does not export 'search'",
            )
        }
        val runtimeSpi = ctx.runtimeSpi ?: return PluginTestCaseExecutionResult(
            status = PluginTestStepStatus.BLOCKED,
            failedStage = "runtime_spi_missing",
            rootCauseCategory = PluginTestRootCauseCategory.UNVERIFIED_ROOT_CAUSE,
        )
        val outcome = runtimeSpi.executeHook(
            PluginTestHookExecutionRequest(
                requestId = ctx.requestId,
                runId = ctx.runId,
                stepId = ctx.stepId,
                pluginId = info.pluginId,
                serverId = info.serverId,
                accountRef = info.accountRef,
                hookName = "search",
                layer = PluginTestLayer.RUNTIME,
                params = mapOf(
                    "query" to (ctx.params["query"]?.takeIf { it.isNotBlank() } ?: "test"),
                    "type" to (ctx.params["type"]?.takeIf { it.isNotBlank() } ?: "music"),
                    "page" to "1",
                ),
                maxHttpRequests = ctx.maxHttpRequests,
                bypassCache = true,
            ),
        )
        val staleCache = outcome.cacheHit == true
        val passed = outcome.ok && !staleCache
        return PluginTestCaseExecutionResult(
            status = if (passed) PluginTestStepStatus.PASSED else PluginTestStepStatus.FAILED,
            expected = "bypassCache=true yields cacheHit=false",
            actual = "ok=${outcome.ok}, cacheHit=${outcome.cacheHit}, entities=${outcome.entityCount}",
            durationMs = outcome.durationMs,
            httpRequestCount = outcome.httpRequestCount,
            retryCount = outcome.retryCount,
            httpStatus = outcome.httpStatus,
            businessErrorCode = outcome.businessErrorCode,
            cacheHit = outcome.cacheHit,
            entityCount = outcome.entityCount,
            emittedEntities = outcome.emittedEntities,
            contractChecks = outcome.contractChecks + listOf(
                PluginTestContractCheck(
                    checkId = "bypass_cache_honored",
                    passed = !staleCache,
                    expected = "cacheHit=false",
                    actual = "cacheHit=${outcome.cacheHit}",
                ),
            ),
            failedStage = if (passed) null else if (staleCache) "cache_isolation" else outcome.failedStage,
            rootCauseCategory = if (passed) {
                null
            } else {
                PluginTestHookCatalog.classifyRootCause(
                    businessErrorCode = outcome.businessErrorCode,
                    httpStatus = outcome.httpStatus,
                    failedStage = outcome.failedStage,
                    staleCacheDetected = staleCache,
                )
            },
        )
    }

    private fun buildHookParams(hook: PluginTestHookDescriptor): List<UiTargetParamSpec> = buildList {
        if (hook.requiresSeedData) {
            add(UiTargetParamSpec("entityRef", "string", required = false, description = "Opaque cached entity ref handle"))
        }
        if (hook.hookName == "search" || hook.hookName == "getSearchSuggestions") {
            add(UiTargetParamSpec("query", "string", required = false, description = "Search keyword"))
            add(UiTargetParamSpec("page", "int", required = false, description = "1-based page index"))
            add(UiTargetParamSpec("type", "string", required = false, description = "Search type"))
        }
        when (hook.hookName) {
            "getCoverArt" -> {
                add(UiTargetParamSpec("coverArtId", "string", required = false, description = "Opaque cover artwork identifier"))
                add(UiTargetParamSpec("sizePx", "int", required = false, description = "Optional requested pixel dimension"))
            }
            "getSimilarSongs" -> add(UiTargetParamSpec("count", "int", required = false, description = "Maximum similar songs to return"))
            "getRandomSongs" -> {
                add(UiTargetParamSpec("size", "int", required = false, description = "Number of random songs (1..500)"))
                add(UiTargetParamSpec("genre", "string", required = false, description = "Optional genre filter"))
                add(UiTargetParamSpec("musicFolderId", "string", required = false, description = "Optional music folder ID filter"))
            }
            "syncCatalogPage" -> {
                add(UiTargetParamSpec("scope", "string", required = false, description = "Catalog scope (artists|albums|songs|playlists|starred|albumList)"))
                add(UiTargetParamSpec("cursor", "string", required = false, description = "Optional pagination cursor"))
                add(UiTargetParamSpec("limit", "int", required = false, description = "Page size limit (1..500)"))
            }
            "scrobble" -> {
                add(UiTargetParamSpec("songId", "string", required = false, description = "Fallback track ID when entityRef is omitted"))
                add(UiTargetParamSpec("title", "string", required = false, description = "Optional track title when reconstructing without entityRef"))
                add(UiTargetParamSpec("artist", "string", required = false, description = "Optional display artist when reconstructing without entityRef"))
                add(UiTargetParamSpec("submission", "bool", required = false, description = "True for completed play submission, false for now-playing"))
                add(UiTargetParamSpec("eventType", "string", required = false, allowedValues = ScrobbleEventType.entries.map { it.wireKey }, description = "Lifecycle stage (now_playing|threshold|ended|progress)"))
                add(UiTargetParamSpec("endReason", "string", required = false, allowedValues = ScrobbleEndReason.entries.map { it.wireKey }, description = "Termination reason (completed|skipped|stopped|replaced|error)"))
                add(UiTargetParamSpec("mediaType", "string", required = false, allowedValues = ScrobbleMediaType.entries.map { it.wireKey }, description = "Media kind (song|podcast_episode)"))
                add(UiTargetParamSpec("playedAtEpochMs", "int", required = false, description = "Play timestamp in epoch milliseconds"))
                add(UiTargetParamSpec("startedAtEpochMs", "int", required = false, description = "Playback start timestamp in epoch milliseconds"))
                add(UiTargetParamSpec("endedAtEpochMs", "int", required = false, description = "Playback end timestamp in epoch milliseconds"))
                add(UiTargetParamSpec("playedDurationMs", "int", required = false, description = "Effective listened duration in milliseconds"))
                add(UiTargetParamSpec("durationMs", "int", required = false, description = "Total track duration in milliseconds"))
                add(UiTargetParamSpec("startPositionMs", "int", required = false, description = "Start playback position in milliseconds"))
                add(UiTargetParamSpec("endPositionMs", "int", required = false, description = "End playback position in milliseconds"))
                add(UiTargetParamSpec("playbackSpeed", "number", required = false, description = "Playback speed multiplier (e.g. 1.0, 1.5)"))
                add(UiTargetParamSpec("sourceType", "string", required = false, allowedValues = ScrobbleSourceType.entries.map { it.wireKey }, description = "Originating playback surface type"))
                add(UiTargetParamSpec("sourceId", "string", required = false, description = "Optional originating container ID"))
                add(UiTargetParamSpec("sourceTitle", "string", required = false, description = "Optional originating container title"))
                add(UiTargetParamSpec("isOfflinePlayback", "bool", required = false, description = "Whether play occurred offline"))
                add(UiTargetParamSpec("itemsJson", "string", required = false, description = "Optional JSON array of batch scrobble items (max 50)"))
            }
            "updatePlaylistMetadata" -> {
                add(UiTargetParamSpec("title", "string", required = false, description = "Updated playlist title"))
                add(UiTargetParamSpec("description", "string", required = false, description = "Updated playlist description"))
                add(UiTargetParamSpec("isPrivate", "bool", required = false, description = "Updated playlist visibility"))
            }
            "replacePlaylistTracks" -> add(UiTargetParamSpec("enforcePrivateLock", "bool", required = false, description = "Require playlist to stay private during replacement"))
            "deleteShare" -> add(UiTargetParamSpec("shareId", "string", required = false, description = "Identifier of remote share to delete"))
        }
        add(UiTargetParamSpec("bypassCache", "bool", required = false, description = "Bypass transient cache if supported"))
    }

    private fun hasSeedParams(params: Map<String, String>): Boolean =
        params.any { (k, v) ->
            k != "bypassCache" && k != "strict" && v.isNotBlank()
        }

    companion object {
        const val CASE_RUNTIME_PLAYBACK_E2E: String = "runtime.playback.e2e"
        const val CASE_RUNTIME_LYRICS_PARSE: String = "runtime.lyrics.parse"
        const val CASE_RUNTIME_CACHE_ISOLATION: String = "runtime.regression.cache_isolation"
    }
}
