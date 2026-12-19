package com.amplayer.navidrome.ui

import androidx.compose.foundation.lazy.LazyListState
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Playlist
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
        assertEquals("Daft Punk · 2001", rockOverlay.subtitle)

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
        val recommended = persistentListOf(sampleAlbum("rec1"))
        val mixedHero = persistentListOf<HomeShelfItem>(
            HomeShelfItem.Playlist(samplePlaylist("pl1", name = "Top Picks", songCount = 30)),
            HomeShelfItem.Album(sampleAlbum("h1")),
        )

        // 1. Explicit mixed heroItems wins when populated
        val fromMixed = resolveListenNowHeroItems(
            listenNow = ListenNowSectionsState(heroAlbums = heroAlbums, heroItems = mixedHero),
            effectiveNewest = newest,
            recommendedHeroAlbums = recommended,
        )
        assertSame(mixedHero, fromMixed)
        assertTrue(fromMixed[0] is HomeShelfItem.Playlist)
        assertTrue(fromMixed[1] is HomeShelfItem.Album)

        // 2. Personalized recommendedHeroAlbums wins over heroAlbums when heroItems is empty
        val fromRecommended = resolveListenNowHeroItems(
            listenNow = ListenNowSectionsState(heroAlbums = heroAlbums),
            effectiveNewest = newest,
            recommendedHeroAlbums = recommended,
        )
        assertEquals(listOf("album:rec1"), fromRecommended.map { it.stableKey })

        // 3. Staged heroAlbums wins over newest fallback
        val fromHeroAlbums = resolveListenNowHeroItems(
            listenNow = ListenNowSectionsState(heroAlbums = heroAlbums),
            effectiveNewest = newest,
        )
        assertEquals(listOf("album:h1", "album:h2"), fromHeroAlbums.map { it.stableKey })

        // 4. Fallback caps effectiveNewest at HOME_HERO_LIMIT (6)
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
    fun `hero cards in slots 1 to N never display daily recommendation eyebrow or badge`() {
        assertTrue(isDailyRecommendationHeroLabel("每日推荐"))
        assertTrue(isDailyRecommendationHeroLabel("  官方日推  "))
        assertTrue(isDailyRecommendationHeroLabel("Daily Recommendations"))
        assertFalse(isDailyRecommendationHeroLabel("PLAYLIST"))
        assertFalse(isDailyRecommendationHeroLabel("电子"))

        val taintedPlaylist = HomeShelfItem.Playlist(
            playlist = samplePlaylist("p-daily", name = "Private Radar", owner = "Curator", songCount = 25),
            eyebrow = "每日推荐",
        )
        val taintedAlbum = HomeShelfItem.Album(
            album = sampleAlbum("a-daily", title = "Morning Echo", artist = "Artist A"),
            eyebrow = "官方日推",
        )
        val cleanPlaylist = HomeShelfItem.Playlist(
            playlist = samplePlaylist("p-clean", name = "Top Chart", songCount = 40),
            eyebrow = "CHART",
        )

        assertEquals("", taintedPlaylist.toHeroEditorialOverlay().genreLabel)
        assertEquals("", taintedAlbum.toHeroEditorialOverlay().genreLabel)
        assertEquals("CHART", cleanPlaylist.toHeroEditorialOverlay().genreLabel)

        val resolved = resolveListenNowHeroItems(
            listenNow = ListenNowSectionsState(
                heroItems = persistentListOf(taintedPlaylist, taintedAlbum, cleanPlaylist),
            ),
            effectiveNewest = persistentListOf(),
        )
        assertEquals(listOf("", "", "CHART"), resolved.map { it.eyebrow })
        assertTrue(resolved.none { isDailyRecommendationHeroLabel(it.eyebrow) })
    }

    @Test
    fun `home recently played shelf strictly emits deduplicated album and playlist items with zero bare songs`() {
        fun sampleSong(
            id: String,
            albumId: String?,
            albumTitle: String?,
            coverArtId: String?,
        ) = Song(
            id = id,
            serverId = serverId,
            title = "Track $id",
            albumId = albumId,
            albumTitle = albumTitle,
            displayArtist = "Artist $id",
            coverArtId = coverArtId,
        )

        val recordedPlaylist = HomeShelfItem.Playlist(
            playlist = samplePlaylist("pl-rec", name = "Evening Mix", songCount = 20, coverArtId = "cov-pl-rec"),
            eyebrow = "",
        )
        val recordedAlbum = HomeShelfItem.Album(sampleAlbum("al-rec", title = "Recorded Album"))
        val serverRecentAlbum = sampleAlbum("al-srv", title = "Server Recent Album")

        val synthesized = synthesizeRecentAlbumsFromSongs(
            songs = listOf(
                sampleSong("s1", albumId = "al-song-1", albumTitle = "Synthesized One", coverArtId = "cov-1"),
                // Duplicate albumId should be deduplicated
                sampleSong("s2", albumId = "al-song-1", albumTitle = "Synthesized One", coverArtId = "cov-1"),
                // Missing albumId -> must be skipped (never emit loose song)
                sampleSong("s3", albumId = null, albumTitle = "Loose Single", coverArtId = "cov-3"),
                // Missing artwork -> must be skipped
                sampleSong("s4", albumId = "al-no-art", albumTitle = "No Artwork", coverArtId = "   "),
                // Missing album title -> must be skipped
                sampleSong("s5", albumId = "al-no-title", albumTitle = "", coverArtId = "cov-5"),
                sampleSong("s6", albumId = "al-song-2", albumTitle = "Synthesized Two", coverArtId = "cov-6"),
            ),
        )
        assertEquals(listOf("album:al-song-1", "album:al-song-2"), synthesized.map { it.stableKey })

        val accountPlaylistNoArt = samplePlaylist("pl-acct-1", name = "No Cover", coverArtId = null)
        val accountPlaylistWithArt = samplePlaylist("pl-acct-2", name = "Subscribed Mix", coverArtId = "cov-acct-2")
        val duplicateRecordedPlaylist = samplePlaylist("pl-rec", name = "Evening Mix", coverArtId = "cov-pl-rec")

        val combined = buildHomeRecentlyPlayedShelfItems(
            recordedRecentItems = listOf(recordedPlaylist, recordedAlbum),
            recentAlbums = listOf(sampleAlbum("al-rec"), serverRecentAlbum),
            recentSongs = listOf(
                sampleSong("s1", albumId = "al-srv", albumTitle = "Server Recent Album", coverArtId = "cov-srv"),
                sampleSong("s2", albumId = "al-song-1", albumTitle = "Synthesized One", coverArtId = "cov-1"),
                sampleSong("s3", albumId = null, albumTitle = "Loose Song", coverArtId = "cov-loose"),
            ),
            accountPlaylists = listOf(duplicateRecordedPlaylist, accountPlaylistNoArt, accountPlaylistWithArt),
        )

        assertEquals(
            listOf(
                "playlist:pl-rec",
                "album:al-rec",
                "album:al-srv",
                "album:al-song-1",
                "playlist:pl-acct-2",
                "playlist:pl-acct-1",
            ),
            combined.map { it.stableKey },
        )
        assertTrue(combined.all { it is HomeShelfItem.Album || it is HomeShelfItem.Playlist })
    }

    @Test
    fun `hero resolution excludes Slot 0 lead album by albumId and backfills from extra candidates`() {
        val recommended = persistentListOf(
            sampleAlbum("r1"),
            sampleAlbum("r2"),
            sampleAlbum("r3"),
            sampleAlbum("r4"),
            sampleAlbum("r5"),
            sampleAlbum("r6"),
            sampleAlbum("r7"),
            sampleAlbum("r8"),
            sampleAlbum("r9"),
            sampleAlbum("r10"),
        )

        val resolved = resolveListenNowHeroItems(
            listenNow = ListenNowSectionsState(),
            effectiveNewest = persistentListOf(),
            recommendedHeroAlbums = recommended,
            excludedLeadAlbumId = "r1",
            excludedLeadCoverArtId = "al-r1",
        )

        assertEquals(8, resolved.size)
        assertEquals(
            listOf("album:r2", "album:r3", "album:r4", "album:r5", "album:r6", "album:r7", "album:r8", "album:r9"),
            resolved.map { it.stableKey },
        )
    }

    @Test
    fun `hero resolution excludes different album sharing Slot 0 coverArtId and deduplicates repeated covers`() {
        val sharedCoverWithLead = sampleAlbum("a-other").copy(coverArtId = "shared-lead-art")
        val dupCoverFirst = sampleAlbum("a-dup-1").copy(coverArtId = "dup-art")
        val dupCoverSecond = sampleAlbum("a-dup-2").copy(coverArtId = "dup-art")
        val distinctAlbum = sampleAlbum("a-unique").copy(coverArtId = "unique-art")
        val noArtA = sampleAlbum("a-noart-1").copy(coverArtId = null)
        val noArtB = sampleAlbum("a-noart-2").copy(coverArtId = "")

        val resolved = resolveListenNowHeroItems(
            listenNow = ListenNowSectionsState(),
            effectiveNewest = persistentListOf(),
            recommendedHeroAlbums = persistentListOf(
                sharedCoverWithLead,
                dupCoverFirst,
                dupCoverSecond,
                distinctAlbum,
                noArtA,
                noArtB,
            ),
            excludedLeadAlbumId = "lead-different-id",
            excludedLeadCoverArtId = "shared-lead-art",
        )

        assertEquals(
            listOf("album:a-dup-1", "album:a-unique", "album:a-noart-1", "album:a-noart-2"),
            resolved.map { it.stableKey },
        )
    }

    @Test
    fun `hero resolution falls back safely when excluding Slot 0 lead empties a single-album library`() {
        val onlyAlbum = sampleAlbum("only-1")

        val resolved = resolveListenNowHeroItems(
            listenNow = ListenNowSectionsState(),
            effectiveNewest = persistentListOf(onlyAlbum),
            recommendedHeroAlbums = persistentListOf(onlyAlbum),
            excludedLeadAlbumId = "only-1",
            excludedLeadCoverArtId = "al-only-1",
        )

        assertEquals(listOf("album:only-1"), resolved.map { it.stableKey })
    }

    @Test
    fun `hero resolution keeps plugin heroItems intact when no daily rec Slot 0 is present`() {
        val pluginItems = persistentListOf<HomeShelfItem>(
            HomeShelfItem.Playlist(samplePlaylist("p1", name = "Daily Hot", coverArtId = "cov-p1"), eyebrow = "CHART"),
            HomeShelfItem.Album(sampleAlbum("a1").copy(coverArtId = "cov-a1")),
            HomeShelfItem.Playlist(samplePlaylist("p2", name = "Duplicate Cover", coverArtId = "cov-p1"), eyebrow = "MIX"),
        )

        val resolved = resolveListenNowHeroItems(
            listenNow = ListenNowSectionsState(heroItems = pluginItems),
            effectiveNewest = persistentListOf(),
            excludedLeadAlbumId = null,
            excludedLeadCoverArtId = null,
        )

        // Slot 0 exclusion is inactive, so p1 & a1 remain while duplicate cover p2 is removed
        assertEquals(listOf("playlist:p1", "album:a1"), resolved.map { it.stableKey })
    }
}
