package com.amplayer.navidrome.ui.server

import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerEndpoint
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.PluginAccountInfo
import com.amplayer.navidrome.core.source.PluginAuthSpec
import com.amplayer.navidrome.core.source.PluginAuthState
import com.amplayer.navidrome.core.source.PluginEndpointListCodec
import com.amplayer.navidrome.core.source.PluginEndpointListConfig
import com.amplayer.navidrome.core.source.PluginQrAuthSpec
import com.amplayer.navidrome.core.source.PluginUserVariableSpec
import com.amplayer.navidrome.core.source.PluginVariableType
import java.io.File
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickSourceSwitcherPresentationTest {

    private val navidromeAuthSpec = PluginAuthSpec(
        userVariables = persistentListOf(
            PluginUserVariableSpec(
                key = "endpoints",
                name = "Endpoints",
                type = PluginVariableType.ENDPOINT_LIST,
            ),
            PluginUserVariableSpec(
                key = "username",
                name = "Username",
                type = PluginVariableType.TEXT,
            ),
            PluginUserVariableSpec(
                key = "password",
                name = "Password",
                secret = true,
            ),
        ),
    )

    private fun navidromePlugin(
        instanceId: String,
        name: String,
        loggedIn: Boolean,
        username: String? = null,
        enabled: Boolean = true,
    ): InstalledPlugin {
        val scopeKey = "weilox.navidrome@$instanceId"
        return InstalledPlugin(
            pluginId = scopeKey,
            serverId = ServerId.forPlugin(scopeKey),
            name = name,
            version = "1.0.0",
            enabled = enabled,
            packageId = "weilox.navidrome",
            instanceId = instanceId,
            supportsMultiInstance = true,
            authSpec = navidromeAuthSpec,
            authState = PluginAuthState(
                loggedIn = loggedIn,
                account = username?.let { PluginAccountInfo(id = it, nickname = it) },
            ),
        )
    }

    @Test
    fun `unconfigured and logged-out plugins never report HEALTHY green dot`() {
        val unconfiguredNavidrome = navidromePlugin("inst_c58d007b", "Navidrome / OpenSubsonic", loggedIn = false)
        assertEquals(PluginReadiness.UNCONFIGURED, resolvePluginReadiness(unconfiguredNavidrome, hasConfiguredEndpoints = false))
        assertEquals(ServerHealthTone.NEUTRAL, resolvePluginHealthTone(unconfiguredNavidrome, hasConfiguredEndpoints = false))
        assertEquals(ServerHealthTone.NEUTRAL, resolvePluginHealthTone(unconfiguredNavidrome, hasConfiguredEndpoints = null))

        // Configured endpoints but auth expired / not signed in -> amber WARNING
        assertEquals(PluginReadiness.NEEDS_AUTH, resolvePluginReadiness(unconfiguredNavidrome, hasConfiguredEndpoints = true))
        assertEquals(ServerHealthTone.WARNING, resolvePluginHealthTone(unconfiguredNavidrome, hasConfiguredEndpoints = true))

        // Configured & signed in -> HEALTHY green
        val configuredNavidrome = navidromePlugin("mig_home", "home", loggedIn = true, username = "alice")
        assertEquals(PluginReadiness.READY, resolvePluginReadiness(configuredNavidrome, hasConfiguredEndpoints = true))
        assertEquals(ServerHealthTone.HEALTHY, resolvePluginHealthTone(configuredNavidrome, hasConfiguredEndpoints = true))
        assertEquals(ServerHealthTone.NEUTRAL, resolvePluginHealthTone(configuredNavidrome, hasConfiguredEndpoints = false))

        // Online plugin with QR auth when guest -> NEUTRAL grey (not green); when logged in -> HEALTHY green
        val guestOnline = InstalledPlugin(
            pluginId = "netease",
            name = "NetEase",
            authSpec = PluginAuthSpec(qrAuth = PluginQrAuthSpec()),
            authState = PluginAuthState(loggedIn = false),
        )
        assertEquals(ServerHealthTone.NEUTRAL, resolvePluginHealthTone(guestOnline))
        assertEquals(
            ServerHealthTone.HEALTHY,
            resolvePluginHealthTone(guestOnline.copy(authState = PluginAuthState(loggedIn = true))),
        )

        // Public zero-auth plugin -> HEALTHY green
        val publicPlugin = InstalledPlugin(pluginId = "public-radio", name = "Public Radio")
        assertEquals(ServerHealthTone.HEALTHY, resolvePluginHealthTone(publicPlugin))

        // ServerConfig wrapper respects plugin readiness
        val ghostServer = ServerConfig(
            id = unconfiguredNavidrome.serverId,
            name = unconfiguredNavidrome.name,
            primaryUrl = "",
            username = "",
            kind = ServerKind.PLUGIN,
        )
        assertEquals(ServerHealthTone.NEUTRAL, resolveServerHealthTone(ghostServer, runtime = null, pluginMeta = unconfiguredNavidrome))
        assertEquals(ServerHealthTone.NEUTRAL, resolveServerHealthTone(ghostServer, runtime = null, pluginMeta = null))
    }

    @Test
    fun `ghost unconfigured inst placeholder is hidden when configured siblings exist and kept otherwise`() {
        val ghost = navidromePlugin("inst_c58d007b", "Navidrome / OpenSubsonic", loggedIn = false)
        val home = navidromePlugin("mig_fc1c8f3a", "home", loggedIn = true, username = "alice")
        val mefun = navidromePlugin("mig_20b13132", "mefun", loggedIn = true, username = "bob")
        val netease = InstalledPlugin(pluginId = "netease", name = "NetEase Music")

        val servers = listOf(ghost, home, mefun, netease).map { p ->
            ServerConfig(id = p.serverId, name = p.name, primaryUrl = "", username = "", kind = ServerKind.PLUGIN)
        }
        val byServerId = listOf(ghost, home, mefun, netease).associateBy { it.serverId }
        val pkgNames = mapOf("weilox.navidrome" to "Navidrome / OpenSubsonic")

        // RMX5062 scenario: active = home -> ghost placeholder must be omitted, home & mefun in selfHosted, netease in otherPlugins
        val partition = partitionQuickSwitcherPlugins(
            pluginServers = servers,
            activeServerId = home.serverId,
            pluginsByServerId = byServerId,
            packageNamesById = pkgNames,
        )
        assertEquals(listOf("home", "mefun"), partition.selfHostedMultiInstance.map { it.name })
        assertEquals(listOf("NetEase Music"), partition.otherPlugins.map { it.name })

        // Single-instance scenario (no siblings): blank placeholder is NOT hidden
        val soloPartition = partitionQuickSwitcherPlugins(
            pluginServers = listOf(servers.first()),
            activeServerId = null,
            pluginsByServerId = mapOf(ghost.serverId to ghost),
            packageNamesById = pkgNames,
        )
        assertEquals(listOf("Navidrome / OpenSubsonic"), soloPartition.selfHostedMultiInstance.map { it.name })
    }

    @Test
    fun `multi-instance subtitle differentiates servers by package name, active host, user, or Not configured`() {
        val home = navidromePlugin("mig_home", "home", loggedIn = true, username = "alice")
        val mefun = navidromePlugin("mig_mefun", "mefun", loggedIn = true, username = "bob")
        val blank = navidromePlugin("inst_1111", "Navidrome / OpenSubsonic", loggedIn = false)

        val encodedEndpoints = PluginEndpointListCodec.encode(
            PluginEndpointListConfig(
                routeMode = EndpointRouteMode.AUTO,
                preferredEndpointId = "ep-1",
                endpoints = listOf(
                    ServerEndpoint(id = "ep-1", label = "", url = "https://music.home.tld:4533", enabled = true),
                ),
            ),
        )
        val homeEndpoint = extractEndpointDisplayInfo(home, mapOf("endpoints" to encodedEndpoints))
        assertTrue(homeEndpoint.hasConfiguredEndpoints)
        assertEquals("music.home.tld:4533", homeEndpoint.activeEndpointLabel)

        val homeSubtitle = formatMultiInstanceQuickSwitcherSubtitle(
            instanceName = "home",
            packageName = "Navidrome / OpenSubsonic",
            endpointInfo = homeEndpoint,
            pluginMeta = home,
            signedInLabel = "Signed In",
            notConfiguredLabel = "Not configured",
            notSignedInLabel = "Guest",
            pluginFallbackLabel = "Plugin Sources",
        )
        assertEquals("Navidrome / OpenSubsonic · music.home.tld:4533", homeSubtitle)

        val mefunSubtitle = formatMultiInstanceQuickSwitcherSubtitle(
            instanceName = "mefun",
            packageName = "Navidrome / OpenSubsonic",
            endpointInfo = null,
            pluginMeta = mefun,
            signedInLabel = "Signed In",
            notConfiguredLabel = "Not configured",
            notSignedInLabel = "Guest",
            pluginFallbackLabel = "Plugin Sources",
        )
        assertEquals("Navidrome / OpenSubsonic · bob", mefunSubtitle)

        // When instance name matches package name, do not duplicate the package prefix
        val blankSubtitle = formatMultiInstanceQuickSwitcherSubtitle(
            instanceName = "Navidrome / OpenSubsonic",
            packageName = "Navidrome / OpenSubsonic",
            endpointInfo = PluginEndpointDisplayInfo(hasConfiguredEndpoints = false),
            pluginMeta = blank,
            signedInLabel = "Signed In",
            notConfiguredLabel = "Not configured",
            notSignedInLabel = "Guest",
            pluginFallbackLabel = "Plugin Sources",
        )
        assertEquals("Not configured", blankSubtitle)
    }

    @Test
    fun `top pill title prefers custom instance display name over fallback`() {
        val home = navidromePlugin("mig_home", "home", loggedIn = true)
        val server = ServerConfig(
            id = home.serverId,
            name = "Navidrome / OpenSubsonic",
            primaryUrl = "",
            username = "",
            kind = ServerKind.PLUGIN,
        )
        assertEquals("home", resolveActiveSourcePillTitle(server, home, "Navidrome / OpenSubsonic"))
    }

    @Test
    fun `upgrade notice visibility and default bridge clearLegacyServers contract`() = runTest {
        assertFalse(shouldShowLegacyUpgradeNotice(activeServerIsLegacySubsonic = false, pendingLegacyCount = 0))
        assertTrue(shouldShowLegacyUpgradeNotice(activeServerIsLegacySubsonic = true, pendingLegacyCount = 0))
        assertTrue(shouldShowLegacyUpgradeNotice(activeServerIsLegacySubsonic = false, pendingLegacyCount = 2))
        assertEquals(Result.success(0), NoOpLegacyMigrationUiBridge.clearLegacyServers())
    }

    @Test
    fun `server overview card subtitle shows package name instead of generic Plugin Sources header`() {
        val homeLab = navidromePlugin("inst_home", "Home Lab", loggedIn = true)
        val studioNas = navidromePlugin("inst_studio", "Studio NAS", loggedIn = false)
        val appleMusic = InstalledPlugin(
            pluginId = "mf_apple_music",
            serverId = ServerId.forPlugin("mf_apple_music"),
            name = "Apple Music",
            version = "0.6.1",
            authSpec = PluginAuthSpec(qrAuth = PluginQrAuthSpec()),
            authState = PluginAuthState(loggedIn = false),
        )

        assertEquals(
            "Navidrome / OpenSubsonic · v1.0.0 · Signed In",
            formatPluginOverviewSubtitle(
                pluginMeta = homeLab,
                pluginPackageName = "Navidrome / OpenSubsonic",
                pluginFallbackLabel = "Plugin Sources",
                signedInAs = { "Signed in: $it" },
                signedInLabel = "Signed In",
                notConfiguredLabel = "Not configured",
                notSignedInLabel = "Guest",
            ),
        )
        assertEquals(
            "Navidrome / OpenSubsonic · v1.0.0 · Not configured",
            formatPluginOverviewSubtitle(
                pluginMeta = studioNas,
                pluginPackageName = "Navidrome / OpenSubsonic",
                pluginFallbackLabel = "Plugin Sources",
                signedInAs = { "Signed in: $it" },
                signedInLabel = "Signed In",
                notConfiguredLabel = "Not configured",
                notSignedInLabel = "Guest",
            ),
        )
        assertEquals(
            "Apple Music · v0.6.1 · Guest",
            formatPluginOverviewSubtitle(
                pluginMeta = appleMusic,
                pluginPackageName = null,
                pluginFallbackLabel = "Plugin Sources",
                signedInAs = { "Signed in: $it" },
                signedInLabel = "Signed In",
                notConfiguredLabel = "Not configured",
                notSignedInLabel = "Guest",
            ),
        )
    }

    @Test
    fun `no MochiAnchoredMenuOverlay caller nests verticalScroll inside overlay content`() {
        var root = File(System.getProperty("user.dir") ?: ".").canonicalFile
        repeat(6) {
            if (File(root, "settings.gradle.kts").isFile) return@repeat
            root = root.parentFile ?: return@repeat
        }
        val sourceRoots = listOf(File(root, "app/src/main/kotlin"), File(root, "core"))
            .filter { it.isDirectory }
        val violations = mutableListOf<String>()
        for (srcRoot in sourceRoots) {
            srcRoot.walkTopDown()
                .filter { it.isFile && it.extension == "kt" && "/src/main/" in it.invariantSeparatorsPath }
                .forEach { file ->
                    val text = file.readText()
                    if ("MochiAnchoredMenuOverlay(" in text && ".verticalScroll(" in text) {
                        violations += file.relativeTo(root).invariantSeparatorsPath
                    }
                }
        }
        assertTrue(
            "MochiAnchoredMenuOverlay already provides internal vertical scrolling; remove nested .verticalScroll(...) from: $violations",
            violations.isEmpty(),
        )
    }
}
