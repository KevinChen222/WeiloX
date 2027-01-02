package com.amplayer.navidrome.ui.artist

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.DrawScope
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.ui.navigation.AlbumZoomController
import com.amplayer.navidrome.ui.navigation.AlbumZoomTopChromeKey

/**
 * Pure gate deciding whether `ArtistDetailScreen`'s local top-chrome `LiquidBackdrop` recording
 * should be suppressed while an `AlbumZoom` transition completely occludes the artist screen.
 *
 * Strictly returns `true` only during `SETTLED` (full occlusion). Both `OPENING` and `CLOSING`
 * return `false` so `topBarBackdropEnabled` and glass sampling stay active; performance and zero
 * Layer 0 re-recording are handled by [shouldFreezeArtistTopChromeBackdrop] (`freezeRecording = true`),
 * which reuses the frozen cached blur across the closing flight without dropping top-bar glass or
 * popping back in at `IDLE`.
 */
internal fun shouldSuppressArtistTopChromeBackdropForAlbumZoom(
    isActive: Boolean,
    phase: JellyZoomPhase,
): Boolean = isActive && phase == JellyZoomPhase.SETTLED

internal fun shouldSuppressArtistTopChromeBackdropForAlbumZoom(
    controller: AlbumZoomController?,
): Boolean = controller != null && shouldSuppressArtistTopChromeBackdropForAlbumZoom(
    isActive = controller.isActive,
    phase = controller.phase,
)

internal fun shouldEnableArtistTopChromeBackdrop(
    isOccludedByAlbumZoom: Boolean,
    browseBackdropAllowed: Boolean,
): Boolean = !isOccludedByAlbumZoom && browseBackdropAllowed

/**
 * Pure draw-phase gate deciding whether `ArtistDetailScreen`'s local top-chrome `LiquidBackdrop`
 * should freeze its recorded `GraphicsLayer` rather than re-recording the full artist hierarchy
 * during outer navigation slides, inner SectionAll slides, or un-scrolled `AlbumZoom` flights
 * launched from this screen.
 */
internal fun shouldFreezeArtistTopChromeBackdrop(
    isNavTransitioning: Boolean,
    isSectionTransitioning: Boolean,
    shouldFreezeSourceTopChrome: Boolean,
): Boolean = isNavTransitioning || isSectionTransitioning || shouldFreezeSourceTopChrome

/**
 * Pure draw-phase sampling gate for `AmTopProgressiveScrim` and top-corner `HalfResLiquidBackdropNode`
 * controls on `ArtistDetailScreen`:
 * - Disables sampling whenever [topBarBackdropEnabled] is `false` (occluded by `AlbumZoom` or
 *   `LocalAmBrowseBackdropAllowed` is `false`) or a blocking overlay (biography dialog) is visible.
 * - Pauses sampling when [isTransitionPaused] is `true` (e.g., `AmTopProgressiveScrim` during
 *   horizontal nav/section slides).
 * - While `activeGlassBackdrop` is frozen during `OPENING` or un-scrolled `CLOSING`
 *   (`isRecordingFrozen == true`), keeping sampling enabled lets `HalfResLiquidBackdropNode` and
 *   `LiquidProgressiveBlur` blit their already-baked `Offscreen` layers at zero re-bake / 140ms
 *   churn cost without dropping glass.
 */
internal fun shouldSampleArtistTopChromeGlass(
    topBarBackdropEnabled: Boolean,
    hasBlockingOverlay: Boolean,
    isTransitionPaused: Boolean = false,
): Boolean = topBarBackdropEnabled && !hasBlockingOverlay && !isTransitionPaused

/**
 * Builds a stable draw-phase `onDrawOverlay` callback for `ArtistDetailScreen`'s top-bar
 * `liquidGlassSource` so Open Frame 0 / Close Settle never trigger composition recomposition
 * while still patching flying cover art into the offscreen backdrop whenever proxied & unfrozen.
 */
internal fun createArtistTopChromeOverlayPatch(
    albumZoomController: AlbumZoomController?,
    topChromeKey: AlbumZoomTopChromeKey,
): (DrawScope.(Offset) -> Unit)? = albumZoomController?.let { controller ->
    { origin ->
        if (controller.shouldPatchSourceTopChromeBackdrop(topChromeKey)) {
            controller.drawPatchedSourceArtworkInBackdrop(topChromeKey, origin, this)
        }
    }
}
