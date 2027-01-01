package com.amplayer.navidrome.core.automation.capture

import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsStepEntry
import kotlin.math.abs
import kotlinx.serialization.encodeToString

/**
 * Execution timing window captured during a diagnostics session for accurate PTS alignment
 * (`sync_marker` edge comparison and calibrated `coarse_window` fallback).
 */
data class VideoAlignmentWindow(
    val steps: List<DiagnosticsStepEntry>,
    val sessionDurationMs: Long,
    val runStartedAtRelativeMs: Long? = null,
    val syncMarkerActivatedRelativeMs: Long? = null,
    val syncMarkerDeactivatedRelativeMs: Long? = null,
    val doneSignaledAtRelativeMs: Long? = null,
)

/**
 * Monotonic session timestamps describing when the corner sync marker was enabled and disabled
 * relative to `clockAnchor.t0MonoNanos`.
 */
data class SyncMarkerVerificationContext(
    val activatedRelativeMs: Long,
    val deactivatedRelativeMs: Long? = null,
)

/**
 * Compact ARGB/RGB pixel patch cropped from the top-right corner of a decoded video frame.
 */
data class RgbCornerPatch(
    val width: Int,
    val height: Int,
    val pixels: IntArray,
)

/**
 * Outcome of visual sync-marker alignment against decoded MP4 corner patches.
 */
sealed interface SyncMarkerVerificationResult {
    data class Verified(
        val signedOffsetMs: Long,
        val risingEdgePtsMs: Long? = null,
        val fallingEdgePtsMs: Long? = null,
    ) : SyncMarkerVerificationResult

    data class Failed(val reason: String) : SyncMarkerVerificationResult
}

/**
 * Pure JVM visual sync-marker detector and coarse-sweep + binary-search edge aligner.
 *
 * Detects the high-contrast top-right marker (`16x16` dark border + `8x8` `#00FF00` core) inside
 * a `32x32` ROI, locates rising (`OFF -> ON`) and/or falling (`ON -> OFF`) transitions in ~10-18
 * frame probes, validates pulse width when both edges are visible, and returns a signed PTS offset
 * (`videoPtsMs - sessionRelativeMs`).
 */
object SyncMarkerAlignmentAlgorithm {

    const val ROI_SIZE_PX: Int = 32
    const val MAX_PULSE_DURATION_TOLERANCE_MS: Long = 120L

    const val REASON_MARKER_NEVER_DETECTED: String = "marker_never_detected"
    const val REASON_MARKER_ALWAYS_ON_NO_EDGE: String = "marker_always_on_no_edge"
    const val REASON_DURATION_MISMATCH: String = "duration_mismatch"
    const val REASON_DECODE_FAILED: String = "decode_failed"
    const val REASON_VERIFIER_UNAVAILABLE: String = "verifier_unavailable"

    private const val COARSE_INTERIOR_SAMPLES: Int = 8
    private const val GREEN_MIN: Int = 160
    private const val GREEN_DOMINANCE_MIN: Int = 75
    private const val DARK_MAX: Int = 65
    private const val MIN_GREEN_CORE_PIXELS: Int = 4
    private const val MIN_DARK_BORDER_PIXELS: Int = 4
    private const val MIN_DARK_BORDER_SIDES: Int = 2
    private const val BORDER_HALO_PX: Int = 2

