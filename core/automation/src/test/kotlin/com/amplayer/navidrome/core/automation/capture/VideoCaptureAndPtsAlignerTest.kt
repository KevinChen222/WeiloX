package com.amplayer.navidrome.core.automation.capture

import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsCaptureMode
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsCaptureStatuses
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsClockSource
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsErrorCodes
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsManifest
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsPrepareResponse
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsRecordingUploadResponse
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsStartResponse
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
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
class VideoCaptureAndPtsAlignerTest {

    @get:Rule
    val tempFolder: TemporaryFolder = TemporaryFolder()

    private class FakeClock(var nowMs: Long = 10_000L) : MonotonicClock {
        override fun elapsedRealtimeMillis(): Long = nowMs
    }

    private class FakeClockSource(private val clock: FakeClock) : DiagnosticsClockSource {
        override fun monoNanos(): Long = clock.nowMs * 1_000_000L
        override fun bootNanos(): Long = clock.nowMs * 1_000_000L
        override fun wallEpochMs(): Long = 1_700_000_000_000L + clock.nowMs
    }

    private class Harness(
        val clock: FakeClock,
        val sessionManager: AdbAutomationSessionManager,
        val lifecycleGuard: AutomationLifecycleGuard,
        val coordinator: DiagnosticsSessionCoordinator,
        val dispatcher: DebugProviderDispatcher,
        val packager: StreamingDiagnosticsZipPackager,
    )

    @Before
    fun setUp() {
        DiagnosticsGate.reset()
    }

    @After
    fun tearDown() {
        DiagnosticsGate.reset()
    }

