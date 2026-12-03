package com.amplayer.navidrome.core.playback

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRouting
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioTrackAudioOutput
import com.amplayer.navidrome.core.model.AudioDeviceCategory
import com.amplayer.navidrome.core.model.MixerNegotiationStatus
import com.amplayer.navidrome.core.model.OutputBackendKind
import com.amplayer.navidrome.core.playback.output.AaudioAudioOutput
import com.amplayer.navidrome.core.playback.output.AaudioStreamInfo
import com.amplayer.navidrome.core.playback.output.BluetoothCodecObserver
import com.amplayer.navidrome.core.playback.output.MixerNegotiationResult
import java.lang.ref.WeakReference
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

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
)

fun categorizeAudioDeviceType(type: Int): AudioDeviceCategory = when (type) {
    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE,
    AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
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

/**
 * Tracks the active primary playback output route, native backend stats, Android 14+ mixer
 * negotiation result, and Bluetooth codec observations.
 */
object PlaybackOutputRoutes {
    private val primaryTrack = MutableStateFlow<WeakReference<AudioTrack>?>(null)
    private val aaudioInfo = MutableStateFlow<AaudioStreamInfo?>(null)
    private val backendKind = MutableStateFlow<OutputBackendKind?>(null)
    private val mixerNegotiation = MutableStateFlow(MixerNegotiationResult(MixerNegotiationStatus.NOT_APPLICABLE))
    private val bluetoothCodecLabel = MutableStateFlow<String?>(null)
    private val systemRoutedDevice = MutableStateFlow<AudioDeviceInfo?>(null)
    private val _activeCategory = MutableStateFlow<AudioDeviceCategory?>(null)
    val activeCategory: StateFlow<AudioDeviceCategory?> = _activeCategory.asStateFlow()

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var audioManager: AudioManager? = null

    @Volatile
    private var bluetoothObserver: BluetoothCodecObserver? = null

    @Volatile
    private var deviceCallbackRegistered = false

    internal fun initContext(context: Context) {
        val app = context.applicationContext
        if (appContext != null) return
        synchronized(this) {
            if (appContext != null) return
            appContext = app
            val manager = app.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            audioManager = manager
            val btObserver = BluetoothCodecObserver(app)
            bluetoothObserver = btObserver
            if (manager != null && !deviceCallbackRegistered) {
                deviceCallbackRegistered = true
                val handler = Handler(Looper.getMainLooper())
                manager.registerAudioDeviceCallback(
                    object : AudioDeviceCallback() {
                        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
                            refreshFallbackSystemDevice()
                        }

                        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                            refreshFallbackSystemDevice()
                        }
                    },
                    handler,
                )
                refreshFallbackSystemDevice()
            }
        }
    }

    @UnstableApi
    internal fun onOutputCreated(output: AudioOutput) {
        when (output) {
            is AudioTrackAudioOutput -> {
                aaudioInfo.value = null
                backendKind.value = OutputBackendKind.AUDIOTRACK
                primaryTrack.value = WeakReference(output.audioTrack)
            }
            is AaudioAudioOutput -> {
                primaryTrack.value = null
                val info = output.currentStreamInfo
                aaudioInfo.value = info
                backendKind.value = info?.backendKind ?: OutputBackendKind.AAUDIO_LEGACY_LOW_LATENCY
                refreshFallbackSystemDevice(preferredDeviceId = info?.deviceId)
            }
            else -> {
                primaryTrack.value = null
                aaudioInfo.value = null
            }
        }
    }

    internal fun onAaudioInfoUpdated(info: AaudioStreamInfo?) {
        aaudioInfo.value = info
        if (info != null) {
            backendKind.value = info.backendKind
            refreshFallbackSystemDevice(preferredDeviceId = info.deviceId)
        }
    }

    internal fun onBackendKindUpdated(kind: OutputBackendKind?) {
        backendKind.value = kind
    }

    internal fun onMixerNegotiationUpdated(result: MixerNegotiationResult) {
        mixerNegotiation.value = result
    }

    internal fun currentAndroidDevice(): AudioDeviceInfo? {
        val trackDevice = primaryTrack.value?.get()?.takeIf { it.state == AudioTrack.STATE_INITIALIZED }?.routedDevice
        return trackDevice ?: systemRoutedDevice.value ?: selectBestActiveOutputDevice(
            audioManager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS),
            preferredDeviceId = aaudioInfo.value?.deviceId,
        )
    }

    internal fun currentTelemetrySnapshot(): PlaybackOutputDevice? {
        val info = aaudioInfo.value
        val device = currentAndroidDevice()
        val btLabel = if (device != null && categorizeAudioDeviceType(device.type) == AudioDeviceCategory.BLUETOOTH) {
            bluetoothObserver?.currentCodecLabelIfPermitted() ?: bluetoothCodecLabel.value
        } else {
            null
        }
        val mixer = mixerNegotiation.value
        val activeBackend = backendKind.value
        if (device == null && activeBackend == null && info == null) return null
        val type = device?.type ?: AudioDeviceInfo.TYPE_UNKNOWN
        return PlaybackOutputDevice(
            type = type,
            productName = device?.productName?.toString()?.takeIf(String::isNotBlank),
            category = categorizeAudioDeviceType(type),
            bluetoothCodecLabel = btLabel,
            supportedSampleRatesHz = device?.sampleRates?.toList().orEmpty(),
            mixerStatus = mixer.status,
            mixerDetail = mixer.detail,
            backendKind = activeBackend,
            bufferCapacityFrames = info?.bufferCapacityFrames
                ?: primaryTrack.value?.get()?.takeIf { it.state == AudioTrack.STATE_INITIALIZED }?.bufferCapacityInFrames,
            xRunCount = info?.xRunCount
                ?: primaryTrack.value?.get()?.takeIf { it.state == AudioTrack.STATE_INITIALIZED }?.underrunCount,
        )
    }

    private fun refreshFallbackSystemDevice(preferredDeviceId: Int? = aaudioInfo.value?.deviceId) {
        val selected = selectBestActiveOutputDevice(
            audioManager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS),
            preferredDeviceId = preferredDeviceId,
        )
        systemRoutedDevice.value = selected
        selected?.let { dev ->
            val category = categorizeAudioDeviceType(dev.type)
            _activeCategory.value = category
            if (category == AudioDeviceCategory.BLUETOOTH) {
                bluetoothCodecLabel.value = bluetoothObserver?.currentCodecLabelIfPermitted()
            } else {
                bluetoothCodecLabel.value = null
            }
        }
    }

    private fun selectBestActiveOutputDevice(
        outputs: Array<AudioDeviceInfo>?,
        preferredDeviceId: Int? = null,
    ): AudioDeviceInfo? {
        if (outputs.isNullOrEmpty()) return null
        if (preferredDeviceId != null && preferredDeviceId > 0) {
            outputs.firstOrNull { it.id == preferredDeviceId }?.let { return it }
        }
        val priority = listOf(
            AudioDeviceCategory.USB_DAC,
            AudioDeviceCategory.WIRED,
            AudioDeviceCategory.BLUETOOTH,
            AudioDeviceCategory.OTHER,
            AudioDeviceCategory.SPEAKER,
        )
        for (cat in priority) {
            outputs.firstOrNull { it.isSink && categorizeAudioDeviceType(it.type) == cat }?.let { return it }
        }
        return outputs.firstOrNull { it.isSink }
    }

    /** Only attaches system AudioTrack/Bluetooth listeners while the signal path is observed. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val devices: Flow<PlaybackOutputDevice?> = combine(
        primaryTrack.flatMapLatest { reference ->
            val track = reference?.get()
            if (track == null || track.state != AudioTrack.STATE_INITIALIZED) {
                systemRoutedDevice
            } else {
                callbackFlow<AudioDeviceInfo?> {
                    fun publishRoute() {
                        val routed = track.routedDevice
                        routed?.let { _activeCategory.value = categorizeAudioDeviceType(it.type) }
                        trySend(routed)
                    }
                    val listener = AudioRouting.OnRoutingChangedListener { publishRoute() }
                    track.addOnRoutingChangedListener(listener, Handler(Looper.getMainLooper()))
                    publishRoute()
                    awaitClose { track.removeOnRoutingChangedListener(listener) }
                }
            }
        },
        aaudioInfo,
        backendKind,
        mixerNegotiation,
        bluetoothObserver?.activeCodecLabel ?: bluetoothCodecLabel,
    ) { device, info, kind, mixer, btCodec ->
        if (device == null && info == null && kind == null) return@combine null
        val type = device?.type ?: AudioDeviceInfo.TYPE_UNKNOWN
        val category = categorizeAudioDeviceType(type)
        val effectiveBtCodec = if (category == AudioDeviceCategory.BLUETOOTH) {
            btCodec ?: bluetoothObserver?.currentCodecLabelIfPermitted()
        } else {
            null
        }
        val track = primaryTrack.value?.get()?.takeIf { it.state == AudioTrack.STATE_INITIALIZED }
        PlaybackOutputDevice(
            type = type,
            productName = device?.productName?.toString()?.takeIf(String::isNotBlank),
            category = category,
            bluetoothCodecLabel = effectiveBtCodec,
            supportedSampleRatesHz = device?.sampleRates?.toList()?.sorted().orEmpty(),
            mixerStatus = mixer.status,
            mixerDetail = mixer.detail,
            backendKind = kind,
            bufferCapacityFrames = info?.bufferCapacityFrames ?: track?.bufferCapacityInFrames,
            xRunCount = info?.xRunCount ?: track?.underrunCount,
        )
    }.distinctUntilChanged()
}
