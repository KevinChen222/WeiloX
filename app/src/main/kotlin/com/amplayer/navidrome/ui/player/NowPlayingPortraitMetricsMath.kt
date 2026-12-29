package com.amplayer.navidrome.ui.player

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp

/**
 * Pure portrait-stage height adaptation math for [NowPlayingConsoleMetrics.forPortraitStageHeight].
 *
 * - `>= 620.dp`: pixel-identical to standard/compact fullscreen behavior (`dockBottomPadding = 44.dp`,
 *   `minArtworkSide = 120.dp`).
 * - `560.dp..620.dp`: holds [NowPlayingConsoleMetrics.Compact] baseline continuously.
 * - `< 560.dp` (split-screen / freeform / small window): smoothly compresses `dockBottomPadding`
 *   (`44.dp -> 10.dp`), inter-row vertical spacings, and `minArtworkSide` (`120.dp -> 64.dp`)
 *   down to `360.dp` without clipping.
 */
internal object NowPlayingPortraitMetricsMath {
    const val SMALL_WINDOW_MIN_HEIGHT_DP: Float = 360f
    const val SMALL_WINDOW_THRESHOLD_DP: Float = 560f
    const val COMPACT_STAGE_HEIGHT_DP: Float = 620f
    const val STANDARD_STAGE_HEIGHT_DP: Float = 760f

    const val SMALL_DOCK_BOTTOM_PADDING_DP: Float = 10f
    const val SMALL_PROGRESS_TO_TRANSPORT_DP: Float = 6f
    const val SMALL_TRANSPORT_TO_VOLUME_DP: Float = 8f
    const val SMALL_VOLUME_TO_DOCK_DP: Float = 2f
    const val SMALL_TRACK_INFO_BOTTOM_DP: Float = 6f
    const val SMALL_MIN_ARTWORK_SIDE_DP: Float = 64f
    const val DEFAULT_MIN_ARTWORK_SIDE_DP: Float = 120f

    fun forPortraitStageHeight(stageHeight: Dp): NowPlayingConsoleMetrics {
        val compact = NowPlayingConsoleMetrics.Compact
        val standard = NowPlayingConsoleMetrics.Standard
        val fixedDockBottom = NowPlayingConsoleMetrics.FIXED_DOCK_BOTTOM_PADDING.value
        val heightDp = if (stageHeight.value.isFinite()) stageHeight.value else STANDARD_STAGE_HEIGHT_DP

        val progressToTransport: Float
        val transportToVolume: Float
        val volumeToDock: Float
        val dockBottom: Float
        val trackInfoBottom: Float
        val minArtworkSide: Float

        if (heightDp < SMALL_WINDOW_THRESHOLD_DP) {
            val smallT = ((heightDp - SMALL_WINDOW_MIN_HEIGHT_DP) /
                (SMALL_WINDOW_THRESHOLD_DP - SMALL_WINDOW_MIN_HEIGHT_DP)).coerceIn(0f, 1f)
            progressToTransport = lerp(SMALL_PROGRESS_TO_TRANSPORT_DP, compact.progressToTransportGap.value, smallT)
            transportToVolume = lerp(SMALL_TRANSPORT_TO_VOLUME_DP, compact.transportToVolumeGap.value, smallT)
            volumeToDock = lerp(SMALL_VOLUME_TO_DOCK_DP, compact.volumeToDockGap.value, smallT)
            dockBottom = lerp(SMALL_DOCK_BOTTOM_PADDING_DP, fixedDockBottom, smallT)
            trackInfoBottom = lerp(SMALL_TRACK_INFO_BOTTOM_DP, compact.trackInfoBottomGap.value, smallT)
            minArtworkSide = lerp(SMALL_MIN_ARTWORK_SIDE_DP, DEFAULT_MIN_ARTWORK_SIDE_DP, smallT)
        } else {
            val t = ((heightDp - COMPACT_STAGE_HEIGHT_DP) /
                (STANDARD_STAGE_HEIGHT_DP - COMPACT_STAGE_HEIGHT_DP)).coerceIn(0f, 1f)
            progressToTransport = lerp(compact.progressToTransportGap.value, standard.progressToTransportGap.value, t)
            transportToVolume = lerp(compact.transportToVolumeGap.value, standard.transportToVolumeGap.value, t)
            volumeToDock = lerp(compact.volumeToDockGap.value, standard.volumeToDockGap.value, t)
            dockBottom = fixedDockBottom
            trackInfoBottom = lerp(compact.trackInfoBottomGap.value, standard.trackInfoBottomGap.value, t)
            minArtworkSide = DEFAULT_MIN_ARTWORK_SIDE_DP
        }

        // Exact sum of mounted console heights:
        // Progress (26 + 20 = 46) + gap + Transport (68) + gap + Volume (28) + gap + Dock (44 + dockBottom)
        val totalHeight = 46f + progressToTransport + 68f + transportToVolume + 28f + volumeToDock + 44f + dockBottom
        return NowPlayingConsoleMetrics(
            progressToTransportGap = progressToTransport.dp,
            transportToVolumeGap = transportToVolume.dp,
            volumeToDockGap = volumeToDock.dp,
            dockBottomPadding = dockBottom.dp,
            reservedHeight = totalHeight.dp,
            trackInfoBottomGap = trackInfoBottom.dp,
            minArtworkSide = minArtworkSide.dp,
        )
    }
}
