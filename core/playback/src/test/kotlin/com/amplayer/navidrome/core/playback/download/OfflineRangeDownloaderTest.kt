package com.amplayer.navidrome.core.playback.download

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.ResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.ProtocolException
import java.util.concurrent.TimeUnit

class OfflineRangeDownloaderTest {
    @get:Rule val dir = TemporaryFolder()

    @Test
    fun `invalid partial responses leave the original prefix and cannot publish`() = runBlocking(Dispatchers.IO) {
        MockWebServer().use { server ->
            val dirs = OfflineStorageDirs(dir.newFolder(), dir.newFolder())
            val downloader = OfflineRangeDownloader(OkHttpClient(), dirs)
            val target = File(dirs.offlineDownloadsDir, "song.flac")
            val part = dirs.tempPartFileFor(target)
            server.seedInterruptedDownload(dirs, target, "ABCDEF", 3, etag = "\"unchanged\"")
            val responses = listOf(
                MockResponse().setResponseCode(206).setBody("DEF"),
                partial("bytes 2-4/5", "CDE"),
                partial("bytes 3-4/6", "DE"),
                partial("bytes 3-6/7", "DEFG"),
                partial("bytes 3-5/6", "DEF").addHeader("Content-Range", "bytes 3-5/6"),
                partial("bytes 3-5/6", "DEF").setHeader("ETag", "\"changed\""),
                partial("bytes 3-5/6", "DEF").setHeader("Content-Encoding", "gzip"),
                partial("bytes 3-5/6", "DE", chunked = true),
                partial("bytes 3-5/6", "DEFG", chunked = true),
            )
            responses.forEach { response ->
                server.enqueue(response)
                val error = runCatching { downloader.downloadToPart(server.url("/rest/download").toString(), target, 6) { _, _ -> } }
                    .exceptionOrNull()
                assertTrue("Expected ProtocolException for ${response.headers}, got $error", error is ProtocolException)
                assertEquals("ABC", part.readText())
                assertFalse(target.exists())
                val request = requireNotNull(server.takeRequest(1, TimeUnit.SECONDS))
                assertEquals("bytes=3-", request.getHeader("Range"))
                assertEquals("\"unchanged\"", request.getHeader("If-Range"))
            }
        }
    }

    @Test
    fun `full response to Range replaces the previous representation`() = runBlocking(Dispatchers.IO) {
        MockWebServer().use { server ->
            val dirs = OfflineStorageDirs(dir.newFolder(), dir.newFolder())
            val downloader = OfflineRangeDownloader(OkHttpClient(), dirs)
            val target = File(dirs.offlineDownloadsDir, "song.opus")
            val part = dirs.tempPartFileFor(target)
            server.seedInterruptedDownload(dirs, target, "OLD-PAYLOAD", 3, etag = "\"old\"")
            server.enqueue(MockResponse().setBody("NEW-DATA"))
            val size = downloader.downloadToPart(server.url("/rest/stream").toString(), target, 200) { _, _ -> }
            val request = requireNotNull(server.takeRequest(1, TimeUnit.SECONDS))
            assertEquals("bytes=3-", request.getHeader("Range"))
            assertEquals("\"old\"", request.getHeader("If-Range"))
            assertEquals(8L, size)
            assertFalse(target.exists())
            assertEquals("NEW-DATA", part.readText())
            downloader.publish(part, target)
            assertEquals("NEW-DATA", target.readText())
            assertFalse(part.exists())
        }
    }

