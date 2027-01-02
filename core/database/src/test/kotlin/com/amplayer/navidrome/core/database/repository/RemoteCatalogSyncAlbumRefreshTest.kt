package com.amplayer.navidrome.core.database.repository

import androidx.room.InvalidationTracker
import androidx.sqlite.db.SupportSQLiteOpenHelper
import com.amplayer.navidrome.core.database.AmPlayerDatabase
import com.amplayer.navidrome.core.database.DatabaseOtherCacheBytes
import com.amplayer.navidrome.core.database.OtherCacheRepository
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
import com.amplayer.navidrome.core.database.entity.AlbumEntity
import com.amplayer.navidrome.core.database.entity.AlbumWithRelations
import com.amplayer.navidrome.core.database.mapper.toArtistCrossRefs
import com.amplayer.navidrome.core.database.mapper.toEntity
import com.amplayer.navidrome.core.database.testing.FULL_SYNC_PLUGIN_CAPABILITIES
import com.amplayer.navidrome.core.database.testing.FakeCatalogMusicSource
import com.amplayer.navidrome.core.database.testing.FakeCatalogSourceRegistry
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.AlbumWithSongs
import com.amplayer.navidrome.core.model.CacheCompleteness
import com.amplayer.navidrome.core.model.CacheResourceKind
import com.amplayer.navidrome.core.model.OtherCacheQuotaAllocation
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import java.lang.reflect.Proxy
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteCatalogSyncAlbumRefreshTest {

    private val serverId = ServerId("plugin:weilox.navidrome@home")

    @Test
    fun `refreshAlbumDetail seeds existing Room album and persists partial remote payload with preserveMissingCopyright true`() = runTest {
        val existingAlbum = Album(
            id = "al_rich",
            serverId = serverId,
            title = "Glass Horizon",
            displayArtist = "Aurora Synth",
            coverArtId = "cov_rich",
            year = 2026,
            genres = persistentListOf("Electronic", "Ambient"),
            songCount = 2,
            durationSec = 420,
            isCompilation = false,
            discTitles = persistentMapOf(1 to "Disc One"),
            musicFolderId = "folder_1",
            copyright = "℗ 2026 Aurora Records\n© 2026 Aurora Publishing",
            recordLabel = "Aurora Records",
            catalogNumber = "ASR-001",
            releaseVersion = "Deluxe Edition",
            originalReleaseDate = "2026-03-15",
            musicBrainzId = "mbid-101",
            sourcePayloadJson = """{"id":"al_rich","opaque":"keep_me"}""",
            releaseTypes = persistentListOf("album"),
            description = "Paragraph one.\n\nParagraph two.",
            isExplicit = true,
        )

        var receivedSeed: Album? = null
        val db = AlbumRefreshTestDatabase(existingAlbum)
        val source = FakeCatalogMusicSource(
            serverId = serverId,
            capabilities = FULL_SYNC_PLUGIN_CAPABILITIES,
            onGetAlbumDetail = { seed, _ ->
                receivedSeed = seed
                AlbumWithSongs(
                    album = Album(
                        id = "al_rich",
                        serverId = serverId,
                        title = "Glass Horizon",
                        displayArtist = "Aurora Synth",
                        songCount = 1,
                    ),
                    songs = persistentListOf(
                        Song(
                            id = "s_1",
                            serverId = serverId,
                            title = "Opening Track",
                            albumId = "al_rich",
                            albumTitle = "Glass Horizon",
                            displayArtist = "Aurora Synth",
                            durationMs = 210_000L,
                        ),
                    ),
                )
            },
        )
        val repo = OfflineFirstLibraryRepository(
            database = db,
            sourceRegistry = FakeCatalogSourceRegistry(source),
            servers = flowOf(persistentListOf()),
            otherCacheRepository = NoOpOtherCacheRepository(),
            runInTransaction = { it() },
        )

        val detail = repo.refreshAlbumDetail(serverId, "al_rich").getOrThrow()

        // Existing Room album was passed as seed instead of a blank stub.
        assertNotNull(receivedSeed)
        assertEquals("Glass Horizon", receivedSeed!!.title)
        assertEquals("Paragraph one.\n\nParagraph two.", receivedSeed!!.description)
        assertEquals(true, receivedSeed!!.isExplicit)

        // Returned detail merged rich metadata from existing Room album.
        assertEquals("Paragraph one.\n\nParagraph two.", detail.album.description)
        assertEquals(true, detail.album.isExplicit)
        assertEquals("℗ 2026 Aurora Records\n© 2026 Aurora Publishing", detail.album.copyright)
        assertEquals("Aurora Records", detail.album.recordLabel)
        assertEquals("ASR-001", detail.album.catalogNumber)
        assertEquals("Deluxe Edition", detail.album.releaseVersion)
        assertEquals("2026-03-15", detail.album.originalReleaseDate)
        assertEquals("mbid-101", detail.album.musicBrainzId)
        assertEquals(listOf("Electronic", "Ambient"), detail.album.genres)
        assertEquals(listOf("album"), detail.album.releaseTypes)
        assertEquals(mapOf(1 to "Disc One"), detail.album.discTitles)

        // Persisted into Room with preserveMissingCopyright = true.
        assertEquals(true, db.lastPreserveMissingCopyright)
        val saved = db.upsertedAlbums.single()
        assertEquals("Paragraph one.\n\nParagraph two.", saved.description)
        assertEquals(true, saved.isExplicit)
        assertEquals("℗ 2026 Aurora Records\n© 2026 Aurora Publishing", saved.copyright)
        assertEquals("Aurora Records", saved.recordLabel)
    }

    private class AlbumRefreshTestDatabase(
        existingAlbum: Album,
    ) : AmPlayerDatabase() {
        val upsertedAlbums = mutableListOf<AlbumEntity>()
        var lastPreserveMissingCopyright: Boolean? = null

        private val storedRelation = AlbumWithRelations(
            album = existingAlbum.toEntity(),
            artistRefs = existingAlbum.toArtistCrossRefs(),
        )

        private val albumProxy: AlbumDao = Proxy.newProxyInstance(
            AlbumDao::class.java.classLoader,
            arrayOf(AlbumDao::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getAlbum" -> {
                    val srv = args?.getOrNull(0) as? String
                    val id = args?.getOrNull(1) as? String
                    if (srv == storedRelation.album.serverId && id == storedRelation.album.id) storedRelation else null
                }
                "upsertAlbumsWithRefs" -> {
                    @Suppress("UNCHECKED_CAST")
                    upsertedAlbums += (args?.getOrNull(1) as? List<AlbumEntity>).orEmpty()
                    lastPreserveMissingCopyright = args?.getOrNull(3) as? Boolean
                    Unit
                }
                else -> defaultReturn(method.returnType)
            }
        } as AlbumDao

        private val songProxy: SongDao = Proxy.newProxyInstance(
            SongDao::class.java.classLoader,
            arrayOf(SongDao::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getSongsByAlbum" -> emptyList<Any>()
                "upsertSongsWithRefs", "upsertSongs", "upsertSong" -> Unit
                else -> defaultReturn(method.returnType)
            }
        } as SongDao

        private inline fun <reified T : Any> noOpDao(): T =
            Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
                defaultReturn(method.returnType)
            } as T

        override fun albumDao(): AlbumDao = albumProxy
        override fun songDao(): SongDao = songProxy
        override fun artistDao(): ArtistDao = noOpDao()
        override fun playlistDao(): PlaylistDao = noOpDao()
        override fun genreDao(): GenreDao = noOpDao()
        override fun musicFolderDao(): MusicFolderDao = noOpDao()
        override fun remoteKeyDao(): RemoteKeyDao = noOpDao()
        override fun lyricsCacheDao(): LyricsCacheDao = noOpDao()
        override fun searchDao(): SearchDao = noOpDao()
        override fun playbackPersistenceDao(): PlaybackPersistenceDao = noOpDao()
        override fun offlineDownloadDao(): OfflineDownloadDao = noOpDao()
        override fun syncMutationDao(): SyncMutationDao = noOpDao()
        override fun cacheFreshnessLedgerDao(): CacheFreshnessLedgerDao = noOpDao()
        override fun songLyricsUserOffsetDao(): SongLyricsUserOffsetDao = noOpDao()
        override fun remoteTrackProbeDao(): RemoteTrackProbeDao = noOpDao()
        override fun localRootDao(): LocalRootDao = noOpDao()
        override fun localFolderBrowseDao(): LocalFolderBrowseDao = noOpDao()
        override fun localScanIndexDao(): LocalScanIndexDao = noOpDao()
        override fun sourceMigrationLedgerDao(): SourceMigrationLedgerDao = noOpDao()
        override fun clearAllTables() = Unit
        override fun createInvalidationTracker(): InvalidationTracker = error("unused")
        @Suppress("OVERRIDE_DEPRECATION")
        override fun createOpenHelper(config: androidx.room.DatabaseConfiguration): SupportSQLiteOpenHelper = error("unused")

        private fun defaultReturn(type: Class<*>): Any? = when {
            type == java.lang.Boolean.TYPE -> false
            type == java.lang.Integer.TYPE -> 0
            type == java.lang.Long.TYPE -> 0L
            type == List::class.java -> emptyList<Any>()
            type == Set::class.java -> emptySet<Any>()
            type.name == "kotlinx.coroutines.flow.Flow" -> flowOf(emptyList<Any>())
            else -> null
        }
    }

    private class NoOpOtherCacheRepository : OtherCacheRepository {
        private val gen = MutableStateFlow(0L)
        override val clearGeneration: StateFlow<Long> = gen.asStateFlow()
        override fun currentGeneration(): Long = gen.value
        override suspend fun isFresh(serverId: ServerId, kind: CacheResourceKind, resourceId: String, folderScope: String, variant: String) = false
        override suspend fun markValidated(serverId: ServerId, kind: CacheResourceKind, resourceId: String, folderScope: String, variant: String, completeness: CacheCompleteness, etag: String?, approxBytes: Long, expectedGeneration: Long?) = Unit
        override suspend fun markAttemptFailed(serverId: ServerId, kind: CacheResourceKind, resourceId: String, folderScope: String, variant: String, retryAfterMs: Long) = Unit
        override suspend fun touchAccessed(serverId: ServerId, kind: CacheResourceKind, resourceId: String, folderScope: String, variant: String) = Unit
        override suspend fun invalidate(serverId: ServerId, kind: CacheResourceKind?, resourceId: String?) = Unit
        override suspend fun estimateDatabaseOtherCacheBytes(serverId: ServerId?) = DatabaseOtherCacheBytes()
        override suspend fun clearRemoteOtherCache(serverId: ServerId?) = 0L
        override suspend fun evictToQuota(allocation: OtherCacheQuotaAllocation) = 0L
    }
}
