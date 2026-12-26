package com.amplayer.navidrome.core.playback

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import com.amplayer.navidrome.core.model.DsdDeliveryMode
import com.amplayer.navidrome.core.playback.cache.ResolvedPluginStreamTelemetry
import com.amplayer.navidrome.core.playback.dsp.CodecFloatRepackedTo24
import com.amplayer.navidrome.core.playback.usb.UsbExclusiveOutputBridge
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime
import androidx.media3.exoplayer.analytics.DefaultAnalyticsCollector
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.source.MediaSource.MediaPeriodId

/** One collector per primary player. Media3 identifies renderer events by their reading period. */
@UnstableApi
internal class PlaybackAudioAnalytics : DefaultAnalyticsCollector(Clock.DEFAULT) {
    private val tracker = AudioTelemetryTracker<MediaPeriodId>()
    private val window = Timeline.Window()
    private val period = Timeline.Period()
    private val applicationHandler = Handler(Looper.myLooper() ?: Looper.getMainLooper())
    private val codecModes by lazy {
        runCatching {
            MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos.associate { it.name to it.playbackDecoderMode() }
        }.getOrDefault(emptyMap())
    }

    var onTelemetryChanged: (() -> Unit)? = null

    /** Called after a successful configure on the primary sink, including when AudioTrack is reused. */
    fun onDecodedPcmConfigured(config: AudioSink.AudioSinkConfig) {
        val id = config.mediaPeriodId?.takeUnless { it.isAd } ?: return
        applicationHandler.post {
            val timeline = config.timeline
            val index = timeline.getIndexOfPeriod(id.periodUid)
            if (index == C.INDEX_UNSET) return@post
            val key = timeline.audioPeriodKey(timeline.getPeriod(index, period).windowIndex, id) ?: return@post
            tracker.onDecodedPcm(key, config.format.toDecodedPcm())
            onTelemetryChanged?.invoke()
        }
    }

    init {
        addListener(object : AnalyticsListener {
            override fun onAudioInputFormatChanged(
                eventTime: EventTime,
                format: Format,
                decoderReuseEvaluation: DecoderReuseEvaluation?,
            ) {
                val key = eventTime.audioPeriodKey() ?: return
                val reusedDecoder = decoderReuseEvaluation
                    ?.takeIf { it.result != DecoderReuseEvaluation.REUSE_RESULT_NO }
                    ?.let { observedDecoder(it.decoderName) }
                tracker.onInput(
                    key = key,
                    input = format.toAudioInput(),
                    upstreamDecoder = format.customData as? ApeDecoderObservation,
                    reusedDecoder = reusedDecoder,
                    dsdDelivery = format.customData as? DsdDeliveryObservation,
                )
            }

            override fun onAudioDecoderInitialized(
                eventTime: EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long,
            ) {
                val key = eventTime.audioPeriodKey() ?: return
                tracker.onDecoderInitialized(key, observedDecoder(decoderName))
            }

            override fun onAudioDecoderReleased(eventTime: EventTime, decoderName: String) {
                val key = eventTime.audioPeriodKey() ?: return
                tracker.onDecoderReleased(key, decoderName)
            }

            override fun onAudioTrackInitialized(eventTime: EventTime, audioTrackConfig: AudioSink.AudioTrackConfig) {
                val key = eventTime.audioPeriodKey() ?: return
                val isPcm = Util.isEncodingLinearPcm(audioTrackConfig.encoding)
                val output = PlaybackAudioOutput(
                    sampleRateHz = audioTrackConfig.sampleRate.takeIf { it > 0 },
                    channelCount = audioTrackConfig.channelConfig.takeIf { it > 1 }?.let(Integer::bitCount),
                    pcmEncoding = pcmEncoding(audioTrackConfig.encoding),
                )
                val outputMode = when {
                    audioTrackConfig.offload -> PlaybackAudioDecoderMode.OFFLOAD
                    !isPcm -> PlaybackAudioDecoderMode.PASSTHROUGH
                    else -> null
                }
                tracker.onOutput(key, output, outputMode)
            }

            override fun onAudioTrackReleased(eventTime: EventTime, audioTrackConfig: AudioSink.AudioTrackConfig) {
                eventTime.audioPeriodKey()?.let(tracker::onOutputReleased)
            }

            override fun onEvents(player: Player, events: AnalyticsListener.Events) {
                if (events.contains(AnalyticsListener.EVENT_MEDIA_ITEM_TRANSITION)) {
                    PlaybackOutputRoutes.clearStaleDsdRouteMetadata()
                }
                if (events.containsAny(
                        AnalyticsListener.EVENT_AUDIO_INPUT_FORMAT_CHANGED,
                        AnalyticsListener.EVENT_AUDIO_DECODER_INITIALIZED,
                        AnalyticsListener.EVENT_AUDIO_DECODER_RELEASED,
                        AnalyticsListener.EVENT_AUDIO_TRACK_INITIALIZED,
                        AnalyticsListener.EVENT_AUDIO_TRACK_RELEASED,
                        AnalyticsListener.EVENT_TRACKS_CHANGED,
                        AnalyticsListener.EVENT_MEDIA_ITEM_TRANSITION,
                        AnalyticsListener.EVENT_POSITION_DISCONTINUITY,
                        AnalyticsListener.EVENT_TIMELINE_CHANGED,
                    )
                ) onTelemetryChanged?.invoke()
            }
        })
    }

