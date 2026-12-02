package com.amplayer.navidrome.core.playback.media.probe

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import com.amplayer.navidrome.core.model.DolbyAtmosCodecMatcher
import com.amplayer.navidrome.core.model.DolbyAtmosCodecProfile
import java.io.FileInputStream
import java.io.IOException

object AudioTrackProbe {
    /** Blocking local probe for file:// and content:// URIs. Call on an IO thread. */
    fun probe(context: Context, uri: Uri): List<AudioTrackInfo> {
        val indexed = try {
            when (uri.scheme) {
                "file" -> uri.path?.let { path ->
                    FileInputStream(path).use { readSeekableAudio(it, 0, it.channel.size()) }
                }
                "content" -> context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { asset ->
                    asset.createInputStream().use { stream ->
                        val length = asset.declaredLength.takeIf { it >= 0 }
                            ?: (stream.channel.size() - asset.startOffset)
                        readSeekableAudio(stream, asset.startOffset, length)
                    }
                }
                else -> return emptyList()
            }
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
        if (indexed.isNullOrEmpty()) return probePlatform(context, uri, measure = true)
        if (indexed.none { it.sampleEntry != null && it.channelLayout == null }) return indexed
        val platform = probePlatform(context, uri, measure = false)
        return indexed.map { track ->
            if (track.channelLayout != null) return@map track
            val candidate = platform.singleOrNull { it.trackId != null && it.trackId == track.trackId }
                ?: platform.singleOrNull()?.takeIf { indexed.size == 1 && (track.trackId == null || it.trackId == null) }
            if (candidate == null || track.codec == AudioCodec.UNKNOWN || candidate.codec != track.codec ||
                candidate.channelLayout == null || (track.channelCount != null && track.channelCount != candidate.channelCount)
            ) {
                track
            } else {
                track.copy(channelLayout = candidate.channelLayout, channelCount = track.channelCount ?: candidate.channelCount)
            }
        }
    }

    /** Pass the selected Media3 Format values. A compatible track ID wins. Ambiguity returns null. */
    fun matchCurrentTrack(
        tracks: List<AudioTrackInfo>,
        formatId: String?,
        sampleMimeType: String?,
        sampleRateHz: Int? = null,
        channelCount: Int? = null,
    ): AudioTrackInfo? = matchAudioTrack(tracks, formatId, sampleMimeType, sampleRateHz, channelCount)

    private fun readSeekableAudio(stream: FileInputStream, start: Long, length: Long): List<AudioTrackInfo>? =
        DsdAudioTrack.read(stream.channel, start, length)?.let(::listOf)
            ?: IsoAudioTracks.read(stream.channel, start, length)

    private fun probePlatform(context: Context, uri: Uri, measure: Boolean): List<AudioTrackInfo> {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(context, uri, null)
            buildList {
                for (index in 0 until extractor.trackCount) {
                    val format = extractor.getTrackFormat(index)
                    val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                    if (!mime.startsWith("audio/", ignoreCase = true)) continue
                    val codec = AudioCodec.fromMimeType(mime)
                    val atmosProfile = when (DolbyAtmosCodecMatcher.detectFromContentType(mime)) {
                        DolbyAtmosCodecProfile.EAC3_JOC -> AudioTrackProfile.EAC3_JOC
                        DolbyAtmosCodecProfile.AC4_IMS -> AudioTrackProfile.AC4_IMS
                        DolbyAtmosCodecProfile.AC4_A_JOC -> AudioTrackProfile.AC4_A_JOC
                        null -> null
                    }
                    val channels = format.positiveInt(MediaFormat.KEY_CHANNEL_COUNT)
                    val formatTrackBitrateBps = format.positiveInt(MediaFormat.KEY_BIT_RATE)?.toLong()
                    var info = AudioTrackInfo(
                        codec = codec,
                        profile = atmosProfile,
                        dolbyAtmos = true.takeIf { atmosProfile != null },
                        averageBitrateBps = formatTrackBitrateBps,
                        sampleRateHz = format.positiveInt(MediaFormat.KEY_SAMPLE_RATE),
                        channelCount = channels,
                        trackId = format.positiveInt(MediaFormat.KEY_TRACK_ID)?.toLong(),
                        trackIndex = index,
                        sampleMimeType = mime,
                        channelLayout = androidChannelLayout(format.positiveInt(MediaFormat.KEY_CHANNEL_MASK), channels),
                    )
                    val config = format.getByteBuffer("csd-0")
                    if (codec == AudioCodec.AAC) {
                        info = if (config != null) info.withAacConfig(config) else info
                        if (info.profile == null) {
                            val profile = format.positiveInt(MediaFormat.KEY_AAC_PROFILE)?.let(::aacProfile)
                            info = info.copy(profile = profile)
                        }
                    }
                    if (codec == AudioCodec.FLAC && config != null) {
                        val bytes = config.duplicate().order(java.nio.ByteOrder.BIG_ENDIAN)
                        val p = bytes.position()
                        // FLAC codec initialization data may include the marker and STREAMINFO block header.
                        if (bytes.remaining() >= 42 && bytes.getInt(p) == 0x664c6143 &&
                            bytes.getInt(p + 4) and 0x7fffffff == 34
                        ) bytes.position(p + 8)
                        if (bytes.remaining() == 34 || bytes.position() != p) info = info.withFlacConfig(bytes)
                    }
                    val pcmBits = if (codec == AudioCodec.PCM) pcmBitDepth(format) else null
                    val dolbyConfig = if (codec == AudioCodec.AC4) config?.let(::parseAc4Config) else null
                    if (dolbyConfig != null) {
                        info = info.copy(profile = dolbyConfig.profile, dolbyAtmos = dolbyConfig.atmos)
                    }
                    add(info.copy(bitDepth = pcmBits ?: info.bitDepth))
                }
            }.let { if (measure) measurePlatformTracks(extractor, it) else it }
        } catch (_: IOException) {
            emptyList()
        } catch (_: RuntimeException) {
            emptyList()
        } finally {
            extractor.release()
        }
    }

    private fun pcmBitDepth(format: MediaFormat): Int? = when (format.positiveInt(MediaFormat.KEY_PCM_ENCODING)) {
        android.media.AudioFormat.ENCODING_PCM_8BIT -> 8
        android.media.AudioFormat.ENCODING_PCM_16BIT -> 16
        android.media.AudioFormat.ENCODING_PCM_24BIT_PACKED -> 24
        android.media.AudioFormat.ENCODING_PCM_32BIT, android.media.AudioFormat.ENCODING_PCM_FLOAT -> 32
        else -> null
    }

    private fun MediaFormat.positiveInt(key: String): Int? =
        runCatching { getInteger(key, 0) }.getOrDefault(0).takeIf { it > 0 }
}
