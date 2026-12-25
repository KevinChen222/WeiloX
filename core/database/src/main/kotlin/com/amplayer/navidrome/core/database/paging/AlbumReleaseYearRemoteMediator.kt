package com.amplayer.navidrome.core.database.paging

import androidx.paging.ExperimentalPagingApi
import androidx.paging.LoadType
import androidx.paging.PagingState
import androidx.paging.RemoteMediator
import androidx.room.withTransaction
import com.amplayer.navidrome.core.database.AmPlayerDatabase
import com.amplayer.navidrome.core.database.dao.AlbumDao
import com.amplayer.navidrome.core.database.dao.RemoteKeyDao
import com.amplayer.navidrome.core.database.entity.AlbumWithRelations
import com.amplayer.navidrome.core.database.entity.RemoteKeyEntity
import com.amplayer.navidrome.core.database.mapper.toArtistCrossRefs
import com.amplayer.navidrome.core.database.mapper.toEntity
import com.amplayer.navidrome.core.model.AlbumListType
import com.amplayer.navidrome.core.model.CacheResourceKind
import com.amplayer.navidrome.core.model.CacheRuntimePolicy
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.CatalogSyncPageRequest
import com.amplayer.navidrome.core.source.CatalogSyncScope
import com.amplayer.navidrome.core.source.SourceRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Paging 3 [RemoteMediator] that populates the local Room `albums` table for online servers when
 * browsing Library Albums sorted by release year.
 *
 * Fetches order-stable name pages and upserts only
 * into `albums` / `album_artist_cross_ref` without modifying `album_list_entries`, allowing Room's
 * release-year SQL query to order the catalog consistently with offline & local libraries.
 */