    fun clear() = tracker.clear()

    fun snapshot(player: Player, queueItemId: String?): PlaybackAudioTelemetry? {
        val item = player.currentMediaItem
        if (queueItemId == null || item?.mediaId != queueItemId ||
            player.playbackState == Player.STATE_IDLE || player.playerError != null
        ) return null
        val key = generateCurrentPlayerMediaPeriodEventTime().audioPeriodKey() ?: return null
        val timeline = player.currentTimeline
        val periodIndex = player.currentPeriodIndex
        if (key.queueItemId != queueItemId || periodIndex !in 0 until timeline.periodCount ||
            timeline.getUidOfPeriod(periodIndex) != key.period.periodUid
        ) return null

        val local = item.localConfiguration
        val tag = local?.tag as? PlaybackAudioSourceObservation
        val pluginTelemetry = tag?.pluginStreamTelemetry
        val isLocal = local?.uri?.scheme == "file" || local?.uri?.scheme == "content"
        val sourceKind = when {
            isLocal -> PlaybackAudioSourceKind.LOCAL_FILE
            tag?.routedToStream == false -> PlaybackAudioSourceKind.OFFLINE_DOWNLOAD
            tag?.routedToStream == true -> PlaybackAudioSourceKind.STREAM_OR_CACHE
            else -> null
        }
        val routeSnapshot = PlaybackOutputRoutes.currentTelemetrySnapshot()
        val usbStream = UsbExclusiveOutputBridge.activeStream.value
        val isSourceOriginal = when {
            isLocal -> true
            pluginTelemetry?.isServerTranscoded == true -> false
            pluginTelemetry?.isServerTranscoded == false -> true
            else -> tag?.isSourceOriginal
        }

        // The selected format is useful before the renderer begins reading this period.
        val selected = player.currentTracks.groups.firstNotNullOfOrNull { group ->
            if (group.type != C.TRACK_TYPE_AUDIO) null
            else (0 until group.length).firstOrNull(group::isTrackSelected)?.let(group::getTrackFormat)
        }
        if (selected == null) {
            val fallbackInput = mergePluginStreamTelemetry(observed = null, pluginTelemetry = pluginTelemetry)
            if (fallbackInput == null && pluginTelemetry == null) return null
            return PlaybackAudioTelemetry(
                queueItemId = key.queueItemId,
                input = fallbackInput,
                isSourceOriginal = isSourceOriginal,
                sourceKind = sourceKind,
                backendKind = routeSnapshot?.backendKind,
                hardwareSampleRateHz = routeSnapshot?.hardwareSampleRateHz,
                hardwarePcmEncoding = routeSnapshot?.hardwarePcmEncoding,
                negotiatedSampleRateHz = routeSnapshot?.negotiatedSampleRateHz,
                negotiatedPcmEncoding = routeSnapshot?.negotiatedPcmEncoding,
                supportsBitPerfectMixer = routeSnapshot?.supportsBitPerfectMixer,
                dopFallbackReason = null,
                mixerStatus = routeSnapshot?.mixerStatus,
                mixerDetail = routeSnapshot?.mixerDetail,
                bufferCapacityFrames = routeSnapshot?.bufferCapacityFrames,
                xRunCount = routeSnapshot?.xRunCount,
                bluetoothCodecLabel = routeSnapshot?.bluetoothCodecLabel,
                resolvedQualityTier = pluginTelemetry?.actualQuality,
                isPreview = pluginTelemetry?.isPreview == true,
                pluginSourceFormat = pluginTelemetry?.sourceFormat,
                usbExclusiveActive = usbStream != null,
                usbBitPerfect = usbStream?.isBitPerfect,
                usbDacLockStatusKnown = usbStream?.dacLockStatusKnown,
                usbDeviceName = usbStream?.deviceName,
            )
        }
        val telemetry = tracker.snapshot(
            key = key,
            selectedInput = selected.toAudioInput(),
            selectedApeDecoder = selected.customData as? ApeDecoderObservation,
            selectedDsdDelivery = selected.customData as? DsdDeliveryObservation,
        )
            ?: return null
        val (mode, decoderName) = resolveObservedDecoder(telemetry)
        val resolvedDsdMode = usbStream?.dsdDeliveryMode?.takeIf { it != DsdDeliveryMode.NONE }
            ?: telemetry.dsdDeliveryMode
        val dsdFallbackReason = if (resolvedDsdMode == DsdDeliveryMode.DSD_TO_PCM) {
            usbStream?.fallbackDetail ?: telemetry.dsdConversionReason ?: routeSnapshot?.dopFallbackReason
        } else {
            usbStream?.fallbackDetail
        }
        return telemetry.copy(
            input = mergePluginStreamTelemetry(observed = telemetry.input, pluginTelemetry = pluginTelemetry),
            decoderName = decoderName,
            decoderMode = mode,
            dsdDeliveryMode = resolvedDsdMode,
            isSourceOriginal = isSourceOriginal,
            sourceKind = sourceKind,
            backendKind = routeSnapshot?.backendKind,
            hardwareSampleRateHz = routeSnapshot?.hardwareSampleRateHz,
            hardwarePcmEncoding = routeSnapshot?.hardwarePcmEncoding,
            negotiatedSampleRateHz = routeSnapshot?.negotiatedSampleRateHz,
            negotiatedPcmEncoding = routeSnapshot?.negotiatedPcmEncoding,
            supportsBitPerfectMixer = routeSnapshot?.supportsBitPerfectMixer,
            dopFallbackReason = dsdFallbackReason,
            mixerStatus = routeSnapshot?.mixerStatus,
            mixerDetail = routeSnapshot?.mixerDetail,
            bufferCapacityFrames = routeSnapshot?.bufferCapacityFrames,
            xRunCount = routeSnapshot?.xRunCount,
            bluetoothCodecLabel = routeSnapshot?.bluetoothCodecLabel,
            resolvedQualityTier = pluginTelemetry?.actualQuality,
            isPreview = pluginTelemetry?.isPreview == true,
            pluginSourceFormat = pluginTelemetry?.sourceFormat,
            usbExclusiveActive = usbStream != null,
            usbBitPerfect = usbStream?.isBitPerfect,
            usbDacLockStatusKnown = usbStream?.dacLockStatusKnown,
            usbDeviceName = usbStream?.deviceName,
        )
    }

