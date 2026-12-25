package com.amplayer.navidrome.core.database.repository

import com.amplayer.navidrome.core.database.OnlinePlaylistSyncException
import com.amplayer.navidrome.core.database.PlaylistAddResult
import com.amplayer.navidrome.core.database.isDevicePlaylist
import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.OpenSubsonicCapabilities
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.PlaylistWithSongs
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginSourceException
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class OnlinePlaylistSyncTest {
    private val serverId = ServerId("remote-a")
    private val otherServerId = ServerId("remote-b")
    private val account = ServerConfig(serverId, "Music", "https://music.example.com", username = "listener")

    @Test
    fun `writable targets include device and exact owner only`() {
        val owned = playlist("owned", isPublic = true)
        val device = playlist("device-playlist:device", owner = null)
        val choices = listOf(
            owned, device, playlist("other", owner = "other", isPublic = true),
            playlist("unknown", owner = null), playlist("case", owner = "Listener"),
            playlist("smart", isSmart = true), playlist("readonly", isReadOnly = true),
        )
        assertEquals(listOf(owned, device), filterWritablePlaylists(choices, serverId, account.username))
        assertEquals(listOf(device), filterWritablePlaylists(choices, serverId, null))
        assertTrue(filterWritablePlaylists(choices, otherServerId, account.username).isEmpty())
        val localId = ServerId("local:folder")
        assertEquals(
            listOf(device.copy(serverId = localId)),
            filterWritablePlaylists(
                listOf(device, playlist("local-m3u:scan")).map { it.copy(serverId = localId) }, localId, null,
            ),
        )
    }

    @Test
    fun `create normalizes input and synchronizes list and ordered detail`() = runTest {
        val f = Fixture()
        val new = f.sync.create(serverId, "  New list  ", listOf(song("b"), song("a"), song("b")))
        assertEquals("New list", new.playlist.name)
        assertEquals(listOf("b", "a"), new.songs.map { it.id })
        assertEquals(new.playlist, f.cached.getValue(serverId to new.playlist.id).playlist)
        assertEquals(new, f.cached[serverId to new.playlist.id])
        assertNull(runCatching { f.sync.create(serverId, " ", emptyList()) }.getOrNull())
        assertTrue(runCatching { f.sync.create(serverId, "Mixed", listOf(song("a").copy(serverId = otherServerId))) }.isFailure)
        assertEquals(1, f.creates)
    }

    @Test
    fun `append skips existing IDs and keeps server order and preexisting repeats`() = runTest {
        val f = Fixture()
        f.seed(detail(playlist("p"), "x", "x", "a"))
        // Cached membership is intentionally stale.
        f.cached[serverId to "p"] = detail(playlist("p"), "b")
        val result = f.sync.add(serverId, "p", listOf(song("x"), song("b"), song("b"), song("c")))
        assertEquals(PlaylistAddResult(2, 2), result)
        assertEquals(listOf(listOf("b", "c")), f.appends)
        assertEquals(2, f.detailReads)
        val cached = f.cached.getValue(serverId to "p")
        assertEquals(listOf("x", "x", "a", "b", "c"), cached.songs.map { it.id })
        assertEquals(5, cached.playlist.songCount)
        assertEquals(PlaylistAddResult(0, 2), f.sync.add(serverId, "p", listOf(song("c"), song("a"))))
        assertEquals(1, f.appends.size)
        assertEquals(3, f.detailReads)
        assertEquals(0, f.tokenInfoReads)
    }

    @Test
    fun `fresh permissions reject foreign smart readonly and unknown owners`() = runTest {
        val f = Fixture()
        val restricted = listOf(
            playlist("p", owner = "elsewhere", isPublic = true), playlist("p", owner = null),
            playlist("p", isReadOnly = true), playlist("p", isSmart = true),
        )
        for (playlist in restricted) {
            f.seed(detail(playlist))
            f.cached[serverId to "p"] = detail(playlist("p"))
            assertDenied { f.sync.add(serverId, "p", listOf(song("a"))) }
        }
        assertTrue(f.appends.isEmpty())
    }

    @Test
    fun `API key append uses fresh tokenInfo owner and rejects a configured alias or lookup failure`() = runTest {
        val f = Fixture()
        f.config = account.copy(authMode = AuthMode.OPEN_SUBSONIC_API_KEY)
        f.tokenInfo = { "actual-owner" }
        f.seed(detail(playlist("owned", owner = "actual-owner"), "a"))
        f.seed(detail(playlist("alias-owned", owner = account.username)))
        assertDenied { f.sync.add(serverId, "alias-owned", listOf(song("b"))) }
        assertEquals(PlaylistAddResult(1, 0), f.sync.add(serverId, "owned", listOf(song("b"))))
        assertEquals(listOf("a", "b"), f.cached.getValue(serverId to "owned").songs.map { it.id })

        val detailReads = f.detailReads
        f.tokenInfo = { null }
        assertDenied { f.sync.add(serverId, "owned", listOf(song("c"))) }
        f.tokenInfo = { throw IOException("tokenInfo unavailable") }
        assertDenied { f.sync.add(serverId, "owned", listOf(song("c"))) }
        assertEquals(detailReads, f.detailReads)
        assertEquals(4, f.tokenInfoReads)
        assertEquals(listOf(listOf("b")), f.appends)
    }

    @Test
    fun `API key creation needs no tokenInfo lookup`() = runTest {
        val f = Fixture()
        f.config = account.copy(
            authMode = AuthMode.OPEN_SUBSONIC_API_KEY,
            capabilities = OpenSubsonicCapabilities(serverType = "navidrome"),
        )
        val created = f.sync.create(serverId, "API key playlist", listOf(song("a")))
        assertEquals(1, f.creates)
        assertFalse(created.playlist.isPublic)
        assertEquals(created, f.cached[serverId to created.playlist.id])
        assertEquals(0, f.tokenInfoReads)
    }

    @Test
    fun `concurrent appends deduplicate against the first committed append`() = runTest {
        val f = Fixture()
        f.seed(detail(playlist("p")))
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        f.beforeAppend = {
            entered.complete(Unit)
            release.await()
        }
        val first = async { f.sync.add(serverId, "p", listOf(song("a"), song("b"))) }
        entered.await()
        val second = async(start = CoroutineStart.UNDISPATCHED) { f.sync.add(serverId, "p", listOf(song("b"), song("c"))) }
        assertEquals(1, f.detailReads)
        release.complete(Unit)
        assertEquals(PlaylistAddResult(2, 0), first.await())
        assertEquals(PlaylistAddResult(1, 1), second.await())
        assertEquals(listOf(listOf("a", "b"), listOf("c")), f.appends)
    }

    @Test
    fun `old list completes before create and refresh keeps both device and other server rows`() = runTest {
        val f = Fixture()
        val device = detail(playlist("device-playlist:device"), "disk")
        val other = detail(playlist("remote-old").copy(serverId = otherServerId))
        val removed = detail(playlist("remote-old"))
        f.seed(device, cachedOnly = true)
        f.seed(other)
        f.seed(removed, cachedOnly = true)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        f.afterListSnapshot = {
            entered.complete(Unit)
            release.await()
        }
        // A remote collision with the reserved device namespace must be discarded.
        f.remote[serverId to device.playlist.id] = detail(device.playlist.copy(name = "Collision"))
        val refresh = async { f.sync.refreshList(serverId) }
        entered.await()
        val create = async(start = CoroutineStart.UNDISPATCHED) { f.sync.create(serverId, "New", emptyList()) }
        assertFalse(create.isCompleted)
        f.sync.refreshList(otherServerId)
        assertEquals(0, f.creates)
        release.complete(Unit)
        refresh.await()
        val created = create.await()
        assertEquals(setOf(device, other, created), f.cached.values.toSet())
    }

    @Test
    fun `older detail refresh cannot overwrite appended positions`() = runTest {
        val f = Fixture()
        f.seed(detail(playlist("p"), "a"))
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        f.afterDetailSnapshot = {
            entered.complete(Unit)
            release.await()
        }
        val refresh = async { f.sync.refreshDetail(serverId, "p") }
        entered.await()
        val append = async(start = CoroutineStart.UNDISPATCHED) { f.sync.add(serverId, "p", listOf(song("b"))) }
        assertTrue(f.appends.isEmpty())
        release.complete(Unit)
        assertEquals(listOf("a"), refresh.await().songs.map { it.id })
        assertEquals(PlaylistAddResult(1, 0), append.await())
        assertEquals(listOf("a", "b"), f.cached.getValue(serverId to "p").songs.map { it.id })
    }

    @Test
    fun `rejected writes keep cache and acknowledged writes expose sync failure`() = runTest {
        val f = Fixture()
        val original = detail(playlist("p"), "a")
        f.seed(original)
        f.beforeAppend = { throw PluginSourceException(PluginErrorCode.AUTH_REQUIRED, "Server refused") }
        assertDenied { f.sync.add(serverId, "p", listOf(song("b"))) }
        assertEquals(original, f.cached[serverId to "p"])

        val failure = IOException("readback unavailable")
        f.beforeAppend = { f.afterDetailSnapshot = { throw failure } }
        val error = runCatching { f.sync.add(serverId, "p", listOf(song("b"))) }.exceptionOrNull()
        assertTrue(error is OnlinePlaylistSyncException)
        assertSame(failure, error!!.cause)
        assertEquals(original, f.cached[serverId to "p"])
        f.afterDetailSnapshot = {}
        assertEquals(PlaylistAddResult(0, 1), f.sync.add(serverId, "p", listOf(song("b"))))
        assertEquals(listOf("a", "b"), f.cached.getValue(serverId to "p").songs.map { it.id })
    }

    @Test
    fun `remove deletes matched song index or falls back by id and updates cached detail`() = runTest {
        val f = Fixture()
        f.seed(detail(playlist("p"), "a", "b", "c"))

        assertTrue(f.sync.remove(serverId, "p", songId = "b", songIndex = 1))
        assertEquals(listOf(1), f.removedIndexes)
        assertEquals(listOf("a", "c"), f.cached.getValue(serverId to "p").songs.map { it.id })

        // Stale UI index falls back to current server song ID position.
        assertTrue(f.sync.remove(serverId, "p", songId = "c", songIndex = 9))
        assertEquals(listOf(1, 1), f.removedIndexes)
        assertEquals(listOf("a"), f.cached.getValue(serverId to "p").songs.map { it.id })

        // Missing song returns false without issuing a remove call.
        assertFalse(f.sync.remove(serverId, "p", songId = "missing", songIndex = 0))
        assertEquals(listOf(1, 1), f.removedIndexes)
    }

    @Test
    fun `batch removeSongs removes all matching occurrences in descending index order and syncs Room`() = runTest {
        val f = Fixture()
        f.remote[serverId to "p"] = detail(playlist("p"), "a", "b", "a", "c")

        val removedCount = f.sync.removeSongs(serverId, "p", listOf(" a ", "c"))
        assertEquals(3, removedCount)
        assertEquals(listOf(3, 2, 0), f.removedIndexes)
        assertEquals(listOf("b"), f.cached.getValue(serverId to "p").songs.map { it.id })

        // Removing again is a clean idempotent no-op
        assertEquals(0, f.sync.removeSongs(serverId, "p", listOf("a")))
        assertEquals(listOf(3, 2, 0), f.removedIndexes)
    }

    private suspend fun assertDenied(block: suspend () -> Unit) {
        val failure = runCatching { block() }.exceptionOrNull() as? PluginSourceException
        assertEquals(PluginErrorCode.AUTH_REQUIRED, failure?.code)
    }

    private inner class Fixture {
        private val configs = MutableStateFlow(listOf(account))
        var config: ServerConfig
            get() = configs.value.single()
            set(value) { configs.value = listOf(value) }
        var creates = 0
        var detailReads = 0
        var tokenInfoReads = 0
        var tokenInfo: suspend (ServerId) -> String? = { null }
        private val authorization = PlaylistAuthorization(configs) { id ->
            tokenInfoReads++
            tokenInfo(id)
        }
        var beforeAppend: suspend () -> Unit = {}
        var afterListSnapshot: suspend () -> Unit = {}
        var afterDetailSnapshot: suspend () -> Unit = {}
        val appends = mutableListOf<List<String>>()
        val removedIndexes = mutableListOf<Int>()
        val remote = linkedMapOf<Pair<ServerId, String>, PlaylistWithSongs>()
        val cached = linkedMapOf<Pair<ServerId, String>, PlaylistWithSongs>()
        private suspend fun loadPlaylist(id: ServerId, playlistId: String): PlaylistWithSongs {
            detailReads++
            return remote.getValue(id to playlistId).also { afterDetailSnapshot() }
        }

        val sync = OnlinePlaylistSync(
            loadPlaylists = { id ->
                remote.values.map { it.playlist }.filter { it.serverId == id }.also {
                    if (id == serverId) afterListSnapshot()
                }
            },
            loadPlaylist = ::loadPlaylist,
            createPlaylist = { id, name, ids ->
                creates++
                detail(playlist("created-$creates").copy(serverId = id, name = name), *ids.toTypedArray()).also {
                    remote[id to it.playlist.id] = it
                }
            },
            appendMissingSongs = { id, playlistId, requestedIds ->
                val username = authorization.currentUsername(id) ?: throw PluginSourceException(PluginErrorCode.AUTH_REQUIRED, "Unknown user")
                val current = loadPlaylist(id, playlistId)
                if (!current.playlist.isWritableBy(id, username)) throw PluginSourceException(PluginErrorCode.AUTH_REQUIRED, "Not writable")
                val existing = current.songs.mapTo(HashSet()) { it.id }
                val missing = requestedIds.filter(existing::add)
                if (missing.isNotEmpty()) {
                    beforeAppend()
                    appends += missing
                    remote[id to playlistId] = detail(current.playlist, *(current.songs.map { it.id } + missing).toTypedArray())
                }
                PlaylistAppendSnapshot(current, missing)
            },
            removePlaylistSongIndex = { id, playlistId, songIndex ->
                val current = remote.getValue(id to playlistId)
                removedIndexes += songIndex
                val remaining = current.songs.toMutableList().apply { removeAt(songIndex) }
                remote[id to playlistId] = detail(current.playlist, *remaining.map { it.id }.toTypedArray())
            },
            replaceList = { id, playlists ->
                cached.entries.removeAll { (key, value) ->
                    key.first == id && !value.playlist.isDevicePlaylist && playlists.none { it.id == key.second }
                }
                for (playlist in playlists) {
                    val key = id to playlist.id
                    cached[key] = cached[key]?.copy(playlist = playlist) ?: PlaylistWithSongs(playlist)
                }
            },
            replaceDetail = { cached[it.playlist.serverId to it.playlist.id] = it },
        )

        fun seed(detail: PlaylistWithSongs, cachedOnly: Boolean = false) {
            val key = detail.playlist.serverId to detail.playlist.id
            cached[key] = detail
            if (!cachedOnly) remote[key] = detail
        }
    }

    private fun playlist(
        id: String,
        owner: String? = "listener",
        isPublic: Boolean = false,
        isSmart: Boolean = false,
        isReadOnly: Boolean = false,
    ) = Playlist(id, serverId, id, owner = owner, isPublic = isPublic, isSmart = isSmart, isReadOnly = isReadOnly)

    private fun detail(playlist: Playlist, vararg ids: String) =
        PlaylistWithSongs(playlist.copy(songCount = ids.size), ids.map { song(it).copy(serverId = playlist.serverId) }.toImmutableList())

    private fun song(id: String) = Song(id, serverId, id, displayArtist = "Artist")
}
