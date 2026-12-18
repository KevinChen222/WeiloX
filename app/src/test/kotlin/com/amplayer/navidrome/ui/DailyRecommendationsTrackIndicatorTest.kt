package com.amplayer.navidrome.ui

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.PluginDailyRecommendSongs
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.ui.plugin.PluginLibraryState
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

    @Test
    fun `plugin daily on-demand fallback triggers only when server matches, allowed, idle, unloaded, and error-free`() {
        val serverId = ServerId("plugin:netease")
        val capsWithDaily = SourceCapabilities.PLUGIN_DEFAULT.copy(
            supportsUserAuth = true,
            supportsDailyRecommendSongs = true,
        )
        val readyIdle = PluginLibraryState(
            serverId = serverId,
            isLoggedIn = true,
            supportsUserAuth = true,
            capabilities = capsWithDaily,
            dailySongs = null,
            isLoadingDailySongs = false,
            dailySongsError = null,
        )

        assertTrue(shouldTriggerPluginDailyRecommendationsLoad(serverId, readyIdle))
        assertTrue(
            shouldTriggerPluginDailyRecommendationsLoad(
                serverId,
                readyIdle.copy(
                    supportsUserAuth = false,
                    isLoggedIn = false,
                    capabilities = capsWithDaily.copy(supportsUserAuth = false),
                ),
            ),
        )
        assertFalse(shouldTriggerPluginDailyRecommendationsLoad(ServerId("plugin:other"), readyIdle))
        assertFalse(shouldTriggerPluginDailyRecommendationsLoad(serverId, readyIdle.copy(isLoggedIn = false)))
        assertFalse(
            shouldTriggerPluginDailyRecommendationsLoad(
                serverId,
                readyIdle.copy(capabilities = capsWithDaily.copy(supportsDailyRecommendSongs = false)),
            ),
        )
        assertFalse(shouldTriggerPluginDailyRecommendationsLoad(serverId, readyIdle.copy(isLoadingDailySongs = true)))
        assertFalse(shouldTriggerPluginDailyRecommendationsLoad(serverId, readyIdle.copy(dailySongsError = "boom")))
        assertFalse(
            shouldTriggerPluginDailyRecommendationsLoad(
                serverId,
                readyIdle.copy(dailySongs = PluginDailyRecommendSongs(songs = persistentListOf())),
            ),
        )
    }

    @Test
    fun `plugin daily overflow menu remains enabled while exposed so users can force-refresh stuck skeletons`() {
        assertTrue(isPluginDailyMoreMenuEnabled(isExposed = true))
        assertFalse(isPluginDailyMoreMenuEnabled(isExposed = false))
    }
}
