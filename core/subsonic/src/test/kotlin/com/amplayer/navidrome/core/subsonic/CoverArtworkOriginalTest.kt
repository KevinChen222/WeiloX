package com.amplayer.navidrome.core.subsonic

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.TranscodeProfile
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CoverArtworkOriginalTest {
    @get:Rule val folder = TemporaryFolder()

    private val serverId = ServerId("server-a")
    private val detail = CoverArtworkKey(serverId, "album-art", 640)
    private val original = CoverArtworkKey.original(serverId, detail.coverArtId)
    private val album = CoverArtworkAlbum("album-a", "Record", "Artist")
    private val tags = album.copy(albumId = null)
    private val thumbnailBytes = byteArrayOf(1, 2, 3)
    private val originalBytes = byteArrayOf(4, 5, 6)
    private val client = OkHttpClient.Builder().callTimeout(5, TimeUnit.SECONDS).build()

    @Test
    fun `original cache is exact and legacy thumbnail keys and album aliases still work`() = runBlocking {
        MockWebServer().use { server ->
            val urls = TestUrls(server)
            val directory = folder.newFolder()
            val disk = CoverArtworkDiskStore(directory) { 1_000_000L }
            val cache = CoverArtworkCache(disk)
            // Pre-existing thumbnail file for `8:server-a:album-art:640`, before this key change.
            directory.resolve("00d4cc68c8fbe01b095a0e98703079f4932dedeec8c193a7fd58bd523c662309")
                .writeBytes(thumbnailBytes)
            assertEquals("cover:server-a:album-art:640", detail.stableCacheKey)
            assertEquals("cover:server-a:album-art:original", original.stableCacheKey)
            assertArrayEquals(thumbnailBytes, cache.load(detail, client, urls, allowNetwork = false, album = album)?.bytes)
            assertNull(
                cache.load(
                    original, client, urls, cachedSizes = listOf(640), allowNetwork = false, album = tags,
                    readLegacy = { error("Original must skip legacy bytes") },
                ),
            )
            assertNull(cache.load(detail.copy(sizePx = 0), client, urls, readLegacy = { thumbnailBytes }))

            server.enqueue(image(originalBytes))
            assertArrayEquals(originalBytes, cache.load(original, client, urls, album = album)?.bytes)
            assertTrue(cache.load(original, client, urls, allowNetwork = false)?.fromMemory == true)
            assertEquals(listOf("id"), server.takeRequest(2, TimeUnit.SECONDS)?.requestUrl?.queryParameterNames?.toList())

            val otherOriginal = CoverArtworkKey.original(serverId, "other-cover")
            val otherAlbum = CoverArtworkAlbum("album-b", "Other record", "Other artist")
            server.enqueue(image(originalBytes))
            assertArrayEquals(originalBytes, cache.load(otherOriginal, client, urls, album = otherAlbum)?.bytes)
            val resized = CoverArtworkKey(serverId, otherOriginal.coverArtId, 3072)
            assertNull(cache.load(resized, client, urls, allowNetwork = false, album = otherAlbum))
            val restarted = CoverArtworkCache(CoverArtworkDiskStore(directory) { 1_000_000L })
            assertNull(restarted.load(resized, client, urls, allowNetwork = false, album = otherAlbum))
            assertNull(
                restarted.load(otherOriginal.copy(coverArtId = "peer"), client, urls, allowNetwork = false, album = otherAlbum),
            )
            val fromDisk = restarted.load(original, client, urls, allowNetwork = false)
            assertTrue(fromDisk?.fromDisk == true)
            assertArrayEquals(originalBytes, fromDisk?.bytes)
            assertArrayEquals(
                thumbnailBytes,
                restarted.load(detail.copy(coverArtId = "track-art"), client, urls, allowNetwork = false, album = tags)?.bytes,
            )
            assertEquals(2, server.requestCount)
        }
    }

    @Test
    fun `original flights coalesce only on exact key while same album thumbnails run independently`() = runBlocking {
        MockWebServer().use { server ->
            val gate = CountDownLatch(1)
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    if (!gate.await(5, TimeUnit.SECONDS)) return MockResponse().setResponseCode(503)
                    return image(if (request.requestUrl?.queryParameter("size") == null) originalBytes else thumbnailBytes)
                }
            }
            val urls = TestUrls(server)
            val cache = CoverArtworkCache(disk = null)
            val peerKey = original.copy(coverArtId = "peer")
            val sized = async(start = CoroutineStart.UNDISPATCHED) { cache.load(detail, client, urls, album = album) }
            val full = async(start = CoroutineStart.UNDISPATCHED) { cache.load(original, client, urls, album = album) }
            val same = async(start = CoroutineStart.UNDISPATCHED) { cache.load(original, client, urls, album = tags) }
            val peer = async(start = CoroutineStart.UNDISPATCHED) { cache.load(peerKey, client, urls, album = album) }
            try {
                val requests = List(3) { server.takeRequest(2, TimeUnit.SECONDS)?.requestUrl }
                assertEquals(
                    setOf("album-art" to "640", "album-art" to null, "peer" to null),
                    requests.map { it?.queryParameter("id") to it?.queryParameter("size") }.toSet(),
                )
            } finally {
                gate.countDown()
            }
            assertArrayEquals(thumbnailBytes, sized.await()?.bytes)
            val fetched = full.await()
            assertArrayEquals(originalBytes, fetched?.bytes)
            assertTrue(fetched === same.await())
            assertArrayEquals(originalBytes, peer.await()?.bytes)
            assertEquals(3, server.requestCount)
        }
    }

    @Test
    fun `original failure cooldown leaves the same cover thumbnail available`() = runBlocking {
        MockWebServer().use { server ->
            val urls = TestUrls(server)
            val cache = CoverArtworkCache(disk = null, nowMs = { 0L })
            server.enqueue(MockResponse().setResponseCode(404))
            server.enqueue(image(thumbnailBytes))
            assertNull(cache.load(original, client, urls, album = album))
            assertArrayEquals(thumbnailBytes, cache.load(detail, client, urls, album = album)?.bytes)
            assertNull(cache.load(original, client, urls, album = album))
            assertEquals(2, server.requestCount)
        }
    }

    @Test
    fun `conditional refresh keeps original and thumbnail validators and payloads separate`() = runBlocking {
        MockWebServer().use { server ->
            val fullUpdates = AtomicInteger()
            val sizedUpdates = AtomicInteger()
            val freshOriginal = originalBytes + 7.toByte()
            val gate = CountDownLatch(1)
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    if (!gate.await(5, TimeUnit.SECONDS)) return MockResponse().setResponseCode(503)
                    return if (request.requestUrl?.queryParameter("size") == null) {
                        image(freshOriginal).setHeader("ETag", "\"full-v2\"")
                    } else {
                        MockResponse().setResponseCode(304)
                    }
                }
            }
            val urls = TestUrls(server)
            val disk = CoverArtworkDiskStore(folder.newFolder()) { 1_000_000L }
            disk.write(original, originalBytes, validatedAtEpochMs = 1L, etag = "\"full-v1\"")
            disk.write(detail, thumbnailBytes, validatedAtEpochMs = 1L, etag = "\"sized-v1\"")
            val cache = CoverArtworkCache(disk, wallClockMs = { 1_000L }, ttlMsProvider = { 10L })
            try {
                val full = cache.load(
                    original, client, urls, cachedSizes = listOf(640), album = album,
                    onRevalidatedUpdated = { fullUpdates.incrementAndGet() },
                )
                val sized = cache.load(
                    detail, client, urls, album = album, onRevalidatedUpdated = { sizedUpdates.incrementAndGet() },
                )
                assertArrayEquals(originalBytes, full?.bytes)
                assertArrayEquals(thumbnailBytes, sized?.bytes)
                val requests = List(2) { requireNotNull(server.takeRequest(2, TimeUnit.SECONDS)) }
                    .associate { it.requestUrl?.queryParameter("size") to it.getHeader("If-None-Match") }
                assertEquals(mapOf(null to "\"full-v1\"", "640" to "\"sized-v1\""), requests)
            } finally {
                gate.countDown()
                withTimeout(5_000) { cache.awaitIdleRevalidations() }
            }
            assertEquals(1, fullUpdates.get())
            assertEquals(0, sizedUpdates.get())
            assertEquals(ArtworkValidationMeta(1_000L, "\"full-v2\""), disk.readMeta(original))
            assertEquals(ArtworkValidationMeta(1_000L, "\"sized-v1\""), disk.readMeta(detail))
            assertArrayEquals(freshOriginal, disk.read(original))
            assertArrayEquals(thumbnailBytes, disk.read(detail))
            assertArrayEquals(
                freshOriginal,
                cache.load(original, client, urls, allowNetwork = false, readDisk = false, readMemory = true)?.bytes,
            )
            assertArrayEquals(
                thumbnailBytes,
                cache.load(detail, client, urls, allowNetwork = false, readDisk = false, readMemory = true)?.bytes,
            )
        }
    }

    @Test
    fun `large original refresh persists and evicts smaller stale memory bytes`() = runBlocking {
        val png = ByteArray(CoverArtworkMemoryStore.MAX_BYTES + 1) { 0x55 }
        MockWebServer().use { server ->
            val urls = TestUrls(server)
            val disk = CoverArtworkDiskStore(folder.newFolder()) { 64L * 1024 * 1024 }
            val cache = CoverArtworkCache(disk, wallClockMs = { 1_000L }, ttlMsProvider = { 10L })
            disk.write(original, originalBytes, validatedAtEpochMs = 1L)
            assertTrue(cache.load(original, client, urls, allowNetwork = false)?.fromDisk == true)
            server.enqueue(
                MockResponse().setHeader("Content-Type", "image/png").setChunkedBody(Buffer().write(png), 8192),
            )
            server.enqueue(image(png))
            server.enqueue(
                image(originalBytes).setHeader("Content-Length", CoverArtworkCache.MAX_ORIGINAL_RESPONSE_BYTES + 1),
            )

            val stale = cache.load(original, client, urls)
            assertTrue(stale?.fromMemory == true)
            assertArrayEquals(originalBytes, stale?.bytes)
            withTimeout(5_000) { cache.awaitIdleRevalidations() }
            assertNull(cache.load(original, client, urls, allowNetwork = false, readDisk = false, readMemory = true))
            val refreshed = cache.load(original, client, urls, allowNetwork = false)
            assertTrue(refreshed?.fromDisk == true)
            assertArrayEquals(png, refreshed?.bytes)
            assertNull(cache.load(detail, client, urls))
            assertNull(disk.read(detail))
            val oversized = original.copy(coverArtId = "oversized")
            assertNull(cache.load(oversized, client, urls))
            assertNull(disk.read(oversized))

            disk.trim(png.size.toLong())
            assertEquals(0L, disk.usedBytes())
        }
    }

    private fun image(bytes: ByteArray) =
        MockResponse().setHeader("Content-Type", "image/png").setBody(Buffer().write(bytes))

    private class TestUrls(private val server: MockWebServer) : CoverArtUrlProvider {
        override suspend fun buildCoverArtUrl(serverId: ServerId, coverArtId: String, sizePx: Int?): String =
            server.url("/rest/getCoverArt").newBuilder()
                .addQueryParameter("id", coverArtId)
                .apply { if (sizePx != null) addQueryParameter("size", sizePx.toString()) }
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
