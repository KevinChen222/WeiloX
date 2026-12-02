package com.amplayer.navidrome.core.subsonic

import com.amplayer.navidrome.core.subsonic.network.SubsonicTraffic
import com.amplayer.navidrome.core.subsonic.network.newSubsonicCall
import com.amplayer.navidrome.core.subsonic.network.shareSubsonicRouteBudget
import com.amplayer.navidrome.core.subsonic.tls.SharedOkHttpClientFactory
import com.amplayer.navidrome.core.subsonic.tls.TofuCertificateRegistry
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

class SubsonicRequestBudgetTest {
    @Test
    fun `mixed bodies share four slots per authority and backlog leaves dispatcher free`() {
        MockWebServer().use { a ->
            MockWebServer().use { b ->
                a.start()
                b.start()
                repeat(8) { a.enqueue(MockResponse().setBody("a")) }
                repeat(3) { b.enqueue(MockResponse().setBody("b")) }
                val shared = SharedOkHttpClientFactory.create(TofuCertificateRegistry(), TEST_APP_VERSION_NAME)
                val streaming = SharedOkHttpClientFactory.createStreamingClient(shared)
                val open = mutableListOf<Response>()
                fun keep(future: CompletableFuture<Response>) = future.get(3, TimeUnit.SECONDS).also { open.add(it) }
                try {
                    val directory = keep(shared.newSubsonicCall(a.request("/music/rest/getArtists")).send())
                    keep(shared.newSubsonicCall(a.request("/music/rest/getCoverArt.view")).send())
                    keep(shared.newSubsonicCall(a.request("/music/rest/getLyricsBySongId")).send())
                    val transcode = streaming.newSubsonicCall(a.request("/music/rest/stream", SubsonicTraffic.DOWNLOAD)).send()
                    val iso = shared.newSubsonicCall(a.request("/music/rest/download", range = "bytes=0-7")).send()
                    val canceledCall = shared.newSubsonicCall(a.request("/music/rest/getCoverArt?canceled=1"))
                    val canceled = canceledCall.send()
                    canceledCall.cancel()
                    val failure = runCatching { canceled.get(3, TimeUnit.SECONDS) }.exceptionOrNull()
                    assertTrue((failure as? ExecutionException)?.cause is IOException)

                    keep(streaming.newSubsonicCall(a.request("/music/rest/stream.view", range = "bytes=9-")).send())
                    val nextPlayback = streaming.newSubsonicCall(a.request("/media", SubsonicTraffic.PLAYBACK)).send()
                    repeat(3) { index ->
                        keep(shared.newSubsonicCall(b.request("/rest/getCoverArt?id=$index")).send())
                    }
                    assertEquals(a.hostName, b.hostName)
                    assertEquals(3, b.requestCount)
                    assertEquals(4, a.requestCount)
                    assertFalse(transcode.isDone)
                    assertFalse(iso.isDone)
                    assertFalse(nextPlayback.isDone)
                    assertEquals(0, shared.dispatcher.queuedCallsCount())
                    assertEquals(0, streaming.dispatcher.queuedCallsCount())

                    directory.close()
                    val download = keep(transcode)
                    assertEquals(5, a.requestCount)
                    assertFalse(iso.isDone)
                    assertFalse(nextPlayback.isDone)
                    download.close()
                    keep(iso).close()
                    keep(nextPlayback).close()
                    assertEquals(7, a.requestCount)
                    val actual = List(7) { a.takeRequest(1, TimeUnit.SECONDS)!! }
                    assertEquals("bytes=9-", actual[3].getHeader("Range"))
                    assertEquals("/music/rest/stream", actual[4].path)
                    assertEquals("bytes=0-7", actual[5].getHeader("Range"))
                    assertNull(a.takeRequest(100, TimeUnit.MILLISECONDS))
                } finally {
                    open.forEach(Response::close)
                    shared.dispatcher.cancelAll()
                    streaming.dispatcher.cancelAll()
                    shared.connectionPool.evictAll()
                    shared.dispatcher.executorService.shutdown()
                    streaming.dispatcher.executorService.shutdown()
                }
            }
        }
    }

    @Test
    fun `all fallback authorities share the primary slots across clients`() {
        MockWebServer().use { main -> MockWebServer().use { first -> MockWebServer().use { second ->
            val shared = SharedOkHttpClientFactory.create(TofuCertificateRegistry(), TEST_APP_VERSION_NAME)
            val streaming = SharedOkHttpClientFactory.createStreamingClient(shared)
            val open = mutableListOf<Response>()
            try {
                shared.shareSubsonicRouteBudget(
                    main.url("/").toString(),
                    listOf(first.url("/").toString(), second.url("/").toString()),
                )
                repeat(2) { main.enqueue(MockResponse().setBody("a")) }
                first.enqueue(MockResponse().setBody("b"))
                repeat(2) { second.enqueue(MockResponse().setBody("c")) }
                repeat(2) { open += shared.newSubsonicCall(main.request("/rest/getAlbum")).execute() }
                open += shared.newSubsonicCall(first.request("/rest/getCoverArt")).execute()
                val background = shared.newSubsonicCall(second.request("/rest/getLyricsBySongId")).send()
                val stream = streaming.newSubsonicCall(second.request("/rest/stream")).send()
                open += stream.get(3, TimeUnit.SECONDS)
                assertEquals(1, second.requestCount)
                assertFalse(background.isDone)
                open.first().close()
                background.get(3, TimeUnit.SECONDS).close()
                assertEquals(2, second.requestCount)
            } finally {
                open.forEach(Response::close)
                shared.dispatcher.cancelAll()
                streaming.dispatcher.cancelAll()
                shared.connectionPool.evictAll()
                shared.dispatcher.executorService.shutdown()
                streaming.dispatcher.executorService.shutdown()
            }
        } } }
    }

    @Test
    fun `redirect uses destination budget before sending followup`() {
        MockWebServer().use { entry -> MockWebServer().use { destination ->
            val client = SharedOkHttpClientFactory.create(TofuCertificateRegistry(), TEST_APP_VERSION_NAME)
            val open = mutableListOf<Response>()
            try {
                repeat(4) { destination.enqueue(MockResponse().setBody("cover")) }
                entry.enqueue(MockResponse().setResponseCode(302).setHeader("Location", destination.url("/cover")))
                repeat(3) { open += client.newSubsonicCall(destination.request("/cover")).execute() }
                val redirected = client.newSubsonicCall(entry.request("/cover")).send()
                requireNotNull(entry.takeRequest(3, TimeUnit.SECONDS))
                repeat(3) { requireNotNull(destination.takeRequest(3, TimeUnit.SECONDS)) }
                assertNull(destination.takeRequest(100, TimeUnit.MILLISECONDS))
                open.first().close()
                redirected.get(3, TimeUnit.SECONDS).close()
                assertEquals(4, destination.requestCount)
            } finally {
                open.forEach(Response::close)
                client.dispatcher.cancelAll()
                client.connectionPool.evictAll()
                client.dispatcher.executorService.shutdown()
            }
        } }
    }

    private fun MockWebServer.request(path: String, traffic: SubsonicTraffic? = null, range: String? = null) =
        Request.Builder().url(url(path)).apply {
            traffic?.let { tag(SubsonicTraffic::class.java, it) }
            range?.let { header("Range", it) }
        }.build()

    private fun Call.send() = CompletableFuture<Response>().also { future ->
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { future.completeExceptionally(e) }
            override fun onResponse(call: Call, response: Response) { future.complete(response) }
        })
    }
}
