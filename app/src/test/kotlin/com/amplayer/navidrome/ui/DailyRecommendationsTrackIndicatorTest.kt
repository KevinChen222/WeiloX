package com.amplayer.navidrome.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class DailyRecommendationsTrackIndicatorTest {

    @Test
    fun `returns INACTIVE when no song or a different song is active`() {
        assertEquals(
            DailyTrackPlaybackIndicator.INACTIVE,
            resolveDailyTrackIndicator("song-1", ActiveTrackIndicator()),
        )
        assertEquals(
            DailyTrackPlaybackIndicator.INACTIVE,
            resolveDailyTrackIndicator("song-1", ActiveTrackIndicator(songId = "song-2", isPlaying = true)),
        )
        assertEquals(
            DailyTrackPlaybackIndicator.INACTIVE,
            resolveDailyTrackIndicator("song-1", ActiveTrackIndicator(songId = "song-2", isPlaying = false)),
        )
    }

    @Test
    fun `returns PLAYING when active song is playing and surface is exposed`() {
        assertEquals(
            DailyTrackPlaybackIndicator.PLAYING,
            resolveDailyTrackIndicator(
                songId = "song-2",
                activeTrack = ActiveTrackIndicator(songId = "song-2", isPlaying = true),
                animateWhenPlaying = true,
            ),
        )
    }

    @Test
    fun `returns PAUSED when active song is paused or surface is occluded`() {
        assertEquals(
            DailyTrackPlaybackIndicator.PAUSED,
            resolveDailyTrackIndicator(
                songId = "song-2",
                activeTrack = ActiveTrackIndicator(songId = "song-2", isPlaying = false),
                animateWhenPlaying = true,
            ),
        )
        assertEquals(
            DailyTrackPlaybackIndicator.PAUSED,
            resolveDailyTrackIndicator(
                songId = "song-2",
                activeTrack = ActiveTrackIndicator(songId = "song-2", isPlaying = true),
                animateWhenPlaying = false,
            ),
        )
    }

    @Test
    fun `daily recommendations corner glass spec adapts between light and dark themes`() {
        val lightSpec = resolveDailyRecommendationsCornerGlassSpec(isDarkTheme = false)
        assertEquals(DetailCornerGlassMode.LIGHT_TRANSLUCENT, lightSpec.mode)
        assertEquals(true, lightSpec.isLightSurface)

        val darkSpec = resolveDailyRecommendationsCornerGlassSpec(isDarkTheme = true)
        assertEquals(DetailCornerGlassMode.DARK_TRANSLUCENT, darkSpec.mode)
        assertEquals(false, darkSpec.isLightSurface)
    }
}
