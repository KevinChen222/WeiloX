package com.amplayer.navidrome.core.automation.plugintest

import com.amplayer.navidrome.core.automation.navigation.UiTargetParamSpec
import com.amplayer.navidrome.core.automation.registry.AutomationToolContributor
import com.amplayer.navidrome.core.automation.registry.AutomationToolDescriptor
import com.amplayer.navidrome.core.automation.registry.AutomationToolRequest
import com.amplayer.navidrome.core.automation.registry.AutomationToolResult
import com.amplayer.navidrome.core.automation.registry.ToolSideEffectLevel
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestContractCheck
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestLayer
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestRootCauseCategory
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestStepStatus
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestSuiteId
import java.util.Optional
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Factory creating `@IntoSet AutomationToolContributor` registrations for all 4 scrobble tools.
 */
object ScrobbleAutomationToolContributors {

    private class DelegatingTool(
        override val descriptor: AutomationToolDescriptor,
        private val dispatcher: ScrobbleAutomationToolDispatcher,
    ) : AutomationToolContributor {
        override suspend fun invoke(request: AutomationToolRequest): AutomationToolResult =
            dispatcher.invoke(request)
    }

    fun scrobbleStatus(dispatcher: ScrobbleAutomationToolDispatcher): AutomationToolContributor =
        DelegatingTool(
            descriptor = AutomationToolDescriptor(
                id = ScrobbleAutomationToolNames.SCROBBLE_STATUS,
                description = "Read privacy-redacted scrobble outbox counts, active session progress, and per-server delivery outcomes (zero URLs/tokens/track titles)",
                parametersSchema = listOf(
                    param(ScrobbleAutomationToolDispatcher.ARG_SERVER_ID, desc = "Optional serverId filter"),
                    param(ScrobbleAutomationToolDispatcher.ARG_PLUGIN_ID, desc = "Optional pluginId filter"),
                ),
                returnSchema = "ScrobbleStatusToolResponse",
                requiredScopes = listOf(AdbAutomationScope.PLUGIN_TEST_READ.wireName),
                sideEffectLevel = ToolSideEffectLevel.READ_ONLY.wireName,
            ),
            dispatcher = dispatcher,
        )

    fun scrobbleFlush(dispatcher: ScrobbleAutomationToolDispatcher): AutomationToolContributor =
        DelegatingTool(
            descriptor = AutomationToolDescriptor(
                id = ScrobbleAutomationToolNames.SCROBBLE_FLUSH,
                description = "Trigger an immediate host in-process scrobble outbox delivery flush and return a redacted summary",
                parametersSchema = listOf(
                    param(ScrobbleAutomationToolDispatcher.ARG_SERVER_ID, desc = "Optional serverId filter"),
                    param(ScrobbleAutomationToolDispatcher.ARG_PLUGIN_ID, desc = "Optional pluginId filter"),
                    param(ScrobbleAutomationToolDispatcher.ARG_TIMEOUT_MS, type = "int", min = 500, max = 60_000, desc = "Flush timeout in ms (default 15000)"),
                ),
                returnSchema = "ScrobbleFlushToolResponse",
                requiredScopes = listOf(AdbAutomationScope.PLUGIN_TEST_PLAYBACK.wireName),
                sideEffectLevel = ToolSideEffectLevel.REMOTE_WRITE.wireName,
            ),
            dispatcher = dispatcher,
        )

    fun scrobbleOutboxClear(dispatcher: ScrobbleAutomationToolDispatcher): AutomationToolContributor =
        DelegatingTool(
            descriptor = AutomationToolDescriptor(
                id = ScrobbleAutomationToolNames.SCROBBLE_OUTBOX_CLEAR,
                description = "Clear pending and/or quarantined scrobble outbox entries for test hygiene (requires active ADB session + plugin_test_playback)",
                parametersSchema = listOf(
                    param(ScrobbleAutomationToolDispatcher.ARG_SERVER_ID, desc = "Optional serverId filter (omit to clear all servers)"),
                    param(ScrobbleAutomationToolDispatcher.ARG_PLUGIN_ID, desc = "Optional pluginId filter"),
                    param(ScrobbleAutomationToolDispatcher.ARG_INCLUDE_PENDING, type = "bool", desc = "Clear pending/draft entries (default true)"),
                    param(ScrobbleAutomationToolDispatcher.ARG_INCLUDE_QUARANTINED, type = "bool", desc = "Clear quarantined entries (default true)"),
                ),
                returnSchema = "ScrobbleOutboxClearToolResponse",
                requiredScopes = listOf(AdbAutomationScope.PLUGIN_TEST_PLAYBACK.wireName),
                sideEffectLevel = ToolSideEffectLevel.LOCAL_STATE.wireName,
            ),
            dispatcher = dispatcher,
        )

