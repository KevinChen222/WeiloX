package com.amplayer.navidrome.automation.plugintest

import com.amplayer.navidrome.core.automation.plugintest.PlaybackControlSpi
import com.amplayer.navidrome.core.automation.plugintest.PluginPlaybackTestSpi
import com.amplayer.navidrome.core.automation.plugintest.ScrobbleActiveSessionSummaryDto
import com.amplayer.navidrome.core.automation.plugintest.ScrobbleAutomationRedactor
import com.amplayer.navidrome.core.automation.plugintest.ScrobbleAutomationSpi
import com.amplayer.navidrome.core.automation.plugintest.ScrobbleE2eOutcome
import com.amplayer.navidrome.core.automation.plugintest.ScrobbleE2eRequest
import com.amplayer.navidrome.core.automation.plugintest.ScrobbleFlushToolResponse
import com.amplayer.navidrome.core.automation.plugintest.ScrobbleOutboxClearToolResponse
import com.amplayer.navidrome.core.automation.plugintest.ScrobbleServerStatusDto
import com.amplayer.navidrome.core.automation.plugintest.ScrobbleStatusToolResponse
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.database.SyncMutationRepository
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlaybackSettingsRepository
import com.amplayer.navidrome.core.playback.sync.ActiveScrobbleSessionSnapshot
import com.amplayer.navidrome.core.playback.sync.ScrobbleDiagnostics
import com.amplayer.navidrome.core.playback.sync.ScrobbleFlushOutcome
import com.amplayer.navidrome.core.playback.sync.ScrobbleOutboxFlusher
import com.amplayer.navidrome.core.playback.sync.ScrobbleTracker
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginScrobblePolicy
import com.amplayer.navidrome.core.source.SourceRegistry
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.util.Optional
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Host implementation of [ScrobbleAutomationSpi] wiring redacted scrobble status inspection,
 * immediate in-process flush, outbox hygiene clear, and accelerated real playback-to-scrobble E2E.
 */
