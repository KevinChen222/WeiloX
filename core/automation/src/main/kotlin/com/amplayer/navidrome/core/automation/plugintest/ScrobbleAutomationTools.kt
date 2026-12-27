package com.amplayer.navidrome.core.automation.plugintest

import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.protocol.AutomationErrorResponse
import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.automation.registry.AutomationToolRequest
import com.amplayer.navidrome.core.automation.registry.AutomationToolResult
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AdbPreAuthSessionController
import com.amplayer.navidrome.core.automation.session.SelfElevationGuard
import com.amplayer.navidrome.core.automation.transport.AdbCallerGuard
import com.amplayer.navidrome.core.automation.transport.RequestIdValidationResult
import java.util.Optional
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.encodeToString

object ScrobbleAutomationToolNames {
    const val SCROBBLE_STATUS: String = "scrobble.status"
    const val SCROBBLE_FLUSH: String = "scrobble.flush"
    const val SCROBBLE_OUTBOX_CLEAR: String = "scrobble.outbox.clear"
    const val RUNTIME_PLAYBACK_SCROBBLE_E2E: String = "runtime.playback.scrobble_e2e"

    val ALL: Set<String> = linkedSetOf(
        SCROBBLE_STATUS,
        SCROBBLE_FLUSH,
        SCROBBLE_OUTBOX_CLEAR,
        RUNTIME_PLAYBACK_SCROBBLE_E2E,
    )
}

/**
 * Host-audited dispatcher for `scrobble.status`, `scrobble.flush`, `scrobble.outbox.clear`, and
 * `runtime.playback.scrobble_e2e`, shared identically across ADB `invoke` and loopback MCP.
 */
