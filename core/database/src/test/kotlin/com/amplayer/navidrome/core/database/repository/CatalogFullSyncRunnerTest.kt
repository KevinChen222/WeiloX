package com.amplayer.navidrome.core.database.repository

import com.amplayer.navidrome.core.database.dao.RemoteKeyDao
import com.amplayer.navidrome.core.database.entity.RemoteKeyEntity
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginSourceException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

@OptIn(ExperimentalCoroutinesApi::class)
class CatalogFullSyncRunnerTest {

    private val srv = ServerId("srv-runner")

    @Test
    fun `retries HTTP 429 with clamped retryAfterMs and default backoff, and fails after max retries`() = runTest {
        val remoteKeys = InMemoryRemoteKeyDao()
        val runner = CatalogFullSyncRunner(
            remoteKeyDao = remoteKeys,
            catalogGeneration = { 0L },
            runInTransaction = { it() },
            nowMsProvider = { 1_000L },
        )

        val persisted = mutableListOf<String>()
        var attempts = 0
        val count = runner.paginatedFullSync(
            serverId = srv,
            listType = "TEST_LIST",
            filterKey = "",
            maxItems = 100,
            countPersisted = { persisted.size },
            fetchPage = { offset, _ ->
                if (offset > 0) {
                    emptyList()
                } else {
                    attempts++
                    when (attempts) {
                        1 -> throw PluginSourceException(PluginErrorCode.RATE_LIMITED, "429 low", httpStatus = 429, retryAfterMs = 100L) // clamped to 500ms
                        2 -> throw IOException(
                            "wrapped 429",
                            PluginSourceException(PluginErrorCode.RATE_LIMITED, "429 default", httpStatus = 429, retryAfterMs = null), // default 2_000ms
                        )
                        3 -> throw PluginSourceException(PluginErrorCode.RATE_LIMITED, "429 high", httpStatus = 429, retryAfterMs = 120_000L) // clamped to 60_000ms
                        else -> listOf("id-1", "id-2")
                    }
                }
            },
            extractPageItemIds = { it },
            persistPageInTx = { persisted += it },
        )

        assertEquals(2, count)
        assertEquals(4, attempts)
        // 500ms + 2_000ms + 60_000ms retry backoff + 350ms inter-page delay before empty terminal page
        assertEquals(62_850L, testScheduler.currentTime)
        assertEquals(true, remoteKeys.getKey(srv.value, "TEST_LIST", "")?.endOfPaginationReached)

        // Exceeding MAX_RATE_LIMIT_RETRIES (3) rethrows on the 4th failure.
        var failAttempts = 0
        try {
            runner.paginatedFullSync<List<String>>(
                serverId = srv,
                listType = "TEST_LIST_FAIL",
                filterKey = "",
                maxItems = 100,
                countPersisted = { 0 },
                fetchPage = { _, _ ->
                    failAttempts++
                    throw PluginSourceException(PluginErrorCode.RATE_LIMITED, "429 always", httpStatus = 429, retryAfterMs = 500L)
                },
                extractPageItemIds = { it },
                persistPageInTx = {},
            )
            fail("Expected PluginSourceException after exhausting 429 retries")
        } catch (expected: PluginSourceException) {
            assertEquals(429, expected.httpStatus)
            assertEquals(CatalogFullSyncRunner.MAX_RATE_LIMIT_RETRIES + 1, failAttempts)
        }
    }

    @Test
    fun `stops cleanly on non-adjacent looping page bounds A-B-A`() = runTest {
        val remoteKeys = InMemoryRemoteKeyDao()
        val runner = CatalogFullSyncRunner(
            remoteKeyDao = remoteKeys,
            catalogGeneration = { 0L },
            runInTransaction = { it() },
            nowMsProvider = { 2_000L },
            pageSize = 2,
        )
        val persisted = mutableListOf<String>()
        val requestedOffsets = mutableListOf<Int>()

        val count = runner.paginatedFullSync(
            serverId = srv,
            listType = "LOOP_LIST",
            filterKey = "",
            maxItems = 100,
            countPersisted = { persisted.size },
            fetchPage = { offset, _ ->
                requestedOffsets += offset
                when (offset) {
                    0 -> listOf("a1", "a2")
                    2 -> listOf("b1", "b2")
                    else -> listOf("a1", "a2") // wraps back to page A
                }
            },
            extractPageItemIds = { it },
            persistPageInTx = { persisted += it },
        )

        assertEquals(4, count)
        assertEquals(listOf(0, 2, 4), requestedOffsets)
        val key = remoteKeys.getKey(srv.value, "LOOP_LIST", "")
        assertEquals(4, key?.nextOffset)
        assertEquals(true, key?.endOfPaginationReached)
    }

    @Test
    fun `catalogGeneration bump mid-fetch fences transaction commit and halts sync`() = runTest {
        val remoteKeys = InMemoryRemoteKeyDao()
        val generation = AtomicLong(1L)
        val runner = CatalogFullSyncRunner(
            remoteKeyDao = remoteKeys,
            catalogGeneration = { generation.get() },
            runInTransaction = { it() },
            nowMsProvider = { 3_000L },
        )
        val persisted = mutableListOf<String>()
        val requestedOffsets = mutableListOf<Int>()

        val count = runner.paginatedFullSync(
            serverId = srv,
            listType = "FENCE_LIST",
            filterKey = "",
            maxItems = 100,
            countPersisted = { persisted.size },
            fetchPage = { offset, _ ->
                requestedOffsets += offset
                when (offset) {
                    0 -> listOf("id-1", "id-2")
                    2 -> {
                        generation.incrementAndGet() // bumped before transaction commits
                        listOf("id-3", "id-4")
                    }
                    else -> error("Should have halted before offset=$offset")
                }
            },
            extractPageItemIds = { it },
            persistPageInTx = { persisted += it },
        )

        assertEquals(2, count)
        assertEquals(listOf("id-1", "id-2"), persisted)
        assertEquals(listOf(0, 2), requestedOffsets)
        val key = remoteKeys.getKey(srv.value, "FENCE_LIST", "")
        assertEquals(2, key?.nextOffset)
        assertEquals(false, key?.endOfPaginationReached)
    }

