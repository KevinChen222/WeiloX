package com.amplayer.navidrome.core.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.amplayer.navidrome.core.database.entity.LocalFolderNodeEntity
import com.amplayer.navidrome.core.database.entity.SongWithRelations
import kotlinx.coroutines.flow.Flow

data class LocalFolderNodeWithCoverRow(
    val serverId: String,
    val rootId: String,
    val relativePath: String,
    val parentPath: String,
    val name: String,
    val songCount: Int,
    val subfolderCount: Int,
    val coverSongId: String?,
    val coverArtId: String?,
    val updatedAtEpochMs: Long,
)

data class SongDirectoryLocationRow(
    val rootId: String?,
    val relativeDirectoryPath: String,
)

data class SongTechFacetRow(
    val suffix: String?,
    val contentType: String?,
    val samplingRateHz: Int?,
    val bitDepth: Int?,
    val channelCount: Int?,
    val isHiRes: Boolean,
)

@Dao
interface LocalFolderBrowseDao {

    @Upsert
    suspend fun upsertNodes(nodes: List<LocalFolderNodeEntity>)

    @Query("SELECT * FROM local_folder_nodes WHERE serverId = :serverId AND rootId = :rootId")
    suspend fun getNodesForRoot(serverId: String, rootId: String): List<LocalFolderNodeEntity>

    @Query(
        """
        DELETE FROM local_folder_nodes
        WHERE serverId = :serverId AND rootId = :rootId AND relativePath IN (:relativePaths)
        """,
    )
    suspend fun deleteNodesByPaths(serverId: String, rootId: String, relativePaths: List<String>)

    @Query("DELETE FROM local_folder_nodes WHERE serverId = :serverId AND rootId = :rootId")
    suspend fun deleteNodesForRoot(serverId: String, rootId: String)

    @Query("DELETE FROM local_folder_nodes WHERE serverId = :serverId")
    suspend fun deleteNodesByServer(serverId: String)

    @Query(
        """
        SELECT n.serverId, n.rootId, n.relativePath, n.parentPath, n.name,
               n.songCount, n.subfolderCount, n.coverSongId, s.coverArtId, n.updatedAtEpochMs
        FROM local_folder_nodes AS n
        LEFT JOIN songs AS s
            ON s.serverId = n.serverId AND s.id = n.coverSongId
        WHERE n.serverId = :serverId
          AND n.parentPath = '${LocalFolderNodeEntity.ROOT_PARENT_PATH}'
        ORDER BY n.name COLLATE NOCASE ASC, n.rootId ASC
        """,
    )
    fun observeRootNodes(serverId: String): Flow<List<LocalFolderNodeWithCoverRow>>

    @Query(
        """
        SELECT n.serverId, n.rootId, n.relativePath, n.parentPath, n.name,
               n.songCount, n.subfolderCount, n.coverSongId, s.coverArtId, n.updatedAtEpochMs
        FROM local_folder_nodes AS n
        LEFT JOIN songs AS s
            ON s.serverId = n.serverId AND s.id = n.coverSongId
        WHERE n.serverId = :serverId
          AND n.parentPath = '${LocalFolderNodeEntity.ROOT_PARENT_PATH}'
        ORDER BY n.name COLLATE NOCASE ASC, n.rootId ASC
        """,
    )
    suspend fun listRootNodes(serverId: String): List<LocalFolderNodeWithCoverRow>

    @Query(
        """
        SELECT n.serverId, n.rootId, n.relativePath, n.parentPath, n.name,
               n.songCount, n.subfolderCount, n.coverSongId, s.coverArtId, n.updatedAtEpochMs
        FROM local_folder_nodes AS n
        LEFT JOIN songs AS s
            ON s.serverId = n.serverId AND s.id = n.coverSongId
        WHERE n.serverId = :serverId
          AND n.rootId = :rootId
          AND n.parentPath = :parentPath
        ORDER BY n.name COLLATE NOCASE ASC, n.relativePath ASC
        """,
    )
    fun observeChildNodes(
        serverId: String,
        rootId: String,
        parentPath: String,
    ): Flow<List<LocalFolderNodeWithCoverRow>>

    @Transaction
    @Query(
        """
        SELECT * FROM songs
        WHERE serverId = :serverId
          AND relativeDirectoryPath = :relativeDirectoryPath
          AND EXISTS (
              SELECT 1 FROM local_root_entries AS e
              WHERE e.serverId = songs.serverId
                AND e.rootId = :rootId
                AND e.kind = 'song'
                AND e.itemId = songs.id
          )
        ORDER BY discNumber ASC,
                 COALESCE(trackNumber, 2147483647) ASC,
                 fileName COLLATE NOCASE ASC,
                 title COLLATE NOCASE ASC
        """,
    )
    fun observeSongsInDirectory(
        serverId: String,
        rootId: String,
        relativeDirectoryPath: String,
    ): Flow<List<SongWithRelations>>

    @Transaction
    @Query(
        """
        SELECT * FROM songs
        WHERE serverId = :serverId
          AND (:rootId IS NULL OR EXISTS (
              SELECT 1 FROM local_root_entries AS e
              WHERE e.serverId = songs.serverId
                AND e.rootId = :rootId
                AND e.kind = 'song'
                AND e.itemId = songs.id
          ))
          AND (:relativeDirectoryPath = ''
               OR relativeDirectoryPath = :relativeDirectoryPath
               OR relativeDirectoryPath LIKE :prefixLikePattern ESCAPE '\')
        ORDER BY relativeDirectoryPath COLLATE NOCASE ASC,
                 discNumber ASC,
                 COALESCE(trackNumber, 2147483647) ASC,
                 fileName COLLATE NOCASE ASC,
                 title COLLATE NOCASE ASC
        """,
    )
    suspend fun getSongsRecursive(
        serverId: String,
        rootId: String?,
        relativeDirectoryPath: String,
        prefixLikePattern: String,
    ): List<SongWithRelations>

    @Query(
        """
        SELECT (
            SELECT e.rootId FROM local_root_entries AS e
            WHERE e.serverId = songs.serverId AND e.kind = 'song' AND e.itemId = songs.id
            LIMIT 1
        ) AS rootId,
        songs.relativeDirectoryPath AS relativeDirectoryPath
        FROM songs
        WHERE songs.serverId = :serverId AND songs.id = :songId
        LIMIT 1
        """,
    )
    suspend fun findSongDirectoryLocation(
        serverId: String,
        songId: String,
    ): SongDirectoryLocationRow?

    @Transaction
    @Query(
        """
        SELECT * FROM songs
        WHERE serverId = :serverId
          AND (:minSampleRateHz IS NULL OR samplingRateHz >= :minSampleRateHz)
          AND (:minBitDepth IS NULL OR bitDepth >= :minBitDepth)
          AND (:channels IS NULL OR channelCount = :channels)
        ORDER BY COALESCE(albumTitle, '') COLLATE NOCASE ASC,
                 discNumber ASC,
                 COALESCE(trackNumber, 2147483647) ASC,
                 title COLLATE NOCASE ASC
        """,
    )
    fun observeSongsMatchingNumericTech(
        serverId: String,
        minSampleRateHz: Int?,
        minBitDepth: Int?,
        channels: Int?,
    ): Flow<List<SongWithRelations>>

    @Query(
        """
        SELECT DISTINCT suffix, contentType, samplingRateHz, bitDepth, channelCount, isHiRes
        FROM songs
        WHERE serverId = :serverId
        """,
    )
    fun observeSongTechFacetRows(serverId: String): Flow<List<SongTechFacetRow>>
}