    fun runtimePlaybackScrobbleE2e(dispatcher: ScrobbleAutomationToolDispatcher): AutomationToolContributor =
        DelegatingTool(
            descriptor = AutomationToolDescriptor(
                id = ScrobbleAutomationToolNames.RUNTIME_PLAYBACK_SCROBBLE_E2E,
                description = "Run accelerated host playback-to-scrobble E2E with optional fast-seek near track end, natural/skip/stop finish, immediate flush, and muteDuringTest",
                parametersSchema = scrobbleE2eParamSpecs(),
                returnSchema = "ScrobbleE2eToolResponse",
                requiredScopes = listOf(
                    AdbAutomationScope.PLUGIN_TEST_READ.wireName,
                    AdbAutomationScope.PLUGIN_TEST_PLAYBACK.wireName,
                ),
                sideEffectLevel = ToolSideEffectLevel.REMOTE_WRITE.wireName,
            ),
            dispatcher = dispatcher,
        )

    fun createAll(dispatcher: ScrobbleAutomationToolDispatcher): Set<AutomationToolContributor> = linkedSetOf(
        scrobbleStatus(dispatcher),
        scrobbleFlush(dispatcher),
        scrobbleOutboxClear(dispatcher),
        runtimePlaybackScrobbleE2e(dispatcher),
    )

