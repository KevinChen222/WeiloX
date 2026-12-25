package com.amplayer.navidrome.automation.ui

import com.amplayer.navidrome.core.automation.navigation.UiFeatureCoverageManifest
import com.amplayer.navidrome.core.automation.navigation.UiTargetCatalogSpec
import com.amplayer.navidrome.ui.LibrarySubPage
import com.amplayer.navidrome.ui.navigation.AppShellModalOverlay
import com.amplayer.navidrome.ui.navigation.BrowseRoute
import com.amplayer.navidrome.ui.player.NowPlayingSubView
import com.amplayer.navidrome.ui.settings.SettingsSubPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UiFeatureCoverageManifestTest {

    private val manifestByTargetId = UiFeatureCoverageManifest.entries.associateBy { it.targetId }

    @Test
    fun everyManifestEntryReferencesAKnownCatalogTarget() {
        assertTrue(UiFeatureCoverageManifest.entries.isNotEmpty())
        for (entry in UiFeatureCoverageManifest.entries) {
            val descriptor = UiTargetCatalogSpec.findTarget(entry.targetId)
            assertNotNull("Manifest entry '${entry.routeOrFeature}' references unknown target '${entry.targetId}'", descriptor)
        }
        val adbEntry = manifestByTargetId["settings.adb_test_session"]
        assertNotNull(adbEntry)
        assertFalse("settings.adb_test_session must be non-actionable", adbEntry!!.actionable)
        assertTrue(
            "settings.adb_test_session must be protectedFromMutation",
            UiTargetCatalogSpec.findTarget("settings.adb_test_session")!!.protectedFromMutation,
        )
    }

    @Test
    fun everySettingsSubPageIsCoveredByManifestAndCatalog() {
        for (subPage in SettingsSubPage.entries) {
            val targetId = subPage.automationPageId
            assertTrue("Missing catalog target '$targetId' for SettingsSubPage.$subPage", UiTargetCatalogSpec.isKnownTarget(targetId))
            val manifestEntry = manifestByTargetId[targetId]
            assertNotNull("Missing manifest coverage '$targetId' for SettingsSubPage.$subPage", manifestEntry)
            if (subPage.protectedFromMutation) {
                assertFalse("$targetId must be non-actionable", manifestEntry!!.actionable)
                assertTrue(
                    "$targetId must be protectedFromMutation",
                    UiTargetCatalogSpec.findTarget(targetId)!!.protectedFromMutation,
                )
            }
        }
    }

    @Test
    fun everyNowPlayingSubViewIsCoveredByManifestAndCatalog() {
        for (subView in NowPlayingSubView.entries) {
            val targetId = when (subView) {
                NowPlayingSubView.CONTROLS -> "player.controls"
                NowPlayingSubView.QUEUE -> "player.queue"
                NowPlayingSubView.LYRICS -> "player.lyrics"
            }
            assertTrue("Missing catalog target '$targetId' for NowPlayingSubView.$subView", UiTargetCatalogSpec.isKnownTarget(targetId))
            assertNotNull("Missing manifest coverage '$targetId' for NowPlayingSubView.$subView", manifestByTargetId[targetId])
        }
    }

    @Test
    fun everyAppShellModalOverlayIsAccountedFor() {
        for (overlay in AppShellModalOverlay.entries) {
            val mappedTarget: String? = when (overlay) {
                AppShellModalOverlay.NONE -> "home"
                AppShellModalOverlay.SETTINGS -> "settings"
                AppShellModalOverlay.SERVERS -> "servers"
                AppShellModalOverlay.DOWNLOADS -> "library.downloads"
                AppShellModalOverlay.LICENSES -> "settings.licenses"
            }
            assertNotNull(mappedTarget)
            assertTrue("Missing catalog target '$mappedTarget' for AppShellModalOverlay.$overlay", UiTargetCatalogSpec.isKnownTarget(mappedTarget!!))
            assertNotNull("Missing manifest coverage '$mappedTarget' for AppShellModalOverlay.$overlay", manifestByTargetId[mappedTarget])
        }
    }

    @Test
    fun everyLibrarySubPageSubclassIsCoveredByManifestAndCatalog() {
        val declared = LibrarySubPage::class.java.declaredClasses
            .filter { LibrarySubPage::class.java.isAssignableFrom(it) }
            .map { it.simpleName }
            .toSet()
        val expectedMapping = mapOf(
            "ALL_ALBUMS" to "library.albums",
            "ALL_SONGS" to "library.songs",
            "ALL_ARTISTS" to "library.artists",
            "ALL_PLAYLISTS" to "library.playlists",
            "ALL_GENRES" to "library.genres",
            "STARRED" to "library.starred",
            "MUSIC_FOLDERS" to "library.folders",
            "GENRE_ALBUMS" to "library.genre.detail",
            "ALL_PODCASTS" to "library.podcasts",
            "GENRE_DETAIL" to "library.genre.detail",
            "LOCAL_FOLDER" to "library.local_folder",
            "CUSTOM_SECTION" to "plugin.library.section",
        )
        assertEquals("New LibrarySubPage added without automation manifest coverage", expectedMapping.keys, declared)
        for ((name, targetId) in expectedMapping) {
            assertTrue("Missing catalog target '$targetId' for LibrarySubPage.$name", UiTargetCatalogSpec.isKnownTarget(targetId))
            assertNotNull("Missing manifest coverage '$targetId' for LibrarySubPage.$name", manifestByTargetId[targetId])
        }
    }

    @Test
    fun everyBrowseRouteSubclassIsCoveredByManifestAndCatalog() {
        val declared = BrowseRoute::class.java.declaredClasses
            .filter { BrowseRoute::class.java.isAssignableFrom(it) }
            .map { it.simpleName }
            .toSet()
        val expectedMapping = mapOf(
            "TabRoot" to "home",
            "LibrarySub" to "library",
            "DailyRecommendations" to "library.daily_recommendations",
            "AlbumDetail" to "library.album.detail",
            "ArtistDetail" to "library.artist.detail",
            "PlaylistDetail" to "library.playlist.detail",
            "PodcastDetail" to "library.podcast.detail",
        )
        assertEquals("New BrowseRoute added without automation manifest coverage", expectedMapping.keys, declared)
        for ((name, targetId) in expectedMapping) {
            assertTrue("Missing catalog target '$targetId' for BrowseRoute.$name", UiTargetCatalogSpec.isKnownTarget(targetId))
            assertNotNull("Missing manifest coverage '$targetId' for BrowseRoute.$name", manifestByTargetId[targetId])
        }
    }
}
