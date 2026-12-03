package com.amplayer.navidrome.stage3

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioOutputProvider.OutputConfig
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import androidx.media3.exoplayer.audio.ForwardingAudioOutput
import androidx.media3.exoplayer.audio.ForwardingAudioOutputProvider
import androidx.media3.exoplayer.source.UnrecognizedInputFormatException
import androidx.test.platform.app.InstrumentationRegistry
import com.amplayer.navidrome.core.playback.download.UnifiedAudioDataSourceFactory
import com.amplayer.navidrome.core.playback.dsp.ReplayGainAudioProcessor
import com.amplayer.navidrome.core.playback.stream.SubsonicMediaSourceFactory
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

@UnstableApi
@RunWith(Parameterized::class)
class Stage3FormatTest(private val fixture: String, private val extension: String, private val http: Boolean) {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val directory = File(context.cacheDir, "stage3-fixtures")
    private val highResolutionFixture = fixture in setOf("float", "wav24", "aifc")

    @Test
    fun playlistPcmAndSeek() {
        if (fixture == "wavpack" || fixture == "dsd") {
            val name = if (fixture == "dsd") "dsd.dsf" else "wavpack-0.wv"
            val result = play(listOf(name), expectUnrecognized = true)
            assertEquals(0, result.pcm.size)
            return
        }
        val files = (0..1).map { "$fixture-$it.$extension" }
        val paddedCodec = fixture in setOf("aac", "opus")
        val reference = if (paddedCodec) {
            read("$fixture-0.s16") + read("$fixture-1.s16")
        } else {
            read(if (highResolutionFixture) "signal.s32" else "signal.s16")
        }
        val result = play(files)
        verify(result, reference)
        if (paddedCodec) {
            val direct = play(files, direct = true, seekAfterEndMs = 250)
            val firstEnd = checkNotNull(direct.firstEndBytes)
            verify(direct.copy(pcm = direct.pcm.copyOfRange(0, firstEnd)), reference)
            val afterSeek = direct.copy(pcm = direct.pcm.copyOfRange(firstEnd, direct.pcm.size))
            val secondTrack = read("$fixture-1.s16")
            val start = (secondTrack.size - afterSeek.pcm.size) / 4
            // Media3 handles compressed seeks at packet boundaries. Ogg Opus can additionally
            // advance by its seek preroll (80 ms). Compare the tail after the decoder settles.
            val preroll = if (fixture == "opus") 3840 else 0
            assertTrue("Post-EOS seek started at frame $start", start in 10976..(13024 + preroll))
            verify(afterSeek, secondTrack.copyOfRange(start * 4, secondTrack.size), afterCompressedSeek = true)
            verify(play(files + "silence.wav"), reference + ByteArray(4800 * 4))
        }
        when (fixture) {
            "aac" -> {
                assertEquals(listOf(1024, 1024), result.formats.take(2).map { it.encoderDelay })
                assertEquals(listOf(3, 837), result.formats.take(2).map { it.encoderPadding })
            }
            "opus" -> {
                assertEquals(listOf(312L, 312L), result.formats.take(2).map {
                    ByteBuffer.wrap(it.initializationData[1]).order(ByteOrder.nativeOrder()).long * 48000 / 1_000_000_000L
                })
                assertEquals(listOf(395, 397), result.formats.take(2).map { it.encoderPadding })
            }
        }
        if (fixture in setOf("wav", "wav24", "float", "aiff", "aifc", "flac", "alac")) {
            val width = if (highResolutionFixture) 8 else 4
            val seek = play(listOf(files[0]), seekMs = 250)
            val start = FIRST_FRAMES - seek.pcm.size / outputFrameSize(seek)
            val permittedDrift = when (fixture) {
                "flac" -> 4607
                "alac" -> 4095
                // ProgressiveMediaPeriod may seek in an already buffered PCM chunk.
                "aiff", "aifc" -> 1023
                else -> 0
            }
            assertTrue("Seek started at frame $start", start in 12000..(12000 + permittedDrift))
            verify(seek, reference.copyOfRange(start * width, FIRST_FRAMES * width))
        }
    }

    private fun read(name: String) = File(directory, name).readBytes()

    private data class Capture(
        val pcm: ByteArray,
        val outputs: List<OutputConfig>,
        val formats: List<Format>,
        val firstEndBytes: Int?,
    )

