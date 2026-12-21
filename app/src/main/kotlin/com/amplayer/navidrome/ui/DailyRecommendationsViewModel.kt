package com.amplayer.navidrome.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.DailyRecommendationRollover
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.subsonic.ServerRepository
import com.amplayer.navidrome.data.recommendations.DAILY_RECOMMENDATIONS_ALGORITHM_VERSION
import com.amplayer.navidrome.data.recommendations.DailyBuild
import com.amplayer.navidrome.data.recommendations.DailyBuildKind
import com.amplayer.navidrome.data.recommendations.DailyClock
import com.amplayer.navidrome.data.recommendations.DailyRecommendationsData
import com.amplayer.navidrome.data.recommendations.DailyScope
import com.amplayer.navidrome.data.recommendations.DailySnapshot
import com.amplayer.navidrome.data.recommendations.DailySourceTransitions
import com.amplayer.navidrome.data.recommendations.RoomDailyRecommendationsData
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

internal fun dailyRecommendationFolderKey(server: ServerConfig): String = when {
    server.isLocalFolder -> "local"
    server.musicFolderId != null -> "folder:${server.musicFolderId}"
    else -> "all"
}

enum class DailyRecommendationMessage {
    WAITING_FOR_CATALOG, UNAVAILABLE, REFRESH_LIMIT, NOTHING_NEW, OFFLINE_UNPLAYABLE,
}

data class DailyRecommendationsUiState(
    val serverId: ServerId? = null,
    val folderKey: String = "",
    val day: Long? = null,
    val revision: Long? = null,
    internal val sessionGeneration: Long = 0,
    val previous: Boolean = false,
    val songs: ImmutableList<Song> = persistentListOf(),
    val recommendedAlbums: ImmutableList<Album> = persistentListOf(),
    val refreshing: Boolean = false,
    val ready: Boolean = false,
    val message: DailyRecommendationMessage? = null,
)

