package com.amplayer.navidrome.core.database.repository

import androidx.room.InvalidationTracker
import androidx.sqlite.db.SupportSQLiteOpenHelper
import com.amplayer.navidrome.core.database.AmPlayerDatabase
import com.amplayer.navidrome.core.database.LocalCatalogRoot
import com.amplayer.navidrome.core.database.LocalRootCatalog
import com.amplayer.navidrome.core.database.LocalScanAudioCacheRecord
import com.amplayer.navidrome.core.database.LocalScanIndexDelta
import com.amplayer.navidrome.core.database.LocalScanLyricsCacheRecord
import com.amplayer.navidrome.core.database.LocalScanSidecarCacheRecord
import com.amplayer.navidrome.core.database.dao.AlbumDao
import com.amplayer.navidrome.core.database.dao.ArtistDao
import com.amplayer.navidrome.core.database.dao.CacheFreshnessLedgerDao
import com.amplayer.navidrome.core.database.dao.GenreDao
import com.amplayer.navidrome.core.database.dao.LocalFolderBrowseDao
import com.amplayer.navidrome.core.database.dao.LocalRootDao
import com.amplayer.navidrome.core.database.dao.LocalScanIndexDao
import com.amplayer.navidrome.core.database.dao.LyricsCacheDao
import com.amplayer.navidrome.core.database.dao.MusicFolderDao
import com.amplayer.navidrome.core.database.dao.OfflineDownloadDao
import com.amplayer.navidrome.core.database.dao.PlaybackPersistenceDao
import com.amplayer.navidrome.core.database.dao.PlaylistDao
import com.amplayer.navidrome.core.database.dao.RemoteKeyDao
import com.amplayer.navidrome.core.database.dao.RemoteTrackProbeDao
import com.amplayer.navidrome.core.database.dao.SearchDao
import com.amplayer.navidrome.core.database.dao.SongDao
import com.amplayer.navidrome.core.database.dao.SongLyricsUserOffsetDao
import com.amplayer.navidrome.core.database.dao.SourceMigrationLedgerDao
import com.amplayer.navidrome.core.database.dao.SyncMutationDao
import com.amplayer.navidrome.core.database.entity.AlbumArtistCrossRef
import com.amplayer.navidrome.core.database.entity.AlbumEntity
import com.amplayer.navidrome.core.database.entity.AlbumListEntryEntity
import com.amplayer.navidrome.core.database.entity.ArtistEntity
import com.amplayer.navidrome.core.database.entity.GenreEntity
import com.amplayer.navidrome.core.database.entity.LocalFolderNodeEntity
import com.amplayer.navidrome.core.database.entity.LocalRootEntryEntity
import com.amplayer.navidrome.core.database.entity.LocalRootSnapshotEntity
import com.amplayer.navidrome.core.database.entity.LocalScanAudioCacheEntity
import com.amplayer.navidrome.core.database.entity.LocalScanLyricsCacheEntity
import com.amplayer.navidrome.core.database.entity.LocalScanSidecarCacheEntity
import com.amplayer.navidrome.core.database.entity.SongArtistCrossRef
import com.amplayer.navidrome.core.database.entity.SongEntity
import com.amplayer.navidrome.core.database.entity.SongGenreCrossRef
import com.amplayer.navidrome.core.database.entity.SongWithRelations
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import java.lang.reflect.Proxy
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for:
 * - [RoomLocalRootCatalog]: `playedAtEpochMs` preservation across rescans, delta diffing on
 *   `local_root_entries` / `local_folder_nodes` / `songs` / `albums`, 0-change no-op skipping
 *   `rebuildLocalAlbumLists()` and FTS rewrites, `configHash`/`revisionHash`, and root reconcile cleanup.
 * - [RoomLocalScanIndexStore]: CRUD, delta batches, `pruneCachedLyrics` protecting user offsets,
 *   root/server clear isolation.
 * - [AlbumDao.upsertAlbumsWithRefs]: preserving non-null `description` & tri-state `isExplicit`.
 */
class RoomLocalRootCatalogAndScanIndexTest {

    private val serverId = ServerId("local:music")
    private val otherServerId = ServerId("local:other")
    private val rootA = LocalCatalogRoot(id = "root-a", uri = "file:///music/a", enabled = true, displayName = "Music A")
    private val rootB = LocalCatalogRoot(id = "root-b", uri = "file:///music/b", enabled = true, displayName = "Music B")

