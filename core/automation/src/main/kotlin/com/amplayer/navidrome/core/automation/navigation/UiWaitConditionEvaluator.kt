package com.amplayer.navidrome.core.automation.navigation

import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsSnapshotReadResult
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsSnapshotReader
import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.automation.spi.AutomationHostStateProvider
import com.amplayer.navidrome.core.automation.spi.UiAutomationHostBridge
import com.amplayer.navidrome.core.automation.spi.UiHostSnapshot
import com.amplayer.navidrome.core.automation.spi.UiTargetInspection
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * Redacted playback and diagnostics metrics resolved for `wait` and `assert` conditions without
 * coupling `:core:automation` to Media3, Room, or Compose.
 */
internal data class UiWaitStateContext(
    val playbackState: String? = null,
    val positionMs: Long? = null,
    val scrobbleDelivered: Long? = null,
    val scrobblePending: Long? = null,
    val drmPrewarmHits: Long? = null,
    val scrobbleUnavailableReason: String? = null,
    val drmCacheUnavailableReason: String? = null,
)

/**
 * Resolves playback state (via [AutomationHostStateProvider]) and redacted diagnostics counters
 * (via [DiagnosticsSnapshotReader]) for `wait` / `assert` conditions.
 */
internal object UiWaitConditionEvaluator {

    const val COND_PLAYBACK_STATE: String = "playback_state"
    const val COND_POSITION_GTE_MS: String = "position_gte_ms"
    const val COND_SCROBBLE_DELIVERED_GTE: String = "scrobble_delivered_gte"
    const val COND_SCROBBLE_PENDING_EQ: String = "scrobble_pending_eq"
    const val COND_DRM_PREWARM_HITS_GTE: String = "drm_prewarm_hits_gte"

    const val SOURCE_PLAYBACK_SCROBBLE: String = "playback.scrobble"
    const val SOURCE_PLAYBACK_DRM_CACHE: String = "playback.drm_cache"

    private val PLAYBACK_STATE_CONDITIONS: Set<String> = setOf(
        COND_PLAYBACK_STATE,
        COND_POSITION_GTE_MS,
    )

    private val SCROBBLE_CONDITIONS: Set<String> = setOf(
        COND_SCROBBLE_DELIVERED_GTE,
        COND_SCROBBLE_PENDING_EQ,
    )

    private val DIAGNOSTICS_CONDITIONS: Set<String> = SCROBBLE_CONDITIONS + COND_DRM_PREWARM_HITS_GTE

    private val ALL_STATE_AND_DIAG_CONDITIONS: Set<String> =
        PLAYBACK_STATE_CONDITIONS + DIAGNOSTICS_CONDITIONS

    fun normalizeCondition(raw: String): String = raw.trim().lowercase(Locale.ROOT)

    fun isPlaybackOrDiagnosticsCondition(condition: String): Boolean =
        normalizeCondition(condition) in ALL_STATE_AND_DIAG_CONDITIONS

    fun requiresDiagnosticsScope(condition: String): Boolean =
        normalizeCondition(condition) in DIAGNOSTICS_CONDITIONS

    fun hasOnlyPlaybackOrDiagnosticsAssertions(extras: Map<String, String>): Boolean {
        val assertionKeys = extras.keys.filterNot { it in UiAutomationSupport.NON_ASSERTION_KEYS }
        return assertionKeys.isNotEmpty() && assertionKeys.all { normalizeCondition(it) in ALL_STATE_AND_DIAG_CONDITIONS }
    }

