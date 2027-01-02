package com.amplayer.navidrome.ui.search

import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.core.contextmenu.AmContextMenuAction
import com.amplayer.navidrome.core.contextmenu.AmContextMenuState
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.PODCAST_EPISODE_MEDIA_TYPE
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.ui.common.SongActions
import com.amplayer.navidrome.ui.playlists.PlaylistActions
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchSongContextMenuTest {

    private val pluginServerId = ServerId("plugin:test.search")
    private val anchorBounds = Rect(left = 12f, top = 120f, right = 420f, bottom = 180f)

    @Test
    fun `plugin search song and episode menu routes all callbacks including goToPodcast and keyboard dismiss before playlist add`() {
        val events = mutableListOf<String>()
        val songActions = RecordingSongActions(events = events, canRate = true)
        val playlistActions = RecordingPlaylistActions(events = events)
        val contextMenu = AmContextMenuState()

        val song = Song(
            id = "s-10",
            serverId = pluginServerId,
            title = "Night Drive",
            albumId = "al-10",
            albumTitle = "City Lights",
            displayArtist = "Synth Wave",
            artistId = "ar-10",
            artists = persistentListOf(ArtistRef("ar-10", "Synth Wave")),
        )

        openSearchSongContextMenu(
            contextMenu = contextMenu,
            song = song,
            anchorY = 0.35f,
            anchorBounds = anchorBounds,
            songActions = songActions,
            playlistActions = playlistActions,
            onPlayNextSong = { events += "play_next:${it.id}" },
            onPlayLaterSong = { events += "play_later:${it.id}" },
            onDismissKeyboard = { events += "dismiss_keyboard" },
            includeGoToPodcast = true,
        )

        val request = contextMenu.currentRequest
        assertNotNull(request)
        assertEquals(0.35f, request!!.anchorYFraction, 0.0001f)
        assertEquals(anchorBounds, request.anchorBoundsInRoot)

        val actionIds = request.actions.map(AmContextMenuAction::id)
        val quickActionIds = request.quickActions.map(AmContextMenuAction::id)
        assertTrue(actionIds.contains("play_next"))
        assertTrue(actionIds.contains("play_later"))
        assertTrue(actionIds.contains("add_to_playlist"))
        assertTrue(actionIds.contains("rate_song"))
        assertTrue(actionIds.contains("go_to_album"))
        assertTrue(actionIds.contains("go_to_artist"))
        assertTrue(actionIds.contains("media_info"))
        assertTrue(quickActionIds.contains("favorite"))

        request.dispatch("play_next")
        request.dispatch("play_later")
        request.dispatchQuick("favorite")
        request.dispatch("add_to_playlist")
        request.dispatch("go_to_album")
        request.dispatch("go_to_artist")
        request.dispatch("media_info")
        request.dispatch("rate_song")

        assertEquals(
            listOf(
                "play_next:s-10",
                "play_later:s-10",
                "toggle_star:s-10",
                "dismiss_keyboard",
                "add_playlist:s-10",
                "go_to_album:plugin:test.search:al-10",
                "go_to_artists:plugin:test.search:ar-10",
                "media_info:s-10",
                "request_rate:s-10",
            ),
            events,
        )

        // Podcast episode with includeGoToPodcast = true dispatches go_to_podcast and respects canRate = false.
        events.clear()
        val nonRatableActions = RecordingSongActions(events = events, canRate = false)
        val episode = Song(
            id = "ep-77",
            serverId = pluginServerId,
            title = "Episode 77",
            displayArtist = "Host",
            artistId = "host-1",
            artists = persistentListOf(ArtistRef("host-1", "Host")),
            sourcePayloadJson = """{"__weiloxMediaType":"$PODCAST_EPISODE_MEDIA_TYPE","podcastId":"pod-77","podcastTitle":"Tech Weekly","episodeId":"ep-77"}""",
        )

        openSearchSongContextMenu(
            contextMenu = contextMenu,
            song = episode,
            anchorY = 0.6f,
            anchorBounds = anchorBounds,
            songActions = nonRatableActions,
            playlistActions = playlistActions,
            onPlayNextSong = { events += "play_next:${it.id}" },
            onPlayLaterSong = { events += "play_later:${it.id}" },
            onDismissKeyboard = { events += "dismiss_keyboard" },
            includeGoToPodcast = true,
        )

        val epRequest = contextMenu.currentRequest!!
        assertTrue(epRequest.actions.any { it.id == "go_to_podcast" })
        assertFalse("rate_song must be omitted when canRateSong is false", epRequest.actions.any { it.id == "rate_song" })
        epRequest.dispatch("go_to_podcast")
        assertEquals(listOf("go_to_podcast:plugin:test.search:pod-77"), events)
    }

    @Test
    fun `catalog search menu with includeGoToPodcast false suppresses goToPodcast while preserving other actions`() {
        val events = mutableListOf<String>()
        val songActions = RecordingSongActions(events = events, canRate = false)
        val playlistActions = RecordingPlaylistActions(events = events)
        val contextMenu = AmContextMenuState()

        val episodeSong = Song(
            id = "ep-catalog-1",
            serverId = pluginServerId,
            title = "Catalog Episode",
            albumId = "al-cat-1",
            displayArtist = "Narrator",
            artistId = "ar-cat-1",
            artists = persistentListOf(ArtistRef("ar-cat-1", "Narrator")),
            sourcePayloadJson = """{"__weiloxMediaType":"$PODCAST_EPISODE_MEDIA_TYPE","podcastId":"pod-cat-1","podcastTitle":"Catalog Show","episodeId":"ep-catalog-1"}""",
        )

        openSearchSongContextMenu(
            contextMenu = contextMenu,
            song = episodeSong,
            anchorY = 0.42f,
            anchorBounds = anchorBounds,
            songActions = songActions,
            playlistActions = playlistActions,
            onPlayNextSong = { events += "play_next:${it.id}" },
            onPlayLaterSong = { events += "play_later:${it.id}" },
            onDismissKeyboard = { events += "dismiss_keyboard" },
            includeGoToPodcast = false,
        )

        val request = contextMenu.currentRequest!!
        request.dispatch("go_to_podcast")
        request.dispatch("add_to_playlist")
        request.dispatch("play_next")
        request.dispatch("media_info")

        assertFalse("Catalog search must keep onGoToPodcast null", events.any { it.startsWith("go_to_podcast:") })
        assertEquals(
            listOf(
                "dismiss_keyboard",
                "add_playlist:ep-catalog-1",
                "play_next:ep-catalog-1",
                "media_info:ep-catalog-1",
            ),
            events,
        )
    }

    @Test
    fun `null contextMenu is a safe no-op and zero-plugin local song preserves queue and playlist callbacks`() {
        val events = mutableListOf<String>()
        val songActions = RecordingSongActions(events = events, canRate = false)
        val playlistActions = RecordingPlaylistActions(events = events)
        val localServerId = ServerId("${ServerId.LOCAL_PREFIX}default")
        val localSong = Song(
            id = "local-1",
            serverId = localServerId,
            title = "Local FLAC",
            albumId = "local-al-1",
            albumTitle = "Local LP",
            displayArtist = "Local Artist",
            artistId = "local-ar-1",
            artists = persistentListOf(ArtistRef("local-ar-1", "Local Artist")),
        )

        openSearchSongContextMenu(
            contextMenu = null,
            song = localSong,
            anchorY = 0.5f,
            anchorBounds = anchorBounds,
            songActions = songActions,
            playlistActions = playlistActions,
            onPlayNextSong = { events += "play_next:${it.id}" },
            onPlayLaterSong = { events += "play_later:${it.id}" },
            onDismissKeyboard = { events += "dismiss_keyboard" },
        )
        assertTrue(events.isEmpty())

        val contextMenu = AmContextMenuState()
        openSearchSongContextMenu(
            contextMenu = contextMenu,
            song = localSong,
            anchorY = 0.5f,
            anchorBounds = anchorBounds,
            songActions = songActions,
            playlistActions = playlistActions,
            onPlayNextSong = { events += "play_next:${it.id}" },
            onPlayLaterSong = { events += "play_later:${it.id}" },
            onDismissKeyboard = { events += "dismiss_keyboard" },
            includeGoToPodcast = false,
        )

        val request = contextMenu.currentRequest!!
        assertNull(request.quickActions.firstOrNull { it.id == "share" })
        assertNull(request.quickActions.firstOrNull { it.id == "add_to_library" })
        request.dispatch("play_later")
        request.dispatch("go_to_album")
        assertEquals(listOf("play_later:local-1", "go_to_album:${localServerId.value}:local-al-1"), events)
    }

    private fun com.amplayer.navidrome.core.contextmenu.AmContextMenuRequest.dispatch(actionId: String) {
        val action = actions.first { it.id == actionId }
        onAction(action)
    }

    private fun com.amplayer.navidrome.core.contextmenu.AmContextMenuRequest.dispatchQuick(actionId: String) {
        val action = quickActions.first { it.id == actionId }
        onAction(action)
    }

    private class RecordingSongActions(
        private val events: MutableList<String>,
        private val canRate: Boolean,
    ) : SongActions {
        override fun toggleStar(song: Song) {
            events += "toggle_star:${song.id}"
        }

        override fun showMediaInfo(song: Song) {
            events += "media_info:${song.id}"
        }

        override fun goToAlbum(serverId: ServerId, albumId: String) {
            events += "go_to_album:${serverId.value}:$albumId"
        }

        override fun goToPodcast(serverId: ServerId, podcastId: String, fallbackPodcast: Podcast?) {
            events += "go_to_podcast:${serverId.value}:$podcastId"
        }

        override fun goToArtists(serverId: ServerId, artists: ImmutableList<ArtistRef>) {
            events += "go_to_artists:${serverId.value}:${artists.joinToString(",") { it.id }}"
        }

        override fun canRateSong(song: Song): Boolean = canRate

        override fun requestRateSong(song: Song) {
            events += "request_rate:${song.id}"
        }
    }

    private class RecordingPlaylistActions(
        private val events: MutableList<String>,
    ) : PlaylistActions {
        override fun create(serverId: ServerId) = Unit
        override fun add(songs: List<Song>) {
            events += "add_playlist:${songs.joinToString(",") { it.id }}"
        }
        override fun addAlbum(album: Album) = Unit
        override fun removeFromPlaylist(playlist: Playlist, song: Song, index: Int) = Unit
    }
}