    @Test
    fun `legacy and unvalidated prefixes always restart from zero`() = runBlocking(Dispatchers.IO) {
        MockWebServer().use { server ->
            val dirs = OfflineStorageDirs(dir.newFolder(), dir.newFolder())
            val downloader = OfflineRangeDownloader(OkHttpClient(), dirs)
            val url = server.url("/rest/download").toString()
            val target = File(dirs.offlineDownloadsDir, "song.flac")
            val part = dirs.tempPartFileFor(target)
            suspend fun assertRestart() {
                server.enqueue(MockResponse().setBody("NEW-ASSET"))
                downloader.downloadToPart(url, target, 20) { _, _ -> }
                val request = requireNotNull(server.takeRequest(1, TimeUnit.SECONDS))
                assertNull(request.getHeader("Range"))
                assertNull(request.getHeader("If-Range"))
                assertEquals("NEW-ASSET", part.readText())
            }
            part.writeText("OLD")
            server.enqueue(partial("bytes 3-8/9", "-ASSET"))
            val failure = runCatching { downloader.downloadToPart(url, target, 9) { _, _ -> } }.exceptionOrNull()
            assertTrue(failure is ProtocolException)
            assertNull(requireNotNull(server.takeRequest(1, TimeUnit.SECONDS)).getHeader("Range"))
            assertEquals("OLD", part.readText())
            assertRestart()
            part.writeText("OLD")
            File(target.parentFile, "${target.name}.resume.part").writeText("9\n\"legacy\"\n\n")
            assertRestart()
            server.seedInterruptedDownload(dirs, target, "OLD-ASSET", 3)
            assertRestart()
            server.seedInterruptedDownload(dirs, target, "OLD-ASSET", 3, etag = "W/\"weak\"")
            assertRestart()
            server.seedInterruptedDownload(dirs, target, "OLD-ASSET", 3, lastModified = LAST_MODIFIED, date = LAST_MODIFIED)
            assertRestart()
            server.seedInterruptedDownload(dirs, target, "OLD-ASSET", 3, lastModified = "$LAST_MODIFIED invalid", date = RESPONSE_DATE)
            assertRestart()
        }
    }

    @Test
    fun `Last-Modified is eligible only when its server Date establishes strength`() = runBlocking(Dispatchers.IO) {
        MockWebServer().use { server ->
            val dirs = OfflineStorageDirs(dir.newFolder(), dir.newFolder())
            val downloader = OfflineRangeDownloader(OkHttpClient(), dirs)
            val target = File(dirs.offlineDownloadsDir, "song.flac")
            server.seedInterruptedDownload(dirs, target, "ABCDEF", 3, lastModified = LAST_MODIFIED, date = RESPONSE_DATE)
            server.enqueue(partial("bytes 3-5/6", "DEF").setHeader("Last-Modified", LAST_MODIFIED))
            val result = downloader.downloadToPart(server.url("/rest/download").toString(), target, 6) { _, _ -> }
            val request = requireNotNull(server.takeRequest(1, TimeUnit.SECONDS))
            assertEquals("bytes=3-", request.getHeader("Range"))
            assertEquals(LAST_MODIFIED, request.getHeader("If-Range"))
            assertEquals(6L, result)
            assertEquals("ABCDEF", dirs.tempPartFileFor(target).readText())
        }
    }

    @Test
    fun `a full staged part starts a complete request on resume before publication`() = runBlocking(Dispatchers.IO) {
        MockWebServer().use { server ->
            val dirs = OfflineStorageDirs(dir.newFolder(), dir.newFolder())
            val downloader = OfflineRangeDownloader(OkHttpClient(), dirs)
            val target = File(dirs.offlineDownloadsDir, "song.flac")
            val url = server.url("/rest/download").toString()
            server.enqueue(MockResponse().setBody("FINISHED").setHeader("ETag", "\"first\""))
            downloader.downloadToPart(url, target, 8) { _, _ -> }
            assertFalse(target.exists())
            assertEquals("FINISHED", dirs.tempPartFileFor(target).readText())
            requireNotNull(server.takeRequest(1, TimeUnit.SECONDS))

            server.enqueue(MockResponse().setBody("REPLACED"))
            val bytes = downloader.downloadToPart(url, target, 8) { _, _ -> }
            assertNull(requireNotNull(server.takeRequest(1, TimeUnit.SECONDS)).getHeader("Range"))
            assertEquals(8L, bytes)
            downloader.publish(dirs.tempPartFileFor(target), target)
            assertEquals("REPLACED", target.readText())
        }
    }

