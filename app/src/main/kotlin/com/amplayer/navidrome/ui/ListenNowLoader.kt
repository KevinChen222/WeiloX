package com.amplayer.navidrome.ui

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.database.LibraryDirectorySection
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.AlbumListType
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.CacheResourceKind
import com.amplayer.navidrome.core.model.CacheRuntimePolicy
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.CatalogSyncPageRequest
import com.amplayer.navidrome.core.source.CatalogSyncScope
import com.amplayer.navidrome.core.source.PluginRandomSongsRequest
import com.amplayer.navidrome.core.source.PluginSnapshotStorageController
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.data.HomeSectionKey
import com.amplayer.navidrome.ui.browse.recordHomeRefreshDiagnostic
import com.amplayer.navidrome.ui.home.HomeTopPicksSelector
import com.amplayer.navidrome.ui.plugin.toListenNowSectionsState
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch

/**
 * Loads and merges Listen Now home carousels and staged background directory refreshes while
 * preserving the global `<= 4` online sync concurrency cap, active session-epoch guards, and
 * strict demand-gating so disabled sections trigger zero unnecessary network/Room work.
 */
internal class ListenNowLoader(
    private val libraryRepository: LibraryRepository,
    private val sessionCoordinator: ServerSessionCoordinator,
    private val sourceRegistry: SourceRegistry? = null,
    private val snapshotStorage: PluginSnapshotStorageController? = null,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val onDiagnosticLog: (String) -> Unit = ::recordHomeRefreshDiagnostic,
) {
    private val topPicksRefreshSeeds = ConcurrentHashMap<ServerId, AtomicInteger>()

    private fun resolveTopPicksSeed(serverId: ServerId, bump: Boolean): Int {
        val counter = topPicksRefreshSeeds.computeIfAbsent(serverId) { AtomicInteger(0) }
        return if (bump) counter.incrementAndGet() else counter.get()
    }
    /**
     * Loads a plugin source's Home feed into [ListenNowSectionsState] with per-account SWR disk
     * hydration (`HOME_DYNAMIC_FEED` TTL) without touching Room catalog tables.
     */
    suspend fun loadPluginSections(
        serverId: ServerId,
        epoch: Long,
        force: Boolean = false,
        hasVisibleSections: () -> Boolean = { false },
        updateSections: ((ListenNowSectionsState) -> ListenNowSectionsState) -> Unit,
        onRefreshingChanged: (Boolean) -> Unit,
        onError: (Throwable?) -> Unit = {},
        isAuthCurrent: () -> Boolean = { true },
        isRequestCurrent: () -> Boolean = { true },
    ) {
        fun isCurrent(): Boolean =
            sessionCoordinator.isSessionCurrent(epoch, serverId) && isAuthCurrent() && isRequestCurrent()
        fun checkCurrent(stage: String): Boolean {
            val sessionOk = sessionCoordinator.isSessionCurrent(epoch, serverId)
            val authOk = isAuthCurrent()
            val tokenOk = isRequestCurrent()
            if (sessionOk && authOk && tokenOk) return true
            onDiagnosticLog("loadPluginSections skip($stage) server=${serverId.value} epoch=$epoch session=$sessionOk auth=$authOk token=$tokenOk")
            return false
        }
        onDiagnosticLog("loadPluginSections start server=${serverId.value} epoch=$epoch force=$force")
        if (!checkCurrent("start")) return
        var hasCachedHome = hasVisibleSections()
        if (!force && snapshotStorage != null) {
            val snapshot = runSuspendCatching { snapshotStorage.loadHomeFeedSnapshot(serverId) }.getOrNull()
            if (!checkCurrent("post_snapshot")) return
            if (snapshot != null) {
                val hydrated = snapshot.data.toListenNowSectionsState(fallbackServerId = serverId)
                if (hydrated.heroItems.isNotEmpty() || hydrated.customSections.isNotEmpty()) {
                    hasCachedHome = true
                    updateSections { current ->
                        if (!isCurrent()) return@updateSections current
                        val merged = hydrated.copy(recentItems = current.recentItems)
                        if (merged == current) current else merged
                    }
                    val ttlMs = CacheRuntimePolicy.ttlMs(CacheResourceKind.HOME_DYNAMIC_FEED)
                    if (snapshot.isFreshAt(clockMs(), ttlMs)) {
                        onDiagnosticLog("loadPluginSections cache_hit server=${serverId.value} heroCount=${hydrated.heroItems.size} sectionCount=${hydrated.customSections.size}")
                        return
                    }
                }
            }
        }
        val registry = sourceRegistry
        if (registry == null) return onDiagnosticLog("loadPluginSections skip(no_registry) server=${serverId.value}")
        val showRefreshingIndicator = force || !hasCachedHome
        if (showRefreshingIndicator) onRefreshingChanged(true)
        try {
            val feedResult = runSuspendCatching { registry.loadHomeFeed(serverId).getOrThrow() }
            if (!checkCurrent("post_fetch")) return
            feedResult.onSuccess { feed ->
                val baseNext = feed.toListenNowSectionsState(fallbackServerId = serverId)
                val next = if (
                    feed.heroItems.isEmpty() && baseNext.heroItems.isEmpty() &&
                    registry.capabilitiesFor(serverId)?.supportsFullCatalogSync == true
                ) {
                    val roomPicks = HomeTopPicksSelector.loadFromRepository(
                        libraryRepository = libraryRepository, serverId = serverId, musicFolderId = null,
                        recentAlbums = emptyList(), nowMs = clockMs(),
                        refreshSeed = resolveTopPicksSeed(serverId, bump = force),
                    )
                    if (roomPicks.isNotEmpty()) baseNext.copy(heroItems = roomPicks) else baseNext
                } else baseNext
                val hasNetworkContent = next.heroItems.isNotEmpty() || next.customSections.isNotEmpty()
                var preservedExistingOnEmptyForce = false
                var skippedForStaleSession = false
                updateSections { current ->
                    if (!isCurrent()) {
                        skippedForStaleSession = true
                        preservedExistingOnEmptyForce = false
                        return@updateSections current
                    }
                    skippedForStaleSession = false
                    val hasCurrentVisible = current.heroItems.isNotEmpty() || current.customSections.isNotEmpty()
                    if (!hasNetworkContent && (hasCachedHome || hasCurrentVisible)) {
                        preservedExistingOnEmptyForce = true
                        current
                    } else {
                        preservedExistingOnEmptyForce = false
                        val merged = next.copy(recentItems = current.recentItems)
                        if (merged == current) current else merged
                    }
                }
                if (skippedForStaleSession) {
                    checkCurrent("commit")
                } else if (isCurrent()) {
                    onError(null)
                    onDiagnosticLog("loadPluginSections complete server=${serverId.value} force=$force heroCount=${next.heroItems.size} sectionCount=${next.customSections.size} preserved=$preservedExistingOnEmptyForce")
                }
                if (!preservedExistingOnEmptyForce && !skippedForStaleSession && snapshotStorage != null && hasNetworkContent && isCurrent()) {
                    runSuspendCatching { snapshotStorage.saveHomeFeedSnapshot(serverId, feed) }
                }
            }.onFailure { err ->
                onDiagnosticLog("loadPluginSections failed server=${serverId.value} force=$force err=${err.javaClass.simpleName}")
                if (!hasCachedHome && !hasVisibleSections() && isCurrent()) onError(err)
            }
        } catch (ce: CancellationException) {
            throw ce
        } finally {
            if (showRefreshingIndicator && isCurrent()) onRefreshingChanged(false)
        }
    }

    suspend fun loadLocalSections(
        serverId: ServerId,
        epoch: Long,
        enabledSections: Set<HomeSectionKey> = HomeSectionKey.DefaultEnabled,
        force: Boolean = false,
        currentSections: () -> ListenNowSectionsState = { ListenNowSectionsState() },
        updateSections: ((ListenNowSectionsState) -> ListenNowSectionsState) -> Unit,
    ) {
        val newest = if (HomeSectionKey.NEWEST in enabledSections || HomeSectionKey.STARRED_ALBUMS in enabledSections) {
            libraryRepository.loadLocalAlbums(serverId, AlbumListType.NEWEST, limit = HOME_SECTION_PAGE_SIZE)
        } else persistentListOf()
        val recent = persistentListOf<Album>()
        val frequent = if (HomeSectionKey.FREQUENT in enabledSections) {
            libraryRepository.loadLocalAlbums(serverId, AlbumListType.FREQUENT, limit = HOME_SECTION_PAGE_SIZE)
        } else persistentListOf()
        val random = if (HomeSectionKey.RANDOM_ALBUMS in enabledSections) {
            libraryRepository.loadLocalAlbums(serverId, AlbumListType.RANDOM, limit = HOME_SECTION_PAGE_SIZE)
        } else persistentListOf()
        val starred = if (HomeSectionKey.STARRED_ALBUMS in enabledSections) newest.filter { it.isStarred }.toImmutableList() else persistentListOf()
        val randomSongs = if (HomeSectionKey.RANDOM_SONGS in enabledSections) loadLocalRandomSongs(serverId) else null
        val randomArtists = if (HomeSectionKey.RANDOM_ARTISTS in enabledSections) loadRoomRandomArtists(serverId) else null
        val artistRadioSeeds = if (HomeSectionKey.ARTIST_RADIO in enabledSections) loadRoomArtistRadioSeeds(serverId) else null
        val recordedRecentAlbums = currentSections().recentItems.filterIsInstance<HomeShelfItem.Album>().map { it.album }
        val topPicks = HomeTopPicksSelector.loadFromRepository(
            libraryRepository = libraryRepository, serverId = serverId, musicFolderId = null,
            recentAlbums = recordedRecentAlbums, nowMs = clockMs(),
            refreshSeed = resolveTopPicksSeed(serverId, bump = force),
        )
        if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return
        updateSections { current ->
            val base = mergeLocal(
                current = current,
                newest = if (HomeSectionKey.NEWEST in enabledSections) newest else current.newestAlbums,
                recent = if (HomeSectionKey.RECENT in enabledSections) recent else current.recentAlbums,
                frequent = if (HomeSectionKey.FREQUENT in enabledSections) frequent else current.frequentAlbums,
                starred = if (HomeSectionKey.STARRED_ALBUMS in enabledSections) starred else current.starredAlbums,
                random = if (HomeSectionKey.RANDOM_ALBUMS in enabledSections) random else current.randomAlbums,
            )
            val next = base.copy(
                heroItems = topPicks,
                randomSongs = randomSongs ?: base.randomSongs,
                randomArtists = randomArtists ?: base.randomArtists,
                artistRadioSeeds = artistRadioSeeds ?: base.artistRadioSeeds,
            )
            if (next == current) current else next
        }
    }

    /** Staged server refresh respecting the `<= 4` concurrency cap and demand-gated [enabledSections]. */
    suspend fun refreshMetadataAndListenNow(
        serverId: ServerId,
        musicFolderId: String?,
        epoch: Long,
        force: Boolean = false,
        enabledSections: Set<HomeSectionKey> = HomeSectionKey.DefaultEnabled,
        isOfflineMode: Boolean = false,
        currentSections: () -> ListenNowSectionsState,
        updateSections: ((ListenNowSectionsState) -> ListenNowSectionsState) -> Unit,
        onRefreshingChanged: (Boolean) -> Unit,
        isRequestCurrent: () -> Boolean = { true },
    ) {
        fun isCurrent(): Boolean = sessionCoordinator.isSessionCurrent(epoch, serverId) && isRequestCurrent()
        if (!isCurrent()) return
        val enabledStage1Types = selectAlbumListTypesForStage(STAGE1_SECTION_TYPES, enabledSections)
        val enabledStage2Types = selectAlbumListTypesForStage(STAGE2_SECTION_TYPES, enabledSections)
        val enabledAlbumTypes = enabledStage1Types + enabledStage2Types

        var hasCachedHome = false
        if (!force && enabledAlbumTypes.isNotEmpty()) {
            val cachedByType = coroutineScope {
                enabledAlbumTypes.associateWith { type ->
                    async {
                        runSuspendCatching {
                            libraryRepository.loadCachedHomeAlbums(
                                serverId = serverId,
                                type = type,
                                musicFolderId = musicFolderId,
                                limit = HOME_SECTION_PAGE_SIZE,
                            )
                        }.getOrDefault(persistentListOf())
                    }
                }.mapValues { (_, deferred) -> deferred.await() }
            }
            if (!isCurrent()) return
            val cachedNewest = cachedByType[AlbumListType.NEWEST]
            val cachedRecent = cachedByType[AlbumListType.RECENT]
            val cachedFrequent = cachedByType[AlbumListType.FREQUENT]
            val cachedStarred = cachedByType[AlbumListType.STARRED]
            val cachedRandom = cachedByType[AlbumListType.RANDOM]
            hasCachedHome = cachedByType.values.any { it.isNotEmpty() }
            if (hasCachedHome) {
                updateSections { current ->
                    mergeStage2(
                        current = current,
                        newest = cachedNewest?.ifEmpty { current.newestAlbums } ?: current.newestAlbums,
                        recent = cachedRecent?.ifEmpty { current.recentAlbums } ?: current.recentAlbums,
                        frequent = cachedFrequent?.ifEmpty { current.frequentAlbums } ?: current.frequentAlbums,
                        starred = cachedStarred?.ifEmpty { current.starredAlbums } ?: current.starredAlbums,
                        random = cachedRandom?.ifEmpty { current.randomAlbums } ?: current.randomAlbums,
                    )
                }
            }
        }

        val showRefreshingIndicator = force || (!hasCachedHome && enabledSections.isNotEmpty())
        if (showRefreshingIndicator) {
            onRefreshingChanged(true)
        }
        try {
            // Stage 1: Priority Home (max 2 concurrent calls, strictly demand-gated)
            var newest = currentSections().newestAlbums
            var recent = currentSections().recentAlbums
            if (enabledStage1Types.isNotEmpty()) {
                val stage1Results = loadHomeSectionsBatch(
                    serverId = serverId,
                    types = enabledStage1Types,
                    musicFolderId = musicFolderId,
                    force = force,
                    currentSections = currentSections,
                )
                stage1Results[AlbumListType.NEWEST]?.let { newest = it }
                stage1Results[AlbumListType.RECENT]?.let { recent = it }

                if (!isCurrent()) return
                updateSections { current ->
                    mergeStage1(current = current, newest = newest, recent = recent)
                }
            }

            // Stage 2: Secondary Home (max 3 concurrent calls, within <= 4 online sync cap)
            var frequent = currentSections().frequentAlbums
            var starred = currentSections().starredAlbums
            var random = currentSections().randomAlbums
            if (enabledStage2Types.isNotEmpty()) {
                val stage2Results = loadHomeSectionsBatch(
                    serverId = serverId,
                    types = enabledStage2Types,
                    musicFolderId = musicFolderId,
                    force = force,
                    currentSections = currentSections,
                )
                stage2Results[AlbumListType.FREQUENT]?.let { frequent = it }
                stage2Results[AlbumListType.STARRED]?.let { starred = it }
                stage2Results[AlbumListType.RANDOM]?.let { random = it }

                if (!isCurrent()) return
                updateSections { current ->
                    mergeStage2(
                        current = current,
                        newest = newest,
                        recent = recent,
                        frequent = frequent,
                        starred = starred,
                        random = random,
                    )
                }
            }

            // Stage 2b: Demand-gated extra shelves (at most 1 Subsonic call for RANDOM_SONGS;
            // RANDOM_ARTISTS and ARTIST_RADIO are pure Room with 0 extra network)
            val fetchedRandomSongs = if (HomeSectionKey.RANDOM_SONGS in enabledSections) {
                loadOnlineOrLocalRandomSongs(
                    serverId = serverId,
                    musicFolderId = musicFolderId,
                    isOfflineMode = isOfflineMode,
                    fallback = currentSections().randomSongs,
                )
            } else {
                null
            }
            val fetchedRandomArtists = if (HomeSectionKey.RANDOM_ARTISTS in enabledSections) {
                loadRoomRandomArtists(serverId)
            } else {
                null
            }
            val fetchedRadioSeeds = if (HomeSectionKey.ARTIST_RADIO in enabledSections) loadRoomArtistRadioSeeds(serverId) else null
            val topPicks = HomeTopPicksSelector.loadFromRepository(
                libraryRepository = libraryRepository, serverId = serverId, musicFolderId = musicFolderId,
                recentAlbums = recent, nowMs = clockMs(), refreshSeed = resolveTopPicksSeed(serverId, bump = force),
            )
            if (fetchedRandomSongs != null || fetchedRandomArtists != null || fetchedRadioSeeds != null || topPicks.isNotEmpty()) {
                if (!isCurrent()) return
                updateSections { current ->
                    val next = current.copy(
                        heroItems = if (topPicks.isNotEmpty()) topPicks else current.heroItems,
                        randomSongs = fetchedRandomSongs ?: current.randomSongs,
                        randomArtists = fetchedRandomArtists?.ifEmpty { current.randomArtists } ?: current.randomArtists,
                        artistRadioSeeds = fetchedRadioSeeds?.ifEmpty { current.artistRadioSeeds } ?: current.artistRadioSeeds,
                    )
                    if (next == current) current else next
                }
            }

            // Stage 3: Gentle background directory indexes (max 2 concurrent, then sequential)
            if (!isCurrent()) return
            coroutineScope {
                launch {
                    runSuspendCatching {
                        if (force) {
                            libraryRepository.refreshMusicFolders(serverId)
                        } else {
                            libraryRepository.refreshDirectoryIfStale(
                                serverId,
                                LibraryDirectorySection.MUSIC_FOLDERS,
                                musicFolderId,
                            )
                        }
                    }
                }
                launch {
                    runSuspendCatching {
                        if (force) {
                            libraryRepository.refreshGenres(serverId)
                        } else {
                            libraryRepository.refreshDirectoryIfStale(
                                serverId,
                                LibraryDirectorySection.GENRES,
                                musicFolderId,
                            )
                        }
                    }
                }
            }

            if (!isCurrent()) return
            runSuspendCatching {
                if (force) libraryRepository.refreshPlaylists(serverId)
                else libraryRepository.refreshDirectoryIfStale(serverId, LibraryDirectorySection.PLAYLISTS, musicFolderId)
            }

            if (!isCurrent()) return
            runSuspendCatching { libraryRepository.reconcileStarred(serverId, musicFolderId, afterQueueDrain = force) }

            if (!isCurrent()) return
            runSuspendCatching {
                if (force) libraryRepository.refreshArtists(serverId, musicFolderId)
                else libraryRepository.refreshDirectoryIfStale(serverId, LibraryDirectorySection.ARTISTS, musicFolderId)
            }

            // Backfill Room-backed artist shelves if artists were just synced into an empty DB.
            if (!isCurrent()) return
            val snapshotAfterStage3 = currentSections()
            val needsRandomArtistsBackfill = HomeSectionKey.RANDOM_ARTISTS in enabledSections && snapshotAfterStage3.randomArtists.isEmpty()
            val needsRadioBackfill = HomeSectionKey.ARTIST_RADIO in enabledSections && snapshotAfterStage3.artistRadioSeeds.isEmpty()
            if (needsRandomArtistsBackfill || needsRadioBackfill) {
                val backfilledArtists = if (needsRandomArtistsBackfill) loadRoomRandomArtists(serverId) else null
                val backfilledRadio = if (needsRadioBackfill) loadRoomArtistRadioSeeds(serverId) else null
                if (!isCurrent()) return
                updateSections { current ->
                    val next = current.copy(
                        randomArtists = backfilledArtists?.ifEmpty { current.randomArtists } ?: current.randomArtists,
                        artistRadioSeeds = backfilledRadio?.ifEmpty { current.artistRadioSeeds } ?: current.artistRadioSeeds,
                    )
                    if (next == current) current else next
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } finally {
            if (showRefreshingIndicator && isCurrent()) onRefreshingChanged(false)
        }
    }

    /**
     * Incrementally loads only newly-enabled sections whose data is currently empty, avoiding
     * redundant network/DB fetches for already-populated or disabled sections.
     */
    suspend fun loadMissingEnabledSections(
        serverId: ServerId,
        musicFolderId: String?,
        isLocalFolder: Boolean,
        isOfflineMode: Boolean,
        epoch: Long,
        enabledSections: Set<HomeSectionKey>,
        currentSections: () -> ListenNowSectionsState,
        updateSections: ((ListenNowSectionsState) -> ListenNowSectionsState) -> Unit,
    ) {
        if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return
        val snapshot = currentSections()
        val missingAlbumTypes = buildList {
            if (HomeSectionKey.NEWEST in enabledSections && snapshot.newestAlbums.isEmpty()) add(AlbumListType.NEWEST)
            if (!isLocalFolder && HomeSectionKey.RECENT in enabledSections && snapshot.recentAlbums.isEmpty()) add(AlbumListType.RECENT)
            if (HomeSectionKey.FREQUENT in enabledSections && snapshot.frequentAlbums.isEmpty()) add(AlbumListType.FREQUENT)
            if (HomeSectionKey.STARRED_ALBUMS in enabledSections && snapshot.starredAlbums.isEmpty()) add(AlbumListType.STARRED)
            if (HomeSectionKey.RANDOM_ALBUMS in enabledSections && snapshot.randomAlbums.isEmpty()) add(AlbumListType.RANDOM)
        }
        if (missingAlbumTypes.isNotEmpty()) {
            if (isLocalFolder) {
                val loaded = missingAlbumTypes.associateWith { type ->
                    if (type == AlbumListType.STARRED) {
                        libraryRepository.loadLocalAlbums(serverId, AlbumListType.NEWEST, limit = HOME_SECTION_PAGE_SIZE)
                            .filter { it.isStarred }
                            .toImmutableList()
                    } else {
                        libraryRepository.loadLocalAlbums(serverId, type, limit = HOME_SECTION_PAGE_SIZE)
                    }
                }
                if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return
                updateSections { cur ->
                    mergeLocal(
                        current = cur,
                        newest = loaded[AlbumListType.NEWEST] ?: cur.newestAlbums,
                        recent = loaded[AlbumListType.RECENT] ?: cur.recentAlbums,
                        frequent = loaded[AlbumListType.FREQUENT] ?: cur.frequentAlbums,
                        starred = loaded[AlbumListType.STARRED] ?: cur.starredAlbums,
                        random = loaded[AlbumListType.RANDOM] ?: cur.randomAlbums,
                    )
                }
            } else {
                // Respect <= 4 concurrency by chunking at most 3 concurrent album requests per batch.
                for (batch in missingAlbumTypes.chunked(MAX_CONCURRENT_HOME_BATCH)) {
                    if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return
                    val loaded = loadHomeSectionsBatch(
                        serverId = serverId,
                        types = batch,
                        musicFolderId = musicFolderId,
                        force = false,
                        currentSections = currentSections,
                    )
                    if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return
                    updateSections { cur ->
                        mergeStage2(
                            current = cur,
                            newest = loaded[AlbumListType.NEWEST] ?: cur.newestAlbums,
                            recent = loaded[AlbumListType.RECENT] ?: cur.recentAlbums,
                            frequent = loaded[AlbumListType.FREQUENT] ?: cur.frequentAlbums,
                            starred = loaded[AlbumListType.STARRED] ?: cur.starredAlbums,
                            random = loaded[AlbumListType.RANDOM] ?: cur.randomAlbums,
                        )
                    }
                }
            }
        }

        val currentNow = currentSections()
        val missingRandomSongs = if (HomeSectionKey.RANDOM_SONGS in enabledSections && currentNow.randomSongs.isEmpty()) {
            if (isLocalFolder || isOfflineMode) {
                loadLocalRandomSongs(serverId)
            } else {
                loadOnlineOrLocalRandomSongs(
                    serverId = serverId,
                    musicFolderId = musicFolderId,
                    isOfflineMode = false,
                    fallback = currentNow.randomSongs,
                )
            }
        } else {
            null
        }
        val missingRandomArtists = if (HomeSectionKey.RANDOM_ARTISTS in enabledSections && currentNow.randomArtists.isEmpty()) {
            loadRoomRandomArtists(serverId)
        } else {
            null
        }
        val missingRadioSeeds = if (HomeSectionKey.ARTIST_RADIO in enabledSections && currentNow.artistRadioSeeds.isEmpty()) {
            loadRoomArtistRadioSeeds(serverId)
        } else {
            null
        }
        if (missingRandomSongs != null || missingRandomArtists != null || missingRadioSeeds != null) {
            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return
            updateSections { cur ->
                val next = cur.copy(
                    randomSongs = missingRandomSongs ?: cur.randomSongs,
                    randomArtists = missingRandomArtists ?: cur.randomArtists,
                    artistRadioSeeds = missingRadioSeeds ?: cur.artistRadioSeeds,
                )
                if (next == cur) cur else next
            }
        }
    }

    private suspend fun loadOnlineOrLocalRandomSongs(
        serverId: ServerId,
        musicFolderId: String?,
        isOfflineMode: Boolean,
        fallback: ImmutableList<Song>,
    ): ImmutableList<Song> {
        val registry = sourceRegistry?.takeIf {
            !isOfflineMode && it.getSource(serverId) != null && it.capabilitiesFor(serverId)?.supportsRandomSongs == true
        }
        if (registry != null) {
            val request = PluginRandomSongsRequest(size = HOME_RANDOM_SONGS_SIZE, musicFolderId = musicFolderId)
            val remote = runSuspendCatching { registry.getRandomSongs(serverId, request).getOrNull() }.getOrNull()
            if (!remote.isNullOrEmpty()) return remote
        }
        return loadLocalRandomSongs(serverId).ifEmpty { fallback }
    }

    private suspend fun loadLocalRandomSongs(serverId: ServerId): ImmutableList<Song> =
        runSuspendCatching { libraryRepository.getRandomSongs(serverId, limit = HOME_RANDOM_SONGS_SIZE) }.getOrDefault(persistentListOf())

    private suspend fun loadRoomRandomArtists(serverId: ServerId): ImmutableList<Artist> =
        runSuspendCatching { libraryRepository.getRandomArtists(serverId, limit = HOME_RANDOM_ARTISTS_SIZE) }.getOrDefault(persistentListOf())

    private suspend fun loadRoomArtistRadioSeeds(serverId: ServerId): ImmutableList<Artist> {
        val starred = runSuspendCatching {
            libraryRepository.observeStarredArtists(serverId).firstOrNull().orEmpty()
        }.getOrDefault(emptyList())
        val random = runSuspendCatching {
            libraryRepository.getRandomArtists(serverId, limit = HOME_ARTIST_RADIO_POOL_SIZE)
        }.getOrDefault(persistentListOf())
        return buildArtistRadioSeeds(
            starredArtists = starred,
            randomArtists = random,
            limit = HOME_ARTIST_RADIO_SIZE,
        )
    }

    private suspend fun loadHomeSectionsBatch(
        serverId: ServerId,
        types: List<AlbumListType>,
        musicFolderId: String?,
        force: Boolean,
        currentSections: () -> ListenNowSectionsState,
    ): Map<AlbumListType, ImmutableList<Album>> = coroutineScope {
        types.associateWith { type ->
            async {
                loadHomeSectionAlbums(
                    serverId = serverId,
                    type = type,
                    musicFolderId = musicFolderId,
                    force = force,
                    fallback = currentSections().sectionFor(type),
                )
            }
        }.mapValues { (_, deferred) -> deferred.await() }
    }

    private suspend fun loadHomeSectionAlbums(
        serverId: ServerId,
        type: AlbumListType,
        musicFolderId: String?,
        force: Boolean,
        fallback: ImmutableList<Album>,
    ): ImmutableList<Album> = runSuspendCatching {
        val result = libraryRepository.loadHomeAlbumsIfStale(
            serverId = serverId,
            type = type,
            musicFolderId = musicFolderId,
            limit = HOME_SECTION_PAGE_SIZE,
            force = force,
        )
        if (result.exceptionOrNull() is UnsupportedOperationException) {
            if (type == AlbumListType.NEWEST) {
                val sharedHead = libraryRepository.loadNewestAlbumsForHome(
                    serverId = serverId,
                    musicFolderId = musicFolderId,
                    limit = HOME_SECTION_PAGE_SIZE,
                )
                if (sharedHead.exceptionOrNull() !is UnsupportedOperationException) {
                    return@runSuspendCatching sharedHead.getOrThrow()
                }
            }
            val registry = sourceRegistry?.takeIf {
                it.getSource(serverId) != null && it.capabilitiesFor(serverId)?.supportsFullCatalogSync == true
            }
            val request = CatalogSyncPageRequest(
                scope = CatalogSyncScope.ALBUM_LIST,
                limit = HOME_SECTION_PAGE_SIZE,
                musicFolderId = musicFolderId,
                albumListType = type,
            )
            registry?.syncCatalogPage(serverId, request)?.getOrNull()?.albums ?: fallback
        } else {
            result.getOrThrow()
        }
    }.getOrElse { fallback }

    private fun ListenNowSectionsState.sectionFor(type: AlbumListType): ImmutableList<Album> = when (type) {
        AlbumListType.NEWEST -> newestAlbums
        AlbumListType.RECENT -> recentAlbums
        AlbumListType.FREQUENT -> frequentAlbums
        AlbumListType.STARRED -> starredAlbums
        AlbumListType.RANDOM -> randomAlbums
        AlbumListType.ALPHABETICAL_BY_NAME,
        AlbumListType.BY_GENRE,
        -> persistentListOf()
    }

    companion object {
        const val HOME_SECTION_PAGE_SIZE: Int = com.amplayer.navidrome.data.RecentlyPlayedContainerStore.MAX_RECENT_CONTAINERS
        const val HOME_HERO_LIMIT: Int = 6
        const val HOME_RANDOM_SONGS_SIZE: Int = 20
        const val HOME_RANDOM_ARTISTS_SIZE: Int = 16
        const val HOME_ARTIST_RADIO_SIZE: Int = 12
        private const val HOME_ARTIST_RADIO_POOL_SIZE: Int = 24
        private const val MAX_CONCURRENT_HOME_BATCH: Int = 3

        private val STAGE1_SECTION_TYPES = listOf(
            AlbumListType.NEWEST,
            AlbumListType.RECENT,
        )

        private val STAGE2_SECTION_TYPES = listOf(
            AlbumListType.FREQUENT,
            AlbumListType.STARRED,
            AlbumListType.RANDOM,
        )

        internal fun selectAlbumListTypesForStage(
            stageTypes: List<AlbumListType>,
            enabledSections: Set<HomeSectionKey>,
        ): List<AlbumListType> = stageTypes.filter { type ->
            val key = albumListTypeToHomeSectionKey(type)
            key != null && key in enabledSections
        }

        private fun albumListTypeToHomeSectionKey(type: AlbumListType): HomeSectionKey? = when (type) {
            AlbumListType.RECENT -> HomeSectionKey.RECENT
            AlbumListType.NEWEST -> HomeSectionKey.NEWEST
            AlbumListType.FREQUENT -> HomeSectionKey.FREQUENT
            AlbumListType.STARRED -> HomeSectionKey.STARRED_ALBUMS
            AlbumListType.RANDOM -> HomeSectionKey.RANDOM_ALBUMS
            AlbumListType.ALPHABETICAL_BY_NAME,
            AlbumListType.BY_GENRE,
            -> null
        }

        /**
         * Derives up to [limit] deduplicated seed artists for the Artist Radio shelf, preferring
         * artists with cover art while keeping starred artists ahead of random Room candidates.
         */
        internal fun buildArtistRadioSeeds(
            starredArtists: List<Artist>,
            randomArtists: List<Artist>,
            limit: Int = HOME_ARTIST_RADIO_SIZE,
        ): ImmutableList<Artist> {
            if (limit <= 0) return persistentListOf()
            val deduped = LinkedHashMap<String, Artist>(starredArtists.size + randomArtists.size)
            for (artist in starredArtists) {
                deduped.putIfAbsent(artist.id, artist)
            }
            for (artist in randomArtists) {
                deduped.putIfAbsent(artist.id, artist)
            }
            if (deduped.isEmpty()) return persistentListOf()
            val withCover = ArrayList<Artist>(deduped.size)
            val withoutCover = ArrayList<Artist>(deduped.size)
            for (artist in deduped.values) {
                if (!artist.coverArtId.isNullOrBlank()) {
                    withCover.add(artist)
                } else {
                    withoutCover.add(artist)
                }
            }
            return (withCover + withoutCover).take(limit).toImmutableList()
        }

        internal fun mergeLocal(
            current: ListenNowSectionsState,
            newest: ImmutableList<Album>,
            recent: ImmutableList<Album>,
            frequent: ImmutableList<Album>,
            starred: ImmutableList<Album>,
            random: ImmutableList<Album>,
        ): ListenNowSectionsState {
            val hero = (newest + frequent + recent)
                .distinctBy { it.id }
                .take(HOME_HERO_LIMIT)
                .toImmutableList()
            val resolvedHero = when {
                hero.isEmpty() -> current.heroAlbums
                hero.map { it.id } == current.heroAlbums.map { it.id } -> current.heroAlbums
                else -> hero
            }
            val next = current.copy(
                heroAlbums = resolvedHero,
                recentAlbums = if (recent == current.recentAlbums) current.recentAlbums else recent,
                newestAlbums = if (newest == current.newestAlbums) current.newestAlbums else newest,
                frequentAlbums = if (frequent == current.frequentAlbums) current.frequentAlbums else frequent,
                starredAlbums = if (starred == current.starredAlbums) current.starredAlbums else starred,
                randomAlbums = if (random == current.randomAlbums) current.randomAlbums else random,
                recentItems = current.recentItems,
            )
            return if (next == current) current else next
        }

        internal fun mergeStage1(
            current: ListenNowSectionsState,
            newest: ImmutableList<Album>,
            recent: ImmutableList<Album>,
        ): ListenNowSectionsState {
            // Preserve existing hero carousel during Stage 1 pull-to-refresh so covers never
            // swap to `newest + recent` and then swap back 200ms later when Stage 2 arrives.
            val hero = if (current.heroAlbums.isNotEmpty()) {
                current.heroAlbums
            } else {
                (newest + recent)
                    .distinctBy { it.id }
                    .take(HOME_HERO_LIMIT)
                    .toImmutableList()
            }
            val nextNewest = if (newest == current.newestAlbums) current.newestAlbums else newest
            val nextRecent = if (recent == current.recentAlbums) current.recentAlbums else recent
            val next = current.copy(
                heroAlbums = hero,
                newestAlbums = nextNewest,
                recentAlbums = nextRecent,
            )
            return if (next == current) current else next
        }

        internal fun mergeStage2(
            current: ListenNowSectionsState,
            newest: ImmutableList<Album>,
            recent: ImmutableList<Album>,
            frequent: ImmutableList<Album>,
            starred: ImmutableList<Album>,
            random: ImmutableList<Album>,
        ): ListenNowSectionsState {
            val nextHero = (frequent + newest + recent)
                .distinctBy { it.id }
                .take(HOME_HERO_LIMIT)
                .toImmutableList()
            val resolvedHero = when {
                nextHero.isEmpty() -> current.heroAlbums
                nextHero.map { it.id } == current.heroAlbums.map { it.id } -> current.heroAlbums
                else -> nextHero
            }
            val next = current.copy(
                heroAlbums = resolvedHero,
                newestAlbums = if (newest == current.newestAlbums) current.newestAlbums else newest,
                recentAlbums = if (recent == current.recentAlbums) current.recentAlbums else recent,
                frequentAlbums = if (frequent == current.frequentAlbums) current.frequentAlbums else frequent,
                starredAlbums = if (starred == current.starredAlbums) current.starredAlbums else starred,
                randomAlbums = if (random == current.randomAlbums) current.randomAlbums else random,
            )
            return if (next == current) current else next
        }
    }
}