    private fun createHarness(
        scopes: Set<AdbAutomationScope> = setOf(
            AdbAutomationScope.UI_READ_NAV,
            AdbAutomationScope.DIAGNOSTICS,
            AdbAutomationScope.SCREENRECORD,
            AdbAutomationScope.SCREENSHOTS,
        ),
        screenrecordAvailable: () -> Boolean = { true },
        mp4PtsExtractor: Mp4PtsExtractor = Mp4PtsExtractor { sampleTrack(durationMs = 1_200L, count = 73) },
        syncMarkerVerifier: SyncMarkerAlignmentVerifier = SyncMarkerAlignmentVerifier { _, _ -> null },
        maxVideoBytes: Long = VideoCaptureCoordinator.MAX_VIDEO_BYTES,
        freeSpaceProvider: (() -> Long)? = { 512L * 1024L * 1024L },
        defaultVideoPreRollMs: Long = 300L,
        defaultVideoPostRollMs: Long = 500L,
        stepFail: Boolean = false,
        onStepDelayMs: Long = 0L,
    ): Harness {
        val clock = FakeClock()
        val sessionManager = AdbAutomationSessionManager(clock)
        sessionManager.startSession(scopes)
        val guard = AutomationLifecycleGuard(sessionManager, clock)
        guard.onForegroundChanged(true)
        guard.onWindowFocusChanged(true)
        guard.onKeyguardLockedChanged(false)
        guard.onInteractiveChanged(true)
        val registry = AutomationRequestRegistry.createForTesting(clock, sessionManager)

        var snap = UiHostSnapshot(revision = 1L, currentPage = "home", currentTab = "home")
        val bridge = object : UiAutomationHostBridge {
            override fun currentSnapshot(): UiHostSnapshot = snap
            override fun listVisibleElements() = emptyList<UiVisibleElement>()
            override suspend fun listChildren(parentId: String, params: Map<String, String>) = UiChildrenPage()
            override suspend fun executeStep(step: UiNavStepSpec): UiStepExecutionOutcome {
                if (onStepDelayMs > 0L) delay(onStepDelayMs)
                if (stepFail) {
                    return UiStepExecutionOutcome(ok = false, errorCode = "step_failed", message = "Simulated step failure")
                }
                clock.nowMs += 120L
                snap = snap.copy(revision = snap.revision + 1L, currentPage = step.to)
                return UiStepExecutionOutcome(ok = true, newPage = step.to)
            }
            override suspend fun waitForSettled(timeoutMs: Long): Boolean = true
            override suspend fun inspectTarget(targetId: String, params: Map<String, String>) =
                UiTargetInspection(found = true, visible = true, enabled = true, settled = true)
            override suspend fun executeAction(targetId: String, action: String, params: Map<String, String>) =
                UiActionExecutionOutcome(ok = true, actionExecuted = true)
        }

        val packager = StreamingDiagnosticsZipPackager.createForTesting(
            cacheRootDir = File(tempFolder.root, "adb_diag_${System.nanoTime()}"),
            clock = clock,
            freeSpaceProvider = freeSpaceProvider,
        )
        val engine = UiAutomationEngine.createForTesting(sessionManager, guard, registry, bridge, clock)
        val coordinator = DiagnosticsSessionCoordinator.createForTesting(
            sessionManager = sessionManager,
            lifecycleGuard = guard,
            requestRegistry = registry,
            uiEngine = engine,
            zipPackager = packager,
            clock = clock,
            clockSource = FakeClockSource(clock),
            videoDependencies = VideoCaptureDependencies(
                screenrecordProbe = ScreenrecordAvailabilityProbe(screenrecordAvailable),
                mp4PtsExtractor = mp4PtsExtractor,
                syncMarkerVerifier = syncMarkerVerifier,
                maxVideoBytes = maxVideoBytes,
            ),
            defaultVideoPreRollMs = defaultVideoPreRollMs,
            defaultVideoPostRollMs = defaultVideoPostRollMs,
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
        return Harness(clock, sessionManager, guard, coordinator, dispatcher, packager)
    }

    @Test
    fun `prepare and ready enforce SCREENRECORD scope storage and explicit unavailable without MediaProjection fallback`() = runTest {
        assertTrue("/v1/done/<id>" in DebugProviderDispatcher.SUPPORTED_ENDPOINTS)

        // 1. Missing SCREENRECORD scope is rejected with scope_denied.
        val noScope = createHarness(scopes = setOf(AdbAutomationScope.UI_READ_NAV, AdbAutomationScope.DIAGNOSTICS))
        val deniedScope = noScope.dispatcher.dispatchCall("prepare", "library.albums", mapOf("capture" to "video"))
        assertFalse(deniedScope.ok)
        assertEquals(AutomationErrorCodes.SCOPE_DENIED, deniedScope.errorCode)

        // 2. Insufficient storage (< 120 MiB) is rejected with insufficient_storage.
        val lowDisk = createHarness(freeSpaceProvider = { 64L * 1024L * 1024L })
        val deniedDisk = lowDisk.dispatcher.dispatchCall("prepare", "library.albums", mapOf("capture" to "video"))
        assertFalse(deniedDisk.ok)
        assertEquals(DiagnosticsErrorCodes.INSUFFICIENT_STORAGE, deniedDisk.errorCode)

        // 3. Unavailable screenrecord probe returns captureStatus = "unavailable" and ready = "not_ready:screenrecord_unavailable\n".
        val unavailable = createHarness(screenrecordAvailable = { false })
        val prepUnavailable = unavailable.dispatcher.dispatchCall(
            "prepare", "library.albums", mapOf("capture" to "video", "requestId" to "vid-unavail-1"),
        )
        assertFalse(prepUnavailable.ok)
        assertEquals(DiagnosticsErrorCodes.SCREENRECORD_UNAVAILABLE, prepUnavailable.errorCode)
        val prepDto = AutomationJson.decodeFromString<DiagnosticsPrepareResponse>(prepUnavailable.json)
        assertFalse(prepDto.ready)
        assertEquals(DiagnosticsCaptureStatuses.UNAVAILABLE, prepDto.captureStatus)
        assertEquals(DiagnosticsErrorCodes.SCREENRECORD_UNAVAILABLE, prepDto.readyReason)
        assertEquals(DiagnosticsGate.BIT_NONE, DiagnosticsGate.activeMask)

        val readyLine = unavailable.dispatcher.dispatchReadUri("/v1/ready/vid-unavail-1")
        assertEquals("not_ready:screenrecord_unavailable\n", readyLine.json)

        // 4. Probe flipping false between prepare and ready reports not_ready:screenrecord_unavailable\n.
        var probeOk = true
        val flaky = createHarness(screenrecordAvailable = { probeOk })
        val prepOk = flaky.dispatcher.dispatchCall(
            "prepare", "library.albums", mapOf("capture" to "video", "requestId" to "vid-flaky-1"),
        )
        assertTrue(prepOk.ok)
        assertEquals("ready\n", flaky.dispatcher.dispatchReadUri("/v1/ready/vid-flaky-1").json)
        probeOk = false
        assertEquals("not_ready:screenrecord_unavailable\n", flaky.dispatcher.dispatchReadUri("/v1/ready/vid-flaky-1").json)
    }

    @Test
    fun `done blocks until preRollMs nav postRollMs complete and toggles syncMarkerActive strictly during run`() = runTest {
        val h = createHarness(defaultVideoPreRollMs = 300L, defaultVideoPostRollMs = 500L)
        assertFalse(h.coordinator.syncMarkerActive.value)

        val prep = h.dispatcher.dispatchCall(
            "prepare", "library.albums",
            mapOf("capture" to "video", "syncMarker" to "true", "requestId" to "vid-roll-1"),
        )
        assertTrue(prep.ok)
        val prepDto = AutomationJson.decodeFromString<DiagnosticsPrepareResponse>(prep.json)
        assertEquals("/v1/done/vid-roll-1", prepDto.doneUri)
        assertEquals("/v1/recording/vid-roll-1", prepDto.uploadRecordingUri)
        assertTrue(prepDto.syncMarkerEnabled)
        assertFalse(h.coordinator.syncMarkerActive.value)

        val doneDeferred = async { h.dispatcher.dispatchReadUri("/v1/done/vid-roll-1") }
        val startDeferred = async { h.dispatcher.dispatchCall("start", "vid-roll-1") }

        // During preRoll (at 200ms < 300ms): syncMarkerActive is true, /v1/done MUST still block.
        advanceTimeBy(200L)
        runCurrent()
        assertTrue(h.coordinator.syncMarkerActive.value)
        assertFalse(doneDeferred.isCompleted)

        // After preRoll (300ms) + nav, during postRoll (total 700ms < 800ms): /v1/done MUST still block.
        advanceTimeBy(500L)
        runCurrent()
        assertFalse(doneDeferred.isCompleted)

        // After postRoll completes (>= 800ms): /v1/done releases "done\n", syncMarkerActive resets to false.
        advanceTimeBy(200L)
        runCurrent()
        assertTrue(doneDeferred.isCompleted)
        assertEquals(VideoCaptureCoordinator.DONE_LINE, doneDeferred.await().json)
        assertTrue(startDeferred.await().ok)
        assertFalse(h.coordinator.syncMarkerActive.value)
        assertEquals(DiagnosticsGate.BIT_NONE, DiagnosticsGate.activeMask)
    }

    @Test
    fun `done immediately releases aborted on sensitive screen background focus loss lock cancel and nav failure`() = runTest {
        // 1. Sensitive screen abort -> aborted:aborted_sensitive\n
        val hSens = createHarness(defaultVideoPreRollMs = 300L, defaultVideoPostRollMs = 500L)
        assertTrue(hSens.dispatcher.dispatchCall("prepare", "library.albums", mapOf("capture" to "video", "requestId" to "vid-sens")).ok)
        val doneSens = async { hSens.dispatcher.dispatchReadUri("/v1/done/vid-sens") }
        runCurrent()
        assertFalse(doneSens.isCompleted)
        hSens.lifecycleGuard.enterSensitiveScreen("login_password")
        runCurrent()
        assertTrue(doneSens.isCompleted)
        assertEquals("aborted:${DiagnosticsCaptureStatuses.ABORTED_SENSITIVE}\n", doneSens.await().json)

        // 2. Background abort -> aborted:aborted_background\n
        val hBg = createHarness(defaultVideoPreRollMs = 300L, defaultVideoPostRollMs = 500L)
        assertTrue(hBg.dispatcher.dispatchCall("prepare", "library.albums", mapOf("capture" to "video", "requestId" to "vid-bg")).ok)
        val doneBg = async { hBg.dispatcher.dispatchReadUri("/v1/done/vid-bg") }
        runCurrent()
        hBg.lifecycleGuard.onForegroundChanged(false)
        runCurrent()
        assertEquals("aborted:${DiagnosticsCaptureStatuses.ABORTED_BACKGROUND}\n", doneBg.await().json)

        // 3. Keyguard lock abort -> aborted:aborted_locked\n
        val hLock = createHarness(defaultVideoPreRollMs = 300L, defaultVideoPostRollMs = 500L)
        assertTrue(hLock.dispatcher.dispatchCall("prepare", "library.albums", mapOf("capture" to "video", "requestId" to "vid-lock")).ok)
        val doneLock = async { hLock.dispatcher.dispatchReadUri("/v1/done/vid-lock") }
        runCurrent()
        hLock.lifecycleGuard.onKeyguardLockedChanged(true)
        runCurrent()
        assertEquals("aborted:${DiagnosticsCaptureStatuses.ABORTED_LOCKED}\n", doneLock.await().json)

        // 4. Caller cancel -> aborted:aborted_revoked\n
        val hCancel = createHarness(defaultVideoPreRollMs = 300L, defaultVideoPostRollMs = 500L)
        assertTrue(hCancel.dispatcher.dispatchCall("prepare", "library.albums", mapOf("capture" to "video", "requestId" to "vid-cancel")).ok)
        val doneCancel = async { hCancel.dispatcher.dispatchReadUri("/v1/done/vid-cancel") }
        runCurrent()
        hCancel.dispatcher.dispatchCall("cancel", "vid-cancel", mapOf("reason" to "user_abort"))
        runCurrent()
        assertEquals("aborted:${DiagnosticsCaptureStatuses.ABORTED_REVOKED}\n", doneCancel.await().json)

        // 5. Navigation failure releases immediately without waiting for postRollMs.
        val hFail = createHarness(defaultVideoPreRollMs = 0L, defaultVideoPostRollMs = 2_000L, stepFail = true)
        assertTrue(hFail.dispatcher.dispatchCall("prepare", "library.albums", mapOf("capture" to "video", "requestId" to "vid-fail")).ok)
        val doneFail = async { hFail.dispatcher.dispatchReadUri("/v1/done/vid-fail") }
        val startFail = async { hFail.dispatcher.dispatchCall("start", "vid-fail") }
        runCurrent()
        assertTrue(doneFail.isCompleted)
        assertTrue(doneFail.await().json.startsWith("aborted:"))
        assertFalse(startFail.await().ok)
    }

    @Test
    fun `recording rejects invalid ftyp corrupt moov oversized stream and enforces single-use upload`() = runTest {
        // 1. Invalid ftyp magic rejected.
        val hBadMagic = createHarness(defaultVideoPreRollMs = 0L, defaultVideoPostRollMs = 0L)
        assertTrue(hBadMagic.dispatcher.dispatchCall("prepare", null, mapOf("capture" to "video", "requestId" to "vid-bad-magic")).ok)
        assertTrue(hBadMagic.dispatcher.dispatchCall("start", "vid-bad-magic").ok)
        val badMagicRes = hBadMagic.dispatcher.handleWriteRecording(
            "vid-bad-magic", ByteArrayInputStream("NOT_AN_MP4_HEADER_BYTES".toByteArray()),
        )
        assertFalse(badMagicRes.ok)
        assertEquals(DiagnosticsErrorCodes.INVALID_MP4, badMagicRes.errorCode)

        // 2. Oversized MP4 rejected with video_size_exceeded.
        val hOver = createHarness(defaultVideoPreRollMs = 0L, defaultVideoPostRollMs = 0L, maxVideoBytes = 32L)
        assertTrue(hOver.dispatcher.dispatchCall("prepare", null, mapOf("capture" to "video", "requestId" to "vid-over")).ok)
        assertTrue(hOver.dispatcher.dispatchCall("start", "vid-over").ok)
        val overRes = hOver.dispatcher.handleWriteRecording("vid-over", ByteArrayInputStream(buildSyntheticMp4Bytes(64)))
        assertFalse(overRes.ok)
        assertEquals(DiagnosticsErrorCodes.VIDEO_SIZE_EXCEEDED, overRes.errorCode)

        // 3. Corrupt/missing moov atom rejected by extractor.
        val hCorrupt = createHarness(
            defaultVideoPreRollMs = 0L, defaultVideoPostRollMs = 0L,
            mp4PtsExtractor = Mp4PtsExtractor {
                Mp4ExtractionOutcome.Invalid(DiagnosticsErrorCodes.INVALID_MP4, "Missing moov atom")
            },
        )
        assertTrue(hCorrupt.dispatcher.dispatchCall("prepare", null, mapOf("capture" to "video", "requestId" to "vid-corrupt")).ok)
        assertTrue(hCorrupt.dispatcher.dispatchCall("start", "vid-corrupt").ok)
        val corruptRes = hCorrupt.dispatcher.handleWriteRecording("vid-corrupt", ByteArrayInputStream(buildSyntheticMp4Bytes(128)))
        assertFalse(corruptRes.ok)
        assertEquals(DiagnosticsErrorCodes.INVALID_MP4, corruptRes.errorCode)

        // 4. Single-use enforcement rejects second /v1/recording upload with video_upload_replay (409).
        val hReplay = createHarness(defaultVideoPreRollMs = 0L, defaultVideoPostRollMs = 0L)
        assertTrue(hReplay.dispatcher.dispatchCall("prepare", null, mapOf("capture" to "video", "requestId" to "vid-replay")).ok)
        assertTrue(hReplay.dispatcher.dispatchCall("start", "vid-replay").ok)
        val mp4 = buildSyntheticMp4Bytes(128)
        assertTrue(hReplay.dispatcher.handleWriteRecording("vid-replay", ByteArrayInputStream(mp4)).ok)
        val second = hReplay.dispatcher.handleWriteRecording("vid-replay", ByteArrayInputStream(mp4))
        assertFalse(second.ok)
        assertEquals(409, second.statusCode)
        assertEquals(DiagnosticsErrorCodes.VIDEO_UPLOAD_REPLAY, second.errorCode)

        // Path traversal / extra path segments rejected by parseRecordingWritePath.
        assertNull(hReplay.dispatcher.parseRecordingWritePath("/v1/recording/vid-replay/extra"))
        assertNull(hReplay.dispatcher.parseRecordingWritePath("/v1/recording/../etc/passwd"))
        assertEquals("vid-replay", hReplay.dispatcher.parseRecordingWritePath("/v1/recording/vid-replay"))
    }

    @Test
    fun `recording ingestion barrier eliminates pipe-close race builds video-index jsonl and packs STORED screen mp4`() = runTest {
        val h = createHarness(
            defaultVideoPreRollMs = 0L,
            defaultVideoPostRollMs = 0L,
            mp4PtsExtractor = Mp4PtsExtractor { sampleTrack(durationMs = 400L, count = 25) },
        )
        assertTrue(h.dispatcher.dispatchCall("prepare", "library.albums", mapOf("capture" to "video", "requestId" to "vid-e2e-1")).ok)
        val startRes = h.dispatcher.dispatchCall("start", "vid-e2e-1")
        assertTrue(startRes.ok)
        assertEquals(VideoCaptureCoordinator.DONE_LINE, h.dispatcher.dispatchReadUri("/v1/done/vid-e2e-1").json)

        // Register barrier synchronously BEFORE upload begins (matching openFile(..., "w")).
        val reg = h.dispatcher.registerRecordingUpload("vid-e2e-1")
        assertTrue(reg is RecordingUploadRegistration.Accepted)
        val replayReg = h.dispatcher.registerRecordingUpload("vid-e2e-1")
        assertTrue(replayReg is RecordingUploadRegistration.Rejected)
        assertEquals(DiagnosticsErrorCodes.VIDEO_UPLOAD_REPLAY, (replayReg as RecordingUploadRegistration.Rejected).errorCode)

        val mp4Bytes = buildSyntheticMp4Bytes(2048)
        val expectedCrc = CRC32().apply { update(mp4Bytes) }.value

        // Start /v1/artifacts concurrently BEFORE upload completes to prove zero pipe-close race!
        val artifactOut = ByteArrayOutputStream()
        val artifactJob = async(Dispatchers.Default) {
            h.dispatcher.streamArtifactZip("/v1/artifacts/vid-e2e-1", artifactOut)
        }
        val uploadJob = launch(Dispatchers.Default) {
            delay(50L)
            val uploadRes = h.dispatcher.handleWriteRecording("vid-e2e-1", ByteArrayInputStream(mp4Bytes))
            assertTrue(uploadRes.ok)
            val dto = AutomationJson.decodeFromString<DiagnosticsRecordingUploadResponse>(uploadRes.json)
            assertEquals(mp4Bytes.size.toLong(), dto.sizeBytes)
            assertEquals(expectedCrc, dto.crc32)
            assertEquals(25, dto.frameCount)
            assertEquals(VideoCaptureCoordinator.SYNC_METHOD_COARSE_WINDOW, dto.syncMethod)
            assertTrue(dto.syncUncertain)
            assertTrue(dto.syncErrorMs > 0L)
        }

        uploadJob.join()
        assertEquals(ArtifactStreamOutcome.Streamed, artifactJob.await())

        // Verify ZIP entries via ZipInputStream and ZipFile (STORED screen.mp4 + DEFLATED video-index.jsonl).
        val zipBytes = artifactOut.toByteArray()
        val entries = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                entries[entry.name] = zis.readBytes()
                zis.closeEntry()
            }
        }
        assertArrayEquals(mp4Bytes, entries[StreamingDiagnosticsZipPackager.FILE_SCREEN_MP4])
        val videoIndexLines = entries[StreamingDiagnosticsZipPackager.FILE_VIDEO_INDEX_JSONL]!!
            .toString(Charsets.UTF_8)
            .trim()
            .lines()
        assertTrue("Expected summary + step + frame lines in video-index.jsonl", videoIndexLines.size >= 27)
        val summaryLine = VideoIndexJson.decodeFromString<VideoIndexSummaryRecord>(videoIndexLines.first())
        assertEquals(VideoCaptureCoordinator.SYNC_METHOD_COARSE_WINDOW, summaryLine.syncMethod)
        assertTrue(summaryLine.syncUncertain)
        assertTrue(summaryLine.syncErrorMs > 0L)
        assertEquals(25, summaryLine.frameCount)

