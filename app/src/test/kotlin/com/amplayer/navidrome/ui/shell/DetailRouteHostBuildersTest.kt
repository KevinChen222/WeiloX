package com.amplayer.navidrome.ui.shell

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.ui.playlistTrackMenuAnchorId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DetailRouteHostBuildersTest {

    @Test
    fun canDownloadPlaylistTracksGatesBySourceCapabilityAndOfflineMode() {
        val subsonic = ServerId("srv-1")
        val local = ServerId("local:music")
        val plugin = ServerId("plugin:sample")

        assertTrue(canDownloadPlaylistTracks(subsonic, offlineMode = false, pluginSupportsDownload = false))
        assertFalse(canDownloadPlaylistTracks(subsonic, offlineMode = true, pluginSupportsDownload = false))
        assertFalse(canDownloadPlaylistTracks(local, offlineMode = false, pluginSupportsDownload = true))
        assertTrue(canDownloadPlaylistTracks(plugin, offlineMode = false, pluginSupportsDownload = true))
        assertFalse(canDownloadPlaylistTracks(plugin, offlineMode = false, pluginSupportsDownload = false))
        assertFalse(canDownloadPlaylistTracks(plugin, offlineMode = true, pluginSupportsDownload = true))
    }

    @Test
    fun playlistTrackMenuAnchorIdUsesDeterministicIndexAndSongId() {
        assertEquals("playlist_track_menu_0_song-42", playlistTrackMenuAnchorId(0, "song-42"))
        assertEquals("playlist_track_menu_7_track-9", playlistTrackMenuAnchorId(7, "track-9"))
    }
}
