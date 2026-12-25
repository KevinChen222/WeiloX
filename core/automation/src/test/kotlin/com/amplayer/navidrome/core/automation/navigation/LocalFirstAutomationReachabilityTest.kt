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
        assertFalse(snap.supportsDailyRecommendations)

        val dailyBlocked = UiNavigationPlanner.plan(snap, "library.daily_recommendations")
        assertFalse(dailyBlocked.reachable)
        assertEquals(UiNavErrorCodes.UNAVAILABLE_FOR_SOURCE, dailyBlocked.blockerCode)
    }

    @Test
    fun `local folder source enables daily recommendations and local_folder while gating unsupported remote features`() {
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
        assertTrue(localSnap.supportsDailyRecommendations)

        val daily = UiNavigationPlanner.plan(localSnap, "library.daily_recommendations")
        assertTrue("Daily recommendations must be reachable on LOCAL source", daily.reachable)
        assertEquals(UiNavigationPlanner.STEP_OPEN_SUBPAGE, daily.steps.last().action)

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
    fun `self-hosted plugin declaring capabilities reaches folders daily_recommendations and shares without SUBSONIC kind`() {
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
            supportsDailyRecommendations = true,
        )
        assertEquals("plugin", pluginSnap.serverKind)

        assertTrue(UiNavigationPlanner.plan(pluginSnap, "library.daily_recommendations").reachable)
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
}
