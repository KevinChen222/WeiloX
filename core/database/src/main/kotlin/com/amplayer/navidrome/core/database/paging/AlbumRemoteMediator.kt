package com.amplayer.navidrome.core.database.paging

import androidx.paging.ExperimentalPagingApi
import androidx.paging.LoadType
import androidx.paging.PagingState
import androidx.paging.RemoteMediator
import androidx.room.withTransaction
import com.amplayer.navidrome.core.database.AmPlayerDatabase
import com.amplayer.navidrome.core.database.entity.AlbumListEntryEntity
import com.amplayer.navidrome.core.database.entity.AlbumWithRelations
import com.amplayer.navidrome.core.database.entity.RemoteKeyEntity
import com.amplayer.navidrome.core.database.mapper.toArtistCrossRefs
import com.amplayer.navidrome.core.database.mapper.toEntity
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import com.amplayer.navidrome.core.subsonic.model.AlbumListType
import kotlinx.coroutines.CancellationException

/**
 * Paging 3 [RemoteMediator] that incrementally syncs `getAlbumList2` pages (`pageSize = 50`)
 * into Room inside a single database transaction while the UI observes Room exclusively.
 */
@OptIn(ExperimentalPagingApi::class)
class AlbumRemoteMediator(
    private val serverId: ServerId,
    private val listType: AlbumListType,
    private val genre: String?,
    private val musicFolderId: String?,
    private val database: AmPlayerDatabase,
    private val apiClient: SubsonicApiClient,
    private val pageSize: Int = DEFAULT_PAGE_SIZE,
    private val cacheTimeoutMs: Long = DEFAULT_CACHE_TIMEOUT_MS,
    private val clockMs: () -> Long = System::currentTimeMillis,
) : RemoteMediator<Int, AlbumWithRelations>() {

    private val filterKey: String = buildFilterKey(genre = genre, musicFolderId = musicFolderId)
    private val albumDao = database.albumDao()
    private val remoteKeyDao = database.remoteKeyDao()

    override suspend fun initialize(): InitializeAction {
        val remoteKey = remoteKeyDao.getKey(
            serverId = serverId.value,
            listType = listType.name,
            filterKey = filterKey,
        ) ?: return InitializeAction.LAUNCH_INITIAL_REFRESH

        val ageMs = clockMs() - remoteKey.lastUpdatedEpochMs
        return if (ageMs in 0 until cacheTimeoutMs) {
            InitializeAction.SKIP_INITIAL_REFRESH
        } else {
            InitializeAction.LAUNCH_INITIAL_REFRESH
        }
    }

    override suspend fun load(
        loadType: LoadType,
        state: PagingState<Int, AlbumWithRelations>,
    ): MediatorResult {
        val offset = when (loadType) {
            LoadType.REFRESH -> 0
            LoadType.PREPEND -> return MediatorResult.Success(endOfPaginationReached = true)
            LoadType.APPEND -> {
                val remoteKey = remoteKeyDao.getKey(
                    serverId = serverId.value,
                    listType = listType.name,
                    filterKey = filterKey,
                )
                if (remoteKey == null) {
                    return MediatorResult.Success(endOfPaginationReached = false)
                }
                if (remoteKey.endOfPaginationReached || remoteKey.nextOffset == null) {
                    return MediatorResult.Success(endOfPaginationReached = true)
                }
                remoteKey.nextOffset
            }
        }

        return try {
            val remoteAlbums = apiClient.getAlbumList2(
                serverId = serverId,
                type = listType,
                size = pageSize,
                offset = offset,
                genre = genre,
                musicFolderId = musicFolderId,
            )

            val uniqueAlbums = remoteAlbums.distinctBy { it.id }
            val endOfPaginationReached = remoteAlbums.size < pageSize ||
                (listType == AlbumListType.RANDOM && loadType == LoadType.REFRESH)
            val nextOffset = if (endOfPaginationReached) null else offset + remoteAlbums.size

            val normalizedAlbums = if (musicFolderId != null) {
                uniqueAlbums.map { album ->
                    if (album.musicFolderId == null) album.copy(musicFolderId = musicFolderId) else album
                }
            } else {
                uniqueAlbums
            }

            val albumEntities = normalizedAlbums.map { it.toEntity() }
            val artistRefs = normalizedAlbums.flatMap { it.toArtistCrossRefs() }
            val listEntries = normalizedAlbums.mapIndexed { index, album ->
                AlbumListEntryEntity(
                    serverId = serverId.value,
                    listType = listType.name,
                    filterKey = filterKey,
                    albumId = album.id,
                    sortOrder = offset + index,
                )
            }

            database.withTransaction {
                if (loadType == LoadType.REFRESH) {
                    remoteKeyDao.deleteKey(
                        serverId = serverId.value,
                        listType = listType.name,
                        filterKey = filterKey,
                    )
                    albumDao.clearListEntries(
                        serverId = serverId.value,
                        listType = listType.name,
                        filterKey = filterKey,
                    )
                }

                if (albumEntities.isNotEmpty()) {
                    albumDao.upsertAlbumsWithRefs(
                        serverId = serverId.value,
                        albums = albumEntities,
                        artistRefs = artistRefs,
                    )
                    albumDao.upsertListEntries(listEntries)
                }

                remoteKeyDao.upsert(
                    RemoteKeyEntity(
                        serverId = serverId.value,
                        listType = listType.name,
                        filterKey = filterKey,
                        nextOffset = nextOffset,
                        lastUpdatedEpochMs = clockMs(),
                        endOfPaginationReached = endOfPaginationReached,
                    ),
                )
            }

            MediatorResult.Success(endOfPaginationReached = endOfPaginationReached)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            MediatorResult.Error(e)
        }
    }

    companion object {
        const val DEFAULT_PAGE_SIZE: Int = 50
        const val DEFAULT_CACHE_TIMEOUT_MS: Long = 5 * 60 * 1_000L

        fun buildFilterKey(genre: String?, musicFolderId: String?): String =
            "genre=${genre.orEmpty()}|folder=${musicFolderId.orEmpty()}"
    }
}
