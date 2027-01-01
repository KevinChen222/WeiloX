package com.amplayer.navidrome.core.automation.capture

import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsCaptureMode
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsCaptureStatuses
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsClockAnchorDto
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsFrameDeltaRecord
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsFrameSampleSink
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsFrameSourceSampler
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsLogLine
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsManifest
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsPrepareResponse
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsStartResponse
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsStepEntry
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsSummary
import com.amplayer.navidrome.core.automation.diagnostics.ShotIndexEntry
import com.amplayer.navidrome.core.automation.navigation.UiAutomationEngine
import com.amplayer.navidrome.core.automation.navigation.UiNavStepSpec
import com.amplayer.navidrome.core.automation.navigation.UiVisibleElement
import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.automation.protocol.AutomationRequestRegistry
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleGuard
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.automation.spi.UiActionExecutionOutcome
import com.amplayer.navidrome.core.automation.spi.UiAutomationHostBridge
import com.amplayer.navidrome.core.automation.spi.UiChildrenPage
import com.amplayer.navidrome.core.automation.spi.UiHostSnapshot
import com.amplayer.navidrome.core.automation.spi.UiStepExecutionOutcome
import com.amplayer.navidrome.core.automation.spi.UiTargetInspection
import com.amplayer.navidrome.core.automation.transport.DebugDiagnosticsRouteHandler
import com.amplayer.navidrome.core.automation.transport.DebugNavigationRouteHandler
import com.amplayer.navidrome.core.automation.transport.DebugProviderDispatcher
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StreamingDiagnosticsZipPackagerTest {

    @get:Rule
    val tempFolder: TemporaryFolder = TemporaryFolder()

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
    fun `streams valid ZIP with STORED PNG and MP4 CRC32 verified by ZipInputStream and ZipFile`() {
        val clock = FakeClock()
        val cacheDir = File(tempFolder.root, "adb_diag")
        val packager = StreamingDiagnosticsZipPackager.createForTesting(cacheDir, clock)

        val pngBytes = ShotCaptureCoordinatorTest.buildMinimalValidPng(width = 720, height = 1280)
        val pngCrc = CRC32().apply { update(pngBytes) }.value
        val pngFile = File(tempFolder.root, "shot_01_start.png").apply { writeBytes(pngBytes) }

        val mp4Bytes = byteArrayOf(0x00, 0x00, 0x00, 0x18, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte())
        val mp4Crc = CRC32().apply { update(mp4Bytes) }.value
        val mp4File = File(tempFolder.root, "screen.mp4").apply { writeBytes(mp4Bytes) }

        val shotEntry = ShotIndexEntry(
            node = 1,
            checkpoint = "start",
            fileName = "shot_01_start.png",
            stepIndex = 0,
            tRequestedMs = 0L,
            tCapturedMs = 25L,
            width = 720,
            height = 1280,
            sizeBytes = pngBytes.size.toLong(),
            crc32 = pngCrc,
        )

        val payload = buildSamplePayload(
            requestId = "bundle-full-1",
            mode = DiagnosticsCaptureMode.SHOTS,
            shots = listOf(StoredShotAsset(shotEntry, pngFile)),
            video = StoredVideoAsset(
                file = mp4File,
                sizeBytes = mp4Bytes.size.toLong(),
                crc32 = mp4Crc,
                videoIndexJsonl = """{"frame":0,"tMs":0}""" + "\n",
            ),
        )
        packager.commitBundle(payload)

        // Stream ZIP twice to prove repeat re-download within TTL works cleanly.
        val zipBytes1 = ByteArrayOutputStream().also { assertTrue(packager.streamBundleZip("bundle-full-1", it)) }.toByteArray()
        val zipBytes2 = ByteArrayOutputStream().also { assertTrue(packager.streamBundleZip("bundle-full-1", it)) }.toByteArray()
        assertTrue(zipBytes1.isNotEmpty())
        assertEquals(zipBytes1.size, zipBytes2.size)

        // Verify with real ZipInputStream.
        val extracted = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(zipBytes1)).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                extracted[entry.name] = zis.readBytes()
                zis.closeEntry()
            }
        }

        val expectedNames = listOf(
            "manifest.json",
            "steps.jsonl",
            "frames.jsonl",
            "logs.jsonl",
            "summary.json",
            "shots/shot_01_start.png",
            "shot-index.jsonl",
            "screen.mp4",
            "video-index.jsonl",
        )
        assertEquals(expectedNames, extracted.keys.toList())
        assertArrayEquals(pngBytes, extracted["shots/shot_01_start.png"])
        assertArrayEquals(mp4Bytes, extracted["screen.mp4"])

        // Verify STORED vs DEFLATED methods and CRC32 via ZipFile central directory.
        val zipDiskFile = File(tempFolder.root, "verified.zip").apply { writeBytes(zipBytes1) }
        ZipFile(zipDiskFile).use { zf ->
            val pngZipEntry = zf.getEntry("shots/shot_01_start.png")
            assertEquals(ZipEntry.STORED, pngZipEntry.method)
            assertEquals(pngCrc, pngZipEntry.crc)
            assertEquals(pngBytes.size.toLong(), pngZipEntry.size)

            val mp4ZipEntry = zf.getEntry("screen.mp4")
            assertEquals(ZipEntry.STORED, mp4ZipEntry.method)
            assertEquals(mp4Crc, mp4ZipEntry.crc)
            assertEquals(mp4Bytes.size.toLong(), mp4ZipEntry.size)

            assertEquals(ZipEntry.DEFLATED, zf.getEntry("manifest.json").method)
            assertEquals(ZipEntry.DEFLATED, zf.getEntry("frames.jsonl").method)
            assertEquals(ZipEntry.DEFLATED, zf.getEntry("summary.json").method)
        }

        val manifest = AutomationJson.decodeFromString<DiagnosticsManifest>(extracted["manifest.json"]!!.toString(Charsets.UTF_8))
        assertEquals("bundle-full-1", manifest.requestId)
        assertEquals(1, manifest.shotCount)
        assertTrue(manifest.hasVideo)
        assertEquals(StreamingDiagnosticsZipPackager.FILE_SCREEN_MP4, manifest.videoFile)
        assertEquals(StreamingDiagnosticsZipPackager.FILE_VIDEO_INDEX_JSONL, manifest.videoIndexFile)
    }

    @Test
    fun `LRU cache evicts by max bundle count TTL and aggressive trimCache`() {
        val clock = FakeClock(nowMs = 1_000L)
        val cacheDir = File(tempFolder.root, "adb_diag_lru")
        val packager = StreamingDiagnosticsZipPackager.createForTesting(
            cacheRootDir = cacheDir,
            clock = clock,
            maxBundles = 3,
            maxTotalBytes = 10L * 1024L * 1024L,
            bundleTtlMs = 60_000L,
        )

        for (i in 1..4) {
            clock.nowMs += 1_000L
            packager.commitBundle(buildSamplePayload("req-$i", DiagnosticsCaptureMode.TRACE))
        }
        // Max 3 bundles -> req-1 evicted.
        assertFalse(packager.hasBundle("req-1"))
        assertEquals(listOf("req-2", "req-3", "req-4"), packager.cachedBundleIds())
        assertFalse(File(cacheDir, "req-1").exists())

        // Touch req-2 via streaming so req-3 becomes LRU, then insert req-5 -> req-3 evicted.
        assertTrue(packager.streamBundleZip("req-2", ByteArrayOutputStream()))
        clock.nowMs += 1_000L
        packager.commitBundle(buildSamplePayload("req-5", DiagnosticsCaptureMode.TRACE))
        assertTrue(packager.hasBundle("req-2"))
        assertFalse(packager.hasBundle("req-3"))

        // Advance past TTL -> all expired bundles evicted on trimCache.
        clock.nowMs += 120_000L
        packager.trimCache(aggressive = false)
        assertTrue(packager.cachedBundleIds().isEmpty())

        // Aggressive trimCache immediately clears active non-streaming bundles.
        packager.commitBundle(buildSamplePayload("req-fresh", DiagnosticsCaptureMode.TRACE))
        assertTrue(packager.hasBundle("req-fresh"))
        packager.trimCache(aggressive = true)
        assertFalse(packager.hasBundle("req-fresh"))
    }

    @Test
    fun `dispatcher prepare ready goto diagnose=true resets DiagnosticsGate and aborts cleanly on sensitive screen`() = runTest {
        val clock = FakeClock()
        val sessionManager = AdbAutomationSessionManager(clock)
        sessionManager.startSession(setOf(AdbAutomationScope.UI_READ_NAV, AdbAutomationScope.DIAGNOSTICS))
        val guard = AutomationLifecycleGuard(sessionManager, clock)
        guard.onForegroundChanged(true)
        guard.onWindowFocusChanged(true)
        val registry = AutomationRequestRegistry.createForTesting(clock, sessionManager)

        var snap = UiHostSnapshot(revision = 1L, currentPage = "home", currentTab = "home")
        val bridge = object : UiAutomationHostBridge {
            override fun currentSnapshot(): UiHostSnapshot = snap
            override fun listVisibleElements() = emptyList<UiVisibleElement>()
            override suspend fun listChildren(parentId: String, params: Map<String, String>) = UiChildrenPage()
            override suspend fun executeStep(step: UiNavStepSpec): UiStepExecutionOutcome {
                snap = snap.copy(revision = snap.revision + 1L, currentPage = step.to)
                return UiStepExecutionOutcome(ok = true, newPage = step.to)
            }
            override suspend fun waitForSettled(timeoutMs: Long): Boolean = true
            override suspend fun inspectTarget(targetId: String, params: Map<String, String>) =
                UiTargetInspection(found = true, visible = true, enabled = true, settled = true)
            override suspend fun executeAction(targetId: String, action: String, params: Map<String, String>) =
                UiActionExecutionOutcome(ok = true, actionExecuted = true)
        }

        var samplerStarted = false
        var samplerStopped = false
        val sampler = object : DiagnosticsFrameSourceSampler {
            override val samplerId: String = "test.sampler"
            override val requiredGateBits: Long = DiagnosticsGate.BIT_UI_STATE
            private var keyId = -1
            override fun start(sink: DiagnosticsFrameSampleSink) {
                samplerStarted = true
                keyId = sink.registerMetricKey("library.title.overlay.alpha")
            }
            override fun stop() {
                samplerStopped = true
            }
            override fun sampleNow(sink: DiagnosticsFrameSampleSink, monoNanos: Long, stepIndex: Int) {
                if (sink.beginFrame(monoNanos, stepIndex, 8.0f, false)) {
                    sink.putMetric(keyId, 1.0f)
                    sink.commitFrame()
                }
            }
        }

        val packager = StreamingDiagnosticsZipPackager.createForTesting(File(tempFolder.root, "adb_diag_int"), clock)
        val engine = UiAutomationEngine.createForTesting(sessionManager, guard, registry, bridge, clock)
        val coordinator = DiagnosticsSessionCoordinator.createForTesting(
            sessionManager = sessionManager,
            lifecycleGuard = guard,
            requestRegistry = registry,
            uiEngine = engine,
            frameSamplers = setOf(sampler),
            zipPackager = packager,
            clock = clock,
        )
        val navHandler = DebugNavigationRouteHandler(sessionManager, engine)
        val diagHandler = DebugDiagnosticsRouteHandler(sessionManager, coordinator)
        val dispatcher = DebugProviderDispatcher.createForTesting(
            sessionManager = sessionManager,
            lifecycleGuard = guard,
            requestRegistry = registry,
            navigationRouteHandler = navHandler,
            diagnosticsRouteHandler = diagHandler,
        )

        // Idle gate MUST be 0L.
        assertEquals(DiagnosticsGate.BIT_NONE, DiagnosticsGate.activeMask)

        // shots mode denied without SCREENSHOTS scope.
        val shotsDenied = dispatcher.dispatchCall("prepare", "library.albums", mapOf("capture" to "shots"))
        assertFalse(shotsDenied.ok)
        assertEquals(AutomationErrorCodes.SCOPE_DENIED, shotsDenied.errorCode)

        // goto with diagnose=true defaults strictly to trace and stores downloadable ZIP.
        val gotoDiag = dispatcher.dispatchCall(
            method = "goto",
            arg = "library.albums",
            extras = mapOf("diagnose" to "true", "requestId" to "diag-goto-1"),
        )
        assertTrue(gotoDiag.ok)
        val startDto = AutomationJson.decodeFromString<DiagnosticsStartResponse>(gotoDiag.json)
        assertEquals(DiagnosticsCaptureMode.TRACE, startDto.captureMode)
        assertTrue(startDto.artifactReady)
        assertTrue(samplerStarted && samplerStopped)
        assertEquals(DiagnosticsGate.BIT_NONE, DiagnosticsGate.activeMask)

        // Artifact ZIP streams cleanly via dispatcher.
        val out = ByteArrayOutputStream()
        val streamOutcome = dispatcher.streamArtifactZip("/v1/artifacts/diag-goto-1", out)
        assertTrue(streamOutcome is ArtifactStreamOutcome.Streamed)
        assertTrue(out.toByteArray().isNotEmpty())

        // prepare -> /v1/ready -> sensitive screen abort sets aborted_sensitive and resets gate to 0L.
        sessionManager.setScopeEnabled(AdbAutomationScope.SCREENSHOTS, true)
        val prepRes = dispatcher.dispatchCall(
            "prepare", "library.albums", mapOf("capture" to "shots", "requestId" to "diag-sens-1"),
        )
        assertTrue(prepRes.ok)
        val prepDto = AutomationJson.decodeFromString<DiagnosticsPrepareResponse>(prepRes.json)
        assertTrue(prepDto.ready)
        assertTrue(DiagnosticsGate.isAnyActive())

        val readyOk = dispatcher.dispatchReadUri("/v1/ready/diag-sens-1")
        assertEquals("ready\n", readyOk.json)

        // Entering sensitive screen while prepared aborts capture cleanly and resets DiagnosticsGate.
        guard.enterSensitiveScreen("login_password")
        assertEquals(DiagnosticsGate.BIT_NONE, DiagnosticsGate.activeMask)
        val readyAfterSensitive = dispatcher.dispatchReadUri("/v1/ready/diag-sens-1")
        assertTrue(readyAfterSensitive.json.startsWith("not_ready:"))
        val nextShotAfterAbort = dispatcher.dispatchReadUri("/v1/next-shot/diag-sens-1")
        assertEquals(ShotCaptureCoordinator.DONE_LINE, nextShotAfterAbort.json)
    }

    private fun buildSamplePayload(
        requestId: String,
        mode: DiagnosticsCaptureMode,
        shots: List<StoredShotAsset> = emptyList(),
        video: StoredVideoAsset? = null,
    ): DiagnosticsBundlePayload {
        val manifest = DiagnosticsManifest(
            requestId = requestId,
            captureMode = mode,
            targetId = "library.albums",
            navigationStatus = "succeeded",
            captureStatus = DiagnosticsCaptureStatuses.COMPLETE,
            startedAtElapsedMs = 1_000L,
            finishedAtElapsedMs = 1_120L,
            durationMs = 120L,
            clockAnchor = DiagnosticsClockAnchorDto(1_000_000_000L, 2_000_000_000L, 1_700_000_000_000L),
            stepCount = 1,
            frameCount = 1,
            logCount = 1,
        )
        val steps = listOf(DiagnosticsStepEntry(1, "open_library", "home", "library.albums", 0L, 100L, 100L))
        val frames = listOf(DiagnosticsFrameDeltaRecord(0L, 16L, keyframe = true, changed = mapOf("a" to 1f)))
        val logs = listOf(DiagnosticsLogLine(0L, 5L, "test.source", message = "ok"))
        val summary = DiagnosticsSummary(
            requestId = requestId,
            captureMode = mode,
            navigationStatus = "succeeded",
            captureStatus = DiagnosticsCaptureStatuses.COMPLETE,
            durationMs = 120L,
            stepCount = 1,
            frameCount = 1,
            droppedFrames = 0,
            metricsCallbacksDropped = 0,
            jankyFrameCount = 0,
            shotCount = shots.size,
        )
        return DiagnosticsBundlePayload(requestId, manifest, steps, frames, logs, summary, shots, video)
    }
}