    fun align(
        track: Mp4TrackExtraction,
        context: SyncMarkerVerificationContext,
        frameProbe: (rawPtsUs: Long) -> RgbCornerPatch?,
    ): SyncMarkerVerificationResult {
        val samples = track.samples
        if (samples.isEmpty()) return SyncMarkerVerificationResult.Failed(REASON_DECODE_FAILED)

        val cache = HashMap<Int, Boolean?>()
        fun probe(index: Int): Boolean? {
            if (index in cache) return cache[index]
            val rawPtsUs = track.basePtsUs + samples[index].ptsUs
            val result = frameProbe(rawPtsUs)?.let(::isMarkerPresent)
            cache[index] = result
            return result
        }

        val coarseIndices = buildCoarseSampleIndices(samples.size)
        val decodedCoarse = ArrayList<Pair<Int, Boolean>>(coarseIndices.size)
        for (idx in coarseIndices) {
            val present = probe(idx) ?: continue
            decodedCoarse += idx to present
        }
        if (decodedCoarse.isEmpty()) {
            return SyncMarkerVerificationResult.Failed(REASON_DECODE_FAILED)
        }

        val firstOnPos = decodedCoarse.indexOfFirst { it.second }
        if (firstOnPos < 0) {
            return SyncMarkerVerificationResult.Failed(REASON_MARKER_NEVER_DETECTED)
        }

        var risingPtsMs: Long? = null
        if (firstOnPos > 0) {
            val lo = decodedCoarse[firstOnPos - 1].first
            val hi = decodedCoarse[firstOnPos].first
            val risingIdx = binarySearchEdge(lo, hi, targetAtHigh = true, ::probe)
            risingPtsMs = samples[risingIdx].ptsMs
        }

        var fallingPtsMs: Long? = null
        val fallingPos = (firstOnPos until decodedCoarse.lastIndex).firstOrNull { pos ->
            decodedCoarse[pos].second && !decodedCoarse[pos + 1].second
        }
        if (fallingPos != null) {
            val lo = decodedCoarse[fallingPos].first
            val hi = decodedCoarse[fallingPos + 1].first
            val fallingIdx = binarySearchEdge(lo, hi, targetAtHigh = false, ::probe)
            fallingPtsMs = samples[fallingIdx].ptsMs
        }

        if (risingPtsMs == null && fallingPtsMs == null) {
            return SyncMarkerVerificationResult.Failed(REASON_MARKER_ALWAYS_ON_NO_EDGE)
        }

        if (risingPtsMs != null && fallingPtsMs != null) {
            val deactivatedMs = context.deactivatedRelativeMs
            if (deactivatedMs != null) {
                val observedPulseMs = (fallingPtsMs - risingPtsMs).coerceAtLeast(0L)
                val expectedPulseMs = (deactivatedMs - context.activatedRelativeMs).coerceAtLeast(0L)
                if (abs(observedPulseMs - expectedPulseMs) > MAX_PULSE_DURATION_TOLERANCE_MS) {
                    return SyncMarkerVerificationResult.Failed(REASON_DURATION_MISMATCH)
                }
            }
            return SyncMarkerVerificationResult.Verified(
                signedOffsetMs = risingPtsMs - context.activatedRelativeMs,
                risingEdgePtsMs = risingPtsMs,
                fallingEdgePtsMs = fallingPtsMs,
            )
        }

        if (risingPtsMs != null) {
            return SyncMarkerVerificationResult.Verified(
                signedOffsetMs = risingPtsMs - context.activatedRelativeMs,
                risingEdgePtsMs = risingPtsMs,
                fallingEdgePtsMs = null,
            )
        }

        val deactivatedMs = context.deactivatedRelativeMs
            ?: return SyncMarkerVerificationResult.Failed(REASON_MARKER_ALWAYS_ON_NO_EDGE)
        return SyncMarkerVerificationResult.Verified(
            signedOffsetMs = fallingPtsMs!! - deactivatedMs,
            risingEdgePtsMs = null,
            fallingEdgePtsMs = fallingPtsMs,
        )
    }

    /**
     * Classifies whether the top-right `32x32` ROI of [patch] contains a contiguous high-green
     * marker core bordered by dark pixels.
     */
    fun isMarkerPresent(patch: RgbCornerPatch): Boolean {
        val w = patch.width
        val h = patch.height
        if (w <= 0 || h <= 0 || patch.pixels.size < w * h) return false

        val roiW = minOf(w, ROI_SIZE_PX)
        val roiH = minOf(h, ROI_SIZE_PX)
        val originX = w - roiW
        val total = roiW * roiH
        val greenMask = BooleanArray(total)
        val darkMask = BooleanArray(total)
        var greenTotal = 0

        for (ry in 0 until roiH) {
            val rowOffset = ry * w + originX
            val roiRow = ry * roiW
            for (rx in 0 until roiW) {
                val argb = patch.pixels[rowOffset + rx]
                val r = (argb ushr 16) and 0xFF
                val g = (argb ushr 8) and 0xFF
                val b = argb and 0xFF
                if (g >= GREEN_MIN && (g - maxOf(r, b)) >= GREEN_DOMINANCE_MIN) {
                    greenMask[roiRow + rx] = true
                    greenTotal++
                } else if (r <= DARK_MAX && g <= DARK_MAX && b <= DARK_MAX) {
                    darkMask[roiRow + rx] = true
                }
            }
        }
        if (greenTotal < MIN_GREEN_CORE_PIXELS) return false

        val visited = BooleanArray(total)
        val queue = IntArray(total)
        for (start in 0 until total) {
            if (!greenMask[start] || visited[start]) continue
            var head = 0
            var tail = 0
            queue[tail++] = start
            visited[start] = true
            var minX = start % roiW
            var maxX = minX
            var minY = start / roiW
            var maxY = minY

            while (head < tail) {
                val curr = queue[head++]
                val cx = curr % roiW
                val cy = curr / roiW
                if (cx < minX) minX = cx
                if (cx > maxX) maxX = cx
                if (cy < minY) minY = cy
                if (cy > maxY) maxY = cy

                if (cx > 0 && greenMask[curr - 1] && !visited[curr - 1]) {
                    visited[curr - 1] = true
                    queue[tail++] = curr - 1
                }
                if (cx + 1 < roiW && greenMask[curr + 1] && !visited[curr + 1]) {
                    visited[curr + 1] = true
                    queue[tail++] = curr + 1
                }
                if (cy > 0 && greenMask[curr - roiW] && !visited[curr - roiW]) {
                    visited[curr - roiW] = true
                    queue[tail++] = curr - roiW
                }
                if (cy + 1 < roiH && greenMask[curr + roiW] && !visited[curr + roiW]) {
                    visited[curr + roiW] = true
                    queue[tail++] = curr + roiW
                }
            }

            val compSize = tail
            if (compSize >= MIN_GREEN_CORE_PIXELS && (maxX - minX + 1) >= 2 && (maxY - minY + 1) >= 2) {
                if (hasAdjacentDarkBorder(darkMask, roiW, roiH, minX, maxX, minY, maxY)) {
                    return true
                }
            }
        }
        return false
    }

