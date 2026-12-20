package com.amplayer.navidrome.core.playback.sync

import com.amplayer.navidrome.core.database.PlaybackPersistenceRepository
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.PluginSavePlayQueueRequest
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Coordinates cross-player cloud play queue synchronization for OpenSubsonic servers
 * (`getPlayQueue`/`savePlayQueue` + `indexBasedQueue` v1 extension) and capable plugins
 * (`getPlayQueue`/`savePlayQueue`).
 *
 * Strictly zero Compose dependencies and zero idle timers when paused or stopped.
 */
internal class RemotePlayQueueSyncCoordinator(
    private val ioScope: CoroutineScope,
    private val subsonicApiClient: SubsonicApiClient?,
    private val sourceRegistry: SourceRegistry?,
    private val persistenceRepository: PlaybackPersistenceRepository,
    private val serverConfigProvider: (ServerId) -> ServerConfig?,
    private val capabilitiesProvider: (ServerId) -> SourceCapabilities?,
    private val isOfflineModeProvider: () -> Boolean,
    private val hasNetworkProvider: () -> Boolean,
    private val isLocalPlayingProvider: () -> Boolean,
    private val currentSnapshotProvider: () -> PlaybackQueueSnapshot,
    private val currentPositionMsProvider: () -> Long,
    private val activeServerIdProvider: () -> ServerId?,
    private val localQueueUpdatedAtProvider: suspend (ServerId) -> Long = { 0L },
    private val onAdoptRemoteQueue: suspend (RemotePlayQueuePrompt, Boolean) -> Unit,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val debounceMs: Long = RemotePlayQueueSyncPolicy.SAVE_DEBOUNCE_MS,
    private val minSaveIntervalMs: Long = RemotePlayQueueSyncPolicy.MIN_SAVE_INTERVAL_MS,
    private val heartbeatIntervalMs: Long = RemotePlayQueueSyncPolicy.PLAYING_HEARTBEAT_INTERVAL_MS,
    private val foregroundCheckThrottleMs: Long = RemotePlayQueueSyncPolicy.FOREGROUND_CHECK_THROTTLE_MS,
) {
    private val _remotePlayQueuePrompt = MutableStateFlow<RemotePlayQueuePrompt?>(null)
    val remotePlayQueuePrompt: StateFlow<RemotePlayQueuePrompt?> = _remotePlayQueuePrompt.asStateFlow()

    private val _isSyncingRemotePlayQueue = MutableStateFlow(false)
    val isSyncingRemotePlayQueue: StateFlow<Boolean> = _isSyncingRemotePlayQueue.asStateFlow()

    @Volatile
    private var syncEnabled: Boolean = true

    @Volatile
    private var autoResumeOnPauseEnabled: Boolean = false

    private val saveMutex = Mutex()
    private val checkMutex = Mutex()
    private val jobLock = Any()

    private var pendingSaveJob: Job? = null
    private var heartbeatJob: Job? = null
    private var activeCheckJob: Job? = null

    private val localUpdatedAtByServer = ConcurrentHashMap<ServerId, Long>()
    private val lastSaveEpochMsByServer = ConcurrentHashMap<ServerId, Long>()
    private val lastSavedFingerprintByServer = ConcurrentHashMap<ServerId, String>()
    private val lastForegroundCheckEpochMsByServer = ConcurrentHashMap<ServerId, Long>()
    private val lastDismissedSignatureByServer = ConcurrentHashMap<ServerId, String>()
    private val lastAdoptedSignatureByServer = ConcurrentHashMap<ServerId, String>()

    fun setCloudQueueSyncConfig(enabled: Boolean, autoResumeOnPause: Boolean) {
        val wasEnabled = syncEnabled
        syncEnabled = enabled
        autoResumeOnPauseEnabled = autoResumeOnPause
        if (!enabled) {
            cancelPendingSave()
            cancelHeartbeat()
            _remotePlayQueuePrompt.value = null
            return
        }
        if (!wasEnabled && isLocalPlayingProvider()) {
            startPlayingHeartbeatIfNeeded()
        }
    }

    fun dismissRemotePlayQueuePrompt() {
        val current = _remotePlayQueuePrompt.value ?: return
        lastDismissedSignatureByServer[current.serverId] = current.signature
        _remotePlayQueuePrompt.value = null
    }

    fun adoptRemotePlayQueue(prompt: RemotePlayQueuePrompt, autoPlay: Boolean = false) {
        ioScope.launch {
            adoptRemotePlayQueueNow(prompt = prompt, autoPlay = autoPlay)
        }
    }

    suspend fun adoptRemotePlayQueueNow(prompt: RemotePlayQueuePrompt, autoPlay: Boolean = false) {
        if (prompt.entries.isEmpty()) return
        if (_remotePlayQueuePrompt.value?.signature == prompt.signature) {
            _remotePlayQueuePrompt.value = null
        }
        lastAdoptedSignatureByServer[prompt.serverId] = prompt.signature
        val effectiveLocalMs = maxOf(clockMs(), prompt.changedEpochMs ?: 0L)
        localUpdatedAtByServer[prompt.serverId] = effectiveLocalMs
        // Hydrate Room song stubs for Subsonic servers so covers & metadata resolve immediately;
        // plugin tracks stay strictly out of Room catalog tables.
        if (prompt.serverId.isSubsonicServerId) {
            try {
                persistenceRepository.ensureSongStubs(prompt.entries)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Non-fatal: playback still receives full in-memory Song objects.
            }
        }
        onAdoptRemoteQueue(prompt, autoPlay)
    }

    fun syncRemotePlayQueueNow(serverId: ServerId? = null) {
        val target = serverId ?: activeServerIdProvider() ?: return
        ioScope.launch {
            pullRemotePlayQueueNow(target)
        }
    }

    fun onServerActivated(serverId: ServerId?) {
        val currentPrompt = _remotePlayQueuePrompt.value
        if (currentPrompt != null && currentPrompt.serverId != serverId) {
            _remotePlayQueuePrompt.value = null
        }
        cancelPendingSave()
        if (serverId == null || !syncEnabled) return
        val now = clockMs()
        val lastCheck = lastForegroundCheckEpochMsByServer[serverId] ?: 0L
        if (now - lastCheck < foregroundCheckThrottleMs) return
        lastForegroundCheckEpochMsByServer[serverId] = now
        launchInboundCheck(serverId = serverId, autoResumeOnPause = autoResumeOnPauseEnabled)
    }

    fun onLocalQueueMutated(serverId: ServerId? = null, immediate: Boolean = false) {
        val target = serverId ?: activeServerIdProvider() ?: return
        localUpdatedAtByServer[target] = clockMs()
        if (_remotePlayQueuePrompt.value?.serverId == target) {
            _remotePlayQueuePrompt.value = null
        }
        if (!syncEnabled) return
        scheduleOutboundSave(targetServerId = target, immediate = immediate, exactPosition = immediate)
    }

    fun onTrackChanged(serverId: ServerId? = null) {
        onLocalQueueMutated(serverId = serverId, immediate = false)
    }

    fun onPlaybackStateChanged(isPlaying: Boolean) {
        if (isPlaying) {
            val active = activeServerIdProvider()
            if (active != null && _remotePlayQueuePrompt.value?.serverId == active) {
                _remotePlayQueuePrompt.value = null
            }
            if (syncEnabled) {
                startPlayingHeartbeatIfNeeded()
            }
        } else {
            cancelHeartbeat()
            val active = activeServerIdProvider() ?: return
            if (syncEnabled) {
                localUpdatedAtByServer[active] = clockMs()
                scheduleOutboundSave(targetServerId = active, immediate = true, exactPosition = true)
            }
        }
    }

    fun onAppBackgrounded() {
        val active = activeServerIdProvider() ?: return
        if (!syncEnabled) return
        val snapshot = currentSnapshotProvider()
        if (snapshot.items.isNotEmpty()) {
            scheduleOutboundSave(targetServerId = active, immediate = true, exactPosition = true)
        }
    }

    fun onAppForegrounded(serverId: ServerId) {
        if (!syncEnabled) return
        if (isLocalPlayingProvider()) return
        val now = clockMs()
        val lastCheck = lastForegroundCheckEpochMsByServer[serverId] ?: 0L
        if (now - lastCheck < foregroundCheckThrottleMs) return
        lastForegroundCheckEpochMsByServer[serverId] = now
        launchInboundCheck(serverId = serverId, autoResumeOnPause = autoResumeOnPauseEnabled)
    }

    /**
     * Checks remote cloud play queue for [serverId] using automatic conflict rules:
     * never interrupts playing audio, skips `WeiloX` self-echo, requires newer `changedEpochMs`.
     */
    suspend fun checkRemotePlayQueue(
        serverId: ServerId,
        autoResumeOnPause: Boolean = autoResumeOnPauseEnabled,
    ): RemoteQueueDecision {
        if (!syncEnabled) {
            return RemoteQueueDecision.Ignore(RemoteQueueIgnoreReason.NO_REMOTE_QUEUE)
        }
        if (isLocalPlayingProvider()) {
            return RemoteQueueDecision.Ignore(RemoteQueueIgnoreReason.LOCAL_PLAYING)
        }
        val capabilities = resolveCapabilities(serverId)
        if (!RemotePlayQueueSyncPolicy.isSourceCapableAndOnline(
                serverId = serverId,
                capabilities = capabilities,
                isOfflineMode = isOfflineModeProvider(),
                hasNetwork = hasNetworkProvider(),
            )
        ) {
            return RemoteQueueDecision.Ignore(RemoteQueueIgnoreReason.NO_REMOTE_QUEUE)
        }
        return checkMutex.withLock {
            if (isLocalPlayingProvider()) {
                return@withLock RemoteQueueDecision.Ignore(RemoteQueueIgnoreReason.LOCAL_PLAYING)
            }
            val remote = fetchRemotePlayQueue(serverId)
            val localUpdatedAt = resolveLocalUpdatedAtEpochMs(serverId)
            val decision = RemotePlayQueueSyncPolicy.evaluateRemoteQueueCandidate(
                remote = remote,
                localUpdatedAtEpochMs = localUpdatedAt,
                isLocalPlaying = isLocalPlayingProvider(),
                autoResumeOnPause = autoResumeOnPause,
                isManualPull = false,
                lastDismissedSignature = lastDismissedSignatureByServer[serverId],
                lastAdoptedSignature = lastAdoptedSignatureByServer[serverId],
            )
            when (decision) {
                is RemoteQueueDecision.AutoAdopt -> {
                    adoptRemotePlayQueueNow(decision.prompt, autoPlay = false)
                }
                is RemoteQueueDecision.ShowPrompt -> {
                    _remotePlayQueuePrompt.value = decision.prompt
                }
                is RemoteQueueDecision.Ignore -> Unit
            }
            decision
        }
    }

    /**
     * Manual user-triggered cloud queue sync from the Queue panel.
     * Fetches the remote queue (including `WeiloX` entries) and emits a [RemotePlayQueuePrompt]
     * without interrupting playing audio; if no remote queue exists and a local eligible queue
     * exists, pushes the local queue up to the server.
     */
    suspend fun pullRemotePlayQueueNow(serverId: ServerId): RemotePlayQueuePrompt? {
        val capabilities = resolveCapabilities(serverId)
        if (!RemotePlayQueueSyncPolicy.isSourceCapableAndOnline(
                serverId = serverId,
                capabilities = capabilities,
                isOfflineMode = isOfflineModeProvider(),
                hasNetwork = hasNetworkProvider(),
            )
        ) {
            return null
        }
        _isSyncingRemotePlayQueue.value = true
        return try {
            checkMutex.withLock {
                val remote = fetchRemotePlayQueue(serverId)
                val decision = RemotePlayQueueSyncPolicy.evaluateRemoteQueueCandidate(
                    remote = remote,
                    localUpdatedAtEpochMs = 0L,
                    isLocalPlaying = isLocalPlayingProvider(),
                    autoResumeOnPause = false,
                    isManualPull = true,
                )
                when (decision) {
                    is RemoteQueueDecision.ShowPrompt -> {
                        _remotePlayQueuePrompt.value = decision.prompt
                        decision.prompt
                    }
                    else -> {
                        // Remote has no queue yet: push local eligible queue if available.
                        pushOutboundNow(serverId = serverId, forceBypassThrottle = true, exactPosition = true)
                        null
                    }
                }
            }
        } finally {
            _isSyncingRemotePlayQueue.value = false
        }
    }

    internal suspend fun pushOutboundNow(
        serverId: ServerId,
        forceBypassThrottle: Boolean = false,
        exactPosition: Boolean = false,
    ): Boolean {
        val capabilities = resolveCapabilities(serverId)
        val snapshot = currentSnapshotProvider()
        val window = RemotePlayQueueSyncPolicy.prepareOutboundWindow(
            serverId = serverId,
            snapshot = snapshot,
            capabilities = capabilities,
            syncEnabled = syncEnabled || forceBypassThrottle,
            isOfflineMode = isOfflineModeProvider(),
            hasNetwork = hasNetworkProvider(),
        ) ?: return false

        val positionMs = currentPositionMsProvider().coerceAtLeast(0L)
        val fingerprint = RemotePlayQueueSyncPolicy.buildOutboundFingerprint(
            window = window,
            positionMs = positionMs,
            quantizePositionSec = if (exactPosition) 1L else 3L,
        )

        return saveMutex.withLock {
            val now = clockMs()
            val lastSave = lastSaveEpochMsByServer[serverId] ?: 0L
            if (!forceBypassThrottle && now - lastSave < minSaveIntervalMs) {
                return@withLock false
            }
            if (!forceBypassThrottle && lastSavedFingerprintByServer[serverId] == fingerprint) {
                return@withLock false
            }
            val pushed = try {
                sendRemotePlayQueue(serverId = serverId, window = window, positionMs = positionMs)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                false
            }
            if (pushed) {
                val savedAt = clockMs()
                lastSaveEpochMsByServer[serverId] = savedAt
                lastSavedFingerprintByServer[serverId] = fingerprint
                localUpdatedAtByServer[serverId] = maxOf(localUpdatedAtByServer[serverId] ?: 0L, savedAt)
            }
            pushed
        }
    }

    private fun scheduleOutboundSave(
        targetServerId: ServerId,
        immediate: Boolean,
        exactPosition: Boolean,
    ) {
        synchronized(jobLock) {
            pendingSaveJob?.cancel()
            pendingSaveJob = ioScope.launch {
                if (!immediate && debounceMs > 0L) {
                    delay(debounceMs)
                }
                pushOutboundNow(
                    serverId = targetServerId,
                    forceBypassThrottle = immediate,
                    exactPosition = exactPosition,
                )
            }
        }
    }

    private fun startPlayingHeartbeatIfNeeded() {
        synchronized(jobLock) {
            if (heartbeatJob?.isActive == true) return
            heartbeatJob = ioScope.launch {
                while (isActive && syncEnabled && isLocalPlayingProvider()) {
                    delay(heartbeatIntervalMs)
                    if (!isActive || !syncEnabled || !isLocalPlayingProvider()) break
                    val active = activeServerIdProvider() ?: continue
                    pushOutboundNow(serverId = active, forceBypassThrottle = false, exactPosition = false)
                }
            }
        }
    }

    private fun launchInboundCheck(serverId: ServerId, autoResumeOnPause: Boolean) {
        synchronized(jobLock) {
            activeCheckJob?.cancel()
            activeCheckJob = ioScope.launch {
                checkRemotePlayQueue(serverId = serverId, autoResumeOnPause = autoResumeOnPause)
            }
        }
    }

    private fun cancelPendingSave() {
        synchronized(jobLock) {
            pendingSaveJob?.cancel()
            pendingSaveJob = null
        }
    }

    private fun cancelHeartbeat() {
        synchronized(jobLock) {
            heartbeatJob?.cancel()
            heartbeatJob = null
        }
    }

    private fun resolveCapabilities(serverId: ServerId): SourceCapabilities? =
        capabilitiesProvider(serverId) ?: sourceRegistry?.capabilitiesFor(serverId)

    private suspend fun resolveLocalUpdatedAtEpochMs(serverId: ServerId): Long {
        val inMemory = localUpdatedAtByServer[serverId] ?: 0L
        val persisted = try {
            localQueueUpdatedAtProvider(serverId)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            0L
        }
        return maxOf(inMemory, persisted)
    }

    private suspend fun fetchRemotePlayQueue(serverId: ServerId): NormalizedRemotePlayQueue? {
        if (serverId.isPluginId) {
            val remote = sourceRegistry?.getPlayQueue(serverId)?.getOrNull() ?: return null
            return NormalizedRemotePlayQueue(
                serverId = serverId,
                entries = remote.entries,
                currentIndex = remote.currentIndex,
                currentSongId = remote.currentSongId,
                positionMs = remote.positionMs,
                changedEpochMs = remote.changedEpochMs,
                changedBy = remote.changedBy,
            )
        }
        if (!serverId.isSubsonicServerId) return null
        val client = subsonicApiClient ?: return null
        val useByIndex = RemotePlayQueueSyncPolicy.supportsPlayQueueByIndex(
            serverConfigProvider(serverId)?.capabilities,
        )
        val raw = try {
            if (useByIndex) {
                client.getPlayQueueByIndex(serverId)
            } else {
                client.getPlayQueue(serverId)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            if (useByIndex) {
                try {
                    client.getPlayQueue(serverId)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    null
                }
            } else {
                null
            }
        } ?: return null

        return NormalizedRemotePlayQueue(
            serverId = serverId,
            entries = raw.entries,
            currentIndex = raw.currentIndex,
            currentSongId = raw.currentSongId,
            positionMs = raw.positionMs,
            changedEpochMs = raw.changedEpochMs,
            changedBy = raw.changedBy,
        )
    }

    private suspend fun sendRemotePlayQueue(
        serverId: ServerId,
        window: BoundedSyncQueueWindow,
        positionMs: Long,
    ): Boolean {
        if (serverId.isPluginId) {
            val registry = sourceRegistry ?: return false
            val request = PluginSavePlayQueueRequest(
                songs = window.songs,
                currentIndex = window.currentIndex.takeIf { it >= 0 },
                currentSongId = window.currentSongId,
                positionMs = positionMs,
            )
            return registry.savePlayQueue(serverId, request).getOrDefault(false)
        }
        if (!serverId.isSubsonicServerId) return false
        val client = subsonicApiClient ?: return false
        val songIds = window.songs.map { it.id }
        val useByIndex = RemotePlayQueueSyncPolicy.supportsPlayQueueByIndex(
            serverConfigProvider(serverId)?.capabilities,
        )
        if (useByIndex) {
            client.savePlayQueueByIndex(
                serverId = serverId,
                songIds = songIds,
                currentIndex = window.currentIndex.takeIf { it >= 0 },
                positionMs = positionMs,
            )
        } else {
            client.savePlayQueue(
                serverId = serverId,
                songIds = songIds,
                currentSongId = window.currentSongId,
                positionMs = positionMs,
            )
        }
        return true
    }

    internal fun hasActiveHeartbeatForTesting(): Boolean = synchronized(jobLock) {
        heartbeatJob?.isActive == true
    }
}
