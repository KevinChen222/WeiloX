package com.amplayer.navidrome.ui.player

import android.graphics.Bitmap
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.fluid.AmStableBitmap
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPalette
import com.amplayer.navidrome.core.lyrics.ui.LyricsUiState
import com.amplayer.navidrome.core.model.LyricsTrack
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.dsp.EqualizerState
import com.amplayer.navidrome.core.playback.timer.SleepTimerState
import com.amplayer.navidrome.data.NowPlayingBadgeMode
import com.amplayer.navidrome.ui.AmbientArtworkState
import com.amplayer.navidrome.ui.common.NativeArtworkViewerTarget
import kotlinx.collections.immutable.ImmutableSet

/**
 * Fallback Go-To sheet visibility and anchor state shared between
 * [rememberNowPlayingMenuHandlers] and [NowPlayingModalOverlays].
 */
@Immutable
internal data class NowPlayingGoToOverlayState(
    val showGoToSheet: Boolean,
    val openedFromCompactHeader: Boolean,
    val controlsAnchorRect: Rect?,
    val compactAnchorRect: Rect?,
)

/**
 * Stable navigation-collapse and dismissal callbacks for the Go-To overlay group.
 */
@Stable
internal data class NowPlayingGoToOverlayActions(
    val navigateAndCollapseGracefully: (ServerId, () -> Unit, () -> Unit) -> Unit,
    val onDismissGoToSheet: () -> Unit,
)

/**
 * Low-to-medium-frequency song, lyrics, ambient, and mode context snapshot consumed by
 * [rememberNowPlayingMenuHandlers]. Deferred motion providers remain explicit top-level
 * parameters so per-frame animations never rebuild this holder.
 */
@Immutable
internal data class NowPlayingMenuContextState(
    val currentSong: Song?,
    val lyricsState: LyricsUiState,
    val ambient: AmbientArtworkState,
    val downloadedSongIds: ImmutableSet<String>,
    val isLyricsMode: Boolean,
    val activeLyricsLineIndex: Int,
)

/**
 * Stable sheet, collapse, and interaction callbacks consumed by [rememberNowPlayingMenuHandlers].
 */
@Stable
internal data class NowPlayingMenuCallbacks(
    val onCollapse: () -> Unit,
    val onNavigatingGoToCollapseChanged: (Boolean) -> Unit,
    val onLyricsControlsInteraction: () -> Unit,
    val onOpenLyricsControlsSheet: () -> Unit,
    val onOpenShareSheet: (Int?) -> Unit,
    val onDismissGoToSheet: () -> Unit,
    val onShowGoToSheetFallback: (Rect?, Boolean) -> Unit,
    val canRateSong: (Song) -> Boolean = { false },
    val onOpenRatingPopover: ((Song) -> Unit)? = null,
)

/**
 * Resolves the active root-space anchor rectangle for the Now Playing Go-To menu or fallback sheet.
 *
 * Non-empty [explicitBounds] from the trigger gesture always win; otherwise compact-header triggers
 * prefer [NowPlayingGoToOverlayState.compactAnchorRect] with fallback to
 * [NowPlayingGoToOverlayState.controlsAnchorRect].
 */
internal fun resolveNowPlayingGoToAnchorRect(
    state: NowPlayingGoToOverlayState,
    explicitBounds: Rect? = null,
): Rect? = explicitBounds?.takeIf { !it.isEmpty }
    ?: if (state.openedFromCompactHeader) {
        state.compactAnchorRect ?: state.controlsAnchorRect
    } else {
        state.controlsAnchorRect
    }

/**
 * Resolves the canonical Liquid Menu anchor identifier for the Go-To trigger source.
 */
internal fun resolveNowPlayingGoToAnchorId(openedFromCompactHeader: Boolean): String =
    if (openedFromCompactHeader) {
        NOW_PLAYING_COMPACT_GOTO_ANCHOR_ID
    } else {
        NOW_PLAYING_CONTROLS_GOTO_ANCHOR_ID
    }

/**
 * Visibility, badge mode, and trigger anchor state for the Quality / Signal Path dialog overlay.
 */
@Immutable
internal data class NowPlayingQualityOverlayState(
    val showDialog: Boolean,
    val anchorRect: Rect?,
    val badgeMode: NowPlayingBadgeMode,
)

