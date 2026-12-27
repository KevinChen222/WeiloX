package com.amplayer.navidrome.core.automation.plugintest

import com.amplayer.navidrome.core.automation.navigation.UiTargetParamSpec
import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.protocol.AutomationErrorResponse
import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.automation.registry.AutomationToolContributor
import com.amplayer.navidrome.core.automation.registry.AutomationToolDescriptor
import com.amplayer.navidrome.core.automation.registry.AutomationToolRequest
import com.amplayer.navidrome.core.automation.registry.AutomationToolResult
import com.amplayer.navidrome.core.automation.registry.ToolSideEffectLevel
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.SelfElevationGuard
import com.amplayer.navidrome.core.automation.transport.AdbCallerGuard
import com.amplayer.navidrome.core.automation.transport.RequestIdValidationResult
import java.util.Optional
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.encodeToString

object PlaybackControlToolNames {
    const val PLAYBACK_CONTROL: String = "playback.control"
}

/**
 * Host-audited dispatcher for standalone `playback.control` supporting `play_track`, `pause`,
 * `resume`, `seek_ms`, `next`, `previous`, `stop`, and `muteDuringTest`, exposed identically via
 * ADB `invoke` and loopback MCP.
 */
@Singleton
class PlaybackControlToolDispatcher private constructor(
    private val sessionManager: AdbAutomationSessionManager,
    private val entityRefCache: PluginTestEntityRefCache,
    private val runtimeSpi: PluginTestRuntimeSpi?,
    private val playbackControlSpi: PlaybackControlSpi?,
) {
    @Inject
    constructor(
        sessionManager: AdbAutomationSessionManager,
        entityRefCache: PluginTestEntityRefCache,
        optionalRuntimeSpi: Optional<PluginTestRuntimeSpi>,
        optionalPlaybackControlSpi: Optional<PlaybackControlSpi>,
    ) : this(
        sessionManager = sessionManager,
        entityRefCache = entityRefCache,
        runtimeSpi = optionalRuntimeSpi.orElse(null),
        playbackControlSpi = optionalPlaybackControlSpi.orElse(null),
    )

    suspend fun invoke(request: AutomationToolRequest): AutomationToolResult {
        val tool = request.toolId.trim()
        val idCheck = AdbCallerGuard.validateRequestId(request.requestId)
        if (idCheck is RequestIdValidationResult.Invalid) {
            return errorResult(request.requestId, idCheck.errorCode, idCheck.reason)
        }
        val reqId = (idCheck as RequestIdValidationResult.Valid).requestId
        if (tool != PlaybackControlToolNames.PLAYBACK_CONTROL) {
            return errorResult(reqId, AutomationErrorCodes.NOT_FOUND, "Unknown playback control tool '$tool'")
        }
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
        if (AdbAutomationScope.PLUGIN_TEST_PLAYBACK !in session.grantedScopes) {
            return errorResult(
                reqId,
                AutomationErrorCodes.SCOPE_DENIED,
                "Missing required scope: ${AdbAutomationScope.PLUGIN_TEST_PLAYBACK.wireName}",
            )
        }
        val spi = playbackControlSpi ?: return errorResult(
            reqId,
            AutomationErrorCodes.NOT_IMPLEMENTED,
            "PlaybackControlSpi is not bound in host",
        )

        val args = request.arguments
        val rawAction = args[ARG_ACTION]?.trim().orEmpty()
        val action = PlaybackControlAction.fromWireName(rawAction)
            ?: return errorResult(
                reqId,
                AutomationErrorCodes.BAD_REQUEST,
                "Invalid or missing 'action' ('$rawAction'); expected one of ${PlaybackControlAction.entries.joinToString(",") { it.wireName }}",
            )

        val rawPos = args[ARG_POSITION_MS] ?: args[ARG_SEEK_MS] ?: args[ARG_TARGET_MS]
        val positionMs = rawPos?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
            raw.toLongOrNull()?.takeIf { it >= 0L }
                ?: return errorResult(reqId, AutomationErrorCodes.BAD_REQUEST, "Invalid 'positionMs': expected non-negative integer")
        }
        if (action == PlaybackControlAction.SEEK_MS && positionMs == null) {
            return errorResult(reqId, AutomationErrorCodes.BAD_REQUEST, "Action 'seek_ms' requires 'positionMs'")
        }

        val pluginId = args[ARG_PLUGIN_ID]?.trim()?.takeIf { it.isNotEmpty() }
        val serverId = args[ARG_SERVER_ID]?.trim()?.takeIf { it.isNotEmpty() }
            ?: pluginId?.let { if (it.startsWith(PLUGIN_SERVER_PREFIX)) it else "$PLUGIN_SERVER_PREFIX$it" }
        val songId = args[ARG_SONG_ID]?.trim()?.takeIf { it.isNotEmpty() }
        val entityRef = args[ARG_ENTITY_REF]?.trim()?.takeIf { it.isNotEmpty() }
        val resolvedTrack = if (entityRef != null) {
            when (val res = resolveEntityRef(entityRef, pluginId, serverId)) {
                is TrackRefResult.Ok -> res.entity
                is TrackRefResult.Err -> return errorResult(reqId, res.errorCode, res.message)
            }
        } else {
            null
        }
        if (action == PlaybackControlAction.PLAY_TRACK && resolvedTrack == null && (songId == null || serverId == null)) {
            return errorResult(
                reqId,
                AutomationErrorCodes.BAD_REQUEST,
                "Action 'play_track' requires 'entityRef' (with 'pluginId'/'serverId') or 'songId' + 'serverId'/'pluginId'",
            )
        }

        val defaultWait = if (action == PlaybackControlAction.PLAY_TRACK) {
            PlaybackControlRequest.DEFAULT_PLAY_TRACK_WAIT_MS
        } else {
            PlaybackControlRequest.DEFAULT_WAIT_MS
        }
        val waitForStateMs = args[ARG_WAIT_FOR_STATE_MS]?.trim()?.toLongOrNull()
            ?.coerceIn(0L, PlaybackControlRequest.MAX_WAIT_MS)
            ?: defaultWait
        val muteDuringTest = args[ARG_MUTE_DURING_TEST].equals("true", ignoreCase = true)

        val response = spi.executeControl(
            PlaybackControlRequest(
                requestId = reqId,
                action = action,
                pluginId = pluginId ?: resolvedTrack?.pluginId,
                serverId = serverId ?: resolvedTrack?.serverId,
                songId = songId ?: resolvedTrack?.entityId,
                resolvedTrack = resolvedTrack,
                positionMs = positionMs,
                muteDuringTest = muteDuringTest,
                waitForStateMs = waitForStateMs,
            ),
        ).redacted().copy(requestId = reqId)

        return AutomationToolResult(
            ok = response.ok,
            payloadJson = AutomationJson.encodeToString(response),
            errorCode = if (response.ok) null else AutomationErrorCodes.EXECUTION_FAILED,
            message = if (response.ok) null else (response.message ?: response.playbackErrorCode ?: "playback.control failed"),
            mutationCommitted = response.ok,
        )
    }

    private sealed interface TrackRefResult {
        data class Ok(val entity: PluginTestCachedEntity) : TrackRefResult
        data class Err(val errorCode: String, val message: String) : TrackRefResult
    }

    private suspend fun resolveEntityRef(
        refId: String,
        pluginId: String?,
        serverId: String?,
    ): TrackRefResult {
        val targetPluginId = pluginId
            ?: serverId?.takeIf { it.startsWith(PLUGIN_SERVER_PREFIX) }?.removePrefix(PLUGIN_SERVER_PREFIX)
            ?: return TrackRefResult.Err(
                AutomationErrorCodes.BAD_REQUEST,
                "Resolving 'entityRef' requires 'pluginId' or 'serverId'",
            )
        val inspection = runtimeSpi?.inspectPlugin(targetPluginId)
        val effectiveServerId = serverId ?: inspection?.serverId ?: "$PLUGIN_SERVER_PREFIX$targetPluginId"
        return when (val lookup = entityRefCache.resolve(targetPluginId, effectiveServerId, inspection?.accountRef, refId)) {
            is EntityRefLookupResult.Found -> TrackRefResult.Ok(lookup.entity)
            is EntityRefLookupResult.ScopeMismatch -> TrackRefResult.Err(
                AutomationErrorCodes.SCOPE_DENIED,
                "Entity ref '$refId' belongs to a different plugin/server/account scope",
            )
            is EntityRefLookupResult.Expired -> TrackRefResult.Err(
                AutomationErrorCodes.BAD_REQUEST,
                "Entity ref '$refId' expired in host cache",
            )
            is EntityRefLookupResult.Unknown -> TrackRefResult.Err(
                AutomationErrorCodes.NOT_FOUND,
                "Entity ref '$refId' was not found in host cache",
            )
        }
    }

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

        const val ARG_ACTION: String = "action"
        const val ARG_ENTITY_REF: String = "entityRef"
        const val ARG_PLUGIN_ID: String = "pluginId"
        const val ARG_SERVER_ID: String = "serverId"
        const val ARG_SONG_ID: String = "songId"
        const val ARG_POSITION_MS: String = "positionMs"
        const val ARG_SEEK_MS: String = "seekMs"
        const val ARG_TARGET_MS: String = "targetMs"
        const val ARG_MUTE_DURING_TEST: String = "muteDuringTest"
        const val ARG_WAIT_FOR_STATE_MS: String = "waitForStateMs"

        fun createForTesting(
            sessionManager: AdbAutomationSessionManager,
            entityRefCache: PluginTestEntityRefCache,
            runtimeSpi: PluginTestRuntimeSpi? = null,
            playbackControlSpi: PlaybackControlSpi? = null,
        ): PlaybackControlToolDispatcher = PlaybackControlToolDispatcher(
            sessionManager = sessionManager,
            entityRefCache = entityRefCache,
            runtimeSpi = runtimeSpi,
            playbackControlSpi = playbackControlSpi,
        )
    }
}

