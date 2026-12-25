package com.amplayer.navidrome.ui.navigation

/**
 * Pure gating policy for Android 14+ predictive back behavior across the Activity root,
 * anchor-card navigation transitions, and the expandable mini-player host.
 */
internal object PredictiveBackPolicy {

    /**
     * When predictive back is OFF, `MainActivity` enables a lowest-priority root
     * `OnBackPressedCallback` so Android WindowManager suppresses the predictive back-to-home
     * peek animation at the root destination while still moving the task to back on commit.
     * When predictive back is ON, the root interceptor is disabled so Android restores native
     * predictive back-to-home transitions.
     */
    fun shouldEnableRootBackInterceptor(predictiveBackEnabled: Boolean): Boolean =
        !predictiveBackEnabled

    /**
     * Enables Compose `PredictiveBackHandler` for anchor-card detail routes only when the user
     * opted into predictive back and no higher-priority overlay or reduced-motion policy blocks it.
     */
    fun shouldEnableAnchorPredictiveBack(
        predictiveBackEnabled: Boolean,
        reduceMotion: Boolean,
        hasAnchorKey: Boolean,
        isInLocalSubfolder: Boolean,
        backStackSize: Int,
        hasUnderlayEntry: Boolean,
        hasRegisteredAnchor: Boolean,
        isModalOpen: Boolean,
        isContextMenuVisible: Boolean,
        isPlayerExpanded: Boolean,
        isAlbumZoomBlockingBack: Boolean,
    ): Boolean = predictiveBackEnabled &&
        !reduceMotion &&
        hasAnchorKey &&
        !isInLocalSubfolder &&
        backStackSize >= 2 &&
        hasUnderlayEntry &&
        hasRegisteredAnchor &&
        !isModalOpen &&
        !isContextMenuVisible &&
        !isPlayerExpanded &&
        !isAlbumZoomBlockingBack

    /**
     * Enables Compose `PredictiveBackHandler` for Mochi vertical-list card-expand destinations
     * (Library sub-lists, nested genres/local folders, playlist rows, artist rows).
     */
    fun shouldEnableMochiCardPredictiveBack(
        predictiveBackEnabled: Boolean,
        reduceMotion: Boolean,
        hasCardKey: Boolean,
        backStackSize: Int,
        hasUnderlayEntry: Boolean,
        hasRegisteredSource: Boolean,
        isModalOpen: Boolean,
        isContextMenuVisible: Boolean,
        isPlayerExpanded: Boolean,
        isAlbumZoomBlockingBack: Boolean,
    ): Boolean = predictiveBackEnabled &&
        !reduceMotion &&
        hasCardKey &&
        backStackSize >= 2 &&
        hasUnderlayEntry &&
        hasRegisteredSource &&
        !isModalOpen &&
        !isContextMenuVisible &&
        !isPlayerExpanded &&
        !isAlbumZoomBlockingBack

    /**
     * Enables interactive predictive-back progress tracking on the expanded Now Playing sheet.
     */
    fun shouldEnablePlayerPredictiveBack(
        predictiveBackEnabled: Boolean,
        hostEnabled: Boolean,
        isExpanded: Boolean,
        interceptBackForSubView: Boolean,
    ): Boolean = predictiveBackEnabled && hostEnabled && isExpanded && !interceptBackForSubView

    /**
     * Enables the plain synchronous `BackHandler` fallback on the expanded Now Playing sheet when
     * predictive back is disabled so edge-swipe back collapses the player normally without peek animation.
     */
    fun shouldEnablePlayerFallbackBack(
        predictiveBackEnabled: Boolean,
        hostEnabled: Boolean,
        isExpanded: Boolean,
        interceptBackForSubView: Boolean,
    ): Boolean = !predictiveBackEnabled && hostEnabled && isExpanded && !interceptBackForSubView
}