@HiltViewModel
class DailyRecommendationsViewModel internal constructor(
    servers: ServerRepository,
    private val session: ServerSessionCoordinator,
    private val data: DailyRecommendationsData,
    private val clock: DailyClock,
    scopeOverride: CoroutineScope?,
    private val transitions: DailySourceTransitions = DailySourceTransitions(),
) : ViewModel() {
    @Inject
    internal constructor(
        servers: ServerRepository,
        session: ServerSessionCoordinator,
        data: RoomDailyRecommendationsData,
        transitions: DailySourceTransitions,
    ) : this(servers, session, data, DailyClock.System, null, transitions)

    private data class Target(val scope: DailyScope, val day: Long)
    private val coroutineScope = scopeOverride ?: viewModelScope
    private val _state = MutableStateFlow(DailyRecommendationsUiState())
    val state = _state.asStateFlow()
    private val _manualRefreshCompleted = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val manualRefreshCompleted: SharedFlow<Unit> = _manualRefreshCompleted.asSharedFlow()
    private val committed = object : LinkedHashMap<Target, DailySnapshot>(4, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Target, DailySnapshot>?) = size > 4
    }
    private var configs: Map<ServerId, ServerConfig> = emptyMap()
    @Volatile private var active: ServerConfig? = null
    @Volatile private var target: Target? = null
    @Volatile private var generation = 0L
    @Volatile private var visible = false
    @Volatile private var awaitingSwitch = false
    private var wanted: ServerId? = null
    private var excludedAfterRemoval: ServerId? = null
    private var remoteAllowed = false
    private var snapshot: DailySnapshot? = null
    @Volatile private var token: String? = null
    @Volatile private var snapshotRead = false
    private var tokenJob: Job? = null
    private var readJob: Job? = null
    private var catalogJob: Job? = null
    private var buildJob: Job? = null
    private var rolloverJob: Job? = null
    private var signalsJob: Job? = null
    private var reconcileJob: Job? = null
    private var lastAutomatic = Long.MIN_VALUE
    private var lastManual = Long.MIN_VALUE
    private var pendingOrdinal: Int? = null
    @Volatile private var buildSequence = 0L
    private var buildCanUseRemote = false
    private var catalogCount: Int? = null
    private var catalogChanged = false
    private var attemptedVersionUpgradeRevision: Long? = null

    private val unregisterTransition = transitions.register { pending, actual ->
        awaitingSwitch = pending != null
        wanted = pending?.target
        excludedAfterRemoval = null
        if (pending != null) {
            if (!pending.mirror) committed.keys.removeAll { pending.target == null || it.scope.serverId == pending.target }
            replaceTarget(pending.target?.let(configs::get)?.let(::targetOf), subscribe = false, useMirror = pending.mirror)
        } else {
            active = actual
            replaceTarget(actual?.let(::targetOf), subscribe = true, useMirror = true)
        }
    }

    private val unregister = session.registerIsolationListener { next ->
        // Explicit edits/switches wait for the matching persistence operation, not a replayed ID.
        if (transitions.pending == null) {
            val wasActive = active?.id == next && next != null
            awaitingSwitch = !wasActive
            wanted = next
            excludedAfterRemoval = active?.id.takeIf { next == null }
            if (!wasActive) active = null
            replaceTarget((if (wasActive) active else configs[next])?.let(::targetOf), subscribe = wasActive, useMirror = !wasActive)
        }
    }

    init {
        coroutineScope.launch {
            servers.servers.collect { list ->
                configs = list.associateBy(ServerConfig::id)
                committed.keys.removeAll { key -> configs[key.scope.serverId]?.let(DailyScope::from) != key.scope }
            }
        }
        coroutineScope.launch {
            servers.activeServer.collect { server ->
                if (transitions.pending != null) return@collect
                if (awaitingSwitch && (wanted?.let { server?.id != it } == true ||
                        (excludedAfterRemoval != null && server?.id == excludedAfterRemoval))
                ) return@collect
                awaitingSwitch = false
                wanted = null
                excludedAfterRemoval = null
                val old = active
                active = server
                val next = server?.let(::targetOf)
                val localManifestChanged = old?.isLocalFolder == true && server?.id == old.id &&
                    old.primaryUrl != server.primaryUrl
                val hasValidTodaySnapshot = next != null && snapshotRead && snapshot?.let { row ->
                    row.day == next.day &&
                        row.songs.isNotEmpty() &&
                        !row.provisional &&
                        row.algorithmVersion >= CURRENT_ALGORITHM_VERSION &&
                        !(row.itemCount >= MINIMUM_LIST_SIZE && row.songs.size < MINIMUM_LIST_SIZE && !row.repairUsed)
                } == true
                val authChanged = old != null && server != null && (
                    old.authMode != server.authMode || old.username != server.username
                    )
                val connectionMetadataChanged = old != null && server != null && (
                    old.routeMode != server.routeMode ||
                        old.preferredEndpointId != server.preferredEndpointId ||
                        old.resolvedEndpoints() != server.resolvedEndpoints() ||
                        old.capabilities != server.capabilities
                    )
                if (target != next || old == null || server == null || old.id != server.id ||
                    localManifestChanged || authChanged || (connectionMetadataChanged && !hasValidTodaySnapshot)
                ) {
                    if (localManifestChanged) committed.keys.removeAll { it.scope.serverId == old.id }
                    replaceTarget(next, subscribe = true, useMirror = !localManifestChanged)
                }
            }
        }
    }

    fun setVisible(value: Boolean) {
        if (visible == value) return
        visible = value
        if (value) {
            replaceTarget(if (awaitingSwitch) target else active?.let(::targetOf), subscribe = !awaitingSwitch, useMirror = true)
            signalsJob = coroutineScope.launch {
                launch {
                    data.clockOrNetworkChanges.collect {
                        val next = active?.let(::targetOf)
                        if (next != target && !awaitingSwitch) {
                            replaceTarget(next, subscribe = true, useMirror = true)
                        } else {
                            scheduleRollover()
                            reconcile(trySupplement = false)
                        }
                    }
                }
                combine(data.offline, data.networkAvailable) { offline, network -> !offline && network }.collect { next ->
                    if (remoteAllowed == next) return@collect
                    remoteAllowed = next
                    if (!next && buildCanUseRemote) {
                        cancelBuild()
                        render(snapshot)
                    } else if (next) {
                        val selected = target
                        if (selected != null && !selected.scope.local) {
                            launch {
                                runSuspendCatching { data.flushPendingCloudSync(selected.scope, selected.day, clock) }
                            }
                        }
                    }
                    lastAutomatic = Long.MIN_VALUE
                    reconcile(trySupplement = next)
                }
            }
        } else {
            cancelWork()
            signalsJob?.cancel()
            signalsJob = null
            remoteAllowed = false
            render(snapshot)
        }
    }

    fun ensureToday() { reconcile(trySupplement = true) }

    fun refresh() { maybeBuild(DailyBuildKind.MANUAL) }

    private fun targetOf(server: ServerConfig) = Target(DailyScope.from(server), today())

    private fun today(): Long = DailyRecommendationRollover.epochDay(clock.nowMs(), clock.zone())

    private fun replaceTarget(next: Target?, subscribe: Boolean, useMirror: Boolean) {
        val old = target
        cancelWork()
        generation++
        target = next
        token = null
        snapshotRead = false
        catalogCount = null
        catalogChanged = false
        if (old != next) {
            attemptedVersionUpgradeRevision = null
            lastManual = Long.MIN_VALUE
        }
        snapshot = next?.takeIf { useMirror }?.let(committed::get)
        lastAutomatic = Long.MIN_VALUE
        render(snapshot)
        if (!visible || !subscribe || next == null) return
        tokenJob = coroutineScope.launch {
            data.observeToken(next.scope.serverId).collect { registered ->
                if (target != next || awaitingSwitch) return@collect
                val previousToken = token
                token = registered
                if (registered == null || previousToken != null && registered != previousToken) {
                    generation++
                    cancelTargetWork()
                    snapshot = null
                    snapshotRead = false
                    catalogCount = null
                    attemptedVersionUpgradeRevision = null
                    committed.keys.removeAll { it.scope.serverId == next.scope.serverId }
                    render(null)
                }
                if (registered != null && readJob == null) observeTarget(next, generation, registered)
            }
        }
        scheduleRollover()
    }

    private fun observeTarget(next: Target, epoch: Long, registered: String) {
        val valid = { isCurrent(next, epoch) && token == registered }
        readJob = coroutineScope.launch {
            data.observe(next.scope, next.day).collect { row ->
                if (!valid()) return@collect
                val before = snapshot
                val firstRead = !snapshotRead
                snapshotRead = true
                snapshot = row?.takeIf { observed ->
                    observed.day in (next.day - MAX_STALE_DAYS)..next.day &&
                        (observed.day == next.day || clock.nowMs() - observed.generatedAtMs <= MAX_STALE_MS) &&
                        observed.songs.all { it.serverId == next.scope.serverId } &&
                        observed.albums.all { it.serverId == next.scope.serverId }
                }
                if (row != null && pendingOrdinal == row.manualOrdinal && row.day == next.day) pendingOrdinal = null
                val rowToday = snapshot?.takeIf { it.day == next.day && it.songs.isNotEmpty() }
                if (rowToday != null) committed[next] = rowToday else committed.remove(next)
                render(snapshot, refreshing = buildJob?.isActive == true)
                if (before?.day == next.day && snapshot?.day != next.day) lastAutomatic = Long.MIN_VALUE
                reconcile(trySupplement = firstRead)
            }
        }
        catalogJob = coroutineScope.launch {
            data.observeCatalog(next.scope).collect { count ->
                if (!valid()) return@collect
                val initial = catalogCount == null
                catalogCount = count
                // The first snapshot already schedules ENSURE. The initial count is only an
                // extra wake-up when it makes a stored provisional snapshot eligible to upgrade.
                if (initial && (snapshot?.provisional != true || count < MINIMUM_LIST_SIZE)) return@collect
                catalogChanged = true
                reconcileJob?.cancel()
                reconcileJob = coroutineScope.launch {
                    delay(CATALOG_COALESCE_MS)
                    if (valid()) reconcileCatalog()
                }
            }
        }
    }

    private fun reconcileCatalog() {
        if (!snapshotRead || buildJob?.isActive == true || !catalogChanged) return
        catalogChanged = false
        lastAutomatic = Long.MIN_VALUE
        reconcile()
    }

    private fun reconcile(trySupplement: Boolean = false) {
        val selected = target ?: return
        val row = snapshot?.takeIf { it.day == selected.day }
        val count = catalogCount ?: 0
        val kind = when {
            row == null -> DailyBuildKind.ENSURE
            row.algorithmVersion < CURRENT_ALGORITHM_VERSION && attemptedVersionUpgradeRevision != row.revision -> DailyBuildKind.UPGRADE
            row.itemCount >= MINIMUM_LIST_SIZE && row.songs.size < MINIMUM_LIST_SIZE && !row.repairUsed -> DailyBuildKind.REPAIR
            count >= MINIMUM_LIST_SIZE && row.provisional && !row.coldUpgradeUsed -> DailyBuildKind.UPGRADE
            trySupplement && remoteAllowed && !selected.scope.local && row.provisional && !row.coldUpgradeUsed -> DailyBuildKind.SUPPLEMENT
            else -> return
        }
        maybeBuild(kind)
    }

    private fun scheduleRollover() {
        rolloverJob?.cancel()
        if (!visible || target == null) return
        rolloverJob = coroutineScope.launch {
            val nowMs = clock.nowMs()
            val nextMs = DailyRecommendationRollover.nextRolloverEpochMs(nowMs, clock.zone())
            delay((nextMs - nowMs).coerceAtLeast(1L))
            // Drop the completed handle before replacing the target to avoid cancelling our continuation.
            rolloverJob = null
            replaceTarget(active?.let(::targetOf), subscribe = !awaitingSwitch, useMirror = true)
        }
    }

    private fun maybeBuild(kind: DailyBuildKind) {
        val selected = target ?: return
        val registered = token ?: return
        val epoch = generation
        if (!snapshotRead || !isCurrent(selected, epoch) || buildJob?.isActive == true) return
        val previous = snapshot?.takeIf { it.day == selected.day }
        val now = clock.nowMs()
        val elapsed = clock.elapsedMs()
        val manual = kind == DailyBuildKind.MANUAL
        if (manual) {
            if (within(elapsed, lastManual, MANUAL_DEBOUNCE_MS) || pendingOrdinal != null) return
            lastManual = elapsed
            if ((previous?.manualOrdinal ?: 0) >= DAILY_REFRESH_LIMIT ||
                (previous != null && previous.manualOrdinal > 0 &&
                    now - previous.generatedAtMs in 0 until MANUAL_COOLDOWN_MS)
            ) {
                render(snapshot, message = DailyRecommendationMessage.REFRESH_LIMIT)
                return
            }
        } else {
            if (within(elapsed, lastAutomatic, AUTOMATIC_DEBOUNCE_MS)) return
            lastAutomatic = elapsed
            if (kind == DailyBuildKind.UPGRADE && previous != null && previous.algorithmVersion < CURRENT_ALGORITHM_VERSION) {
                attemptedVersionUpgradeRevision = previous.revision
            }
        }
        if (manual) pendingOrdinal = (previous?.manualOrdinal ?: 0) + 1
        val seq = ++buildSequence
        buildCanUseRemote = remoteAllowed && !selected.scope.local &&
            kind != DailyBuildKind.UPGRADE && kind != DailyBuildKind.REPAIR
        val request = DailyBuild(selected.scope, selected.day, registered, kind, previous, buildCanUseRemote, clock)
        val job = coroutineScope.launch(start = CoroutineStart.LAZY) {
            val owner = coroutineContext[Job]
            val ownsBuild = { owner?.isActive == true && buildSequence == seq && token == registered }
            val valid = { ownsBuild() && isCurrent(selected, epoch) }
            render(snapshot, refreshing = true)
            var published = false
            var failed = false
            try {
                published = data.build(request, valid)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failed = true
            } finally {
                if (valid()) {
                    if (!published) pendingOrdinal = null
                    buildJob = null
                    buildCanUseRemote = false
                    render(snapshot, message = when {
                        failed -> DailyRecommendationMessage.UNAVAILABLE
                        !published && manual && snapshot != null -> DailyRecommendationMessage.NOTHING_NEW
                        !published && snapshot == null -> DailyRecommendationMessage.WAITING_FOR_CATALOG
                        else -> null
                    })
                    if (manual && published && !failed) {
                        _manualRefreshCompleted.tryEmit(Unit)
                    }
                    reconcileCatalog()
                } else if (ownsBuild() && selected.day != today()) {
                    // A suspended publication may cross the 04:00 rollover before the system event arrives.
                    buildJob = null
                    replaceTarget(active?.let(::targetOf), subscribe = !awaitingSwitch, useMirror = true)
                }
            }
        }
        buildJob = job
        job.start()
    }

    fun canActOn(displayed: DailyRecommendationsUiState, song: Song): Boolean =
        matches(displayed) && song.serverId == displayed.serverId && _state.value.songs.any { it.id == song.id }

    fun dislike(expected: DailyRecommendationsUiState, song: Song) {
        if (!canActOn(expected, song)) return
        val selected = target ?: return
        val registered = token ?: return
        val day = expected.day ?: return
        val epoch = generation
        val current = _state.value
        val remaining = current.songs.filterNot { it.id == song.id }
        if (remaining.size == current.songs.size) return
        val updatedSnapshot = snapshot?.takeIf { it.day == day && it.revision == expected.revision }?.let { row ->
            row.copy(songs = remaining, itemCount = remaining.size)
        }
        if (updatedSnapshot != null) {
            snapshot = updatedSnapshot
            if (updatedSnapshot.songs.isNotEmpty()) committed[selected] = updatedSnapshot else committed.remove(selected)
        }
        _state.value = current.copy(songs = remaining.toImmutableList())
        val occurredAtMs = clock.nowMs()
        coroutineScope.launch {
            if (!isCurrent(selected, epoch) || token != registered) return@launch
            try {
                data.dislike(selected.scope, registered, day, song.id, occurredAtMs)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Best-effort persistence; Room observer reconciles if persistence fails.
            }
        }
    }

    fun play(
        displayed: DailyRecommendationsUiState,
        library: LibraryBrowseViewModel,
        songId: String? = null,
        shuffle: Boolean = false,
    ) {
        val selected = target ?: return
        val epoch = generation
        val day = displayed.day ?: return
        val revision = displayed.revision ?: return
        val registered = token ?: return
        if (!matches(displayed)) return
        library.playDailyRecommendations(
            isCurrent = { isCurrent(selected, epoch) && matches(displayed) && token == registered },
            sourceId = "$day:$revision",
            sourceTitle = data.queueTitle,
            shuffle = shuffle,
            songId = songId,
            fetch = { readDisplayedPlayable(displayed) },
            onUnavailable = {
                if (matches(displayed)) render(snapshot, message = DailyRecommendationMessage.OFFLINE_UNPLAYABLE)
            },
        )
    }

    fun enqueue(
        displayed: DailyRecommendationsUiState,
        library: LibraryBrowseViewModel,
        song: Song,
        next: Boolean,
    ) {
        if (!canActOn(displayed, song)) return
        val selected = target ?: return
        val epoch = generation
        val registered = token ?: return
        library.enqueueDailyRecommendation(
            isCurrent = { isCurrent(selected, epoch) && canActOn(displayed, song) && token == registered },
            serverId = selected.scope.serverId,
            next = next,
            fetch = { readDisplayedPlayable(displayed).firstOrNull { it.id == song.id } },
            onUnavailable = {
                if (matches(displayed)) render(snapshot, message = DailyRecommendationMessage.OFFLINE_UNPLAYABLE)
            },
        )
    }

    internal suspend fun readDisplayedPlayable(displayed: DailyRecommendationsUiState): List<Song> {
        if (!matches(displayed)) return emptyList()
        val scope = target?.scope ?: return emptyList()
        val registered = token ?: return emptyList()
        val day = displayed.day ?: return emptyList()
        val revision = displayed.revision ?: return emptyList()
        val songs = data.readPlayable(scope, registered, day, revision)
        return if (matches(displayed) && token == registered) songs else emptyList()
    }

    private fun matches(displayed: DailyRecommendationsUiState): Boolean {
        val selected = target ?: return false
        val current = _state.value
        return snapshotRead && token != null && isCurrent(selected, generation) && displayed.revision != null &&
            displayed.serverId == current.serverId && displayed.folderKey == current.folderKey &&
            displayed.day == current.day && displayed.revision == current.revision &&
            displayed.sessionGeneration == current.sessionGeneration
    }

    private fun isCurrent(expected: Target, epoch: Long): Boolean =
        visible && epoch == generation && target == expected && !awaitingSwitch && transitions.pending == null &&
            expected.day == today() && active?.id == expected.scope.serverId &&
            (session.currentServerId()?.let { it == expected.scope.serverId } ?: true)

    private fun render(row: DailySnapshot?, refreshing: Boolean = false, message: DailyRecommendationMessage? = null) {
        val selected = target
        _state.value = DailyRecommendationsUiState(
            serverId = selected?.scope?.serverId,
            folderKey = selected?.scope?.folderKey.orEmpty(),
            day = row?.day,
            revision = row?.revision,
            sessionGeneration = generation,
            previous = row != null && row.day != selected?.day,
            songs = row?.songs.orEmpty().toImmutableList(),
            recommendedAlbums = row?.albums.orEmpty()
                .filter { it.serverId == selected?.scope?.serverId }
                .toImmutableList(),
            refreshing = refreshing,
            ready = row != null || message != null,
            message = message,
        )
    }

    private fun cancelBuild() {
        buildSequence++
        buildJob?.cancel()
        buildJob = null
        buildCanUseRemote = false
        pendingOrdinal = null
    }

    private fun cancelTargetWork() {
        readJob?.cancel(); readJob = null
        catalogJob?.cancel(); catalogJob = null
        reconcileJob?.cancel(); reconcileJob = null
        cancelBuild()
    }

    private fun cancelWork() {
        tokenJob?.cancel(); tokenJob = null
        rolloverJob?.cancel(); rolloverJob = null
        cancelTargetWork()
    }

    override fun onCleared() {
        unregister()
        unregisterTransition()
        cancelWork()
        signalsJob?.cancel()
    }

    private companion object {
        const val CURRENT_ALGORITHM_VERSION = DAILY_RECOMMENDATIONS_ALGORITHM_VERSION
        const val MINIMUM_LIST_SIZE = 8
        const val DAILY_REFRESH_LIMIT = 3
        const val AUTOMATIC_DEBOUNCE_MS = 2_000L
        const val CATALOG_COALESCE_MS = 600L
        const val MANUAL_DEBOUNCE_MS = 2_000L
        const val MANUAL_COOLDOWN_MS = 10 * 60_000L
        const val MAX_STALE_DAYS = 7L
        const val MAX_STALE_MS = 7 * 24 * 60 * 60_000L
        fun within(now: Long, previous: Long, duration: Long) = previous != Long.MIN_VALUE && now - previous in 0 until duration
    }
}
