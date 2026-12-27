package com.amplayer.navidrome.automation.diagnostics

import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsSource
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsSourceDescriptor
import com.amplayer.navidrome.core.database.SyncMutationRepository
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlaybackSettingsRepository
import com.amplayer.navidrome.core.playback.sync.ActiveScrobbleSessionSnapshot
import com.amplayer.navidrome.core.playback.sync.ScrobbleDiagnostics
import com.amplayer.navidrome.core.playback.sync.ScrobbleTracker
import com.amplayer.navidrome.core.playback.sync.ServerScrobbleDiagnosticsSnapshot
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginScrobblePolicy
import com.amplayer.navidrome.core.source.SourceRegistry
import java.util.Optional
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

@Serializable
private data class ScrobblePolicySummaryDto(
    val timing: String,
    val supportsNowPlaying: Boolean,
    val minListenSec: Int,
    val minListenRatio: Double,
    val maxBatchSize: Int,
)

@Serializable
private data class ActiveScrobbleSessionDto(
    val hasActiveSession: Boolean = false,
    val serverId: String? = null,
    val accumulatedListenMs: Long = 0L,
    val thresholdMs: Long = 0L,
    val submissionTriggered: Boolean = false,
    val submissionTiming: String? = null,
)

@Serializable
private data class ScrobbleServerDiagnosticDto(
    val serverId: String,
    val supportsScrobble: Boolean,
    val isAuthenticated: Boolean,
    val serverSyncEnabled: Boolean,
    val pendingQueueCount: Int,
    val policySummary: ScrobblePolicySummaryDto,
    val lastOutcome: String? = null,
    val lastFailureCode: String? = null,
    val isPausedForAuth: Boolean = false,
    val isCoolingDown: Boolean = false,
    val deliveredItemsCount: Long = 0L,
    val queuedItemsCount: Long = 0L,
    val quarantinedItemsCount: Long = 0L,
)

@Serializable
private data class ScrobbleDiagnosticsSnapshotDto(
    val sourceId: String,
    val schemaVersion: Int,
    val unitSummary: String,
    val supportedModes: List<String>,
    val costTier: String,
    val sensitivityLevel: String,
    val active: Boolean,
    val correlationId: String? = null,
    val globalSyncEnabled: Boolean,
    val disabledServerCount: Int,
    val activeSession: ActiveScrobbleSessionDto = ActiveScrobbleSessionDto(),
    val servers: List<ScrobbleServerDiagnosticDto> = emptyList(),
)

/**
 * Redacted L2 diagnostics source for scrobble history sync state, pending queue counts,
 * per-source capabilities/policy/outcome, and active tracking progress.
 * Gated by [DiagnosticsGate.BIT_PLAYBACK].
 */