    private fun observedDecoder(name: String) = ObservedAudioDecoder.fromRenderer(name) {
        codecModes[it] ?: PlaybackAudioDecoderMode.MEDIA_CODEC
    }

    private fun EventTime.audioPeriodKey(): AudioPeriodKey<MediaPeriodId>? =
        mediaPeriodId?.let { timeline.audioPeriodKey(windowIndex, it) }

    private fun Timeline.audioPeriodKey(windowIndex: Int, id: MediaPeriodId): AudioPeriodKey<MediaPeriodId>? {
        if (id.isAd || windowIndex !in 0 until windowCount) return null
        return AudioPeriodKey(getWindow(windowIndex, window).mediaItem.mediaId, id)
    }
}

private val MP4_CONTAINER_MIMES = setOf(
    "audio/mp4",
    "video/mp4",
    "application/mp4",
    "audio/m4a",
    "audio/x-m4a",
)

internal fun mergePluginStreamTelemetry(
    observed: PlaybackAudioInput?,
    pluginTelemetry: ResolvedPluginStreamTelemetry?,
): PlaybackAudioInput? {
    if (pluginTelemetry == null) return observed
    val rawFallbackMime = pluginTelemetry.mimeType?.trim()?.takeIf { it.isNotEmpty() }
    val fallbackIsContainerMp4 = rawFallbackMime?.substringBefore(';')?.trim()?.lowercase() in MP4_CONTAINER_MIMES
    val fallbackBitrate = pluginTelemetry.bitrateBps?.takeIf { it > 0 }
    val fallbackSampleRate = pluginTelemetry.sampleRateHz?.takeIf { it > 0 }
    val fallbackBitDepth = pluginTelemetry.bitDepth?.takeIf { it > 0 }
    if (observed == null) {
        if (rawFallbackMime == null && fallbackBitrate == null && fallbackSampleRate == null && fallbackBitDepth == null) {
            return null
        }
        return PlaybackAudioInput(
            mimeType = rawFallbackMime,
            containerMimeType = rawFallbackMime.takeIf { fallbackIsContainerMp4 },
            bitrateBps = fallbackBitrate,
            sampleRateHz = fallbackSampleRate,
            bitDepth = fallbackBitDepth,
        )
    }
    return observed.copy(
        mimeType = observed.mimeType?.takeIf { it.isNotBlank() } ?: rawFallbackMime,
        containerMimeType = observed.containerMimeType?.takeIf { it.isNotBlank() }
            ?: rawFallbackMime.takeIf { fallbackIsContainerMp4 },
        bitrateBps = observed.bitrateBps?.takeIf { it > 0 } ?: fallbackBitrate,
        sampleRateHz = observed.sampleRateHz?.takeIf { it > 0 } ?: fallbackSampleRate,
        bitDepth = observed.bitDepth?.takeIf { it > 0 } ?: fallbackBitDepth,
    )
}

