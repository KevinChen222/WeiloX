package com.amplayer.navidrome.core.playback.dsp

import android.content.Context
import android.content.Intent
import android.media.audiofx.AudioEffect
import android.media.audiofx.Equalizer
import androidx.annotation.StringRes
import androidx.media3.common.C
import com.amplayer.navidrome.core.playback.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Apple Music inspired 5-band equalizer presets (millibel gains across 60Hz, 230Hz, 910Hz, 3.6kHz, 14kHz).
 */
enum class EqPreset(
    val displayName: String,
    @param:StringRes val labelRes: Int,
    val bandLevelsMb: List<Int>,
) {
    FLAT("Flat", R.string.playback_eq_preset_flat, listOf(0, 0, 0, 0, 0)),
    BASS_BOOST("Bass Boost", R.string.playback_eq_preset_bass_boost, listOf(550, 350, 0, -50, 100)),
    VOCAL_BOOSTER("Vocal Booster", R.string.playback_eq_preset_vocal_booster, listOf(-150, 100, 450, 350, 50)),
    CLASSICAL("Classical", R.string.playback_eq_preset_classical, listOf(350, 200, -100, 250, 400)),
    ROCK("Rock", R.string.playback_eq_preset_rock, listOf(450, 200, -150, 300, 450)),
    ELECTRONIC("Electronic", R.string.playback_eq_preset_electronic, listOf(500, 250, 0, 200, 450)),
    CUSTOM("Custom", R.string.playback_eq_preset_custom, listOf(0, 0, 0, 0, 0)),
    ;

    fun displayName(context: Context): String = context.getString(labelRes)
}

/**
 * Single equalizer frequency band descriptor.
 */
data class EqBandState(
    val index: Int,
    val centerFreqHz: Int,
    val levelMb: Int,
    val minLevelMb: Int = AudioEffectsManager.DEFAULT_MIN_LEVEL_MB,
    val maxLevelMb: Int = AudioEffectsManager.DEFAULT_MAX_LEVEL_MB,
)

/**
 * Observable equalizer and external audio effect session state (M6.8).
 */
data class EqualizerState(
    val isEnabled: Boolean = false,
    val preset: EqPreset = EqPreset.FLAT,
    val bands: List<EqBandState> = AudioEffectsManager.defaultBands(),
    val audioSessionId: Int = C.AUDIO_SESSION_ID_UNSET,
    val isHardwareAttached: Boolean = false,
    val isBypassed: Boolean = false,
)

/**
 * Broadcast bridge for standard Android audio effect control sessions (Wavelet / Poweramp EQ / system EQ).
 */
interface AudioEffectSessionBroadcaster {
    fun openSession(audioSessionId: Int)
    fun closeSession(audioSessionId: Int)
}

/**
 * Hardware 5-band [Equalizer] abstraction enabling deterministic JVM unit testing and graceful
 * fallback on devices that restrict audiofx attachment.
 */
interface EqualizerHardwareBackend {
    val numberOfBands: Int
    val minBandLevelMb: Int
    val maxBandLevelMb: Int
    fun getCenterFreqHz(bandIndex: Int): Int
    fun setEnabled(enabled: Boolean)
    fun setBandLevel(bandIndex: Int, levelMb: Int)
    fun release()
}

internal class AndroidAudioEffectSessionBroadcaster(
    private val context: Context,
) : AudioEffectSessionBroadcaster {
    override fun openSession(audioSessionId: Int) {
        val intent = Intent(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION).apply {
            putExtra(AudioEffect.EXTRA_AUDIO_SESSION, audioSessionId)
            putExtra(AudioEffect.EXTRA_PACKAGE_NAME, context.packageName)
            putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC)
        }
        runCatching { context.sendBroadcast(intent) }
    }

    override fun closeSession(audioSessionId: Int) {
        val intent = Intent(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION).apply {
            putExtra(AudioEffect.EXTRA_AUDIO_SESSION, audioSessionId)
            putExtra(AudioEffect.EXTRA_PACKAGE_NAME, context.packageName)
            putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC)
        }
        runCatching { context.sendBroadcast(intent) }
    }
}

