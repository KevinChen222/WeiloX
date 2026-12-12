package com.amplayer.navidrome.ui.player

import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.model.AudioFormat
import com.amplayer.navidrome.core.model.AudioQualityBadge
import com.amplayer.navidrome.core.model.DolbyAtmosCodecMatcher
import com.amplayer.navidrome.core.model.DolbyAtmosCodecProfile
import com.amplayer.navidrome.core.model.DsdDeliveryMode
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.PlaybackAudioDecoderMode
import com.amplayer.navidrome.core.playback.PlaybackAudioInput
import com.amplayer.navidrome.core.playback.PlaybackAudioSourceKind
import com.amplayer.navidrome.core.playback.PlaybackAudioTelemetry
import com.amplayer.navidrome.core.playback.PlaybackPcmEncoding
import com.amplayer.navidrome.core.playback.media.probe.AudioCodec
import com.amplayer.navidrome.core.playback.media.probe.AudioTrackInfo
import com.amplayer.navidrome.core.playback.media.probe.AudioTrackProfile
import com.amplayer.navidrome.data.NowPlayingBadgeMode
import com.amplayer.navidrome.ui.AlbumMetadataFormatter
import java.util.Locale

internal const val DEFAULT_QUALITY_BADGE_LABEL: String = "Audio"
internal const val DOLBY_ATMOS_BADGE_LABEL: String = "Dolby Atmos"

private data class ResolvedQualityBadge(
    val label: String,
    val isAtmos: Boolean,
    val isLosslessBadge: Boolean = false,
)

private val LOSSLESS_AUDIO_CODECS = setOf(
    AudioCodec.FLAC,
    AudioCodec.ALAC,
    AudioCodec.PCM,
    AudioCodec.DSD,
    AudioCodec.DST,
    AudioCodec.APE,
    AudioCodec.TRUEHD,
)

private val MP4_CONTAINER_SUFFIXES = setOf("m4a", "mp4")
private val MP4_CONTAINER_MIMES = setOf("audio/mp4", "video/mp4", "application/mp4", "audio/m4a", "audio/x-m4a")

