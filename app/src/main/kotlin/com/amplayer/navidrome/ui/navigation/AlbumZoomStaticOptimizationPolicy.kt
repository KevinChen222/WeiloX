package com.amplayer.navidrome.ui.navigation

import androidx.compose.ui.graphics.CompositingStrategy as GraphicsCompositingStrategy
import com.amplayer.navidrome.core.jelly.JellyZoomPhase

/**
 * Resolves the hardware compositing strategy for Layer A's clipped album-backing container in
 * [AlbumZoomTransitionHost]:
 * - Static branches (`hasDynamicLayerABacking == false`) render a single solid-color `drawRect`
 *   (`AmImmersiveColorBackdrop {}` or solid `bgCanvas`) with zero overlapping children, so
 *   [GraphicsCompositingStrategy.ModulateAlpha] produces bit-identical RGBA pixels across Light,
 *   Dark, and OLED themes while eliminating full-screen Offscreen FBO allocations and 2x memory
 *   bandwidth on every opening/closing frame.
 * - Dynamic branches (`hasDynamicLayerABacking == true`) composite overlapping backing + morph
 *   cover children and therefore keep [GraphicsCompositingStrategy.Auto] for group alpha.
 */
internal fun resolveAlbumZoomLayerABackingCompositingStrategy(
    hasDynamicLayerABacking: Boolean,
): GraphicsCompositingStrategy =
    if (hasDynamicLayerABacking) {
        GraphicsCompositingStrategy.Auto
    } else {
        GraphicsCompositingStrategy.ModulateAlpha
    }

/**
 * Pure gate deciding whether a static album/podcast detail screen can hand off its settled hero
 * cover + shadow to Layer C during predictive-back lead-in so `closingDetailLayer` (`0.5x`) is
 * pre-recorded with a blanked hero cover slot (zero double-cover ghosting on Commit Frame 0).
 */
internal fun shouldPreWarmStaticClosingDetailHeroHandoff(
    isStaticPredictiveBackPreWarm: Boolean,
    wouldUseScrolledHeroClose: Boolean,
    hasMeasuredHeroBounds: Boolean,
    hasReadySharedCoverPainter: Boolean,
): Boolean = isStaticPredictiveBackPreWarm &&
    !wouldUseScrolledHeroClose &&
    hasMeasuredHeroBounds &&
    hasReadySharedCoverPainter

/**
 * Pure gate deciding whether `closingDetailLayer` (`0.5x`) should be pre-recorded & GPU-flushed
 * during predictive-back lead-in for either dynamic or static album/podcast zoom sessions.
 */
internal fun shouldPreWarmClosingDetailLayer(
    isDynamicPredictiveBackPreWarm: Boolean,
    isStaticPredictiveBackPreWarm: Boolean,
    wouldUseScrolledHeroClose: Boolean,
    canHandOffStaticHero: Boolean,
): Boolean = isDynamicPredictiveBackPreWarm ||
    (isStaticPredictiveBackPreWarm && (wouldUseScrolledHeroClose || canHandOffStaticHero))

/**
 * Draw-phase predicate for Layer B's `hideHeroArtworkProvider`: hides `AlbumHeroSection` /
 * `PodcastDetailScreen`'s hero artwork whenever Layer C owns the cover (in-flight zoom or
 * static predictive-back lead-in pre-warm hero handoff).
 */
internal fun shouldHideAlbumDetailHeroArtwork(
    isSessionActive: Boolean,
    isHandingOffToNavPush: Boolean,
    isHeroArtworkVisible: Boolean,
    isStaticPredictiveBackHeroHandoff: Boolean,
): Boolean {
    if (!isSessionActive || isHandingOffToNavPush) return false
    return !isHeroArtworkVisible || isStaticPredictiveBackHeroHandoff
}

/**
 * Draw-phase alpha resolver for Layer C's static shared cover and analytical Gaussian shadow:
 * preserves existing `sharedArtworkAlpha * dissolveAlpha * channelWeight` during flight and
 * illuminates seamlessly at `1.0f * dissolveAlpha * channelWeight` during static predictive-back
 * pre-warm hero handoff (zero shift, zero shadow double-draw).
 */
internal fun resolveLayerCStaticArtworkAlpha(
    isSharedArtworkVisible: Boolean,
    sharedArtworkAlpha: Float,
    isStaticPredictiveBackHeroHandoff: Boolean,
    dissolveAlpha: Float,
    channelWeight: Float = 1f,
): Float {
    val baseAlpha = when {
        isSharedArtworkVisible -> sharedArtworkAlpha
        isStaticPredictiveBackHeroHandoff -> 1f
        else -> return 0f
    }
    if (!baseAlpha.isFinite() || !dissolveAlpha.isFinite() || !channelWeight.isFinite()) return 0f
    return (baseAlpha * dissolveAlpha * channelWeight).coerceIn(0f, 1f)
}

/**
 * Unified occlusion gate matching `LibrarySubPageScaffold` and `ArtistDetailScreen`: suppresses a
 * source browse screen's local top-bar `LiquidBackdrop` recording while an `AlbumZoom` session is
 * fully settled or in an un-scrolled non-dissolving `CLOSING` flight (preventing Commit Frame 0
 * re-enable churn while Layer 0 is blurred underneath).
 */
internal fun shouldSuppressSourceTopChromeBackdropForAlbumZoom(
    isActive: Boolean,
    phase: JellyZoomPhase,
    hasActiveSourceScrolled: Boolean,
    isOffscreenDissolving: Boolean,
): Boolean = isActive && (
    phase == JellyZoomPhase.SETTLED ||
        (phase == JellyZoomPhase.CLOSING && !hasActiveSourceScrolled && !isOffscreenDissolving)
    )

internal fun shouldSuppressSourceTopChromeBackdropForAlbumZoom(
    controller: AlbumZoomController?,
): Boolean = controller != null && shouldSuppressSourceTopChromeBackdropForAlbumZoom(
    isActive = controller.isActive,
    phase = controller.phase,
    hasActiveSourceScrolled = controller.hasActiveSourceScrolled(),
    isOffscreenDissolving = controller.isOffscreenDissolving,
)

/**
 * Unified draw-phase freeze gate aligning `ListenNowScreen`, `LibraryScreen`, and
 * `PlaylistDetailScreen` with `LibrarySubPageScaffold` and `ArtistDetailScreen`: freezes the
 * source top-bar `LiquidBackdrop` whenever an un-scrolled `AlbumZoom` launched from this screen is
 * active, or during outer navigation slides not owned by an active anchor / Mochi card flight.
 */
internal fun shouldFreezeSourceTopChromeBackdropForTransitions(
    isNavTransitioning: Boolean,
    shouldFreezeForAlbumZoom: Boolean,
    isAnchorCardFlightActiveForKey: Boolean = false,
    isAnchorCardFlightClosing: Boolean = false,
    isMochiCardFlightActiveForKey: Boolean = false,
    isMochiCardFlightClosing: Boolean = false,
): Boolean = shouldFreezeForAlbumZoom || (
    isNavTransitioning &&
        !isAnchorCardFlightActiveForKey &&
        !isAnchorCardFlightClosing &&
        !isMochiCardFlightActiveForKey &&
        !isMochiCardFlightClosing
    )