    @Test
    fun `publish preserves playedAtEpochMs and skips all catalog writes on 0-change incremental rescan`() = runTest {
        var now = 10_000L
        val db = InMemoryLocalCatalogDb()
        val catalogWriter = RoomLocalRootCatalog(db = db, runInTransaction = { it() }, clockMs = { now })

        val artist = ArtistRef("art-1", "Daft Punk")
        val album1 = Album(
            id = "alb-1",
            serverId = serverId,
            title = "Discovery",
            displayArtist = artist.name,
            artistId = artist.id,
            description = "Classic French house",
            isExplicit = false,
        )
        val album2 = Album(
            id = "alb-2",
            serverId = serverId,
            title = "Homework",
            displayArtist = artist.name,
            artistId = artist.id,
            isExplicit = true,
        )
        val song1 = Song(
            id = "s-1",
            serverId = serverId,
            title = "One More Time",
            albumId = album1.id,
            albumTitle = album1.title,
            displayArtist = artist.name,
            artistId = artist.id,
            artists = persistentListOf(artist),
            albumArtists = persistentListOf(artist),
            genres = persistentListOf("Electronic"),
            durationMs = 320_000L,
            path = "file:///music/a/Discovery/01.flac",
            relativeDirectoryPath = "Discovery",
            fileName = "01.flac",
            trackNumber = 1,
        )
        val song2 = Song(
            id = "s-2",
            serverId = serverId,
            title = "Da Funk",
            albumId = album2.id,
            albumTitle = album2.title,
            displayArtist = artist.name,
            artistId = artist.id,
            artists = persistentListOf(artist),
            albumArtists = persistentListOf(artist),
            genres = persistentListOf("House"),
            durationMs = 328_000L,
            path = "file:///music/a/Homework/01.flac",
            relativeDirectoryPath = "Homework",
            fileName = "01.flac",
            trackNumber = 1,
        )

        val initialCatalog = LocalRootCatalog(
            songs = listOf(song1, song2),
            albums = listOf(album1, album2),
            playlists = emptyList(),
            configHash = "cfg-v1",
            revisionHash = "rev-1",
        )
        catalogWriter.publish(serverId, rootA, listOf(rootA), initialCatalog)

        // Simulate user playing song1 & starring it in Room.
        val existingSong1 = db.songs[serverId.value to song1.id]!!
        db.songs[serverId.value to song1.id] = existingSong1.copy(
            playCount = 5L,
            playedAtEpochMs = 1_735_123_456_000L,
            isStarred = true,
            starredAtEpochMs = 1_735_000_000_000L,
            userRating = 5,
        )

        // Verify initial album description / isExplicit and snapshot hashes persisted.
        assertEquals("Classic French house", db.albums[serverId.value to album1.id]?.description)
        assertEquals(false, db.albums[serverId.value to album1.id]?.isExplicit)
        assertEquals(true, db.albums[serverId.value to album2.id]?.isExplicit)
        val status1 = catalogWriter.statuses(serverId, listOf(rootA)).single()
        assertEquals("cfg-v1", status1.configHash)
        assertEquals("rev-1", status1.revisionHash)

        // Reset counters and execute a 0-change rescan (incoming song1 has playedAtEpochMs = null).
        db.resetWriteCounters()
        now = 20_000L
        catalogWriter.publish(serverId, rootA, listOf(rootA), initialCatalog)

        // playedAtEpochMs and all user fields MUST survive untouched!
        val afterRescan = db.songs[serverId.value to song1.id]!!
        assertEquals(1_735_123_456_000L, afterRescan.playedAtEpochMs)
        assertEquals(5L, afterRescan.playCount)
        assertTrue(afterRescan.isStarred)
        assertEquals(5, afterRescan.userRating)

        // Zero write amplification on 0-change scan!
        assertEquals(0, db.songUpsertCalls)
        assertEquals(0, db.songDeleteCalls)
        assertEquals(0, db.entryDeleteCalls)
        assertEquals(0, db.entryUpsertCalls)
        assertEquals(0, db.folderNodeDeleteCalls)
        assertEquals(0, db.folderNodeUpsertCalls)
        assertEquals(0, db.albumUpsertCalls)
        assertEquals(0, db.albumListDeleteCalls)
        assertEquals(0, db.albumListUpsertCalls)
        assertEquals(0, db.artistUpsertCalls)
        assertEquals(0, db.genreUpsertCalls)
        assertEquals(0, db.snapshotUpsertCalls)
    }