@Singleton
class ScrobbleDiagnosticsSource internal constructor(
    private val settingsProvider: suspend () -> PlaybackSettings,
    private val snapshotsProvider: () -> Map<ServerId, ServerScrobbleDiagnosticsSnapshot>,
    private val pendingCountProvider: suspend (ServerId) -> Int,
    private val installedPluginsProvider: () -> List<InstalledPlugin> = { emptyList() },
    private val sourceRegistryProvider: () -> SourceRegistry? = { null },
    private val activeSessionProvider: () -> ActiveScrobbleSessionSnapshot = { ActiveScrobbleSessionSnapshot() },
) : DiagnosticsSource {

    @Inject
    constructor(
        playbackSettingsRepository: PlaybackSettingsRepository,
        scrobbleDiagnostics: ScrobbleDiagnostics,
        syncMutationRepository: SyncMutationRepository,
        scrobbleTracker: ScrobbleTracker,
        optionalPluginManager: Optional<PluginManager>,
        optionalSourceRegistry: Optional<SourceRegistry>,
    ) : this(
        settingsProvider = { playbackSettingsRepository.settings.first() },
        snapshotsProvider = scrobbleDiagnostics::allSnapshots,
        pendingCountProvider = { serverId ->
            runSuspendCatching { syncMutationRepository.countPendingScrobbles(serverId) }.getOrDefault(0)
        },
        installedPluginsProvider = {
            optionalPluginManager.orElse(null)?.installedPlugins?.value.orEmpty()
        },
        sourceRegistryProvider = { optionalSourceRegistry.orElse(null) },
        activeSessionProvider = scrobbleTracker::activeSessionSnapshot,
    )

    override val descriptor: DiagnosticsSourceDescriptor = DiagnosticsSourceDescriptor(
        id = SOURCE_ID,
        domain = DOMAIN,
        gateBit = DiagnosticsGate.BIT_PLAYBACK,
        summary = "Scrobble history sync toggles, installed scrobble source capabilities/policy, pending outbox counts, " +
            "redacted delivery outcomes, and active session progress " +
            "(units=$UNIT_SUMMARY, modes=${SUPPORTED_MODES.joinToString(",")}, " +
            "cost=$COST_TIER, sensitivity=$SENSITIVITY_LEVEL)",
        redactionPolicy = SENSITIVITY_LEVEL,
        schemaVersion = SCHEMA_VERSION,
    )

    override suspend fun collectSnapshotJson(
        correlationId: String?,
        maxBytes: Int,
    ): String {
        val active = DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_PLAYBACK)
        val settings = settingsProvider()
        val activeSessionDto = if (active) {
            val session = activeSessionProvider()
            ActiveScrobbleSessionDto(
                hasActiveSession = session.hasActiveSession,
                serverId = session.serverId?.value,
                accumulatedListenMs = session.accumulatedListenMs,
                thresholdMs = session.thresholdMs,
                submissionTriggered = session.submissionTriggered,
                submissionTiming = session.submissionTiming,
            )
        } else {
            ActiveScrobbleSessionDto()
        }
        val serverRows = if (active) {
            val diagMap = snapshotsProvider()
            val installedPlugins = installedPluginsProvider()
            val pluginsByServerId = installedPlugins.associateBy { it.serverId }
            val sourceRegistry = sourceRegistryProvider()
            val serverIds = buildSet {
                addAll(diagMap.keys)
                installedPlugins.forEach { plugin ->
                    if (plugin.isPrimarySource && plugin.capabilities.supportsScrobble) {
                        add(plugin.serverId)
                    }
                }
                sourceRegistry?.sources?.value.orEmpty().forEach { source ->
                    if (source.capabilities.supportsScrobble) {
                        add(source.serverId)
                    }
                }
                settings.disabledScrobbleServerIds.forEach { raw ->
                    if (raw.isNotBlank()) add(ServerId(raw))
                }
            }.sortedBy { it.value }
            serverIds.map { serverId ->
                val snap = diagMap[serverId] ?: ServerScrobbleDiagnosticsSnapshot(serverId = serverId)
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
                ScrobbleServerDiagnosticDto(
                    serverId = serverId.value,
                    supportsScrobble = supportsScrobble,
                    isAuthenticated = isAuthenticated,
                    serverSyncEnabled = settings.isServerScrobbleSyncEnabled(serverId),
                    pendingQueueCount = pendingCountProvider(serverId),
                    policySummary = ScrobblePolicySummaryDto(
                        timing = policy.submissionTiming.wireKey,
                        supportsNowPlaying = policy.supportsNowPlaying,
                        minListenSec = policy.effectiveMinListenSeconds,
                        minListenRatio = policy.effectiveMinListenRatio,
                        maxBatchSize = policy.effectiveMaxBatchSize,
                    ),
                    lastOutcome = snap.lastOutcome,
                    lastFailureCode = snap.lastFailureCode,
                    isPausedForAuth = snap.isPausedForAuth,
                    isCoolingDown = snap.isCoolingDown,
                    deliveredItemsCount = snap.deliveredItemsCount,
                    queuedItemsCount = snap.queuedItemsCount,
                    quarantinedItemsCount = snap.quarantinedItemsCount,
                )
            }
        } else {
            emptyList()
        }
        val dto = ScrobbleDiagnosticsSnapshotDto(
            sourceId = SOURCE_ID,
            schemaVersion = SCHEMA_VERSION,
            unitSummary = UNIT_SUMMARY,
            supportedModes = SUPPORTED_MODES,
            costTier = COST_TIER,
            sensitivityLevel = SENSITIVITY_LEVEL,
            active = active,
            correlationId = correlationId,
            globalSyncEnabled = settings.scrobbleHistorySyncEnabled,
            disabledServerCount = settings.disabledScrobbleServerIds.size,
            activeSession = activeSessionDto,
            servers = serverRows,
        )
        return AutomationJson.encodeToString(dto)
    }

    companion object {
        const val SOURCE_ID: String = "playback.scrobble"
        const val DOMAIN: String = "playback"
        const val SCHEMA_VERSION: Int = 1
        const val UNIT_SUMMARY: String = "count,bool,code,ms,sec,ratio"
        val SUPPORTED_MODES: List<String> = listOf("snapshot")
        const val COST_TIER: String = "low"
        const val SENSITIVITY_LEVEL: String = "redacted_no_titles_no_urls_no_pii"
    }
}
