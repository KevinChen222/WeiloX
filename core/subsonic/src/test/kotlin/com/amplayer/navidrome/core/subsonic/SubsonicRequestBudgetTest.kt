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
                    // PLAYBACK outranks queued DOWNLOAD and untagged BACKGROUND traffic.
                    val promotedPlayback = keep(nextPlayback)
                    assertEquals(5, a.requestCount)
                    assertFalse(transcode.isDone)
                    assertFalse(iso.isDone)
                    promotedPlayback.close()
                    val download = keep(transcode)
                    assertEquals(6, a.requestCount)
                    assertFalse(iso.isDone)
                    download.close()
                    keep(iso).close()
                    assertEquals(7, a.requestCount)
                    val actual = List(7) { a.takeRequest(1, TimeUnit.SECONDS)!! }
                    assertEquals("bytes=9-", actual[3].getHeader("Range"))
                    assertEquals("/media", actual[4].path)
                    assertEquals("/music/rest/stream", actual[5].path)
                    assertEquals("bytes=0-7", actual[6].getHeader("Range"))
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
    fun `route reconfiguration drains separately admitted work before promoting mixed traffic`() {
        MockWebServer().use { main -> MockWebServer().use { fallback ->
            val shared = SharedOkHttpClientFactory.create(TofuCertificateRegistry(), TEST_APP_VERSION_NAME)
            val streaming = SharedOkHttpClientFactory.createStreamingClient(shared)
            val open = mutableListOf<Response>()
            fun keep(future: CompletableFuture<Response>) = future.get(3, TimeUnit.SECONDS).also { open.add(it) }
            try {
                repeat(8) {
                    main.enqueue(MockResponse().setBody("main"))
                    fallback.enqueue(MockResponse().setBody("backup"))
                }
                repeat(3) { open += shared.newSubsonicCall(main.request("/rest/search3?$it")).execute() }
                repeat(3) { open += shared.newSubsonicCall(fallback.request("/rest/getCoverArt?$it")).execute() }
                val queuedRecommendation = shared.newSubsonicCall(
                    fallback.request("/rest/getRandomSongs", SubsonicTraffic.BACKGROUND),
                ).send()
                val canceledCall = shared.newSubsonicCall(main.request("/rest/getSimilarSongs2", SubsonicTraffic.BACKGROUND))
                val canceled = canceledCall.send()

                shared.shareSubsonicRouteBudget(main.url("/").toString(), listOf(fallback.url("/").toString()))
                canceledCall.cancel()
                assertTrue((runCatching { canceled.get(3, TimeUnit.SECONDS) }.exceptionOrNull() as? ExecutionException)?.cause is IOException)
                val playback = streaming.newSubsonicCall(fallback.request("/rest/stream?play")).send()
                val interactive = shared.newSubsonicCall(main.request("/rest/getSong", SubsonicTraffic.INTERACTIVE)).send()
                val download = streaming.newSubsonicCall(main.request("/rest/stream?download", SubsonicTraffic.DOWNLOAD)).send()
                val anotherBackground = shared.newSubsonicCall(main.request("/rest/getCoverArt?new")).send()
                repeat(3) {
                    requireNotNull(main.takeRequest(3, TimeUnit.SECONDS))
                    requireNotNull(fallback.takeRequest(3, TimeUnit.SECONDS))
                }
                open.take(5).forEach(Response::close)
                assertNull(main.takeRequest(100, TimeUnit.MILLISECONDS))
                assertNull(fallback.takeRequest(100, TimeUnit.MILLISECONDS))
                open[5].close()

                keep(playback)
                val admitted = keep(interactive)
                keep(download)
                keep(queuedRecommendation)
                assertEquals(5, main.requestCount)
                assertEquals(5, fallback.requestCount)
                assertFalse(anotherBackground.isDone)
                admitted.close()
                keep(anotherBackground)
                assertEquals(6, main.requestCount)
            } finally {
                open.forEach(Response::close)
                shared.dispatcher.cancelAll()
                streaming.dispatcher.cancelAll()
                shared.connectionPool.evictAll()
                shared.dispatcher.executorService.shutdown()
                streaming.dispatcher.executorService.shutdown()
            }
        } }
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

    @Test
    fun `priority enforces PLAYBACK over INTERACTIVE over BACKGROUND and DOWNLOAD with 3 non-playback cap`() {
        MockWebServer().use { server ->
            server.start()
            repeat(8) { server.enqueue(MockResponse().setBody("ok")) }
            val shared = SharedOkHttpClientFactory.create(TofuCertificateRegistry(), TEST_APP_VERSION_NAME)
            val streaming = SharedOkHttpClientFactory.createStreamingClient(shared)
            val open = mutableListOf<Response>()
            fun keep(future: CompletableFuture<Response>) = future.get(3, TimeUnit.SECONDS).also { open.add(it) }
            try {
                // 1. Occupy all 3 non-playback slots with BACKGROUND work.
                val bg1 = keep(shared.newSubsonicCall(server.request("/rest/search3?p=1", SubsonicTraffic.BACKGROUND)).send())
                val bg2 = keep(shared.newSubsonicCall(server.request("/rest/search3?p=2", SubsonicTraffic.BACKGROUND)).send())
                val bg3 = keep(shared.newSubsonicCall(server.request("/rest/getAlbumList2?p=3", SubsonicTraffic.BACKGROUND)).send())

                // 2. Queue more BACKGROUND, DOWNLOAD, INTERACTIVE (in reverse priority order).
                val queuedBg = shared.newSubsonicCall(server.request("/rest/search3?p=4", SubsonicTraffic.BACKGROUND)).send()
                val queuedDownload = streaming.newSubsonicCall(server.request("/rest/stream?dl=1", SubsonicTraffic.DOWNLOAD)).send()
                val queuedInteractive = shared.newSubsonicCall(server.request("/rest/getAlbum?id=1", SubsonicTraffic.INTERACTIVE)).send()

                // 3. Only 3 non-playback slots active; 4th slot remains reserved exclusively for PLAYBACK.
                assertEquals(3, server.requestCount)
                assertFalse(queuedBg.isDone)
                assertFalse(queuedDownload.isDone)
                assertFalse(queuedInteractive.isDone)

                // 4. PLAYBACK immediately claims the 4th reserved slot; a 2nd PLAYBACK queues behind it.
                val pb1 = keep(streaming.newSubsonicCall(server.request("/rest/stream?pb=1", SubsonicTraffic.PLAYBACK)).send())
                val queuedPb2 = streaming.newSubsonicCall(server.request("/rest/stream?pb=2", SubsonicTraffic.PLAYBACK)).send()
                assertEquals(4, server.requestCount)
                assertFalse(queuedPb2.isDone)

                // 5. Releasing bg1 promotes PLAYBACK ahead of INTERACTIVE, BACKGROUND, and DOWNLOAD.
                bg1.close()
                val pb2 = keep(queuedPb2)
                assertEquals(5, server.requestCount)
                assertFalse(queuedInteractive.isDone)
                assertFalse(queuedBg.isDone)
                assertFalse(queuedDownload.isDone)

                // 6. Releasing pb2 (active=3, nonPlayback=2) promotes INTERACTIVE ahead of BACKGROUND and DOWNLOAD.
                pb2.close()
                val interactive = keep(queuedInteractive)
                assertEquals(6, server.requestCount)
                assertFalse(queuedBg.isDone)
                assertFalse(queuedDownload.isDone)

                // 7. Releasing pb1 leaves 3 non-playback active (bg2, bg3, interactive): queued BG/DOWNLOAD still wait!
                pb1.close()
                Thread.sleep(50)
                assertEquals(6, server.requestCount)
                assertFalse(queuedBg.isDone)
                assertFalse(queuedDownload.isDone)

                // 8. Releasing interactive promotes queued BACKGROUND and DOWNLOAD in FIFO order.
                interactive.close()
                val bg4 = keep(queuedBg)
                assertEquals(7, server.requestCount)
                assertFalse(queuedDownload.isDone)

                bg4.close()
                val dl = keep(queuedDownload)
                assertEquals(8, server.requestCount)
                dl.close()
                bg2.close()
                bg3.close()

                val paths = List(8) { server.takeRequest(1, TimeUnit.SECONDS)!!.path }
                assertEquals("/rest/stream?pb=1", paths[3])
                assertEquals("/rest/stream?pb=2", paths[4])
                assertEquals("/rest/getAlbum?id=1", paths[5])
                assertEquals("/rest/search3?p=4", paths[6])
                assertEquals("/rest/stream?dl=1", paths[7])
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

    @Test
    fun `canceled interactive and failed background requests never leak slots`() {
        MockWebServer().use { server ->
            server.start()
            repeat(6) { server.enqueue(MockResponse().setBody("ok")) }
            val shared = SharedOkHttpClientFactory.create(TofuCertificateRegistry(), TEST_APP_VERSION_NAME)
            val open = mutableListOf<Response>()
            fun keep(future: CompletableFuture<Response>) = future.get(3, TimeUnit.SECONDS).also { open.add(it) }
            try {
                val b1 = keep(shared.newSubsonicCall(server.request("/rest/search3?a=1", SubsonicTraffic.BACKGROUND)).send())
                val b2 = keep(shared.newSubsonicCall(server.request("/rest/search3?a=2", SubsonicTraffic.BACKGROUND)).send())
                val b3 = keep(shared.newSubsonicCall(server.request("/rest/search3?a=3", SubsonicTraffic.BACKGROUND)).send())

                // Queue and cancel an INTERACTIVE call while waiting -> must not leak a permit.
                val canceledInteractiveCall = shared.newSubsonicCall(server.request("/rest/getAlbum?c=1", SubsonicTraffic.INTERACTIVE))
                val canceledInteractive = canceledInteractiveCall.send()
                canceledInteractiveCall.cancel()
                val failure = runCatching { canceledInteractive.get(3, TimeUnit.SECONDS) }.exceptionOrNull()
                assertTrue((failure as? ExecutionException)?.cause is IOException)

                // Release all 3 active slots and verify 3 new requests can all run concurrently.
                b1.close()
                b2.close()
                b3.close()

                val n1 = keep(shared.newSubsonicCall(server.request("/rest/search3?n=1", SubsonicTraffic.BACKGROUND)).send())
                val n2 = keep(shared.newSubsonicCall(server.request("/rest/search3?n=2", SubsonicTraffic.BACKGROUND)).send())
                val n3 = keep(shared.newSubsonicCall(server.request("/rest/getAlbum?n=3", SubsonicTraffic.INTERACTIVE)).send())
                assertEquals(6, server.requestCount)
                n1.close()
                n2.close()
                n3.close()
            } finally {
                open.forEach(Response::close)
                shared.dispatcher.cancelAll()
                shared.connectionPool.evictAll()
                shared.dispatcher.executorService.shutdown()
            }
        }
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