internal fun playerMediaInfo(
    song: Song?,
    track: AudioTrackInfo?,
    sourceInput: PlaybackAudioInput?,
    telemetry: PlaybackAudioTelemetry?,
    activeTranscodeProfile: TranscodeProfile? = null,
    includeDetails: Boolean = true,
    badgeMode: NowPlayingBadgeMode = NowPlayingBadgeMode.Default,
    hiResLosslessLabel: String = "Hi-Res Lossless",
    losslessLabel: String = "Lossless",
    defaultBadgeLabel: String = DEFAULT_QUALITY_BADGE_LABEL,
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

    val isDsdSource = codec == AudioCodec.DSD ||
        codec == AudioCodec.DST ||
        effectiveSuffix == "dsf" ||
        effectiveSuffix == "dff" ||
        song?.isDsdAudio == true
    val effectiveSampleRateHz = track?.sampleRateHz?.takeIf { it > 0 }
        ?: sourceInput?.sampleRateHz?.takeIf { it > 0 }
        ?: telemetry?.decodedPcm?.sampleRateHz?.takeIf { it > 0 && telemetry.isSourceOriginal == true && !isDsdSource }
        ?: song?.samplingRateHz?.takeIf { it > 0 }
    val effectiveBitDepth = track?.bitDepth?.takeIf { it > 0 }
        ?: sourceInput?.bitDepth?.takeIf { it > 0 }
        ?: song?.bitDepth?.takeIf { it > 0 }
    val effectiveChannelCount = track?.channelCount?.takeIf { it > 0 }
        ?: sourceInput?.channelCount?.takeIf { it > 0 }
        ?: song?.channelCount?.takeIf { it > 0 }
    val exactBitrateBps = (track?.averageBitrateBps ?: sourceInput?.bitrateBps?.toLong())?.takeIf { it > 0L }
    val effectiveBitRateKbps = AudioFormat.bpsToRoundedKbps(exactBitrateBps)
        ?: song?.bitRateKbps?.takeIf { it > 0 }

    val sourceFormat = AudioFormat.fromSuffixOrMime(
        suffix = effectiveSuffix,
        contentType = sourceInput?.mimeType ?: track?.sampleMimeType ?: rawContentType,
    )
    val isSourceLossless = !isSourceAtmos && when (codec) {
        in LOSSLESS_AUDIO_CODECS -> true
        null, AudioCodec.UNKNOWN -> sourceFormat.isLossless || AudioFormat.isAdditionalLossless(effectiveSuffix, mime)
        else -> false
    }
    val isLocalSong = song?.serverId?.isLocalFolderId == true
    val effectiveTranscodeProfile = activeTranscodeProfile?.takeUnless { isLocalSong }
    val isContainerMp4 = (effectiveSuffix != null && effectiveSuffix in MP4_CONTAINER_SUFFIXES) ||
        mime?.lowercase(Locale.ROOT)?.let { it in MP4_CONTAINER_MIMES } == true

    val resolvedBadge = when (badgeMode) {
        NowPlayingBadgeMode.QUALITY_LABEL -> resolveQualityLabelBadge(
            codec = codec,
            sourceFormat = sourceFormat,
            effectiveSuffix = effectiveSuffix,
            effectiveSampleRateHz = effectiveSampleRateHz,
            effectiveBitRateKbps = effectiveBitRateKbps,
            isSourceAtmos = isSourceAtmos,
            isSourceLossless = isSourceLossless,
            isDsdSource = isDsdSource,
            telemetry = telemetry,
            effectiveTranscodeProfile = effectiveTranscodeProfile,
            hiResLosslessLabel = hiResLosslessLabel,
            losslessLabel = losslessLabel,
            defaultBadgeLabel = defaultBadgeLabel,
        )
        NowPlayingBadgeMode.CODEC_FORMAT -> resolveCodecFormatBadge(
            codec = codec,
            sourceFormat = sourceFormat,
            effectiveSuffix = effectiveSuffix,
            isSourceAtmos = isSourceAtmos,
            telemetry = telemetry,
            effectiveTranscodeProfile = effectiveTranscodeProfile,
            defaultBadgeLabel = defaultBadgeLabel,
        )
    }

    if (!includeDetails) {
        return PlayerMediaInfo(
            badgeLabel = resolvedBadge.label,
            isAtmos = resolvedBadge.isAtmos,
            isLosslessBadge = resolvedBadge.isLosslessBadge,
            isSourceLossless = isSourceLossless,
        )
    }

    val sourceCodecLabel = codec?.label ?: suffixCodecLabel(effectiveSuffix)
    val isSourceHiRes = AudioQualityBadge.resolve(
        sourceFormat = sourceFormat,
        bitDepth = effectiveBitDepth,
        samplingRateHz = effectiveSampleRateHz,
        isDolbyAtmos = isSourceAtmos,
        isLosslessSource = isSourceLossless,
        isDsdSource = isDsdSource,
    ) == AudioQualityBadge.HiResLossless

    val sourceRows = if (song == null && track == null && sourceInput == null) {
        emptyList()
    } else {
        buildList {
            val container = sourceInput?.containerMimeType
                ?: effectiveSuffix?.uppercase(Locale.ROOT)
                ?: song?.contentType?.substringBefore(';')?.trim()?.takeIf { it.isNotEmpty() }
            if (isSourceHiRes) add(R.string.signal_source_quality.localized(R.string.signal_hi_res))
            container?.let { add(R.string.signal_container row it) }
            add(sourceCodecLabel?.let { R.string.signal_codec row it } ?: R.string.signal_codec.localized(
                if (isContainerMp4 && telemetry == null && track == null) R.string.signal_waiting else R.string.signal_unknown,
            ))
            profile?.let { add(R.string.signal_profile row it.displayName) }
            track?.sampleEntry?.let { add(R.string.signal_sample_entry row it) }
            sourceInput?.codecs?.let { add(R.string.signal_codec_id row it) }
            val isDsdSource = codec == AudioCodec.DSD || codec == AudioCodec.DST ||
                effectiveSuffix == "dsf" || effectiveSuffix == "dff"
            effectiveSampleRateHz?.let { add(R.string.signal_sample_rate row formatSampleRate(it, isDsdSource)) }
            track?.channelLayout?.let { add(R.string.signal_channel_layout row it) }
            effectiveBitDepth?.let { add(R.string.signal_source_depth row "$it bit") }
            effectiveChannelCount?.let { add(R.string.signal_channels row it.toString()) }
            val songBitRateKbps = song?.bitRateKbps?.takeIf { it > 0 }
            when {
                exactBitrateBps != null -> add(R.string.signal_bitrate row formatBitrate(exactBitrateBps))
                songBitRateKbps != null -> add(R.string.signal_reference_rate row "$songBitRateKbps kb/s")
                else -> add(R.string.signal_bitrate.localized(R.string.signal_unknown))
            }
            song?.replayGain?.run {
                trackGainDb?.let { add(R.string.signal_track_gain row formatGain(it)) }
                albumGainDb?.let { add(R.string.signal_album_gain row formatGain(it)) }
                trackPeak?.let { add(R.string.signal_track_peak row it.toString()) }
                albumPeak?.let { add(R.string.signal_album_peak row it.toString()) }
                baseGainDb?.let { add(R.string.signal_base_gain row formatGain(it)) }
                fallbackGainDb?.let { add(R.string.signal_fallback_gain row formatGain(it)) }
            }
        }
    }

    val decoderRows = buildList {
        if (telemetry == null) {
            add(R.string.signal_decoder_state.localized(R.string.signal_waiting))
            if (song != null) add(plannedInputRow(isLocalSong, effectiveTranscodeProfile))
        } else {
            val mode = when (telemetry.decoderMode) {
                PlaybackAudioDecoderMode.MEDIA_CODEC -> R.string.signal_media_codec
                PlaybackAudioDecoderMode.MEDIA_CODEC_HARDWARE -> R.string.signal_hw_codec
                PlaybackAudioDecoderMode.MEDIA_CODEC_SOFTWARE -> R.string.signal_sw_codec
                PlaybackAudioDecoderMode.FFMPEG -> R.string.signal_ffmpeg
                PlaybackAudioDecoderMode.DSD_EXTRACTOR -> R.string.signal_dsd_extractor
                PlaybackAudioDecoderMode.PCM -> R.string.signal_raw_pcm
                PlaybackAudioDecoderMode.PASSTHROUGH -> R.string.signal_passthrough
                PlaybackAudioDecoderMode.OFFLOAD -> R.string.signal_offload
                null -> R.string.signal_unobserved
            }
            add(R.string.signal_decoder_state.localized(mode))
            val renderedInput = when (telemetry.isSourceOriginal) {
                true -> R.string.signal_original
                false -> R.string.signal_transcoded
                null -> R.string.signal_unknown
            }
            add(R.string.signal_input.localized(renderedInput))
            val sourceKind = when (telemetry.sourceKind) {
                PlaybackAudioSourceKind.LOCAL_FILE -> R.string.signal_local
                PlaybackAudioSourceKind.OFFLINE_DOWNLOAD -> R.string.signal_download
                PlaybackAudioSourceKind.STREAM_OR_CACHE -> R.string.signal_stream_cache
                null -> null
            }
            sourceKind?.let { add(R.string.signal_input_location.localized(it)) }
            telemetry.decoderName?.let { add(R.string.signal_decoder_name row it) }
            telemetry.input?.run {
                mimeType?.let { add(R.string.signal_input_format row it) }
                codecs?.let { add(R.string.signal_codec_id row it) }
                val isDsdInput = telemetry.dsdDeliveryMode != DsdDeliveryMode.NONE ||
                    AudioCodec.fromMimeType(mimeType) in setOf(AudioCodec.DSD, AudioCodec.DST)
                sampleRateHz?.let { add(R.string.signal_input_rate row formatSampleRate(it, isDsdInput)) }
                channelCount?.let { add(R.string.signal_input_channels row it.toString()) }
                pcmEncoding?.let { add(R.string.signal_input_pcm row it.label) }
                bitrateBps?.let { add(R.string.signal_bitrate row formatBitrate(it.toLong())) }
            }
        }
        val pcm = telemetry?.decodedPcm
        add(pcm?.pcmEncoding?.let { R.string.signal_decoded_pcm row it.label }
            ?: R.string.signal_decoded_pcm.localized(R.string.signal_unobserved))
        pcm?.sampleRateHz?.let { add(R.string.signal_decoded_rate row "$it Hz") }
        pcm?.channelCount?.let { add(R.string.signal_decoded_channels row it.toString()) }
    }

    val sourceEvidence = buildList {
        if (track != null) add(R.string.signal_file_probe)
        if (sourceInput != null) add(R.string.signal_runtime)
        if (song != null) add(if (isLocalSong) R.string.signal_library_metadata else R.string.signal_server_metadata)
    }
    return PlayerMediaInfo(
        badgeLabel = resolvedBadge.label,
        isAtmos = resolvedBadge.isAtmos,
        sourceRows = sourceRows,
        decoderRows = decoderRows,
        sourceEvidence = sourceEvidence,
        isLosslessBadge = resolvedBadge.isLosslessBadge,
        isSourceLossless = isSourceLossless,
    )
}

