package com.amplayer.navidrome.core.automation.capture

import android.media.MediaExtractor
import android.media.MediaFormat
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsErrorCodes
import java.io.File
import java.io.IOException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Single sample presentation timestamp scanned from an MP4 video track without decoding pixels.
 */
@Serializable
data class Mp4SampleTimestamp(
    val index: Int,
    val ptsUs: Long,
    val ptsMs: Long,
    val frameIntervalMs: Long,
    val isKeyFrame: Boolean,
)

/**
 * Zero-decode metadata and sample timestamp timeline extracted from an MP4 video track.
 */
data class Mp4TrackExtraction(
    val mimeType: String,
    val width: Int,
    val height: Int,
    val durationMs: Long,
    val samples: List<Mp4SampleTimestamp>,
    val basePtsUs: Long = 0L,
)

/**
 * Outcome of validating an MP4 container (`moov` + video track) and extracting sample PTS values.
 */
sealed interface Mp4ExtractionOutcome {
    data class Valid(val track: Mp4TrackExtraction) : Mp4ExtractionOutcome
    data class Invalid(val errorCode: String, val message: String) : Mp4ExtractionOutcome
}

/**
 * Pluggable MP4 sample PTS scanner enabling pure JVM unit tests alongside Android [MediaExtractor].
 */
fun interface Mp4PtsExtractor {
    fun extract(mp4File: File): Mp4ExtractionOutcome
}

/**
 * Frame index bounds mapped to a single navigation step inside `video-index.jsonl`.
 */
@Serializable
data class VideoFrameRange(
    val startFrame: Int,
    val endFrame: Int,
    val startPtsMs: Long,
    val endPtsMs: Long,
)

/**
 * Header summary line written first in `video-index.jsonl`.
 */
@Serializable
data class VideoIndexSummaryRecord(
    val kind: String = KIND_SUMMARY,
    val requestId: String,
    val mimeType: String,
    val width: Int,
    val height: Int,
    val frameCount: Int,
    val keyFrameCount: Int,
    val durationMs: Long,
    val avgFrameIntervalMs: Double,
    val minFrameIntervalMs: Long,
    val maxFrameIntervalMs: Long,
    val syncMethod: String,
    val syncUncertain: Boolean,
    val syncErrorMs: Long,
    val syncMarkerEnabled: Boolean = false,
    val syncFailureReason: String? = null,
) {
    companion object {
        const val KIND_SUMMARY: String = "summary"
    }
}

/**
 * Per-step alignment mapping line written to `video-index.jsonl`.
 */
@Serializable
data class VideoStepIndexRecord(
    val kind: String = KIND_STEP,
    val stepIndex: Int,
    val action: String,
    val tStartMs: Long,
    val tEndMs: Long,
    val frameRange: VideoFrameRange? = null,
    val coverageStatus: String = COVERAGE_COVERED,
    val frameCount: Int = 0,
    val syncMethod: String,
    val syncUncertain: Boolean,
    val syncErrorMs: Long,
) {
    companion object {
        const val KIND_STEP: String = "step"
        const val COVERAGE_COVERED: String = "covered"
        const val COVERAGE_PARTIAL: String = "partial"
        const val COVERAGE_OUT_OF_RANGE: String = "out_of_range"
    }
}

/**
 * Per-sample PTS line written to `video-index.jsonl`.
 */
@Serializable
data class VideoFrameIndexRecord(
    val kind: String = KIND_FRAME,
    val index: Int,
    val ptsMs: Long,
    val frameIntervalMs: Long,
    val isKeyFrame: Boolean,
) {
    companion object {
        const val KIND_FRAME: String = "frame"
    }
}

/**
 * Explicit-defaults JSON codec for `video-index.jsonl` so alignment honesty flags
 * (`syncUncertain`, `syncErrorMs`, `isKeyFrame`) are never omitted.
 */
internal val VideoIndexJson: Json = Json {
    encodeDefaults = true
    ignoreUnknownKeys = true
    explicitNulls = false
}

/**
 * Android [MediaExtractor] zero-decode MP4 scanner: verifies an intact `moov` atom and video
 * track and iterates `sampleTime` / `sampleFlags` without instantiating any decoder or reading pixels.
 */