    private fun hasAdjacentDarkBorder(
        darkMask: BooleanArray,
        roiW: Int,
        roiH: Int,
        minX: Int,
        maxX: Int,
        minY: Int,
        maxY: Int,
    ): Boolean {
        val x0 = (minX - BORDER_HALO_PX).coerceAtLeast(0)
        val x1 = (maxX + BORDER_HALO_PX).coerceAtMost(roiW - 1)
        val y0 = (minY - BORDER_HALO_PX).coerceAtLeast(0)
        val y1 = (maxY + BORDER_HALO_PX).coerceAtMost(roiH - 1)

        var darkCount = 0
        var hasTop = false
        var hasBottom = false
        var hasLeft = false
        var hasRight = false

        for (y in y0..y1) {
            val row = y * roiW
            for (x in x0..x1) {
                if (x in minX..maxX && y in minY..maxY) continue
                if (!darkMask[row + x]) continue
                darkCount++
                if (y < minY) hasTop = true
                if (y > maxY) hasBottom = true
                if (x < minX) hasLeft = true
                if (x > maxX) hasRight = true
            }
        }
        val borderedSides = (if (hasTop) 1 else 0) +
            (if (hasBottom) 1 else 0) +
            (if (hasLeft) 1 else 0) +
            (if (hasRight) 1 else 0)
        return darkCount >= MIN_DARK_BORDER_PIXELS && borderedSides >= MIN_DARK_BORDER_SIDES
    }

    private fun buildCoarseSampleIndices(sampleCount: Int): List<Int> {
        if (sampleCount <= 1) return listOf(0)
        val last = sampleCount - 1
        val indices = LinkedHashSet<Int>(COARSE_INTERIOR_SAMPLES + 2)
        indices += 0
        for (k in 1..COARSE_INTERIOR_SAMPLES) {
            indices += ((last.toLong() * k) / (COARSE_INTERIOR_SAMPLES + 1L)).toInt()
        }
        indices += last
        return indices.sorted()
    }

    private fun binarySearchEdge(
        lowIndex: Int,
        highIndex: Int,
        targetAtHigh: Boolean,
        probe: (Int) -> Boolean?,
    ): Int {
        var lo = lowIndex
        var hi = highIndex
        while (hi - lo > 1) {
            val mid = lo + (hi - lo) / 2
            val state = probe(mid) ?: break
            if (state == targetAtHigh) {
                hi = mid
            } else {
                lo = mid
            }
        }
        return hi
    }
}

/**
 * Pure PTS alignment builder mapping extracted MP4 frame timestamps onto navigation steps and
 * serializing `video-index.jsonl` with honest sync-uncertainty bounds and coverage statuses.
 */
internal object VideoPtsAligner {

    private const val DEFAULT_COARSE_SLACK_MS: Long = 50L

