package com.amplayer.navidrome.core.automation.agent

import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.PlaylistScopeOperation
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import java.util.Locale
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString

internal enum class AgentSourceCapability {
    SEARCH, LIST_PLAYLISTS, GET_PLAYLIST_TRACKS, CREATE_PLAYLIST, MODIFY_PLAYLIST_TRACKS,
}

/**
 * Internal helper encapsulating read-only playlist tool handlers, source pre-flight validation,
 * sanitized DTO projection, and scalar/JSON argument parsing for [AgentPluginToolDispatcher].
 */
internal class AgentPluginReadToolSupport(
    private val sessionManager: AdbAutomationSessionManager,
    private val payloadCache: SourcePayloadSessionCache,
) {
    suspend fun handleListSources(
        requestId: String,
        activeBackend: AgentPlaylistBackend,
    ): AgentToolResultDto {
        if (!sessionManager.hasScope(AdbAutomationScope.PLAYLIST_READ)) {
            return errorDto(
                requestId, AgentPlaylistToolNames.LIST_SOURCES, AutomationErrorCodes.SCOPE_DENIED,
                "Missing required scope: ${AdbAutomationScope.PLAYLIST_READ.wireName}",
            )
        }
        val budget = AgentTaskBudget()
        val sources = runSuspendCatching { activeBackend.listSources() }.getOrElse { err ->
            return errorDto(
                requestId, AgentPlaylistToolNames.LIST_SOURCES, AutomationErrorCodes.EXECUTION_FAILED,
                err.message ?: "Failed to list sources", budget = budget,
            )
        }
        val dtos = sources.map { source ->
            val ref = source.accountRef?.trim()?.takeIf { it.isNotEmpty() }
            val perms = if (ref == null) {
                AgentGrantedPlaylistPermissionsDto()
            } else {
                AgentGrantedPlaylistPermissionsDto(
                    canRead = sessionManager.isPlaylistOperationAllowed(source.serverId, ref, PlaylistScopeOperation.READ),
                    canWrite = sessionManager.isPlaylistOperationAllowed(source.serverId, ref, PlaylistScopeOperation.WRITE),
                    canNavigateAfterWrite = sessionManager.isPlaylistOperationAllowed(source.serverId, ref, PlaylistScopeOperation.NAVIGATE_AFTER_WRITE),
                )
            }
            AgentSourceSummaryDto(
                serverId = source.serverId,
                name = source.name,
                sourceKind = source.sourceKind,
                pluginId = source.pluginId,
                accountRef = ref,
                isLoggedIn = source.isLoggedIn,
                isActive = source.isActive,
                capabilities = AgentSourceCapabilitiesDto(
                    canSearch = source.canSearch,
                    canListPlaylists = source.canListPlaylists,
                    canGetPlaylistTracks = source.canGetPlaylistTracks,
                    canCreatePlaylist = source.canCreatePlaylist,
                    canModifyPlaylistTracks = source.canModifyPlaylistTracks,
                    isReadOnly = source.isReadOnly,
                ),
                grantedPermissions = perms,
            )
        }
        return AgentToolResultDto(
            requestId = requestId,
            tool = AgentPlaylistToolNames.LIST_SOURCES,
            ok = true,
            budgetUsed = budget.toUsageDto(),
            itemsJson = AutomationJson.encodeToString(dtos),
        )
    }

    suspend fun handleSearchCatalog(
        requestId: String,
        arguments: Map<String, String>,
        activeBackend: AgentPlaylistBackend,
    ): AgentToolResultDto {
        val tool = AgentPlaylistToolNames.SEARCH_CATALOG
        val serverId = requiredArg(arguments, AgentPluginToolDispatcher.ARG_SERVER_ID)
            ?: return errorDto(requestId, tool, AgentToolErrorCodes.INVALID_ARGUMENT, "Missing required parameter 'serverId'")
        val accountRef = requiredArg(arguments, AgentPluginToolDispatcher.ARG_ACCOUNT_REF)
            ?: return errorDto(requestId, tool, AgentToolErrorCodes.INVALID_ARGUMENT, "Missing required parameter 'accountRef'", serverId = serverId)
        val query = requiredArg(arguments, AgentPluginToolDispatcher.ARG_QUERY)
            ?: return errorDto(requestId, tool, AgentToolErrorCodes.INVALID_ARGUMENT, "Missing required parameter 'query'", serverId = serverId, accountRef = accountRef)
        val page = parsePositiveInt(arguments[AgentPluginToolDispatcher.ARG_PAGE], 1)
            ?: return errorDto(requestId, tool, AgentToolErrorCodes.INVALID_ARGUMENT, "Parameter 'page' must be a positive integer", serverId = serverId, accountRef = accountRef)
        val limit = (parsePositiveInt(arguments[AgentPluginToolDispatcher.ARG_LIMIT], DEFAULT_SEARCH_LIMIT)
            ?: return errorDto(requestId, tool, AgentToolErrorCodes.INVALID_ARGUMENT, "Parameter 'limit' must be a positive integer", serverId = serverId, accountRef = accountRef))
            .coerceIn(1, MAX_SEARCH_LIMIT)
        if (!sessionManager.isPlaylistOperationAllowed(serverId, accountRef, PlaylistScopeOperation.READ)) {
            return errorDto(requestId, tool, AutomationErrorCodes.SCOPE_DENIED, "Playlist read scope is not granted for this source/account", serverId = serverId, accountRef = accountRef)
        }
        val budget = AgentTaskBudget()
        if (page > budget.maxSearchPages || !budget.tryConsumeSearchPage()) {
            return errorDto(requestId, tool, AgentToolErrorCodes.BUDGET_EXCEEDED, "Search page $page exceeds task budget (${budget.maxSearchPages})", serverId = serverId, accountRef = accountRef, budget = budget)
        }
        preflightSource(requestId, tool, activeBackend, serverId, accountRef, AgentSourceCapability.SEARCH, isWrite = false, budget = budget)?.let { return it }

        val result = runSuspendCatching {
            activeBackend.searchCatalog(serverId, accountRef, query, page, limit, budget)
        }.getOrElse { err ->
            return errorDto(requestId, tool, AutomationErrorCodes.EXECUTION_FAILED, err.message ?: "Catalog search failed", serverId = serverId, accountRef = accountRef, budget = budget)
        }
        result.failureKind?.let { kind ->
            return mapReadFailure(requestId, tool, serverId, accountRef, kind, result.retryAfterMs, result.unknownRecovery, result.errorCode, result.message, budget)
        }
        payloadCache.putTracks(serverId, accountRef, result.tracks)
        val sanitized = AgentSearchPageDto(serverId, accountRef, query, result.page, result.limit, result.hasMore, result.tracks.map(::toSanitizedTrackDto))
        return AgentToolResultDto(
            requestId = requestId, tool = tool, ok = true, serverId = serverId, accountRef = accountRef,
            budgetUsed = budget.toUsageDto(), itemsJson = AutomationJson.encodeToString(sanitized),
        )
    }

    suspend fun handleListUserPlaylists(
        requestId: String,
        arguments: Map<String, String>,
        activeBackend: AgentPlaylistBackend,
    ): AgentToolResultDto {
        val tool = AgentPlaylistToolNames.LIST_USER_PLAYLISTS
        val serverId = requiredArg(arguments, AgentPluginToolDispatcher.ARG_SERVER_ID)
            ?: return errorDto(requestId, tool, AgentToolErrorCodes.INVALID_ARGUMENT, "Missing required parameter 'serverId'")
        val accountRef = requiredArg(arguments, AgentPluginToolDispatcher.ARG_ACCOUNT_REF)
            ?: return errorDto(requestId, tool, AgentToolErrorCodes.INVALID_ARGUMENT, "Missing required parameter 'accountRef'", serverId = serverId)
        val page = parsePositiveInt(arguments[AgentPluginToolDispatcher.ARG_PAGE], 1)
            ?: return errorDto(requestId, tool, AgentToolErrorCodes.INVALID_ARGUMENT, "Parameter 'page' must be a positive integer", serverId = serverId, accountRef = accountRef)
        val limit = (parsePositiveInt(arguments[AgentPluginToolDispatcher.ARG_LIMIT], DEFAULT_PLAYLIST_LIMIT)
            ?: return errorDto(requestId, tool, AgentToolErrorCodes.INVALID_ARGUMENT, "Parameter 'limit' must be a positive integer", serverId = serverId, accountRef = accountRef))
            .coerceIn(1, MAX_PLAYLIST_LIMIT)
        if (!sessionManager.isPlaylistOperationAllowed(serverId, accountRef, PlaylistScopeOperation.READ)) {
            return errorDto(requestId, tool, AutomationErrorCodes.SCOPE_DENIED, "Playlist read scope is not granted for this source/account", serverId = serverId, accountRef = accountRef)
        }
        val budget = AgentTaskBudget()
        if (page > budget.maxPlaylistReadPages || !budget.tryConsumePlaylistReadPage()) {
            return errorDto(requestId, tool, AgentToolErrorCodes.BUDGET_EXCEEDED, "Playlist read page $page exceeds task budget (${budget.maxPlaylistReadPages})", serverId = serverId, accountRef = accountRef, budget = budget)
        }
        preflightSource(requestId, tool, activeBackend, serverId, accountRef, AgentSourceCapability.LIST_PLAYLISTS, isWrite = false, budget = budget)?.let { return it }

        val result = runSuspendCatching {
            activeBackend.listUserPlaylists(serverId, accountRef, page, limit, budget)
        }.getOrElse { err ->
            return errorDto(requestId, tool, AutomationErrorCodes.EXECUTION_FAILED, err.message ?: "Failed to list playlists", serverId = serverId, accountRef = accountRef, budget = budget)
        }
        result.failureKind?.let { kind ->
            return mapReadFailure(requestId, tool, serverId, accountRef, kind, result.retryAfterMs, result.unknownRecovery, result.errorCode, result.message, budget)
        }
        payloadCache.putPlaylists(serverId, accountRef, result.playlists)
        val sanitized = AgentPlaylistsPageDto(serverId, accountRef, result.page, result.limit, result.hasMore, result.playlists.map(::toSanitizedPlaylistDto))
        return AgentToolResultDto(
            requestId = requestId, tool = tool, ok = true, serverId = serverId, accountRef = accountRef,
            budgetUsed = budget.toUsageDto(), itemsJson = AutomationJson.encodeToString(sanitized),
        )
    }

    suspend fun handleGetPlaylistTracks(
        requestId: String,
        arguments: Map<String, String>,
        activeBackend: AgentPlaylistBackend,
    ): AgentToolResultDto {
        val tool = AgentPlaylistToolNames.GET_PLAYLIST_TRACKS
        val serverId = requiredArg(arguments, AgentPluginToolDispatcher.ARG_SERVER_ID)
            ?: return errorDto(requestId, tool, AgentToolErrorCodes.INVALID_ARGUMENT, "Missing required parameter 'serverId'")
        val accountRef = requiredArg(arguments, AgentPluginToolDispatcher.ARG_ACCOUNT_REF)
            ?: return errorDto(requestId, tool, AgentToolErrorCodes.INVALID_ARGUMENT, "Missing required parameter 'accountRef'", serverId = serverId)
        val playlistId = requiredArg(arguments, AgentPluginToolDispatcher.ARG_PLAYLIST_ID)
            ?: return errorDto(requestId, tool, AgentToolErrorCodes.INVALID_ARGUMENT, "Missing required parameter 'playlistId'", serverId = serverId, accountRef = accountRef)
        val page = parsePositiveInt(arguments[AgentPluginToolDispatcher.ARG_PAGE], 1)
            ?: return errorDto(requestId, tool, AgentToolErrorCodes.INVALID_ARGUMENT, "Parameter 'page' must be a positive integer", serverId = serverId, accountRef = accountRef)
        val limit = (parsePositiveInt(arguments[AgentPluginToolDispatcher.ARG_LIMIT], DEFAULT_PLAYLIST_LIMIT)
            ?: return errorDto(requestId, tool, AgentToolErrorCodes.INVALID_ARGUMENT, "Parameter 'limit' must be a positive integer", serverId = serverId, accountRef = accountRef))
            .coerceIn(1, MAX_PLAYLIST_LIMIT)
        if (!sessionManager.isPlaylistOperationAllowed(serverId, accountRef, PlaylistScopeOperation.READ, playlistId)) {
            return errorDto(requestId, tool, AutomationErrorCodes.SCOPE_DENIED, "Playlist read scope is not granted for this playlist", serverId = serverId, accountRef = accountRef, playlistId = playlistId)
        }
        if (payloadCache.resolvePlaylist(serverId, accountRef, playlistId) is PlaylistCacheLookupResult.SourceMismatch) {
            return errorDto(requestId, tool, AgentToolErrorCodes.SOURCE_MISMATCH, "Playlist '$playlistId' belongs to a different source or account", serverId = serverId, accountRef = accountRef, playlistId = playlistId)
        }
        val budget = AgentTaskBudget()
        if (page > budget.maxPlaylistReadPages || !budget.tryConsumePlaylistReadPage()) {
            return errorDto(requestId, tool, AgentToolErrorCodes.BUDGET_EXCEEDED, "Playlist read page $page exceeds task budget (${budget.maxPlaylistReadPages})", serverId = serverId, accountRef = accountRef, playlistId = playlistId, budget = budget)
        }
        preflightSource(requestId, tool, activeBackend, serverId, accountRef, AgentSourceCapability.GET_PLAYLIST_TRACKS, isWrite = false, budget = budget)?.let { return it }

        val result = runSuspendCatching {
            activeBackend.getPlaylistTracks(serverId, accountRef, playlistId, page, limit, budget)
        }.getOrElse { err ->
            return errorDto(requestId, tool, AutomationErrorCodes.EXECUTION_FAILED, err.message ?: "Failed to load playlist tracks", serverId = serverId, accountRef = accountRef, playlistId = playlistId, budget = budget)
        }
        result.failureKind?.let { kind ->
            return mapReadFailure(requestId, tool, serverId, accountRef, kind, result.retryAfterMs, result.unknownRecovery, result.errorCode, result.message, budget, playlistId = playlistId)
        }
        payloadCache.putTracks(serverId, accountRef, result.tracks)
        val sanitized = AgentPlaylistTracksPageDto(serverId, accountRef, result.playlistId, result.playlistName, result.page, result.limit, result.hasMore, result.tracks.map(::toSanitizedTrackDto))
        return AgentToolResultDto(
            requestId = requestId, tool = tool, ok = true, serverId = serverId, accountRef = accountRef,
            playlistId = result.playlistId, name = result.playlistName, budgetUsed = budget.toUsageDto(),
            itemsJson = AutomationJson.encodeToString(sanitized),
        )
    }

    suspend fun preflightSource(
        requestId: String,
        tool: String,
        activeBackend: AgentPlaylistBackend,
        serverId: String,
        accountRef: String,
        requiredCapability: AgentSourceCapability,
        isWrite: Boolean,
        budget: AgentTaskBudget,
    ): AgentToolResultDto? {
        val currentRef = runSuspendCatching { activeBackend.currentAccountRef(serverId) }.getOrElse { err ->
            return errorDto(requestId, tool, AutomationErrorCodes.EXECUTION_FAILED, err.message ?: "Failed to verify active account", serverId = serverId, accountRef = accountRef, mutationStatus = if (isWrite) AgentPlaylistMutationStatus.FAILED else null, budget = budget)
        }?.trim()?.takeIf { it.isNotEmpty() }
        if (currentRef != accountRef) {
            payloadCache.onAccountChanged(serverId, currentRef)
            sessionManager.onServerAccountChanged(serverId, currentRef)
            return errorDto(requestId, tool, AgentToolErrorCodes.ACCOUNT_CHANGED, "Active account for '$serverId' changed or logged out", serverId = serverId, accountRef = accountRef, mutationStatus = AgentPlaylistMutationStatus.ACCOUNT_CHANGED, budget = budget)
        }
        val source = runSuspendCatching { activeBackend.listSources() }.getOrElse { emptyList() }
            .firstOrNull { it.serverId == serverId }
        if (source != null) {
            if (!source.isLoggedIn) {
                return errorDto(requestId, tool, AgentToolErrorCodes.REQUIRES_LOGIN, "Source '$serverId' requires login before playlist operations", serverId = serverId, accountRef = accountRef, mutationStatus = if (isWrite) AgentPlaylistMutationStatus.FAILED else null, budget = budget)
            }
            val supported = when (requiredCapability) {
                AgentSourceCapability.SEARCH -> source.canSearch
                AgentSourceCapability.LIST_PLAYLISTS -> source.canListPlaylists
                AgentSourceCapability.GET_PLAYLIST_TRACKS -> source.canGetPlaylistTracks
                AgentSourceCapability.CREATE_PLAYLIST -> source.canCreatePlaylist
                AgentSourceCapability.MODIFY_PLAYLIST_TRACKS -> source.canModifyPlaylistTracks
            }
            if (!supported) {
                return errorDto(requestId, tool, AgentToolErrorCodes.CAPABILITY_UNSUPPORTED, "Source '$serverId' does not support '$tool'", serverId = serverId, accountRef = accountRef, mutationStatus = if (isWrite) AgentPlaylistMutationStatus.FAILED else null, budget = budget)
            }
        }
        val rateLimit = runSuspendCatching { activeBackend.isRateLimited(serverId) }.getOrElse { AgentRateLimitState() }
        if (rateLimit.isCoolingDown) {
            return AgentToolResultDto(
                requestId = requestId, tool = tool, ok = false, mutationStatus = AgentPlaylistMutationStatus.RATE_LIMITED,
                serverId = serverId, accountRef = accountRef, budgetUsed = budget.toUsageDto(),
                retryAfterMs = rateLimit.remainingCooldownMs.coerceAtLeast(0L),
                unknownRecovery = rateLimit.unknownRecovery, errorCode = AgentToolErrorCodes.RATE_LIMITED,
                message = rateLimit.reason ?: "Source '$serverId' is cooling down after rate limit",
            )
        }
        return null
    }

    fun mapReadFailure(
        requestId: String,
        tool: String,
        serverId: String,
        accountRef: String,
        kind: AgentBackendFailureKind,
        retryAfterMs: Long?,
        unknownRecovery: Boolean,
        errorCode: String?,
        message: String?,
        budget: AgentTaskBudget,
        playlistId: String? = null,
    ): AgentToolResultDto {
        if (kind == AgentBackendFailureKind.ACCOUNT_CHANGED) {
            payloadCache.onAccountChanged(serverId, newAccountRef = null)
            sessionManager.onServerAccountChanged(serverId, newAccountRef = null)
        }
        val status = when (kind) {
            AgentBackendFailureKind.RATE_LIMITED -> AgentPlaylistMutationStatus.RATE_LIMITED
            AgentBackendFailureKind.REQUIRES_VERIFICATION -> AgentPlaylistMutationStatus.REQUIRES_VERIFICATION
            AgentBackendFailureKind.ACCOUNT_CHANGED -> AgentPlaylistMutationStatus.ACCOUNT_CHANGED
            AgentBackendFailureKind.UNVERIFIED -> AgentPlaylistMutationStatus.UNVERIFIED
            else -> null
        }
        val resolvedCode = errorCode ?: when (kind) {
            AgentBackendFailureKind.RATE_LIMITED -> AgentToolErrorCodes.RATE_LIMITED
            AgentBackendFailureKind.REQUIRES_VERIFICATION -> AgentToolErrorCodes.REQUIRES_VERIFICATION
            AgentBackendFailureKind.REQUIRES_LOGIN -> AgentToolErrorCodes.REQUIRES_LOGIN
            AgentBackendFailureKind.CAPABILITY_UNSUPPORTED -> AgentToolErrorCodes.CAPABILITY_UNSUPPORTED
            AgentBackendFailureKind.ACCOUNT_CHANGED -> AgentToolErrorCodes.ACCOUNT_CHANGED
            AgentBackendFailureKind.BUDGET_EXCEEDED -> AgentToolErrorCodes.BUDGET_EXCEEDED
            AgentBackendFailureKind.UNVERIFIED -> AgentToolErrorCodes.UNVERIFIED_MUTATION
            AgentBackendFailureKind.FAILED -> AutomationErrorCodes.EXECUTION_FAILED
        }
        return AgentToolResultDto(
            requestId = requestId, tool = tool, ok = false, mutationStatus = status,
            serverId = serverId, accountRef = accountRef, playlistId = playlistId,
            budgetUsed = budget.toUsageDto(), retryAfterMs = retryAfterMs, unknownRecovery = unknownRecovery,
            errorCode = resolvedCode, message = message ?: "Tool '$tool' failed with $resolvedCode",
        )
    }

    fun toSanitizedTrackDto(track: AgentResolvedTrack): AgentTrackSummaryDto = AgentTrackSummaryDto(
        songId = track.songId, title = track.title, artist = track.artist, album = track.album,
        durationSec = track.durationSec, serverId = track.serverId, accountRef = track.accountRef,
    )

    fun toSanitizedPlaylistDto(playlist: AgentPlaylistSummary): AgentPlaylistSummaryDto = AgentPlaylistSummaryDto(
        playlistId = playlist.playlistId, name = playlist.name, trackCount = playlist.trackCount,
        isEditable = playlist.isEditable, serverId = playlist.serverId, accountRef = playlist.accountRef,
        description = playlist.description,
    )

    fun errorDto(
        requestId: String,
        tool: String,
        errorCode: String,
        message: String,
        serverId: String? = null,
        accountRef: String? = null,
        playlistId: String? = null,
        name: String? = null,
        mutationStatus: AgentPlaylistMutationStatus? = null,
        budget: AgentTaskBudget? = null,
    ): AgentToolResultDto = AgentToolResultDto(
        requestId = requestId, tool = tool, ok = false, mutationStatus = mutationStatus,
        serverId = serverId, accountRef = accountRef, playlistId = playlistId, name = name,
        budgetUsed = budget?.toUsageDto(), errorCode = errorCode, message = message,
    )

    fun requiredArg(arguments: Map<String, String>, key: String): String? =
        arguments[key]?.trim()?.takeIf { it.isNotEmpty() }

    fun parsePositiveInt(raw: String?, defaultValue: Int): Int? {
        val trimmed = raw?.trim()
        if (trimmed.isNullOrEmpty()) return defaultValue
        val parsed = trimmed.toIntOrNull() ?: return null
        return if (parsed > 0) parsed else null
    }

    fun parseBoolean(raw: String?, defaultValue: Boolean): Boolean {
        val normalized = raw?.trim()?.lowercase(Locale.ROOT) ?: return defaultValue
        return when (normalized) {
            "true", "1", "yes" -> true
            "false", "0", "no" -> false
            else -> defaultValue
        }
    }

    fun parseIdList(raw: String?): List<String>? {
        val trimmed = raw?.trim()
        if (trimmed.isNullOrEmpty()) return emptyList()
        return if (trimmed.startsWith("[")) {
            try {
                AutomationJson.decodeFromString<List<String>>(trimmed).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            } catch (_: SerializationException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
        } else {
            trimmed.split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        }
    }

    companion object {
        const val DEFAULT_SEARCH_LIMIT: Int = 20
        const val MAX_SEARCH_LIMIT: Int = 50
        const val DEFAULT_PLAYLIST_LIMIT: Int = 50
        const val MAX_PLAYLIST_LIMIT: Int = 100
    }
}