    suspend fun executeWaitFor(
        targetId: String?,
        extras: Map<String, String>,
        hostBridge: UiAutomationHostBridge?,
        clock: MonotonicClock,
        sessionManager: AdbAutomationSessionManager,
        hostStateProvider: AutomationHostStateProvider,
        snapshotReader: DiagnosticsSnapshotReader,
    ): UiWaitResponse {
        val condition = extras["condition"]?.trim()?.takeIf { it.isNotEmpty() } ?: "visible"
        val stateOrDiag = isPlaybackOrDiagnosticsCondition(condition)
        if (!stateOrDiag && hostBridge == null) {
            return UiWaitResponse(ok = false, condition = condition, met = false, targetId = targetId, errorCode = UiNavErrorCodes.BRIDGE_UNAVAILABLE)
        }
        if (requiresDiagnosticsScope(condition) && !sessionManager.hasScope(AdbAutomationScope.DIAGNOSTICS)) {
            return UiWaitResponse(ok = false, condition = condition, met = false, targetId = targetId, errorCode = AutomationErrorCodes.SCOPE_DENIED)
        }
        val timeoutMs = extras["timeoutMs"]?.trim()?.toLongOrNull()?.coerceIn(0L, UiAutomationEngine.MAX_WAIT_TIMEOUT_MS)
            ?: UiAutomationEngine.DEFAULT_WAIT_TIMEOUT_MS
        val pollMs = extras["pollIntervalMs"]?.trim()?.toLongOrNull()?.coerceIn(10L, UiAutomationEngine.MAX_POLL_INTERVAL_MS)
            ?: UiAutomationEngine.DEFAULT_POLL_INTERVAL_MS
        val startMs = clock.elapsedRealtimeMillis()

        var lastEval = WaitEval(met = false, expected = condition, actual = "pending")
        while (true) {
            if (!sessionManager.isSessionActive()) {
                return UiWaitResponse(
                    ok = false, condition = condition, met = false, targetId = targetId,
                    expected = lastEval.expected, actual = lastEval.actual,
                    waitedMs = (clock.elapsedRealtimeMillis() - startMs).coerceAtLeast(0L),
                    errorCode = AutomationErrorCodes.SESSION_INACTIVE,
                )
            }
            val snapshot = hostBridge?.currentSnapshot() ?: UiHostSnapshot()
            val inspection = if (!stateOrDiag && hostBridge != null && !targetId.isNullOrBlank()) {
                runSuspendCatching { hostBridge.inspectTarget(targetId, extras) }.getOrNull()
            } else {
                null
            }
            val stateContext = resolveForWait(condition, extras, sessionManager, hostStateProvider, snapshotReader)
            lastEval = UiAutomationSupport.evaluateWaitCondition(condition, targetId, extras, snapshot, inspection, stateContext)
            val waited = (clock.elapsedRealtimeMillis() - startMs).coerceAtLeast(0L)
            if (lastEval.met) {
                return UiWaitResponse(true, condition = condition, met = true, targetId = targetId, expected = lastEval.expected, actual = lastEval.actual, waitedMs = waited)
            }
            if (waited >= timeoutMs) {
                return UiWaitResponse(false, condition = condition, met = false, targetId = targetId, expected = lastEval.expected, actual = lastEval.actual, waitedMs = waited, errorCode = UiNavErrorCodes.TIMEOUT)
            }
            delay(pollMs)
        }
    }

    suspend fun executeAssertTarget(
        targetId: String,
        extras: Map<String, String>,
        hostBridge: UiAutomationHostBridge?,
        sessionManager: AdbAutomationSessionManager,
        hostStateProvider: AutomationHostStateProvider,
        snapshotReader: DiagnosticsSnapshotReader,
    ): UiAssertResponse {
        val stateOnly = hasOnlyPlaybackOrDiagnosticsAssertions(extras)
        if (!stateOnly && hostBridge == null) {
            return UiAssertResponse(
                ok = false, okAssertion = false, targetId = targetId,
                checks = listOf(UiAssertCheck("bridge", "available", "unavailable", passed = false)),
            )
        }
        val snapshot = hostBridge?.currentSnapshot() ?: UiHostSnapshot()
        val inspection = if (stateOnly || hostBridge == null) {
            UiTargetInspection(found = false)
        } else {
            runSuspendCatching { hostBridge.inspectTarget(targetId, extras) }.getOrElse { UiTargetInspection(found = false) }
        }
        val stateContext = resolveForAssert(extras, sessionManager, hostStateProvider, snapshotReader)
        val checks = UiAutomationSupport.evaluateAssertions(extras, snapshot, inspection, stateContext)
        val passed = checks.isNotEmpty() && checks.all { it.passed }
        return UiAssertResponse(ok = passed, okAssertion = passed, targetId = targetId, checks = checks)
    }

    suspend fun resolveForWait(
        condition: String,
        extras: Map<String, String>,
        sessionManager: AdbAutomationSessionManager,
        hostStateProvider: AutomationHostStateProvider,
        snapshotReader: DiagnosticsSnapshotReader,
    ): UiWaitStateContext {
        val normalized = normalizeCondition(condition)
        return resolveForKeys(
            keys = setOf(normalized),
            extras = extras,
            sessionManager = sessionManager,
            hostStateProvider = hostStateProvider,
            snapshotReader = snapshotReader,
        )
    }

    suspend fun resolveForAssert(
        extras: Map<String, String>,
        sessionManager: AdbAutomationSessionManager,
        hostStateProvider: AutomationHostStateProvider,
        snapshotReader: DiagnosticsSnapshotReader,
    ): UiWaitStateContext {
        val normalizedKeys = extras.keys.mapTo(HashSet()) { normalizeCondition(it) }
        return resolveForKeys(
            keys = normalizedKeys,
            extras = extras,
            sessionManager = sessionManager,
            hostStateProvider = hostStateProvider,
            snapshotReader = snapshotReader,
        )
    }

