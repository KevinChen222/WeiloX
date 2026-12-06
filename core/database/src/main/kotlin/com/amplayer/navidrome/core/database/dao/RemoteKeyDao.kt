package com.amplayer.navidrome.core.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.amplayer.navidrome.core.database.entity.RemoteKeyEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface RemoteKeyDao {

    @Upsert
    suspend fun upsert(key: RemoteKeyEntity)

    @Query(
        """
        SELECT * FROM remote_keys
        WHERE serverId = :serverId AND listType = :listType AND filterKey = :filterKey
        LIMIT 1
        """,
    )
    suspend fun getKey(
        serverId: String,
        listType: String,
        filterKey: String,
    ): RemoteKeyEntity?

    @Query(
        """
        SELECT * FROM remote_keys
        WHERE serverId = :serverId AND listType = :listType AND filterKey = :filterKey
        LIMIT 1
        """,
    )
    fun observeKey(serverId: String, listType: String, filterKey: String): Flow<RemoteKeyEntity?>

    @Query(
        """
        DELETE FROM remote_keys
        WHERE serverId = :serverId AND listType = :listType AND filterKey = :filterKey
        """,
    )
    suspend fun deleteKey(
        serverId: String,
        listType: String,
        filterKey: String,
    )

    @Query("DELETE FROM remote_keys WHERE serverId = :serverId")
    suspend fun deleteByServer(serverId: String)
}
