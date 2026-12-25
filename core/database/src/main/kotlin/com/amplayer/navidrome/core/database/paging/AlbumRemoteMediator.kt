package com.amplayer.navidrome.core.database.paging

import androidx.paging.ExperimentalPagingApi
import androidx.paging.LoadType
import androidx.paging.PagingState
import androidx.paging.RemoteMediator
import androidx.room.withTransaction
import com.amplayer.navidrome.core.database.AmPlayerDatabase
import com.amplayer.navidrome.core.database.dao.AlbumDao
import com.amplayer.navidrome.core.database.dao.RemoteKeyDao
import com.amplayer.navidrome.core.database.entity.AlbumListEntryEntity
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
 * Paging 3 [RemoteMediator] that incrementally syncs `getAlbumList2` pages (`pageSize = 50`)
 * into Room inside a single database transaction while the UI observes Room exclusively.
 */
@OptIn(ExperimentalPagingApi::class)
class AlbumRemoteMediator internal constructor(
    private val serverId: ServerId,
    private val listType: AlbumListType,
    private val genre: String?,
    private val musicFolderId: String?,
    private val albumDao: AlbumDao,
    private val remoteKeyDao: RemoteKeyDao,
    private val runInTransaction: suspend (suspend () -> Unit) -> Unit,
    private val sourceRegistry: SourceRegistry,
    private val pageSize: Int = DEFAULT_PAGE_SIZE,
    private val cacheTimeoutMs: Long? = null,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val currentGeneration: () -> Long = { 0L },
    private val currentCatalogGeneration: () -> Long = { 0L },
    private val onRefreshCommitted: (suspend (startGen: Long, isEmpty: Boolean) -> Unit)? = null,
) : RemoteMediator<Int, AlbumWithRelations>() {

    constructor(
        serverId: ServerId,
        listType: AlbumListType,
        genre: String?,
        musicFolderId: String?,
        database: AmPlayerDatabase,
        sourceRegistry: SourceRegistry,
        pageSize: Int = DEFAULT_PAGE_SIZE,
        cacheTimeoutMs: Long? = null,
        clockMs: () -> Long = System::currentTimeMillis,
        currentGeneration: () -> Long = { 0L },
        currentCatalogGeneration: () -> Long = { 0L },
        onRefreshCommitted: (suspend (startGen: Long, isEmpty: Boolean) -> Unit)? = null,
    ) : this(
        serverId = serverId,
        listType = listType,
        genre = genre,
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

    private val filterKey: String = buildFilterKey(genre = genre, musicFolderId = musicFolderId)
    private val ttlMode: PagingTtlMode = listType.pagingTtlMode()
    private val loadLock = Mutex()

    private fun effectiveCacheTimeoutMs(): Long =
        cacheTimeoutMs ?: CacheRuntimePolicy.ttlMs(listType.cacheResourceKind())

    private fun canMirrorCatalog(): Boolean =
        !serverId.isLocalFolderId && sourceRegistry.capabilitiesFor(serverId)?.supportsFullCatalogSync == true

    override suspend fun initialize(): InitializeAction = when {
        !canMirrorCatalog() -> InitializeAction.SKIP_INITIAL_REFRESH
        freshKey() == null -> InitializeAction.LAUNCH_INITIAL_REFRESH
        else -> InitializeAction.SKIP_INITIAL_REFRESH
    }

    private suspend fun freshKey(): RemoteKeyEntity? =
        remoteKeyDao.getKey(serverId.value, listType.name, filterKey)
            ?.takeIf {
                isRemoteKeyFresh(
                    lastUpdatedEpochMs = it.lastUpdatedEpochMs,
                    nowMs = clockMs(),
                    cacheTimeoutMs = effectiveCacheTimeoutMs(),
                )
            }

    internal suspend fun refreshFirstPageIfStale() {
        val result = loadLock.withLock { loadPage(LoadType.REFRESH, reuseFreshHead = true) }
        if (result is MediatorResult.Error) throw result.throwable
    }

    internal suspend fun forceRefreshFirstPage() {
        val result = loadLock.withLock { loadPage(LoadType.REFRESH, reuseFreshHead = false) }
        if (result is MediatorResult.Error) throw result.throwable
    }

    /** Each Pager tracks its initial load separately while sharing the NEWEST page and Room lock. */
    internal fun forNewestPager(): RemoteMediator<Int, AlbumWithRelations> =
        object : RemoteMediator<Int, AlbumWithRelations>() {
            private var initialRefreshPending = false

            override suspend fun initialize(): InitializeAction = this@AlbumRemoteMediator.initialize().also {
                initialRefreshPending = it == InitializeAction.LAUNCH_INITIAL_REFRESH
            }

            override suspend fun load(loadType: LoadType, state: PagingState<Int, AlbumWithRelations>): MediatorResult =
                loadLock.withLock {
                    val useFreshHead = loadType == LoadType.REFRESH && initialRefreshPending
                    val result = loadPage(loadType, useFreshHead)
                    if (loadType == LoadType.REFRESH) initialRefreshPending = false
                    result
                }
        }

    override suspend fun load(
        loadType: LoadType,
        state: PagingState<Int, AlbumWithRelations>,
    ): MediatorResult = loadLock.withLock { loadPage(loadType, reuseFreshHead = false) }

    private suspend fun loadPage(loadType: LoadType, reuseFreshHead: Boolean): MediatorResult {
        if (serverId.isLocalFolderId || sourceRegistry.capabilitiesFor(serverId)?.supportsFullCatalogSync != true) {
            return MediatorResult.Success(endOfPaginationReached = true)
        }
        if (loadType == LoadType.REFRESH && reuseFreshHead) {
            freshKey()?.let { return MediatorResult.Success(it.endOfPaginationReached) }
        }
        var existingTimestampMs: Long? = null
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
                existingTimestampMs = remoteKey.lastUpdatedEpochMs
                remoteKey.nextOffset
            }
        }

        val startGen = currentGeneration()
        val startCatalogGen = currentCatalogGeneration()
        return try {
            val pageResult = sourceRegistry.syncCatalogPage(
                serverId = serverId,
                request = CatalogSyncPageRequest(
                    scope = CatalogSyncScope.ALBUM_LIST,
                    cursor = offset.toString(),
                    limit = pageSize,
                    musicFolderId = musicFolderId,
                    albumListType = listType,
                    genre = genre,
                    background = false,
                ),
            ).getOrThrow()
            val remoteAlbums = pageResult.albums

            currentCoroutineContext().ensureActive()
            check(remoteAlbums.all { it.serverId == serverId }) { "Album page belongs to a different server" }
            val uniqueAlbums = remoteAlbums.distinctBy { it.id }
            val endOfPaginationReached = pageResult.isEnd || remoteAlbums.size < pageSize ||
                (listType == AlbumListType.RANDOM && loadType == LoadType.REFRESH)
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
            val listEntries = normalizedAlbums.mapIndexed { index, album ->
                AlbumListEntryEntity(
                    serverId = serverId.value,
                    listType = listType.name,
                    filterKey = filterKey,
                    albumId = album.id,
                    sortOrder = offset + index,
                )
            }

            runInTransaction {
                if (currentGeneration() != startGen || currentCatalogGeneration() != startCatalogGen) {
                    return@runInTransaction
                }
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
                        preserveMissingCopyright = true,
                    )
                    val entriesToUpsert = if (loadType == LoadType.APPEND) {
                        val existingIds = HashSet<String>()
                        listEntries.map { it.albumId }.chunked(SQLITE_BIND_CHUNK_SIZE).forEach { chunk ->
                            existingIds.addAll(
                                albumDao.getExistingListEntryAlbumIds(
                                    serverId = serverId.value,
                                    listType = listType.name,
                                    filterKey = filterKey,
                                    albumIds = chunk,
                                ),
                            )
                        }
                        if (existingIds.isEmpty()) listEntries else listEntries.filterNot { it.albumId in existingIds }
                    } else {
                        listEntries
                    }
                    if (entriesToUpsert.isNotEmpty()) {
                        albumDao.upsertListEntries(entriesToUpsert)
                    }
                }

                remoteKeyDao.upsert(
                    RemoteKeyEntity(
                        serverId = serverId.value,
                        listType = listType.name,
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
        const val DEFAULT_PAGE_SIZE: Int = 50
        const val DEFAULT_CACHE_TIMEOUT_MS: Long = 5 * 60 * 1_000L
        private const val SQLITE_BIND_CHUNK_SIZE = 500

        fun buildFilterKey(genre: String?, musicFolderId: String?): String =
            "genre=${genre.orEmpty()}|folder=${musicFolderId.orEmpty()}"
    }
}

internal enum class PagingTtlMode {
    /**
     * Head-validation TTL: `APPEND` preserves the `lastUpdatedEpochMs` recorded by page-0
     * `REFRESH` so deep scrolling never postpones head revalidation beyond the configured TTL.
     */
    HEAD_REFRESH,

    /**
     * Sliding activity TTL: retained for explicit opt-in callers only; standard album lists use
     * [HEAD_REFRESH] backed by tiered long TTLs from [CacheRuntimePolicy].
     */
    SLIDING_ACTIVITY,
    ;

    fun resolveTimestampMs(
        loadType: LoadType,
        existingTimestampMs: Long?,
        clockMs: () -> Long,
    ): Long = when (this) {
        HEAD_REFRESH -> if (loadType == LoadType.APPEND && existingTimestampMs != null) {
            existingTimestampMs
        } else {
            clockMs()
        }

        SLIDING_ACTIVITY -> clockMs()
    }
}

internal fun AlbumListType.cacheResourceKind(): CacheResourceKind = when (this) {
    AlbumListType.NEWEST,
    AlbumListType.RECENT,
    AlbumListType.FREQUENT -> CacheResourceKind.HOME_DYNAMIC_FEED

    AlbumListType.STARRED -> CacheResourceKind.FAVORITES_AND_PLAYLISTS

    AlbumListType.ALPHABETICAL_BY_NAME,
    AlbumListType.BY_GENRE,
    AlbumListType.RANDOM -> CacheResourceKind.CATALOG_PAGED_LIST
}

internal fun AlbumListType.pagingTtlMode(): PagingTtlMode = PagingTtlMode.HEAD_REFRESH

internal fun isRemoteKeyFresh(
    lastUpdatedEpochMs: Long,
    nowMs: Long,
    cacheTimeoutMs: Long,
): Boolean {
    if (cacheTimeoutMs <= 0L || nowMs < lastUpdatedEpochMs) return false
    val ageMs = nowMs - lastUpdatedEpochMs
    return ageMs in 0L until cacheTimeoutMs
}