@Singleton
class AppPluginScrobbleTestSpi internal constructor(
    playbackController: PlaybackController,
    private val settingsProvider: suspend () -> PlaybackSettings,
    private val scrobbleDiagnostics: ScrobbleDiagnostics,
    private val scrobbleTracker: ScrobbleTracker,
    private val syncMutationRepository: SyncMutationRepository,
    private val scrobbleOutboxFlusher: ScrobbleOutboxFlusher,
    private val installedPluginsProvider: () -> List<InstalledPlugin>,
    private val sourceRegistryProvider: () -> SourceRegistry?,
    playbackTestSpi: PluginPlaybackTestSpi,
    streamMusicMuteGuard: TestStreamMusicMuteGuard,
    private val clock: MonotonicClock,
    pollIntervalMs: Long = AppPluginScrobbleE2eRunner.DEFAULT_POLL_INTERVAL_MS,
    postEndSettleMs: Long = AppPluginScrobbleE2eRunner.DEFAULT_POST_END_SETTLE_MS,
) : ScrobbleAutomationSpi {

    @Inject
    constructor(
        playbackController: PlaybackController,
        playbackSettingsRepository: PlaybackSettingsRepository,
        scrobbleDiagnostics: ScrobbleDiagnostics,
        scrobbleTracker: ScrobbleTracker,
        syncMutationRepository: SyncMutationRepository,
        scrobbleOutboxFlusher: ScrobbleOutboxFlusher,
        optionalPluginManager: Optional<PluginManager>,
        optionalSourceRegistry: Optional<SourceRegistry>,
        playbackTestSpi: PluginPlaybackTestSpi,
        streamMusicMuteGuard: TestStreamMusicMuteGuard,
        clock: MonotonicClock,
    ) : this(
        playbackController = playbackController,
        settingsProvider = { playbackSettingsRepository.settings.first() },
        scrobbleDiagnostics = scrobbleDiagnostics,
        scrobbleTracker = scrobbleTracker,
        syncMutationRepository = syncMutationRepository,
        scrobbleOutboxFlusher = scrobbleOutboxFlusher,
        installedPluginsProvider = { optionalPluginManager.orElse(null)?.installedPlugins?.value.orEmpty() },
        sourceRegistryProvider = { optionalSourceRegistry.orElse(null) },
        playbackTestSpi = playbackTestSpi,
        streamMusicMuteGuard = streamMusicMuteGuard,
        clock = clock,
    )

    private val e2eRunner = AppPluginScrobbleE2eRunner(
        playbackController = playbackController,
        settingsProvider = settingsProvider,
        scrobbleDiagnostics = scrobbleDiagnostics,
        scrobbleTracker = scrobbleTracker,
        syncMutationRepository = syncMutationRepository,
        scrobbleOutboxFlusher = scrobbleOutboxFlusher,
        playbackTestSpi = playbackTestSpi,
        streamMusicMuteGuard = streamMusicMuteGuard,
        clock = clock,
        pollIntervalMs = pollIntervalMs,
        postEndSettleMs = postEndSettleMs,
    )

    override suspend fun getStatus(serverIdFilter: String?): ScrobbleStatusToolResponse {
        val settings = settingsProvider()
        val servers = collectServerStatusRows(settings, serverIdFilter)
        val active = scrobbleTracker.activeSessionSnapshot().toSummaryDto()
        val filteredActive = if (serverIdFilter == null || active.serverId == serverIdFilter) {
            active
        } else {
            ScrobbleActiveSessionSummaryDto()
        }
        return ScrobbleStatusToolResponse(
            ok = true,
            requestId = "",
            globalSyncEnabled = settings.scrobbleHistorySyncEnabled,
            disabledServerCount = settings.disabledScrobbleServerIds.size,
            totalPendingCount = servers.sumOf { it.pendingQueueCount },
            totalQuarantinedCount = servers.sumOf { it.quarantinedCount },
            activeSession = filteredActive,
            servers = servers,
        )
    }

    override suspend fun flush(
        serverIdFilter: String?,
        timeoutMs: Long,
    ): ScrobbleFlushToolResponse {
        val startMono = clock.elapsedRealtimeMillis()
        val settings = settingsProvider()
        val beforeRows = collectServerStatusRows(settings, serverIdFilter)
        val targetServerIds = resolveTargetServerIds(settings, serverIdFilter)
        val pendingBefore = beforeRows.sumOf { it.pendingQueueCount }
        val deliveredBefore = beforeRows.sumOf { it.deliveredCount }
        val quarantinedBefore = beforeRows.sumOf { it.quarantinedCount }

        val outcome = withTimeoutOrNull(timeoutMs.coerceIn(500L, 60_000L)) {
            scrobbleOutboxFlusher.flush(targetServerIds)
        }
        val afterRows = collectServerStatusRows(settingsProvider(), serverIdFilter)
        val pendingAfter = afterRows.sumOf { it.pendingQueueCount }
        val deliveredAfter = afterRows.sumOf { it.deliveredCount }
        val quarantinedAfter = afterRows.sumOf { it.quarantinedCount }
        val outcomeWire = outcome?.wireName ?: "timeout"
        val flushOk = outcome == ScrobbleFlushOutcome.COMPLETE ||
            outcome == ScrobbleFlushOutcome.MORE ||
            outcome == ScrobbleFlushOutcome.NO_TARGETS

        return ScrobbleFlushToolResponse(
            ok = flushOk,
            requestId = "",
            outcome = outcomeWire,
            durationMs = (clock.elapsedRealtimeMillis() - startMono).coerceAtLeast(0L),
            pendingBefore = pendingBefore,
            pendingAfter = pendingAfter,
            deliveredDelta = (deliveredAfter - deliveredBefore).coerceAtLeast(0L),
            quarantinedDelta = (quarantinedAfter - quarantinedBefore).coerceAtLeast(0),
            servers = afterRows,
        )
    }

    override suspend fun clearOutbox(
        serverIdFilter: String?,
        includePending: Boolean,
        includeQuarantined: Boolean,
    ): ScrobbleOutboxClearToolResponse {
        val settings = settingsProvider()
        val targetIds = resolveTargetServerIds(settings, serverIdFilter)
        var clearedPending = 0
        var clearedQuarantined = 0
        val clearedServers = ArrayList<String>()
        for (serverId in targetIds) {
            var removedForServer = 0
            if (includePending) {
                val removed = runSuspendCatching { syncMutationRepository.clearPendingScrobbles(serverId) }.getOrDefault(0)
                clearedPending += removed
                removedForServer += removed
            }
            if (includeQuarantined) {
                val removed = runSuspendCatching { syncMutationRepository.clearQuarantinedScrobbles(serverId) }.getOrDefault(0)
                clearedQuarantined += removed
                removedForServer += removed
            }
            scrobbleDiagnostics.clearPause(serverId)
            if (removedForServer > 0 || serverIdFilter != null) {
                clearedServers += serverId.value
            }
        }
        val remainingPending = targetIds.sumOf { id ->
            runSuspendCatching { syncMutationRepository.countPendingScrobbles(id) }.getOrDefault(0)
        }
        val remainingQuarantined = targetIds.sumOf { id ->
            runSuspendCatching { syncMutationRepository.countQuarantinedScrobbles(id) }.getOrDefault(0)
        }
        return ScrobbleOutboxClearToolResponse(
            ok = true,
            requestId = "",
            clearedServers = clearedServers.distinct().sorted(),
            clearedPendingCount = clearedPending,
            clearedQuarantinedCount = clearedQuarantined,
            totalClearedCount = clearedPending + clearedQuarantined,
            remainingPendingCount = remainingPending,
            remainingQuarantinedCount = remainingQuarantined,
        )
    }

    override suspend fun runScrobbleE2e(request: ScrobbleE2eRequest): ScrobbleE2eOutcome =
        e2eRunner.run(request)

    private suspend fun collectServerStatusRows(
        settings: PlaybackSettings,
        serverIdFilter: String?,
    ): List<ScrobbleServerStatusDto> {
        val diagMap = scrobbleDiagnostics.allSnapshots()
        val pluginsByServerId = installedPluginsProvider().associateBy { it.serverId }
        val sourceRegistry = sourceRegistryProvider()
        val serverIds = resolveTargetServerIds(settings, serverIdFilter)
        return serverIds.map { serverId ->
            val snap = diagMap[serverId]
            val plugin = pluginsByServerId[serverId]
            val liveSource = sourceRegistry?.getSource(serverId)
            val supportsScrobble = liveSource?.capabilities?.supportsScrobble
                ?: plugin?.capabilities?.supportsScrobble
                ?: (sourceRegistry?.capabilitiesFor(serverId)?.supportsScrobble == true)
            val isAuthenticated = plugin?.let { !it.capabilities.supportsUserAuth || it.authState.loggedIn } ?: true
            val policy = liveSource?.scrobblePolicy
                ?: plugin?.scrobblePolicy
                ?: sourceRegistry?.scrobblePolicyFor(serverId)
                ?: PluginScrobblePolicy.DEFAULT
            val pending = runSuspendCatching { syncMutationRepository.countPendingScrobbles(serverId) }.getOrDefault(0)
            val quarantined = runSuspendCatching { syncMutationRepository.countQuarantinedScrobbles(serverId) }.getOrDefault(0)
            val redactedError = snap?.lastFailureCode
                ?: ScrobbleAutomationRedactor.redactOptional(snap?.lastFailureMessage)
            ScrobbleServerStatusDto(
                serverId = serverId.value,
                supportsScrobble = supportsScrobble,
                isAuthenticated = isAuthenticated,
                serverSyncEnabled = settings.isServerScrobbleSyncEnabled(serverId),
                pendingQueueCount = pending,
                quarantinedCount = quarantined,
                deliveredCount = snap?.deliveredItemsCount ?: 0L,
                queuedCount = snap?.queuedItemsCount ?: 0L,
                quarantinedItemsCount = snap?.quarantinedItemsCount ?: 0L,
                lastOutcome = snap?.lastOutcome,
                lastError = redactedError,
                lastFailureCode = snap?.lastFailureCode,
                lastFailureEpochMs = snap?.lastFailureEpochMs,
                isPausedForAuth = snap?.isPausedForAuth == true,
                isCoolingDown = snap?.isCoolingDown == true,
                policyTiming = policy.submissionTiming.wireKey,
                supportsNowPlaying = policy.supportsNowPlaying,
                minListenSec = policy.effectiveMinListenSeconds,
                minListenRatio = policy.effectiveMinListenRatio,
                maxBatchSize = policy.effectiveMaxBatchSize,
            ).redacted()
        }
    }

    private suspend fun resolveTargetServerIds(
        settings: PlaybackSettings,
        serverIdFilter: String?,
    ): List<ServerId> {
        val cleanFilter = serverIdFilter?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanFilter != null) return listOf(ServerId(cleanFilter))
        val outboxIds = runSuspendCatching { syncMutationRepository.listScrobbleOutboxServerIds() }.getOrDefault(emptyList())
        return buildSet {
            addAll(scrobbleDiagnostics.allSnapshots().keys)
            addAll(outboxIds)
            installedPluginsProvider().forEach { plugin ->
                if (plugin.isPrimarySource && plugin.capabilities.supportsScrobble) add(plugin.serverId)
            }
            sourceRegistryProvider()?.sources?.value.orEmpty().forEach { source ->
                if (source.capabilities.supportsScrobble) add(source.serverId)
            }
            settings.disabledScrobbleServerIds.forEach { raw ->
                if (raw.isNotBlank()) add(ServerId(raw))
            }
        }.sortedBy { it.value }
    }

    private fun ActiveScrobbleSessionSnapshot.toSummaryDto(): ScrobbleActiveSessionSummaryDto =
        ScrobbleActiveSessionSummaryDto(
            hasActiveSession = hasActiveSession,
            serverId = serverId?.value,
            accumulatedListenMs = accumulatedListenMs,
            thresholdMs = thresholdMs,
            submissionTriggered = submissionTriggered,
            submissionTiming = submissionTiming,
        )

    companion object {
        internal fun createForTesting(
            playbackController: PlaybackController,
            settingsProvider: suspend () -> PlaybackSettings = { PlaybackSettings() },
            scrobbleDiagnostics: ScrobbleDiagnostics = ScrobbleDiagnostics(),
            scrobbleTracker: ScrobbleTracker,
            syncMutationRepository: SyncMutationRepository,
            scrobbleOutboxFlusher: ScrobbleOutboxFlusher,
            installedPluginsProvider: () -> List<InstalledPlugin> = { emptyList() },
            sourceRegistryProvider: () -> SourceRegistry? = { null },
            playbackTestSpi: PluginPlaybackTestSpi,
            streamMusicMuteGuard: TestStreamMusicMuteGuard = TestStreamMusicMuteGuard.NoOp,
            clock: MonotonicClock = MonotonicClock { System.nanoTime() / 1_000_000L },
            pollIntervalMs: Long = 10L,
            postEndSettleMs: Long = 50L,
        ): AppPluginScrobbleTestSpi = AppPluginScrobbleTestSpi(
            playbackController = playbackController,
            settingsProvider = settingsProvider,
            scrobbleDiagnostics = scrobbleDiagnostics,
            scrobbleTracker = scrobbleTracker,
            syncMutationRepository = syncMutationRepository,
            scrobbleOutboxFlusher = scrobbleOutboxFlusher,
            installedPluginsProvider = installedPluginsProvider,
            sourceRegistryProvider = sourceRegistryProvider,
            playbackTestSpi = playbackTestSpi,
            streamMusicMuteGuard = streamMusicMuteGuard,
            clock = clock,
            pollIntervalMs = pollIntervalMs,
            postEndSettleMs = postEndSettleMs,
        )
    }
}

/**
 * Hilt DI module binding [AppPluginScrobbleTestSpi] and [AppPlaybackControlSpi] into the
 * singleton automation graph without touching `AppPluginTestSpiModule.kt`.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class AppScrobbleAndPlaybackSpiModule {

    @Binds
    @Singleton
    abstract fun bindScrobbleAutomationSpi(
        impl: AppPluginScrobbleTestSpi,
    ): ScrobbleAutomationSpi

    @Binds
    @Singleton
    abstract fun bindPlaybackControlSpi(
        impl: AppPlaybackControlSpi,
    ): PlaybackControlSpi
}
