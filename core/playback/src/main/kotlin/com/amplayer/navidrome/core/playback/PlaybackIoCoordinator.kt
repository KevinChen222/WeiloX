package com.amplayer.navidrome.core.playback

import android.util.Log
import com.amplayer.navidrome.core.database.StarTargetType
import com.amplayer.navidrome.core.model.AudioBufferProfile
import com.amplayer.navidrome.core.model.AudioOutputBackendPreference
import com.amplayer.navidrome.core.model.DsdOutputMode
import com.amplayer.navidrome.core.model.DspSettings
import com.amplayer.navidrome.core.model.PerDeviceAudioProfile
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.AudioQualityTier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/**
 * Serializes secondary playback background IO operations across dedicated FIFO lanes so rapid UI
 * interactions cannot reorder mutations or race with observer-triggered updates.
 *
 * All caller-thread arguments (including play-history timestamps) are frozen synchronously on
 * enqueue before handing off to single-consumer channels running on [scope].
 */
internal class PlaybackIoCoordinator(
    private val scope: CoroutineScope,
    private val setStarred: suspend (
        serverId: ServerId,
        targetType: StarTargetType,
        targetId: String,
        isStarred: Boolean,
    ) -> Unit,
    private val settingsRepository: PlaybackSettingsRepository,
    private val updateStreamCacheQuota: suspend (limitMb: Int) -> Unit,
    private val clearStreamCacheAction: suspend () -> Unit,
    private val updateEncryptedSegmentCacheQuota: suspend (limitMb: Int) -> Unit = {},
    private val clearEncryptedSegmentCacheAction: suspend () -> Unit = {},
    private val recordPlayHistoryAction: suspend (
        song: Song,
        playedAtEpochMs: Long,
        durationPlayedMs: Long,
    ) -> Unit,
    initialAppliedCacheQuotaMb: Int = PlaybackSettings.DEFAULT_CACHE_SIZE_LIMIT_MB,
    initialAppliedEncryptedCacheQuotaMb: Int = PlaybackSettings.DEFAULT_ENCRYPTED_SEGMENT_CACHE_QUOTA_MB,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val onError: (operation: String, error: Throwable) -> Unit = ::defaultErrorLogger,
) {
    private data class StarCommand(
        val serverId: ServerId,
        val targetType: StarTargetType,
        val targetId: String,
        val isStarred: Boolean,
    )

    private sealed interface SettingsCommand {
        data class UpdatePlaybackSpeed(val speed: Float, val onSettled: (() -> Unit)? = null) : SettingsCommand
        data class UpdatePodcastPlaybackSpeed(
            val podcastKey: String,
            val speed: Float,
            val onSettled: (() -> Unit)? = null,
        ) : SettingsCommand
        data class RemovePodcastPlaybackSpeed(
            val podcastKey: String,
            val onSettled: (() -> Unit)? = null,
        ) : SettingsCommand
        data class EnablePodcastPlaybackSpeed(
            val podcastKey: String,
            val speed: Float,
            val restoredGlobalSpeed: Float?,
            val onSettled: (() -> Unit)? = null,
        ) : SettingsCommand
        data class UpdateLockPitch(val lockPitch: Boolean) : SettingsCommand
        data class UpdateOfflineMode(val enabled: Boolean) : SettingsCommand
        data class UpdateStatusBarLyricsEnabled(val enabled: Boolean) : SettingsCommand
        data class UpdateLockscreenLyricsEnabled(val enabled: Boolean) : SettingsCommand
        data class UpdateCacheSizeLimitMb(val limitMb: Int) : SettingsCommand
        data class UpdateEncryptedSegmentCacheQuotaMb(val limitMb: Int) : SettingsCommand
        data class UpdateDirectBypass(val enabled: Boolean) : SettingsCommand
        data class UpdateOutputBackendPreference(val preference: AudioOutputBackendPreference) : SettingsCommand
        data class UpdateBufferProfile(val profile: AudioBufferProfile) : SettingsCommand
        data class UpdateDspSettings(val dspSettings: DspSettings) : SettingsCommand
        data class UpdatePerDeviceProfilesEnabled(val enabled: Boolean) : SettingsCommand
        data class UpdatePerDeviceProfile(val profile: PerDeviceAudioProfile) : SettingsCommand
        data class UpdateDsdOutputMode(val mode: DsdOutputMode) : SettingsCommand
        data class UpdateStreamingQualityCeiling(val tier: AudioQualityTier) : SettingsCommand
        data class ApplyTransform(val label: String, val transform: (PlaybackSettings) -> PlaybackSettings) : SettingsCommand
    }

    private sealed interface CacheCommand {
        data class UpdateQuota(val limitMb: Int) : CacheCommand
        data object ClearStreamCache : CacheCommand
        data class UpdateEncryptedQuota(val limitMb: Int) : CacheCommand
        data object ClearEncryptedSegmentCache : CacheCommand
    }

    private data class HistoryCommand(
        val song: Song,
        val playedAtEpochMs: Long,
        val durationPlayedMs: Long,
    )

    // Owned exclusively by cacheLane's single consumer coroutine.
    private var lastAppliedCacheQuotaMb: Int = clampCacheQuotaMb(initialAppliedCacheQuotaMb)
    private var lastAppliedEncryptedCacheQuotaMb: Int = clampEncryptedQuotaMb(initialAppliedEncryptedCacheQuotaMb)

    private val starLane = SequentialLane<StarCommand>(
        laneName = "star",
        scope = scope,
        onError = onError,
        operationLabel = { cmd ->
            "setStarred(${cmd.serverId.value}/${cmd.targetType}:${cmd.targetId}=${cmd.isStarred})"
        },
        execute = { cmd ->
            setStarred(cmd.serverId, cmd.targetType, cmd.targetId, cmd.isStarred)
        },
    )

    private val settingsLane = SequentialLane<SettingsCommand>(
        laneName = "settings",
        scope = scope,
        onError = onError,
        operationLabel = { cmd ->
            when (cmd) {
                is SettingsCommand.UpdatePlaybackSpeed -> "updatePlaybackSpeed(${cmd.speed})"
                is SettingsCommand.UpdatePodcastPlaybackSpeed ->
                    "updatePodcastPlaybackSpeed(${cmd.podcastKey}=${cmd.speed})"
                is SettingsCommand.RemovePodcastPlaybackSpeed ->
                    "removePodcastPlaybackSpeed(${cmd.podcastKey})"
                is SettingsCommand.EnablePodcastPlaybackSpeed ->
                    "enablePodcastPlaybackSpeed(${cmd.podcastKey}=${cmd.speed},restore=${cmd.restoredGlobalSpeed})"
                is SettingsCommand.UpdateLockPitch -> "updateLockPitch(${cmd.lockPitch})"
                is SettingsCommand.UpdateOfflineMode -> "updateOfflineMode(${cmd.enabled})"
                is SettingsCommand.UpdateStatusBarLyricsEnabled -> "updateStatusBarLyricsEnabled(${cmd.enabled})"
                is SettingsCommand.UpdateLockscreenLyricsEnabled -> "setLockscreenLyricsEnabled(${cmd.enabled})"
                is SettingsCommand.UpdateCacheSizeLimitMb -> "updateCacheSizeLimitMb(${cmd.limitMb})"
                is SettingsCommand.UpdateEncryptedSegmentCacheQuotaMb -> "updateEncryptedSegmentCacheQuotaMb(${cmd.limitMb})"
                is SettingsCommand.UpdateDirectBypass -> "setDirectBypass(${cmd.enabled})"
                is SettingsCommand.UpdateOutputBackendPreference -> "updateOutputBackendPreference(${cmd.preference})"
                is SettingsCommand.UpdateBufferProfile -> "updateBufferProfile(${cmd.profile})"
                is SettingsCommand.UpdateDspSettings -> "updateDspSettings"
                is SettingsCommand.UpdatePerDeviceProfilesEnabled -> "updatePerDeviceProfilesEnabled(${cmd.enabled})"
                is SettingsCommand.UpdatePerDeviceProfile -> "updatePerDeviceProfile(${cmd.profile.category})"
                is SettingsCommand.UpdateDsdOutputMode -> "updateDsdOutputMode(${cmd.mode})"
                is SettingsCommand.UpdateStreamingQualityCeiling -> "updateStreamingQualityCeiling(${cmd.tier})"
                is SettingsCommand.ApplyTransform -> cmd.label
            }
        },
        execute = { cmd ->
            when (cmd) {
                is SettingsCommand.UpdatePlaybackSpeed -> {
                    try {
                        settingsRepository.updatePlaybackSpeed(cmd.speed)
                    } finally {
                        cmd.onSettled?.invoke()
                    }
                }
                is SettingsCommand.UpdatePodcastPlaybackSpeed -> {
                    try {
                        settingsRepository.updatePodcastPlaybackSpeed(cmd.podcastKey, cmd.speed)
                    } finally {
                        cmd.onSettled?.invoke()
                    }
                }
                is SettingsCommand.RemovePodcastPlaybackSpeed -> {
                    try {
                        settingsRepository.removePodcastPlaybackSpeed(cmd.podcastKey)
                    } finally {
                        cmd.onSettled?.invoke()
                    }
                }
                is SettingsCommand.EnablePodcastPlaybackSpeed -> {
                    try {
                        settingsRepository.enablePodcastPlaybackSpeed(
                            podcastKey = cmd.podcastKey,
                            speed = cmd.speed,
                            restoredGlobalSpeed = cmd.restoredGlobalSpeed,
                        )
                    } finally {
                        cmd.onSettled?.invoke()
                    }
                }
                is SettingsCommand.UpdateLockPitch -> settingsRepository.updateLockPitch(cmd.lockPitch)
                is SettingsCommand.UpdateOfflineMode -> settingsRepository.updateOfflineMode(cmd.enabled)
                is SettingsCommand.UpdateStatusBarLyricsEnabled ->
                    settingsRepository.updateStatusBarLyricsEnabled(cmd.enabled)
                is SettingsCommand.UpdateLockscreenLyricsEnabled ->
                    settingsRepository.setLockscreenLyricsEnabled(cmd.enabled)
                is SettingsCommand.UpdateCacheSizeLimitMb -> settingsRepository.updateCacheSizeLimitMb(cmd.limitMb)
                is SettingsCommand.UpdateEncryptedSegmentCacheQuotaMb -> settingsRepository.updateEncryptedSegmentCacheQuotaMb(cmd.limitMb)
                is SettingsCommand.UpdateDirectBypass -> settingsRepository.setDirectBypass(cmd.enabled)
                is SettingsCommand.UpdateOutputBackendPreference ->
                    settingsRepository.updateOutputBackendPreference(cmd.preference)
                is SettingsCommand.UpdateBufferProfile -> settingsRepository.updateBufferProfile(cmd.profile)
                is SettingsCommand.UpdateDspSettings -> settingsRepository.updateDspSettings(cmd.dspSettings)
                is SettingsCommand.UpdatePerDeviceProfilesEnabled ->
                    settingsRepository.updatePerDeviceProfilesEnabled(cmd.enabled)
                is SettingsCommand.UpdatePerDeviceProfile -> settingsRepository.updatePerDeviceProfile(cmd.profile)
                is SettingsCommand.UpdateDsdOutputMode -> settingsRepository.updateDsdOutputMode(cmd.mode)
                is SettingsCommand.UpdateStreamingQualityCeiling ->
                    settingsRepository.updateStreamingQualityCeiling(cmd.tier)
                is SettingsCommand.ApplyTransform -> settingsRepository.updateSettings(cmd.transform)
            }
        },
    )

    private val cacheLane = SequentialLane<CacheCommand>(
        laneName = "cache",
        scope = scope,
        onError = onError,
        operationLabel = { cmd ->
            when (cmd) {
                is CacheCommand.UpdateQuota -> "updateStreamCacheQuotaMb(${cmd.limitMb})"
                CacheCommand.ClearStreamCache -> "clearStreamCache"
                is CacheCommand.UpdateEncryptedQuota -> "updateEncryptedSegmentCacheQuotaMb(${cmd.limitMb})"
                CacheCommand.ClearEncryptedSegmentCache -> "clearEncryptedSegmentCache"
            }
        },
        execute = { cmd ->
            when (cmd) {
                is CacheCommand.UpdateQuota -> {
                    if (cmd.limitMb != lastAppliedCacheQuotaMb) {
                        updateStreamCacheQuota(cmd.limitMb)
                        lastAppliedCacheQuotaMb = cmd.limitMb
                    }
                }
                CacheCommand.ClearStreamCache -> clearStreamCacheAction()
                is CacheCommand.UpdateEncryptedQuota -> {
                    if (cmd.limitMb != lastAppliedEncryptedCacheQuotaMb) {
                        updateEncryptedSegmentCacheQuota(cmd.limitMb)
                        lastAppliedEncryptedCacheQuotaMb = cmd.limitMb
                    }
                }
                CacheCommand.ClearEncryptedSegmentCache -> clearEncryptedSegmentCacheAction()
            }
        },
    )

    private val historyLane = SequentialLane<HistoryCommand>(
        laneName = "history",
        scope = scope,
        onError = onError,
        operationLabel = { cmd ->
            "recordPlayHistory(${cmd.song.serverId.value}:${cmd.song.id})"
        },
        execute = { cmd ->
            recordPlayHistoryAction(cmd.song, cmd.playedAtEpochMs, cmd.durationPlayedMs)
        },
    )

    fun enqueueStarMutation(
        serverId: ServerId,
        targetType: StarTargetType,
        targetId: String,
        isStarred: Boolean,
    ) {
        starLane.enqueue(
            StarCommand(
                serverId = serverId,
                targetType = targetType,
                targetId = targetId,
                isStarred = isStarred,
            ),
        )
    }

    fun setPlaybackSpeed(speed: Float, onSettled: (() -> Unit)? = null) {
        settingsLane.enqueue(SettingsCommand.UpdatePlaybackSpeed(speed, onSettled))
    }

    fun setPodcastPlaybackSpeed(
        podcastKey: String,
        speed: Float,
        onSettled: (() -> Unit)? = null,
    ) {
        settingsLane.enqueue(SettingsCommand.UpdatePodcastPlaybackSpeed(podcastKey, speed, onSettled))
    }

    fun removePodcastPlaybackSpeed(
        podcastKey: String,
        onSettled: (() -> Unit)? = null,
    ) {
        settingsLane.enqueue(SettingsCommand.RemovePodcastPlaybackSpeed(podcastKey, onSettled))
    }

    fun enablePodcastPlaybackSpeed(
        podcastKey: String,
        speed: Float,
        restoredGlobalSpeed: Float?,
        onSettled: (() -> Unit)? = null,
    ) {
        settingsLane.enqueue(
            SettingsCommand.EnablePodcastPlaybackSpeed(
                podcastKey = podcastKey,
                speed = speed,
                restoredGlobalSpeed = restoredGlobalSpeed,
                onSettled = onSettled,
            ),
        )
    }

    fun setLockPitch(lockPitch: Boolean) {
        settingsLane.enqueue(SettingsCommand.UpdateLockPitch(lockPitch))
    }

    fun setOfflineMode(enabled: Boolean) {
        settingsLane.enqueue(SettingsCommand.UpdateOfflineMode(enabled))
    }

    fun setStatusBarLyricsEnabled(enabled: Boolean) {
        settingsLane.enqueue(SettingsCommand.UpdateStatusBarLyricsEnabled(enabled))
    }

    fun setLockscreenLyricsEnabled(enabled: Boolean) {
        settingsLane.enqueue(SettingsCommand.UpdateLockscreenLyricsEnabled(enabled))
    }

    fun setDirectBypass(enabled: Boolean) {
        settingsLane.enqueue(SettingsCommand.UpdateDirectBypass(enabled))
    }

    fun setOutputBackendPreference(preference: AudioOutputBackendPreference) {
        settingsLane.enqueue(SettingsCommand.UpdateOutputBackendPreference(preference))
    }

    fun setBufferProfile(profile: AudioBufferProfile) {
        settingsLane.enqueue(SettingsCommand.UpdateBufferProfile(profile))
    }

    fun setDspSettings(dspSettings: DspSettings) {
        settingsLane.enqueue(SettingsCommand.UpdateDspSettings(dspSettings))
    }

    fun setPerDeviceProfilesEnabled(enabled: Boolean) {
        settingsLane.enqueue(SettingsCommand.UpdatePerDeviceProfilesEnabled(enabled))
    }

    fun updatePerDeviceProfile(profile: PerDeviceAudioProfile) {
        settingsLane.enqueue(SettingsCommand.UpdatePerDeviceProfile(profile))
    }

    fun setDsdOutputMode(mode: DsdOutputMode) {
        settingsLane.enqueue(SettingsCommand.UpdateDsdOutputMode(mode))
    }

    fun setStreamingQualityCeiling(tier: AudioQualityTier) {
        settingsLane.enqueue(SettingsCommand.UpdateStreamingQualityCeiling(tier))
    }

    fun applySettingsTransform(label: String, transform: (PlaybackSettings) -> PlaybackSettings) {
        settingsLane.enqueue(SettingsCommand.ApplyTransform(label, transform))
    }

    fun clearStreamCache() {
        cacheLane.enqueue(CacheCommand.ClearStreamCache)
    }

    fun updateStreamCacheQuotaMb(limitMb: Int) {
        val clampedMb = clampCacheQuotaMb(limitMb)
        settingsLane.enqueue(SettingsCommand.UpdateCacheSizeLimitMb(clampedMb))
        cacheLane.enqueue(CacheCommand.UpdateQuota(clampedMb))
    }

    fun syncStreamCacheQuotaFromSettings(limitMb: Int) {
        cacheLane.enqueue(CacheCommand.UpdateQuota(clampCacheQuotaMb(limitMb)))
    }

    fun clearEncryptedSegmentCache() { cacheLane.enqueue(CacheCommand.ClearEncryptedSegmentCache) }

    fun updateEncryptedSegmentCacheQuotaMb(limitMb: Int) {
        val clampedMb = clampEncryptedQuotaMb(limitMb)
        settingsLane.enqueue(SettingsCommand.UpdateEncryptedSegmentCacheQuotaMb(clampedMb))
        cacheLane.enqueue(CacheCommand.UpdateEncryptedQuota(clampedMb))
    }

    fun syncEncryptedSegmentCacheQuotaFromSettings(limitMb: Int) {
        cacheLane.enqueue(CacheCommand.UpdateEncryptedQuota(clampEncryptedQuotaMb(limitMb)))
    }

    fun recordPlayHistory(song: Song, durationPlayedMs: Long = 0L) {
        // Freeze the timestamp on the calling thread so delayed IO never records a stale time.
        val playedAtEpochMs = clockMs()
        historyLane.enqueue(
            HistoryCommand(
                song = song,
                playedAtEpochMs = playedAtEpochMs,
                durationPlayedMs = durationPlayedMs,
            ),
        )
    }

    internal suspend fun awaitIdle() {
        val barriers = listOf(
            starLane.enqueueBarrier(),
            settingsLane.enqueueBarrier(),
            cacheLane.enqueueBarrier(),
            historyLane.enqueueBarrier(),
        )
        barriers.forEach { it.await() }
    }

    private class SequentialLane<T : Any>(
        private val laneName: String,
        scope: CoroutineScope,
        private val onError: (operation: String, error: Throwable) -> Unit,
        private val operationLabel: (T) -> String,
        private val execute: suspend (T) -> Unit,
    ) {
        private sealed interface Entry<out T> {
            data class Work<T>(val payload: T) : Entry<T>
            data class Barrier(val done: CompletableDeferred<Unit>) : Entry<Nothing>
        }

        private val channel = Channel<Entry<T>>(Channel.UNLIMITED)

        private val consumerJob: Job = scope.launch {
            for (entry in channel) {
                when (entry) {
                    is Entry.Work -> {
                        try {
                            execute(entry.payload)
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (t: Throwable) {
                            onError(operationLabel(entry.payload), t)
                        }
                    }

                    is Entry.Barrier -> {
                        entry.done.complete(Unit)
                    }
                }
            }
        }.also { job ->
            job.invokeOnCompletion { cause ->
                channel.close(cause)
                drainAndCancelPending(cause)
            }
        }

        fun enqueue(payload: T) {
            channel.trySend(Entry.Work(payload))
        }

        fun enqueueBarrier(): CompletableDeferred<Unit> {
            val done = CompletableDeferred<Unit>()
            if (!consumerJob.isActive || !channel.trySend(Entry.Barrier(done)).isSuccess) {
                throw CancellationException("PlaybackIoCoordinator $laneName lane is closed")
            }
            return done
        }

        private fun drainAndCancelPending(cause: Throwable?) {
            val cancellation = (cause as? CancellationException)
                ?: CancellationException("PlaybackIoCoordinator $laneName lane closed").apply {
                    if (cause != null) initCause(cause)
                }
            while (true) {
                val pending = channel.tryReceive().getOrNull() ?: break
                if (pending is Entry.Barrier) {
                    pending.done.cancel(cancellation)
                }
            }
        }
    }

    private companion object {
        const val TAG = "PlaybackIoCoordinator"

        fun clampCacheQuotaMb(limitMb: Int): Int = limitMb.coerceIn(
            PlaybackSettings.MIN_CACHE_SIZE_LIMIT_MB,
            PlaybackSettings.MAX_CACHE_SIZE_LIMIT_MB,
        )

        fun clampEncryptedQuotaMb(limitMb: Int): Int = limitMb.coerceIn(
            PlaybackSettings.MIN_ENCRYPTED_SEGMENT_CACHE_QUOTA_MB,
            PlaybackSettings.MAX_ENCRYPTED_SEGMENT_CACHE_QUOTA_MB,
        )

        fun defaultErrorLogger(operation: String, error: Throwable) {
            try {
                Log.w(TAG, "Playback IO $operation failed", error)
            } catch (_: RuntimeException) {
                // Ignore unmocked android.util.Log when exercised under JVM unit tests.
            }
        }
    }
}
