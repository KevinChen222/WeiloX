package com.amplayer.navidrome.core.playback

import android.content.Context
import android.media.AudioAttributes as PlatformAudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRouting
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.annotation.RequiresApi
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioTrackAudioOutput
import com.amplayer.navidrome.core.model.AudioDeviceCategory
import com.amplayer.navidrome.core.model.MixerNegotiationStatus
import com.amplayer.navidrome.core.model.OutputBackendKind
import com.amplayer.navidrome.core.playback.media.dsd.DopGateDecision
import com.amplayer.navidrome.core.playback.output.AaudioAudioOutput
import com.amplayer.navidrome.core.playback.output.AaudioStreamInfo
import com.amplayer.navidrome.core.playback.output.BluetoothCodecObserver
import com.amplayer.navidrome.core.playback.output.MixerNegotiationResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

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
        return sinks.minByOrNull { mediaOutputRank(it.type) }?.id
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
}

/** Service-owned route observation. Primary output callbacks and lifecycle calls run on main. */
@OptIn(UnstableApi::class)
object PlaybackOutputRoutes {
    private data class RouteState(
        val device: AudioDeviceInfo? = null,
        val actualDeviceId: Int? = null,
        val track: AudioTrack? = null,
        val aaudioInfo: AaudioStreamInfo? = null,
        val backendKind: OutputBackendKind? = null,
        val mixer: MixerNegotiationResult = noMixerResult(),
    )

    private val routeState = MutableStateFlow(RouteState())
    private val bluetoothCodecLabel = MutableStateFlow<String?>(null)
    private val _activeCategory = MutableStateFlow<AudioDeviceCategory?>(null)
    val activeCategory: StateFlow<AudioDeviceCategory?> = _activeCategory.asStateFlow()

    @Volatile
    private var targetDevice: AudioDeviceInfo? = null

    private var systemDevice: AudioDeviceInfo? = null
    private var connectedDevices = emptyList<AudioDeviceInfo>()
    private var deviceCallback: AudioDeviceCallback? = null
    private var trackCallback: AudioRouting.OnRoutingChangedListener? = null
    private var audioManager: AudioManager? = null
    private var activeOutput: AudioOutput? = null
    private var bluetoothObserver: BluetoothCodecObserver? = null
    private var routeChanged: ((Int?, Set<Int>) -> Unit)? = null

    // Extractor pre-read runs before an output exists and can only choose safe PCM conversion.
    @Suppress("UNUSED_PARAMETER")
    internal fun evaluateDopGate(dsdSampleRateHz: Int): DopGateDecision = DopGateDecision(
        allowed = false,
        reason = "Verified DoP output is unavailable on the generic sink; converting DSD to PCM",
    )

    // Compatibility with callers in PlaybackEngine and SubsonicMediaSourceFactory.
    internal fun resetDopProbeCache() = Unit
    internal fun notifyDopInvalidatedMidStream() = Unit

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
        updateOutputRoute(RouteState(track = track, aaudioInfo = info, backendKind = backend, mixer = mixer))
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
        publishRoute(RouteState(device = systemDevice))
    }

    internal fun onAaudioInfoUpdated(info: AaudioStreamInfo) {
        if (activeOutput !is AaudioAudioOutput) return
        val currentInfo = info.takeUnless {
            audioManager != null && it.deviceId > 0 && connectedDevices.none { device -> device.id == it.deviceId }
        }
        updateOutputRoute(routeState.value.copy(aaudioInfo = currentInfo, backendKind = info.backendKind))
    }

    internal fun onMixerInvalidated() {
        routeState.value = routeState.value.copy(mixer = noMixerResult())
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
        val nextSystemDevice = bestDevice(active) ?: bestDevice(connectedDevices)
        val changed = systemDevice?.id != nextSystemDevice?.id
        systemDevice = nextSystemDevice
        if (changed || targetDevice == null || targetDevice?.id in disconnectedIds) targetDevice = nextSystemDevice
        val current = routeState.value
        val negotiationLost = current.mixer.deviceId?.let { it in disconnectedIds || changed && it != targetDevice?.id } == true
        val info = current.aaudioInfo?.takeUnless { it.deviceId in disconnectedIds }
        if (changed || disconnectedIds.isNotEmpty()) routeChanged?.invoke(targetDevice?.id, disconnectedIds)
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
        if (updateTarget && actual != null && (mixerMismatch || switched)) {
            targetDevice = actual
            routeChanged?.invoke(actual.id, emptySet())
        }
        publishRoute(
            state.copy(
                device = actual ?: systemDevice,
                actualDeviceId = actual?.id,
                mixer = if (mixerMismatch) noMixerResult() else mixer,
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

    private fun bestDevice(devices: List<AudioDeviceInfo>): AudioDeviceInfo? {
        val bestId = OutputDeviceSelector.selectBestMediaOutputId(devices.map { OutputDeviceDescriptor(it.id, it.type, it.isSink) })
        return devices.firstOrNull { it.id == bestId }
    }

    internal fun currentTelemetrySnapshot(): PlaybackOutputDevice? = snapshot(routeState.value, bluetoothCodecLabel.value)

    val devices: Flow<PlaybackOutputDevice?> = combine(routeState, bluetoothCodecLabel, ::snapshot).distinctUntilChanged()

    private fun snapshot(state: RouteState, btCodec: String?): PlaybackOutputDevice? {
        val device = state.device
        val backend = state.backendKind
        if (device == null && backend == null) return null
        val type = device?.type ?: AudioDeviceInfo.TYPE_UNKNOWN
        val info = state.aaudioInfo?.takeUnless { it.isDisconnected }
        val mixer = state.mixer.takeIf { it.deviceId == null || it.deviceId == state.actualDeviceId } ?: noMixerResult()
        return PlaybackOutputDevice(
            type = type,
            productName = device?.productName?.toString()?.takeIf(String::isNotBlank),
            bluetoothCodecLabel = btCodec.takeIf { type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP },
            supportedSampleRatesHz = device?.sampleRates?.toList()?.sorted().orEmpty(),
            mixerStatus = mixer.status,
            mixerDetail = mixer.detail,
            backendKind = backend,
            bufferCapacityFrames = info?.bufferCapacityFrames ?: state.track?.safeBufferCapacityFrames(),
            xRunCount = info?.xRunCount ?: state.track?.safeUnderrunCount(),
            hardwareSampleRateHz = info?.hardwareSampleRate?.takeIf { it > 0 },
            hardwarePcmEncoding = info?.hardwarePcmEncoding?.let(::pcmEncoding),
        )
    }

    private fun AudioTrack.safeRoutedDevice(): AudioDeviceInfo? =
        runCatching { if (state == AudioTrack.STATE_INITIALIZED) routedDevice else null }.getOrNull()

    private fun AudioTrack.safeBufferCapacityFrames(): Int? =
        runCatching { if (state == AudioTrack.STATE_INITIALIZED) bufferCapacityInFrames else null }.getOrNull()

    private fun AudioTrack.safeUnderrunCount(): Int? =
        runCatching { if (state == AudioTrack.STATE_INITIALIZED) underrunCount else null }.getOrNull()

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
