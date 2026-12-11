package com.amplayer.navidrome.core.model

import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryAggregatesTest {

    @Test
    fun aggregateModelsInCoreModelSupportDefaultsAndQueries() {
        val serverId = ServerId("srv-1")
        val artist = Artist(id = "art-1", serverId = serverId, name = "Artist One")
        val album = Album(id = "alb-1", serverId = serverId, title = "Album One", displayArtist = artist.name)
        val song = Song(id = "song-1", serverId = serverId, title = "Track One", displayArtist = artist.name)
        val playlist = Playlist(id = "pl-1", serverId = serverId, name = "Playlist One", coverArtId = "cov-1")

        assertEquals("newest", AlbumListType.NEWEST.apiValue)
        assertEquals("alphabeticalByName", AlbumListType.ALPHABETICAL_BY_NAME.apiValue)
        assertEquals(7, AlbumListType.entries.size)

        val albumWithSongs = AlbumWithSongs(album = album)
        assertTrue(albumWithSongs.songs.isEmpty())
        assertEquals(1, albumWithSongs.copy(songs = persistentListOf(song)).songs.size)

        val artistWithAlbums = ArtistWithAlbums(artist = artist)
        assertTrue(artistWithAlbums.albums.isEmpty())
        assertEquals(1, artistWithAlbums.copy(albums = persistentListOf(album)).albums.size)

        val playlistWithSongs = PlaylistWithSongs(playlist = playlist)
        assertTrue(playlistWithSongs.songs.isEmpty())
        assertEquals(1, playlistWithSongs.copy(songs = persistentListOf(song)).songs.size)

        val starred = StarredItems()
        assertTrue(starred.artists.isEmpty() && starred.albums.isEmpty() && starred.songs.isEmpty())

        val emptySearch = SearchResults()
        assertTrue(emptySearch.isEmpty)
        val nonEmptySearch = emptySearch.copy(songs = persistentListOf(song))
        assertFalse(nonEmptySearch.isEmpty)
    }
}
