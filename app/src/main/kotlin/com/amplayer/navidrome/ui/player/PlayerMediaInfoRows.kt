package com.amplayer.navidrome.ui.player

import com.amplayer.navidrome.core.model.AudioFormat
import com.amplayer.navidrome.core.model.DolbyAtmosCodecMatcher
import com.amplayer.navidrome.core.model.DolbyAtmosCodecProfile
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.PlaybackAudioDecoderMode
import com.amplayer.navidrome.core.playback.PlaybackAudioInput
import com.amplayer.navidrome.core.playback.PlaybackAudioTelemetry
import com.amplayer.navidrome.core.playback.PlaybackPcmEncoding
import com.amplayer.navidrome.core.playback.media.probe.AudioCodec
import com.amplayer.navidrome.core.playback.media.probe.AudioTrackInfo
import com.amplayer.navidrome.core.playback.media.probe.AudioTrackProfile
import java.util.Locale

internal const val DEFAULT_QUALITY_BADGE_LABEL: String = "Audio"
internal const val DOLBY_ATMOS_BADGE_LABEL: String = "Dolby Atmos"

private data class ResolvedQualityBadge(
    val label: String,
    val isAtmos: Boolean,
)

private val MP4_CONTAINER_SUFFIXES = setOf("m4a", "mp4")
private val MP4_CONTAINER_MIMES = setOf("audio/mp4", "video/mp4", "application/mp4", "audio/m4a", "audio/x-m4a")