@UnstableApi
internal fun Format.toAudioInput(): PlaybackAudioInput {
    val dsd = customData as? DsdDeliveryObservation
    val encoding = if (dsd == null) pcmEncoding(pcmEncoding) else null
    return PlaybackAudioInput(
        mimeType = if (dsd != null) "audio/dsd" else sampleMimeType?.takeIf(String::isNotBlank),
        codecs = codecs?.takeIf(String::isNotBlank),
        bitrateBps = averageBitrate.takeIf { it > 0 },
        sampleRateHz = if (dsd != null) dsd.sourceSampleRateHz else sampleRate.takeIf { it > 0 },
        channelCount = if (dsd != null) (dsd.sourceChannelCount ?: channelCount.takeIf { it > 0 }) else channelCount.takeIf { it > 0 },
        formatId = id?.takeIf(String::isNotBlank),
        containerMimeType = containerMimeType?.takeIf(String::isNotBlank),
        pcmEncoding = encoding,
        bitDepth = if (dsd != null) 1 else FfmpegLibrary.getSourceBitDepth(this).takeIf { it > 0 } ?: encoding?.bitDepth,
    )
}

@UnstableApi
internal fun Format.toDecodedPcm(): PlaybackAudioOutput? {
    if (sampleMimeType != MimeTypes.AUDIO_RAW) return null
    return PlaybackAudioOutput(
        sampleRateHz = sampleRate.takeIf { it > 0 },
        channelCount = channelCount.takeIf { it > 0 },
        pcmEncoding = pcmEncoding(if (customData === CodecFloatRepackedTo24) C.ENCODING_PCM_FLOAT else pcmEncoding),
    ).takeIf { it.sampleRateHz != null || it.channelCount != null || it.pcmEncoding != null }
}