    private fun play(
        names: List<String>, seekMs: Long = 0, expectUnrecognized: Boolean = false,
        direct: Boolean = false, seekAfterEndMs: Long? = null,
    ): Capture {
        val url = InstrumentationRegistry.getArguments().getString("fixtureHttp")
        val media = names.map {
            val uri = if (http) Uri.parse("${checkNotNull(url)}/$it") else Uri.fromFile(File(directory, it))
            MediaItem.Builder().setMediaId(it).setUri(uri).build()
        }
        val database = StandaloneDatabaseProvider(context)
        val cacheDir = File.createTempFile("format-test", null, context.cacheDir).apply { delete() }
        val cache = SimpleCache(cacheDir, NoOpCacheEvictor(), database)
        val sources = UnifiedAudioDataSourceFactory(
            cache, DefaultHttpDataSource.Factory(), offlineFileLookup = { _, _ -> null },
            isOfflineMode = { false }, isStreamCacheEnabled = { false },
        )
        val pcm = ByteArrayOutputStream()
        val outputs = mutableListOf<OutputConfig>()
        val inputFormats = linkedMapOf<Int, Format>()
        val decoders = mutableListOf<String>()
        val completed = CountDownLatch(1)
        var error: PlaybackException? = null
        var firstEndBytes: Int? = null
        var player: ExoPlayer? = null
        try {
            instrumentation.runOnMainSync {
                val outputsProvider = object : ForwardingAudioOutputProvider(
                    AudioTrackAudioOutputProvider.Builder(context).build(),
                ) {
                    override fun getAudioOutput(config: OutputConfig): AudioOutput {
                        outputs += config
                        return object : ForwardingAudioOutput(super.getAudioOutput(config)) {
                            override fun write(buffer: ByteBuffer, frames: Int, timestampUs: Long): Boolean {
                                val start = buffer.position()
                                val written = super.write(buffer, frames, timestampUs)
                                val end = buffer.position()
                                if (end > start) {
                                    val bytes = ByteArray(end - start)
                                    buffer.duplicate().apply { position(start); limit(end) }.get(bytes)
                                    pcm.write(bytes)
                                }
                                return written
                            }
                        }
                    }
                }
                // Kotlin internal in :core:playback. Use its JVM constructor without adding a production test hook.
                val gain = ReplayGainAudioProcessor().apply {
                    if (direct) {
                        setLinearGain(0.5)
                        // This instrumentation module is outside :core:playback's Kotlin friend paths.
                        javaClass.getDeclaredField("directBypass").apply { isAccessible = true }.setBoolean(this, true)
                    }
                }
                val createOutput: (Context) -> AudioOutputProvider = { outputsProvider }
                val onOutputCreated: (AudioOutput) -> Unit = {}
                val factory = Class.forName("com.amplayer.navidrome.core.playback.dsp.AmRenderersFactory")
                    .getConstructor(Context::class.java, ReplayGainAudioProcessor::class.java,
                        Function1::class.java, Function1::class.java, Function1::class.java)
                    .newInstance(context, gain, onOutputCreated, null, createOutput) as DefaultRenderersFactory
                player = ExoPlayer.Builder(context, factory)
                    .setMediaSourceFactory(SubsonicMediaSourceFactory(sources))
                    .build().apply {
                        addAnalyticsListener(object : AnalyticsListener {
                            override fun onAudioInputFormatChanged(
                                eventTime: AnalyticsListener.EventTime, format: Format, decoderReuseEvaluation: DecoderReuseEvaluation?,
                            ) { inputFormats[eventTime.windowIndex] = format }

                            override fun onAudioDecoderInitialized(
                                eventTime: AnalyticsListener.EventTime, decoderName: String,
                                initializedTimestampMs: Long, initializationDurationMs: Long,
                            ) { decoders += decoderName }
                        })
                        addListener(object : Player.Listener {
                            override fun onPlaybackStateChanged(playbackState: Int) {
                                if (playbackState != Player.STATE_ENDED) return
                                if (seekAfterEndMs != null && firstEndBytes == null) {
                                    firstEndBytes = pcm.size()
                                    val active = checkNotNull(player)
                                    active.seekTo(active.currentMediaItemIndex, seekAfterEndMs)
                                    active.play()
                                } else {
                                    completed.countDown()
                                }
                            }
                            override fun onPlayerError(playbackError: PlaybackException) {
                                error = playbackError
                                completed.countDown()
                            }
                        })
                        setMediaItems(media, 0, seekMs)
                        prepare()
                        play()
                    }
            }
            assertTrue("Timed out playing $names at $seekMs ms", completed.await(25, TimeUnit.SECONDS))
            if (expectUnrecognized) {
                assertTrue("Expected UnrecognizedInputFormatException for $names, got ${error?.cause}",
                    error?.cause is UnrecognizedInputFormatException)
            } else {
                error?.let { throw AssertionError("Playback failed for $names at $seekMs ms", it) }
            }
        } finally {
            instrumentation.runOnMainSync { player?.release() }
            cache.release()
            database.close()
            cacheDir.deleteRecursively()
        }
        Log.i("Stage3Formats", "files=$names http=$http seek=$seekMs direct=$direct " +
            "decoders=$decoders output=${outputs.map { "${it.encoding}/${it.sampleRate}/${it.channelMask}" }} " +
            "input=${inputFormats.values.map { "${it.sampleMimeType}/${it.pcmEncoding}/${it.encoderDelay}/${it.encoderPadding}" }} " +
            "bytes=${pcm.size()} firstEndBytes=$firstEndBytes")
        return Capture(pcm.toByteArray(), outputs, inputFormats.values.toList(), firstEndBytes)
    }

