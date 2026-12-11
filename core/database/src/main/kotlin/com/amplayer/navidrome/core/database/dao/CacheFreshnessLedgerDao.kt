package com.amplayer.navidrome.core.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.amplayer.navidrome.core.database.entity.CacheFreshnessLedgerEntity
import com.amplayer.navidrome.core.model.LOCAL_SERVER_ID_PREFIX

data class EvictableLyricsRow(
    val serverId: String,
    val songId: String,
    val approxBytes: Long,
)

data class EvictableServerEntityId(
    val serverId: String,
    val id: String,
)

data class ServerCacheBytesRow(
    val serverId: String,
    val totalBytes: Long,
)

@Dao
interface CacheFreshnessLedgerDao {

    @Upsert
    suspend fun upsert(entry: CacheFreshnessLedgerEntity)

    @Query(
        """
        SELECT * FROM cache_freshness_ledger
        WHERE serverId = :serverId
          AND folderScope = :folderScope
          AND resourceKind = :resourceKind
          AND resourceId = :resourceId
          AND variant = :variant
        LIMIT 1
        """,
    )
    suspend fun getEntry(
        serverId: String,
        folderScope: String,
        resourceKind: String,
        resourceId: String,
        variant: String,
    ): CacheFreshnessLedgerEntity?

    @Query(
        """
        UPDATE cache_freshness_ledger
        SET lastAccessedAtEpochMs = :accessedAtEpochMs
        WHERE serverId = :serverId
          AND folderScope = :folderScope
          AND resourceKind = :resourceKind
          AND resourceId = :resourceId
          AND variant = :variant
        """,
    )
    suspend fun touchAccessed(
        serverId: String,
        folderScope: String,
        resourceKind: String,
        resourceId: String,
        variant: String,
        accessedAtEpochMs: Long,
    )

    @Query(
        """
        DELETE FROM cache_freshness_ledger
        WHERE serverId = :serverId
          AND folderScope = :folderScope
          AND resourceKind = :resourceKind
          AND resourceId = :resourceId
          AND variant = :variant
        """,
    )
    suspend fun deleteEntry(
        serverId: String,
        folderScope: String,
        resourceKind: String,
        resourceId: String,
        variant: String,
    )

    @Query("DELETE FROM cache_freshness_ledger WHERE serverId = :serverId")
    suspend fun deleteByServer(serverId: String)

    @Query(
        """
        DELETE FROM cache_freshness_ledger
        WHERE serverId = :serverId AND resourceKind = :resourceKind
        """,
    )
    suspend fun deleteByServerAndKind(serverId: String, resourceKind: String)

    @Query(
        """
        DELETE FROM cache_freshness_ledger
        WHERE serverId = :serverId
          AND resourceKind = :resourceKind
          AND resourceId = :resourceId
        """,
    )
    suspend fun deleteByServerKindAndResource(
        serverId: String,
        resourceKind: String,
        resourceId: String,
    )

    @Query(
        """
        DELETE FROM cache_freshness_ledger
        WHERE serverId = :serverId AND resourceId = :resourceId
        """,
    )
    suspend fun deleteByServerAndResource(serverId: String, resourceId: String)

    @Query(
        """
        DELETE FROM cache_freshness_ledger
        WHERE serverId NOT GLOB '$LOCAL_SERVER_ID_PREFIX*'
          AND (:serverId IS NULL OR serverId = :serverId)
        """,
    )
    suspend fun deleteRemote(serverId: String? = null)

    @Query(
        """
        SELECT * FROM cache_freshness_ledger
        WHERE serverId NOT GLOB '$LOCAL_SERVER_ID_PREFIX*'
          AND resourceKind IN (:resourceKinds)
        ORDER BY lastAccessedAtEpochMs ASC, lastValidatedAtEpochMs ASC
        LIMIT :limit
        """,
    )
    suspend fun getOldestRemoteEntries(
        resourceKinds: List<String>,
        limit: Int,
    ): List<CacheFreshnessLedgerEntity>

    @Query(OtherCacheSql.DELETE_REMOTE_LYRICS_CACHE_SQL)
    suspend fun deleteRemoteLyricsCache(serverId: String? = null)

    @Query(OtherCacheSql.DELETE_REMOTE_KEYS_SQL)
    suspend fun deleteRemoteKeys(serverId: String? = null)

    @Query(OtherCacheSql.DELETE_REMOTE_ALBUM_LIST_ENTRIES_SQL)
    suspend fun deleteRemoteAlbumListEntries(serverId: String? = null)

    @Query(OtherCacheSql.DELETE_REMOTE_GENRES_SQL)
    suspend fun deleteRemoteGenres(serverId: String? = null)

    @Query(OtherCacheSql.DELETE_REMOTE_MUSIC_FOLDERS_SQL)
    suspend fun deleteRemoteMusicFolders(serverId: String? = null)

    @Query(OtherCacheSql.DELETE_REMOTE_NON_DEVICE_PLAYLISTS_SQL)
    suspend fun deleteRemoteNonDevicePlaylists(serverId: String? = null)

    @Query(OtherCacheSql.DELETE_UNPROTECTED_REMOTE_SONGS_SQL)
    suspend fun deleteUnprotectedRemoteSongs(serverId: String? = null)