    @Test
    fun `single-song edit only writes changed song and its affected album without rewriting sibling albums or unchanged entries`() = runTest {
        var now = 10_000L
        val db = InMemoryLocalCatalogDb()
        val catalogWriter = RoomLocalRootCatalog(db = db, runInTransaction = { it() }, clockMs = { now })

        val artist = ArtistRef("art-1", "Artist")
        val album1 = Album(id = "alb-1", serverId = serverId, title = "Album 1", displayArtist = "Artist", artistId = artist.id)
        val album2 = Album(id = "alb-2", serverId = serverId, title = "Album 2", displayArtist = "Artist", artistId = artist.id)
        val song1 = Song(
            id = "s-1", serverId = serverId, title = "Track 1", albumId = "alb-1", albumTitle = "Album 1",
            displayArtist = "Artist", artistId = artist.id, artists = persistentListOf(artist),
            albumArtists = persistentListOf(artist), genres = persistentListOf("Pop"), durationMs = 200_000L,
            path = "file:///music/a/Album1/01.flac", relativeDirectoryPath = "Album1", fileName = "01.flac",
        )
        val song2 = Song(
            id = "s-2", serverId = serverId, title = "Track 2", albumId = "alb-2", albumTitle = "Album 2",
            displayArtist = "Artist", artistId = artist.id, artists = persistentListOf(artist),
            albumArtists = persistentListOf(artist), genres = persistentListOf("Jazz"), durationMs = 210_000L,
            path = "file:///music/a/Album2/01.flac", relativeDirectoryPath = "Album2", fileName = "01.flac",
        )

        catalogWriter.publish(
            serverId,
            rootA,
            listOf(rootA),
            LocalRootCatalog(listOf(song1, song2), listOf(album1, album2), emptyList(), "cfg-1", "rev-1"),
        )
        db.resetWriteCounters()
        now = 25_000L

        val editedSong1 = song1.copy(title = "Track 1 (Remastered)")
        catalogWriter.publish(
            serverId,
            rootA,
            listOf(rootA),
            LocalRootCatalog(listOf(editedSong1, song2), listOf(album1, album2), emptyList(), "cfg-1", "rev-2"),
        )

        assertEquals(listOf("s-1"), db.lastUpsertedSongIds)
        assertEquals(listOf("alb-1"), db.lastUpsertedAlbumIds)
        assertEquals(0, db.entryDeleteCalls)
        assertEquals(0, db.entryUpsertCalls)
        assertEquals(0, db.folderNodeDeleteCalls)
        assertEquals(0, db.folderNodeUpsertCalls)
        assertEquals(1, db.snapshotUpsertCalls)
        assertEquals("rev-2", db.snapshots[serverId.value to rootA.id]?.revisionHash)
    }

    @Test
    fun `reconcile cleans up removed root scan index, folder nodes, entries, and snapshot`() = runTest {
        val db = InMemoryLocalCatalogDb()
        val catalogWriter = RoomLocalRootCatalog(db = db, runInTransaction = { it() }, clockMs = { 50_000L })
        val indexStore = RoomLocalScanIndexStore(db.scanIndexDao, db.localRootDao) { it() }

        val song = Song(
            id = "s-a", serverId = serverId, title = "A", albumId = "alb-a", albumTitle = "Alb A",
            displayArtist = "Art", path = "file:///music/a/a.flac", relativeDirectoryPath = "", fileName = "a.flac",
        )
        val album = Album(id = "alb-a", serverId = serverId, title = "Alb A", displayArtist = "Art")
        catalogWriter.publish(serverId, rootA, listOf(rootA, rootB), LocalRootCatalog(listOf(song), listOf(album), emptyList()))

        indexStore.applyRootIndexDelta(
            serverId,
            rootA.id,
            LocalScanIndexDelta(
                upsertAudio = listOf(LocalScanAudioCacheRecord("file:///music/a/a.flac", 100L, 1L, "utf8", 1, "{}", 1L)),
                upsertSidecars = listOf(LocalScanSidecarCacheRecord("file:///music/a/d.cue", 50L, 1L, "cue", 1, "{}", 1L)),
                upsertLyrics = listOf(LocalScanLyricsCacheRecord("s-a", LocalScanLyricsCacheRecord.SOURCE_SIDECAR, "k1", "file:///music/a/a.lrc", 1L)),
            ),
        )
        assertEquals(1, indexStore.loadRootIndex(serverId, rootA.id).audioEntries.size)

        val changed = catalogWriter.reconcile(serverId, listOf(rootB))
        assertTrue(changed)
        assertTrue(db.audioCache.isEmpty())
        assertTrue(db.sidecarCache.isEmpty())
        assertTrue(db.lyricsIndexCache.isEmpty())
        assertNull(db.snapshots[serverId.value to rootA.id])
        assertTrue(db.folderNodes.isEmpty())
    }