    internal fun scrobbleE2eParamSpecs(): List<UiTargetParamSpec> = listOf(
        param(ScrobbleAutomationToolDispatcher.ARG_PLUGIN_ID, desc = "Target plugin identifier"),
        param(ScrobbleAutomationToolDispatcher.ARG_SERVER_ID, desc = "Optional serverId override"),
        param(ScrobbleAutomationToolDispatcher.ARG_ENTITY_REF, desc = "Opaque cached song ref handle"),
        param(ScrobbleAutomationToolDispatcher.ARG_SONG_ID, desc = "Optional songId when entityRef is omitted"),
        param(ScrobbleAutomationToolDispatcher.ARG_LISTEN_MS, type = "int", min = 0, max = 120_000, desc = "Optional explicit listen window in ms before fast-seek/finish"),
        param(ScrobbleAutomationToolDispatcher.ARG_FAST_SEEK_BEFORE_END_MS, type = "int", min = 0, max = 30_000, desc = "Fast-seek offset before track end in ms (0 disables, default 2500)"),
        param(
            ScrobbleAutomationToolDispatcher.ARG_FINISH_MODE,
            allowedValues = ScrobbleE2eFinishMode.entries.map { it.wireName },
            desc = "How to end the track after listening (natural|skip|stop|none, default natural)",
        ),
        param(ScrobbleAutomationToolDispatcher.ARG_FLUSH_AFTER_END, type = "bool", desc = "Trigger immediate host scrobble flush after track ends (default true)"),
        param(ScrobbleAutomationToolDispatcher.ARG_REQUIRE_DELIVERY, type = "bool", desc = "Require deliveredDelta >= 1 for pass (default true)"),
        param(ScrobbleAutomationToolDispatcher.ARG_RESTORE_PLAYBACK_CONTEXT, type = "bool", desc = "Restore prior playback queue/position afterward (default true)"),
        param(ScrobbleAutomationToolDispatcher.ARG_MUTE_DURING_TEST, type = "bool", desc = "Save STREAM_MUSIC volume, mute during test, and restore in NonCancellable finally (default false)"),
        param(ScrobbleAutomationToolDispatcher.ARG_TIMEOUT_MS, type = "int", min = 500, max = 120_000, desc = "Overall E2E timeout in ms (default 30000)"),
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

/**
 * `@IntoSet PluginTestCaseContributor` registering `runtime.playback.scrobble_e2e` inside
 * [PluginTestCaseRegistry] so `plugin.test.catalog`, `plugin.test.run`, and `plugin.test.suite`
 * discover and run it identically to `runtime.playback.e2e`.
 */
@Singleton
class ScrobblePlaybackE2eTestContributor private constructor(
    private val scrobbleSpi: ScrobbleAutomationSpi?,
) : PluginTestCaseContributor {

    @Inject
    constructor(
        optionalScrobbleSpi: Optional<ScrobbleAutomationSpi>,
    ) : this(scrobbleSpi = optionalScrobbleSpi.orElse(null))

    override val contributorId: String = "builtin.plugin.runtime.scrobble_e2e"

    override fun cases(): List<PluginTestCaseDefinition> = listOf(
        PluginTestCaseDefinition(
            caseId = ScrobbleAutomationToolNames.RUNTIME_PLAYBACK_SCROBBLE_E2E,
            title = "Real playback-to-scrobble E2E verification",
            description = "Play a resolved track through host PlaybackController with optional fast-seek near end, verify scrobble tracking/delivery, and restore volume & playback context",
            hookName = "scrobble",
            pluginKind = PluginKind.PRIMARY,
            layer = PluginTestLayer.RUNTIME,
            suites = setOf(PluginTestSuiteId.PLAYBACK, PluginTestSuiteId.REGRESSION, PluginTestSuiteId.FULL),
            requiredScopes = setOf(AdbAutomationScope.PLUGIN_TEST_READ, AdbAutomationScope.PLUGIN_TEST_PLAYBACK),
            requiresSeedData = true,
            parameterSpecs = ScrobbleAutomationToolContributors.scrobbleE2eParamSpecs(),
            executor = ::executeCase,
        ),
    )

    private suspend fun executeCase(ctx: PluginTestCaseExecutionContext): PluginTestCaseExecutionResult {
        val info = ctx.inspection
        if (!info.supportsScrobble && "scrobble" !in info.exportedHooks) {
            return PluginTestCaseExecutionResult(
                status = PluginTestStepStatus.SKIPPED,
                skipReason = "unsupported_with_reason: plugin '${info.pluginId}' does not export 'scrobble'",
            )
        }
        val track = ctx.resolvedEntity
        val songId = ctx.params[ScrobbleAutomationToolDispatcher.ARG_SONG_ID]?.trim()?.takeIf { it.isNotEmpty() }
        if (track == null && songId == null) {
            return PluginTestCaseExecutionResult(
                status = PluginTestStepStatus.SKIPPED,
                skipReason = "requires_seed_data: resolve a song entityRef or provide songId before running scrobble E2E",
            )
        }
        val spi = scrobbleSpi ?: return PluginTestCaseExecutionResult(
            status = PluginTestStepStatus.BLOCKED,
            failedStage = "scrobble_spi_missing",
            actual = "ScrobbleAutomationSpi is not bound in host",
            rootCauseCategory = PluginTestRootCauseCategory.UNVERIFIED_ROOT_CAUSE,
        )
        val finishMode = ScrobbleE2eFinishMode.fromWireName(ctx.params[ScrobbleAutomationToolDispatcher.ARG_FINISH_MODE])
            ?: ScrobbleE2eFinishMode.NATURAL
        val outcome = spi.runScrobbleE2e(
            ScrobbleE2eRequest(
                requestId = ctx.requestId,
                pluginId = info.pluginId,
                serverId = info.serverId,
                resolvedTrack = track,
                songId = songId,
                listenMs = ctx.params[ScrobbleAutomationToolDispatcher.ARG_LISTEN_MS]?.toLongOrNull()?.takeIf { it >= 0L },
                fastSeekBeforeEndMs = ctx.params[ScrobbleAutomationToolDispatcher.ARG_FAST_SEEK_BEFORE_END_MS]?.toLongOrNull()?.takeIf { it >= 0L }
                    ?: ScrobbleE2eRequest.DEFAULT_FAST_SEEK_BEFORE_END_MS,
                finishMode = finishMode,
                flushAfterEnd = !ctx.params[ScrobbleAutomationToolDispatcher.ARG_FLUSH_AFTER_END].equals("false", ignoreCase = true),
                requireDelivery = !ctx.params[ScrobbleAutomationToolDispatcher.ARG_REQUIRE_DELIVERY].equals("false", ignoreCase = true),
                restorePlaybackContext = !ctx.params[ScrobbleAutomationToolDispatcher.ARG_RESTORE_PLAYBACK_CONTEXT].equals("false", ignoreCase = true),
                muteDuringTest = ctx.params[ScrobbleAutomationToolDispatcher.ARG_MUTE_DURING_TEST].equals("true", ignoreCase = true),
                timeoutMs = ctx.params[ScrobbleAutomationToolDispatcher.ARG_TIMEOUT_MS]?.toLongOrNull()
                    ?.coerceIn(500L, ScrobbleE2eRequest.MAX_TIMEOUT_MS)
                    ?: ScrobbleE2eRequest.DEFAULT_TIMEOUT_MS,
            ),
        ).redacted()
        val passed = outcome.ok && outcome.contractChecks.all { it.passed }
        return PluginTestCaseExecutionResult(
            status = if (passed) PluginTestStepStatus.PASSED else PluginTestStepStatus.FAILED,
            expected = "playingObserved=true and scrobble submission/delivery succeeded",
            actual = outcome.actual ?: "playing=${outcome.playingObserved}, deliveredDelta=${outcome.deliveredDelta}, pendingAfter=${outcome.pendingAfter}, outcome=${outcome.lastOutcome}",
            durationMs = outcome.durationMs,
            contractChecks = outcome.contractChecks + listOf(
                PluginTestContractCheck(
                    checkId = "scrobble_e2e_ok",
                    passed = passed,
                    expected = "ok=true",
                    actual = "ok=${outcome.ok}, deliveredDelta=${outcome.deliveredDelta}",
                ),
            ),
            failedStage = if (passed) null else (outcome.failedStage ?: "scrobble_e2e"),
            rootCauseCategory = if (passed) null else (outcome.rootCauseCategory ?: PluginTestRootCauseCategory.PLAYBACK_ENGINE_ERROR),
            verifiableFixHints = outcome.verifiableFixHints,
        )
    }

    companion object {
        fun createForTesting(scrobbleSpi: ScrobbleAutomationSpi?): ScrobblePlaybackE2eTestContributor =
            ScrobblePlaybackE2eTestContributor(scrobbleSpi)
    }
}
