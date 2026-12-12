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
                """
                {"rawLyricFile":"first,1.ttml","metadata":[["album",["Other Album"]],["musicName",["First"]],["artists",["Artist"]]]}
                {"rawLyricFile":"first-deluxe.ttml","metadata":[["album",["Target Album"]],["musicName",["First"]],["artists",["Artist"]]]}
                """.trimIndent(),
            ))
            server.enqueue(MockResponse().setBody(TTML))
            assertNotNull(provider.fetch(song, options))
            assertEquals("/metadata/raw-lyrics-index.jsonl", server.takeRequest(2, TimeUnit.SECONDS)?.path)
            assertEquals("/raw-lyrics/first,1.ttml", server.takeRequest(2, TimeUnit.SECONDS)?.path)
            // Wrong artist with same title must NOT false-match.
            assertNull(provider.fetch(song.copy(id = "wrong-artist", displayArtist = "Different Singer"), options))
            assertNull(provider.fetch(song.copy(id = "two", title = "Unknown"), options))
            assertEquals(2, server.requestCount)

            // Matching album prefers the album-specific TTML entry.
            server.enqueue(MockResponse().setBody(TTML))
            assertNotNull(provider.fetch(song.copy(albumTitle = "Target Album"), options))
            assertEquals("/raw-lyrics/first-deluxe.ttml", server.takeRequest(2, TimeUnit.SECONDS)?.path)

            clock = 30 * 60_000L
            server.enqueue(MockResponse().setResponseCode(304))
            server.enqueue(MockResponse().setBody(TTML))
            assertNotNull(provider.fetch(song, options))
            val revalidation = server.takeRequest(2, TimeUnit.SECONDS)
            assertEquals("/metadata/raw-lyrics-index.jsonl", revalidation?.path)
            assertEquals("\"index-v1\"", revalidation?.getHeader("If-None-Match"))
            assertEquals("/raw-lyrics/first,1.ttml", server.takeRequest(2, TimeUnit.SECONDS)?.path)
        }
    }

    @Test
    fun lrcLibDistinguishes404From503AndRejectsOversizeChunkedLyrics() = runBlocking {
        MockWebServer().use { server ->
            val provider = LrcLibLyricsProvider(OkHttpClient(), baseUrl = server.url("/").toString().trimEnd('/'))
            val options = LyricsFetchOptions(enableLrcLib = true)
            server.enqueue(MockResponse().setResponseCode(404))
            server.enqueue(MockResponse().setBody("[]"))
            assertNull(provider.fetch(song, options))
            assertEquals("/api/get", server.takeRequest(2, TimeUnit.SECONDS)?.requestUrl?.encodedPath)
            assertEquals("/api/search", server.takeRequest(2, TimeUnit.SECONDS)?.requestUrl?.encodedPath)
            server.enqueue(MockResponse().setResponseCode(503))
            assertTrue(runCatching { provider.fetch(song, options) }.exceptionOrNull() is IOException)
            server.takeRequest(2, TimeUnit.SECONDS)
            server.enqueue(MockResponse().setChunkedBody("x".repeat(2 * 1024 * 1024 + 1), 8192))
            val oversized = runCatching { provider.fetch(song, options) }.exceptionOrNull()
            assertTrue(oversized is IOException && oversized.message.orEmpty().contains("exceeds"))
        }
    }

    @Test
    fun lrcLibFallsBackToSearchOn404AndSelectsBestSyncedMatch() = runBlocking {
        MockWebServer().use { server ->
            val provider = LrcLibLyricsProvider(OkHttpClient(), baseUrl = server.url("/").toString().trimEnd('/'))
            val options = LyricsFetchOptions(enableLrcLib = true)
            server.enqueue(MockResponse().setResponseCode(404))
            server.enqueue(
                MockResponse().setBody(
                    """
                    [
                      {"trackName":"First","artistName":"Wrong Artist","duration":180.0,"syncedLyrics":"[00:01.00]Wrong"},
                      {"trackName":"First","artistName":"Artist","duration":180.0,"instrumental":true,"syncedLyrics":"[00:01.00]Inst"},
                      {"trackName":"First","artistName":"Artist","duration":240.0,"syncedLyrics":"[00:01.00]Too far"},
                      {"trackName":"First","artistName":"Artist","duration":180.0,"plainLyrics":"Plain only"},
                      {"trackName":"First","artistName":"Artist","duration":182.0,"syncedLyrics":"[00:02.00]Matched synced"}
                    ]
                    """.trimIndent(),
                ),
            )
            val track = provider.fetch(song.copy(albumTitle = "Album (Deluxe)"), options)
            assertNotNull(track)
            assertTrue(track!!.isSynced)
            assertEquals("Matched synced", track.lines.single().text)
            assertEquals("/api/get", server.takeRequest(2, TimeUnit.SECONDS)?.requestUrl?.encodedPath)
            assertEquals("/api/search", server.takeRequest(2, TimeUnit.SECONDS)?.requestUrl?.encodedPath)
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

    @Test
    fun amllAndLrcLibSkipPodcastEpisodesWithZeroHttpRequests() = runBlocking {
        MockWebServer().use { server ->
            val baseUrl = server.url("/").toString().trimEnd('/')
            val amll = AmllTtmlDbLyricsProvider(OkHttpClient(), baseUrl = baseUrl)
            val lrclib = LrcLibLyricsProvider(OkHttpClient(), baseUrl = baseUrl)
            val podcastEpisode = song.copy(
                id = "ep_404",
                serverId = ServerId.forPlugin("podcast_src"),
                sourcePayloadJson = """{"__weiloxMediaType":"podcast_episode","podcastId":"pod_1","episodeId":"404"}""",
            )
            val options = LyricsFetchOptions(enableAmllTtmlDb = true, enableLrcLib = true)
            assertNull(amll.fetch(podcastEpisode, options))
            assertNull(lrclib.fetch(podcastEpisode, options))
            assertEquals("External lyrics providers must make 0 HTTP calls for podcast episodes", 0, server.requestCount)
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
