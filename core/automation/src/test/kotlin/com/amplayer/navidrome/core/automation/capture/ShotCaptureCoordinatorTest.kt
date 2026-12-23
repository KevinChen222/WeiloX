package com.amplayer.navidrome.core.automation.capture

import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsCaptureStatuses
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsClockAnchor
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsClockSource
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsErrorCodes
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsShotCheckpoints
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.CRC32
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ShotCaptureCoordinatorTest {

    @get:Rule
    val tempFolder: TemporaryFolder = TemporaryFolder()

    private fun fakeAnchor(): DiagnosticsClockAnchor {
        var now = 1_000_000_000L
        val src = object : DiagnosticsClockSource {
            override fun monoNanos(): Long = now.also { now += 1_000_000L }
            override fun bootNanos(): Long = now
            override fun wallEpochMs(): Long = 1_700_000_000_000L
        }
        return DiagnosticsClockAnchor.capture(src)
    }

    @Test
    fun `valid PNG upload verifies IHDR IEND CRC32 enforces one-time node anti-replay and tracks layout uncertainty`() = runTest {
        val stagingDir = File(tempFolder.root, "shots-valid")
        val coordinator = ShotCaptureCoordinator(
            requestId = "req-shots-1",
            stagingDir = stagingDir,
            clockAnchor = fakeAnchor(),
            shotUploadTimeoutMs = 5_000L,
        )

        val validPng = buildMinimalValidPng(width = 1080, height = 2400)
        val expectedCrc = CRC32().apply { update(validPng) }.value

        // Request checkpoint 1 -> suspends waiting for upload.
        val cp1 = async {
            coordinator.requestCheckpoint(
                checkpoint = DiagnosticsShotCheckpoints.PAGE_STABLE,
                stepIndex = 1,
                layoutRevisionBefore = 10L,
            )
        }

        // Next-shot issues monotonic node "1\n".
        assertEquals("1\n", coordinator.awaitNextShotLine())

        // Upload valid PNG with changed layout revision -> alignmentUncertain = true.
        val ingest1 = coordinator.ingestShotStream(
            node = 1,
            inputStream = ByteArrayInputStream(validPng),
            currentLayoutRevision = 11L,
        )
        assertTrue(ingest1 is ShotIngestResult.Accepted)
        val entry1 = (ingest1 as ShotIngestResult.Accepted).entry
        assertEquals(1, entry1.node)
        assertEquals(1080, entry1.width)
        assertEquals(2400, entry1.height)
        assertEquals(validPng.size.toLong(), entry1.sizeBytes)
        assertEquals(expectedCrc, entry1.crc32)
        assertTrue(entry1.alignmentUncertain)

        val cp1Outcome = cp1.await()
        assertTrue(cp1Outcome is ShotCheckpointOutcome.Captured)

        // Replaying node 1 MUST be rejected with shot_node_replay.
        val replay = coordinator.ingestShotStream(1, ByteArrayInputStream(validPng), 11L)
        assertTrue(replay is ShotIngestResult.Rejected)
        assertEquals(DiagnosticsErrorCodes.SHOT_NODE_REPLAY, (replay as ShotIngestResult.Rejected).errorCode)

        // Request checkpoint 2 -> emits "2\n", then finish -> emits "done\n".
        val cp2 = async { coordinator.requestCheckpoint(DiagnosticsShotCheckpoints.TARGET_STABLE, 2, 11L) }
        assertEquals("2\n", coordinator.awaitNextShotLine())
        val ingest2 = coordinator.ingestShotStream(2, ByteArrayInputStream(validPng), 11L)
        assertTrue(ingest2 is ShotIngestResult.Accepted)
        assertFalse((ingest2 as ShotIngestResult.Accepted).entry.alignmentUncertain)
        assertTrue(cp2.await() is ShotCheckpointOutcome.Captured)

        coordinator.finish()
        assertEquals(ShotCaptureCoordinator.DONE_LINE, coordinator.awaitNextShotLine())
        assertEquals(DiagnosticsCaptureStatuses.COMPLETE, coordinator.currentCaptureStatus())
        assertEquals(2, coordinator.snapshotStoredShots().size)
    }

    @Test
    fun `rejects corrupt magic invalid IHDR truncated PNG and oversized PNG without leaving files`() = runTest {
        val stagingDir = File(tempFolder.root, "shots-invalid")
        val coordinator = ShotCaptureCoordinator(
            requestId = "req-shots-bad",
            stagingDir = stagingDir,
            clockAnchor = fakeAnchor(),
            shotUploadTimeoutMs = 5_000L,
            maxSingleShotBytes = 128L,
        )

        val badPayloads = listOf(
            "bad-magic" to byteArrayOf(0x00, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07),
            "zero-dim" to buildMinimalValidPng(width = 0, height = 100),
            "truncated" to buildMinimalValidPng(width = 64, height = 64).copyOfRange(0, 30),
            "trailing-garbage" to (buildMinimalValidPng(width = 64, height = 64) + byteArrayOf(1, 2, 3)),
            "oversized" to buildMinimalValidPng(width = 64, height = 64, extraIdatBytes = 200),
        )

        for ((idx, pair) in badPayloads.withIndex()) {
            val (label, payload) = pair
            val expectedNode = idx + 1
            val cp = async { coordinator.requestCheckpoint("cp_$label", idx, 1L) }
            assertEquals("$expectedNode\n", coordinator.awaitNextShotLine())
            val res = coordinator.ingestShotStream(expectedNode, ByteArrayInputStream(payload), 1L)
            assertTrue("Expected $label to be rejected", res is ShotIngestResult.Rejected)
            val errCode = (res as ShotIngestResult.Rejected).errorCode
            if (label == "oversized") {
                assertEquals(DiagnosticsErrorCodes.SHOT_LIMIT_EXCEEDED, errCode)
            } else {
                assertEquals(DiagnosticsErrorCodes.INVALID_PNG, errCode)
            }
            assertTrue(cp.await() is ShotCheckpointOutcome.TimedOut)
        }

        assertTrue(coordinator.snapshotStoredShots().isEmpty())
        assertEquals(DiagnosticsCaptureStatuses.PARTIAL, coordinator.currentCaptureStatus())
    }

    @Test
    fun `upload timeout marks captureStatus partial and releases automation without deadlocking`() = runTest {
        val stagingDir = File(tempFolder.root, "shots-timeout")
        val coordinator = ShotCaptureCoordinator(
            requestId = "req-shots-timeout",
            stagingDir = stagingDir,
            clockAnchor = fakeAnchor(),
            shotUploadTimeoutMs = 150L,
        )

        val cp = async { coordinator.requestCheckpoint(DiagnosticsShotCheckpoints.START, 0, 1L) }
        assertEquals("1\n", coordinator.awaitNextShotLine())

        val outcome = cp.await()
        assertTrue(outcome is ShotCheckpointOutcome.TimedOut)
        assertEquals(DiagnosticsCaptureStatuses.PARTIAL, coordinator.currentCaptureStatus())

        // Late upload after timeout is rejected cleanly.
        val late = coordinator.ingestShotStream(1, ByteArrayInputStream(buildMinimalValidPng(16, 16)), 1L)
        assertTrue(late is ShotIngestResult.Rejected)
        assertEquals(DiagnosticsErrorCodes.SHOT_NODE_INVALID, (late as ShotIngestResult.Rejected).errorCode)
    }

    @Test
    fun `sensitive screen abort purges captured files and releases next-shot with done`() = runTest {
        val stagingDir = File(tempFolder.root, "shots-abort")
        val coordinator = ShotCaptureCoordinator(
            requestId = "req-shots-abort",
            stagingDir = stagingDir,
            clockAnchor = fakeAnchor(),
            shotUploadTimeoutMs = 5_000L,
        )

        val validPng = buildMinimalValidPng(32, 32)
        val cp1 = async { coordinator.requestCheckpoint(DiagnosticsShotCheckpoints.START, 0, 1L) }
        assertEquals("1\n", coordinator.awaitNextShotLine())
        assertTrue(coordinator.ingestShotStream(1, ByteArrayInputStream(validPng), 1L) is ShotIngestResult.Accepted)
        assertTrue(cp1.await() is ShotCheckpointOutcome.Captured)
        val capturedFile = coordinator.snapshotStoredShots().single().file
        assertTrue(capturedFile.exists())

        val cp2 = async { coordinator.requestCheckpoint(DiagnosticsShotCheckpoints.PAGE_STABLE, 1, 1L) }
        coordinator.abort(DiagnosticsCaptureStatuses.ABORTED_SENSITIVE, purgeCapturedFiles = true)

        val outcome2 = cp2.await()
        assertTrue(outcome2 is ShotCheckpointOutcome.Aborted)
        assertEquals(DiagnosticsCaptureStatuses.ABORTED_SENSITIVE, coordinator.currentCaptureStatus())
        assertEquals(ShotCaptureCoordinator.DONE_LINE, coordinator.awaitNextShotLine())
        assertTrue(coordinator.snapshotStoredShots().isEmpty())
        assertFalse(capturedFile.exists())
    }

    companion object {
        fun buildMinimalValidPng(width: Int, height: Int, extraIdatBytes: Int = 4): ByteArray {
            val out = ByteArrayOutputStream()
            // 8-byte PNG signature
            out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
            // 13-byte IHDR
            val ihdr = ByteArray(13)
            writeIntBE(ihdr, 0, width)
            writeIntBE(ihdr, 4, height)
            ihdr[8] = 8 // bit depth
            ihdr[9] = 6 // RGBA
            writeChunk(out, "IHDR", ihdr)
            // IDAT payload
            writeChunk(out, "IDAT", ByteArray(extraIdatBytes) { 0x42 })
            // 0-byte IEND
            writeChunk(out, "IEND", ByteArray(0))
            return out.toByteArray()
        }

        private fun writeChunk(out: ByteArrayOutputStream, type: String, data: ByteArray) {
            val lenBuf = ByteArray(4)
            writeIntBE(lenBuf, 0, data.size)
            out.write(lenBuf)
            val typeBytes = type.toByteArray(Charsets.US_ASCII)
            out.write(typeBytes)
            out.write(data)
            val crc = CRC32().apply {
                update(typeBytes)
                update(data)
            }.value.toInt()
            val crcBuf = ByteArray(4)
            writeIntBE(crcBuf, 0, crc)
            out.write(crcBuf)
        }

        private fun writeIntBE(buf: ByteArray, offset: Int, value: Int) {
            buf[offset] = ((value ushr 24) and 0xFF).toByte()
            buf[offset + 1] = ((value ushr 16) and 0xFF).toByte()
            buf[offset + 2] = ((value ushr 8) and 0xFF).toByte()
            buf[offset + 3] = (value and 0xFF).toByte()
        }
    }
}
