package com.amplayer.navidrome.ui

import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.LibrarySongSortOrder
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.data.LibraryCategoryKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryCountsAndPagedSongsUiTest {

    private val onlineServer = ServerConfig(
        id = ServerId("srv-online"),
        name = "Navidrome",
        primaryUrl = "https://music.example.com",
        username = "alice",
        authMode = AuthMode.SUBSONIC_TOKEN_SALT,
    )

    private val localServer = ServerConfig(
        id = ServerId("local:music"),
        name = "Local",
        primaryUrl = "content://com.android.externalstorage.documents/tree/primary%3AMusic",
        username = "local",
        authMode = AuthMode.SUBSONIC_TOKEN_SALT,
        kind = ServerKind.LOCAL_FOLDER,
    )

    @Test
    fun resolveLibraryCategoryCountLabelPrefersLightweightCountsWithoutOverview() {
        val counts = LibraryCountsState(
            playlistCount = 14,
            artistCount = 12_644,
            albumCount = 72_974,
            songCount = 399_091,
            genreCount = 48,
            starredCount = 321,
            musicFolderCount = 3,
        )
        val emptyOverview = LibraryOverviewState()

        assertEquals(
            "14",
            resolveLibraryCategoryCountLabel(
                category = LibraryCategoryKey.PLAYLISTS,
                counts = counts,
                overview = emptyOverview,
                realAlbumCount = 72_974,
                downloadedCount = 9,
                activeServer = onlineServer,
            ),
        )
        assertEquals(
            "12644",
            resolveLibraryCategoryCountLabel(
                category = LibraryCategoryKey.ARTISTS,
                counts = counts,
                overview = emptyOverview,
                realAlbumCount = 72_974,
                downloadedCount = 9,
                activeServer = onlineServer,
            ),
        )
        assertEquals(
            "72974",
            resolveLibraryCategoryCountLabel(
                category = LibraryCategoryKey.ALBUMS,
                counts = counts,
                overview = emptyOverview,
                realAlbumCount = 0,
                downloadedCount = 9,
                activeServer = onlineServer,
            ),
        )
        assertEquals(
            "399091",
            resolveLibraryCategoryCountLabel(
                category = LibraryCategoryKey.SONGS,
                counts = counts,
                overview = emptyOverview,
                realAlbumCount = 72_974,
                downloadedCount = 9,
                activeServer = onlineServer,
            ),
        )
        assertEquals(
            "48",
            resolveLibraryCategoryCountLabel(
                category = LibraryCategoryKey.GENRES,
                counts = counts,
                overview = emptyOverview,
                realAlbumCount = 72_974,
                downloadedCount = 9,
                activeServer = onlineServer,
            ),
        )
        assertEquals(
            "321",
            resolveLibraryCategoryCountLabel(
                category = LibraryCategoryKey.STARRED,
                counts = counts,
                overview = emptyOverview,
                realAlbumCount = 72_974,
                downloadedCount = 9,
                activeServer = onlineServer,
            ),
        )
        assertEquals(
            "3",
            resolveLibraryCategoryCountLabel(
                category = LibraryCategoryKey.MUSIC_FOLDERS,
                counts = counts,
                overview = emptyOverview,
                realAlbumCount = 72_974,
                downloadedCount = 9,
                activeServer = onlineServer,
            ),
        )
        assertEquals(
            "9",
            resolveLibraryCategoryCountLabel(
                category = LibraryCategoryKey.DOWNLOADS,
                counts = counts,
                overview = emptyOverview,
                realAlbumCount = 72_974,
                downloadedCount = 9,
                activeServer = onlineServer,
            ),
        )
        assertEquals(
            "1",
            resolveLibraryCategoryCountLabel(
                category = LibraryCategoryKey.MUSIC_FOLDERS,
                counts = counts,
                overview = emptyOverview,
                realAlbumCount = 0,
                downloadedCount = 0,
                activeServer = localServer,
            ),
        )
    }

    @Test
    fun shouldCollectFullLibraryOverviewExcludesAlbumsSongsGenresAndLocalFolders() {
        assertFalse(shouldCollectFullLibraryOverview(LibrarySubPage.ALL_ALBUMS, isLocalFolder = false))
        assertFalse(shouldCollectFullLibraryOverview(LibrarySubPage.GENRE_ALBUMS, isLocalFolder = false))
        assertFalse(shouldCollectFullLibraryOverview(LibrarySubPage.ALL_SONGS, isLocalFolder = false))
        assertFalse(shouldCollectFullLibraryOverview(LibrarySubPage.ALL_GENRES, isLocalFolder = false))
        assertFalse(shouldCollectFullLibraryOverview(LibrarySubPage.STARRED, isLocalFolder = false))
        assertFalse(shouldCollectFullLibraryOverview(LibrarySubPage.MUSIC_FOLDERS, isLocalFolder = true))

        assertTrue(shouldCollectFullLibraryOverview(LibrarySubPage.ALL_ARTISTS, isLocalFolder = false))
        assertTrue(shouldCollectFullLibraryOverview(LibrarySubPage.ALL_PLAYLISTS, isLocalFolder = false))
        assertTrue(shouldCollectFullLibraryOverview(LibrarySubPage.MUSIC_FOLDERS, isLocalFolder = false))
    }

    @Test
    fun buildPagedSongPlaybackWindowBoundsQueueSizeAndPreservesTappedTrack() {
        assertNull(buildPagedSongPlaybackWindow(emptyList(), targetIndex = 0))

        val small = List(25) { idx -> testSong("s-$idx") }
        val smallWindow = buildPagedSongPlaybackWindow(small, targetIndex = 12, maxWindowSize = 200)
        assertNotNull(smallWindow)
        assertEquals(25, smallWindow!!.songs.size)
        assertEquals(12, smallWindow.startIndex)
        assertEquals("s-12", smallWindow.songs[smallWindow.startIndex].id)

        val large = List(1_000) { idx -> testSong("s-$idx") }

        val topWindow = buildPagedSongPlaybackWindow(large, targetIndex = 0, maxWindowSize = 200)!!
        assertEquals(200, topWindow.songs.size)
        assertEquals(0, topWindow.startIndex)
        assertEquals("s-0", topWindow.songs[topWindow.startIndex].id)

        val midWindow = buildPagedSongPlaybackWindow(large, targetIndex = 500, maxWindowSize = 200)!!
        assertEquals(200, midWindow.songs.size)
        assertEquals("s-500", midWindow.songs[midWindow.startIndex].id)
        assertEquals("s-450", midWindow.songs.first().id)
        assertEquals("s-649", midWindow.songs.last().id)

        val tailWindow = buildPagedSongPlaybackWindow(large, targetIndex = 999, maxWindowSize = 200)!!
        assertEquals(200, tailWindow.songs.size)
        assertEquals(199, tailWindow.startIndex)
        assertEquals("s-999", tailWindow.songs[tailWindow.startIndex].id)
        assertEquals("s-800", tailWindow.songs.first().id)
    }

    @Test
    fun librarySongsAlphabetIndexOnlyEnablesForAlphabeticalSortsAndMapsHeaderOffsetSafely() {
        assertTrue(supportsLibrarySongsAlphabetIndex(LibrarySongSortOrder.TITLE_ASC))
        assertTrue(supportsLibrarySongsAlphabetIndex(LibrarySongSortOrder.ARTIST_ASC))
        assertFalse(supportsLibrarySongsAlphabetIndex(LibrarySongSortOrder.RECENTLY_ADDED))
        assertFalse(supportsLibrarySongsAlphabetIndex(LibrarySongSortOrder.RELEASE_YEAR_DESC))
        assertFalse(supportsLibrarySongsAlphabetIndex(LibrarySongSortOrder.DURATION_DESC))

        assertEquals(27, LibrarySongsIndexLabels.size)
        assertEquals("A", LibrarySongsIndexLabels.first())
        assertEquals("#", LibrarySongsIndexLabels.last())

        assertNull(resolveLibrarySongsListIndex(songOffset = 0, loadedItemCount = 0))
        assertEquals(1, resolveLibrarySongsListIndex(songOffset = 0, loadedItemCount = 400_000))
        assertEquals(182_432, resolveLibrarySongsListIndex(songOffset = 182_431, loadedItemCount = 400_000))
        assertEquals(400_000, resolveLibrarySongsListIndex(songOffset = 999_999, loadedItemCount = 400_000))
        assertEquals(1, resolveLibrarySongsListIndex(songOffset = -5, loadedItemCount = 50))
    }

    private fun testSong(id: String): Song = Song(
        id = id,
        serverId = onlineServer.id,
        title = "Track $id",
        displayArtist = "Artist",
    )
}
