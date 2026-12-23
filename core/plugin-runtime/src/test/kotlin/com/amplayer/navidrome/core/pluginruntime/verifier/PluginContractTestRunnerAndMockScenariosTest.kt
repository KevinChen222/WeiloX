package com.amplayer.navidrome.core.pluginruntime.verifier

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.pluginruntime.adapter.MusicFreePluginAdapter
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpRequest
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpResponse
import com.amplayer.navidrome.core.pluginruntime.sandbox.InProcessQuickJsEngine
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginWatchdogLimits
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginWatchdogTimeoutException
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginSearchType
import com.amplayer.navidrome.core.source.PluginSourceException
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestHookCatalog
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestLayer
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestRootCauseCategory
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestRunReport
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestRunStatus
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestStepReport
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestStepStatus
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Offline JVM contract runner and dedicated mock plugin scenario tests covering:
 * - 49/49 primary hook verification on `docs/plugin-sdk/demo-plugin-pkg`
 * - Shared `:core:source` `PluginTestRunReport` JSON serialization round-trip
 * - Field/contract mismatch, timeout, rate limit (with retryAfterMs & unknownRecovery),
 *   unauthenticated errors, partial hook export classification, same-version hot reload,
 *   chained entity flow with `sourcePayloadJson` passthrough, and legacy `.js` compatibility.
 */
class PluginContractTestRunnerAndMockScenariosTest {

    private val offlineProxy = object : PluginHttpProxy {
        override suspend fun execute(request: PluginHttpRequest): PluginHttpResponse =
            PluginHttpResponse(status = 0, url = request.url, error = "Offline mock proxy")

        override fun cancelRequest(requestId: String) = Unit
        override fun cancelPlugin(pluginId: String) = Unit
        override fun cancelAll() = Unit
    }

    private val json = Json { ignoreUnknownKeys = true }

    private fun resolveDemoPkgDir(): File {
        var dir = File(System.getProperty("user.dir") ?: ".").canonicalFile
        repeat(5) {
            val candidate = File(dir, "docs/plugin-sdk/demo-plugin-pkg")
            if (candidate.isDirectory) return candidate
            dir = dir.parentFile ?: return candidate
        }
        error("Unable to locate docs/plugin-sdk/demo-plugin-pkg")
    }

    @Test
    fun `demo-plugin-pkg passes offline contract test with all 49 primary hooks and shared JSON schema`() {
        val demoDir = resolveDemoPkgDir()
        val report = PluginContractTestRunner.runDirectory(demoDir)

        assertEquals(PluginTestRunStatus.SUCCEEDED, report.status)
        assertEquals(0, report.failedSteps)
        assertEquals(0, report.skippedSteps)
        assertEquals("weilox_sdk_modular_demo", report.pluginId)
        assertTrue(report.layerSummaries.any { it.layer == PluginTestLayer.CONTRACT })

        val passedHookNames = report.steps
            .filter { it.hookName != null && it.status == PluginTestStepStatus.PASSED }
            .mapNotNull { it.hookName }
            .toSet()
        val expected49 = PluginTestHookCatalog.PRIMARY_HOOKS.map { it.hookName }.toSet()
        assertEquals(49, expected49.size)
        assertEquals(expected49, passedHookNames)

        val encoded = PluginContractTestRunner.encodeReportJson(report, pretty = true)
        val decoded = json.decodeFromString(PluginTestRunReport.serializer(), encoded)
        assertEquals(report.pluginId, decoded.pluginId)
        assertEquals(report.totalSteps, decoded.totalSteps)
        assertEquals(report.passedSteps, decoded.passedSteps)
        assertEquals(report.contentSha256, decoded.contentSha256)

        val cliParsed = PluginContractTestCli.parseArgs(
            arrayOf(demoDir.absolutePath, "--host-version", "2.0.51", "--lang", "en", "--output-report", "/tmp/r.json", "--json"),
        )
        assertNotNull(cliParsed)
        assertEquals("2.0.51", cliParsed!!.hostVersion)
        assertEquals("/tmp/r.json", cliParsed.outputReportPath)
        assertTrue(cliParsed.jsonOutput)
    }