    @Test
    fun `LocalScanIndexStore CRUD, delta prune protects user offsets, and clears isolate roots and servers`() = runTest {
        val db = InMemoryLocalCatalogDb()
        val store = RoomLocalScanIndexStore(db.scanIndexDao, db.localRootDao) { it() }

        // Seed volatile song_lyrics_cache and protected song_lyrics_user_offsets.
        db.songLyricsCache[serverId.value to "s-1"] = "[00:01.00]Hello"
        db.songLyricsCache[serverId.value to "s-2"] = "[00:01.00]Keep"
        db.userLyricsOffsets[serverId.value to "s-1"] = 350L

        store.updateRootSnapshotHashes(
            serverId = serverId,
            rootId = rootA.id,
            uri = rootA.uri,
            configHash = "cfg-a",
            revisionHash = "rev-a",
            lastScannedAtEpochMs = 1_000L,
        )
        store.applyRootIndexDelta(
            serverId = serverId,
            rootId = rootA.id,
            delta = LocalScanIndexDelta(
                upsertAudio = listOf(
                    LocalScanAudioCacheRecord("u1", 10L, 100L, "enc", 1, """{"t":"1"}""", 1_000L),
                    LocalScanAudioCacheRecord("u2", 20L, 200L, "enc", 1, """{"t":"2"}""", 1_000L),
                ),
                upsertSidecars = listOf(
                    LocalScanSidecarCacheRecord("d.iso", 999L, 100L, LocalScanSidecarCacheRecord.KIND_ISO, 1, """{"sacd":false}""", 1_000L),
                ),
                upsertLyrics = listOf(
                    LocalScanLyricsCacheRecord("s-1", LocalScanLyricsCacheRecord.SOURCE_SIDECAR, "st1", "u1.lrc", 1_000L),
                ),
            ),
        )
        // Seed sibling root & sibling server to verify strict isolation.
        store.applyRootIndexDelta(
            serverId = serverId,
            rootId = rootB.id,
            delta = LocalScanIndexDelta(
                upsertAudio = listOf(LocalScanAudioCacheRecord("ub", 30L, 300L, "enc", 1, "{}", 1_000L)),
            ),
        )
        store.applyRootIndexDelta(
            serverId = otherServerId,
            rootId = rootA.id,
            delta = LocalScanIndexDelta(
                upsertAudio = listOf(LocalScanAudioCacheRecord("uo", 40L, 400L, "enc", 1, "{}", 1_000L)),
            ),
        )

        val loadedA = store.loadRootIndex(serverId, rootA.id)
        val loadedSnapshot = requireNotNull(loadedA.rootSnapshot)
        assertEquals("cfg-a", loadedSnapshot.configHash)
        assertEquals("rev-a", loadedSnapshot.revisionHash)
        assertEquals(2, loadedA.audioEntries.size)
        assertEquals("""{"sacd":false}""", loadedA.sidecarEntries["d.iso"]?.payloadJson)
        assertEquals(LocalScanLyricsCacheRecord.SOURCE_SIDECAR, loadedA.lyricsEntries["s-1"]?.sourceKind)

        // Apply delta deleting u2, deleting s-1 lyrics index, and pruning volatile cached lyrics for s-1.
        store.applyRootIndexDelta(
            serverId = serverId,
            rootId = rootA.id,
            delta = LocalScanIndexDelta(
                deleteAudioUris = listOf("u2"),
                deleteLyricsSongIds = listOf("s-1"),
                pruneCachedLyricsSongIds = listOf("s-1"),
            ),
        )
        val afterDelta = store.loadRootIndex(serverId, rootA.id)
        assertEquals(setOf("u1"), afterDelta.audioEntries.keys)
        assertTrue(afterDelta.lyricsEntries.isEmpty())
        assertFalse((serverId.value to "s-1") in db.songLyricsCache)
        assertTrue((serverId.value to "s-2") in db.songLyricsCache)
        // User offset MUST NEVER be deleted by lyrics pruning!
        assertEquals(350L, db.userLyricsOffsets[serverId.value to "s-1"])

        // Clear rootA leaves rootB and otherServer intact.
        store.clearRootIndex(serverId, rootA.id)
        assertTrue(store.loadRootIndex(serverId, rootA.id).audioEntries.isEmpty())
        assertEquals(1, store.loadRootIndex(serverId, rootB.id).audioEntries.size)
        assertEquals(1, store.loadRootIndex(otherServerId, rootA.id).audioEntries.size)

        // Clear serverId leaves otherServer intact.
        store.clearServerIndex(serverId)
        assertTrue(store.loadRootIndex(serverId, rootB.id).audioEntries.isEmpty())
        assertEquals(1, store.loadRootIndex(otherServerId, rootA.id).audioEntries.size)
    }

