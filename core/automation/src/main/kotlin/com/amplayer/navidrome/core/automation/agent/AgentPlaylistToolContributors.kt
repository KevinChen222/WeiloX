package com.amplayer.navidrome.core.automation.agent

import com.amplayer.navidrome.core.automation.navigation.UiTargetParamSpec
import com.amplayer.navidrome.core.automation.registry.AutomationToolContributor
import com.amplayer.navidrome.core.automation.registry.AutomationToolDescriptor
import com.amplayer.navidrome.core.automation.registry.AutomationToolRequest
import com.amplayer.navidrome.core.automation.registry.AutomationToolResult
import com.amplayer.navidrome.core.automation.registry.ToolSideEffectLevel
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope

/**
 * Factory creating the six multibound [AutomationToolContributor] registrations so `/v1/tools`
 * advertises exact parameter schemas, required scopes, and side-effect levels automatically.
 */
object AgentPlaylistToolContributors {

    private class DelegatingPlaylistToolContributor(
        override val descriptor: AutomationToolDescriptor,
        private val dispatcher: AgentPluginToolDispatcher,
    ) : AutomationToolContributor {
        override suspend fun invoke(request: AutomationToolRequest): AutomationToolResult =
            dispatcher.invokeAsToolResult(request)
    }

    fun listSources(dispatcher: AgentPluginToolDispatcher): AutomationToolContributor =
        DelegatingPlaylistToolContributor(
            descriptor = AutomationToolDescriptor(
                id = AgentPlaylistToolNames.LIST_SOURCES,
                description = "List configured music sources with sanitized capability flags and granted playlist permissions",
                parametersSchema = emptyList(),
                returnSchema = "AgentToolResultDto(itemsJson=List<AgentSourceSummaryDto>)",
                requiredScopes = listOf(AdbAutomationScope.PLAYLIST_READ.wireName),
                sideEffectLevel = ToolSideEffectLevel.READ_ONLY.wireName,
            ),
            dispatcher = dispatcher,
        )

    fun searchCatalog(dispatcher: AgentPluginToolDispatcher): AutomationToolContributor =
        DelegatingPlaylistToolContributor(
            descriptor = AutomationToolDescriptor(
                id = AgentPlaylistToolNames.SEARCH_CATALOG,
                description = "Search tracks in an authorized source/account and cache opaque track references in host memory",
                parametersSchema = listOf(
                    param(AgentPluginToolDispatcher.ARG_SERVER_ID, required = true, desc = "Target source serverId"),
                    param(AgentPluginToolDispatcher.ARG_ACCOUNT_REF, required = true, desc = "Authorized accountRef for the source"),
                    param(AgentPluginToolDispatcher.ARG_QUERY, required = true, desc = "Track search query"),
                    param(AgentPluginToolDispatcher.ARG_PAGE, type = "int", desc = "1-based page index (max 3)"),
                    param(AgentPluginToolDispatcher.ARG_LIMIT, type = "int", desc = "Maximum tracks per page (1..50)"),
                ),
                returnSchema = "AgentToolResultDto(itemsJson=AgentSearchPageDto)",
                requiredScopes = listOf(AdbAutomationScope.PLAYLIST_READ.wireName),
                sideEffectLevel = ToolSideEffectLevel.READ_ONLY.wireName,
            ),
            dispatcher = dispatcher,
        )

    fun listUserPlaylists(dispatcher: AgentPluginToolDispatcher): AutomationToolContributor =
        DelegatingPlaylistToolContributor(
            descriptor = AutomationToolDescriptor(
                id = AgentPlaylistToolNames.LIST_USER_PLAYLISTS,
                description = "List playlists belonging to an authorized source/account",
                parametersSchema = listOf(
                    param(AgentPluginToolDispatcher.ARG_SERVER_ID, required = true, desc = "Target source serverId"),
                    param(AgentPluginToolDispatcher.ARG_ACCOUNT_REF, required = true, desc = "Authorized accountRef for the source"),
                    param(AgentPluginToolDispatcher.ARG_PAGE, type = "int", desc = "1-based page index (max 5)"),
                    param(AgentPluginToolDispatcher.ARG_LIMIT, type = "int", desc = "Maximum playlists per page (1..100)"),
                ),
                returnSchema = "AgentToolResultDto(itemsJson=AgentPlaylistsPageDto)",
                requiredScopes = listOf(AdbAutomationScope.PLAYLIST_READ.wireName),
                sideEffectLevel = ToolSideEffectLevel.READ_ONLY.wireName,
            ),
            dispatcher = dispatcher,
        )

