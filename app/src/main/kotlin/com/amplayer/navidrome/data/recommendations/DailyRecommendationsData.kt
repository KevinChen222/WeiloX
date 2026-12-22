package com.amplayer.navidrome.data.recommendations

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.compose.runtime.Immutable
import androidx.core.content.ContextCompat
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.database.OfflineDownloadStore
import com.amplayer.navidrome.core.database.entity.DailyRecommendationListenEventEntity
import com.amplayer.navidrome.core.database.recommendations.DailyRecommendationStore
import com.amplayer.navidrome.core.database.recommendations.PublishedDailyItem
import com.amplayer.navidrome.core.database.recommendations.RecommendationInputs
import com.amplayer.navidrome.core.database.recommendations.TargetedWindowRequest
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.DailyRecommendationRollover
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackSettingsRepository
import com.amplayer.navidrome.core.playback.cache.AudioCacheKeyFactory
import com.amplayer.navidrome.core.playback.download.StreamCacheController
import com.amplayer.navidrome.core.playback.network.NetworkStreamPolicy
import com.amplayer.navidrome.core.recommendations.AlbumSignal
import com.amplayer.navidrome.core.recommendations.DailyRankingResult
import com.amplayer.navidrome.core.recommendations.DailyRecommendationRanker
import com.amplayer.navidrome.core.recommendations.DailyRecommendationWeights
import com.amplayer.navidrome.core.recommendations.ListenOutcome
import com.amplayer.navidrome.core.recommendations.ListenSignal
import com.amplayer.navidrome.core.recommendations.RankInput
import com.amplayer.navidrome.core.recommendations.SongServerSignal
import com.amplayer.navidrome.core.recommendations.TargetedRecallPlanner
import com.amplayer.navidrome.core.subsonic.ServerRepository
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import com.amplayer.navidrome.core.subsonic.SubsonicApiException
import com.amplayer.navidrome.core.subsonic.SubsonicRouteResult
import com.amplayer.navidrome.core.subsonic.network.SubsonicHttpStatusException
import com.amplayer.navidrome.core.subsonic.unsupportedSubsonicRouteId
import com.amplayer.navidrome.local.LocalFolderManifestCodec
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import dagger.hilt.android.qualifiers.ApplicationContext
import java.text.Normalizer
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

@Immutable
internal data class DailyScope(val serverId: ServerId, val folderKey: String, val roots: List<String>) {
    val local: Boolean get() = folderKey == "local"
    val folderId: String? get() = folderKey.takeIf { it.startsWith(FOLDER_KEY_PREFIX) }?.removePrefix(FOLDER_KEY_PREFIX)

    companion object {
        private const val FOLDER_KEY_PREFIX = "folder:"

        fun from(server: ServerConfig): DailyScope = DailyScope(
            server.id,
            if (server.isLocalFolder) "local" else server.musicFolderId?.let { "$FOLDER_KEY_PREFIX$it" } ?: "all",
            if (server.isLocalFolder) LocalFolderManifestCodec.decode(server.primaryUrl)
                .filter { it.enabled }.map { it.rootId }.distinct().sorted() else emptyList(),
        )
    }
}

internal const val DAILY_RECOMMENDATIONS_ALGORITHM_VERSION = 3

@Immutable
internal data class DailySnapshot(
    val day: Long,
    val revision: Long,
    val generatedAtMs: Long,
    val manualOrdinal: Int,
    val provisional: Boolean,
    val songs: List<Song>,
    val coldUpgradeUsed: Boolean = false,
    val repairUsed: Boolean = false,
    val itemCount: Int = songs.size,
    val albums: List<Album> = emptyList(),
    val algorithmVersion: Int = DAILY_RECOMMENDATIONS_ALGORITHM_VERSION,
)

/** Synchronous invalidation before the corresponding DataStore edit can suspend. */
@Singleton
internal class DailySourceTransitions @Inject constructor() {
    class Pending(val target: ServerId?, val mirror: Boolean)

    @Volatile var pending: Pending? = null
        private set
    private val listeners = CopyOnWriteArrayList<(Pending?, ServerConfig?) -> Unit>()

    fun begin(target: ServerId?, mirror: Boolean): Pending = Pending(target, mirror).also { next ->
        pending = next
        listeners.forEach { it(next, null) }
    }

    fun finish(expected: Pending, actual: ServerConfig?) {
        if (pending !== expected) return
        pending = null
        listeners.forEach { it(null, actual) }
    }

    fun register(listener: (Pending?, ServerConfig?) -> Unit): () -> Unit {
        listeners.add(listener)
        pending?.let { listener(it, null) }
        return { listeners.remove(listener) }
    }
}

internal enum class DailyBuildKind { ENSURE, MANUAL, UPGRADE, REPAIR, SUPPLEMENT }

internal data class DailyBuild(
    val scope: DailyScope,
    val day: Long,
    val token: String,
    val kind: DailyBuildKind,
    val previous: DailySnapshot?,
    val allowRemote: Boolean,
    val clock: DailyClock,
)

internal interface DailyClock {
    fun nowMs(): Long
    fun elapsedMs(): Long
    fun zone(): ZoneId

    companion object {
        val System: DailyClock = object : DailyClock {
            override fun nowMs() = java.lang.System.currentTimeMillis()
            override fun elapsedMs() = java.lang.System.nanoTime() / 1_000_000L
            override fun zone(): ZoneId = ZoneId.systemDefault()
        }
    }
}

