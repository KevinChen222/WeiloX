package com.amplayer.navidrome.core.network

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
    fun `CoverArtworkMemoryStore halves on RUNNING_LOW, UI_HIDDEN, and BACKGROUND and clears on RUNNING_CRITICAL, MODERATE, and COMPLETE`() {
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

        // UI_HIDDEN (20) trims to half capacity (keeps hot MRU covers warm across lock/app-switch)
        store.trimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        assertEquals(CoverArtworkMemoryStore.MAX_ENTRIES / 2, store.entryCount())
        assertEquals(16 * 1024, store.usedBytes())
        assertNotNull("MRU entry cov-1 must survive UI_HIDDEN trim", store.read(CoverArtworkKey(serverId, "cov-1", 300)))
        assertNull("LRU entry cov-2 must be evicted on UI_HIDDEN", store.read(CoverArtworkKey(serverId, "cov-2", 300)))

        // Re-populate above half and verify RUNNING_LOW (10) & BACKGROUND (40) also halve cleanly
        for (i in 25..32) {
            store.put(
                key = CoverArtworkKey(serverId, "cov-$i", 300),
                album = null,
                artwork = EncodedCoverArtwork(ByteArray(1024) { i.toByte() }, "image/png", fromDisk = false),
            )
        }
        assertEquals(24, store.entryCount())
        store.trimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        assertEquals(CoverArtworkMemoryStore.MAX_ENTRIES / 2, store.entryCount())
        assertNotNull("MRU entry cov-32 must survive RUNNING_LOW", store.read(CoverArtworkKey(serverId, "cov-32", 300)))

        for (i in 33..40) {
            store.put(
                key = CoverArtworkKey(serverId, "cov-$i", 300),
                album = null,
                artwork = EncodedCoverArtwork(ByteArray(1024) { i.toByte() }, "image/png", fromDisk = false),
            )
        }
        assertEquals(24, store.entryCount())
        store.trimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        assertEquals(CoverArtworkMemoryStore.MAX_ENTRIES / 2, store.entryCount())
        assertNotNull("MRU entry cov-40 must survive BACKGROUND", store.read(CoverArtworkKey(serverId, "cov-40", 300)))

        // RUNNING_CRITICAL (15), MODERATE (60), and COMPLETE (80) clear 100% of in-memory bytes
        store.trimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
        assertEquals(0, store.entryCount())
        assertEquals(0, store.usedBytes())

        store.put(
            key = CoverArtworkKey(serverId, "cov-mod", 300),
            album = null,
            artwork = EncodedCoverArtwork(pngBytes, "image/png", fromDisk = false),
        )
        store.trimMemory(ComponentCallbacks2.TRIM_MEMORY_MODERATE)
        assertEquals(0, store.entryCount())
        assertEquals(0, store.usedBytes())

        store.put(
            key = CoverArtworkKey(serverId, "cov-complete", 300),
            album = null,
            artwork = EncodedCoverArtwork(pngBytes, "image/png", fromDisk = false),
        )
        store.trimMemory(ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
        assertEquals(0, store.entryCount())
        assertEquals(0, store.usedBytes())
    }

    @Suppress("DEPRECATION")
    @Test
    fun `CoverArtworkCache keeps hot RAM warm on UI_HIDDEN and clears RAM on MODERATE while keeping disk warm`() =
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

                // UI_HIDDEN retains hot entries under half capacity so unlock/return avoids disk I/O
                cache.trimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
                assertEquals(1, cache.memoryEntryCountForTest())
                val afterUiHidden = cache.load(key, client, urlProvider)
                assertNotNull(afterUiHidden)
                assertTrue(afterUiHidden!!.fromMemory)
                assertEquals(1, networkHits.get())

                // MODERATE clears RAM bytes completely while disk stays warm with 0 network calls
                cache.trimMemory(ComponentCallbacks2.TRIM_MEMORY_MODERATE)
                assertEquals(0, cache.memoryEntryCountForTest())
                assertEquals(0, cache.memoryBytesForTest())
                assertTrue(cache.diskUsedBytes() > 0L)

                val afterModerate = cache.load(key, client, urlProvider)
                assertNotNull(afterModerate)
                assertTrue(afterModerate!!.fromDisk)
                assertFalse(afterModerate.fromMemory)
                assertArrayEquals(pngBytes, afterModerate.bytes)
                assertEquals(1, networkHits.get())
                cache.close()
            }
        }
}
