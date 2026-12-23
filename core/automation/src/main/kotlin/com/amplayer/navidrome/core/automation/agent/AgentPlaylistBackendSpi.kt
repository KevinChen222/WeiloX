package com.amplayer.navidrome.core.automation.agent

/**
 * Per-task traffic and wait budget passed into [AgentPlaylistBackend] calls to bound upstream load.
 */
class AgentTaskBudget(
    val maxHttpRequests: Int = DEFAULT_MAX_HTTP_REQUESTS,
    val maxSearchPages: Int = DEFAULT_MAX_SEARCH_PAGES,
    val maxPlaylistReadPages: Int = DEFAULT_MAX_PLAYLIST_READ_PAGES,
    val maxTotalWaitMs: Long = DEFAULT_MAX_TOTAL_WAIT_MS,
) {
    private val lock = Any()
    private var usedHttpRequests: Int = 0
    private var usedSearchPages: Int = 0
    private var usedPlaylistReadPages: Int = 0
    private var usedWaitMs: Long = 0L

    init {
        require(maxHttpRequests > 0) { "maxHttpRequests must be positive" }
        require(maxSearchPages > 0) { "maxSearchPages must be positive" }
        require(maxPlaylistReadPages > 0) { "maxPlaylistReadPages must be positive" }
        require(maxTotalWaitMs >= 0L) { "maxTotalWaitMs must be non-negative" }
    }

    val httpRequestsUsed: Int get() = synchronized(lock) { usedHttpRequests }
    val searchPagesUsed: Int get() = synchronized(lock) { usedSearchPages }
    val playlistReadPagesUsed: Int get() = synchronized(lock) { usedPlaylistReadPages }
    val totalWaitMsUsed: Long get() = synchronized(lock) { usedWaitMs }

    fun remainingHttpRequests(): Int = synchronized(lock) { (maxHttpRequests - usedHttpRequests).coerceAtLeast(0) }
    fun isExhausted(): Boolean = synchronized(lock) { usedHttpRequests >= maxHttpRequests }

    fun tryConsumeHttpRequest(count: Int = 1): Boolean {
        require(count > 0) { "count must be positive" }
        return synchronized(lock) {
            if (usedHttpRequests + count > maxHttpRequests) false else {
                usedHttpRequests += count
                true
            }
        }
    }

    fun tryConsumeSearchPage(): Boolean = synchronized(lock) {
        if (usedSearchPages >= maxSearchPages) false else {
            usedSearchPages += 1
            true
        }
    }

    fun tryConsumePlaylistReadPage(): Boolean = synchronized(lock) {
        if (usedPlaylistReadPages >= maxPlaylistReadPages) false else {
            usedPlaylistReadPages += 1
            true
        }
    }

    fun tryConsumeWaitMs(waitMs: Long): Boolean {
        require(waitMs >= 0L) { "waitMs must be non-negative" }
        return synchronized(lock) {
            if (usedWaitMs + waitMs > maxTotalWaitMs) false else {
                usedWaitMs += waitMs
                true
            }
        }
    }

    fun toUsageDto(): AgentBudgetUsageDto = synchronized(lock) {
        AgentBudgetUsageDto(httpRequests = usedHttpRequests, maxHttpRequests = maxHttpRequests)
    }

    companion object {
        const val DEFAULT_MAX_HTTP_REQUESTS: Int = 20
        const val DEFAULT_MAX_SEARCH_PAGES: Int = 3
        const val DEFAULT_MAX_PLAYLIST_READ_PAGES: Int = 5
        const val DEFAULT_MAX_TOTAL_WAIT_MS: Long = 30_000L
    }
}

/**
 * Normalized failure category reported by [AgentPlaylistBackend] read operations.
 */
enum class AgentBackendFailureKind {
    RATE_LIMITED,
    REQUIRES_VERIFICATION,
    REQUIRES_LOGIN,
    CAPABILITY_UNSUPPORTED,
    ACCOUNT_CHANGED,
    BUDGET_EXCEEDED,
    UNVERIFIED,
    FAILED,
}

/**
 * Host source descriptor returned by [AgentPlaylistBackend.listSources].
 */
data class AgentSourceSummary(
    val serverId: String,
    val name: String,
    val sourceKind: String,
    val pluginId: String? = null,
    val accountRef: String? = null,
    val isLoggedIn: Boolean = false,
    val isActive: Boolean = false,
    val canSearch: Boolean = false,
    val canListPlaylists: Boolean = false,
    val canGetPlaylistTracks: Boolean = false,
    val canCreatePlaylist: Boolean = false,
    val canModifyPlaylistTracks: Boolean = false,
) {
    val isReadOnly: Boolean get() = !canCreatePlaylist && !canModifyPlaylistTracks
}

/**
 * Active rate-limit or risk-control cooldown state for a specific source.
 */
data class AgentRateLimitState(
    val isCoolingDown: Boolean = false,
    val remainingCooldownMs: Long = 0L,
    val unknownRecovery: Boolean = false,
    val reason: String? = null,
)