    @Test
    fun `AlbumDao upsertAlbumsWithRefs preserves non-null description and tri-state isExplicit when incoming is null`() = runTest {
        val db = InMemoryLocalCatalogDb()
        val existing = AlbumEntity(
            serverId = serverId.value,
            id = "alb-preserve",
            title = "Preserved",
            displayArtist = "Artist",
            description = "Detailed album notes",
            isExplicit = false,
        )
        db.albumDaoImpl.upsertAlbumsWithRefs(serverId.value, listOf(existing), emptyList(), preserveMissingCopyright = true)

        val partialUpdate = AlbumEntity(
            serverId = serverId.value,
            id = "alb-preserve",
            title = "Preserved Updated",
            displayArtist = "Artist",
            description = null,
            isExplicit = null,
        )
        db.albumDaoImpl.upsertAlbumsWithRefs(serverId.value, listOf(partialUpdate), emptyList(), preserveMissingCopyright = true)

        val stored = db.albums[serverId.value to "alb-preserve"]!!
        assertEquals("Preserved Updated", stored.title)
        assertEquals("Detailed album notes", stored.description)
        assertEquals(false, stored.isExplicit)

        val explicitUpdate = partialUpdate.copy(description = "New notes", isExplicit = true)
        db.albumDaoImpl.upsertAlbumsWithRefs(serverId.value, listOf(explicitUpdate), emptyList(), preserveMissingCopyright = true)
        val updated = db.albums[serverId.value to "alb-preserve"]!!
        assertEquals("New notes", updated.description)
        assertEquals(true, updated.isExplicit)
    }

    private class InMemoryLocalCatalogDb : AmPlayerDatabase() {
        val songs = LinkedHashMap<Pair<String, String>, SongEntity>()
        val songArtistRefs = mutableListOf<SongArtistCrossRef>()
        val songGenreRefs = mutableListOf<SongGenreCrossRef>()
        val albums = LinkedHashMap<Pair<String, String>, AlbumEntity>()
        val albumArtistRefs = mutableListOf<AlbumArtistCrossRef>()
        val albumListEntries = mutableListOf<AlbumListEntryEntity>()
        val artists = LinkedHashMap<Pair<String, String>, ArtistEntity>()
        val genres = LinkedHashMap<Pair<String, String>, GenreEntity>()
        val snapshots = LinkedHashMap<Pair<String, String>, LocalRootSnapshotEntity>()
        val entries = LinkedHashMap<List<String>, LocalRootEntryEntity>()
        val folderNodes = LinkedHashMap<Triple<String, String, String>, LocalFolderNodeEntity>()
        val audioCache = LinkedHashMap<Triple<String, String, String>, LocalScanAudioCacheEntity>()
        val sidecarCache = LinkedHashMap<Triple<String, String, String>, LocalScanSidecarCacheEntity>()
        val lyricsIndexCache = LinkedHashMap<Triple<String, String, String>, LocalScanLyricsCacheEntity>()
        val songLyricsCache = LinkedHashMap<Pair<String, String>, String>()
        val userLyricsOffsets = LinkedHashMap<Pair<String, String>, Long>()

        var songUpsertCalls = 0
        var songDeleteCalls = 0
        var entryDeleteCalls = 0
        var entryUpsertCalls = 0
        var folderNodeDeleteCalls = 0
        var folderNodeUpsertCalls = 0
        var albumUpsertCalls = 0
        var albumListDeleteCalls = 0
        var albumListUpsertCalls = 0
        var artistUpsertCalls = 0
        var genreUpsertCalls = 0
        var snapshotUpsertCalls = 0
        var lastUpsertedSongIds: List<String> = emptyList()
        var lastUpsertedAlbumIds: List<String> = emptyList()

        fun resetWriteCounters() {
            songUpsertCalls = 0
            songDeleteCalls = 0
            entryDeleteCalls = 0
            entryUpsertCalls = 0
            folderNodeDeleteCalls = 0
            folderNodeUpsertCalls = 0
            albumUpsertCalls = 0
            albumListDeleteCalls = 0
            albumListUpsertCalls = 0
            artistUpsertCalls = 0
            genreUpsertCalls = 0
            snapshotUpsertCalls = 0
            lastUpsertedSongIds = emptyList()
            lastUpsertedAlbumIds = emptyList()
        }