    @Query(OtherCacheSql.DELETE_UNPROTECTED_REMOTE_ALBUMS_SQL)
    suspend fun deleteUnprotectedRemoteAlbums(serverId: String? = null)

    @Query(OtherCacheSql.DELETE_UNPROTECTED_REMOTE_ARTISTS_SQL)
    suspend fun deleteUnprotectedRemoteArtists(serverId: String? = null)

    @Query(OtherCacheSql.DELETE_UNPROTECTED_SONGS_BY_IDS_SQL)
    suspend fun deleteUnprotectedSongsByIds(serverId: String, songIds: List<String>)

    @Query(OtherCacheSql.DELETE_UNPROTECTED_SONGS_FOR_ALBUM_SQL)
    suspend fun deleteUnprotectedSongsForAlbum(serverId: String, albumId: String)

    @Query(OtherCacheSql.DELETE_UNPROTECTED_ALBUM_BY_ID_SQL)
    suspend fun deleteUnprotectedAlbumById(serverId: String, albumId: String)

    @Query(OtherCacheSql.DELETE_REMOTE_NON_DEVICE_PLAYLIST_BY_ID_SQL)
    suspend fun deleteRemoteNonDevicePlaylistById(serverId: String, playlistId: String)

    @Query(OtherCacheSql.ESTIMATE_REMOTE_LYRICS_BYTES_SQL)
    suspend fun estimateRemoteLyricsBytes(serverId: String? = null): Long

    @Query(OtherCacheSql.ESTIMATE_REMOTE_LYRICS_BYTES_BY_SERVER_SQL)
    suspend fun estimateRemoteLyricsBytesByServer(): List<ServerCacheBytesRow>

    @Query(OtherCacheSql.ESTIMATE_CLEARABLE_SONGS_BYTES_SQL)
    suspend fun estimateClearableSongsBytes(serverId: String? = null): Long

    @Query(OtherCacheSql.ESTIMATE_CLEARABLE_ALBUMS_BYTES_SQL)
    suspend fun estimateClearableAlbumsBytes(serverId: String? = null): Long

    @Query(OtherCacheSql.ESTIMATE_CLEARABLE_ARTISTS_BYTES_SQL)
    suspend fun estimateClearableArtistsBytes(serverId: String? = null): Long

    @Query(OtherCacheSql.ESTIMATE_CLEARABLE_PLAYLISTS_BYTES_SQL)
    suspend fun estimateClearablePlaylistsBytes(serverId: String? = null): Long

    @Query(OtherCacheSql.ESTIMATE_CLEARABLE_PLAYLIST_REFS_BYTES_SQL)
    suspend fun estimateClearablePlaylistRefsBytes(serverId: String? = null): Long

    @Query(OtherCacheSql.ESTIMATE_REMOTE_LIST_ENTRIES_BYTES_SQL)
    suspend fun estimateRemoteListEntriesBytes(serverId: String? = null): Long

    @Query(OtherCacheSql.ESTIMATE_REMOTE_KEYS_BYTES_SQL)
    suspend fun estimateRemoteKeysBytes(serverId: String? = null): Long

    @Query(OtherCacheSql.ESTIMATE_REMOTE_GENRES_BYTES_SQL)
    suspend fun estimateRemoteGenresBytes(serverId: String? = null): Long

    @Query(OtherCacheSql.ESTIMATE_REMOTE_MUSIC_FOLDERS_BYTES_SQL)
    suspend fun estimateRemoteMusicFoldersBytes(serverId: String? = null): Long

    @Query(OtherCacheSql.ESTIMATE_REMOTE_METADATA_LEDGER_BYTES_SQL)
    suspend fun estimateRemoteMetadataLedgerBytes(serverId: String? = null): Long

    @Query(OtherCacheSql.ESTIMATE_REMOTE_METADATA_LEDGER_BYTES_BY_SERVER_SQL)
    suspend fun estimateRemoteMetadataLedgerBytesByServer(): List<ServerCacheBytesRow>

    @Query(OtherCacheSql.ESTIMATE_REMOTE_LIBRARY_INDEX_BYTES_SQL)
    suspend fun estimateRemoteLibraryIndexBytes(serverId: String? = null): Long

    @Query(OtherCacheSql.SELECT_OLDEST_REMOTE_LYRICS_FOR_EVICTION_SQL)
    suspend fun getOldestRemoteLyricsForEviction(limit: Int): List<EvictableLyricsRow>

    @Query(OtherCacheSql.SELECT_OLDEST_UNPROTECTED_REMOTE_SONGS_SQL)
    suspend fun getOldestUnprotectedRemoteSongs(limit: Int): List<EvictableServerEntityId>

    @Query(OtherCacheSql.SELECT_OLDEST_UNPROTECTED_REMOTE_ALBUMS_SQL)
    suspend fun getOldestUnprotectedRemoteAlbums(limit: Int): List<EvictableServerEntityId>

    @Query(OtherCacheSql.SELECT_OLDEST_REMOTE_NON_DEVICE_PLAYLISTS_SQL)
    suspend fun getOldestRemoteNonDevicePlaylists(limit: Int): List<EvictableServerEntityId>
}
