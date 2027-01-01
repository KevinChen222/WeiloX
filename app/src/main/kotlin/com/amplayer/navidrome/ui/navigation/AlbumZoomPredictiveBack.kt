package com.amplayer.navidrome.ui.navigation

import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

internal const val ALBUM_ZOOM_PREDICTIVE_BACK_PRECAPTURE_MIN_PROGRESS: Float = 0.01f

/**
 * Pure coroutine flow processor for [AlbumZoomPredictiveBackHandler]:
 * - Pre-captures the frozen dynamic artwork frame & pauses 24fps decode once per gesture on the
 *   first event exceeding [ALBUM_ZOOM_PREDICTIVE_BACK_PRECAPTURE_MIN_PROGRESS] (`0.01f`).
 * - Commits [onCommitDismiss] when the back gesture completes normally (including 0-event button
 *   or API < 34 back presses).
 * - Invokes [onCancelPreCapture] when the user cancels an active gesture after pre-capturing so
 *   24fps playback resumes cleanly without getting stuck paused.
 */
internal suspend fun handleAlbumZoomPredictiveBackProgress(
    progressEvents: Flow<Float>,
    onPreparePreCapture: () -> Unit,
    onCommitDismiss: () -> Unit,
    onCancelPreCapture: () -> Unit,
) {
    var hasPrepared = false
    try {
        progressEvents.collect { progress ->
            if (!hasPrepared && progress.isFinite() && progress > ALBUM_ZOOM_PREDICTIVE_BACK_PRECAPTURE_MIN_PROGRESS) {
                hasPrepared = true
                onPreparePreCapture()
            }
        }
        onCommitDismiss()
    } catch (e: CancellationException) {
        if (hasPrepared) onCancelPreCapture()
        throw e
    }
}

/**
 * Predictive-back gesture bridge for zoomed `AlbumDetailScreen`: pre-captures the dynamic cover
 * frame during Android 14+'s ~200-250ms quiet edge-back lead-in so commit enters `CLOSING` with
 * zero main-thread `TextureView.getBitmap()` stalls, and cleanly resumes playback on cancel.
 * Under [reduceMotion], delegates directly to a lightweight [BackHandler].
 */
@Composable
internal fun AlbumZoomPredictiveBackHandler(
    albumZoomController: AlbumZoomController,
    enabled: Boolean,
    reduceMotion: Boolean,
) {
    val currentController by rememberUpdatedState(albumZoomController)
    if (reduceMotion) {
        BackHandler(enabled = enabled) {
            currentController.dismissWithSpring()
        }
        return
    }
    PredictiveBackHandler(enabled = enabled) { backEvents ->
        handleAlbumZoomPredictiveBackProgress(
            progressEvents = backEvents.map { it.progress },
            onPreparePreCapture = { currentController.prepareDynamicFrameForPredictiveBack() },
            onCommitDismiss = { currentController.dismissWithSpring() },
            onCancelPreCapture = { currentController.cancelPredictiveBackPreCapture() },
        )
    }
}
