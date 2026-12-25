package com.amplayer.navidrome.core.automation.capture

import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsCaptureStatuses
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsClockAnchor
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsErrorCodes
import com.amplayer.navidrome.core.automation.diagnostics.ShotIndexEntry
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import java.io.File
import java.io.InputStream
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Interval during which `shots` mode paused automation awaiting host `screencap -p` PNG upload.
 */
data class ShotWaitWindow(
    val node: Int,
    val checkpoint: String,
    val tStartMs: Long,
    val tEndMs: Long,
)

/**
 * Validated PNG file stored in the session cache along with its [ShotIndexEntry] metadata.
 */
data class StoredShotAsset(
    val entry: ShotIndexEntry,
    val file: File,
)

/**
 * Result of pausing automation at a `shots` mode checkpoint.
 */
sealed interface ShotCheckpointOutcome {
    data class Captured(val entry: ShotIndexEntry) : ShotCheckpointOutcome
    data class TimedOut(val node: Int, val checkpoint: String) : ShotCheckpointOutcome
    data class Aborted(val captureStatus: String) : ShotCheckpointOutcome
    data object LimitReached : ShotCheckpointOutcome
}

/**
 * Result of streaming and validating an uploaded PNG on `/v1/shots/<requestId>/<node>`.
 */
sealed interface ShotIngestResult {
    data class Accepted(val entry: ShotIndexEntry) : ShotIngestResult
    data class Rejected(val errorCode: String, val message: String) : ShotIngestResult
}

/**
 * Coordinates `shots` mode checkpoints, monotonic one-time node issuance on `/v1/next-shot`,
 * bounded automation suspension while awaiting PNG upload, strict streaming PNG validation,
 * layout-change uncertainty tagging, and clean aborts.
 */
