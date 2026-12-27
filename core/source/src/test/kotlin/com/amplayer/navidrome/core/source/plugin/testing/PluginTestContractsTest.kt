package com.amplayer.navidrome.core.source.plugin.testing

import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginKind
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginTestContractsTest {

    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    @Test
    fun `hook catalog covers all 64 primary hooks and 2 lx enhancer actions with unique names`() {
        assertEquals(64, PluginTestHookCatalog.PRIMARY_HOOKS.size)
        assertEquals(2, PluginTestHookCatalog.LX_ENHANCER_ACTIONS.size)
        assertEquals(66, PluginTestHookCatalog.ALL_HOOKS.size)
        assertEquals(66, PluginTestHookCatalog.ALL_HOOKS.map { it.hookName }.toSet().size)

        assertNotNull(PluginTestHookCatalog.findHook("getPlaybackContinuation"))
        assertNotNull(PluginTestHookCatalog.findHook("qrAuth.createQr"))
        assertNotNull(PluginTestHookCatalog.findHook("qrAuth.pollQr"))
        assertEquals("getShareLink", PluginTestHookCatalog.findHook("getShareUrl")?.hookName)
        assertEquals(PluginTestHookCatalog.LX_ACTION_MUSIC_URL, PluginTestHookCatalog.findHook("musicUrl")?.hookName)
        assertEquals(PluginTestHookCatalog.LX_ACTION_LYRIC, PluginTestHookCatalog.findHook("lyric")?.hookName)
        val scrobbleHook = PluginTestHookCatalog.findHook("scrobble")
        assertNotNull(scrobbleHook)
        assertEquals(PluginTestHookCatalog.SCOPE_PLUGIN_TEST_PLAYBACK, scrobbleHook!!.requiredScopeWireName)
        assertTrue(PluginTestSuiteId.PLAYBACK in scrobbleHook.defaultSuites)

        assertEquals(3, PluginTestLayer.entries.size)
        assertEquals(5, PluginHookAvailability.entries.size)
        assertEquals(12, PluginTestRootCauseCategory.entries.size)
        assertEquals(9, PluginTestSuiteId.entries.size)
        assertEquals(5, PluginTestRunStatus.entries.size)
        assertEquals(5, PluginTestStepStatus.entries.size)
    }

    @Test
    fun `classifyCapabilities derives availability strictly from actual exported hooks`() {
        val entries = PluginTestHookCatalog.classifyCapabilities(
            pluginKind = PluginKind.PRIMARY,
            exportedHooks = setOf(
                "search",
                "getMediaSource",
                "createPlaylist",
                "qrAuth.createQr",
                "getUserPlaylists",
            ),
            grantedScopeWireNames = setOf("plugin_test_read"),
            authLoggedIn = false,
            hasSeedData = false,
        ).associateBy { it.hookName }

        assertEquals(PluginHookAvailability.AUTO_SUPPORTED, entries["search"]?.availability)
        assertEquals(PluginHookAvailability.REQUIRES_SEED_DATA, entries["getMediaSource"]?.availability)
        assertEquals(PluginHookAvailability.REQUIRES_EXTRA_SCOPE, entries["createPlaylist"]?.availability)
        assertEquals(PluginHookAvailability.REQUIRES_HUMAN_INTERACTION, entries["qrAuth.createQr"]?.availability)
        assertEquals(PluginHookAvailability.REQUIRES_HUMAN_INTERACTION, entries["getUserPlaylists"]?.availability)
        // Unexported hook is strictly unsupported_with_reason (never inferred from coarse capabilities).
        assertEquals(PluginHookAvailability.UNSUPPORTED_WITH_REASON, entries["getLyric"]?.availability)
        assertFalse(entries["getLyric"]!!.exported)
    }

    @Test
    fun `classifyRootCause maps all eleven categories and falls back to unverified_root_cause`() {
        assertEquals(PluginTestRootCauseCategory.MANIFEST_ERROR, PluginTestHookCatalog.classifyRootCause(failedStage = "manifest_validation"))
        assertEquals(PluginTestRootCauseCategory.JS_SYNTAX_OR_RUNTIME_ERROR, PluginTestHookCatalog.classifyRootCause(businessErrorCode = PluginErrorCode.SCRIPT_ERROR.name))
        assertEquals(PluginTestRootCauseCategory.HOOK_IMPLEMENTATION_ERROR, PluginTestHookCatalog.classifyRootCause(businessErrorCode = PluginErrorCode.UNAVAILABLE.name))
        assertEquals(PluginTestRootCauseCategory.UPSTREAM_PLATFORM_ERROR, PluginTestHookCatalog.classifyRootCause(httpStatus = 502))
        assertEquals(PluginTestRootCauseCategory.AUTH_EXPIRED_OR_MISSING, PluginTestHookCatalog.classifyRootCause(businessErrorCode = PluginErrorCode.AUTH_EXPIRED.name))
        assertEquals(PluginTestRootCauseCategory.RATE_LIMITED, PluginTestHookCatalog.classifyRootCause(httpStatus = 429))
        assertEquals(PluginTestRootCauseCategory.CONTRACT_MISMATCH, PluginTestHookCatalog.classifyRootCause(contractChecksFailed = true))
        assertEquals(PluginTestRootCauseCategory.HOST_PARSE_FAILURE, PluginTestHookCatalog.classifyRootCause(hostParseFailed = true))
        assertEquals(PluginTestRootCauseCategory.STALE_CACHE_INTERFERENCE, PluginTestHookCatalog.classifyRootCause(staleCacheDetected = true))
        assertEquals(PluginTestRootCauseCategory.PLAYBACK_ENGINE_ERROR, PluginTestHookCatalog.classifyRootCause(playbackEngineFailed = true))
        assertEquals(PluginTestRootCauseCategory.UI_OR_DATA_INCONSISTENCY, PluginTestHookCatalog.classifyRootCause(uiInconsistencyDetected = true))
        assertEquals(PluginTestRootCauseCategory.UNVERIFIED_ROOT_CAUSE, PluginTestHookCatalog.classifyRootCause())
    }

    @Test
    fun `sanitizer redacts cookies tokens userVariables sourcePayloadJson and drm keys in reports`() {
        val report = PluginTestRunReport(
            requestId = "req-1",
            runId = "ptf_1",
            pluginId = "mf_demo",
            status = PluginTestRunStatus.FAILED,
            startedAtEpochMs = 1_000L,
            finishedAtEpochMs = 2_000L,
            steps = listOf(
                PluginTestStepReport(
                    requestId = "req-1",
                    runId = "ptf_1",
                    stepId = "step_1",
                    caseId = "runtime.hook.search",
                    hookName = "search",
                    layer = PluginTestLayer.RUNTIME,
                    status = PluginTestStepStatus.FAILED,
                    pluginId = "mf_demo",
                    sanitizedParams = mapOf(
                        "query" to "Miles Davis",
                        "cookie" to "MUSIC_U=super_secret_cookie_val",
                        "userVariables" to "{\"apiSecret\":\"top_secret\"}",
                        "sourcePayloadJson" to "{\"rawTrackToken\":\"opaque_secret\"}",
                        "drmKey" to "deadbeef1234",
                    ),
                    actual = "Authorization: Bearer super_secret_bearer_token_999 \"sourcePayloadJson\":\"opaque_secret_blob\"",
                    networkError = "https://api.example.com/v1?token=secret_query_token&q=ok",
                ),
            ),
        ).sanitized()

        val serialized = json.encodeToString(report)
        assertFalse(serialized.contains("super_secret_cookie_val"))
        assertFalse(serialized.contains("top_secret"))
        assertFalse(serialized.contains("opaque_secret"))
        assertFalse(serialized.contains("deadbeef1234"))
        assertFalse(serialized.contains("super_secret_bearer_token_999"))
        assertFalse(serialized.contains("secret_query_token"))
        assertTrue(serialized.contains("Miles Davis"))

        val roundTripped = json.decodeFromString<PluginTestRunReport>(serialized)
        assertEquals("ptf_1", roundTripped.runId)
        assertEquals(PluginTestRunStatus.FAILED, roundTripped.status)

        val preview = PluginTestEntityRefPreview(
            ref = "ref_1",
            type = "song",
            entityId = "https://cdn.example.com/track/1?token=secret_tok Cookie: sid=secret_ck",
        ).sanitized()
        assertFalse(preview.entityId.contains("https://"))
        assertFalse(preview.entityId.contains("secret_tok"))
        assertFalse(preview.entityId.contains("secret_ck"))
        assertTrue(preview.entityId.contains("[REDACTED_URL]"))
    }

    @Test
    fun `declarative test plan round trips cleanly through kotlinx serialization`() {
        val plan = PluginDeclarativeTestPlan(
            planId = "chain-01",
            pluginId = "mf_demo",
            description = "Chained search to lyric check",
            steps = listOf(
                PluginDeclarativeTestStep(
                    stepId = "s1",
                    caseId = "runtime.hook.search",
                    layer = PluginTestLayer.RUNTIME,
                    params = mapOf("query" to "Nocturne"),
                    outputRefAlias = "first_song",
                    assertions = listOf(PluginDeclarativeTestAssertion("entityCount", "gte", "1")),
                ),
                PluginDeclarativeTestStep(
                    stepId = "s2",
                    caseId = "runtime.hook.getLyric",
                    inputRefBindings = mapOf("entityRef" to "first_song"),
                ),
            ),
        )
        val decoded = json.decodeFromString<PluginDeclarativeTestPlan>(json.encodeToString(plan))
        assertEquals(plan, decoded)
    }
}
