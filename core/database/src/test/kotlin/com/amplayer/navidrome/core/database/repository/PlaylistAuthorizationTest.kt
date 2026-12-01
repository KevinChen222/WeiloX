package com.amplayer.navidrome.core.database.repository

import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class PlaylistAuthorizationTest {
    private val serverId = ServerId("remote-a")
    private val account = ServerConfig(serverId, "Music", "https://music.example.com", username = "alias")
    private val keyAccount = account.copy(authMode = AuthMode.OPEN_SUBSONIC_API_KEY)
    private val device = Playlist("device-playlist:one", serverId, "Device")
    private val owned = Playlist("owned", serverId, "Owned", owner = "actual-owner")
    private val aliasOwned = Playlist("alias-owned", serverId, "Other", owner = account.username)

    @Test
    fun `API key observes tokenInfo owner once across room emissions`() = runTest {
        val verified = CompletableDeferred<String?>()
        val rows = MutableStateFlow(listOf(device, owned, aliasOwned, owned.copy(id = "smart", isSmart = true)))
        var lookups = 0
        val auth = PlaylistAuthorization(flowOf(listOf(keyAccount))) { id ->
            assertEquals(serverId, id)
            lookups++
            verified.await()
        }
        val emissions = mutableListOf<List<Playlist>>()
        backgroundScope.launch { auth.observeWritablePlaylists(serverId, rows).collect { emissions += it } }
        runCurrent()
        assertEquals(listOf(device), emissions.last())

        verified.complete(owned.owner)
        runCurrent()
        assertEquals(listOf(device, owned), emissions.last())
        val updated = owned.copy(songCount = 5)
        rows.value = listOf(updated, device, aliasOwned)
        runCurrent()
        assertEquals(listOf(updated, device), emissions.last())
        assertEquals(1, lookups)
    }

    @Test
    fun `lookup failure preserves observation and room updates for device playlists`() = runTest {
        val rows = MutableStateFlow(listOf(device, owned, aliasOwned))
        var lookups = 0
        val auth = PlaylistAuthorization(flowOf(listOf(keyAccount))) {
            lookups++
            throw IOException("tokenInfo unavailable")
        }
        val emissions = mutableListOf<List<Playlist>>()
        backgroundScope.launch { auth.observeWritablePlaylists(serverId, rows).collect { emissions += it } }
        runCurrent()
        assertEquals(listOf(device), emissions.last())
        val updated = device.copy(songCount = 3)
        rows.value = listOf(updated, owned)
        runCurrent()
        assertEquals(listOf(updated), emissions.last())
        assertEquals(1, lookups)
    }

    @Test
    fun `changing server config clears verified owner and cancels superseded lookups`() = runTest {
        val configs = MutableStateFlow(listOf(keyAccount))
        val pending = CompletableDeferred<String?>()
        val lookups = mutableListOf<ServerId>()
        var cancelled = false
        val auth = PlaylistAuthorization(configs) { id ->
            lookups += id
            if (lookups.size == 1) owned.owner else try {
                pending.await()
            } finally {
                cancelled = true
            }
        }
        val emissions = mutableListOf<List<Playlist>>()
        backgroundScope.launch {
            auth.observeWritablePlaylists(serverId, flowOf(listOf(device, owned, aliasOwned))).collect { emissions += it }
        }
        runCurrent()
        assertEquals(listOf(device, owned), emissions.last())

        configs.value = listOf(keyAccount.copy(primaryUrl = "https://new.example.com"))
        runCurrent()
        assertEquals(listOf(device), emissions.last())
        configs.value = listOf(keyAccount.copy(id = ServerId("remote-b")))
        runCurrent()
        assertTrue(cancelled)
        pending.complete(owned.owner)
        runCurrent()
        assertEquals(listOf(device), emissions.last())
        assertEquals(listOf(serverId, serverId), lookups)
    }

    @Test
    fun `salt and local observations need no tokenInfo`() = runTest {
        val local = ServerId("local:folder")
        val localDevice = device.copy(serverId = local)
        val auth = PlaylistAuthorization(flowOf(listOf(account))) { error("Unexpected tokenInfo") }
        assertEquals(listOf(aliasOwned), auth.observeWritablePlaylists(serverId, flowOf(listOf(owned, aliasOwned))).first())
        assertEquals(listOf(localDevice), auth.observeWritablePlaylists(local, flowOf(listOf(localDevice))).first())
    }
}
