package com.amplayer.navidrome.core.automation.agent

import java.util.Locale
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Canonical tool identifiers for host-audited agent playlist automation tools.
 */
object AgentPlaylistToolNames {
    const val LIST_SOURCES: String = "list_sources"
    const val SEARCH_CATALOG: String = "search_catalog"
    const val LIST_USER_PLAYLISTS: String = "list_user_playlists"
    const val GET_PLAYLIST_TRACKS: String = "get_playlist_tracks"
    const val CREATE_PLAYLIST: String = "create_playlist"
    const val MODIFY_PLAYLIST_TRACKS: String = "modify_playlist_tracks"

    val READ_TOOLS: Set<String> = setOf(
        LIST_SOURCES,
        SEARCH_CATALOG,
        LIST_USER_PLAYLISTS,
        GET_PLAYLIST_TRACKS,
    )

    val WRITE_TOOLS: Set<String> = setOf(
        CREATE_PLAYLIST,
        MODIFY_PLAYLIST_TRACKS,
    )

    val ALL: Set<String> = READ_TOOLS + WRITE_TOOLS
}

/**
 * Machine-readable error codes emitted by agent playlist tools.
 */
object AgentToolErrorCodes {
    const val UNKNOWN_TRACK_REF: String = "unknown_track_ref"
    const val UNKNOWN_PLAYLIST_REF: String = "unknown_playlist_ref"
    const val SOURCE_MISMATCH: String = "source_mismatch"
    const val REQUEST_ID_CONFLICT: String = "request_id_conflict"
    const val ACCOUNT_CHANGED: String = "account_changed"
    const val RATE_LIMITED: String = "rate_limited"
    const val CAPABILITY_UNSUPPORTED: String = "capability_unsupported"
    const val AMBIGUOUS_PLAYLIST: String = "ambiguous_playlist"
    const val REQUIRES_VERIFICATION: String = "requires_verification"
    const val REQUIRES_LOGIN: String = "requires_login"
    const val BUDGET_EXCEEDED: String = "budget_exceeded"
    const val BACKEND_UNAVAILABLE: String = "backend_unavailable"
    const val UNVERIFIED_MUTATION: String = "unverified_mutation"
    const val PARTIAL_FAILURE: String = "partial_failure"
    const val INVALID_ARGUMENT: String = "invalid_argument"
}

/**
 * HTTP request budget usage reported on every agent tool invocation.
 */
@Serializable
data class AgentBudgetUsageDto(
    val httpRequests: Int,
    val maxHttpRequests: Int,
)

/**
 * Transaction state of a playlist mutation tool call, strictly separated from post-write UI navigation.
 */
@Serializable
enum class AgentPlaylistMutationStatus(val wireName: String) {
    @SerialName("created")
    CREATED("created"),

    @SerialName("completed")
    COMPLETED("completed"),

    @SerialName("already_completed")
    ALREADY_COMPLETED("already_completed"),

    @SerialName("partial")
    PARTIAL("partial"),

    @SerialName("unverified")
    UNVERIFIED("unverified"),

    @SerialName("rate_limited")
    RATE_LIMITED("rate_limited"),

    @SerialName("requires_verification")
    REQUIRES_VERIFICATION("requires_verification"),

    @SerialName("account_changed")
    ACCOUNT_CHANGED("account_changed"),

    @SerialName("failed")
    FAILED("failed"),
    ;

    val isCommittedSuccess: Boolean
        get() = this == CREATED || this == COMPLETED || this == ALREADY_COMPLETED

    companion object {
        private val byWireName: Map<String, AgentPlaylistMutationStatus> =
            entries.associateBy { it.wireName }

        fun fromWireName(raw: String?): AgentPlaylistMutationStatus? =
            raw?.trim()?.lowercase(Locale.ROOT)?.let(byWireName::get)
    }
}

/**
 * Post-write UI navigation outcome reported independently from [AgentPlaylistMutationStatus].
 */
@Serializable
enum class AgentPostWriteNavigationStatus(val wireName: String) {
    @SerialName("not_requested")
    NOT_REQUESTED("not_requested"),

    @SerialName("navigated")
    NAVIGATED("navigated"),

    @SerialName("skipped_no_scope")
    SKIPPED_NO_SCOPE("skipped_no_scope"),

    @SerialName("skipped_background")
    SKIPPED_BACKGROUND("skipped_background"),

    @SerialName("skipped_locked")
    SKIPPED_LOCKED("skipped_locked"),

    @SerialName("skipped_blocking_dialog")
    SKIPPED_BLOCKING_DIALOG("skipped_blocking_dialog"),

    @SerialName("skipped_server_switch_disallowed")
    SKIPPED_SERVER_SWITCH_DISALLOWED("skipped_server_switch_disallowed"),