internal fun playerMediaInfo(
    song: Song?,
    track: AudioTrackInfo?,
    sourceInput: PlaybackAudioInput?,
    telemetry: PlaybackAudioTelemetry?,
    appliedGainDb: Double? = null,
    activeTranscodeProfile: TranscodeProfile? = null,
): PlayerMediaInfo {
    val effectiveSuffix = song?.suffix
        ?.trim()
        ?.lowercase(Locale.ROOT)
        ?.removePrefix(".")
        ?.takeIf { it.isNotEmpty() }
        ?: AudioFormat.extractExtensionFromPath(song?.path)

    val rawContentType = song?.contentType?.trim()?.takeIf { it.isNotEmpty() }
    val mime = sourceInput?.mimeType
        ?: track?.sampleMimeType
        ?: rawContentType?.substringBefore(';')?.trim()?.takeIf { it.isNotEmpty() }
    val parsedCodec = track?.codec?.takeUnless { it == AudioCodec.UNKNOWN }
    val detectedAtmos = DolbyAtmosCodecMatcher.detect(
        suffix = effectiveSuffix,
        contentType = sourceInput?.mimeType,
        codecs = sourceInput?.codecs,
    ) ?: DolbyAtmosCodecMatcher.detect(
        suffix = effectiveSuffix,
        contentType = rawContentType,
    )
    val inferredCodec = parsedCodec
        ?: AudioCodec.fromMimeType(sourceInput?.mimeType ?: track?.sampleMimeType ?: rawContentType)
            .takeUnless { it == AudioCodec.UNKNOWN }
    val codec = inferredCodec ?: when (detectedAtmos) {
        DolbyAtmosCodecProfile.EAC3_JOC -> AudioCodec.EAC3
        DolbyAtmosCodecProfile.AC4_IMS, DolbyAtmosCodecProfile.AC4_A_JOC -> AudioCodec.AC4
        null -> null
    }
    val signaledProfile = when (detectedAtmos) {
        DolbyAtmosCodecProfile.EAC3_JOC -> AudioTrackProfile.EAC3_JOC.takeIf { codec == null || codec == AudioCodec.EAC3 }
        DolbyAtmosCodecProfile.AC4_IMS -> AudioTrackProfile.AC4_IMS.takeIf { codec == null || codec == AudioCodec.AC4 }
        DolbyAtmosCodecProfile.AC4_A_JOC -> AudioTrackProfile.AC4_A_JOC.takeIf { codec == null || codec == AudioCodec.AC4 }
        null -> null
    }
    val profile = track?.profile ?: signaledProfile
    val isSourceAtmos = track?.dolbyAtmos == true || when (profile) {
        AudioTrackProfile.EAC3_JOC, AudioTrackProfile.AC4_IMS, AudioTrackProfile.AC4_A_JOC -> true
        else -> false
    }

    val effectiveSampleRateHz = track?.sampleRateHz?.takeIf { it > 0 }
        ?: sourceInput?.sampleRateHz?.takeIf { it > 0 }
        ?: song?.samplingRateHz?.takeIf { it > 0 }
    val effectiveBitDepth = track?.bitDepth?.takeIf { it > 0 }
        ?: sourceInput?.bitDepth?.takeIf { it > 0 }
        ?: song?.bitDepth?.takeIf { it > 0 }
    val effectiveChannelCount = track?.channelCount?.takeIf { it > 0 }
        ?: sourceInput?.channelCount?.takeIf { it > 0 }
        ?: song?.channelCount?.takeIf { it > 0 }
    val exactBitrateBps = (track?.averageBitrateBps ?: sourceInput?.bitrateBps?.toLong())?.takeIf { it > 0L }

    val sourceFormat = AudioFormat.fromSuffixOrMime(
        suffix = effectiveSuffix,
        contentType = sourceInput?.mimeType ?: track?.sampleMimeType ?: rawContentType,
    )
    val isLocalSong = song?.serverId?.isLocalFolderId == true
    val effectiveTranscodeProfile = activeTranscodeProfile?.takeUnless { isLocalSong }
    val isContainerMp4 = (effectiveSuffix != null && effectiveSuffix in MP4_CONTAINER_SUFFIXES) ||
        mime?.lowercase(Locale.ROOT)?.let { it in MP4_CONTAINER_MIMES } == true

    val resolvedBadge = resolveQualityBadge(
        codec = codec,
        sourceFormat = sourceFormat,
        effectiveSuffix = effectiveSuffix,
        isSourceAtmos = isSourceAtmos,
        telemetry = telemetry,
        effectiveTranscodeProfile = effectiveTranscodeProfile,
    )

    val sourceCodecLabel = codec?.label
        ?: suffixCodecLabel(effectiveSuffix)
        ?: if (isContainerMp4 && telemetry == null && track == null) "待起播确认" else "未知"

    val sourceRows = if (song == null && track == null && sourceInput == null) {
        emptyList()
    } else {
        buildList {
            val container = sourceInput?.containerMimeType
                ?: effectiveSuffix?.uppercase(Locale.ROOT)
                ?: song?.contentType?.substringBefore(';')?.trim()?.takeIf { it.isNotEmpty() }
            container?.let { add("容器 / 封装" to it) }
            add("音频编码" to sourceCodecLabel)
            profile?.let { add("编码 Profile" to it.displayName) }
            track?.sampleEntry?.let { add("样本条目" to it) }
            sourceInput?.codecs?.let { add("Codec ID" to it) }
            effectiveSampleRateHz?.let { add("采样率" to "$it Hz") }
            track?.channelLayout?.let { add("声道布局" to it) }
            effectiveBitDepth?.let { add("源位深" to "$it bit") }
            effectiveChannelCount?.let { add("声道" to it.toString()) }
            // Library Song.bitRateKbps can originate from whole-file estimation; label it separately
            // from exact probed/decoded track bitrate while still giving useful cold-start context.
            val songBitRateKbps = song?.bitRateKbps?.takeIf { it > 0 }
            when {
                exactBitrateBps != null -> add("平均音频码率" to formatBitrate(exactBitrateBps))
                songBitRateKbps != null -> add("参考码率" to "$songBitRateKbps kb/s")
                else -> add("平均音频码率" to if (telemetry == null) "待起播确认" else "未知")
            }
            song?.replayGain?.run {
                trackGainDb?.let { add("ReplayGain · 单曲" to formatGain(it)) }
                albumGainDb?.let { add("ReplayGain · 专辑" to formatGain(it)) }
                trackPeak?.let { add("单曲峰值" to it.toString()) }
                albumPeak?.let { add("专辑峰值" to it.toString()) }
                baseGainDb?.let { add("基准增益" to formatGain(it)) }
                fallbackGainDb?.let { add("备用增益" to formatGain(it)) }
            }
        }
    }

    val decoderRows = buildList {
        if (telemetry == null) {
            add("解码状态" to "等待起播")
            if (song != null) {
                add(
                    "预计播放输入" to plannedInputLabel(
                        isLocalSong = isLocalSong,
                        effectiveTranscodeProfile = effectiveTranscodeProfile,
                    ),
                )
            }
        } else {
            val input = telemetry.input
            add(
                "解码方式" to when (telemetry.decoderMode) {
                    PlaybackAudioDecoderMode.MEDIA_CODEC -> "系统 MediaCodec"
                    PlaybackAudioDecoderMode.MEDIA_CODEC_HARDWARE -> "系统 MediaCodec · 硬件解码"
                    PlaybackAudioDecoderMode.MEDIA_CODEC_SOFTWARE -> "系统 MediaCodec · 软件解码"
                    PlaybackAudioDecoderMode.FFMPEG -> "FFmpeg 软件解码（兜底）"
                    PlaybackAudioDecoderMode.PCM -> "原始 PCM"
                    PlaybackAudioDecoderMode.PASSTHROUGH -> "压缩音频直通"
                    PlaybackAudioDecoderMode.OFFLOAD -> "音频卸载（Offload）"
                    null -> "正在初始化解码器"
                },
            )
            telemetry.isSourceOriginal?.let { add("播放输入" to if (it) "原始音轨" else "转码音轨") }
            telemetry.decoderName?.let { add("解码器名称" to it) }
            input?.mimeType?.let { add("输入格式" to it) }
            input?.codecs?.let { add("输入 Codec ID" to it) }
            input?.sampleRateHz?.let { add("输入采样率" to "$it Hz") }
            input?.channelCount?.let { add("输入声道数" to it.toString()) }
            input?.pcmEncoding?.let { add("输入 PCM 编码" to it.label) }
            if (telemetry.isSourceOriginal == false) {
                input?.bitrateBps?.let { add("转码音轨平均码率" to formatBitrate(it.toLong())) }
            }
            if (telemetry.output?.pcmEncoding != null) {
                appliedGainDb?.let { add("ReplayGain · 当前增益" to formatGain(it)) }
            }
            telemetry.output?.run {
                sampleRateHz?.let { add("AudioTrack 输出采样率" to "$it Hz") }
                channelCount?.let { add("输出声道数" to it.toString()) }
                pcmEncoding?.let { add("输出 PCM 编码" to it.label) }
            }
        }
    }

    return PlayerMediaInfo(
        badgeLabel = resolvedBadge.label,
        isAtmos = resolvedBadge.isAtmos,
        sourceRows = sourceRows,
        decoderRows = decoderRows,
    )
}

