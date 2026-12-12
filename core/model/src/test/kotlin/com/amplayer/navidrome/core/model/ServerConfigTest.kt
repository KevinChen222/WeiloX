package com.amplayer.navidrome.core.model

import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerConfigTest {

    @Test
    fun serverConfigSupportsDualUrlAndPinnedCert() {
        val capabilities = OpenSubsonicCapabilities(
            isOpenSubsonic = true,
            serverType = "Navidrome",
            serverVersion = "0.55.0",
            formPostVersion = 1,
            transcodeOffsetVersion = 1,
            songLyricsVersion = 2,
            apiKeyAuthenticationVersion = 1,
        )

        val config = ServerConfig(
            id = ServerId("home-nas"),
            name = "Home Navidrome",
            primaryUrl = "http://192.168.1.10:4533/navidrome",
            fallbackUrl = "https://music.example.com/navidrome",
            username = "kevin",
            authMode = AuthMode.OPEN_SUBSONIC_API_KEY,
            isActive = true,
            allowInsecureHttp = true,
            pinnedCertSha256 = "sha256/AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
            musicFolderId = "1",
            capabilities = capabilities,
        )

        assertEquals("home-nas", config.id.value)
        assertEquals(listOf("https://music.example.com/navidrome"), config.fallbackUrls)
        assertTrue(config.hasFallbackUrl)
        val alternates = listOf("https://secondary.example.com/music", "https://tertiary.example.com/music")
        assertEquals(alternates, config.copy(fallbackUrls = alternates).fallbackUrls)
        assertFalse(config.copy(fallbackUrls = emptyList()).hasFallbackUrl)
        assertTrue(config.hasPinnedCertificate)
        assertTrue(config.capabilities.supportsFormPost)
        assertTrue(config.capabilities.supportsTranscodeOffset)
        assertTrue(config.capabilities.supportsSongLyrics)
        assertTrue(config.capabilities.supportsEnhancedSongLyrics)
        assertTrue(config.capabilities.supportsApiKeyAuth)
    }

    @Test
    fun capabilitiesFallbackToExtensionMapVersions() {
        val capabilities = OpenSubsonicCapabilities(
            isOpenSubsonic = true,
            supportedExtensions = persistentMapOf(
                OpenSubsonicCapabilities.EXT_FORM_POST to persistentListOf(1),
                OpenSubsonicCapabilities.EXT_SONG_LYRICS to persistentListOf(1),
                "customExt" to persistentListOf(1, 3),
            ),
        )

        assertTrue(capabilities.supportsFormPost)
        assertFalse(capabilities.supportsTranscodeOffset)
        assertTrue(capabilities.supportsSongLyrics)
        assertFalse(capabilities.supportsEnhancedSongLyrics)
        assertTrue(capabilities.supportsExtension("customExt", minVersion = 3))
        assertFalse(capabilities.supportsExtension("customExt", minVersion = 4))
    }

    @Test
    fun blankServerIdOrBlankRequiredFieldsThrow() {
        assertThrows(IllegalArgumentException::class.java) {
            ServerId("   ")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ServerConfig(
                id = ServerId("srv-1"),
                name = "Home",
                primaryUrl = "https://nas.local",
                fallbackUrl = "   ",
                username = "user",
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            ServerConfig(
                id = ServerId("srv-1"),
                name = "Home",
                primaryUrl = "https://nas.local",
                username = "user",
                pinnedCertSha256 = "",
            )
        }
    }

    @Test
    fun localFolderServerIdAndKindAreIdentifiedProperly() {
        val remoteId = ServerId("home-nas")
        val localId = ServerId("${ServerId.LOCAL_PREFIX}folder-1")
        val pluginId = ServerId.forPlugin("demo-source")

        assertEquals("local:", LOCAL_SERVER_ID_PREFIX)
        assertEquals(LOCAL_SERVER_ID_PREFIX, ServerId.LOCAL_PREFIX)
        assertEquals("plugin:", PLUGIN_SERVER_ID_PREFIX)
        assertEquals(PLUGIN_SERVER_ID_PREFIX, ServerId.PLUGIN_PREFIX)
        assertEquals("plugin:demo-source", pluginId.value)
        assertEquals("demo-source", pluginId.pluginIdOrNull)
        assertThrows(IllegalArgumentException::class.java) {
            ServerId.forPlugin("plugin:double-prefixed")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ServerId.forPlugin("bad:id")
        }
        assertEquals(null, remoteId.pluginIdOrNull)
        assertEquals(null, localId.pluginIdOrNull)

        assertFalse(remoteId.isLocalFolderId)
        assertFalse(remoteId.isPluginId)
        assertTrue(remoteId.isSubsonicServerId)

        assertTrue(localId.isLocalFolderId)
        assertFalse(localId.isPluginId)
        assertFalse(localId.isSubsonicServerId)

        assertFalse(pluginId.isLocalFolderId)
        assertTrue(pluginId.isPluginId)
        assertFalse(pluginId.isSubsonicServerId)

        val defaultRemote = ServerConfig(
            id = remoteId,
            name = "Home",
            primaryUrl = "https://nas.local",
            username = "user",
        )
        assertEquals(ServerKind.SUBSONIC, defaultRemote.kind)
        assertTrue(defaultRemote.isSubsonic)
        assertFalse(defaultRemote.isLocalFolder)
        assertFalse(defaultRemote.isPlugin)

        val localServer = ServerConfig(
            id = localId,
            name = "SD Card Music",
            primaryUrl = "content://com.android.externalstorage.documents/tree/primary%3AMusic",
            username = "本地音乐",
            kind = ServerKind.LOCAL_FOLDER,
            isActive = true,
        )
        assertEquals(ServerKind.LOCAL_FOLDER, localServer.kind)
        assertFalse(localServer.isSubsonic)
        assertTrue(localServer.isLocalFolder)
        assertFalse(localServer.isPlugin)
        assertTrue(localServer.resolvedEndpoints().isEmpty())

        val pluginServer = ServerConfig(
            id = pluginId,
            name = "Demo Plugin Source",
            kind = ServerKind.PLUGIN,
        )
        assertEquals(ServerKind.PLUGIN, pluginServer.kind)
        assertFalse(pluginServer.isSubsonic)
        assertFalse(pluginServer.isLocalFolder)
        assertTrue(pluginServer.isPlugin)
        assertEquals("", pluginServer.primaryUrl)
        assertEquals("", pluginServer.username)
        assertTrue(pluginServer.resolvedEndpoints().isEmpty())
    }

    @Test
    fun resolvedEndpointsMigratesLegacyUrlsAndAppliesPinOnlyToHttps() {
        val pin = "AA:BB:CC:DD"
        val legacy = ServerConfig(
            id = ServerId("legacy-dual"),
            name = "Legacy NAS",
            primaryUrl = "http://192.168.1.10:4533/navidrome",
            fallbackUrl = "https://music.example.com/navidrome",
            fallbackUrls = listOf(
                "https://music.example.com/navidrome",
                "https://backup.example.com:8443/navidrome",
            ),
            username = "kevin",
            allowInsecureHttp = true,
            pinnedCertSha256 = pin,
        )

        val resolved = legacy.resolvedEndpoints()
        assertEquals(3, resolved.size)

        assertEquals(ServerConfig.PRIMARY_ENDPOINT_ID, resolved[0].id)
        assertEquals("http://192.168.1.10:4533/navidrome", resolved[0].url)
        assertTrue(resolved[0].allowInsecureHttp)
        assertEquals(EndpointTlsMode.SYSTEM_DEFAULT, resolved[0].tlsMode)
        assertFalse(resolved[0].hasPinnedCertificate)
        assertEquals("192.168.1.10:4533", resolved[0].effectiveLabel)

        assertEquals("ep-fallback-1", resolved[1].id)
        assertEquals("https://music.example.com/navidrome", resolved[1].url)
        assertEquals(EndpointTlsMode.PINNED_SHA256, resolved[1].tlsMode)
        assertEquals(pin, resolved[1].pinnedCertSha256)
        assertTrue(resolved[1].hasPinnedCertificate)
        assertEquals("music.example.com", resolved[1].effectiveLabel)

        assertEquals("ep-fallback-2", resolved[2].id)
        assertEquals("https://backup.example.com:8443/navidrome", resolved[2].url)
        assertEquals(EndpointTlsMode.PINNED_SHA256, resolved[2].tlsMode)
        assertEquals(pin, resolved[2].pinnedCertSha256)
        assertEquals("backup.example.com:8443", resolved[2].effectiveLabel)

        val fallbackUrlOnly = ServerConfig(
            id = ServerId("legacy-single"),
            name = "Legacy Single",
            primaryUrl = "https://primary.example.com",
            fallbackUrl = "https://secondary.example.com",
            fallbackUrls = emptyList(),
            username = "kevin",
        )
        assertEquals(
            listOf("https://primary.example.com", "https://secondary.example.com"),
            fallbackUrlOnly.resolvedEndpoints().map { it.url },
        )
    }

    @Test
    fun explicitEndpointsPreserveMetadataEffectiveLabelAndPinnedDetection() {
        val lanEndpoint = ServerEndpoint(
            id = "ep-lan",
            label = " 局域网直连 ",
            url = "https://192.168.1.20:4533/navidrome",
            enabled = true,
            tlsMode = EndpointTlsMode.PINNED_SHA256,
            pinnedCertSha256 = "11:22:33:44",
            networkScope = EndpointNetworkScope.WIFI_OR_LAN,
        )
        val wanEndpoint = ServerEndpoint(
            id = "ep-wan",
            label = "",
            url = "https://music.example.com:443/navidrome",
            enabled = true,
            tlsMode = EndpointTlsMode.SYSTEM_DEFAULT,
            networkScope = EndpointNetworkScope.ANY,
        )
        val ipv6Endpoint = ServerEndpoint(
            id = "ep-v6",
            label = "",
            url = "https://[fd7a:115c:a1e0::1]:4533/navidrome",
            enabled = false,
            networkScope = EndpointNetworkScope.VPN,
        )
        val config = ServerConfig(
            id = ServerId("multi-ep"),
            name = "Home Emby Style",
            primaryUrl = lanEndpoint.url,
            fallbackUrl = wanEndpoint.url,
            fallbackUrls = listOf(wanEndpoint.url, ipv6Endpoint.url),
            username = "alice",
            pinnedCertSha256 = null,
            endpoints = listOf(lanEndpoint, wanEndpoint, ipv6Endpoint),
            routeMode = EndpointRouteMode.PREFER_PINNED,
            preferredEndpointId = "ep-lan",
        )

        assertEquals(listOf(lanEndpoint, wanEndpoint, ipv6Endpoint), config.resolvedEndpoints())
        assertTrue(config.hasPinnedCertificate)
        assertTrue(config.hasFallbackUrl)
        assertEquals("局域网直连", lanEndpoint.effectiveLabel)
        assertEquals("music.example.com", wanEndpoint.effectiveLabel)
        assertEquals("[fd7a:115c:a1e0::1]:4533", ipv6Endpoint.effectiveLabel)
        assertEquals("Any Network", EndpointNetworkScope.ANY.displayName)
        assertEquals("Wi-Fi / LAN", EndpointNetworkScope.WIFI_OR_LAN.displayName)
        assertEquals("Cellular", EndpointNetworkScope.CELLULAR.displayName)
        assertEquals("VPN / Mesh", EndpointNetworkScope.VPN.displayName)
        assertEquals("Auto Select", EndpointRouteMode.AUTO.displayName)
        assertEquals("Prefer Pinned", EndpointRouteMode.PREFER_PINNED.displayName)
        assertEquals("Pinned Only", EndpointRouteMode.LOCK_PINNED.displayName)

        assertThrows(IllegalArgumentException::class.java) {
            config.copy(endpoints = listOf(lanEndpoint, lanEndpoint.copy(url = "https://other.example.com")))
        }
        assertThrows(IllegalArgumentException::class.java) {
            config.copy(preferredEndpointId = "   ")
        }
    }
}