        val stepLines = videoIndexLines.drop(1).filter { "\"kind\":\"step\"" in it }
        assertTrue("Expected at least 1 mapped navigation step in video-index.jsonl", stepLines.isNotEmpty())
        val firstStep = VideoIndexJson.decodeFromString<VideoStepIndexRecord>(stepLines.first())
        assertEquals(VideoCaptureCoordinator.SYNC_METHOD_COARSE_WINDOW, firstStep.syncMethod)
        assertTrue(firstStep.syncUncertain)
        assertTrue(firstStep.syncErrorMs > 0L)
        assertEquals(VideoStepIndexRecord.COVERAGE_COVERED, firstStep.coverageStatus)
        assertNotNull(firstStep.frameRange)
        assertTrue(firstStep.frameRange!!.endFrame >= firstStep.frameRange!!.startFrame)
        assertTrue(firstStep.frameCount > 0)

        val zipDisk = File(tempFolder.root, "vid-e2e-1.zip").apply { writeBytes(zipBytes) }
        ZipFile(zipDisk).use { zf ->
            val mp4Entry = zf.getEntry(StreamingDiagnosticsZipPackager.FILE_SCREEN_MP4)
            assertNotNull(mp4Entry)
            assertEquals(ZipEntry.STORED, mp4Entry.method)
            assertEquals(expectedCrc, mp4Entry.crc)
            assertEquals(mp4Bytes.size.toLong(), mp4Entry.size)

            val idxEntry = zf.getEntry(StreamingDiagnosticsZipPackager.FILE_VIDEO_INDEX_JSONL)
            assertNotNull(idxEntry)
            assertEquals(ZipEntry.DEFLATED, idxEntry.method)
        }

