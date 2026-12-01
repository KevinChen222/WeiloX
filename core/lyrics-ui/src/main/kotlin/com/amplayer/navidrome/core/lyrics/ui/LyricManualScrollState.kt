package com.amplayer.navidrome.core.lyrics.ui

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.amplayer.navidrome.core.lyrics.physics.LyricsPhysicsMath
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest

/**
 * Manual browsing state machine for Apple Music / MeiloX live lyrics.
 *
 * - User drag immediately enters browsing mode (`isBrowsing = true`), clearing depth blur and
 *   raising inactive luminance to `0.72f`.
 * - On finger release (`onDragStopped`), a `5000ms` grace timer starts concurrently with fling
 *   inertia. Auto-follow resumes only after BOTH the grace period has elapsed AND scrolling/fling
 *   has settled.
 * - Any new drag cancels a pending return request.
 * - Tapping a lyric line (`onLineSelected`) cancels browsing immediately and requests repositioning.
 */
@Stable
class LyricManualScrollState(
    private val gracePeriodMs: Long = LyricsPhysicsMath.MANUAL_SCROLL_RESUME_DELAY_MS,
) {
    var isBrowsing: Boolean by mutableStateOf(false)
        private set

    var isDragging: Boolean by mutableStateOf(false)
        private set

    var returnToPlaybackPending: Boolean by mutableStateOf(false)
        private set

    private val followRequest = MutableStateFlow<Any?>(null)

    fun onDragStarted() {
        followRequest.value = null
        isDragging = true
        onUserScroll()
    }

    fun onUserScroll() {
        isBrowsing = true
        returnToPlaybackPending = true
        if (!isDragging) {
            followRequest.value = Any()
        }
    }

    fun onDragStopped() {
        if (!isDragging) return
        isDragging = false
        onUserScroll()
    }

    /**
     * Collects follow requests and clears [isBrowsing] once both [gracePeriodMs] has elapsed and
     * [waitForScrollToSettle] completes without an intervening drag.
     */
    suspend fun followAfterManualScroll(waitForScrollToSettle: suspend () -> Unit) {
        followRequest.collectLatest { request ->
            if (request == null) return@collectLatest
            if (gracePeriodMs > 0L) {
                delay(gracePeriodMs)
            }
            waitForScrollToSettle()
            if (!isDragging && followRequest.value === request) {
                isBrowsing = false
                followRequest.value = null
            }
        }
    }

    fun onLineSelected() {
        followRequest.value = null
        isBrowsing = false
        returnToPlaybackPending = true
    }

    fun onHidden() {
        followRequest.value = null
        isBrowsing = false
        isDragging = false
        returnToPlaybackPending = true
    }

    fun onPlaybackPositioned() {
        if (!isBrowsing) {
            returnToPlaybackPending = false
        }
    }
}
