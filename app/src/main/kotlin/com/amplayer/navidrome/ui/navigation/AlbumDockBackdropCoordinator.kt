package com.amplayer.navidrome.ui.navigation

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import com.amplayer.navidrome.core.designsystem.components.AmTabDestination
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.core.model.ServerId

/**
 * Command sink bridging [AlbumDockBackdropCoordinator] to `AmDockBackdropScrollSignal` in
 * production and to deterministic recorders in JVM unit tests.
 */
internal interface DockBackdropTransitionSink {
    fun snapshotParentBackdrop()
    fun previewSolidBackdropColor(color: Color)
    fun restoreParentBackdropPreview()
    fun clearParentBackdropSnapshot()
    fun requestSettledSample()
}

/**
 * Low-frequency route, zoom-phase, and extracted-backdrop state observed by
 * [AlbumDockBackdropCoordinator] to drive synchronized zero-GPU-readback dock transitions across
 * AlbumDetail enter, exit, reversal, handoff, and non-zoom navigation.
 */
@Immutable
internal data class AlbumDockBackdropSnapshot(
    val isSignedIn: Boolean,
    val isModalOpen: Boolean,
    val selectedTab: AmTabDestination,
    val currentEntryId: Long,
    val isNavAlbumRoute: Boolean,
    val isForwardNav: Boolean,
    val isZoomActive: Boolean,
    val zoomSessionId: Long,
    val zoomPhase: JellyZoomPhase,
    val isZoomHandingOffToNavPush: Boolean,
    val extractedAlbumColor: Color?,
    val isNavArtistRoute: Boolean = false,
    val activeServerId: ServerId? = null,
    val isSearchActive: Boolean = false,
)

/**
 * Pure-Kotlin state machine coordinating parent backdrop snapshots, immediate solid-color enter
 * previews, committed exit restores, and confirming settled samples for the floating bottom dock.
 */
internal class AlbumDockBackdropCoordinator {
    private var initialized: Boolean = false
    private var prevSnapshot: AlbumDockBackdropSnapshot? = null
    private var hasActiveParentSnapshot: Boolean = false
    private var lastPreviewedColor: Color? = null
    private var restoredForCurrentClose: Boolean = false