    @Test
    fun `contract runner detects invalid manifest specs and incompatible minHostVersion`() {
        val badExtensionScript = """
            module.exports = {
              platform: "BrokenSpecMock",
              version: "1.0.0",
              minHostVersion: "99.0.0",
              librarySections: [
                { id: "bad_sec", title: "Bad", itemType: "unsupported_type" }
              ],
              async search() { return { isEnd: true, data: [] }; }
            };
        """.trimIndent()

        val report = PluginContractTestRunner.runSource(badExtensionScript, hostVersion = "2.0.51")
        assertEquals(PluginTestRunStatus.FAILED, report.status)
        assertTrue(report.failedSteps >= 2)
        val manifestStep = report.steps.first { it.caseId == "contract.manifest.validate" }
        assertEquals(PluginTestStepStatus.FAILED, manifestStep.status)
        assertEquals(PluginTestRootCauseCategory.MANIFEST_ERROR, manifestStep.rootCauseCategory)
        val versionStep = report.steps.first { it.caseId == "contract.compatibility.min_host_version" }
        assertEquals(PluginTestStepStatus.FAILED, versionStep.status)
        assertEquals(PluginTestRootCauseCategory.MANIFEST_ERROR, versionStep.rootCauseCategory)
    }

    @Test
    fun `partial hooks classification uses actual exports instead of shared SourceCapabilities booleans`() {
        val partialScript = """
            module.exports = {
              platform: "PartialHooksMock",
              version: "1.0.0",
              async getUserLikedSongIds() { return { ids: ["s1"] }; },
              async addSongsToPlaylist() { return { ok: true }; },
              async importMusicItem() { return { id: "s1", title: "T", artist: "A" }; },
              async getPlayQueue() { return { entries: [] }; }
            };
        """.trimIndent()

        val report = PluginContractTestRunner.runSource(partialScript)
        assertEquals(PluginTestRunStatus.SUCCEEDED, report.status)

        fun stepStatus(hookName: String): PluginTestStepReport =
            report.steps.first { it.hookName == hookName }

        assertEquals(PluginTestStepStatus.PASSED, stepStatus("getUserLikedSongIds").status)
        assertEquals(PluginTestStepStatus.SKIPPED, stepStatus("getUserLikedSongs").status)
        assertTrue(stepStatus("getUserLikedSongs").skipReason.orEmpty().contains("unsupported_with_reason"))

        assertEquals(PluginTestStepStatus.PASSED, stepStatus("addSongsToPlaylist").status)
        assertEquals(PluginTestStepStatus.SKIPPED, stepStatus("removeSongsFromPlaylist").status)

        assertEquals(PluginTestStepStatus.PASSED, stepStatus("importMusicItem").status)
        assertEquals(PluginTestStepStatus.SKIPPED, stepStatus("importMusicSheet").status)

        assertEquals(PluginTestStepStatus.PASSED, stepStatus("getPlayQueue").status)
        assertEquals(PluginTestStepStatus.SKIPPED, stepStatus("savePlayQueue").status)
    }

    @Test
    fun `same-version hot reload produces distinct contentSha256 for identical pluginId and version`() {
        val v1 = """
            module.exports = {
              platform: "HotReloadMock",
              version: "1.0.0",
              async search() { return { isEnd: true, data: [{ id: "1", title: "V1", artist: "A" }] }; }
            };
        """.trimIndent()
        val v1Updated = """
            module.exports = {
              platform: "HotReloadMock",
              version: "1.0.0",
              async search() { return { isEnd: true, data: [{ id: "1", title: "V1-patched", artist: "A" }] }; }
            };
        """.trimIndent()

        val report1 = PluginContractTestRunner.runSource(v1)
        val report2 = PluginContractTestRunner.runSource(v1Updated)

        assertEquals(PluginTestRunStatus.SUCCEEDED, report1.status)
        assertEquals(PluginTestRunStatus.SUCCEEDED, report2.status)
        assertEquals(report1.pluginId, report2.pluginId)
        assertEquals("1.0.0", report1.pluginVersion)
        assertEquals("1.0.0", report2.pluginVersion)
        assertNotEquals(report1.contentSha256, report2.contentSha256)
    }

