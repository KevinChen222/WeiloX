package com.amplayer.navidrome.core.automation

import com.amplayer.navidrome.core.automation.agent.AgentMutationLedgerStore
import com.amplayer.navidrome.core.automation.capture.ArtifactStreamOutcome
import com.amplayer.navidrome.core.automation.capture.DiagnosticsSessionCoordinator
import com.amplayer.navidrome.core.automation.capture.ShotWaitWindow
import com.amplayer.navidrome.core.automation.capture.StreamingDiagnosticsZipPackager
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsCaptureMode
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsCaptureStatuses
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsFrameDeltaRecord
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsStepEntry
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsSummaryAnalyzer
import com.amplayer.navidrome.core.automation.navigation.UiAutomationEngine
import com.amplayer.navidrome.core.automation.navigation.UiChildItem
import com.amplayer.navidrome.core.automation.navigation.UiChildrenResponse
import com.amplayer.navidrome.core.automation.navigation.UiFeatureCoverageManifest
import com.amplayer.navidrome.core.automation.navigation.UiNavActions
import com.amplayer.navidrome.core.automation.navigation.UiNavStepSpec
import com.amplayer.navidrome.core.automation.navigation.UiNavigationPlanner
import com.amplayer.navidrome.core.automation.navigation.UiNavigationPlannerOverlays
import com.amplayer.navidrome.core.automation.navigation.UiTargetCatalogSpec
import com.amplayer.navidrome.core.automation.navigation.UiTargetsResponse
import com.amplayer.navidrome.core.automation.navigation.UiVisibleElement
import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.automation.protocol.AutomationRequestRegistry
import com.amplayer.navidrome.core.automation.protocol.StateResponse
import com.amplayer.navidrome.core.automation.registry.ActionRegistry
import com.amplayer.navidrome.core.automation.registry.AutomationToolContributor
import com.amplayer.navidrome.core.automation.registry.AutomationToolDescriptor
import com.amplayer.navidrome.core.automation.registry.AutomationToolRequest
import com.amplayer.navidrome.core.automation.registry.AutomationToolResult
import com.amplayer.navidrome.core.automation.registry.ToolRegistry
import com.amplayer.navidrome.core.automation.registry.ToolSideEffectLevel
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleGuard
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.automation.spi.AutomationDiagnosticsCatalog
import com.amplayer.navidrome.core.automation.spi.AutomationHostStateProvider
import com.amplayer.navidrome.core.automation.spi.AutomationHostStateSnapshot
import com.amplayer.navidrome.core.automation.spi.AutomationPlaybackStateDetails
import com.amplayer.navidrome.core.automation.spi.UiActionExecutionOutcome
import com.amplayer.navidrome.core.automation.spi.UiAutomationHostBridge
import com.amplayer.navidrome.core.automation.spi.UiChildrenPage
import com.amplayer.navidrome.core.automation.spi.UiHostSnapshot
import com.amplayer.navidrome.core.automation.spi.UiStepExecutionOutcome
import com.amplayer.navidrome.core.automation.spi.UiTargetInspection
import com.amplayer.navidrome.core.automation.transport.AutomationArgsDecoder
import com.amplayer.navidrome.core.automation.transport.DebugDiagnosticsRouteHandler
import com.amplayer.navidrome.core.automation.transport.DebugNavigationRouteHandler
import com.amplayer.navidrome.core.automation.transport.DebugProviderDispatcher
import com.amplayer.navidrome.core.automation.transport.DebugToolInvokeHandler
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsSource
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsSourceDescriptor
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.Base64
import java.util.zip.ZipInputStream
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AutomationIssues495052CoreTest {

    private class FakeClock(var nowMs: Long = 10_000L) : MonotonicClock {
        override fun elapsedRealtimeMillis(): Long = nowMs
    }

    @Before
    fun setUp() {
        DiagnosticsGate.reset()
    }

    @After
    fun tearDown() {
        DiagnosticsGate.reset()
    }

    @Test
    fun `argsJsonB64 decodes colon-containing plugin serverId end-to-end and rejects malformed payloads`() = runTest {
        val rawJson = """{"requestId":"pl-1","serverId":"plugin:qqmusic@inst1","accountRef":"acc:main","limit":20}"""
        val stdB64 = Base64.getEncoder().encodeToString(rawJson.toByteArray(Charsets.UTF_8))
        val urlB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(rawJson.toByteArray(Charsets.UTF_8))

        val decodedStd = AutomationArgsDecoder.expandCallExtras(
            mapOf("argsJsonB64" to stdB64, "limit" to "50"),
        )
        assertTrue(decodedStd is AutomationArgsDecoder.DecodeResult.Expanded)
        val stdExpanded = decodedStd as AutomationArgsDecoder.DecodeResult.Expanded
        assertEquals("plugin:qqmusic@inst1", stdExpanded.extras["serverId"])
        assertEquals("acc:main", stdExpanded.extras["accountRef"])
        assertEquals("50", stdExpanded.extras["limit"])
        assertFalse("argsJsonB64" in stdExpanded.extras)

        val decodedUrl = AutomationArgsDecoder.expandCallExtras(mapOf("payloadJsonB64" to urlB64))
        assertTrue(decodedUrl is AutomationArgsDecoder.DecodeResult.Expanded)
        val urlExpanded = decodedUrl as AutomationArgsDecoder.DecodeResult.Expanded
        assertEquals("plugin:qqmusic@inst1", urlExpanded.extras["serverId"])
        assertEquals("20", urlExpanded.extras["limit"])

        val badB64 = AutomationArgsDecoder.expandCallExtras(mapOf("argsJsonB64" to "%%%not-base64%%%"))
        assertTrue(badB64 is AutomationArgsDecoder.DecodeResult.Invalid)

        val nonObjB64 = Base64.getEncoder().encodeToString("[1,2,3]".toByteArray(Charsets.UTF_8))
        assertTrue(AutomationArgsDecoder.expandCallExtras(mapOf("argsJsonB64" to nonObjB64)) is AutomationArgsDecoder.DecodeResult.Invalid)

        // End-to-end invoke dispatch preserving colons in serverId
        val clock = FakeClock()
        val sessionManager = AdbAutomationSessionManager(clock)
        sessionManager.startSession(setOf(AdbAutomationScope.PLAYLIST_READ))
        val guard = AutomationLifecycleGuard(sessionManager, clock).apply {
            onForegroundChanged(true)
            onWindowFocusChanged(true)
        }
        val registry = AutomationRequestRegistry.createForTesting(clock, sessionManager)
        var capturedArgs: Map<String, String> = emptyMap()
        val toolContributor = object : AutomationToolContributor {
            override val descriptor = AutomationToolDescriptor(
                id = "list_user_playlists",
                description = "Test playlist lister",
                requiredScopes = listOf(AdbAutomationScope.PLAYLIST_READ.wireName),
                sideEffectLevel = ToolSideEffectLevel.READ_ONLY.wireName,
            )

            override suspend fun invoke(request: AutomationToolRequest): AutomationToolResult {
                capturedArgs = request.arguments
                return AutomationToolResult(ok = true, payloadJson = """{"playlists":[]}""")
            }
        }
        val tempDir = Files.createTempDirectory("args_b64_test").toFile()
        try {
            val toolHandler = DebugToolInvokeHandler(
                toolRegistry = ToolRegistry.createForTesting(setOf(toolContributor)),
                requestRegistry = registry,
                lifecycleGuard = guard,
                ledgerStore = AgentMutationLedgerStore(File(tempDir, AgentMutationLedgerStore.FILE_NAME)),
            )
            val dispatcher = DebugProviderDispatcher.createForTesting(
                sessionManager = sessionManager,
                lifecycleGuard = guard,
                requestRegistry = registry,
                toolInvokeHandler = toolHandler,
            )

            val okRes = dispatcher.dispatchCall(
                method = "invoke",
                arg = "list_user_playlists",
                extras = mapOf("argsJsonB64" to urlB64),
            )
            assertTrue("Expected invoke with argsJsonB64 to succeed: ${okRes.json}", okRes.ok)
            assertEquals("plugin:qqmusic@inst1", capturedArgs["serverId"])
            assertEquals("acc:main", capturedArgs["accountRef"])
            assertEquals("20", capturedArgs["limit"])

            val badRes = dispatcher.dispatchCall(
                method = "invoke",
                arg = "list_user_playlists",
                extras = mapOf("argsJsonB64" to "!!!"),
            )
            assertFalse(badRes.ok)
            assertEquals(AutomationErrorCodes.BAD_REQUEST, badRes.errorCode)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `children endpoint exposes totalCount cachedCount and isPartial and targets exposes unreachableReason`() = runTest {
        val clock = FakeClock()
        val sessionManager = AdbAutomationSessionManager(clock)
        sessionManager.startSession(setOf(AdbAutomationScope.UI_READ_NAV))
        val guard = AutomationLifecycleGuard(sessionManager, clock).apply {
            onForegroundChanged(true)
            onWindowFocusChanged(true)
        }
        val registry = AutomationRequestRegistry.createForTesting(clock, sessionManager)
        val bridge = object : UiAutomationHostBridge {
            override fun currentSnapshot() = UiHostSnapshot(
                revision = 5L,
                currentPage = "library.artist.detail",
                currentTab = "library",
                unavailableTargets = setOf("library.artist.detail.share"),
                unavailableTargetReasons = mapOf("library.artist.detail.share" to "requires_ios27_artist_page_style"),
            )

            override fun listVisibleElements() = emptyList<UiVisibleElement>()

            override suspend fun listChildren(parentId: String, params: Map<String, String>) = UiChildrenPage(
                items = List(20) { idx ->
                    UiChildItem(id = "s-$idx", entryId = "s-$idx", title = "Song $idx", targetId = "library.songs")
                },
                nextCursor = null,
                totalCount = 63,
                cachedCount = 50,
                isPartial = true,
            )

            override suspend fun executeStep(step: UiNavStepSpec) = UiStepExecutionOutcome(ok = true, newPage = step.to)
            override suspend fun waitForSettled(timeoutMs: Long) = true
            override suspend fun waitForSettledWithReason(timeoutMs: Long) = true to "ui_settled_metadata_loading"
            override suspend fun inspectTarget(targetId: String, params: Map<String, String>) =
                UiTargetInspection(found = true, visible = true, enabled = true, settled = true, settleReason = "ui_settled_metadata_loading")

            override suspend fun executeAction(targetId: String, action: String, params: Map<String, String>) =
                UiActionExecutionOutcome(ok = true, actionExecuted = true)
        }
        val engine = UiAutomationEngine.createForTesting(sessionManager, guard, registry, bridge, clock)
        val navHandler = DebugNavigationRouteHandler(sessionManager, engine, ActionRegistry.Empty, ToolRegistry.Empty)
        val dispatcher = DebugProviderDispatcher.createForTesting(
            sessionManager = sessionManager,
            lifecycleGuard = guard,
            requestRegistry = registry,
            navigationRouteHandler = navHandler,
        )

        val childrenRes = dispatcher.dispatchReadUri(
            "/v1/children/library.songs",
            mapOf("cursor" to "20", "limit" to "20"),
        )
        assertTrue(childrenRes.ok)
        val page = AutomationJson.decodeFromString<UiChildrenResponse>(childrenRes.json)
        assertEquals(20, page.items.size)
        assertEquals(63, page.totalCount)
        assertEquals(50, page.cachedCount)
        assertTrue(page.isPartial)

        val targetsRes = dispatcher.dispatchReadUri("/v1/targets", mapOf("q" to "library.artist.detail.share"))
        assertTrue(targetsRes.ok)
        val targets = AutomationJson.decodeFromString<UiTargetsResponse>(targetsRes.json)
        val shareTarget = targets.targets.first { it.id == "library.artist.detail.share" }
        assertFalse(shareTarget.reachable)
        assertEquals("requires_ios27_artist_page_style", shareTarget.unreachableReason)

        // Engine goto propagates settleReason when UI settled while remote metadata is still loading
        val gotoRes = engine.goto("library.albums")
        assertTrue(gotoRes.ok)
        assertEquals("ui_settled_metadata_loading", gotoRes.settleReason)
    }

    @Test
    fun `planner tracks licenses overlay routes section_all and player overlays and catalogs P0 P1 P2 targets`() {
        val licensesOverArtist = UiHostSnapshot(
            currentPage = "settings.licenses",
            currentTab = "library",
            currentEntityId = "artist-1",
            isLicensesOpen = true,
        )
        val toArtist = UiNavigationPlanner.plan(licensesOverArtist, "library.artist.detail", mapOf("artistId" to "artist-1"))
        assertTrue(toArtist.reachable)
        assertTrue("Must close licenses overlay rather than falsely reporting already_there", toArtist.steps.isNotEmpty())
        assertEquals(UiNavigationPlannerOverlays.STEP_CLOSE_LICENSES, toArtist.steps.first().action)

        val toLicenses = UiNavigationPlanner.plan(UiHostSnapshot(currentPage = "home", currentTab = "home"), "settings.licenses")
        assertTrue(toLicenses.reachable)
        assertEquals(
            listOf(UiNavigationPlannerOverlays.STEP_OPEN_LICENSES),
            toLicenses.steps.map { it.action },
        )

        val artistSnap = UiHostSnapshot(currentPage = "library.artist.detail", currentTab = "library", currentEntityId = "art-9")
        val toSectionAll = UiNavigationPlanner.plan(
            artistSnap,
            "library.artist.detail.section_all",
            mapOf("sectionId" to "top_songs"),
        )
        assertTrue(toSectionAll.reachable)
        assertEquals(listOf(UiNavigationPlannerOverlays.STEP_OPEN_SECTION_ALL), toSectionAll.steps.map { it.action })
        assertEquals("top_songs", toSectionAll.steps.single().params["sectionId"])

        val playerSnap = UiHostSnapshot(currentPage = "player.controls", isPlayerExpanded = true)
        val toLyricsControls = UiNavigationPlanner.plan(playerSnap, "player.lyrics.controls_sheet")
        assertTrue(toLyricsControls.reachable)
        assertEquals(
            listOf(UiNavigationPlanner.STEP_OPEN_LYRICS, UiNavigationPlannerOverlays.STEP_OPEN_LYRICS_CONTROLS),
            toLyricsControls.steps.map { it.action },
        )
        val toSignalPath = UiNavigationPlanner.plan(playerSnap, "player.signal_path.sheet")
        assertEquals(listOf(UiNavigationPlannerOverlays.STEP_OPEN_SIGNAL_PATH), toSignalPath.steps.map { it.action })
        val toToolbox = UiNavigationPlanner.plan(playerSnap, "player.toolbox.sheet")
        assertEquals(listOf(UiNavigationPlannerOverlays.STEP_OPEN_TOOLBOX), toToolbox.steps.map { it.action })

        val requiredExtendedIds = listOf(
            "player.play_pause", "player.previous", "player.next", "player.seek_bar",
            "player.favorite", "player.more", "player.signal_path", "player.toolbox",
            "player.lyrics_button", "player.queue_button",
            "mini_player.root", "mini_player.play_pause", "mini_player.next", "mini_player.artwork",
            "player.lyrics.canvas", "player.lyrics.more", "player.lyrics.controls_sheet",
            "player.lyrics.offset_minus", "player.lyrics.offset_value", "player.lyrics.offset_plus",
            "player.lyrics.blur_toggle", "player.lyrics.keep_screen_on_toggle",
            "player.lyrics.refetch", "player.lyrics.share_button", "player.lyrics.controls_close",
            "player.queue.shuffle", "player.queue.repeat", "player.queue.autoplay", "player.queue.history",
            "player.menu.lyrics_controls", "player.menu.share_lyrics", "player.menu.media_info",
            "player.menu.goto_album", "player.menu.goto_artist", "player.menu.add_to_playlist",
            "player.menu.cache", "player.menu.favorite", "player.menu.share",
            "library.playlist.track.more.play_next", "library.playlist.track.more.play_later",
            "settings.about", "settings.about.licenses", "settings.licenses",
            "settings.licenses.dialog", "settings.licenses.dialog.close",
            "library.artist.detail.section_header",
            "player.signal_path.sheet", "player.signal_path.quality_cap",
            "player.signal_path.badge_mode", "player.signal_path.done",
            "player.toolbox.sheet", "player.toolbox.sleep_timer.off",
            "player.toolbox.crossfade.toggle", "player.toolbox.done",
            "settings.appearance.theme_mode", "settings.system.export_plugin_logs",
            "settings.system.background_keepalive", "library.downloads.offline_mode",
            "library.downloads.wifi_only", "library.downloads.clear_cache",
            "library.starred.tab", "library.edit", "library.row.downloads",
            "tab.home", "tab.library", "tab.search",
        )
        for (id in requiredExtendedIds) {
            assertNotNull("Missing extended catalog target '$id'", UiTargetCatalogSpec.findTarget(id))
        }
        assertTrue(UiFeatureCoverageManifest.entries.any { it.targetId == "settings.licenses" })
    }

    @Test
    fun `state endpoint serializes all 16 extended playback overlay and lyrics telemetry fields`() = runTest {
        val clock = FakeClock()
        val sessionManager = AdbAutomationSessionManager(clock)
        sessionManager.startSession(setOf(AdbAutomationScope.UI_READ_NAV))
        val guard = AutomationLifecycleGuard(sessionManager, clock).apply {
            onForegroundChanged(true)
            onWindowFocusChanged(true)
        }
        val registry = AutomationRequestRegistry.createForTesting(clock, sessionManager)
        val dispatcher = DebugProviderDispatcher.createForTesting(
            sessionManager = sessionManager,
            lifecycleGuard = guard,
            requestRegistry = registry,
            hostStateProvider = object : AutomationHostStateProvider {
                override fun currentHostState() = AutomationHostStateSnapshot(
                    currentRoute = "player.lyrics",
                    activeServerId = "plugin:demo",
                    playbackState = "PLAYING",
                    details = AutomationPlaybackStateDetails(
                        positionMs = 42_500L,
                        durationMs = 210_000L,
                        bufferedPositionMs = 120_000L,
                        playbackSpeed = 1.25f,
                        currentTrackTitle = "Nocturne",
                        currentTrackArtist = "Chopin",
                        currentAlbumTitle = "Complete Works",
                        shuffleEnabled = true,
                        repeatMode = "all",
                        autoplayEnabled = true,
                        isFavorite = true,
                        activeOverlay = "player.lyrics.controls_sheet",
                        lyricsOffsetMs = -500L,
                        lyricsBlurEnabled = true,
                        lyricsImmersive = false,
                        lyricsShowTranslation = true,
                        lyricsShowRomanization = false,
                        lyricsHasTranslation = true,
                        lyricsHasRomanization = true,
                        lyricsHasFurigana = true,
                        activeAudioFocus = true,
                    ),
                )
            },
        )

        val res = dispatcher.dispatchReadUri("/v1/state")
        assertTrue(res.ok)
        val state = AutomationJson.decodeFromString<StateResponse>(res.json)
        assertEquals(42_500L, state.positionMs)
        assertEquals(210_000L, state.durationMs)
        assertEquals(120_000L, state.bufferedPositionMs)
        assertEquals(1.25f, state.playbackSpeed ?: 0f, 1e-4f)
        assertEquals("Nocturne", state.currentTrackTitle)
        assertEquals("Chopin", state.currentTrackArtist)
        assertEquals("Complete Works", state.currentAlbumTitle)
        assertEquals(true, state.shuffleEnabled)
        assertEquals("all", state.repeatMode)
        assertEquals(true, state.autoplayEnabled)
        assertEquals(true, state.isFavorite)
        assertEquals("player.lyrics.controls_sheet", state.activeOverlay)
        assertEquals(-500L, state.lyricsOffsetMs)
        assertEquals(true, state.lyricsBlurEnabled)
        assertEquals(false, state.lyricsImmersive)
        assertEquals(true, state.lyricsShowTranslation)
        assertEquals(false, state.lyricsShowRomanization)
        assertEquals(true, state.lyricsHasTranslation)
        assertEquals(true, state.lyricsHasRomanization)
        assertEquals(true, state.lyricsHasFurigana)
        assertEquals(true, state.activeAudioFocus)
    }

    @Test
    fun `diagnostics supports act capture with preRoll postRoll host-wait drop decoupling and structured snapshot logs`() = runTest {
        val tempDir = Files.createTempDirectory("diag_act_capture_test").toFile()
        try {
            var nowMs = 5_000L
            val clock = MonotonicClock { nowMs }
            val sessionManager = AdbAutomationSessionManager(clock)
            sessionManager.startSession(
                setOf(AdbAutomationScope.UI_READ_NAV, AdbAutomationScope.UI_ACT, AdbAutomationScope.DIAGNOSTICS),
            )
            val guard = AutomationLifecycleGuard(sessionManager, clock).apply {
                onForegroundChanged(true)
                onWindowFocusChanged(true)
                onKeyguardLockedChanged(false)
                onInteractiveChanged(true)
            }
            val registry = AutomationRequestRegistry.createForTesting(clock, sessionManager)
            var actedTarget: String? = null
            var actedAction: String? = null
            val bridge = object : UiAutomationHostBridge {
                override fun currentSnapshot() = UiHostSnapshot(revision = 2L, currentPage = "player.controls", isPlayerExpanded = true)
                override fun listVisibleElements() = emptyList<UiVisibleElement>()
                override suspend fun listChildren(parentId: String, params: Map<String, String>) = UiChildrenPage()
                override suspend fun executeStep(step: UiNavStepSpec) = UiStepExecutionOutcome(ok = true, newPage = step.to)
                override suspend fun waitForSettled(timeoutMs: Long) = true
                override suspend fun inspectTarget(targetId: String, params: Map<String, String>) =
                    UiTargetInspection(found = true, visible = true, enabled = true, settled = true)

                override suspend fun executeAction(targetId: String, action: String, params: Map<String, String>): UiActionExecutionOutcome {
                    actedTarget = targetId
                    actedAction = action
                    nowMs += 15L
                    return UiActionExecutionOutcome(ok = true, actionExecuted = true, visible = true, enabled = true)
                }
            }
            val uiEngine = UiAutomationEngine.createForTesting(sessionManager, guard, registry, bridge, clock)
            val packager = StreamingDiagnosticsZipPackager.createForTesting(tempDir, clock)
            val diagSource = object : DiagnosticsSource {
                override val descriptor = DiagnosticsSourceDescriptor(
                    id = "playback.core",
                    domain = "playback",
                    gateBit = DiagnosticsGate.BIT_PLAYBACK,
                    summary = "Playback snapshot",
                )

                override suspend fun collectSnapshotJson(correlationId: String?, maxBytes: Int): String =
                    """{"playing":true,"queueSize":3}"""
            }
            val catalog = object : AutomationDiagnosticsCatalog {
                override fun listSources(): List<DiagnosticsSource> = listOf(diagSource)
            }
            val coordinator = DiagnosticsSessionCoordinator.createForTesting(
                sessionManager = sessionManager,
                lifecycleGuard = guard,
                requestRegistry = registry,
                uiEngine = uiEngine,
                zipPackager = packager,
                clock = clock,
                diagnosticsCatalog = catalog,
            )
            val dispatcher = DebugProviderDispatcher.createForTesting(
                sessionManager = sessionManager,
                lifecycleGuard = guard,
                requestRegistry = registry,
                diagnosticsCatalog = catalog,
                navigationRouteHandler = DebugNavigationRouteHandler(sessionManager, uiEngine),
                diagnosticsRouteHandler = DebugDiagnosticsRouteHandler(sessionManager, coordinator),
            )

            val actRes = dispatcher.dispatchCall(
                method = "act",
                arg = "player.play_pause",
                extras = mapOf(
                    "action" to UiNavActions.CLICK,
                    "capture" to "trace",
                    "preRollMs" to "25",
                    "postRollMs" to "35",
                    "requestId" to "act-diag-1",
                ),
            )
            assertTrue("Expected act with capture=trace to succeed: ${actRes.json}", actRes.ok)
            assertEquals("player.play_pause", actedTarget)
            assertEquals(UiNavActions.CLICK, actedAction)

            val zipOut = ByteArrayOutputStream()
            assertEquals(ArtifactStreamOutcome.Streamed, coordinator.streamArtifactsZip("act-diag-1", zipOut))
            val files = readZipTextEntries(zipOut.toByteArray())

            val stepsJsonl = files[StreamingDiagnosticsZipPackager.FILE_STEPS_JSONL].orEmpty()
            val stepEntries = stepsJsonl.lineSequence().filter { it.isNotBlank() }
                .map { AutomationJson.decodeFromString<DiagnosticsStepEntry>(it) }.toList()
            assertTrue(stepEntries.any { it.action == "pre_roll" && it.preRollMs == 25L })
            assertTrue(stepEntries.any { it.action == "act:click" && it.preRollMs == 25L && it.postRollMs == 35L })
            assertTrue(stepEntries.any { it.action == "post_roll" && it.postRollMs == 35L })

            // Verify logs.jsonl embeds structured snapshot JSON object (no double-encoded snapshotJson string)
            val logsJsonl = files[StreamingDiagnosticsZipPackager.FILE_LOGS_JSONL].orEmpty()
            val snapshotLine = logsJsonl.lineSequence().firstOrNull { it.contains("snapshot:prepare") || it.contains("snapshot:finish") }
            assertNotNull("Expected snapshot entry in logs.jsonl: $logsJsonl", snapshotLine)
            assertFalse("Must not double-encode fields.snapshotJson", snapshotLine!!.contains("snapshotJson"))
            val parsedLog = AutomationJson.parseToJsonElement(snapshotLine).jsonObject
            val snapshotObj = parsedLog["snapshot"] as? JsonObject
            assertNotNull("Expected native JSON object in log.snapshot", snapshotObj)
            assertEquals("true", snapshotObj!!["playing"]?.jsonPrimitive?.content)
            assertEquals("3", snapshotObj["queueSize"]?.jsonPrimitive?.content)
        } finally {
            tempDir.deleteRecursively()
        }

        // Verify host-wait shot windows decouple wireless screencap drops from UI dropped frames
        val frames = listOf(
            DiagnosticsFrameDeltaRecord(seq = 0, tMs = 100L, keyframe = true, stepIndex = 1),
            DiagnosticsFrameDeltaRecord(seq = 1, tMs = 2_400L, gap = true, droppedFrames = 120, stepIndex = 1),
            DiagnosticsFrameDeltaRecord(seq = 2, tMs = 2_432L, stepIndex = 1),
        )
        val summary = DiagnosticsSummaryAnalyzer.analyze(
            requestId = "shots-wait-1",
            captureMode = DiagnosticsCaptureMode.SHOTS,
            navigationStatus = "succeeded",
            captureStatus = DiagnosticsCaptureStatuses.COMPLETE,
            durationMs = 2_500L,
            steps = emptyList(),
            frames = frames,
            droppedFrames = 120,
            metricsCallbacksDropped = 0,
            shotCount = 1,
            shotWaitWindows = listOf(ShotWaitWindow(node = 1, checkpoint = "start", tStartMs = 120L, tEndMs = 2_380L)),
        )
        assertEquals(2_260L, summary.hostWaitDurationMs)
        assertEquals(120, summary.hostWaitDroppedFrames)
        assertEquals(1, summary.hostWaitGapEvents)
        assertEquals(0, summary.uiDroppedFrames)
        assertNull(
            "Pure host-wait gaps must not raise false UI telemetry_gap inference",
            summary.inferences.firstOrNull { it.code == DiagnosticsSummaryAnalyzer.CODE_TELEMETRY_GAP },
        )
    }

    private fun readZipTextEntries(bytes: ByteArray): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                result[entry.name] = zis.readBytes().toString(Charsets.UTF_8)
                zis.closeEntry()
            }
        }
        return result
    }
}