/**
 * Stable dismissal and mount-lifecycle callbacks for the Quality / Signal Path dialog overlay.
 */
@Stable
internal data class NowPlayingQualityOverlayActions(
    val onDismiss: () -> Unit,
    val onMountedChanged: (Boolean) -> Unit,
)

/**
 * Resolves whether the Quality / Signal Path dialog should be requested visible.
 * Exit-animation unmounting remains governed by [NowPlayingGlassOverlayMath.shouldStayMounted]
 * so closing springs finish before the backdrop capture is released.
 */
internal fun resolveNowPlayingQualityDialogVisible(
    isExpanded: Boolean,
    showDialog: Boolean,
    hasCurrentSong: Boolean,
): Boolean = isExpanded && showDialog && hasCurrentSong

/**
 * Independent, non-exclusive visibility, anchor, sleep-timer, and equalizer state for the
 * Extras and HiFi DSP overlay sheets.
 *
 * [showExtrasSheet] and [showHifiDspSheet] remain separate booleans so HiFi DSP can stack
 * on top of Extras without tearing down or mutating Extras underneath.
 */
@Immutable
internal data class NowPlayingExtrasOverlayState(
    val showExtrasSheet: Boolean,
    val showHifiDspSheet: Boolean,
    val anchorRect: Rect?,
    val sleepTimerState: SleepTimerState,
    val eqState: EqualizerState,
)

/**
 * Stable sheet navigation, dismissal, and mount-lifecycle callbacks for the Extras and HiFi DSP
 * overlay sheets.
 */
@Stable
internal data class NowPlayingExtrasOverlayActions(
    val onOpenHifiDsp: () -> Unit,
    val onDismissExtrasSheet: () -> Unit,
    val onExtrasOverlayMountedChanged: (Boolean) -> Unit,
    val onDismissHifiDspSheet: () -> Unit,
    val onHifiDspOverlayMountedChanged: (Boolean) -> Unit,
)

/**
 * Resolves whether an expanded-stage overlay sheet should be requested visible.
 */
internal fun resolveNowPlayingSheetVisible(
    isExpanded: Boolean,
    showSheet: Boolean,
): Boolean = isExpanded && showSheet

/**
 * Frozen song-owned payload rendered inside [LyricsShareCardSheet] across its open session and
 * closing spring animation.
 */
@Immutable
internal data class ShareSheetOverlayPayload(
    val songServerId: ServerId,
    val songId: String,
    val track: LyricsTrack,
    val songTitle: String,
    val artistName: String,
    val albumTitle: String?,
    val palette: ArtworkPalette,
    val coverRequest: SubsonicCoverRequest?,
    val coverBitmap: AmStableBitmap? = null,
    val initialLineIndex: Int?,
)

internal fun resolveOwnedShareCoverBitmap(
    coverRequest: SubsonicCoverRequest?,
    ambient: AmbientArtworkState,
    isRecycled: (Bitmap) -> Boolean = { it.isRecycled },
): AmStableBitmap? {
    val expectedCacheId = coverRequest?.coverArtId?.takeIf { it.isNotBlank() }?.let { "${coverRequest.serverId.value}:$it" }
        ?: return null
    if (ambient.palette.coverArtId != expectedCacheId) return null
    return ambient.bitmap?.takeIf { !isRecycled(it.bitmap) }
}

internal fun buildShareSheetOverlayPayload(
    song: Song,
    track: LyricsTrack,
    ambient: AmbientArtworkState,
    initialLineIndex: Int?,
    isRecycled: (Bitmap) -> Boolean = { it.isRecycled },
): ShareSheetOverlayPayload {
    val coverRequest = SubsonicCoverRequest.from(song, CoverArtTier.THUMBNAIL_240)
    return ShareSheetOverlayPayload(
        songServerId = song.serverId, songId = song.id, track = track,
        songTitle = song.title, artistName = song.displayArtist, albumTitle = song.albumTitle,
        palette = ambient.palette, coverRequest = coverRequest,
        coverBitmap = resolveOwnedShareCoverBitmap(coverRequest, ambient, isRecycled),
        initialLineIndex = initialLineIndex,
    )
}

internal fun canStartShareSheetExport(step: ShareOverlayStepResult): Boolean =
    step.visible && !step.nextSession.dismissPending

/**
 * Visibility, initial highlight line, and mount state for the full-screen Lyrics Share Card overlay.
 */