    fun getPlaylistTracks(dispatcher: AgentPluginToolDispatcher): AutomationToolContributor =
        DelegatingPlaylistToolContributor(
            descriptor = AutomationToolDescriptor(
                id = AgentPlaylistToolNames.GET_PLAYLIST_TRACKS,
                description = "Read paginated tracks of an authorized playlist and cache opaque track references in host memory",
                parametersSchema = listOf(
                    param(AgentPluginToolDispatcher.ARG_SERVER_ID, required = true, desc = "Target source serverId"),
                    param(AgentPluginToolDispatcher.ARG_ACCOUNT_REF, required = true, desc = "Authorized accountRef for the source"),
                    param(AgentPluginToolDispatcher.ARG_PLAYLIST_ID, required = true, desc = "Target playlist identifier"),
                    param(AgentPluginToolDispatcher.ARG_PAGE, type = "int", desc = "1-based page index (max 5)"),
                    param(AgentPluginToolDispatcher.ARG_LIMIT, type = "int", desc = "Maximum tracks per page (1..100)"),
                ),
                returnSchema = "AgentToolResultDto(itemsJson=AgentPlaylistTracksPageDto)",
                requiredScopes = listOf(AdbAutomationScope.PLAYLIST_READ.wireName),
                sideEffectLevel = ToolSideEffectLevel.READ_ONLY.wireName,
            ),
            dispatcher = dispatcher,
        )

    fun createPlaylist(dispatcher: AgentPluginToolDispatcher): AutomationToolContributor =
        DelegatingPlaylistToolContributor(
            descriptor = AutomationToolDescriptor(
                id = AgentPlaylistToolNames.CREATE_PLAYLIST,
                description = "Create a remote playlist with optional cached track IDs, idempotency ledger protection, and optional post-write navigation",
                parametersSchema = listOf(
                    param(AgentPluginToolDispatcher.ARG_SERVER_ID, required = true, desc = "Target source serverId"),
                    param(AgentPluginToolDispatcher.ARG_ACCOUNT_REF, required = true, desc = "Authorized accountRef for the source"),
                    param(AgentPluginToolDispatcher.ARG_NAME, required = true, desc = "New playlist name"),
                    param(AgentPluginToolDispatcher.ARG_SONG_IDS, type = "string_list", desc = "Optional cached songIds (JSON array or comma-separated)"),
                    param(AgentPluginToolDispatcher.ARG_OPEN_AFTER_WRITE, type = "bool", desc = "Navigate to created playlist when permitted (default true)"),
                    param(AgentPluginToolDispatcher.ARG_ALLOW_SERVER_SWITCH, type = "bool", desc = "Allow switching active source when navigating (default false)"),
                ),
                returnSchema = "AgentToolResultDto",
                requiredScopes = listOf(AdbAutomationScope.PLAYLIST_WRITE.wireName),
                sideEffectLevel = ToolSideEffectLevel.REMOTE_WRITE.wireName,
            ),
            dispatcher = dispatcher,
        )

    fun modifyPlaylistTracks(dispatcher: AgentPluginToolDispatcher): AutomationToolContributor =
        DelegatingPlaylistToolContributor(
            descriptor = AutomationToolDescriptor(
                id = AgentPlaylistToolNames.MODIFY_PLAYLIST_TRACKS,
                description = "Add or remove tracks on an authorized editable playlist with duplicate-name disambiguation and idempotency ledger protection",
                parametersSchema = listOf(
                    param(AgentPluginToolDispatcher.ARG_SERVER_ID, required = true, desc = "Target source serverId"),
                    param(AgentPluginToolDispatcher.ARG_ACCOUNT_REF, required = true, desc = "Authorized accountRef for the source"),
                    param(AgentPluginToolDispatcher.ARG_PLAYLIST_ID, desc = "Target playlist identifier (preferred over name)"),
                    param(AgentPluginToolDispatcher.ARG_NAME, desc = "Exact playlist name when playlistId is omitted"),
                    param(AgentPluginToolDispatcher.ARG_ADD_SONG_IDS, type = "string_list", desc = "Cached songIds to add (alias: songIds)"),
                    param(AgentPluginToolDispatcher.ARG_REMOVE_SONG_IDS, type = "string_list", desc = "songIds to remove"),
                    param(AgentPluginToolDispatcher.ARG_OPEN_AFTER_WRITE, type = "bool", desc = "Navigate to playlist when permitted (default true)"),
                    param(AgentPluginToolDispatcher.ARG_ALLOW_SERVER_SWITCH, type = "bool", desc = "Allow switching active source when navigating (default false)"),
                ),
                returnSchema = "AgentToolResultDto",
                requiredScopes = listOf(AdbAutomationScope.PLAYLIST_WRITE.wireName),
                sideEffectLevel = ToolSideEffectLevel.REMOTE_WRITE.wireName,
            ),
            dispatcher = dispatcher,
        )

    fun createAll(dispatcher: AgentPluginToolDispatcher): Set<AutomationToolContributor> = linkedSetOf(
        listSources(dispatcher),
        searchCatalog(dispatcher),
        listUserPlaylists(dispatcher),
        getPlaylistTracks(dispatcher),
        createPlaylist(dispatcher),
        modifyPlaylistTracks(dispatcher),
    )

    private fun param(
        name: String,
        type: String = "string",
        required: Boolean = false,
        desc: String = "",
    ): UiTargetParamSpec = UiTargetParamSpec(
        name = name,
        type = type,
        required = required,
        description = desc,
    )
}
