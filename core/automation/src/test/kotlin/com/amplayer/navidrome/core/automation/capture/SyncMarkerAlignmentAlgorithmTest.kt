package com.amplayer.navidrome.core.automation.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncMarkerAlignmentAlgorithmTest {

    @Test
    fun `ROI classifier accepts native 16x16 and downscaled 8x8 markers and rejects unbordered green or dark patches`() {
        assertTrue(SyncMarkerAlignmentAlgorithm.isMarkerPresent(buildMarkerPatch(outerSize = 16, coreSize = 8, inset = 4)))
        assertTrue(SyncMarkerAlignmentAlgorithm.isMarkerPresent(buildMarkerPatch(outerSize = 8, coreSize = 4, inset = 2)))
        assertFalse(SyncMarkerAlignmentAlgorithm.isMarkerPresent(buildSolidPatch(0xFF101010.toInt())))
        assertFalse(SyncMarkerAlignmentAlgorithm.isMarkerPresent(buildSolidPatch(0xFF00FF00.toInt())))

        val noisyPixel = buildSolidPatch(0xFF101010.toInt())
        noisyPixel.pixels[5 * 32 + 25] = 0xFF00FF00.toInt()
        assertFalse(SyncMarkerAlignmentAlgorithm.isMarkerPresent(noisyPixel))
    }

    @Test
    fun `binary search aligns both rising and falling edges with signed negative offset and respects basePtsUs`() {
        val basePtsUs = 500_000L
        val track = buildTrack(count = 180, intervalMs = 16L, basePtsUs = basePtsUs)
        val markerOn = buildMarkerPatch(outerSize = 16, coreSize = 8, inset = 4)
        val markerOff = buildSolidPatch(0xFF181818.toInt())

        // Video PTS [400ms..1600ms) has marker ON; session activated at 2200ms, deactivated at 3400ms -> offset = -1800ms.
        val probedPtsUs = mutableListOf<Long>()
        val result = SyncMarkerAlignmentAlgorithm.align(
            track = track,
            context = SyncMarkerVerificationContext(
                activatedRelativeMs = 2_200L,
                deactivatedRelativeMs = 3_400L,
            ),
        ) { rawPtsUs ->
            probedPtsUs += rawPtsUs
            val relMs = (rawPtsUs - basePtsUs) / 1_000L
            if (relMs in 400L until 1_600L) markerOn else markerOff
        }

        assertTrue("Expected Verified result but got $result", result is SyncMarkerVerificationResult.Verified)
        val verified = result as SyncMarkerVerificationResult.Verified
        assertTrue("Expected signed negative offset, got ${verified.signedOffsetMs}", verified.signedOffsetMs in -1_816L..-1_784L)
        assertTrue("Expected bounded probe count, got ${probedPtsUs.size}", probedPtsUs.size <= 22)
        assertTrue("All probes must include basePtsUs", probedPtsUs.all { it >= basePtsUs })
    }

    @Test
    fun `aligns via falling edge when frame 0 is already ON`() {
        val track = buildTrack(count = 120, intervalMs = 16L)
        val markerOn = buildMarkerPatch(outerSize = 16, coreSize = 8, inset = 4)
        val markerOff = buildSolidPatch(0xFF202020.toInt())

        val result = SyncMarkerAlignmentAlgorithm.align(
            track = track,
            context = SyncMarkerVerificationContext(
                activatedRelativeMs = 1_000L,
                deactivatedRelativeMs = 2_100L,
            ),
        ) { rawPtsUs ->
            val relMs = rawPtsUs / 1_000L
            if (relMs < 800L) markerOn else markerOff
        }

        assertTrue("Expected Verified via falling edge, got $result", result is SyncMarkerVerificationResult.Verified)
        val verified = result as SyncMarkerVerificationResult.Verified
        assertEquals(null, verified.risingEdgePtsMs)
        assertTrue("Expected offset near -1300ms, got ${verified.signedOffsetMs}", verified.signedOffsetMs in -1_316L..-1_284L)
    }

    @Test
    fun `reports structured failure reasons for never detected always on duration mismatch and decode failure`() {
        val track = buildTrack(count = 120, intervalMs = 16L)
        val markerOn = buildMarkerPatch(outerSize = 16, coreSize = 8, inset = 4)
        val markerOff = buildSolidPatch(0xFF202020.toInt())
        val ctx = SyncMarkerVerificationContext(activatedRelativeMs = 500L, deactivatedRelativeMs = 1_500L)

        val never = SyncMarkerAlignmentAlgorithm.align(track, ctx) { markerOff }
        assertEquals(SyncMarkerVerificationResult.Failed(SyncMarkerAlignmentAlgorithm.REASON_MARKER_NEVER_DETECTED), never)

        val alwaysOn = SyncMarkerAlignmentAlgorithm.align(track, ctx) { markerOn }
        assertEquals(SyncMarkerVerificationResult.Failed(SyncMarkerAlignmentAlgorithm.REASON_MARKER_ALWAYS_ON_NO_EDGE), alwaysOn)

        val decodeFailed = SyncMarkerAlignmentAlgorithm.align(track, ctx) { null }
        assertEquals(SyncMarkerVerificationResult.Failed(SyncMarkerAlignmentAlgorithm.REASON_DECODE_FAILED), decodeFailed)

        // Observed pulse = 320ms vs expected = 1000ms -> delta 680ms > 120ms tolerance.
        val mismatch = SyncMarkerAlignmentAlgorithm.align(track, ctx) { rawPtsUs ->
            val relMs = rawPtsUs / 1_000L
            if (relMs in 320L until 640L) markerOn else markerOff
        }
        assertEquals(SyncMarkerVerificationResult.Failed(SyncMarkerAlignmentAlgorithm.REASON_DURATION_MISMATCH), mismatch)
    }

    private fun buildTrack(count: Int, intervalMs: Long, basePtsUs: Long = 0L): Mp4TrackExtraction {
        val samples = List(count) { i ->
            val ptsMs = i * intervalMs
            Mp4SampleTimestamp(
                index = i,
                ptsUs = ptsMs * 1_000L,
                ptsMs = ptsMs,
                frameIntervalMs = if (i == 0) 0L else intervalMs,
                isKeyFrame = i % 30 == 0,
            )
        }
        return Mp4TrackExtraction(
            mimeType = "video/avc",
            width = 1080,
            height = 2400,
            durationMs = samples.last().ptsMs,
            samples = samples,
            basePtsUs = basePtsUs,
        )
    }

    private fun buildSolidPatch(argb: Int, size: Int = 32): RgbCornerPatch =
        RgbCornerPatch(width = size, height = size, pixels = IntArray(size * size) { argb })

    private fun buildMarkerPatch(outerSize: Int, coreSize: Int, inset: Int, size: Int = 32): RgbCornerPatch {
        val pixels = IntArray(size * size) { 0xFFD0D0D0.toInt() }
        val outerX0 = size - inset - outerSize
        val outerY0 = inset
        val border = (outerSize - coreSize) / 2
        val coreX0 = outerX0 + border
        val coreY0 = outerY0 + border

        for (y in outerY0 until (outerY0 + outerSize)) {
            for (x in outerX0 until (outerX0 + outerSize)) {
                pixels[y * size + x] = 0xFF0A0A0A.toInt()
            }
        }
        for (y in coreY0 until (coreY0 + coreSize)) {
            for (x in coreX0 until (coreX0 + coreSize)) {
                pixels[y * size + x] = 0xFF00FA05.toInt()
            }
        }
        return RgbCornerPatch(width = size, height = size, pixels = pixels)
    }
}
