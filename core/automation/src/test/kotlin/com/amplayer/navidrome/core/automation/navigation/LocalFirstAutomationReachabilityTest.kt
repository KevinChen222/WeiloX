package com.amplayer.navidrome.core.automation.navigation

import com.amplayer.navidrome.core.automation.spi.UiHostSnapshot
import com.amplayer.navidrome.core.automation.spi.UiSourceKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalFirstAutomationReachabilityTest {

    @Test
    fun `default UiHostSnapshot uses NONE instead of SUBSONIC`() {
        val snap = UiHostSnapshot()
        assertEquals(UiSourceKind.NONE, snap.activeSourceKind)
        assertEquals("none", snap.serverKind)
        assertFalse(snap.supportsFullCatalogSync)
        assertFalse(snap.supportsMusicFolders)
        assertFalse(snap.supportsPodcasts)
        assertFalse(snap.supportsShareManagement)
    }

    @Test
    fun `local folder source enables local_folder while gating unsupported remote features`() {
        val localSnap = UiHostSnapshot(
            revision = 4L,
            currentPage = "home",
            currentTab = "home",
            activeSourceId = "local:device",
            activeSourceKind = UiSourceKind.LOCAL,
            hasLocalSource = true,
        )
        assertEquals("local_folder", localSnap.serverKind)
        assertTrue(localSnap.supportsFullCatalogSync)

        val localDir = UiNavigationPlanner.plan(localSnap, "library.local_folder")
        assertTrue(localDir.reachable)

        val foldersBlocked = UiNavigationPlanner.plan(localSnap, "library.folders")
        assertFalse(foldersBlocked.reachable)
        assertEquals(UiNavErrorCodes.UNAVAILABLE_FOR_SOURCE, foldersBlocked.blockerCode)

        val podcastsBlocked = UiNavigationPlanner.plan(localSnap, "library.podcasts")
        assertFalse(podcastsBlocked.reachable)
        assertEquals(UiNavErrorCodes.UNAVAILABLE_FOR_SOURCE, podcastsBlocked.blockerCode)

        val sharesBlocked = UiNavigationPlanner.plan(localSnap, "servers.shares")
        assertFalse(sharesBlocked.reachable)
        assertEquals(UiNavErrorCodes.UNAVAILABLE_FOR_SOURCE, sharesBlocked.blockerCode)
    }

    @Test
    fun `self-hosted plugin declaring capabilities reaches folders and shares without SUBSONIC kind`() {
        val pluginSnap = UiHostSnapshot(
            revision = 9L,
            currentPage = "home",
            currentTab = "home",
            activeSourceId = "plugin:weilox.navidrome@home",
            activeSourceKind = UiSourceKind.PLUGIN,
            pluginPackageId = "weilox.navidrome",
            pluginInstanceId = "home",
            installedPluginCount = 1,
            supportsFullCatalogSync = true,
            supportsMusicFolders = true,
            supportsPodcasts = false,
            supportsShareManagement = true,
        )
        assertEquals("plugin", pluginSnap.serverKind)

        assertTrue(UiNavigationPlanner.plan(pluginSnap, "library.folders").reachable)

        val sharesPlan = UiNavigationPlanner.plan(pluginSnap, "servers.shares")
        assertTrue(sharesPlan.reachable)
        assertEquals(
            listOf(UiNavigationPlanner.STEP_OPEN_SERVERS, UiNavigationPlanner.STEP_OPEN_SHARES),
            sharesPlan.steps.map { it.action },
        )

        val podcastsPlan = UiNavigationPlanner.plan(pluginSnap, "library.podcasts")
        assertFalse(podcastsPlan.reachable)
        assertEquals(UiNavErrorCodes.UNAVAILABLE_FOR_SOURCE, podcastsPlan.blockerCode)
    }

    @Test
    fun `servers plugin detail accepts pluginId serverId or packageId plus instanceId`() {
        val snap = UiHostSnapshot(revision = 2L, currentPage = "home", currentTab = "home")

        val byServerId = UiNavigationPlanner.plan(
            snap,
            "servers.plugin.detail",
            args = mapOf("serverId" to "plugin:weilox.navidrome@home"),
        )
        assertTrue(byServerId.reachable)
        assertEquals("weilox.navidrome@home", byServerId.steps.last().params["pluginId"])

        val byPackageAndInstance = UiNavigationPlanner.plan(
            snap,
            "servers.plugin.detail",
            args = mapOf("packageId" to "weilox.navidrome", "instanceId" to "office"),
        )
        assertTrue(byPackageAndInstance.reachable)
        assertEquals("weilox.navidrome@office", byPackageAndInstance.steps.last().params["pluginId"])

        val missing = UiNavigationPlanner.plan(snap, "servers.plugin.detail")
        assertFalse(missing.reachable)
        assertEquals(UiNavErrorCodes.MISSING_REQUIRED_PARAM, missing.blockerCode)
    }

    @Test
    fun `onboarding and servers shares are registered in catalog and feature coverage manifest`() {
        assertNotNull(UiTargetCatalogSpec.findTarget("onboarding"))
        assertNotNull(UiTargetCatalogSpec.findTarget("servers.shares"))
        assertTrue(UiFeatureCoverageManifest.entries.any { it.targetId == "onboarding" })
        assertTrue(UiFeatureCoverageManifest.entries.any { it.targetId == "servers.shares" })

        val onboardingPlan = UiNavigationPlanner.plan(
            UiHostSnapshot(currentPage = "onboarding", activeSourceKind = UiSourceKind.NONE),
            "onboarding",
        )
        assertTrue(onboardingPlan.reachable)
        assertTrue(onboardingPlan.steps.isEmpty())
    }

    @Test
    fun `album and playlist detail controls, home hero card, and quick switcher items are registered and plannable`() {
        val expectedTargets = listOf(
            "home.hero.card",
            "library.album.detail.back",
            "library.album.detail.share",
            "library.album.detail.more",
            "library.album.detail.play",
            "library.album.detail.shuffle",
            "library.album.detail.artist",
            "library.album.detail.track",
            "library.album.detail.track_more",
            "library.playlist.detail.play",
            "library.playlist.detail.shuffle",
            "servers.quick_switcher.item",
        )
        for (id in expectedTargets) {
            assertNotNull("Expected target '$id' in catalog", UiTargetCatalogSpec.findTarget(id))
        }

        val albumSnap = UiHostSnapshot(
            revision = 5L,
            currentPage = "library.album.detail",
            currentTab = "library",
            currentEntityId = "alb-1",
            activeSourceId = "local:device",
            activeSourceKind = UiSourceKind.LOCAL,
        )
        val albumPlayPlan = UiNavigationPlanner.plan(albumSnap, "library.album.detail.play")
        assertTrue(albumPlayPlan.reachable)
        assertEquals(listOf(UiNavigationPlanner.STEP_SCROLL_TO_TARGET), albumPlayPlan.steps.map { it.action })

        val albumTrackPlan = UiNavigationPlanner.plan(albumSnap, "library.album.detail.track", mapOf("index" to "2"))
        assertTrue(albumTrackPlan.reachable)
        assertEquals(listOf(UiNavigationPlanner.STEP_SCROLL_TO_ITEM), albumTrackPlan.steps.map { it.action })

        val playlistSnap = UiHostSnapshot(
            revision = 6L,
            currentPage = "library.playlist.detail",
            currentTab = "library",
            currentEntityId = "pl-1",
            activeSourceId = "local:device",
            activeSourceKind = UiSourceKind.LOCAL,
        )
        val playlistPlayPlan = UiNavigationPlanner.plan(playlistSnap, "library.playlist.detail.play")
        assertTrue(playlistPlayPlan.reachable)
        assertEquals(listOf(UiNavigationPlanner.STEP_SCROLL_TO_TARGET), playlistPlayPlan.steps.map { it.action })

        val homeSnap = UiHostSnapshot(
            revision = 7L,
            currentPage = "home",
            currentTab = "home",
            activeSourceId = "local:device",
            activeSourceKind = UiSourceKind.LOCAL,
        )
        val heroPlan = UiNavigationPlanner.plan(homeSnap, "home.hero.card", mapOf("index" to "0"))
        assertTrue(heroPlan.reachable)
        assertEquals(listOf(UiNavigationPlanner.STEP_SCROLL_TO_TARGET), heroPlan.steps.map { it.action })
    }
}
