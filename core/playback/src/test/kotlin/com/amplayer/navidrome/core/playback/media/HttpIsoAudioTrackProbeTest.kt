package com.amplayer.navidrome.core.playback.media

import com.amplayer.navidrome.core.playback.media.probe.AudioCodec
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HttpIsoAudioTrackProbeTest {
    @Test fun readsTailMoovWithExactRangesAndSkipsMdatPayload() = runBlocking {
        MockWebServer().use { server ->
            val fileType = box("ftyp", "M4A ".toByteArray())
            val mediaSize = 64 * 1024 * 1024
            val movieOffset = fileType.size + mediaSize
            val descriptions = ByteBuffer.allocate(8).putInt(0).putInt(1).array() + box("alac", ByteArray(28))
            val handler = box("hdlr", ByteArray(8) + "soun".toByteArray())
            val sampleTable = box("minf", box("stbl", box("stsd", descriptions)))
            val movie = box("moov", box("trak", box("mdia", handler + sampleTable)))
            val total = movieOffset + movie.size
            val slices = listOf(
                0 to fileType.copyOf(8),
                fileType.size to boxHeader("mdat", mediaSize),
                movieOffset to movie.copyOf(8),
                movieOffset + 8 to movie.copyOfRange(8, movie.size),
            )
            slices.forEachIndexed { index, (offset, bytes) ->
                val response = partial(offset, offset + bytes.lastIndex, total, bytes)
                    .addHeader("ETag", "\"original\"")
                if (index == slices.lastIndex) response.setChunkedBody(Buffer().write(bytes), 13)
                server.enqueue(response)
            }

            val tracks = newProbe().tracks(server.url("/rest/download?id=music"))
            assertEquals(AudioCodec.ALAC, tracks.single().codec)
            assertEquals(slices.size, server.requestCount)
            slices.forEachIndexed { index, (offset, bytes) ->
                val request = requireNotNull(server.takeRequest(1, TimeUnit.SECONDS))
                assertEquals("/rest/download?id=music", request.path)
                assertEquals("bytes=$offset-${offset + bytes.lastIndex}", request.getHeader("Range"))
                assertEquals("identity", request.getHeader("Accept-Encoding"))
                if (index == 0) assertNull(request.getHeader("If-Range"))
                else assertEquals("\"original\"", request.getHeader("If-Range"))
            }
        }
    }

    @Test fun rejectsResponseStatusRedirectAndMalformedOrUnboundedRanges() = runBlocking {
        MockWebServer().use { server ->
            val body = boxHeader("ftyp", 8)
            val invalid = listOf(
                MockResponse().setResponseCode(200).setBody("full response"),
                MockResponse().setResponseCode(302).addHeader("Location", "/other"),
                MockResponse().setResponseCode(416),
                MockResponse().setResponseCode(503).addHeader("Retry-After", "0"),
                MockResponse().setResponseCode(206),
                partial(1, 8, 16, body),
                partial(0, 6, 16, body),
                partial(0, 8, 16, body),
                partial(0, 7, 7, body),
                partial(0, 7, 16, body).setHeader("Content-Range", "bytes 0-7/*"),
                partial(0, 7, 16, body).setHeader("Content-Range", "bytes 0-7/9223372036854775808"),
                partial(0, 7, 16, body).addHeader("Content-Range", "bytes 0-7/16"),
                partial(0, 7, 16, body).addHeader("Content-Encoding", "gzip"),
            )
            val probe = newProbe()
            for ((index, response) in invalid.withIndex()) {
                server.enqueue(response)
                assertTrue("response ${index + 1}", probe.tracks(server.url("/original")).isEmpty())
                assertEquals(index + 1, server.requestCount)
            }
        }
    }

    @Test fun rejectsContentLengthMismatchAndShortOrOverlongChunkedBodies() = runBlocking {
        MockWebServer().use { server ->
            val validHeader = boxHeader("ftyp", 8)
            val shortBody = Buffer().write(validHeader, 0, 7)
            val longBody = Buffer().write(validHeader).writeByte(1)
            server.enqueue(partial(0, 7, 16, validHeader.copyOf(7)))
            server.enqueue(partial(0, 7, 16, validHeader).setChunkedBody(shortBody, 3))
            server.enqueue(partial(0, 7, 16, validHeader).setChunkedBody(longBody, 8))

            val probe = newProbe()
            repeat(3) {
                assertTrue(probe.tracks(server.url("/original")).isEmpty())
                assertEquals(it + 1, server.requestCount)
            }
        }
    }

    @Test fun rejectsChangedAssetLengthOrStrongEtagBeforeAnotherRead() = runBlocking {
        MockWebServer().use { server ->
            val first = boxHeader("ftyp", 8)
            val next = boxHeader("moov", 16)
            for ((index, second) in listOf(
                partial(8, 15, 25, next).addHeader("ETag", "\"a\""),
                partial(8, 15, 24, next).addHeader("ETag", "\"b\""),
            ).withIndex()) {
                server.enqueue(partial(0, 7, 24, first).addHeader("ETag", "\"a\""))
                server.enqueue(second)
                assertTrue(newProbe().tracks(server.url("/original")).isEmpty())
                assertEquals((index + 1) * 2, server.requestCount)
            }
        }
    }

    @Test fun rejectsMoovPayloadWhenItWouldExceedRemainingByteBudget() = runBlocking {
        MockWebServer().use { server ->
            val total = 8 + 1024 * 1024
            server.enqueue(partial(0, 7, total, boxHeader("moov", total)))
            assertTrue(newProbe().tracks(server.url("/original")).isEmpty())
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun stopsAtRequestBudgetEvenWhenTheRangesAreTiny() = runBlocking {
        MockWebServer().use { server ->
            val total = 8 * 40
            repeat(32) { index ->
                val start = index * 8
                server.enqueue(partial(start, start + 7, total, boxHeader("free", 8)))
            }
            assertTrue(newProbe().tracks(server.url("/original")).isEmpty())
            assertEquals(32, server.requestCount)
        }
    }

    @Test fun cancelingAStalledCallLetsTheNextProbeProceed() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            server.enqueue(MockResponse().setResponseCode(416))
            val canceled = CompletableDeferred<Unit>()
            val client = OkHttpClient.Builder().eventListener(object : EventListener() {
                override fun canceled(call: Call) {
                    if (call.request().url.encodedPath == "/original") canceled.complete(Unit)
                }
            }).build()
            val probe = HttpIsoAudioTrackProbe(client)
            val result = async { probe.tracks(server.url("/original")) }
            try {
                assertEquals("/original", withContext(Dispatchers.IO) { server.takeRequest(2, TimeUnit.SECONDS)?.path })
                result.cancel()
                withTimeout(2_000) {
                    assertTrue(probe.tracks(server.url("/next")).isEmpty())
                    canceled.await()
                    result.join()
                }
                assertTrue(result.isCancelled)
                assertEquals("/next", server.takeRequest(1, TimeUnit.SECONDS)?.path)
                assertEquals(2, server.requestCount)
            } finally {
                result.cancel()
            }
        }
    }

    private fun newProbe() = HttpIsoAudioTrackProbe(OkHttpClient())

    private fun partial(start: Int, end: Int, total: Int, bytes: ByteArray): MockResponse =
        MockResponse().setResponseCode(206).addHeader("Content-Range", "bytes $start-$end/$total")
            .setBody(Buffer().write(bytes))

    private fun box(type: String, payload: ByteArray): ByteArray = boxHeader(type, 8 + payload.size) + payload

    private fun boxHeader(type: String, bytes: Int): ByteArray =
        ByteBuffer.allocate(8).putInt(bytes).put(type.toByteArray()).array()
}