    @Test
    fun `416 retries once with a full request and drops the rejected resume metadata`() = runBlocking(Dispatchers.IO) {
        MockWebServer().use { server ->
            val dirs = OfflineStorageDirs(dir.newFolder(), dir.newFolder())
            val downloader = OfflineRangeDownloader(OkHttpClient(), dirs)
            val target = File(dirs.offlineDownloadsDir, "song.flac")
            val url = server.url("/rest/download").toString()
            server.seedInterruptedDownload(dirs, target, "ABCDEF", 3, etag = "\"before\"")
            repeat(2) { server.enqueue(MockResponse().setResponseCode(416).setHeader("Content-Range", "bytes */3")) }
            val failure = runCatching { downloader.downloadToPart(url, target, 6) { _, _ -> } }.exceptionOrNull()
            assertTrue(failure is IOException && failure.message.orEmpty().contains("416"))
            assertEquals("bytes=3-", requireNotNull(server.takeRequest(1, TimeUnit.SECONDS)).getHeader("Range"))
            val fallback = requireNotNull(server.takeRequest(1, TimeUnit.SECONDS))
            assertNull(fallback.getHeader("Range"))
            assertNull(fallback.getHeader("If-Range"))
            assertEquals(3, server.requestCount) // Includes the interrupted seed request.

            server.enqueue(MockResponse().setBody("NEW"))
            assertEquals(3L, downloader.downloadToPart(url, target, 6) { _, _ -> })
            assertNull(requireNotNull(server.takeRequest(1, TimeUnit.SECONDS)).getHeader("Range"))
            assertEquals("NEW", dirs.tempPartFileFor(target).readText())
        }
    }

    private companion object {
        const val LAST_MODIFIED = "Wed, 21 Oct 2015 07:26:00 GMT"
        const val RESPONSE_DATE = "Wed, 21 Oct 2015 07:28:00 GMT"
    }

    private fun partial(range: String, body: String, chunked: Boolean = false) =
        MockResponse().setResponseCode(206).setHeader("Content-Range", range).apply {
            if (chunked) setChunkedBody(Buffer().writeUtf8(body), 1) else setBody(body)
        }
}

/** Simulates an interrupted real HTTP transfer and lets the downloader persist its own validator. */
internal suspend fun MockWebServer.seedInterruptedDownload(
    dirs: OfflineStorageDirs,
    target: File,
    payload: String,
    prefixBytes: Long,
    etag: String? = null,
    lastModified: String? = null,
    date: String? = null,
) = withContext(Dispatchers.IO) {
    val client = OkHttpClient.Builder().addInterceptor { chain ->
        val response = chain.proceed(chain.request())
        val body = response.body
        val interrupted = object : ResponseBody() {
            private val source = object : ForwardingSource(body.source()) {
                private var remaining = prefixBytes
                override fun read(sink: Buffer, byteCount: Long): Long {
                    if (remaining == 0L) throw IOException("Interrupted test response")
                    val read = super.read(sink, minOf(remaining, byteCount))
                    if (read > 0) remaining -= read
                    return read
                }
            }.buffer()

            override fun contentType() = body.contentType()
            override fun contentLength() = body.contentLength()
            override fun source() = source
        }
        response.newBuilder().body(interrupted).build()
    }.build()
    enqueue(MockResponse().setBody(payload).apply {
        etag?.let { setHeader("ETag", it) }
        lastModified?.let { setHeader("Last-Modified", it) }
        date?.let { setHeader("Date", it) }
    })
    try {
        val result = runCatching {
            OfflineRangeDownloader(client, dirs).downloadToPart(url("/rest/download").toString(), target, payload.length.toLong()) { _, _ -> }
        }
        assertEquals("Interrupted test response", result.exceptionOrNull()?.message)
        assertEquals(prefixBytes, dirs.tempPartFileFor(target).length())
        requireNotNull(takeRequest(1, TimeUnit.SECONDS))
    } finally {
        client.connectionPool.evictAll()
    }
}