internal class AndroidEqualizerHardwareBackend(
    audioSessionId: Int,
) : EqualizerHardwareBackend {
    private val equalizer = Equalizer(0, audioSessionId)

    override val numberOfBands: Int = equalizer.numberOfBands.toInt().coerceAtLeast(1)
    override val minBandLevelMb: Int = equalizer.bandLevelRange[0].toInt()
    override val maxBandLevelMb: Int = equalizer.bandLevelRange[1].toInt()

    override fun getCenterFreqHz(bandIndex: Int): Int =
        (equalizer.getCenterFreq(bandIndex.toShort()) / 1000).coerceAtLeast(20)

    override fun setEnabled(enabled: Boolean) {
        runCatching { equalizer.enabled = enabled }
    }

    override fun setBandLevel(bandIndex: Int, levelMb: Int) {
        val clamped = levelMb.coerceIn(minBandLevelMb, maxBandLevelMb).toShort()
        runCatching { equalizer.setBandLevel(bandIndex.toShort(), clamped) }
    }

    override fun release() {
        runCatching { equalizer.release() }
    }
}

/**
 * Manages ExoPlayer audio session effect broadcasts (Wavelet / Poweramp EQ) and the built-in
 * lightweight 5-band Equalizer with Apple Music presets (M6.8).
 */