    fun onStateChanged(
        current: AlbumDockBackdropSnapshot,
        sink: DockBackdropTransitionSink,
    ) {
        if (!initialized) {
            initialized = true
            prevSnapshot = current
            return
        }
        val prev = prevSnapshot ?: run {
            prevSnapshot = current
            return
        }
        if (current == prev) return

        if (!current.isSignedIn) {
            if (hasActiveParentSnapshot) {
                sink.clearParentBackdropSnapshot()
                hasActiveParentSnapshot = false
            }
            lastPreviewedColor = null
            restoredForCurrentClose = false
            prevSnapshot = current
            return
        }

        if (current.activeServerId != prev.activeServerId && hasActiveParentSnapshot) {
            sink.clearParentBackdropSnapshot()
            hasActiveParentSnapshot = false
            lastPreviewedColor = null
            restoredForCurrentClose = false
        }

        val prevWasZoomAlbum = prev.isSignedIn && prev.isZoomActive && !prev.isZoomHandingOffToNavPush
        val prevWasNavAlbum = prev.isSignedIn && !prev.isZoomActive && prev.isNavAlbumRoute
        val prevWasNavArtist = prev.isSignedIn && (
            (!prev.isZoomActive && prev.isNavArtistRoute) ||
                (prev.isZoomActive && prev.isZoomHandingOffToNavPush && prev.isNavArtistRoute)
            )
        val prevWasImmersiveNav = prevWasNavAlbum || prevWasNavArtist
        val wasInAlbumSession = prevWasZoomAlbum || prevWasImmersiveNav

        val isZoomAlbumActive = current.isZoomActive && !current.isZoomHandingOffToNavPush
        val isNavAlbumActive = !current.isZoomActive && current.isNavAlbumRoute
        val isNavArtistActive = (!current.isZoomActive && current.isNavArtistRoute) ||
            (current.isZoomActive && current.isZoomHandingOffToNavPush && current.isNavArtistRoute)
        val isImmersiveNavActive = isNavAlbumActive || isNavArtistActive
        val isInAlbumSession = isZoomAlbumActive || isImmersiveNavActive

        // Zoomed Album -> Artist parallax push handoff: drop Home snapshot so we never flash back.
        if (!prev.isZoomHandingOffToNavPush && current.isZoomHandingOffToNavPush) {
            if (hasActiveParentSnapshot) {
                sink.clearParentBackdropSnapshot()
                hasActiveParentSnapshot = false
            }
            lastPreviewedColor = null
            restoredForCurrentClose = false
        }

        when {
            // Entering AlbumDetail / ArtistDetail from a non-immersive screen
            !wasInAlbumSession && isInAlbumSession -> {
                if (isZoomAlbumActive || current.isForwardNav) {
                    if (!hasActiveParentSnapshot) {
                        sink.snapshotParentBackdrop()
                        hasActiveParentSnapshot = true
                    }
                } else if (hasActiveParentSnapshot) {
                    // Popping back into a promoted detail route from a child route:
                    // previous screen was the child being popped, not the parent beneath it.
                    sink.clearParentBackdropSnapshot()
                    hasActiveParentSnapshot = false
                }
                restoredForCurrentClose = false
                lastPreviewedColor = null
            }

            // Switching directly between immersive detail sessions while keeping the parent snapshot
            wasInAlbumSession && isInAlbumSession -> {
                val settlingZoomBackToUnderlyingImmersive =
                    prevWasZoomAlbum &&
                        prev.zoomPhase == JellyZoomPhase.CLOSING &&
                        isImmersiveNavActive &&
                        restoredForCurrentClose
                val switchedAlbumSession =
                    (isZoomAlbumActive && prevWasZoomAlbum && current.zoomSessionId != prev.zoomSessionId) ||
                        (isImmersiveNavActive && prevWasImmersiveNav && current.currentEntryId != prev.currentEntryId) ||
                        (prevWasZoomAlbum != isZoomAlbumActive)
                if (switchedAlbumSession) {
                    if (!settlingZoomBackToUnderlyingImmersive) {
                        lastPreviewedColor = null
                    }
                    if (!isZoomAlbumActive || current.zoomPhase != JellyZoomPhase.CLOSING) {
                        restoredForCurrentClose = false
                    }
                }
            }

            // Exiting AlbumDetail / ArtistDetail back to a non-immersive route
            wasInAlbumSession && !isInAlbumSession -> {
                val zoomDismissedToSameParent = prevWasZoomAlbum &&
                    !current.isZoomActive &&
                    !current.isZoomHandingOffToNavPush &&
                    !restoredForCurrentClose &&
                    !current.isModalOpen &&
                    current.selectedTab == prev.selectedTab &&
                    current.currentEntryId == prev.currentEntryId
                val navPoppedToParent = prevWasImmersiveNav &&
                    !isImmersiveNavActive &&
                    !current.isForwardNav &&
                    !current.isModalOpen &&
                    current.selectedTab == prev.selectedTab

                if ((zoomDismissedToSameParent || navPoppedToParent) && hasActiveParentSnapshot) {
                    sink.restoreParentBackdropPreview()
                }
                if (hasActiveParentSnapshot) {
                    sink.clearParentBackdropSnapshot()
                    hasActiveParentSnapshot = false
                }
                restoredForCurrentClose = false
                lastPreviewedColor = null
            }
        }

        // Active Zoom Album: restore immediately on committed CLOSING; preview on OPENING/SETTLED.
        if (isZoomAlbumActive) {
            if (current.zoomPhase == JellyZoomPhase.CLOSING) {
                if (!restoredForCurrentClose && !current.isModalOpen) {
                    if (current.isNavArtistRoute || current.isNavAlbumRoute) {
                        val underlyingColor = current.extractedAlbumColor
                        if (underlyingColor != null) {
                            sink.previewSolidBackdropColor(underlyingColor)
                            lastPreviewedColor = underlyingColor
                        } else {
                            lastPreviewedColor = null
                        }
                    } else if (hasActiveParentSnapshot) {
                        sink.restoreParentBackdropPreview()
                        lastPreviewedColor = null
                    } else {
                        lastPreviewedColor = null
                    }
                    restoredForCurrentClose = true
                }
            } else {
                if (restoredForCurrentClose) {
                    restoredForCurrentClose = false
                }
                val canPreviewEnter =
                    (current.zoomPhase == JellyZoomPhase.OPENING || current.zoomPhase == JellyZoomPhase.SETTLED) &&
                        !current.isModalOpen
                if (canPreviewEnter) {
                    val color = current.extractedAlbumColor
                    if (color != null && color != lastPreviewedColor) {
                        sink.previewSolidBackdropColor(color)
                        lastPreviewedColor = color
                    }
                }
            }
        } else if (isImmersiveNavActive && !current.isModalOpen) {
            val color = current.extractedAlbumColor
            if (color != null && color != lastPreviewedColor) {
                sink.previewSolidBackdropColor(color)
                lastPreviewedColor = color
            }
        }

        // Schedule one confirming settled hardware readback after route/tab/modal/zoom changes.
        val reversedMidClose =
            prevWasZoomAlbum &&
                isZoomAlbumActive &&
                prev.zoomPhase == JellyZoomPhase.CLOSING &&
                current.zoomPhase == JellyZoomPhase.OPENING
        val discreteRouteChanged =
            current.selectedTab != prev.selectedTab ||
                current.currentEntryId != prev.currentEntryId ||
                current.isModalOpen != prev.isModalOpen ||
                current.isZoomActive != prev.isZoomActive ||
                (current.isZoomActive && current.zoomSessionId != prev.zoomSessionId) ||
                current.activeServerId != prev.activeServerId ||
                current.isSearchActive != prev.isSearchActive ||
                reversedMidClose

        if (discreteRouteChanged && !current.isModalOpen) {
            sink.requestSettledSample()
        }

        prevSnapshot = current
    }
}

