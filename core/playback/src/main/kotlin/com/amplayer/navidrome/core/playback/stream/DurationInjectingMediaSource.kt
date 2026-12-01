package com.amplayer.navidrome.core.playback.stream

import androidx.media3.common.C
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.ForwardingTimeline
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.WrappingMediaSource

/**
 * Wraps a child [MediaSource] and injects known track duration from the local Room catalog into
 * its [Timeline.Window] (M2.4).
 *
 * Real-time Navidrome transcode streams frequently omit `Content-Length`, causing ExoPlayer to
 * report `C.TIME_UNSET` duration and `isSeekable = false`. Wrapping with [DurationInjectingMediaSource]
 * guarantees accurate duration display and enables scrub-bar seeking backed by `transcodeOffset`.
 */
@UnstableApi
class DurationInjectingMediaSource(
    mediaSource: MediaSource,
    private val injectedDurationMs: Long,
    private val forceInjectDuration: Boolean = false,
) : WrappingMediaSource(mediaSource) {

    override fun onChildSourceInfoRefreshed(newTimeline: Timeline) {
        if (injectedDurationMs <= 0L) {
            refreshSourceInfo(newTimeline)
            return
        }
        val durationUs = injectedDurationMs * 1_000L
        val wrapped = object : ForwardingTimeline(newTimeline) {
            override fun getWindow(
                windowIndex: Int,
                window: Window,
                defaultPositionProjectionUs: Long,
            ): Window {
                super.getWindow(windowIndex, window, defaultPositionProjectionUs)
                if (forceInjectDuration || window.durationUs == C.TIME_UNSET || window.durationUs <= 0L) {
                    window.durationUs = durationUs
                }
                window.isSeekable = true
                return window
            }

            override fun getPeriod(
                periodIndex: Int,
                period: Period,
                setIds: Boolean,
            ): Period {
                super.getPeriod(periodIndex, period, setIds)
                if (forceInjectDuration || period.durationUs == C.TIME_UNSET || period.durationUs <= 0L) {
                    period.durationUs = durationUs
                }
                return period
            }
        }
        refreshSourceInfo(wrapped)
    }
}
