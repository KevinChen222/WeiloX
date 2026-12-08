package com.amplayer.navidrome.core.database.repository

import com.amplayer.navidrome.core.database.dao.RemoteKeyDao
import com.amplayer.navidrome.core.database.entity.RemoteKeyEntity
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.subsonic.SubsonicApiException
import com.amplayer.navidrome.core.subsonic.network.SubsonicHttpStatusException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

internal data class FallbackPage(
    val itemCount: Int,
    val persistInTx: suspend () -> Unit,
)

/**
 * Shared paginated full-catalog sync runner for remote songs and albums.
 *
 * Unifies per-scope serialization, cursor resume/reset, HTTP 429 retry-after backoff,
 * inter-page throttling, infinite-loop protection for servers that ignore/wrap offsets,
 * optional page-0 fallback, and `catalogGeneration` transaction fencing.
 */
internal class CatalogFullSyncRunner(
    private val remoteKeyDao: RemoteKeyDao,
    private val catalogGeneration: (ServerId) -> Long,
    private val runInTransaction: suspend (suspend () -> Unit) -> Unit,
    private val nowMsProvider: () -> Long = System::currentTimeMillis,
    private val pageSize: Int = DEFAULT_PAGE_SIZE,
    private val pageDelayMs: Long = DEFAULT_PAGE_DELAY_MS,
) {
    private data class SyncLockKey(
        val listType: String,
        val serverId: ServerId,
        val filterKey: String,
    )

    private val syncLocks = ConcurrentHashMap<SyncLockKey, Mutex>()

    suspend fun <P> paginatedFullSync(
        serverId: ServerId,
        listType: String,
        filterKey: String,
        maxItems: Int,
        resetProgress: Boolean = false,
        countPersisted: suspend () -> Int,
        fetchPage: suspend (offset: Int, limit: Int) -> P,
        validatePage: (P) -> Unit = {},
        extractPageItemIds: (P) -> List<String>,
        persistPageInTx: suspend (P) -> Unit,
        onFirstPageFallback: (suspend (limit: Int) -> FallbackPage)? = null,
    ): Int {
        val targetLimit = maxItems.coerceAtLeast(1)
        val syncLock = syncLocks.computeIfAbsent(SyncLockKey(listType, serverId, filterKey)) { Mutex() }
        return syncLock.withLock {
            if (resetProgress) {
                remoteKeyDao.deleteKey(
                    serverId = serverId.value,
                    listType = listType,
                    filterKey = filterKey,
                )
            }
            val existingKey = remoteKeyDao.getKey(
                serverId = serverId.value,
                listType = listType,
                filterKey = filterKey,
            )
            if (existingKey?.endOfPaginationReached == true) {
                return@withLock countPersisted()
            }

            val startCatalogGen = catalogGeneration(serverId)
            var offset = existingKey?.nextOffset ?: 0
            var processed = 0
            var receivedAny = false
            var previousPageIds: Set<String>? = null
            val seenPageBounds = HashSet<Pair<String, String>>()
            while (processed < targetLimit && offset <= Int.MAX_VALUE - pageSize) {
                currentCoroutineContext().ensureActive()
                if (catalogGeneration(serverId) != startCatalogGen) break
                val pageLimit = minOf(pageSize, targetLimit - processed)
                val page = try {
                    withRateLimitRetry {
                        fetchPage(offset, pageLimit)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Throwable) {
                    if (onFirstPageFallback != null && !receivedAny && offset == 0) {
                        executeFirstPageFallback(
                            serverId = serverId,
                            listType = listType,
                            filterKey = filterKey,
                            limit = minOf(targetLimit, pageSize),
                            expectedCatalogGeneration = startCatalogGen,
                            fallbackLoader = onFirstPageFallback,
                        )
                        return@withLock countPersisted()
                    }
                    throw error
                }
                validatePage(page)
                val itemIds = extractPageItemIds(page)
                if (itemIds.isEmpty()) {
                    if (onFirstPageFallback != null && !receivedAny && offset == 0) {
                        executeFirstPageFallback(
                            serverId = serverId,
                            listType = listType,
                            filterKey = filterKey,
                            limit = minOf(targetLimit, pageSize),
                            expectedCatalogGeneration = startCatalogGen,
                            fallbackLoader = onFirstPageFallback,
                        )
                    } else {
                        markFullSyncFinished(
                            serverId = serverId,
                            listType = listType,
                            filterKey = filterKey,
                            nextOffset = offset,
                            expectedCatalogGeneration = startCatalogGen,
                        )
                    }
                    break
                }

                // Infinite-loop guard: if a server ignores/wraps offset and repeats a prior
                // page (same ID set or previously seen page bounds), finish cleanly instead of looping.
                val pageIds = itemIds.toHashSet()
                val pageBounds = itemIds.first() to itemIds.last()
                val repeatedPage = (previousPageIds != null && pageIds.all { it in previousPageIds }) ||
                    !seenPageBounds.add(pageBounds)
                if (repeatedPage) {
                    markFullSyncFinished(
                        serverId = serverId,
                        listType = listType,
                        filterKey = filterKey,
                        nextOffset = offset,
                        expectedCatalogGeneration = startCatalogGen,
                    )
                    break
                }
                previousPageIds = pageIds

                val nextOffset = offset + itemIds.size
                var committed = false
                runInTransaction {
                    if (catalogGeneration(serverId) != startCatalogGen) return@runInTransaction
                    persistPageInTx(page)
                    remoteKeyDao.upsert(
                        RemoteKeyEntity(
                            serverId = serverId.value,
                            listType = listType,
                            filterKey = filterKey,
                            nextOffset = nextOffset,
                            lastUpdatedEpochMs = nowMsProvider(),
                            endOfPaginationReached = false,
                        ),
                    )
                    committed = true
                }
                if (!committed) break
                receivedAny = true
                offset = nextOffset
                processed += itemIds.size
                if (processed < targetLimit) {
                    delay(pageDelayMs)
                }
            }
            countPersisted()
        }
    }

    private suspend fun executeFirstPageFallback(
        serverId: ServerId,
        listType: String,
        filterKey: String,
        limit: Int,
        expectedCatalogGeneration: Long,
        fallbackLoader: suspend (limit: Int) -> FallbackPage,
    ) {
        val fallback = fallbackLoader(limit)
        runInTransaction {
            if (catalogGeneration(serverId) != expectedCatalogGeneration) return@runInTransaction
            fallback.persistInTx()
            remoteKeyDao.upsert(
                RemoteKeyEntity(
                    serverId = serverId.value,
                    listType = listType,
                    filterKey = filterKey,
                    nextOffset = fallback.itemCount,
                    lastUpdatedEpochMs = nowMsProvider(),
                    endOfPaginationReached = true,
                ),
            )
        }
    }

    private suspend fun markFullSyncFinished(
        serverId: ServerId,
        listType: String,
        filterKey: String,
        nextOffset: Int,
        expectedCatalogGeneration: Long,
    ) {
        runInTransaction {
            if (catalogGeneration(serverId) == expectedCatalogGeneration) {
                remoteKeyDao.upsert(
                    RemoteKeyEntity(
                        serverId = serverId.value,
                        listType = listType,
                        filterKey = filterKey,
                        nextOffset = nextOffset,
                        lastUpdatedEpochMs = nowMsProvider(),
                        endOfPaginationReached = true,
                    ),
                )
            }
        }
    }

    private suspend fun <T> withRateLimitRetry(block: suspend () -> T): T {
        var attempt = 0
        while (true) {
            try {
                return block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                val retryAfterMs = extractRateLimitRetryAfterMs(error)
                if (retryAfterMs == null || attempt >= MAX_RATE_LIMIT_RETRIES) {
                    throw error
                }
                attempt++
                delay(retryAfterMs.coerceIn(MIN_RATE_LIMIT_BACKOFF_MS, MAX_RATE_LIMIT_BACKOFF_MS))
            }
        }
    }

    private fun extractRateLimitRetryAfterMs(error: Throwable): Long? {
        var current: Throwable? = error
        while (current != null) {
            when (current) {
                is SubsonicApiException -> {
                    if (current.httpStatusCode == 429) {
                        return current.retryAfterMs ?: DEFAULT_RATE_LIMIT_BACKOFF_MS
                    }
                }
                is SubsonicHttpStatusException -> {
                    if (current.statusCode == 429) {
                        return current.retryAfterMs ?: DEFAULT_RATE_LIMIT_BACKOFF_MS
                    }
                }
            }
            current = current.cause
        }
        return null
    }

    companion object {
        const val DEFAULT_PAGE_SIZE = 500
        const val DEFAULT_PAGE_DELAY_MS = 350L
        const val MAX_RATE_LIMIT_RETRIES = 3
        const val MIN_RATE_LIMIT_BACKOFF_MS = 500L
        const val DEFAULT_RATE_LIMIT_BACKOFF_MS = 2_000L
        const val MAX_RATE_LIMIT_BACKOFF_MS = 60_000L
    }
}
