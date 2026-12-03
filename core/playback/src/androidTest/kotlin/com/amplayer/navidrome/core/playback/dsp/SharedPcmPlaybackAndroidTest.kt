package com.amplayer.navidrome.core.playback.dsp

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.ContentDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import androidx.media3.exoplayer.audio.ForwardingAudioOutput
import androidx.media3.exoplayer.audio.ForwardingAudioOutputProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.cache.AudioCacheKeyFactory
import com.amplayer.navidrome.core.playback.cache.PlaybackStreamRequest
import com.amplayer.navidrome.core.playback.cache.PlaybackStreamUri
import com.amplayer.navidrome.core.playback.download.AudioRouteTarget
import com.amplayer.navidrome.core.playback.download.UnifiedAudioDataSourceFactory
import com.amplayer.navidrome.core.playback.stream.SubsonicMediaSourceFactory
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.roundToInt
import kotlin.math.sin

@UnstableApi
@RunWith(AndroidJUnit4::class)
class SharedPcmPlaybackAndroidTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test
    fun contentOriginalTranscodedCachedAndDownloadedItemsUseTheSameFloatAndDspPath() {
        for (direct in listOf(true, false)) {
            val directory = context.cacheDir.resolve("pcm-fixture-${System.nanoTime()}").apply { mkdirs() }
            val database = StandaloneDatabaseProvider(context)
            val cache = SimpleCache(directory.resolve("cache"), NoOpCacheEvictor(), database)
            try {
                val downloaded = directory.resolve("download.wav").apply { writeBytes(wav()) }
                val local = "content://com.amplayer.navidrome.core.playback.test.pcm/disc.wav"
                val original = stream("original")
                val transcoded = stream("transcoded", TranscodeProfile.DataSaver)
                val cached = stream("cached")
                val download = stream("download")
                val networkOpens = mutableSetOf<String>()
                val upstream = DataSource.Factory {
                    ByteArrayDataSource { uri ->
                        networkOpens += requireNotNull(PlaybackStreamUri.decode(uri.toString())).songId
                        wav()
                    }
                }
                val keyFactory = AudioCacheKeyFactory()
                CacheWriter(
                    CacheDataSource.Factory().setCache(cache)
                        .setCacheKeyFactory(keyFactory).setUpstreamDataSourceFactory(upstream).createDataSource(),
                    DataSpec(Uri.parse(cached), 0, wav().size.toLong()), null, null,
                ).cache()
                networkOpens.clear()
                val routing = UnifiedAudioDataSourceFactory(
                    simpleCache = cache,
                    remoteUpstreamFactory = upstream,
                    cacheKeyFactory = keyFactory,
                    offlineFileLookup = { _, id -> downloaded.takeIf { id == "download" } },
                    isOfflineMode = { false },
                    contentDataSourceFactory = DataSource.Factory { ContentDataSource(context) },
                )
                assertEquals(AudioRouteTarget.LOCAL_CONTENT_URI, routing.resolvePlan(local).target)
                assertEquals(AudioRouteTarget.LOCAL_OFFLINE_FILE, routing.resolvePlan(download).target)
                val sources = listOf(local, original, transcoded, cached, download)
                val captured = play(
                    sources.map { MediaItem.fromUri(it) },
                    SubsonicMediaSourceFactory(routing),
                    direct,
                )
                assertEquals(setOf("original", "transcoded"), networkOpens)
                assertEquals(listOf(C.ENCODING_PCM_FLOAT), captured.encodings)
                assertEquals(setOf(if (direct) PlaybackParameters.DEFAULT else PlaybackParameters(1.25f, 1f)), captured.playbackParameters)
                assertEquals(sources.size * FRAMES * Float.SIZE_BYTES, captured.bytes.size)
                val samples = ByteBuffer.wrap(captured.bytes).order(ByteOrder.nativeOrder()).asFloatBuffer()
                for (track in sources.indices) {
                    for (frame in if (track == 0) SAMPLE_RATE / 20 until FRAMES else 0 until FRAMES) {
                        val expected = sample(frame) / 8388608f * if (direct) 1f else 0.5f
                        assertEquals("Direct=$direct track=$track frame=$frame", expected, samples[track * FRAMES + frame], 1e-7f)
                    }
                }
            } finally {
                cache.release()
                database.close()
                directory.deleteRecursively()
            }
        }
    }

    @Test
    fun contiguousCueClipsUseOneFloatAudioTrack() {
        val directory = context.cacheDir.resolve("cue-pcm-fixture-${System.nanoTime()}").apply { mkdirs() }
        val database = StandaloneDatabaseProvider(context)
        val cache = SimpleCache(directory.resolve("cache"), NoOpCacheEvictor(), database)
        try {
            val routing = UnifiedAudioDataSourceFactory(
                simpleCache = cache,
                remoteUpstreamFactory = DataSource.Factory { error("Unexpected network access") },
                offlineFileLookup = { _, _ -> null },
                isOfflineMode = { true },
                contentDataSourceFactory = DataSource.Factory { ContentDataSource(context) },
            )
            val uri = "content://com.amplayer.navidrome.core.playback.test.pcm/cue.wav"
            val cueBoundaryMs = FRAMES * 1000L / SAMPLE_RATE
            val items = listOf(
                MediaItem.ClippingConfiguration.Builder().setEndPositionMs(cueBoundaryMs).build(),
                MediaItem.ClippingConfiguration.Builder().setStartPositionMs(cueBoundaryMs).build(),
            ).map { MediaItem.Builder().setUri(uri).setClippingConfiguration(it).build() }
            val captured = play(items, SubsonicMediaSourceFactory(routing), direct = true)
            assertEquals(listOf(C.ENCODING_PCM_FLOAT), captured.encodings)
            assertEquals(2 * FRAMES * Float.SIZE_BYTES, captured.bytes.size)
            val samples = ByteBuffer.wrap(captured.bytes).order(ByteOrder.nativeOrder()).asFloatBuffer()
            for (frame in SAMPLE_RATE / 20 until 2 * FRAMES) {
                assertEquals("frame=$frame", sample(frame % FRAMES) / 8388608f, samples[frame], 1e-7f)
            }
        } finally {
            cache.release()
            database.close()
            directory.deleteRecursively()
        }
    }

    private fun play(items: List<MediaItem>, sources: SubsonicMediaSourceFactory, direct: Boolean): Capture {
        val capture = ByteArrayOutputStream()
        val encodings = mutableListOf<Int>()
        val effectiveParameters = mutableSetOf<PlaybackParameters>()
        val finished = CountDownLatch(1)
        var error: PlaybackException? = null
        var player: ExoPlayer? = null
        instrumentation.runOnMainSync {
            val gain = ReplayGainAudioProcessor().apply {
                setLinearGain(0.5)
                directBypass = direct
            }
            player = ExoPlayer.Builder(context, AmRenderersFactory(context, gain) {
                object : ForwardingAudioOutputProvider(AudioTrackAudioOutputProvider.Builder(it).build()) {
                    override fun getAudioOutput(config: AudioOutputProvider.OutputConfig): AudioOutput {
                        encodings.add(config.encoding)
                        return object : ForwardingAudioOutput(super.getAudioOutput(config)) {
                            override fun write(buffer: ByteBuffer, encodedAccessUnitCount: Int, presentationTimeUs: Long): Boolean {
                                val start = buffer.position()
                                effectiveParameters += playbackParameters
                                val complete = super.write(buffer, encodedAccessUnitCount, presentationTimeUs)
                                val written = buffer.duplicate().apply { position(start); limit(buffer.position()) }
                                capture.write(ByteArray(written.remaining()).also(written::get))
                                return complete
                            }
                        }
                    }
                }
            }).setMediaSourceFactory(sources).build().apply {
                addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState == Player.STATE_ENDED) finished.countDown()
                    }

                    override fun onPlayerError(playbackError: PlaybackException) {
                        error = playbackError
                        finished.countDown()
                    }
                })
                setMediaItems(items)
                if (!direct) setPlaybackParameters(PlaybackParameters(1.25f, 1f))
                prepare()
                play()
            }
        }
        try {
            assertTrue("Playback timed out", finished.await(20, TimeUnit.SECONDS))
            assertNull(error?.stackTraceToString(), error)
        } finally {
            instrumentation.runOnMainSync { player?.release() }
        }
        assertFalse(encodings.isEmpty())
        return Capture(capture.toByteArray(), encodings, effectiveParameters)
    }

    private data class Capture(
        val bytes: ByteArray,
        val encodings: List<Int>,
        val playbackParameters: Set<PlaybackParameters>,
    )

    private fun stream(id: String, profile: TranscodeProfile = TranscodeProfile.WiFiDefault): String =
        PlaybackStreamUri.encode(PlaybackStreamRequest(ServerId("fixture"), id, profile))
}