class AudioEffectsManager(
    private val sessionBroadcaster: AudioEffectSessionBroadcaster,
    private val hardwareFactory: (Int) -> EqualizerHardwareBackend? = { sessionId ->
        runCatching { AndroidEqualizerHardwareBackend(sessionId) }.getOrNull()
    },
) {
    private val _state = MutableStateFlow(EqualizerState())
    val state: StateFlow<EqualizerState> = _state.asStateFlow()

    private var activeSessionId: Int = C.AUDIO_SESSION_ID_UNSET
    private var latestSessionId: Int = C.AUDIO_SESSION_ID_UNSET
    private var hardware: EqualizerHardwareBackend? = null

    fun setDirectBypass(enabled: Boolean) {
        if (_state.value.isBypassed == enabled) return
        _state.update { it.copy(isBypassed = enabled) }
        attachSession(if (enabled) C.AUDIO_SESSION_ID_UNSET else latestSessionId)
    }

    fun onAudioSessionIdChanged(sessionId: Int) {
        latestSessionId = sessionId
        if (!_state.value.isBypassed) attachSession(sessionId)
    }

    private fun attachSession(sessionId: Int) {
        if (sessionId == activeSessionId) return

        val previous = activeSessionId
        if (isValidSessionId(previous)) {
            releaseHardware()
            sessionBroadcaster.closeSession(previous)
        }

        activeSessionId = sessionId
        if (!isValidSessionId(sessionId)) {
            _state.update { it.copy(audioSessionId = C.AUDIO_SESSION_ID_UNSET, isHardwareAttached = false) }
            return
        }

        sessionBroadcaster.openSession(sessionId)
        val backend = runCatching { hardwareFactory(sessionId) }.getOrNull()
        hardware = backend

        if (backend != null) {
            val currentBands = _state.value.bands
            val mappedBands = (0 until backend.numberOfBands.coerceAtMost(BAND_COUNT)).map { index ->
                val targetLevel = currentBands.getOrNull(index)?.levelMb ?: 0
                val clamped = targetLevel.coerceIn(backend.minBandLevelMb, backend.maxBandLevelMb)
                EqBandState(
                    index = index,
                    centerFreqHz = backend.getCenterFreqHz(index),
                    levelMb = clamped,
                    minLevelMb = backend.minBandLevelMb,
                    maxLevelMb = backend.maxBandLevelMb,
                )
            }
            _state.update {
                it.copy(
                    bands = mappedBands,
                    audioSessionId = sessionId,
                    isHardwareAttached = true,
                )
            }
            applyStateToHardware(_state.value)
        } else {
            _state.update { it.copy(audioSessionId = sessionId, isHardwareAttached = false) }
        }
    }

    fun setEnabled(enabled: Boolean) {
        _state.update { it.copy(isEnabled = enabled) }
        applyStateToHardware(_state.value)
    }

    fun selectPreset(preset: EqPreset) {
        _state.update { current ->
            val updatedBands = current.bands.mapIndexed { index, band ->
                val target = if (preset == EqPreset.CUSTOM) {
                    band.levelMb
                } else {
                    preset.bandLevelsMb.getOrElse(index) { 0 }
                }
                band.copy(levelMb = target.coerceIn(band.minLevelMb, band.maxLevelMb))
            }
            current.copy(
                preset = preset,
                bands = updatedBands,
            )
        }
        applyStateToHardware(_state.value)
    }

    fun setBandLevel(bandIndex: Int, levelMb: Int) {
        _state.update { current ->
            if (bandIndex !in current.bands.indices) return@update current
            val updatedBands = current.bands.mapIndexed { idx, band ->
                if (idx == bandIndex) {
                    band.copy(levelMb = levelMb.coerceIn(band.minLevelMb, band.maxLevelMb))
                } else {
                    band
                }
            }
            current.copy(
                preset = EqPreset.CUSTOM,
                bands = updatedBands,
            )
        }
        applyStateToHardware(_state.value)
    }

    fun release() {
        val previous = activeSessionId
        latestSessionId = C.AUDIO_SESSION_ID_UNSET
        activeSessionId = C.AUDIO_SESSION_ID_UNSET
        releaseHardware()
        if (isValidSessionId(previous)) {
            sessionBroadcaster.closeSession(previous)
        }
        _state.update { it.copy(audioSessionId = C.AUDIO_SESSION_ID_UNSET, isHardwareAttached = false) }
    }

    /**
     * Builds an Intent that launches the system or external equalizer UI (e.g., Wavelet / Dolby).
     */
    fun createSystemEqualizerIntent(packageName: String): Intent =
        Intent(AudioEffect.ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL).apply {
            if (isValidSessionId(activeSessionId)) {
                putExtra(AudioEffect.EXTRA_AUDIO_SESSION, activeSessionId)
            }
            putExtra(AudioEffect.EXTRA_PACKAGE_NAME, packageName)
            putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC)
        }

    private fun applyStateToHardware(current: EqualizerState) {
        val backend = hardware ?: return
        backend.setEnabled(current.isEnabled)
        current.bands.forEach { band ->
            backend.setBandLevel(band.index, band.levelMb)
        }
    }

    private fun releaseHardware() {
        hardware?.let { backend ->
            backend.setEnabled(false)
            backend.release()
        }
        hardware = null
    }

    private fun isValidSessionId(sessionId: Int): Boolean =
        sessionId != C.AUDIO_SESSION_ID_UNSET && sessionId > 0

    companion object {
        const val BAND_COUNT: Int = 5
        const val DEFAULT_MIN_LEVEL_MB: Int = -1500
        const val DEFAULT_MAX_LEVEL_MB: Int = 1500
        private val DEFAULT_CENTER_FREQS_HZ: List<Int> = listOf(60, 230, 910, 3_600, 14_000)

        fun defaultBands(): List<EqBandState> = DEFAULT_CENTER_FREQS_HZ.mapIndexed { idx, hz ->
            EqBandState(
                index = idx,
                centerFreqHz = hz,
                levelMb = 0,
                minLevelMb = DEFAULT_MIN_LEVEL_MB,
                maxLevelMb = DEFAULT_MAX_LEVEL_MB,
            )
        }
    }
}
