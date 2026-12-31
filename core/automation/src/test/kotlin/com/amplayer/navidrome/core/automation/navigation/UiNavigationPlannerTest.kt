package com.amplayer.navidrome.core.automation.navigation

import com.amplayer.navidrome.core.automation.spi.UiHostSnapshot
import com.amplayer.navidrome.core.automation.spi.UiSourceKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UiNavigationPlannerTest {

    @Test
    fun `catalog contains all canonical target IDs marks adb_test_session protected and supports search pagination`() {
        val requiredIds = listOf(
            "home", "home.section", "home.section.item", "library", "search", "search.input",
            "search.tab", "search.result.item", "navigation.back", "library.playlists",
            "library.playlist.detail", "library.playlist.track", "library.playlist.track.more",
            "library.playlist.track.more.cache", "library.albums", "library.album.detail",
            "library.artists", "library.artist.detail", "library.songs", "library.genres",
            "library.genre.detail", "library.starred", "library.folders", "library.local_folder",
            "library.podcasts", "library.podcast.detail", "library.downloads",
            "library.header.title", "plugin.library.section",
            "plugin.library.section.item", "plugin.library.section.item.more", "plugin.home.section",
            "plugin.search.tab", "player", "player.controls", "player.queue",
            "player.queue.current", "player.queue.item", "player.lyrics", "player.lyrics.share",
            "settings", "settings.personalization", "settings.gestures.predictive_back",
            "settings.hifi_dsp", "settings.adb_test_session", "servers", "servers.plugin.detail",
        )
        for (id in requiredIds) {
            assertNotNull("Expected target '$id' in catalog", UiTargetCatalogSpec.findTarget(id))
            assertTrue(
                "Expected target '$id' in feature coverage manifest",
                UiFeatureCoverageManifest.entries.any { it.targetId == id },
            )
        }

        val adbTarget = requireNotNull(UiTargetCatalogSpec.findTarget("settings.adb_test_session"))
        assertTrue(adbTarget.protectedFromMutation)
        assertTrue(adbTarget.supportedActions.isEmpty())

        val filtered = UiTargetCatalogSpec.queryTargets(query = "playlist", pageSize = 2)
        assertTrue(filtered.totalCount >= 5)
        assertEquals(2, filtered.targets.size)
        assertEquals("2", filtered.nextCursor)
        val page2 = UiTargetCatalogSpec.queryTargets(query = "playlist", cursor = filtered.nextCursor, pageSize = 2)
        assertEquals(2, page2.targets.size)
        assertTrue(page2.targets.none { it.id in filtered.targets.map { t -> t.id } })
    }

    @Test
    fun `validates expectedRevision blocking dialog source availability login and missing params`() {
        val base = UiHostSnapshot(revision = 7L, currentPage = "home", currentTab = "home")

        val stale = UiNavigationPlanner.plan(base, "library.albums", expectedRevision = 6L)
        assertFalse(stale.ok)
        assertFalse(stale.reachable)
        assertEquals(UiNavErrorCodes.STALE_TARGET, stale.blockerCode)

        val blocked = UiNavigationPlanner.plan(base.copy(blockingDialogTag = "delete_confirm"), "library.albums")
        assertFalse(blocked.reachable)
        assertEquals(UiNavErrorCodes.BLOCKED_BY_DIALOG, blocked.blockerCode)
        assertTrue(UiNavigationPlanner.plan(base.copy(blockingDialogTag = "delete_confirm"), "navigation.back").reachable)

        val pluginOnSubsonic = UiNavigationPlanner.plan(
            base.copy(activeSourceKind = UiSourceKind.SUBSONIC),
            "plugin.library.section",
            mapOf("sectionId" to "sec-1"),
        )
        assertFalse(pluginOnSubsonic.reachable)
        assertEquals(UiNavErrorCodes.UNAVAILABLE_FOR_SOURCE, pluginOnSubsonic.blockerCode)

        val pluginLoggedOut = UiNavigationPlanner.plan(
            base.copy(activeSourceKind = UiSourceKind.PLUGIN, isLoggedIn = false),
            "plugin.library.section",
            mapOf("sectionId" to "sec-1"),
        )
        assertFalse(pluginLoggedOut.reachable)
        assertEquals(UiNavErrorCodes.REQUIRES_LOGIN, pluginLoggedOut.blockerCode)

        val missing = UiNavigationPlanner.plan(base, "library.playlist.track.more.cache")
        assertFalse(missing.reachable)
        assertEquals(UiNavErrorCodes.MISSING_REQUIRED_PARAM, missing.blockerCode)
        assertEquals(listOf("playlistId", "trackId"), missing.missingParams)
    }

    @Test
    fun `plans minimal normal path from player lyrics to playlist track more cache`() {
        val snap = UiHostSnapshot(
            revision = 10L,
            currentPage = "player.lyrics",
            currentTab = "home",
            isPlayerExpanded = true,
            isLyricsOpen = true,
        )
        val plan = UiNavigationPlanner.plan(
            snapshot = snap,
            targetId = "library.playlist.track.more.cache",
            args = mapOf("playlistId" to "pl-1", "trackId" to "tr-9"),
        )
        assertTrue(plan.ok)
        assertTrue(plan.reachable)
        assertEquals(
            listOf(
                UiNavigationPlanner.STEP_CLOSE_LYRICS,
                UiNavigationPlanner.STEP_COLLAPSE_PLAYER,
                UiNavigationPlanner.STEP_SELECT_TAB,
                UiNavigationPlanner.STEP_OPEN_SUBPAGE,
                UiNavigationPlanner.STEP_OPEN_ITEM,
                UiNavigationPlanner.STEP_SCROLL_TO_ITEM,
                UiNavigationPlanner.STEP_OPEN_MORE_MENU,
                UiNavigationPlanner.STEP_LOCATE_MENU_ITEM,
            ),
            plan.steps.map { it.action },
        )
        assertEquals("library", plan.steps[2].params["tab"])
        assertEquals("library.playlists", plan.steps[3].to)
        assertEquals("library.playlist.detail", plan.steps[4].to)
        assertEquals("library.playlist.track.more.cache", plan.steps.last().to)
    }

    @Test
    fun `plans path to settings predictive back from player lyrics album detail and home`() {
        val fromLyrics = UiNavigationPlanner.plan(
            UiHostSnapshot(currentPage = "player.lyrics", currentTab = "home", isPlayerExpanded = true, isLyricsOpen = true),
            "settings.gestures.predictive_back",
        )
        assertTrue(fromLyrics.reachable)
        assertEquals(
            listOf(
                UiNavigationPlanner.STEP_CLOSE_LYRICS,
                UiNavigationPlanner.STEP_COLLAPSE_PLAYER,
                UiNavigationPlanner.STEP_OPEN_SETTINGS,
                UiNavigationPlanner.STEP_OPEN_SETTINGS_SUBPAGE,
                UiNavigationPlanner.STEP_SCROLL_TO_TARGET,
            ),
            fromLyrics.steps.map { it.action },
        )

        val fromAlbum = UiNavigationPlanner.plan(
            UiHostSnapshot(currentPage = "library.album.detail", currentTab = "library", currentEntityId = "alb-1"),
            "settings.gestures.predictive_back",
        )
        assertEquals(
            listOf(
                UiNavigationPlanner.STEP_OPEN_SETTINGS,
                UiNavigationPlanner.STEP_OPEN_SETTINGS_SUBPAGE,
                UiNavigationPlanner.STEP_SCROLL_TO_TARGET,
            ),
            fromAlbum.steps.map { it.action },
        )

        val fromPersonalization = UiNavigationPlanner.plan(
            UiHostSnapshot(
                currentPage = "settings.personalization",
                isSettingsOpen = true,
                settingsSubPage = "settings.personalization",
            ),
            "settings.gestures.predictive_back",
        )
        assertEquals(listOf(UiNavigationPlanner.STEP_SCROLL_TO_TARGET), fromPersonalization.steps.map { it.action })
    }

    @Test
    fun `reuses already open parent pages returns zero steps when already there and respects via`() {
        val alreadyOnAlbums = UiNavigationPlanner.plan(
            UiHostSnapshot(currentPage = "library.albums", currentTab = "library"),
            "library.albums",
        )
        assertTrue(alreadyOnAlbums.reachable)
        assertTrue(alreadyOnAlbums.steps.isEmpty())

        val onSamePlaylist = UiNavigationPlanner.plan(
            UiHostSnapshot(currentPage = "library.playlist.detail", currentTab = "library", currentEntityId = "pl-42"),
            "library.playlist.track.more",
            args = mapOf("playlistId" to "pl-42", "trackId" to "t-3"),
        )
        assertEquals(
            listOf(UiNavigationPlanner.STEP_SCROLL_TO_ITEM, UiNavigationPlanner.STEP_OPEN_MORE_MENU),
            onSamePlaylist.steps.map { it.action },
        )

        val viaSearch = UiNavigationPlanner.plan(
            UiHostSnapshot(currentPage = "home", currentTab = "home"),
            "library.album.detail",
            args = mapOf("albumId" to "alb-9", "query" to "Kind of Blue"),
            via = "search",
        )
        assertTrue(viaSearch.reachable)
        assertEquals(
            listOf(
                UiNavigationPlanner.STEP_SELECT_TAB,
                UiNavigationPlanner.STEP_INPUT_SEARCH_QUERY,
                UiNavigationPlanner.STEP_OPEN_SEARCH_RESULT,
            ),
            viaSearch.steps.map { it.action },
        )

        val badVia = UiNavigationPlanner.plan(
            UiHostSnapshot(currentPage = "home", currentTab = "home"),
            "library.album.detail",
            args = mapOf("albumId" to "alb-9"),
            via = "settings",
        )
        assertFalse(badVia.reachable)
        assertEquals(UiNavErrorCodes.INVALID_ARGUMENT, badVia.blockerCode)
        assertNull(badVia.steps.firstOrNull())
    }

    @Test
    fun `plans settings artist_page_style and library artist detail sub-targets cleanly`() {
        val newTargetIds = listOf(
            "settings.personalization.artist_page_style",
            "library.artist.detail.back",
            "library.artist.detail.play",
            "library.artist.detail.favorite",
            "library.artist.detail.more",
            "library.artist.detail.share",
            "library.artist.detail.info",
            "library.artist.detail.latest_release",
            "library.artist.detail.top_songs",
            "library.artist.detail.bio",
            "library.artist.detail.section_all",
            "library.artist.detail.section_all.back",
        )
        for (id in newTargetIds) {
            assertNotNull("Expected target '$id' in catalog", UiTargetCatalogSpec.findTarget(id))
            assertTrue(
                "Expected target '$id' in feature coverage manifest",
                UiFeatureCoverageManifest.entries.any { it.targetId == id },
            )
        }

        val styleFromHome = UiNavigationPlanner.plan(
            UiHostSnapshot(currentPage = "home", currentTab = "home"),
            "settings.personalization.artist_page_style",
        )
        assertTrue(styleFromHome.reachable)
        assertEquals(
            listOf(
                UiNavigationPlanner.STEP_OPEN_SETTINGS,
                UiNavigationPlanner.STEP_OPEN_SETTINGS_SUBPAGE,
                UiNavigationPlanner.STEP_SCROLL_TO_TARGET,
            ),
            styleFromHome.steps.map { it.action },
        )
        assertEquals("settings.personalization", styleFromHome.steps[1].to)
        assertEquals("settings.personalization.artist_page_style", styleFromHome.steps.last().to)

        val styleFromPersonalization = UiNavigationPlanner.plan(
            UiHostSnapshot(
                currentPage = "settings.personalization",
                isSettingsOpen = true,
                settingsSubPage = "settings.personalization",
            ),
            "settings.personalization.artist_page_style",
        )
        assertTrue(styleFromPersonalization.reachable)
        assertEquals(listOf(UiNavigationPlanner.STEP_SCROLL_TO_TARGET), styleFromPersonalization.steps.map { it.action })

        val missingArtistId = UiNavigationPlanner.plan(
            UiHostSnapshot(currentPage = "home", currentTab = "home"),
            "library.artist.detail.play",
        )
        assertFalse(missingArtistId.reachable)
        assertEquals(UiNavErrorCodes.MISSING_REQUIRED_PARAM, missingArtistId.blockerCode)
        assertEquals(listOf("artistId"), missingArtistId.missingParams)

        val artistChildFromHome = UiNavigationPlanner.plan(
            UiHostSnapshot(currentPage = "home", currentTab = "home"),
            "library.artist.detail.top_songs",
            args = mapOf("artistId" to "artist-42"),
            via = "library.artist.detail",
        )
        assertTrue(artistChildFromHome.reachable)
        assertEquals(
            listOf(
                UiNavigationPlanner.STEP_SELECT_TAB,
                UiNavigationPlanner.STEP_OPEN_SUBPAGE,
                UiNavigationPlanner.STEP_OPEN_ITEM,
                UiNavigationPlanner.STEP_SCROLL_TO_TARGET,
            ),
            artistChildFromHome.steps.map { it.action },
        )
        assertEquals("library.artist.detail", artistChildFromHome.steps[2].to)
        assertEquals("library.artist.detail.top_songs", artistChildFromHome.steps.last().to)

        val artistChildAlreadyOnPage = UiNavigationPlanner.plan(
            UiHostSnapshot(
                currentPage = "library.artist.detail",
                currentTab = "library",
                currentEntityId = "artist-42",
            ),
            "library.artist.detail.bio",
        )
        assertTrue(artistChildAlreadyOnPage.reachable)
        assertEquals(listOf(UiNavigationPlanner.STEP_SCROLL_TO_TARGET), artistChildAlreadyOnPage.steps.map { it.action })
        assertEquals("library.artist.detail.bio", artistChildAlreadyOnPage.steps.single().to)

        val ios26Snapshot = UiHostSnapshot(
            currentPage = "library.artist.detail",
            currentTab = "library",
            currentEntityId = "artist-42",
            unavailableTargets = setOf(
                "library.artist.detail.share",
                "library.artist.detail.info",
                "library.artist.detail.latest_release",
            ),
        )
        for (ios27Target in listOf("library.artist.detail.share", "library.artist.detail.info", "library.artist.detail.latest_release")) {
            val described = requireNotNull(UiTargetCatalogSpec.findTarget(ios27Target, ios26Snapshot))
            assertFalse("$ios27Target should be unreachable in iOS 26 style", described.reachable)
            assertEquals(UiNavErrorCodes.UNAVAILABLE_FOR_SOURCE, described.unavailableReason)
            val planned = UiNavigationPlanner.plan(ios26Snapshot, ios27Target)
            assertFalse(planned.reachable)
            assertEquals(UiNavErrorCodes.UNAVAILABLE_FOR_SOURCE, planned.blockerCode)
        }
    }

    @Test
    fun `plans settings hierarchy L2 and L3 routes cleanly`() {
        val routes = listOf(
            "settings.backup",
            "settings.appearance",
            "settings.appearance.assets",
            "settings.playback_audio",
            "settings.audio_output",
            "settings.lyrics",
            "settings.storage",
            "settings.system",
            "settings.about",
            "settings.adb_test_session.preauth_permissions",
            "settings.adb_test_session.plugin_test_scope",
            "settings.adb_test_session.mcp_bridge",
            "settings.adb_test_session.playlist_grants",
        )
        for (route in routes) {
            val plan = UiNavigationPlanner.plan(
                UiHostSnapshot(currentPage = "home", currentTab = "home"),
                route,
            )
            assertTrue("Route '$route' should be reachable", plan.reachable)
            assertEquals(
                listOf(
                    UiNavigationPlanner.STEP_OPEN_SETTINGS,
                    UiNavigationPlanner.STEP_OPEN_SETTINGS_SUBPAGE,
                ),
                plan.steps.map { it.action },
            )
            assertEquals(route, plan.steps.last().to)
            assertEquals(route.removePrefix("settings."), plan.steps.last().params["subPage"])
        }

        val returnToRoot = UiNavigationPlanner.plan(
            UiHostSnapshot(
                currentPage = "settings.hifi_dsp",
                isSettingsOpen = true,
                settingsSubPage = "settings.hifi_dsp",
            ),
            "settings",
        )
        assertTrue(returnToRoot.reachable)
        assertEquals(listOf(UiNavigationPlanner.STEP_OPEN_SETTINGS_SUBPAGE), returnToRoot.steps.map { it.action })
        assertEquals("root", returnToRoot.steps.single().params["subPage"])
    }

    @Test
    fun `gates settings local_scanner strictly on active local folder source`() {
        val localPlan = UiNavigationPlanner.plan(
            UiHostSnapshot(
                currentPage = "home",
                currentTab = "home",
                activeSourceKind = UiSourceKind.LOCAL,
            ),
            "settings.local_scanner",
        )
        assertTrue(localPlan.reachable)
        assertEquals(
            listOf(
                UiNavigationPlanner.STEP_OPEN_SETTINGS,
                UiNavigationPlanner.STEP_OPEN_SETTINGS_SUBPAGE,
            ),
            localPlan.steps.map { it.action },
        )
        assertEquals("local_scanner", localPlan.steps.last().params["subPage"])

        for (nonLocal in listOf(UiSourceKind.SUBSONIC, UiSourceKind.PLUGIN, UiSourceKind.NONE)) {
            val blocked = UiNavigationPlanner.plan(
                UiHostSnapshot(
                    currentPage = "home",
                    currentTab = "home",
                    activeSourceKind = nonLocal,
                ),
                "settings.local_scanner",
            )
            assertFalse("Expected settings.local_scanner blocked for $nonLocal", blocked.reachable)
            assertEquals(UiNavErrorCodes.UNAVAILABLE_FOR_SOURCE, blocked.blockerCode)
        }
    }

    @Test
    fun `plans lyrics toggles share overlay targets and semantic dismiss for player and share sheet`() {
        val requiredIssue68Targets = listOf(
            "player.collapse",
            "player.lyrics.toggle_translation",
            "player.lyrics.toggle_romanization",
            "player.lyrics.share.sheet",
            "player.lyrics.share.close",
            "player.lyrics.share.selector",
            "player.lyrics.share.line",
            "player.lyrics.share.theme",
            "player.lyrics.share.toggle_translation",
            "player.lyrics.share.save_gallery",
            "player.lyrics.share.system_send",
            "player.lyrics.share.status",
        )
        for (id in requiredIssue68Targets) {
            assertNotNull("Expected target '$id' in catalog", UiTargetCatalogSpec.findTarget(id))
        }
        assertTrue(UiNavActions.DISMISS in requireNotNull(UiTargetCatalogSpec.findTarget("player")).supportedActions)
        assertTrue(UiNavActions.DISMISS in requireNotNull(UiTargetCatalogSpec.findTarget("player.lyrics.share")).supportedActions)

        val homeSnap = UiHostSnapshot(currentPage = "home", currentTab = "home")
        val togglePlan = UiNavigationPlanner.plan(homeSnap, "player.lyrics.toggle_translation")
        assertTrue(togglePlan.reachable)
        assertEquals(
            listOf(UiNavigationPlanner.STEP_EXPAND_PLAYER, UiNavigationPlanner.STEP_OPEN_LYRICS),
            togglePlan.steps.map { it.action },
        )

        val shareThemePlan = UiNavigationPlanner.plan(homeSnap, "player.lyrics.share.theme")
        assertTrue(shareThemePlan.reachable)
        assertEquals(
            listOf(
                UiNavigationPlanner.STEP_EXPAND_PLAYER,
                UiNavigationPlanner.STEP_OPEN_LYRICS,
                UiNavigationPlanner.STEP_OPEN_LYRICS_SHARE,
            ),
            shareThemePlan.steps.map { it.action },
        )

        val lyricsSnap = UiHostSnapshot(
            currentPage = "player.lyrics",
            currentTab = "home",
            isPlayerExpanded = true,
            isLyricsOpen = true,
        )
        val collapsePlan = UiNavigationPlanner.plan(lyricsSnap, "player.collapse")
        assertTrue(collapsePlan.reachable)
        assertTrue(collapsePlan.steps.isEmpty())

        val shareOpenSnap = lyricsSnap.copy(
            currentPage = "player.lyrics.share",
            isLyricsShareOpen = true,
            activeOverlay = "player.lyrics.share",
        )
        val dismissShareBack = UiNavigationPlannerOverlays.planSemanticDismiss(shareOpenSnap, "player.lyrics.share", "back")
        assertEquals(listOf(UiNavigationPlanner.STEP_CLOSE_LYRICS_SHARE), dismissShareBack.map { it.action })
        assertEquals("player.lyrics.share", dismissShareBack.single().targetId)

        val dismissShareButton = UiNavigationPlannerOverlays.planSemanticDismiss(shareOpenSnap, "player.lyrics.share.sheet", "button")
        assertEquals(listOf(UiNavigationPlanner.STEP_CLOSE_LYRICS_SHARE), dismissShareButton.map { it.action })
        assertEquals("player.lyrics.share.close", dismissShareButton.single().targetId)

        val dismissPlayer = UiNavigationPlannerOverlays.planSemanticDismiss(lyricsSnap, "player", "back")
        assertEquals(listOf(UiNavigationPlanner.STEP_COLLAPSE_PLAYER), dismissPlayer.map { it.action })
        assertEquals("player", dismissPlayer.single().targetId)
    }

    @Test
    fun `registers library albums item and canonical player subview header targets and resets detail or modal stacks`() {
        for (id in listOf("library.albums.item", "player.subview.header.current", "player.subview.header.more")) {
            assertNotNull("Expected target '$id' in catalog", UiTargetCatalogSpec.findTarget(id))
            assertTrue(
                "Expected target '$id' in feature coverage manifest",
                UiFeatureCoverageManifest.entries.any { it.targetId == id },
            )
        }

        val albumItemDesc = requireNotNull(UiTargetCatalogSpec.findTarget("library.albums.item"))
        assertEquals(listOf("library.albums"), albumItemDesc.supportedVia)
        assertTrue(listOf(UiNavActions.CLICK, UiNavActions.LONG_CLICK, "read", "locate").all { it in albumItemDesc.supportedActions })

        // Issue #76 #6: goto library.albums from library.album.detail (both library tab and home zoom overlay)
        val fromLibraryAlbumDetail = UiNavigationPlanner.plan(
            UiHostSnapshot(
                currentPage = "library.album.detail",
                currentTab = "library",
                currentEntityId = "alb-1",
                activeOverlay = "library.album.detail",
            ),
            "library.albums",
        )
        assertTrue(fromLibraryAlbumDetail.reachable)
        assertEquals(
            listOf(UiNavigationPlanner.STEP_SELECT_TAB, UiNavigationPlanner.STEP_OPEN_SUBPAGE),
            fromLibraryAlbumDetail.steps.map { it.action },
        )
        assertEquals("library", fromLibraryAlbumDetail.steps[0].params["tab"])
        assertEquals("library.albums", fromLibraryAlbumDetail.steps[1].params["subPage"])

        val fromHomeZoomToHome = UiNavigationPlanner.plan(
            UiHostSnapshot(
                currentPage = "library.album.detail",
                currentTab = "home",
                currentEntityId = "alb-1",
                activeOverlay = "library.album.detail",
            ),
            "home",
        )
        assertTrue(fromHomeZoomToHome.reachable)
        assertEquals(listOf(UiNavigationPlanner.STEP_SELECT_TAB), fromHomeZoomToHome.steps.map { it.action })
        assertEquals("home", fromHomeZoomToHome.steps.single().params["tab"])

        // Closing player/settings modal on same tab still resets underlying detail stack cleanly
        val fromPlayerOnLibraryToAlbums = UiNavigationPlanner.plan(
            UiHostSnapshot(
                currentPage = "player.controls",
                currentTab = "library",
                isPlayerExpanded = true,
            ),
            "library.albums",
        )
        assertTrue(fromPlayerOnLibraryToAlbums.reachable)
        assertEquals(
            listOf(
                UiNavigationPlanner.STEP_COLLAPSE_PLAYER,
                UiNavigationPlanner.STEP_SELECT_TAB,
                UiNavigationPlanner.STEP_OPEN_SUBPAGE,
            ),
            fromPlayerOnLibraryToAlbums.steps.map { it.action },
        )

        val toAlbumItem = UiNavigationPlanner.plan(
            UiHostSnapshot(currentPage = "home", currentTab = "home"),
            "library.albums.item",
            args = mapOf("albumId" to "alb-9", "title" to "Rumours"),
        )
        assertTrue(toAlbumItem.reachable)
        assertEquals(
            listOf(
                UiNavigationPlanner.STEP_SELECT_TAB,
                UiNavigationPlanner.STEP_OPEN_SUBPAGE,
                UiNavigationPlanner.STEP_SCROLL_TO_TARGET,
            ),
            toAlbumItem.steps.map { it.action },
        )
        assertEquals("alb-9", toAlbumItem.steps.last().params["albumId"])

        // Canonical compact header targets reuse active Lyrics or Queue subview without switching away
        val headerInLyrics = UiNavigationPlanner.plan(
            UiHostSnapshot(currentPage = "player.lyrics", currentTab = "home", isPlayerExpanded = true, isLyricsOpen = true),
            "player.subview.header.more",
        )
        assertTrue(headerInLyrics.reachable)
        assertTrue(headerInLyrics.steps.isEmpty())
    }

    @Test
    fun `plans tab roots to dismiss album detail or zoom overlays while staying no-op on clean tab root`() {
        val cleanHome = UiNavigationPlanner.plan(
            UiHostSnapshot(currentPage = "home", currentTab = "home"),
            "tab.home",
        )
        assertTrue(cleanHome.reachable)
        assertTrue("Clean home tab.home should return 0 steps (already_there)", cleanHome.steps.isEmpty())

        val homeWithZoomOverlay = UiNavigationPlanner.plan(
            UiHostSnapshot(
                currentPage = "library.album.detail",
                currentTab = "home",
                currentEntityId = "alb-7",
                activeOverlay = "library.album.detail",
            ),
            "tab.home",
        )
        assertTrue(homeWithZoomOverlay.reachable)
        assertEquals(listOf(UiNavigationPlanner.STEP_SELECT_TAB), homeWithZoomOverlay.steps.map { it.action })
        assertEquals("home", homeWithZoomOverlay.steps.single().params["tab"])

        val homePageWithZoomOverlayOnly = UiNavigationPlanner.plan(
            UiHostSnapshot(
                currentPage = "home",
                currentTab = "home",
                activeOverlay = "library.album.detail",
            ),
            "tab.home",
        )
        assertTrue(homePageWithZoomOverlayOnly.reachable)
        assertEquals(listOf(UiNavigationPlanner.STEP_SELECT_TAB), homePageWithZoomOverlayOnly.steps.map { it.action })
        assertEquals("home", homePageWithZoomOverlayOnly.steps.single().params["tab"])

        val libraryDetailToTabLibrary = UiNavigationPlanner.plan(
            UiHostSnapshot(
                currentPage = "library.album.detail",
                currentTab = "library",
                currentEntityId = "alb-7",
            ),
            "tab.library",
        )
        assertTrue(libraryDetailToTabLibrary.reachable)
        assertEquals(listOf(UiNavigationPlanner.STEP_SELECT_TAB), libraryDetailToTabLibrary.steps.map { it.action })
        assertEquals("library", libraryDetailToTabLibrary.steps.single().params["tab"])

        val homeToTabSearch = UiNavigationPlanner.plan(
            UiHostSnapshot(currentPage = "home", currentTab = "home"),
            "tab.search",
        )
        assertTrue(homeToTabSearch.reachable)
        assertEquals(listOf(UiNavigationPlanner.STEP_SELECT_TAB), homeToTabSearch.steps.map { it.action })
        assertEquals("search", homeToTabSearch.steps.single().params["tab"])

        val albumNoZoom = UiNavigationPlanner.plan(
            UiHostSnapshot(currentPage = "library.albums", currentTab = "library"),
            "library.album.detail",
            args = mapOf("albumId" to "alb-7", "noZoom" to "true"),
        )
        assertTrue(albumNoZoom.reachable)
        assertEquals(listOf(UiNavigationPlanner.STEP_OPEN_ITEM), albumNoZoom.steps.map { it.action })
        assertEquals("true", albumNoZoom.steps.single().params["noZoom"])
    }
}
