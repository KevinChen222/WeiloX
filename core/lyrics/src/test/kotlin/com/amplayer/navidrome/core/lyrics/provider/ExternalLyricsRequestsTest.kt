package com.amplayer.navidrome.core.lyrics.provider

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalLyricsRequestsTest {
    private val song = Song(
        id = "one",
        serverId = ServerId("test"),
        title = "First",
        displayArtist = "Artist",
        durationMs = 180_000L,
    )

    @Test
    fun amllReusesIndexAcrossSongsAndRevalidatesItWithEtag() = runBlocking {
        MockWebServer().use { server ->
            var clock = 0L
            val provider = AmllTtmlDbLyricsProvider(
                OkHttpClient(), baseUrl = server.url("/").toString().trimEnd('/'), elapsedMs = { clock },
            )
            val options = LyricsFetchOptions(enableAmllTtmlDb = true)
            server.enqueue(MockResponse().setHeader("ETag", "\"index-v1\"").setBody(
                """{"rawLyricFile":"first.ttml","metadata":[["musicName","First"],["artists","Artist"]]}""",
            ))
            server.enqueue(MockResponse().setBody(TTML))
            assertNotNull(provider.fetch(song, options))
            assertEquals("/metadata/raw-lyrics-index.jsonl", server.takeRequest(2, TimeUnit.SECONDS)?.path)
            assertEquals("/raw-lyrics/first.ttml", server.takeRequest(2, TimeUnit.SECONDS)?.path)
            assertNull(provider.fetch(song.copy(id = "two", title = "Unknown"), options))
            assertEquals(2, server.requestCount)

            clock = 30 * 60_000L
            server.enqueue(MockResponse().setResponseCode(304))
            server.enqueue(MockResponse().setBody(TTML))
            assertNotNull(provider.fetch(song, options))
            val revalidation = server.takeRequest(2, TimeUnit.SECONDS)
            assertEquals("/metadata/raw-lyrics-index.jsonl", revalidation?.path)
            assertEquals("\"index-v1\"", revalidation?.getHeader("If-None-Match"))
            assertEquals("/raw-lyrics/first.ttml", server.takeRequest(2, TimeUnit.SECONDS)?.path)
        }
    }

    @Test
    fun lrcLibDistinguishes404From503AndRejectsOversizeChunkedLyrics() = runBlocking {
        MockWebServer().use { server ->
            val provider = LrcLibLyricsProvider(OkHttpClient(), baseUrl = server.url("/").toString().trimEnd('/'))
            val options = LyricsFetchOptions(enableLrcLib = true)
            server.enqueue(MockResponse().setResponseCode(404))
            assertNull(provider.fetch(song, options))
            server.enqueue(MockResponse().setResponseCode(503))
            assertTrue(runCatching { provider.fetch(song, options) }.exceptionOrNull() is IOException)
            server.enqueue(MockResponse().setChunkedBody("x".repeat(2 * 1024 * 1024 + 1), 8192))
            val oversized = runCatching { provider.fetch(song, options) }.exceptionOrNull()
            assertTrue(oversized is IOException && oversized.message.orEmpty().contains("exceeds"))
        }
    }

    @Test
    fun cancellingDuringBodyReadCancelsOkHttpCall() = runBlocking {
        MockWebServer().use { server ->
            val startedBody = CompletableDeferred<Unit>()
            val cancelled = CompletableDeferred<Unit>()
            val client = OkHttpClient.Builder().eventListener(object : EventListener() {
                override fun responseHeadersEnd(call: Call, response: Response) {
                    startedBody.complete(Unit)
                }

                override fun canceled(call: Call) {
                    cancelled.complete(Unit)
                }
            }).build()
            val provider = LrcLibLyricsProvider(client, baseUrl = server.url("/").toString().trimEnd('/'))
            server.enqueue(MockResponse().setBody("{}").setBodyDelay(2, TimeUnit.SECONDS))
            withTimeout(5_000L) {
                val job = launch { provider.fetch(song, LyricsFetchOptions(enableLrcLib = true)) }
                startedBody.await()
                job.cancelAndJoin()
                cancelled.await()
                assertEquals(1, server.requestCount)
            }
        }
    }

    private companion object {
        val TTML = """
            <tt xmlns="http://www.w3.org/ns/ttml" xml:lang="en">
              <body><div><p begin="00:01.000" end="00:04.000">First line</p></div></body>
            </tt>
        """.trimIndent()
    }
}