        val albumDaoImpl: AlbumDao = object : AlbumDao by proxyDao() {
            override suspend fun upsertAlbumsWithRefs(
                serverId: String,
                albums: List<AlbumEntity>,
                artistRefs: List<AlbumArtistCrossRef>,
                preserveMissingCopyright: Boolean,
            ) = super.upsertAlbumsWithRefs(serverId, albums, artistRefs, preserveMissingCopyright)

            override suspend fun upsertAlbums(albums: List<AlbumEntity>) {
                albumUpsertCalls++
                lastUpsertedAlbumIds = albums.map { it.id }
                albums.forEach { this@InMemoryLocalCatalogDb.albums[it.serverId to it.id] = it }
            }
            override suspend fun getAlbumEntitiesByIds(serverId: String, albumIds: List<String>): List<AlbumEntity> =
                albumIds.mapNotNull { albums[serverId to it] }
            override suspend fun deleteArtistCrossRefsForAlbums(serverId: String, albumIds: List<String>) {
                val idSet = albumIds.toSet()
                albumArtistRefs.removeAll { it.serverId == serverId && it.albumId in idSet }
            }
            override suspend fun upsertArtistCrossRefs(refs: List<AlbumArtistCrossRef>) {
                albumArtistRefs.addAll(refs)
            }
            override suspend fun getAllByServer(serverId: String): List<AlbumEntity> =
                albums.values.filter { it.serverId == serverId }
            override suspend fun deleteAllListEntriesByServer(serverId: String) {
                albumListDeleteCalls++
                albumListEntries.removeAll { it.serverId == serverId }
            }
            override suspend fun upsertListEntries(entries: List<AlbumListEntryEntity>) {
                albumListUpsertCalls++
                albumListEntries.addAll(entries)
            }
            override suspend fun countByServer(serverId: String): Int =
                albums.values.count { it.serverId == serverId }
        }

        private val songDaoImpl: SongDao = object : SongDao by proxyDao() {
            override suspend fun upsertSongsWithRefs(
                serverId: String,
                songs: List<SongEntity>,
                artistRefs: List<SongArtistCrossRef>,
                genreRefs: List<SongGenreCrossRef>,
                preserveExistingMetadata: Boolean,
            ) = super.upsertSongsWithRefs(serverId, songs, artistRefs, genreRefs, preserveExistingMetadata)

            override suspend fun upsertSongs(songs: List<SongEntity>) {
                songUpsertCalls++
                lastUpsertedSongIds = songs.map { it.id }
                songs.forEach { this@InMemoryLocalCatalogDb.songs[it.serverId to it.id] = it }
            }
            override suspend fun deleteArtistCrossRefsForSongs(serverId: String, songIds: List<String>) {
                val idSet = songIds.toSet()
                songArtistRefs.removeAll { it.serverId == serverId && it.songId in idSet }
            }
            override suspend fun upsertArtistCrossRefs(refs: List<SongArtistCrossRef>) {
                songArtistRefs.addAll(refs)
            }
            override suspend fun deleteGenreCrossRefsForSongs(serverId: String, songIds: List<String>) {
                val idSet = songIds.toSet()
                songGenreRefs.removeAll { it.serverId == serverId && it.songId in idSet }
            }
            override suspend fun upsertGenreCrossRefs(refs: List<SongGenreCrossRef>) {
                songGenreRefs.addAll(refs)
            }
            override suspend fun getAllByServer(serverId: String): List<SongEntity> =
                songs.values.filter { it.serverId == serverId }
            override suspend fun countByServer(serverId: String): Int =
                songs.values.count { it.serverId == serverId }
        }

        private val artistDaoImpl: ArtistDao = object : ArtistDao by proxyDao() {
            override suspend fun getAllByServer(serverId: String): List<ArtistEntity> =
                artists.values.filter { it.serverId == serverId }
            override suspend fun upsertArtists(artists: List<ArtistEntity>) {
                artistUpsertCalls++
                artists.forEach { this@InMemoryLocalCatalogDb.artists[it.serverId to it.id] = it }
            }
        }

        private val genreDaoImpl: GenreDao = object : GenreDao by proxyDao() {
            override suspend fun getAllByServer(serverId: String): List<GenreEntity> =
                genres.values.filter { it.serverId == serverId }
            override suspend fun upsertGenres(genres: List<GenreEntity>) {
                genreUpsertCalls++
                genres.forEach { this@InMemoryLocalCatalogDb.genres[it.serverId to it.name] = it }
            }
        }

