package com.amplayer.navidrome.core.playback.usb

import android.media.AudioFormat
import androidx.media3.common.C
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import com.amplayer.navidrome.core.model.DsdDeliveryMode
import com.amplayer.navidrome.core.model.DsdOutputMode
import com.amplayer.navidrome.core.playback.DsdDeliveryObservation
import java.util.concurrent.CopyOnWriteArraySet

internal data class UsbExclusiveRoutingContext(
    val dsdOutputMode: DsdOutputMode = DsdOutputMode.AUTO,
    val pauseOnDirectOutputFailure: Boolean = false,
    val sourceSupportsBitPerfect: Boolean = true,
    val hasActiveDspOrEq: Boolean = false,
    val playbackSpeed: Float = 1.0f,
    val softwareVolume: Float = 1.0f,
    val autoBypassDspForDirectDsd: Boolean = false,
)

/**
 * Media3 [AudioOutputProvider] delegating to [UsbExclusiveAudioOutput] when USB DAC Exclusive
 * mode is explicitly enabled and connected on the primary player, and otherwise falling through
 * untouched to the system output provider (`AaudioAudioOutputProvider` / `AudioTrack`).
 */
@UnstableApi
internal class UsbExclusiveAudioOutputProvider(
    private val systemFallback: AudioOutputProvider,
    private val sessionManager: UsbExclusiveSessionManager,
    private val isPrimary: () -> Boolean,
    private val routingContextProvider: () -> UsbExclusiveRoutingContext,
    private val nativeBackend: UsbAudioNativeBackend = UsbAudioNativeBridge,
    private val onUsbOutputCreated: (UsbExclusiveAudioOutput, UsbExclusiveStreamTelemetry) -> Unit = { _, _ -> },
    private val onUsbOutputTelemetry: (UsbExclusiveStreamTelemetry) -> Unit = {},
    private val onUsbOutputReleased: (UsbExclusiveAudioOutput) -> Unit = {},
    private val onDirectFailurePauseRequested: (UsbNegotiationResult) -> Unit = {},
) : AudioOutputProvider {

    private val listeners = CopyOnWriteArraySet<AudioOutputProvider.Listener>()

    @Volatile private var lastNegotiation: UsbNegotiationResult? = null
    @Volatile private var lastDeviceKey: String? = null
    @Volatile private var lastDeviceName: String? = null
    @Volatile private var released = false

    override fun getFormatSupport(formatConfig: AudioOutputProvider.FormatConfig): AudioOutputProvider.FormatSupport {
        if (!shouldRouteViaUsbExclusive(formatConfig)) {
            return systemFallback.getFormatSupport(formatConfig)
        }
        val negotiation = negotiateForFormat(formatConfig)
        if (negotiation.isUsbExclusiveActive && negotiation.altSetting != null) {
            return AudioOutputProvider.FormatSupport.Builder()
                .setFormatSupportLevel(AudioOutputProvider.FORMAT_SUPPORTED_DIRECTLY)
                .build()
        }
        return systemFallback.getFormatSupport(formatConfig)
    }

    @Synchronized
    override fun getOutputConfig(formatConfig: AudioOutputProvider.FormatConfig): AudioOutputProvider.OutputConfig {
        if (!shouldRouteViaUsbExclusive(formatConfig)) {
            lastNegotiation = null
            return systemFallback.getOutputConfig(formatConfig)
        }
        val snap = sessionManager.snapshot.value
        val negotiation = negotiateForFormat(formatConfig)
        UsbAudioDiagnosticsBridge.recordNegotiation(snap.activeDeviceKey, negotiation)

        if (negotiation.routeKind == UsbNegotiatedRouteKind.PAUSE_ON_DIRECT_FAILURE) {
            lastNegotiation = negotiation
            onDirectFailurePauseRequested(negotiation)
            throw AudioOutputProvider.ConfigurationException(
                negotiation.fallbackDetail ?: "Direct DSD output failed",
            )
        }

        val alt = negotiation.altSetting
        if (!negotiation.isUsbExclusiveActive || alt == null) {
            lastNegotiation = null
            return systemFallback.getOutputConfig(formatConfig)
        }

        lastNegotiation = negotiation
        lastDeviceKey = snap.activeDeviceKey
        lastDeviceName = snap.activeDeviceName

        val format = formatConfig.format
        val channels = format.channelCount.coerceAtLeast(1)
        val channelMask = Util.getAudioTrackChannelConfig(channels)
            .takeIf { it != AudioFormat.CHANNEL_INVALID }
            ?: AudioFormat.CHANNEL_OUT_STEREO
        val encoding = format.pcmEncoding.takeIf { it != C.ENCODING_INVALID } ?: C.ENCODING_PCM_32BIT
        val frameBytes = Util.getPcmFrameSize(encoding, channels).coerceAtLeast(4)
        val sampleRate = format.sampleRate.coerceAtLeast(44_100)
        val bufferFrames = (sampleRate / 4).coerceAtLeast(4_096)

        return AudioOutputProvider.OutputConfig.Builder()
            .setEncoding(encoding)
            .setSampleRate(sampleRate)
            .setChannelMask(channelMask)
            .setAudioAttributes(formatConfig.audioAttributes)
            .setBufferSize(bufferFrames * frameBytes)
            .setAudioSessionId(formatConfig.audioSessionId)
            .setUsePlaybackParameters(false)
            .setIsOffload(false)
            .setIsTunneling(false)
            .build()
    }

    @Synchronized
    override fun getAudioOutput(config: AudioOutputProvider.OutputConfig): AudioOutput {
        val negotiation = lastNegotiation
        val alt = negotiation?.altSetting
        val endpoint = alt?.outEndpoint
        val snap = sessionManager.snapshot.value

        if (released ||
            !isPrimary() ||
            negotiation == null ||
            !negotiation.isUsbExclusiveActive ||
            alt == null ||
            endpoint == null ||
            !snap.isReadyForExclusiveAudio ||
            !nativeBackend.isAvailable()
        ) {
            return systemFallback.getAudioOutput(config)
        }

        val configured = sessionManager.configureStreamingAltSetting(alt, negotiation.wireSampleRateHz)
            ?: throw AudioOutputProvider.InitializationException()
        val (fd, generation) = configured

        val wireMode = when (negotiation.routeKind) {
            UsbNegotiatedRouteKind.USB_NATIVE_DSD -> UsbAudioNativeBridge.WIRE_MODE_NATIVE_DSD
            UsbNegotiatedRouteKind.USB_DOP -> if (alt.subframeSizeBytes >= 4) {
                UsbAudioNativeBridge.WIRE_MODE_DOP_32
            } else {
                UsbAudioNativeBridge.WIRE_MODE_DOP_24
            }
            else -> UsbAudioNativeBridge.WIRE_MODE_PCM
        }

        val handle = nativeBackend.openStream(
            fd = fd,
            outEndpoint = endpoint.address,
            maxPacketSize = endpoint.maxPacketSize,
            packetIntervalUframes = endpoint.interval,
            sampleRateHz = negotiation.wireSampleRateHz,
            channelCount = negotiation.wireChannels,
            bytesPerSample = alt.subframeSizeBytes,
            wireMode = wireMode,
            feedbackEndpoint = endpoint.feedbackEndpointAddress,
            feedbackMaxPacket = endpoint.feedbackMaxPacketSize,
            isUac2 = alt.uacVersion == UsbAudioClassVersion.UAC2,
        )
        if (handle == 0L) {
            sessionManager.resetStreamingAltToZero(generation)
            throw AudioOutputProvider.InitializationException()
        }

        val deviceKey = lastDeviceKey ?: snap.activeDeviceKey ?: "usb:unknown"
        val deviceName = lastDeviceName ?: snap.activeDeviceName ?: "USB DAC"
        lateinit var output: UsbExclusiveAudioOutput
        output = UsbExclusiveAudioOutput(
            backend = nativeBackend,
            streamHandle = handle,
            sessionManager = sessionManager,
            sessionGeneration = generation,
            outputConfig = config,
            negotiation = negotiation,
            deviceKey = deviceKey,
            deviceName = deviceName,
            onTelemetryUpdated = onUsbOutputTelemetry,
            onReleased = { onUsbOutputReleased(output) },
            onRerouteRequested = ::notifyFormatSupportChanged,
        )
        onUsbOutputCreated(output, output.currentTelemetry)
        return output
    }

    fun invalidateUsbRouting() {
        lastNegotiation = null
        notifyFormatSupportChanged()
    }

    override fun addListener(listener: AudioOutputProvider.Listener) {
        listeners.add(listener)
        systemFallback.addListener(listener)
    }

    override fun removeListener(listener: AudioOutputProvider.Listener) {
        listeners.remove(listener)
        systemFallback.removeListener(listener)
    }

    override fun setClock(clock: Clock) = systemFallback.setClock(clock)
    override fun hasPendingReleases(): Boolean = systemFallback.hasPendingReleases()

    override fun release() {
        released = true
        lastNegotiation = null
        listeners.clear()
        systemFallback.release()
    }

    private fun shouldRouteViaUsbExclusive(formatConfig: AudioOutputProvider.FormatConfig): Boolean {
        if (released || !isPrimary()) return false
        if (formatConfig.enableOffload || formatConfig.enableTunneling) return false
        if (!nativeBackend.isAvailable()) return false
        return sessionManager.snapshot.value.isReadyForExclusiveAudio
    }

    private fun negotiateForFormat(formatConfig: AudioOutputProvider.FormatConfig): UsbNegotiationResult {
        val snap = sessionManager.snapshot.value
        val ctx = routingContextProvider()
        val format = formatConfig.format
        val dsdObs = format.customData as? DsdDeliveryObservation
        val isDsd = dsdObs != null && dsdObs.mode != DsdDeliveryMode.NONE
        val effectiveRate = if (isDsd && (dsdObs.mode == DsdDeliveryMode.DOP || dsdObs.mode == DsdDeliveryMode.NATIVE_DSD)) {
            format.sampleRate * 16
        } else {
            format.sampleRate.coerceAtLeast(44_100)
        }
        val sourceBitDepth = when (format.pcmEncoding) {
            C.ENCODING_PCM_16BIT -> 16
            C.ENCODING_PCM_24BIT -> 24
            C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> 32
            else -> 24
        }
        return UsbDirectOutputNegotiator.negotiate(
            UsbNegotiationRequest(
                isDsdSource = isDsd && dsdObs.mode != DsdDeliveryMode.DSD_TO_PCM,
                sourceSampleRateHz = effectiveRate,
                sourceChannelCount = format.channelCount.coerceAtLeast(2),
                sourceBitDepth = sourceBitDepth,
                capabilities = snap.capabilities,
                connectionState = snap.state,
                dsdOutputMode = ctx.dsdOutputMode,
                pauseOnDirectOutputFailure = ctx.pauseOnDirectOutputFailure,
                sourceSupportsBitPerfect = ctx.sourceSupportsBitPerfect,
                hasActiveDspOrEq = ctx.hasActiveDspOrEq,
                playbackSpeed = ctx.playbackSpeed,
                softwareVolume = ctx.softwareVolume,
                isOffload = formatConfig.enableOffload,
                isTunneling = formatConfig.enableTunneling,
                autoBypassDspForDirectDsd = ctx.autoBypassDspForDirectDsd,
            ),
        )
    }

    private fun notifyFormatSupportChanged() {
        listeners.forEach { it.onFormatSupportChanged() }
    }
}
