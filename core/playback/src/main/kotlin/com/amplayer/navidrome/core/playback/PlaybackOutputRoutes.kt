package com.amplayer.navidrome.core.playback

import android.content.Context
import android.media.AudioAttributes as PlatformAudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioProfile
import android.media.AudioRouting
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.annotation.RequiresApi
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioTrackAudioOutput
import com.amplayer.navidrome.core.model.AudioDeviceCategory
import com.amplayer.navidrome.core.model.DsdOutputMode
import com.amplayer.navidrome.core.model.MixerNegotiationStatus
import com.amplayer.navidrome.core.model.OutputBackendKind
import com.amplayer.navidrome.core.playback.media.dsd.DopGateDecision
import com.amplayer.navidrome.core.playback.media.dsd.DopGateInput
import com.amplayer.navidrome.core.playback.media.dsd.DopSafetyGate
import com.amplayer.navidrome.core.playback.output.AaudioAudioOutput
import com.amplayer.navidrome.core.playback.output.AaudioStreamInfo
import com.amplayer.navidrome.core.playback.output.Android14MixerAttributeNegotiator
import com.amplayer.navidrome.core.playback.output.BluetoothCodecObserver
import com.amplayer.navidrome.core.playback.output.MixerNegotiationResult
import com.amplayer.navidrome.core.playback.output.platformToMedia3PcmEncoding
import com.amplayer.navidrome.core.playback.usb.UsbExclusiveOutputBridge
import com.amplayer.navidrome.core.playback.usb.UsbExclusiveStreamTelemetry
import kotlin.math.abs
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

data class BitPerfectPcmFormat(
    val sampleRateHz: Int,
    val pcmEncoding: Int,
    val channelMask: Int,
)

data class PlaybackOutputDeviceCapabilities(
    val deviceId: Int? = null,
    val category: AudioDeviceCategory = AudioDeviceCategory.OTHER,
    val supportedSampleRatesHz: List<Int> = emptyList(),
    val supportedPcmEncodings: List<Int> = emptyList(),
    val supportedBitDepths: List<Int> = emptyList(),
    val supportsBitPerfectMixer: Boolean = false,
    val bitPerfectFormats: List<BitPerfectPcmFormat> = emptyList(),
)

data class PlaybackOutputDevice(
    val type: Int,
    val productName: String?,
    val category: AudioDeviceCategory = categorizeAudioDeviceType(type),
    val bluetoothCodecLabel: String? = null,
    val supportedSampleRatesHz: List<Int> = emptyList(),
    val mixerStatus: MixerNegotiationStatus = MixerNegotiationStatus.NOT_APPLICABLE,
    val mixerDetail: String? = null,
    val backendKind: OutputBackendKind? = null,
    val bufferCapacityFrames: Int? = null,
    val xRunCount: Int? = null,
    val hardwareSampleRateHz: Int? = null,
    val hardwarePcmEncoding: PlaybackPcmEncoding? = null,
    val supportedPcmEncodings: List<PlaybackPcmEncoding> = emptyList(),
    val supportsBitPerfectMixer: Boolean? = null,
    val negotiatedSampleRateHz: Int? = null,
    val negotiatedPcmEncoding: PlaybackPcmEncoding? = null,
    val dopFallbackReason: String? = null,
)

fun categorizeAudioDeviceType(type: Int): AudioDeviceCategory = when (type) {
    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE,
    -> AudioDeviceCategory.SPEAKER

    AudioDeviceInfo.TYPE_WIRED_HEADSET,
    AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
    AudioDeviceInfo.TYPE_LINE_ANALOG,
    AudioDeviceInfo.TYPE_LINE_DIGITAL,
    AudioDeviceInfo.TYPE_AUX_LINE,
    -> AudioDeviceCategory.WIRED

    AudioDeviceInfo.TYPE_USB_DEVICE,
    AudioDeviceInfo.TYPE_USB_HEADSET,
    AudioDeviceInfo.TYPE_USB_ACCESSORY,
    -> AudioDeviceCategory.USB_DAC

    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
    AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
    AudioDeviceInfo.TYPE_BLE_HEADSET,
    AudioDeviceInfo.TYPE_BLE_SPEAKER,
    AudioDeviceInfo.TYPE_BLE_BROADCAST,
    AudioDeviceInfo.TYPE_HEARING_AID,
    -> AudioDeviceCategory.BLUETOOTH

    else -> AudioDeviceCategory.OTHER
}