@Immutable
internal data class NowPlayingShareOverlayState(
    val showShareSheet: Boolean,
    val initialLineIndex: Int?,
    val isOverlayMounted: Boolean,
)

/**
 * Stable dismissal and mount-lifecycle callbacks for the full-screen Lyrics Share Card overlay.
 */
@Stable
internal data class NowPlayingShareOverlayActions(
    val onDismiss: () -> Unit,
    val onMountedChanged: (Boolean) -> Unit,
)

/**
 * Session-owned state for the Lyrics Share Card overlay so track switches auto-dismiss the open
 * editor cleanly without substituting another song mid-edit or phantom-reopening later.
 */
@Immutable
internal data class ShareOverlaySessionState(
    val sessionActive: Boolean = false,
    val dismissPending: Boolean = false,
    val retainedPayload: ShareSheetOverlayPayload? = null,
)

/**
 * Pure step output from [resolveNowPlayingShareOverlayStep].
 */
@Immutable
internal data class ShareOverlayStepResult(
    val nextSession: ShareOverlaySessionState,
    val visible: Boolean,
    val shouldDismiss: Boolean,
)

/**
 * Pure idempotent session-ownership reducer for the Lyrics Share Card overlay.
 *
 * - While closed (`!showShareSheet`), resets session ownership and retains the outgoing payload
 *   only until the closing animation unmounts (`!isOverlayMounted`).
 * - While open on a song, preserves ownership on that `(songServerId, songId)` pair; if playback
 *   switches to a different song or lyrics become unavailable, holds `dismissPending = true` with
 *   the original song's payload for smooth retraction and emits `shouldDismiss = true` so the
 *   caller resets `showShareSheet = false` without phantom-reopening on a subsequent track.
 */
internal fun resolveNowPlayingShareOverlayStep(
    session: ShareOverlaySessionState,
    isExpanded: Boolean,
    showShareSheet: Boolean,
    isOverlayMounted: Boolean,
    currentSong: Song?,
    candidatePayload: ShareSheetOverlayPayload?,
): ShareOverlayStepResult {
    if (!showShareSheet) {
        return ShareOverlayStepResult(
            nextSession = ShareOverlaySessionState(
                sessionActive = false,
                dismissPending = false,
                retainedPayload = session.retainedPayload.takeIf { isOverlayMounted },
            ),
            visible = false,
            shouldDismiss = false,
        )
    }

    if (session.dismissPending) {
        return ShareOverlayStepResult(
            nextSession = ShareOverlaySessionState(
                sessionActive = true,
                dismissPending = true,
                retainedPayload = session.retainedPayload,
            ),
            visible = false,
            shouldDismiss = true,
        )
    }

    if (!session.sessionActive) {
        return if (candidatePayload != null) {
            ShareOverlayStepResult(
                nextSession = ShareOverlaySessionState(
                    sessionActive = true,
                    dismissPending = false,
                    retainedPayload = candidatePayload,
                ),
                visible = isExpanded,
                shouldDismiss = false,
            )
        } else {
            ShareOverlayStepResult(
                nextSession = ShareOverlaySessionState(
                    sessionActive = false,
                    dismissPending = false,
                    retainedPayload = session.retainedPayload.takeIf { isOverlayMounted },
                ),
                visible = false,
                shouldDismiss = true,
            )
        }
    }

    val retained = session.retainedPayload
    val sameSong = retained != null &&
        currentSong != null &&
        currentSong.serverId == retained.songServerId &&
        currentSong.id == retained.songId
    return if (sameSong && candidatePayload != null) {
        val mergedPayload = if (
            candidatePayload.coverBitmap == null && retained.coverBitmap != null &&
            candidatePayload.coverRequest != null && candidatePayload.coverRequest == retained.coverRequest
        ) candidatePayload.copy(coverBitmap = retained.coverBitmap) else candidatePayload
        ShareOverlayStepResult(
            nextSession = ShareOverlaySessionState(
                sessionActive = true,
                dismissPending = false,
                retainedPayload = mergedPayload,
            ),
            visible = isExpanded,
            shouldDismiss = false,
        )
    } else {
        ShareOverlayStepResult(
            nextSession = ShareOverlaySessionState(
                sessionActive = true,
                dismissPending = true,
                retainedPayload = retained,
            ),
            visible = false,
            shouldDismiss = true,
        )
    }
}

