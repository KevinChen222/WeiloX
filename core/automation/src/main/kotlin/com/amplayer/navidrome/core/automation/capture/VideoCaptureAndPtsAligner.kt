package com.amplayer.navidrome.core.automation.capture

import android.media.MediaCodecList
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsCaptureStatuses
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsErrorCodes
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsStepEntry
import com.amplayer.navidrome.core.automation.transport.DebugProviderResponses
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.CRC32
import kotlin.math.abs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString

/**
 * Probes whether device `screenrecord` binary and video encoder support exist.
 * When unavailable, `video` mode fails explicitly without falling back to `MediaProjection`.
 */
fun interface ScreenrecordAvailabilityProbe {
    fun isAvailable(): Boolean
}

/**
 * Optional verifier capable of confirming visual sync-marker alignment on an MP4 recording.
 * Returning `null` forces honest `coarse_window` alignment with `syncUncertain = true`.
 */
fun interface SyncMarkerAlignmentVerifier {
    fun verifyOffsetMs(mp4File: File, track: Mp4TrackExtraction): Long?
}

/**
 * Injectable dependencies for `video` mode pre-checks, MP4 PTS scanning, and sync verification.
 */
data class VideoCaptureDependencies(
    val screenrecordProbe: ScreenrecordAvailabilityProbe = DefaultScreenrecordAvailabilityProbe,
    val mp4PtsExtractor: Mp4PtsExtractor = AndroidMediaExtractorMp4PtsExtractor,
    val syncMarkerVerifier: SyncMarkerAlignmentVerifier = SyncMarkerAlignmentVerifier { _, _ -> null },
    val maxVideoBytes: Long = VideoCaptureCoordinator.MAX_VIDEO_BYTES,
    val minFreeStorageBytes: Long = VideoCaptureCoordinator.VIDEO_MIN_FREE_STORAGE_BYTES,
) {
    companion object {
        val SystemDefault: VideoCaptureDependencies = VideoCaptureDependencies()
    }
}

/**
 * Result of synchronously registering a single-use `/v1/recording/<requestId>` upload before
 * returning the write pipe descriptor to `adb shell content write`.
 */
sealed interface RecordingUploadRegistration {
    data class Accepted(val ingestionBarrier: CompletableDeferred<Unit>) : RecordingUploadRegistration
    data class Rejected(val statusCode: Int, val errorCode: String, val message: String) : RecordingUploadRegistration
}

/**
 * Outcome of streaming, validating, and PTS-indexing an uploaded `screen.mp4` recording.
 */
sealed interface VideoIngestResult {
    data class Accepted(val asset: StoredVideoAsset, val summary: VideoIndexSummaryRecord) : VideoIngestResult
    data class Rejected(
        val errorCode: String,
        val message: String,
        val redactedDropped: Boolean = false,
    ) : VideoIngestResult
}

/**
 * Production probe checking `/system/bin/screenrecord` presence and at least one AVC/HEVC encoder.
 */
object DefaultScreenrecordAvailabilityProbe : ScreenrecordAvailabilityProbe {
    private val CANDIDATE_BINARIES = listOf("/system/bin/screenrecord", "/system/xbin/screenrecord")
    private val SUPPORTED_ENCODER_MIMES = setOf("video/avc", "video/hevc")

    override fun isAvailable(): Boolean {
        if (CANDIDATE_BINARIES.none { File(it).exists() }) return false
        return try {
            val infos = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos ?: return false
            infos.any { info ->
                info.isEncoder && info.supportedTypes.any { it.lowercase() in SUPPORTED_ENCODER_MIMES }
            }
        } catch (_: RuntimeException) {
            false
        }
    }
}

/**
 * Coordinates `video` mode `/v1/done/<requestId>` lifecycle signaling, single-use `/v1/recording/<requestId>`
 * streaming MP4 ingestion with an upfront barrier against pipe-close races, sensitive-screen
 * redaction drops, and zero-decode `video-index.jsonl` PTS alignment.
 */
