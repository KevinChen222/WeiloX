package com.amplayer.navidrome.core.playback

import android.content.Context
import android.media.AudioAttributes as PlatformAudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRouting
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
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
import java.lang.ref.WeakReference
import kotlin.math.abs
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
        if (sinks.isEmpty()) return null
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

    @Volatile
    private var mixerNegotiatorRef: Android14MixerAttributeNegotiator? = null

    @Volatile
    private var dopSettingsProvider: (() -> PlaybackSettings)? = null

    @Volatile
    private var dopPlayerVolumeProvider: (() -> Float)? = null

    @Volatile
    private var dopInvalidationHandler: (() -> Unit)? = null

    @Volatile
    private var lastDopProbeKey: String? = null

    internal fun registerDopRuntime(
        mixerNegotiator: Android14MixerAttributeNegotiator?,
        settingsProvider: () -> PlaybackSettings,
        playerVolumeProvider: () -> Float,
        onDopInvalidatedMidStream: () -> Unit,
    ) {
        mixerNegotiatorRef = mixerNegotiator
        dopSettingsProvider = settingsProvider
        dopPlayerVolumeProvider = playerVolumeProvider
        dopInvalidationHandler = onDopInvalidatedMidStream
        lastDopProbeKey = null
    }

    internal fun clearDopRuntime() {
        mixerNegotiatorRef = null
        dopSettingsProvider = null
        dopPlayerVolumeProvider = null
        dopInvalidationHandler = null
        lastDopProbeKey = null
    }

    internal fun resetDopProbeCache() {
        lastDopProbeKey = null
    }

    internal fun notifyDopInvalidatedMidStream() {
        dopInvalidationHandler?.invoke()
    }

    internal fun evaluateDopGate(dsdSampleRateHz: Int): DopGateDecision {
        val settings = dopSettingsProvider?.invoke()
            ?: return DopSafetyGate.evaluate(
                DopGateInput(
                    dsdOutputMode = DsdOutputMode.PCM_CONVERSION,
                    directBypass = false,
                    playbackSpeed = 1f,
                    playerVolume = 1f,
                    deviceCategory = null,
                    mixerStatus = MixerNegotiationStatus.NOT_APPLICABLE,
                    dsdSampleRateHz = dsdSampleRateHz,
                    supportedSampleRatesHz = emptyList(),
                    supportedPcmEncodings = emptyList(),
                ),
            )
        val device = currentAndroidDevice()
        val deviceCategory = device?.let { categorizeAudioDeviceType(it.type) }
        val playerVolume = dopPlayerVolumeProvider?.invoke() ?: 1f

        val precheckEligible = settings.dsdOutputMode == DsdOutputMode.DOP_WHEN_VERIFIED_BIT_PERFECT &&
            settings.directBypass &&
            abs(settings.playbackSpeed - 1.0f) <= 1e-5f &&
            abs(playerVolume - 1.0f) <= 1e-5f &&
            device != null &&
            deviceCategory == AudioDeviceCategory.USB_DAC &&
            dsdSampleRateHz > 0 &&
            dsdSampleRateHz % 16 == 0 &&
            dsdSampleRateHz / 16 >= 176_400

        if (precheckEligible && device != null) {
            val requiredDopRate = dsdSampleRateHz / 16
            val probeKey = "${device.id}:$requiredDopRate:${settings.outputBackendPreference}"
            val negotiator = mixerNegotiatorRef
            if (negotiator != null && lastDopProbeKey != probeKey) {
                lastDopProbeKey = probeKey
                val preferredEncoding = when {
                    AudioFormat.ENCODING_PCM_32BIT in device.encodings -> C.ENCODING_PCM_32BIT
                    else -> C.ENCODING_PCM_24BIT
                }
                val negotiated = negotiator.negotiate(
                    device = device,
                    sampleRateHz = requiredDopRate,
                    pcmEncoding = preferredEncoding,
                    directBypass = settings.directBypass,
                    preference = settings.outputBackendPreference,
                )
                onMixerNegotiationUpdated(negotiated)
            }
        }

        val mixer = mixerNegotiation.value
        return DopSafetyGate.evaluate(
            DopGateInput(
                dsdOutputMode = settings.dsdOutputMode,
                directBypass = settings.directBypass,
                playbackSpeed = settings.playbackSpeed,
                playerVolume = playerVolume,
                deviceCategory = deviceCategory,
                mixerStatus = mixer.status,
                dsdSampleRateHz = dsdSampleRateHz,
                supportedSampleRatesHz = device?.sampleRates?.toList().orEmpty(),
                supportedPcmEncodings = device?.encodings?.toList().orEmpty(),
                negotiatedMixerSampleRateHz = mixer.selectedCandidate?.sampleRateHz,
                negotiatedMixerEncoding = mixer.selectedCandidate?.encoding,
            ),
        )
    }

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
                            refreshFallbackSystemDevice(preferredDeviceId = null)
                        }

                        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                            refreshFallbackSystemDevice(preferredDeviceId = null)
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
        val trackDevice = primaryTrack.value?.get()?.safeRoutedDevice()
        return trackDevice ?: systemRoutedDevice.value ?: selectBestActiveOutputDevice(
            audioManager = audioManager,
            outputs = audioManager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS),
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
        val track = primaryTrack.value?.get()
        return PlaybackOutputDevice(
            type = type,
            productName = device?.productName?.toString()?.takeIf(String::isNotBlank),
            category = categorizeAudioDeviceType(type),
            bluetoothCodecLabel = btLabel,
            supportedSampleRatesHz = device?.sampleRates?.toList().orEmpty(),
            mixerStatus = mixer.status,
            mixerDetail = mixer.detail,
            backendKind = activeBackend,
            bufferCapacityFrames = info?.bufferCapacityFrames ?: track?.safeBufferCapacityFrames(),
            xRunCount = info?.xRunCount ?: track?.safeUnderrunCount(),
        )
    }

    private fun refreshFallbackSystemDevice(preferredDeviceId: Int? = aaudioInfo.value?.deviceId) {
        val selected = selectBestActiveOutputDevice(
            audioManager = audioManager,
            outputs = audioManager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS),
            preferredDeviceId = preferredDeviceId,
        )
        systemRoutedDevice.value = selected
        lastDopProbeKey = null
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
        audioManager: AudioManager?,
        outputs: Array<AudioDeviceInfo>?,
        preferredDeviceId: Int? = null,
    ): AudioDeviceInfo? {
        if (outputs.isNullOrEmpty()) return null
        if (preferredDeviceId != null && preferredDeviceId > 0) {
            outputs.firstOrNull { it.id == preferredDeviceId }?.let { return it }
        }
        if (Build.VERSION.SDK_INT >= 33 && audioManager != null) {
            val activeMediaDevices = Api33MediaDevices.getForMedia(audioManager)
            val bestActiveId = OutputDeviceSelector.selectBestMediaOutputId(
                devices = activeMediaDevices.map { OutputDeviceDescriptor(it.id, it.type, it.isSink) },
                preferredDeviceId = preferredDeviceId,
            )
            if (bestActiveId != null) {
                activeMediaDevices.firstOrNull { it.id == bestActiveId }?.let { return it }
            }
        }
        val bestId = OutputDeviceSelector.selectBestMediaOutputId(
            devices = outputs.map { OutputDeviceDescriptor(it.id, it.type, it.isSink) },
            preferredDeviceId = preferredDeviceId,
        )
        return outputs.firstOrNull { it.id == bestId } ?: outputs.firstOrNull { it.isSink }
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

    /** Only attaches system AudioTrack/Bluetooth listeners while the signal path is observed. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val devices: Flow<PlaybackOutputDevice?> = combine(
        primaryTrack.flatMapLatest { reference ->
            val track = reference?.get()
            val initialized = runCatching { track?.state == AudioTrack.STATE_INITIALIZED }.getOrDefault(false)
            if (track == null || !initialized) {
                systemRoutedDevice
            } else {
                callbackFlow<AudioDeviceInfo?> {
                    fun publishRoute() {
                        val routed = track.safeRoutedDevice()
                        routed?.let { _activeCategory.value = categorizeAudioDeviceType(it.type) }
                        trySend(routed)
                    }
                    val listener = AudioRouting.OnRoutingChangedListener { publishRoute() }
                    val registered = runCatching {
                        track.addOnRoutingChangedListener(listener, Handler(Looper.getMainLooper()))
                        true
                    }.getOrDefault(false)
                    publishRoute()
                    awaitClose {
                        if (registered) {
                            runCatching { track.removeOnRoutingChangedListener(listener) }
                        }
                    }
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
        val track = primaryTrack.value?.get()
        PlaybackOutputDevice(
            type = type,
            productName = device?.productName?.toString()?.takeIf(String::isNotBlank),
            category = category,
            bluetoothCodecLabel = effectiveBtCodec,
            supportedSampleRatesHz = device?.sampleRates?.toList()?.sorted().orEmpty(),
            mixerStatus = mixer.status,
            mixerDetail = mixer.detail,
            backendKind = kind,
            bufferCapacityFrames = info?.bufferCapacityFrames ?: track?.safeBufferCapacityFrames(),
            xRunCount = info?.xRunCount ?: track?.safeUnderrunCount(),
        )
    }.distinctUntilChanged()
}