    @Test
    fun `catalogGeneration bump during page-0 fallback skips fallback commit and finished marker`() = runTest {
        val remoteKeys = InMemoryRemoteKeyDao()
        val generation = AtomicLong(1L)
        val runner = CatalogFullSyncRunner(
            remoteKeyDao = remoteKeys,
            catalogGeneration = { generation.get() },
            runInTransaction = { it() },
            nowMsProvider = { 4_000L },
        )
        val persisted = mutableListOf<String>()

        val count = runner.paginatedFullSync(
            serverId = srv,
            listType = "FALLBACK_FENCE",
            filterKey = "",
            maxItems = 100,
            countPersisted = { persisted.size },
            fetchPage = { _, _ -> emptyList<String>() },
            extractPageItemIds = { it },
            persistPageInTx = {},
            onFirstPageFallback = {
                generation.incrementAndGet()
                FallbackPage(
                    itemCount = 3,
                    persistInTx = { persisted += listOf("f1", "f2", "f3") },
                )
            },
        )

        assertEquals(0, count)
        assertTrue(persisted.isEmpty())
        assertNull(remoteKeys.getKey(srv.value, "FALLBACK_FENCE", ""))
    }

    @Test
    fun `CancellationException and validatePage failure on page 0 do not trigger fallback`() = runTest {
        val remoteKeys = InMemoryRemoteKeyDao()
        val runner = CatalogFullSyncRunner(
            remoteKeyDao = remoteKeys,
            catalogGeneration = { 0L },
            runInTransaction = { it() },
        )
        var fallbackCalls = 0

        try {
            runner.paginatedFullSync<List<String>>(
                serverId = srv,
                listType = "CANCEL_LIST",
                filterKey = "",
                maxItems = 100,
                countPersisted = { 0 },
                fetchPage = { _, _ -> throw CancellationException("cancelled") },
                extractPageItemIds = { it },
                persistPageInTx = {},
                onFirstPageFallback = {
                    fallbackCalls++
                    FallbackPage(itemCount = 0, persistInTx = {})
                },
            )
            fail("Expected CancellationException")
        } catch (_: CancellationException) {
            assertEquals(0, fallbackCalls)
        }

        try {
            runner.paginatedFullSync(
                serverId = srv,
                listType = "VALIDATE_LIST",
                filterKey = "",
                maxItems = 100,
                countPersisted = { 0 },
                fetchPage = { _, _ -> listOf("foreign-item") },
                validatePage = { check(false) { "foreign server" } },
                extractPageItemIds = { it },
                persistPageInTx = {},
                onFirstPageFallback = {
                    fallbackCalls++
                    FallbackPage(itemCount = 0, persistInTx = {})
                },
            )
            fail("Expected IllegalStateException from validatePage")
        } catch (expected: IllegalStateException) {
            assertEquals("foreign server", expected.message)
            assertEquals(0, fallbackCalls)
        }
    }

    @Test
    fun `maxItems caps current run without marking complete or delaying after final capped page`() = runTest {
        val remoteKeys = InMemoryRemoteKeyDao()
        val runner = CatalogFullSyncRunner(
            remoteKeyDao = remoteKeys,
            catalogGeneration = { 0L },
            runInTransaction = { it() },
            nowMsProvider = { 5_000L },
            pageSize = 2,
        )
        val persisted = mutableListOf<String>()

        val firstCount = runner.paginatedFullSync(
            serverId = srv,
            listType = "CAP_LIST",
            filterKey = "",
            maxItems = 3,
            countPersisted = { persisted.size },
            fetchPage = { offset, limit ->
                (offset until offset + limit).map { "id-$it" }
            },
            extractPageItemIds = { it },
            persistPageInTx = { persisted += it },
        )

        assertEquals(3, firstCount)
        assertEquals(listOf("id-0", "id-1", "id-2"), persisted)
        // Page 1 (2 items) delayed 350ms; page 2 (1 item) hit maxItems=3 so no trailing delay.
        assertEquals(350L, testScheduler.currentTime)
        val key = remoteKeys.getKey(srv.value, "CAP_LIST", "")
        assertEquals(3, key?.nextOffset)
        assertFalse(key?.endOfPaginationReached == true)
    }

    private class InMemoryRemoteKeyDao : RemoteKeyDao {
        private val state = MutableStateFlow<Map<Triple<String, String, String>, RemoteKeyEntity>>(emptyMap())

        override suspend fun upsert(key: RemoteKeyEntity) {
            state.value = state.value + (Triple(key.serverId, key.listType, key.filterKey) to key)
        }

        override suspend fun getKey(serverId: String, listType: String, filterKey: String): RemoteKeyEntity? =
            state.value[Triple(serverId, listType, filterKey)]

        override fun observeKey(serverId: String, listType: String, filterKey: String): Flow<RemoteKeyEntity?> =
            state.map { it[Triple(serverId, listType, filterKey)] }

        override suspend fun deleteKey(serverId: String, listType: String, filterKey: String) {
            state.value = state.value - Triple(serverId, listType, filterKey)
        }

        override suspend fun deleteByServer(serverId: String) {
            state.value = state.value.filterKeys { it.first != serverId }
        }
    }
}
