package com.amplayer.navidrome.ui.plugin

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginHomeShelfFeed
import com.amplayer.navidrome.core.source.PluginHomeShelfSection
import com.amplayer.navidrome.core.source.PluginShelfItem
import com.amplayer.navidrome.core.source.PluginUserPlaylistsPage
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.data.LibraryCategoryKey
import com.amplayer.navidrome.ui.HomeShelfItem
import com.amplayer.navidrome.ui.LibraryOverviewState
import com.amplayer.navidrome.ui.resolveLibraryCategoryCountLabel
import com.amplayer.navidrome.ui.resolveLibraryDisplayedCategories
import com.amplayer.navidrome.ui.shouldAutoScrollHeroToDailySlot
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginLibraryStateAndUiLogicTest {

    private val pluginServerId = ServerId("plugin:demo_stream")
    private val subsonicServerId = ServerId("subsonic_home")

    private fun demoPlaylist(id: String, name: String, songCount: Int = 10): Playlist = Playlist(
        id = id,
        serverId = pluginServerId,
        name = name,
        songCount = songCount,
        isReadOnly = true,
    )

    private fun demoSong(id: String, serverId: ServerId = pluginServerId, isStarred: Boolean = false): Song = Song(
        id = id,
        serverId = serverId,
        title = "Track $id",
        displayArtist = "Demo Artist",
        isStarred = isStarred,
    )

    private fun demoAlbum(id: String): Album = Album(
        id = id,
        serverId = pluginServerId,
        title = "Album $id",
        displayArtist = "Demo Artist",
    )

    private fun demoArtist(id: String, name: String): Artist = Artist(
        id = id,
        serverId = pluginServerId,
        name = name,
        albumCount = 3,
    )

    @Test
    fun `mergePlaylistsPage groups liked created subscribed and deduplicates across pages`() {
        val liked = demoPlaylist("pl_liked", "我喜欢的音乐", songCount = 42)
        val created1 = demoPlaylist("pl_c1", "自建歌单 1")
        val subscribed1 = demoPlaylist("pl_s1", "收藏歌单 1")
        val initial = PluginLibraryState(
            serverId = pluginServerId,
            isLoggedIn = true,
        )

        val page1 = initial.mergePlaylistsPage(
            PluginUserPlaylistsPage(
                likedPlaylist = liked,
                created = persistentListOf(liked, created1, created1),
                subscribed = persistentListOf(liked, created1, subscribed1),
                page = 1,
                isEnd = false,
            ),
        )

        assertEquals(liked, page1.likedPlaylist)
        assertEquals(listOf("pl_c1"), page1.createdPlaylists.map { it.id })
        assertEquals(listOf("pl_s1"), page1.subscribedPlaylists.map { it.id })
        assertEquals(3, page1.totalPlaylistCount)
        assertFalse(page1.playlistsEnd)
        assertTrue(page1.isPlaylistOwned("pl_liked"))
        assertTrue(page1.isPlaylistOwned("pl_c1"))
        assertFalse(page1.isPlaylistOwned("pl_s1"))
        assertTrue(page1.isPlaylistSubscribed("pl_s1"))

        val created2 = demoPlaylist("pl_c2", "自建歌单 2")
        val subscribed2 = demoPlaylist("pl_s2", "收藏歌单 2")
        val page2 = page1.mergePlaylistsPage(
            PluginUserPlaylistsPage(
                likedPlaylist = null,
                created = persistentListOf(created1, created2),
                subscribed = persistentListOf(created2, subscribed1, subscribed2),
                page = 2,
                isEnd = true,
            ),
        )

        assertEquals(liked, page2.likedPlaylist)
        assertEquals(listOf("pl_c1", "pl_c2"), page2.createdPlaylists.map { it.id })
        assertEquals(listOf("pl_s1", "pl_s2"), page2.subscribedPlaylists.map { it.id })
        assertEquals(5, page2.totalPlaylistCount)
        assertTrue(page2.playlistsEnd)
    }

    @Test
    fun `optimistic song like album save artist follow and playlist mutations update and revert cleanly`() {
        val song1 = demoSong("s1")
        val song2 = demoSong("s2")
        val album1 = demoAlbum("al1")
        val artist1 = demoArtist("ar1", "Beta")
        val artist2 = demoArtist("ar2", "Alpha")
        val plSub = demoPlaylist("pl_s1", "Subscribed")
        val plCreated = demoPlaylist("pl_new", "Created")

        val base = PluginLibraryState(
            serverId = pluginServerId,
            isLoggedIn = true,
            capabilities = SourceCapabilities(supportsPlaylistEditTracks = true),
        ).mergeLikedSongsPage(
            PluginCatalogPage(items = persistentListOf(song1), page = 1, isEnd = true),
        )

        val afterLike = base.withSongLikedOptimistic(song2, liked = true)
        assertTrue(afterLike.isSongLiked("s2"))
        assertEquals(listOf("s2", "s1"), afterLike.likedSongs.map { it.id })

        val afterUnlike = afterLike.withSongLikedOptimistic(song2, liked = false)
        assertFalse(afterUnlike.isSongLiked("s2"))
        assertEquals(listOf("s1"), afterUnlike.likedSongs.map { it.id })

        val afterAlbum = afterUnlike.withAlbumSavedOptimistic(album1, saved = true)
        assertTrue(afterAlbum.isAlbumSaved("al1"))
        assertTrue(afterAlbum.savedAlbums.first().isStarred)
        assertFalse(afterAlbum.withAlbumSavedOptimistic(album1, saved = false).isAlbumSaved("al1"))

        val afterArtists = afterAlbum
            .withArtistFollowedOptimistic(artist1, saved = true)
            .withArtistFollowedOptimistic(artist2, saved = true)
        assertEquals(listOf("Alpha", "Beta"), afterArtists.sortedFollowedArtists.map { it.name })
        assertEquals(0, afterArtists.followedArtistLetterMap['A'])
        assertEquals(1, afterArtists.followedArtistLetterMap['B'])

        val afterSub = afterArtists.withPlaylistSubscribedOptimistic(plSub, saved = true)
        assertTrue(afterSub.isPlaylistSubscribed("pl_s1"))
        val afterUnsub = afterSub.withPlaylistSubscribedOptimistic(plSub, saved = false)
        assertFalse(afterUnsub.isPlaylistSubscribed("pl_s1"))

        val afterCreate = afterUnsub.withCreatedPlaylistAdded(plCreated)
        assertEquals(listOf("pl_new"), afterCreate.createdPlaylists.map { it.id })
        assertFalse(afterCreate.createdPlaylists.first().isReadOnly)
        assertTrue(afterCreate.withCreatedPlaylistRemoved("pl_new").createdPlaylists.isEmpty())
    }

    @Test
    fun `withPluginLikedOverlay updates only plugin tracks and avoids copies when unchanged`() {
        val pluginTrack1 = demoSong("s1", serverId = pluginServerId, isStarred = false)
        val pluginTrack2 = demoSong("s2", serverId = pluginServerId, isStarred = true)
        val subsonicTrack = demoSong("s1", serverId = subsonicServerId, isStarred = false)
        val list = persistentListOf(pluginTrack1, pluginTrack2, subsonicTrack)

        val overlaid = list.withPluginLikedOverlay(setOf("s1"))
        assertTrue(overlaid[0].isStarred)
        assertFalse(overlaid[1].isStarred)
        assertFalse(overlaid[2].isStarred)

        val unchanged = overlaid.withPluginLikedOverlay(setOf("s1"))
        assertSame(overlaid, unchanged)
    }

    @Test
    fun `resolveLibraryDisplayedCategories hides genres and music folders for plugin sources`() {
        val order = LibraryCategoryKey.DefaultOrder.toList()

        val pluginBrowse = resolveLibraryDisplayedCategories(
            normalizedOrder = order,
            workingOrder = order,
            pendingCommittedOrder = null,
            hiddenCategories = emptySet(),
            editMode = false,
            showDownloads = true,
            isPluginSource = true,
        )
        assertFalse(LibraryCategoryKey.GENRES in pluginBrowse)
        assertFalse(LibraryCategoryKey.MUSIC_FOLDERS in pluginBrowse)
        assertTrue(LibraryCategoryKey.PLAYLISTS in pluginBrowse)
        assertTrue(LibraryCategoryKey.ALBUMS in pluginBrowse)
        assertTrue(LibraryCategoryKey.ARTISTS in pluginBrowse)
        assertTrue(LibraryCategoryKey.SONGS in pluginBrowse)

        val pluginEdit = resolveLibraryDisplayedCategories(
            normalizedOrder = order,
            workingOrder = order,
            pendingCommittedOrder = null,
            hiddenCategories = setOf(LibraryCategoryKey.STARRED),
            editMode = true,
            showDownloads = true,
            isPluginSource = true,
        )
        assertFalse(LibraryCategoryKey.GENRES in pluginEdit)
        assertFalse(LibraryCategoryKey.MUSIC_FOLDERS in pluginEdit)
        assertTrue(LibraryCategoryKey.STARRED in pluginEdit)
    }

    @Test
    fun `resolveLibraryCategoryCountLabel uses in-memory PluginLibraryState counts for plugin source`() {
        val pluginServer = ServerConfig(
            id = pluginServerId,
            name = "Demo Plugin",
            primaryUrl = "plugin://demo_stream",
            username = "",
            kind = ServerKind.PLUGIN,
        )
        val state = PluginLibraryState(
            serverId = pluginServerId,
            isLoggedIn = true,
            likedPlaylist = demoPlaylist("pl_liked", "我喜欢的音乐", songCount = 12),
            createdPlaylists = persistentListOf(demoPlaylist("pl_c1", "自建 1")),
            subscribedPlaylists = persistentListOf(demoPlaylist("pl_s1", "收藏 1"), demoPlaylist("pl_s2", "收藏 2")),
            savedAlbums = persistentListOf(demoAlbum("al1"), demoAlbum("al2")),
            followedArtists = persistentListOf(demoArtist("ar1", "Artist 1")),
        )

        assertEquals(
            "4",
            resolveLibraryCategoryCountLabel(
                category = LibraryCategoryKey.PLAYLISTS,
                counts = null,
                overview = LibraryOverviewState(),
                realAlbumCount = 99,
                downloadedCount = 5,
                activeServer = pluginServer,
                pluginLibrary = state,
            ),
        )
        assertEquals(
            "2",
            resolveLibraryCategoryCountLabel(
                category = LibraryCategoryKey.ALBUMS,
                counts = null,
                overview = LibraryOverviewState(),
                realAlbumCount = 99,
                downloadedCount = 5,
                activeServer = pluginServer,
                pluginLibrary = state,
            ),
        )
        assertEquals(
            "1",
            resolveLibraryCategoryCountLabel(
                category = LibraryCategoryKey.ARTISTS,
                counts = null,
                overview = LibraryOverviewState(),
                realAlbumCount = 0,
                downloadedCount = 5,
                activeServer = pluginServer,
                pluginLibrary = state,
            ),
        )
        assertEquals(
            "12",
            resolveLibraryCategoryCountLabel(
                category = LibraryCategoryKey.SONGS,
                counts = null,
                overview = LibraryOverviewState(),
                realAlbumCount = 0,
                downloadedCount = 5,
                activeServer = pluginServer,
                pluginLibrary = state,
            ),
        )
        assertEquals(
            "15",
            resolveLibraryCategoryCountLabel(
                category = LibraryCategoryKey.STARRED,
                counts = null,
                overview = LibraryOverviewState(),
                realAlbumCount = 0,
                downloadedCount = 5,
                activeServer = pluginServer,
                pluginLibrary = state,
            ),
        )
        assertEquals(
            "",
            resolveLibraryCategoryCountLabel(
                category = LibraryCategoryKey.GENRES,
                counts = null,
                overview = LibraryOverviewState(),
                realAlbumCount = 0,
                downloadedCount = 5,
                activeServer = pluginServer,
                pluginLibrary = state,
            ),
        )
    }

    @Test
    fun `PluginHomeShelfFeed toListenNowSectionsState deduplicates daily recommend playlists`() {
        val dailyPl1 = demoPlaylist("dp1", "Daily Sheet 1")
        val dailyPl2 = demoPlaylist("dp2", "Daily Sheet 2")
        val publicPl = demoPlaylist("pub1", "Public Sheet")

        val feed = PluginHomeShelfFeed(
            heroItems = persistentListOf(PluginShelfItem.PlaylistItem(dailyPl1, eyebrow = "每日推荐")),
            sections = persistentListOf(
                PluginHomeShelfSection(
                    id = "plugin_daily_playlists",
                    title = "每日推荐歌单",
                    items = persistentListOf(
                        PluginShelfItem.PlaylistItem(dailyPl1),
                        PluginShelfItem.PlaylistItem(dailyPl2),
                    ),
                ),
                PluginHomeShelfSection(
                    id = "public",
                    title = "推荐歌单",
                    items = persistentListOf(PluginShelfItem.PlaylistItem(publicPl)),
                ),
            ),
            dailyRecommendPlaylists = persistentListOf(dailyPl1, dailyPl2),
        )

        val sections = feed.toListenNowSectionsState()
        val heroPlaylistIds = sections.heroItems.mapNotNull { (it as? HomeShelfItem.Playlist)?.playlist?.id }
        assertEquals(listOf("dp2", "dp1"), heroPlaylistIds)
        assertEquals(2, sections.customSections.size)
        assertEquals("plugin_daily_playlists", sections.customSections.first().id)
    }

    @Test
    fun `shouldAutoScrollHeroToDailySlot snaps only when hero is anchored at leading edge`() {
        assertTrue(shouldAutoScrollHeroToDailySlot(firstVisibleItemIndex = 0, firstVisibleItemScrollOffset = 0))
        assertTrue(shouldAutoScrollHeroToDailySlot(firstVisibleItemIndex = 1, firstVisibleItemScrollOffset = 0))
        assertFalse(shouldAutoScrollHeroToDailySlot(firstVisibleItemIndex = 1, firstVisibleItemScrollOffset = 24))
        assertFalse(shouldAutoScrollHeroToDailySlot(firstVisibleItemIndex = 2, firstVisibleItemScrollOffset = 0))
    }
}
