package com.amplayer.navidrome.core.network.storage

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.network.AesGcmJvmCredentialCipher
import com.amplayer.navidrome.core.network.tls.TofuCertificateRegistry
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DataStoreServerRepositoryPluginActivationTest {

    private fun withRepository(block: suspend (DataStoreServerRepository) -> Unit) = runBlocking {
        val tempDir = Files.createTempDirectory("ds-server-repo-test").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dataStore = PreferenceDataStoreFactory.create(
            scope = scope,
            produceFile = { File(tempDir, "servers.preferences_pb") },
        )
        val repo = DataStoreServerRepository(
            dataStore = dataStore,
            credentialCipher = AesGcmJvmCredentialCipher(),
            json = Json { ignoreUnknownKeys = true },
            certificateRegistry = TofuCertificateRegistry(),
            scope = scope,
        )
        try {
            block(repo)
        } finally {
            repo.close()
            scope.cancel()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `savePluginServer with activateImmediately=false on empty store keeps activeServer null until explicitly activated`() = withRepository { repo ->
        val homeLabId = ServerId.forPlugin("weilox.navidrome@inst_homelab")
        val saved = repo.savePluginServer(
            serverId = homeLabId,
            name = "Home Lab",
            activateImmediately = false,
        ).getOrThrow()

        assertFalse("Saved plugin must remain inactive when activateImmediately=false", saved.isActive)
        assertEquals(listOf(homeLabId), repo.servers.first().map { it.id })
        assertNull(
            "activeServer must stay null so Onboarding remains mounted while PluginAuthSheet opens",
            repo.activeServer.first(),
        )

        val activated = repo.savePluginServer(
            serverId = homeLabId,
            name = "Home Lab",
            activateImmediately = true,
        ).getOrThrow()
        assertTrue(activated.isActive)
        assertEquals(homeLabId, repo.activeServer.first()?.id)

        // Subsequent rename with activateImmediately=false preserves existing active state.
        val renamed = repo.savePluginServer(
            serverId = homeLabId,
            name = "Home Lab Renamed",
            activateImmediately = false,
        ).getOrThrow()
        assertTrue(renamed.isActive)
        assertEquals("Home Lab Renamed", repo.activeServer.first()?.name)
        assertTrue(
            "Newly created plugin instances must default backgroundCatalogSyncEnabled=true so full-sync plugins auto-sync",
            renamed.backgroundCatalogSyncEnabled,
        )

        // Explicit user disable must be preserved across subsequent plugin renames / saves.
        repo.updateBackgroundCatalogSyncEnabled(homeLabId, enabled = false)
        val renamedAgain = repo.savePluginServer(
            serverId = homeLabId,
            name = "Home Lab Final",
            activateImmediately = false,
        ).getOrThrow()
        assertFalse(
            "Explicit backgroundCatalogSyncEnabled=false must survive subsequent savePluginServer calls",
            renamedAgain.backgroundCatalogSyncEnabled,
        )
    }

    @Test
    fun `deleting an inactive onboarding plugin does not auto-activate another inactive plugin while deleting active promotes sibling`() = withRepository { repo ->
        val firstId = ServerId.forPlugin("weilox.navidrome@inst_1")
        val secondId = ServerId.forPlugin("weilox.navidrome@inst_2")

        repo.savePluginServer(firstId, "Server 1", activateImmediately = false).getOrThrow()
        repo.savePluginServer(secondId, "Server 2", activateImmediately = false).getOrThrow()
        assertNull(repo.activeServer.first())

        repo.deleteServer(firstId)
        assertNull(
            "Deleting an inactive plugin during onboarding must not auto-activate remaining inactive plugins",
            repo.activeServer.first(),
        )

        // Activate secondId, add third, then delete active secondId -> third becomes active.
        val thirdId = ServerId.forPlugin("weilox.navidrome@inst_3")
        repo.setActiveServer(secondId)
        repo.savePluginServer(thirdId, "Server 3", activateImmediately = false).getOrThrow()
        assertEquals(secondId, repo.activeServer.first()?.id)

        repo.deleteServer(secondId)
        assertEquals(thirdId, repo.activeServer.first()?.id)
    }
}
