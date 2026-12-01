package com.amplayer.navidrome.core.subsonic

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.OpenSubsonicCapabilities
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.subsonic.network.ServerEndpointResolver
import com.amplayer.navidrome.core.subsonic.network.SubsonicHttpExecutor
import com.amplayer.navidrome.core.subsonic.storage.DataStoreServerRepository
import com.amplayer.navidrome.core.subsonic.tls.SharedOkHttpClientFactory
import com.amplayer.navidrome.core.subsonic.tls.TofuCertificateRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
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
        )
        for (entries in invalidBatches) {
            assertTrue(runCatching { repository.restoreBackupServers(entries) }.isFailure)
            assertEquals(stored, file.readBytes().toList())
            assertEquals(listOf(existing), repository.exportBackupServers())
        }
        assertEquals(0, server.requestCount)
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
