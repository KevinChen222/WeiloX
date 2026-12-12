package com.amplayer.navidrome.ui

import com.amplayer.navidrome.core.database.LibraryDirectorySection
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.AlbumListType
import com.amplayer.navidrome.core.model.CacheResourceKind
import com.amplayer.navidrome.core.model.CacheRuntimePolicy
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.PluginSnapshotStorageController
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import com.amplayer.navidrome.ui.plugin.toListenNowSectionsState
import com.amplayer.navidrome.util.runCatchingCancellable
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * Loads and merges Listen Now home album carousels and staged background directory refreshes while
 * preserving the global `<= 4` online sync concurrency cap and active session-epoch guards.
 */
internal class ListenNowLoader(
    private val libraryRepository: LibraryRepository,
    private val subsonicApiClient: SubsonicApiClient,
    private val sessionCoordinator: ServerSessionCoordinator,
    private val sourceRegistry: SourceRegistry? = null,
    private val snapshotStorage: PluginSnapshotStorageController? = null,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    /**
     * Loads a plugin audio source's Home feed into existing [ListenNowSectionsState.heroItems] and
     * [ListenNowSectionsState.customSections] without touching Room catalog tables.
     *
     * Supports frame-1 SWR hydration from per-`(pluginId, accountId)` disk snapshots:
     * - When `force == false`, immediately hydrates from [PluginSnapshotStorageController.loadHomeFeedSnapshot].
     * - If the snapshot is fresh under [CacheRuntimePolicy] (`HOME_DYNAMIC_FEED`), skips network refresh.
     * - If stale, keeps hydrated content visible with zero spinner and silently SWR-refreshes in background.
     */
    suspend fun loadPluginSections(
        serverId: ServerId,
        epoch: Long,
        force: Boolean = false,
        hasVisibleSections: () -> Boolean = { false },
        updateSections: ((ListenNowSectionsState) -> ListenNowSectionsState) -> Unit,
        onRefreshingChanged: (Boolean) -> Unit,
        onError: (Throwable?) -> Unit = {},
    ) {
        if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return
        var hasCachedHome = hasVisibleSections()
        if (!force && snapshotStorage != null) {
            val snapshot = runCatchingCancellable {
                snapshotStorage.loadHomeFeedSnapshot(serverId)
            }.getOrNull()
            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return
            if (snapshot != null) {
                val hydrated = snapshot.data.toListenNowSectionsState(fallbackServerId = serverId)
                if (hydrated.heroItems.isNotEmpty() || hydrated.customSections.isNotEmpty()) {
                    hasCachedHome = true
                    updateSections { current ->
                        val merged = hydrated.copy(recentItems = current.recentItems)
                        if (merged == current) current else merged
                    }
                    val ttlMs = CacheRuntimePolicy.ttlMs(CacheResourceKind.HOME_DYNAMIC_FEED)
                    if (snapshot.isFreshAt(clockMs(), ttlMs)) {
                        return
                    }
                }
            }
        }
        val registry = sourceRegistry ?: return
        val showRefreshingIndicator = force || !hasCachedHome
        if (showRefreshingIndicator) {
            onRefreshingChanged(true)
        }
        try {
            val feedResult = runCatchingCancellable {
                registry.loadHomeFeed(serverId).getOrThrow()
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return
            feedResult.onSuccess { feed ->
                onError(null)
                val next = feed.toListenNowSectionsState(fallbackServerId = serverId)
                val hasNetworkContent = next.heroItems.isNotEmpty() || next.customSections.isNotEmpty()
                var preservedExistingOnEmptyForce = false
                updateSections { current ->
                    val hasCurrentVisible = current.heroItems.isNotEmpty() || current.customSections.isNotEmpty()
                    if (!hasNetworkContent && (hasCachedHome || hasCurrentVisible)) {
                        preservedExistingOnEmptyForce = true
                        current
                    } else {
                        val merged = next.copy(recentItems = current.recentItems)
                        if (merged == current) current else merged
                    }
                }
                if (!preservedExistingOnEmptyForce && snapshotStorage != null && hasNetworkContent) {
                    runCatchingCancellable {
                        snapshotStorage.saveHomeFeedSnapshot(serverId, feed)
                    }
                }
            }.onFailure { err ->
                if (!hasCachedHome && !hasVisibleSections()) {
                    onError(err)
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } finally {
            if (showRefreshingIndicator && sessionCoordinator.isSessionCurrent(epoch, serverId)) {
                onRefreshingChanged(false)
            }
        }
    }

    suspend fun loadLocalSections(
        serverId: ServerId,
        epoch: Long,
        updateSections: ((ListenNowSectionsState) -> ListenNowSectionsState) -> Unit,
    ) {
        val newest = libraryRepository.loadLocalAlbums(serverId, AlbumListType.NEWEST, limit = HOME_SECTION_PAGE_SIZE)
        val recent = libraryRepository.loadLocalAlbums(serverId, AlbumListType.RECENT, limit = HOME_SECTION_PAGE_SIZE)
        val frequent = libraryRepository.loadLocalAlbums(serverId, AlbumListType.FREQUENT, limit = HOME_SECTION_PAGE_SIZE)
        val random = libraryRepository.loadLocalAlbums(serverId, AlbumListType.RANDOM, limit = HOME_SECTION_PAGE_SIZE)
        val starred = newest.filter { it.isStarred }.toImmutableList()

        if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return
        updateSections { current ->
            mergeLocal(
                current = current,
                newest = newest,
                recent = recent,
                frequent = frequent,
                starred = starred,
                random = random,
            )
        }
    }

    /**
     * Gentle staged server refresh respecting the global `<= 4` online sync concurrency cap:
     * - When `force == false`, loads Room-cached home sections immediately and only refreshes
     *   stale or empty sections via [LibraryRepository.loadHomeAlbumsIfStale] & [LibraryRepository.refreshDirectoryIfStale].
     * - When `force == true` (manual pull-to-refresh), forces all home & directory sections to refresh.
     * - Stage 1 (max 2 concurrent): `NEWEST` + `RECENT`, emitted immediately.
     * - Stage 2 (max 3 concurrent): `FREQUENT` + `STARRED` + `RANDOM`, merged into Home.
     * - Stage 3 (max 2 concurrent then sequential): `musicFolders` & `genres`, then `playlists`,
     *   then `starred`, then `artists`.
     */
    suspend fun refreshMetadataAndListenNow(
        serverId: ServerId,
        musicFolderId: String?,
        epoch: Long,
        force: Boolean = false,
        currentSections: () -> ListenNowSectionsState,
        updateSections: ((ListenNowSectionsState) -> ListenNowSectionsState) -> Unit,
        onRefreshingChanged: (Boolean) -> Unit,
    ) {
        if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return
        var hasCachedHome = false
        if (!force) {
            val cachedByType = coroutineScope {
                HOME_SECTION_TYPES.associateWith { type ->
                    async {
                        runCatchingCancellable {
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
            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return
            val cachedNewest = cachedByType[AlbumListType.NEWEST] ?: persistentListOf()
            val cachedRecent = cachedByType[AlbumListType.RECENT] ?: persistentListOf()
            val cachedFrequent = cachedByType[AlbumListType.FREQUENT] ?: persistentListOf()
            val cachedStarred = cachedByType[AlbumListType.STARRED] ?: persistentListOf()
            val cachedRandom = cachedByType[AlbumListType.RANDOM] ?: persistentListOf()
            hasCachedHome = cachedByType.values.any { it.isNotEmpty() }
            if (hasCachedHome) {
                updateSections { current ->
                    mergeStage2(
                        current = current,
                        newest = cachedNewest.ifEmpty { current.newestAlbums },
                        recent = cachedRecent.ifEmpty { current.recentAlbums },
                        frequent = cachedFrequent.ifEmpty { current.frequentAlbums },
                        starred = cachedStarred.ifEmpty { current.starredAlbums },
                        random = cachedRandom.ifEmpty { current.randomAlbums },
                    )
                }
            }
        }

        val showRefreshingIndicator = force || !hasCachedHome
        if (showRefreshingIndicator) {
            onRefreshingChanged(true)
        }
        try {
            // Stage 1: Priority Home (2 concurrent calls)
            val stage1Results = loadHomeSectionsBatch(
                serverId = serverId,
                types = STAGE1_SECTION_TYPES,
                musicFolderId = musicFolderId,
                force = force,
                currentSections = currentSections,
            )
            val newest = stage1Results[AlbumListType.NEWEST] ?: persistentListOf()
            val recent = stage1Results[AlbumListType.RECENT] ?: persistentListOf()

            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return
            updateSections { current ->
                mergeStage1(current = current, newest = newest, recent = recent)
            }

            // Stage 2: Secondary Home (3 concurrent calls, within <= 4 online sync cap)
            val stage2Results = loadHomeSectionsBatch(
                serverId = serverId,
                types = STAGE2_SECTION_TYPES,
                musicFolderId = musicFolderId,
                force = force,
                currentSections = currentSections,
            )
            val frequent = stage2Results[AlbumListType.FREQUENT] ?: persistentListOf()
            val starred = stage2Results[AlbumListType.STARRED] ?: persistentListOf()
            val random = stage2Results[AlbumListType.RANDOM] ?: persistentListOf()

            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return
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

            // Stage 3: Gentle background directory indexes (max 2 concurrent, then sequential)
            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return
            coroutineScope {
                launch {
                    runCatchingCancellable {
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
                    runCatchingCancellable {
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

            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return
            runCatchingCancellable {
                if (force) {
                    libraryRepository.refreshPlaylists(serverId)
                } else {
                    libraryRepository.refreshDirectoryIfStale(
                        serverId,
                        LibraryDirectorySection.PLAYLISTS,
                        musicFolderId,
                    )
                }
            }

            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return
            runCatchingCancellable {
                libraryRepository.reconcileStarred(serverId, musicFolderId, afterQueueDrain = force)
            }

            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return
            runCatchingCancellable {
                if (force) {
                    libraryRepository.refreshArtists(serverId, musicFolderId)
                } else {
                    libraryRepository.refreshDirectoryIfStale(
                        serverId,
                        LibraryDirectorySection.ARTISTS,
                        musicFolderId,
                    )
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } finally {
            if (showRefreshingIndicator && sessionCoordinator.isSessionCurrent(epoch, serverId)) {
                onRefreshingChanged(false)
            }
        }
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
    ): ImmutableList<Album> = runCatchingCancellable {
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
                    return@runCatchingCancellable sharedHead.getOrThrow()
                }
            }
            subsonicApiClient.getAlbumList2(
                serverId = serverId,
                type = type,
                size = HOME_SECTION_PAGE_SIZE,
                musicFolderId = musicFolderId,
            )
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
        const val HOME_SECTION_PAGE_SIZE: Int = 12
        const val HOME_HERO_LIMIT: Int = 6

        private val STAGE1_SECTION_TYPES = listOf(
            AlbumListType.NEWEST,
            AlbumListType.RECENT,
        )

        private val STAGE2_SECTION_TYPES = listOf(
            AlbumListType.FREQUENT,
            AlbumListType.STARRED,
            AlbumListType.RANDOM,
        )

        private val HOME_SECTION_TYPES = STAGE1_SECTION_TYPES + STAGE2_SECTION_TYPES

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
            val next = ListenNowSectionsState(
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
