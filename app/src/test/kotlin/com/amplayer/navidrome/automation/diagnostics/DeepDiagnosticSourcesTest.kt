package com.amplayer.navidrome.automation.diagnostics

import com.amplayer.navidrome.core.automation.capture.DiagnosticsPrepareOutcome
import com.amplayer.navidrome.core.automation.capture.DiagnosticsSessionCoordinator
import com.amplayer.navidrome.core.automation.capture.DiagnosticsStartOutcome
import com.amplayer.navidrome.core.automation.capture.StreamingDiagnosticsZipPackager
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsClockSource
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsFrameDeltaEncoder
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsFrameDeltaRecord
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsFrameRingBuffer
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsFrameSampleSink
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsFrameSourceSampler
import com.amplayer.navidrome.core.automation.navigation.UiAutomationEngine
import com.amplayer.navidrome.core.automation.navigation.UiNavStepSpec
import com.amplayer.navidrome.core.automation.navigation.UiVisibleElement
import com.amplayer.navidrome.core.automation.protocol.AutomationRequestRegistry
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleGuard
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.automation.spi.AutomationDiagnosticsCatalog
import com.amplayer.navidrome.core.automation.spi.UiActionExecutionOutcome
import com.amplayer.navidrome.core.automation.spi.UiAutomationHostBridge
import com.amplayer.navidrome.core.automation.spi.UiChildrenPage
import com.amplayer.navidrome.core.automation.spi.UiHostSnapshot
import com.amplayer.navidrome.core.automation.spi.UiStepExecutionOutcome
import com.amplayer.navidrome.core.automation.spi.UiTargetInspection
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsSource
import com.amplayer.navidrome.core.designsystem.diagnostics.ArtworkDiagnosticsBridge
import com.amplayer.navidrome.core.liquidglass.diagnostics.LiquidGlassDiagnosticsBridge
import com.amplayer.navidrome.core.model.PlaybackQueueItem
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.QueueSection
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackAudioDecoderMode
import com.amplayer.navidrome.core.playback.PlaybackAudioTelemetry
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.playback.diagnostics.PlaybackDiagnosticsBridge
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.PluginAuthState
import com.amplayer.navidrome.core.source.PluginBackupEntry
import com.amplayer.navidrome.core.source.PluginDiagnosticCorrelationScope
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginImportResult
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginPreviewInfo
import com.amplayer.navidrome.core.source.PluginQrPollResult
import com.amplayer.navidrome.core.source.PluginQrSession
import com.amplayer.navidrome.core.source.PluginRateLimitInspector
import com.amplayer.navidrome.core.source.PluginRateLimitSnapshot
import com.amplayer.navidrome.core.subsonic.diagnostics.CoverCacheDiagnosticsHook
import java.nio.file.Files
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class DeepDiagnosticSourcesTest {

    @Before
    fun setUp() {
        DiagnosticsGate.reset()
        CoverCacheDiagnosticsHook.reset()
        ArtworkDiagnosticsBridge.reset()
        LiquidGlassDiagnosticsBridge.reset()
        PlaybackDiagnosticsBridge.reset()
    }

    @After
    fun tearDown() {
        DiagnosticsGate.reset()
        CoverCacheDiagnosticsHook.reset()
        ArtworkDiagnosticsBridge.reset()
        LiquidGlassDiagnosticsBridge.reset()
        PlaybackDiagnosticsBridge.reset()
    }

    @Test
    fun `all 9 diagnostic sources declare unique ids and distinct non-overlapping single gate bits`() {
        val sources = buildAllNineSources()
        assertEquals(9, sources.size)

        val expectedIds = setOf(
            NavTransitionDiagnosticSource.SOURCE_ID,
            FrameTimingDiagnosticSource.SOURCE_ID,
            ArtworkCoverDiagnosticSource.SOURCE_ID,
            ArtworkFluidDiagnosticSource.SOURCE_ID,
            LiquidGlassDiagnosticSource.SOURCE_ID,
            GestureNavDiagnosticSource.SOURCE_ID,
            PlaybackCoreDiagnosticSource.SOURCE_ID,
            PluginRuntimeDiagnosticSource.SOURCE_ID,
            RuntimePerfDiagnosticSource.SOURCE_ID,
        )
        val actualIds = sources.map { it.first.descriptor.id }.toSet()
        assertEquals(expectedIds, actualIds)

        var seenMask = DiagnosticsGate.BIT_NONE
        for ((source, sampler) in sources) {
            val gateBit = source.descriptor.gateBit
            assertEquals("samplerId must match descriptor.id", source.descriptor.id, sampler.samplerId)
            assertEquals("requiredGateBits must match descriptor.gateBit", gateBit, sampler.requiredGateBits)
            assertEquals("gateBit must be a single bit for ${source.descriptor.id}", 1, java.lang.Long.bitCount(gateBit))
            assertEquals(
                "gateBit for ${source.descriptor.id} overlaps another source",
                DiagnosticsGate.BIT_NONE,
                seenMask and gateBit,
            )
            seenMask = seenMask or gateBit
        }
        assertEquals(9, java.lang.Long.bitCount(seenMask))
    }

    @Test
    fun `artwork cover and fluid sources emit nothing when gated off and report bridge telemetry when enabled`() = runTest {
        val coverSource = ArtworkCoverDiagnosticSource()
        val fluidSource = ArtworkFluidDiagnosticSource()
        val ring = DiagnosticsFrameRingBuffer()

        coverSource.sampleNow(ring, monoNanos = 1_000_000L, stepIndex = 0)
        fluidSource.sampleNow(ring, monoNanos = 2_000_000L, stepIndex = 0)
        assertTrue(drainRecords(ring, t0MonoNanos = 1_000_000L).isEmpty())
        assertTrue(coverSource.collectSnapshotJson("c-off").contains("\"active\":false"))
        assertTrue(fluidSource.collectSnapshotJson("f-off").contains("\"active\":false"))

        DiagnosticsGate.enable(DiagnosticsGate.BIT_ARTWORK_COVER)
        CoverCacheDiagnosticsHook.recordCacheOutcome(
            tier = CoverCacheDiagnosticsHook.TIER_DETAIL_640,
            cacheHit = CoverCacheDiagnosticsHook.CACHE_HIT_MEMORY_EXACT,
            decodeMs = 14L,
            coverKey = "srv:cover-1",
            nowMonoNanos = 10_000_000L,
        )
        CoverCacheDiagnosticsHook.recordFirstPainted(firstPaintedMs = 22L, nowMonoNanos = 11_000_000L)
        ArtworkDiagnosticsBridge.recordCoverLoadState(
            deferColdLoad = true,
            coverKey = "srv:cover-1",
            tier = CoverCacheDiagnosticsHook.TIER_DETAIL_640,
            nowMonoNanos = 12_000_000L,
        )

        coverSource.start(ring)
        coverSource.sampleNow(ring, monoNanos = 20_000_000L, stepIndex = 1)
        fluidSource.sampleNow(ring, monoNanos = 21_000_000L, stepIndex = 1)
        val coverRecords = drainRecords(ring, t0MonoNanos = 20_000_000L)
        assertEquals(1, coverRecords.size)
        val coverChanged = coverRecords[0].changed
        assertEquals(1f, coverChanged[ArtworkCoverDiagnosticSource.METRIC_REQUEST_GEN])
        assertEquals(14f, coverChanged[ArtworkCoverDiagnosticSource.METRIC_DECODE_MS])
        assertEquals(22f, coverChanged[ArtworkCoverDiagnosticSource.METRIC_FIRST_PAINTED_MS])
        assertEquals(1f, coverChanged[ArtworkCoverDiagnosticSource.METRIC_HIT_COUNT])
        assertEquals(0f, coverChanged[ArtworkCoverDiagnosticSource.METRIC_MISS_COUNT])
        assertEquals(1f, coverChanged[ArtworkCoverDiagnosticSource.METRIC_DEFER_COLD_LOAD])
        val coverJson = coverSource.collectSnapshotJson("req-cover")
        assertTrue(coverJson.contains("\"animatedVideoCoverStatus\":\"unavailable\""))
        assertTrue(coverJson.contains("\"deferColdLoad\":true"))
        coverSource.stop()

        DiagnosticsGate.setMask(DiagnosticsGate.BIT_ARTWORK_FLUID)
        ArtworkDiagnosticsBridge.recordFluidPingPongState(
            activeSlot = 1,
            incomingProgress = 0.65f,
            pipeline = "agsl_fluid",
            coverArtId = "cover-42",
            seedArgb = 0xFF336699.toInt(),
            nowMonoNanos = 30_000_000L,
        )
        ArtworkDiagnosticsBridge.recordPaletteComputed(
            coverArtId = "cover-42",
            seedArgb = 0xFF336699.toInt(),
            isAchromatic = true,
            nowMonoNanos = 31_000_000L,
        )
        val fluidRing = DiagnosticsFrameRingBuffer()
        fluidSource.start(fluidRing)
        fluidSource.sampleNow(fluidRing, monoNanos = 40_000_000L, stepIndex = 2)
        val fluidRecords = drainRecords(fluidRing, t0MonoNanos = 40_000_000L)
        assertEquals(1, fluidRecords.size)
        val fluidChanged = fluidRecords[0].changed
        assertEquals(1f, fluidChanged[ArtworkFluidDiagnosticSource.METRIC_ACTIVE_SLOT])
        assertEquals(0.65f, fluidChanged[ArtworkFluidDiagnosticSource.METRIC_INCOMING_PROGRESS])
        assertEquals(1f, fluidChanged[ArtworkFluidDiagnosticSource.METRIC_PALETTE_REVISION])
        assertEquals(1f, fluidChanged[ArtworkFluidDiagnosticSource.METRIC_IS_ACHROMATIC])
        val fluidJson = fluidSource.collectSnapshotJson("req-fluid")
        assertTrue(fluidJson.contains("\"paletteRevision\":1"))
        assertTrue(fluidJson.contains("\"isAchromatic\":true"))
        fluidSource.stop()
    }

    @Test
    fun `liquid glass and gesture nav sources respect gate isolation and emit expected telemetry`() = runTest {
        val glassSource = LiquidGlassDiagnosticSource()
        var gestureSnap = GestureNavSampleSnapshot(
            predictiveBackEnabled = true,
            backStackDepth = 3,
            activeOverlay = "settings",
            inTransition = true,
            route = "settings.personalization",
            canPopBrowseRoute = true,
        )
        val gestureSource = GestureNavDiagnosticSource(sampleStateProvider = { gestureSnap })
        val ring = DiagnosticsFrameRingBuffer()

        glassSource.sampleNow(ring, monoNanos = 1_000_000L, stepIndex = 0)
        gestureSource.sampleNow(ring, monoNanos = 2_000_000L, stepIndex = 0)
        assertTrue(drainRecords(ring, t0MonoNanos = 1_000_000L).isEmpty())

        DiagnosticsGate.setMask(DiagnosticsGate.BIT_GLASS_BACKDROP)
        LiquidGlassDiagnosticsBridge.recordLayer0Draw("backdrop-a", layer0DrawEpoch = 7L, nowMonoNanos = 10_000_000L)
        LiquidGlassDiagnosticsBridge.recordSharedBake(
            backdropId = "backdrop-a",
            lastBakedDrawEpoch = 7L,
            blurRadiusPx = 28f,
            samplingScale = 0.5f,
            nowMonoNanos = 11_000_000L,
        )
        LiquidGlassDiagnosticsBridge.recordFreezeState("backdrop-a", isFrozen = true, nowMonoNanos = 12_000_000L)

        glassSource.start(ring)
        glassSource.sampleNow(ring, monoNanos = 20_000_000L, stepIndex = 1)
        gestureSource.sampleNow(ring, monoNanos = 21_000_000L, stepIndex = 1)
        val glassRecords = drainRecords(ring, t0MonoNanos = 20_000_000L)
        assertEquals(1, glassRecords.size)
        val gMetrics = glassRecords[0].changed
        assertEquals(1f, gMetrics[LiquidGlassDiagnosticSource.METRIC_BACKDROP_COUNT])
        assertEquals(1f, gMetrics[LiquidGlassDiagnosticSource.METRIC_TOTAL_FREEZE_COUNT])
        assertEquals(7f, gMetrics[LiquidGlassDiagnosticSource.METRIC_LAYER0_DRAW_EPOCH])
        assertEquals(7f, gMetrics[LiquidGlassDiagnosticSource.METRIC_LAST_BAKED_DRAW_EPOCH])
        assertEquals(1f, gMetrics[LiquidGlassDiagnosticSource.METRIC_IS_FROZEN])
        assertEquals(28f, gMetrics[LiquidGlassDiagnosticSource.METRIC_BLUR_RADIUS_PX])
        assertEquals(0.5f, gMetrics[LiquidGlassDiagnosticSource.METRIC_SAMPLING_SCALE])
        val glassJson = glassSource.collectSnapshotJson("req-glass")
        assertTrue(glassJson.contains("\"backdropCount\":1"))
        assertTrue(glassJson.contains("\"totalFreezeCount\":1"))
        glassSource.stop()

        DiagnosticsGate.setMask(DiagnosticsGate.BIT_GESTURE_NAV)
        val gestureRing = DiagnosticsFrameRingBuffer()
        gestureSource.start(gestureRing)
        gestureSource.sampleNow(gestureRing, monoNanos = 30_000_000L, stepIndex = 2)
        val gestureRecords = drainRecords(gestureRing, t0MonoNanos = 30_000_000L)
        assertEquals(1, gestureRecords.size)
        val gnMetrics = gestureRecords[0].changed
        assertEquals(1f, gnMetrics[GestureNavDiagnosticSource.METRIC_PREDICTIVE_BACK_ENABLED])
        assertEquals(3f, gnMetrics[GestureNavDiagnosticSource.METRIC_BACK_STACK_DEPTH])
        assertEquals(1f, gnMetrics[GestureNavDiagnosticSource.METRIC_HAS_ACTIVE_OVERLAY])
        assertEquals(1f, gnMetrics[GestureNavDiagnosticSource.METRIC_IN_TRANSITION])
        val gestureJson = gestureSource.collectSnapshotJson("req-gesture")
        assertTrue(gestureJson.contains("\"activeOverlay\":\"settings\""))
        assertTrue(gestureJson.contains("\"inTransition\":true"))
        gestureSource.stop()
    }

    @Test
    fun `playback core and plugin runtime sources respect gate isolation and correlate stepId`() = runTest {
        val song = Song(
            id = "s-1",
            serverId = ServerId("srv-1"),
            title = "Nocturne",
            displayArtist = "Chopin",
            albumTitle = "Solo Piano",
            durationMs = 210_000L,
        )
        val state = PlaybackUiState(
            currentSong = song,
            isPlaying = true,
            isBuffering = false,
            queueSnapshot = PlaybackQueueSnapshot(
                items = persistentListOf(
                    PlaybackQueueItem("q-1", song, QueueSection.CONTINUATION, 0),
                    PlaybackQueueItem("q-2", song, QueueSection.CONTINUATION, 1),
                ),
                currentIndex = 1,
            ),
            audioTelemetry = PlaybackAudioTelemetry(
                queueItemId = "q-2",
                decoderMode = PlaybackAudioDecoderMode.FFMPEG,
                xRunCount = 4,
                resolvedQualityTier = AudioQualityTier.HI_RES,
            ),
            errorPluginCode = PluginErrorCode.RATE_LIMITED,
        )
        val playbackSource = PlaybackCoreDiagnosticSource(playbackStateProvider = { state })
        val fakePlugins = FakePluginManager(
            plugins = persistentListOf(
                InstalledPlugin(pluginId = "alpha", serverId = ServerId("plugin:alpha"), name = "Alpha", enabled = true),
                InstalledPlugin(pluginId = "beta", serverId = ServerId("plugin:beta"), name = "Beta", enabled = false),
            ),
            initialAuthRevision = 9L,
        )
        val fakeRateLimiter = object : PluginRateLimitInspector {
            override fun isCoolingDown(pluginId: String, endpointKey: String?): Boolean = pluginId == "alpha"
            override fun rateLimitSnapshot(pluginId: String, endpointKey: String?): PluginRateLimitSnapshot =
                if (pluginId == "alpha") {
                    PluginRateLimitSnapshot("alpha", isCoolingDown = true, remainingCooldownMs = 45_000L, unknownRecovery = false, reason = "http_429")
                } else {
                    PluginRateLimitSnapshot(pluginId, isCoolingDown = false, remainingCooldownMs = 0L, unknownRecovery = false)
                }
        }
        val pluginSource = PluginRuntimeDiagnosticSource(
            pluginManager = fakePlugins,
            rateLimitInspector = fakeRateLimiter,
        )

        val idleRing = DiagnosticsFrameRingBuffer()
        playbackSource.sampleNow(idleRing, monoNanos = 1_000_000L, stepIndex = 0)
        pluginSource.sampleNow(idleRing, monoNanos = 2_000_000L, stepIndex = 0)
        assertTrue(drainRecords(idleRing, t0MonoNanos = 1_000_000L).isEmpty())

        DiagnosticsGate.setMask(DiagnosticsGate.BIT_PLAYBACK)
        val pbRing = DiagnosticsFrameRingBuffer()
        playbackSource.start(pbRing)
        playbackSource.sampleNow(pbRing, monoNanos = 10_000_000L, stepIndex = 1)
        val pbRecords = drainRecords(pbRing, t0MonoNanos = 10_000_000L)
        assertEquals(1, pbRecords.size)
        val pbMetrics = pbRecords[0].changed
        assertEquals(1f, pbMetrics[PlaybackCoreDiagnosticSource.METRIC_QUEUE_INDEX])
        assertEquals(2f, pbMetrics[PlaybackCoreDiagnosticSource.METRIC_QUEUE_SIZE])
        assertEquals(1f, pbMetrics[PlaybackCoreDiagnosticSource.METRIC_IS_PLAYING])
        assertEquals(0f, pbMetrics[PlaybackCoreDiagnosticSource.METRIC_IS_BUFFERING])
        assertEquals(4f, pbMetrics[PlaybackCoreDiagnosticSource.METRIC_XRUN_COUNT])
        assertEquals(1f, pbMetrics[PlaybackCoreDiagnosticSource.METRIC_HAS_ERROR])
        val pbJson = playbackSource.collectSnapshotJson("req-pb")
        assertTrue(pbJson.contains("\"hasError\":true"))
        assertTrue(pbJson.contains("\"errorCode\":\"RATE_LIMITED\""))
        playbackSource.stop()

        DiagnosticsGate.setMask(DiagnosticsGate.BIT_PLUGIN_SANDBOX)
        val plRing = DiagnosticsFrameRingBuffer()
        pluginSource.start(plRing)
        PluginDiagnosticCorrelationScope.withCorrelation(requestId = "req-pl", stepId = "step-search-2") {
            pluginSource.sampleNow(plRing, monoNanos = 20_000_000L, stepIndex = 2)
        }
        val plRecords = drainRecords(plRing, t0MonoNanos = 20_000_000L)
        assertEquals(1, plRecords.size)
        val plMetrics = plRecords[0].changed
        assertEquals(2f, plMetrics[PluginRuntimeDiagnosticSource.METRIC_INSTALLED_COUNT])
        assertEquals(1f, plMetrics[PluginRuntimeDiagnosticSource.METRIC_ENABLED_COUNT])
        assertEquals(1f, plMetrics[PluginRuntimeDiagnosticSource.METRIC_COOLING_DOWN_COUNT])
        assertEquals(45_000f, plMetrics[PluginRuntimeDiagnosticSource.METRIC_MAX_COOLDOWN_MS])
        assertEquals(9f, plMetrics[PluginRuntimeDiagnosticSource.METRIC_AUTH_REVISION])
        val plJson = pluginSource.collectSnapshotJson("req-pl")
        assertTrue(plJson.contains("\"stepId\":\"step-search-2\""))
        assertTrue(plJson.contains("\"authRevision\":9"))
        assertTrue(plJson.contains("\"coolingDownCount\":1"))
        pluginSource.stop()
    }

    @Test
    fun `runtime perf source samples strictly inside sampleNow computes gc deltas and records overhead`() = runTest {
        val samples = ArrayDeque(
            listOf(
                RuntimePerfRawSample(120_000, 32_000, 48_000, 18_000, gcCountTotal = 10L, gcTimeMsTotal = 50L, blockingGcCountTotal = 1L),
                RuntimePerfRawSample(125_000, 34_000, 49_000, 20_000, gcCountTotal = 13L, gcTimeMsTotal = 68L, blockingGcCountTotal = 2L),
            ),
        )
        var probeCalls = 0
        var clockNs = 1_000_000L
        val perfSource = RuntimePerfDiagnosticSource(
            probe = RuntimePerfProbe {
                probeCalls++
                clockNs += 350_000L // 350us collector overhead
                samples.removeFirst()
            },
            nanoTimeProvider = { clockNs },
        )
        val ring = DiagnosticsFrameRingBuffer()

        // Gate OFF: sampleNow does not invoke probe or emit frames.
        perfSource.sampleNow(ring, monoNanos = 1_000_000L, stepIndex = 0)
        assertEquals(0, probeCalls)
        assertTrue(drainRecords(ring, t0MonoNanos = 1_000_000L).isEmpty())

        // start() and collectSnapshotJson() never invoke the probe (no UI-thread/background loop).
        DiagnosticsGate.setMask(DiagnosticsGate.BIT_PERF_RUNTIME)
        perfSource.start(ring)
        assertEquals(0, probeCalls)
        assertTrue(perfSource.collectSnapshotJson("req-perf").contains("\"sampleCount\":0"))
        assertEquals(0, probeCalls)

        // Step 1 baseline sample: deltas are 0, memory + collectorOverheadUs emitted.
        perfSource.sampleNow(ring, monoNanos = 10_000_000L, stepIndex = 1)
        assertEquals(1, probeCalls)
        // Step 2 sample: GC deltas computed against Step 1.
        perfSource.sampleNow(ring, monoNanos = 20_000_000L, stepIndex = 2)
        assertEquals(2, probeCalls)

        val records = drainRecords(ring, t0MonoNanos = 10_000_000L)
        assertEquals(2, records.size)
        assertEquals(120_000f, records[0].changed[RuntimePerfDiagnosticSource.METRIC_PSS_TOTAL_KB])
        assertEquals(32_000f, records[0].changed[RuntimePerfDiagnosticSource.METRIC_DALVIK_KB])
        assertEquals(48_000f, records[0].changed[RuntimePerfDiagnosticSource.METRIC_NATIVE_KB])
        assertEquals(18_000f, records[0].changed[RuntimePerfDiagnosticSource.METRIC_GRAPHICS_KB])
        assertEquals(0f, records[0].changed[RuntimePerfDiagnosticSource.METRIC_GC_COUNT_DELTA])
        assertEquals(350f, records[0].changed[RuntimePerfDiagnosticSource.METRIC_COLLECTOR_OVERHEAD_US])

        assertEquals(125_000f, records[1].changed[RuntimePerfDiagnosticSource.METRIC_PSS_TOTAL_KB])
        assertEquals(3f, records[1].changed[RuntimePerfDiagnosticSource.METRIC_GC_COUNT_DELTA])
        assertEquals(18f, records[1].changed[RuntimePerfDiagnosticSource.METRIC_GC_TIME_MS_DELTA])
        assertEquals(1f, records[1].changed[RuntimePerfDiagnosticSource.METRIC_BLOCKING_GC_COUNT_DELTA])

        val perfJson = perfSource.collectSnapshotJson("req-perf")
        assertTrue(perfJson.contains("\"sampleCount\":2"))
        assertTrue(perfJson.contains("\"gcCountDelta\":3"))
        assertTrue(perfJson.contains("\"gcTimeMsDelta\":18"))
        assertTrue(perfJson.contains("\"blockingGcCountDelta\":1"))
        assertTrue(perfJson.contains("\"collectorOverheadUs\":350"))
        perfSource.stop()
        assertEquals(2, probeCalls)
    }

    @Test
    fun `selective single-source activation in DiagnosticsSessionCoordinator keeps all unrelated gate bits at zero`() = runTest {
        val tempDir = Files.createTempDirectory("diag_selective_gate_test").toFile()
        try {
            val allPairs = buildAllNineSources()
            val startedIds = mutableListOf<String>()
            val sampledIds = mutableListOf<String>()
            val stoppedIds = mutableListOf<String>()
            val wrappedSamplers = allPairs.mapTo(LinkedHashSet()) { (_, delegate) ->
                object : DiagnosticsFrameSourceSampler {
                    override val samplerId: String = delegate.samplerId
                    override val requiredGateBits: Long = delegate.requiredGateBits
                    override fun start(sink: DiagnosticsFrameSampleSink) {
                        startedIds += samplerId
                        delegate.start(sink)
                    }
                    override fun stop() {
                        stoppedIds += samplerId
                        delegate.stop()
                    }
                    override fun sampleNow(sink: DiagnosticsFrameSampleSink, monoNanos: Long, stepIndex: Int) {
                        sampledIds += samplerId
                        delegate.sampleNow(sink, monoNanos, stepIndex)
                    }
                }
            }
            val catalog = object : AutomationDiagnosticsCatalog {
                override fun listSources(): List<DiagnosticsSource> = allPairs.map { it.first }
            }

            var nowMs = 1_000L
            val clock = MonotonicClock { nowMs }
            val sessionManager = AdbAutomationSessionManager(clock)
            sessionManager.startSession(setOf(AdbAutomationScope.UI_READ_NAV, AdbAutomationScope.DIAGNOSTICS))
            val lifecycleGuard = AutomationLifecycleGuard(sessionManager, clock).apply {
                onForegroundChanged(true)
                onWindowFocusChanged(true)
                onKeyguardLockedChanged(false)
                onInteractiveChanged(true)
            }
            val registry = AutomationRequestRegistry.createForTesting(clock, sessionManager)
            val bridge = object : UiAutomationHostBridge {
                override fun currentSnapshot() = UiHostSnapshot(revision = 1L, currentPage = "home", currentTab = "home")
                override fun listVisibleElements() = emptyList<UiVisibleElement>()
                override suspend fun listChildren(parentId: String, params: Map<String, String>) = UiChildrenPage()
                override suspend fun executeStep(step: UiNavStepSpec) = UiStepExecutionOutcome(ok = true, newPage = step.to)
                override suspend fun waitForSettled(timeoutMs: Long) = true
                override suspend fun inspectTarget(targetId: String, params: Map<String, String>) =
                    UiTargetInspection(found = true, visible = true, enabled = true, settled = true)
                override suspend fun executeAction(targetId: String, action: String, params: Map<String, String>) =
                    UiActionExecutionOutcome(ok = true, actionExecuted = true)
            }
            val uiEngine = UiAutomationEngine.createForTesting(sessionManager, lifecycleGuard, registry, bridge, clock)
            val packager = StreamingDiagnosticsZipPackager.createForTesting(tempDir, clock)
            val fakeClockSource = object : DiagnosticsClockSource {
                override fun monoNanos(): Long = nowMs * 1_000_000L
                override fun bootNanos(): Long = nowMs * 1_000_000L
                override fun wallEpochMs(): Long = 1_700_000_000_000L + nowMs
            }
            val coordinator = DiagnosticsSessionCoordinator.createForTesting(
                sessionManager = sessionManager,
                lifecycleGuard = lifecycleGuard,
                requestRegistry = registry,
                uiEngine = uiEngine,
                diagnosticsCatalog = catalog,
                frameSamplers = wrappedSamplers,
                zipPackager = packager,
                clock = clock,
                clockSource = fakeClockSource,
            )

            // 1. Single source: perf.runtime -> ONLY BIT_PERF_RUNTIME enabled.
            val prepPerf = coordinator.prepare(
                targetId = null,
                extras = mapOf(
                    "capture" to "trace",
                    "sources" to "perf.runtime",
                    "preRollMs" to "1",
                    "requestId" to "req-only-perf",
                ),
            )
            assertTrue(prepPerf is DiagnosticsPrepareOutcome.Ready)
            assertEquals(DiagnosticsGate.BIT_PERF_RUNTIME, DiagnosticsGate.activeMask)
            assertEquals(listOf("perf.runtime"), startedIds)
            assertFalse(DiagnosticsGate.isAnyEnabled(DiagnosticsGate.BIT_ALL and DiagnosticsGate.BIT_PERF_RUNTIME.inv()))

            val startPerf = coordinator.start("req-only-perf")
            assertTrue(startPerf is DiagnosticsStartOutcome.Completed)
            assertEquals(DiagnosticsGate.BIT_NONE, DiagnosticsGate.activeMask)
            assertEquals(listOf("perf.runtime"), stoppedIds)
            assertEquals(listOf("perf.runtime"), sampledIds)

            // 2. Single source: artwork.cover -> ONLY BIT_ARTWORK_COVER enabled.
            startedIds.clear()
            stoppedIds.clear()
            val prepCover = coordinator.prepare(
                targetId = null,
                extras = mapOf("capture" to "trace", "sources" to "artwork.cover", "requestId" to "req-only-cover"),
            )
            assertTrue(prepCover is DiagnosticsPrepareOutcome.Ready)
            assertEquals(DiagnosticsGate.BIT_ARTWORK_COVER, DiagnosticsGate.activeMask)
            assertEquals(listOf("artwork.cover"), startedIds)
            coordinator.start("req-only-cover")
            assertEquals(DiagnosticsGate.BIT_NONE, DiagnosticsGate.activeMask)

            // 3. Two selected sources: perf.runtime,playback.core -> ONLY those two bits enabled.
            startedIds.clear()
            val prepPair = coordinator.prepare(
                targetId = null,
                extras = mapOf("capture" to "trace", "sources" to "perf.runtime,playback.core", "requestId" to "req-pair"),
            )
            assertTrue(prepPair is DiagnosticsPrepareOutcome.Ready)
            val expectedPairMask = DiagnosticsGate.BIT_PERF_RUNTIME or DiagnosticsGate.BIT_PLAYBACK
            assertEquals(expectedPairMask, DiagnosticsGate.activeMask)
            assertEquals(setOf("perf.runtime", "playback.core"), startedIds.toSet())
            coordinator.start("req-pair")
            assertEquals(DiagnosticsGate.BIT_NONE, DiagnosticsGate.activeMask)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    private fun buildAllNineSources(): List<Pair<DiagnosticsSource, DiagnosticsFrameSourceSampler>> {
        val noOpScheduler = object : NavFrameScheduler {
            override fun start(onFrame: (Long) -> Unit) = Unit
            override fun stop() = Unit
        }
        val nav = NavTransitionDiagnosticSource(sampleStateProvider = { null }, frameScheduler = noOpScheduler)
        val frame = FrameTimingDiagnosticSource(activityProvider = { null })
        val cover = ArtworkCoverDiagnosticSource()
        val fluid = ArtworkFluidDiagnosticSource()
        val glass = LiquidGlassDiagnosticSource()
        val gesture = GestureNavDiagnosticSource(sampleStateProvider = { null })
        val playback = PlaybackCoreDiagnosticSource(playbackStateProvider = { PlaybackUiState() })
        val plugin = PluginRuntimeDiagnosticSource(
            pluginManager = null,
            rateLimitInspector = com.amplayer.navidrome.core.source.NoOpPluginRateLimitInspector,
        )
        val perf = RuntimePerfDiagnosticSource(
            probe = RuntimePerfProbe { RuntimePerfRawSample(100, 20, 30, 10, 0L, 0L, 0L) },
        )
        return listOf(
            nav to nav,
            frame to frame,
            cover to cover,
            fluid to fluid,
            glass to glass,
            gesture to gesture,
            playback to playback,
            plugin to plugin,
            perf to perf,
        )
    }

    private fun drainRecords(
        ring: DiagnosticsFrameRingBuffer,
        t0MonoNanos: Long,
    ): List<DiagnosticsFrameDeltaRecord> {
        val encoder = DiagnosticsFrameDeltaEncoder(t0MonoNanos = t0MonoNanos)
        val out = mutableListOf<DiagnosticsFrameDeltaRecord>()
        ring.drainAll(encoder) { out += it }
        return out
    }

    private class FakePluginManager(
        plugins: ImmutableList<InstalledPlugin>,
        initialAuthRevision: Long,
    ) : PluginManager {
        override val installedPlugins: StateFlow<ImmutableList<InstalledPlugin>> = MutableStateFlow(plugins)
        override val authRevision: StateFlow<Long> = MutableStateFlow(initialAuthRevision)
        override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
        override suspend fun previewPluginFromSource(sourceCode: String, srcUrl: String?): Result<PluginPreviewInfo> =
            Result.failure(UnsupportedOperationException())
        override suspend fun previewPluginFromUrl(url: String): Result<PluginPreviewInfo> =
            Result.failure(UnsupportedOperationException())
        override suspend fun confirmInstallPlugin(preview: PluginPreviewInfo): Result<PluginImportResult> =
            Result.failure(UnsupportedOperationException())
        override suspend fun updatePluginFromUrl(pluginId: String): Result<PluginImportResult> =
            Result.failure(UnsupportedOperationException())
        override suspend fun setPluginEnabled(pluginId: String, enabled: Boolean): Result<Unit> = Result.success(Unit)
        override suspend fun uninstallPlugin(pluginId: String): Result<Unit> = Result.success(Unit)
        override suspend fun attachEnhancer(primaryPluginId: String, enhancerPluginId: String?): Result<Unit> =
            Result.success(Unit)
        override suspend fun getUserVariables(pluginId: String): Map<String, String> = emptyMap()
        override suspend fun saveUserVariables(pluginId: String, values: Map<String, String>): Result<PluginAuthState> =
            Result.success(PluginAuthState())
        override suspend fun startQrLogin(pluginId: String): Result<PluginQrSession> =
            Result.failure(UnsupportedOperationException())
        override suspend fun pollQrLogin(pluginId: String, key: String): Result<PluginQrPollResult> =
            Result.failure(UnsupportedOperationException())
        override suspend fun submitWebAuthCookies(
            pluginId: String,
            cookiesByDomain: Map<String, Map<String, String>>,
            rawCookieHeader: String?,
        ): Result<PluginAuthState> = Result.success(PluginAuthState())
        override suspend fun refreshAuthStatus(pluginId: String): Result<PluginAuthState> =
            Result.success(PluginAuthState())
        override suspend fun logoutPlugin(pluginId: String): Result<PluginAuthState> =
            Result.success(PluginAuthState())
        override suspend fun exportBackupManifest(includeLocalScripts: Boolean): List<PluginBackupEntry> = emptyList()
        override suspend fun restoreBackupManifest(entries: List<PluginBackupEntry>): Result<Int> = Result.success(0)
    }
}
