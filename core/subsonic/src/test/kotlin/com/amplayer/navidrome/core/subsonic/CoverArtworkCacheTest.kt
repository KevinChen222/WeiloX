package com.amplayer.navidrome.core.subsonic

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.subsonic.network.SubsonicRequestBudget
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Request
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

class CoverArtworkCacheTest {
    @get:Rule val folder = TemporaryFolder()

    private val detail = CoverArtworkKey(ServerId("server-a"), "album-art", CoverArtworkCache.DETAIL_SIZE_PX)
    private val png = Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+X2RgAAAAASUVORK5CYII=",
    )

    @Test
    fun `detail consumers coalesce and a fresh instance reads shared disk without resolving a new salt`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(image().setBodyDelay(300, TimeUnit.MILLISECONDS))
            val urlProvider = TestUrls(server)
            val diskDir = folder.newFolder()
            val cache = CoverArtworkCache(CoverArtworkDiskStore(diskDir) { 1_000_000L })
            val client = OkHttpClient()
            val coil = async(start = CoroutineStart.UNDISPATCHED) {
                cache.load(detail, client, urlProvider, readLegacy = { null })
            }
            val notification = async(start = CoroutineStart.UNDISPATCHED) { cache.load(detail, client, urlProvider) }
            assertArrayEquals(png, coil.await()?.bytes)
            assertArrayEquals(png, notification.await()?.bytes)
            val request = withContext(Dispatchers.IO) { server.takeRequest(5, TimeUnit.SECONDS) }
            assertEquals("640", request?.requestUrl?.queryParameter("size"))
            assertEquals("1", request?.requestUrl?.queryParameter("s"))

            val restarted = CoverArtworkCache(CoverArtworkDiskStore(diskDir) { 1_000_000L })
            val offline = restarted.load(detail, client, urlProvider, allowNetwork = false)
            assertTrue(offline?.fromDisk == true)
            assertArrayEquals(png, offline?.bytes)
            val ambient = restarted.load(detail.copy(sizePx = 64), client, urlProvider, cachedSizes = listOf(240, 400, 640))
            assertTrue(ambient?.fromDisk == true)
            assertEquals(1, urlProvider.resolutions.get())
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun `legacy coil hit promotes bytes for the notification consumer`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val urls = TestUrls(server)
            val cache = newCache()
            val client = OkHttpClient()
            assertTrue(cache.load(detail, client, urls, readLegacy = { png })?.fromDisk == true)
            assertArrayEquals(png, cache.load(detail, client, urls)?.bytes)
            assertEquals(0, urls.resolutions.get())
        }
    }

    @Test
    fun `last waiter cancels the call during body read and cancellation does not impose cooldown`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(image().throttleBody(1, 1, TimeUnit.SECONDS))
            server.enqueue(image())
            val started = CompletableDeferred<Call>()
            val cancelled = CompletableDeferred<Call>()
            val client = OkHttpClient.Builder().eventListener(object : EventListener() {
                override fun responseBodyStart(call: Call) { started.complete(call) }
                override fun canceled(call: Call) { cancelled.complete(call) }
            }).build()
            val urls = TestUrls(server)
            val cache = newCache()
            val coil = async(start = CoroutineStart.UNDISPATCHED) { cache.load(detail, client, urls) }
            val notification = async(start = CoroutineStart.UNDISPATCHED) { cache.load(detail, client, urls) }
            val call = withTimeout(5_000) { started.await() }
            coil.cancelAndJoin()
            assertFalse(call.isCanceled())
            notification.cancelAndJoin()
            assertEquals(call, withTimeout(5_000) { cancelled.await() })
            assertArrayEquals(png, withTimeout(5_000) { cache.load(detail, client, urls) }?.bytes)
            assertEquals(2, server.requestCount)
        }
    }

    @Test
    fun `cover waiting for network budget does not start an OkHttp dispatcher call`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            repeat(3) { server.enqueue(image()) }
            val coverStarted = CompletableDeferred<Unit>()
            val client = OkHttpClient.Builder()
                .addInterceptor(SubsonicRequestBudget())
                .eventListener(object : EventListener() {
                    override fun callStart(call: Call) {
                        if (call.request().url.encodedPath.endsWith("getCoverArt")) coverStarted.complete(Unit)
                    }
                })
                .build()
            val occupied = withContext(Dispatchers.IO) {
                List(3) { client.newCall(Request.Builder().url(server.url("/rest/getAlbum")).build()).execute() }
            }
            try {
                val urls = TestUrls(server)
                val cache = newCache()
                val waiting = async { cache.load(detail, client, urls) }
                withTimeout(5_000) { while (urls.resolutions.get() == 0) delay(10) }
                assertNull(withTimeoutOrNull(250) { coverStarted.await() })
                assertEquals(0, client.dispatcher.runningCallsCount())
                assertEquals(0, client.dispatcher.queuedCallsCount())
                waiting.cancelAndJoin()
            } finally {
                occupied.forEach { it.close() }
            }
            assertFalse(coverStarted.isCompleted)
            assertEquals(3, server.requestCount)
        }
    }

    @Test
    fun `permanent error cooldown expires and is scoped by server cover and size`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setResponseCode(404))
            server.enqueue(image())
            server.enqueue(image())
            server.enqueue(image())
            var now = 0L
            val cache = newCache { now }
            val client = OkHttpClient()
            val urls = TestUrls(server)
            assertNull(cache.load(detail, client, urls))
            now += CoverArtworkCache.PERMANENT_COOLDOWN_MS - 1
            assertNull(cache.load(detail, client, urls))
            assertNotNull(cache.load(detail.copy(serverId = ServerId("server-b")), client, urls))
            assertNotNull(cache.load(detail.copy(sizePx = 240), client, urls))
            assertEquals(3, server.requestCount)
            now++
            assertNotNull(cache.load(detail, client, urls))
            assertEquals(4, server.requestCount)
        }
    }

    @Test
    fun `transient failures back off with jitter and honor Retry-After`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setResponseCode(503))
            server.enqueue(MockResponse().setResponseCode(503).setHeader("Retry-After", "5"))
            server.enqueue(image())
            var now = 0L
            val cache = CoverArtworkCache(CoverArtworkDiskStore(folder.newFolder()) { 1_000_000L }, { now }) { 100 }
            val client = OkHttpClient()
            val urls = TestUrls(server)
            assertNull(cache.load(detail, client, urls))
            now = 1_099
            assertNull(cache.load(detail, client, urls))
            assertEquals(1, server.requestCount)
            now = 1_100
            assertNull(cache.load(detail, client, urls))
            now = 6_099
            assertNull(cache.load(detail, client, urls))
            assertEquals(2, server.requestCount)
            now = 6_100
            assertNotNull(cache.load(detail, client, urls))
            assertEquals(3, server.requestCount)
        }
    }

    @Test
    fun `error payload and oversized body are rejected without creating a disk hit`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setBody("{\"subsonic-response\":{\"status\":\"failed\"}}"))
            server.enqueue(MockResponse().setChunkedBody(Buffer().write(ByteArray(CoverArtworkCache.MAX_RESPONSE_BYTES + 1)), 8192))
            val cache = newCache()
            val client = OkHttpClient()
            val urls = TestUrls(server)
            val thumbnail = detail.copy(sizePx = 240)
            assertNull(cache.load(detail, client, urls))
            assertNull(cache.load(thumbnail, client, urls))
            assertNull(cache.load(detail, client, urls, allowNetwork = false))
            assertNull(cache.load(thumbnail, client, urls, allowNetwork = false))
            assertEquals(2, server.requestCount)
        }
    }

    @Test
    fun `disk storage evicts old entries and discards truncated files`() {
        val directory = folder.newFolder()
        val other = detail.copy(coverArtId = "other")
        val disk = CoverArtworkDiskStore(directory) { png.size.toLong() }
        disk.write(detail, png)
        val first = directory.listFiles()!!.single()
        Files.setLastModifiedTime(first.toPath(), java.nio.file.attribute.FileTime.fromMillis(1_000L))
        disk.write(other, png)
        assertNull(disk.read(detail))
        assertArrayEquals(png, disk.read(other))
        directory.listFiles()!!.single().writeBytes(byteArrayOf())
        assertNull(disk.read(other))
        assertEquals(0L, disk.usedBytes())
    }

    private fun newCache(nowMs: () -> Long = { 0L }) =
        CoverArtworkCache(CoverArtworkDiskStore(folder.newFolder()) { 1_000_000L }, nowMs) { 0L }

    private fun image() = MockResponse().setHeader("Content-Type", "image/png").setBody(Buffer().write(png))

    private class TestUrls(private val server: MockWebServer) : CoverArtUrlProvider {
        val resolutions = AtomicInteger()

        override suspend fun buildCoverArtUrl(serverId: ServerId, coverArtId: String, sizePx: Int?): String =
            server.url("/rest/getCoverArt").newBuilder()
                .addQueryParameter("id", coverArtId)
                .addQueryParameter("size", sizePx.toString())
                .addQueryParameter("s", resolutions.incrementAndGet().toString())
                .build().toString()

        override suspend fun buildStreamUrl(
            serverId: ServerId,
            songId: String,
            transcodeProfile: TranscodeProfile,
            timeOffsetSec: Int?,
            estimateContentLength: Boolean,
        ): String? = null
    }
}
