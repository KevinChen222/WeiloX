package com.amplayer.navidrome.backup

import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.OpenSubsonicCapabilities
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.subsonic.ServerBackupEntry
import com.amplayer.navidrome.core.subsonic.ServerDraft
import com.amplayer.navidrome.core.subsonic.ServerRepository
import java.io.ByteArrayInputStream
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        )

        val original = BackupManager.withServers(settings, TestServerRepository(entries))
        val encoded = BackupManager.encode(original)
        val decoded = BackupManager.decode(encoded).getOrThrow()
        assertEquals(original, decoded)
        assertEquals(settings, decoded.copy(servers = emptyList()))
        assertEquals(2, decoded.schemaVersion)
        assertTrue(encoded.contains(password))
        assertTrue(encoded.contains(apiKey))
        assertFalse(decoded.toString().contains(password))
        assertFalse(decoded.toString().contains(apiKey))

        val target = TestServerRepository()
        BackupManager.restoreServers(decoded, target)
        assertEquals(entries, target.restored)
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
        val payload = AmPlayerBackupPayload(servers = listOf(profile.copy(id = "complete"), profile))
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
            """{"themeModeName":"LIGHT"}""",
            """{"exportedAtEpochMs":1,"title":"unrelated"}""",
        )
        unrelated.forEach { assertTrue(BackupManager.decode(it).isFailure) }
    }

    @Test
    fun readRejectsInvalidServersBeforeProducingAConfirmationPayload() {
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
        )
        for (profiles in invalid) {
            val encoded = BackupManager.encode(AmPlayerBackupPayload(servers = profiles))
            assertTrue(BackupManager.readFromStream(encoded.byteInputStream()).isFailure)
        }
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
        assertEquals(entries, target.restored)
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
