package com.amplayer.navidrome.core.automation.diagnostics

import com.amplayer.navidrome.core.automation.navigation.UiTargetParamSpec
import com.amplayer.navidrome.core.automation.protocol.AUTOMATION_PROTOCOL_VERSION
import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.protocol.AutomationErrorResponse
import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.automation.registry.AutomationToolContributor
import com.amplayer.navidrome.core.automation.registry.AutomationToolDescriptor
import com.amplayer.navidrome.core.automation.registry.AutomationToolRequest
import com.amplayer.navidrome.core.automation.registry.AutomationToolResult
import com.amplayer.navidrome.core.automation.registry.ToolSideEffectLevel
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.spi.AutomationDiagnosticsCatalog
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsSource
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonElement

/**
 * Redacted single-source diagnostics snapshot returned directly by
 * `GET /v1/diagnostics/snapshot/<sourceId>` and the `diagnostics.snapshot` tool.
 */
@Serializable
data class DiagnosticsSnapshotResponse(
    val ok: Boolean = true,
    val protocolVersion: Int = AUTOMATION_PROTOCOL_VERSION,
    val sourceId: String,
    val domain: String,
    val gateBit: Long,
    val schemaVersion: Int,
    val redactionPolicy: String,
    val gateTransientlyEnabled: Boolean,
    val snapshot: JsonElement? = null,
    val rawSnapshot: String? = null,
)

/**
 * Outcome of reading a single [DiagnosticsSource] snapshot via [DiagnosticsSnapshotReader].
 */
sealed interface DiagnosticsSnapshotReadResult {
    data class Success(val response: DiagnosticsSnapshotResponse) : DiagnosticsSnapshotReadResult
    data class InvalidRequest(val message: String) : DiagnosticsSnapshotReadResult
    data class NotFound(val sourceId: String, val availableSources: List<String>) : DiagnosticsSnapshotReadResult
    data class Failed(val sourceId: String, val message: String) : DiagnosticsSnapshotReadResult
}

/**
 * Directly reads a redacted snapshot from a single registered [DiagnosticsSource] without
 * requiring `prepare`/`start`/ZIP session choreography.
 *
 * Transiently enables the source's [DiagnosticsGate] bit when it was not already active and
 * guarantees restoring it in `finally`, leaving pre-existing gate bits untouched.
 */
