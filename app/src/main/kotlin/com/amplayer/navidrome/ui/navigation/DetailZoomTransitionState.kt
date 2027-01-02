package com.amplayer.navidrome.ui.navigation

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Rect

/**
 * Zoom-transition coordination hooks for detail screens hosted inside [AlbumZoomTransitionHost].
 *
 * All dynamic per-frame values remain deferred lambdas so 120Hz zoom transitions read progress
 * in draw/graphicsLayer phases without triggering detail screen recompositions.
 */
@Immutable
data class DetailZoomTransitionState(
    val isZoomTransitioning: Boolean = false,
    val hideHeroArtworkProvider: (() -> Boolean)? = null,
    val hideHeroShadowProvider: (() -> Boolean)? = null,
    val topChromeAlphaProvider: (() -> Float)? = null,
    val onHeroArtworkLocalBoundsChanged: ((Rect) -> Unit)? = null,
    val zoomController: AlbumZoomController? = null,
    val heroShadowStrengthProvider: (() -> Float)? = null,
)
