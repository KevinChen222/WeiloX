package com.amplayer.navidrome.core.database.paging

import androidx.paging.ExperimentalPagingApi
import androidx.paging.LoadType
import androidx.paging.PagingState
import androidx.paging.RemoteMediator
import androidx.room.withTransaction
import com.amplayer.navidrome.core.database.AmPlayerDatabase
import com.amplayer.navidrome.core.database.entity.AlbumWithRelations
import com.amplayer.navidrome.core.database.entity.RemoteKeyEntity
import com.amplayer.navidrome.core.database.mapper.toArtistCrossRefs
import com.amplayer.navidrome.core.database.mapper.toEntity
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import com.amplayer.navidrome.core.subsonic.model.AlbumListType
import kotlinx.coroutines.CancellationException

/**
 * Paging 3 [RemoteMediator] that populates the local Room `albums` table for online servers when
 * browsing Library Albums sorted by release year.
 *
 * Fetches order-stable name pages and upserts only
 * into `albums` / `album_artist_cross_ref` without modifying `album_list_entries`, allowing Room's
 * release-year SQL query to order the catalog consistently with offline & local libraries.
 */
@OptIn(ExperimentalPagingApi::class)
class AlbumReleaseYearRemoteMediator(
    private val serverId: ServerId,
    private val musicFolderId: String?,
    private val database: AmPlayerDatabase,
    private val apiClient: SubsonicApiClient,
    private val pageSize: Int = DEFAULT_SYNC_PAGE_SIZE,
    private val cacheTimeoutMs: Long = AlbumRemoteMediator.DEFAULT_CACHE_TIMEOUT_MS,
    private val clockMs: () -> Long = System::currentTimeMillis,
) : RemoteMediator<Int, AlbumWithRelations>() {

    private val filterKey: String = AlbumRemoteMediator.buildFilterKey(
        genre = null,
        musicFolderId = musicFolderId,
    )
    private val albumDao = database.albumDao()
    private val remoteKeyDao = database.remoteKeyDao()

    override suspend fun initialize(): InitializeAction {
        val remoteKey = remoteKeyDao.getKey(
            serverId = serverId.value,
            listType = RELEASE_YEAR_SYNC_KEY,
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
                    listType = RELEASE_YEAR_SYNC_KEY,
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

        val requestedSize = releaseYearRequestSize(offset, pageSize)
        return try {
            val remoteAlbums = apiClient.getAlbumList2(
                serverId = serverId,
                type = AlbumListType.ALPHABETICAL_BY_NAME,
                size = requestedSize,
                offset = offset,
                musicFolderId = musicFolderId,
            )

            val uniqueAlbums = remoteAlbums.distinctBy { it.id }
            val endOfPaginationReached = remoteAlbums.size < requestedSize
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

            database.withTransaction {
                if (albumEntities.isNotEmpty()) {
                    albumDao.upsertAlbumsWithRefs(
                        serverId = serverId.value,
                        albums = albumEntities,
                        artistRefs = artistRefs,
                        preserveMissingCopyright = true,
                    )
                }

                remoteKeyDao.upsert(
                    RemoteKeyEntity(
                        serverId = serverId.value,
                        listType = RELEASE_YEAR_SYNC_KEY,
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
        const val RELEASE_YEAR_SYNC_KEY: String = "RELEASE_YEAR_SYNC"
        const val DEFAULT_SYNC_PAGE_SIZE: Int = 100
    }
}

internal fun releaseYearRequestSize(offset: Int, pageSize: Int): Int =
    if (offset == 0) minOf(AlbumRemoteMediator.DEFAULT_PAGE_SIZE, pageSize) else pageSize