/**
 * Visibility and dismissal callback holder for [NativeArtworkViewerOverlay].
 */
@Stable
internal data class NowPlayingArtworkViewerOverlay(
    val showViewer: Boolean,
    val onDismiss: () -> Unit,
)

/**
 * Resolves the active [NativeArtworkViewerTarget] when the Now Playing stage is expanded, the
 * viewer is requested visible, and [currentSong] carries a non-blank `coverArtId`.
 */
internal fun resolveNowPlayingArtworkViewerTarget(
    isExpanded: Boolean,
    showViewer: Boolean,
    currentSong: Song?,
): NativeArtworkViewerTarget? {
    if (!isExpanded || !showViewer || currentSong == null) return null
    val coverArtId = currentSong.coverArtId?.takeIf { it.isNotBlank() } ?: return null
    return NativeArtworkViewerTarget(
        serverId = currentSong.serverId,
        coverArtId = coverArtId,
        title = currentSong.title,
        subtitle = currentSong.displayArtist,
    )
}

/**
 * Visibility, mount, and anchor state for the Now Playing star-rating popover overlay.
 */
@Immutable
internal data class NowPlayingRatingOverlayState(
    val showPopover: Boolean = false,
    val isOverlayMounted: Boolean = false,
    val anchorRect: Rect? = null,
)

/**
 * Stable rating submission, dismissal, and mount-lifecycle callbacks for [NowPlayingRatingPopover].
 */
@Stable
internal data class NowPlayingRatingOverlayActions(
    val onSelectRating: (Song, Int) -> Unit = { _, _ -> },
    val onDismiss: () -> Unit = {},
    val onMountedChanged: (Boolean) -> Unit = {},
)

/**
 * Session-owned song snapshot for [NowPlayingRatingPopover] so track changes during exit springs
 * keep rendering the outgoing song smoothly while blocking stale rating submissions.
 */
@Immutable
internal data class RatingOverlaySessionState(
    val retainedSong: Song? = null,
)

/**
 * Pure step output from [resolveNowPlayingRatingOverlayStep].
 */
@Immutable
internal data class RatingOverlayStepResult(
    val nextSession: RatingOverlaySessionState,
    val displaySong: Song?,
    val visible: Boolean,
    val canSubmitRating: Boolean,
)

/**
 * Pure idempotent session-ownership reducer for [NowPlayingRatingPopover].
 *
 * When open (`isExpanded && showPopover && currentSong != null`), binds display and submission to
 * [currentSong]. When closing or after a track change resets `showPopover`, retains the outgoing
 * song only while `isOverlayMounted` is true and sets `canSubmitRating = false`.
 */
internal fun resolveNowPlayingRatingOverlayStep(
    session: RatingOverlaySessionState,
    isExpanded: Boolean,
    showPopover: Boolean,
    isOverlayMounted: Boolean,
    currentSong: Song?,
): RatingOverlayStepResult {
    if (isExpanded && showPopover && currentSong != null) {
        return RatingOverlayStepResult(
            nextSession = RatingOverlaySessionState(retainedSong = currentSong),
            displaySong = currentSong,
            visible = true,
            canSubmitRating = true,
        )
    }
    val retained = session.retainedSong.takeIf { isOverlayMounted }
    return RatingOverlayStepResult(
        nextSession = RatingOverlaySessionState(retainedSong = retained),
        displaySong = retained,
        visible = false,
        canSubmitRating = false,
    )
}

@Stable
internal data class NowPlayingGoToOverlay(
    val state: NowPlayingGoToOverlayState,
    val actions: NowPlayingGoToOverlayActions,
)

@Stable
internal data class NowPlayingQualityOverlay(
    val state: NowPlayingQualityOverlayState,
    val actions: NowPlayingQualityOverlayActions,
)

@Stable
internal data class NowPlayingExtrasOverlay(
    val state: NowPlayingExtrasOverlayState,
    val actions: NowPlayingExtrasOverlayActions,
)

@Stable
internal data class NowPlayingShareOverlay(
    val state: NowPlayingShareOverlayState,
    val actions: NowPlayingShareOverlayActions,
)

@Stable
internal data class NowPlayingRatingOverlay(
    val state: NowPlayingRatingOverlayState = NowPlayingRatingOverlayState(),
    val actions: NowPlayingRatingOverlayActions = NowPlayingRatingOverlayActions(),
)
