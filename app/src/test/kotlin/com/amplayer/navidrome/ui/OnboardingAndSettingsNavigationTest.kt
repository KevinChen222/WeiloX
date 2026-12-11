package com.amplayer.navidrome.ui

import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.designsystem.components.AmTopChromeMetrics
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.ui.settings.SettingsSubPageMetrics
import com.amplayer.navidrome.ui.settings.computeSettingsSubPageTopClearance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OnboardingAndSettingsNavigationTest {

    @Test
    fun onboardingStepDirectionPushesFromHubAndPopsBackToHub() {
        assertTrue(resolveOnboardingStepDirection(OnboardingStep.HUB, OnboardingStep.SUBSONIC_SERVER))
        assertTrue(resolveOnboardingStepDirection(OnboardingStep.HUB, OnboardingStep.PLUGIN_IMPORT))
        assertFalse(resolveOnboardingStepDirection(OnboardingStep.SUBSONIC_SERVER, OnboardingStep.HUB))
        assertFalse(resolveOnboardingStepDirection(OnboardingStep.PLUGIN_IMPORT, OnboardingStep.HUB))
        assertFalse(resolveOnboardingStepDirection(OnboardingStep.HUB, OnboardingStep.HUB))
    }

    @Test
    fun onboardingSubStepBackRespectsSubmittingAndActiveModals() {
        assertFalse(
            canHandleOnboardingSubStepBack(
                step = OnboardingStep.HUB,
                isSubmitting = false,
                hasPendingPluginPreview = false,
                isUrlDialogOpen = false,
            ),
        )
        assertTrue(
            canHandleOnboardingSubStepBack(
                step = OnboardingStep.SUBSONIC_SERVER,
                isSubmitting = false,
                hasPendingPluginPreview = false,
                isUrlDialogOpen = false,
            ),
        )
        assertTrue(
            canHandleOnboardingSubStepBack(
                step = OnboardingStep.PLUGIN_IMPORT,
                isSubmitting = false,
                hasPendingPluginPreview = false,
                isUrlDialogOpen = false,
            ),
        )
        assertFalse(
            canHandleOnboardingSubStepBack(
                step = OnboardingStep.SUBSONIC_SERVER,
                isSubmitting = true,
                hasPendingPluginPreview = false,
                isUrlDialogOpen = false,
            ),
        )
        assertFalse(
            canHandleOnboardingSubStepBack(
                step = OnboardingStep.PLUGIN_IMPORT,
                isSubmitting = false,
                hasPendingPluginPreview = true,
                isUrlDialogOpen = false,
            ),
        )
        assertFalse(
            canHandleOnboardingSubStepBack(
                step = OnboardingStep.PLUGIN_IMPORT,
                isSubmitting = false,
                hasPendingPluginPreview = false,
                isUrlDialogOpen = true,
            ),
        )
    }

    @Test
    fun onboardingSavedServerSubtitleHandlesRemoteLocalAndPluginWithoutMalformedAt() {
        val remote = ServerConfig(
            id = ServerId("srv-1"),
            name = "Home Library",
            primaryUrl = "https://music.example.com",
            username = "listener",
            kind = ServerKind.SUBSONIC,
        )
        val local = ServerConfig(
            id = ServerId("local:device"),
            name = "On-Device Music",
            primaryUrl = "content://example.test/tree/music",
            username = "local",
            kind = ServerKind.LOCAL_FOLDER,
        )
        val plugin = ServerConfig(
            id = ServerId("plugin:sample-source"),
            name = "Sample Audio Plugin",
            primaryUrl = "",
            username = "",
            kind = ServerKind.PLUGIN,
        )

        assertEquals(
            "listener @ https://music.example.com",
            formatOnboardingSavedServerSubtitle(remote, "Local · Music", "Audio Source Plugin"),
        )
        assertEquals(
            "Local · Music",
            formatOnboardingSavedServerSubtitle(local, "Local · Music", "Audio Source Plugin"),
        )
        assertEquals(
            "Audio Source Plugin",
            formatOnboardingSavedServerSubtitle(plugin, "Local · Music", "Audio Source Plugin"),
        )
    }

    @Test
    fun serverManagementSubPageResolvesAllSourceTypesAndFallsBackOnExternalDelete() {
        val remote = ServerConfig(
            id = ServerId("srv-remote"),
            name = "Home Navidrome",
            primaryUrl = "https://music.example.com",
            username = "listener",
            kind = ServerKind.SUBSONIC,
        )
        val local = ServerConfig(
            id = ServerId("local:music"),
            name = "Local Music",
            primaryUrl = "content://example.test/tree/music",
            username = "local",
            kind = ServerKind.LOCAL_FOLDER,
        )
        val pluginServer = ServerConfig(
            id = ServerId("plugin:sample-source"),
            name = "Sample Plugin",
            primaryUrl = "",
            username = "",
            kind = ServerKind.PLUGIN,
        )
        val installedPlugin = InstalledPlugin(
            pluginId = "sample-source",
            serverId = pluginServer.id,
            name = "Sample Plugin",
        )
        val allServers = listOf(remote, local, pluginServer)
        val allPlugins = listOf(installedPlugin)

        assertEquals(
            ServerManagementSubPage.Overview,
            resolveServerManagementSubPage(
                showAddServer = false,
                editServerId = null,
                editPluginId = null,
                servers = allServers,
                installedPlugins = allPlugins,
                hasPluginManager = true,
            ),
        )
        assertEquals(
            ServerManagementSubPage.AddRemoteServer,
            resolveServerManagementSubPage(
                showAddServer = true,
                editServerId = null,
                editPluginId = null,
                servers = allServers,
                installedPlugins = allPlugins,
                hasPluginManager = true,
            ),
        )
        assertEquals(
            ServerManagementSubPage.EditRemoteServer("srv-remote"),
            resolveServerManagementSubPage(
                showAddServer = false,
                editServerId = "srv-remote",
                editPluginId = null,
                servers = allServers,
                installedPlugins = allPlugins,
                hasPluginManager = true,
            ),
        )
        assertEquals(
            ServerManagementSubPage.LocalSourceDetail("local:music"),
            resolveServerManagementSubPage(
                showAddServer = false,
                editServerId = "local:music",
                editPluginId = null,
                servers = allServers,
                installedPlugins = allPlugins,
                hasPluginManager = true,
            ),
        )
        assertEquals(
            ServerManagementSubPage.PluginDetail("sample-source"),
            resolveServerManagementSubPage(
                showAddServer = false,
                editServerId = "plugin:sample-source",
                editPluginId = null,
                servers = allServers,
                installedPlugins = allPlugins,
                hasPluginManager = true,
            ),
        )
        assertEquals(
            ServerManagementSubPage.PluginDetail("sample-source"),
            resolveServerManagementSubPage(
                showAddServer = false,
                editServerId = null,
                editPluginId = "sample-source",
                servers = allServers,
                installedPlugins = allPlugins,
                hasPluginManager = true,
            ),
        )
        // Missing / externally deleted target falls back cleanly to Overview
        assertEquals(
            ServerManagementSubPage.Overview,
            resolveServerManagementSubPage(
                showAddServer = false,
                editServerId = "deleted-id",
                editPluginId = "deleted-plugin",
                servers = allServers,
                installedPlugins = allPlugins,
                hasPluginManager = true,
            ),
        )
    }

    @Test
    fun serverManagementNavForwardMatchesPushAndPop() {
        assertTrue(
            resolveServerManagementNavForward(
                from = ServerManagementSubPage.Overview,
                to = ServerManagementSubPage.AddRemoteServer,
            ),
        )
        assertTrue(
            resolveServerManagementNavForward(
                from = ServerManagementSubPage.Overview,
                to = ServerManagementSubPage.PluginDetail("sample-source"),
            ),
        )
        assertFalse(
            resolveServerManagementNavForward(
                from = ServerManagementSubPage.EditRemoteServer("srv-1"),
                to = ServerManagementSubPage.Overview,
            ),
        )
        assertFalse(
            resolveServerManagementNavForward(
                from = ServerManagementSubPage.LocalSourceDetail("local:1"),
                to = ServerManagementSubPage.Overview,
            ),
        )
        assertFalse(
            resolveServerManagementNavForward(
                from = ServerManagementSubPage.PluginDetail("sample-source"),
                to = ServerManagementSubPage.Overview,
            ),
        )
    }

    @Test
    fun settingsSubPageTopClearanceAccountsForStatusBarAndFloatingChrome() {
        val statusBar = 32.dp
        val expected = statusBar +
            AmTopChromeMetrics.TopOffset +
            AmTopChromeMetrics.ControlRowHeight +
            SettingsSubPageMetrics.TopContentExtraGap
        assertEquals(expected, computeSettingsSubPageTopClearance(statusBar))
    }

    @Test
    fun openSourceLibraryHelpersFormatAuthorsAndDistinctLicenses() {
        assertEquals(
            "Alice, Bob",
            formatOpenSourceLibraryAuthorLine(
                developerNames = listOf(" Alice ", "Bob", "Alice", "  "),
                organizationName = "Example Org",
            ),
        )
        assertEquals(
            "Example Org",
            formatOpenSourceLibraryAuthorLine(
                developerNames = listOf("  "),
                organizationName = " Example Org ",
            ),
        )
        assertNull(
            formatOpenSourceLibraryAuthorLine(
                developerNames = emptyList(),
                organizationName = "   ",
            ),
        )
        assertEquals(
            listOf("Apache-2.0", "MIT"),
            formatOpenSourceLibraryLicenseNames(listOf(" Apache-2.0 ", "MIT", "Apache-2.0", "")),
        )
    }
}
