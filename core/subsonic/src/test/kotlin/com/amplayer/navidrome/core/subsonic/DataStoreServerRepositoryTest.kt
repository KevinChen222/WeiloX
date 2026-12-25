package com.amplayer.navidrome.core.subsonic

import com.amplayer.navidrome.core.network.AesGcmJvmCredentialCipher
import com.amplayer.navidrome.core.network.CredentialCipher
import com.amplayer.navidrome.core.network.DuplicateServerUrlsException
import com.amplayer.navidrome.core.network.InsecureHttpNotAllowedException
import com.amplayer.navidrome.core.network.InvalidServerUrlQueryOrFragmentException
import com.amplayer.navidrome.core.network.ServerBackupEntry
import com.amplayer.navidrome.core.network.ServerDraft
import com.amplayer.navidrome.core.network.ServerIdentityConflictException
import com.amplayer.navidrome.core.network.ServerRepository
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.OpenSubsonicCapabilities
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.subsonic.network.ServerEndpointResolver
import com.amplayer.navidrome.core.subsonic.network.SubsonicHttpExecutor
import com.amplayer.navidrome.core.network.storage.DataStoreServerRepository
import com.amplayer.navidrome.core.network.tls.SharedOkHttpClientFactory
import com.amplayer.navidrome.core.network.tls.TofuCertificateRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.GeneralSecurityException
import java.util.concurrent.TimeUnit

class DataStoreServerRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var server: MockWebServer
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
        explicitNulls = false
    }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `encrypts credentials at rest, redacts ServerDraft toString, and manages multiple servers`() = runTest {
        val prefsFile = tempFolder.newFile("multi_server.preferences_pb")
        val registry = TofuCertificateRegistry()
        val client = SharedOkHttpClientFactory.create(registry, TEST_APP_VERSION_NAME)
        val resolver = ServerEndpointResolver()
        val executor = SubsonicHttpExecutor(client, json, registry, resolver)
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { prefsFile },
        )
        val repository = DataStoreServerRepository(
            dataStore = dataStore,
            credentialCipher = AesGcmJvmCredentialCipher(),
            json = json,
            certificateRegistry = registry,
            endpointResolver = resolver,
            httpExecutor = executor,
        )

        val secret1 = "UltraSecretPassword_One_99!"
        val secret2 = "UltraSecretPassword_Two_88!"
        val draft1 = ServerDraft(
            name = "Home Server",
            primaryUrl = server.url("/home").toString(),
            username = "alice",
            secret = secret1,
            allowInsecureHttp = true,
        )
        assertFalse("ServerDraft.toString must redact secret", draft1.toString().contains(secret1))

        enqueueOkHandshake()
        val saved1 = repository.testAndSaveServer(draft1).getOrThrow()

        enqueueOkHandshake()
        val saved2 = repository.testAndSaveServer(
            ServerDraft(
                name = "Cloud Server",
                primaryUrl = server.url("/cloud").toString(),
                username = "bob",
                secret = secret2,
                allowInsecureHttp = true,
            ),
        ).getOrThrow()

        // Verify two servers stored, newest is active
        assertEquals(2, repository.servers.first().size)
        assertEquals(saved2.id, repository.activeServer.first()?.id)

        // Verify decrypted secrets match original plaintext
        assertEquals(secret1, repository.getDecryptedSecret(saved1.id))
        assertEquals(secret2, repository.getDecryptedSecret(saved2.id))

        // Verify plaintext passwords NEVER appear in persisted DataStore file on disk
        val persistedBytesAsText = prefsFile.readBytes().toString(Charsets.UTF_8)
        assertFalse("Plaintext secret1 leaked to disk!", persistedBytesAsText.contains(secret1))
        assertFalse("Plaintext secret2 leaked to disk!", persistedBytesAsText.contains(secret2))

        // Switch active server & update music folder
        repository.setActiveServer(saved1.id)
        assertEquals(saved1.id, repository.activeServer.first()?.id)

        repository.updateMusicFolder(saved1.id, "folder-42")
        assertEquals("folder-42", repository.activeServer.first()?.musicFolderId)
        assertEquals(
            listOf(
                ServerBackupEntry(saved1.copy(musicFolderId = "folder-42"), secret1),
                ServerBackupEntry(saved2.copy(isActive = false), secret2),
            ),
            repository.exportBackupServers(),
        )

        // Delete active server -> remaining server becomes active & deleted secret is purged
        repository.deleteServer(saved1.id)
        assertEquals(1, repository.servers.first().size)
        assertEquals(saved2.id, repository.activeServer.first()?.id)
        assertNull(repository.getDecryptedSecret(saved1.id))
        assertEquals(secret2, repository.getDecryptedSecret(saved2.id))
        assertTrue(repository.servers.first().single().isActive)
    }

    @Test
    fun `restores into another key, overwrites matching IDs and retains target-only servers without connections`() = runTest {
        val sourceFile = tempFolder.newFile("backup_source.preferences_pb")
        val targetFile = tempFolder.newFile("backup_target.preferences_pb")
        val source = newRepository(sourceFile, backgroundScope, AesGcmJvmCredentialCipher(ByteArray(32) { 1 }))
        val target = newRepository(targetFile, backgroundScope, AesGcmJvmCredentialCipher(ByteArray(32) { 2 }))
        val passwordServer = backupServer("password-server", "<password>")
        val apiKeyServer = backupServer("api-key-server", "<api-key>").let { entry ->
            entry.copy(config = entry.config.copy(
                authMode = AuthMode.OPEN_SUBSONIC_API_KEY,
                fallbackUrl = "https://fallback.example.com/navidrome",
                fallbackUrls = listOf("https://fallback.example.com/navidrome", "https://mirror.example.com/music"),
                pinnedCertSha256 = List(32) { "AB" }.joinToString(":"),
                musicFolderId = "folder-42",
                capabilities = OpenSubsonicCapabilities(apiKeyAuthenticationVersion = 1),
            ))
        }
        source.restoreBackupServers(listOf(passwordServer.copy(config = passwordServer.config.copy(isActive = true)), apiKeyServer))
        val local = source.saveLocalFolderServer(
            name = "Device library",
            folderUri = "local-folders-v1:[{\"uri\":\"content://test/tree/music\",\"displayName\":\"Music\"}]",
            existingId = ServerId("local:library"),
        ).getOrThrow()
        assertEquals(ServerKind.LOCAL_FOLDER, local.kind)
        val exported = source.exportBackupServers()
        assertEquals(listOf(passwordServer, apiKeyServer, ServerBackupEntry(local, null)), exported)
        assertFalse(exported.toString().contains("<api-key>"))

        val targetOnly = backupServer("target-only", "<target-only>")
        val oldPasswordServer = passwordServer.copy(
            config = passwordServer.config.copy(name = "Old server", isActive = true),
            credential = "<old-password>",
        )
        target.restoreBackupServers(listOf(oldPasswordServer, targetOnly))

        repeat(2) {
            target.restoreBackupServers(exported)
            assertEquals(exported + targetOnly, target.exportBackupServers())
            assertEquals(local.id, target.activeServer.first()?.id)
            assertEquals("<password>", target.getDecryptedSecret(passwordServer.config.id))
            assertEquals("<api-key>", target.getDecryptedSecret(apiKeyServer.config.id))
            assertNull(target.getDecryptedSecret(local.id))
            assertEquals("<target-only>", target.getDecryptedSecret(targetOnly.config.id))
        }
        assertEquals(0, server.requestCount)
        val stored = targetFile.readBytes().toString(Charsets.UTF_8)
        for (entry in exported + targetOnly) {
            entry.credential?.let { assertFalse(stored.contains(it)) }
        }
    }

    @Test
    fun `leaves all stored profiles and credentials unchanged when a restore entry fails`() = runTest {
        val file = tempFolder.newFile("backup_atomic.preferences_pb")
        val aes = AesGcmJvmCredentialCipher()
        val cipher = object : CredentialCipher by aes {
            override fun encrypt(plaintext: String): String {
                if (plaintext == "<reject>") throw GeneralSecurityException("Test encryption failure")
                return aes.encrypt(plaintext)
            }
        }
        val repository = newRepository(file, backgroundScope, cipher)
        val existing = backupServer("existing", "<existing>").let {
            it.copy(config = it.config.copy(isActive = true))
        }
        val replacement = existing.copy(credential = "<new>")
        val newServer = backupServer("new", "<new>")
        repository.restoreBackupServers(listOf(existing))
        val stored = file.readBytes().toList()

        val invalidBatches = listOf(
            listOf(replacement, newServer.copy(credential = "<reject>")),
            listOf(replacement, newServer.copy(credential = null)),
            listOf(replacement, replacement),
            listOf(replacement, newServer.copy(config = newServer.config.copy(isActive = true))),
            listOf(replacement.copy(config = replacement.config.copy(isActive = false)), newServer),
            listOf(replacement, newServer.copy(config = newServer.config.copy(primaryUrl = "javascript:invalid"))),
            listOf(replacement, newServer.copy(config = newServer.config.copy(fallbackUrls = listOf("https://valid.example.com", "file:///tmp")))),
            listOf(replacement, newServer.copy(config = newServer.config.copy(fallbackUrls = listOf("https://dup.example.com", "https://dup.example.com/rest")))),
        )
        for (entries in invalidBatches) {
            assertTrue(runCatching { repository.restoreBackupServers(entries) }.isFailure)
            assertEquals(stored, file.readBytes().toList())
            assertEquals(listOf(existing), repository.exportBackupServers())
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `edits an inactive legacy server in place and preserves its encrypted credential`() = runTest {
        val file = tempFolder.newFile("server_edit.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope, produceFile = { file })
        val cipher = AesGcmJvmCredentialCipher()
        val encrypted = cipher.encrypt("saved-api-key")
        val credentialKey = stringPreferencesKey("cred_legacy")
        val primary = server.url("/music").toString()
        val legacyFallback = server.url("/old-fallback").toString()
        dataStore.edit { prefs ->
            prefs[credentialKey] = encrypted
            prefs[stringPreferencesKey("servers_v1")] = """
                {"servers":[
                    {"id":"legacy","name":"Legacy","username":"alice","authMode":"OPEN_SUBSONIC_API_KEY",
                     "primaryUrl":"$primary","fallbackUrl":"$legacyFallback","allowInsecureHttp":true,"musicFolderId":"42"},
                    {"id":"active","name":"Active","username":"bob","primaryUrl":"$primary","isActive":true}
                ]}
            """.trimIndent()
        }
        val registry = TofuCertificateRegistry()
        val client = SharedOkHttpClientFactory.create(registry, TEST_APP_VERSION_NAME)
        val resolver = ServerEndpointResolver()
        val repository = DataStoreServerRepository(dataStore, cipher, json, registry, resolver,
            SubsonicHttpExecutor(client, json, registry, resolver))
        val before = repository.servers.first()
        val existing = before.first()
        assertEquals(listOf(legacyFallback), existing.fallbackUrls)
        val alternates = listOf(server.url("/backup-b").toString(), server.url("/backup-a").toString())
        val draft = ServerDraft(
            id = existing.id,
            name = "Edited",
            primaryUrl = primary,
            username = existing.username,
            secret = "",
            authMode = existing.authMode,
            allowInsecureHttp = true,
            fallbackUrls = alternates.map { " $it/rest/ " },
        )
        enqueueOkHandshake()
        repository.testServerConnection(draft).getOrThrow()
        assertEquals(before, repository.servers.first())
        assertEquals(encrypted, dataStore.data.first()[credentialKey])
        repeat(2) { checkNotNull(server.takeRequest(1, TimeUnit.SECONDS)) }

        enqueueOkHandshake()
        val edited = repository.testAndSaveServer(draft).getOrThrow()
        assertEquals(alternates, edited.fallbackUrls)
        assertEquals("42", edited.musicFolderId)
        assertFalse(edited.isActive)
        assertEquals(listOf(edited, before.last()), repository.servers.first())
        assertEquals(before.last(), repository.activeServer.first())
        assertEquals(encrypted, dataStore.data.first()[credentialKey])
        checkNotNull(server.takeRequest(1, TimeUnit.SECONDS))
        val ping = checkNotNull(server.takeRequest(1, TimeUnit.SECONDS))
        assertEquals("saved-api-key", ping.requestUrl?.queryParameter("apiKey"))

        enqueueOkHandshake()
        val cleared = repository.testAndSaveServer(draft.copy(fallbackUrls = emptyList(), secret = "new-api-key")).getOrThrow()
        assertEquals(emptyList<String>(), cleared.fallbackUrls)
        assertEquals(cleared, repository.servers.first().first())
        assertEquals("new-api-key", repository.getDecryptedSecret(existing.id))

        server.enqueue(MockResponse().setResponseCode(401))
        assertTrue(repository.testAndSaveServer(draft.copy(secret = "wrong-api-key")).isFailure)
        assertEquals(cleared, repository.servers.first().first())
        assertEquals("new-api-key", repository.getDecryptedSecret(existing.id))
    }

    @Test
    fun `rejects same ID edits when account or route identity cannot be confirmed`() = runTest {
        val repository = newRepository(
            tempFolder.newFile("identity_edit.preferences_pb"),
            backgroundScope,
            AesGcmJvmCredentialCipher(),
        )
        enqueueOkHandshake()
        val initial = repository.testAndSaveServer(
            ServerDraft(
                name = "Identity fixture",
                primaryUrl = server.url("/source").toString(),
                username = "listener",
                secret = "saved-secret",
                allowInsecureHttp = true,
            ),
        ).getOrThrow()
        val before = repository.servers.first()
        assertEquals(2, server.requestCount)

        val changedAccount = repository.testAndSaveServer(
            ServerDraft(
                id = initial.id,
                name = "Changed account",
                primaryUrl = initial.primaryUrl,
                username = "different-account",
                secret = "new-secret",
                allowInsecureHttp = true,
            ),
        )
        assertTrue(changedAccount.exceptionOrNull() is ServerIdentityConflictException)
        assertEquals(before, repository.servers.first())
        assertEquals("saved-secret", repository.getDecryptedSecret(initial.id))
        assertEquals(2, server.requestCount)

        val changedRoute = repository.testAndSaveServer(
            ServerDraft(
                id = initial.id,
                name = "Changed backend",
                primaryUrl = server.url("/unrelated-source").toString(),
                username = initial.username,
                secret = "new-secret",
                allowInsecureHttp = true,
            ),
        )
        assertTrue(changedRoute.exceptionOrNull() is ServerIdentityConflictException)
        assertEquals(before, repository.servers.first())
        assertEquals("saved-secret", repository.getDecryptedSecret(initial.id))
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `rejects same ID backup replacement when account or route identity cannot be confirmed`() = runTest {
        val repository = newRepository(
            tempFolder.newFile("identity_restore.preferences_pb"),
            backgroundScope,
            AesGcmJvmCredentialCipher(),
        )
        val existing = backupServer("identity", "saved-secret").copy(
            config = backupServer("identity", "saved-secret").config.copy(isActive = true),
        )
        repository.restoreBackupServers(listOf(existing))
        val beforeBytes = tempFolder.getRoot().resolve("identity_restore.preferences_pb").readBytes().toList()
        val beforeExport = repository.exportBackupServers()

        val changedAccount = existing.copy(
            credential = "replacement-secret",
            config = existing.config.copy(username = "different-account"),
        )
        assertTrue(
            runCatching { repository.restoreBackupServers(listOf(changedAccount)) }
                .exceptionOrNull() is ServerIdentityConflictException,
        )
        assertEquals(beforeBytes, tempFolder.getRoot().resolve("identity_restore.preferences_pb").readBytes().toList())
        assertEquals(beforeExport, repository.exportBackupServers())

        val changedRoute = existing.copy(
            credential = "replacement-secret",
            config = existing.config.copy(primaryUrl = server.url("/unrelated-source").toString()),
        )
        assertTrue(
            runCatching { repository.restoreBackupServers(listOf(changedRoute)) }
                .exceptionOrNull() is ServerIdentityConflictException,
        )
        assertEquals(beforeBytes, tempFolder.getRoot().resolve("identity_restore.preferences_pb").readBytes().toList())
        assertEquals(beforeExport, repository.exportBackupServers())
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `known fallback may become primary but cannot mask an unrelated primary on save`() = runTest {
        val repository = newRepository(tempFolder.newFile("identity_reorder.preferences_pb"), backgroundScope, AesGcmJvmCredentialCipher())
        val draft = ServerDraft(
            name = "Identity fixture",
            primaryUrl = server.url("/known").toString(),
            fallbackUrls = listOf(server.url("/known-backup").toString()),
            username = "listener",
            secret = "saved-secret",
            allowInsecureHttp = true,
        )
        val existing = repository.saveServer(draft).getOrThrow()
        val edited = draft.copy(id = existing.id, secret = "")
        val changedPrimary = edited.copy(
            primaryUrl = server.url("/unrelated").toString(),
            fallbackUrls = listOf(draft.primaryUrl),
        )
        assertTrue(repository.saveServer(changedPrimary).exceptionOrNull() is ServerIdentityConflictException)
        assertEquals(existing, repository.servers.first().single())
        val reordered = repository.saveServer(
            edited.copy(primaryUrl = draft.fallbackUrls.single(), fallbackUrls = listOf(draft.primaryUrl)),
        ).getOrThrow()
        assertEquals(existing.id, reordered.id)
        assertEquals(existing.fallbackUrls.single(), reordered.primaryUrl)
        assertEquals("saved-secret", repository.getDecryptedSecret(existing.id))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `inactive backup replacement cannot retain identity with an unreachable old route anchor`() = runTest {
        val repository = newRepository(tempFolder.newFile("identity_inactive.preferences_pb"), backgroundScope, AesGcmJvmCredentialCipher())
        val active = backupServer("active", "active-secret").let { it.copy(config = it.config.copy(isActive = true)) }
        val existing = backupServer("inactive", "saved-secret")
        repository.restoreBackupServers(listOf(active, existing))
        val before = repository.exportBackupServers()
        val primary = existing.config.resolvedEndpoints().single()
        val unrelated = primary.copy(id = "unrelated", url = server.url("/unrelated").toString())
        val candidates = listOf(EndpointRouteMode.LOCK_PINNED, EndpointRouteMode.PREFER_PINNED).map { mode ->
            existing.config.copy(
                endpoints = listOf(primary, unrelated),
                routeMode = mode,
                preferredEndpointId = unrelated.id,
            )
        } + existing.config.copy(endpoints = listOf(primary.copy(enabled = false), unrelated))
        for (candidate in candidates) {
            val replaced = existing.copy(config = candidate, credential = "replacement-secret")
            val failure = runCatching { repository.restoreBackupServers(listOf(active, replaced)) }.exceptionOrNull()
            assertTrue(failure is ServerIdentityConflictException)
            assertEquals(before, repository.exportBackupServers())
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `rejects invalid or duplicate fallback URLs before any connection`() = runTest {
        val repository = newRepository(tempFolder.newFile("invalid_fallbacks.preferences_pb"), backgroundScope, AesGcmJvmCredentialCipher())
        val draft = ServerDraft(name = "Home", primaryUrl = "https://music.example.com/tunes", username = "alice", secret = "key")
        val valid = "https://backup.example.com/tunes"
        val invalidLists = listOf(
            listOf(" "),
            listOf("file:///tmp"),
            listOf("http://backup.example.com/tunes"),
            listOf("https://name:key@backup.example.com/tunes"),
            listOf("https://backup.example.com/tunes?a=1"),
            listOf("https://backup.example.com/app/#/login"),
            listOf("https://MUSIC.example.com:443/tunes/rest/"),
            listOf(valid, "$valid//rest/"),
        )
        for (fallbacks in invalidLists) {
            val result = repository.testAndSaveServer(draft.copy(fallbackUrls = fallbacks))
            assertTrue("Expected a local validation failure for $fallbacks", result.exceptionOrNull() is IllegalArgumentException)
        }
        assertTrue(
            repository.testAndSaveServer(draft.copy(primaryUrl = "https://music.example.com/app/#/login"))
                .exceptionOrNull() is InvalidServerUrlQueryOrFragmentException,
        )
        assertTrue(
            repository.testAndSaveServer(draft.copy(fallbackUrls = listOf("https://MUSIC.example.com:443/tunes/rest/")))
                .exceptionOrNull() is DuplicateServerUrlsException,
        )
        assertEquals(0, server.requestCount)
        assertTrue(repository.servers.first().isEmpty())
    }

    @Test
    fun `restoreBackupServers persists canonicalized URLs, preserves explicit 443, and enforces unified validation`() = runTest {
        val repository = newRepository(tempFolder.newFile("restore_canonical.preferences_pb"), backgroundScope, AesGcmJvmCredentialCipher())
        val rawPin = List(32) { "ab" }.joinToString("")
        val expectedPin = List(32) { "AB" }.joinToString(":")
        val unnormalized = ServerBackupEntry(
            config = ServerConfig(
                id = ServerId("srv-443"),
                name = "Cloud NAS",
                primaryUrl = "  https://MUSIC.EXAMPLE.COM:443/navidrome///rest/  ",
                fallbackUrl = " https://LEGACY-IGNORED.example.com ",
                fallbackUrls = listOf(
                    "  https://BACKUP-A.example.com:443/sub//rest/ ",
                    " https://backup-b.example.com/music/ ",
                ),
                username = "alice",
                isActive = true,
                pinnedCertSha256 = rawPin,
            ),
            credential = "<secret>",
        )
        val legacySingleDup = ServerBackupEntry(
            config = ServerConfig(
                id = ServerId("srv-legacy-v2"),
                name = "Legacy V2",
                primaryUrl = "https://legacy.example.com:443/sub/",
                fallbackUrl = "https://legacy.example.com/sub",
                fallbackUrls = listOf("https://legacy.example.com/sub"),
                username = "bob",
                isActive = false,
            ),
            credential = "<secret-2>",
        )

        repository.restoreBackupServers(listOf(unnormalized, legacySingleDup))
        val restored = repository.servers.first()
        val restoredPrimary = restored.first { it.id == ServerId("srv-443") }
        assertEquals("https://music.example.com:443/navidrome", restoredPrimary.primaryUrl)
        assertEquals("https://backup-a.example.com:443/sub", restoredPrimary.fallbackUrl)
        assertEquals(
            listOf("https://backup-a.example.com:443/sub", "https://backup-b.example.com/music"),
            restoredPrimary.fallbackUrls,
        )
        assertEquals(expectedPin, restoredPrimary.pinnedCertSha256)

        val restoredLegacy = restored.first { it.id == ServerId("srv-legacy-v2") }
        assertEquals("https://legacy.example.com:443/sub", restoredLegacy.primaryUrl)
        assertEquals("https://legacy.example.com/sub", restoredLegacy.fallbackUrl)
        assertEquals(listOf("https://legacy.example.com/sub"), restoredLegacy.fallbackUrls)

        // Unified rejections in backup validation: query, fragment, credentials, http without opt-in, multi-fallback dup.
        val baseEntry = ServerBackupEntry(
            config = ServerConfig(
                id = ServerId("srv-invalid"),
                name = "Invalid",
                primaryUrl = "https://music.example.com",
                username = "alice",
                isActive = true,
            ),
            credential = "<secret>",
        )
        assertTrue(
            runCatching {
                repository.restoreBackupServers(listOf(baseEntry.copy(config = baseEntry.config.copy(primaryUrl = "https://music.example.com?a=1"))))
            }.exceptionOrNull() is InvalidServerUrlQueryOrFragmentException,
        )
        assertTrue(
            runCatching {
                repository.restoreBackupServers(listOf(baseEntry.copy(config = baseEntry.config.copy(primaryUrl = "https://music.example.com/#/login"))))
            }.exceptionOrNull() is InvalidServerUrlQueryOrFragmentException,
        )
        assertTrue(
            runCatching {
                repository.restoreBackupServers(listOf(baseEntry.copy(config = baseEntry.config.copy(primaryUrl = "http://music.example.com"))))
            }.exceptionOrNull() is InsecureHttpNotAllowedException,
        )
        assertTrue(
            runCatching {
                repository.restoreBackupServers(listOf(baseEntry.copy(config = baseEntry.config.copy(primaryUrl = "https://u:p@music.example.com"))))
            }.exceptionOrNull() is IllegalArgumentException,
        )
        assertTrue(
            runCatching {
                repository.restoreBackupServers(
                    listOf(
                        baseEntry.copy(
                            config = baseEntry.config.copy(
                                primaryUrl = "https://music.example.com/sub",
                                fallbackUrl = "https://music.example.com:443/sub",
                                fallbackUrls = listOf("https://music.example.com:443/sub", "https://other.example.com/sub"),
                            ),
                        ),
                    ),
                )
            }.exceptionOrNull() is DuplicateServerUrlsException,
        )
    }

    @Test
    fun `editing existing server routes preserves explicit 443 and keeps stored credential when routes omit or keep port`() = runTest {
        val repository = newRepository(tempFolder.newFile("edit_route_443.preferences_pb"), backgroundScope, AesGcmJvmCredentialCipher())
        val reachableRoute = server.url("/navidrome").toString()
        enqueueOkHandshake()
        val initial = repository.testAndSaveServer(
            ServerDraft(
                name = "Home NAS",
                primaryUrl = reachableRoute,
                fallbackUrls = listOf("https://wan.example.com:443/navidrome/"),
                username = "alice",
                secret = "saved-password",
                allowInsecureHttp = true,
            ),
        ).getOrThrow()

        assertEquals(listOf("https://wan.example.com:443/navidrome"), initial.fallbackUrls)
        assertEquals("https://wan.example.com:443/navidrome", initial.fallbackUrl)

        // Edit routes without re-entering password: keep explicit :443 on one route and omit port on another.
        enqueueOkHandshake()
        val edited = repository.testAndSaveServer(
            ServerDraft(
                id = initial.id,
                name = initial.name,
                primaryUrl = reachableRoute,
                fallbackUrls = listOf(
                    "https://wan.example.com:443/navidrome",
                    "https://backup.example.com/navidrome",
                ),
                username = initial.username,
                secret = "",
                authMode = initial.authMode,
                allowInsecureHttp = true,
            ),
        ).getOrThrow()

        assertEquals(
            listOf("https://wan.example.com:443/navidrome", "https://backup.example.com/navidrome"),
            edited.fallbackUrls,
        )
        assertEquals("saved-password", repository.getDecryptedSecret(initial.id))
        assertEquals(edited, repository.servers.first().single())
    }

    @Test
    fun `multiple collectors of servers and activeServer do not repeat registry syncs and initial sync precedes first read`() = runTest {
        val file = tempFolder.newFile("shared_servers_flow.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope, produceFile = { file })
        val expectedPin = List(32) { "CD" }.joinToString(":")
        dataStore.edit { prefs ->
            prefs[stringPreferencesKey("servers_v1")] = """
                {"servers":[
                    {"id":"srv-pinned","name":"Pinned NAS","username":"alice",
                     "primaryUrl":"https://pinned.example.com/navidrome",
                     "pinnedCertSha256":"$expectedPin","isActive":true}
                ]}
            """.trimIndent()
        }

        val registry = TofuCertificateRegistry()
        val client = SharedOkHttpClientFactory.create(registry, TEST_APP_VERSION_NAME)
        val resolver = ServerEndpointResolver()
        val repository = DataStoreServerRepository(
            dataStore = dataStore,
            credentialCipher = AesGcmJvmCredentialCipher(),
            json = json,
            certificateRegistry = registry,
            endpointResolver = resolver,
            httpExecutor = SubsonicHttpExecutor(client, json, registry, resolver),
            sharedOkHttpClient = client,
            scope = backgroundScope,
        )

        // First read must see registries already synced (TLS pin + endpoint route state).
        val initialServers = repository.servers.first()
        assertEquals(1, initialServers.size)
        assertEquals(expectedPin.replace(":", ""), registry.resolveExpectedPin("pinned.example.com", 443))
        assertTrue(resolver.routeRuntimeStates.value.containsKey(ServerId("srv-pinned")))
        val syncsAfterInitialLoad = repository.registrySyncCount
        assertEquals(1, syncsAfterInitialLoad)

        // Multiple concurrent collectors and repeated first() calls must NOT re-trigger syncs.
        val collectorJobs = List(8) {
            backgroundScope.launch { repository.servers.collect {} }
        } + List(4) {
            backgroundScope.launch { repository.activeServer.collect {} }
        }
        try {
            repeat(5) {
                assertEquals(1, repository.servers.first().size)
                assertEquals(ServerId("srv-pinned"), repository.activeServer.first()?.id)
            }
            assertEquals(syncsAfterInitialLoad, repository.registrySyncCount)

            // A single persisted mutation triggers exactly one additional sync across all collectors.
            repository.updateMusicFolder(ServerId("srv-pinned"), "folder-9")
            assertEquals("folder-9", repository.activeServer.first()?.musicFolderId)
            assertEquals(syncsAfterInitialLoad + 1, repository.registrySyncCount)
        } finally {
            collectorJobs.forEach { it.cancel() }
        }
    }

    private fun backupServer(id: String, credential: String) = ServerBackupEntry(
        config = ServerConfig(
            id = ServerId(id),
            name = id,
            primaryUrl = server.url("/$id").toString(),
            username = "listener",
            allowInsecureHttp = true,
        ),
        credential = credential,
    )

    private fun newRepository(file: File, scope: CoroutineScope, credentialCipher: CredentialCipher): ServerRepository {
        val registry = TofuCertificateRegistry()
        val client = SharedOkHttpClientFactory.create(registry, TEST_APP_VERSION_NAME)
        val resolver = ServerEndpointResolver()
        return DataStoreServerRepository(
            dataStore = PreferenceDataStoreFactory.create(scope = scope, produceFile = { file }),
            credentialCipher = credentialCipher,
            json = json,
            certificateRegistry = registry,
            endpointResolver = resolver,
            httpExecutor = SubsonicHttpExecutor(client, json, registry, resolver),
        )
    }

    private fun enqueueOkHandshake() {
        server.enqueue(
            MockResponse().setBody(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","openSubsonic":true,"openSubsonicExtensions":[]}}""",
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","openSubsonic":true}}""",
            ),
        )
    }
}
