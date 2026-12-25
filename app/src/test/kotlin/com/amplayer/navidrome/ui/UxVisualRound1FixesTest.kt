package com.amplayer.navidrome.ui

import androidx.compose.ui.graphics.Color
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ArtistAlbumSortOrder
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.ui.artist.resolveArtistStatusBarIsLight
import com.amplayer.navidrome.ui.downloads.CacheQuotaPresetsMb
import com.amplayer.navidrome.ui.library.shouldShowOfflineUncachedTrackToast
import com.amplayer.navidrome.ui.playlists.resolvePlaylistEditorSheetDetents
import com.amplayer.navidrome.ui.playlists.resolvePlaylistEditorSheetScrimColor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ui.feice.mochi.basic.MochiSheetDetent

class UxVisualRound1FixesTest {

    @Test
    fun `local_folder song and album menus hide save offline and share actions`() {
        val localServer = ServerId("local:music")
        val remoteServer = ServerId("plugin:weilox.navidrome@home")

        val localAlbumSpec = buildAlbumMoreMenuSpec(
            album = Album(id = "a1", serverId = localServer, title = "Local Album", displayArtist = "Artist"),
        )
        assertEquals(listOf("favorite"), localAlbumSpec.quickActions.map { it.id })

        val remoteAlbumSpec = buildAlbumMoreMenuSpec(
            album = Album(id = "a2", serverId = remoteServer, title = "Remote Album", displayArtist = "Artist"),
        )
        assertEquals(listOf("add_to_library", "favorite", "share"), remoteAlbumSpec.quickActions.map { it.id })

        val localSongSpec = buildSongMoreMenuSpec(
            song = Song(id = "s1", serverId = localServer, title = "Local Track", displayArtist = "Artist"),
        )
        assertEquals(listOf("favorite"), localSongSpec.quickActions.map { it.id })

        val remoteSongSpec = buildSongMoreMenuSpec(
            song = Song(id = "s2", serverId = remoteServer, title = "Remote Track", displayArtist = "Artist"),
        )
        assertEquals(listOf("add_to_library", "favorite", "share"), remoteSongSpec.quickActions.map { it.id })
    }

    @Test
    fun `playlist editor uses Large detent when creating and high contrast scrim in light theme`() {
        val (createDetents, createInitial) = resolvePlaylistEditorSheetDetents(creating = true)
        assertEquals(listOf(MochiSheetDetent.Large), createDetents)
        assertEquals(MochiSheetDetent.Large, createInitial)

        val (pickerDetents, pickerInitial) = resolvePlaylistEditorSheetDetents(creating = false)
        assertEquals(listOf(MochiSheetDetent.Medium, MochiSheetDetent.Large), pickerDetents)
        assertEquals(MochiSheetDetent.Medium, pickerInitial)

        val lightScrim = resolvePlaylistEditorSheetScrimColor(isDark = false, lightSurfaceColor = Color(0xFFF2F2F7))
        assertTrue(lightScrim.alpha >= 0.90f)
        val darkScrim = resolvePlaylistEditorSheetScrimColor(isDark = true, lightSurfaceColor = Color(0xFFF2F2F7))
        assertEquals(Color.Transparent, darkScrim)
    }

    @Test
    fun `artist status bar polarity switches to light icons over dark hero in light theme`() {
        assertFalse(
            resolveArtistStatusBarIsLight(
                heroLightWeight = 0f,
                exitProgress = 0f,
                isDarkSurface = false,
            ),
        )
        assertTrue(
            resolveArtistStatusBarIsLight(
                heroLightWeight = 0.85f,
                exitProgress = 0f,
                isDarkSurface = false,
            ),
        )
        assertTrue(
            resolveArtistStatusBarIsLight(
                heroLightWeight = 0f,
                exitProgress = 1f,
                isDarkSurface = false,
            ),
        )
        assertFalse(
            resolveArtistStatusBarIsLight(
                heroLightWeight = 0f,
                exitProgress = 1f,
                isDarkSurface = true,
            ),
        )
    }

    @Test
    fun `offline uncached remote track toast predicate gates cleanly`() {
        val remoteServer = ServerId("plugin:weilox.navidrome@home")
        val localServer = ServerId("local:music")

        assertTrue(
            shouldShowOfflineUncachedTrackToast(
                offlineMode = true,
                isPlayerExpanded = false,
                currentSongServerId = remoteServer,
                errorMessage = "Offline cache miss",
            ),
        )
        assertFalse(
            shouldShowOfflineUncachedTrackToast(
                offlineMode = false,
                isPlayerExpanded = false,
                currentSongServerId = remoteServer,
                errorMessage = "Network error",
            ),
        )
        assertFalse(
            shouldShowOfflineUncachedTrackToast(
                offlineMode = true,
                isPlayerExpanded = true,
                currentSongServerId = remoteServer,
                errorMessage = "Offline cache miss",
            ),
        )
        assertFalse(
            shouldShowOfflineUncachedTrackToast(
                offlineMode = true,
                isPlayerExpanded = false,
                currentSongServerId = localServer,
                errorMessage = "Read error",
            ),
        )
        assertFalse(
            shouldShowOfflineUncachedTrackToast(
                offlineMode = true,
                isPlayerExpanded = false,
                currentSongServerId = remoteServer,
                errorMessage = null,
            ),
        )
    }

    @Test
    fun `default stream cache limit has a matching selectable preset chip`() {
        val defaultLimitMb = PlaybackSettings().cacheSizeLimitMb
        assertTrue(
            "Expected default cache limit $defaultLimitMb MB in $CacheQuotaPresetsMb",
            defaultLimitMb in CacheQuotaPresetsMb,
        )
    }

    @Test
    fun `artist album card fallback subtitle uses singular Track for count 1`() {
        val singleTrackAlbum = Album(
            id = "a_single",
            serverId = ServerId("local:music"),
            title = "Single",
            displayArtist = "Artist",
            songCount = 1,
            year = null,
        )
        val multiTrackAlbum = singleTrackAlbum.copy(id = "a_multi", songCount = 3)

        assertEquals(
            "1 Track",
            formatArtistAlbumCardSubtitle(singleTrackAlbum, ArtistAlbumSortOrder.SONG_COUNT_DESC, context = null),
        )
        assertEquals(
            "3 Tracks",
            formatArtistAlbumCardSubtitle(multiTrackAlbum, ArtistAlbumSortOrder.SONG_COUNT_DESC, context = null),
        )
        assertEquals(
            "1 Track",
            formatArtistAlbumCardDisplaySubtitle(singleTrackAlbum, ArtistAlbumSortOrder.SONG_COUNT_DESC, context = null),
        )
        assertEquals(
            "3 Tracks",
            formatArtistAlbumCardDisplaySubtitle(multiTrackAlbum, ArtistAlbumSortOrder.SONG_COUNT_DESC, context = null),
        )
    }
}