    private suspend fun resolveForKeys(
        keys: Set<String>,
        extras: Map<String, String>,
        sessionManager: AdbAutomationSessionManager,
        hostStateProvider: AutomationHostStateProvider,
        snapshotReader: DiagnosticsSnapshotReader,
    ): UiWaitStateContext {
        val needsPlayback = keys.any { it in PLAYBACK_STATE_CONDITIONS }
        val needsScrobble = keys.any { it in SCROBBLE_CONDITIONS }
        val needsDrm = COND_DRM_PREWARM_HITS_GTE in keys
        if (!needsPlayback && !needsScrobble && !needsDrm) return UiWaitStateContext()

        val hostState = if (needsPlayback) hostStateProvider.currentHostState() else null
        var scrobbleDelivered: Long? = null
        var scrobblePending: Long? = null
        var scrobbleUnavailable: String? = null
        var drmPrewarmHits: Long? = null
        var drmUnavailable: String? = null

        val hasDiagnosticsScope = sessionManager.hasScope(AdbAutomationScope.DIAGNOSTICS)
        if (needsScrobble) {
            if (!hasDiagnosticsScope) {
                scrobbleUnavailable = "scope_denied"
            } else {
                when (val outcome = snapshotReader.readSnapshot(SOURCE_PLAYBACK_SCROBBLE, correlationId = extras["requestId"])) {
                    is DiagnosticsSnapshotReadResult.Success -> {
                        val root = outcome.response.snapshot as? JsonObject
                        if (root == null) {
                            scrobbleUnavailable = "invalid_snapshot"
                        } else {
                            val serverFilter = resolveServerFilter(extras)
                            val counts = extractScrobbleCounts(root, serverFilter)
                            scrobbleDelivered = counts.first
                            scrobblePending = counts.second
                        }
                    }
                    is DiagnosticsSnapshotReadResult.NotFound -> scrobbleUnavailable = "source_unavailable"
                    is DiagnosticsSnapshotReadResult.InvalidRequest -> scrobbleUnavailable = "invalid_request"
                    is DiagnosticsSnapshotReadResult.Failed -> scrobbleUnavailable = "snapshot_failed"
                }
            }
        }
        if (needsDrm) {
            if (!hasDiagnosticsScope) {
                drmUnavailable = "scope_denied"
            } else {
                when (val outcome = snapshotReader.readSnapshot(SOURCE_PLAYBACK_DRM_CACHE, correlationId = extras["requestId"])) {
                    is DiagnosticsSnapshotReadResult.Success -> {
                        val root = outcome.response.snapshot as? JsonObject
                        val prewarmHits = (root?.get("prewarmHitCount") as? JsonPrimitive)?.longOrNull
                        if (prewarmHits != null) {
                            drmPrewarmHits = prewarmHits
                        } else {
                            drmUnavailable = "invalid_snapshot"
                        }
                    }
                    is DiagnosticsSnapshotReadResult.NotFound -> drmUnavailable = "source_unavailable"
                    is DiagnosticsSnapshotReadResult.InvalidRequest -> drmUnavailable = "invalid_request"
                    is DiagnosticsSnapshotReadResult.Failed -> drmUnavailable = "snapshot_failed"
                }
            }
        }

        return UiWaitStateContext(
            playbackState = hostState?.playbackState,
            positionMs = hostState?.details?.positionMs,
            scrobbleDelivered = scrobbleDelivered,
            scrobblePending = scrobblePending,
            drmPrewarmHits = drmPrewarmHits,
            scrobbleUnavailableReason = scrobbleUnavailable,
            drmCacheUnavailableReason = drmUnavailable,
        )
    }

    private fun resolveServerFilter(extras: Map<String, String>): String? =
        extras["serverId"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: extras["pluginId"]?.trim()?.takeIf { it.isNotEmpty() }

    internal fun extractScrobbleCounts(root: JsonObject, serverFilter: String?): Pair<Long, Long> {
        val servers = root["servers"] as? JsonArray ?: return 0L to 0L
        val cleanFilter = serverFilter?.trim()?.takeIf { it.isNotEmpty() }
        val normalizedFilter = cleanFilter?.removePrefix("plugin:")
        var deliveredSum = 0L
        var pendingSum = 0L
        for (element in servers) {
            val row = element as? JsonObject ?: continue
            val rowServerId = (row["serverId"] as? JsonPrimitive)?.content?.trim().orEmpty()
            if (cleanFilter != null) {
                val matches = rowServerId == cleanFilter ||
                    rowServerId.removePrefix("plugin:") == normalizedFilter
                if (!matches) continue
            }
            deliveredSum += (row["deliveredItemsCount"] as? JsonPrimitive)?.longOrNull ?: 0L
            pendingSum += (row["pendingQueueCount"] as? JsonPrimitive)?.longOrNull ?: 0L
        }
        return deliveredSum to pendingSum
    }
}