/**
 * Pure gating rule deciding whether `AlbumDetailScreen` should temporarily hold settled dock
 * sampling while waiting for an asynchronous cover palette or its 340ms solid-color crossfade so
 * the sampler never reads the temporary fallback canvas and double-flips.
 */
internal fun shouldHoldColdAlbumBackdropGate(
    isZoomClosing: Boolean,
    hasAlbum: Boolean,
    isLoadingAlbum: Boolean,
    hasCoverArt: Boolean,
    hasExtractedBackdrop: Boolean,
    isBackdropCrossfading: Boolean,
    paletteGateTimedOut: Boolean,
): Boolean {
    if (isZoomClosing) return false
    val awaitingPalette = (!hasAlbum && isLoadingAlbum) || (hasAlbum && hasCoverArt && !hasExtractedBackdrop)
    return (!paletteGateTimedOut && awaitingPalette) || isBackdropCrossfading
}

/**
 * Resolves the bottom system navigation bar (gesture pill) dark-icon polarity independently from
 * the top status bar so the gesture pill stays aligned with the bottom dock's animated darkness
 * midpoint (`>= 0.5f`) instead of snapping at `t = 0ms` on AlbumDetail enter/exit.
 */
internal fun resolveEffectiveDarkNavigationBar(
    isDarkTheme: Boolean,
    isSignedIn: Boolean,
    isModalOpen: Boolean,
    isPlayerExpanded: Boolean,
    isDockBackdropDark: Boolean,
): Boolean = when {
    isPlayerExpanded -> true
    !isSignedIn || isModalOpen -> isDarkTheme
    else -> isDockBackdropDark
}

internal const val ALBUM_PALETTE_GATE_TIMEOUT_MS: Long = 600L
internal const val ALBUM_BACKDROP_CROSSFADE_GATE_TIMEOUT_MS: Long = 460L