@Singleton
class ScrobbleAutomationToolDispatcher private constructor(
    private val sessionManager: AdbAutomationSessionManager,
    private val preAuthController: AdbPreAuthSessionController?,
    private val entityRefCache: PluginTestEntityRefCache,
    private val runtimeSpi: PluginTestRuntimeSpi?,
    private val scrobbleSpi: ScrobbleAutomationSpi?,
) {
    @Inject
    constructor(
        sessionManager: AdbAutomationSessionManager,
        preAuthController: AdbPreAuthSessionController,
        entityRefCache: PluginTestEntityRefCache,
        optionalRuntimeSpi: Optional<PluginTestRuntimeSpi>,
        optionalScrobbleSpi: Optional<ScrobbleAutomationSpi>,
    ) : this(
        sessionManager = sessionManager,
        preAuthController = preAuthController,
        entityRefCache = entityRefCache,
        runtimeSpi = optionalRuntimeSpi.orElse(null),
        scrobbleSpi = optionalScrobbleSpi.orElse(null),
    )

    suspend fun invoke(request: AutomationToolRequest): AutomationToolResult {
        val tool = request.toolId.trim()
        val idCheck = AdbCallerGuard.validateRequestId(request.requestId)
        if (idCheck is RequestIdValidationResult.Invalid) {
            return errorResult(request.requestId, idCheck.errorCode, idCheck.reason)
        }
        val reqId = (idCheck as RequestIdValidationResult.Valid).requestId
        val session = sessionManager.currentSnapshot()
        if (!session.isActive) {
            return errorResult(reqId, AutomationErrorCodes.SESSION_INACTIVE, "ADB automation session is inactive or expired")
        }
        val elevation = SelfElevationGuard.checkAction(action = tool, target = tool, arguments = request.arguments)
        if (!elevation.allowed) {
            return errorResult(
                reqId,
                elevation.errorCode ?: AutomationErrorCodes.SELF_ELEVATION_FORBIDDEN,
                elevation.reason ?: "Tool invocation violates self-elevation boundary",
            )
        }

        return when (tool) {
            ScrobbleAutomationToolNames.SCROBBLE_STATUS -> {
                if (AdbAutomationScope.PLUGIN_TEST_READ !in session.grantedScopes) {
                    return scopeDenied(reqId, AdbAutomationScope.PLUGIN_TEST_READ)
                }
                handleStatus(reqId, request.arguments)
            }
            ScrobbleAutomationToolNames.SCROBBLE_FLUSH -> {
                if (AdbAutomationScope.PLUGIN_TEST_PLAYBACK !in session.grantedScopes) {
                    return scopeDenied(reqId, AdbAutomationScope.PLUGIN_TEST_PLAYBACK)
                }
                handleFlush(reqId, request.arguments)
            }
            ScrobbleAutomationToolNames.SCROBBLE_OUTBOX_CLEAR -> {
                if (AdbAutomationScope.PLUGIN_TEST_PLAYBACK !in session.grantedScopes) {
                    return scopeDenied(reqId, AdbAutomationScope.PLUGIN_TEST_PLAYBACK)
                }
                handleOutboxClear(reqId, request.arguments)
            }
            ScrobbleAutomationToolNames.RUNTIME_PLAYBACK_SCROBBLE_E2E -> {
                if (AdbAutomationScope.PLUGIN_TEST_READ !in session.grantedScopes) {
                    return scopeDenied(reqId, AdbAutomationScope.PLUGIN_TEST_READ)
                }
                if (AdbAutomationScope.PLUGIN_TEST_PLAYBACK !in session.grantedScopes) {
                    return scopeDenied(reqId, AdbAutomationScope.PLUGIN_TEST_PLAYBACK)
                }
                handleScrobbleE2e(reqId, request.arguments)
            }
            else -> errorResult(reqId, AutomationErrorCodes.NOT_FOUND, "Unknown scrobble automation tool '$tool'")
        }
    }

    private suspend fun handleStatus(requestId: String, args: Map<String, String>): AutomationToolResult {
        val spi = scrobbleSpi ?: return spiUnavailable(requestId)
        val filterServerId = resolveOptionalServerId(args)
        val filterPluginId = extractPluginId(args, filterServerId)
        if (filterPluginId != null && preAuthController != null && !preAuthController.isPluginTestReadAuthorized(filterPluginId)) {
            return errorResult(
                requestId,
                AutomationErrorCodes.SCOPE_DENIED,
                "Plugin '$filterPluginId' is outside pre-authorized plugin test bounds",
            )
        }
        val raw = spi.getStatus(serverIdFilter = filterServerId)
        val filteredServers = raw.servers
            .filter { row ->
                val pid = row.serverId.removePrefix(PLUGIN_SERVER_PREFIX).takeIf { row.serverId.startsWith(PLUGIN_SERVER_PREFIX) }
                pid == null || preAuthController == null || preAuthController.isPluginTestReadAuthorized(pid)
            }
            .map { it.redacted() }
        val activeSession = raw.activeSession.let { active ->
            val pid = active.serverId?.takeIf { it.startsWith(PLUGIN_SERVER_PREFIX) }?.removePrefix(PLUGIN_SERVER_PREFIX)
            if (pid != null && preAuthController != null && !preAuthController.isPluginTestReadAuthorized(pid)) {
                ScrobbleActiveSessionSummaryDto()
            } else {
                active
            }
        }
        val sanitized = raw.copy(
            requestId = requestId,
            totalPendingCount = filteredServers.sumOf { it.pendingQueueCount },
            totalQuarantinedCount = filteredServers.sumOf { it.quarantinedCount },
            activeSession = activeSession,
            servers = filteredServers,
        )
        return okResult(AutomationJson.encodeToString(sanitized))
    }

    private suspend fun handleFlush(requestId: String, args: Map<String, String>): AutomationToolResult {
        val spi = scrobbleSpi ?: return spiUnavailable(requestId)
        val filterServerId = resolveOptionalServerId(args)
        val timeoutMs = args[ARG_TIMEOUT_MS]?.trim()?.toLongOrNull()
            ?.coerceIn(500L, 60_000L)
            ?: ScrobbleAutomationSpi.DEFAULT_FLUSH_TIMEOUT_MS
        val raw = spi.flush(serverIdFilter = filterServerId, timeoutMs = timeoutMs)
        val sanitized = raw.copy(
            requestId = requestId,
            servers = raw.servers.map { it.redacted() },
        )
        return AutomationToolResult(
            ok = sanitized.ok,
            payloadJson = AutomationJson.encodeToString(sanitized),
            errorCode = if (sanitized.ok) null else AutomationErrorCodes.EXECUTION_FAILED,
            message = if (sanitized.ok) null else "Scrobble flush finished with outcome '${sanitized.outcome}'",
            mutationCommitted = sanitized.deliveredDelta > 0L,
        )
    }

    private suspend fun handleOutboxClear(requestId: String, args: Map<String, String>): AutomationToolResult {
        val spi = scrobbleSpi ?: return spiUnavailable(requestId)
        val filterServerId = resolveOptionalServerId(args)?.takeUnless { it == "*" }
        val includePending = !args[ARG_INCLUDE_PENDING].equals("false", ignoreCase = true)
        val includeQuarantined = !args[ARG_INCLUDE_QUARANTINED].equals("false", ignoreCase = true)
        if (!includePending && !includeQuarantined) {
            return errorResult(
                requestId,
                AutomationErrorCodes.BAD_REQUEST,
                "At least one of 'includePending' or 'includeQuarantined' must be true",
            )
        }
        val result = spi.clearOutbox(
            serverIdFilter = filterServerId,
            includePending = includePending,
            includeQuarantined = includeQuarantined,
        ).copy(requestId = requestId)
        return AutomationToolResult(
            ok = result.ok,
            payloadJson = AutomationJson.encodeToString(result),
            mutationCommitted = result.totalClearedCount > 0,
        )
    }

    private suspend fun handleScrobbleE2e(requestId: String, args: Map<String, String>): AutomationToolResult {
        val spi = scrobbleSpi ?: return spiUnavailable(requestId)
        val finishMode = args[ARG_FINISH_MODE]?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
            ScrobbleE2eFinishMode.fromWireName(raw)
                ?: return errorResult(
                    requestId,
                    AutomationErrorCodes.BAD_REQUEST,
                    "Unsupported finishMode '$raw'; expected natural, skip, stop, or none",
                )
        } ?: ScrobbleE2eFinishMode.NATURAL

        val pluginId = args[ARG_PLUGIN_ID]?.trim()?.takeIf { it.isNotEmpty() }
        val serverId = resolveOptionalServerId(args)
        val songId = args[ARG_SONG_ID]?.trim()?.takeIf { it.isNotEmpty() }
        val entityRef = args[ARG_ENTITY_REF]?.trim()?.takeIf { it.isNotEmpty() }
        val resolvedTrack = if (entityRef != null) {
            when (val resolved = resolveEntityRef(entityRef, pluginId, serverId)) {
                is TrackRefResolution.Ok -> resolved.entity
                is TrackRefResolution.Error -> return errorResult(requestId, resolved.errorCode, resolved.message)
            }
        } else {
            null
        }
        val listenMs = args[ARG_LISTEN_MS]?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
            raw.toLongOrNull()?.takeIf { it >= 0L }
                ?: return errorResult(requestId, AutomationErrorCodes.BAD_REQUEST, "Invalid 'listenMs': expected non-negative integer")
        }
        val fastSeekBeforeEndMs = args[ARG_FAST_SEEK_BEFORE_END_MS]?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
            raw.toLongOrNull()?.takeIf { it >= 0L }
                ?: return errorResult(requestId, AutomationErrorCodes.BAD_REQUEST, "Invalid 'fastSeekBeforeEndMs': expected non-negative integer")
        } ?: ScrobbleE2eRequest.DEFAULT_FAST_SEEK_BEFORE_END_MS
        val timeoutMs = args[ARG_TIMEOUT_MS]?.trim()?.toLongOrNull()
            ?.coerceIn(500L, ScrobbleE2eRequest.MAX_TIMEOUT_MS)
            ?: ScrobbleE2eRequest.DEFAULT_TIMEOUT_MS

        val outcome = spi.runScrobbleE2e(
            ScrobbleE2eRequest(
                requestId = requestId,
                pluginId = pluginId ?: resolvedTrack?.pluginId,
                serverId = serverId ?: resolvedTrack?.serverId,
                resolvedTrack = resolvedTrack,
                songId = songId,
                listenMs = listenMs,
                fastSeekBeforeEndMs = fastSeekBeforeEndMs,
                finishMode = finishMode,
                flushAfterEnd = !args[ARG_FLUSH_AFTER_END].equals("false", ignoreCase = true),
                requireDelivery = !args[ARG_REQUIRE_DELIVERY].equals("false", ignoreCase = true),
                restorePlaybackContext = !args[ARG_RESTORE_PLAYBACK_CONTEXT].equals("false", ignoreCase = true),
                muteDuringTest = args[ARG_MUTE_DURING_TEST].equals("true", ignoreCase = true),
                timeoutMs = timeoutMs,
            ),
        ).redacted()
        val response = ScrobbleE2eToolResponse(ok = outcome.ok, requestId = requestId, outcome = outcome)
        return AutomationToolResult(
            ok = outcome.ok,
            payloadJson = AutomationJson.encodeToString(response),
            errorCode = if (outcome.ok) null else AutomationErrorCodes.EXECUTION_FAILED,
            message = if (outcome.ok) null else (outcome.actual ?: outcome.failedStage ?: "Scrobble E2E failed"),
            mutationCommitted = outcome.deliveredDelta > 0L || outcome.queuedDelta > 0L,
        )
    }

    private sealed interface TrackRefResolution {
        data class Ok(val entity: PluginTestCachedEntity) : TrackRefResolution
        data class Error(val errorCode: String, val message: String) : TrackRefResolution
    }

    private suspend fun resolveEntityRef(
        refId: String,
        pluginId: String?,
        serverId: String?,
    ): TrackRefResolution {
        val targetPluginId = pluginId
            ?: serverId?.takeIf { it.startsWith(PLUGIN_SERVER_PREFIX) }?.removePrefix(PLUGIN_SERVER_PREFIX)
            ?: return TrackRefResolution.Error(
                AutomationErrorCodes.BAD_REQUEST,
                "Resolving 'entityRef' requires 'pluginId' or 'serverId'",
            )
        val inspection = runtimeSpi?.inspectPlugin(targetPluginId)
        val effectiveServerId = serverId ?: inspection?.serverId ?: "$PLUGIN_SERVER_PREFIX$targetPluginId"
        return when (val lookup = entityRefCache.resolve(targetPluginId, effectiveServerId, inspection?.accountRef, refId)) {
            is EntityRefLookupResult.Found -> TrackRefResolution.Ok(lookup.entity)
            is EntityRefLookupResult.ScopeMismatch -> TrackRefResolution.Error(
                AutomationErrorCodes.SCOPE_DENIED,
                "Entity ref '$refId' belongs to a different plugin/server/account scope",
            )
            is EntityRefLookupResult.Expired -> TrackRefResolution.Error(
                AutomationErrorCodes.BAD_REQUEST,
                "Entity ref '$refId' expired in host cache",
            )
            is EntityRefLookupResult.Unknown -> TrackRefResolution.Error(
                AutomationErrorCodes.NOT_FOUND,
                "Entity ref '$refId' was not found in host cache",
            )
        }
    }

    private fun resolveOptionalServerId(args: Map<String, String>): String? {
        val direct = args[ARG_SERVER_ID]?.trim()?.takeIf { it.isNotEmpty() }
        if (direct != null) return direct
        val pluginId = args[ARG_PLUGIN_ID]?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return if (pluginId.startsWith(PLUGIN_SERVER_PREFIX)) pluginId else "$PLUGIN_SERVER_PREFIX$pluginId"
    }

    private fun extractPluginId(args: Map<String, String>, serverId: String?): String? =
        args[ARG_PLUGIN_ID]?.trim()?.takeIf { it.isNotEmpty() }
            ?: serverId?.takeIf { it.startsWith(PLUGIN_SERVER_PREFIX) }?.removePrefix(PLUGIN_SERVER_PREFIX)

    private fun scopeDenied(requestId: String, scope: AdbAutomationScope): AutomationToolResult =
        errorResult(requestId, AutomationErrorCodes.SCOPE_DENIED, "Missing required scope: ${scope.wireName}")

    private fun spiUnavailable(requestId: String): AutomationToolResult =
        errorResult(requestId, AutomationErrorCodes.NOT_IMPLEMENTED, "ScrobbleAutomationSpi is not bound in host")

    private fun okResult(json: String): AutomationToolResult = AutomationToolResult(ok = true, payloadJson = json)

    private fun errorResult(requestId: String, code: String, message: String): AutomationToolResult =
        AutomationToolResult(
            ok = false,
            payloadJson = AutomationJson.encodeToString(
                AutomationErrorResponse(errorCode = code, message = message, requestId = requestId),
            ),
            errorCode = code,
            message = message,
        )

    companion object {
        private const val PLUGIN_SERVER_PREFIX: String = "plugin:"

        const val ARG_SERVER_ID: String = "serverId"
        const val ARG_PLUGIN_ID: String = "pluginId"
        const val ARG_ENTITY_REF: String = "entityRef"
        const val ARG_SONG_ID: String = "songId"
        const val ARG_TIMEOUT_MS: String = "timeoutMs"
        const val ARG_INCLUDE_PENDING: String = "includePending"
        const val ARG_INCLUDE_QUARANTINED: String = "includeQuarantined"
        const val ARG_LISTEN_MS: String = "listenMs"
        const val ARG_FAST_SEEK_BEFORE_END_MS: String = "fastSeekBeforeEndMs"
        const val ARG_FINISH_MODE: String = "finishMode"
        const val ARG_FLUSH_AFTER_END: String = "flushAfterEnd"
        const val ARG_REQUIRE_DELIVERY: String = "requireDelivery"
        const val ARG_RESTORE_PLAYBACK_CONTEXT: String = "restorePlaybackContext"
        const val ARG_MUTE_DURING_TEST: String = "muteDuringTest"

        fun createForTesting(
            sessionManager: AdbAutomationSessionManager,
            preAuthController: AdbPreAuthSessionController? = null,
            entityRefCache: PluginTestEntityRefCache,
            runtimeSpi: PluginTestRuntimeSpi? = null,
            scrobbleSpi: ScrobbleAutomationSpi? = null,
        ): ScrobbleAutomationToolDispatcher = ScrobbleAutomationToolDispatcher(
            sessionManager = sessionManager,
            preAuthController = preAuthController,
            entityRefCache = entityRefCache,
            runtimeSpi = runtimeSpi,
            scrobbleSpi = scrobbleSpi,
        )
    }
}
