package com.amplayer.navidrome.core.playback.media

import com.amplayer.navidrome.core.playback.media.probe.AudioCodec
import com.amplayer.navidrome.core.playback.media.probe.AudioTrackProfile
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

    @Test fun readsAtmosAndStereoTracksFromTailMoovWithinHttpBudget() = runBlocking {
        MockWebServer().use { server ->
            val fileType = box("ftyp", "M4A ".toByteArray())
            val mediaSize = 64L * 1024L * 1024L
            val movieOffset = fileType.size.toLong() + mediaSize
            val stereoAac = audioTrack(
                id = 1,
                type = "mp4a",
                config = box("esds", buildEsdsAacLc44100Stereo(avgBitrate = 256_000)),
                sampleSizes = intArrayOf(743, 743),
                times = intArrayOf(2, 1024),
                rate = 44_100,
            )
            val atmosEc3 = audioTrack(
                id = 2,
                type = "ec-3",
                config = box("dec3", dec3(peakKbps = 768, joc = true)),
                sampleSizes = intArrayOf(3072, 3072),
                times = intArrayOf(2, 1536),
                rate = 48_000,
            )
            val movie = box("moov", stereoAac + atmosEc3)
            val total = movieOffset + movie.size.toLong()
            val slices = listOf(
                0L to fileType.copyOf(8),
                fileType.size.toLong() to boxHeader("mdat", mediaSize.toInt()),
                movieOffset to movie.copyOf(8),
                movieOffset + 8L to movie.copyOfRange(8, movie.size),
            )
            slices.forEach { (offset, bytes) ->
                server.enqueue(partial(offset, offset + bytes.lastIndex.toLong(), total, bytes))
            }

            val tracks = newProbe().tracks(server.url("/rest/download?id=atmos"))
            assertEquals(listOf(1L, 2L), tracks.map { it.trackId })
            assertEquals(AudioCodec.AAC, tracks[0].codec)
            assertEquals(AudioTrackProfile.AAC_LC, tracks[0].profile)
            assertEquals(AudioCodec.EAC3, tracks[1].codec)
            assertEquals(AudioTrackProfile.EAC3_JOC, tracks[1].profile)
            assertEquals(true, tracks[1].dolbyAtmos)
            assertEquals(768_000L, tracks[1].averageBitrateBps)
            assertEquals(slices.size, server.requestCount)
            assertTrue(server.requestCount <= 32)
            assertTrue(slices.sumOf { it.second.size } <= 1024 * 1024)
        }
    }

    @Test fun readsSixtyFourBitMdatAndTailMoovWithinHttpBudget() = runBlocking {
        MockWebServer().use { server ->
            val fileType = box("ftyp", "M4A ".toByteArray())
            val largeMdatTotal = 5L * 1024L * 1024L * 1024L + 16L
            val movieOffset = fileType.size.toLong() + largeMdatTotal
            val alacTrack = audioTrack(
                id = 1,
                type = "alac",
                config = byteArrayOf(),
                sampleSizes = intArrayOf(1024),
                times = intArrayOf(1, 4096),
                rate = 48_000,
            )
            val movie = box("moov", alacTrack)
            val total = movieOffset + movie.size.toLong()
            val mdatHeader64 = boxHeader64("mdat", largeMdatTotal)
            val slices = listOf(
                0L to fileType.copyOf(8),
                fileType.size.toLong() to mdatHeader64.copyOfRange(0, 8),
                fileType.size.toLong() + 8L to mdatHeader64.copyOfRange(8, 16),
                movieOffset to movie.copyOf(8),
                movieOffset + 8L to movie.copyOfRange(8, movie.size),
            )
            slices.forEach { (offset, bytes) ->
                server.enqueue(partial(offset, offset + bytes.lastIndex.toLong(), total, bytes))
            }

            val tracks = newProbe().tracks(server.url("/rest/download?id=large64"))
            assertEquals(AudioCodec.ALAC, tracks.single().codec)
            assertEquals(slices.size, server.requestCount)
            assertTrue(server.requestCount <= 32)
            assertTrue(slices.sumOf { it.second.size } <= 1024 * 1024)
            slices.forEach { (offset, bytes) ->
                val request = requireNotNull(server.takeRequest(1, TimeUnit.SECONDS))
                assertEquals("bytes=$offset-${offset + bytes.lastIndex.toLong()}", request.getHeader("Range"))
            }
        }
    }

    @Test fun readsFragmentedMp4WithinHttpBudgetAndOmitsMeasuredBitrate() = runBlocking {
        MockWebServer().use { server ->
            val fileType = box("ftyp", "M4A ".toByteArray())
            val atmosEc3 = audioTrack(
                id = 3,
                type = "ec-3",
                config = box("dec3", dec3(peakKbps = 768, joc = true)),
                sampleSizes = intArrayOf(3072, 3072),
                times = intArrayOf(2, 1536),
                rate = 48_000,
            )
            val movie = box("moov", atmosEc3)
            val moofOffset = fileType.size.toLong() + movie.size.toLong()
            val moofSize = 16L
            val mdatOffset = moofOffset + moofSize
            val mdatSize = 16L * 1024L * 1024L
            val total = mdatOffset + mdatSize
            val slices = listOf(
                0L to fileType.copyOf(8),
                fileType.size.toLong() to movie.copyOf(8),
                fileType.size.toLong() + 8L to movie.copyOfRange(8, movie.size),
                moofOffset to boxHeader("moof", moofSize.toInt()),
                mdatOffset to boxHeader("mdat", mdatSize.toInt()),
            )
            slices.forEach { (offset, bytes) ->
                server.enqueue(partial(offset, offset + bytes.lastIndex.toLong(), total, bytes))
            }

            val tracks = newProbe().tracks(server.url("/rest/download?id=fragmented"))
            assertEquals(AudioCodec.EAC3, tracks.single().codec)
            assertEquals(AudioTrackProfile.EAC3_JOC, tracks.single().profile)
            assertEquals(true, tracks.single().dolbyAtmos)
            assertNull(tracks.single().averageBitrateBps)
            assertEquals(slices.size, server.requestCount)
            assertTrue(server.requestCount <= 32)
            assertTrue(slices.sumOf { it.second.size } <= 1024 * 1024)
        }
    }

    private fun newProbe() = HttpIsoAudioTrackProbe(OkHttpClient())

    private fun partial(start: Int, end: Int, total: Int, bytes: ByteArray): MockResponse =
        partial(start.toLong(), end.toLong(), total.toLong(), bytes)

    private fun partial(start: Long, end: Long, total: Long, bytes: ByteArray): MockResponse =
        MockResponse().setResponseCode(206).addHeader("Content-Range", "bytes $start-$end/$total")
            .setBody(Buffer().write(bytes))

    private fun audioTrack(
        id: Int,
        type: String,
        config: ByteArray,
        sampleSizes: IntArray,
        times: IntArray,
        rate: Int,
    ): ByteArray {
        val stsd = box("stsd", ints(0, 1) + box(type, ByteArray(28) + config))
        val stsz = box("stsz", ints(0, 0, sampleSizes.size, *sampleSizes))
        val stts = box("stts", ints(0, times.size / 2, *times))
        val table = box("minf", box("stbl", stsd + stsz + stts))
        val header = box("mdhd", ints(0, 0, 0, rate, 99999)) + box("hdlr", ints(0, 0) + "soun".toByteArray())
        return box("trak", box("tkhd", ints(0, 0, 0, id)) + box("mdia", header + table))
    }

    private fun buildEsdsAacLc44100Stereo(avgBitrate: Int): ByteArray {
        val asc = byteArrayOf(0x12, 0x10)
        val decSpecificInfo = byteArrayOf(0x05, asc.size.toByte()) + asc
        val decConfigBody = ByteBuffer.allocate(13 + decSpecificInfo.size).apply {
            put(0x40)
            put(0x15)
            put(0); put(0); put(0)
            putInt(avgBitrate)
            putInt(avgBitrate)
            put(decSpecificInfo)
        }.array()
        val decConfig = byteArrayOf(0x04, decConfigBody.size.toByte()) + decConfigBody
        val esBody = byteArrayOf(0x00, 0x01, 0x00) + decConfig
        val esDesc = byteArrayOf(0x03, esBody.size.toByte()) + esBody
        return ints(0) + esDesc
    }

    private fun dec3(peakKbps: Int, joc: Boolean): ByteArray {
        val bits = mutableListOf<Int>()
        fun put(value: Int, count: Int) {
            for (i in count - 1 downTo 0) bits.add(if (i < 32) (value ushr i) and 1 else 0)
        }
        put(peakKbps, 13); put(0, 3)
        put(0, 2); put(16, 5); put(0, 5); put(7, 3); put(1, 1)
        put(0, 3); put(0, 4); put(0, 1)
        if (joc) { put(1, 8); put(16, 8) }
        while (bits.size % 8 != 0) bits.add(0)
        return bits.chunked(8).map { part -> part.fold(0) { byte, bit -> byte * 2 + bit }.toByte() }.toByteArray()
    }

    private fun ints(vararg values: Int): ByteArray = ByteBuffer.allocate(values.size * 4).apply {
        values.forEach { putInt(it) }
    }.array()

    private fun box(type: String, payload: ByteArray): ByteArray = boxHeader(type, 8 + payload.size) + payload

    private fun boxHeader(type: String, bytes: Int): ByteArray =
        ByteBuffer.allocate(8).putInt(bytes).put(type.toByteArray()).array()

    private fun boxHeader64(type: String, bytes: Long): ByteArray =
        ByteBuffer.allocate(16).putInt(1).put(type.toByteArray()).putLong(bytes).array()
}