internal fun resolveObservedDecoder(
    telemetry: PlaybackAudioTelemetry,
): Pair<PlaybackAudioDecoderMode?, String?> {
    val isDsdPlayback = telemetry.dsdDeliveryMode != DsdDeliveryMode.NONE
    val mode = telemetry.decoderMode ?: when {
        isDsdPlayback -> PlaybackAudioDecoderMode.DSD_EXTRACTOR
        telemetry.output?.pcmEncoding != null && telemetry.input?.mimeType == MimeTypes.AUDIO_RAW ->
            PlaybackAudioDecoderMode.PCM
        else -> null
    }
    val decoderName = telemetry.decoderName ?: "DsdExtractor".takeIf { isDsdPlayback }
    return mode to decoderName
}

internal fun MediaCodecInfo.playbackDecoderMode(): PlaybackAudioDecoderMode =
    mediaCodecDecoderMode(isSoftwareOnly, isHardwareAccelerated)

internal fun mediaCodecDecoderMode(softwareOnly: Boolean, hardwareAccelerated: Boolean): PlaybackAudioDecoderMode = when {
    softwareOnly -> PlaybackAudioDecoderMode.MEDIA_CODEC_SOFTWARE
    hardwareAccelerated -> PlaybackAudioDecoderMode.MEDIA_CODEC_HARDWARE
    else -> PlaybackAudioDecoderMode.MEDIA_CODEC
}

internal fun pcmEncoding(encoding: Int): PlaybackPcmEncoding? = when (encoding) {
    C.ENCODING_PCM_8BIT -> PlaybackPcmEncoding.PCM_8_BIT
    C.ENCODING_PCM_16BIT -> PlaybackPcmEncoding.PCM_16_BIT
    C.ENCODING_PCM_24BIT -> PlaybackPcmEncoding.PCM_24_BIT
    C.ENCODING_PCM_32BIT -> PlaybackPcmEncoding.PCM_32_BIT
    C.ENCODING_PCM_FLOAT -> PlaybackPcmEncoding.PCM_FLOAT
    C.ENCODING_PCM_16BIT_BIG_ENDIAN -> PlaybackPcmEncoding.PCM_16_BIT_BIG_ENDIAN
    C.ENCODING_PCM_24BIT_BIG_ENDIAN -> PlaybackPcmEncoding.PCM_24_BIT_BIG_ENDIAN
    C.ENCODING_PCM_32BIT_BIG_ENDIAN -> PlaybackPcmEncoding.PCM_32_BIT_BIG_ENDIAN
    C.ENCODING_PCM_FLOAT_BIG_ENDIAN -> PlaybackPcmEncoding.PCM_FLOAT_BIG_ENDIAN
    C.ENCODING_PCM_DOUBLE -> PlaybackPcmEncoding.PCM_DOUBLE
    C.ENCODING_PCM_DOUBLE_BIG_ENDIAN -> PlaybackPcmEncoding.PCM_DOUBLE_BIG_ENDIAN
    else -> null
}