    fun buildVideoIndex(
        requestId: String,
        track: Mp4TrackExtraction,
        alignmentWindow: VideoAlignmentWindow,
        syncMarkerEnabled: Boolean,
        syncVerificationResult: SyncMarkerVerificationResult?,
    ): Pair<VideoIndexSummaryRecord, String> {
        val samples = track.samples
        val steps = alignmentWindow.steps
        val intervals = if (samples.size > 1) samples.subList(1, samples.size).map { it.frameIntervalMs } else emptyList()
        val avgIntervalMs = if (intervals.isEmpty()) 0.0 else intervals.average()
        val minIntervalMs = intervals.minOrNull() ?: 0L
        val maxIntervalMs = intervals.maxOrNull() ?: 0L
        val keyFrameCount = samples.count { it.isKeyFrame }

        val frameQuantizationMs = avgIntervalMs.toLong().coerceAtLeast(16L)
        val verified = if (syncMarkerEnabled) syncVerificationResult as? SyncMarkerVerificationResult.Verified else null
        val useSyncMarker = verified != null
        val syncFailureReason = if (syncMarkerEnabled && !useSyncMarker) {
            (syncVerificationResult as? SyncMarkerVerificationResult.Failed)?.reason
        } else {
            null
        }
        val syncMethod = if (useSyncMarker) {
            VideoCaptureCoordinator.SYNC_METHOD_SYNC_MARKER
        } else {
            VideoCaptureCoordinator.SYNC_METHOD_COARSE_WINDOW
        }
        val syncUncertain = !useSyncMarker
        val offsetMs: Long
        val syncErrorMs: Long
        if (useSyncMarker) {
            offsetMs = verified!!.signedOffsetMs
            syncErrorMs = avgIntervalMs.toLong().coerceAtLeast(1L)
        } else {
            val runStartMs = alignmentWindow.runStartedAtRelativeMs ?: steps.minOfOrNull { it.tStartMs } ?: 0L
            val runEndMs = alignmentWindow.doneSignaledAtRelativeMs
                ?: steps.maxOfOrNull { it.tEndMs }
                ?: alignmentWindow.sessionDurationMs
            val execDurationMs = (runEndMs - runStartMs).coerceAtLeast(0L)
            val leadInMs = (track.durationMs - execDurationMs) / 2L
            offsetMs = leadInMs - runStartMs
            val windowDeltaMs = abs(track.durationMs - execDurationMs)
            syncErrorMs = (windowDeltaMs / 2L + frameQuantizationMs + DEFAULT_COARSE_SLACK_MS)
                .coerceAtLeast(frameQuantizationMs)
        }

        val summary = VideoIndexSummaryRecord(
            requestId = requestId, mimeType = track.mimeType, width = track.width, height = track.height,
            frameCount = samples.size, keyFrameCount = keyFrameCount, durationMs = track.durationMs,
            avgFrameIntervalMs = avgIntervalMs, minFrameIntervalMs = minIntervalMs, maxFrameIntervalMs = maxIntervalMs,
            syncMethod = syncMethod, syncUncertain = syncUncertain, syncErrorMs = syncErrorMs,
            syncMarkerEnabled = syncMarkerEnabled, syncFailureReason = syncFailureReason,
        )

        val sb = StringBuilder(256 + steps.size * 128 + samples.size * 64)
        sb.append(VideoIndexJson.encodeToString(summary)).append('\n')

        val firstPtsMs = samples.firstOrNull()?.ptsMs ?: 0L
        val lastPtsMs = samples.lastOrNull()?.ptsMs ?: 0L
        for (step in steps) {
            val mappedStartMs = step.tStartMs + offsetMs
            val mappedEndMs = maxOf(step.tEndMs + offsetMs, mappedStartMs)
            val (coverageStatus, frameRange, count) = mapStepRange(samples, firstPtsMs, lastPtsMs, mappedStartMs, mappedEndMs)
            sb.append(
                VideoIndexJson.encodeToString(
                    VideoStepIndexRecord(
                        stepIndex = step.step, action = step.action, tStartMs = step.tStartMs, tEndMs = step.tEndMs,
                        frameRange = frameRange, coverageStatus = coverageStatus, frameCount = count,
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

    private fun mapStepRange(
        samples: List<Mp4SampleTimestamp>,
        firstPtsMs: Long,
        lastPtsMs: Long,
        mappedStartMs: Long,
        mappedEndMs: Long,
    ): Triple<String, VideoFrameRange?, Int> {
        if (samples.isEmpty() || mappedEndMs < firstPtsMs || mappedStartMs > lastPtsMs) {
            return Triple(VideoStepIndexRecord.COVERAGE_OUT_OF_RANGE, null, 0)
        }
        val isPartial = mappedStartMs < firstPtsMs || mappedEndMs > lastPtsMs
        val clampedStart = mappedStartMs.coerceIn(firstPtsMs, lastPtsMs)
        val clampedEnd = mappedEndMs.coerceIn(clampedStart, lastPtsMs)
        var startIdx = samples.indexOfFirst { it.ptsMs >= clampedStart }
        var endIdx = samples.indexOfLast { it.ptsMs <= clampedEnd }
        if (startIdx < 0 || endIdx < startIdx) {
            val midMs = clampedStart + (clampedEnd - clampedStart) / 2L
            val nearest = samples.indices.minByOrNull { abs(samples[it].ptsMs - midMs) } ?: 0
            startIdx = nearest
            endIdx = nearest
        }
        val range = VideoFrameRange(startIdx, endIdx, samples[startIdx].ptsMs, samples[endIdx].ptsMs)
        val status = if (isPartial) VideoStepIndexRecord.COVERAGE_PARTIAL else VideoStepIndexRecord.COVERAGE_COVERED
        return Triple(status, range, endIdx - startIdx + 1)
    }
}