object AndroidMediaExtractorMp4PtsExtractor : Mp4PtsExtractor {

    private const val MAX_EXTRACTED_SAMPLES: Int = 36_000
    private const val MICROS_PER_MILLIS: Long = 1_000L

    override fun extract(mp4File: File): Mp4ExtractionOutcome {
        if (!mp4File.isFile || mp4File.length() < MIN_MP4_BYTES) {
            return Mp4ExtractionOutcome.Invalid(
                DiagnosticsErrorCodes.INVALID_MP4,
                "MP4 file is missing or truncated",
            )
        }
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(mp4File.absolutePath)
            val trackCount = extractor.trackCount
            var videoTrackIndex = -1
            var videoFormat: MediaFormat? = null
            var videoMime = ""
            for (i in 0 until trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/")) {
                    videoTrackIndex = i
                    videoFormat = fmt
                    videoMime = mime
                    break
                }
            }
            if (videoTrackIndex < 0 || videoFormat == null) {
                return Mp4ExtractionOutcome.Invalid(
                    DiagnosticsErrorCodes.INVALID_MP4,
                    "MP4 container contains no video/* track",
                )
            }

            extractor.selectTrack(videoTrackIndex)
            val width = readIntOrZero(videoFormat, MediaFormat.KEY_WIDTH)
            val height = readIntOrZero(videoFormat, MediaFormat.KEY_HEIGHT)
            val formatDurationUs = readLongOrZero(videoFormat, MediaFormat.KEY_DURATION)

            val samples = ArrayList<Mp4SampleTimestamp>()
            var basePtsUs: Long? = null
            var prevPtsMs = 0L
            var index = 0
            while (index < MAX_EXTRACTED_SAMPLES) {
                val rawPtsUs = extractor.sampleTime
                if (rawPtsUs < 0L) break
                val anchorUs = basePtsUs ?: rawPtsUs.also { basePtsUs = it }
                val relativePtsUs = (rawPtsUs - anchorUs).coerceAtLeast(0L)
                val ptsMs = relativePtsUs / MICROS_PER_MILLIS
                val intervalMs = if (index == 0) 0L else (ptsMs - prevPtsMs).coerceAtLeast(0L)
                val isKeyFrame = (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                samples += Mp4SampleTimestamp(
                    index = index,
                    ptsUs = relativePtsUs,
                    ptsMs = ptsMs,
                    frameIntervalMs = intervalMs,
                    isKeyFrame = isKeyFrame,
                )
                prevPtsMs = ptsMs
                index++
                if (!extractor.advance()) break
            }

            if (samples.isEmpty()) {
                return Mp4ExtractionOutcome.Invalid(
                    DiagnosticsErrorCodes.INVALID_MP4,
                    "MP4 video track contains no readable sample timestamps",
                )
            }

            val durationMs = maxOf(
                formatDurationUs / MICROS_PER_MILLIS,
                samples.last().ptsMs,
            )
            Mp4ExtractionOutcome.Valid(
                Mp4TrackExtraction(
                    mimeType = videoMime,
                    width = width,
                    height = height,
                    durationMs = durationMs,
                    samples = samples,
                    basePtsUs = basePtsUs ?: 0L,
                ),
            )
        } catch (err: IOException) {
            Mp4ExtractionOutcome.Invalid(
                DiagnosticsErrorCodes.INVALID_MP4,
                "MP4 container parse failed (corrupt or missing moov atom): ${err.message ?: "io_error"}",
            )
        } catch (err: RuntimeException) {
            Mp4ExtractionOutcome.Invalid(
                DiagnosticsErrorCodes.INVALID_MP4,
                "MP4 extraction failed: ${err.message ?: err.javaClass.simpleName}",
            )
        } finally {
            extractor.release()
        }
    }

    private fun readIntOrZero(format: MediaFormat, key: String): Int =
        if (format.containsKey(key)) format.getInteger(key) else 0

    private fun readLongOrZero(format: MediaFormat, key: String): Long =
        if (format.containsKey(key)) format.getLong(key) else 0L

    private const val MIN_MP4_BYTES: Long = 12L
}
