package com.amplayer.navidrome.benchmark

import android.util.Base64
import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer

/**
 * Self-contained loopback (`127.0.0.1`) OpenSubsonic fixture server hosted inside the `:benchmark`
 * instrumentation process so Macrobenchmark journeys have deterministic playable WAV audio,
 * OpenSubsonic v2 synced lyrics, and a 3-track Up Next queue with zero external network reliance.
 */
internal class BenchmarkMockSubsonicServer : AutoCloseable {

    private val wavBytes: ByteArray = generateSineWaveWav(durationSec = TRACK_DURATION_SEC)
    private val server = MockWebServer().apply {
        dispatcher = BenchmarkSubsonicDispatcher(wavBytes)
    }

    val baseUrl: String
        get() = "http://127.0.0.1:${server.port}/"

    fun start(): BenchmarkMockSubsonicServer {
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        return this
    }

    override fun close() {
        runCatching { server.shutdown() }
    }

    companion object {
        const val USERNAME = "bench"
        const val SECRET = "benchPass"
        const val ALBUM_ID = "al-bench"
        const val ALBUM_NAME = "Benchmark Resonance"
        const val FIRST_TRACK_TITLE = "Benchmark Prelude I"
        private const val TRACK_DURATION_SEC = 30
        private const val SAMPLE_RATE_HZ = 16_000

        // 1x1 deep indigo PNG for deterministic cover artwork & ambient palette extraction.
        private const val COVER_PNG_BASE64 =
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkWPjfDwAEfQHzbpFsPDAAAAAElFTkSuQmCC"

        private fun generateSineWaveWav(
            durationSec: Int,
            sampleRateHz: Int = SAMPLE_RATE_HZ,
            frequencyHz: Double = 440.0,
            amplitude: Double = 0.04,
        ): ByteArray {
            val numSamples = durationSec * sampleRateHz
            val dataSize = numSamples * 2 // 16-bit mono PCM
            val fileSizeMinus8 = 36 + dataSize

            val buffer = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN)
            buffer.put('R'.code.toByte())
            buffer.put('I'.code.toByte())
            buffer.put('F'.code.toByte())
            buffer.put('F'.code.toByte())
            buffer.putInt(fileSizeMinus8)
            buffer.put('W'.code.toByte())
            buffer.put('A'.code.toByte())
            buffer.put('V'.code.toByte())
            buffer.put('E'.code.toByte())

            buffer.put('f'.code.toByte())
            buffer.put('m'.code.toByte())
            buffer.put('t'.code.toByte())
            buffer.put(' '.code.toByte())
            buffer.putInt(16)
            buffer.putShort(1) // PCM
            buffer.putShort(1) // Mono
            buffer.putInt(sampleRateHz)
            buffer.putInt(sampleRateHz * 2)
            buffer.putShort(2)
            buffer.putShort(16)

            buffer.put('d'.code.toByte())
            buffer.put('a'.code.toByte())
            buffer.put('t'.code.toByte())
            buffer.put('a'.code.toByte())
            buffer.putInt(dataSize)

            val angularFreq = 2.0 * PI * frequencyHz / sampleRateHz
            for (i in 0 until numSamples) {
                val sample = (sin(angularFreq * i) * amplitude * Short.MAX_VALUE).toInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                    .toShort()
                buffer.putShort(sample)
            }
            return buffer.array()
        }
    }

    private class BenchmarkSubsonicDispatcher(
        private val wavBytes: ByteArray,
    ) : Dispatcher() {

        private val coverPngBytes: ByteArray = Base64.decode(COVER_PNG_BASE64, Base64.DEFAULT)

        override fun dispatch(request: RecordedRequest): MockResponse {
            val path = request.requestUrl?.encodedPath.orEmpty()
            return when {
                path.endsWith("/rest/getOpenSubsonicExtensions") -> json(
                    """
                    {
                      "subsonic-response": {
                        "status": "ok",
                        "version": "1.16.1",
                        "type": "navidrome",
                        "serverVersion": "0.64.2",
                        "openSubsonic": true,
                        "openSubsonicExtensions": [
                          {"name": "formPost", "versions": [1]},
                          {"name": "transcodeOffset", "versions": [1]},
                          {"name": "songLyrics", "versions": [1, 2]}
                        ]
                      }
                    }
                    """.trimIndent(),
                )

                path.endsWith("/rest/ping") -> json(
                    """{"subsonic-response":{"status":"ok","version":"1.16.1","type":"navidrome","serverVersion":"0.64.2","openSubsonic":true}}""",
                )

                path.endsWith("/rest/getAlbumList2") -> {
                    val offset = extractParam(request, "offset")?.toIntOrNull() ?: 0
                    val albums = if (offset == 0) {
                        """
                        [
                          {
                            "id": "$ALBUM_ID",
                            "name": "$ALBUM_NAME",
                            "artist": "WeiloX Ensemble",
                            "artistId": "ar-bench",
                            "displayArtist": "WeiloX Ensemble",
                            "artists": [{"id": "ar-bench", "name": "WeiloX Ensemble"}],
                            "coverArt": "$ALBUM_ID",
                            "songCount": 3,
                            "duration": ${TRACK_DURATION_SEC * 3},
                            "year": 2026,
                            "genre": "Electronic",
                            "genres": [{"name": "Electronic"}]
                          }
                        ]
                        """.trimIndent()
                    } else {
                        "[]"
                    }
                    json("""{"subsonic-response":{"status":"ok","version":"1.16.1","openSubsonic":true,"albumList2":{"album":$albums}}}""")
                }

                path.endsWith("/rest/getAlbum") -> json(
                    """
                    {
                      "subsonic-response": {
                        "status": "ok",
                        "version": "1.16.1",
                        "openSubsonic": true,
                        "album": {
                          "id": "$ALBUM_ID",
                          "name": "$ALBUM_NAME",
                          "artist": "WeiloX Ensemble",
                          "artistId": "ar-bench",
                          "displayArtist": "WeiloX Ensemble",
                          "coverArt": "$ALBUM_ID",
                          "songCount": 3,
                          "duration": ${TRACK_DURATION_SEC * 3},
                          "year": 2026,
                          "genre": "Electronic",
                          "song": [
                            {
                              "id": "sg-bench-1",
                              "title": "$FIRST_TRACK_TITLE",
                              "album": "$ALBUM_NAME",
                              "albumId": "$ALBUM_ID",
                              "artist": "WeiloX Ensemble",
                              "artistId": "ar-bench",
                              "coverArt": "$ALBUM_ID",
                              "track": 1,
                              "discNumber": 1,
                              "duration": $TRACK_DURATION_SEC,
                              "suffix": "flac",
                              "contentType": "audio/wav",
                              "bitDepth": 24,
                              "samplingRate": 96000
                            },
                            {
                              "id": "sg-bench-2",
                              "title": "Fluid Refraction II",
                              "album": "$ALBUM_NAME",
                              "albumId": "$ALBUM_ID",
                              "artist": "WeiloX Ensemble",
                              "artistId": "ar-bench",
                              "coverArt": "$ALBUM_ID",
                              "track": 2,
                              "discNumber": 1,
                              "duration": $TRACK_DURATION_SEC,
                              "suffix": "flac",
                              "contentType": "audio/wav",
                              "bitDepth": 24,
                              "samplingRate": 96000
                            },
                            {
                              "id": "sg-bench-3",
                              "title": "Kinetic Horizon III",
                              "album": "$ALBUM_NAME",
                              "albumId": "$ALBUM_ID",
                              "artist": "WeiloX Ensemble",
                              "artistId": "ar-bench",
                              "coverArt": "$ALBUM_ID",
                              "track": 3,
                              "discNumber": 1,
                              "duration": $TRACK_DURATION_SEC,
                              "suffix": "flac",
                              "contentType": "audio/wav",
                              "bitDepth": 16,
                              "samplingRate": 44100
                            }
                          ]
                        }
                      }
                    }
                    """.trimIndent(),
                )

                path.endsWith("/rest/getLyricsBySongId") -> json(
                    """
                    {
                      "subsonic-response": {
                        "status": "ok",
                        "version": "1.16.1",
                        "openSubsonic": true,
                        "lyricsList": {
                          "structuredLyrics": [
                            {
                              "displayArtist": "WeiloX Ensemble",
                              "displayTitle": "$FIRST_TRACK_TITLE",
                              "lang": "en",
                              "offset": 0,
                              "synced": true,
                              "line": [
                                {"start": 0, "end": 4000, "value": "Morning light bends through the liquid glass"},
                                {"start": 4200, "end": 8500, "value": "Steady frames glide across the silent stage"},
                                {"start": 8800, "end": 13200, "value": "Harmonics shimmer in the evening haze"},
                                {"start": 13500, "end": 18000, "value": "Every chord settles in effortless motion"},
                                {"start": 18400, "end": 23000, "value": "Carry the rhythm from prelude to horizon"},
                                {"start": 23400, "end": 29000, "value": "Quiet echoes fade into midnight indigo"}
                              ]
                            },
                            {
                              "displayArtist": "WeiloX Ensemble",
                              "displayTitle": "$FIRST_TRACK_TITLE",
                              "lang": "zh",
                              "offset": 0,
                              "synced": true,
                              "line": [
                                {"start": 0, "value": "晨光折射于液态玻璃之中"},
                                {"start": 4200, "value": "稳定帧率掠过静谧舞台"},
                                {"start": 8800, "value": "泛音在暮色微光里轻颤"},
                                {"start": 13500, "value": "每一段和弦都顺滑落位"},
                                {"start": 18400, "value": "带着律动从序曲驶向地平线"},
                                {"start": 23400, "value": "余韵渐隐于午夜靛蓝"}
                              ]
                            }
                          ]
                        }
                      }
                    }
                    """.trimIndent(),
                )

                path.endsWith("/rest/getLyrics") -> json(
                    """
                    {
                      "subsonic-response": {
                        "status": "ok",
                        "version": "1.16.1",
                        "openSubsonic": true,
                        "lyrics": {
                          "artist": "WeiloX Ensemble",
                          "title": "$FIRST_TRACK_TITLE",
                          "value": "Morning light bends through the liquid glass\nSteady frames glide across the silent stage\nHarmonics shimmer in the evening haze"
                        }
                      }
                    }
                    """.trimIndent(),
                )

                path.endsWith("/rest/stream") -> MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "audio/wav")
                    .addHeader("Accept-Ranges", "bytes")
                    .setBody(Buffer().write(wavBytes))

                path.endsWith("/rest/getSimilarSongs2") -> json(
                    """
                    {
                      "subsonic-response": {
                        "status": "ok",
                        "version": "1.16.1",
                        "openSubsonic": true,
                        "similarSongs2": {
                          "song": [
                            {
                              "id": "sg-bench-auto-1",
                              "title": "Nocturne Drift IV",
                              "album": "$ALBUM_NAME",
                              "albumId": "$ALBUM_ID",
                              "artist": "WeiloX Ensemble",
                              "artistId": "ar-bench",
                              "coverArt": "$ALBUM_ID",
                              "duration": $TRACK_DURATION_SEC,
                              "suffix": "wav",
                              "contentType": "audio/wav"
                            }
                          ]
                        }
                      }
                    }
                    """.trimIndent(),
                )

                path.endsWith("/rest/getArtists") -> json(
                    """{"subsonic-response":{"status":"ok","version":"1.16.1","artists":{"index":[]}}}""",
                )

                path.endsWith("/rest/getPlaylists") -> json(
                    """{"subsonic-response":{"status":"ok","version":"1.16.1","playlists":{"playlist":[]}}}""",
                )

                path.endsWith("/rest/getGenres") -> json(
                    """{"subsonic-response":{"status":"ok","version":"1.16.1","genres":{"genre":[{"value":"Electronic","songCount":3,"albumCount":1}]}}}""",
                )

                path.endsWith("/rest/getStarred2") -> json(
                    """{"subsonic-response":{"status":"ok","version":"1.16.1","starred2":{}}}""",
                )

                path.endsWith("/rest/getMusicFolders") -> json(
                    """{"subsonic-response":{"status":"ok","version":"1.16.1","musicFolders":{"musicFolder":[{"id":"1","name":"Benchmark"}]}}}""",
                )

                path.endsWith("/rest/getCoverArt") -> MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "image/png")
                    .setBody(Buffer().write(coverPngBytes))

                else -> MockResponse().setResponseCode(404)
            }
        }

        private fun extractParam(request: RecordedRequest, name: String): String? {
            request.requestUrl?.queryParameter(name)?.let { return it }
            val bodyText = request.body.clone().readUtf8()
            return bodyText.split('&')
                .mapNotNull { pair ->
                    val idx = pair.indexOf('=')
                    if (idx > 0) pair.substring(0, idx) to pair.substring(idx + 1) else null
                }
                .firstOrNull { it.first == name }
                ?.second
        }

        private fun json(body: String): MockResponse =
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json; charset=utf-8")
                .setBody(body)
    }
}
