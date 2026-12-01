package com.amplayer.navidrome.core.playback

internal data class AudioPeriodKey<P : Any>(val queueItemId: String, val period: P)

internal data class ObservedAudioDecoder(val name: String, val mode: PlaybackAudioDecoderMode) {
    companion object {
        fun fromRenderer(name: String, mediaCodecMode: (String) -> PlaybackAudioDecoderMode): ObservedAudioDecoder =
            ObservedAudioDecoder(
                name,
                // FfmpegAudioDecoder.getName() returns ffmpeg<version>-<codec>.
                if (name.startsWith("ffmpeg")) PlaybackAudioDecoderMode.FFMPEG else mediaCodecMode(name),
            )
    }
}

/** The local APE bridge can decode in MediaCodec before delivering PCM to Media3. */
internal data class ApeDecoderObservation(val input: PlaybackAudioInput, val decoder: ObservedAudioDecoder)

/** Reading may run ahead of playout. Keep observations keyed by period until it is current. */
internal class AudioTelemetryTracker<P : Any> {
    private class Observation {
        var input: PlaybackAudioInput? = null
        var upstreamDecoder: ApeDecoderObservation? = null
        var decoder: ObservedAudioDecoder? = null
        var decoderInitializedSinceInput = false
        var output: PlaybackAudioOutput? = null
        var outputMode: PlaybackAudioDecoderMode? = null
    }

    private val observations = LinkedHashMap<AudioPeriodKey<P>, Observation>(8, 0.75f, true)

    fun onInput(
        key: AudioPeriodKey<P>,
        input: PlaybackAudioInput,
        upstreamDecoder: ApeDecoderObservation?,
        reusedDecoder: ObservedAudioDecoder?,
    ) = update(key) {
        if (this.input != null && (this.input != input || this.upstreamDecoder != upstreamDecoder ||
                (decoder != null && reusedDecoder == null && !decoderInitializedSinceInput))
        ) {
            output = null
            outputMode = null
        }
        this.input = input
        this.upstreamDecoder = upstreamDecoder
        decoder = reusedDecoder ?: decoder.takeIf { decoderInitializedSinceInput }
        decoderInitializedSinceInput = false
    }

    fun onDecoderInitialized(key: AudioPeriodKey<P>, decoder: ObservedAudioDecoder) = update(key) {
        this.decoder = decoder
        decoderInitializedSinceInput = true
        output = null
        outputMode = null
    }

    fun onDecoderReleased(key: AudioPeriodKey<P>, name: String) {
        observations[key]?.takeIf { it.decoder?.name == name }?.apply {
            decoder = null
            decoderInitializedSinceInput = false
            output = null
            outputMode = null
        }
    }

    fun onOutput(
        key: AudioPeriodKey<P>,
        output: PlaybackAudioOutput,
        outputMode: PlaybackAudioDecoderMode?,
    ) = update(key) {
        this.output = output
        this.outputMode = outputMode
    }

    fun snapshot(
        key: AudioPeriodKey<P>,
        selectedInput: PlaybackAudioInput? = null,
        selectedApeDecoder: ApeDecoderObservation? = null,
    ): PlaybackAudioTelemetry? {
        val observed = observations[key]
        val upstream = observed?.upstreamDecoder ?: selectedApeDecoder
        val input = upstream?.input?.copy(formatId = observed?.input?.formatId ?: selectedInput?.formatId)
            ?: observed?.input ?: selectedInput
        val decoder = upstream?.decoder ?: observed?.decoder
        val output = observed?.output
        val mode = observed?.outputMode ?: decoder?.mode
        if (input == null && decoder == null && output == null) return null
        return PlaybackAudioTelemetry(key.queueItemId, input, decoder?.name, mode, output)
    }

    fun clear() = observations.clear()

    private inline fun update(key: AudioPeriodKey<P>, action: Observation.() -> Unit) {
        observations.getOrPut(key, ::Observation).action()
        if (observations.size > 8) {
            val entries = observations.entries.iterator()
            entries.next()
            entries.remove()
        }
    }
}