        val manifest = AutomationJson.decodeFromString<DiagnosticsManifest>(
            entries[StreamingDiagnosticsZipPackager.FILE_MANIFEST_JSON]!!.toString(Charsets.UTF_8),
        )
        assertTrue(manifest.hasVideo)
        assertEquals(StreamingDiagnosticsZipPackager.FILE_SCREEN_MP4, manifest.videoFile)
        assertEquals(StreamingDiagnosticsZipPackager.FILE_VIDEO_INDEX_JSONL, manifest.videoIndexFile)
        assertFalse(manifest.videoRedactedDropped)
    }

    @Test
    fun `verified syncMarker reports sync_marker with syncUncertain false and tight frame error`() = runTest {
        val h = createHarness(
            defaultVideoPreRollMs = 0L,
            defaultVideoPostRollMs = 0L,
            mp4PtsExtractor = Mp4PtsExtractor { sampleTrack(durationMs = 500L, count = 31) },
            syncMarkerVerifier = SyncMarkerAlignmentVerifier { _, _ -> 32L },
        )
        assertTrue(
            h.dispatcher.dispatchCall(
                "prepare", "library.albums",
                mapOf("capture" to "video", "syncMarker" to "true", "requestId" to "vid-sync-1"),
            ).ok,
        )
        assertTrue(h.dispatcher.dispatchCall("start", "vid-sync-1").ok)
        val uploadRes = h.dispatcher.handleWriteRecording("vid-sync-1", ByteArrayInputStream(buildSyntheticMp4Bytes(512)))
        assertTrue(uploadRes.ok)
        val dto = AutomationJson.decodeFromString<DiagnosticsRecordingUploadResponse>(uploadRes.json)
        assertEquals(VideoCaptureCoordinator.SYNC_METHOD_SYNC_MARKER, dto.syncMethod)
        assertFalse(dto.syncUncertain)
        assertTrue(dto.syncErrorMs in 1L..20L)
    }

    @Test
    fun `calibrated coarse_window handles prepare-to-start gap and VideoPtsAligner reports honest out_of_range and partial`() {
        val track = sampleTrack(durationMs = 1_200L, count = 76).track
        val steps = listOf(
            com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsStepEntry(
                0, "pre_roll", "home", "home", tStartMs = 2_000L, tEndMs = 2_300L, durationMs = 300L,
            ),
            com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsStepEntry(
                1, "act:click", "home", "player.controls", tStartMs = 2_300L, tEndMs = 2_500L, durationMs = 200L,
            ),
            com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsStepEntry(
                2, "post_roll", "player.controls", "player.controls", tStartMs = 2_500L, tEndMs = 3_000L, durationMs = 500L,
            ),
        )
        val (summary, jsonl) = VideoPtsAligner.buildVideoIndex(
            requestId = "vid-cal-1",
            track = track,
            alignmentWindow = VideoAlignmentWindow(
                steps = steps,
                sessionDurationMs = 3_000L,
                runStartedAtRelativeMs = 2_000L,
                doneSignaledAtRelativeMs = 3_000L,
            ),
            syncMarkerEnabled = true,
            syncVerificationResult = SyncMarkerVerificationResult.Failed(
                SyncMarkerAlignmentAlgorithm.REASON_MARKER_NEVER_DETECTED,
            ),
        )
        assertEquals(VideoCaptureCoordinator.SYNC_METHOD_COARSE_WINDOW, summary.syncMethod)
        assertEquals(SyncMarkerAlignmentAlgorithm.REASON_MARKER_NEVER_DETECTED, summary.syncFailureReason)
        val stepRecords = jsonl.lines().filter { "\"kind\":\"step\"" in it }
            .map { VideoIndexJson.decodeFromString<VideoStepIndexRecord>(it) }
        assertEquals(3, stepRecords.size)
        for (rec in stepRecords) {
            assertEquals(VideoStepIndexRecord.COVERAGE_COVERED, rec.coverageStatus)
            assertNotNull(rec.frameRange)
            assertTrue("Step ${rec.stepIndex} must not collapse to single last frame", rec.frameCount > 5)
            assertTrue(rec.frameRange!!.startFrame < track.samples.lastIndex)
        }

        // Verify signed negative syncMarker offset plus honest partial and out_of_range (no last-frame clamp!).
        val rangeSteps = listOf(
            com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsStepEntry(
                0, "before_video", "a", "a", tStartMs = 100L, tEndMs = 300L, durationMs = 200L,
            ),
            com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsStepEntry(
                1, "partial_edge", "a", "b", tStartMs = 1_900L, tEndMs = 2_200L, durationMs = 300L,
            ),
            com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsStepEntry(
                2, "after_video", "b", "c", tStartMs = 4_000L, tEndMs = 4_300L, durationMs = 300L,
            ),
        )
        val (signedSummary, signedJsonl) = VideoPtsAligner.buildVideoIndex(
            requestId = "vid-signed-1",
            track = track,
            alignmentWindow = VideoAlignmentWindow(steps = rangeSteps, sessionDurationMs = 4_300L),
            syncMarkerEnabled = true,
            syncVerificationResult = SyncMarkerVerificationResult.Verified(signedOffsetMs = -2_000L),
        )
        assertEquals(VideoCaptureCoordinator.SYNC_METHOD_SYNC_MARKER, signedSummary.syncMethod)
        assertNull(signedSummary.syncFailureReason)
        val mapped = signedJsonl.lines().filter { "\"kind\":\"step\"" in it }
            .map { VideoIndexJson.decodeFromString<VideoStepIndexRecord>(it) }
        assertEquals(VideoStepIndexRecord.COVERAGE_OUT_OF_RANGE, mapped[0].coverageStatus)
        assertNull(mapped[0].frameRange)
        assertEquals(0, mapped[0].frameCount)
        assertEquals(VideoStepIndexRecord.COVERAGE_PARTIAL, mapped[1].coverageStatus)
        assertNotNull(mapped[1].frameRange)
        assertTrue(mapped[1].frameCount > 0)
        assertEquals(VideoStepIndexRecord.COVERAGE_OUT_OF_RANGE, mapped[2].coverageStatus)
        assertNull(mapped[2].frameRange)
        assertEquals(0, mapped[2].frameCount)
    }

    @Test
    fun `sensitive screen abort discards screen mp4 and sets videoRedactedDropped true in manifest`() = runTest {
        val h = createHarness(defaultVideoPreRollMs = 300L, defaultVideoPostRollMs = 500L)
        assertTrue(h.dispatcher.dispatchCall("prepare", "library.albums", mapOf("capture" to "video", "requestId" to "vid-redact-1")).ok)

        val startJob = async { h.dispatcher.dispatchCall("start", "vid-redact-1") }
        advanceTimeBy(100L)
        runCurrent()
        h.lifecycleGuard.enterSensitiveScreen("auth_token")
        advanceTimeBy(1_000L)
        runCurrent()

        val startRes = startJob.await()
        val startDto = AutomationJson.decodeFromString<DiagnosticsStartResponse>(startRes.json)
        assertEquals(DiagnosticsCaptureStatuses.ABORTED_SENSITIVE, startDto.captureStatus)

        // Late recording upload after sensitive abort MUST be discarded with capture_aborted.
        val lateUpload = h.dispatcher.handleWriteRecording("vid-redact-1", ByteArrayInputStream(buildSyntheticMp4Bytes(512)))
        assertFalse(lateUpload.ok)
        assertEquals(DiagnosticsErrorCodes.CAPTURE_ABORTED, lateUpload.errorCode)

        val zipBytes = ByteArrayOutputStream()
        assertEquals(ArtifactStreamOutcome.Streamed, h.dispatcher.streamArtifactZip("/v1/artifacts/vid-redact-1", zipBytes))
        val entries = readZipEntryNamesAndManifest(zipBytes.toByteArray())
        assertFalse(StreamingDiagnosticsZipPackager.FILE_SCREEN_MP4 in entries.first)
        assertFalse(entries.second.hasVideo)
        assertNull(entries.second.videoFile)
        assertNull(entries.second.videoIndexFile)
        assertTrue(entries.second.videoRedactedDropped)
        assertEquals(DiagnosticsCaptureStatuses.ABORTED_SENSITIVE, entries.second.captureStatus)
    }

    @Test
    fun `shots step observer deduplicates repeated checkpoints in a single navigation run`() = runTest {
        val h = createHarness(defaultVideoPreRollMs = 0L, defaultVideoPostRollMs = 0L)
        val prep = h.dispatcher.dispatchCall(
            "prepare",
            "library.albums",
            mapOf(
                "capture" to "shots",
                "checkpoints" to "start,targetStable,custom_end,custom_end",
                "requestId" to "shots-dedup-1",
            ),
        )
        assertTrue(prep.ok)

        val validPng = ShotCaptureCoordinatorTest.buildMinimalValidPng(32, 32)
        val emittedNodes = mutableListOf<Int>()
        val uploader = launch {
            while (true) {
                val line = h.dispatcher.dispatchReadUri("/v1/next-shot/shots-dedup-1").json.trim()
                if (line == "done" || line.isEmpty()) break
                val node = line.toInt()
                emittedNodes += node
                assertTrue(h.dispatcher.handleWriteShot("shots-dedup-1", node, ByteArrayInputStream(validPng)).ok)
            }
        }
        val startRes = h.dispatcher.dispatchCall("start", "shots-dedup-1")
        uploader.join()
        assertTrue(startRes.ok)

        val zipBytes = ByteArrayOutputStream()
        assertEquals(ArtifactStreamOutcome.Streamed, h.dispatcher.streamArtifactZip("/v1/artifacts/shots-dedup-1", zipBytes))
        val shotIndexLines = readZipEntryText(zipBytes.toByteArray(), StreamingDiagnosticsZipPackager.FILE_SHOT_INDEX_JSONL)
            .trim()
            .lines()
            .filter { it.isNotBlank() }
        // start + pageStable + targetStable + custom_end (no duplicate start, targetStable, or custom_end!).
        assertEquals(emittedNodes.size, shotIndexLines.size)
        assertEquals(1, shotIndexLines.count { "\"checkpoint\":\"start\"" in it })
        assertEquals(1, shotIndexLines.count { "\"checkpoint\":\"targetStable\"" in it })
        assertEquals(1, shotIndexLines.count { "\"checkpoint\":\"custom_end\"" in it })
    }

    private fun buildSyntheticMp4Bytes(totalSize: Int): ByteArray {
        val bytes = ByteArray(totalSize.coerceAtLeast(24))
        bytes[3] = 0x18
        bytes[4] = 'f'.code.toByte()
        bytes[5] = 't'.code.toByte()
        bytes[6] = 'y'.code.toByte()
        bytes[7] = 'p'.code.toByte()
        bytes[8] = 'm'.code.toByte()
        bytes[9] = 'p'.code.toByte()
        bytes[10] = '4'.code.toByte()
        bytes[11] = '2'.code.toByte()
        for (i in 12 until bytes.size) bytes[i] = ((i * 31) and 0xFF).toByte()
        return bytes
    }

    private fun sampleTrack(durationMs: Long, count: Int): Mp4ExtractionOutcome.Valid {
        val intervalMs = if (count > 1) (durationMs / (count - 1)).coerceAtLeast(1L) else 0L
        val samples = (0 until count).map { idx ->
            val ptsMs = idx * intervalMs
            Mp4SampleTimestamp(
                index = idx,
                ptsUs = ptsMs * 1_000L,
                ptsMs = ptsMs,
                frameIntervalMs = if (idx == 0) 0L else intervalMs,
                isKeyFrame = idx % 15 == 0,
            )
        }
        return Mp4ExtractionOutcome.Valid(
            Mp4TrackExtraction(
                mimeType = "video/avc",
                width = 1080,
                height = 2400,
                durationMs = durationMs,
                samples = samples,
            ),
        )
    }

    private fun readZipEntryNamesAndManifest(bytes: ByteArray): Pair<Set<String>, DiagnosticsManifest> {
        val names = LinkedHashSet<String>()
        var manifestJson = ""
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                names += entry.name
                if (entry.name == StreamingDiagnosticsZipPackager.FILE_MANIFEST_JSON) {
                    manifestJson = zis.readBytes().toString(Charsets.UTF_8)
                }
                zis.closeEntry()
            }
        }
        return names to AutomationJson.decodeFromString(manifestJson)
    }

    private fun readZipEntryText(bytes: ByteArray, entryName: String): String {
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                if (entry.name == entryName) return zis.readBytes().toString(Charsets.UTF_8)
                zis.closeEntry()
            }
        }
        return ""
    }
}