class VideoCaptureCoordinator(
    val requestId: String,
    private val stagingDir: File,
    val syncMarkerEnabled: Boolean,
    private val dependencies: VideoCaptureDependencies = VideoCaptureDependencies.SystemDefault,
) {
    private val lock = Any()
    private val doneDeferred = CompletableDeferred<String>()

    private var uploadRegistered: Boolean = false
    private var ingestionStarted: Boolean = false
    private var ingestionBarrier: CompletableDeferred<Unit>? = null
    private var abortStatus: String? = null
    private var videoRedactedDropped: Boolean = false
    private var storedVideo: StoredVideoAsset? = null
    private var summaryRecord: VideoIndexSummaryRecord? = null

    fun markCompleted() {
        doneDeferred.complete(DONE_LINE)
    }

    fun markFailed(reason: String) {
        doneDeferred.complete("aborted:${sanitizeReasonToken(reason, fallback = "failed")}\n")
    }

    fun abort(status: String, purgeCapturedFiles: Boolean = false) {
        val fileToDelete = synchronized(lock) {
            if (abortStatus == null) abortStatus = status
            if (purgeCapturedFiles) {
                videoRedactedDropped = true
                val existing = storedVideo?.file
                storedVideo = null
                existing
            } else {
                null
            }
        }
        val clean = sanitizeReasonToken(status, fallback = DiagnosticsCaptureStatuses.ABORTED_REVOKED)
        doneDeferred.complete("aborted:$clean\n")
        fileToDelete?.delete()
        if (purgeCapturedFiles) {
            stagingDir.listFiles { f -> f.name.endsWith(".mp4") }?.forEach { it.delete() }
        }
    }

    suspend fun awaitDoneLine(): String = doneDeferred.await()

    fun registerUpload(): RecordingUploadRegistration = synchronized(lock) {
        if (uploadRegistered) {
            return@synchronized RecordingUploadRegistration.Rejected(
                statusCode = DebugProviderResponses.HTTP_CONFLICT,
                errorCode = DiagnosticsErrorCodes.VIDEO_UPLOAD_REPLAY,
                message = "Recording upload for '$requestId' was already consumed",
            )
        }
        uploadRegistered = true
        val barrier = CompletableDeferred<Unit>()
        ingestionBarrier = barrier
        RecordingUploadRegistration.Accepted(barrier)
    }

    suspend fun awaitPendingIngestion(timeoutMs: Long = DEFAULT_INGESTION_AWAIT_TIMEOUT_MS): Boolean {
        val barrier = synchronized(lock) { ingestionBarrier } ?: return true
        return withTimeoutOrNull(timeoutMs.coerceAtLeast(1L)) {
            barrier.await()
            true
        } ?: false
    }

    suspend fun ingestRecordingStream(
        inputStream: InputStream,
        stepsProvider: suspend () -> Pair<List<DiagnosticsStepEntry>, Long>,
        onFinalized: suspend (VideoIngestResult) -> Unit = {},
    ): VideoIngestResult {
        val barrier = synchronized(lock) {
            if (ingestionStarted) {
                return VideoIngestResult.Rejected(
                    errorCode = DiagnosticsErrorCodes.VIDEO_UPLOAD_REPLAY,
                    message = "Recording upload for '$requestId' was already consumed",
                )
            }
            if (!uploadRegistered) {
                uploadRegistered = true
                ingestionBarrier = CompletableDeferred()
            }
            ingestionStarted = true
            requireNotNull(ingestionBarrier)
        }

        stagingDir.mkdirs()
        val tempFile = File(stagingDir, ".tmp_screen_${System.nanoTime()}.mp4")
        try {
            val outcome = processRecordingStream(inputStream, tempFile, stepsProvider)
            // Commit bundle updates BEFORE releasing ingestionBarrier so /v1/artifacts never races.
            runSuspendCatching { onFinalized(outcome) }
            return outcome
        } finally {
            if (tempFile.exists()) tempFile.delete()
            barrier.complete(Unit)
        }
    }

    fun isRedactedDropped(): Boolean = synchronized(lock) {
        videoRedactedDropped || abortStatus == DiagnosticsCaptureStatuses.ABORTED_SENSITIVE
    }

    fun snapshotStoredVideo(): StoredVideoAsset? = synchronized(lock) { storedVideo }

    fun snapshotSummary(): VideoIndexSummaryRecord? = synchronized(lock) { summaryRecord }

    fun currentCaptureStatus(): String = synchronized(lock) {
        abortStatus ?: DiagnosticsCaptureStatuses.COMPLETE
    }

    private suspend fun processRecordingStream(
        inputStream: InputStream,
        tempFile: File,
        stepsProvider: suspend () -> Pair<List<DiagnosticsStepEntry>, Long>,
    ): VideoIngestResult {
        if (isRedactedDropped()) {
            synchronized(lock) { videoRedactedDropped = true }
            return redactedRejection("Video recording dropped because a sensitive screen was active")
        }

        val streamOutcome = runSuspendCatching {
            streamAndValidateMp4Header(inputStream, tempFile, dependencies.maxVideoBytes)
        }.getOrElse { err ->
            Mp4StreamOutcome.Invalid(DiagnosticsErrorCodes.INVALID_MP4, err.message ?: "Failed to read MP4 stream")
        }
        if (streamOutcome is Mp4StreamOutcome.Invalid) {
            tempFile.delete()
            return VideoIngestResult.Rejected(streamOutcome.errorCode, streamOutcome.message)
        }
        val validStream = streamOutcome as Mp4StreamOutcome.Valid

        if (isRedactedDropped()) {
            tempFile.delete()
            return redactedRejection("Video recording dropped because a sensitive screen activated during upload")
        }

        val extraction = runSuspendCatching {
            dependencies.mp4PtsExtractor.extract(tempFile)
        }.getOrElse { err ->
            Mp4ExtractionOutcome.Invalid(DiagnosticsErrorCodes.INVALID_MP4, err.message ?: "MP4 PTS extraction failed")
        }
        if (extraction is Mp4ExtractionOutcome.Invalid) {
            tempFile.delete()
            return VideoIngestResult.Rejected(extraction.errorCode, extraction.message)
        }
        val track = (extraction as Mp4ExtractionOutcome.Valid).track
        val (steps, sessionDurationMs) = stepsProvider()

        val verifiedOffsetMs = if (syncMarkerEnabled) {
            runSuspendCatching { dependencies.syncMarkerVerifier.verifyOffsetMs(tempFile, track) }.getOrNull()
        } else {
            null
        }
        val (summary, indexJsonl) = VideoPtsAligner.buildVideoIndex(
            requestId = requestId,
            track = track,
            steps = steps,
            sessionDurationMs = sessionDurationMs,
            syncMarkerEnabled = syncMarkerEnabled,
            verifiedSyncOffsetMs = verifiedOffsetMs,
        )

        val finalFile = File(stagingDir, StreamingDiagnosticsZipPackager.FILE_SCREEN_MP4)
        return synchronized(lock) {
            if (videoRedactedDropped || abortStatus == DiagnosticsCaptureStatuses.ABORTED_SENSITIVE) {
                videoRedactedDropped = true
                tempFile.delete()
                finalFile.delete()
                return@synchronized redactedRejection("Video recording dropped due to sensitive screen")
            }
            if (finalFile.exists()) finalFile.delete()
            if (!tempFile.renameTo(finalFile)) {
                tempFile.delete()
                return@synchronized VideoIngestResult.Rejected(
                    DiagnosticsErrorCodes.INVALID_MP4, "Unable to finalize screen.mp4 cache file",
                )
            }
            val asset = StoredVideoAsset(
                file = finalFile,
                fileName = StreamingDiagnosticsZipPackager.FILE_SCREEN_MP4,
                sizeBytes = validStream.sizeBytes,
                crc32 = validStream.crc32,
                videoIndexJsonl = indexJsonl,
            )
            storedVideo = asset
            summaryRecord = summary
            VideoIngestResult.Accepted(asset = asset, summary = summary)
        }
    }

    private fun redactedRejection(message: String): VideoIngestResult.Rejected =
        VideoIngestResult.Rejected(DiagnosticsErrorCodes.CAPTURE_ABORTED, message, redactedDropped = true)

    private sealed interface Mp4StreamOutcome {
        data class Valid(val sizeBytes: Long, val crc32: Long) : Mp4StreamOutcome
        data class Invalid(val errorCode: String, val message: String) : Mp4StreamOutcome
    }

    private fun streamAndValidateMp4Header(
        input: InputStream,
        destFile: File,
        maxAllowedBytes: Long,
    ): Mp4StreamOutcome {
        val crc = CRC32()
        val buffer = ByteArray(STREAM_CHUNK_BYTES)
        val header = ByteArray(FTYP_HEADER_CHECK_BYTES)
        var headerFilled = 0
        var headerValidated = false
        var totalBytes = 0L

        try {
            BufferedOutputStream(FileOutputStream(destFile), STREAM_CHUNK_BYTES).use { out ->
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (read == 0) continue
                    totalBytes += read
                    if (totalBytes > maxAllowedBytes) {
                        return Mp4StreamOutcome.Invalid(
                            DiagnosticsErrorCodes.VIDEO_SIZE_EXCEEDED,
                            "Recording payload exceeded $maxAllowedBytes byte limit",
                        )
                    }
                    if (!headerValidated) {
                        val copyLen = minOf(read, FTYP_HEADER_CHECK_BYTES - headerFilled)
                        System.arraycopy(buffer, 0, header, headerFilled, copyLen)
                        headerFilled += copyLen
                        if (headerFilled == FTYP_HEADER_CHECK_BYTES) {
                            if (!hasValidFtypHeader(header)) {
                                return Mp4StreamOutcome.Invalid(
                                    DiagnosticsErrorCodes.INVALID_MP4,
                                    "Invalid MP4 header: expected 'ftyp' box at bytes 4..7",
                                )
                            }
                            headerValidated = true
                        }
                    }
                    crc.update(buffer, 0, read)
                    out.write(buffer, 0, read)
                }
                out.flush()
            }
        } catch (err: IOException) {
            return Mp4StreamOutcome.Invalid(DiagnosticsErrorCodes.INVALID_MP4, err.message ?: "I/O error reading MP4 stream")
        }

        if (!headerValidated || totalBytes < MIN_VALID_MP4_BYTES) {
            return Mp4StreamOutcome.Invalid(
                DiagnosticsErrorCodes.INVALID_MP4,
                "MP4 stream is empty or truncated before ftyp header",
            )
        }
        return Mp4StreamOutcome.Valid(sizeBytes = totalBytes, crc32 = crc.value)
    }

    private fun hasValidFtypHeader(header: ByteArray): Boolean =
        header[4] == 'f'.code.toByte() && header[5] == 't'.code.toByte() &&
            header[6] == 'y'.code.toByte() && header[7] == 'p'.code.toByte()

    private fun sanitizeReasonToken(raw: String, fallback: String): String =
        raw.trim().replace(SAFE_REASON_REGEX, "_").trim('_').ifEmpty { fallback }

    companion object {
        const val DONE_LINE: String = "done\n"
        const val STREAM_CHUNK_BYTES: Int = 64 * 1024
        const val MAX_VIDEO_BYTES: Long = 100L * 1024L * 1024L
        const val VIDEO_MIN_FREE_STORAGE_BYTES: Long = 120L * 1024L * 1024L
        const val DEFAULT_INGESTION_AWAIT_TIMEOUT_MS: Long = 15_000L
        const val DEFAULT_VIDEO_PRE_ROLL_MS: Long = 300L
        const val DEFAULT_VIDEO_POST_ROLL_MS: Long = 500L
        const val SYNC_METHOD_SYNC_MARKER: String = "sync_marker"
        const val SYNC_METHOD_COARSE_WINDOW: String = "coarse_window"

        private const val FTYP_HEADER_CHECK_BYTES: Int = 8
        private const val MIN_VALID_MP4_BYTES: Long = 12L
        private val SAFE_REASON_REGEX: Regex = Regex("[^A-Za-z0-9._:-]")
    }
}

