package com.amplayer.navidrome.core.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.amplayer.navidrome.core.database.entity.MusicFolderEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface MusicFolderDao {

    @Upsert
    suspend fun upsertMusicFolders(folders: List<MusicFolderEntity>)

    @Query(
        """
        SELECT * FROM music_folders
        WHERE serverId = :serverId
        ORDER BY name COLLATE NOCASE ASC
        """,
    )
    fun observeMusicFolders(serverId: String): Flow<List<MusicFolderEntity>>

    @Query("SELECT COUNT(*) FROM music_folders WHERE serverId = :serverId")
    fun observeCountByServer(serverId: String): Flow<Int>

    @Query("DELETE FROM music_folders WHERE serverId = :serverId")
    suspend fun deleteByServer(serverId: String)
}
