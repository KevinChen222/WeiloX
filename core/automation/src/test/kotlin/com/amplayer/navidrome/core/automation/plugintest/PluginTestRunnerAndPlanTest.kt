package com.amplayer.navidrome.core.automation.plugintest

import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AdbPreAuthSessionController
import com.amplayer.navidrome.core.automation.session.AdbPreAuthStore
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleGuard
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.source.PluginDiagnosticLogEntry
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.plugin.testing.PluginDeclarativeTestAssertion
import com.amplayer.navidrome.core.source.plugin.testing.PluginDeclarativeTestPlan
import com.amplayer.navidrome.core.source.plugin.testing.PluginDeclarativeTestStep
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestContractCheck
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestEntityKind
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestHookCatalog
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestLayer
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestRootCauseCategory
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestRunStatus
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestStepStatus
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestSuiteId
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PluginTestRunnerAndPlanTest {

    @get:Rule
    val tempFolder: TemporaryFolder = TemporaryFolder()

    private class FakeClock(var nowMs: Long = 10_000L) : MonotonicClock {
        override fun elapsedRealtimeMillis(): Long = nowMs
    }

    private fun builtInRegistry(extra: Set<PluginTestCaseContributor> = emptySet()): PluginTestCaseRegistry =
        PluginTestCaseRegistry.createForTesting(
            setOf(
                BuiltInPluginContractTestContributor(),
                BuiltInPluginRuntimeTestContributor(),
                BuiltInPluginIntegrationTestContributor(),
            ) + extra,
        )

    private fun sampleInspection(
        pluginId: String = "mf_demo",
        exportedHooks: Set<String> = setOf("search", "getMediaSource", "getLyric", "getAuthStatus", "createPlaylist"),
        authLoggedIn: Boolean = true,
        accountRef: String? = "acct_1",
        rateLimitCooldownMs: Long = 0L,
    ): PluginTestInspectionSnapshot = PluginTestInspectionSnapshot(
        pluginId = pluginId,
        serverId = "plugin:$pluginId",
        name = "Demo Source",
        version = "1.2.0",
        kind = PluginKind.PRIMARY,
        enabled = true,
        contentSha256 = "abc123def456",
        hostVersion = "2.0.51",
        minHostVersion = "2.0.36",
        exportedHooks = exportedHooks,
        authLoggedIn = authLoggedIn,
        accountRef = accountRef,
        rateLimitCooldownMs = rateLimitCooldownMs,
    )

    @Test
    fun `distributed IntoSet registry discovers built-in 49+2 hooks all 9 suites and external contributors`() {
        val customContributor = object : PluginTestCaseContributor {
            override val contributorId: String = "feature.custom.contributor"
            override fun cases(): List<PluginTestCaseDefinition> = listOf(
                PluginTestCaseDefinition(
                    caseId = "custom.extra.check",
                    title = "Custom check",
                    description = "Contributed externally",
                    layer = PluginTestLayer.CONTRACT,
                    suites = setOf(PluginTestSuiteId.SMOKE),
                    executor = { PluginTestCaseExecutionResult(status = PluginTestStepStatus.PASSED) },
                ),
            )
        }
        val registry = builtInRegistry(setOf(customContributor))
        assertNotNull(registry.findCase("custom.extra.check"))
        val catalog = registry.toCatalogSnapshot()
        assertEquals(64, catalog.primaryHookCount)
        assertEquals(2, catalog.lxEnhancerActionCount)
        assertEquals(66, catalog.totalHooks)
        assertEquals(9, catalog.suites.size)
        for (suite in PluginTestSuiteId.entries) {
            assertTrue("Suite ${suite.wireName} must have cases", registry.listCases(suiteId = suite).isNotEmpty())
        }
        for (hook in PluginTestHookCatalog.PRIMARY_HOOKS) {
            assertNotNull("Missing contract case for ${hook.hookName}", registry.findCase("contract.hook.${hook.hookName}"))
            assertNotNull("Missing runtime case for ${hook.hookName}", registry.findCase("runtime.hook.${hook.hookName}"))
        }
        assertNotNull(registry.findCase("contract.lx.musicUrl"))
        assertNotNull(registry.findCase("runtime.lx.musicUrl"))
        assertNotNull(registry.findCase("contract.lx.lyric"))
        assertNotNull(registry.findCase("runtime.lx.lyric"))
    }

    @Test
    fun `declarative plan validator rejects unregistered cases forbidden params forward refs and missing scopes`() {
        val clock = FakeClock()
        val sessionManager = AdbAutomationSessionManager(clock)
        sessionManager.startSession(setOf(AdbAutomationScope.PLUGIN_TEST_READ), ttlMs = 120_000L)
        val registry = builtInRegistry()
        val inspection = sampleInspection()

        val unregistered = PluginTestPlanValidator.validate(
            PluginDeclarativeTestPlan(
                planId = "p1",
                pluginId = "mf_demo",
                steps = listOf(PluginDeclarativeTestStep("s1", "arbitrary.js.eval")),
            ),
            registry, sessionManager, null, inspection,
        )
        assertTrue(unregistered is PlanValidationResult.Invalid)
        assertEquals(AutomationErrorCodes.BAD_REQUEST, (unregistered as PlanValidationResult.Invalid).errorCode)

        val forbiddenParam = PluginTestPlanValidator.validate(
            PluginDeclarativeTestPlan(
                planId = "p2",
                pluginId = "mf_demo",
                steps = listOf(
                    PluginDeclarativeTestStep("s1", "runtime.hook.search", params = mapOf("script" to "1+1")),
                ),
            ),
            registry, sessionManager, null, inspection,
        )
        assertTrue(forbiddenParam is PlanValidationResult.Invalid)

        val missingPlaybackScope = PluginTestPlanValidator.validate(
            PluginDeclarativeTestPlan(
                planId = "p3",
                pluginId = "mf_demo",
                steps = listOf(PluginDeclarativeTestStep("s1", BuiltInPluginRuntimeTestContributor.CASE_RUNTIME_PLAYBACK_E2E)),
            ),
            registry, sessionManager, null, inspection,
        )
        assertTrue(missingPlaybackScope is PlanValidationResult.Invalid)
        assertEquals(AutomationErrorCodes.SCOPE_DENIED, (missingPlaybackScope as PlanValidationResult.Invalid).errorCode)

        val missingPlaylistWriteGrant = PluginTestPlanValidator.validate(
            PluginDeclarativeTestPlan(
                planId = "p4",
                pluginId = "mf_demo",
                steps = listOf(PluginDeclarativeTestStep("s1", "runtime.hook.createPlaylist")),
            ),
            registry, sessionManager, null, inspection,
        )
        assertTrue(missingPlaylistWriteGrant is PlanValidationResult.Invalid)
        assertEquals(AutomationErrorCodes.SCOPE_DENIED, (missingPlaylistWriteGrant as PlanValidationResult.Invalid).errorCode)

        val forwardRef = PluginTestPlanValidator.validate(
            PluginDeclarativeTestPlan(
                planId = "p5",
                pluginId = "mf_demo",
                steps = listOf(
                    PluginDeclarativeTestStep("s1", "runtime.hook.getLyric", inputRefBindings = mapOf("entityRef" to "later")),
                    PluginDeclarativeTestStep("s2", "runtime.hook.search", outputRefAlias = "later"),
                ),
            ),
            registry, sessionManager, null, inspection,
        )
        assertTrue(forwardRef is PlanValidationResult.Invalid)
    }

    @Test
    fun `chained opaque entity flow separates URL resolution from real playback and restores playback context`() = runTest {
        val clock = FakeClock()
        val sessionManager = AdbAutomationSessionManager(clock)
        sessionManager.startSession(
            setOf(AdbAutomationScope.PLUGIN_TEST_READ, AdbAutomationScope.PLUGIN_TEST_PLAYBACK),
            ttlMs = 120_000L,
        )
        val cache = PluginTestEntityRefCache.createForTesting(clock, sessionManager)
        var capturedSnapshot = false
        var restoredSnapshot = false
        var receivedPayloadInMediaSource: String? = null
        var receivedPayloadInPlayback: String? = null

        val runtimeSpi = object : PluginTestRuntimeSpi {
            override suspend fun listInstalledPlugins(): List<PluginTestPluginSummary> = emptyList()
            override suspend fun inspectPlugin(pluginId: String): PluginTestInspectionSnapshot = sampleInspection(pluginId)
            override suspend fun queryRedactedLogs(pluginId: String?, startEpochMs: Long?, endEpochMs: Long?, limit: Int): List<PluginDiagnosticLogEntry> = emptyList()
            override suspend fun executeHook(request: PluginTestHookExecutionRequest): PluginTestHookExecutionOutcome =
                when (request.hookName) {
                    "search" -> PluginTestHookExecutionOutcome(
                        ok = true,
                        entityCount = 1,
                        httpRequestCount = 1,
                        emittedEntities = listOf(
                            PluginTestProducedEntity(
                                kind = PluginTestEntityKind.SONG,
                                entityId = "song_99",
                                title = "Autumn Leaves",
                                sourcePayloadJson = "{\"opaque\":\"never_leak_to_agent\"}",
                            ),
                        ),
                    )
                    "getMediaSource" -> {
                        receivedPayloadInMediaSource = request.resolvedEntity?.sourcePayloadJson
                        PluginTestHookExecutionOutcome(
                            ok = true,
                            httpRequestCount = 1,
                            actual = "url resolved with Cookie=secret_cookie_123",
                        )
                    }
                    else -> PluginTestHookExecutionOutcome(ok = true)
                }
        }
        val playbackSpi = object : PluginPlaybackTestSpi {
            override suspend fun capturePlaybackContext(): PluginPlaybackContextSnapshot {
                capturedSnapshot = true
                return PluginPlaybackContextSnapshot("snap_1", wasPlaying = true, queueSize = 3, currentSongId = "prev_1", positionMs = 12_000L)
            }
            override suspend fun restorePlaybackContext(snapshot: PluginPlaybackContextSnapshot): Boolean {
                restoredSnapshot = snapshot.snapshotId == "snap_1"
                return true
            }
            override suspend fun testTrackPlayback(request: PluginPlaybackTestRequest): PluginPlaybackTestOutcome {
                receivedPayloadInPlayback = request.resolvedTrack.sourcePayloadJson
                // Deliberately simulate playback engine failure even though getMediaSource succeeded.
                return PluginPlaybackTestOutcome(
                    ok = false,
                    streamFormat = "hls",
                    bufferingObserved = true,
                    playingObserved = false,
                    playbackErrorCode = "DECODER_INIT_FAILED",
                    failedStage = "playback_engine",
                )
            }
            override suspend fun inspectLyricsParse(request: PluginLyricsParseTestRequest): PluginLyricsParseTestOutcome =
                PluginLyricsParseTestOutcome(ok = true, parsedLineCount = 5)
        }

        val runner = PluginTestRunner.createForTesting(
            sessionManager = sessionManager,
            caseRegistry = builtInRegistry(),
            entityRefCache = cache,
            clock = clock,
            runtimeSpi = runtimeSpi,
            playbackSpi = playbackSpi,
        )

        val plan = PluginDeclarativeTestPlan(
            planId = "chain_playback",
            pluginId = "mf_demo",
            restorePlaybackContext = true,
            steps = listOf(
                PluginDeclarativeTestStep(
                    stepId = "s1_search",
                    caseId = "runtime.hook.search",
                    params = mapOf("query" to "Autumn"),
                    outputRefAlias = "song",
                    assertions = listOf(PluginDeclarativeTestAssertion("entityCount", "gte", "1")),
                ),
                PluginDeclarativeTestStep(
                    stepId = "s2_media_source",
                    caseId = "runtime.hook.getMediaSource",
                    inputRefBindings = mapOf("entityRef" to "song"),
                ),
                PluginDeclarativeTestStep(
                    stepId = "s3_real_playback",
                    caseId = BuiltInPluginRuntimeTestContributor.CASE_RUNTIME_PLAYBACK_E2E,
                    inputRefBindings = mapOf("entityRef" to "song"),
                ),
            ),
        )
        val outcome = runner.runDeclarativePlan("req-chain-1", plan)
        assertTrue(outcome is PluginTestRunOutcome.Completed)
        val report = (outcome as PluginTestRunOutcome.Completed).report

        assertEquals("{\"opaque\":\"never_leak_to_agent\"}", receivedPayloadInMediaSource)
        assertEquals("{\"opaque\":\"never_leak_to_agent\"}", receivedPayloadInPlayback)
        assertTrue(capturedSnapshot)
        assertTrue(restoredSnapshot)

        // getMediaSource passed, real playback failed -> PARTIAL, rootCause = playback_engine_error!
        assertEquals(PluginTestRunStatus.PARTIAL, report.status)
        assertEquals(PluginTestStepStatus.PASSED, report.steps[0].status)
        assertEquals(PluginTestStepStatus.PASSED, report.steps[1].status)
        assertEquals(PluginTestStepStatus.FAILED, report.steps[2].status)
        assertEquals(PluginTestRootCauseCategory.PLAYBACK_ENGINE_ERROR, report.steps[2].rootCauseCategory)

        // Verify zero secret or sourcePayloadJson leakage in serialized report.
        val reportJson = AutomationJson.encodeToString(report)
        assertFalse(reportJson.contains("never_leak_to_agent"))
        assertFalse(reportJson.contains("secret_cookie_123"))
    }

    @Test
    fun `circuit breaks immediately on RATE_LIMITED VERIFICATION_REQUIRED and AUTH_EXPIRED`() = runTest {
        for (errorCode in listOf(
            PluginErrorCode.RATE_LIMITED.name,
            PluginErrorCode.VERIFICATION_REQUIRED.name,
            PluginErrorCode.AUTH_EXPIRED.name,
        )) {
            val clock = FakeClock()
            val sessionManager = AdbAutomationSessionManager(clock)
            sessionManager.startSession(setOf(AdbAutomationScope.PLUGIN_TEST_READ), ttlMs = 120_000L)
            var callCount = 0
            val runtimeSpi = object : PluginTestRuntimeSpi {
                override suspend fun listInstalledPlugins(): List<PluginTestPluginSummary> = emptyList()
                override suspend fun inspectPlugin(pluginId: String): PluginTestInspectionSnapshot = sampleInspection(pluginId)
                override suspend fun queryRedactedLogs(pluginId: String?, startEpochMs: Long?, endEpochMs: Long?, limit: Int): List<PluginDiagnosticLogEntry> = emptyList()
                override suspend fun executeHook(request: PluginTestHookExecutionRequest): PluginTestHookExecutionOutcome {
                    callCount++
                    return PluginTestHookExecutionOutcome(
                        ok = false,
                        httpStatus = if (errorCode == PluginErrorCode.RATE_LIMITED.name) 429 else 401,
                        businessErrorCode = errorCode,
                        httpRequestCount = 1,
                    )
                }
            }
            val runner = PluginTestRunner.createForTesting(
                sessionManager = sessionManager,
                caseRegistry = builtInRegistry(),
                entityRefCache = PluginTestEntityRefCache.createForTesting(clock, sessionManager),
                clock = clock,
                runtimeSpi = runtimeSpi,
            )
            val plan = PluginDeclarativeTestPlan(
                planId = "cb_$errorCode",
                pluginId = "mf_demo",
                steps = listOf(
                    PluginDeclarativeTestStep("s1", "runtime.hook.search"),
                    PluginDeclarativeTestStep("s2", "runtime.hook.getAuthStatus"),
                ),
            )
            val completed = runner.runDeclarativePlan("req-$errorCode", plan) as PluginTestRunOutcome.Completed
            assertEquals("Must not call second hook after circuit break ($errorCode)", 1, callCount)
            assertTrue(completed.report.circuitBroken)
            assertEquals(PluginTestStepStatus.FAILED, completed.report.steps[0].status)
            assertEquals(PluginTestStepStatus.BLOCKED, completed.report.steps[1].status)
        }
    }

    @Test
    fun `cancelRun cancels active run by requestId and invalidates run refs`() = runTest {
        val clock = FakeClock()
        val sessionManager = AdbAutomationSessionManager(clock)
        sessionManager.startSession(setOf(AdbAutomationScope.PLUGIN_TEST_READ), ttlMs = 120_000L)
        val cache = PluginTestEntityRefCache.createForTesting(clock, sessionManager)
        val enteredStep2 = CompletableDeferred<Unit>()
        val releaseStep2 = CompletableDeferred<Unit>()

        val runtimeSpi = object : PluginTestRuntimeSpi {
            override suspend fun listInstalledPlugins(): List<PluginTestPluginSummary> = emptyList()
            override suspend fun inspectPlugin(pluginId: String): PluginTestInspectionSnapshot = sampleInspection(pluginId)
            override suspend fun queryRedactedLogs(pluginId: String?, startEpochMs: Long?, endEpochMs: Long?, limit: Int): List<PluginDiagnosticLogEntry> = emptyList()
            override suspend fun executeHook(request: PluginTestHookExecutionRequest): PluginTestHookExecutionOutcome {
                if (request.stepId == "s1") {
                    return PluginTestHookExecutionOutcome(
                        ok = true,
                        emittedEntities = listOf(PluginTestProducedEntity(PluginTestEntityKind.SONG, "s1", "Song 1")),
                    )
                }
                enteredStep2.complete(Unit)
                releaseStep2.await()
                return PluginTestHookExecutionOutcome(ok = true)
            }
        }
        val runner = PluginTestRunner.createForTesting(
            sessionManager = sessionManager,
            caseRegistry = builtInRegistry(),
            entityRefCache = cache,
            clock = clock,
            runtimeSpi = runtimeSpi,
        )
        val plan = PluginDeclarativeTestPlan(
            planId = "cancel_plan",
            pluginId = "mf_demo",
            steps = listOf(
                PluginDeclarativeTestStep("s1", "runtime.hook.search"),
                PluginDeclarativeTestStep("s2", "runtime.hook.getAuthStatus"),
            ),
        )
        val job = async {
            runner.runDeclarativePlan("req-cancel-1", plan)
        }
        enteredStep2.await()
        assertEquals(1, cache.size())

        val cancelled = runner.cancelRun("req-cancel-1", reason = "user_cancelled")
        assertTrue(cancelled is PluginTestCancelOutcome.Cancelled)
        assertEquals(PluginTestRunStatus.CANCELLED, (cancelled as PluginTestCancelOutcome.Cancelled).report.status)
        assertEquals(0, cache.size())

        val finalOutcome = job.await()
        assertTrue(finalOutcome is PluginTestRunOutcome.Completed)
        val finalReport = (finalOutcome as PluginTestRunOutcome.Completed).report
        assertEquals(PluginTestRunStatus.CANCELLED, finalReport.status)
        assertEquals(PluginTestStepStatus.CANCELLED, finalReport.steps[1].status)
    }

    @Test
    fun `preauth per-pluginId ceiling rejects suite execution for unauthorized plugins`() = runTest {
        val clock = FakeClock()
        val store = AdbPreAuthStore(File(tempFolder.root, AdbPreAuthStore.FILE_NAME), wallClockMs = { 10_000L })
        val sessionManager = AdbAutomationSessionManager(clock)
        val lifecycleGuard = AutomationLifecycleGuard(sessionManager, clock).apply {
            onForegroundChanged(true)
            onWindowFocusChanged(true)
            onKeyguardLockedChanged(false)
            onInteractiveChanged(true)
        }
        val controller = AdbPreAuthSessionController.createForTesting(store, sessionManager, lifecycleGuard, wallClockMs = { 10_000L })
        store.setAllowedScopes(setOf(AdbAutomationScope.PLUGIN_TEST_READ))
        controller.addPreAuthorizedPluginTestId("mf_allowed")
        store.setEnabled(true)
        controller.startSessionViaAdb(requestedScopes = setOf(AdbAutomationScope.PLUGIN_TEST_READ))

        val runtimeSpi = object : PluginTestRuntimeSpi {
            override suspend fun listInstalledPlugins(): List<PluginTestPluginSummary> = emptyList()
            override suspend fun inspectPlugin(pluginId: String): PluginTestInspectionSnapshot = sampleInspection(pluginId)
            override suspend fun queryRedactedLogs(pluginId: String?, startEpochMs: Long?, endEpochMs: Long?, limit: Int): List<PluginDiagnosticLogEntry> = emptyList()
            override suspend fun executeHook(request: PluginTestHookExecutionRequest): PluginTestHookExecutionOutcome =
                PluginTestHookExecutionOutcome(
                    ok = true,
                    contractChecks = listOf(PluginTestContractCheck("ok", true, "ok", "ok")),
                )
        }
        val runner = PluginTestRunner.createForTesting(
            sessionManager = sessionManager,
            preAuthController = controller,
            caseRegistry = builtInRegistry(),
            entityRefCache = PluginTestEntityRefCache.createForTesting(clock, sessionManager),
            clock = clock,
            runtimeSpi = runtimeSpi,
        )

        val denied = runner.runSuite("req-deny", "mf_forbidden", PluginTestSuiteId.SMOKE)
        assertTrue(denied is PluginTestRunOutcome.Rejected)
        assertEquals(AutomationErrorCodes.SCOPE_DENIED, (denied as PluginTestRunOutcome.Rejected).errorCode)

        val allowed = runner.runSuite("req-allow", "mf_allowed", PluginTestSuiteId.SMOKE, layerFilter = PluginTestLayer.CONTRACT)
        assertTrue(allowed is PluginTestRunOutcome.Completed)
        assertEquals(PluginTestRunStatus.SUCCEEDED, (allowed as PluginTestRunOutcome.Completed).report.status)
    }

    @Test
    fun `runSuite rejects forbidden sensitive and self-elevation seedParams and fails on cross-scope secondaryEntityRef`() = runTest {
        val clock = FakeClock()
        val sessionManager = AdbAutomationSessionManager(clock)
        sessionManager.startSession(setOf(AdbAutomationScope.PLUGIN_TEST_READ), ttlMs = 120_000L)
        val cache = PluginTestEntityRefCache.createForTesting(clock, sessionManager)
        val runtimeSpi = object : PluginTestRuntimeSpi {
            override suspend fun listInstalledPlugins(): List<PluginTestPluginSummary> = emptyList()
            override suspend fun inspectPlugin(pluginId: String): PluginTestInspectionSnapshot = sampleInspection(pluginId)
            override suspend fun queryRedactedLogs(pluginId: String?, startEpochMs: Long?, endEpochMs: Long?, limit: Int): List<PluginDiagnosticLogEntry> = emptyList()
            override suspend fun executeHook(request: PluginTestHookExecutionRequest): PluginTestHookExecutionOutcome =
                PluginTestHookExecutionOutcome(ok = true)
        }
        val runner = PluginTestRunner.createForTesting(
            sessionManager = sessionManager,
            caseRegistry = builtInRegistry(),
            entityRefCache = cache,
            clock = clock,
            runtimeSpi = runtimeSpi,
        )

        val forbiddenSeed = runner.runSuite(
            requestId = "req-seed-script",
            pluginId = "mf_demo",
            suiteId = PluginTestSuiteId.SMOKE,
            seedParams = mapOf("script" to "alert(1)"),
        )
        assertTrue(forbiddenSeed is PluginTestRunOutcome.Rejected)
        assertEquals(AutomationErrorCodes.BAD_REQUEST, (forbiddenSeed as PluginTestRunOutcome.Rejected).errorCode)

        val sensitiveSeed = runner.runSuite(
            requestId = "req-seed-cookie",
            pluginId = "mf_demo",
            suiteId = PluginTestSuiteId.SMOKE,
            seedParams = mapOf("cookie" to "sid=secret"),
        )
        assertTrue(sensitiveSeed is PluginTestRunOutcome.Rejected)
        assertEquals(AutomationErrorCodes.BAD_REQUEST, (sensitiveSeed as PluginTestRunOutcome.Rejected).errorCode)

        val elevationSeed = runner.runSuite(
            requestId = "req-seed-elev",
            pluginId = "mf_demo",
            suiteId = PluginTestSuiteId.SMOKE,
            seedParams = mapOf("allowed_plugin_test" to "mf_demo"),
        )
        assertTrue(elevationSeed is PluginTestRunOutcome.Rejected)
        assertEquals(AutomationErrorCodes.SELF_ELEVATION_FORBIDDEN, (elevationSeed as PluginTestRunOutcome.Rejected).errorCode)

        // Cross-scope secondaryEntityRef must fail explicitly rather than silently dropping to null.
        val foreignRef = cache.putAll(
            pluginId = "mf_other",
            serverId = "plugin:mf_other",
            accountRef = "acct_other",
            entities = listOf(PluginTestProducedEntity(PluginTestEntityKind.SONG, "s_other", "Other Song")),
        ).single().refId
        val crossScopePlan = PluginDeclarativeTestPlan(
            planId = "sec_ref_isolation",
            pluginId = "mf_demo",
            steps = listOf(
                PluginDeclarativeTestStep(
                    stepId = "s1",
                    caseId = "runtime.hook.search",
                    params = mapOf("secondaryEntityRef" to foreignRef),
                ),
            ),
        )
        val completed = runner.runDeclarativePlan("req-sec-ref", crossScopePlan) as PluginTestRunOutcome.Completed
        assertEquals(PluginTestRunStatus.FAILED, completed.report.status)
        assertEquals("entity_ref_isolation", completed.report.steps.single().failedStage)
        assertEquals(PluginTestRootCauseCategory.CONTRACT_MISMATCH, completed.report.steps.single().rootCauseCategory)
    }

    @Test
    fun `scrobble hook decouples from playlist write exposes full schema caps preview to 5 and isolates batch refs`() = runTest {
        val registry = builtInRegistry()
        val scrobbleCase = registry.findCase("runtime.hook.scrobble")
        assertNotNull(scrobbleCase)
        assertEquals(
            setOf(AdbAutomationScope.PLUGIN_TEST_READ, AdbAutomationScope.PLUGIN_TEST_PLAYBACK),
            scrobbleCase!!.requiredScopes,
        )
        assertEquals(null, scrobbleCase.requiresAccountPlaylistGrant)
        val paramNames = scrobbleCase.parameterSpecs.map { it.name }.toSet()
        for (expected in listOf(
            "entityRef", "songId", "submission", "eventType", "endReason", "mediaType",
            "playedAtEpochMs", "startedAtEpochMs", "endedAtEpochMs", "playedDurationMs",
            "durationMs", "startPositionMs", "endPositionMs", "playbackSpeed",
            "sourceType", "sourceId", "sourceTitle", "isOfflinePlayback", "itemsJson",
        )) {
            assertTrue("Missing scrobble schema param '$expected'", expected in paramNames)
        }

        val clock = FakeClock()
        val sessionManager = AdbAutomationSessionManager(clock)
        // Without PLUGIN_TEST_PLAYBACK -> rejected with SCOPE_DENIED
        sessionManager.startSession(setOf(AdbAutomationScope.PLUGIN_TEST_READ), ttlMs = 120_000L)
        val inspection = sampleInspection(exportedHooks = setOf("search", "scrobble"))
        val deniedPlan = PluginTestPlanValidator.validate(
            PluginDeclarativeTestPlan(
                planId = "scrobble_denied",
                pluginId = "mf_demo",
                steps = listOf(PluginDeclarativeTestStep("s1", "runtime.hook.scrobble", params = mapOf("songId" to "s1"))),
            ),
            registry, sessionManager, null, inspection,
        )
        assertTrue(deniedPlan is PlanValidationResult.Invalid)
        assertEquals(AutomationErrorCodes.SCOPE_DENIED, (deniedPlan as PlanValidationResult.Invalid).errorCode)

        // With PLUGIN_TEST_PLAYBACK (and NO PLAYLIST_WRITE) -> allowed, and does NOT disrupt playback context!
        sessionManager.startSession(
            setOf(AdbAutomationScope.PLUGIN_TEST_READ, AdbAutomationScope.PLUGIN_TEST_PLAYBACK),
            ttlMs = 120_000L,
        )
        val cache = PluginTestEntityRefCache.createForTesting(clock, sessionManager)
        var capturedPlaybackContext = false
        val playbackSpi = object : PluginPlaybackTestSpi {
            override suspend fun capturePlaybackContext(): PluginPlaybackContextSnapshot? {
                capturedPlaybackContext = true
                return null
            }
            override suspend fun restorePlaybackContext(snapshot: PluginPlaybackContextSnapshot): Boolean = true
            override suspend fun testTrackPlayback(request: PluginPlaybackTestRequest): PluginPlaybackTestOutcome =
                PluginPlaybackTestOutcome(ok = true, playingObserved = true)
            override suspend fun inspectLyricsParse(request: PluginLyricsParseTestRequest): PluginLyricsParseTestOutcome =
                PluginLyricsParseTestOutcome(ok = true, parsedLineCount = 1)
        }
        val runtimeSpi = object : PluginTestRuntimeSpi {
            override suspend fun listInstalledPlugins(): List<PluginTestPluginSummary> = emptyList()
            override suspend fun inspectPlugin(pluginId: String): PluginTestInspectionSnapshot = inspection
            override suspend fun queryRedactedLogs(pluginId: String?, startEpochMs: Long?, endEpochMs: Long?, limit: Int): List<PluginDiagnosticLogEntry> = emptyList()
            override suspend fun executeHook(request: PluginTestHookExecutionRequest): PluginTestHookExecutionOutcome =
                if (request.hookName == "search") {
                    PluginTestHookExecutionOutcome(
                        ok = true,
                        emittedEntities = (1..7).map { idx ->
                            PluginTestProducedEntity(
                                kind = PluginTestEntityKind.SONG,
                                entityId = "song_$idx",
                                title = "Track $idx",
                                sourcePayloadJson = """{"opaque":"secret_$idx"}""",
                            )
                        },
                    )
                } else {
                    PluginTestHookExecutionOutcome(ok = true, entityCount = 1)
                }
        }
        val runner = PluginTestRunner.createForTesting(
            sessionManager = sessionManager,
            caseRegistry = registry,
            entityRefCache = cache,
            clock = clock,
            runtimeSpi = runtimeSpi,
            playbackSpi = playbackSpi,
        )

        // 7 emitted entities -> emittedEntityRefs has 7, emittedEntityPreview caps at first 5
        val searchRun = runner.runDeclarativePlan(
            "req-preview-5",
            PluginDeclarativeTestPlan(
                planId = "preview_5",
                pluginId = "mf_demo",
                steps = listOf(PluginDeclarativeTestStep("s1", "runtime.hook.search")),
            ),
        ) as PluginTestRunOutcome.Completed
        val searchStep = searchRun.report.steps.single()
        assertEquals(7, searchStep.emittedEntityRefs.size)
        assertEquals(5, searchStep.emittedEntityPreview.size)
        assertEquals(listOf("song_1", "song_2", "song_3", "song_4", "song_5"), searchStep.emittedEntityPreview.map { it.entityId })
        assertTrue(searchStep.emittedEntityPreview.all { it.type == "song" })

        // runtime.hook.scrobble succeeds with PLUGIN_TEST_PLAYBACK only (zero playlist write grant) and no playback interruption
        val scrobbleRun = runner.runDeclarativePlan(
            "req-scrobble-ok",
            PluginDeclarativeTestPlan(
                planId = "scrobble_ok",
                pluginId = "mf_demo",
                steps = listOf(PluginDeclarativeTestStep("s1", "runtime.hook.scrobble", params = mapOf("songId" to "song_1"))),
            ),
        ) as PluginTestRunOutcome.Completed
        assertEquals(PluginTestRunStatus.SUCCEEDED, scrobbleRun.report.status)
        assertFalse("runtime.hook.scrobble must not capture/restore playback context", capturedPlaybackContext)

        // Foreign ref inside itemsJson must fail with entity_ref_isolation
        val foreignRef = cache.putAll(
            pluginId = "mf_other",
            serverId = "plugin:mf_other",
            accountRef = "acct_other",
            entities = listOf(PluginTestProducedEntity(PluginTestEntityKind.SONG, "s_foreign", "Foreign")),
        ).single().refId
        val foreignBatch = runner.runDeclarativePlan(
            "req-batch-iso",
            PluginDeclarativeTestPlan(
                planId = "batch_iso",
                pluginId = "mf_demo",
                steps = listOf(
                    PluginDeclarativeTestStep(
                        stepId = "s1",
                        caseId = "runtime.hook.scrobble",
                        params = mapOf("itemsJson" to """[{"entityRef":"$foreignRef"}]"""),
                    ),
                ),
            ),
        ) as PluginTestRunOutcome.Completed
        assertEquals(PluginTestRunStatus.FAILED, foreignBatch.report.status)
        assertEquals("entity_ref_isolation", foreignBatch.report.steps.single().failedStage)
    }
}