internal data class OutputDeviceDescriptor(
    val id: Int,
    val type: Int,
    val isSink: Boolean = true,
    val isMediaRouted: Boolean = false,
    val supportsBitPerfect: Boolean = false,
)

internal object OutputDeviceSelector {
    fun selectBestMediaOutputId(
        devices: List<OutputDeviceDescriptor>,
        preferredDeviceId: Int? = null,
    ): Int? {
        val sinks = devices.filter { it.isSink }
        if (preferredDeviceId != null && preferredDeviceId > 0) {
            sinks.firstOrNull { it.id == preferredDeviceId }?.let { return it.id }
        }
        return sinks.minWithOrNull(
            compareBy<OutputDeviceDescriptor>(
                { mediaOutputRank(it.type) },
                { if (it.isMediaRouted) 0 else 1 },
                { if (it.supportsBitPerfect) 0 else 1 },
                { usbSubRank(it.type) },
            ),
        )?.id
    }

    internal fun mediaOutputRank(type: Int): Int = when (categorizeAudioDeviceType(type)) {
        AudioDeviceCategory.USB_DAC -> 0
        AudioDeviceCategory.WIRED -> 1
        AudioDeviceCategory.BLUETOOTH -> when (type) {
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_HEARING_AID,
            -> 3
            else -> 2
        }
        AudioDeviceCategory.SPEAKER -> 4
        AudioDeviceCategory.OTHER -> when (type) {
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
            AudioDeviceInfo.TYPE_TELEPHONY,
            AudioDeviceInfo.TYPE_REMOTE_SUBMIX,
            AudioDeviceInfo.TYPE_BUS,
            AudioDeviceInfo.TYPE_UNKNOWN,
            -> 6
            else -> 5
        }
    }

    private fun usbSubRank(type: Int): Int = when (type) {
        AudioDeviceInfo.TYPE_USB_HEADSET -> 0
        AudioDeviceInfo.TYPE_USB_DEVICE -> 1
        AudioDeviceInfo.TYPE_USB_ACCESSORY -> 2
        else -> 3
    }
}

/** Service-owned route observation. Primary output callbacks and lifecycle calls run on main. */
@OptIn(UnstableApi::class)
object PlaybackOutputRoutes {
    private data class RouteState(
        val device: AudioDeviceInfo? = null,
        val capabilities: PlaybackOutputDeviceCapabilities? = null,
        val actualDeviceId: Int? = null,
        val track: AudioTrack? = null,
        val aaudioInfo: AaudioStreamInfo? = null,
        val backendKind: OutputBackendKind? = null,
        val mixer: MixerNegotiationResult = noMixerResult(),
        val dopFallbackReason: String? = null,
    )

    private val routeState = MutableStateFlow(RouteState())
    private val bluetoothCodecLabel = MutableStateFlow<String?>(null)
    private val _activeCategory = MutableStateFlow<AudioDeviceCategory?>(null)
    val activeCategory: StateFlow<AudioDeviceCategory?> = _activeCategory.asStateFlow()

    @Volatile
    private var targetDevice: AudioDeviceInfo? = null

    @Volatile
    private var targetCapabilities: PlaybackOutputDeviceCapabilities? = null

    @Volatile
    private var dopSettingsProvider: (() -> PlaybackSettings)? = null

    @Volatile
    private var dopVolumeProvider: (() -> Float)? = null

    @Volatile
    private var dopInvalidatedCallback: (() -> Unit)? = null

    @Volatile
    private var mixerBlockedChecker: ((Int?) -> Boolean)? = null

    @Volatile
    private var lastDopFallbackReason: String? = null

    private var systemDevice: AudioDeviceInfo? = null
    private var connectedDevices = emptyList<AudioDeviceInfo>()
    private var deviceCallback: AudioDeviceCallback? = null
    private var trackCallback: AudioRouting.OnRoutingChangedListener? = null
    private var audioManager: AudioManager? = null
    private var activeOutput: AudioOutput? = null
    private var bluetoothObserver: BluetoothCodecObserver? = null
    private var routeChanged: ((Int?, Set<Int>) -> Unit)? = null

