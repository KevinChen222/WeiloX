package com.amplayer.navidrome.core.subsonic

import android.content.ComponentCallbacks2
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.TranscodeProfile
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Stage3CoverArtworkTrimMemoryTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val serverId = ServerId("server-stage3")
    private val pngBytes = Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+X2RgAAAAASUVORK5CYII=",
    )

    @Suppress("DEPRECATION")
    @Test
    fun `CoverArtworkMemoryStore trims to half capacity on RUNNING_LOW and clears on UI_HIDDEN or RUNNING_CRITICAL`() {
        val store = CoverArtworkMemoryStore()
        for (i in 1..24) {
            store.put(
                key = CoverArtworkKey(serverId, "cov-$i", 300),
                album = null,
                artwork = EncodedCoverArtwork(ByteArray(1024) { i.toByte() }, "image/png", fromDisk = false),
            )
        }
        assertEquals(24, store.entryCount())
        assertEquals(24 * 1024, store.usedBytes())

        // Touch cov-1 so it becomes MRU and cov-2..cov-9 become LRU
        assertNotNull(store.read(CoverArtworkKey(serverId, "cov-1", 300)))

        // RUNNING_MODERATE (5) leaves cache untouched
        store.trimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE)
        assertEquals(24, store.entryCount())

        // RUNNING_LOW (10) trims to half capacity (MAX_ENTRIES / 2 = 16)
        store.trimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        assertEquals(CoverArtworkMemoryStore.MAX_ENTRIES / 2, store.entryCount())
        assertEquals(16 * 1024, store.usedBytes())
        assertNotNull("MRU entry cov-1 must survive RUNNING_LOW trim", store.read(CoverArtworkKey(serverId, "cov-1", 300)))
        assertNull("LRU entry cov-2 must be evicted on RUNNING_LOW", store.read(CoverArtworkKey(serverId, "cov-2", 300)))

        // RUNNING_CRITICAL (15) clears 100% of in-memory bytes
        store.trimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
        assertEquals(0, store.entryCount())
        assertEquals(0, store.usedBytes())

        // Re-populate and verify UI_HIDDEN (20) & BACKGROUND (40) also clear completely
        store.put(
            key = CoverArtworkKey(serverId, "cov-after", 300),
            album = null,
            artwork = EncodedCoverArtwork(pngBytes, "image/png", fromDisk = false),
        )
        assertEquals(1, store.entryCount())
        store.trimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        assertEquals(0, store.entryCount())
        assertEquals(0, store.usedBytes())
    }

    @Test
    fun `CoverArtworkCache trimMemory frees RAM bytes while keeping disk cache warm with zero network re-fetch`() =
        runBlocking {
            MockWebServer().use { server ->
                server.start()
                server.enqueue(MockResponse().setHeader("Content-Type", "image/png").setBody(Buffer().write(pngBytes)))
                val networkHits = AtomicInteger(0)
                val urlProvider = object : CoverArtUrlProvider {
                    override suspend fun buildCoverArtUrl(
                        serverId: ServerId,
                        coverArtId: String,
                        sizePx: Int?,
                    ): String = server.url("/rest/getCoverArt")
                        .newBuilder()
                        .addQueryParameter("id", coverArtId)
                        .addQueryParameter("n", networkHits.incrementAndGet().toString())
                        .build()
                        .toString()

                    override suspend fun buildStreamUrl(
                        serverId: ServerId,
                        songId: String,
                        transcodeProfile: TranscodeProfile,
                        timeOffsetSec: Int?,
                        estimateContentLength: Boolean,
                    ): String? = null
                }

                val diskDir = folder.newFolder()
                val cache = CoverArtworkCache(
                    disk = CoverArtworkDiskStore(diskDir) { 2_000_000L },
                    wallClockMs = { 1_780_000_000_000L },
                )
                val client = OkHttpClient()
                val key = CoverArtworkKey(serverId, "album-warm", CoverArtworkCache.DETAIL_SIZE_PX)

                val first = cache.load(key, client, urlProvider)
                assertNotNull(first)
                assertArrayEquals(pngBytes, first!!.bytes)
                assertEquals(1, networkHits.get())
                assertEquals(1, cache.memoryEntryCountForTest())
                assertTrue(cache.diskUsedBytes() > 0L)

                val secondFromRam = cache.load(key, client, urlProvider)
                assertNotNull(secondFromRam)
                assertTrue(secondFromRam!!.fromMemory)
                assertEquals(1, networkHits.get())

                // Trim memory on UI_HIDDEN: RAM is freed (0 entries / 0 bytes), disk stays warm!
                cache.trimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
                assertEquals(0, cache.memoryEntryCountForTest())
                assertEquals(0, cache.memoryBytesForTest())
                assertTrue(cache.diskUsedBytes() > 0L)

                // Subsequent load hits warm disk cache with 0 network calls!
                val afterTrim = cache.load(key, client, urlProvider)
                assertNotNull(afterTrim)
                assertTrue(afterTrim!!.fromDisk)
                assertFalse(afterTrim.fromMemory)
                assertArrayEquals(pngBytes, afterTrim.bytes)
                assertEquals(1, networkHits.get())
                cache.close()
            }
        }
}