internal interface DailyRecommendationsData {
    val queueTitle: String
    val offline: Flow<Boolean>
    val clockOrNetworkChanges: Flow<Unit>
    val networkAvailable: Flow<Boolean>
    fun observeToken(serverId: ServerId): Flow<String?>
    fun observe(scope: DailyScope, day: Long): Flow<DailySnapshot?>
    fun observeCatalog(scope: DailyScope): Flow<Int>
    suspend fun build(request: DailyBuild, current: () -> Boolean): Boolean
    suspend fun readPlayable(scope: DailyScope, token: String, day: Long, revision: Long): List<Song>
    suspend fun dislike(scope: DailyScope, token: String, day: Long, songId: String, nowMs: Long): Boolean
    suspend fun recordIntent(serverId: ServerId, songId: String, outcome: String): Boolean
    suspend fun flushPendingCloudSync(scope: DailyScope, day: Long, clock: DailyClock) {}
}

@Singleton
internal class RoomDailyRecommendationsData @Inject constructor(
    @ApplicationContext private val context: Context,
    private val store: DailyRecommendationStore,
    private val playbackSettings: PlaybackSettingsRepository,
    private val downloads: OfflineDownloadStore,
    private val streamCache: StreamCacheController,
    private val networkPolicy: NetworkStreamPolicy,
    private val servers: ServerRepository,
    private val api: SubsonicApiClient,
    private val cloudSync: DailyRecommendationCloudSync,
) : DailyRecommendationsData {
    private val network get() = context.getSystemService(ConnectivityManager::class.java)
    private val cloudAsyncScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Single lane even across an A→B→A switch while cancellation closes the prior HTTP body.
    private val remoteLane = Mutex()
    private val remoteRetry = object : LinkedHashMap<ServerId, Long>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<ServerId, Long>?) = size > 16
    }

    private data class EndpointCapabilityKey(
        val serverId: ServerId,
        val token: String,
        val routeId: String,
        val revision: Int,
        val method: Method,
    )

    private enum class Method { RANDOM, SIMILAR, SEARCH }
    private data class EndpointCapability(val supported: Boolean, val expiresAtMs: Long)
    private val capabilities = object : LinkedHashMap<EndpointCapabilityKey, EndpointCapability>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<EndpointCapabilityKey, EndpointCapability>?) = size > 48
    }

    private data class CloudPreSyncResult(
        val adoptedRemote: Boolean,
        val existingRecoPlaylistId: String?,
    )

    private data class DiscoveryResult(
        val songs: List<Song>,
        val similarSongIds: Set<String>,
    ) {
        companion object {
            val EMPTY = DiscoveryResult(emptyList(), emptySet())
        }
    }

    override val queueTitle: String get() = context.getString(R.string.daily_recommendations_queue_title)
    override val offline = playbackSettings.settings.map { it.offlineMode }.distinctUntilChanged()
    override val clockOrNetworkChanges: Flow<Unit> = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) { trySend(Unit) }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_DATE_CHANGED)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        awaitClose { context.unregisterReceiver(receiver) }
    }
    override val networkAvailable = callbackFlow {
        val watcher = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { trySend(hasNetwork()) }
            override fun onLost(network: Network) { trySend(hasNetwork()) }
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) { trySend(hasNetwork()) }
        }
        val manager = network
        val registered = runSuspendCatching { manager?.registerDefaultNetworkCallback(watcher); manager != null }.getOrDefault(false)
        trySend(hasNetwork())
        awaitClose { if (registered) manager?.unregisterNetworkCallback(watcher) }
    }.distinctUntilChanged()

    override fun observeToken(serverId: ServerId) = store.observeToken(serverId)

    override fun observe(scope: DailyScope, day: Long): Flow<DailySnapshot?> =
        store.observe(scope.serverId, scope.folderKey, day, scope.folderId, scope.roots).map { row ->
            row?.let {
                DailySnapshot(
                    day = it.day,
                    revision = it.revision,
                    generatedAtMs = it.generatedAtMs,
                    manualOrdinal = it.manualOrdinal,
                    provisional = it.provisional,
                    songs = it.songs,
                    coldUpgradeUsed = it.coldUpgradeUsed,
                    repairUsed = it.repairUsed,
                    itemCount = it.itemCount,
                    albums = it.albums,
                    algorithmVersion = it.algorithmVersion,
                )
            }
        }.distinctUntilChanged()

    override fun observeCatalog(scope: DailyScope) =
        store.observeCatalogCount(scope.serverId, scope.folderKey, scope.folderId, scope.roots)

    override suspend fun dislike(
        scope: DailyScope,
        token: String,
        day: Long,
        songId: String,
        nowMs: Long,
    ): Boolean {
        val updated = store.dislikeAndRemoveFromSnapshot(
            serverId = scope.serverId,
            folderKey = scope.folderKey,
            day = day,
            token = token,
            songId = songId,
            occurredAtMs = nowMs,
        )
        if (updated && !scope.local && scope.serverId.isSubsonicServerId) {
            cloudAsyncScope.launch {
                runSuspendCatching {
                    val config = servers.activeServer.first()?.takeIf { DailyScope.from(it) == scope }
                        ?: return@launch
                    if (offline.first() || !hasNetwork()) {
                        cloudSync.enqueueOfflineDislike(config, songId)
                        return@launch
                    }
                    cloudSync.syncDislike(config, songId)
                }
            }
        }
        return updated
    }

    override suspend fun recordIntent(
        serverId: ServerId,
        songId: String,
        outcome: String,
    ): Boolean = store.recordIntentEvent(
        serverId = serverId,
        songId = songId,
        outcome = outcome,
    )

    override suspend fun flushPendingCloudSync(scope: DailyScope, day: Long, clock: DailyClock) {
        if (scope.local || !scope.serverId.isSubsonicServerId || offline.first() || !hasNetwork()) return
        val config = servers.activeServer.first()?.takeIf { DailyScope.from(it) == scope } ?: return
        runSuspendCatching {
            cloudSync.flushPendingOfflineSync(
                server = config,
                scope = scope,
                day = day,
                nowMs = clock.nowMs(),
            )
        }
    }

    override suspend fun build(request: DailyBuild, current: () -> Boolean): Boolean {
        val (scope, day, token, kind, previous, allowRemote, clock) = request
        fun liveDay() = DailyRecommendationRollover.epochDay(clock.nowMs(), clock.zone())
        val valid = { current() && liveDay() == day }
        val remoteValid = { valid() && hasNetwork() }

        // Stage 1: Validate scope, revision, and active server configuration.
        if (!valid() || scope.local != scope.serverId.isLocalFolderId || store.tokenFor(scope.serverId) != token) {
            return false
        }
        val latest = observe(scope, day).first()?.takeIf { it.day == day }
        if (latest?.revision != previous?.revision || !valid()) return false
        val activeConfig = servers.activeServer.first()?.takeIf { DailyScope.from(it) == scope }
        val accountScopeKey = activeConfig?.let(DailyRecommendationCloudSync::computeAccountScopeKey)
        val remoteOnline = !scope.local && scope.serverId.isSubsonicServerId &&
            allowRemote && activeConfig != null && activeConfig.isSubsonic && remoteValid() && !offline.first()

        // Stage 2: Sync server signals/dislikes and adopt an existing peer snapshot when available.
        val cloudPreSync = if (remoteOnline && activeConfig != null) {
            runCloudPreSyncAndAdopt(
                server = activeConfig,
                scope = scope,
                day = day,
                kind = kind,
                localOrdinal = previous?.manualOrdinal ?: 0,
                clock = clock,
                valid = remoteValid,
            )
        } else {
            CloudPreSyncResult(adoptedRemote = false, existingRecoPlaylistId = null)
        }
        if (cloudPreSync.adoptedRemote) {
            if (valid()) store.prune(scope.serverId, day, clock.nowMs())
            return true
        }
        if (!valid()) return false

        // Stage 3: Read local Room candidate pool and rank locally first.
        var claim = store.prepare(scope.serverId, scope.folderKey, day, token) ?: return false
        val input = readRankingInput(claim, scope, day, clock, accountScopeKey)
        if (!valid()) return false

        val ordinal = (previous?.manualOrdinal ?: 0) + if (kind == DailyBuildKind.MANUAL) 1 else 0
        val initialRanked = rankCandidates(
            scope = scope,
            day = day,
            ordinal = ordinal,
            inputs = input,
            clock = clock,
            accountScopeKey = accountScopeKey,
        )

        suspend fun publishResult(
            targetClaim: com.amplayer.navidrome.core.database.recommendations.RecommendationClaim,
            targetInput: RecommendationInputs,
            result: DailyRankingResult,
            coldUpgrade: Boolean,
            repair: Boolean,
            guard: () -> Boolean = valid,
        ): Boolean {
            if (result.songs.isEmpty() || !guard()) return false
            val now = clock.nowMs()
            val zone = clock.zone()
            return store.publishItems(
                claim = targetClaim,
                generatedAtMs = now,
                zoneId = zone.id,
                manualOrdinal = ordinal,
                algorithmVersion = ALGORITHM_VERSION,
                provisional = result.songs.size < MINIMUM_LIST_SIZE,
                items = result.items.map { PublishedDailyItem(it.song.id, it.lane, it.reasonCode) },
                folderId = scope.folderId,
                enabledRootIds = scope.roots,
                nextCursor = targetInput.nextCursor,
                coldUpgradeUsed = coldUpgrade || previous?.coldUpgradeUsed == true,
                repairUsed = repair || previous?.repairUsed == true,
                artistAffinity = result.artistAffinity,
                genreAffinity = result.genreAffinity,
                isCurrent = guard,
            )
        }

        val repair = kind == DailyBuildKind.REPAIR
        val upgrade = kind == DailyBuildKind.UPGRADE
        val manual = kind == DailyBuildKind.MANUAL
        val remoteOnly = kind == DailyBuildKind.SUPPLEMENT
        val versionUpgrade = previous != null && previous.algorithmVersion < ALGORITHM_VERSION
        val localFirst = previous == null && initialRanked.songs.isNotEmpty()
        var committed = localFirst && publishResult(
            targetClaim = claim,
            targetInput = input,
            result = initialRanked,
            coldUpgrade = false,
            repair = false,
        )
        var publishedSongs: List<Song> = if (committed) initialRanked.songs else emptyList()

        // Stage 4: Regular server discovery recall (similar songs + similar artists/top songs + genres).
        val eligibleForDiscovery = !upgrade && !repair &&
            (manual || previous == null || initialRanked.songs.size < MINIMUM_LIST_SIZE || previous.coldUpgradeUsed != true)
        if (!scope.local && scope.serverId.isSubsonicServerId && allowRemote && eligibleForDiscovery && remoteValid()) {
            val baseline = if (localFirst) initialRanked.songs.size else previous?.songs?.size ?: 0
            val discovered = discoverRemoteCandidates(
                scope = scope,
                token = token,
                songs = input.songs,
                artistAffinity = initialRanked.artistAffinity,
                genreAffinity = initialRanked.genreAffinity,
                clock = clock,
                bypassMemoryCooldown = manual,
                current = remoteValid,
            )
            if (discovered.songs.isNotEmpty() && remoteValid() && !offline.first()) {
                if (committed) {
                    claim = store.prepare(scope.serverId, scope.folderKey, day, token) ?: return true
                }
                if (remoteValid() && store.admitSupplement(claim, discovered.songs, isCurrent = remoteValid)) {
                    val augmentedInput = readRankingInput(claim, scope, day, clock, accountScopeKey)
                    val augmented = rankCandidates(
                        scope = scope,
                        day = day,
                        ordinal = ordinal,
                        inputs = augmentedInput,
                        clock = clock,
                        accountScopeKey = accountScopeKey,
                        similarSongIds = discovered.similarSongIds,
                    )
                    val changed = (if (committed) publishedSongs else previous?.songs).orEmpty().map(Song::id) !=
                        augmented.songs.map(Song::id)
                    val shouldPublishDiscovery = (changed || versionUpgrade) && (
                        augmented.songs.size > baseline ||
                            augmented.songs.size >= MINIMUM_LIST_SIZE ||
                            (manual && !committed) ||
                            versionUpgrade
                        )
                    if (shouldPublishDiscovery && remoteValid() && !offline.first()) {
                        val publishedNow = publishResult(
                            targetClaim = claim,
                            targetInput = augmentedInput,
                            result = augmented,
                            coldUpgrade = !manual && baseline in 1 until MINIMUM_LIST_SIZE && augmented.songs.size >= MINIMUM_LIST_SIZE,
                            repair = false,
                            guard = remoteValid,
                        )
                        if (publishedNow) {
                            committed = true
                            publishedSongs = augmented.songs
                        }
                    }
                }
            }
        }

        // Stage 5: Final local publish fallback when discovery did not publish.
        var shouldSyncCloud = committed
        if (!committed && !remoteOnly && !localFirst) {
            val changed = previous?.songs?.map(Song::id) != initialRanked.songs.map(Song::id)
            val improved = initialRanked.songs.size > (previous?.songs?.size ?: 0)
            val needsStickyProvisionalUpgrade = upgrade && previous?.provisional == true && !previous.coldUpgradeUsed
            val needsStickyRepair = repair && previous != null && !previous.repairUsed
            if ((manual && changed) || ((upgrade || repair) && improved) || versionUpgrade || previous == null) {
                committed = publishResult(
                    targetClaim = claim,
                    targetInput = input,
                    result = initialRanked,
                    coldUpgrade = upgrade && previous?.provisional == true,
                    repair = repair,
                )
                if (committed) {
                    publishedSongs = initialRanked.songs
                    shouldSyncCloud = true
                }
            } else if ((needsStickyProvisionalUpgrade || needsStickyRepair) && previous != null && previous.songs.isNotEmpty()) {
                // Persist sticky upgrade/repair consumption without shrinking the existing snapshot
                // so a non-improving attempt does not loop across cold restarts.
                committed = store.publish(
                    claim = claim,
                    generatedAtMs = clock.nowMs(),
                    zoneId = clock.zone().id,
                    manualOrdinal = ordinal,
                    algorithmVersion = maxOf(ALGORITHM_VERSION, previous.algorithmVersion),
                    provisional = previous.provisional,
                    songIds = previous.songs.map(Song::id),
                    folderId = scope.folderId,
                    enabledRootIds = scope.roots,
                    nextCursor = input.nextCursor,
                    coldUpgradeUsed = needsStickyProvisionalUpgrade || previous.coldUpgradeUsed,
                    repairUsed = needsStickyRepair || previous.repairUsed,
                    isCurrent = valid,
                )
                if (committed) {
                    publishedSongs = previous.songs
                    shouldSyncCloud = false
                }
            }
        }

        // Stage 6: Publish to cloud playlist and read back for concurrent-writer convergence, or
        // enqueue an offline publish marker when disconnected so the next online sync replays it.
        // Decoupled from discovery `allowRemote` so online UPGRADE/REPAIR publishes immediately.
        if (committed && shouldSyncCloud && activeConfig != null && activeConfig.isSubsonic &&
            !scope.local && scope.serverId.isSubsonicServerId && publishedSongs.isNotEmpty()
        ) {
            val canPublishCloud = remoteValid() && !offline.first()
            if (canPublishCloud) {
                cloudSync.publishAndVerifyDailySnapshot(
                    server = activeConfig,
                    scope = scope,
                    day = day,
                    manualOrdinal = ordinal,
                    algorithmVersion = ALGORITHM_VERSION,
                    songs = publishedSongs,
                    nowMs = clock.nowMs(),
                    zoneId = clock.zone(),
                    existingPlaylistId = cloudPreSync.existingRecoPlaylistId,
                )
            } else {
                cloudSync.enqueueOfflinePublish(
                    server = activeConfig,
                    scope = scope,
                    day = day,
                    manualOrdinal = ordinal,
                    algorithmVersion = ALGORITHM_VERSION,
                    songs = publishedSongs,
                    nowMs = clock.nowMs(),
                    zoneId = clock.zone(),
                )
            }
        }

        // Stage 7: Prune expired history rows.
        if (committed && valid()) store.prune(scope.serverId, day, clock.nowMs())
        return committed
    }

    private suspend fun runCloudPreSyncAndAdopt(
        server: ServerConfig,
        scope: DailyScope,
        day: Long,
        kind: DailyBuildKind,
        localOrdinal: Int,
        clock: DailyClock,
        valid: () -> Boolean,
    ): CloudPreSyncResult {
        if (!valid() || offline.first()) return CloudPreSyncResult(false, null)
        val playlists = cloudSync.fetchAccountPlaylists(server)
        if (!valid()) return CloudPreSyncResult(false, null)
        cloudSync.syncSignalsAndDislikes(
            server = server,
            nowMs = clock.nowMs(),
            forceSignalRefresh = false,
            preloadedPlaylists = playlists,
        )
        if (!valid() || kind == DailyBuildKind.MANUAL) {
            val existingId = playlists?.let {
                DailyRecommendationCloudSync.findOwnedSystemPlaylist(
                    playlists = it,
                    username = server.username,
                    name = DailyRecommendationStore.DAILY_RECO_PLAYLIST_NAME,
                )?.id
            }
            return CloudPreSyncResult(adoptedRemote = false, existingRecoPlaylistId = existingId)
        }
        val adoptOutcome = cloudSync.tryAdoptRemoteDailySnapshot(
            server = server,
            scope = scope,
            day = day,
            localOrdinal = localOrdinal,
            nowMs = clock.nowMs(),
            preloadedPlaylists = playlists,
        )
        return CloudPreSyncResult(
            adoptedRemote = adoptOutcome.adoptedSnapshot != null,
            existingRecoPlaylistId = adoptOutcome.existingPlaylistId,
        )
    }

    /**
     * Reads the stored candidate pool, then adds targeted-recall songs for the listener's top
     * artists and genres, recently exposed song metadata for artist rotation, and catalog genre
     * shares for genre specificity.
     */
    private suspend fun readRankingInput(
        claim: com.amplayer.navidrome.core.database.recommendations.RecommendationClaim,
        scope: DailyScope,
        day: Long,
        clock: DailyClock,
        accountScopeKey: String?,
    ): RecommendationInputs {
        val base = store.readInput(
            claim = claim,
            folderId = scope.folderId,
            enabledRootIds = scope.roots,
            nowMs = clock.nowMs(),
            zoneId = clock.zone(),
            accountScopeKey = accountScopeKey,
        )
        if (base.songs.isEmpty()) return base
        val plan = TargetedRecallPlanner.plan(
            knownSongs = base.songs + base.signalSongs,
            starredArtistIds = base.starredArtistIds,
            userPlaylistSongIds = base.userPlaylistSongIds,
            events = base.events.map { it.toListenSignal() },
            legacySongIds = base.legacyHistoryTimestamps.keys,
            seedText = TargetedRecallPlanner.seedText(scope.serverId.value, scope.folderKey, day),
        )
        val requests = plan.artists.map { TargetedWindowRequest(TargetedWindowRequest.Kind.ARTIST, it.key, it.windowStarts, it.windowSize) } +
            plan.genres.map { TargetedWindowRequest(TargetedWindowRequest.Kind.GENRE, it.key, it.windowStarts, it.windowSize) }
        val baseIds = base.songs.mapTo(HashSet(base.songs.size)) { it.id }
        val targeted = store.readTargetedCandidates(claim, scope.folderId, scope.roots, requests)
            .filter { it.id !in baseIds }
            .distinctBy { it.id }
        val songs = base.songs + targeted
        val rotationWindow = RANKING_WEIGHTS.artistFatigueWindowDays
        val exposedSongs = store.readSongs(
            scope.serverId,
            base.recentExposureDaysAgo.filterValues { it in 1..rotationWindow }.keys,
        )
        val genreCounts = store.genreCatalogCounts(scope.serverId, songs.flatMap { it.genres }.toSet())
        return base.copy(
            songs = songs,
            recentExposedSongs = exposedSongs,
            genreCatalogShare = TargetedRecallPlanner.genreCatalogShare(genreCounts.songsByGenreName, genreCounts.totalSongs),
        )
    }

    private fun com.amplayer.navidrome.core.database.recommendations.RecommendationListenEvent.toListenSignal() = ListenSignal(
        songId = songId,
        occurredAtMs = occurredAtMs,
        heardMs = heardMs,
        earlySkip = earlySkip,
        outcome = mapListenOutcome(outcome, earlySkip),
    )

    private suspend fun rankCandidates(
        scope: DailyScope,
        day: Long,
        ordinal: Int,
        inputs: RecommendationInputs,
        clock: DailyClock,
        accountScopeKey: String?,
        similarSongIds: Set<String> = emptySet(),
    ): DailyRankingResult = withContext(Dispatchers.Default) {
        val songSignals = buildSongServerSignals(inputs.songs, inputs.signalSongs)
        DailyRecommendationRanker.rankWithAffinity(
            RankInput(
                serverId = scope.serverId,
                folderKey = scope.folderKey,
                day = day,
                nowMs = clock.nowMs(),
                manualOrdinal = ordinal,
                songs = inputs.songs,
                events = inputs.events.map { it.toListenSignal() },
                exposedIds = inputs.exposedIds,
                recentExposureDaysAgo = inputs.recentExposureDaysAgo,
                recentExposedSongs = inputs.recentExposedSongs,
                genreCatalogShare = inputs.genreCatalogShare,
                weights = RANKING_WEIGHTS,
                algorithmVersion = ALGORITHM_VERSION,
                zoneId = clock.zone(),
                albumSignals = inputs.albumSignals.mapValues { (_, row) ->
                    AlbumSignal(isStarred = row.isStarred, playCount = row.playCount, year = row.year)
                },
                starredArtistIds = inputs.starredArtistIds,
                userPlaylistSongIds = inputs.userPlaylistSongIds,
                legacyHistoryTimestamps = inputs.legacyHistoryTimestamps,
                similarSongIds = similarSongIds,
                signalSongs = inputs.signalSongs,
                songSignals = songSignals,
                accountScopeKey = inputs.accountScopeKey ?: accountScopeKey,
            ),
        )
    }

    private fun buildSongServerSignals(
        songs: List<Song>,
        signalSongs: List<Song>,
    ): Map<String, SongServerSignal> = buildMap {
        for (song in songs) {
            if (song.playedAtEpochMs != null || song.userRating != null) {
                put(song.id, SongServerSignal(playedAtEpochMs = song.playedAtEpochMs, userRating = song.userRating))
            }
        }
        for (song in signalSongs) {
            if (song.playedAtEpochMs != null || song.userRating != null) {
                putIfAbsent(song.id, SongServerSignal(playedAtEpochMs = song.playedAtEpochMs, userRating = song.userRating))
            }
        }
    }

    private suspend fun discoverRemoteCandidates(
        scope: DailyScope,
        token: String,
        songs: List<Song>,
        artistAffinity: Map<String, Double>,
        genreAffinity: Map<String, Double>,
        clock: DailyClock,
        bypassMemoryCooldown: Boolean,
        current: () -> Boolean,
    ): DiscoveryResult {
        if (scope.local || !scope.serverId.isSubsonicServerId) return DiscoveryResult.EMPTY
        return withTimeoutOrNull(REMOTE_TIMEOUT_MS) {
            remoteLane.withLock {
                val now = clock.nowMs()
                val inMemoryCooldown = !bypassMemoryCooldown &&
                    remoteRetry[scope.serverId]?.let { it > clock.elapsedMs() } == true
                if (!current() || offline.first() || inMemoryCooldown ||
                    (store.remoteNotBefore(scope.serverId) ?: 0) > now
                ) return@withLock DiscoveryResult.EMPTY
                val config = servers.activeServer.first() ?: return@withLock DiscoveryResult.EMPTY
                if (!config.isSubsonic || DailyScope.from(config) != scope || !current()) return@withLock DiscoveryResult.EMPTY
                val routes = config.resolvedEndpoints().filter { it.enabled }
                val revision = listOf(
                    routes,
                    config.routeMode,
                    config.preferredEndpointId,
                    config.username,
                    config.authMode,
                    config.capabilities,
                ).hashCode()
                val guaranteedRoute = if (config.routeMode == EndpointRouteMode.LOCK_PINNED) {
                    routes.firstOrNull { it.id == config.preferredEndpointId }?.id
                } else {
                    routes.singleOrNull()?.id
                }
                val selectedRoute = guaranteedRoute ?: servers.routeRuntimeStates.value[scope.serverId]?.selectedEndpointId
                fun key(route: String?, method: Method) = route?.takeIf { id -> routes.any { it.id == id } }
                    ?.let { EndpointCapabilityKey(scope.serverId, token, it, revision, method) }
                fun capability(route: String?, method: Method) = key(route, method)?.let(capabilities::get)
                    ?.takeIf { now < it.expiresAtMs }?.supported
                fun mark(route: String?, method: Method, supported: Boolean) {
                    key(route, method)?.let {
                        capabilities[it] = EndpointCapability(
                            supported,
                            now + if (supported) CAPABILITY_TTL_MS else UNSUPPORTED_TTL_MS,
                        )
                    }
                }
                suspend fun defer(delayMs: Long) {
                    val cooldown = delayMs.coerceAtLeast(REMOTE_COOLDOWN_MS)
                    val notBefore = runSuspendCatching { Math.addExact(clock.nowMs(), cooldown) }.getOrDefault(Long.MAX_VALUE)
                    if (current()) store.deferRemote(scope.serverId, token, notBefore)
                }
                suspend fun call(method: Method, fetch: suspend () -> SubsonicRouteResult<List<Song>>) = try {
                    fetch().also { result ->
                        if (result.retryAfterMs != null) defer(checkNotNull(result.retryAfterMs))
                        if (current()) mark(result.routeId, method, true)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    val route = failure.unsupportedSubsonicRouteId()
                    if (route != null && current()) mark(route, method, false)
                    if (route == null && !(method == Method.SIMILAR && missingSeed(failure))) throw failure
                    null
                }
                fun filterScoped(items: List<Song>): List<Song> = items.asSequence().filter { song ->
                    song.serverId == scope.serverId && song.id.isNotBlank() &&
                        (scope.folderId == null || song.musicFolderId == scope.folderId) &&
                        song.contentType?.let { !it.startsWith("video/", ignoreCase = true) } != false
                }.distinctBy(Song::id).toList()
                val seed = songs.firstOrNull { it.isStarred } ?: songs.firstOrNull { it.playCount > 0 }
                val trySimilar = scope.folderId == null && seed != null &&
                    capability(guaranteedRoute, Method.SIMILAR) != false &&
                    (config.capabilities.serverType.equals("navidrome", ignoreCase = true) ||
                        capability(selectedRoute, Method.SIMILAR) == true)
                suspend fun random(size: Int = SUPPLEMENT_MAX_SONGS, genre: String? = null) = call(Method.RANDOM) {
                    api.getRandomSongsBackgroundWithRoute(scope.serverId, size = size, genre = genre, musicFolderId = scope.folderId)
                }
                suspend fun search() = call(Method.SEARCH) {
                    val query = (sequenceOf(seed) + songs.asSequence()).filterNotNull()
                        .map { it.displayArtist.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
                    api.searchSongsBackgroundWithRoute(scope.serverId, query, SUPPLEMENT_MAX_SONGS, scope.folderId)
                }
                if (!current() || offline.first()) return@withLock DiscoveryResult.EMPTY
                remoteRetry[scope.serverId] = clock.elapsedMs() + REMOTE_COOLDOWN_MS
                try {
                    val collected = LinkedHashMap<String, Song>()
                    val similarIds = LinkedHashSet<String>()
                    var rateLimited = false
                    var randomSupported = capability(guaranteedRoute, Method.RANDOM) != false
                    val canSearch = capability(guaranteedRoute, Method.SEARCH) != false

                    // Channel 1: getSimilarSongs2 (regular daily discovery when not folder-restricted).
                    if (trySimilar && seed != null) {
                        val similar = call(Method.SIMILAR) {
                            api.getSimilarSongs2BackgroundWithRoute(scope.serverId, seed.id, SIMILAR_SONGS_PAGE_SIZE)
                        }
                        if (similar?.retryAfterMs != null) rateLimited = true
                        filterScoped(similar?.value.orEmpty()).forEach { song ->
                            collected.putIfAbsent(song.id, song)
                            similarIds += song.id
                        }
                    }

                    // Channel 2: getArtistInfo2 (similar artists) + getTopSongs (regular daily discovery).
                    if (!rateLimited && scope.folderId == null && collected.size < SUPPLEMENT_MAX_SONGS &&
                        current() && !offline.first()
                    ) {
                        val (seedArtistId, seedArtistName) = resolveSeedArtist(songs, artistAffinity)
                        val artistNames = LinkedHashSet<String>()
                        if (seedArtistId != null) {
                            val artistInfo = runSuspendCatching {
                                api.getArtistInfo2(scope.serverId, seedArtistId, count = MAX_SIMILAR_ARTISTS)
                            }.getOrNull()
                            artistInfo?.similarArtists
                                ?.asSequence()
                                ?.map { it.name.trim() }
                                ?.filter(String::isNotEmpty)
                                ?.take(MAX_TOP_SONGS_ARTISTS)
                                ?.forEach(artistNames::add)
                        }
                        if (artistNames.isEmpty() && !seedArtistName.isNullOrBlank()) {
                            artistNames += seedArtistName
                        }
                        for (artistName in artistNames) {
                            if (collected.size >= SUPPLEMENT_MAX_SONGS || !current() || offline.first()) break
                            val topSongs = runSuspendCatching {
                                api.getTopSongs(scope.serverId, artistName, count = TOP_SONGS_PER_ARTIST)
                            }.getOrNull().orEmpty()
                            filterScoped(topSongs).forEach { song ->
                                collected.putIfAbsent(song.id, song)
                                similarIds += song.id
                            }
                        }
                    }

                    // Channel 3: Top affinity genres via getRandomSongs(genre).
                    if (!rateLimited && randomSupported && collected.size < SUPPLEMENT_MAX_SONGS &&
                        current() && !offline.first()
                    ) {
                        val topGenres = resolveTopGenres(scope, songs, genreAffinity, MAX_GENRE_RECALL_CALLS)
                        for (topGenre in topGenres) {
                            if (rateLimited || collected.size >= SUPPLEMENT_MAX_SONGS || !current() || offline.first()) break
                            val genreResult = random(size = TARGETED_GENRE_PAGE_SIZE, genre = topGenre)
                            if (genreResult == null) {
                                randomSupported = capability(guaranteedRoute, Method.RANDOM) != false
                                if (!randomSupported) break
                                continue
                            }
                            if (genreResult.retryAfterMs != null) rateLimited = true
                            filterScoped(genreResult.value).forEach { song ->
                                collected.putIfAbsent(song.id, song)
                            }
                        }
                    }

                    // Channel 4: Safe fallback when pool is still below minimum size.
                    val poolStillSmall = collected.isEmpty() || (songs.size + collected.size) < MINIMUM_LIST_SIZE
                    if (!rateLimited && poolStillSmall && current() && !offline.first()) {
                        if (randomSupported && capability(guaranteedRoute, Method.RANDOM) != false) {
                            val fallback = random(size = SUPPLEMENT_MAX_SONGS, genre = null)
                            if (fallback != null) {
                                filterScoped(fallback.value).forEach { song ->
                                    collected.putIfAbsent(song.id, song)
                                }
                            } else if (canSearch && current() && !offline.first()) {
                                search()?.value?.let(::filterScoped)?.forEach { song ->
                                    collected.putIfAbsent(song.id, song)
                                }
                            }
                        } else if (canSearch) {
                            search()?.value?.let(::filterScoped)?.forEach { song ->
                                collected.putIfAbsent(song.id, song)
                            }
                        }
                    }

                    val finalSongs = collected.values.take(SUPPLEMENT_MAX_SONGS)
                    val admittedIds = finalSongs.mapTo(HashSet(finalSongs.size)) { it.id }
                    DiscoveryResult(
                        songs = finalSongs,
                        similarSongIds = similarIds.filterTo(LinkedHashSet()) { it in admittedIds },
                    )
                } catch (cancelled: CancellationException) {
                    if (cancelled !is TimeoutCancellationException) remoteRetry.remove(scope.serverId)
                    throw cancelled
                } catch (failure: Exception) {
                    val delayMs = when (failure) {
                        is SubsonicApiException -> failure.retryAfterMs ?: REMOTE_COOLDOWN_MS.takeIf { failure.httpStatusCode == 429 }
                        is SubsonicHttpStatusException -> failure.retryAfterMs ?: REMOTE_COOLDOWN_MS.takeIf { failure.statusCode == 429 }
                        is SSLException -> AUTH_COOLDOWN_MS
                        else -> null
                    }
                    if (delayMs != null) defer(delayMs)
                    DiscoveryResult.EMPTY
                }
            }
        } ?: DiscoveryResult.EMPTY
    }

    private fun resolveSeedArtist(
        songs: List<Song>,
        artistAffinity: Map<String, Double>,
    ): Pair<String?, String?> {
        val byNormalizedName = LinkedHashMap<String, Pair<String?, String>>()
        for (song in songs) {
            val name = song.displayArtist.trim()
            if (name.isEmpty()) continue
            val key = "artist:${normalizeGenre(name)}"
            val artistId = song.artistId?.takeIf(String::isNotBlank)
            val existing = byNormalizedName[key]
            if (existing == null || (existing.first == null && artistId != null)) {
                byNormalizedName[key] = artistId to name
            }
        }
        val topAffinity = artistAffinity.entries
            .asSequence()
            .filter { it.value > 0.0 }
            .sortedWith(compareByDescending<Map.Entry<String, Double>> { it.value }.thenBy { it.key })
            .mapNotNull { (key, _) -> byNormalizedName[key] }
            .firstOrNull()
        if (topAffinity != null) return topAffinity
        val fallbackSong = songs.firstOrNull { it.isStarred && it.displayArtist.isNotBlank() }
            ?: songs.firstOrNull { it.playCount > 0 && it.displayArtist.isNotBlank() }
            ?: songs.firstOrNull { it.displayArtist.isNotBlank() }
        return fallbackSong?.artistId?.takeIf(String::isNotBlank) to
            fallbackSong?.displayArtist?.trim()?.takeIf(String::isNotEmpty)
    }

    private suspend fun resolveTopGenres(
        scope: DailyScope,
        songs: List<Song>,
        genreAffinity: Map<String, Double>,
        limit: Int,
    ): List<String> {
        if (limit <= 0) return emptyList()
        val displayByKey = LinkedHashMap<String, String>()
        for (song in songs) {
            for (raw in song.genres) {
                val trimmed = raw.trim()
                if (trimmed.isEmpty()) continue
                val key = "genre:${normalizeGenre(trimmed)}"
                displayByKey.putIfAbsent(key, trimmed)
            }
        }
        val resolved = ArrayList<String>(limit)
        fun addUnique(genre: String) {
            val trimmed = genre.trim()
            if (trimmed.isEmpty()) return
            if (resolved.none { it.equals(trimmed, ignoreCase = true) }) {
                resolved += trimmed
            }
        }
        genreAffinity.entries
            .asSequence()
            .filter { it.value > 0.0 }
            .sortedWith(compareByDescending<Map.Entry<String, Double>> { it.value }.thenBy { it.key })
            .forEach { (key, _) ->
                if (resolved.size >= limit) return@forEach
                displayByKey[key]?.let(::addUnique)
            }
        if (resolved.size < limit) {
            store.topAffinityGenres(scope.serverId, scope.folderKey, limit = limit).forEach { genre ->
                if (resolved.size < limit) addUnique(genre)
            }
        }
        return resolved
    }

    private fun normalizeGenre(value: String): String = Normalizer
        .normalize(value, Normalizer.Form.NFKC)
        .trim()
        .lowercase(Locale.ROOT)

    private fun mapListenOutcome(outcome: String, earlySkip: Boolean): ListenOutcome = when (outcome) {
        DailyRecommendationListenEventEntity.QUALIFIED -> ListenOutcome.QUALIFIED
        DailyRecommendationListenEventEntity.COMPLETED -> ListenOutcome.COMPLETED
        DailyRecommendationListenEventEntity.REPLAY -> ListenOutcome.REPLAY
        DailyRecommendationListenEventEntity.PLAY_NEXT -> ListenOutcome.PLAY_NEXT
        DailyRecommendationListenEventEntity.ADD_TO_PLAYLIST -> ListenOutcome.ADD_TO_PLAYLIST
        DailyRecommendationListenEventEntity.MID_ABANDON -> ListenOutcome.MID_ABANDON
        DailyRecommendationListenEventEntity.EARLY_SKIP -> ListenOutcome.EARLY_SKIP
        DailyRecommendationListenEventEntity.DISLIKE -> ListenOutcome.DISLIKE
        else -> if (earlySkip) ListenOutcome.EARLY_SKIP else ListenOutcome.QUALIFIED
    }

    private fun missingSeed(failure: Exception): Boolean = failure is SubsonicApiException &&
        failure.retryAfterMs == null && failure.httpStatusCode == null && failure.code == SubsonicApiException.ERROR_NOT_FOUND

    override suspend fun readPlayable(scope: DailyScope, token: String, day: Long, revision: Long): List<Song> {
        if (store.tokenFor(scope.serverId) != token) return emptyList()
        val row = observe(scope, day).first()?.takeIf { it.day == day && it.revision == revision } ?: return emptyList()
        val playable = playable(scope, row.songs)
        if (store.tokenFor(scope.serverId) != token) return emptyList()
        return playable
    }

    private suspend fun playable(scope: DailyScope, songs: List<Song>): List<Song> {
        val scoped = songs.filter { it.serverId == scope.serverId }
        if (scope.local) {
            val permitted = store.playableLocalIds(scope.serverId, scope.roots, scoped.map(Song::id))
            return scoped.filter { it.id in permitted }
        }
        if (!offline.first() && hasNetwork()) return scoped
        val completedIds = downloads.observeCompletedSongIds(scope.serverId).first()
        val profile = networkPolicy.currentProfile(playbackSettings.settings.first())
        return withContext(Dispatchers.IO) {
            scoped.filter { song ->
                song.id in completedIds || streamCache.isTrackFullyCached(
                    AudioCacheKeyFactory.createKey(scope.serverId, song.id, profile),
                )
            }
        }
    }

    private fun hasNetwork(): Boolean {
        val manager = network ?: return false
        return manager.activeNetwork != null
    }

    private companion object {
        const val ALGORITHM_VERSION = DAILY_RECOMMENDATIONS_ALGORITHM_VERSION
        private val RANKING_WEIGHTS = DailyRecommendationWeights()
        const val MINIMUM_LIST_SIZE = 8
        const val SUPPLEMENT_MAX_SONGS = 40
        const val SIMILAR_SONGS_PAGE_SIZE = 20
        const val MAX_SIMILAR_ARTISTS = 6
        const val MAX_TOP_SONGS_ARTISTS = 2
        const val TOP_SONGS_PER_ARTIST = 10
        const val MAX_GENRE_RECALL_CALLS = 2
        const val TARGETED_GENRE_PAGE_SIZE = 20
        const val REMOTE_TIMEOUT_MS = 4_500L
        const val REMOTE_COOLDOWN_MS = 15 * 60_000L
        const val AUTH_COOLDOWN_MS = 60 * 60_000L
        const val UNSUPPORTED_TTL_MS = 24 * 60 * 60_000L
        const val CAPABILITY_TTL_MS = 7 * UNSUPPORTED_TTL_MS
    }
}