    internal fun bindDopRuntime(
        settingsProvider: () -> PlaybackSettings,
        volumeProvider: () -> Float,
        onInvalidatedMidStream: () -> Unit,
        isMixerBlockedForDevice: (Int?) -> Boolean = { false },
    ) {
        dopSettingsProvider = settingsProvider
        dopVolumeProvider = volumeProvider
        dopInvalidatedCallback = onInvalidatedMidStream
        mixerBlockedChecker = isMixerBlockedForDevice
    }

    internal fun currentTargetCapabilities(): PlaybackOutputDeviceCapabilities? = targetCapabilities

    internal fun setTargetCapabilitiesForTesting(capabilities: PlaybackOutputDeviceCapabilities?) {
        targetCapabilities = capabilities
        routeState.value = routeState.value.copy(capabilities = capabilities)
        _activeCategory.value = capabilities?.category
    }

    internal fun isDopAllowedNow(dsdSampleRateHz: Int? = null): Boolean {
        if (UsbExclusiveOutputBridge.isDirectDsdOrDopActive) return true
        val settings = dopSettingsProvider?.invoke() ?: return false
        if (settings.dsdOutputMode != DsdOutputMode.DOP_WHEN_VERIFIED_BIT_PERFECT) return false
        if (!settings.directBypass || abs(settings.playbackSpeed - 1.0f) > 1e-5f) return false
        if (abs((dopVolumeProvider?.invoke() ?: 1.0f) - 1.0f) > 1e-5f) return false
        val caps = targetCapabilities ?: return false
        if (caps.category != AudioDeviceCategory.USB_DAC || !caps.supportsBitPerfectMixer) return false
        if (mixerBlockedChecker?.invoke(caps.deviceId) == true || routeState.value.mixer.status == MixerNegotiationStatus.FAILED_FALLBACK) return false
        if (dsdSampleRateHz != null) {
            if (dsdSampleRateHz <= 0 || dsdSampleRateHz % 16 != 0) return false
            val dopRate = dsdSampleRateHz / 16
            if (dopRate < 176_400) return false
            return caps.bitPerfectFormats.any { it.sampleRateHz == dopRate && it.channelMask == AudioFormat.CHANNEL_OUT_STEREO && (it.pcmEncoding == C.ENCODING_PCM_32BIT || it.pcmEncoding == C.ENCODING_PCM_24BIT) }
        }
        return caps.bitPerfectFormats.any { it.channelMask == AudioFormat.CHANNEL_OUT_STEREO && (it.pcmEncoding == C.ENCODING_PCM_32BIT || it.pcmEncoding == C.ENCODING_PCM_24BIT) }
    }