class ShotCaptureCoordinator(
    val requestId: String,
    private val stagingDir: File,
    private val clockAnchor: DiagnosticsClockAnchor,
    private val shotUploadTimeoutMs: Long = DEFAULT_SHOT_UPLOAD_TIMEOUT_MS,
    private val maxShots: Int = MAX_SHOTS_PER_SESSION,
    private val maxSingleShotBytes: Long = MAX_SINGLE_SHOT_BYTES,
    private val maxTotalBytes: Long = MAX_TOTAL_SHOTS_BYTES,
) {
    private enum class SlotState { PENDING, UPLOADING, UPLOADED, TIMED_OUT, ABORTED }

    private class ShotSlot(
        val node: Int,
        val checkpoint: String,
        val stepIndex: Int?,
        val tRequestedMs: Long,
        val layoutRevisionBefore: Long,
        val uploadDeferred: CompletableDeferred<ShotCheckpointOutcome> = CompletableDeferred(),
        var issued: Boolean = false,
        var state: SlotState = SlotState.PENDING,
        var layoutChanged: Boolean = false,
    )

    private val lock = Any()
    private val nextNode = AtomicInteger(0)
    private val nextShotChannel = Channel<ShotSlot>(capacity = Channel.UNLIMITED)
    private val slots = LinkedHashMap<Int, ShotSlot>()
    private val storedShots = mutableListOf<StoredShotAsset>()
    private val waitWindows = mutableListOf<ShotWaitWindow>()

    private var totalAcceptedBytes: Long = 0L
    private var inFlightUploads: Int = 0
    private var inFlightIdleDeferred: CompletableDeferred<Unit> = CompletableDeferred<Unit>().apply { complete(Unit) }
    private var finished: Boolean = false
    private var partial: Boolean = false
    private var abortStatus: String? = null

    suspend fun requestCheckpoint(
        checkpoint: String,
        stepIndex: Int? = null,
        layoutRevisionBefore: Long = 0L,
    ): ShotCheckpointOutcome {
        val cleanCheckpoint = checkpoint.trim().ifEmpty { "custom" }
        val slot = synchronized(lock) {
            abortStatus?.let { return ShotCheckpointOutcome.Aborted(it) }
            if (finished) return ShotCheckpointOutcome.Aborted(DiagnosticsCaptureStatuses.COMPLETE)
            if (storedShots.size >= maxShots || nextNode.get() >= maxShots) {
                partial = true
                return ShotCheckpointOutcome.LimitReached
            }
            val node = nextNode.incrementAndGet()
            val created = ShotSlot(
                node = node,
                checkpoint = cleanCheckpoint,
                stepIndex = stepIndex,
                tRequestedMs = clockAnchor.relativeMs(),
                layoutRevisionBefore = layoutRevisionBefore,
            )
            slots[node] = created
            created
        }

        if (nextShotChannel.trySend(slot).isFailure) {
            val status = synchronized(lock) {
                slot.state = SlotState.ABORTED
                abortStatus ?: DiagnosticsCaptureStatuses.PARTIAL
            }
            return ShotCheckpointOutcome.Aborted(status)
        }

        val awaited = withTimeoutOrNull(shotUploadTimeoutMs.coerceAtLeast(1L)) {
            slot.uploadDeferred.await()
        }
        if (awaited != null) return awaited

        val timedOutOutcome = synchronized(lock) {
            if (slot.state == SlotState.PENDING) {
                slot.state = SlotState.TIMED_OUT
                partial = true
                recordWaitWindowLocked(slot)
                ShotCheckpointOutcome.TimedOut(slot.node, slot.checkpoint)
            } else if (slot.uploadDeferred.isCompleted) {
                slot.uploadDeferred.getCompleted()
            } else {
                partial = true
                recordWaitWindowLocked(slot)
                ShotCheckpointOutcome.TimedOut(slot.node, slot.checkpoint)
            }
        }
        slot.uploadDeferred.complete(timedOutOutcome)
        return timedOutOutcome
    }

    suspend fun awaitNextShotLine(): String {
        val received = nextShotChannel.receiveCatching().getOrNull() ?: return DONE_LINE
        return synchronized(lock) {
            if (abortStatus != null || received.state != SlotState.PENDING) {
                DONE_LINE
            } else {
                received.issued = true
                "${received.node}\n"
            }
        }
    }

    fun notifyLayoutChanged() {
        synchronized(lock) {
            for (slot in slots.values) {
                if (slot.state == SlotState.PENDING || slot.state == SlotState.UPLOADING) {
                    slot.layoutChanged = true
                }
            }
        }
    }

    suspend fun ingestShotStream(
        node: Int,
        inputStream: InputStream,
        currentLayoutRevision: Long? = null,
    ): ShotIngestResult {
        val claimed: ShotSlot
        val allowedBytes: Long
        synchronized(lock) {
            if (abortStatus != null) {
                return ShotIngestResult.Rejected(DiagnosticsErrorCodes.CAPTURE_ABORTED, "Capture aborted ($abortStatus)")
            }
            val slot = slots[node] ?: return ShotIngestResult.Rejected(
                DiagnosticsErrorCodes.SHOT_NODE_INVALID, "Unknown shot node $node",
            )
            when {
                !slot.issued -> return ShotIngestResult.Rejected(
                    DiagnosticsErrorCodes.SHOT_NODE_INVALID, "Shot node $node has not been issued via /v1/next-shot",
                )
                slot.state == SlotState.UPLOADED || slot.state == SlotState.UPLOADING -> return ShotIngestResult.Rejected(
                    DiagnosticsErrorCodes.SHOT_NODE_REPLAY, "Shot node $node was already consumed",
                )
                slot.state != SlotState.PENDING -> return ShotIngestResult.Rejected(
                    DiagnosticsErrorCodes.SHOT_NODE_INVALID,
                    "Shot node $node is no longer active (${slot.state.name.lowercase(Locale.ROOT)})",
                )
                storedShots.size >= maxShots -> return ShotIngestResult.Rejected(
                    DiagnosticsErrorCodes.SHOT_LIMIT_EXCEEDED, "Maximum shot limit ($maxShots) reached",
                )
            }
            val remainingBudget = (maxTotalBytes - totalAcceptedBytes).coerceAtLeast(0L)
            if (remainingBudget <= 0L) {
                return ShotIngestResult.Rejected(
                    DiagnosticsErrorCodes.SHOT_LIMIT_EXCEEDED, "Maximum total screenshot budget ($maxTotalBytes bytes) exhausted",
                )
            }
            allowedBytes = minOf(maxSingleShotBytes, remainingBudget)
            slot.state = SlotState.UPLOADING
            claimed = slot
            inFlightUploads++
            if (inFlightIdleDeferred.isCompleted) inFlightIdleDeferred = CompletableDeferred()
        }

        stagingDir.mkdirs()
        val tempFile = File(stagingDir, ".tmp_shot_${node}_${System.nanoTime()}.png")
        try {
            val validation = runSuspendCatching {
                StreamingPngValidator.streamAndValidate(inputStream, tempFile, allowedBytes)
            }.getOrElse { err ->
                PngStreamOutcome.Invalid(DiagnosticsErrorCodes.INVALID_PNG, err.message ?: "Failed to read PNG stream")
            }

            if (validation is PngStreamOutcome.Invalid) {
                tempFile.delete()
                markSlotFailedAndResume(claimed)
                return ShotIngestResult.Rejected(validation.errorCode, validation.message)
            }
            val valid = validation as PngStreamOutcome.Valid
            val fileName = formatShotFileName(node, claimed.checkpoint)
            val finalFile = File(stagingDir, fileName)

            val outcome = synchronized(lock) {
                val activeAbort = abortStatus
                if (activeAbort != null) {
                    tempFile.delete()
                    claimed.state = SlotState.ABORTED
                    return@synchronized ShotIngestResult.Rejected(
                        DiagnosticsErrorCodes.CAPTURE_ABORTED, "Capture aborted ($activeAbort) during upload",
                    )
                }
                if (totalAcceptedBytes + valid.sizeBytes > maxTotalBytes) {
                    tempFile.delete()
                    claimed.state = SlotState.TIMED_OUT
                    partial = true
                    return@synchronized ShotIngestResult.Rejected(
                        DiagnosticsErrorCodes.SHOT_LIMIT_EXCEEDED, "Total screenshot bytes exceeded $maxTotalBytes",
                    )
                }
                if (finalFile.exists()) finalFile.delete()
                if (!tempFile.renameTo(finalFile)) {
                    tempFile.delete()
                    claimed.state = SlotState.TIMED_OUT
                    partial = true
                    return@synchronized ShotIngestResult.Rejected(
                        DiagnosticsErrorCodes.INVALID_PNG, "Unable to finalize screenshot cache file",
                    )
                }
                val alignmentUncertain = claimed.layoutChanged ||
                    (currentLayoutRevision != null && currentLayoutRevision != claimed.layoutRevisionBefore)
                val entry = ShotIndexEntry(
                    node = node,
                    checkpoint = claimed.checkpoint,
                    fileName = fileName,
                    stepIndex = claimed.stepIndex,
                    tRequestedMs = claimed.tRequestedMs,
                    tCapturedMs = clockAnchor.relativeMs(),
                    width = valid.width,
                    height = valid.height,
                    sizeBytes = valid.sizeBytes,
                    crc32 = valid.crc32,
                    alignmentUncertain = alignmentUncertain,
                )
                claimed.state = SlotState.UPLOADED
                totalAcceptedBytes += valid.sizeBytes
                storedShots += StoredShotAsset(entry = entry, file = finalFile)
                waitWindows += ShotWaitWindow(node, claimed.checkpoint, claimed.tRequestedMs, entry.tCapturedMs)
                ShotIngestResult.Accepted(entry)
            }

            when (outcome) {
                is ShotIngestResult.Accepted ->
                    claimed.uploadDeferred.complete(ShotCheckpointOutcome.Captured(outcome.entry))
                is ShotIngestResult.Rejected ->
                    claimed.uploadDeferred.complete(
                        ShotCheckpointOutcome.Aborted(abortStatus ?: DiagnosticsCaptureStatuses.PARTIAL),
                    )
            }
            return outcome
        } finally {
            if (tempFile.exists()) tempFile.delete()
            synchronized(lock) {
                inFlightUploads = (inFlightUploads - 1).coerceAtLeast(0)
                if (inFlightUploads == 0) inFlightIdleDeferred.complete(Unit)
            }
        }
    }

    suspend fun awaitInFlightUploads(timeoutMs: Long = DEFAULT_INFLIGHT_AWAIT_TIMEOUT_MS): Boolean {
        val deferred = synchronized(lock) {
            if (inFlightUploads == 0) return true
            inFlightIdleDeferred
        }
        return withTimeoutOrNull(timeoutMs.coerceAtLeast(1L)) {
            deferred.await()
            true
        } ?: false
    }

    fun finish() {
        val pendingToRelease = synchronized(lock) {
            finished = true
            slots.values.filter { it.state == SlotState.PENDING }.onEach { it.state = SlotState.TIMED_OUT }
        }
        nextShotChannel.close()
        for (slot in pendingToRelease) {
            slot.uploadDeferred.complete(ShotCheckpointOutcome.TimedOut(slot.node, slot.checkpoint))
        }
    }

    fun abort(status: String, purgeCapturedFiles: Boolean = false) {
        val toRelease = synchronized(lock) {
            if (abortStatus == null) abortStatus = status
            finished = true
            if (purgeCapturedFiles) {
                for (shot in storedShots) shot.file.delete()
                storedShots.clear()
                totalAcceptedBytes = 0L
            }
            slots.values.filter { it.state == SlotState.PENDING || it.state == SlotState.UPLOADING }.onEach {
                it.state = SlotState.ABORTED
            }
        }
        nextShotChannel.close()
        for (slot in toRelease) {
            slot.uploadDeferred.complete(ShotCheckpointOutcome.Aborted(status))
        }
        stagingDir.listFiles { f -> f.name.startsWith(".tmp_shot_") }?.forEach { it.delete() }
    }

    fun snapshotStoredShots(): List<StoredShotAsset> = synchronized(lock) { storedShots.toList() }

    fun snapshotWaitWindows(): List<ShotWaitWindow> = synchronized(lock) { waitWindows.toList() }

    private fun recordWaitWindowLocked(slot: ShotSlot) {
        val tEnd = clockAnchor.relativeMs().coerceAtLeast(slot.tRequestedMs)
        if (waitWindows.none { it.node == slot.node }) {
            waitWindows += ShotWaitWindow(slot.node, slot.checkpoint, slot.tRequestedMs, tEnd)
        }
    }

    fun currentCaptureStatus(): String = synchronized(lock) {
        abortStatus ?: if (partial) DiagnosticsCaptureStatuses.PARTIAL else DiagnosticsCaptureStatuses.COMPLETE
    }

    fun isAborted(): Boolean = synchronized(lock) { abortStatus != null }

    private fun markSlotFailedAndResume(slot: ShotSlot) {
        synchronized(lock) {
            if (slot.state == SlotState.UPLOADING || slot.state == SlotState.PENDING) {
                slot.state = SlotState.TIMED_OUT
                partial = true
            }
        }
        slot.uploadDeferred.complete(ShotCheckpointOutcome.TimedOut(slot.node, slot.checkpoint))
    }

    private fun formatShotFileName(node: Int, checkpoint: String): String {
        val safeCheckpoint = checkpoint.replace(SAFE_CHECKPOINT_REGEX, "_").take(32).ifEmpty { "shot" }
        return String.format(Locale.US, "shot_%02d_%s.png", node, safeCheckpoint)
    }

    companion object {
        const val DONE_LINE: String = "done\n"
        const val DEFAULT_SHOT_UPLOAD_TIMEOUT_MS: Long = 10_000L
        const val DEFAULT_INFLIGHT_AWAIT_TIMEOUT_MS: Long = 15_000L
        const val MAX_SHOTS_PER_SESSION: Int = 24
        const val MAX_SINGLE_SHOT_BYTES: Long = 16L * 1024L * 1024L
        const val MAX_TOTAL_SHOTS_BYTES: Long = 64L * 1024L * 1024L
        private val SAFE_CHECKPOINT_REGEX: Regex = Regex("[^A-Za-z0-9._-]")
    }
}
