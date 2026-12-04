package com.amplayer.navidrome.core.playback.stream

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.SinglePeriodTimeline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@UnstableApi
class DurationInjectingMediaSourceTest {
    @Test
    fun catalogFallbackDoesNotInventPeriodDurationOrNativeSeeking() {
        val timeline = child(C.TIME_UNSET, seekable = false).withFallbackWindowDuration(30_000)
        assertEquals(30_000_000L, timeline.getWindow(0, Timeline.Window()).durationUs)
        assertFalse(timeline.getWindow(0, Timeline.Window()).isSeekable)
        assertEquals(C.TIME_UNSET, timeline.getPeriod(0, Timeline.Period()).durationUs)
    }

    @Test
    fun extractorDurationAndSeekabilityTakePrecedence() {
        val timeline = child(31_500_000L, seekable = true).withFallbackWindowDuration(30_000)
        assertEquals(31_500_000L, timeline.getWindow(0, Timeline.Window()).durationUs)
        assertTrue(timeline.getWindow(0, Timeline.Window()).isSeekable)
        assertEquals(31_500_000L, timeline.getPeriod(0, Timeline.Period()).durationUs)
    }

    private fun child(durationUs: Long, seekable: Boolean) = SinglePeriodTimeline(
        durationUs, seekable, false, false, null, MediaItem.Builder().setMediaId("track").build(),
    )
}
