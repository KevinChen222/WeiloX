package com.amplayer.navidrome.local

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.FileObserver
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.LocalRootSnapshotStatus
import com.amplayer.navidrome.core.database.LocalScanIndexStore
import com.amplayer.navidrome.core.database.LyricsCacheRepository
import com.amplayer.navidrome.core.lyrics.parser.LyricsParserRegistry
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Result emitted after scanning watched local music folder(s) into Room.
 */
data class LocalFolderScanSummary(
    val songCount: Int,
    val albumCount: Int,
    val artistCount: Int,
    val changed: Boolean,
    val folderStats: List<LocalFolderStats> = emptyList(),
    val mode: LocalScanMode = LocalScanMode.INCREMENTAL,
    val durationMs: Long = 0L,
    val parsedFiles: Int = 0,
    val skippedFiles: Int = 0,
    val removedFiles: Int = 0,
) {
    val telemetry: LocalScanTelemetry
        get() = LocalScanTelemetry(
            mode = mode,
            durationMs = durationMs,
            parsedFiles = parsedFiles,
            skippedFiles = skippedFiles,
            removedFiles = removedFiles,
        )
}

/**
 * Multi-folder local music scanner and observer supporting both Android SAF `content://`
 * document trees (`OpenDocumentTree`) and direct `file://` directories.
 *
 * Hydrates persisted scan stamps and raw metadata from [LocalScanIndexStore] so unchanged cold
 * starts complete with 0 file parses and 0 Room writes, while [LocalScanMode.FULL] rebuilds all
 * metadata while preserving deterministic song/album IDs and user library state.
 */