    @Test
    fun `legacy single-file JS plugin with minimal fields passes contract cleanly`() {
        val legacyJs = """
            module.exports = {
              platform: "LegacyMinimalJs",
              async search(query, page, type) {
                return { isEnd: true, data: [{ id: "leg-1", title: "Legacy Song", artist: "Old Artist" }] };
              },
              async getMediaSource(item, quality) {
                return { url: "https://cdn.example.com/legacy/" + item.id + ".mp3" };
              }
            };
        """.trimIndent()

        val report = PluginContractTestRunner.runSource(legacyJs)
        assertEquals(PluginTestRunStatus.SUCCEEDED, report.status)
        assertEquals(0, report.failedSteps)
        assertEquals(PluginTestStepStatus.PASSED, report.steps.first { it.hookName == "search" }.status)
        assertEquals(PluginTestStepStatus.PASSED, report.steps.first { it.hookName == "getMediaSource" }.status)
        assertEquals(PluginTestStepStatus.SKIPPED, report.steps.first { it.hookName == "getLyric" }.status)
        assertTrue(report.steps.first { it.hookName == "getLyric" }.skipReason.orEmpty().contains("unsupported_with_reason"))
    }

    @Test
    fun `mock runtime scenarios classify field mismatch, timeout, rate limit, and auth errors accurately`() =
        runBlocking {
            val engine = InProcessQuickJsEngine(offlineProxy)
            try {
                val adapter = MusicFreePluginAdapter(
                    jsEngine = engine,
                    limits = PluginWatchdogLimits(singleCallTimeoutMs = 250L),
                )
                val serverId = ServerId("plugin:mock_scenarios")
                val script = """
                    function makeErr(code, msg, extras) {
                      const e = new Error(msg);
                      e.code = code;
                      if (extras) Object.assign(e, extras);
                      return e;
                    }
                    module.exports = {
                      platform: "MockScenarios",
                      version: "1.0.0",
                      async search(query) {
                        if (query === "timeout") {
                          while (true) {}
                        }
                        if (query === "rate_limit_retry") {
                          throw makeErr("RATE_LIMITED", "Too many requests", { httpStatus: 429, retryAfterMs: 15000 });
                        }
                        if (query === "rate_limit_unknown") {
                          throw makeErr("RATE_LIMITED", "Cooldown unknown", { httpStatus: 429, unknownRecovery: true });
                        }
                        if (query === "auth_required") {
                          throw makeErr("AUTH_REQUIRED", "Sign in required", { httpStatus: 401 });
                        }
                        if (query === "auth_expired") {
                          throw makeErr("AUTH_EXPIRED", "Session expired", { httpStatus: 401 });
                        }
                        return { isEnd: true, data: [{ id: "s_bad", title: "Bad Stream", artist: "A" }] };
                      },
                      async getMediaSource(song) {
                        if (song.id === "s_bad") {
                          return { mimeType: "audio/mpeg" }; // missing required url field
                        }
                        return { url: "https://cdn.example.com/ok.mp3" };
                      }
                    };
                """.trimIndent()

                // 1. Field/contract mismatch: getMediaSource omits required url -> null
                val searchRes = adapter.search("mock_scenarios", serverId, script, emptyMap(), "ok", PluginSearchType.SONG, 1)
                val badStream = adapter.getMediaSource("mock_scenarios", script, emptyMap(), searchRes.songs.first(), AudioQualityTier.HIGH)
                assertNull(badStream)

                // 2. Timeout
                try {
                    adapter.search("mock_scenarios", serverId, script, emptyMap(), "timeout", PluginSearchType.SONG, 1)
                    fail("Expected TIMEOUT exception")
                } catch (e: PluginWatchdogTimeoutException) {
                    assertEquals("WATCHDOG_SINGLE_CALL_TIMEOUT", e.errorCode)
                    assertTrue(e.isSingleCallLimit)
                }

                // 3a. Rate limit with explicit retryAfterMs
                try {
                    adapter.search("mock_scenarios", serverId, script, emptyMap(), "rate_limit_retry", PluginSearchType.SONG, 1)
                    fail("Expected RATE_LIMITED exception")
                } catch (e: PluginSourceException) {
                    assertEquals(PluginErrorCode.RATE_LIMITED, e.code)
                    assertEquals(429, e.httpStatus)
                    assertEquals(15_000L, e.retryAfterMs)
                    assertFalse(e.unknownRecovery)
                }

                // 3b. Rate limit with unknownRecovery = true
                try {
                    adapter.search("mock_scenarios", serverId, script, emptyMap(), "rate_limit_unknown", PluginSearchType.SONG, 1)
                    fail("Expected RATE_LIMITED unknownRecovery exception")
                } catch (e: PluginSourceException) {
                    assertEquals(PluginErrorCode.RATE_LIMITED, e.code)
                    assertTrue(e.unknownRecovery)
                }

                // 4a. Unauthenticated (AUTH_REQUIRED)
                try {
                    adapter.search("mock_scenarios", serverId, script, emptyMap(), "auth_required", PluginSearchType.SONG, 1)
                    fail("Expected AUTH_REQUIRED exception")
                } catch (e: PluginSourceException) {
                    assertEquals(PluginErrorCode.AUTH_REQUIRED, e.code)
                }

                // 4b. Unauthenticated (AUTH_EXPIRED)
                try {
                    adapter.search("mock_scenarios", serverId, script, emptyMap(), "auth_expired", PluginSearchType.SONG, 1)
                    fail("Expected AUTH_EXPIRED exception")
                } catch (e: PluginSourceException) {
                    assertEquals(PluginErrorCode.AUTH_EXPIRED, e.code)
                }
            } finally {
                engine.close()
            }
        }

