package com.amplayer.navidrome.core.database.recommendations

import com.amplayer.navidrome.core.database.dao.DailyRecommendationDao
import com.amplayer.navidrome.core.database.dao.RowIdRange
import com.amplayer.navidrome.core.database.dao.SongDao
import com.amplayer.navidrome.core.database.entity.DailyRecommendationScopeStateEntity
import com.amplayer.navidrome.core.database.entity.DailyRecommendationSourceEntity
import com.amplayer.navidrome.core.model.ServerId
import java.lang.reflect.Proxy
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class DeterministicSampleHashParityTest {

    private companion object {
        const val FNV_OFFSET = -3750763034362895579L
        const val FNV_PRIME = 1_099_511_628_211L
    }

    private fun referenceDeterministicSample(
        ids: List<String>,
        limit: Int,
        seed: Long,
    ): List<String> {
        if (ids.size <= limit) return ids
        val seedText = seed.toString()
        return ids
            .sortedWith(compareBy<String> { referenceMixHash(referenceStableHash(seedText, it)) }.thenBy { it })
            .take(limit)
    }

    private fun referenceStableHash(vararg parts: String): Long {
        var hash = FNV_OFFSET
        for (part in parts) {
            for (byte in part.toByteArray(StandardCharsets.UTF_8)) {
                hash = (hash xor (byte.toLong() and 0xffL)) * FNV_PRIME
            }
            hash = (hash xor 0xffL) * FNV_PRIME
        }
        return hash
    }

    private fun referenceMixHash(value: Long): Long {
        var mixed = (value xor (value ushr 30)) * -4658895280553007687L
        mixed = (mixed xor (mixed ushr 27)) * -7723592293110705685L
        return mixed xor (mixed ushr 31)
    }

    private fun createReader(): DailyRecommendationSnapshotReader {
        val unusedDao = Proxy.newProxyInstance(
            DailyRecommendationDao::class.java.classLoader,
            arrayOf(DailyRecommendationDao::class.java),
        ) { _, method, _ -> error("Unexpected DAO call: ${method.name}") } as DailyRecommendationDao
        return DailyRecommendationSnapshotReader(
            daoProvider = { unusedDao },
            transactionRunner = { it() },
            invalidationFlow = { flowOf(Unit) },
            isCurrentClaim = { true },
        )
    }

    @Test
    fun `deterministicSample matches reference UTF-8 FNV-1a across ASCII, CJK, accented, and emoji IDs`() {
        val reader = createReader()
        val corpus = buildList {
            for (i in 0 until 180) {
                add("song-%04d".format(i))
            }
            addAll(
                listOf(
                    "歌曲-晴天",
                    "歌曲-夜曲",
                    "宇多田ヒカル-FirstLove",
                    "café-déjà-vu",
                    "🎵-emoji-track-1",
                    "🎶-emoji-track-2",
                    "prefix",
                    "prefix-extended",
                    "12345",
                    "2345",
                ),
            )
        }

        val seeds = listOf(
            0L,
            1L,
            -1L,
            42L,
            -987_654_321_123_456L,
            Long.MAX_VALUE,
            Long.MIN_VALUE,
        )
        val limits = listOf(0, 1, 8, 24, 64, corpus.size, corpus.size + 10)

        for (seed in seeds) {
            for (limit in limits) {
                assertEquals(
                    "Sample diverged for seed=$seed limit=$limit",
                    referenceDeterministicSample(corpus, limit, seed),
                    reader.deterministicSample(corpus, limit, seed),
                )
            }
        }
    }

    @Test
    fun `readInput and readTargetedCandidates use readTransactionRunner without touching write transactionRunner`() = runTest {
        val server = ServerId("srv-reco")
        val claim = RecommendationClaim(
            serverId = server,
            folderKey = "all",
            day = 20_209L,
            token = "tok-1",
            revision = 3L,
            catalogEpoch = 1L,
        )
        val dao = Proxy.newProxyInstance(
            DailyRecommendationDao::class.java.classLoader,
            arrayOf(DailyRecommendationDao::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "source" -> DailyRecommendationSourceEntity(
                    serverId = server.value,
                    kind = DailyRecommendationSourceEntity.REMOTE,
                    lifecycleToken = "tok-1",
                    state = DailyRecommendationSourceEntity.ACTIVE,
                )
                "scope" -> DailyRecommendationScopeStateEntity(
                    serverId = server.value,
                    folderKey = "all",
                    lastAccessAtMs = 1_000L,
                    algorithmVersion = 1,
                    requestSeq = 3L,
                    catalogEpoch = 1L,
                )
                "artistRowIdRange", "genreRowIdRange" -> RowIdRange(minRowId = null, maxRowId = null)
                else -> emptyList<Any>()
            }
        } as DailyRecommendationDao
        val songDao = Proxy.newProxyInstance(
            SongDao::class.java.classLoader,
            arrayOf(SongDao::class.java),
        ) { _, method, _ -> error("Unexpected SongDao call: ${method.name}") } as SongDao

        var writeTxCount = 0
        var readTxCount = 0
        val store = DailyRecommendationStore(
            dao = dao,
            songDao = songDao,
            transactionRunner = { block ->
                writeTxCount += 1
                block()
            },
            invalidationFlow = { flowOf(Unit) },
            readTransactionRunner = { block ->
                readTxCount += 1
                block()
            },
        )

        store.readInput(claim = claim, folderId = null, enabledRootIds = emptyList(), nowMs = 1_700_000_000_000L)
        assertEquals(0, writeTxCount)
        assertEquals(1, readTxCount)

        store.readTargetedCandidates(
            claim = claim,
            folderId = null,
            enabledRootIds = emptyList(),
            requests = listOf(
                TargetedWindowRequest(
                    kind = TargetedWindowRequest.Kind.ARTIST,
                    key = "id:art-1",
                    windowStarts = listOf(0.0),
                    windowSize = 8,
                ),
            ),
        )
        assertEquals(0, writeTxCount)
        assertEquals(2, readTxCount)
    }
}