@Singleton
class LocalFolderLibraryManager @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val libraryRepository: LibraryRepository,
    private val lyricsCacheRepository: LyricsCacheRepository,
    private val configStore: LocalScannerConfigStore,
    private val scanIndexStore: LocalScanIndexStore,
) {
    constructor(
        context: Context,
        libraryRepository: LibraryRepository,
        lyricsCacheRepository: LyricsCacheRepository,
        configStore: LocalScannerConfigStore,
    ) : this(context, libraryRepository, lyricsCacheRepository, configStore, NoOpLocalScanIndexStore)

    private val parserRegistry = LyricsParserRegistry()
    private val discovery = LocalFolderDiscovery(context)
    private val audioReader = LocalAudioMetadataReader(context)
    private val sidecarReader = LocalSidecarReader(context)
    private val scanMutex = Mutex()
    private val workers = LocalScanWorkers()
    private val watchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val scanCacheByServer = ConcurrentHashMap<ServerId, MutableMap<String, RootScanCache>>()
    private val _folderStatsByServer = MutableStateFlow<Map<String, List<LocalFolderStats>>>(emptyMap())

    private var activeContentObservers: List<ContentObserver> = emptyList()
    private var activeFileObservers: List<FileObserver> = emptyList()
    private var storageReceiver: BroadcastReceiver? = null
    private var debounceRescanJob: Job? = null
    @Volatile private var watchToken: Any? = null

    fun observeFolderStats(serverId: ServerId): Flow<List<LocalFolderStats>> =
        _folderStatsByServer
            .map { it[serverId.value].orEmpty() }
            .distinctUntilChanged()

    fun getFolderStats(serverId: ServerId): List<LocalFolderStats> =
        _folderStatsByServer.value[serverId.value].orEmpty()

    /**
     * Scans enabled folders independently. Only a complete root can replace its Room snapshot.
     */
    suspend fun scanFolder(
        server: ServerConfig,
        force: Boolean = false,
        mode: LocalScanMode = if (force) LocalScanMode.FULL else LocalScanMode.INCREMENTAL,
    ): Result<LocalFolderScanSummary> = withContext(Dispatchers.IO) {
        if (!server.isLocalFolder) {
            return@withContext Result.failure(IllegalArgumentException("Not a local folder server"))
        }
        scanMutex.withLock {
            try {
                val startedAtMs = System.currentTimeMillis()
                val config = configStore.config.first()
                val configuredFolders = LocalFolderManifestCodec.decodeForScan(server.primaryUrl)
                val roots = configuredFolders.map { it.catalogRoot() }
                val previous = libraryRepository.localRootStatuses(server.id, roots).associateBy { it.rootId }
                val stats = configuredFolders.map { it.scanStats(previous[it.rootId], scanning = true) }.toMutableList()
                updateFolderStats(server.id, stats.toList())
                val cacheByRoot = scanCacheByServer.getOrPut(server.id) { mutableMapOf() }
                cacheByRoot.keys.retainAll(roots.filter { it.enabled }.map { it.id }.toSet())
                var changed = false
                var totalParsedFiles = 0
                var totalSkippedFiles = 0
                var totalRemovedFiles = 0

                for ((index, folder) in configuredFolders.withIndex()) {
                    if (!folder.enabled) continue
                    currentCoroutineContext().ensureActive()
                    val root = roots[index]
                    val cache = cacheByRoot.getOrPut(root.id, ::newRootScanCache)
                    val old = previous[root.id]
                    val persistedIndex = scanIndexStore.loadRootIndex(server.id, root.id)
                    val forceRootRepublish = (mode == LocalScanMode.FULL) || force || old?.pendingReconnect == true
                    val summary = cache.scanner.scan(
                        serverId = server.id,
                        folder = folder,
                        config = config,
                        force = forceRootRepublish,
                        mode = mode,
                        persistedIndex = persistedIndex,
                    ) { catalog, built, lyrics, mediaDelta ->
                        val ids = libraryRepository.publishLocalRoot(server.id, root, roots, catalog)
                        val aliasedSongs = built.songs.map { it.copy(id = ids.getValue(it.id)) }
                        val aliasedEmbedded = built.embeddedLyricsBySongId.mapKeys { ids.getValue(it.key) }
                        val lyricsOutcome = LocalScanLyricsAndDeltaSupport.ingestLyricsIncremental(
                            serverId = server.id,
                            songs = aliasedSongs,
                            sidecarByAudioUri = lyrics,
                            embeddedLyricsBySongId = aliasedEmbedded,
                            previousLyrics = persistedIndex.lyricsEntries,
                            mode = mode,
                            workers = workers,
                            parserRegistry = parserRegistry,
                            readSidecarLyrics = sidecarReader::readLyrics,
                            lyricsCacheRepository = lyricsCacheRepository,
                        )
                        val combinedDelta = mediaDelta.copy(
                            upsertLyrics = lyricsOutcome.upsertLyrics,
                            deleteLyricsSongIds = lyricsOutcome.deleteLyricsSongIds,
                            pruneCachedLyricsSongIds = lyricsOutcome.pruneCachedLyricsSongIds,
                        )
                        if (!combinedDelta.isEmpty) {
                            scanIndexStore.applyRootIndexDelta(server.id, root.id, combinedDelta)
                        }
                    }
                    val status = if (summary == null) {
                        libraryRepository.markLocalRootPendingReconnect(server.id, root)
                        LocalRootSnapshotStatus(root.id, old?.songCount ?: 0, true, old?.lastScannedAtEpochMs)
                    } else {
                        changed = summary.changed || changed
                        totalParsedFiles += summary.parsedFiles
                        totalSkippedFiles += summary.skippedFiles
                        totalRemovedFiles += summary.removedFiles
                        LocalRootSnapshotStatus(
                            rootId = root.id,
                            songCount = if (summary.changed) summary.songCount else old?.songCount ?: summary.songCount,
                            pendingReconnect = false,
                            lastScannedAtEpochMs = if (summary.changed) System.currentTimeMillis() else old?.lastScannedAtEpochMs,
                        )
                    }
                    stats[index] = folder.scanStats(status)
                    updateFolderStats(server.id, stats.toList())
                }

                changed = libraryRepository.reconcileLocalRoots(server.id, roots) || changed
                if (changed) {
                    for ((root, status) in roots.zip(stats)) {
                        if (status.status != LocalFolderScanStatus.READY) continue
                        val imported = cacheByRoot[root.id]?.scanner?.externalPlaylists.orEmpty()
                        if (imported.isNotEmpty()) libraryRepository.refreshLocalRootPlaylistLinks(server.id, root, imported)
                    }
                }
                val counts = libraryRepository.localCatalogCounts(server.id)
                val durationMs = (System.currentTimeMillis() - startedAtMs).coerceAtLeast(0L)
                Result.success(
                    LocalFolderScanSummary(
                        songCount = counts.songs,
                        albumCount = counts.albums,
                        artistCount = counts.artists,
                        changed = changed,
                        folderStats = stats,
                        mode = mode,
                        durationMs = durationMs,
                        parsedFiles = totalParsedFiles,
                        skippedFiles = totalSkippedFiles,
                        removedFiles = totalRemovedFiles,
                    ),
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Result.failure(t)
            }
        }
    }

    /**
     * Starts observing all enabled folders on [server] for file additions, removals, or edits.
     * Debounces rapid filesystem bursts before invoking [onLibraryUpdated].
     */
    fun startWatching(
        server: ServerConfig,
        onLibraryUpdated: suspend (LocalFolderScanSummary) -> Unit,
    ) {
        stopWatching()
        if (!server.isLocalFolder) return

        val enabledFolders = LocalFolderManifestCodec.enabledFolders(server.primaryUrl)
        if (enabledFolders.isEmpty()) return

        val token = Any()
        watchToken = token
        val scheduleDebouncedScan: () -> Unit = schedule@{
            if (watchToken !== token) return@schedule
            debounceRescanJob?.cancel()
            debounceRescanJob = watchScope.launch {
                delay(WATCH_DEBOUNCE_MS)
                if (watchToken !== token) return@launch
                val wasPending = getFolderStats(server.id)
                    .filter { it.status == LocalFolderScanStatus.PENDING_RECONNECT }.mapTo(hashSetOf()) { it.uri }
                val summary = scanFolder(server, force = false, mode = LocalScanMode.INCREMENTAL).getOrNull()
                if (summary != null && summary.changed && watchToken === token) {
                    onLibraryUpdated(summary)
                }
                if (summary?.folderStats.orEmpty().any { it.uri in wasPending && it.status == LocalFolderScanStatus.READY }) {
                    context.mainExecutor.execute {
                        if (watchToken === token) startWatching(server, onLibraryUpdated)
                    }
                }
            }
        }

        val contentObservers = mutableListOf<ContentObserver>()
        val fileObservers = mutableListOf<FileObserver>()
        var remainingFileObserverBudget = MAX_FILE_OBSERVERS

        for (folder in enabledFolders) {
            val rawUri = folder.uri.trim()
            if (rawUri.startsWith("content://")) {
                val treeUri = runCatching { Uri.parse(rawUri) }.getOrNull() ?: continue
                val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
                    override fun onChange(selfChange: Boolean) = scheduleDebouncedScan()
                    override fun onChange(selfChange: Boolean, uri: Uri?) = scheduleDebouncedScan()
                }
                val observedUri = runCatching {
                    val docId = DocumentsContract.getTreeDocumentId(treeUri)
                    DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
                }.getOrDefault(treeUri)

                runCatching {
                    context.contentResolver.registerContentObserver(observedUri, true, observer)
                    contentObservers += observer
                }
            } else if (remainingFileObserverBudget > 0) {
                val rootDir = resolveDirectFile(rawUri)?.takeIf { it.isDirectory } ?: continue
                val dirs = collectSubdirectories(rootDir, maxDirs = remainingFileObserverBudget)
                for (dir in dirs) {
                    runCatching {
                        createDirectoryObserver(dir, scheduleDebouncedScan).apply { startWatching() }
                    }.getOrNull()?.let { obs ->
                        fileObservers += obs
                        remainingFileObserverBudget--
                    }
                }
            }
        }

        activeContentObservers = contentObservers
        activeFileObservers = fileObservers
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = scheduleDebouncedScan()
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_MEDIA_MOUNTED)
            addAction(Intent.ACTION_MEDIA_UNMOUNTED)
            addAction(Intent.ACTION_MEDIA_EJECT)
            addAction(Intent.ACTION_MEDIA_REMOVED)
            addAction(Intent.ACTION_MEDIA_BAD_REMOVAL)
            addDataScheme("file")
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                context.registerReceiver(receiver, filter)
            }
            storageReceiver = receiver
        }
    }

    fun stopWatching() {
        watchToken = null
        storageReceiver?.let { runCatching { context.unregisterReceiver(it) } }
        storageReceiver = null
        debounceRescanJob?.cancel()
        debounceRescanJob = null
        activeContentObservers.forEach { obs ->
            runCatching { context.contentResolver.unregisterContentObserver(obs) }
        }
        activeContentObservers = emptyList()
        activeFileObservers.forEach { obs ->
            runCatching { obs.stopWatching() }
        }
        activeFileObservers = emptyList()
    }

    fun clearServerCache(serverId: ServerId) {
        scanCacheByServer.remove(serverId)
        _folderStatsByServer.update { it - serverId.value }
    }

    fun releasePersistableReadPermission(folderUriOrManifest: String) {
        for (uri in LocalFolderManifestCodec.allUris(folderUriOrManifest)) {
            releaseSingleFolderPermission(uri)
        }
    }

    fun releaseSingleFolderPermission(folderUri: String) {
        val trimmed = folderUri.trim()
        if (!trimmed.startsWith("content://")) return
        runCatching {
            val uri = Uri.parse(trimmed)
            context.contentResolver.releasePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
    }

    private fun newRootScanCache() = RootScanCache(
        LocalRootScanner(
            workers = workers,
            enumerate = discovery::enumerate,
            readAudio = { entry, rules -> audioReader.read(entry, rules.tagEncoding) },
            readSidecar = sidecarReader::readLibrarySidecar,
        ),
    )

    private fun updateFolderStats(serverId: ServerId, stats: List<LocalFolderStats>) {
        _folderStatsByServer.update { current ->
            current + (serverId.value to stats)
        }
    }

    private fun collectSubdirectories(root: File, maxDirs: Int): List<File> {
        val result = ArrayList<File>(minOf(maxDirs, 16))
        val queue = ArrayDeque<File>()
        queue.add(root)
        while (queue.isNotEmpty() && result.size < maxDirs) {
            val current = queue.removeFirst()
            result += current
            current.listFiles()?.forEach { child ->
                if (child.isDirectory && !child.name.startsWith(".") && result.size + queue.size < maxDirs) {
                    queue.add(child)
                }
            }
        }
        return result
    }

    @Suppress("DEPRECATION")
    private fun createDirectoryObserver(dir: File, onEvent: () -> Unit): FileObserver {
        val mask = FileObserver.CREATE or
            FileObserver.DELETE or
            FileObserver.MOVED_FROM or
            FileObserver.MOVED_TO or
            FileObserver.CLOSE_WRITE or
            FileObserver.DELETE_SELF or
            FileObserver.MOVE_SELF
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            object : FileObserver(dir, mask) {
                override fun onEvent(event: Int, path: String?) {
                    if (path == null || !path.startsWith(".")) onEvent()
                }
            }
        } else {
            object : FileObserver(dir.absolutePath, mask) {
                override fun onEvent(event: Int, path: String?) {
                    if (path == null || !path.startsWith(".")) onEvent()
                }
            }
        }
    }

    private class RootScanCache(val scanner: LocalRootScanner)

    internal data class ResolvedDirectoryCovers(
        val folderCoverUri: String?,
        val sidecarByBaseName: Map<String, String>,
    )

    companion object {
        private const val MAX_FILE_OBSERVERS = 64
        private const val WATCH_DEBOUNCE_MS = 1_200L

        internal fun resolveDirectoryCovers(
            images: List<Pair<String, String>>,
            audioBaseNames: Set<String>,
            allowFallbackNonStandardCover: Boolean,
        ): ResolvedDirectoryCovers {
            if (images.isEmpty()) {
                return ResolvedDirectoryCovers(
                    folderCoverUri = null,
                    sidecarByBaseName = emptyMap(),
                )
            }

            val sidecarByBaseName = HashMap<String, String>()
            var bestStandardUri: String? = null
            var bestStandardPriority = Int.MAX_VALUE
            val nonSidecarFallbackCandidates = mutableListOf<Pair<String, String>>()

            for ((name, uri) in images.sortedBy { it.first.lowercase() }) {
                val base = LocalAudioTagParser.stripAudioExtension(name).lowercase()
                if (base in audioBaseNames && base !in sidecarByBaseName) {
                    sidecarByBaseName[base] = uri
                }
                val priority = LocalAudioTagParser.coverImagePriority(name)
                if (priority < bestStandardPriority) {
                    bestStandardPriority = priority
                    bestStandardUri = uri
                } else if (priority == Int.MAX_VALUE && base !in audioBaseNames) {
                    nonSidecarFallbackCandidates += name to uri
                }
            }

            val folderCoverUri = bestStandardUri
                ?: if (allowFallbackNonStandardCover) {
                    nonSidecarFallbackCandidates.firstOrNull()?.second
                } else {
                    null
                }

            return ResolvedDirectoryCovers(
                folderCoverUri = folderCoverUri,
                sidecarByBaseName = sidecarByBaseName,
            )
        }

        fun extractFriendlyFolderName(folderUri: String): String =
            LocalFolderManifestCodec.extractFriendlyFolderName(folderUri)
    }
}
