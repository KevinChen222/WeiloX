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
    private val album = CoverArtworkAlbum(albumId = "album-a", albumTitle = "Record", albumArtist = "Artist")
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
            assertTrue(ambient?.fromMemory == true)
            assertArrayEquals(png, ambient?.bytes)
            assertEquals(1, urlProvider.resolutions.get())
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun `album index promotes quality and survives restart without changing the exact keys`() = runBlocking {
        MockWebServer().use { server ->
            val urls = TestUrls(server)
            val client = OkHttpClient()
            val directory = folder.newFolder()
            val cache = CoverArtworkCache(CoverArtworkDiskStore(directory) { 1_000_000L })
            val thumbnail = detail.copy(coverArtId = "track-art", sizePx = 240)
            val grid = detail.copy(coverArtId = "grid-art", sizePx = 400)
            server.enqueue(image())
            server.enqueue(image())
            assertNotNull(cache.load(thumbnail, client, urls, album = album))
            assertNull(cache.load(detail, client, urls, allowNetwork = false, album = album))
            assertNotNull(cache.load(detail, client, urls, album = album))

            val restarted = CoverArtworkCache(CoverArtworkDiskStore(directory) { 1_000_000L })
            assertTrue(restarted.load(grid, client, urls, allowNetwork = false, album = album)?.fromDisk == true)
            assertNotNull(restarted.load(detail, client, urls, allowNetwork = false))
            assertNotNull(restarted.load(thumbnail, client, urls, allowNetwork = false))
            assertNull(restarted.load(grid, client, urls, allowNetwork = false))
            assertEquals("cover:server-a:album-art:640", detail.stableCacheKey)
            assertEquals("240", server.takeRequest(1, TimeUnit.SECONDS)?.requestUrl?.queryParameter("size"))
            assertEquals("640", server.takeRequest(1, TimeUnit.SECONDS)?.requestUrl?.queryParameter("size"))
            assertEquals(2, urls.resolutions.get())
        }
    }

    @Test
    fun `album flight shares detail across cover IDs and sizes with independent cancellation`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(image().setBodyDelay(300, TimeUnit.MILLISECONDS))
            server.enqueue(image())
            val urls = TestUrls(server)
            val cache = newCache()
            val client = OkHttpClient()
            val high = async(start = CoroutineStart.UNDISPATCHED) { cache.load(detail, client, urls, album = album) }
            val peer = async(start = CoroutineStart.UNDISPATCHED) {
                cache.load(detail.copy(coverArtId = "another-detail"), client, urls, album = album)
            }
            val grid = async(start = CoroutineStart.UNDISPATCHED) {
                cache.load(detail.copy(coverArtId = "grid-art", sizePx = 400), client, urls, album = album)
            }
            high.cancelAndJoin()
            val peerArtwork = withTimeout(5_000) { peer.await() }
            assertArrayEquals(png, peerArtwork?.bytes)
            assertTrue(peerArtwork === withTimeout(5_000) { grid.await() })
            assertEquals(1, server.requestCount)
            assertEquals("640", server.takeRequest(1, TimeUnit.SECONDS)?.requestUrl?.queryParameter("size"))
        }
    }

    @Test
    fun `a failed album flight does not poison another cover ID`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(404).setHeadersDelay(300, TimeUnit.MILLISECONDS))
            server.enqueue(image())
            val urls = TestUrls(server)
            val cache = newCache()
            val client = OkHttpClient()
            val missing = async(start = CoroutineStart.UNDISPATCHED) {
                cache.load(detail, client, urls, album = album)
            }
            val valid = async(start = CoroutineStart.UNDISPATCHED) {
                cache.load(detail.copy(coverArtId = "valid"), client, urls, album = album)
            }
            assertNull(withTimeout(5_000) { missing.await() })
            assertArrayEquals(png, withTimeout(5_000) { valid.await() }?.bytes)
            assertEquals(2, server.requestCount)
        }
    }

    @Test
    fun `album tags share only normalized complete artist and title on the same remote server`() = runBlocking {
        MockWebServer().use { server ->
            val urls = TestUrls(server)
            val cache = newCache()
            val client = OkHttpClient()
            val tags = CoverArtworkAlbum(albumTitle = "  Ｌive\u00a0 Set  ", albumArtist = " THE\tBAND ")
            assertNotNull(cache.load(detail, client, urls, readLegacy = { png }, album = tags))
            val alternate = detail.copy(coverArtId = "another-cover")
            val normalized = CoverArtworkAlbum(albumTitle = "live set", albumArtist = "the band")
            assertArrayEquals(png, cache.load(alternate, client, urls, allowNetwork = false, album = normalized)?.bytes)
            assertNull(cache.load(alternate, client, urls, allowNetwork = false, album = normalized.copy(albumArtist = "Other")))
            assertNull(cache.load(alternate, client, urls, allowNetwork = false, album = normalized.copy(albumId = "explicit")))
            assertNull(cache.load(alternate.copy(serverId = ServerId("server-b")), client, urls, allowNetwork = false, album = normalized))

            val loose = CoverArtworkAlbum(albumTitle = "Unknown Album", albumArtist = "the band")
            assertNotNull(cache.load(detail.copy(coverArtId = "loose-1"), client, urls, readLegacy = { png }, album = loose))
            assertNull(cache.load(detail.copy(coverArtId = "loose-2"), client, urls, allowNetwork = false, album = loose))
            assertNull(cache.load(detail.copy(serverId = ServerId("local:folder")), client, urls, readLegacy = { png }, album = tags))
            assertNull(cache.load(detail.copy(coverArtId = "local-art:img:content://cover"), client, urls, album = tags))
            assertEquals(0, urls.resolutions.get())
        }
    }

    @Test
    fun `existing exact disk hit indexes album for tagged requests with the same explicit ID`() = runBlocking {
        MockWebServer().use { server ->
            val urls = TestUrls(server)
            val directory = folder.newFolder()
            val cache = CoverArtworkCache(CoverArtworkDiskStore(directory) { 1_000_000L })
            val client = OkHttpClient()
            // File name derived by the pre-album cache from `8:server-a:album-art:640`.
            directory.resolve("00d4cc68c8fbe01b095a0e98703079f4932dedeec8c193a7fd58bd523c662309").writeBytes(png)
            assertNotNull(cache.load(detail, client, urls, allowNetwork = false))
            assertNotNull(cache.load(detail, client, urls, allowNetwork = false, album = album))
            val alternate = detail.copy(coverArtId = "track-art")
            assertNotNull(cache.load(alternate, client, urls, allowNetwork = false, album = album.copy(albumTitle = "Other Title")))
            assertNull(cache.load(alternate, client, urls, allowNetwork = false, album = album.copy(albumId = "different")))
            assertEquals(0, urls.resolutions.get())
        }
    }

    @Test
    fun `album bytes are reused without disk and respect independent memory policy`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(image())
            val urls = TestUrls(server)
            val client = OkHttpClient()
            val cache = CoverArtworkCache(disk = null)
            assertNotNull(cache.load(detail, client, urls, album = album, readDisk = false, writeDisk = false, writeMemory = true))
            val grid = detail.copy(coverArtId = "grid", sizePx = 400)
            val hot = cache.load(grid, client, urls, album = album, readDisk = false, readMemory = true, allowNetwork = false)
            assertArrayEquals(png, hot?.bytes)
            assertTrue(hot?.fromMemory == true)
            assertFalse(hot?.fromDisk == true)
            assertNull(cache.load(grid, client, urls, album = album, readDisk = false, allowNetwork = false))
            assertEquals(1, urls.resolutions.get())
        }
    }

    @Test
    fun `disk album hits warm memory and only explicit clear invalidates hot bytes`() = runBlocking {
        MockWebServer().use { server ->
            val urls = TestUrls(server)
            val client = OkHttpClient()
            val directory = folder.newFolder()
            val store = CoverArtworkDiskStore(directory) { 1_000_000L }
            store.write(detail, png, album.keyFor(detail.serverId))
            val cache = CoverArtworkCache(store)
            val grid = detail.copy(coverArtId = "grid", sizePx = 400)
            val diskHit = cache.load(grid, client, urls, album = album, allowNetwork = false)
            assertTrue(diskHit?.fromDisk == true)
            assertTrue(directory.listFiles()!!.single { it.extension.isEmpty() }.delete())
            val differentCover = grid.copy(coverArtId = "track-cover", sizePx = 640)
            assertTrue(cache.load(differentCover, client, urls, album = album, allowNetwork = false)?.fromMemory == true)
            assertNull(cache.load(grid, client, urls, album = album, allowNetwork = false, readMemory = false))
            cache.clearDisk()
            assertNull(cache.load(grid, client, urls, album = album, allowNetwork = false))
            assertEquals(0L, store.usedBytes())
            assertEquals(0, urls.resolutions.get())
        }
    }

    @Test
    fun `clear prevents an earlier flight from warming either cache`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(image().setBodyDelay(250, TimeUnit.MILLISECONDS))
            val urls = TestUrls(server)
            val client = OkHttpClient()
            val store = CoverArtworkDiskStore(folder.newFolder()) { 1_000_000L }
            val cache = CoverArtworkCache(store)
            val pending = async(start = CoroutineStart.UNDISPATCHED) { cache.load(detail, client, urls, album = album) }
            assertNotNull(withContext(Dispatchers.IO) { server.takeRequest(5, TimeUnit.SECONDS) })
            cache.clearDisk()
            assertNotNull(withTimeout(5_000) { pending.await() })
            assertNull(cache.load(detail, client, urls, album = album, allowNetwork = false))
            assertEquals(0L, store.usedBytes())
        }
    }

    @Test
    fun `write disabled prevents promotion into either cache`() = runBlocking {
        MockWebServer().use { server ->
            val urls = TestUrls(server)
            val client = OkHttpClient()
            val cache = newCache()
            assertNotNull(cache.load(detail, client, urls, readLegacy = { png }, album = album, writeDisk = false))
            assertNull(cache.load(detail, client, urls, album = album, allowNetwork = false))
            assertNull(cache.load(detail.copy(coverArtId = "track"), client, urls, album = album, allowNetwork = false))
            assertEquals(0, urls.resolutions.get())
        }
    }

    @Test
    fun `hot store evicts least recently used entries under both limits`() {
        val small = EncodedCoverArtwork(png, "image/png", fromDisk = false)
        val store = CoverArtworkMemoryStore()
        repeat(CoverArtworkMemoryStore.MAX_ENTRIES) { store.put(detail.copy(coverArtId = "$it"), null, small) }
        val newest = detail.copy(coverArtId = "0")
        assertNotNull(store.read(newest))
        store.put(detail, null, small)
        assertNotNull(store.read(newest))
        assertNull(store.read(detail.copy(coverArtId = "1")))

        store.clear()
        val large = EncodedCoverArtwork(ByteArray(CoverArtworkCache.MAX_RESPONSE_BYTES), null, fromDisk = false)
        val second = detail.copy(coverArtId = "second")
        store.put(detail, null, large)
        store.put(second, null, large)
        assertNotNull(store.read(detail))
        store.put(newest, null, small)
        assertNotNull(store.read(detail))
        assertNull(store.read(second))
    }

    @Test
    fun `explicit album ID wins over placeholder title without grouping missing ID tracks`() = runBlocking {
        MockWebServer().use { server ->
            val urls = TestUrls(server)
            val client = OkHttpClient()
            val cache = CoverArtworkCache(disk = null)
            val placeholder = album.copy(albumTitle = "Unknown Album")
            val otherCover = detail.copy(coverArtId = "other")
            assertNotNull(cache.load(detail, client, urls, album = placeholder, readLegacy = { png }))
            assertNotNull(cache.load(otherCover, client, urls, album = placeholder, allowNetwork = false))
            assertNull(cache.load(otherCover, client, urls, album = placeholder.copy(albumId = null), allowNetwork = false))
            assertEquals(0, urls.resolutions.get())
        }
    }

    @Test
    fun `missing ID reuses unique matching album across restart and rejects ambiguous tags`() = runBlocking {
        MockWebServer().use { server ->
            val urls = TestUrls(server)
            val client = OkHttpClient()
            val directory = folder.newFolder()
            fun openCache() = CoverArtworkCache(CoverArtworkDiskStore(directory) { 1_000_000L })
            val cache = openCache()
            val noId = CoverArtworkAlbum(albumTitle = " Ｒecord ", albumArtist = "ARTIST")
            val grid = detail.copy(coverArtId = "grid", sizePx = 400)
            val otherCover = detail.copy(coverArtId = "other")
            assertNotNull(cache.load(grid, client, urls, album = noId, readLegacy = { png }))
            assertNotNull(cache.load(detail, client, urls, album = album, readLegacy = { png }))
            val infer = grid.copy(coverArtId = "no-id")
            assertTrue(cache.load(infer, client, urls, album = noId, allowNetwork = false)?.fromMemory == true)
            val restarted = openCache()
            assertTrue(restarted.load(infer, client, urls, album = noId, allowNetwork = false)?.fromDisk == true)
            assertNull(restarted.load(infer.copy(serverId = ServerId("server-b")), client, urls, album = noId, allowNetwork = false))
            assertNotNull(restarted.load(otherCover, client, urls, album = album.copy(albumId = "album-b"), readLegacy = { png }))
            assertNull(restarted.load(infer, client, urls, album = noId, allowNetwork = false))
            assertNull(restarted.load(infer, client, urls, album = noId, allowNetwork = false, readDisk = false, readMemory = true))
            assertNull(openCache().load(infer, client, urls, album = noId, allowNetwork = false))
            assertNotNull(restarted.load(grid, client, urls, album = noId, allowNetwork = false)) // exact legacy cover
            assertNotNull(restarted.load(infer, client, urls, album = album, allowNetwork = false))
            assertEquals(0, urls.resolutions.get())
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
                val waiting = async { cache.load(detail, client, urls, album = album) }
                withTimeout(5_000) { while (urls.resolutions.get() == 0) delay(10) }
                val grid = async(start = CoroutineStart.UNDISPATCHED) {
                    cache.load(detail.copy(coverArtId = "grid-art", sizePx = 400), client, urls, album = album)
                }
                assertNull(withTimeoutOrNull(250) { coverStarted.await() })
                assertEquals(1, urls.resolutions.get())
                assertEquals(0, client.dispatcher.runningCallsCount())
                assertEquals(0, client.dispatcher.queuedCallsCount())
                waiting.cancelAndJoin()
                grid.cancelAndJoin()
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
            val cache = CoverArtworkCache(
                disk = CoverArtworkDiskStore(folder.newFolder()) { 1_000_000L },
                nowMs = { now },
                jitterMs = { 100L },
            )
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
        val disk = CoverArtworkDiskStore(directory) { png.size.toLong() + 48L }
        disk.write(detail, png)
        val first = directory.listFiles()!!.single { it.extension.isEmpty() }
        Files.setLastModifiedTime(first.toPath(), java.nio.file.attribute.FileTime.fromMillis(1_000L))
        disk.write(other, png)
        assertNull(disk.read(detail))
        assertArrayEquals(png, disk.read(other))
        assertEquals(1, directory.listFiles()!!.count { it.extension == "meta" })
        directory.listFiles()!!.single { it.extension.isEmpty() }.writeBytes(byteArrayOf())
        assertNull(disk.read(other))
        assertEquals(0L, disk.usedBytes())
        assertTrue(directory.listFiles()!!.isEmpty())
    }

    @Test
    fun `album index is bounded on disk and clear removes warm entries`() {
        val directory = folder.newFolder()
        val disk = CoverArtworkDiskStore(directory) { 1_000_000L }
        val albumKey = requireNotNull(album.keyFor(detail.serverId))
        disk.write(detail, png, albumKey)
        // Seed old sidecars to exercise pruning without repeatedly scanning the cache directory.
        repeat(CoverArtworkDiskStore.MAX_DISK_ALBUM_ENTRIES) { index ->
            directory.resolve("$index.album").apply {
                writeText("old entry")
                setLastModified(1_000L)
            }
        }
        disk.trim(1_000_000L)
        assertEquals(CoverArtworkDiskStore.MAX_DISK_ALBUM_ENTRIES, directory.listFiles()!!.count { it.extension == "album" })
        assertArrayEquals(png, disk.readAlbum(albumKey, 400)?.bytes)
        disk.trim(0)
        assertNull(disk.readAlbum(albumKey, 400))
        assertNull(disk.read(detail))
        assertEquals(0L, disk.usedBytes())
    }

    @Test
    fun `album index discards a missing target and accepts a replacement at a lower size`() {
        val directory = folder.newFolder()
        val disk = CoverArtworkDiskStore(directory) { 1_000_000L }
        val albumKey = requireNotNull(album.keyFor(detail.serverId))
        disk.write(detail, png, albumKey)
        directory.listFiles()!!.single { it.extension.isEmpty() }.delete()
        assertNull(disk.readAlbum(albumKey, 400))
        assertTrue(directory.listFiles()!!.isEmpty())
        disk.write(detail.copy(coverArtId = "grid-art", sizePx = 400), png, albumKey)
        assertArrayEquals(png, disk.readAlbum(albumKey, 400)?.bytes)
        assertNull(disk.readAlbum(albumKey, 640))
    }

    @Test
    fun `resolved media url defaults to empty headers and CoverArtworkCache forwards custom headers`() = runBlocking {
        val defaultResolved = ResolvedMediaUrl(
            endpointId = "ep-primary",
            baseUrl = "https://example.com",
            url = "https://example.com/cover.jpg",
        )
        assertTrue(defaultResolved.headers.isEmpty())

        val customHeaders = mapOf(
            "Referer" to "https://music.example.com/",
            "X-Plugin-Token" to "tok-123",
        )
        val withHeaders = defaultResolved.copy(headers = customHeaders)
        assertEquals(customHeaders, withHeaders.headers)

        MockWebServer().use { server ->
            server.start()
            server.enqueue(image())
            val urlProvider = object : CoverArtUrlProvider {
                override suspend fun buildCoverArtUrl(serverId: ServerId, coverArtId: String, sizePx: Int?): String? = null
                override suspend fun buildCoverArtCandidates(
                    serverId: ServerId,
                    coverArtId: String,
                    sizePx: Int?,
                ): List<ResolvedMediaUrl> = listOf(
                    ResolvedMediaUrl(
                        endpointId = "ep-plugin",
                        baseUrl = server.url("/").toString(),
                        url = server.url("/cover/$coverArtId").toString(),
                        headers = customHeaders,
                    ),
                )

                override suspend fun buildStreamUrl(
                    serverId: ServerId,
                    songId: String,
                    transcodeProfile: TranscodeProfile,
                    timeOffsetSec: Int?,
                    estimateContentLength: Boolean,
                ): String? = null
            }

            val cache = newCache()
            val pluginKey = CoverArtworkKey(ServerId("${ServerId.PLUGIN_PREFIX}demo"), "art-9", 400)
            val result = cache.load(pluginKey, OkHttpClient(), urlProvider)
            assertNotNull(result)
            assertArrayEquals(png, result!!.bytes)

            val recorded = withContext(Dispatchers.IO) { server.takeRequest(5, TimeUnit.SECONDS) }
            assertNotNull(recorded)
            assertEquals("https://music.example.com/", recorded!!.getHeader("Referer"))
            assertEquals("tok-123", recorded.getHeader("X-Plugin-Token"))
        }
    }

    @Test
    fun `subsonic model typealiases resolve identically to core model aggregate types`() {
        val coreType: com.amplayer.navidrome.core.model.AlbumListType =
            com.amplayer.navidrome.core.subsonic.model.AlbumListType.NEWEST
        assertEquals(com.amplayer.navidrome.core.model.AlbumListType.NEWEST, coreType)

        val coreSearch: com.amplayer.navidrome.core.model.SearchResults =
            com.amplayer.navidrome.core.subsonic.model.SearchResults()
        assertTrue(coreSearch.isEmpty)

        val coreStarred: com.amplayer.navidrome.core.model.StarredItems =
            com.amplayer.navidrome.core.subsonic.model.StarredItems()
        assertTrue(coreStarred.songs.isEmpty())
    }

    private fun newCache(nowMs: () -> Long = { 0L }) =
        CoverArtworkCache(
            disk = CoverArtworkDiskStore(folder.newFolder()) { 1_000_000L },
            nowMs = nowMs,
            jitterMs = { 0L },
        )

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
