package com.amplayer.navidrome.core.automation.capture

import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsClockSource
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsFrameSampleSink
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsFrameSourceSampler
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsSummary
import com.amplayer.navidrome.core.automation.navigation.UiAutomationEngine
import com.amplayer.navidrome.core.automation.navigation.UiNavActions
import com.amplayer.navidrome.core.automation.navigation.UiNavStepSpec
import com.amplayer.navidrome.core.automation.navigation.UiVisibleElement
import com.amplayer.navidrome.core.automation.protocol.AutomationJson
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
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsSourceDescriptor
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class DiagnosticsSessionCoordinatorTraceTest {

    @get:Rule
    val tempFolder: TemporaryFolder = TemporaryFolder()

    private class AdvancingClock(var nowMs: Long = 10_000L) : MonotonicClock, DiagnosticsClockSource {
        override fun elapsedRealtimeMillis(): Long = nowMs
        override fun monoNanos(): Long = nowMs * 1_000_000L
        override fun bootNanos(): Long = nowMs * 1_000_000L
        override fun wallEpochMs(): Long = 1_700_000_000_000L + nowMs
    }

    private class FakeFrameTimingSampler(
        private val clock: AdvancingClock,
        private val flushOnStopFrameOffsetsMs: List<Pair<Long, Float>> = emptyList(),
        private val advanceClockOnRollSample: Boolean = false,
    ) : DiagnosticsFrameSourceSampler {
        override val samplerId: String = "ui.frame_timing"
        override val requiredGateBits: Long = DiagnosticsGate.BIT_RENDER_METRICS

        var startCount: Int = 0
        var stopCount: Int = 0
        private var sink: DiagnosticsFrameSampleSink? = null
        private var durationKey: Int = -1
        private var budgetKey: Int = -1
        private var startMonoNs: Long = 0L

        override fun start(sink: DiagnosticsFrameSampleSink) {
            startCount++
            this.sink = sink
            durationKey = sink.registerMetricKey("frame.duration.ms")
            budgetKey = sink.registerMetricKey("frame.budget.ms")
            startMonoNs = clock.monoNanos()
        }

        override fun sampleNow(sink: DiagnosticsFrameSampleSink, monoNanos: Long, stepIndex: Int) {
            if (advanceClockOnRollSample && stepIndex == -1) {
                clock.nowMs += 10L
            }
        }

        fun emitFrame(monoNanos: Long = clock.monoNanos(), durationMs: Float = 6.2f, janky: Boolean = false) {
            val activeSink = sink ?: return
            if (!DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_RENDER_METRICS)) return
            if (!activeSink.beginFrame(monoNanos = monoNanos, stepIndex = -1, frameDurationMs = durationMs, janky = janky)) return
            activeSink.putMetric(durationKey, durationMs)
            activeSink.putMetric(budgetKey, 8.333f)
            activeSink.commitFrame()
        }

        override fun stop() {
            stopCount++
            for ((offsetMs, durationMs) in flushOnStopFrameOffsetsMs) {
                emitFrame(monoNanos = startMonoNs + offsetMs * 1_000_000L, durationMs = durationMs, janky = durationMs > 8.333f)
            }
            sink = null
        }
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
    fun `one-shot trace goto and act align runStartedAtRelativeMs and step windows to produce timedFrameCount and actionMetrics`() = runTest {
        val clock = AdvancingClock(nowMs = 50_000L)
        val sessionManager = AdbAutomationSessionManager(clock).apply {
            startSession(setOf(AdbAutomationScope.UI_READ_NAV, AdbAutomationScope.UI_ACT, AdbAutomationScope.DIAGNOSTICS))
        }
        val guard = AutomationLifecycleGuard(sessionManager, clock).apply {
            onForegroundChanged(true)
            onWindowFocusChanged(true)
            onKeyguardLockedChanged(false)
            onInteractiveChanged(true)
        }
        val registry = AutomationRequestRegistry.createForTesting(clock, sessionManager)
        lateinit var frameSampler: FakeFrameTimingSampler

        // Simulate real prepare() snapshot latency (advances clock by 18ms before startInternal runs).
        val slowSnapshotSource = object : DiagnosticsSource {
            override val descriptor = DiagnosticsSourceDescriptor(
                id = "ui.frame_timing",
                domain = "render",
                gateBit = DiagnosticsGate.BIT_RENDER_METRICS,
                summary = "Frame timing snapshot",
            )

            override suspend fun collectSnapshotJson(correlationId: String?, maxBytes: Int): String {
                clock.nowMs += 18L
                return """{"active":true}"""
            }
        }
        val catalog = object : AutomationDiagnosticsCatalog {
            override fun listSources(): List<DiagnosticsSource> = listOf(slowSnapshotSource)
        }

        val bridge = object : UiAutomationHostBridge {
            override fun currentSnapshot() = UiHostSnapshot(revision = 1L, currentPage = "home", currentTab = "home")
            override fun listVisibleElements() = emptyList<UiVisibleElement>()
            override suspend fun listChildren(parentId: String, params: Map<String, String>) = UiChildrenPage()
            override suspend fun executeStep(step: UiNavStepSpec): UiStepExecutionOutcome {
                // Frame at exact step start boundary (must not be swallowed by pre_roll!)
                frameSampler.emitFrame(durationMs = 5.4f)
                clock.nowMs += 16L
                frameSampler.emitFrame(durationMs = 7.1f)
                clock.nowMs += 16L
                return UiStepExecutionOutcome(ok = true, newPage = step.to)
            }

            override suspend fun waitForSettled(timeoutMs: Long): Boolean {
                clock.nowMs += 8L
                frameSampler.emitFrame(durationMs = 6.0f)
                return true
            }

            override suspend fun inspectTarget(targetId: String, params: Map<String, String>) =
                UiTargetInspection(found = true, visible = true, enabled = true, settled = true)

            override suspend fun executeAction(targetId: String, action: String, params: Map<String, String>): UiActionExecutionOutcome {
                // Frame at exact act start boundary + mid-action frame
                frameSampler.emitFrame(durationMs = 5.8f)
                clock.nowMs += 12L
                frameSampler.emitFrame(durationMs = 9.5f, janky = true)
                clock.nowMs += 8L
                return UiActionExecutionOutcome(ok = true, actionExecuted = true, visible = true, enabled = true)
            }
        }

        frameSampler = FakeFrameTimingSampler(clock, advanceClockOnRollSample = true)
        val packager = StreamingDiagnosticsZipPackager.createForTesting(File(tempFolder.root, "trace_one_shot"), clock)
        val engine = UiAutomationEngine.createForTesting(sessionManager, guard, registry, bridge, clock)
        val coordinator = DiagnosticsSessionCoordinator.createForTesting(
            sessionManager = sessionManager,
            lifecycleGuard = guard,
            requestRegistry = registry,
            uiEngine = engine,
            diagnosticsCatalog = catalog,
            frameSamplers = setOf(frameSampler),
            zipPackager = packager,
            clock = clock,
            clockSource = clock,
        )

        // 1. One-shot goto with capture=trace and non-zero preRoll/postRoll.
        val gotoOutcome = coordinator.runOneShotGoto(
            targetId = "library.albums",
            extras = mapOf("capture" to "trace", "preRollMs" to "20", "postRollMs" to "20", "requestId" to "trace-goto-1"),
        )
        assertTrue("Expected one-shot trace goto to complete: $gotoOutcome", gotoOutcome is DiagnosticsStartOutcome.Completed)
        val gotoSummary = (gotoOutcome as DiagnosticsStartOutcome.Completed).response.summary
        assertNotNull(gotoSummary)
        assertNull("One-shot trace must not misclassify frames as PRE_SESSION", gotoSummary!!.preSessionMetrics)
        assertTrue("Expected timedFrameCount > 0, was ${gotoSummary.timedFrameCount}", gotoSummary.timedFrameCount >= 3)
        assertNotNull("Expected non-null actionMetrics in one-shot trace goto", gotoSummary.actionMetrics)
        assertTrue("Expected actionMetrics.timedFrameCount >= 3", gotoSummary.actionMetrics!!.timedFrameCount >= 3)

        // Verify streamed ZIP summary.json matches.
        val zipBytes = ByteArrayOutputStream()
        assertEquals(ArtifactStreamOutcome.Streamed, coordinator.streamArtifactsZip("trace-goto-1", zipBytes))
        val summaryFromZip = AutomationJson.decodeFromString<DiagnosticsSummary>(
            readZipEntries(zipBytes.toByteArray())[StreamingDiagnosticsZipPackager.FILE_SUMMARY_JSON]!!,
        )
        assertEquals(gotoSummary.timedFrameCount, summaryFromZip.timedFrameCount)
        assertNotNull(summaryFromZip.actionMetrics)

        // 2. One-shot act with capture=trace.
        val actOutcome = coordinator.runOneShotAct(
            targetId = "library.album.detail.back",
            action = UiNavActions.CLICK,
            extras = mapOf("capture" to "trace", "preRollMs" to "15", "postRollMs" to "15", "requestId" to "trace-act-1"),
        )
        assertTrue("Expected one-shot trace act to complete: $actOutcome", actOutcome is DiagnosticsStartOutcome.Completed)
        val actSummary = (actOutcome as DiagnosticsStartOutcome.Completed).response.summary
        assertNotNull(actSummary)
        assertNull(actSummary!!.preSessionMetrics)
        assertTrue("Expected timedFrameCount >= 2 for act trace", actSummary.timedFrameCount >= 2)
        assertNotNull("Expected non-null actionMetrics for act trace", actSummary.actionMetrics)
        assertTrue("Expected actionMetrics.timedFrameCount >= 2", actSummary.actionMetrics!!.timedFrameCount >= 2)
        assertEquals(1, actSummary.actionMetrics!!.jankyFrameCount)
        assertEquals(DiagnosticsGate.BIT_NONE, DiagnosticsGate.activeMask)
    }

    @Test
    fun `frames flushed during sampler stop are captured into trace summary while video pre_session isolation remains intact`() = runTest {
        val clock = AdvancingClock(nowMs = 80_000L)
        val sessionManager = AdbAutomationSessionManager(clock).apply {
            startSession(setOf(AdbAutomationScope.UI_READ_NAV, AdbAutomationScope.DIAGNOSTICS, AdbAutomationScope.SCREENRECORD))
        }
        val guard = AutomationLifecycleGuard(sessionManager, clock).apply {
            onForegroundChanged(true)
            onWindowFocusChanged(true)
            onKeyguardLockedChanged(false)
            onInteractiveChanged(true)
        }
        val registry = AutomationRequestRegistry.createForTesting(clock, sessionManager)
        // Emits two frames ONLY when stop() flushes them, simulating in-flight FrameMetrics callbacks.
        val flushOnlySampler = FakeFrameTimingSampler(
            clock = clock,
            flushOnStopFrameOffsetsMs = listOf(10L to 6.0f, 18L to 7.0f),
        )
        val bridge = object : UiAutomationHostBridge {
            override fun currentSnapshot() = UiHostSnapshot(revision = 1L, currentPage = "home", currentTab = "home")
            override fun listVisibleElements() = emptyList<UiVisibleElement>()
            override suspend fun listChildren(parentId: String, params: Map<String, String>) = UiChildrenPage()
            override suspend fun executeStep(step: UiNavStepSpec): UiStepExecutionOutcome {
                clock.nowMs += 30L
                return UiStepExecutionOutcome(ok = true, newPage = step.to)
            }

            override suspend fun waitForSettled(timeoutMs: Long) = true
            override suspend fun inspectTarget(targetId: String, params: Map<String, String>) =
                UiTargetInspection(found = true, visible = true, enabled = true, settled = true)

            override suspend fun executeAction(targetId: String, action: String, params: Map<String, String>) =
                UiActionExecutionOutcome(ok = true, actionExecuted = true)
        }

        val packager = StreamingDiagnosticsZipPackager.createForTesting(File(tempFolder.root, "trace_flush"), clock)
        val engine = UiAutomationEngine.createForTesting(sessionManager, guard, registry, bridge, clock)
        val coordinator = DiagnosticsSessionCoordinator.createForTesting(
            sessionManager = sessionManager,
            lifecycleGuard = guard,
            requestRegistry = registry,
            uiEngine = engine,
            frameSamplers = setOf(flushOnlySampler),
            zipPackager = packager,
            clock = clock,
            clockSource = clock,
            videoDependencies = VideoCaptureDependencies(screenrecordProbe = ScreenrecordAvailabilityProbe { true }),
        )

        // One-shot trace must drain frames flushed during sampler.stop() BEFORE ringBuffer.drainAll().
        val traceOut = coordinator.runOneShotGoto("library.albums", mapOf("capture" to "trace", "requestId" to "trace-flush-1"))
        assertTrue(traceOut is DiagnosticsStartOutcome.Completed)
        val traceSummary = (traceOut as DiagnosticsStartOutcome.Completed).response.summary!!
        assertEquals(2, traceSummary.timedFrameCount)
        assertNotNull(traceSummary.actionMetrics)
        assertEquals(2, traceSummary.actionMetrics!!.timedFrameCount)

        // Two-step video prepare -> 2000ms screenrecord startup -> start must STILL isolate pre_session frames.
        val videoSampler = FakeFrameTimingSampler(clock)
        val videoCoordinator = DiagnosticsSessionCoordinator.createForTesting(
            sessionManager = sessionManager,
            lifecycleGuard = guard,
            requestRegistry = registry,
            uiEngine = engine,
            frameSamplers = setOf(videoSampler),
            zipPackager = packager,
            clock = clock,
            clockSource = clock,
            videoDependencies = VideoCaptureDependencies(screenrecordProbe = ScreenrecordAvailabilityProbe { true }),
        )
        val prep = videoCoordinator.prepare("library.albums", mapOf("capture" to "video", "requestId" to "vid-presession-1"))
        assertTrue(prep is DiagnosticsPrepareOutcome.Ready)
        clock.nowMs += 200L
        videoSampler.emitFrame(durationMs = 40.0f, janky = true)
        clock.nowMs += 1_800L
        val started = videoCoordinator.start("vid-presession-1")
        assertTrue(started is DiagnosticsStartOutcome.Completed)
        val videoSummary = (started as DiagnosticsStartOutcome.Completed).response.summary!!
        assertNotNull("Video mode must still isolate prepare->start noise into preSessionMetrics", videoSummary.preSessionMetrics)
        assertEquals(1, videoSummary.preSessionMetrics!!.timedFrameCount)
        assertEquals(0, videoSummary.jankyFrameCount)
    }

    @Test
    fun `selective sources extra preserves strict gate bit and sampler isolation`() = runTest {
        val clock = AdvancingClock(nowMs = 90_000L)
        val sessionManager = AdbAutomationSessionManager(clock).apply {
            startSession(setOf(AdbAutomationScope.UI_READ_NAV, AdbAutomationScope.DIAGNOSTICS))
        }
        val guard = AutomationLifecycleGuard(sessionManager, clock).apply {
            onForegroundChanged(true)
            onWindowFocusChanged(true)
            onKeyguardLockedChanged(false)
            onInteractiveChanged(true)
        }
        val registry = AutomationRequestRegistry.createForTesting(clock, sessionManager)
        val frameSampler = FakeFrameTimingSampler(clock)
        var perfStarted = false
        var perfStopped = false
        val perfSampler = object : DiagnosticsFrameSourceSampler {
            override val samplerId: String = "perf.runtime"
            override val requiredGateBits: Long = DiagnosticsGate.BIT_PERF_RUNTIME
            override fun start(sink: DiagnosticsFrameSampleSink) { perfStarted = true }
            override fun stop() { perfStopped = true }
        }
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
        val packager = StreamingDiagnosticsZipPackager.createForTesting(File(tempFolder.root, "trace_sel"), clock)
        val engine = UiAutomationEngine.createForTesting(sessionManager, guard, registry, bridge, clock)
        val coordinator = DiagnosticsSessionCoordinator.createForTesting(
            sessionManager = sessionManager,
            lifecycleGuard = guard,
            requestRegistry = registry,
            uiEngine = engine,
            frameSamplers = setOf(frameSampler, perfSampler),
            zipPackager = packager,
            clock = clock,
            clockSource = clock,
        )

        val prep = coordinator.prepare(
            targetId = null,
            extras = mapOf("capture" to "trace", "sources" to "perf.runtime", "requestId" to "trace-sel-1"),
        )
        assertTrue(prep is DiagnosticsPrepareOutcome.Ready)
        assertEquals(DiagnosticsGate.BIT_PERF_RUNTIME, DiagnosticsGate.activeMask)
        assertTrue(perfStarted)
        assertEquals(0, frameSampler.startCount)
        assertFalse(DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_RENDER_METRICS))

        val completed = coordinator.start("trace-sel-1")
        assertTrue(completed is DiagnosticsStartOutcome.Completed)
        assertTrue(perfStopped)
        assertEquals(0, frameSampler.stopCount)
        assertEquals(DiagnosticsGate.BIT_NONE, DiagnosticsGate.activeMask)
    }

    private fun readZipEntries(bytes: ByteArray): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                out[entry.name] = zis.readBytes().toString(Charsets.UTF_8)
                zis.closeEntry()
            }
        }
        return out
    }
}
