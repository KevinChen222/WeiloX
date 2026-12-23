package com.amplayer.navidrome.core.automation.transport

import com.amplayer.navidrome.core.automation.agent.AgentMutationLedgerStore
import com.amplayer.navidrome.core.automation.agent.AgentPlaylistToolNames
import com.amplayer.navidrome.core.automation.agent.AgentToolErrorCodes
import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.automation.protocol.AutomationRequestRegistry
import com.amplayer.navidrome.core.automation.protocol.MutationStatus
import com.amplayer.navidrome.core.automation.protocol.RequestLifecycleState
import com.amplayer.navidrome.core.automation.protocol.RequestRegistrationResult
import com.amplayer.navidrome.core.automation.registry.AutomationToolRequest
import com.amplayer.navidrome.core.automation.registry.AutomationToolResult
import com.amplayer.navidrome.core.automation.registry.ToolRegistry
import com.amplayer.navidrome.core.automation.session.AdbSessionSnapshot
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleGuard
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsCorrelationContext
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Routes ADB `--method invoke` calls to [ToolRegistry] (accepting both `payloadJson` and flat
 * scalar extras) and serves local-only `/v1/result/<requestId>` fallback reads from
 * [AgentMutationLedgerStore] with zero network traffic.
 */
@Singleton
class DebugToolInvokeHandler @Inject constructor(
    private val toolRegistry: ToolRegistry,
    private val requestRegistry: AutomationRequestRegistry,
    private val lifecycleGuard: AutomationLifecycleGuard,
    private val ledgerStore: AgentMutationLedgerStore,
) {
    private val generatedRequestSeq = AtomicLong(0L)

    suspend fun handleInvoke(
        session: AdbSessionSnapshot,
        arg: String?,
        extras: Map<String, String>,
    ): DispatchResult {
        val mergedArgs = parseMergedArguments(extras) ?: return DebugProviderResponses.error(
            statusCode = DebugProviderResponses.HTTP_BAD_REQUEST,
            errorCode = AutomationErrorCodes.BAD_REQUEST,
            message = "Invalid 'payloadJson' extra; expected a JSON object",
        )
        val toolId = arg?.trim()?.takeIf { it.isNotEmpty() }
            ?: mergedArgs[PARAM_TOOL]?.trim()?.takeIf { it.isNotEmpty() }
            ?: mergedArgs[PARAM_TOOL_ID]?.trim()?.takeIf { it.isNotEmpty() }
            ?: return DebugProviderResponses.error(
                statusCode = DebugProviderResponses.HTTP_BAD_REQUEST,
                errorCode = AutomationErrorCodes.BAD_REQUEST,
                message = "Automation 'invoke' call requires a tool identifier",
            )

        val callerRequestId = mergedArgs[DebugProviderDispatcher.PARAM_REQUEST_ID]?.trim()?.takeIf { it.isNotEmpty() }
        if (callerRequestId != null) {
            val idCheck = AdbCallerGuard.validateRequestId(callerRequestId)
            if (idCheck is RequestIdValidationResult.Invalid) {
                return DebugProviderResponses.error(
                    statusCode = DebugProviderResponses.HTTP_BAD_REQUEST,
                    errorCode = idCheck.errorCode,
                    message = idCheck.reason,
                )
            }
        }
        val requestId = callerRequestId ?: "invoke-${generatedRequestSeq.incrementAndGet()}"
        val toolArgs = mergedArgs.filterKeys { key ->
            key != PARAM_TOOL && key != PARAM_TOOL_ID && key != DebugProviderDispatcher.PARAM_REQUEST_ID
        }

        val registration = requestRegistry.register(requestId, operation = "${DebugProviderDispatcher.METHOD_INVOKE}:$toolId")
        val registeredInMemory = when (registration) {
            is RequestRegistrationResult.Registered -> {
                requestRegistry.markRunning(requestId)
                true
            }
            is RequestRegistrationResult.Conflict -> {
                // Delegate idempotent write retries to the tool ledger so identical retries return
                // already_completed/unverified and divergent args return request_id_conflict.
                if (toolId !in AgentPlaylistToolNames.WRITE_TOOLS && ledgerStore.findRecord(requestId) == null) {
                    return DebugProviderResponses.error(
                        statusCode = DebugProviderResponses.HTTP_CONFLICT,
                        errorCode = AutomationErrorCodes.REQUEST_CONFLICT,
                        message = "Duplicate requestId '$requestId'",
                        requestId = requestId,
                    )
                }
                false
            }
            is RequestRegistrationResult.CapacityExceeded -> return DebugProviderResponses.error(
                statusCode = DebugProviderResponses.HTTP_TOO_MANY_REQUESTS,
                errorCode = AutomationErrorCodes.REGISTRY_FULL,
                message = "Automation request registry is full",
                requestId = requestId,
                retryable = true,
            )
        }

        val request = AutomationToolRequest(requestId = requestId, toolId = toolId, arguments = toolArgs)
        val outcome = withContext(DiagnosticsCorrelationContext(requestId)) {
            runSuspendCatching { toolRegistry.invokeTool(request, session.grantedScopes) }
        }
        return outcome.fold(
            onSuccess = { toolResult ->
                if (registeredInMemory) {
                    recordInRegistry(requestId, toolId, toolResult)
                }
                toDispatchResult(toolResult)
            },
            onFailure = { err ->
                val message = err.message ?: "Automation tool '$toolId' execution failed"
                if (registeredInMemory) {
                    requestRegistry.completeFailure(
                        requestId = requestId,
                        errorCode = AutomationErrorCodes.EXECUTION_FAILED,
                        message = message,
                        state = RequestLifecycleState.FAILED,
                    )
                }
                DebugProviderResponses.error(
                    statusCode = DebugProviderResponses.HTTP_INTERNAL_ERROR,
                    errorCode = AutomationErrorCodes.EXECUTION_FAILED,
                    message = message,
                    requestId = requestId,
                )
            },
        )
    }

    /**
     * Reads a persisted mutation record locally for `/v1/result/<requestId>` without performing any
     * upstream network call, supporting post-restart and rate-limit-cooldown inspection.
     */
    fun lookupLedgerResult(requestId: String): DispatchResult? {
        val record = ledgerStore.findRecord(requestId) ?: return null
        val dto = record.toToolResultDto()
        return DebugProviderResponses.ok(AutomationJson.encodeToString(dto))
    }

    private fun recordInRegistry(
        requestId: String,
        toolId: String,
        toolResult: AutomationToolResult,
    ) {
        if (toolResult.ok) {
            val mutationStatus = if (toolResult.mutationCommitted) {
                lifecycleGuard.recordCommittedMutation(requestId)
                MutationStatus.COMMITTED
            } else {
                MutationStatus.NONE
            }
            val targetKind = when {
                !toolResult.mutationCommitted -> null
                toolId in AgentPlaylistToolNames.WRITE_TOOLS -> "playlist"
                else -> "tool"
            }
            requestRegistry.completeSuccess(
                requestId = requestId,
                resultJson = toolResult.payloadJson,
                mutationStatus = mutationStatus,
                committedTargetKind = targetKind,
                committedSanitizedSummary = if (toolResult.mutationCommitted) toolId else null,
            )
        } else {
            if (toolResult.mutationCommitted) {
                lifecycleGuard.recordCommittedMutation(requestId)
            }
            val code = toolResult.errorCode ?: AutomationErrorCodes.EXECUTION_FAILED
            requestRegistry.completeFailure(
                requestId = requestId,
                errorCode = code,
                message = toolResult.message ?: "Automation tool '$toolId' failed",
                resultJson = toolResult.payloadJson,
            )
        }
    }

    private fun toDispatchResult(result: AutomationToolResult): DispatchResult = DispatchResult(
        ok = result.ok,
        statusCode = if (result.ok) DebugProviderResponses.HTTP_OK else mapErrorStatus(result.errorCode),
        json = result.payloadJson,
        errorCode = result.errorCode,
    )

    private fun mapErrorStatus(errorCode: String?): Int = when (errorCode) {
        AutomationErrorCodes.SESSION_INACTIVE,
        AutomationErrorCodes.SCOPE_DENIED,
        AutomationErrorCodes.SELF_ELEVATION_FORBIDDEN,
        AgentToolErrorCodes.REQUIRES_LOGIN,
        AgentToolErrorCodes.REQUIRES_VERIFICATION,
        -> DebugProviderResponses.HTTP_FORBIDDEN
        AutomationErrorCodes.NOT_FOUND,
        AgentToolErrorCodes.UNKNOWN_TRACK_REF,
        AgentToolErrorCodes.UNKNOWN_PLAYLIST_REF,
        -> DebugProviderResponses.HTTP_NOT_FOUND
        AutomationErrorCodes.REQUEST_CONFLICT,
        AgentToolErrorCodes.REQUEST_ID_CONFLICT,
        AgentToolErrorCodes.ACCOUNT_CHANGED,
        AgentToolErrorCodes.AMBIGUOUS_PLAYLIST,
        AgentToolErrorCodes.SOURCE_MISMATCH,
        AgentToolErrorCodes.PARTIAL_FAILURE,
        AgentToolErrorCodes.UNVERIFIED_MUTATION,
        -> DebugProviderResponses.HTTP_CONFLICT
        AgentToolErrorCodes.RATE_LIMITED,
        AgentToolErrorCodes.BUDGET_EXCEEDED,
        AutomationErrorCodes.REGISTRY_FULL,
        -> DebugProviderResponses.HTTP_TOO_MANY_REQUESTS
        AutomationErrorCodes.NOT_IMPLEMENTED,
        AgentToolErrorCodes.BACKEND_UNAVAILABLE,
        -> DebugProviderResponses.HTTP_NOT_IMPLEMENTED
        AutomationErrorCodes.EXECUTION_FAILED -> DebugProviderResponses.HTTP_INTERNAL_ERROR
        else -> DebugProviderResponses.HTTP_BAD_REQUEST
    }

    private fun parseMergedArguments(extras: Map<String, String>): Map<String, String>? {
        val merged = LinkedHashMap<String, String>()
        val rawPayload = extras[PARAM_PAYLOAD_JSON]?.trim()
        if (!rawPayload.isNullOrEmpty()) {
            val parsed = try {
                AutomationJson.parseToJsonElement(rawPayload)
            } catch (_: SerializationException) {
                return null
            } catch (_: IllegalArgumentException) {
                return null
            }
            if (parsed !is JsonObject) return null
            for ((key, element) in parsed) {
                when (element) {
                    is JsonNull -> Unit
                    is JsonPrimitive -> merged[key] = element.content
                    is JsonArray, is JsonObject -> merged[key] = element.toString()
                }
            }
        }
        for ((key, value) in extras) {
            if (key == PARAM_PAYLOAD_JSON) continue
            merged[key] = value
        }
        return merged
    }

    companion object {
        const val PARAM_PAYLOAD_JSON: String = "payloadJson"
        const val PARAM_TOOL: String = "tool"
        const val PARAM_TOOL_ID: String = "toolId"
    }
}