    @SerialName("failed")
    FAILED("failed"),
    ;

    companion object {
        private val byWireName: Map<String, AgentPostWriteNavigationStatus> =
            entries.associateBy { it.wireName }

        fun fromWireName(raw: String?): AgentPostWriteNavigationStatus? =
            raw?.trim()?.lowercase(Locale.ROOT)?.let(byWireName::get)
    }
}

/**
 * Sanitized capability summary exposed per source in `list_sources`.
 */
@Serializable
data class AgentSourceCapabilitiesDto(
    val canSearch: Boolean = false,
    val canListPlaylists: Boolean = false,
    val canGetPlaylistTracks: Boolean = false,
    val canCreatePlaylist: Boolean = false,
    val canModifyPlaylistTracks: Boolean = false,
    val isReadOnly: Boolean = true,
)

/**
 * Per-(serverId, accountRef) playlist permissions currently granted in the active session.
 */
@Serializable
data class AgentGrantedPlaylistPermissionsDto(
    val canRead: Boolean = false,
    val canWrite: Boolean = false,
    val canNavigateAfterWrite: Boolean = false,
)

/**
 * Sanitized source summary returned inside `list_sources` `itemsJson`.
 * Never includes credentials, cookies, tokens, or plugin runtime variables.
 */
@Serializable
data class AgentSourceSummaryDto(
    val serverId: String,
    val name: String,
    val sourceKind: String,
    val pluginId: String? = null,
    val accountRef: String? = null,
    val isLoggedIn: Boolean = false,
    val isActive: Boolean = false,
    val capabilities: AgentSourceCapabilitiesDto = AgentSourceCapabilitiesDto(),
    val grantedPermissions: AgentGrantedPlaylistPermissionsDto = AgentGrantedPlaylistPermissionsDto(),
)

/**
 * Sanitized track summary returned inside read tool `itemsJson`.
 * Plugin opaque payloads stay in host memory and are never serialized here.
 */
@Serializable
data class AgentTrackSummaryDto(
    val songId: String,
    val title: String,
    val artist: String = "",
    val album: String = "",
    val durationSec: Int = 0,
    val serverId: String,
    val accountRef: String,
)

/**
 * Sanitized playlist summary returned inside read tool `itemsJson`.
 */
@Serializable
data class AgentPlaylistSummaryDto(
    val playlistId: String,
    val name: String,
    val trackCount: Int = 0,
    val isEditable: Boolean = true,
    val serverId: String,
    val accountRef: String,
    val description: String? = null,
)

/**
 * Paginated search response embedded in `search_catalog` `itemsJson`.
 */
@Serializable
data class AgentSearchPageDto(
    val serverId: String,
    val accountRef: String,
    val query: String,
    val page: Int,
    val limit: Int,
    val hasMore: Boolean,
    val items: List<AgentTrackSummaryDto> = emptyList(),
)

/**
 * Paginated playlist list embedded in `list_user_playlists` `itemsJson`.
 */
@Serializable
data class AgentPlaylistsPageDto(
    val serverId: String,
    val accountRef: String,
    val page: Int,
    val limit: Int,
    val hasMore: Boolean,
    val items: List<AgentPlaylistSummaryDto> = emptyList(),
)

/**
 * Paginated playlist tracks response embedded in `get_playlist_tracks` `itemsJson`.
 */
@Serializable
data class AgentPlaylistTracksPageDto(
    val serverId: String,
    val accountRef: String,
    val playlistId: String,
    val playlistName: String? = null,
    val page: Int,
    val limit: Int,
    val hasMore: Boolean,
    val items: List<AgentTrackSummaryDto> = emptyList(),
)

/**
 * Unified result envelope returned by all host-audited agent playlist tools across ADB and MCP.
 */
@Serializable
data class AgentToolResultDto(
    val schemaVersion: Int = SCHEMA_VERSION,
    val requestId: String,
    val tool: String,
    val ok: Boolean,
    val mutationStatus: AgentPlaylistMutationStatus? = null,
    val navigationStatus: AgentPostWriteNavigationStatus? = null,
    val serverId: String? = null,
    val accountRef: String? = null,
    val playlistId: String? = null,
    val name: String? = null,
    val addedSongIds: List<String> = emptyList(),
    val skippedSongIds: List<String> = emptyList(),
    val removedSongIds: List<String> = emptyList(),
    val failedSongIds: List<String> = emptyList(),
    val unverifiedSongIds: List<String> = emptyList(),
    val budgetUsed: AgentBudgetUsageDto? = null,
    val retryAfterMs: Long? = null,
    val unknownRecovery: Boolean = false,
    val errorCode: String? = null,
    val message: String? = null,
    val itemsJson: String? = null,
) {
    companion object {
        const val SCHEMA_VERSION: Int = 1
    }
}