@OptIn(ExperimentalPagingApi::class)
class AlbumReleaseYearRemoteMediator internal constructor(
    private val serverId: ServerId,
    private val musicFolderId: String?,
    private val albumDao: AlbumDao,
    private val remoteKeyDao: RemoteKeyDao,
    private val runInTransaction: suspend (suspend () -> Unit) -> Unit,
    private val sourceRegistry: SourceRegistry,
    private val pageSize: Int = DEFAULT_SYNC_PAGE_SIZE,
    private val cacheTimeoutMs: Long? = null,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val currentGeneration: () -> Long = { 0L },
    private val currentCatalogGeneration: () -> Long = { 0L },
    private val onRefreshCommitted: (suspend (startGen: Long, isEmpty: Boolean) -> Unit)? = null,
) : RemoteMediator<Int, AlbumWithRelations>() {

    constructor(
        serverId: ServerId,
        musicFolderId: String?,
        database: AmPlayerDatabase,
        sourceRegistry: SourceRegistry,
        pageSize: Int = DEFAULT_SYNC_PAGE_SIZE,
        cacheTimeoutMs: Long? = null,
        clockMs: () -> Long = System::currentTimeMillis,
        currentGeneration: () -> Long = { 0L },
        currentCatalogGeneration: () -> Long = { 0L },
        onRefreshCommitted: (suspend (startGen: Long, isEmpty: Boolean) -> Unit)? = null,
    ) : this(
        serverId = serverId,
        musicFolderId = musicFolderId,
        albumDao = database.albumDao(),
        remoteKeyDao = database.remoteKeyDao(),
        runInTransaction = { block -> database.withTransaction { block() } },
        sourceRegistry = sourceRegistry,
        pageSize = pageSize,
        cacheTimeoutMs = cacheTimeoutMs,
        clockMs = clockMs,
        currentGeneration = currentGeneration,
        currentCatalogGeneration = currentCatalogGeneration,
        onRefreshCommitted = onRefreshCommitted,
    )

    private val filterKey: String = AlbumRemoteMediator.buildFilterKey(
        genre = null,
        musicFolderId = musicFolderId,
    )
    private val ttlMode: PagingTtlMode = PagingTtlMode.HEAD_REFRESH
    private val loadLock = Mutex()

    private fun effectiveCacheTimeoutMs(): Long =
        cacheTimeoutMs ?: CacheRuntimePolicy.ttlMs(CacheResourceKind.CATALOG_PAGED_LIST)

    private fun canMirrorCatalog(): Boolean =
        !serverId.isLocalFolderId && sourceRegistry.capabilitiesFor(serverId)?.supportsFullCatalogSync == true

    override suspend fun initialize(): InitializeAction {
        if (!canMirrorCatalog()) return InitializeAction.SKIP_INITIAL_REFRESH
        val remoteKey = remoteKeyDao.getKey(
            serverId = serverId.value,
            listType = RELEASE_YEAR_SYNC_KEY,
            filterKey = filterKey,
        ) ?: return InitializeAction.LAUNCH_INITIAL_REFRESH

        return if (
            isRemoteKeyFresh(
                lastUpdatedEpochMs = remoteKey.lastUpdatedEpochMs,
                nowMs = clockMs(),
                cacheTimeoutMs = effectiveCacheTimeoutMs(),
            )
        ) {
            InitializeAction.SKIP_INITIAL_REFRESH
        } else {
            InitializeAction.LAUNCH_INITIAL_REFRESH
        }
    }

    override suspend fun load(
        loadType: LoadType,
        state: PagingState<Int, AlbumWithRelations>,
    ): MediatorResult = loadLock.withLock { loadPage(loadType) }

    private suspend fun loadPage(loadType: LoadType): MediatorResult {
        if (!canMirrorCatalog()) {
            return MediatorResult.Success(endOfPaginationReached = true)
        }
        var existingTimestampMs: Long? = null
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
                existingTimestampMs = remoteKey.lastUpdatedEpochMs
                remoteKey.nextOffset
            }
        }

        val startGen = currentGeneration()
        val startCatalogGen = currentCatalogGeneration()
        val requestedSize = releaseYearRequestSize(offset, pageSize)
        return try {
            val pageResult = sourceRegistry.syncCatalogPage(
                serverId = serverId,
                request = CatalogSyncPageRequest(
                    scope = CatalogSyncScope.ALBUM_LIST,
                    cursor = offset.toString(),
                    limit = requestedSize,
                    musicFolderId = musicFolderId,
                    albumListType = AlbumListType.ALPHABETICAL_BY_NAME,
                    background = false,
                ),
            ).getOrThrow()
            val remoteAlbums = pageResult.albums

            currentCoroutineContext().ensureActive()
            check(remoteAlbums.all { it.serverId == serverId }) {
                "Album page belongs to a different server"
            }

            val uniqueAlbums = remoteAlbums.distinctBy { it.id }
            val endOfPaginationReached = pageResult.isEnd || remoteAlbums.size < requestedSize
            val nextOffset = if (endOfPaginationReached) {
                null
            } else {
                pageResult.nextCursor?.toIntOrNull() ?: (offset + remoteAlbums.size)
            }

            val normalizedAlbums = if (musicFolderId != null) {
                uniqueAlbums.map { album ->
                    if (album.musicFolderId == null) album.copy(musicFolderId = musicFolderId) else album
                }
            } else {
                uniqueAlbums
            }

            val albumEntities = normalizedAlbums.map { it.toEntity() }
            val artistRefs = normalizedAlbums.flatMap { it.toArtistCrossRefs() }

            runInTransaction {
                if (currentGeneration() != startGen || currentCatalogGeneration() != startCatalogGen) {
                    return@runInTransaction
                }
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
                        lastUpdatedEpochMs = ttlMode.resolveTimestampMs(
                            loadType = loadType,
                            existingTimestampMs = existingTimestampMs,
                            clockMs = clockMs,
                        ),
                        endOfPaginationReached = endOfPaginationReached,
                    ),
                )
                if (loadType == LoadType.REFRESH) {
                    onRefreshCommitted?.invoke(startGen, normalizedAlbums.isEmpty())
                }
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