private fun resolveQualityLabelBadge(
    codec: AudioCodec?,
    sourceFormat: AudioFormat,
    effectiveSuffix: String?,
    effectiveSampleRateHz: Int?,
    effectiveBitRateKbps: Int?,
    isSourceAtmos: Boolean,
    isSourceLossless: Boolean,
    isDsdSource: Boolean,
    telemetry: PlaybackAudioTelemetry?,
    effectiveTranscodeProfile: TranscodeProfile?,
    hiResLosslessLabel: String = "Hi-Res Lossless",
    losslessLabel: String = "Lossless",
    defaultBadgeLabel: String = DEFAULT_QUALITY_BADGE_LABEL,
): ResolvedQualityBadge {
    // 1. Live confirmed transcoded stream.
    if (telemetry?.isSourceOriginal == false) {
        val transcodedCodec = AudioCodec.fromMimeType(telemetry.input?.mimeType)
            .takeUnless { it == AudioCodec.UNKNOWN }
        val transcodedFormat = effectiveTranscodeProfile?.format
            ?.takeUnless { it == AudioFormat.UNKNOWN || it == AudioFormat.RAW }
        val isTargetLossless = transcodedCodec in LOSSLESS_AUDIO_CODECS ||
            (transcodedCodec == null && transcodedFormat?.isLossless == true)
        val observedBitrateKbps = AudioFormat.bpsToRoundedKbps(telemetry.input?.bitrateBps?.toLong())
            ?: effectiveTranscodeProfile?.maxBitRateKbps?.takeIf { it > 0 }
        if (isTargetLossless) {
            val txRate = telemetry.input?.sampleRateHz?.takeIf { it > 0 } ?: effectiveSampleRateHz
            val badge = AudioQualityBadge.resolve(
                sourceFormat = transcodedFormat ?: AudioFormat.FLAC,
                bitRateKbps = observedBitrateKbps,
                samplingRateHz = txRate,
                isLosslessSource = true,
            )
            return ResolvedQualityBadge(
                label = AlbumMetadataFormatter.resolveQualityLabel(
                    badge = badge,
                    hiResLosslessLabel = hiResLosslessLabel,
                    losslessLabel = losslessLabel,
                ) ?: defaultBadgeLabel,
                isAtmos = false,
                isLosslessBadge = badge.isLossless,
            )
        }
        val txName = transcodedCodec?.label ?: transcodedFormat?.badgeDisplayName
        val label = when {
            txName == null -> defaultBadgeLabel
            observedBitrateKbps != null -> "$txName ${observedBitrateKbps}kbps"
            else -> txName
        }
        return ResolvedQualityBadge(
            label = label,
            isAtmos = false,
            isLosslessBadge = false,
        )
    }

    // 2. Cold-start paused state (no telemetry yet): honor configured non-original transcode target.
    if (telemetry == null && effectiveTranscodeProfile != null && !effectiveTranscodeProfile.isOriginalStream) {
        val targetFormat = effectiveTranscodeProfile.format
            .takeUnless { it == AudioFormat.UNKNOWN || it == AudioFormat.RAW }
        if (targetFormat != null && !targetFormat.isLossless) {
            val rate = effectiveTranscodeProfile.maxBitRateKbps.takeIf { it > 0 }
            val label = if (rate != null) "${targetFormat.badgeDisplayName} ${rate}kbps" else targetFormat.badgeDisplayName
            return ResolvedQualityBadge(
                label = label,
                isAtmos = false,
                isLosslessBadge = false,
            )
        }
    }

    // 3. Dolby Atmos tracks display the unified Dolby Atmos wordmark.
    if (isSourceAtmos) {
        return ResolvedQualityBadge(
            label = DOLBY_ATMOS_BADGE_LABEL,
            isAtmos = true,
            isLosslessBadge = false,
        )
    }

    // 4. Lossless sources follow the bit-depth-independent sample-rate tiers:
    //    >= 88.2 kHz (or DSD) -> Hi-Res Lossless; >= 44.1 kHz (or missing rate) -> Lossless; < 44.1 kHz -> Codec + Bitrate.
    if (isSourceLossless) {
        val losslessFormat = when (codec) {
            AudioCodec.FLAC -> AudioFormat.FLAC
            AudioCodec.ALAC -> AudioFormat.ALAC
            AudioCodec.PCM -> if (effectiveSuffix == "aiff" || effectiveSuffix == "aif") {
                AudioFormat.AIFF
            } else {
                AudioFormat.WAV
            }
            else -> sourceFormat
        }
        val fallbackName = when {
            codec == AudioCodec.PCM -> suffixDisplayLabel(effectiveSuffix) ?: "PCM"
            codec != null -> codec.label
            else -> suffixDisplayLabel(effectiveSuffix)
        }
        val badge = AudioQualityBadge.resolve(
            sourceFormat = losslessFormat,
            bitRateKbps = effectiveBitRateKbps,
            samplingRateHz = effectiveSampleRateHz,
            isDolbyAtmos = false,
            codecLabel = fallbackName,
            isLosslessSource = true,
            isDsdSource = isDsdSource,
        )
        return ResolvedQualityBadge(
            label = AlbumMetadataFormatter.resolveQualityLabel(
                badge = badge,
                hiResLosslessLabel = hiResLosslessLabel,
                losslessLabel = losslessLabel,
            ) ?: defaultBadgeLabel,
            isAtmos = false,
            isLosslessBadge = badge.isLossless,
        )
    }

    // 5. Non-lossless tracks display Codec + Bitrate (omitting bitrate when unavailable; never "Audio 256kbps").
    val concreteCodecName = codec?.label
        ?: suffixDisplayLabel(effectiveSuffix)
        ?: sourceFormat.takeUnless { it == AudioFormat.UNKNOWN || it == AudioFormat.RAW }?.badgeDisplayName
        ?: effectiveSuffix
            ?.takeIf { it.length in 2..6 && it.all(Char::isLetterOrDigit) }
            ?.uppercase(Locale.ROOT)
    val label = when {
        concreteCodecName == null -> defaultBadgeLabel
        effectiveBitRateKbps != null -> "$concreteCodecName ${effectiveBitRateKbps}kbps"
        else -> concreteCodecName
    }
    return ResolvedQualityBadge(
        label = label,
        isAtmos = false,
        isLosslessBadge = false,
    )
}

