package com.amplayer.navidrome.ui

import androidx.compose.foundation.lazy.LazyListState
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeShelfModelsTest {

    private val serverId = ServerId("srv-home")

    private fun sampleAlbum(
        id: String,
        title: String = "Album $id",
        artist: String = "Artist $id",
        genres: List<String> = emptyList(),
        year: Int? = null,
    ) = Album(
        id = id,
        serverId = serverId,
        title = title,
        displayArtist = artist,
        coverArtId = "al-$id",
        genres = kotlinx.collections.immutable.persistentListOf(*genres.toTypedArray()),
        year = year,
    )

    private fun samplePlaylist(
        id: String,
        name: String = "Playlist $id",
        owner: String? = null,
        comment: String? = null,
        songCount: Int = 0,
        coverArtId: String? = "pl-$id",
    ) = Playlist(
        id = id,
        serverId = serverId,
        name = name,
        owner = owner,
        comment = comment,
        songCount = songCount,
        coverArtId = coverArtId,
    )

    @Test
    fun `album shelf item preserves metadata and hero editorial overlay formatting`() {
        val rockAlbum = sampleAlbum(
            id = "a1",
            title = "Discovery",
            artist = "Daft Punk",
            genres = listOf("Electronic"),
            year = 2001,
        )
        val rockItem = HomeShelfItem.Album(rockAlbum)

        assertEquals("album:a1", rockItem.stableKey)
        assertEquals("a1", rockItem.id)
        assertEquals(serverId, rockItem.serverId)
        assertEquals("Discovery", rockItem.title)
        assertEquals("Daft Punk", rockItem.subtitle)
        assertEquals("ELECTRONIC", rockItem.eyebrow)

        val rockOverlay = rockItem.toHeroEditorialOverlay()
        assertEquals("ELECTRONIC", rockOverlay.genreLabel)
        assertEquals("Discovery", rockOverlay.title)
        assertEquals("Daft Punk", rockOverlay.subtitle)

        val untaggedAlbum = sampleAlbum(id = "a2", title = "Untitled", artist = "Unknown")
        val untaggedItem = HomeShelfItem.Album(untaggedAlbum)
        assertEquals(HomeShelfItem.DEFAULT_ALBUM_EYEBROW, untaggedItem.eyebrow)
        assertEquals("Unknown", untaggedItem.toHeroEditorialOverlay().subtitle)
    }

    @Test
    fun `playlist shelf item formats subtitle fallbacks and supports overrides`() {
        val ownedWithCount = HomeShelfItem.Playlist(
            samplePlaylist(id = "p1", name = "Night Drive", owner = "WeiloX", songCount = 24),
        )
        assertEquals("playlist:p1", ownedWithCount.stableKey)
        assertEquals("PLAYLIST", ownedWithCount.eyebrow)
        assertEquals("Night Drive", ownedWithCount.title)
        assertEquals("WeiloX · 24 Tracks", ownedWithCount.subtitle)
        assertEquals("WeiloX · 24 Tracks", ownedWithCount.toHeroEditorialOverlay().subtitle)

        val countOnly = HomeShelfItem.Playlist(
            samplePlaylist(id = "p2", name = "Chill Mix", songCount = 18),
        )
        assertEquals("18 Tracks", countOnly.subtitle)

        val ownerOnly = HomeShelfItem.Playlist(
            samplePlaylist(id = "p3", name = "Curated", owner = "Editorial"),
        )
        assertEquals("Editorial", ownerOnly.subtitle)

        val commentOnly = HomeShelfItem.Playlist(
            samplePlaylist(id = "p4", name = "Focus", comment = "Lo-fi study beats"),
        )
        assertEquals("Lo-fi study beats", commentOnly.subtitle)

        val barePlaylist = HomeShelfItem.Playlist(
            samplePlaylist(id = "p5", name = "Empty Mix"),
        )
        assertEquals("Playlist", barePlaylist.subtitle)

        val customOverride = HomeShelfItem.Playlist(
            playlist = samplePlaylist(id = "p6", name = "Hot 100", songCount = 100),
            eyebrow = "CHART",
            subtitleOverride = "本周热度飙升",
        )
        val overlay = customOverride.toHeroEditorialOverlay()
        assertEquals("CHART", overlay.genreLabel)
        assertEquals("Hot 100", overlay.title)
        assertEquals("本周热度飙升", overlay.subtitle)
    }

    @Test
    fun `hero item resolution prioritizes explicit mixed heroItems and preserves Subsonic and Local fallback chain`() {
        val newest = persistentListOf(
            sampleAlbum("n1"),
            sampleAlbum("n2"),
            sampleAlbum("n3"),
            sampleAlbum("n4"),
            sampleAlbum("n5"),
            sampleAlbum("n6"),
            sampleAlbum("n7"),
        )
        val heroAlbums = persistentListOf(sampleAlbum("h1"), sampleAlbum("h2"))
        val mixedHero = persistentListOf<HomeShelfItem>(
            HomeShelfItem.Playlist(samplePlaylist("pl1", name = "Top Picks", songCount = 30)),
            HomeShelfItem.Album(sampleAlbum("h1")),
        )

        // 1. Explicit mixed heroItems wins when populated
        val fromMixed = resolveListenNowHeroItems(
            listenNow = ListenNowSectionsState(heroAlbums = heroAlbums, heroItems = mixedHero),
            effectiveNewest = newest,
        )
        assertSame(mixedHero, fromMixed)
        assertTrue(fromMixed[0] is HomeShelfItem.Playlist)
        assertTrue(fromMixed[1] is HomeShelfItem.Album)

        // 2. Staged heroAlbums wins over newest fallback
        val fromHeroAlbums = resolveListenNowHeroItems(
            listenNow = ListenNowSectionsState(heroAlbums = heroAlbums),
            effectiveNewest = newest,
        )
        assertEquals(listOf("album:h1", "album:h2"), fromHeroAlbums.map { it.stableKey })

        // 3. Fallback caps effectiveNewest at HOME_HERO_LIMIT (6)
        val fromNewest = resolveListenNowHeroItems(
            listenNow = ListenNowSectionsState(),
            effectiveNewest = newest,
        )
        assertEquals(ListenNowLoader.HOME_HERO_LIMIT, fromNewest.size)
        assertEquals(
            listOf("album:n1", "album:n2", "album:n3", "album:n4", "album:n5", "album:n6"),
            fromNewest.map { it.stableKey },
        )
    }

    @Test
    fun `display section resolution preserves Subsonic and Local section order and appends custom playlist shelves`() {
        val recent = persistentListOf(sampleAlbum("r1"))
        val newest = persistentListOf(sampleAlbum("n1"))
        val frequent = persistentListOf(sampleAlbum("f1"))
        val starred = persistentListOf(sampleAlbum("s1"))
        val random = persistentListOf(sampleAlbum("x1"))
        val customPlaylists = HomeSectionSpec(
            id = "featured_playlists",
            title = "推荐歌单",
            items = listOf(
                samplePlaylist("pl-1", name = "Indie Mornings", songCount = 15),
                samplePlaylist("pl-2", name = "Acoustic Chill", songCount = 20),
            ).toHomePlaylistShelfItems(),
        )
        val emptyCustom = HomeSectionSpec(id = "empty_shelf", title = "Empty", items = persistentListOf())
        val duplicateIdCustom = HomeSectionSpec(
            id = ListenNowSectionIds.NEWEST,
            title = "Duplicate",
            items = persistentListOf(HomeShelfItem.Album(sampleAlbum("dup"))),
        )

        val state = ListenNowSectionsState(
            recentAlbums = recent,
            newestAlbums = newest,
            frequentAlbums = frequent,
            starredAlbums = starred,
            randomAlbums = random,
            customSections = persistentListOf(emptyCustom, customPlaylists, duplicateIdCustom),
        )

        val sections = resolveListenNowDisplaySections(
            listenNow = state,
            effectiveNewest = newest,
            favoritesTitle = "收藏",
        )

        assertEquals(
            listOf(
                "section_recent",
                "section_newest",
                "section_frequent",
                "section_starred",
                "section_random",
                "section_featured_playlists",
            ),
            sections.map { it.key },
        )
        val shelves = sections.filterIsInstance<ListenNowDisplaySection.Shelf>().map { it.spec }
        assertEquals(listOf("Recently Played", "Recently Added", "Heavy Rotation", "收藏", "Discover Random", "推荐歌单"), shelves.map { it.title })
        assertEquals(
            listOf("recent_album_", "album_card_", "frequent_album_", "starred_album_", "random_album_", "featured_playlists_"),
            shelves.map { it.testTagPrefix },
        )
        assertEquals(listOf("playlist:pl-1", "playlist:pl-2"), shelves.last().items.map { it.stableKey })
    }

    @Test
    fun `scroll states retain pre-seeded standard sections and lazily cache dynamic custom sections`() {
        val newest = LazyListState()
        val recent = LazyListState()
        val scrollStates = ListenNowScrollStates(
            initialSections = mapOf(
                ListenNowSectionIds.NEWEST to newest,
                ListenNowSectionIds.RECENT to recent,
            ),
        )

        assertSame(newest, scrollStates.newest)
        assertSame(newest, scrollStates.sectionState(ListenNowSectionIds.NEWEST))
        assertSame(recent, scrollStates.recent)
        assertSame(recent, scrollStates.sectionState(ListenNowSectionIds.RECENT))

        val pluginShelfA = scrollStates.sectionState("plugin_hot_playlists")
        val pluginShelfASecondLookup = scrollStates.sectionState("plugin_hot_playlists")
        val pluginShelfB = scrollStates.sectionState("plugin_charts")

        assertSame(pluginShelfA, pluginShelfASecondLookup)
        assertNotSame(pluginShelfA, pluginShelfB)
        assertNotSame(pluginShelfA, scrollStates.newest)
    }

    @Test
    fun `hero cards preserve plugin and Top Picks eyebrows verbatim`() {
        val pluginPlaylist = HomeShelfItem.Playlist(
            playlist = samplePlaylist("p-daily", name = "Private Radar", owner = "Curator", songCount = 25),
            eyebrow = "CURATED",
        )
        val topRatedAlbum = HomeShelfItem.Album(
            album = sampleAlbum("a-top", title = "Morning Echo", artist = "Artist A"),
            eyebrow = HomeShelfItem.EYEBROW_TOP_RATED,
        )
        val cleanPlaylist = HomeShelfItem.Playlist(
            playlist = samplePlaylist("p-clean", name = "Top Chart", songCount = 40),
            eyebrow = "CHART",
        )

        assertEquals("CURATED", pluginPlaylist.toHeroEditorialOverlay().genreLabel)
        assertEquals(HomeShelfItem.EYEBROW_TOP_RATED, topRatedAlbum.toHeroEditorialOverlay().genreLabel)
        assertEquals("CHART", cleanPlaylist.toHeroEditorialOverlay().genreLabel)

        val resolved = resolveListenNowHeroItems(
            listenNow = ListenNowSectionsState(
                heroItems = persistentListOf(pluginPlaylist, topRatedAlbum, cleanPlaylist),
            ),
            effectiveNewest = persistentListOf(),
        )
        assertEquals(listOf("CURATED", HomeShelfItem.EYEBROW_TOP_RATED, "CHART"), resolved.map { it.eyebrow })
    }

    @Test
    fun `home recently played shelf strictly emits parent containers without synthesizing albums or padding unplayed playlists`() {
        val recordedPlaylist = HomeShelfItem.Playlist(
            playlist = samplePlaylist("pl-rec", name = "Evening Mix", songCount = 20, coverArtId = "cov-pl-rec"),
            eyebrow = "",
        )
        val recordedAlbum = HomeShelfItem.Album(sampleAlbum("al-rec", title = "Recorded Album"))
        val recordedPodcast = HomeShelfItem.Podcast(
            podcast = Podcast(id = "pod-rec", title = "Tech Talk", host = "Host", coverArt = "cov-pod", serverId = serverId),
            serverId = serverId,
            eyebrow = "",
        )
        val looseSong = HomeShelfItem.SongItem(
            song = Song(
                id = "s-loose",
                serverId = serverId,
                title = "Loose Track",
                albumId = "al-from-song",
                albumTitle = "Should Not Synthesize",
                displayArtist = "Artist",
                coverArtId = "cov-song",
            ),
        )
        val looseArtist = HomeShelfItem.ArtistItem(Artist(id = "ar-1", serverId = serverId, name = "Artist"))
        val looseGenre = HomeShelfItem.GenreItem(Genre(name = "Rock", serverId = serverId), serverId = serverId)
        val serverRecentAlbum = sampleAlbum("al-srv", title = "Server Recent Album")

        // 1. Playing 1 playlist yields ONLY that 1 playlist card (never padded to 12)
        val singlePlaylistOnly = resolveEffectiveRecentShelfItems(
            recentRecordedItems = listOf(recordedPlaylist),
            listenNowRecentItems = emptyList(),
            listenNowRecentAlbums = emptyList(),
        )
        assertEquals(listOf("playlist:pl-rec"), singlePlaylistOnly.map { it.stableKey })

        // 2. Reverse-chronological [Podcast, Album, Playlist] + server recent album, filtering non-containers & duplicates
        val combined = buildHomeRecentlyPlayedShelfItems(
            recordedRecentItems = listOf(
                recordedPodcast,
                looseSong,
                recordedAlbum,
                looseArtist,
                recordedPlaylist,
                looseGenre,
                recordedAlbum,
            ),
            recentAlbums = listOf(sampleAlbum("al-rec"), serverRecentAlbum),
        )
        assertEquals(
            listOf(
                "podcast:pod-rec",
                "album:al-rec",
                "playlist:pl-rec",
                "album:al-srv",
            ),
            combined.map { it.stableKey },
        )
        assertTrue(
            combined.all {
                it is HomeShelfItem.Album || it is HomeShelfItem.Playlist || it is HomeShelfItem.Podcast
            },
        )

        // 3. Zero played containers -> empty list -> Recently Played section omitted gracefully
        val emptyRecent = resolveEffectiveRecentShelfItems(
            recentRecordedItems = emptyList(),
            listenNowRecentItems = emptyList(),
            listenNowRecentAlbums = emptyList(),
        )
        assertTrue(emptyRecent.isEmpty())
        val sectionsWhenEmpty = resolveListenNowDisplaySections(
            listenNow = ListenNowSectionsState(newestAlbums = persistentListOf(sampleAlbum("n1"))),
            effectiveNewest = persistentListOf(sampleAlbum("n1")),
            favoritesTitle = "Favorites",
            recentShelfItemsOverride = emptyRecent,
        )
        assertFalse(sectionsWhenEmpty.any { it.key == "section_recent" })
    }

    @Test
    fun `hero resolution deduplicates repeated covers and identical keys while preserving plugin heroItems order`() {
        val dupCoverFirst = sampleAlbum("a-dup-1").copy(coverArtId = "dup-art")
        val dupCoverSecond = sampleAlbum("a-dup-2").copy(coverArtId = "dup-art")
        val distinctAlbum = sampleAlbum("a-unique").copy(coverArtId = "unique-art")
        val noArtA = sampleAlbum("a-noart-1").copy(coverArtId = null)
        val noArtB = sampleAlbum("a-noart-2").copy(coverArtId = "")

        val resolved = resolveListenNowHeroItems(
            listenNow = ListenNowSectionsState(
                heroAlbums = persistentListOf(
                    dupCoverFirst,
                    dupCoverSecond,
                    distinctAlbum,
                    noArtA,
                    noArtB,
                ),
            ),
            effectiveNewest = persistentListOf(),
        )

        assertEquals(
            listOf("album:a-dup-1", "album:a-unique", "album:a-noart-1", "album:a-noart-2"),
            resolved.map { it.stableKey },
        )

        val pluginItems = persistentListOf<HomeShelfItem>(
            HomeShelfItem.Playlist(samplePlaylist("p1", name = "Daily Hot", coverArtId = "cov-p1"), eyebrow = "CHART"),
            HomeShelfItem.Album(sampleAlbum("a1").copy(coverArtId = "cov-a1")),
            HomeShelfItem.Playlist(samplePlaylist("p2", name = "Duplicate Cover", coverArtId = "cov-p1"), eyebrow = "MIX"),
        )
        val resolvedPlugin = resolveListenNowHeroItems(
            listenNow = ListenNowSectionsState(heroItems = pluginItems),
            effectiveNewest = persistentListOf(),
        )
        assertEquals(listOf("playlist:p1", "album:a1"), resolvedPlugin.map { it.stableKey })
    }

    @Test
    fun `album shelf item recognizes first-class tri-state album isExplicit with payload fallback`() {
        val explicitAlbum = sampleAlbum("a-exp").copy(isExplicit = true, sourcePayloadJson = null)
        assertTrue(HomeShelfItem.Album(explicitAlbum).isExplicit)

        val cleanAlbumWithLegacyPayload = sampleAlbum("a-clean").copy(
            isExplicit = false,
            sourcePayloadJson = """{"explicit":true}""",
        )
        assertFalse(HomeShelfItem.Album(cleanAlbumWithLegacyPayload).isExplicit)
        assertTrue(HomeShelfItem.Album(cleanAlbumWithLegacyPayload, explicitOverride = true).isExplicit)

        val unknownAlbumWithLegacyPayload = sampleAlbum("a-legacy").copy(
            isExplicit = null,
            sourcePayloadJson = """{"isExplicit":true}""",
        )
        assertTrue(HomeShelfItem.Album(unknownAlbumWithLegacyPayload).isExplicit)

        val unknownPlainAlbum = sampleAlbum("a-plain").copy(isExplicit = null, sourcePayloadJson = null)
        assertFalse(HomeShelfItem.Album(unknownPlainAlbum).isExplicit)
    }
}
