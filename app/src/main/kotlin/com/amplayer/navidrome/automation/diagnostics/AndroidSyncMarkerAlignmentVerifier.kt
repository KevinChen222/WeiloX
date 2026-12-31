package com.amplayer.navidrome.automation.diagnostics

import android.media.MediaMetadataRetriever
import com.amplayer.navidrome.core.automation.capture.Mp4TrackExtraction
import com.amplayer.navidrome.core.automation.capture.RgbCornerPatch
import com.amplayer.navidrome.core.automation.capture.SyncMarkerAlignmentAlgorithm
import com.amplayer.navidrome.core.automation.capture.SyncMarkerAlignmentVerifier
import com.amplayer.navidrome.core.automation.capture.SyncMarkerVerificationContext
import com.amplayer.navidrome.core.automation.capture.SyncMarkerVerificationResult
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Android [MediaMetadataRetriever]-backed [SyncMarkerAlignmentVerifier] that decodes only the
 * sparse probe frames requested by [SyncMarkerAlignmentAlgorithm], crops the top-right `32x32`
 * corner patch, and immediately recycles each decoded [android.graphics.Bitmap].
 */
@Singleton
class AndroidSyncMarkerAlignmentVerifier @Inject constructor() : SyncMarkerAlignmentVerifier {

    override fun verifyOffsetMs(mp4File: File, track: Mp4TrackExtraction): Long? {
        val result = verifyAlignment(
            mp4File = mp4File,
            track = track,
            context = SyncMarkerVerificationContext(activatedRelativeMs = 0L),
        )
        return (result as? SyncMarkerVerificationResult.Verified)?.signedOffsetMs
    }

    override fun verifyAlignment(
        mp4File: File,
        track: Mp4TrackExtraction,
        context: SyncMarkerVerificationContext,
    ): SyncMarkerVerificationResult {
        if (!mp4File.isFile) {
            return SyncMarkerVerificationResult.Failed(SyncMarkerAlignmentAlgorithm.REASON_DECODE_FAILED)
        }
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(mp4File.absolutePath)
            SyncMarkerAlignmentAlgorithm.align(track, context) { rawPtsUs ->
                extractTopRightPatch(retriever, rawPtsUs)
            }
        } catch (_: RuntimeException) {
            SyncMarkerVerificationResult.Failed(SyncMarkerAlignmentAlgorithm.REASON_DECODE_FAILED)
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun extractTopRightPatch(
        retriever: MediaMetadataRetriever,
        rawPtsUs: Long,
    ): RgbCornerPatch? {
        val bitmap = try {
            retriever.getFrameAtTime(rawPtsUs.coerceAtLeast(0L), MediaMetadataRetriever.OPTION_CLOSEST)
        } catch (_: RuntimeException) {
            null
        } ?: return null

        return try {
            val width = bitmap.width
            val height = bitmap.height
            if (width <= 0 || height <= 0) return null
            val roiW = minOf(width, SyncMarkerAlignmentAlgorithm.ROI_SIZE_PX)
            val roiH = minOf(height, SyncMarkerAlignmentAlgorithm.ROI_SIZE_PX)
            val startX = (width - roiW).coerceAtLeast(0)
            val pixels = IntArray(roiW * roiH)
            bitmap.getPixels(pixels, 0, roiW, startX, 0, roiW, roiH)
            RgbCornerPatch(width = roiW, height = roiH, pixels = pixels)
        } catch (_: RuntimeException) {
            null
        } finally {
            bitmap.recycle()
        }
    }
}