private fun resolveQualityBadge(
    codec: AudioCodec?,
    sourceFormat: AudioFormat,
    effectiveSuffix: String?,
    isSourceAtmos: Boolean,
    telemetry: PlaybackAudioTelemetry?,
    effectiveTranscodeProfile: TranscodeProfile?,
): ResolvedQualityBadge {
    // 1. Live confirmed transcoded stream reports the actual active English codec name.
    if (telemetry?.isSourceOriginal == false) {
        val transcodedCodec = AudioCodec.fromMimeType(telemetry.input?.mimeType)
            .takeUnless { it == AudioCodec.UNKNOWN }
        val transcodedFormat = effectiveTranscodeProfile?.format
            ?.takeUnless { it == AudioFormat.UNKNOWN || it == AudioFormat.RAW }
        val transcodeName = transcodedCodec?.label
            ?: transcodedFormat?.badgeDisplayName
            ?: DEFAULT_QUALITY_BADGE_LABEL
        return ResolvedQualityBadge(
            label = transcodeName,
            isAtmos = false,
        )
    }

    // 2. Cold-start paused state (no telemetry yet): honor configured non-original transcode target.
    if (telemetry == null && effectiveTranscodeProfile != null && !effectiveTranscodeProfile.isOriginalStream) {
        val targetFormat = effectiveTranscodeProfile.format
            .takeUnless { it == AudioFormat.UNKNOWN || it == AudioFormat.RAW }
        if (targetFormat != null) {
            return ResolvedQualityBadge(
                label = targetFormat.badgeDisplayName,
                isAtmos = false,
            )
        }
    }

    // 3. EAC-3 JOC, AC-4 IMS, AC-4 A-JOC, and affirmative Atmos tracks unify as Dolby Atmos.
    if (isSourceAtmos) {
        return ResolvedQualityBadge(
            label = DOLBY_ATMOS_BADGE_LABEL,
            isAtmos = true,
        )
    }

    // 4. Concrete probed / decoded English codec name (preserving WAV/AIFF container clarity for PCM).
    if (codec != null) {
        val label = when (codec) {
            AudioCodec.PCM -> when (effectiveSuffix) {
                "wav", "wave" -> "WAV"
                "aiff", "aif" -> "AIFF"
                else -> "PCM"
            }
            else -> codec.label
        }
        return ResolvedQualityBadge(
            label = label,
            isAtmos = false,
        )
    }

    // 5. Cold-start / unprobed English format fallback (e.g., M4A, ALAC, FLAC, AAC, MP3, Opus).
    val fallbackLabel = suffixDisplayLabel(effectiveSuffix)
        ?: sourceFormat.takeUnless { it == AudioFormat.UNKNOWN || it == AudioFormat.RAW }?.badgeDisplayName
        ?: effectiveSuffix
            ?.takeIf { it.length in 2..6 && it.all(Char::isLetterOrDigit) }
            ?.uppercase(Locale.ROOT)
        ?: DEFAULT_QUALITY_BADGE_LABEL
    return ResolvedQualityBadge(
        label = fallbackLabel,
        isAtmos = false,
    )
}

