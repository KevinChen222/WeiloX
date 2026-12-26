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
import com.amplayer.navidrome.core.playback.sync.ScrobbleDiagnostics
import com.amplayer.navidrome.core.playback.sync.ServerScrobbleDiagnosticsSnapshot
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

@Serializable
private data class ScrobbleServerDiagnosticDto(
    val serverId: String,
    val serverSyncEnabled: Boolean,
    val pendingQueueCount: Int,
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
    val servers: List<ScrobbleServerDiagnosticDto> = emptyList(),
)

/**
 * Redacted L2 diagnostics source for scrobble history sync state, pending queue counts,
 * and per-server delivery failure / cooldown state. Gated by [DiagnosticsGate.BIT_PLAYBACK].
 */
@Singleton
class ScrobbleDiagnosticsSource internal constructor(
    private val settingsProvider: suspend () -> PlaybackSettings,
    private val snapshotsProvider: () -> Map<ServerId, ServerScrobbleDiagnosticsSnapshot>,
    private val pendingCountProvider: suspend (ServerId) -> Int,
) : DiagnosticsSource {

    @Inject
    constructor(
        playbackSettingsRepository: PlaybackSettingsRepository,
        scrobbleDiagnostics: ScrobbleDiagnostics,
        syncMutationRepository: SyncMutationRepository,
    ) : this(
        settingsProvider = { playbackSettingsRepository.settings.first() },
        snapshotsProvider = scrobbleDiagnostics::allSnapshots,
        pendingCountProvider = { serverId ->
            runSuspendCatching { syncMutationRepository.countPendingScrobbles(serverId) }.getOrDefault(0)
        },
    )

    override val descriptor: DiagnosticsSourceDescriptor = DiagnosticsSourceDescriptor(
        id = SOURCE_ID,
        domain = DOMAIN,
        gateBit = DiagnosticsGate.BIT_PLAYBACK,
        summary = "Scrobble history sync toggles, pending outbox counts, and redacted per-server auth/rate-limit delivery state " +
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
        val serverRows = if (active) {
            val diagMap = snapshotsProvider()
            val serverIds = buildSet {
                addAll(diagMap.keys)
                settings.disabledScrobbleServerIds.forEach { raw ->
                    if (raw.isNotBlank()) add(ServerId(raw))
                }
            }.sortedBy { it.value }
            serverIds.map { serverId ->
                val snap = diagMap[serverId] ?: ServerScrobbleDiagnosticsSnapshot(serverId = serverId)
                ScrobbleServerDiagnosticDto(
                    serverId = serverId.value,
                    serverSyncEnabled = settings.isServerScrobbleSyncEnabled(serverId),
                    pendingQueueCount = pendingCountProvider(serverId),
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
            servers = serverRows,
        )
        return AutomationJson.encodeToString(dto)
    }

    companion object {
        const val SOURCE_ID: String = "playback.scrobble"
        const val DOMAIN: String = "playback"
        const val SCHEMA_VERSION: Int = 1
        const val UNIT_SUMMARY: String = "count,bool,code"
        val SUPPORTED_MODES: List<String> = listOf("snapshot")
        const val COST_TIER: String = "low"
        const val SENSITIVITY_LEVEL: String = "redacted_no_titles_no_urls_no_pii"
    }
}