    @Test
    fun `chained entity flow preserves opaque sourcePayloadJson across artist, album, song, lyric, and mediaSource`() =
        runBlocking {
            val engine = InProcessQuickJsEngine(offlineProxy)
            try {
                val adapter = MusicFreePluginAdapter(jsEngine = engine)
                val serverId = ServerId("plugin:chained_mock")
                val script = """
                    module.exports = {
                      platform: "ChainedMock",
                      version: "1.0.0",
                      async search(query, page, type) {
                        if (type === "artist") {
                          return { isEnd: true, data: [{ id: "ar_1", name: "Chain Artist", artistToken: "tok_ar_1" }] };
                        }
                        return { isEnd: true, data: [] };
                      },
                      async getArtistWorks(artist, page, type) {
                        if (artist.artistToken !== "tok_ar_1") throw new Error("Missing artistToken payload");
                        return { isEnd: true, data: [{ id: "al_1", title: "Chain Album", artist: artist.name, albumToken: "tok_al_1" }] };
                      },
                      async getAlbumInfo(album, page) {
                        if (album.albumToken !== "tok_al_1") throw new Error("Missing albumToken payload");
                        return {
                          isEnd: true,
                          albumItem: album,
                          musicList: [{ id: "tr_1", title: "Chain Track", artist: album.artist, mediaKey: "mk_chain_99" }]
                        };
                      },
                      async getLyric(song) {
                        if (song.mediaKey !== "mk_chain_99") throw new Error("Missing mediaKey in getLyric");
                        return { rawLrc: "[00:01.00]Chained lyric for " + song.mediaKey };
                      },
                      async getMediaSource(song, quality) {
                        if (song.mediaKey !== "mk_chain_99") throw new Error("Missing mediaKey in getMediaSource");
                        return { url: "https://cdn.example.com/chained/" + song.mediaKey + ".flac", quality: "lossless" };
                      }
                    };
                """.trimIndent()

                val artists = adapter.search("chained_mock", serverId, script, emptyMap(), "Chain", PluginSearchType.ARTIST, 1).artists
                assertEquals(1, artists.size)

                val albums = adapter.getArtistAlbums("chained_mock", serverId, script, emptyMap(), artists.first(), 1).items
                assertEquals(1, albums.size)

                val songs = adapter.getAlbumInfo("chained_mock", serverId, script, emptyMap(), albums.first(), 1).page.items
                assertEquals(1, songs.size)

                val lyric = adapter.getLyric("chained_mock", script, emptyMap(), songs.first())
                assertNotNull(lyric)
                assertTrue(lyric!!.rawLrc!!.contains("mk_chain_99"))

                val stream = adapter.getMediaSource("chained_mock", script, emptyMap(), songs.first(), AudioQualityTier.LOSSLESS)
                assertNotNull(stream)
                assertEquals("https://cdn.example.com/chained/mk_chain_99.flac", stream!!.uri)
            } finally {
                engine.close()
            }
        }
}
