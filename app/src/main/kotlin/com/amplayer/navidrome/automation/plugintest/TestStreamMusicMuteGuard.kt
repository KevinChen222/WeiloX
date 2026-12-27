package com.amplayer.navidrome.automation.plugintest

import android.content.Context
import android.media.AudioManager
import android.os.Build
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * Narrow abstraction over `AudioManager.STREAM_MUSIC` volume reads and writes so mute/restore
 * behavior can be deterministically unit tested without Robolectric.
 */
interface StreamMusicVolumeAccess {
    fun getStreamMusicVolume(): Int?
    fun setStreamMusicVolume(volume: Int): Boolean
}

internal class AndroidStreamMusicVolumeAccess(
    private val audioManager: AudioManager?,
) : StreamMusicVolumeAccess {
    override fun getStreamMusicVolume(): Int? {
        val manager = audioManager ?: return null
        return runCatching { manager.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrNull()
    }

    override fun setStreamMusicVolume(volume: Int): Boolean {
        val manager = audioManager ?: return false
        return runCatching {
            val minVol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                manager.getStreamMinVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(0)
            } else {
                0
            }
            val maxVol = manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(minVol)
            val clamped = volume.coerceIn(minVol, maxVol)
            manager.setStreamVolume(AudioManager.STREAM_MUSIC, clamped, 0)
            true
        }.getOrDefault(false)
    }
}

/**
 * Outcome envelope returned by [TestStreamMusicMuteGuard.withMutedIfRequested].
 */
data class MuteGuardResult<T>(
    val value: T,
    val muteApplied: Boolean,
    val volumeRestored: Boolean,
)

/**
 * Ref-counted `AudioManager.STREAM_MUSIC` mute guard for automated playback tests.
 *
 * When `muteDuringTest = true`, saves the current media stream volume before muting to `0` and
 * ALWAYS restores the saved original volume inside `withContext(NonCancellable)` `finally`,
 * even if the wrapped block throws an exception or its coroutine is cancelled.
 */
@Singleton
class TestStreamMusicMuteGuard internal constructor(
    private val volumeAccess: StreamMusicVolumeAccess,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : this(
        volumeAccess = AndroidStreamMusicVolumeAccess(
            audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager,
        ),
    )

    private val lock = Any()
    private var activeLeases: Int = 0
    private var savedOriginalVolume: Int? = null
    private var mutedByActiveLeases: Boolean = false

    suspend fun <T> withMutedIfRequested(
        muteDuringTest: Boolean,
        block: suspend () -> T,
    ): MuteGuardResult<T> {
        if (!muteDuringTest) {
            return MuteGuardResult(value = block(), muteApplied = false, volumeRestored = false)
        }
        val lease = acquireLease()
        var restored = false
        val value = try {
            block()
        } finally {
            withContext(NonCancellable) {
                restored = lease.release()
            }
        }
        return MuteGuardResult(
            value = value,
            muteApplied = lease.muteApplied,
            volumeRestored = restored,
        )
    }

    private fun acquireLease(): MuteLease {
        var applied = false
        synchronized(lock) {
            if (activeLeases == 0) {
                val original = runCatching { volumeAccess.getStreamMusicVolume() }.getOrNull()
                if (original != null) {
                    savedOriginalVolume = original
                    val setOk = runCatching { volumeAccess.setStreamMusicVolume(0) }.getOrDefault(false)
                    mutedByActiveLeases = setOk
                    if (setOk) {
                        activeLeases = 1
                        applied = true
                    } else {
                        savedOriginalVolume = null
                    }
                }
            } else {
                activeLeases++
                applied = mutedByActiveLeases
            }
        }
        return MuteLease(muteApplied = applied)
    }

    private inner class MuteLease(val muteApplied: Boolean) {
        private val released = AtomicBoolean(false)

        fun release(): Boolean {
            if (!muteApplied || !released.compareAndSet(false, true)) return false
            val volumeToRestore: Int? = synchronized(lock) {
                if (activeLeases <= 0) return@synchronized null
                activeLeases--
                if (activeLeases == 0) {
                    val original = savedOriginalVolume
                    savedOriginalVolume = null
                    mutedByActiveLeases = false
                    original
                } else {
                    null
                }
            }
            if (volumeToRestore == null) return false
            return runCatching { volumeAccess.setStreamMusicVolume(volumeToRestore) }.getOrDefault(false)
        }
    }

    companion object {
        val NoOp: TestStreamMusicMuteGuard = TestStreamMusicMuteGuard(
            volumeAccess = object : StreamMusicVolumeAccess {
                override fun getStreamMusicVolume(): Int? = null
                override fun setStreamMusicVolume(volume: Int): Boolean = false
            },
        )

        fun createForTesting(volumeAccess: StreamMusicVolumeAccess): TestStreamMusicMuteGuard =
            TestStreamMusicMuteGuard(volumeAccess)
    }
}