private fun resolveCodecFormatBadge(
    codec: AudioCodec?,
    sourceFormat: AudioFormat,
    effectiveSuffix: String?,
    isSourceAtmos: Boolean,
    telemetry: PlaybackAudioTelemetry?,
    effectiveTranscodeProfile: TranscodeProfile?,
    defaultBadgeLabel: String = DEFAULT_QUALITY_BADGE_LABEL,
): ResolvedQualityBadge {
    // 1. Live confirmed transcoded stream reports the actual active English codec name.
    if (telemetry?.isSourceOriginal == false) {
        val transcodedCodec = AudioCodec.fromMimeType(telemetry.input?.mimeType)
            .takeUnless { it == AudioCodec.UNKNOWN }
        val transcodedFormat = effectiveTranscodeProfile?.format
            ?.takeUnless { it == AudioFormat.UNKNOWN || it == AudioFormat.RAW }
        val transcodeName = transcodedCodec?.label
            ?: transcodedFormat?.badgeDisplayName
            ?: defaultBadgeLabel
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
        ?: defaultBadgeLabel
    return ResolvedQualityBadge(
        label = fallbackLabel,
        isAtmos = false,
    )
}

private fun plannedInputRow(
    isLocalSong: Boolean,
    effectiveTranscodeProfile: TranscodeProfile?,
): SignalPathRow = when {
    isLocalSong -> R.string.signal_planned_input.localized(R.string.signal_local)
    effectiveTranscodeProfile != null && !effectiveTranscodeProfile.isOriginalStream -> {
        val target = effectiveTranscodeProfile.format.takeUnless { it == AudioFormat.RAW || it == AudioFormat.UNKNOWN }
        val rate = effectiveTranscodeProfile.maxBitRateKbps.takeIf { it > 0 }
        val summary = listOfNotNull(target?.badgeDisplayName, rate?.let { "$it kb/s" }).joinToString(" · ")
        if (summary.isBlank()) R.string.signal_planned_input.localized(R.string.signal_transcoded)
        else R.string.signal_planned_input.localized(R.string.signal_transcoded_target, summary)
    }
    else -> R.string.signal_planned_input.localized(R.string.signal_original)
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

internal val PlaybackPcmEncoding.label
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

private fun formatSampleRate(sampleRateHz: Int, isDsd: Boolean): String {
    if (!isDsd && sampleRateHz < 2_800_000) return "$sampleRateHz Hz"
    val tier = when (sampleRateHz) {
        in 2_800_000..3_100_000 -> "DSD64"
        in 5_600_000..6_200_000 -> "DSD128"
        in 11_200_000..12_400_000 -> "DSD256"
        in 22_400_000..24_800_000 -> "DSD512"
        in 44_800_000..49_600_000 -> "DSD1024"
        else -> null
    }
    if (sampleRateHz < 1_000_000) {
        return if (tier != null) "$sampleRateHz Hz ($tier)" else "$sampleRateHz Hz"
    }
    val mhz = formatDecimalTrimmed(sampleRateHz / 1_000_000.0, maxDecimals = 4)
    return if (tier != null) "$mhz MHz ($tier)" else "$mhz MHz"
}

private fun formatBitrate(bps: Long): String = if (bps % 1000L == 0L) {
    "${bps / 1000L} kb/s"
} else {
    "${formatDecimalTrimmed(bps / 1000.0, maxDecimals = 3)} kb/s"
}

private fun formatDecimalTrimmed(value: Double, maxDecimals: Int): String =
    String.format(Locale.ROOT, "%.${maxDecimals}f", value)
        .trimEnd('0')
        .trimEnd('.')

internal fun formatGain(db: Double) = String.format(Locale.ROOT, "%+.2f dB", db)
