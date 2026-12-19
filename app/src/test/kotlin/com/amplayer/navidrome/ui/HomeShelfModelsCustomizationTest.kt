package com.amplayer.navidrome.ui

import com.amplayer.navidrome.core.database.recommendations.DailyRecommendationStore
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.data.HomeSectionKey
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeShelfModelsCustomizationTest {

    private val serverId = ServerId("srv-custom")

    private fun album(id: String, genres: List<String> = emptyList()) = Album(
        id = id,
        serverId = serverId,
        title = "Album $id",
        displayArtist = "Artist $id",
        coverArtId = "cov-$id",
        genres = kotlinx.collections.immutable.persistentListOf(*genres.toTypedArray()),
    )

    private fun song(id: String) = Song(
        id = id,
        serverId = serverId,
        title = "Song $id",
        displayArtist = "Artist $id",
        coverArtId = "cov-song-$id",
    )

    private fun artist(id: String, coverArtId: String? = "ar-$id") = Artist(
        id = id,
        serverId = serverId,
        name = "Artist $id",
        coverArtId = coverArtId,
        albumCount = 3,
    )

    private fun playlist(id: String, name: String) = Playlist(
        id = id,
        serverId = serverId,
        name = name,
        songCount = 12,
        coverArtId = "pl-$id",
    )

    @Test
    fun `custom home section order and opt-in sections render in exact user order with system playlists filtered`() {
        val state = ListenNowSectionsState(
            recentAlbums = persistentListOf(album("r1")),
            newestAlbums = persistentListOf(album("n1", genres = listOf("Jazz"))),
            frequentAlbums = persistentListOf(album("f1")),
            starredAlbums = persistentListOf(album("s1")),
            randomAlbums = persistentListOf(album("x1")),
            randomSongs = persistentListOf(song("rs1")),
            randomArtists = persistentListOf(artist("ra1")),
            artistRadioSeeds = persistentListOf(artist("rad1")),
        )
        val playlists = persistentListOf(
            playlist("p-sys-1", DailyRecommendationStore.DAILY_RECO_PLAYLIST_NAME),
            playlist("p-sys-2", DailyRecommendationStore.DAILY_RECO_DISLIKE_PLAYLIST_NAME),
            playlist("p-user", "Morning Coffee"),
        )
        val genres = persistentListOf(
            Genre(serverId = serverId, name = "Rock", albumCount = 5, songCount = 40),
            Genre(serverId = serverId, name = "Jazz", albumCount = 2, songCount = 14),
        )
        val starredSongs = persistentListOf(song("star1"))

        val customOrder = listOf(
            HomeSectionKey.ARTIST_RADIO,
            HomeSectionKey.GENRES,
            HomeSectionKey.PLAYLISTS,
            HomeSectionKey.STARRED_SONGS,
            HomeSectionKey.RANDOM_SONGS,
            HomeSectionKey.RANDOM_ARTISTS,
            HomeSectionKey.NEWEST,
        )
        val hidden = setOf(
            HomeSectionKey.RECENT,
            HomeSectionKey.FREQUENT,
            HomeSectionKey.STARRED_ALBUMS,
            HomeSectionKey.RANDOM_ALBUMS,
        )

        val sections = resolveListenNowDisplaySections(
            listenNow = state,
            effectiveNewest = state.newestAlbums,
            favoritesTitle = "Favorites",
            sectionOrder = customOrder,
            hiddenSections = hidden,
            applySectionCustomization = true,
            playlists = playlists,
            genres = genres,
            genreCoverArtIds = mapOf("rock" to "rock-cover-id"),
            starredSongs = starredSongs,
            activeServerId = serverId,
        )

        val shelves = sections.filterIsInstance<ListenNowDisplaySection.Shelf>().map { it.spec }
        assertEquals(
            listOf(
                ListenNowSectionIds.ARTIST_RADIO,
                ListenNowSectionIds.GENRES,
                ListenNowSectionIds.PLAYLISTS,
                ListenNowSectionIds.STARRED_SONGS,
                ListenNowSectionIds.RANDOM_SONGS,
                ListenNowSectionIds.RANDOM_ARTISTS,
                ListenNowSectionIds.NEWEST,
            ),
            shelves.map { it.id },
        )

        // System daily recommendation playlists must never leak into the Playlists Home shelf
        val playlistsShelf = shelves.first { it.id == ListenNowSectionIds.PLAYLISTS }
        assertEquals(listOf("playlist:p-user"), playlistsShelf.items.map { it.stableKey })

        // Genre covers come from v2.0.56 genreCoverArtIds first, then genuinely genre-matched albums
        val genresShelf = shelves.first { it.id == ListenNowSectionIds.GENRES }
        val genreItems = genresShelf.items.filterIsInstance<HomeShelfItem.GenreItem>()
        assertEquals(2, genreItems.size)
        assertEquals("rock-cover-id", genreItems[0].coverArtId)
        assertEquals("cov-n1", genreItems[1].coverArtId)

        // Artist Radio emits ArtistRadioItem cards
        val radioShelf = shelves.first { it.id == ListenNowSectionIds.ARTIST_RADIO }
        assertTrue(radioShelf.items.single() is HomeShelfItem.ArtistRadioItem)
    }

    @Test
    fun `plugin home layout ignores Subsonic Home section customization`() {
        val pluginShelf = HomeSectionSpec(
            id = "plugin_trending",
            title = "Trending",
            items = persistentListOf(HomeShelfItem.Album(album("p1"))),
        )
        val sections = resolveListenNowDisplaySections(
            listenNow = ListenNowSectionsState(
                newestAlbums = persistentListOf(album("n1")),
                customSections = persistentListOf(pluginShelf),
            ),
            effectiveNewest = persistentListOf(album("n1")),
            favoritesTitle = "Favorites",
            sectionOrder = listOf(HomeSectionKey.GENRES),
            hiddenSections = HomeSectionKey.entries.toSet(),
            applySectionCustomization = false,
        )

        assertEquals(
            listOf("section_newest", "section_plugin_trending"),
            sections.map { it.key },
        )
    }
}
