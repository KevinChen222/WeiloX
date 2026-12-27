package com.amplayer.navidrome.ui.common

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import com.amplayer.navidrome.core.contextmenu.AmContextMenuAlbumPreview
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.liquidmenu.LiquidMenuPressAnticipationState
import com.amplayer.navidrome.core.liquidmenu.computeAnticipationLiftedBounds
import com.amplayer.navidrome.ui.navigation.AlbumTileBoundsRef
import com.amplayer.navidrome.ui.navigation.unclippedBoundsInRoot

/**
 * Shared long-press preview trigger payload matching the Home square-card pipeline:
 * captures live anticipation-lifted bounds and scale for Frame-0 launch handoff while preserving
 * resting artwork bounds for clean close-return landing.
 */
@Immutable
internal data class EntityPreviewTriggerBounds(
    val anchorY: Float,
    val restingAnchorBounds: Rect,
    val restingArtworkBounds: Rect,
    val liftedArtworkBounds: Rect,
    val liftedScale: Float,
)

/**
 * Captures [EntityPreviewTriggerBounds] from an [AlbumTileBoundsRef] and live
 * [LiquidMenuPressAnticipationState] when long-press fires.
 */
internal fun captureEntityPreviewTriggerBounds(
    anchorY: Float,
    anchorBounds: Rect,
    boundsRef: AlbumTileBoundsRef,
    anticipationState: LiquidMenuPressAnticipationState,
    squareFallbackFromTop: Boolean = true,
): EntityPreviewTriggerBounds {
    val restingArtwork = boundsRef.currentUnclippedBoundsInRoot()
        ?.takeIf { !it.isEmpty }
        ?: fallbackArtworkBounds(anchorBounds, squareFallbackFromTop)
    val liftedScale = anticipationState.currentScale
    return EntityPreviewTriggerBounds(
        anchorY = anchorY,
        restingAnchorBounds = anchorBounds,
        restingArtworkBounds = restingArtwork,
        liftedArtworkBounds = computeAnticipationLiftedBounds(restingArtwork, liftedScale),
        liftedScale = liftedScale,
    )
}

/**
 * Captures [EntityPreviewTriggerBounds] from a raw [LayoutCoordinates] reference (used by rows
 * and grid cards tracking artwork placement via `onPlaced`).
 */
internal fun captureEntityPreviewTriggerBounds(
    anchorY: Float,
    anchorBounds: Rect,
    artworkCoordinates: LayoutCoordinates?,
    anticipationState: LiquidMenuPressAnticipationState,
    squareFallbackFromTop: Boolean = false,
): EntityPreviewTriggerBounds {
    val restingArtwork = artworkCoordinates
        ?.takeIf { it.isAttached }
        ?.unclippedBoundsInRoot()
        ?.takeIf { !it.isEmpty }
        ?: fallbackArtworkBounds(anchorBounds, squareFallbackFromTop)
    val liftedScale = anticipationState.currentScale
    return EntityPreviewTriggerBounds(
        anchorY = anchorY,
        restingAnchorBounds = anchorBounds,
        restingArtworkBounds = restingArtwork,
        liftedArtworkBounds = computeAnticipationLiftedBounds(restingArtwork, liftedScale),
        liftedScale = liftedScale,
    )
}

/**
 * Builds an [AmContextMenuAlbumPreview] wired with resting artwork bounds, live anticipation-lifted
 * bounds, and `openStartPressScale` for Frame-0 lifted launch and resting-slot dismiss return.
 */
internal fun EntityPreviewTriggerBounds.toPreviewCard(
    title: String,
    subtitle: String,
    coverRequest: SubsonicCoverRequest?,
    sourceCornerRadiusDp: Float,
    customCoverFilePath: String? = null,
    onPreviewClick: ((Rect) -> Boolean)? = null,
): AmContextMenuAlbumPreview = AmContextMenuAlbumPreview(
    title = title,
    subtitle = subtitle,
    coverRequest = coverRequest,
    sourceArtworkBoundsInRoot = restingArtworkBounds,
    liftedSourceBoundsInRoot = liftedArtworkBounds,
    sourceCornerRadiusDp = sourceCornerRadiusDp,
    openStartPressScale = liftedScale,
    customCoverFilePath = customCoverFilePath,
    onPreviewClick = onPreviewClick,
)

private fun fallbackArtworkBounds(
    anchorBounds: Rect,
    squareFallbackFromTop: Boolean,
): Rect = if (squareFallbackFromTop && !anchorBounds.isEmpty && anchorBounds.width > 0f) {
    Rect(
        left = anchorBounds.left,
        top = anchorBounds.top,
        right = anchorBounds.right,
        bottom = anchorBounds.top + anchorBounds.width,
    )
} else {
    anchorBounds
}