private fun plannedInputLabel(
    isLocalSong: Boolean,
    effectiveTranscodeProfile: TranscodeProfile?,
): String = when {
    isLocalSong -> "本地原始文件"
    effectiveTranscodeProfile != null && !effectiveTranscodeProfile.isOriginalStream -> {
        val profileSummary = formatLossyBadge(
            effectiveTranscodeProfile.format.badgeDisplayName,
            effectiveTranscodeProfile.maxBitRateKbps.takeIf { it > 0 },
        )
        "转码音轨（$profileSummary）"
    }
    else -> "原始音轨"
}

private fun formatLossyBadge(formatName: String, bitRateKbps: Int?): String =
    if (bitRateKbps != null && bitRateKbps > 0) {
        "$formatName ${bitRateKbps}k"
    } else {
        formatName
    }

private val AudioFormat.badgeDisplayName: String
    get() = when (this) {
        AudioFormat.OGG -> "Vorbis"
        else -> displayName
    }

private fun suffixCodecLabel(suffix: String?): String? = when (suffix) {
    "ape" -> "APE"
    "aac" -> "AAC"
    "alac" -> "ALAC"
    "flac" -> "FLAC"
    "wav", "wave" -> "PCM (WAV)"
    "aiff", "aif" -> "PCM (AIFF)"
    "pcm" -> "PCM"
    "opus" -> "Opus"
    "mp3" -> "MP3"
    "mp2" -> "MP2"
    "ogg", "oga" -> "Vorbis"
    "wma" -> "WMA"
    "ac3" -> "AC-3"
    "eac3", "ec3" -> "EAC-3"
    "ac4" -> "AC-4"
    "dts" -> "DTS"
    "dsf", "dff" -> "DSD"
    "wv" -> "WavPack"
    else -> null
}

private fun suffixDisplayLabel(suffix: String?): String? = when (suffix) {
    "ape" -> "APE"
    "aac" -> "AAC"
    "alac" -> "ALAC"
    "flac" -> "FLAC"
    "wav", "wave" -> "WAV"
    "aiff", "aif" -> "AIFF"
    "pcm" -> "PCM"
    "opus" -> "Opus"
    "mp3" -> "MP3"
    "mp2" -> "MP2"
    "ogg", "oga" -> "Vorbis"
    "wma" -> "WMA"
    "ac3" -> "AC-3"
    "eac3", "ec3" -> "EAC-3"
    "ac4" -> "AC-4"
    "dts" -> "DTS"
    "amr" -> "AMR"
    "m4a" -> "M4A"
    "mp4" -> "MP4"
    "mka", "webm" -> "WebM"
    "dsf", "dff" -> "DSD"
    "wv" -> "WavPack"
    else -> null
}

private val AudioCodec.label
    get() = when (this) {
        AudioCodec.OPUS -> "Opus"
        AudioCodec.VORBIS -> "Vorbis"
        AudioCodec.EAC3 -> "EAC-3"
        AudioCodec.AC3 -> "AC-3"
        AudioCodec.AC4 -> "AC-4"
        AudioCodec.TRUEHD -> "Dolby TrueHD"
        else -> name.replace('_', '-')
    }

private val PlaybackPcmEncoding.label
    get() = when (this) {
        PlaybackPcmEncoding.PCM_8_BIT -> "PCM 8 bit"
        PlaybackPcmEncoding.PCM_16_BIT -> "PCM 16 bit"
        PlaybackPcmEncoding.PCM_24_BIT -> "PCM 24 bit"
        PlaybackPcmEncoding.PCM_32_BIT -> "PCM 32 bit"
        PlaybackPcmEncoding.PCM_FLOAT -> "PCM 32 bit float"
        PlaybackPcmEncoding.PCM_DOUBLE -> "PCM 64 bit float"
        PlaybackPcmEncoding.PCM_16_BIT_BIG_ENDIAN -> "PCM 16 bit BE"
        PlaybackPcmEncoding.PCM_24_BIT_BIG_ENDIAN -> "PCM 24 bit BE"
        PlaybackPcmEncoding.PCM_32_BIT_BIG_ENDIAN -> "PCM 32 bit BE"
        PlaybackPcmEncoding.PCM_FLOAT_BIG_ENDIAN -> "PCM 32 bit float BE"
        PlaybackPcmEncoding.PCM_DOUBLE_BIG_ENDIAN -> "PCM 64 bit float BE"
    }

private fun formatBitrate(bps: Long): String = if (bps % 1000L == 0L) {
    "${bps / 1000L} kb/s"
} else {
    String.format(Locale.ROOT, "%.3f kb/s", bps / 1000.0)
}

private fun formatGain(db: Double) = String.format(Locale.ROOT, "%+.2f dB", db)
