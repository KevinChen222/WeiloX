package com.amplayer.navidrome.ui

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.ui.home.resolveHomeSectionSeeAllSubPage
import com.amplayer.navidrome.ui.plugin.PluginLibraryState
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeSectionDeduplicationTest {

    private val serverId = ServerId.forPluginInstance("weilox.navidrome", "home")

    private fun album(id: String, title: String = "Album $id") = Album(
        id = id,
        serverId = serverId,
        title = title,
        displayArtist = "Artist $id",
    )

    private fun playlist(id: String, name: String = "Playlist $id") = Playlist(
        id = id,
        serverId = serverId,
        name = name,
        songCount = 10,
    )

    @Test
    fun `merges host recently played shelf with navidrome recent custom section without rendering duplicates`() {
        val hostPlaylist = HomeShelfItem.Playlist(playlist("pl-host", "Host Mix"))
        val sharedAlbum = HomeShelfItem.Album(album("al-shared", "Shared Album"))
        val remoteOnlyAlbum = HomeShelfItem.Album(album("al-remote", "Remote Album"))
        val newestAlbum = HomeShelfItem.Album(album("al-newest", "Newest Album"))

        val state = ListenNowSectionsState(
            recentItems = persistentListOf(hostPlaylist, sharedAlbum),
            customSections = persistentListOf(
                HomeSectionSpec(
                    id = "navidrome_recent",
                    title = "Recently Played",
                    items = persistentListOf(sharedAlbum, remoteOnlyAlbum),
                ),
                HomeSectionSpec(
                    id = "navidrome_newest",
                    title = "Recently Added",
                    items = persistentListOf(newestAlbum),
                ),
            ),
        )

        val sections = resolveListenNowDisplaySections(
            listenNow = state,
            effectiveNewest = persistentListOf(),
            favoritesTitle = "Favorites",
            recentTitle = "Recently Played",
        )

        val shelves = sections.filterIsInstance<ListenNowDisplaySection.Shelf>().map { it.spec }
        assertEquals(listOf(ListenNowSectionIds.RECENT, "navidrome_newest"), shelves.map { it.id })
        assertEquals(listOf("Recently Played", "Recently Added"), shelves.map { it.title })
        assertEquals(
            listOf("playlist:pl-host", "album:al-shared", "album:al-remote"),
            shelves.first().items.map { it.stableKey },
        )
    }

    @Test
    fun `empty host recent preserves navidrome recent shelf once without duplication`() {
        val remoteAlbum = HomeShelfItem.Album(album("al-1", "Remote Recent"))
        val frequentAlbum = HomeShelfItem.Album(album("al-2", "Heavy Rotation"))

        val state = ListenNowSectionsState(
            customSections = persistentListOf(
                HomeSectionSpec(
                    id = "navidrome_recent",
                    title = "Recently Played",
                    items = persistentListOf(remoteAlbum),
                ),
                HomeSectionSpec(
                    id = "navidrome_frequent",
                    title = "Most Played",
                    items = persistentListOf(frequentAlbum),
                ),
            ),
        )

        val sections = resolveListenNowDisplaySections(
            listenNow = state,
            effectiveNewest = persistentListOf(),
            favoritesTitle = "Favorites",
            recentTitle = "Recently Played",
            applySectionCustomization = false,
        )

        val shelves = sections.filterIsInstance<ListenNowDisplaySection.Shelf>().map { it.spec }
        assertEquals(listOf("navidrome_recent", "navidrome_frequent"), shelves.map { it.id })
        assertEquals(1, shelves.count { it.title == "Recently Played" })
        assertEquals(listOf("album:al-1"), shelves.first().items.map { it.stableKey })
    }

    @Test
    fun `explicit plugin section order referencing navidrome_recent preserves position after deduplication`() {
        val hostAlbum = HomeShelfItem.Album(album("al-host"))
        val newestAlbum = HomeShelfItem.Album(album("al-new"))
        val remoteAlbum = HomeShelfItem.Album(album("al-remote"))

        val state = ListenNowSectionsState(
            recentItems = persistentListOf(hostAlbum),
            customSections = persistentListOf(
                HomeSectionSpec(
                    id = "navidrome_newest",
                    title = "Recently Added",
                    items = persistentListOf(newestAlbum),
                ),
                HomeSectionSpec(
                    id = "navidrome_recent",
                    title = "Recently Played",
                    items = persistentListOf(remoteAlbum),
                ),
            ),
        )

        val sections = resolveListenNowDisplaySections(
            listenNow = state,
            effectiveNewest = persistentListOf(),
            favoritesTitle = "Favorites",
            recentTitle = "Recently Played",
            applySectionCustomization = false,
            pluginSectionOrder = listOf("navidrome_newest", "navidrome_recent"),
        )

        val shelves = sections.filterIsInstance<ListenNowDisplaySection.Shelf>().map { it.spec }
        assertEquals(listOf("navidrome_newest", ListenNowSectionIds.RECENT), shelves.map { it.id })
        assertEquals(
            listOf("album:al-host", "album:al-remote"),
            shelves.last().items.map { it.stableKey },
        )
    }

    @Test
    fun `unrelated custom sections remain untouched`() {
        val customSection = HomeSectionSpec(
            id = "featured_playlists",
            title = "Featured Playlists",
            items = persistentListOf(HomeShelfItem.Playlist(playlist("pl-1"))),
        )
        val result = deduplicateRecentCustomSections(
            hostRecentItems = persistentListOf(HomeShelfItem.Album(album("al-1"))),
            customSections = listOf(customSection),
            recentTitle = "Recently Played",
        )
        assertEquals(listOf("album:al-1"), result.mergedRecentItems.map { it.stableKey })
        assertEquals(listOf("featured_playlists"), result.remainingCustomSections.map { it.id })
    }

    @Test
    fun `navidrome full-sync home deduplicates recently added and promotes recently played first`() {
        val roomUnknown = album("al-room-0", "[Unknown Album]")
        val roomOther = album("al-room-1", "Room Album")
        val navRecent = HomeShelfItem.Album(album("al-recent-1", "Just Played"))
        val navNewest = HomeShelfItem.Album(album("al-new-1", "Brand New Release"))
        val navFrequent = HomeShelfItem.Album(album("al-freq-1", "Heavy Rotation"))

        val state = ListenNowSectionsState(
            customSections = persistentListOf(
                HomeSectionSpec(
                    id = "plugin_navidrome_recent",
                    title = "Recently Played",
                    items = persistentListOf(navRecent),
                ),
                HomeSectionSpec(
                    id = "plugin_navidrome_newest",
                    title = "Recently Added",
                    subtitle = "Latest additions to your library",
                    items = persistentListOf(navNewest, HomeShelfItem.Album(roomOther)),
                ),
                HomeSectionSpec(
                    id = "plugin_navidrome_frequent",
                    title = "Most Played",
                    items = persistentListOf(navFrequent),
                ),
            ),
        )

        val sections = resolveListenNowDisplaySections(
            listenNow = state,
            effectiveNewest = persistentListOf(roomUnknown, roomOther),
            favoritesTitle = "Favorites",
            recentTitle = "Recently Played",
            newestTitle = "Recently Added",
            applySectionCustomization = false,
        )

        val shelves = sections.filterIsInstance<ListenNowDisplaySection.Shelf>().map { it.spec }
        assertEquals(1, shelves.count { it.title == "Recently Added" })
        assertEquals(1, shelves.count { it.title == "Recently Played" })
        assertEquals(
            listOf("plugin_navidrome_recent", ListenNowSectionIds.NEWEST, "plugin_navidrome_frequent"),
            shelves.map { it.id },
        )
        val newestShelf = shelves[1]
        assertEquals("Latest additions to your library", newestShelf.subtitle)
        assertEquals(
            listOf("album:al-new-1", "album:al-room-1", "album:al-room-0"),
            newestShelf.items.map { it.stableKey },
        )
    }

    @Test
    fun `explicit plugin section order normalizes aliased navidrome newest section id`() {
        val navNewest = HomeShelfItem.Album(album("al-new-1", "Newest"))
        val navFrequent = HomeShelfItem.Album(album("al-freq-1", "Frequent"))
        val state = ListenNowSectionsState(
            customSections = persistentListOf(
                HomeSectionSpec("plugin_navidrome_newest", "Recently Added", persistentListOf(navNewest)),
                HomeSectionSpec("plugin_navidrome_frequent", "Most Played", persistentListOf(navFrequent)),
            ),
        )

        val sections = resolveListenNowDisplaySections(
            listenNow = state,
            effectiveNewest = persistentListOf(album("al-room-1", "Room")),
            favoritesTitle = "Favorites",
            newestTitle = "Recently Added",
            applySectionCustomization = false,
            pluginSectionOrder = listOf("plugin_navidrome_frequent", "plugin_navidrome_newest"),
        )

        val shelves = sections.filterIsInstance<ListenNowDisplaySection.Shelf>().map { it.spec }
        assertEquals(listOf("plugin_navidrome_frequent", ListenNowSectionIds.NEWEST), shelves.map { it.id })
    }

    @Test
    fun `recently added seeAll chevron is enabled for full-catalog-sync plugins and suppressed for streaming plugins`() {
        val pluginServer = ServerConfig(id = serverId, name = "Navidrome", kind = ServerKind.PLUGIN)
        val newestSpec = HomeSectionSpec(id = ListenNowSectionIds.NEWEST, title = "Recently Added")
        val pluginNewestSpec = HomeSectionSpec(id = "plugin_navidrome_newest", title = "Recently Added")

        val fullSyncState = PluginLibraryState(
            serverId = serverId,
            capabilities = SourceCapabilities(supportsFullCatalogSync = true),
        )
        assertEquals(LibrarySubPage.ALL_ALBUMS, resolveHomeSectionSeeAllSubPage(newestSpec, pluginServer, fullSyncState))
        assertEquals(LibrarySubPage.ALL_ALBUMS, resolveHomeSectionSeeAllSubPage(pluginNewestSpec, pluginServer, fullSyncState))

        val streamingOnlyState = PluginLibraryState(
            serverId = serverId,
            capabilities = SourceCapabilities(supportsFullCatalogSync = false),
        )
        assertNull(resolveHomeSectionSeeAllSubPage(newestSpec, pluginServer, streamingOnlyState))
        assertNull(resolveHomeSectionSeeAllSubPage(pluginNewestSpec, pluginServer, streamingOnlyState))
    }

    @Test
    fun `hero carousel auto-reset guard resets on head reorder or scan prepend without fighting user swipes`() {
        val localId = ServerId("local:folder")
        val navId = serverId

        // Initial resting mount at index 0 -> no-op
        assertFalse(shouldAutoResetHeroCarouselToHead(null, null, localId, "album:a1", isScrollInProgress = false, firstVisibleItemIndex = 0))
        // Unchanged head key -> never fights manual swipe resting at index 3
        assertFalse(shouldAutoResetHeroCarouselToHead(localId, "album:a1", localId, "album:a1", isScrollInProgress = false, firstVisibleItemIndex = 3))
        // Active user drag -> never interrupts gesture even if head changes
        assertFalse(shouldAutoResetHeroCarouselToHead(localId, "album:a1", localId, "album:a2", isScrollInProgress = true, firstVisibleItemIndex = 2))
        // Async scan prepends new album or Top Picks reorders while idle -> resets to index 0
        assertTrue(shouldAutoResetHeroCarouselToHead(localId, "album:a1", localId, "album:a_new", isScrollInProgress = false, firstVisibleItemIndex = 0))
        // Server switch with stale non-zero scroll index -> resets to index 0
        assertTrue(shouldAutoResetHeroCarouselToHead(localId, "album:a1", navId, "album:n1", isScrollInProgress = false, firstVisibleItemIndex = 4))
    }

    @Test
    fun `pluginSectionOrder referencing recent stays at identical shelf position before and after host recent hydration`() {
        val newestAlbum = HomeShelfItem.Album(album("al-new"))
        val remoteAlbum1 = HomeShelfItem.Album(album("al-remote-1"))
        val remoteAlbum2 = HomeShelfItem.Album(album("al-remote-2"))
        val hostAlbum = HomeShelfItem.Album(album("al-host"))

        val customSections = persistentListOf(
            HomeSectionSpec(
                id = "plugin_newest",
                title = "Recently Added",
                items = persistentListOf(newestAlbum),
            ),
            HomeSectionSpec(
                id = "plugin_recent_played",
                title = "最近播放",
                items = persistentListOf(remoteAlbum1, remoteAlbum1, remoteAlbum2),
            ),
        )

        // Before host recent history hydrates: empty hostRecentItems -> remote recent stays at index 1 and deduplicates internal items.
        val beforeHydrate = resolveListenNowDisplaySections(
            listenNow = ListenNowSectionsState(customSections = customSections),
            effectiveNewest = persistentListOf(),
            favoritesTitle = "Favorites",
            recentTitle = "Recently Played",
            applySectionCustomization = false,
            pluginSectionOrder = listOf("plugin_newest", ListenNowSectionIds.RECENT),
        ).filterIsInstance<ListenNowDisplaySection.Shelf>().map { it.spec }

        assertEquals(listOf("plugin_newest", "plugin_recent_played"), beforeHydrate.map { it.id })
        assertEquals(
            listOf("album:al-remote-1", "album:al-remote-2"),
            beforeHydrate[1].items.map { it.stableKey },
        )

        // After host recent history hydrates: merged recent shelf remains at index 1 with host items prioritized stably.
        val afterHydrate = resolveListenNowDisplaySections(
            listenNow = ListenNowSectionsState(
                recentItems = persistentListOf(hostAlbum, remoteAlbum2),
                customSections = customSections,
            ),
            effectiveNewest = persistentListOf(),
            favoritesTitle = "Favorites",
            recentTitle = "Recently Played",
            applySectionCustomization = false,
            pluginSectionOrder = listOf("plugin_newest", ListenNowSectionIds.RECENT),
        ).filterIsInstance<ListenNowDisplaySection.Shelf>().map { it.spec }

        assertEquals(listOf("plugin_newest", ListenNowSectionIds.RECENT), afterHydrate.map { it.id })
        assertEquals(
            listOf("album:al-host", "album:al-remote-2", "album:al-remote-1"),
            afterHydrate[1].items.map { it.stableKey },
        )
    }

    @Test
    fun `empty host recent collapses multiple duplicate remote recent sections into one deduplicated shelf`() {
        val albumA = HomeShelfItem.Album(album("al-a"))
        val albumB = HomeShelfItem.Album(album("al-b"))
        val albumC = HomeShelfItem.Album(album("al-c"))

        val result = deduplicateRecentCustomSections(
            hostRecentItems = persistentListOf(),
            customSections = listOf(
                HomeSectionSpec(
                    id = "plugin_recent",
                    title = "最近播放",
                    items = persistentListOf(albumA, albumB),
                ),
                HomeSectionSpec(
                    id = "plugin_recent_collections",
                    title = "Recently Played",
                    subtitle = "Cloud history",
                    items = persistentListOf(albumB, albumC),
                ),
                HomeSectionSpec(
                    id = "featured",
                    title = "Featured",
                    items = persistentListOf(albumC),
                ),
            ),
            recentTitle = "Recently Played",
        )

        assertEquals(listOf("plugin_recent", "featured"), result.remainingCustomSections.map { it.id })
        assertEquals(
            listOf("album:al-a", "album:al-b", "album:al-c"),
            result.remainingCustomSections.first().items.map { it.stableKey },
        )
        assertEquals("Cloud history", result.remainingCustomSections.first().subtitle)
        assertEquals(setOf("plugin_recent_collections"), result.aliasedRecentSectionIds)
    }

    @Test
    fun `localized recent titles passed via parameter deduplicate custom sections with arbitrary ids`() {
        val hostAlbum = HomeShelfItem.Album(album("al-host"))
        val remoteAlbum = HomeShelfItem.Album(album("al-remote"))
        val customRecent = HomeSectionSpec(
            id = "custom_shelf_1",
            title = "最近收听",
            items = persistentListOf(remoteAlbum),
        )

        // Without localized alias or matching recentTitle, arbitrary section id is untouched.
        val unmatched = deduplicateRecentCustomSections(
            hostRecentItems = persistentListOf(hostAlbum),
            customSections = listOf(customRecent),
            recentTitle = "Recently Played",
        )
        assertEquals(listOf("custom_shelf_1"), unmatched.remainingCustomSections.map { it.id })

        // Passing localizedRecentTitles matches and merges into host recent shelf.
        val matchedViaAliases = deduplicateRecentCustomSections(
            hostRecentItems = persistentListOf(hostAlbum),
            customSections = listOf(customRecent),
            recentTitle = "Recently Played",
            localizedRecentTitles = setOf("最近播放", "最近收听"),
        )
        assertTrue(matchedViaAliases.remainingCustomSections.isEmpty())
        assertEquals(
            listOf("album:al-host", "album:al-remote"),
            matchedViaAliases.mergedRecentItems.map { it.stableKey },
        )

        // Matching via localized recentTitle (e.g. from R.string.bm_home_shelf_recent) also deduplicates.
        val matchedViaRecentTitle = resolveListenNowDisplaySections(
            listenNow = ListenNowSectionsState(
                recentItems = persistentListOf(hostAlbum),
                customSections = persistentListOf(
                    HomeSectionSpec(
                        id = "custom_shelf_2",
                        title = "最近播放",
                        items = persistentListOf(remoteAlbum),
                    ),
                ),
            ),
            effectiveNewest = persistentListOf(),
            favoritesTitle = "Favorites",
            recentTitle = "最近播放",
            applySectionCustomization = false,
        ).filterIsInstance<ListenNowDisplaySection.Shelf>().map { it.spec }

        assertEquals(listOf(ListenNowSectionIds.RECENT), matchedViaRecentTitle.map { it.id })
        assertEquals(
            listOf("album:al-host", "album:al-remote"),
            matchedViaRecentTitle.first().items.map { it.stableKey },
        )
    }
}