    private fun outputFrameSize(result: Capture): Int = when (result.outputs.first().encoding) {
        C.ENCODING_PCM_FLOAT -> 8
        C.ENCODING_PCM_16BIT -> 4
        else -> error("Unexpected PCM format ${result.outputs.first().encoding}")
    }

    private fun verify(result: Capture, reference: ByteArray, afterCompressedSeek: Boolean = false) {
        val skipFrames = if (afterCompressedSeek) 4800 else 960
        assertTrue("No AudioTrack configuration", result.outputs.isNotEmpty())
        val floatOutput = outputFrameSize(result) == 8
        if (highResolutionFixture) assertTrue("Expected float AudioTrack output", floatOutput)
        if (fixture in setOf("opus", "aac")) assertEquals(false, floatOutput)
        result.outputs.forEach {
            assertEquals(48000, it.sampleRate)
            assertEquals(android.media.AudioFormat.CHANNEL_OUT_STEREO, it.channelMask)
            assertEquals(false, it.isOffload)
            assertEquals(if (floatOutput) C.ENCODING_PCM_FLOAT else C.ENCODING_PCM_16BIT, it.encoding)
        }
        val bytesPerFrame = outputFrameSize(result)
        val referenceWidth = if (highResolutionFixture) 8 else 4
        assertEquals("Frame count (first track ends at $FIRST_FRAMES)", reference.size / referenceWidth,
            result.pcm.size / bytesPerFrame)
        assertEquals(0, result.pcm.size % bytesPerFrame)
        val actual = ByteBuffer.wrap(result.pcm).order(ByteOrder.LITTLE_ENDIAN)
        val expected = ByteBuffer.wrap(reference).order(ByteOrder.LITTLE_ENDIAN)
        // DefaultAudioSink applies one 20 ms gain ramp at output startup. The two-track
        // comparison still checks sample positions and levels through the entire transition.
        actual.position(skipFrames * bytesPerFrame)
        expected.position(skipFrames * referenceWidth)
        if (floatOutput) {
            repeat(expected.remaining() / (referenceWidth / 2)) { offset ->
                val i = offset + 2 * skipFrames
                val value = if (highResolutionFixture) expected.int / 2147483648.0f else expected.short / 32768.0f
                val sample = actual.float
                if (value != sample) throw AssertionError("PCM at frame ${i / 2}, channel ${i % 2}: $sample != $value")
            }
        } else if (fixture == "aac" || fixture == "opus") {
            var maxError = 0
            var sumSquares = 0.0
            val comparedSamples = expected.remaining() / 2
            repeat(comparedSamples) {
                val error = abs(expected.short.toInt() - actual.short.toInt())
                maxError = maxOf(maxError, error)
                sumSquares += error.toDouble() * error
            }
            val rmsError = sqrt(sumSquares / comparedSamples)
            // The platform AAC and FFmpeg AAC decoders differ around sharp transients.
            // A one-frame slip in the 997 Hz sine exceeds the RMS limit by an order of magnitude.
            // After an Opus seek the decoder starts with different history. Keep the tighter
            // limits for the uninterrupted playlist, including both its boundary and EOS.
            val maxLimit = when {
                fixture == "aac" -> 2500
                afterCompressedSeek -> 128
                else -> 16
            }
            val rmsLimit = when {
                fixture == "aac" -> 40
                afterCompressedSeek -> 8
                else -> 2
            }
            Log.i("Stage3Formats", "fixture=$fixture http=$http afterCompressedSeek=$afterCompressedSeek " +
                "maxError=$maxError rmsError=$rmsError")
            assertTrue("Reference mismatch: max=$maxError, RMS=$rmsError", maxError <= maxLimit && rmsError <= rmsLimit)
        } else {
            repeat(expected.remaining() / 2) { offset ->
                val i = offset + 2 * skipFrames
                val value = expected.short
                val sample = actual.short
                if (value != sample) throw AssertionError("PCM at frame ${i / 2}, channel ${i % 2}: $sample != $value")
            }
        }
    }

    companion object {
        private const val FIRST_FRAMES = 50173

        @JvmStatic
        @Parameterized.Parameters(name = "{0} HTTP={2}")
        fun cases(): List<Array<Any>> = listOf(
            "flac" to "flac", "alac" to "m4a", "wav" to "wav", "wav24" to "wav", "float" to "wav",
            "aiff" to "aiff", "aifc" to "aifc", "opus" to "opus", "aac" to "m4a",
            "wavpack" to "wv", "dsd" to "dsf",
        ).flatMap { (fixture, extension) -> listOf(false, true).map { arrayOf(fixture, extension, it) } }
    }
}
