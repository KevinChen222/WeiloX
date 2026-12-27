package com.amplayer.navidrome.scrobble

import com.amplayer.navidrome.automation.AppAutomationStateProvider
import com.amplayer.navidrome.automation.diagnostics.ScrobbleDiagnosticsSource
import com.amplayer.navidrome.automation.plugintest.AppPluginTestAccountAndMutationHooks
import com.amplayer.navidrome.backup.AmPlayerBackupPayload
import com.amplayer.navidrome.backup.BackupManager
import com.amplayer.navidrome.backup.V2ExportAssessment
import com.amplayer.navidrome.backup.restoredPlaybackSettings
import com.amplayer.navidrome.core.automation.plugintest.PluginTestCachedEntity
import com.amplayer.navidrome.core.automation.plugintest.PluginTestHookExecutionRequest
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.playback.sync.ActiveScrobbleSessionSnapshot
import com.amplayer.navidrome.core.playback.sync.ScrobbleDiagnostics
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.MusicSource
import com.amplayer.navidrome.core.source.PluginAuthState
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.PluginScrobblePolicy
import com.amplayer.navidrome.core.source.PluginScrobbleRequest
import com.amplayer.navidrome.core.source.PluginSourceException
import com.amplayer.navidrome.core.source.PluginTrafficBudgetTracker
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.ScrobbleEndReason
import com.amplayer.navidrome.core.source.ScrobbleEventType
import com.amplayer.navidrome.core.source.ScrobbleMediaType
import com.amplayer.navidrome.core.source.ScrobbleSourceType
import com.amplayer.navidrome.core.source.ScrobbleSubmissionTiming
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestEntityKind
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestLayer
import com.amplayer.navidrome.ui.plugin.PluginDiagnosticLogExporter
import com.amplayer.navidrome.ui.plugin.TARGET_PLUGIN_SCROBBLE_STATUS
import com.amplayer.navidrome.ui.plugin.TARGET_PLUGIN_SCROBBLE_SYNC
import com.amplayer.navidrome.ui.server.ServersAndOnboardingAutomationContributor
import com.amplayer.navidrome.ui.settings.SettingsAutomationContributor
import com.amplayer.navidrome.ui.settings.TARGET_SCROBBLE_HISTORY_SYNC
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ScrobbleBackupDiagnosticsAndAutomationTest {

    @Before
    fun setUp() {
        DiagnosticsGate.reset()
    }

    @After
    fun tearDown() {
        DiagnosticsGate.reset()
    }

    @Test
    fun `Backup v6 round-trips scrobble privacy toggles, preserves legacy defaults, and strips on v2 downgrade`() {
        val defaults = PlaybackSettings()
        assertTrue(defaults.scrobbleHistorySyncEnabled)
        assertTrue(defaults.disabledScrobbleServerIds.isEmpty())

        // Legacy backup with null scrobble fields preserves current device choice.
        val current = PlaybackSettings(
            scrobbleHistorySyncEnabled = false,
            disabledScrobbleServerIds = setOf("plugin:demo@1"),
        )
        val legacyRestored = restoredPlaybackSettings(current, AmPlayerBackupPayload())
        assertFalse(legacyRestored.scrobbleHistorySyncEnabled)
        assertEquals(setOf("plugin:demo@1"), legacyRestored.disabledScrobbleServerIds)

        // Backup v6 explicit export -> decode -> restore round-trips cleanly.
        val v6 = AmPlayerBackupPayload(
            scrobbleHistorySyncEnabled = false,
            disabledScrobbleServerIds = listOf("plugin:demo@1", "plugin:weilox.navidrome@home"),
        )
        val decoded = BackupManager.decode(BackupManager.encode(v6)).getOrThrow()
        val restored = restoredPlaybackSettings(defaults, decoded)
        assertFalse(restored.scrobbleHistorySyncEnabled)
        assertEquals(setOf("plugin:demo@1", "plugin:weilox.navidrome@home"), restored.disabledScrobbleServerIds)

        // V2 export strips optional v6 scrobble fields losslessly.
        val v2 = BackupManager.assessV2Export(v6) as V2ExportAssessment.Lossless
        assertNull(v2.payload.scrobbleHistorySyncEnabled)
        assertNull(v2.payload.disabledScrobbleServerIds)
    }

    @Test
    fun `automation contributors register global and per-plugin scrobble targets and state provider emits extra`() {
        val settingsTargets = SettingsAutomationContributor().targets().associateBy { it.id }
        val globalToggle = settingsTargets[TARGET_SCROBBLE_HISTORY_SYNC]
        assertNotNull(globalToggle)
        assertEquals("switch", globalToggle!!.type)
        assertTrue("settings.playback_audio" in globalToggle.supportedVia)

        val settingsEdges = SettingsAutomationContributor().edges()
        assertTrue(settingsEdges.any { it.nodeId == TARGET_SCROBBLE_HISTORY_SYNC && it.parentId == "settings.playback_audio" })

        val serverTargets = ServersAndOnboardingAutomationContributor().targets().associateBy { it.id }
        val pluginToggle = serverTargets[TARGET_PLUGIN_SCROBBLE_SYNC]
        assertNotNull(pluginToggle)
        assertEquals("switch", pluginToggle!!.type)
        val pluginStatus = serverTargets[TARGET_PLUGIN_SCROBBLE_STATUS]
        assertNotNull(pluginStatus)
        assertEquals("custom", pluginStatus!!.type)
        assertEquals(listOf("read"), pluginStatus.supportedActions)

        val stateProvider = AppAutomationStateProvider(
            activeServerIdProvider = { ServerId.forPlugin("demo@1") },
            sessionEpochProvider = { 1L },
            playbackStateProvider = { PlaybackUiState() },
            currentRouteProvider = { "settings.playback_audio" },
            scrobbleGlobalSyncEnabledProvider = { false },
        )
        val snapshot = stateProvider.currentHostState()
        assertEquals("false", snapshot.extras[AppAutomationStateProvider.EXTRA_SCROBBLE_HISTORY_SYNC_ENABLED])
    }

    @Test
    fun `ScrobbleDiagnosticsSource and PluginDiagnosticLogExporter surface redacted toggles, pending counts, and failure state`() =
        runTest {
            val serverId = ServerId.forPlugin("demo.streaming@main")
            val settings = PlaybackSettings(
                scrobbleHistorySyncEnabled = true,
                disabledScrobbleServerIds = setOf("plugin:other@1"),
            )
            val diag = ScrobbleDiagnostics()
            diag.queued(serverId)
            diag.paused(
                serverId = serverId,
                items = 2,
                error = PluginSourceException(
                    code = PluginErrorCode.RATE_LIMITED,
                    message = "429 secret url https://api.example/token=abc",
                    httpStatus = 429,
                ),
                isAuthPause = false,
                cooldownUntilElapsedMs = 90_000L,
            )

            val source = ScrobbleDiagnosticsSource(
                settingsProvider = { settings },
                snapshotsProvider = diag::allSnapshots,
                pendingCountProvider = { id -> if (id == serverId) 7 else 0 },
            )

            // Gate OFF -> active=false, empty servers list.
            val inactive = Json.parseToJsonElement(source.collectSnapshotJson("corr-1", 4096)).jsonObject
            assertFalse(inactive["active"]!!.jsonPrimitive.boolean)
            assertTrue(inactive["servers"]!!.jsonArray.isEmpty())

            // Gate ON -> surfaces redacted pending count and lastFailureCode without URLs or messages!
            DiagnosticsGate.enable(DiagnosticsGate.BIT_PLAYBACK)
            val rawJson = source.collectSnapshotJson("corr-2", 4096)
            assertFalse("Must never leak raw URLs/tokens", rawJson.contains("token=abc"))
            val parsed = Json.parseToJsonElement(rawJson).jsonObject
            assertTrue(parsed["active"]!!.jsonPrimitive.boolean)
            assertTrue(parsed["globalSyncEnabled"]!!.jsonPrimitive.boolean)
            assertEquals(1, parsed["disabledServerCount"]!!.jsonPrimitive.int)
            val serverEntry = parsed["servers"]!!.jsonArray
                .map { it.jsonObject }
                .first { it["serverId"]!!.jsonPrimitive.content == serverId.value }
            assertEquals(7, serverEntry["pendingQueueCount"]!!.jsonPrimitive.int)
            assertEquals("RATE_LIMITED", serverEntry["lastFailureCode"]!!.jsonPrimitive.content)
            assertTrue(serverEntry["isCoolingDown"]!!.jsonPrimitive.boolean)

            // PluginDiagnosticLogExporter formats redacted [Scrobble Sync] section.
            val plugin = InstalledPlugin(
                pluginId = "demo.streaming@main",
                packageId = "demo.streaming",
                instanceId = "main",
                name = "Demo Streaming",
                kind = PluginKind.PRIMARY,
                capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(supportsScrobble = true),
                scrobblePolicy = PluginScrobblePolicy(
                    submissionTiming = ScrobbleSubmissionTiming.TRACK_END,
                    maxBatchSize = 20,
                    supportsPodcastProgress = true,
                    podcastProgressIntervalSec = 45,
                ),
            )
            val section = PluginDiagnosticLogExporter.formatScrobbleDiagnosticsSection(
                plugin = plugin,
                settings = settings,
                diagnostics = diag,
                pendingCountProvider = { 7 },
            )
            assertTrue(section.contains("globalSyncEnabled=true"))
            assertTrue(section.contains("pluginSyncEnabled=true"))
            assertTrue(section.contains("timing:track_end"))
            assertTrue(section.contains("pendingQueueCount=7"))
            assertTrue(section.contains("lastFailureCode:RATE_LIMITED"))
            assertFalse(section.contains("token=abc"))
        }

    @Test
    fun `ScrobbleDiagnosticsSource enumerates all installed scrobble sources with policy, auth, outcome, and redacted active session`() =
        runTest {
            val activeServerId = ServerId.forPlugin("alpha.music@main")
            val idleServerId = ServerId.forPlugin("beta.music@main")
            val nonScrobbleServerId = ServerId.forPlugin("gamma.plain@main")
            val disabledServerId = ServerId.forPlugin("delta.disabled@main")

            val installedPlugins = listOf(
                InstalledPlugin(
                    pluginId = "alpha.music@main",
                    name = "Alpha Music",
                    kind = PluginKind.PRIMARY,
                    capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(
                        supportsScrobble = true,
                        supportsUserAuth = true,
                    ),
                    authState = PluginAuthState(loggedIn = true),
                    scrobblePolicy = PluginScrobblePolicy(
                        supportsNowPlaying = true,
                        submissionTiming = ScrobbleSubmissionTiming.TRACK_END,
                        minListenSeconds = 45,
                        minListenRatio = 0.6,
                        maxBatchSize = 20,
                    ),
                ),
                InstalledPlugin(
                    pluginId = "beta.music@main",
                    name = "Beta Music",
                    kind = PluginKind.PRIMARY,
                    capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(
                        supportsScrobble = true,
                        supportsUserAuth = true,
                    ),
                    authState = PluginAuthState(loggedIn = false),
                    scrobblePolicy = PluginScrobblePolicy(
                        supportsNowPlaying = false,
                        submissionTiming = ScrobbleSubmissionTiming.THRESHOLD,
                        minListenSeconds = 30,
                        minListenRatio = 0.5,
                        maxBatchSize = 10,
                    ),
                ),
                InstalledPlugin(
                    pluginId = "gamma.plain@main",
                    name = "Gamma Plain",
                    kind = PluginKind.PRIMARY,
                    capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(supportsScrobble = false),
                ),
                InstalledPlugin(
                    pluginId = "delta.disabled@main",
                    name = "Delta Disabled",
                    kind = PluginKind.PRIMARY,
                    capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(
                        supportsScrobble = true,
                        supportsUserAuth = false,
                    ),
                ),
            )

            val diag = ScrobbleDiagnostics()
            diag.recordServerDelivered(activeServerId, items = 3)
            diag.retained(
                items = 1,
                error = PluginSourceException(
                    code = PluginErrorCode.NETWORK,
                    message = "https://secret.example/scrobble?cookie=xyz&title=SecretSong",
                ),
                serverId = disabledServerId,
            )

            val settings = PlaybackSettings(
                scrobbleHistorySyncEnabled = true,
                disabledScrobbleServerIds = setOf(disabledServerId.value),
            )
            val source = ScrobbleDiagnosticsSource(
                settingsProvider = { settings },
                snapshotsProvider = diag::allSnapshots,
                pendingCountProvider = { id -> if (id == disabledServerId) 2 else 0 },
                installedPluginsProvider = { installedPlugins },
                activeSessionProvider = {
                    ActiveScrobbleSessionSnapshot(
                        hasActiveSession = true,
                        serverId = activeServerId,
                        accumulatedListenMs = 38_000L,
                        thresholdMs = 60_000L,
                        submissionTriggered = false,
                        submissionTiming = ScrobbleSubmissionTiming.TRACK_END.wireKey,
                    )
                },
            )

            // Gate OFF -> servers empty and activeSession.hasActiveSession == false.
            val gatedOff = Json.parseToJsonElement(source.collectSnapshotJson("corr-off", 4096)).jsonObject
            assertFalse(gatedOff["active"]!!.jsonPrimitive.boolean)
            assertTrue(gatedOff["servers"]!!.jsonArray.isEmpty())
            assertFalse(gatedOff["activeSession"]!!.jsonObject["hasActiveSession"]!!.jsonPrimitive.boolean)

            // Gate ON -> enumerates alpha, beta (even with zero snapshot events!), delta; excludes non-scrobble gamma.
            DiagnosticsGate.enable(DiagnosticsGate.BIT_PLAYBACK)
            val rawJson = source.collectSnapshotJson("corr-on", 4096)
            assertFalse(rawJson.contains("cookie=xyz"))
            assertFalse(rawJson.contains("SecretSong"))
            assertFalse(rawJson.contains("https://"))

            val parsed = Json.parseToJsonElement(rawJson).jsonObject
            val servers = parsed["servers"]!!.jsonArray.associateBy { it.jsonObject["serverId"]!!.jsonPrimitive.content }
            assertEquals(setOf(activeServerId.value, idleServerId.value, disabledServerId.value), servers.keys)
            assertFalse(nonScrobbleServerId.value in servers)

            val alpha = servers[activeServerId.value]!!.jsonObject
            assertTrue(alpha["supportsScrobble"]!!.jsonPrimitive.boolean)
            assertTrue(alpha["isAuthenticated"]!!.jsonPrimitive.boolean)
            assertTrue(alpha["serverSyncEnabled"]!!.jsonPrimitive.boolean)
            assertEquals("ok", alpha["lastOutcome"]!!.jsonPrimitive.content)
            assertNull(alpha["lastFailureCode"])
            assertEquals(3L, alpha["deliveredItemsCount"]!!.jsonPrimitive.long)
            val alphaPolicy = alpha["policySummary"]!!.jsonObject
            assertEquals("track_end", alphaPolicy["timing"]!!.jsonPrimitive.content)
            assertTrue(alphaPolicy["supportsNowPlaying"]!!.jsonPrimitive.boolean)
            assertEquals(45, alphaPolicy["minListenSec"]!!.jsonPrimitive.int)
            assertEquals(0.6, alphaPolicy["minListenRatio"]!!.jsonPrimitive.double, 0.0001)
            assertEquals(20, alphaPolicy["maxBatchSize"]!!.jsonPrimitive.int)

            val beta = servers[idleServerId.value]!!.jsonObject
            assertTrue(beta["supportsScrobble"]!!.jsonPrimitive.boolean)
            assertFalse(beta["isAuthenticated"]!!.jsonPrimitive.boolean)
            assertEquals("threshold", beta["policySummary"]!!.jsonObject["timing"]!!.jsonPrimitive.content)
            assertFalse(beta["policySummary"]!!.jsonObject["supportsNowPlaying"]!!.jsonPrimitive.boolean)
            assertNull(beta["lastOutcome"])

            val delta = servers[disabledServerId.value]!!.jsonObject
            assertTrue(delta["supportsScrobble"]!!.jsonPrimitive.boolean)
            assertTrue(delta["isAuthenticated"]!!.jsonPrimitive.boolean)
            assertFalse(delta["serverSyncEnabled"]!!.jsonPrimitive.boolean)
            assertEquals(2, delta["pendingQueueCount"]!!.jsonPrimitive.int)
            assertEquals("NETWORK", delta["lastOutcome"]!!.jsonPrimitive.content)
            assertEquals("NETWORK", delta["lastFailureCode"]!!.jsonPrimitive.content)

            val activeSession = parsed["activeSession"]!!.jsonObject
            assertTrue(activeSession["hasActiveSession"]!!.jsonPrimitive.boolean)
            assertEquals(activeServerId.value, activeSession["serverId"]!!.jsonPrimitive.content)
            assertEquals(38_000L, activeSession["accumulatedListenMs"]!!.jsonPrimitive.long)
            assertEquals(60_000L, activeSession["thresholdMs"]!!.jsonPrimitive.long)
            assertFalse(activeSession["submissionTriggered"]!!.jsonPrimitive.boolean)
            assertEquals("track_end", activeSession["submissionTiming"]!!.jsonPrimitive.content)
        }

    @Test
    fun `AppPluginTestAccountAndMutationHooks forwards rich Issue 64 scrobble params into MusicSource`() = runTest {
        val serverId = ServerId.forPlugin("demo.streaming@main")
        var captured: PluginScrobbleRequest? = null
        val fakeSource = object : MusicSource {
            override val serverId: ServerId = serverId
            override val displayName: String = "Demo"
            override val capabilities: SourceCapabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(supportsScrobble = true)
            override suspend fun resolveStream(
                song: Song,
                qualityTier: AudioQualityTier,
                forceRefresh: Boolean,
            ): ResolvedStreamMedia? = null
            override suspend fun scrobble(request: PluginScrobbleRequest): Result<Boolean> {
                captured = request
                return Result.success(true)
            }
        }
        val request = PluginTestHookExecutionRequest(
            requestId = "req_scrobble_1",
            runId = "run_scrobble_1",
            stepId = "step_1",
            pluginId = "demo.streaming@main",
            serverId = serverId.value,
            accountRef = null,
            hookName = "scrobble",
            layer = PluginTestLayer.RUNTIME,
            resolvedEntity = PluginTestCachedEntity(
                refId = "ref_1",
                kind = PluginTestEntityKind.SONG,
                pluginId = "demo.streaming@main",
                serverId = serverId.value,
                accountRef = "guest",
                entityId = "tr_101",
                title = "Aurora",
                sourcePayloadJson = """{"vendorMid":"mid_101"}""",
            ),
            params = mapOf(
                "submission" to "true",
                "eventType" to "ended",
                "endReason" to "completed",
                "mediaType" to "song",
                "playedDurationMs" to "180000",
                "durationMs" to "200000",
                "startPositionMs" to "0",
                "endPositionMs" to "180000",
                "playbackSpeed" to "1.0",
                "sourceType" to "playlist",
                "sourceId" to "pl_top",
                "sourceTitle" to "Top Hits",
                "isOfflinePlayback" to "true",
            ),
        )
        val outcome = AppPluginTestAccountAndMutationHooks.execute(
            pluginId = "demo.streaming@main",
            source = fakeSource,
            serverId = serverId,
            pluginManager = null,
            request = request,
            budgetTracker = PluginTrafficBudgetTracker(maxHttpRequests = 10),
            startMonoMs = 0L,
            nowMonoMs = { 5L },
        )
        assertNotNull(outcome)
        assertTrue(outcome!!.ok)
        assertNotNull(captured)
        val item = captured!!.items.single()
        assertEquals("tr_101", item.song.id)
        assertEquals("""{"vendorMid":"mid_101"}""", item.song.sourcePayloadJson)
        assertEquals(ScrobbleEventType.ENDED, item.eventType)
        assertEquals(ScrobbleEndReason.COMPLETED, item.endReason)
        assertEquals(ScrobbleMediaType.SONG, item.mediaType)
        assertEquals(180_000L, item.playedDurationMs)
        assertEquals(200_000L, item.durationMs)
        assertEquals(0L, item.startPositionMs)
        assertEquals(180_000L, item.endPositionMs)
        assertEquals(1.0f, item.playbackSpeed)
        assertEquals(ScrobbleSourceType.PLAYLIST, item.sourceContext?.type)
        assertEquals("pl_top", item.sourceContext?.sourceId)
        assertEquals("Top Hits", item.sourceContext?.title)
        assertEquals(true, item.isOfflinePlayback)
    }
}