/**
 * Pure PTS alignment builder mapping extracted MP4 frame timestamps onto navigation steps and
 * serializing `video-index.jsonl` with honest sync-uncertainty bounds.
 */
internal object VideoPtsAligner {

    private const val DEFAULT_COARSE_SLACK_MS: Long = 50L

    fun buildVideoIndex(
        requestId: String,
        track: Mp4TrackExtraction,
        steps: List<DiagnosticsStepEntry>,
        sessionDurationMs: Long,
        syncMarkerEnabled: Boolean,
        verifiedSyncOffsetMs: Long?,
    ): Pair<VideoIndexSummaryRecord, String> {
        val samples = track.samples
        val intervals = if (samples.size > 1) samples.subList(1, samples.size).map { it.frameIntervalMs } else emptyList()
        val avgIntervalMs = if (intervals.isEmpty()) 0.0 else intervals.average()
        val minIntervalMs = intervals.minOrNull() ?: 0L
        val maxIntervalMs = intervals.maxOrNull() ?: 0L
        val keyFrameCount = samples.count { it.isKeyFrame }

        val frameQuantizationMs = avgIntervalMs.toLong().coerceAtLeast(16L)
        val useSyncMarker = syncMarkerEnabled && verifiedSyncOffsetMs != null
        val syncMethod = if (useSyncMarker) {
            VideoCaptureCoordinator.SYNC_METHOD_SYNC_MARKER
        } else {
            VideoCaptureCoordinator.SYNC_METHOD_COARSE_WINDOW
        }
        val syncUncertain = !useSyncMarker
        val offsetMs: Long
        val syncErrorMs: Long
        if (useSyncMarker) {
            offsetMs = verifiedSyncOffsetMs!!.coerceAtLeast(0L)
            syncErrorMs = avgIntervalMs.toLong().coerceAtLeast(1L)
        } else {
            val windowDeltaMs = abs(track.durationMs - sessionDurationMs)
            offsetMs = (track.durationMs - sessionDurationMs).coerceAtLeast(0L) / 2L
            syncErrorMs = (windowDeltaMs / 2L + frameQuantizationMs + DEFAULT_COARSE_SLACK_MS)
                .coerceAtLeast(frameQuantizationMs)
        }

        val summary = VideoIndexSummaryRecord(
            requestId = requestId, mimeType = track.mimeType, width = track.width, height = track.height,
            frameCount = samples.size, keyFrameCount = keyFrameCount, durationMs = track.durationMs,
            avgFrameIntervalMs = avgIntervalMs, minFrameIntervalMs = minIntervalMs, maxFrameIntervalMs = maxIntervalMs,
            syncMethod = syncMethod, syncUncertain = syncUncertain, syncErrorMs = syncErrorMs,
            syncMarkerEnabled = syncMarkerEnabled,
        )

        val sb = StringBuilder(256 + steps.size * 128 + samples.size * 64)
        sb.append(VideoIndexJson.encodeToString(summary)).append('\n')

        for (step in steps) {
            val mappedStartMs = (step.tStartMs + offsetMs).coerceAtLeast(0L)
            val mappedEndMs = (step.tEndMs + offsetMs).coerceAtLeast(mappedStartMs)
            val startIdx = samples.indexOfFirst { it.ptsMs >= mappedStartMs }.let { if (it < 0) samples.lastIndex else it }
            val endIdx = samples.indexOfLast { it.ptsMs <= mappedEndMs }.let { if (it < startIdx) startIdx else it }
            sb.append(
                VideoIndexJson.encodeToString(
                    VideoStepIndexRecord(
                        stepIndex = step.step, action = step.action, tStartMs = step.tStartMs, tEndMs = step.tEndMs,
                        frameRange = VideoFrameRange(startIdx, endIdx, samples[startIdx].ptsMs, samples[endIdx].ptsMs),
                        syncMethod = syncMethod, syncUncertain = syncUncertain, syncErrorMs = syncErrorMs,
                    ),
                ),
            ).append('\n')
        }

        for (sample in samples) {
            sb.append(
                VideoIndexJson.encodeToString(
                    VideoFrameIndexRecord(
                        index = sample.index, ptsMs = sample.ptsMs,
                        frameIntervalMs = sample.frameIntervalMs, isKeyFrame = sample.isKeyFrame,
                    ),
                ),
            ).append('\n')
        }
        return summary to sb.toString()
    }
}