@Singleton
class DiagnosticsSnapshotReader @Inject constructor(
    private val diagnosticsCatalog: AutomationDiagnosticsCatalog,
) {
    private val gateMutex = Mutex()

    suspend fun readSnapshot(
        rawSourceId: String?,
        correlationId: String? = null,
        maxBytes: Int = DiagnosticsSource.DEFAULT_MAX_SNAPSHOT_BYTES,
    ): DiagnosticsSnapshotReadResult {
        val sourceId = rawSourceId?.trim().orEmpty()
        if (sourceId.isEmpty() || '/' in sourceId || sourceId.any(Char::isWhitespace)) {
            return DiagnosticsSnapshotReadResult.InvalidRequest(
                "Diagnostics snapshot requires a valid non-empty sourceId",
            )
        }
        val source = diagnosticsCatalog.findSource(sourceId)
            ?: return DiagnosticsSnapshotReadResult.NotFound(
                sourceId = sourceId,
                availableSources = diagnosticsCatalog.listSources().map { it.descriptor.id },
            )
        val clampedMaxBytes = maxBytes.coerceIn(MIN_SNAPSHOT_BYTES, MAX_SNAPSHOT_BYTES)
        val cleanCorrelationId = correlationId?.trim()?.takeIf { it.isNotEmpty() }

        return gateMutex.withLock {
            val gateBit = source.descriptor.gateBit
            val wasEnabled = DiagnosticsGate.isEnabled(gateBit)
            val transientlyEnabled = !wasEnabled && gateBit != DiagnosticsGate.BIT_NONE
            if (transientlyEnabled) {
                DiagnosticsGate.enable(gateBit)
            }
            val collected = try {
                runSuspendCatching {
                    source.collectSnapshotJson(
                        correlationId = cleanCorrelationId,
                        maxBytes = clampedMaxBytes,
                    )
                }
            } finally {
                if (transientlyEnabled) {
                    DiagnosticsGate.disable(gateBit)
                }
            }
            collected.fold(
                onSuccess = { raw ->
                    val parsed = runSuspendCatching { AutomationJson.parseToJsonElement(raw) }.getOrNull()
                    DiagnosticsSnapshotReadResult.Success(
                        DiagnosticsSnapshotResponse(
                            sourceId = source.descriptor.id,
                            domain = source.descriptor.domain,
                            gateBit = gateBit,
                            schemaVersion = source.descriptor.schemaVersion,
                            redactionPolicy = source.descriptor.redactionPolicy,
                            gateTransientlyEnabled = transientlyEnabled,
                            snapshot = parsed,
                            rawSnapshot = if (parsed == null) raw else null,
                        ),
                    )
                },
                onFailure = { err ->
                    DiagnosticsSnapshotReadResult.Failed(
                        sourceId = source.descriptor.id,
                        message = err.message ?: "Failed to collect diagnostics snapshot for '${source.descriptor.id}'",
                    )
                },
            )
        }
    }

    /**
     * Exposes `diagnostics.snapshot` to [com.amplayer.navidrome.core.automation.registry.ToolRegistry]
     * so ADB `invoke` and loopback MCP share identical schema, scope gating, and redaction.
     */
    fun asToolContributor(): AutomationToolContributor = object : AutomationToolContributor {
        override val descriptor: AutomationToolDescriptor = TOOL_DESCRIPTOR

        override suspend fun invoke(request: AutomationToolRequest): AutomationToolResult {
            val sourceId = request.arguments[ARG_SOURCE_ID]?.trim()?.takeIf { it.isNotEmpty() }
                ?: request.arguments[ARG_SOURCE]?.trim()?.takeIf { it.isNotEmpty() }
            val correlationId = request.arguments[ARG_CORRELATION_ID]?.trim()?.takeIf { it.isNotEmpty() }
                ?: request.requestId
            val maxBytes = request.arguments[ARG_MAX_BYTES]?.trim()?.toIntOrNull()
                ?: DiagnosticsSource.DEFAULT_MAX_SNAPSHOT_BYTES
            return when (val outcome = readSnapshot(sourceId, correlationId, maxBytes)) {
                is DiagnosticsSnapshotReadResult.Success -> AutomationToolResult(
                    ok = true,
                    payloadJson = AutomationJson.encodeToString(outcome.response),
                )
                is DiagnosticsSnapshotReadResult.InvalidRequest -> toolError(
                    request.requestId, AutomationErrorCodes.BAD_REQUEST, outcome.message,
                )
                is DiagnosticsSnapshotReadResult.NotFound -> toolError(
                    request.requestId,
                    AutomationErrorCodes.NOT_FOUND,
                    "Unknown diagnostics source '${outcome.sourceId}'",
                )
                is DiagnosticsSnapshotReadResult.Failed -> toolError(
                    request.requestId, AutomationErrorCodes.EXECUTION_FAILED, outcome.message,
                )
            }
        }
    }

    private fun toolError(
        requestId: String,
        errorCode: String,
        message: String,
    ): AutomationToolResult = AutomationToolResult(
        ok = false,
        payloadJson = AutomationJson.encodeToString(
            AutomationErrorResponse(
                errorCode = errorCode,
                message = message,
                requestId = requestId,
            ),
        ),
        errorCode = errorCode,
        message = message,
    )

    companion object {
        const val TOOL_ID: String = "diagnostics.snapshot"
        const val ARG_SOURCE_ID: String = "sourceId"
        const val ARG_SOURCE: String = "source"
        const val ARG_CORRELATION_ID: String = "correlationId"
        const val ARG_MAX_BYTES: String = "maxBytes"
        const val MIN_SNAPSHOT_BYTES: Int = 1_024
        const val MAX_SNAPSHOT_BYTES: Int = 256 * 1_024

        val TOOL_DESCRIPTOR: AutomationToolDescriptor = AutomationToolDescriptor(
            id = TOOL_ID,
            description = "Read a redacted single-source diagnostics snapshot directly without prepare/start/ZIP capture",
            parametersSchema = listOf(
                UiTargetParamSpec(
                    name = ARG_SOURCE_ID,
                    type = "string",
                    required = true,
                    description = "Registered diagnostics source ID (e.g. playback.scrobble, playback.drm_cache, plugin.http_cache)",
                ),
                UiTargetParamSpec(
                    name = ARG_CORRELATION_ID,
                    type = "string",
                    required = false,
                    description = "Optional correlation ID forwarded to the diagnostics source",
                ),
                UiTargetParamSpec(
                    name = ARG_MAX_BYTES,
                    type = "int",
                    required = false,
                    description = "Optional maximum snapshot byte budget (1024..262144)",
                    min = MIN_SNAPSHOT_BYTES.toDouble(),
                    max = MAX_SNAPSHOT_BYTES.toDouble(),
                ),
            ),
            requiredScopes = listOf(AdbAutomationScope.DIAGNOSTICS.wireName),
            sideEffectLevel = ToolSideEffectLevel.READ_ONLY.wireName,
        )
    }
}
