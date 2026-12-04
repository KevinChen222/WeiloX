package com.amplayer.navidrome.core.playback.stream

import androidx.media3.common.C
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.ForwardingTimeline
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.WrappingMediaSource

/**
 * Wraps a child [MediaSource] and injects known track duration from the local Room catalog into
 * its [Timeline.Window] while the extractor has no duration (M2.4).
 * The extractor still owns the period length and native seekability. Server-offset seeks
 * are handled independently by [TranscodeOffsetSeekController].
 */
@UnstableApi
class DurationInjectingMediaSource(
    mediaSource: MediaSource,
    private val injectedDurationMs: Long,
) : WrappingMediaSource(mediaSource) {

    override fun onChildSourceInfoRefreshed(newTimeline: Timeline) {
        refreshSourceInfo(newTimeline.withFallbackWindowDuration(injectedDurationMs))
    }
}

@UnstableApi
internal fun Timeline.withFallbackWindowDuration(durationMs: Long): Timeline {
    if (durationMs <= 0L) return this
    val durationUs = durationMs * 1_000L
    return object : ForwardingTimeline(this) {
        override fun getWindow(windowIndex: Int, window: Timeline.Window, defaultPositionProjectionUs: Long): Timeline.Window {
            super.getWindow(windowIndex, window, defaultPositionProjectionUs)
            if (window.durationUs == C.TIME_UNSET) window.durationUs = durationUs
            return window
        }
    }
}