/** Documents-style content URI backed by a seekable file descriptor. */
class PlaybackPcmFixtureProvider : ContentProvider() {
    override fun onCreate(): Boolean = true
    override fun getType(uri: Uri): String = "audio/wav"
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val file = File.createTempFile("pcm-fixture-", ".wav", requireNotNull(context).cacheDir)
        file.writeBytes(wav(if (uri.lastPathSegment == "cue.wav") 2 * FRAMES else FRAMES))
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).also { file.delete() }
    }
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}

private const val SAMPLE_RATE = 48_000
private const val FRAMES = SAMPLE_RATE / 4

private fun sample(frame: Int): Int = when (frame) {
    0 -> 2_500_000
    FRAMES - 1 -> -2_500_000
    else -> (sin(frame * 2 * Math.PI * 440 / SAMPLE_RATE) * 1_000_000).roundToInt()
}

private fun wav(frames: Int = FRAMES): ByteArray {
    val dataSize = frames * 3
    return ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray()).putInt(36 + dataSize).put("WAVEfmt ".toByteArray())
        putInt(16).putShort(1).putShort(1).putInt(SAMPLE_RATE).putInt(SAMPLE_RATE * 3).putShort(3).putShort(24)
        put("data".toByteArray()).putInt(dataSize)
        repeat(frames) { frame ->
            val value = sample(frame % FRAMES)
            put(value.toByte()).put((value shr 8).toByte()).put((value shr 16).toByte())
        }
    }.array()
}