        val localRootDao: LocalRootDao = object : LocalRootDao by proxyDao() {
            override suspend fun snapshots(serverId: String): List<LocalRootSnapshotEntity> =
                snapshots.values.filter { it.serverId == serverId }
            override suspend fun getSnapshot(serverId: String, rootId: String): LocalRootSnapshotEntity? =
                snapshots[serverId to rootId]
            override suspend fun upsertSnapshot(snapshot: LocalRootSnapshotEntity) {
                snapshotUpsertCalls++
                snapshots[snapshot.serverId to snapshot.rootId] = snapshot
            }
            override suspend fun deleteSnapshot(serverId: String, rootId: String) {
                snapshots.remove(serverId to rootId)
            }
            override suspend fun entries(serverId: String): List<LocalRootEntryEntity> =
                entries.values.filter { it.serverId == serverId }
            override suspend fun upsertEntries(entries: List<LocalRootEntryEntity>) {
                entryUpsertCalls++
                entries.forEach { this@InMemoryLocalCatalogDb.entries[listOf(it.serverId, it.rootId, it.kind, it.scanId)] = it }
            }
            override suspend fun deleteEntries(serverId: String, rootId: String) {
                entryDeleteCalls++
                entries.keys.removeAll { it[0] == serverId && it[1] == rootId }
            }
            override suspend fun deleteEntriesByScanIds(serverId: String, rootId: String, kind: String, scanIds: List<String>) {
                entryDeleteCalls++
                val scanSet = scanIds.toSet()
                entries.keys.removeAll { it[0] == serverId && it[1] == rootId && it[2] == kind && it[3] in scanSet }
            }
            override suspend fun catalogSongs(serverId: String): List<SongWithRelations> =
                songs.values.filter { it.serverId == serverId }.map { s ->
                    SongWithRelations(
                        song = s,
                        artistRefs = songArtistRefs.filter { it.serverId == serverId && it.songId == s.id },
                        genreRefs = songGenreRefs.filter { it.serverId == serverId && it.songId == s.id },
                    )
                }
            override suspend fun deleteSongs(serverId: String, ids: List<String>) {
                songDeleteCalls++
                ids.forEach { songs.remove(serverId to it) }
            }
            override suspend fun deleteAlbums(serverId: String, ids: List<String>) {
                ids.forEach { albums.remove(serverId to it) }
            }
            override suspend fun deleteArtists(serverId: String, ids: List<String>) {
                ids.forEach { artists.remove(serverId to it) }
            }
            override suspend fun deleteGenres(serverId: String, names: List<String>) {
                names.forEach { genres.remove(serverId to it) }
            }
            override suspend fun countArtists(serverId: String): Int =
                artists.values.count { it.serverId == serverId }
            override suspend fun hasAlbumListEntries(serverId: String): Boolean =
                albumListEntries.any { it.serverId == serverId }
            override suspend fun playlistsReferencing(serverId: String, ids: List<String>): List<String> = emptyList()
            override suspend fun updatePlaylistSummaries(serverId: String, ids: List<String>) = Unit
        }

        private val folderBrowseDaoImpl: LocalFolderBrowseDao = object : LocalFolderBrowseDao by proxyDao() {
            override suspend fun getNodesForRoot(serverId: String, rootId: String): List<LocalFolderNodeEntity> =
                folderNodes.values.filter { it.serverId == serverId && it.rootId == rootId }
            override suspend fun upsertNodes(nodes: List<LocalFolderNodeEntity>) {
                folderNodeUpsertCalls++
                nodes.forEach { folderNodes[Triple(it.serverId, it.rootId, it.relativePath)] = it }
            }
            override suspend fun deleteNodesByPaths(serverId: String, rootId: String, relativePaths: List<String>) {
                folderNodeDeleteCalls++
                relativePaths.forEach { folderNodes.remove(Triple(serverId, rootId, it)) }
            }
            override suspend fun deleteNodesForRoot(serverId: String, rootId: String) {
                folderNodeDeleteCalls++
                folderNodes.keys.removeAll { it.first == serverId && it.second == rootId }
            }
        }

