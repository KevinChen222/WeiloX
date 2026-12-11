package com.amplayer.navidrome.core.playback

import com.amplayer.navidrome.core.model.AudioFormat
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.cache.ResolvedPluginStreamTelemetry

/** The media opened for playback takes precedence over the current network preference. */
internal fun effectiveSourceProfile(
    requested: TranscodeProfile,
    local: Boolean,
    telemetry: PlaybackAudioTelemetry?,
): TranscodeProfile {
    if (local || telemetry?.isSourceOriginal == true) return TranscodeProfile.WiFiDefault
    if (telemetry?.isSourceOriginal != false) return requested
    val input = telemetry.input
    val format = AudioFormat.fromSuffixOrMime(null, input?.mimeType)
    if (telemetry.sourceKind == PlaybackAudioSourceKind.OFFLINE_DOWNLOAD || requested.isOriginalStream) {
        return TranscodeProfile(format, AudioFormat.bpsToRoundedKbps(input?.bitrateBps?.toLong()) ?: 0)
    }
    return requested
}

/** One playlist item owns this tag. Conflicting opens leave its source quality unknown. */
internal class PlaybackAudioSourceObservation {
    @Volatile
    var isSourceOriginal: Boolean? = null
        private set

    @Volatile
    var routedToStream: Boolean? = null
        private set

    @Volatile
    var pluginStreamTelemetry: ResolvedPluginStreamTelemetry? = null
        private set

    private var hasOpened = false

    @Synchronized
    fun onOpened(
        original: Boolean?,
        stream: Boolean,
        pluginTelemetry: ResolvedPluginStreamTelemetry? = null,
    ) {
        isSourceOriginal = if (!hasOpened || isSourceOriginal == original) original else null
        routedToStream = if (!hasOpened || routedToStream == stream) stream else null
        if (pluginTelemetry != null) {
            pluginStreamTelemetry = pluginTelemetry
        }
        hasOpened = true
    }
}