/**
 * Host-resolved track carrying an optional plugin [opaquePayloadJson] kept strictly in
 * [SourcePayloadSessionCache] memory and never serialized to agent callers.
 */
data class AgentResolvedTrack(
    val songId: String,
    val serverId: String,
    val accountRef: String,
    val title: String,
    val artist: String = "",
    val album: String = "",
    val durationSec: Int = 0,
    val opaquePayloadJson: String? = null,
) {
    override fun toString(): String =
        "AgentResolvedTrack(songId=$songId, serverId=$serverId, title=$title)"
}

/**
 * Host-resolved playlist metadata cached per `(serverId, accountRef)`.
 */
data class AgentPlaylistSummary(
    val playlistId: String,
    val serverId: String,
    val accountRef: String,
    val name: String,
    val trackCount: Int = 0,
    val isEditable: Boolean = true,
    val description: String? = null,
)

data class AgentSearchPage(
    val tracks: List<AgentResolvedTrack> = emptyList(),
    val page: Int = 1,
    val limit: Int = 20,
    val hasMore: Boolean = false,
    val failureKind: AgentBackendFailureKind? = null,
    val retryAfterMs: Long? = null,
    val unknownRecovery: Boolean = false,
    val errorCode: String? = null,
    val message: String? = null,
)

data class AgentPlaylistsPage(
    val playlists: List<AgentPlaylistSummary> = emptyList(),
    val page: Int = 1,
    val limit: Int = 50,
    val hasMore: Boolean = false,
    val failureKind: AgentBackendFailureKind? = null,
    val retryAfterMs: Long? = null,
    val unknownRecovery: Boolean = false,
    val errorCode: String? = null,
    val message: String? = null,
)

data class AgentPlaylistTracksPage(
    val playlistId: String,
    val playlistName: String? = null,
    val tracks: List<AgentResolvedTrack> = emptyList(),
    val page: Int = 1,
    val limit: Int = 50,
    val hasMore: Boolean = false,
    val failureKind: AgentBackendFailureKind? = null,
    val retryAfterMs: Long? = null,
    val unknownRecovery: Boolean = false,
    val errorCode: String? = null,
    val message: String? = null,
)

data class AgentCreatePlaylistOutcome(
    val status: AgentPlaylistMutationStatus,
    val playlistId: String? = null,
    val name: String? = null,
    val addedSongIds: List<String> = emptyList(),
    val skippedSongIds: List<String> = emptyList(),
    val failedSongIds: List<String> = emptyList(),
    val unverifiedSongIds: List<String> = emptyList(),
    val retryAfterMs: Long? = null,
    val unknownRecovery: Boolean = false,
    val errorCode: String? = null,
    val message: String? = null,
)

data class AgentModifyTracksOutcome(
    val status: AgentPlaylistMutationStatus,
    val playlistId: String,
    val name: String? = null,
    val addedSongIds: List<String> = emptyList(),
    val skippedSongIds: List<String> = emptyList(),
    val removedSongIds: List<String> = emptyList(),
    val failedSongIds: List<String> = emptyList(),
    val unverifiedSongIds: List<String> = emptyList(),
    val retryAfterMs: Long? = null,
    val unknownRecovery: Boolean = false,
    val errorCode: String? = null,
    val message: String? = null,
)

data class AgentPostWriteNavOutcome(
    val navigationStatus: AgentPostWriteNavigationStatus,
    val message: String? = null,
)

/**
 * Host SPI implemented outside `:core:automation` to execute audited playlist read/write/navigation
 * operations against active Subsonic or plugin sources without coupling `:core:automation` to `:app`.
 */
interface AgentPlaylistBackend {
    suspend fun listSources(): List<AgentSourceSummary>

    suspend fun currentAccountRef(serverId: String): String?

    suspend fun isRateLimited(serverId: String): AgentRateLimitState

    suspend fun searchCatalog(
        serverId: String,
        accountRef: String,
        query: String,
        page: Int,
        limit: Int,
        budget: AgentTaskBudget,
    ): AgentSearchPage

    suspend fun listUserPlaylists(
        serverId: String,
        accountRef: String,
        page: Int,
        limit: Int,
        budget: AgentTaskBudget,
    ): AgentPlaylistsPage

    suspend fun getPlaylistTracks(
        serverId: String,
        accountRef: String,
        playlistId: String,
        page: Int,
        limit: Int,
        budget: AgentTaskBudget,
    ): AgentPlaylistTracksPage

    suspend fun createPlaylist(
        serverId: String,
        accountRef: String,
        name: String,
        initialTracks: List<AgentResolvedTrack>,
        budget: AgentTaskBudget,
    ): AgentCreatePlaylistOutcome

    suspend fun modifyPlaylistTracks(
        serverId: String,
        accountRef: String,
        playlistId: String,
        addTracks: List<AgentResolvedTrack>,
        removeSongIds: List<String>,
        budget: AgentTaskBudget,
    ): AgentModifyTracksOutcome

    suspend fun navigateToPlaylistAfterWrite(
        serverId: String,
        playlistId: String,
        allowServerSwitch: Boolean,
    ): AgentPostWriteNavOutcome
}
