package com.amplayer.navidrome.backup

import com.amplayer.navidrome.core.model.AudioBufferProfile
import com.amplayer.navidrome.core.model.AudioOutputBackendPreference
import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.CacheRefreshPreset
import com.amplayer.navidrome.core.model.DsdOutputMode
import com.amplayer.navidrome.core.model.EndpointNetworkScope
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.EndpointTlsMode
import com.amplayer.navidrome.core.model.OpenSubsonicCapabilities
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerEndpoint
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.source.PluginBackupEntry
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.subsonic.ServerBackupEntry
import com.amplayer.navidrome.core.subsonic.ServerDraft
import com.amplayer.navidrome.core.subsonic.ServerRepository
import com.amplayer.navidrome.local.LocalScannerConfig
import java.io.ByteArrayInputStream
import java.util.Base64
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupManagerTest {

    @Test
    fun roundTripPreservesSettingsAndCompleteServerProfiles() = runBlocking {
        val password = "<password>"
        val apiKey = "<api-key>"
        val remote = ServerConfig(
            id = ServerId("password-server"),
            name = "Home NAS",
            primaryUrl = "http://music.example.com:4533/navidrome",
            fallbackUrl = "https://music.example.com/navidrome",
            username = "listener",
            authMode = AuthMode.SUBSONIC_TOKEN_SALT,
            allowInsecureHttp = true,
            pinnedCertSha256 = List(32) { "AB" }.joinToString(":"),
            musicFolderId = "folder-42",
            capabilities = OpenSubsonicCapabilities(
                isOpenSubsonic = true,
                serverType = "navidrome",
                serverVersion = "0.64.2",
                apiVersion = "1.16.2",
                formPostVersion = 1,
                transcodeOffsetVersion = 1,
                songLyricsVersion = 2,
                apiKeyAuthenticationVersion = 1,
                supportedExtensions = persistentMapOf("formPost" to persistentListOf(1, 2)),
            ),
        )
        val entries = listOf(
            ServerBackupEntry(remote, password),
            ServerBackupEntry(
                remote.copy(id = ServerId("key-server"), authMode = AuthMode.OPEN_SUBSONIC_API_KEY, isActive = true),
                apiKey,
            ),
            ServerBackupEntry(
                ServerConfig(
                    id = ServerId("local:library"),
                    name = "Device music",
                    primaryUrl = "local-folders-v1:[{\"uri\":\"content://test/tree/music\",\"displayName\":\"Music\"}]",
                    username = "本地音乐",
                    kind = ServerKind.LOCAL_FOLDER,
                ),
                null,
            ),
        )
        val settings = AmPlayerBackupPayload(
            exportedAtEpochMs = 1_735_000_000_000L,
            themeModeName = "OLED_BLACK",
            glassTierName = "ULTRA_LIQUID_GLASS",
            wifiProfileKey = "raw:0",
            cellularProfileKey = "opus:160",
            replayGainModeName = "ALBUM",
            replayGainPreAmpDb = -1.5,
            crossfadeDurationSec = 6,
            lyricsShowTranslation = true,
            lyricsShowRomanization = true,
            lyricsEnableLrcLib = true,
            lyricsEnableAmllTtmlDb = false,
            otherCacheLimitMb = 512,
            cacheRefreshPresetName = "DATA_SAVER",
        )

        val original = BackupManager.withServers(settings, TestServerRepository(entries))
        val encoded = BackupManager.encode(original)
        val decoded = BackupManager.decode(encoded).getOrThrow()
        assertEquals(original, decoded)
        assertEquals(settings, decoded.copy(servers = emptyList()))
        assertEquals(5, decoded.schemaVersion)
        assertTrue(encoded.contains(password))
        assertTrue(encoded.contains(apiKey))
        assertFalse(decoded.toString().contains(password))
        assertFalse(decoded.toString().contains(apiKey))

        val target = TestServerRepository()
        BackupManager.restoreServers(decoded, target)
        val expectedRestored = entries.map { entry ->
            if (entry.config.isLocalFolder) entry
            else entry.copy(config = entry.config.copy(endpoints = entry.config.resolvedEndpoints()))
        }
        assertEquals(expectedRestored, target.restored)
    }

    @Test
    fun v3RoundTripPreservesMultiEndpointsPerRouteSecurityNetworkScopesAndRouteMode() = runBlocking {
        val pinLan = List(32) { "AA" }.joinToString(":")
        val pinVpn = List(32) { "BB" }.joinToString(":")
        val endpoints = listOf(
            ServerEndpoint(
                id = "ep-lan",
                label = "家庭局域网",
                url = "http://192.168.1.10:4533/navidrome",
                enabled = true,
                allowInsecureHttp = true,
                tlsMode = EndpointTlsMode.SYSTEM_DEFAULT,
                pinnedCertSha256 = null,
                networkScope = EndpointNetworkScope.WIFI_OR_LAN,
            ),
            ServerEndpoint(
                id = "ep-lan-tls",
                label = "局域网自签",
                url = "https://192.168.1.10:4534",
                enabled = true,
                allowInsecureHttp = false,
                tlsMode = EndpointTlsMode.PINNED_SHA256,
                pinnedCertSha256 = pinLan,
                networkScope = EndpointNetworkScope.WIFI_OR_LAN,
            ),
            ServerEndpoint(
                id = "ep-vpn",
                label = "Tailscale",
                url = "https://nas.ts.net:4533",
                enabled = true,
                allowInsecureHttp = false,
                tlsMode = EndpointTlsMode.PINNED_SHA256,
                pinnedCertSha256 = pinVpn,
                networkScope = EndpointNetworkScope.VPN,
            ),
            ServerEndpoint(
                id = "ep-public",
                label = "公网反代",
                url = "https://music.example.com",
                enabled = false,
                allowInsecureHttp = false,
                tlsMode = EndpointTlsMode.SYSTEM_DEFAULT,
                pinnedCertSha256 = null,
                networkScope = EndpointNetworkScope.CELLULAR,
            ),
        )
        val server = ServerConfig(
            id = ServerId("multi-route-nas"),
            name = "Home Multi-Route",
            primaryUrl = endpoints.first().url,
            fallbackUrl = endpoints[1].url,
            fallbackUrls = endpoints.drop(1).map { it.url },
            username = "alice",
            isActive = true,
            allowInsecureHttp = true,
            pinnedCertSha256 = null,
            endpoints = endpoints,
            routeMode = EndpointRouteMode.PREFER_PINNED,
            preferredEndpointId = "ep-vpn",
        )
        val entries = listOf(ServerBackupEntry(server, "pw-multi"))
        val payload = BackupManager.withServers(
            AmPlayerBackupPayload(
                otherCacheLimitMb = 1024,
                cacheRefreshPresetName = encodeBackupCacheRefreshPreset(CacheRefreshPreset.FAST),
            ),
            TestServerRepository(entries),
        )

        val encoded = BackupManager.encode(payload)
        val decoded = BackupManager.decode(encoded).getOrThrow()
        assertEquals(5, decoded.schemaVersion)
        assertEquals(1024, decoded.otherCacheLimitMb)
        assertEquals("FAST", decoded.cacheRefreshPresetName)

        val target = TestServerRepository()
        BackupManager.restoreServers(decoded, target)
        val restored = target.restored.single().config
        assertEquals(endpoints, restored.endpoints)
        assertEquals(EndpointRouteMode.PREFER_PINNED, restored.routeMode)
        assertEquals("ep-vpn", restored.preferredEndpointId)
        assertNull("Mixed per-endpoint TLS pins must not collapse to a misleading single top-level pin", restored.pinnedCertSha256)
    }

    @Test
    fun assessV2ExportProducesLosslessV2WhenAllEndpointsShareSinglePinAndHttpPolicy() = runBlocking {
        val uniformPin = List(32) { "CC" }.joinToString(":")
        val server = ServerConfig(
            id = ServerId("uniform-srv"),
            name = "Uniform NAS",
            primaryUrl = "https://lan.example.com:4533",
            fallbackUrl = "https://wan.example.com:4533",
            fallbackUrls = listOf("https://wan.example.com:4533"),
            username = "alice",
            isActive = true,
            allowInsecureHttp = false,
            pinnedCertSha256 = uniformPin,
            endpoints = listOf(
                ServerEndpoint(
                    id = "ep-1",
                    label = "LAN",
                    url = "https://lan.example.com:4533",
                    enabled = true,
                    allowInsecureHttp = false,
                    tlsMode = EndpointTlsMode.PINNED_SHA256,
                    pinnedCertSha256 = uniformPin,
                ),
                ServerEndpoint(
                    id = "ep-2",
                    label = "WAN",
                    url = "https://wan.example.com:4533",
                    enabled = true,
                    allowInsecureHttp = false,
                    tlsMode = EndpointTlsMode.PINNED_SHA256,
                    pinnedCertSha256 = uniformPin,
                ),
            ),
        )
        val v3 = BackupManager.withServers(
            AmPlayerBackupPayload(otherCacheLimitMb = 512, cacheRefreshPresetName = "FAST"),
            TestServerRepository(listOf(ServerBackupEntry(server, "pw"))),
        )

        val assessment = BackupManager.assessV2Export(v3)
        assertTrue(assessment is V2ExportAssessment.Lossless)
        val v2 = (assessment as V2ExportAssessment.Lossless).payload
        assertEquals(2, v2.schemaVersion)
        assertNull(v2.otherCacheLimitMb)
        assertNull(v2.cacheRefreshPresetName)
        val profile = v2.servers.single()
        assertEquals("https://lan.example.com:4533", profile.primaryUrl)
        assertEquals(listOf("https://wan.example.com:4533"), profile.fallbackUrls)
        assertEquals(uniformPin, profile.pinnedCertSha256)
        assertTrue(profile.endpoints.isEmpty())

        // The lossless v2 payload must decode & restore cleanly
        val decodedV2 = BackupManager.decode(BackupManager.encode(v2)).getOrThrow()
        assertEquals(2, decodedV2.schemaVersion)
    }

    @Test
    fun assessV2ExportWarnsOnMixedPerEndpointTlsOrHttpAndOffersV3OrPrimaryOnlyV2() = runBlocking {
        val pinLan = List(32) { "DD" }.joinToString(":")
        val mixedServer = ServerConfig(
            id = ServerId("mixed-srv"),
            name = "Mixed Security NAS",
            primaryUrl = "http://192.168.1.5:4533",
            fallbackUrl = "https://nas.example.com",
            fallbackUrls = listOf("https://nas.example.com", "https://lan.local:4533"),
            username = "alice",
            isActive = true,
            allowInsecureHttp = true,
            endpoints = listOf(
                ServerEndpoint(
                    id = "ep-http",
                    label = "LAN HTTP",
                    url = "http://192.168.1.5:4533",
                    enabled = true,
                    allowInsecureHttp = true,
                    tlsMode = EndpointTlsMode.SYSTEM_DEFAULT,
                ),
                ServerEndpoint(
                    id = "ep-public",
                    label = "Public CA",
                    url = "https://nas.example.com",
                    enabled = true,
                    allowInsecureHttp = false,
                    tlsMode = EndpointTlsMode.SYSTEM_DEFAULT,
                ),
                ServerEndpoint(
                    id = "ep-selfsigned",
                    label = "LAN Self-Signed",
                    url = "https://lan.local:4533",
                    enabled = true,
                    allowInsecureHttp = false,
                    tlsMode = EndpointTlsMode.PINNED_SHA256,
                    pinnedCertSha256 = pinLan,
                ),
            ),
            routeMode = EndpointRouteMode.PREFER_PINNED,
            preferredEndpointId = "ep-public",
        )
        val v3 = BackupManager.withServers(
            AmPlayerBackupPayload(),
            TestServerRepository(listOf(ServerBackupEntry(mixedServer, "pw"))),
        )

        val assessment = BackupManager.assessV2Export(v3)
        assertTrue(assessment is V2ExportAssessment.RequiresDecision)
        val decision = assessment as V2ExportAssessment.RequiresDecision
        assertEquals(1, decision.issues.size)
        assertEquals("Mixed Security NAS", decision.issues.single().serverName)
        assertTrue(V2DowngradeIssueKind.MIXED_HTTP_POLICY in decision.issues.single().reasons)
        assertTrue(V2DowngradeIssueKind.MIXED_TLS_MODES in decision.issues.single().reasons)

        // Full v5 retains all 3 endpoints
        assertEquals(5, decision.fullPayload.schemaVersion)
        assertEquals(3, decision.fullPayload.servers.single().endpoints.size)

        // Primary-only v2 uses preferred endpoint ("ep-public") with its exact TLS/HTTP policy
        assertEquals(2, decision.primaryOnlyV2Payload.schemaVersion)
        val v2Profile = decision.primaryOnlyV2Payload.servers.single()
        assertEquals("https://nas.example.com", v2Profile.primaryUrl)
        assertTrue(v2Profile.fallbackUrls.isEmpty())
        assertFalse(v2Profile.allowInsecureHttp)
        assertNull(v2Profile.pinnedCertSha256)
        assertTrue(BackupManager.decode(BackupManager.encode(decision.primaryOnlyV2Payload)).isSuccess)
    }

    @Test
    fun futureUnsupportedSchemaVersionFailsGracefully() {
        val invalid = """{"schemaVersion":99,"themeModeName":"LIGHT"}"""
        assertTrue(BackupManager.decode(invalid).isFailure)
    }

    @Test
    fun legacyBackupAppliesNoServerChangesWithOrWithoutExplicitVersion() = runBlocking {
        val legacyJson = """
            {
              "schemaVersion": 1,
              "exportedAtEpochMs": 1735000000000,
              "themeModeName": "LIGHT",
              "glassTierName": "ULTRA_LIQUID_GLASS",
              "backdropStyleName": "COVER_BLUR",
              "albumBackdropBlurEnabled": true,
              "albumBackdropBlurRadiusDp": 36.0,
              "servers": [{
                "name": "Home NAS",
                "primaryUrl": "https://music.example.com",
                "username": "listener",
                "authModeName": "SUBSONIC_TOKEN_SALT"
              }]
            }
        """.trimIndent()
        val target = TestServerRepository()
        for (json in listOf(legacyJson, legacyJson.replace("\"schemaVersion\": 1,", ""))) {
            val decoded = BackupManager.decode(json).getOrThrow()
            assertEquals(1, decoded.schemaVersion)
            assertEquals("LIGHT", decoded.themeModeName)
            assertEquals("ULTRA_LIQUID_GLASS", decoded.glassTierName)
            assertEquals("Home NAS", decoded.servers.single().name)
            BackupManager.restoreServers(decoded, target)
        }
        BackupManager.restoreServers(AmPlayerBackupPayload(), target)
        assertEquals(0, target.restoreCalls)
        assertEquals("ULTRA_LIQUID_GLASS", AmPlayerBackupPayload().glassTierName)
    }

    @Test
    fun versionTwoRejectsAnIncompleteProfileBeforeCallingTheRepository() = runBlocking {
        val profile = BackupServerProfile(
            name = "Home NAS",
            primaryUrl = "https://music.example.com",
            username = "listener",
            authModeName = AuthMode.SUBSONIC_TOKEN_SALT.name,
            credential = "<password>",
        )
        val payload = AmPlayerBackupPayload(
            schemaVersion = AmPlayerBackupPayload.V2_SCHEMA_VERSION,
            servers = listOf(profile.copy(id = "complete"), profile),
        )
        val target = TestServerRepository()

        assertTrue(runCatching { BackupManager.restoreServers(payload, target) }.isFailure)
        assertEquals(0, target.restoreCalls)
    }

    @Test
    fun unrelatedJsonCannotOverwriteSettingsWithDefaults() {
        val unrelated = listOf(
            "{}",
            """{"title":"unrelated"}""",
            """{"schemaVersion":1,"title":"unrelated"}""",
            """{"schemaVersion":2,"servers":[]}""",
            """{"schemaVersion":3,"servers":[]}""",
            """{"themeModeName":"LIGHT"}""",
            """{"exportedAtEpochMs":1,"title":"unrelated"}""",
        )
        unrelated.forEach { assertTrue(BackupManager.decode(it).isFailure) }
    }

    @Test
    fun readRejectsInvalidServersAndInvalidV3EndpointSettingsBeforeConfirmation() {
        val profile = BackupServerProfile(
            name = "Home NAS",
            primaryUrl = "https://music.example.com",
            username = "listener",
            authModeName = AuthMode.SUBSONIC_TOKEN_SALT.name,
            id = "server",
            isActive = true,
            credential = "<password>",
        )
        val invalid = listOf(
            listOf(profile.copy(id = null)),
            listOf(profile.copy(name = "")),
            listOf(profile.copy(authModeName = "unsupported")),
            listOf(profile.copy(kindName = "unsupported")),
            listOf(profile.copy(credential = null)),
            listOf(profile.copy(credential = " ")),
            listOf(profile.copy(isActive = false)),
            listOf(profile, profile.copy(id = "other")),
            listOf(profile, profile.copy(isActive = false)),
            listOf(profile.copy(primaryUrl = "http://music.example.com")),
            listOf(profile.copy(primaryUrl = "https://music.example.com?a=1")),
            listOf(profile.copy(primaryUrl = "https://music.example.com/app/#/login")),
            listOf(profile.copy(primaryUrl = "https://user:pass@music.example.com")),
            listOf(profile.copy(fallbackUrl = "file:///tmp")),
            listOf(profile.copy(fallbackUrls = listOf("file:///tmp"))),
            listOf(profile.copy(fallbackUrls = listOf("https://b1.example.com?x=1"))),
            listOf(profile.copy(fallbackUrls = listOf("https://b1.example.com#frag"))),
            listOf(profile.copy(fallbackUrls = listOf(" "))),
            listOf(profile.copy(fallbackUrls = listOf("https://b1.example.com", "https://b1.example.com"))),
            listOf(profile.copy(fallbackUrls = listOf("https://b1.example.com", "https://B1.example.com:443/rest/"))),
            listOf(profile.copy(pinnedCertSha256 = "not-a-pin")),
            listOf(profile.copy(
                id = "local:library",
                kindName = "LOCAL_FOLDER",
                credential = null,
                primaryUrl = "local-folders-v1:[{}]",
            )),
            // v3 endpoint validation failures
            listOf(profile.copy(routeModeName = "BOGUS_MODE")),
            listOf(profile.copy(
                endpoints = listOf(
                    BackupServerEndpoint(id = "ep-1", url = "https://music.example.com", enabled = false),
                ),
            )),
            listOf(profile.copy(
                endpoints = listOf(
                    BackupServerEndpoint(id = "ep-1", url = "http://music.example.com", allowInsecureHttp = true, tlsModeName = "PINNED_SHA256", pinnedCertSha256 = List(32) { "AA" }.joinToString(":")),
                ),
            )),
            listOf(profile.copy(
                endpoints = listOf(
                    BackupServerEndpoint(id = "ep-1", url = "https://music.example.com", networkScopeName = "SATELLITE"),
                ),
            )),
        )
        for (profiles in invalid) {
            val encoded = BackupManager.encode(AmPlayerBackupPayload(servers = profiles))
            assertTrue(BackupManager.readFromStream(encoded.byteInputStream()).isFailure)
        }

        // Invalid Stage 1 cache preference values must also fail validation
        assertTrue(BackupManager.decode(BackupManager.encode(AmPlayerBackupPayload(otherCacheLimitMb = 10))).isFailure)
        assertTrue(BackupManager.decode(BackupManager.encode(AmPlayerBackupPayload(cacheRefreshPresetName = "TURBO"))).isFailure)
    }

    @Test
    fun boundedInputAcceptsTheLimitAndClosesAfterReadingOnlyOneExtraByte() {
        val payload = AmPlayerBackupPayload()
        val doc = BackupManager.encode(payload)
        val atLimit = doc.padEnd(BackupManager.MAX_BACKUP_BYTES).toByteArray()
        assertEquals(payload, BackupManager.readFromStream(atLimit.inputStream()).getOrThrow())

        val oversized = object : ByteArrayInputStream(atLimit + ByteArray(10)) {
            var closed = false
            val bytesRead: Int get() = pos
            override fun close() {
                closed = true
            }
        }
        assertTrue(BackupManager.readFromStream(oversized).isFailure)
        assertEquals(BackupManager.MAX_BACKUP_BYTES + 1, oversized.bytesRead)
        assertTrue(oversized.closed)
    }

    @Test
    fun roundTripPreservesZeroOneAndMultipleFallbackUrlsInOrder() = runBlocking {
        val noFallbacks = ServerConfig(
            id = ServerId("no-fallbacks"),
            name = "Direct Server",
            primaryUrl = "https://primary.example.com",
            fallbackUrl = null,
            fallbackUrls = emptyList(),
            username = "listener",
            isActive = true,
        )
        val singleFallback = ServerConfig(
            id = ServerId("single-fallback"),
            name = "Single Fallback",
            primaryUrl = "https://primary-one.example.com",
            fallbackUrl = "https://backup-one.example.com",
            fallbackUrls = listOf("https://backup-one.example.com"),
            username = "listener",
        )
        val multiFallbacks = ServerConfig(
            id = ServerId("multi-fallbacks"),
            name = "Multi Fallback",
            primaryUrl = "https://primary-multi.example.com",
            fallbackUrl = "https://backup-first.example.com",
            fallbackUrls = listOf(
                "https://backup-first.example.com",
                "https://backup-second.example.com/music",
                "https://backup-third.example.com:8443",
            ),
            username = "listener",
        )
        val entries = listOf(
            ServerBackupEntry(noFallbacks, "<pw-0>"),
            ServerBackupEntry(singleFallback, "<pw-1>"),
            ServerBackupEntry(multiFallbacks, "<pw-2>"),
        )

        val payload = BackupManager.withServers(AmPlayerBackupPayload(), TestServerRepository(entries))
        assertEquals(null, payload.servers[0].fallbackUrl)
        assertEquals(emptyList<String>(), payload.servers[0].fallbackUrls)
        assertEquals("https://backup-one.example.com", payload.servers[1].fallbackUrl)
        assertEquals(listOf("https://backup-one.example.com"), payload.servers[1].fallbackUrls)
        assertEquals("https://backup-first.example.com", payload.servers[2].fallbackUrl)
        assertEquals(
            listOf(
                "https://backup-first.example.com",
                "https://backup-second.example.com/music",
                "https://backup-third.example.com:8443",
            ),
            payload.servers[2].fallbackUrls,
        )

        val decoded = BackupManager.decode(BackupManager.encode(payload)).getOrThrow()
        val target = TestServerRepository()
        BackupManager.restoreServers(decoded, target)
        val expectedRestored = entries.map { entry ->
            entry.copy(config = entry.config.copy(endpoints = entry.config.resolvedEndpoints()))
        }
        assertEquals(expectedRestored, target.restored)
    }

    @Test
    fun legacyVersionTwoSingleFallbackUrlRestoresIntoFallbackUrls() = runBlocking {
        val legacyV2Json = """
            {
              "schemaVersion": 2,
              "exportedAtEpochMs": 1735000000000,
              "themeModeName": "DARK",
              "servers": [{
                "id": "legacy-v2-server",
                "name": "Legacy V2",
                "primaryUrl": "https://primary.example.com",
                "fallbackUrl": "https://legacy-fallback.example.com",
                "username": "listener",
                "authModeName": "SUBSONIC_TOKEN_SALT",
                "isActive": true,
                "credential": "<password>"
              }]
            }
        """.trimIndent()

        val decoded = BackupManager.decode(legacyV2Json).getOrThrow()
        val target = TestServerRepository()
        BackupManager.restoreServers(decoded, target)

        val restoredConfig = target.restored.single().config
        assertEquals("https://legacy-fallback.example.com", restoredConfig.fallbackUrl)
        assertEquals(listOf("https://legacy-fallback.example.com"), restoredConfig.fallbackUrls)
        assertEquals(2, restoredConfig.resolvedEndpoints().size)
    }

    @Test
    fun malformedBackupDoesNotIncludeTheDocumentInItsError() {
        val invalid = """{"schemaVersion":2,"themeModeName":"LIGHT","servers":[{"credential":"<credential>"}]}"""
        val failure = BackupManager.decode(invalid).exceptionOrNull()
        assertEquals("Invalid backup JSON", failure?.message)
        assertEquals(null, failure?.cause)
    }

    @Test
    fun restoreCanonicalizesBackupUrlsWhilePreservingExplicitPort443AndLegacySingleFallback() = runBlocking {
        val backupJson = """
            {
              "schemaVersion": 2,
              "exportedAtEpochMs": 1735000000000,
              "themeModeName": "DARK",
              "servers": [
                {
                  "id": "explicit-443",
                  "name": "Explicit 443",
                  "primaryUrl": "  https://MUSIC.EXAMPLE.COM:443/navidrome///rest/  ",
                  "fallbackUrls": [
                    "  https://BACKUP.example.com:443/sub/rest/ ",
                    " https://plain.example.com/sub/ "
                  ],
                  "username": "listener",
                  "authModeName": "SUBSONIC_TOKEN_SALT",
                  "isActive": true,
                  "credential": "<password>"
                },
                {
                  "id": "legacy-same-fallback",
                  "name": "Legacy V2 Duplicate",
                  "primaryUrl": "https://legacy.example.com/sub",
                  "fallbackUrl": "https://LEGACY.example.com:443/sub/rest/",
                  "username": "listener",
                  "authModeName": "SUBSONIC_TOKEN_SALT",
                  "isActive": false,
                  "credential": "<password-2>"
                }
              ]
            }
        """.trimIndent()

        val decoded = BackupManager.decode(backupJson).getOrThrow()
        val target = TestServerRepository()
        BackupManager.restoreServers(decoded, target)

        val restored443 = target.restored[0].config
        assertEquals("https://music.example.com:443/navidrome", restored443.primaryUrl)
        assertEquals("https://backup.example.com:443/sub", restored443.fallbackUrl)
        assertEquals(
            listOf("https://backup.example.com:443/sub", "https://plain.example.com/sub"),
            restored443.fallbackUrls,
        )

        val restoredLegacy = target.restored[1].config
        assertEquals("https://legacy.example.com/sub", restoredLegacy.primaryUrl)
        assertEquals("https://legacy.example.com:443/sub", restoredLegacy.fallbackUrl)
        assertEquals(listOf("https://legacy.example.com:443/sub"), restoredLegacy.fallbackUrls)
        // Legacy backups omitting backgroundCatalogSyncEnabled default to true
        assertTrue(restored443.backgroundCatalogSyncEnabled)
        assertTrue(restoredLegacy.backgroundCatalogSyncEnabled)
    }

    @Test
    fun roundTripPreservesBackgroundCatalogSyncDisabledFlag() = runBlocking {
        val server = ServerConfig(
            id = ServerId("srv-no-bg"),
            name = "Low Bandwidth NAS",
            primaryUrl = "https://music.example.com",
            username = "listener",
            isActive = true,
            backgroundCatalogSyncEnabled = false,
        )
        val payload = BackupManager.withServers(
            AmPlayerBackupPayload(exportedAtEpochMs = 1_735_000_000_000L),
            TestServerRepository(listOf(ServerBackupEntry(server, "pw"))),
        )
        val decoded = BackupManager.decode(BackupManager.encode(payload)).getOrThrow()
        assertFalse(decoded.servers.single().backgroundCatalogSyncEnabled)

        val target = TestServerRepository()
        BackupManager.restoreServers(decoded, target)
        assertFalse(target.restored.single().config.backgroundCatalogSyncEnabled)
    }

    @Test
    fun legacyV3BackupDecodesAndRestoresMultiEndpointRouteModeCleanly() = runBlocking {
        val v3Json = """
            {
              "schemaVersion": 3,
              "exportedAtEpochMs": 1735000000000,
              "themeModeName": "DARK",
              "otherCacheLimitMb": 512,
              "cacheRefreshPresetName": "FAST",
              "servers": [{
                "id": "v3-server",
                "name": "Legacy V3 NAS",
                "primaryUrl": "https://nas.example.com",
                "username": "alice",
                "authModeName": "SUBSONIC_TOKEN_SALT",
                "isActive": true,
                "credential": "<password>",
                "routeModeName": "PREFER_PINNED",
                "preferredEndpointId": "ep-2",
                "endpoints": [
                  { "id": "ep-1", "label": "LAN", "url": "https://lan.example.com", "enabled": true, "networkScopeName": "WIFI_OR_LAN" },
                  { "id": "ep-2", "label": "WAN", "url": "https://nas.example.com", "enabled": true, "networkScopeName": "CELLULAR" }
                ]
              }]
            }
        """.trimIndent()

        val decoded = BackupManager.decode(v3Json).getOrThrow()
        assertEquals(3, decoded.schemaVersion)
        assertTrue(decoded.listeningProfiles.isEmpty())
        val target = TestServerRepository()
        BackupManager.restoreServers(decoded, target)
        val restored = target.restored.single().config
        assertEquals(EndpointRouteMode.PREFER_PINNED, restored.routeMode)
        assertEquals("ep-2", restored.preferredEndpointId)
        assertEquals(2, restored.endpoints.size)
    }

    @Test
    fun v4ListeningProfilesRoundTripStripOnV2DowngradeRejectInvalidAndFit20kEvents() = runBlocking {
        val server = ServerConfig(
            id = ServerId("srv-v4"),
            name = "Mefun",
            primaryUrl = "https://music.example.com:4533/navidrome",
            username = "Kevin",
            isActive = true,
        )
        val canonicalKey = BackupManager.computeCanonicalServerKey(
            kind = server.kind,
            primaryUrl = server.primaryUrl,
            username = server.username,
        )
        val profile = BackupListeningProfile(
            serverId = server.id.value,
            serverName = server.name,
            serverKindName = ServerKind.SUBSONIC.name,
            canonicalServerKey = canonicalKey,
            events = listOf(
                BackupListenEvent("ev-1", "song-1", 1_735_000_000_000L, 180_000L, "COMPLETED"),
                BackupListenEvent("ev-dis", "song-2", 1_700_000_000_000L, 0L, "DISLIKE"),
            ),
        )
        val v4Payload = BackupManager.withServers(
            AmPlayerBackupPayload(
                exportedAtEpochMs = 1_735_000_000_000L,
                listeningProfiles = listOf(profile),
            ),
            TestServerRepository(listOf(ServerBackupEntry(server, "pw-secret"))),
        )

        val encoded = BackupManager.encode(v4Payload)
        val decoded = BackupManager.decode(encoded).getOrThrow()
        assertEquals(5, decoded.schemaVersion)
        assertEquals(listOf(profile), decoded.listeningProfiles)

        // V2 downgrade strips listeningProfiles cleanly
        val v2Assessment = BackupManager.assessV2Export(v4Payload)
        assertTrue(v2Assessment is V2ExportAssessment.Lossless)
        val v2 = (v2Assessment as V2ExportAssessment.Lossless).payload
        assertEquals(2, v2.schemaVersion)
        assertTrue("v2 downgrade must strip v4 listeningProfiles", v2.listeningProfiles.isEmpty())

        // Invalid listening events must fail validation before confirmation
        val badProfiles = listOf(
            profile.copy(serverKindName = "UNKNOWN_KIND"),
            profile.copy(events = listOf(BackupListenEvent("", "song-1", 10L, 0L, "COMPLETED"))),
            profile.copy(events = listOf(BackupListenEvent("e1", "", 10L, 0L, "COMPLETED"))),
            profile.copy(events = listOf(BackupListenEvent("e1", "s1", -1L, 0L, "COMPLETED"))),
            profile.copy(events = listOf(BackupListenEvent("e1", "s1", 10L, -5L, "COMPLETED"))),
            profile.copy(events = listOf(BackupListenEvent("e1", "s1", 10L, 0L, "BOGUS_OUTCOME"))),
        )
        for (bad in badProfiles) {
            val badJson = BackupManager.encode(v4Payload.copy(listeningProfiles = listOf(bad)))
            assertTrue("Invalid listening profile must be rejected: $bad", BackupManager.decode(badJson).isFailure)
        }

        // Cross-device server matching: matches by canonicalServerKey even when server UUID differs
        val differentUuidServer = server.copy(
            id = ServerId("brand-new-device-uuid"),
            primaryUrl = "https://MUSIC.EXAMPLE.COM:4533/navidrome/rest/",
            username = "kevin",
        )
        val validatedProfile = BackupManager.prepareRestorePlan(decoded).listeningProfiles.single()
        assertEquals(
            ServerId("brand-new-device-uuid"),
            BackupManager.resolveListeningProfileTargetServerId(validatedProfile, listOf(differentUuidServer)),
        )

        // 20,000 listening events must fit well under MAX_BACKUP_BYTES
        val twentyThousand = List(20_000) { idx ->
            BackupListenEvent("ev-$idx", "song-${idx % 5000}", 1_735_000_000_000L - idx * 1000L, 180_000L, "COMPLETED")
        }
        val largeEncoded = BackupManager.encode(
            v4Payload.copy(listeningProfiles = listOf(profile.copy(events = twentyThousand))),
        ).toByteArray(Charsets.UTF_8)
        assertTrue(
            "20,000 events (${largeEncoded.size} bytes) must fit comfortably within MAX_BACKUP_BYTES (${BackupManager.MAX_BACKUP_BYTES})",
            largeEncoded.size < BackupManager.MAX_BACKUP_BYTES,
        )
    }

    @Test
    fun v5PluginManifestRoundTripPreservesV4CompatStripsOnV2AndNeverExportsSecrets() = runBlocking {
        val remoteServer = ServerConfig(
            id = ServerId("srv-v5"),
            name = "Home NAS",
            primaryUrl = "https://music.example.com:4533",
            username = "listener",
            isActive = false,
        )
        val pluginServer = ServerConfig(
            id = ServerId.forPlugin("sample-source"),
            name = "Sample Plugin Source",
            primaryUrl = "",
            username = "",
            kind = ServerKind.PLUGIN,
            isActive = true,
            backgroundCatalogSyncEnabled = false,
        )
        val pluginEntries = listOf(
            PluginBackupEntry(
                pluginId = "sample-source",
                name = "Sample Plugin Source",
                srcUrl = "https://plugins.example.com/sample-source.js",
                version = "1.2.3",
                enabled = true,
                attachedEnhancerId = "sample-enhancer",
                kind = PluginKind.PRIMARY,
            ),
            PluginBackupEntry(
                pluginId = "sample-enhancer",
                name = "Sample Enhancer",
                srcUrl = "https://plugins.example.com/sample-enhancer.js",
                version = "2.0.0",
                enabled = true,
                attachedEnhancerId = null,
                kind = PluginKind.LX_ENHANCER,
            ),
        )
        val v5Payload = BackupManager.withServers(
            AmPlayerBackupPayload(
                exportedAtEpochMs = 1_735_000_000_000L,
                plugins = pluginEntries,
            ),
            TestServerRepository(
                listOf(
                    ServerBackupEntry(remoteServer, "nas-pw"),
                    ServerBackupEntry(pluginServer, null),
                ),
            ),
        )

        val encoded = BackupManager.encode(v5Payload)
        // Verify metadata-only schema: zero cookie/token/userVariables keys exist in JSON
        assertFalse(encoded.contains("cookie", ignoreCase = true))
        assertFalse(encoded.contains("userVariables", ignoreCase = true))
        val decoded = BackupManager.decode(encoded).getOrThrow()
        assertEquals(5, decoded.schemaVersion)
        assertEquals(pluginEntries, decoded.plugins)

        val plan = BackupManager.prepareRestorePlan(decoded)
        assertEquals(pluginEntries, plan.plugins)
        assertEquals(2, plan.serverEntries.size)
        assertTrue(plan.serverEntries.any { it.config.isPlugin && it.credential == null })

        // Backward compatibility: v4 backup retains listeningProfiles while having empty plugins
        val v4Payload = decoded.copy(
            schemaVersion = AmPlayerBackupPayload.V4_SCHEMA_VERSION,
            listeningProfiles = listOf(
                BackupListeningProfile(
                    serverId = remoteServer.id.value,
                    serverName = remoteServer.name,
                    serverKindName = ServerKind.SUBSONIC.name,
                    events = listOf(BackupListenEvent("ev-v4", "s1", 100L, 60_000L, "COMPLETED")),
                ),
            ),
            plugins = pluginEntries,
        )
        val v4Plan = BackupManager.prepareRestorePlan(v4Payload)
        assertEquals(1, v4Plan.listeningProfiles.size)
        assertTrue("v4 plan must ignore v5 plugins field", v4Plan.plugins.isEmpty())

        // V2 downgrade strips both plugins manifest and ServerKind.PLUGIN server, promoting remote server active
        val v2Assessment = BackupManager.assessV2Export(v5Payload)
        assertTrue(v2Assessment is V2ExportAssessment.Lossless)
        val v2 = (v2Assessment as V2ExportAssessment.Lossless).payload
        assertEquals(2, v2.schemaVersion)
        assertTrue(v2.plugins.isEmpty())
        assertEquals(1, v2.servers.size)
        assertEquals(ServerKind.SUBSONIC.name, v2.servers.single().kindName)
        assertTrue(v2.servers.single().isActive)
        assertTrue(BackupManager.decode(BackupManager.encode(v2)).isSuccess)

        // Invalid plugin entries must fail validation
        val invalidManifests = listOf(
            listOf(PluginBackupEntry(pluginId = "  ", name = "Blank")),
            listOf(
                PluginBackupEntry(pluginId = "dup", name = "A"),
                PluginBackupEntry(pluginId = "dup", name = "B"),
            ),
            listOf(PluginBackupEntry(pluginId = "bad-url", name = "X", srcUrl = "javascript:alert(1)")),
        )
        for (bad in invalidManifests) {
            val badJson = BackupManager.encode(v5Payload.copy(plugins = bad))
            assertTrue("Invalid plugin manifest must fail validation: $bad", BackupManager.decode(badJson).isFailure)
        }
    }

    @Test
    fun selectableSixCategoryPayloadRoundTripsAndPreservesV1ToV5NullIncludedSectionsCompatibility() {
        val localScriptBody = "module.exports = { platform: 'demo-local', version: '1.0.0' };"
        val customScanner = LocalScannerConfig(
            artistSeparators = listOf("/", ";"),
            tagEncoding = "UTF-8",
            parseCue = false,
        )
        val fullPayload = AmPlayerBackupPayload(
            schemaVersion = AmPlayerBackupPayload.CURRENT_SCHEMA_VERSION,
            exportedAtEpochMs = 1_735_100_000_000L,
            includedSections = BackupSectionSelection.ALL_SECTION_KEYS,
            audioCacheLimitMb = 2048,
            outputBackendPreferenceName = AudioOutputBackendPreference.ANDROID14_BIT_PERFECT.name,
            bufferProfileName = AudioBufferProfile.HIRES_RESILIENT.name,
            dsdOutputModeName = DsdOutputMode.DOP_WHEN_VERIFIED_BIT_PERFECT.name,
            perDeviceProfilesEnabled = true,
            localScannerConfig = customScanner,
            plugins = listOf(
                PluginBackupEntry(
                    pluginId = "local-demo",
                    name = "Local Demo",
                    srcUrl = null,
                    version = "1.0.0",
                    enabled = true,
                    kind = PluginKind.PRIMARY,
                    localScriptSource = localScriptBody,
                ),
            ),
        )
        val decoded = BackupManager.decode(BackupManager.encode(fullPayload)).getOrThrow()
        val plan = BackupManager.prepareRestorePlan(decoded)
        assertEquals(2048, plan.audioCacheLimitMb)
        assertEquals(AudioOutputBackendPreference.ANDROID14_BIT_PERFECT, plan.outputBackendPreference)
        assertEquals(AudioBufferProfile.HIRES_RESILIENT, plan.bufferProfile)
        assertEquals(DsdOutputMode.DOP_WHEN_VERIFIED_BIT_PERFECT, plan.dsdOutputMode)
        assertEquals(true, plan.perDeviceProfilesEnabled)
        assertEquals(customScanner, plan.localScannerConfig)
        assertEquals(localScriptBody, plan.plugins.single().localScriptSource)

        val availability = decoded.computeRestoreAvailability()
        assertTrue(availability.availableSelection.appearanceAndPrefs)
        assertTrue(availability.availableSelection.audioAndHiFi)
        assertFalse(availability.availableSelection.servers) // 0 remote servers in payload
        assertTrue(availability.availableSelection.localFolders) // customScanner present
        assertTrue(availability.availableSelection.plugins)
        assertEquals(1, availability.embeddedLocalScriptCount)
        assertFalse(availability.availableSelection.listeningProfiles)

        // Partial includedSections marks only explicitly included categories as available
        val partialPayload = fullPayload.copy(
            includedSections = setOf(BackupSectionSelection.SECTION_PLUGINS),
        )
        val partialAvailability = BackupManager.decode(BackupManager.encode(partialPayload))
            .getOrThrow()
            .computeRestoreAvailability()
        assertFalse(partialAvailability.availableSelection.appearanceAndPrefs)
        assertFalse(partialAvailability.availableSelection.audioAndHiFi)
        assertFalse(partialAvailability.availableSelection.localFolders)
        assertTrue(partialAvailability.availableSelection.plugins)

        // Empty includedSections is rejected
        val emptySectionsJson = BackupManager.encode(fullPayload.copy(includedSections = emptySet()))
        assertTrue(BackupManager.decode(emptySectionsJson).isFailure)

        // V2 downgrade strips includedSections & v5+ fields cleanly
        val v2 = (BackupManager.assessV2Export(fullPayload) as V2ExportAssessment.Lossless).payload
        assertEquals(null, v2.includedSections)
        assertEquals(null, v2.audioCacheLimitMb)
        assertEquals(null, v2.outputBackendPreferenceName)
        assertEquals(null, v2.localScannerConfig)
        assertTrue(v2.plugins.isEmpty())

        // Legacy payload with includedSections == null treats all populated sections as available
        val legacyV5NoSections = fullPayload.copy(includedSections = null)
        val legacyAvailability = legacyV5NoSections.computeRestoreAvailability()
        assertTrue(legacyAvailability.availableSelection.appearanceAndPrefs)
        assertTrue(legacyAvailability.availableSelection.audioAndHiFi)
        assertTrue(legacyAvailability.availableSelection.localFolders)
        assertTrue(legacyAvailability.availableSelection.plugins)
    }

    @Test
    fun filterAndNormalizeServersForBackupMaintainsSingleActiveEntryAcrossSubsets() {
        val remote = ServerBackupEntry(
            config = ServerConfig(
                id = ServerId("srv-1"),
                name = "NAS",
                primaryUrl = "https://nas.example.com",
                username = "alice",
                kind = ServerKind.SUBSONIC,
                isActive = true,
            ),
            credential = "pw",
        )
        val local = ServerBackupEntry(
            config = ServerConfig(
                id = ServerId("local:main"),
                name = "Local",
                primaryUrl = "content://com.android.externalstorage.documents/tree/primary%3AMusic",
                username = "本地音乐",
                kind = ServerKind.LOCAL_FOLDER,
                isActive = false,
            ),
            credential = null,
        )
        val plugin = ServerBackupEntry(
            config = ServerConfig(
                id = ServerId.forPlugin("demo"),
                name = "Demo Plugin",
                primaryUrl = "",
                username = "",
                kind = ServerKind.PLUGIN,
                isActive = false,
            ),
            credential = null,
        )
        val all = listOf(remote, local, plugin)

        val localOnly = BackupManager.filterAndNormalizeServersForBackup(
            entries = all,
            includeSubsonic = false,
            includeLocalFolders = true,
            includePlugins = false,
        )
        assertEquals(1, localOnly.size)
        assertEquals(ServerKind.LOCAL_FOLDER, localOnly.single().config.kind)
        assertTrue(localOnly.single().config.isActive)
        assertEquals(1, BackupManager.toBackupProfiles(localOnly).size)

        val none = BackupManager.filterAndNormalizeServersForBackup(
            entries = all,
            includeSubsonic = false,
            includeLocalFolders = false,
            includePlugins = false,
        )
        assertTrue(none.isEmpty())
    }

    @Test
    fun v5LocalZipPackageBase64RoundTripsValidatesSizeAndRejectsInvalidBase64() {
        val zipBytes = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x14, 0x00, 0x00, 0x00, 0x01, 0x02, 0x03)
        val zipBase64 = Base64.getEncoder().encodeToString(zipBytes)
        val payload = AmPlayerBackupPayload(
            schemaVersion = AmPlayerBackupPayload.CURRENT_SCHEMA_VERSION,
            exportedAtEpochMs = 1_735_200_000_000L,
            includedSections = setOf(BackupSectionSelection.SECTION_PLUGINS),
            plugins = listOf(
                PluginBackupEntry(
                    pluginId = "modular-demo",
                    name = "Modular Demo",
                    srcUrl = null,
                    version = "3.0.0",
                    enabled = true,
                    kind = PluginKind.PRIMARY,
                    localPackageBase64 = zipBase64,
                ),
            ),
        )

        val encoded = BackupManager.encode(payload)
        assertFalse(encoded.contains("cookie", ignoreCase = true))
        assertFalse(encoded.contains("userVariables", ignoreCase = true))

        val decoded = BackupManager.decode(encoded).getOrThrow()
        val plan = BackupManager.prepareRestorePlan(decoded)
        assertEquals(zipBase64, plan.plugins.single().localPackageBase64)
        assertNull(plan.plugins.single().localScriptSource)

        val availability = decoded.computeRestoreAvailability()
        assertTrue(availability.availableSelection.plugins)
        assertEquals(1, availability.pluginCount)
        assertEquals(1, availability.embeddedLocalScriptCount)

        // Malformed Base64 must fail validation
        val badBase64Payload = payload.copy(
            plugins = listOf(payload.plugins.single().copy(localPackageBase64 = "!!!not-base64!!!")),
        )
        assertTrue(BackupManager.decode(BackupManager.encode(badBase64Payload)).isFailure)

        // Oversized (> 2 MiB) localPackageBase64 must fail validation
        val oversizedBase64 = Base64.getEncoder().encodeToString(ByteArray(BackupManager.MAX_PLUGIN_PACKAGE_BYTES + 4))
        val oversizedPayload = payload.copy(
            plugins = listOf(payload.plugins.single().copy(localPackageBase64 = oversizedBase64)),
        )
        assertTrue(BackupManager.decode(BackupManager.encode(oversizedPayload)).isFailure)
    }

    private class TestServerRepository(private val entries: List<ServerBackupEntry> = emptyList()) : ServerRepository {
        var restoreCalls = 0
            private set
        var restored: List<ServerBackupEntry> = emptyList()
            private set

        override suspend fun exportBackupServers() = entries

        override suspend fun restoreBackupServers(entries: List<ServerBackupEntry>) {
            restoreCalls++
            restored = entries
        }

        override val servers: Flow<ImmutableList<ServerConfig>> get() = unused()
        override val activeServer: Flow<ServerConfig?> get() = unused()
        override suspend fun testAndSaveServer(draft: ServerDraft): Result<ServerConfig> = unused()
        override suspend fun saveLocalFolderServer(name: String, folderUri: String, existingId: ServerId?): Result<ServerConfig> = unused()
        override suspend fun setActiveServer(serverId: ServerId): Unit = unused()
        override suspend fun deleteServer(serverId: ServerId): Unit = unused()
        override suspend fun updateMusicFolder(serverId: ServerId, folderId: String?): Unit = unused()
        override suspend fun getDecryptedSecret(serverId: ServerId): String? = unused()

        private fun unused(): Nothing = error("Backup must use the batch repository API")
    }
}
