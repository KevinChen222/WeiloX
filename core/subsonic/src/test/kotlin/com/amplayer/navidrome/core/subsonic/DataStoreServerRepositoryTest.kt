package com.amplayer.navidrome.core.subsonic

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.amplayer.navidrome.core.subsonic.network.ServerEndpointResolver
import com.amplayer.navidrome.core.subsonic.network.SubsonicHttpExecutor
import com.amplayer.navidrome.core.subsonic.storage.DataStoreServerRepository
import com.amplayer.navidrome.core.subsonic.tls.SharedOkHttpClientFactory
import com.amplayer.navidrome.core.subsonic.tls.TofuCertificateRegistry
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

        // Delete active server -> remaining server becomes active & deleted secret is purged
        repository.deleteServer(saved1.id)
        assertEquals(1, repository.servers.first().size)
        assertEquals(saved2.id, repository.activeServer.first()?.id)
        assertNull(repository.getDecryptedSecret(saved1.id))
        assertEquals(secret2, repository.getDecryptedSecret(saved2.id))
        assertTrue(repository.servers.first().single().isActive)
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
