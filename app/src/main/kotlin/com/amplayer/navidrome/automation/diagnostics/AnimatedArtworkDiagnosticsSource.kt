package com.amplayer.navidrome.automation.diagnostics

import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsSource
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsSourceDescriptor
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkDiagnosticsBridge
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkDiagnosticsSnapshot
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkOwner
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkPlaybackPhase
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

@Serializable
private data class AnimatedArtworkDiagnosticEventDto(
    val timestampMs: Long,
    val event: String,
    val owner: String,
    val phase: String,
    val activeDecoders: Int,
    val reason: String? = null,
)

@Serializable
private data class AnimatedArtworkDiagnosticsSnapshotDto(
    val sourceId: String,
    val schemaVersion: Int,
    val unitSummary: String,
    val supportedModes: List<String>,
    val costTier: String,
    val sensitivityLevel: String,
    val active: Boolean,
    val correlationId: String? = null,
    val owner: String,
    val state: String,
    val activeDecoders: Int,
    val firstFrameRendered: Boolean,
    val cacheHit: Boolean = false,
    val visualDynamicActive: Boolean = false,
    val lastPauseReason: String? = null,
    val totalHandoffs: Int,
    val totalErrors: Int,
    val recentEvents: List<AnimatedArtworkDiagnosticEventDto> = emptyList(),
)

/**
 * Redacted L2 diagnostics source for animated album artwork decoding and handoff lifecycle.
 * Gated by [DiagnosticsGate.BIT_ARTWORK_COVER]; zero overhead when gate bit is off, and never
 * logs raw video URLs, local filesystem paths, credentials, or album titles.
 */
@Singleton
class AnimatedArtworkDiagnosticsSource internal constructor(
    private val snapshotProvider: () -> AnimatedArtworkDiagnosticsSnapshot,
) : DiagnosticsSource {

    @Inject
    constructor() : this(snapshotProvider = AnimatedArtworkDiagnosticsBridge::snapshot)

    override val descriptor: DiagnosticsSourceDescriptor = DiagnosticsSourceDescriptor(
        id = SOURCE_ID,
        domain = DOMAIN,
        gateBit = DiagnosticsGate.BIT_ARTWORK_COVER,
        summary = "Animated album artwork active owner, transition phase, decoder count (<= 1), and redacted pause/error events " +
            "(units=$UNIT_SUMMARY, modes=${SUPPORTED_MODES.joinToString(",")}, " +
            "cost=$COST_TIER, sensitivity=$SENSITIVITY_LEVEL)",
        redactionPolicy = SENSITIVITY_LEVEL,
        schemaVersion = SCHEMA_VERSION,
    )

    override suspend fun collectSnapshotJson(
        correlationId: String?,
        maxBytes: Int,
    ): String {
        val active = DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_ARTWORK_COVER)
        val snap = if (active) {
            snapshotProvider()
        } else {
            AnimatedArtworkDiagnosticsSnapshot(
                owner = AnimatedArtworkOwner.NONE,
                phase = AnimatedArtworkPlaybackPhase.IDLE,
                activeDecoders = 0,
                firstFrameRendered = false,
                lastPauseReason = null,
                totalHandoffs = 0,
                totalErrors = 0,
                recentEvents = emptyList(),
            )
        }
        val dto = AnimatedArtworkDiagnosticsSnapshotDto(
            sourceId = SOURCE_ID,
            schemaVersion = SCHEMA_VERSION,
            unitSummary = UNIT_SUMMARY,
            supportedModes = SUPPORTED_MODES,
            costTier = COST_TIER,
            sensitivityLevel = SENSITIVITY_LEVEL,
            active = active,
            correlationId = correlationId,
            owner = snap.owner.wireKey,
            state = snap.phase.wireKey,
            activeDecoders = snap.activeDecoders.coerceIn(0, 1),
            firstFrameRendered = snap.firstFrameRendered,
            cacheHit = snap.cacheHit,
            visualDynamicActive = snap.visualDynamicActive,
            lastPauseReason = AnimatedArtworkDiagnosticsBridge.sanitizeReason(snap.lastPauseReason),
            totalHandoffs = snap.totalHandoffs,
            totalErrors = snap.totalErrors,
            recentEvents = snap.recentEvents.map { ev ->
                AnimatedArtworkDiagnosticEventDto(
                    timestampMs = ev.timestampMs,
                    event = ev.event,
                    owner = ev.owner,
                    phase = ev.phase,
                    activeDecoders = ev.activeDecoders.coerceIn(0, 1),
                    reason = AnimatedArtworkDiagnosticsBridge.sanitizeReason(ev.reason),
                )
            },
        )
        return AutomationJson.encodeToString(dto)
    }

    companion object {
        const val SOURCE_ID: String = "artwork.animated"
        const val DOMAIN: String = "artwork"
        const val SCHEMA_VERSION: Int = 1
        const val UNIT_SUMMARY: String = "count,bool,enum"
        val SUPPORTED_MODES: List<String> = listOf("snapshot")
        const val COST_TIER: String = "low"
        const val SENSITIVITY_LEVEL: String = "redacted_no_urls_no_paths_no_pii"
    }
}