    internal fun evaluateDopGate(dsdSampleRateHz: Int): DopGateDecision {
        val settings = dopSettingsProvider?.invoke() ?: return DopGateDecision(false, reason = "Verified DoP output is unavailable on the generic sink; converting DSD to PCM")
        val volume = dopVolumeProvider?.invoke() ?: 1.0f
        UsbExclusiveOutputBridge.evaluateUsbDopGateOrNull(dsdSampleRateHz, settings, volume)?.let { usbDecision ->
            val fb = if (!usbDecision.allowed) usbDecision.reason else null
            lastDopFallbackReason = fb
            if (routeState.value.dopFallbackReason != fb) routeState.value = routeState.value.copy(dopFallbackReason = fb)
            return usbDecision
        }
        val caps = targetCapabilities
        val state = routeState.value
        val requiredDopRate = if (dsdSampleRateHz > 0 && dsdSampleRateHz % 16 == 0) dsdSampleRateHz / 16 else -1
        val mixerBlocked = mixerBlockedChecker?.invoke(caps?.deviceId) == true

        val matchingBitPerfect = if (!mixerBlocked && caps != null && requiredDopRate >= 176_400) {
            caps.bitPerfectFormats.firstOrNull {
                it.sampleRateHz == requiredDopRate &&
                    it.channelMask == AudioFormat.CHANNEL_OUT_STEREO &&
                    it.pcmEncoding == C.ENCODING_PCM_32BIT
            } ?: caps.bitPerfectFormats.firstOrNull {
                it.sampleRateHz == requiredDopRate &&
                    it.channelMask == AudioFormat.CHANNEL_OUT_STEREO &&
                    it.pcmEncoding == C.ENCODING_PCM_24BIT
            }
        } else {
            null
        }

        val activeMixer = state.mixer
        val effectiveMixerStatus = when {
            mixerBlocked || activeMixer.status == MixerNegotiationStatus.FAILED_FALLBACK ->
                MixerNegotiationStatus.FAILED_FALLBACK
            activeMixer.status == MixerNegotiationStatus.BIT_PERFECT_ACTIVE ->
                MixerNegotiationStatus.BIT_PERFECT_ACTIVE
            matchingBitPerfect != null ->
                MixerNegotiationStatus.BIT_PERFECT_ACTIVE
            caps?.category == AudioDeviceCategory.USB_DAC ->
                MixerNegotiationStatus.DEFAULT_MIXER
            else -> activeMixer.status
        }

        val decision = DopSafetyGate.evaluate(
            DopGateInput(
                dsdOutputMode = settings.dsdOutputMode,
                directBypass = settings.directBypass,
                playbackSpeed = settings.playbackSpeed,
                playerVolume = volume,
                deviceCategory = caps?.category ?: state.device?.let { categorizeAudioDeviceType(it.type) },
                mixerStatus = effectiveMixerStatus,
                dsdSampleRateHz = dsdSampleRateHz,
                supportedSampleRatesHz = caps?.supportedSampleRatesHz.orEmpty(),
                supportedPcmEncodings = caps?.supportedPcmEncodings.orEmpty(),
                negotiatedMixerSampleRateHz = matchingBitPerfect?.sampleRateHz
                    ?: activeMixer.selectedCandidate?.sampleRateHz,
                negotiatedMixerEncoding = matchingBitPerfect?.pcmEncoding
                    ?: activeMixer.selectedCandidate?.encoding,
            ),
        )
        val fallbackReason = if (!decision.allowed && settings.dsdOutputMode == DsdOutputMode.DOP_WHEN_VERIFIED_BIT_PERFECT) decision.reason else null
        lastDopFallbackReason = fallbackReason
        if (routeState.value.dopFallbackReason != fallbackReason) routeState.value = routeState.value.copy(dopFallbackReason = fallbackReason)
        return decision
    }

    fun currentOutputBackendKind(): OutputBackendKind? = routeState.value.backendKind

    internal fun currentDopFallbackReason(): String? = lastDopFallbackReason ?: routeState.value.dopFallbackReason

    internal fun clearStaleDsdRouteMetadata() {
        lastDopFallbackReason = null
        if (routeState.value.dopFallbackReason != null) routeState.value = routeState.value.copy(dopFallbackReason = null)
    }

    internal fun resetDopProbeCache() {
        clearStaleDsdRouteMetadata()
        targetDevice?.let { device ->
            val probed = probeDeviceCapabilities(device, audioManager)
            targetCapabilities = probed
            if (routeState.value.device?.id == device.id) {
                routeState.value = routeState.value.copy(capabilities = probed)
            }
        }
    }

    internal fun notifyDopInvalidatedMidStream() {
        dopInvalidatedCallback?.invoke()
    }

