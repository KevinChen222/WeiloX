package com.amplayer.navidrome.ui.plugin

import androidx.compose.ui.graphics.Color
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.lyrics.ui.LyricsControlsAutoHideMath
import com.amplayer.navidrome.core.lyrics.ui.LyricsUiState
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.LyricLine
import com.amplayer.navidrome.core.model.LyricsSource
import com.amplayer.navidrome.core.model.LyricsTrack
import com.amplayer.navidrome.core.model.PODCAST_EPISODE_MEDIA_TYPE
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.EpisodeResumeProgress
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginCustomSearchTab
import com.amplayer.navidrome.core.source.PluginCustomSectionPage
import com.amplayer.navidrome.core.source.PluginHomeShelfFeed
import com.amplayer.navidrome.core.source.PluginHomeShelfSection
import com.amplayer.navidrome.core.source.PluginItemType
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.PluginLibrarySectionSpec
import com.amplayer.navidrome.core.source.PluginSearchResult
import com.amplayer.navidrome.core.source.PluginSearchType
import com.amplayer.navidrome.core.source.PluginShelfItem
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.data.LibraryCategoryKey
import com.amplayer.navidrome.ui.FavoritesCategory
import com.amplayer.navidrome.ui.HomeShelfItem
import com.amplayer.navidrome.ui.LibraryBrowseViewModel
import com.amplayer.navidrome.ui.LibraryCountsState
import com.amplayer.navidrome.ui.LibraryOverviewState
import com.amplayer.navidrome.ui.MINI_PLAYER_QUICK_ACTION_GO_TO_PODCAST
import com.amplayer.navidrome.ui.buildMediaInfoRows
import com.amplayer.navidrome.ui.buildMiniPlayerQuickMenuActions
import com.amplayer.navidrome.ui.buildPodcastContextMenuActions
import com.amplayer.navidrome.ui.buildSongMoreMenuSpec
import com.amplayer.navidrome.ui.common.PluginAndPodcastIcons
import com.amplayer.navidrome.ui.common.buildEpisodeResumeProgress
import com.amplayer.navidrome.ui.common.computeEpisodeResumeFraction
import com.amplayer.navidrome.ui.common.formatEpisodeRemainingLabel
import com.amplayer.navidrome.ui.common.resolveEpisodeResumePositionMs
import com.amplayer.navidrome.ui.common.shouldMarkEpisodeCompleted
import com.amplayer.navidrome.ui.navigation.BrowseBackStackLogic
import com.amplayer.navidrome.ui.navigation.BrowseRoute
import com.amplayer.navidrome.ui.navigation.NavStackEntry
import com.amplayer.navidrome.ui.player.NOW_PLAYING_GOTO_ALBUM_ACTION_ID
import com.amplayer.navidrome.ui.player.NOW_PLAYING_GOTO_PODCAST_ACTION_ID
import com.amplayer.navidrome.ui.player.SpeedPresets
import com.amplayer.navidrome.ui.player.buildNowPlayingGoToActions
import com.amplayer.navidrome.ui.player.resolveGoToTargets
import com.amplayer.navidrome.ui.player.resolveShowNotesControlsFadeBand
import com.amplayer.navidrome.ui.player.shouldShowPodcastShowNotes
import com.amplayer.navidrome.ui.resolveLibraryCategoryCountLabel
import com.amplayer.navidrome.ui.resolveLibraryDisplayedCategories
import com.amplayer.navidrome.ui.buildHomeRecentlyPlayedShelfItems
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentSetOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PodcastAndExtensionsV36Test {

    private val pluginServerId = ServerId("plugin:audio_ext")

    private fun samplePodcast(
        id: String = "pod_1",
        title: String = "Tech Talk Weekly",
        host: String = "Host A",
        subscribed: Boolean = false,
    ): Podcast = Podcast(
        id = id,
        title = title,
        host = host,
        category = "Technology",
        episodeCount = 24,
        subscriberCount = 12_500L,
        subscribed = subscribed,
        serverId = pluginServerId,
    )

    private fun sampleEpisode(
        id: String = "ep_101",
        podcastId: String = "pod_1",
        podcastTitle: String = "Tech Talk Weekly",
        durationMs: Long = 1_800_000L,
        description: String = "Deep dive into audio architecture.",
    ): Song = Song(
        id = id,
        serverId = pluginServerId,
        title = "Episode 101: Audio Pipelines",
        displayArtist = "Host A",
        albumTitle = podcastTitle,
        durationMs = durationMs,
        sourcePayloadJson = """
            {
              "__weiloxMediaType": "$PODCAST_EPISODE_MEDIA_TYPE",
              "podcastId": "$podcastId",
              "podcastTitle": "$podcastTitle",
              "episodeId": "$id",
              "episodeDescription": "$description",
              "episodeNumber": 101,
              "publishedAtEpochMs": 1735689600000
            }
        """.trimIndent(),
    )

    @Test
    fun `all 17 curated plugin section icon tokens resolve cleanly without missing entries`() {
        assertEquals(17, PluginLibrarySectionSpec.ALLOWED_ICON_TOKENS.size)
        for (token in PluginLibrarySectionSpec.ALLOWED_ICON_TOKENS) {
            val spec = PluginAndPodcastIcons.SectionTokenSpecs[token]
            assertNotNull("Expected icon mapping for curated token '$token'", spec)
            assertTrue("Spec name must be non-blank for '$token'", spec!!.name.isNotBlank())
            assertEquals(spec, PluginAndPodcastIcons.specForSectionToken(token))
        }
        // Unknown or blank token falls back safely to Folder
        assertEquals(WeiloMochiIcons.Folder, PluginAndPodcastIcons.specForSectionToken("unknown_token"))
        assertEquals(WeiloMochiIcons.Folder, PluginAndPodcastIcons.specForSectionToken(null))
    }

    @Test
    fun `resolvePluginSearchTopTabs groups podcast shows and episodes and appends custom search tabs`() {
        val customTabs = listOf(
            PluginCustomSearchTab(id = "cloud_files", title = "云盘", itemType = PluginItemType.SONG),
            PluginCustomSearchTab(id = "dj_mix", title = "电台精选", itemType = PluginItemType.PODCAST),
        )
        val tabsWithPodcasts = resolvePluginSearchTopTabs(
            supportedTypes = setOf(
                PluginSearchType.SONG,
                PluginSearchType.ALBUM,
                PluginSearchType.ARTIST,
                PluginSearchType.PLAYLIST,
                PluginSearchType.PODCAST,
                PluginSearchType.PODCAST_EPISODE,
            ),
            customTabs = customTabs,
        )
        assertEquals(7, tabsWithPodcasts.size)
        assertTrue(tabsWithPodcasts[4] is PluginSearchTopTab.PodcastGroup)
        assertEquals("cloud_files", (tabsWithPodcasts[5] as PluginSearchTopTab.Custom).tab.id)
        assertEquals("dj_mix", (tabsWithPodcasts[6] as PluginSearchTopTab.Custom).tab.id)

        val tabsWithoutPodcasts = resolvePluginSearchTopTabs(
            supportedTypes = setOf(PluginSearchType.SONG, PluginSearchType.ALBUM),
            customTabs = emptyList(),
        )
        assertEquals(2, tabsWithoutPodcasts.size)
        assertFalse(tabsWithoutPodcasts.any { it is PluginSearchTopTab.PodcastGroup })
    }

    @Test
    fun `PluginSearchUiState merges podcast, podcast episode, and custom search tab pages with deduplication`() {
        val customTab = PluginCustomSearchTab(
            id = "voices",
            title = "声音专栏",
            itemType = PluginItemType.PODCAST_EPISODE,
        )
        val initial = PluginSearchUiState(
            query = "audio",
            supportedTypes = persistentSetOf(
                PluginSearchType.SONG,
                PluginSearchType.PODCAST,
                PluginSearchType.PODCAST_EPISODE,
            ),
            customTabs = persistentListOf(customTab),
        )

        val afterPodcastP1 = initial.copy(activeType = PluginSearchType.PODCAST).mergePage(
            PluginSearchResult(
                query = "audio",
                type = PluginSearchType.PODCAST,
                page = 1,
                isEnd = false,
                podcasts = persistentListOf(samplePodcast("pod_1"), samplePodcast("pod_2")),
            ),
        )
        val afterPodcastP2 = afterPodcastP1.mergePage(
            PluginSearchResult(
                query = "audio",
                type = PluginSearchType.PODCAST,
                page = 2,
                isEnd = true,
                podcasts = persistentListOf(samplePodcast("pod_2"), samplePodcast("pod_3")),
            ),
        )
        assertEquals(listOf("pod_1", "pod_2", "pod_3"), afterPodcastP2.podcasts.map { it.id })
        assertTrue(afterPodcastP2.isCurrentTabEnd())
        assertTrue(afterPodcastP2.hasLoadedCurrentTab())

        val afterCustomTab = afterPodcastP2.copy(activeCustomTabId = customTab.id).mergeCustomTabPage(
            tab = customTab,
            result = PluginSearchResult(
                query = "audio",
                type = PluginSearchType.PODCAST_EPISODE,
                page = 1,
                isEnd = false,
                songs = persistentListOf(sampleEpisode("ep_1"), sampleEpisode("ep_2")),
            ),
        )
        assertEquals(1, afterCustomTab.currentTabPage())
        assertFalse(afterCustomTab.isCurrentTabEnd())
        assertFalse(afterCustomTab.isCurrentTabEmpty())
        assertEquals(
            listOf("ep_1", "ep_2"),
            afterCustomTab.customTabResults[customTab.id]?.songs?.map { it.id },
        )
    }

    @Test
    fun `PluginLibraryState tracks subscribed podcasts, optimistic toggles, totalStarredCount, and custom sections`() {
        val cloudSection = PluginLibrarySectionSpec(
            id = "cloud_drive",
            title = "音乐云盘",
            icon = "cloud",
            itemType = PluginItemType.SONG,
            showInFavorites = true,
            supportsPlayAll = true,
        )
        val base = PluginLibraryState(
            serverId = pluginServerId,
            isLoggedIn = true,
            capabilities = SourceCapabilities(
                supportsPodcasts = true,
                supportsUserSubscribedPodcasts = true,
                supportsCustomLibrarySections = true,
            ),
            librarySections = persistentListOf(cloudSection),
        )
        val loaded = base.mergeSubscribedPodcastsPage(
            PluginCatalogPage(
                items = persistentListOf(samplePodcast("pod_1", subscribed = true)),
                page = 1,
                isEnd = true,
            ),
            savedAtEpochMs = 1_000L,
        )
        assertEquals(1, loaded.subscribedPodcasts.size)
        assertEquals(1, loaded.totalStarredCount)
        assertEquals(listOf("cloud_drive"), loaded.favoriteCustomSections.map { it.id })

        val afterSubscribe = loaded.withPodcastSubscribedOptimistic(samplePodcast("pod_2"), subscribed = true)
        assertTrue(afterSubscribe.isPodcastSubscribed(samplePodcast("pod_2")))
        assertEquals(listOf("pod_2", "pod_1"), afterSubscribe.subscribedPodcasts.map { it.id })
        assertEquals(2, afterSubscribe.totalStarredCount)

        val afterUnsubscribe = afterSubscribe.withPodcastSubscribedOptimistic(samplePodcast("pod_1"), subscribed = false)
        assertFalse(afterUnsubscribe.isPodcastSubscribed(samplePodcast("pod_1")))
        assertEquals(listOf("pod_2"), afterUnsubscribe.subscribedPodcasts.map { it.id })

        val sectionState = PluginCustomLibrarySectionState().merge(
            itemType = PluginItemType.SONG,
            pageResult = PluginCustomSectionPage(
                page = 1,
                isEnd = false,
                totalCount = 42,
                songs = persistentListOf(
                    Song(id = "c1", serverId = pluginServerId, title = "Cloud Track 1", displayArtist = "Artist"),
                ),
            ),
        )
        assertEquals(42, sectionState.displayCountFor(PluginItemType.SONG))
        assertFalse(sectionState.isEnd)
        assertFalse(sectionState.isEmptyFor(PluginItemType.SONG))

        val pluginServer = ServerConfig(
            id = pluginServerId,
            name = "Audio Ext",
            primaryUrl = "plugin://audio_ext",
            username = "",
            kind = ServerKind.PLUGIN,
        )
        assertEquals(
            "1",
            resolveLibraryCategoryCountLabel(
                category = LibraryCategoryKey.PODCASTS,
                counts = LibraryCountsState(),
                overview = LibraryOverviewState(),
                realAlbumCount = 0,
                downloadedCount = 0,
                activeServer = pluginServer,
                pluginLibrary = afterUnsubscribe,
            ),
        )
    }

    @Test
    fun `resolveLibraryDisplayedCategories gates podcasts, honors hiddenLibraryCategories, and auto-hides unsupported built-ins`() {
        val defaultOrder = LibraryCategoryKey.DefaultOrder.toList()

        // Non-podcast Subsonic source: PODCASTS hidden in both browse & edit mode
        val subsonicEdit = resolveLibraryDisplayedCategories(
            normalizedOrder = defaultOrder,
            workingOrder = defaultOrder,
            pendingCommittedOrder = null,
            hiddenCategories = emptySet(),
            editMode = true,
            showDownloads = true,
            isPluginSource = false,
            supportsPodcasts = false,
        )
        assertFalse(LibraryCategoryKey.PODCASTS in subsonicEdit)

        // Podcast-only plugin: hides unsupported music categories and plugin-declared hidden categories
        val podcastOnlyCaps = SourceCapabilities(
            supportsPodcasts = true,
            supportsUserSubscribedPodcasts = true,
            supportsRecommendPodcasts = true,
        )
        val podcastOnlyDisplayed = resolveLibraryDisplayedCategories(
            normalizedOrder = defaultOrder,
            workingOrder = defaultOrder,
            pendingCommittedOrder = null,
            hiddenCategories = emptySet(),
            editMode = false,
            showDownloads = true,
            isPluginSource = true,
            supportsPodcasts = true,
            pluginCapabilities = podcastOnlyCaps,
            pluginHiddenCategories = listOf("favorites"),
        )
        assertTrue(LibraryCategoryKey.PODCASTS in podcastOnlyDisplayed)
        assertTrue(LibraryCategoryKey.DOWNLOADS in podcastOnlyDisplayed)
        assertTrue(LibraryCategoryKey.PLAYLISTS in podcastOnlyDisplayed)
        assertFalse(LibraryCategoryKey.ALBUMS in podcastOnlyDisplayed)
        assertFalse(LibraryCategoryKey.ARTISTS in podcastOnlyDisplayed)
        assertFalse(LibraryCategoryKey.SONGS in podcastOnlyDisplayed)
        assertFalse(LibraryCategoryKey.STARRED in podcastOnlyDisplayed)

        // Even in edit mode, plugin-hidden and capability-unsupported categories stay hidden
        val podcastOnlyEdit = resolveLibraryDisplayedCategories(
            normalizedOrder = defaultOrder,
            workingOrder = defaultOrder,
            pendingCommittedOrder = null,
            hiddenCategories = emptySet(),
            editMode = true,
            showDownloads = true,
            isPluginSource = true,
            supportsPodcasts = true,
            pluginCapabilities = podcastOnlyCaps,
            pluginHiddenCategories = listOf("podcasts", "playlists"),
        )
        assertFalse(LibraryCategoryKey.PODCASTS in podcastOnlyEdit)
        assertFalse(LibraryCategoryKey.PLAYLISTS in podcastOnlyEdit)
    }

    @Test
    fun `HomeShelfItem maps podcast, song, and artist shelf items and preserves subtitle`() {
        val podcast = samplePodcast("pod_home")
        val episode = sampleEpisode("ep_home")
        val artist = Artist(id = "ar_home", serverId = pluginServerId, name = "Creator X", albumCount = 3)
        val feed = PluginHomeShelfFeed(
            heroItems = persistentListOf(
                PluginShelfItem.PodcastItem(podcast = podcast, eyebrow = "编辑推荐"),
            ),
            sections = persistentListOf(
                PluginHomeShelfSection(
                    id = "plugin_recommend_podcasts",
                    title = "推荐播客",
                    subtitle = "每日精选深度内容",
                    items = persistentListOf(
                        PluginShelfItem.PodcastItem(podcast = podcast),
                        PluginShelfItem.SongItem(song = episode),
                        PluginShelfItem.ArtistItem(artist = artist),
                    ),
                ),
            ),
        )
        val sectionsState = feed.toListenNowSectionsState(fallbackServerId = pluginServerId)
        assertEquals(1, sectionsState.heroItems.size)
        assertTrue(sectionsState.heroItems.first() is HomeShelfItem.Podcast)
        assertEquals(1, sectionsState.customSections.size)
        val section = sectionsState.customSections.first()
        assertEquals("每日精选深度内容", section.subtitle)
        assertEquals(3, section.items.size)
        assertTrue(section.items[0] is HomeShelfItem.Podcast)
        assertTrue(section.items[1] is HomeShelfItem.SongItem)
        assertTrue(section.items[2] is HomeShelfItem.ArtistItem)

        // Home Recently Played strictly accepts parent containers (Podcast/Album/Playlist) and
        // never emits bare episode or music song items as album cards.
        val episodeWithAlbumAndCover = episode.copy(albumId = "pod_home", coverArtId = "cov_pod")
        val musicSong = Song(
            id = "song_1",
            serverId = pluginServerId,
            title = "Real Song",
            displayArtist = "Artist",
            albumId = "al_real",
            albumTitle = "Real Album",
            coverArtId = "cov_real",
        )
        val filtered = buildHomeRecentlyPlayedShelfItems(
            recordedRecentItems = listOf(
                HomeShelfItem.Podcast(podcast = podcast, serverId = pluginServerId),
                HomeShelfItem.SongItem(song = episodeWithAlbumAndCover),
                HomeShelfItem.SongItem(song = musicSong),
            ),
        )
        assertEquals(listOf("podcast:pod_home"), filtered.map { it.stableKey })
    }

    @Test
    fun `episode resume helpers apply 5s minimum, 95 percent or 10s remaining completion threshold`() {
        val episode = sampleEpisode(durationMs = 1_000_000L) // 1000s (~16m 40s)

        assertFalse(shouldMarkEpisodeCompleted(positionMs = 400_000L, durationMs = 1_000_000L))
        assertTrue(shouldMarkEpisodeCompleted(positionMs = 950_000L, durationMs = 1_000_000L))
        assertTrue(shouldMarkEpisodeCompleted(positionMs = 992_000L, durationMs = 1_000_000L))

        val tooShort = EpisodeResumeProgress(
            episodeId = episode.id,
            podcastId = "pod_1",
            positionMs = 4_000L,
            durationMs = 1_000_000L,
            completed = false,
            updatedAtMs = 100L,
        )
        assertEquals(0L, resolveEpisodeResumePositionMs(episode, tooShort))
        assertNull(computeEpisodeResumeFraction(episode, tooShort))
        assertNull(formatEpisodeRemainingLabel(episode, tooShort))

        val inProgress = buildEpisodeResumeProgress(
            song = episode,
            positionMs = 400_000L,
            durationMs = 1_000_000L,
            nowMs = 200L,
        )!!
        assertFalse(inProgress.completed)
        assertEquals(400_000L, resolveEpisodeResumePositionMs(episode, inProgress))
        assertEquals(0.4f, computeEpisodeResumeFraction(episode, inProgress)!!, 0.001f)
        assertEquals("10 min left", formatEpisodeRemainingLabel(episode, inProgress))

        val finished = buildEpisodeResumeProgress(
            song = episode,
            positionMs = 960_000L,
            durationMs = 1_000_000L,
            nowMs = 300L,
        )!!
        assertTrue(finished.completed)
        assertEquals(0L, resolveEpisodeResumePositionMs(episode, finished))
    }

    @Test
    fun `Now Playing GoTo, Song Menu, MiniPlayer Menu, MediaInfo, Show Notes, and Speed support podcasts`() {
        val episode = sampleEpisode()

        val targets = resolveGoToTargets(episode)
        assertTrue(targets.hasPodcast)
        assertFalse(targets.hasAlbum)
        assertEquals("pod_1", targets.podcastId)

        val goToActions = buildNowPlayingGoToActions(episode)
        assertTrue(goToActions.any { it.id == NOW_PLAYING_GOTO_PODCAST_ACTION_ID && it.label == "Go to Podcast" })
        assertFalse(goToActions.any { it.id == NOW_PLAYING_GOTO_ALBUM_ACTION_ID })

        val songMoreSpec = buildSongMoreMenuSpec(episode)
        assertTrue(songMoreSpec.actions.any { it.id == "go_to_podcast" && it.label == "Go to Podcast" })
        assertFalse(songMoreSpec.actions.any { it.id == "go_to_album" })

        val podcastMenuActions = buildPodcastContextMenuActions(
            podcast = samplePodcast(),
            canToggleSubscribe = true,
            isSubscribed = false,
        )
        assertEquals(3, podcastMenuActions.size)

        val miniActions = buildMiniPlayerQuickMenuActions(
            isStarred = false,
            statusBarLyricsEnabled = false,
            hasAlbum = false,
            hasPodcast = true,
            activeTint = Color.Red,
        )
        assertTrue(miniActions.any { it.id == MINI_PLAYER_QUICK_ACTION_GO_TO_PODCAST && it.label == "Go to Podcast" })

        val mediaRows = buildMediaInfoRows(episode).toMap()
        assertEquals("Tech Talk Weekly", mediaRows["Podcast"])
        assertEquals("#101", mediaRows["Episode #"])
        assertEquals("Deep dive into audio architecture.", mediaRows["Description"])

        assertTrue(shouldShowPodcastShowNotes(episode, LyricsUiState(isLoading = false, track = null)))
        assertFalse(shouldShowPodcastShowNotes(episode, LyricsUiState(isLoading = true, track = null)))
        assertFalse(
            shouldShowPodcastShowNotes(
                episode,
                LyricsUiState(
                    isLoading = false,
                    track = LyricsTrack(
                        songId = episode.id,
                        serverId = pluginServerId,
                        source = LyricsSource.PLUGIN,
                        lines = persistentListOf(LyricLine(startTimeMs = 0L, text = "Hello")),
                    ),
                ),
            ),
        )

        assertTrue(SpeedPresets.contains(2.5f))
        assertTrue(SpeedPresets.contains(3.0f))
        assertEquals(FavoritesCategory.PODCASTS.testTagSuffix, "podcasts")
    }

    @Test
    fun `formatPluginCapabilitiesSummary renders podcast and flexible extension capabilities`() {
        val summary = formatPluginCapabilitiesSummary(
            capabilities = SourceCapabilities(
                supportsSearch = true,
                supportsPodcasts = true,
                supportsUserSubscribedPodcasts = true,
                supportsRecommendPodcasts = true,
                supportsCustomLibrarySections = true,
                supportsCustomHomeSections = true,
            ),
            kind = PluginKind.PRIMARY,
            librarySectionsCount = 2,
            customSearchTabsCount = 3,
        )
        assertTrue(summary.contains("Podcasts"))
        assertTrue(summary.contains("Subscribed Podcasts"))
        assertTrue(summary.contains("Recommended Podcasts"))
        assertTrue(summary.contains("Custom Library (2)"))
        assertTrue(summary.contains("Custom Search (3)"))
        assertTrue(summary.contains("Custom Home"))
    }

    @Test
    fun `BrowseBackStackLogic deduplicates PodcastDetail and evicts older PodcastDetail entries`() {
        val stack = mutableListOf(NavStackEntry(1L, BrowseRoute.TabRoot))
        val p1 = BrowseRoute.PodcastDetail(pluginServerId, "pod_1")
        val p2 = BrowseRoute.PodcastDetail(pluginServerId, "pod_2")

        val o1 = BrowseBackStackLogic.push(stack, p1, 2L)
        assertTrue(o1.changed)
        assertEquals(listOf(BrowseRoute.TabRoot, p1), stack.map { it.route })

        // Duplicate top is no-op
        val dup = BrowseBackStackLogic.push(stack, p1, o1.nextEntryId)
        assertFalse(dup.changed)

        // Pushing another PodcastDetail replaces the earlier PodcastDetail in same family
        val o2 = BrowseBackStackLogic.push(stack, p2, dup.nextEntryId)
        assertTrue(o2.changed)
        assertEquals(listOf(BrowseRoute.TabRoot, p2), stack.map { it.route })
    }

    @Test
    fun `resolveShowNotesControlsFadeBand clears below playback console when controls are visible and releases when hidden`() {
        val viewportHeight = 1800f
        val controlsTop = 1080f
        val fadeBandPx = 120f
        val clearancePx = 24f

        // Controls visible (shift = 0): fade finishes strictly above controlsTop - clearancePx,
        // and everything below clearFromPx is cleared so zero text overlaps the playback console.
        val visibleRange = LyricsControlsAutoHideMath.appleMusicLyricsControlsFadeRange(
            viewportHeight = viewportHeight,
            shift = LyricsControlsAutoHideMath.CONTROLS_FADE_SHIFT_SHOWN,
            controlsTop = controlsTop,
        )
        val visibleBand = resolveShowNotesControlsFadeBand(
            rawRange = visibleRange,
            viewportHeightPx = viewportHeight,
            fadeBandPx = fadeBandPx,
            clearancePx = clearancePx,
        )
        assertNotNull(visibleBand)
        assertEquals(controlsTop - clearancePx, visibleBand!!.fadeEndPx, 0.01f)
        assertEquals(controlsTop - clearancePx - fadeBandPx, visibleBand.fadeStartPx, 0.01f)
        assertEquals(visibleBand.fadeEndPx, visibleBand.clearFromPx, 0.01f)
        assertTrue(visibleBand.clearFromPx < controlsTop)

        // Controls auto-hidden (shift = 0.6): returns null so full-viewport bottom edge dissolve takes over.
        val hiddenRange = LyricsControlsAutoHideMath.appleMusicLyricsControlsFadeRange(
            viewportHeight = viewportHeight,
            shift = LyricsControlsAutoHideMath.CONTROLS_FADE_SHIFT_HIDDEN,
            controlsTop = controlsTop,
        )
        assertNull(
            resolveShowNotesControlsFadeBand(
                rawRange = hiddenRange,
                viewportHeightPx = viewportHeight,
                fadeBandPx = fadeBandPx,
                clearancePx = clearancePx,
            ),
        )

        // Non-finite or zero viewport height is safely ignored.
        assertNull(resolveShowNotesControlsFadeBand(visibleRange, 0f, fadeBandPx, clearancePx))
        assertNull(resolveShowNotesControlsFadeBand(null, viewportHeight, fadeBandPx, clearancePx))
    }

    @Test
    fun `shouldForceRefreshPluginHomeOnCapabilityOrVersionChange triggers on in-place upgrade without triggering on normal cold start`() {
        val baseCaps = SourceCapabilities(
            supportsSearch = true,
            supportsHomeFeed = true,
            supportsRecommendPodcasts = false,
        )
        val upgradedCaps = baseCaps.copy(
            supportsPodcasts = true,
            supportsRecommendPodcasts = true,
            supportsCustomLibrarySections = true,
        )

        val v300Ready = LibraryBrowseViewModel.PluginSessionAuthKey(
            serverId = pluginServerId,
            authRevision = 1L,
            isLoggedIn = true,
            supportsUserAuth = true,
            capabilities = baseCaps,
            sourceReady = true,
            pluginVersion = "3.0.0",
        )
        val v310Ready = v300Ready.copy(
            capabilities = upgradedCaps,
            pluginVersion = "3.1.0",
        )
        // In-place upgrade v3.0.0 -> v3.1.0 (same serverId & authRevision, sourceReady stayed true)
        assertTrue(
            LibraryBrowseViewModel.shouldForceRefreshPluginHomeOnCapabilityOrVersionChange(
                previous = v300Ready,
                next = v310Ready,
            ),
        )

        // In-place hotfix with same capabilities but bumped version
        assertTrue(
            LibraryBrowseViewModel.shouldForceRefreshPluginHomeOnCapabilityOrVersionChange(
                previous = v310Ready,
                next = v310Ready.copy(pluginVersion = "3.1.1"),
            ),
        )

        // Normal cold start: sourceReady flips false -> true with identical capabilities & version
        val coldBootNotReady = v300Ready.copy(sourceReady = false)
        assertFalse(
            LibraryBrowseViewModel.shouldForceRefreshPluginHomeOnCapabilityOrVersionChange(
                previous = coldBootNotReady,
                next = v300Ready,
            ),
        )

        // Silent migration during startup: sourceReady flips false -> true AND capabilities changed
        assertTrue(
            LibraryBrowseViewModel.shouldForceRefreshPluginHomeOnCapabilityOrVersionChange(
                previous = coldBootNotReady,
                next = v310Ready,
            ),
        )

        // Unchanged state, non-ready target, or different server should not force refresh
        assertFalse(
            LibraryBrowseViewModel.shouldForceRefreshPluginHomeOnCapabilityOrVersionChange(
                previous = v310Ready,
                next = v310Ready,
            ),
        )
        assertFalse(
            LibraryBrowseViewModel.shouldForceRefreshPluginHomeOnCapabilityOrVersionChange(
                previous = v300Ready,
                next = v310Ready.copy(sourceReady = false),
            ),
        )
        assertFalse(
            LibraryBrowseViewModel.shouldForceRefreshPluginHomeOnCapabilityOrVersionChange(
                previous = v300Ready,
                next = v310Ready.copy(serverId = ServerId("plugin:other")),
            ),
        )
    }
}
