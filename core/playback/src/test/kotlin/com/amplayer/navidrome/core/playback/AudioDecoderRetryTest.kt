package com.amplayer.navidrome.core.playback

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.RendererCapabilities
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.cache.PlaybackStreamRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@UnstableApi
class AudioDecoderRetryTest {
    private val format = Format.Builder().setSampleMimeType("audio/flac").build()
    private val offsetStream = PlaybackStreamRequest(
        ServerId("server"), "song", TranscodeProfile.DataSaver, timeOffsetSec = 75,
    )

    @Test
    fun plansOneFallbackForCurrentQueueEntry() {
        val state = AudioDecoderRetryState()
        assertTrue(state.tryBegin("first", format))
        assertFalse(state.tryBegin("first", format))
        assertSame(format, state.formatFor("first"))
        assertNull(state.formatFor("next"))
        state.onCurrentItem("first")
        assertFalse(state.tryBegin("first", format))
        state.onCurrentItem("next")
        assertNull(state.formatFor("first"))
        assertTrue(state.tryBegin("next", format))
    }

    @Test
    fun onlyMediaCodecAudioDecoderFailuresCanRetry() {
        assertSame(format, retryFormat(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED))
        assertSame(format, retryFormat(PlaybackException.ERROR_CODE_DECODING_FAILED))
        assertNull(retryFormat(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, supported = false))
        assertNull(retryFormat(PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED))
        assertNull(retryFormat(PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED))
        assertNull(retryFormat(PlaybackException.ERROR_CODE_DRM_SYSTEM_ERROR))
        assertNull(retryFormat(PlaybackException.ERROR_CODE_DECODING_FAILED, FFMPEG_AUDIO_RENDERER))
        val protectedFormat = format.buildUpon().setCryptoType(C.CRYPTO_TYPE_FRAMEWORK).build()
        assertNull(retryFormat(PlaybackException.ERROR_CODE_DECODING_FAILED, input = protectedFormat))
        assertNull(resolveFfmpegRetryFormat(
            ExoPlaybackException.TYPE_SOURCE, null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, null,
        ) { true })
    }

    @Test
    fun leavesCueAndOfflinePositionsRelativeToTheirExistingSource() {
        assertEquals(AudioDecoderRetryPosition(2_345), audioDecoderRetryPosition(2_345, null, false, false))
        assertEquals(AudioDecoderRetryPosition(2_345), audioDecoderRetryPosition(2_345, offsetStream, false, true))
    }

    @Test
    fun restartUsesActualTranscodeOffsetExactlyOnce() {
        val position = audioDecoderRetryPosition(2_345, offsetStream, true, false)
        assertEquals(AudioDecoderRetryPosition(345, 77), position)
        assertEquals(77_345L, requireNotNull(position.newTimeOffsetSec) * 1_000L + position.playerPositionMs)
        assertEquals(AudioDecoderRetryPosition(345), audioDecoderRetryPosition(345, offsetStream, true, true))
        val legacy = offsetStream.copy(timeOffsetSec = null)
        assertEquals(AudioDecoderRetryPosition(2_345), audioDecoderRetryPosition(2_345, legacy, true, false))
        assertEquals(AudioDecoderRetryPosition(345, 2), audioDecoderRetryPosition(2_345, legacy, true, true))
    }

    @Test
    fun masksPlatformRendererOnlyIfFfmpegCanHandleTheFailedFormat() {
        val platform = caps(MEDIA_CODEC_AUDIO_RENDERER, C.FORMAT_HANDLED)
        val ffmpeg = caps(FFMPEG_AUDIO_RENDERER, C.FORMAT_HANDLED)
        val ready = arrayOf(platform, ffmpeg)
        val retry = ffmpegRetryCapabilities(ready, format)
        assertEquals(C.FORMAT_UNSUPPORTED_TYPE, RendererCapabilities.getFormatSupport(retry[0].supportsFormat(format)))
        assertSame(ffmpeg, retry[1])
        assertEquals(C.FORMAT_HANDLED, RendererCapabilities.getFormatSupport(ready[0].supportsFormat(format)))
        val unavailable = arrayOf(platform, caps(FFMPEG_AUDIO_RENDERER, C.FORMAT_UNSUPPORTED_SUBTYPE))
        assertSame(unavailable, ffmpegRetryCapabilities(unavailable, format))
    }

    @Test
    fun directPlaybackPrefersIntegerDecoderOnlyForKnownWideLosslessInput() {
        val cookie = ByteArray(24).apply { this[5] = 32 }
        val wide = Format.Builder().setSampleMimeType("audio/alac").setInitializationData(listOf(cookie)).build()
        assertEquals(32, wide.toAudioInput().bitDepth)
        val platform = caps(MEDIA_CODEC_AUDIO_RENDERER, C.FORMAT_HANDLED)
        fun support(input: Format, softwareSupport: Int): Int {
            val renderers = directLosslessCapabilities(arrayOf(platform, caps(FFMPEG_AUDIO_RENDERER, softwareSupport)))
            return RendererCapabilities.getFormatSupport(renderers[0].supportsFormat(input))
        }
        assertEquals(C.FORMAT_UNSUPPORTED_TYPE, support(wide, C.FORMAT_HANDLED))
        assertEquals(C.FORMAT_HANDLED, support(wide, C.FORMAT_UNSUPPORTED_SUBTYPE))
        assertEquals(C.FORMAT_HANDLED, support(format, C.FORMAT_HANDLED))
        assertEquals(C.FORMAT_HANDLED, support(wide.buildUpon().setCryptoType(C.CRYPTO_TYPE_FRAMEWORK).build(), C.FORMAT_HANDLED))
    }

    private fun retryFormat(
        code: Int,
        name: String = MEDIA_CODEC_AUDIO_RENDERER,
        input: Format = format,
        supported: Boolean = true,
    ) = resolveFfmpegRetryFormat(ExoPlaybackException.TYPE_RENDERER, name, code, input) { supported }

    private fun caps(rendererName: String, support: Int): RendererCapabilities = object : RendererCapabilities {
        override fun getName(): String = rendererName
        override fun getTrackType(): Int = C.TRACK_TYPE_AUDIO
        override fun supportsFormat(format: Format): Int = RendererCapabilities.create(support)
        override fun supportsMixedMimeTypeAdaptation(): Int = RendererCapabilities.ADAPTIVE_NOT_SUPPORTED
    }
}