    internal fun start(
        context: Context,
        manager: AudioManager?,
        onRouteChanged: (Int?, Set<Int>) -> Unit,
    ) {
        stop()
        audioManager = manager
        routeChanged = onRouteChanged
        bluetoothObserver = BluetoothCodecObserver(context.applicationContext) { bluetoothCodecLabel.value = it }
        if (manager != null) {
            val callback = object : AudioDeviceCallback() {
                override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
                    if (deviceCallback === this && addedDevices.any { it.isSink }) refreshSystemRoute()
                }

                override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                    if (deviceCallback !== this) return
                    val disconnectedIds = removedDevices.filter { it.isSink }.map { it.id }.toSet()
                    if (disconnectedIds.isNotEmpty()) refreshSystemRoute(disconnectedIds)
                }
            }
            deviceCallback = callback
            manager.registerAudioDeviceCallback(callback, Handler(Looper.getMainLooper()))
            refreshSystemRoute()
        }
    }

    internal fun stop() {
        routeChanged = null
        val callback = deviceCallback
        deviceCallback = null
        if (callback != null) runCatching { audioManager?.unregisterAudioDeviceCallback(callback) }
        audioManager = null
        detachTrack()
        activeOutput = null
        connectedDevices = emptyList()
        systemDevice = null
        targetDevice = null
        targetCapabilities = null
        dopSettingsProvider = null
        dopVolumeProvider = null
        dopInvalidatedCallback = null
        mixerBlockedChecker = null
        lastDopFallbackReason = null
        bluetoothObserver?.stop()
        bluetoothObserver = null
        bluetoothCodecLabel.value = null
        routeState.value = RouteState()
        _activeCategory.value = null
    }

    internal fun deviceForNewOutput(): AudioDeviceInfo? = targetDevice

    internal fun onOutputCreated(output: AudioOutput, mixer: MixerNegotiationResult) {
        if (routeChanged == null) return
        detachTrack()
        activeOutput = output
        val track = (output as? AudioTrackAudioOutput)?.audioTrack
        val info = (output as? AaudioAudioOutput)?.currentStreamInfo
        val backend = if (output is AaudioAudioOutput) {
            info?.backendKind ?: OutputBackendKind.AAUDIO_LEGACY_LOW_LATENCY
        } else OutputBackendKind.AUDIOTRACK
        updateOutputRoute(
            RouteState(
                track = track,
                aaudioInfo = info,
                backendKind = backend,
                mixer = mixer,
                dopFallbackReason = lastDopFallbackReason,
            ),
        )
        if (track != null) {
            val listener = AudioRouting.OnRoutingChangedListener {
                if (activeOutput === output) updateOutputRoute(routeState.value)
            }
            if (runCatching { track.addOnRoutingChangedListener(listener, Handler(Looper.getMainLooper())) }.isSuccess) {
                trackCallback = listener
            }
        }
    }

    internal fun onOutputReleased(output: AudioOutput) {
        if (activeOutput !== output) return
        detachTrack()
        activeOutput = null
        lastDopFallbackReason = null
        val device = systemDevice
        publishRoute(RouteState(device = device, capabilities = probeDeviceCapabilities(device, audioManager)))
    }

    internal fun onAaudioInfoUpdated(info: AaudioStreamInfo) {
        if (activeOutput !is AaudioAudioOutput) return
        val currentInfo = info.takeUnless {
            audioManager != null && it.deviceId > 0 && connectedDevices.none { device -> device.id == it.deviceId }
        }
        updateOutputRoute(routeState.value.copy(aaudioInfo = currentInfo, backendKind = info.backendKind))
    }

    internal fun onMixerInvalidated() { routeState.value = routeState.value.copy(mixer = noMixerResult()) }
    internal fun onUsbExclusiveTelemetryUpdated(telemetry: UsbExclusiveStreamTelemetry) {
        lastDopFallbackReason = telemetry.fallbackDetail
        routeState.value = routeState.value.copy(backendKind = OutputBackendKind.USB_EXCLUSIVE, dopFallbackReason = telemetry.fallbackDetail)
    }
    internal fun onUsbExclusiveTelemetryCleared() {
        lastDopFallbackReason = null
        if (routeState.value.backendKind == OutputBackendKind.USB_EXCLUSIVE) routeState.value = routeState.value.copy(backendKind = null, dopFallbackReason = null)
    }

    private fun detachTrack() {
        val callback = trackCallback ?: return
        trackCallback = null
        routeState.value.track?.let { runCatching { it.removeOnRoutingChangedListener(callback) } }
    }

    private fun refreshSystemRoute(disconnectedIds: Set<Int> = emptySet()) {
        val manager = audioManager ?: return
        connectedDevices = manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter { it.isSink && it.id !in disconnectedIds }
        val active = if (Build.VERSION.SDK_INT >= 33) {
            Api33MediaDevices.getForMedia(manager).filter { device -> connectedDevices.any { it.id == device.id } }
        } else emptyList()
        val activeIds = active.map { it.id }.toSet()
        val nextSystemDevice = bestDevice(connectedDevices, activeIds, manager)
        val changed = systemDevice?.id != nextSystemDevice?.id
        systemDevice = nextSystemDevice
        if (changed || targetDevice == null || targetDevice?.id in disconnectedIds) {
            targetDevice = nextSystemDevice
        }
        targetCapabilities = probeDeviceCapabilities(targetDevice, manager)
        val current = routeState.value
        val negotiationLost = current.mixer.deviceId?.let { it in disconnectedIds || changed && it != targetDevice?.id } == true
        val info = current.aaudioInfo?.takeUnless { it.deviceId in disconnectedIds }
        if (changed || disconnectedIds.isNotEmpty()) {
            lastDopFallbackReason = null
            routeChanged?.invoke(targetDevice?.id, disconnectedIds)
        }
        updateOutputRoute(
            current.copy(aaudioInfo = info, mixer = if (negotiationLost) noMixerResult() else current.mixer),
            updateTarget = false,
        )
    }

    private fun updateOutputRoute(state: RouteState, updateTarget: Boolean = true) {
        val trackDevice = state.track?.safeRoutedDevice()?.takeIf { device -> connectedDevices.any { it.id == device.id } }
        val aaudioDevice = state.aaudioInfo?.takeUnless { it.isDisconnected }
            ?.let { info -> connectedDevices.firstOrNull { it.id == info.deviceId } }
        val actual = trackDevice ?: aaudioDevice
        val mixer = state.mixer
        val mixerMismatch = actual != null && mixer.deviceId != null && mixer.deviceId != actual.id
        val switched = actual != null && routeState.value.actualDeviceId?.let { it != actual.id } == true
        if (switched || mixerMismatch) lastDopFallbackReason = null
        if (updateTarget && actual != null && (mixerMismatch || switched)) {
            targetDevice = actual
            targetCapabilities = probeDeviceCapabilities(actual, audioManager)
            routeChanged?.invoke(actual.id, emptySet())
        }
        val resolvedDevice = actual ?: systemDevice
        val resolvedCaps = when {
            resolvedDevice == null -> null
            resolvedDevice.id == targetDevice?.id && targetCapabilities != null -> targetCapabilities
            else -> probeDeviceCapabilities(resolvedDevice, audioManager)
        }
        publishRoute(
            state.copy(
                device = resolvedDevice,
                capabilities = resolvedCaps,
                actualDeviceId = actual?.id,
                mixer = if (mixerMismatch) noMixerResult() else mixer,
                dopFallbackReason = lastDopFallbackReason,
            ),
        )
    }

    private fun publishRoute(state: RouteState) {
        val previous = routeState.value.device
        val device = state.device
        if (previous?.id != device?.id || previous?.type != device?.type) {
            bluetoothObserver?.observe(device?.takeIf { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }?.address)
        }
        routeState.value = state
        _activeCategory.value = device?.let { categorizeAudioDeviceType(it.type) }
    }

    private fun bestDevice(
        devices: List<AudioDeviceInfo>,
        activeMediaIds: Set<Int>,
        manager: AudioManager?,
    ): AudioDeviceInfo? {
        val bestId = OutputDeviceSelector.selectBestMediaOutputId(
            devices.map { device ->
                val category = categorizeAudioDeviceType(device.type)
                val supportsBitPerfect = category == AudioDeviceCategory.USB_DAC &&
                    Android14MixerAttributeNegotiator.probeSupportedBitPerfectFormats(manager, device).orEmpty().isNotEmpty()
                OutputDeviceDescriptor(
                    id = device.id,
                    type = device.type,
                    isSink = device.isSink,
                    isMediaRouted = device.id in activeMediaIds,
                    supportsBitPerfect = supportsBitPerfect,
                )
            },
        )
        return devices.firstOrNull { it.id == bestId }
    }

    internal fun currentTelemetrySnapshot(): PlaybackOutputDevice? = snapshot(routeState.value, bluetoothCodecLabel.value)

    val devices: Flow<PlaybackOutputDevice?> = combine(routeState, bluetoothCodecLabel, ::snapshot).distinctUntilChanged()

    private fun snapshot(state: RouteState, btCodec: String?): PlaybackOutputDevice? {
        val device = state.device
        val backend = state.backendKind
        if (device == null && backend == null) return UsbExclusiveOutputBridge.overlaySnapshot(null)
        val type = device?.type ?: AudioDeviceInfo.TYPE_UNKNOWN
        val category = categorizeAudioDeviceType(type)
        val info = state.aaudioInfo?.takeUnless { it.isDisconnected }
        // Preserve leased mixer telemetry until an actual conflicting routedDevice is observed.
        val mixer = resolveEffectiveMixer(state.mixer, state.actualDeviceId)
        val caps = state.capabilities
        val rates = caps?.supportedSampleRatesHz?.takeIf { it.isNotEmpty() }
            ?: device?.sampleRates?.toList()?.filter { it > 0 }?.distinct()?.sorted().orEmpty()
        val encodings = caps?.supportedPcmEncodings?.mapNotNull(::pcmEncoding).orEmpty()
        val supportsBitPerfect = if (Build.VERSION.SDK_INT >= 34 && category == AudioDeviceCategory.USB_DAC && caps != null) {
            caps.supportsBitPerfectMixer
        } else {
            null
        }
        val negotiatedCandidate = mixer.selectedCandidate
        val negotiatedEncoding = negotiatedCandidate?.encoding?.let(::platformToMedia3PcmEncoding)?.let(::pcmEncoding)
        val hardwareRate = info?.hardwareSampleRate?.takeIf { it > 0 }
            ?: negotiatedCandidate?.takeIf { it.isBitPerfect }?.sampleRateHz
        val hardwareEncoding = info?.hardwarePcmEncoding?.let(::pcmEncoding)
            ?: negotiatedEncoding?.takeIf { negotiatedCandidate.isBitPerfect }
        return UsbExclusiveOutputBridge.overlaySnapshot(PlaybackOutputDevice(
            type = type,
            productName = device?.productName?.toString()?.takeIf(String::isNotBlank),
            category = category,
            bluetoothCodecLabel = btCodec.takeIf { type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP },
            supportedSampleRatesHz = rates,
            mixerStatus = mixer.status,
            mixerDetail = mixer.detail,
            backendKind = backend,
            bufferCapacityFrames = info?.bufferCapacityFrames ?: state.track?.safeBufferCapacityFrames(),
            xRunCount = info?.xRunCount ?: state.track?.safeUnderrunCount(),
            hardwareSampleRateHz = hardwareRate,
            hardwarePcmEncoding = hardwareEncoding,
            supportedPcmEncodings = encodings,
            supportsBitPerfectMixer = supportsBitPerfect,
            negotiatedSampleRateHz = negotiatedCandidate?.sampleRateHz,
            negotiatedPcmEncoding = negotiatedEncoding,
            dopFallbackReason = state.dopFallbackReason,
        ))
    }

    internal fun resolveEffectiveMixer(
        mixer: MixerNegotiationResult,
        actualDeviceId: Int?,
    ): MixerNegotiationResult = mixer.takeIf {
        it.deviceId == null || actualDeviceId == null || it.deviceId == actualDeviceId
    } ?: noMixerResult()

    internal fun buildDeviceCapabilities(
        deviceId: Int?,
        category: AudioDeviceCategory,
        legacySampleRates: List<Int>,
        legacyEncodings: List<Int>,
        profileSampleRates: List<Int> = emptyList(),
        profileEncodings: List<Int> = emptyList(),
        bitPerfectFormats: List<BitPerfectPcmFormat> = emptyList(),
    ): PlaybackOutputDeviceCapabilities {
        val rates = buildSet {
            legacySampleRates.filterTo(this) { it > 0 }
            profileSampleRates.filterTo(this) { it > 0 }
            bitPerfectFormats.asSequence().map { it.sampleRateHz }.filterTo(this) { it > 0 }
        }.sorted()
        val encodings = buildSet {
            legacyEncodings.mapNotNullTo(this, ::platformToMedia3PcmEncoding)
            profileEncodings.mapNotNullTo(this, ::platformToMedia3PcmEncoding)
            bitPerfectFormats.mapTo(this) { it.pcmEncoding }
        }.sortedBy(::pcmEncodingOrder)
        val bitDepths = encodings.mapNotNull { pcmEncoding(it)?.bitDepth }.distinct().sorted()
        return PlaybackOutputDeviceCapabilities(
            deviceId = deviceId,
            category = category,
            supportedSampleRatesHz = rates,
            supportedPcmEncodings = encodings,
            supportedBitDepths = bitDepths,
            supportsBitPerfectMixer = bitPerfectFormats.isNotEmpty(),
            bitPerfectFormats = bitPerfectFormats,
        )
    }

    private fun probeDeviceCapabilities(
        device: AudioDeviceInfo?,
        manager: AudioManager?,
    ): PlaybackOutputDeviceCapabilities? {
        if (device == null || !device.isSink) return null
        val category = categorizeAudioDeviceType(device.type)
        val profileRates = mutableListOf<Int>()
        val profileEncodings = mutableListOf<Int>()
        if (Build.VERSION.SDK_INT >= 31) {
            Api31AudioProfiles.collectLinearPcm(device, profileRates, profileEncodings)
        }
        val bitPerfectFormats = if (category == AudioDeviceCategory.USB_DAC || category == AudioDeviceCategory.WIRED) {
            Android14MixerAttributeNegotiator.probeSupportedBitPerfectFormats(manager, device).orEmpty()
        } else {
            emptyList()
        }
        return buildDeviceCapabilities(
            deviceId = device.id,
            category = category,
            legacySampleRates = runCatching { device.sampleRates.toList() }.getOrDefault(emptyList()),
            legacyEncodings = runCatching { device.encodings.toList() }.getOrDefault(emptyList()),
            profileSampleRates = profileRates,
            profileEncodings = profileEncodings,
            bitPerfectFormats = bitPerfectFormats,
        )
    }

    private fun pcmEncodingOrder(media3Encoding: Int): Int = when (media3Encoding) {
        C.ENCODING_PCM_8BIT -> 0
        C.ENCODING_PCM_16BIT -> 1
        C.ENCODING_PCM_24BIT -> 2
        C.ENCODING_PCM_32BIT -> 3
        C.ENCODING_PCM_FLOAT -> 4
        else -> 5
    }

    private fun AudioTrack.safeRoutedDevice(): AudioDeviceInfo? =
        runCatching { if (state == AudioTrack.STATE_INITIALIZED) routedDevice else null }.getOrNull()

    private fun AudioTrack.safeBufferCapacityFrames(): Int? =
        runCatching { if (state == AudioTrack.STATE_INITIALIZED) bufferCapacityInFrames else null }.getOrNull()

    private fun AudioTrack.safeUnderrunCount(): Int? =
        runCatching { if (state == AudioTrack.STATE_INITIALIZED) underrunCount else null }.getOrNull()

    @RequiresApi(31)
    private object Api31AudioProfiles {
        fun collectLinearPcm(
            device: AudioDeviceInfo,
            outRates: MutableList<Int>,
            outEncodings: MutableList<Int>,
        ) {
            runCatching {
                for (profile in device.audioProfiles) {
                    if (profile.encapsulationType != AudioProfile.AUDIO_ENCAPSULATION_TYPE_NONE) continue
                    if (platformToMedia3PcmEncoding(profile.format) == null) continue
                    outEncodings += profile.format
                    for (rate in profile.sampleRates) {
                        if (rate > 0) outRates += rate
                    }
                }
            }
        }
    }

    @RequiresApi(33)
    private object Api33MediaDevices {
        private val mediaAttributes: PlatformAudioAttributes = PlatformAudioAttributes.Builder()
            .setUsage(PlatformAudioAttributes.USAGE_MEDIA)
            .setContentType(PlatformAudioAttributes.CONTENT_TYPE_MUSIC)
            .build()

        fun getForMedia(audioManager: AudioManager): List<AudioDeviceInfo> =
            runCatching { audioManager.getAudioDevicesForAttributes(mediaAttributes) }.getOrDefault(emptyList())
    }
}

private fun noMixerResult() = MixerNegotiationResult(MixerNegotiationStatus.NOT_APPLICABLE)