        val scanIndexDao: LocalScanIndexDao = object : LocalScanIndexDao {
            override suspend fun getAudioCacheByRoot(serverId: String, rootId: String): List<LocalScanAudioCacheEntity> =
                audioCache.values.filter { it.serverId == serverId && it.rootId == rootId }
            override suspend fun upsertAudioCache(entries: List<LocalScanAudioCacheEntity>) {
                entries.forEach { audioCache[Triple(it.serverId, it.rootId, it.uriString)] = it }
            }
            override suspend fun deleteAudioCacheByUris(serverId: String, rootId: String, uriStrings: List<String>) {
                uriStrings.forEach { audioCache.remove(Triple(serverId, rootId, it)) }
            }
            override suspend fun deleteAudioCacheByRoot(serverId: String, rootId: String) {
                audioCache.keys.removeAll { it.first == serverId && it.second == rootId }
            }
            override suspend fun deleteAudioCacheByServer(serverId: String) {
                audioCache.keys.removeAll { it.first == serverId }
            }
            override suspend fun getSidecarCacheByRoot(serverId: String, rootId: String): List<LocalScanSidecarCacheEntity> =
                sidecarCache.values.filter { it.serverId == serverId && it.rootId == rootId }
            override suspend fun upsertSidecarCache(entries: List<LocalScanSidecarCacheEntity>) {
                entries.forEach { sidecarCache[Triple(it.serverId, it.rootId, it.uriString)] = it }
            }
            override suspend fun deleteSidecarCacheByUris(serverId: String, rootId: String, uriStrings: List<String>) {
                uriStrings.forEach { sidecarCache.remove(Triple(serverId, rootId, it)) }
            }
            override suspend fun deleteSidecarCacheByRoot(serverId: String, rootId: String) {
                sidecarCache.keys.removeAll { it.first == serverId && it.second == rootId }
            }
            override suspend fun deleteSidecarCacheByServer(serverId: String) {
                sidecarCache.keys.removeAll { it.first == serverId }
            }
            override suspend fun getLyricsCacheByRoot(serverId: String, rootId: String): List<LocalScanLyricsCacheEntity> =
                lyricsIndexCache.values.filter { it.serverId == serverId && it.rootId == rootId }
            override suspend fun upsertLyricsCache(entries: List<LocalScanLyricsCacheEntity>) {
                entries.forEach { lyricsIndexCache[Triple(it.serverId, it.rootId, it.songId)] = it }
            }
            override suspend fun deleteLyricsCacheBySongIds(serverId: String, rootId: String, songIds: List<String>) {
                songIds.forEach { lyricsIndexCache.remove(Triple(serverId, rootId, it)) }
            }
            override suspend fun deleteLyricsCacheByRoot(serverId: String, rootId: String) {
                lyricsIndexCache.keys.removeAll { it.first == serverId && it.second == rootId }
            }
            override suspend fun deleteLyricsCacheByServer(serverId: String) {
                lyricsIndexCache.keys.removeAll { it.first == serverId }
            }
            override suspend fun deleteCachedLyricsBySongIds(serverId: String, songIds: List<String>) {
                songIds.forEach { songLyricsCache.remove(serverId to it) }
            }
        }

        override fun albumDao(): AlbumDao = albumDaoImpl
        override fun songDao(): SongDao = songDaoImpl
        override fun artistDao(): ArtistDao = artistDaoImpl
        override fun genreDao(): GenreDao = genreDaoImpl
        override fun localRootDao(): LocalRootDao = localRootDao
        override fun localFolderBrowseDao(): LocalFolderBrowseDao = folderBrowseDaoImpl
        override fun localScanIndexDao(): LocalScanIndexDao = scanIndexDao
        override fun playlistDao(): PlaylistDao = proxyDao()
        override fun musicFolderDao(): MusicFolderDao = proxyDao()
        override fun remoteKeyDao(): RemoteKeyDao = proxyDao()
        override fun lyricsCacheDao(): LyricsCacheDao = proxyDao()
        override fun searchDao(): SearchDao = proxyDao()
        override fun playbackPersistenceDao(): PlaybackPersistenceDao = proxyDao()
        override fun offlineDownloadDao(): OfflineDownloadDao = proxyDao()
        override fun syncMutationDao(): SyncMutationDao = proxyDao()
        override fun cacheFreshnessLedgerDao(): CacheFreshnessLedgerDao = proxyDao()
        override fun songLyricsUserOffsetDao(): SongLyricsUserOffsetDao = proxyDao()
        override fun remoteTrackProbeDao(): RemoteTrackProbeDao = proxyDao()
        override fun sourceMigrationLedgerDao(): SourceMigrationLedgerDao = proxyDao()
        override fun clearAllTables() = Unit
        override fun createInvalidationTracker(): InvalidationTracker = error("unused")
        @Suppress("OVERRIDE_DEPRECATION")
        override fun createOpenHelper(config: androidx.room.DatabaseConfiguration): SupportSQLiteOpenHelper = error("unused")

        private inline fun <reified T : Any> proxyDao(): T = Proxy.newProxyInstance(
            T::class.java.classLoader,
            arrayOf(T::class.java),
        ) { _, method, _ ->
            when (method.returnType) {
                java.lang.Boolean.TYPE -> false
                java.lang.Integer.TYPE -> 0
                java.lang.Long.TYPE -> 0L
                List::class.java -> emptyList<Any>()
                else -> Unit
            }
        } as T
    }
}
