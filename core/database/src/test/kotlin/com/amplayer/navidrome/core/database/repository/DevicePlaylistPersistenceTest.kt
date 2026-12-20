package com.amplayer.navidrome.core.database.repository

import com.amplayer.navidrome.core.database.PlaylistAddResult
import com.amplayer.navidrome.core.database.entity.PlaylistEntity
import com.amplayer.navidrome.core.database.entity.PlaylistSongCrossRef
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DevicePlaylistPersistenceTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    private val local = ServerId("local:test")
    private val other = ServerId("other-server")
    private val a = song("a", 2_800)
    private val b = song("b", 1_900)
    private val c = song("c", 4_200)
    private val d = song("d", 5_100)

    @Test
    fun `create and append persist order and counts across opens and isolate equal ids`() = runTest {
        val db = temporaryFolder.newFile("device-playlists.db")
        val created = db.openPlaylistDatabase().use { connection ->
            connection.installPlaylistSchemaV6()
            connection.playlistTransaction {
                insertSongs(local, listOf(b.copy(title = "Cached B", isStarred = true)))
                val created = details.createDevice(local, "  Mix  ", listOf(b, a, b.copy(title = "Duplicate")))
                assertTrue(created.playlist.id.startsWith("device-playlist:"))
                assertEquals("Mix", created.playlist.name)
                val otherA = a.copy(serverId = other, title = "Other A")
                insertSongs(other, listOf(otherA))
                upsertPlaylist(PlaylistEntity(other.value, created.playlist.id, "Other mix", songCount = 1))
                upsertPlaylistSongs(listOf(PlaylistSongCrossRef(other.value, created.playlist.id, otherA.id, 0)))
                created
            }
        }
        val id = created.playlist.id

        db.openPlaylistDatabase().use { connection ->
            connection.playlistTransaction {
                val detail = checkNotNull(details.readDetail(local, id))
                assertEquals(created, detail)
                assertEquals(listOf("b" to 0, "a" to 1), entries(local, id))
                assertEquals(2, detail.playlist.songCount)
                assertEquals(3, detail.playlist.durationSec)
                assertEquals("Cached B", detail.songs.first().title)
                assertTrue(detail.songs.first().isStarred)
                assertTrue(runCatching {
                    details.addToDevice(local, id, listOf(c.copy(serverId = other)))
                }.exceptionOrNull() is IllegalArgumentException)
                assertEquals(PlaylistAddResult(2, 3), details.addToDevice(local, id, listOf(a, d, c, d, c)))
                assertEquals(PlaylistAddResult(0, 2), details.addToDevice(local, id, listOf(c, b)))
            }
        }

        db.openPlaylistDatabase().use { connection ->
            val dao = JdbcDevicePlaylistDao(connection)
            val detail = checkNotNull(dao.details.readDetail(local, id))
            assertEquals(listOf("b", "a", "d", "c"), detail.songs.map { it.id })
            assertEquals(listOf("b" to 0, "a" to 1, "d" to 2, "c" to 3), dao.entries(local, id))
            assertEquals(4, detail.playlist.songCount)
            assertEquals(12, detail.playlist.durationSec)
            assertEquals("b-cover", detail.playlist.coverArtId)
            val otherDetail = checkNotNull(dao.details.readDetail(other, id))
            assertEquals("Other mix", otherDetail.playlist.name)
            assertEquals(1, otherDetail.playlist.songCount)
            assertEquals(listOf("Other A"), otherDetail.songs.map { it.title })
            assertEquals(listOf("a" to 0), dao.entries(other, id))
        }
    }

    @Test
    fun `rescan restores surviving entries and keeps empty playlists across opens`() = runTest {
        val db = temporaryFolder.newFile("rescanned-playlists.db")
        val scannedId = "local-m3u:mix"
        val otherTrack = c.copy(serverId = other)
        val (mix, empty, losesAll) = db.openPlaylistDatabase().use { connection ->
            connection.installPlaylistSchemaV6()
            connection.playlistTransaction {
                val mix = details.createDevice(local, "Mix", listOf(b, c, a)).playlist
                val empty = details.createDevice(local, "Empty", emptyList()).playlist
                val losesAll = details.createDevice(local, "Missing", listOf(c)).playlist
                insertSongs(other, listOf(otherTrack))
                upsertPlaylist(PlaylistEntity(other.value, mix.id, "Other mix", songCount = 1))
                upsertPlaylistSongs(listOf(PlaylistSongCrossRef(other.value, mix.id, otherTrack.id, 0)))
                upsertPlaylist(PlaylistEntity(local.value, scannedId, mix.name, songCount = 1))
                upsertPlaylistSongs(listOf(PlaylistSongCrossRef(local.value, scannedId, a.id, 0)))
                Triple(mix, empty, losesAll)
            }
        }
        val refreshedB = b.copy(title = "Refreshed B", durationMs = 3_800, coverArtId = "fresh-cover")

        db.openPlaylistDatabase().use { connection ->
            connection.playlistTransaction {
                val snapshot = snapshot(local)
                assertEquals(
                    mapOf(mix.id to listOf(b.id, c.id, a.id), empty.id to emptyList(), losesAll.id to listOf(c.id)),
                    snapshot,
                )
                assertFalse(scannedId in snapshot)
                deleteCatalogSongs(local)
                assertTrue(entries(local, mix.id).isEmpty())
                assertTrue(entries(local, scannedId).isEmpty())
                val scannedSongs = listOf(a, song("new", 900), refreshedB)
                insertSongs(local, scannedSongs)
                upsertPlaylist(PlaylistEntity(local.value, scannedId, mix.name, songCount = 2))
                upsertPlaylistSongs(listOf(
                    PlaylistSongCrossRef(local.value, scannedId, a.id, 0),
                    PlaylistSongCrossRef(local.value, scannedId, a.id, 1),
                ))
                restoreLocalDevicePlaylistTracks(local.value, snapshot, scannedSongs)
            }
        }

        db.openPlaylistDatabase().use { connection ->
            val dao = JdbcDevicePlaylistDao(connection)
            val detail = checkNotNull(dao.details.readDetail(local, mix.id))
            assertEquals(listOf(refreshedB, a), detail.songs)
            assertEquals(listOf(b.id to 0, a.id to 1), dao.entries(local, mix.id))
            assertEquals(mix.copy(songCount = 2, durationSec = 5, coverArtId = "fresh-cover"), detail.playlist)
            val emptyDetail = checkNotNull(dao.details.readDetail(local, empty.id))
            assertEquals(empty, emptyDetail.playlist)
            assertTrue(emptyDetail.songs.isEmpty())
            val missingDetail = checkNotNull(dao.details.readDetail(local, losesAll.id))
            assertEquals(losesAll.copy(songCount = 0, durationSec = 0, coverArtId = null), missingDetail.playlist)
            assertTrue(missingDetail.songs.isEmpty())
            assertEquals(listOf(a.id to 0, a.id to 1), dao.entries(local, scannedId))
            assertEquals(listOf(otherTrack), checkNotNull(dao.details.readDetail(other, mix.id)).songs)
        }
    }

    @Test
    fun `removeSongsFromDevice and membership queries stay persistent and deduplicated`() = runTest {
        val db = temporaryFolder.newFile("device-playlist-dedup-remove.db")
        val playlistId = db.openPlaylistDatabase().use { connection ->
            connection.installPlaylistSchemaV6()
            connection.playlistTransaction {
                val created = details.createDevice(local, "Workout", listOf(a, b, c))
                val id = created.playlist.id
                val rows = getPlaylistSongMembership(local.value, listOf("a", "b"))
                assertEquals(setOf("a", "b"), rows.filter { it.playlistId == id }.map { it.songId }.toSet())
                assertEquals(3, getCachedSongCountsByPlaylistIds(local.value, listOf(id)).single().cachedCount)

                val removed = details.removeSongsFromDevice(local, id, listOf("a", " c "))
                assertEquals(2, removed)
                id
            }
        }

        db.openPlaylistDatabase().use { connection ->
            val dao = JdbcDevicePlaylistDao(connection)
            val detail = checkNotNull(dao.details.readDetail(local, playlistId))
            assertEquals(listOf("b"), detail.songs.map { it.id })
            assertEquals(1, detail.playlist.songCount)
            assertEquals(1, detail.playlist.durationSec)
            assertEquals(emptyList<Any>(), dao.getPlaylistSongMembership(local.value, listOf("a", "c")))
        }
    }

    private fun song(id: String, durationMs: Long) = Song(
        id = id, serverId = local, title = id, displayArtist = "Artist",
        durationMs = durationMs, coverArtId = "$id-cover",
    )
}
