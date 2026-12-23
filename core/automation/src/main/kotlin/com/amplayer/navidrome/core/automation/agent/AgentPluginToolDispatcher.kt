package com.amplayer.navidrome.core.automation.agent

import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.automation.registry.AutomationToolRequest
import com.amplayer.navidrome.core.automation.registry.AutomationToolResult
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleGuard
import com.amplayer.navidrome.core.automation.session.PlaylistScopeGrantKey
import com.amplayer.navidrome.core.automation.session.PlaylistScopeOperation
import com.amplayer.navidrome.core.automation.session.SelfElevationGuard
import com.amplayer.navidrome.core.automation.spi.UiAutomationHostBridge
import com.amplayer.navidrome.core.automation.transport.AdbCallerGuard
import com.amplayer.navidrome.core.automation.transport.RequestIdValidationResult
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import java.util.Optional
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.encodeToString

/**
 * Shared host-audited dispatcher for all six agent playlist tools, consumed identically by ADB
 * `invoke` calls and loopback MCP transports.
 */
@Singleton
class AgentPluginToolDispatcher private constructor(
    private val sessionManager: AdbAutomationSessionManager,
    private val lifecycleGuard: AutomationLifecycleGuard,
    private val payloadCache: SourcePayloadSessionCache,
    private val ledgerStore: AgentMutationLedgerStore,
    private val backend: AgentPlaylistBackend?,
    private val hostBridge: UiAutomationHostBridge?,
) {
    @Inject
    constructor(
        sessionManager: AdbAutomationSessionManager,
        lifecycleGuard: AutomationLifecycleGuard,
        payloadCache: SourcePayloadSessionCache,
        ledgerStore: AgentMutationLedgerStore,
        optionalBackend: Optional<AgentPlaylistBackend>,
        optionalHostBridge: Optional<UiAutomationHostBridge>,
    ) : this(
        sessionManager = sessionManager,
        lifecycleGuard = lifecycleGuard,
        payloadCache = payloadCache,
        ledgerStore = ledgerStore,
        backend = optionalBackend.orElse(null),
        hostBridge = optionalHostBridge.orElse(null),
    )

    private val support = AgentPluginReadToolSupport(sessionManager, payloadCache)

    suspend fun invokeAsToolResult(request: AutomationToolRequest): AutomationToolResult {
        val dto = invoke(
            toolName = request.toolId,
            requestId = request.requestId,
            arguments = request.arguments,
        )
        val isWriteTool = request.toolId.trim() in AgentPlaylistToolNames.WRITE_TOOLS
        val committed = isWriteTool && (
            dto.mutationStatus?.isCommittedSuccess == true ||
                dto.mutationStatus == AgentPlaylistMutationStatus.PARTIAL ||
                !dto.playlistId.isNullOrBlank()
            )
        return AutomationToolResult(
            ok = dto.ok,
            payloadJson = AutomationJson.encodeToString(dto),
            errorCode = dto.errorCode,
            message = dto.message,
            mutationCommitted = committed,
        )
    }

    suspend fun invoke(
        toolName: String,
        requestId: String,
        arguments: Map<String, String> = emptyMap(),
    ): AgentToolResultDto {
        val tool = toolName.trim()
        val idCheck = AdbCallerGuard.validateRequestId(requestId)
        if (idCheck is RequestIdValidationResult.Invalid) {
            return support.errorDto(requestId, tool, idCheck.errorCode, idCheck.reason)
        }
        val validRequestId = (idCheck as RequestIdValidationResult.Valid).requestId
        if (!sessionManager.isSessionActive()) {
            return support.errorDto(validRequestId, tool, AutomationErrorCodes.SESSION_INACTIVE, "ADB automation session is inactive or expired")
        }
        val elevationCheck = SelfElevationGuard.checkAction(action = tool, target = tool, arguments = arguments)
        if (!elevationCheck.allowed) {
            return support.errorDto(
                validRequestId, tool,
                elevationCheck.errorCode ?: AutomationErrorCodes.SELF_ELEVATION_FORBIDDEN,
                elevationCheck.reason ?: "Tool invocation violates self-elevation boundary",
            )
        }
        val activeBackend = backend ?: return support.errorDto(
            validRequestId, tool, AgentToolErrorCodes.BACKEND_UNAVAILABLE, "Agent playlist backend is not registered",
        )
        return when (tool) {
            AgentPlaylistToolNames.LIST_SOURCES -> support.handleListSources(validRequestId, activeBackend)
            AgentPlaylistToolNames.SEARCH_CATALOG -> support.handleSearchCatalog(validRequestId, arguments, activeBackend)
            AgentPlaylistToolNames.LIST_USER_PLAYLISTS -> support.handleListUserPlaylists(validRequestId, arguments, activeBackend)
            AgentPlaylistToolNames.GET_PLAYLIST_TRACKS -> support.handleGetPlaylistTracks(validRequestId, arguments, activeBackend)
            AgentPlaylistToolNames.CREATE_PLAYLIST -> handleCreatePlaylist(validRequestId, arguments, activeBackend)
            AgentPlaylistToolNames.MODIFY_PLAYLIST_TRACKS -> handleModifyPlaylistTracks(validRequestId, arguments, activeBackend)
            else -> support.errorDto(validRequestId, tool, AutomationErrorCodes.NOT_FOUND, "Unknown agent playlist tool '$tool'")
        }
    }

    private suspend fun handleCreatePlaylist(
        requestId: String,
        arguments: Map<String, String>,
        activeBackend: AgentPlaylistBackend,
    ): AgentToolResultDto {
        val tool = AgentPlaylistToolNames.CREATE_PLAYLIST
        val serverId = support.requiredArg(arguments, ARG_SERVER_ID)
            ?: return support.errorDto(requestId, tool, AgentToolErrorCodes.INVALID_ARGUMENT, "Missing required parameter 'serverId'", mutationStatus = AgentPlaylistMutationStatus.FAILED)
        val accountRef = support.requiredArg(arguments, ARG_ACCOUNT_REF)
            ?: return support.errorDto(requestId, tool, AgentToolErrorCodes.INVALID_ARGUMENT, "Missing required parameter 'accountRef'", serverId = serverId, mutationStatus = AgentPlaylistMutationStatus.FAILED)
        val name = support.requiredArg(arguments, ARG_NAME)
            ?: return support.errorDto(requestId, tool, AgentToolErrorCodes.INVALID_ARGUMENT, "Missing required parameter 'name'", serverId = serverId, accountRef = accountRef, mutationStatus = AgentPlaylistMutationStatus.FAILED)
        val songIds = support.parseIdList(arguments[ARG_SONG_IDS] ?: arguments[ARG_ADD_SONG_IDS])
            ?: return support.errorDto(requestId, tool, AgentToolErrorCodes.INVALID_ARGUMENT, "Invalid 'songIds' list format", serverId = serverId, accountRef = accountRef, mutationStatus = AgentPlaylistMutationStatus.FAILED)
        val openAfterWrite = support.parseBoolean(arguments[ARG_OPEN_AFTER_WRITE], defaultValue = true)
        val allowServerSwitch = support.parseBoolean(arguments[ARG_ALLOW_SERVER_SWITCH], defaultValue = false)

        if (!sessionManager.isPlaylistOperationAllowed(serverId, accountRef, PlaylistScopeOperation.WRITE)) {
            return support.errorDto(requestId, tool, AutomationErrorCodes.SCOPE_DENIED, "Playlist write scope is not granted for this source/account", serverId = serverId, accountRef = accountRef, mutationStatus = AgentPlaylistMutationStatus.FAILED)
        }
        val budget = AgentTaskBudget()
        val fingerprint = AgentMutationLedgerStore.computeArgsFingerprint(
            tool, serverId, accountRef, mapOf(ARG_NAME to name, ARG_SONG_IDS to songIds.joinToString(",")),
        )
        ledgerStore.inspect(requestId, fingerprint)?.let {
            return mapExistingLedgerDecision(requestId, tool, serverId, accountRef, it, budget)
        }
        support.preflightSource(requestId, tool, activeBackend, serverId, accountRef, AgentSourceCapability.CREATE_PLAYLIST, isWrite = true, budget = budget)?.let { return it }

        val resolvedTracks = when (val lookup = payloadCache.resolveTracks(serverId, accountRef, songIds)) {
            is BatchTrackLookupResult.Resolved -> lookup.tracks
            is BatchTrackLookupResult.Failed -> return support.errorDto(requestId, tool, lookup.errorCode, lookup.message, serverId = serverId, accountRef = accountRef, name = name, mutationStatus = AgentPlaylistMutationStatus.FAILED, budget = budget)
        }
        val beginDecision = ledgerStore.beginTransaction(requestId, tool, fingerprint, serverId, accountRef, playlistName = name)
        if (beginDecision !is LedgerTransactionDecision.Proceed) {
            return mapExistingLedgerDecision(requestId, tool, serverId, accountRef, beginDecision, budget)
        }

        val outcome = runSuspendCatching {
            activeBackend.createPlaylist(serverId, accountRef, name, resolvedTracks, budget)
        }.getOrElse { err ->
            val persisted = ledgerStore.findRecord(requestId)
            return AgentToolResultDto(
                requestId = requestId, tool = tool, ok = false, mutationStatus = AgentPlaylistMutationStatus.UNVERIFIED,
                serverId = serverId, accountRef = accountRef, playlistId = persisted?.createdPlaylistId, name = name,
                budgetUsed = budget.toUsageDto(), errorCode = AgentToolErrorCodes.UNVERIFIED_MUTATION,
                message = err.message ?: "Create playlist outcome is unverified after interruption",
            )
        }

        val effectiveName = outcome.name?.trim()?.takeIf { it.isNotEmpty() } ?: name
        val effectivePlaylistId = outcome.playlistId?.trim()?.takeIf { it.isNotEmpty() }
        if (effectivePlaylistId != null) {
            payloadCache.putPlaylists(
                serverId, accountRef,
                listOf(AgentPlaylistSummary(effectivePlaylistId, serverId, accountRef, effectiveName, trackCount = outcome.addedSongIds.size, isEditable = true)),
            )
        }
        if (outcome.status == AgentPlaylistMutationStatus.ACCOUNT_CHANGED) {
            payloadCache.onAccountChanged(serverId, newAccountRef = null)
            sessionManager.onServerAccountChanged(serverId, newAccountRef = null)
        }
        ledgerStore.completeTransaction(
            requestId = requestId, mutationStatus = outcome.status, createdPlaylistId = effectivePlaylistId,
            playlistName = effectiveName, addedSongIds = outcome.addedSongIds, skippedSongIds = outcome.skippedSongIds,
            failedSongIds = outcome.failedSongIds, unverifiedSongIds = outcome.unverifiedSongIds,
        )
        val navStatus = maybeNavigateAfterWrite(activeBackend, serverId, accountRef, effectivePlaylistId, outcome.status, openAfterWrite, allowServerSwitch)
        return AgentToolResultDto(
            requestId = requestId, tool = tool, ok = outcome.status.isCommittedSuccess,
            mutationStatus = outcome.status, navigationStatus = navStatus, serverId = serverId, accountRef = accountRef,
            playlistId = effectivePlaylistId, name = effectiveName, addedSongIds = outcome.addedSongIds,
            skippedSongIds = outcome.skippedSongIds, failedSongIds = outcome.failedSongIds,
            unverifiedSongIds = outcome.unverifiedSongIds, budgetUsed = budget.toUsageDto(),
            retryAfterMs = outcome.retryAfterMs, unknownRecovery = outcome.unknownRecovery,
            errorCode = resolveMutationErrorCode(outcome.status, outcome.errorCode), message = outcome.message,
        )
    }

    private suspend fun handleModifyPlaylistTracks(
        requestId: String,
        arguments: Map<String, String>,
        activeBackend: AgentPlaylistBackend,
    ): AgentToolResultDto {
        val tool = AgentPlaylistToolNames.MODIFY_PLAYLIST_TRACKS
        val serverId = support.requiredArg(arguments, ARG_SERVER_ID)
            ?: return support.errorDto(requestId, tool, AgentToolErrorCodes.INVALID_ARGUMENT, "Missing required parameter 'serverId'", mutationStatus = AgentPlaylistMutationStatus.FAILED)
        val accountRef = support.requiredArg(arguments, ARG_ACCOUNT_REF)
            ?: return support.errorDto(requestId, tool, AgentToolErrorCodes.INVALID_ARGUMENT, "Missing required parameter 'accountRef'", serverId = serverId, mutationStatus = AgentPlaylistMutationStatus.FAILED)
        val rawPlaylistId = arguments[ARG_PLAYLIST_ID]?.trim()?.takeIf { it.isNotEmpty() }
        val rawName = arguments[ARG_NAME]?.trim()?.takeIf { it.isNotEmpty() }
        if (rawPlaylistId == null && rawName == null) {
            return support.errorDto(requestId, tool, AgentToolErrorCodes.INVALID_ARGUMENT, "Either 'playlistId' or 'name' is required", serverId = serverId, accountRef = accountRef, mutationStatus = AgentPlaylistMutationStatus.FAILED)
        }
        val addSongIds = support.parseIdList(arguments[ARG_ADD_SONG_IDS] ?: arguments[ARG_SONG_IDS])
            ?: return support.errorDto(requestId, tool, AgentToolErrorCodes.INVALID_ARGUMENT, "Invalid 'addSongIds' list format", serverId = serverId, accountRef = accountRef, mutationStatus = AgentPlaylistMutationStatus.FAILED)
        val removeSongIds = support.parseIdList(arguments[ARG_REMOVE_SONG_IDS])
            ?: return support.errorDto(requestId, tool, AgentToolErrorCodes.INVALID_ARGUMENT, "Invalid 'removeSongIds' list format", serverId = serverId, accountRef = accountRef, mutationStatus = AgentPlaylistMutationStatus.FAILED)
        if (addSongIds.isEmpty() && removeSongIds.isEmpty()) {
            return support.errorDto(requestId, tool, AgentToolErrorCodes.INVALID_ARGUMENT, "At least one track must be added or removed", serverId = serverId, accountRef = accountRef, mutationStatus = AgentPlaylistMutationStatus.FAILED)
        }
        val openAfterWrite = support.parseBoolean(arguments[ARG_OPEN_AFTER_WRITE], defaultValue = true)
        val allowServerSwitch = support.parseBoolean(arguments[ARG_ALLOW_SERVER_SWITCH], defaultValue = false)

        val canAttemptWrite = if (rawPlaylistId != null) {
            sessionManager.isPlaylistOperationAllowed(serverId, accountRef, PlaylistScopeOperation.WRITE, rawPlaylistId)
        } else {
            val snap = sessionManager.currentSnapshot()
            snap.isActive &&
                AdbAutomationScope.PLAYLIST_WRITE in snap.grantedScopes &&
                snap.playlistGrants[PlaylistScopeGrantKey(serverId, accountRef)]?.canWrite == true
        }
        if (!canAttemptWrite) {
            return support.errorDto(requestId, tool, AutomationErrorCodes.SCOPE_DENIED, "Playlist write scope is not granted for this source/account", serverId = serverId, accountRef = accountRef, playlistId = rawPlaylistId, mutationStatus = AgentPlaylistMutationStatus.FAILED)
        }
        val budget = AgentTaskBudget()
        val fingerprint = AgentMutationLedgerStore.computeArgsFingerprint(
            tool, serverId, accountRef,
            mapOf(
                ARG_PLAYLIST_ID to rawPlaylistId.orEmpty(), ARG_NAME to rawName.orEmpty(),
                ARG_ADD_SONG_IDS to addSongIds.joinToString(","), ARG_REMOVE_SONG_IDS to removeSongIds.joinToString(","),
            ),
        )
        ledgerStore.inspect(requestId, fingerprint)?.let {
            return mapExistingLedgerDecision(requestId, tool, serverId, accountRef, it, budget)
        }
        support.preflightSource(requestId, tool, activeBackend, serverId, accountRef, AgentSourceCapability.MODIFY_PLAYLIST_TRACKS, isWrite = true, budget = budget)?.let { return it }

        val resolvedPlaylist = when (val target = resolveTargetPlaylistForWrite(requestId, tool, activeBackend, serverId, accountRef, rawPlaylistId, rawName, budget)) {
            is TargetPlaylistResolution.Found -> target.playlist
            is TargetPlaylistResolution.Rejected -> return target.result
        }
        if (!resolvedPlaylist.isEditable) {
            return support.errorDto(requestId, tool, AgentToolErrorCodes.CAPABILITY_UNSUPPORTED, "Playlist '${resolvedPlaylist.playlistId}' is read-only", serverId = serverId, accountRef = accountRef, playlistId = resolvedPlaylist.playlistId, name = resolvedPlaylist.name, mutationStatus = AgentPlaylistMutationStatus.FAILED, budget = budget)
        }
        if (!sessionManager.isPlaylistOperationAllowed(serverId, accountRef, PlaylistScopeOperation.WRITE, resolvedPlaylist.playlistId)) {
            return support.errorDto(requestId, tool, AutomationErrorCodes.SCOPE_DENIED, "Playlist write scope does not cover playlist '${resolvedPlaylist.playlistId}'", serverId = serverId, accountRef = accountRef, playlistId = resolvedPlaylist.playlistId, mutationStatus = AgentPlaylistMutationStatus.FAILED, budget = budget)
        }
        val resolvedAddTracks = when (val lookup = payloadCache.resolveTracks(serverId, accountRef, addSongIds)) {
            is BatchTrackLookupResult.Resolved -> lookup.tracks
            is BatchTrackLookupResult.Failed -> return support.errorDto(requestId, tool, lookup.errorCode, lookup.message, serverId = serverId, accountRef = accountRef, playlistId = resolvedPlaylist.playlistId, name = resolvedPlaylist.name, mutationStatus = AgentPlaylistMutationStatus.FAILED, budget = budget)
        }
        val beginDecision = ledgerStore.beginTransaction(requestId, tool, fingerprint, serverId, accountRef, initialPlaylistId = resolvedPlaylist.playlistId, playlistName = resolvedPlaylist.name)
        if (beginDecision !is LedgerTransactionDecision.Proceed) {
            return mapExistingLedgerDecision(requestId, tool, serverId, accountRef, beginDecision, budget)
        }

        val outcome = runSuspendCatching {
            activeBackend.modifyPlaylistTracks(serverId, accountRef, resolvedPlaylist.playlistId, resolvedAddTracks, removeSongIds, budget)
        }.getOrElse { err ->
            return AgentToolResultDto(
                requestId = requestId, tool = tool, ok = false, mutationStatus = AgentPlaylistMutationStatus.UNVERIFIED,
                serverId = serverId, accountRef = accountRef, playlistId = resolvedPlaylist.playlistId, name = resolvedPlaylist.name,
                budgetUsed = budget.toUsageDto(), errorCode = AgentToolErrorCodes.UNVERIFIED_MUTATION,
                message = err.message ?: "Modify playlist outcome is unverified after interruption",
            )
        }

        if (outcome.status == AgentPlaylistMutationStatus.ACCOUNT_CHANGED) {
            payloadCache.onAccountChanged(serverId, newAccountRef = null)
            sessionManager.onServerAccountChanged(serverId, newAccountRef = null)
        }
        val effectiveName = outcome.name?.trim()?.takeIf { it.isNotEmpty() } ?: resolvedPlaylist.name
        ledgerStore.completeTransaction(
            requestId = requestId, mutationStatus = outcome.status, createdPlaylistId = outcome.playlistId,
            playlistName = effectiveName, addedSongIds = outcome.addedSongIds, skippedSongIds = outcome.skippedSongIds,
            removedSongIds = outcome.removedSongIds, failedSongIds = outcome.failedSongIds, unverifiedSongIds = outcome.unverifiedSongIds,
        )
        val navStatus = maybeNavigateAfterWrite(activeBackend, serverId, accountRef, outcome.playlistId, outcome.status, openAfterWrite, allowServerSwitch)
        return AgentToolResultDto(
            requestId = requestId, tool = tool, ok = outcome.status.isCommittedSuccess,
            mutationStatus = outcome.status, navigationStatus = navStatus, serverId = serverId, accountRef = accountRef,
            playlistId = outcome.playlistId, name = effectiveName, addedSongIds = outcome.addedSongIds,
            skippedSongIds = outcome.skippedSongIds, removedSongIds = outcome.removedSongIds,
            failedSongIds = outcome.failedSongIds, unverifiedSongIds = outcome.unverifiedSongIds,
            budgetUsed = budget.toUsageDto(), retryAfterMs = outcome.retryAfterMs, unknownRecovery = outcome.unknownRecovery,
            errorCode = resolveMutationErrorCode(outcome.status, outcome.errorCode), message = outcome.message,
        )
    }

    private sealed interface TargetPlaylistResolution {
        data class Found(val playlist: AgentPlaylistSummary) : TargetPlaylistResolution
        data class Rejected(val result: AgentToolResultDto) : TargetPlaylistResolution
    }

    private suspend fun resolveTargetPlaylistForWrite(
        requestId: String,
        tool: String,
        activeBackend: AgentPlaylistBackend,
        serverId: String,
        accountRef: String,
        playlistId: String?,
        name: String?,
        budget: AgentTaskBudget,
    ): TargetPlaylistResolution {
        if (playlistId != null) {
            return when (val lookup = payloadCache.resolvePlaylist(serverId, accountRef, playlistId)) {
                is PlaylistCacheLookupResult.Found -> TargetPlaylistResolution.Found(lookup.playlist)
                is PlaylistCacheLookupResult.SourceMismatch -> TargetPlaylistResolution.Rejected(
                    support.errorDto(requestId, tool, AgentToolErrorCodes.SOURCE_MISMATCH, "Playlist '$playlistId' belongs to a different source or account", serverId = serverId, accountRef = accountRef, playlistId = playlistId, mutationStatus = AgentPlaylistMutationStatus.FAILED, budget = budget),
                )
                is PlaylistCacheLookupResult.Unknown -> TargetPlaylistResolution.Rejected(
                    support.errorDto(requestId, tool, AgentToolErrorCodes.UNKNOWN_PLAYLIST_REF, "Playlist '$playlistId' is unknown in the current session cache; list playlists first", serverId = serverId, accountRef = accountRef, playlistId = playlistId, mutationStatus = AgentPlaylistMutationStatus.FAILED, budget = budget),
                )
            }
        }
        val targetName = name.orEmpty()
        var matches = payloadCache.findPlaylistsByName(serverId, accountRef, targetName)
        if (matches.isEmpty()) {
            if (!budget.tryConsumePlaylistReadPage()) {
                return TargetPlaylistResolution.Rejected(
                    support.errorDto(requestId, tool, AgentToolErrorCodes.BUDGET_EXCEEDED, "Playlist lookup exceeded task budget", serverId = serverId, accountRef = accountRef, name = targetName, mutationStatus = AgentPlaylistMutationStatus.FAILED, budget = budget),
                )
            }
            val page = runSuspendCatching {
                activeBackend.listUserPlaylists(serverId, accountRef, page = 1, limit = AgentPluginReadToolSupport.MAX_PLAYLIST_LIMIT, budget = budget)
            }.getOrElse { err ->
                return TargetPlaylistResolution.Rejected(
                    support.errorDto(requestId, tool, AutomationErrorCodes.EXECUTION_FAILED, err.message ?: "Failed to resolve playlist by name", serverId = serverId, accountRef = accountRef, name = targetName, mutationStatus = AgentPlaylistMutationStatus.FAILED, budget = budget),
                )
            }
            page.failureKind?.let { kind ->
                return TargetPlaylistResolution.Rejected(
                    support.mapReadFailure(requestId, tool, serverId, accountRef, kind, page.retryAfterMs, page.unknownRecovery, page.errorCode, page.message, budget),
                )
            }
            payloadCache.putPlaylists(serverId, accountRef, page.playlists)
            matches = payloadCache.findPlaylistsByName(serverId, accountRef, targetName)
        }
        return when {
            matches.size > 1 -> TargetPlaylistResolution.Rejected(
                AgentToolResultDto(
                    requestId = requestId, tool = tool, ok = false, mutationStatus = AgentPlaylistMutationStatus.FAILED,
                    serverId = serverId, accountRef = accountRef, name = targetName, budgetUsed = budget.toUsageDto(),
                    errorCode = AgentToolErrorCodes.AMBIGUOUS_PLAYLIST,
                    message = "Multiple playlists share the name '$targetName'; specify 'playlistId'",
                    itemsJson = AutomationJson.encodeToString(matches.map(support::toSanitizedPlaylistDto)),
                ),
            )
            matches.isEmpty() -> TargetPlaylistResolution.Rejected(
                support.errorDto(requestId, tool, AgentToolErrorCodes.UNKNOWN_PLAYLIST_REF, "No playlist named '$targetName' found under this account", serverId = serverId, accountRef = accountRef, name = targetName, mutationStatus = AgentPlaylistMutationStatus.FAILED, budget = budget),
            )
            else -> TargetPlaylistResolution.Found(matches.first())
        }
    }

    private suspend fun maybeNavigateAfterWrite(
        activeBackend: AgentPlaylistBackend,
        serverId: String,
        accountRef: String,
        playlistId: String?,
        mutationStatus: AgentPlaylistMutationStatus,
        openAfterWrite: Boolean,
        allowServerSwitch: Boolean,
    ): AgentPostWriteNavigationStatus? {
        if (playlistId.isNullOrBlank()) return null
        if (!mutationStatus.isCommittedSuccess && mutationStatus != AgentPlaylistMutationStatus.PARTIAL) return null
        if (!openAfterWrite) return AgentPostWriteNavigationStatus.NOT_REQUESTED
        if (!sessionManager.isPlaylistOperationAllowed(serverId, accountRef, PlaylistScopeOperation.NAVIGATE_AFTER_WRITE, playlistId)) {
            return AgentPostWriteNavigationStatus.SKIPPED_NO_SCOPE
        }
        val lifecycle = lifecycleGuard.state.value
        if (lifecycle.isKeyguardLocked || !lifecycle.isInteractive) return AgentPostWriteNavigationStatus.SKIPPED_LOCKED
        if (!lifecycle.isForeground) return AgentPostWriteNavigationStatus.SKIPPED_BACKGROUND
        if (hostBridge?.currentSnapshot()?.blockingDialogTag != null) return AgentPostWriteNavigationStatus.SKIPPED_BLOCKING_DIALOG
        return runSuspendCatching {
            activeBackend.navigateToPlaylistAfterWrite(serverId, playlistId, allowServerSwitch).navigationStatus
        }.getOrElse { AgentPostWriteNavigationStatus.FAILED }
    }

    private fun mapExistingLedgerDecision(
        requestId: String,
        tool: String,
        serverId: String,
        accountRef: String,
        decision: LedgerTransactionDecision,
        budget: AgentTaskBudget,
    ): AgentToolResultDto = when (decision) {
        is LedgerTransactionDecision.Conflict -> support.errorDto(
            requestId, tool, AgentToolErrorCodes.REQUEST_ID_CONFLICT,
            "requestId '$requestId' was already used with different arguments",
            serverId = serverId, accountRef = accountRef, playlistId = decision.existing.createdPlaylistId,
            mutationStatus = AgentPlaylistMutationStatus.FAILED, budget = budget,
        )
        is LedgerTransactionDecision.AlreadyCompleted -> decision.record.toToolResultDto(
            overrideStatus = AgentPlaylistMutationStatus.ALREADY_COMPLETED,
            overrideMessage = "Mutation already completed for requestId '$requestId'",
            budgetUsed = budget.toUsageDto(),
        ).copy(accountRef = accountRef)
        is LedgerTransactionDecision.PartialPreserved -> decision.record.toToolResultDto(
            overrideStatus = AgentPlaylistMutationStatus.PARTIAL,
            overrideMessage = "Previous partial mutation preserved for requestId '$requestId'",
            budgetUsed = budget.toUsageDto(),
        ).copy(accountRef = accountRef)
        is LedgerTransactionDecision.Unverified -> decision.record.toToolResultDto(
            overrideStatus = AgentPlaylistMutationStatus.UNVERIFIED,
            overrideMessage = "Previous write for requestId '$requestId' is unverified; inspect remote playlist before retrying with a new requestId",
            budgetUsed = budget.toUsageDto(),
        ).copy(accountRef = accountRef)
        is LedgerTransactionDecision.Proceed -> support.errorDto(
            requestId, tool, AutomationErrorCodes.EXECUTION_FAILED, "Unexpected ledger state", serverId = serverId, accountRef = accountRef, budget = budget,
        )
    }

    private fun resolveMutationErrorCode(status: AgentPlaylistMutationStatus, backendErrorCode: String?): String? =
        when (status) {
            AgentPlaylistMutationStatus.CREATED,
            AgentPlaylistMutationStatus.COMPLETED,
            AgentPlaylistMutationStatus.ALREADY_COMPLETED,
            -> null
            AgentPlaylistMutationStatus.PARTIAL -> backendErrorCode ?: AgentToolErrorCodes.PARTIAL_FAILURE
            AgentPlaylistMutationStatus.UNVERIFIED -> backendErrorCode ?: AgentToolErrorCodes.UNVERIFIED_MUTATION
            AgentPlaylistMutationStatus.RATE_LIMITED -> backendErrorCode ?: AgentToolErrorCodes.RATE_LIMITED
            AgentPlaylistMutationStatus.REQUIRES_VERIFICATION -> backendErrorCode ?: AgentToolErrorCodes.REQUIRES_VERIFICATION
            AgentPlaylistMutationStatus.ACCOUNT_CHANGED -> backendErrorCode ?: AgentToolErrorCodes.ACCOUNT_CHANGED
            AgentPlaylistMutationStatus.FAILED -> backendErrorCode ?: AutomationErrorCodes.EXECUTION_FAILED
        }

    companion object {
        const val ARG_SERVER_ID: String = "serverId"
        const val ARG_ACCOUNT_REF: String = "accountRef"
        const val ARG_QUERY: String = "query"
        const val ARG_PAGE: String = "page"
        const val ARG_LIMIT: String = "limit"
        const val ARG_PLAYLIST_ID: String = "playlistId"
        const val ARG_NAME: String = "name"
        const val ARG_SONG_IDS: String = "songIds"
        const val ARG_ADD_SONG_IDS: String = "addSongIds"
        const val ARG_REMOVE_SONG_IDS: String = "removeSongIds"
        const val ARG_OPEN_AFTER_WRITE: String = "openAfterWrite"
        const val ARG_ALLOW_SERVER_SWITCH: String = "allowServerSwitch"

        fun createForTesting(
            sessionManager: AdbAutomationSessionManager,
            lifecycleGuard: AutomationLifecycleGuard,
            payloadCache: SourcePayloadSessionCache,
            ledgerStore: AgentMutationLedgerStore,
            backend: AgentPlaylistBackend? = null,
            hostBridge: UiAutomationHostBridge? = null,
        ): AgentPluginToolDispatcher = AgentPluginToolDispatcher(
            sessionManager = sessionManager,
            lifecycleGuard = lifecycleGuard,
            payloadCache = payloadCache,
            ledgerStore = ledgerStore,
            backend = backend,
            hostBridge = hostBridge,
        )
    }
}