/**
 * Factory creating the multibound `playback.control` [AutomationToolContributor].
 */
object PlaybackControlToolContributors {

    fun playbackControl(dispatcher: PlaybackControlToolDispatcher): AutomationToolContributor =
        object : AutomationToolContributor {
            override val descriptor: AutomationToolDescriptor = AutomationToolDescriptor(
                id = PlaybackControlToolNames.PLAYBACK_CONTROL,
                description = "Execute standalone host playback transport commands (play_track, pause, resume, seek_ms, next, previous, stop) with optional muteDuringTest",
                parametersSchema = listOf(
                    UiTargetParamSpec(
                        name = PlaybackControlToolDispatcher.ARG_ACTION,
                        type = "string",
                        required = true,
                        allowedValues = PlaybackControlAction.entries.map { it.wireName },
                        description = "Playback transport action",
                    ),
                    UiTargetParamSpec(PlaybackControlToolDispatcher.ARG_ENTITY_REF, "string", false, description = "Opaque cached song ref handle for play_track"),
                    UiTargetParamSpec(PlaybackControlToolDispatcher.ARG_PLUGIN_ID, "string", false, description = "Plugin ID for play_track / entityRef scope"),
                    UiTargetParamSpec(PlaybackControlToolDispatcher.ARG_SERVER_ID, "string", false, description = "Server ID for play_track / entityRef scope"),
                    UiTargetParamSpec(PlaybackControlToolDispatcher.ARG_SONG_ID, "string", false, description = "Song ID for play_track when entityRef is omitted"),
                    UiTargetParamSpec(PlaybackControlToolDispatcher.ARG_POSITION_MS, "int", false, min = 0.0, description = "Target position in ms for seek_ms or initial play_track seek"),
                    UiTargetParamSpec(PlaybackControlToolDispatcher.ARG_MUTE_DURING_TEST, "bool", false, description = "Save STREAM_MUSIC volume, mute during execution, and restore in NonCancellable finally (default false)"),
                    UiTargetParamSpec(PlaybackControlToolDispatcher.ARG_WAIT_FOR_STATE_MS, "int", false, min = 0.0, max = 30_000.0, description = "Max ms to wait for playback state transition"),
                ),
                returnSchema = "PlaybackControlToolResponse",
                requiredScopes = listOf(AdbAutomationScope.PLUGIN_TEST_PLAYBACK.wireName),
                sideEffectLevel = ToolSideEffectLevel.LOCAL_STATE.wireName,
            )

            override suspend fun invoke(request: AutomationToolRequest): AutomationToolResult =
                dispatcher.invoke(request)
        }
}
