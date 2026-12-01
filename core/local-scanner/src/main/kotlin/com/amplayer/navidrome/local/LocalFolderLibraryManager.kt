package com.amplayer.navidrome.local

import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.FileObserver
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import com.amplayer.navidrome.core.database.CachedLyricsRecord
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.LyricsCacheRepository
import com.amplayer.navidrome.core.lyrics.data.LyricsTrackSerializer
import com.amplayer.navidrome.core.lyrics.parser.LyricsParseContext
import com.amplayer.navidrome.core.lyrics.parser.LyricsParserRegistry
import com.amplayer.navidrome.core.model.LyricsSource
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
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
)

/**
 * Multi-folder local music scanner and observer supporting both Android SAF `content://`
 * document trees (`OpenDocumentTree`) and direct `file://` directories.
 *
 * Reuses file metadata between scans, including explicitly requested republishes.
 */
@Singleton
class LocalFolderLibraryManager @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val libraryRepository: LibraryRepository,
    private val lyricsCacheRepository: LyricsCacheRepository,
    private val configStore: LocalScannerConfigStore,
) {
    private val parserRegistry = LyricsParserRegistry()
    private val discovery = LocalFolderDiscovery(context)
    private val audioReader = LocalAudioMetadataReader(context)
    private val sidecarReader = LocalSidecarReader(context)
    private val scanMutex = Mutex()
    private val workers = LocalScanWorkers()
    private val watchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val scanCacheByServer = ConcurrentHashMap<ServerId, ServerScanCache>()
    private val _folderStatsByServer = MutableStateFlow<Map<String, List<LocalFolderStats>>>(emptyMap())

    private var activeContentObservers: List<ContentObserver> = emptyList()
    private var activeFileObservers: List<FileObserver> = emptyList()
    private var debounceRescanJob: Job? = null
    private var watchedServerId: ServerId? = null

    /**
     * Observes the latest per-folder status and track counts for [serverId].
     */
    fun observeFolderStats(serverId: ServerId): Flow<List<LocalFolderStats>> =
        _folderStatsByServer
            .map { it[serverId.value].orEmpty() }
            .distinctUntilChanged()

    /**
     * Returns the most recent per-folder scan stats snapshot for [serverId].
     */
    fun getFolderStats(serverId: ServerId): List<LocalFolderStats> =
        _folderStatsByServer.value[serverId.value].orEmpty()

    /**
     * Scans all enabled folders configured on [server] and atomically updates Room when changes
     * are detected (or when [force] is `true`).
     */
    suspend fun scanFolder(
        server: ServerConfig,
        force: Boolean = false,
    ): Result<LocalFolderScanSummary> = withContext(Dispatchers.IO) {
        if (!server.isLocalFolder) {
            return@withContext Result.failure(IllegalArgumentException("Not a local folder server"))
        }
        scanMutex.withLock {
            try {
                val config = configStore.config.first()
                val configuredFolders = LocalFolderManifestCodec.decode(server.primaryUrl)
                publishScanningState(server.id, configuredFolders)

                val discovered = discovery.enumerate(configuredFolders, parseCue = config.parseCue)
                val revision = LocalScanRevision(
                    config = config,
                    folders = configuredFolders,
                    audioFiles = discovered.audioFiles,
                    lyrics = discovered.sidecarLyricsByAudioUri,
                    sidecarFiles = discovered.librarySidecars,
                )
                val cache = scanCacheByServer.getOrPut(server.id) { ServerScanCache(workers) }
                val summary = cache.pipeline.scan(
                    serverId = server.id,
                    revision = revision,
                    force = force,
                    readAudio = { entry, rules -> audioReader.read(entry, rules.tagEncoding) },
                    readSidecar = sidecarReader::readLibrarySidecar,
                ) { built, playlists ->
                    libraryRepository.replaceLocalFolderLibrary(
                        serverId = server.id,
                        songs = built.songs,
                        albums = built.albums,
                        artists = built.artists,
                        genres = built.genres,
                        playlists = playlists,
                    )
                    ingestSidecarLyrics(
                        serverId = server.id,
                        songs = built.songs,
                        sidecarByAudioUri = discovered.sidecarLyricsByAudioUri,
                        embeddedLyricsBySongId = built.embeddedLyricsBySongId,
                        sigMap = cache.lyrics,
                    )
                }
                updateFolderStats(server.id, discovered.folderStats)
                Result.success(summary.copy(folderStats = discovered.folderStats))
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

        watchedServerId = server.id
        val scheduleDebouncedScan: () -> Unit = {
            debounceRescanJob?.cancel()
            debounceRescanJob = watchScope.launch {
                delay(WATCH_DEBOUNCE_MS)
                if (watchedServerId != server.id) return@launch
                val summary = scanFolder(server, force = false).getOrNull()
                if (summary != null && summary.changed && watchedServerId == server.id) {
                    onLibraryUpdated(summary)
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
                    override fun onChange(selfChange: Boolean) {
                        scheduleDebouncedScan()
                    }

                    override fun onChange(selfChange: Boolean, uri: Uri?) {
                        scheduleDebouncedScan()
                    }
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
    }

    fun stopWatching() {
        watchedServerId = null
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

    /**
     * Releases persistable SAF read permissions for all `content://` folder URIs inside either
     * a legacy single URI or a multi-folder manifest.
     */
    fun releasePersistableReadPermission(folderUriOrManifest: String) {
        for (uri in LocalFolderManifestCodec.allUris(folderUriOrManifest)) {
            releaseSingleFolderPermission(uri)
        }
    }

    /**
     * Releases persistable SAF read permission for a single `content://` folder URI.
     */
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

    private fun publishScanningState(
        serverId: ServerId,
        configuredFolders: List<LocalFolderEntry>,
    ) {
        val existingByUri = _folderStatsByServer.value[serverId.value].orEmpty().associateBy { it.uri }
        val scanningStats = configuredFolders.map { entry ->
            val prev = existingByUri[entry.uri]
            LocalFolderStats(
                uri = entry.uri,
                displayName = entry.displayName,
                subtitlePath = LocalFolderManifestCodec.formatSingleFolderPath(entry.uri),
                enabled = entry.enabled,
                songCount = if (entry.enabled) prev?.songCount ?: 0 else 0,
                status = if (entry.enabled) LocalFolderScanStatus.SCANNING else LocalFolderScanStatus.DISABLED,
                lastScannedAtEpochMs = prev?.lastScannedAtEpochMs,
            )
        }
        updateFolderStats(serverId, scanningStats)
    }

    private fun updateFolderStats(serverId: ServerId, stats: List<LocalFolderStats>) {
        _folderStatsByServer.update { current ->
            current + (serverId.value to stats)
        }
    }

    private suspend fun ingestSidecarLyrics(
        serverId: ServerId,
        songs: List<Song>,
        sidecarByAudioUri: Map<String, SidecarLyricsEntry>,
        embeddedLyricsBySongId: Map<String, String>,
        sigMap: MutableMap<String, SidecarLyricsEntry>,
    ) {
        if (sidecarByAudioUri.isEmpty() && embeddedLyricsBySongId.isEmpty()) {
            sigMap.clear()
            return
        }
        val activeSongIds = HashSet<String>()
        val now = System.currentTimeMillis()

        for (song in songs) {
            currentCoroutineContext().ensureActive()
            // Whole-file lyrics are not on the clipped timeline of a virtual CUE song.
            val sidecar = sidecarByAudioUri[song.path]
            val embeddedRaw = if (sidecar == null) embeddedLyricsBySongId[song.id] else null
            if (sidecar == null && embeddedRaw.isNullOrBlank()) continue

            activeSongIds += song.id
            val stampEntry = sidecar ?: SidecarLyricsEntry(
                uriString = "embedded:${song.id}",
                sizeBytes = embeddedRaw!!.length.toLong(),
                lastModifiedMs = embeddedRaw.hashCode().toLong() and 0xFFFF_FFFFL,
            )
            val knownStamp = sidecar == null || LocalFileStamp(sidecar.sizeBytes, sidecar.lastModifiedMs).takeIfKnown() != null
            if (knownStamp && sigMap[song.id] == stampEntry) continue

            val rawText = if (sidecar != null) {
                sidecarReader.readLyrics(sidecar.uriString)
            } else {
                embeddedRaw
            } ?: continue
            val parsed = parserRegistry.parse(
                rawText = rawText,
                context = LyricsParseContext(
                    songId = song.id,
                    serverId = serverId,
                    source = LyricsSource.EMBEDDED_TAG,
                    displayTitle = song.title,
                    displayArtist = song.displayArtist,
                ),
            ) ?: continue
            if (parsed.isEmpty) continue

            val existingOffset = lyricsCacheRepository.getCachedLyrics(serverId, song.id)?.userOffsetMs ?: 0L
            lyricsCacheRepository.saveCachedLyrics(
                CachedLyricsRecord(
                    serverId = serverId,
                    songId = song.id,
                    source = LyricsSource.EMBEDDED_TAG,
                    language = parsed.language,
                    displayTitle = parsed.displayTitle ?: song.title,
                    displayArtist = parsed.displayArtist ?: song.displayArtist,
                    offsetMs = parsed.offsetMs,
                    userOffsetMs = existingOffset,
                    isSynced = parsed.isSynced,
                    payloadJson = LyricsTrackSerializer.encode(parsed),
                    cachedAtEpochMs = now,
                ),
            )
            if (knownStamp) sigMap[song.id] = stampEntry else sigMap.remove(song.id)
        }
        sigMap.keys.retainAll(activeSongIds)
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
            FileObserver.CLOSE_WRITE
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            object : FileObserver(dir, mask) {
                override fun onEvent(event: Int, path: String?) {
                    if (path != null && !path.startsWith(".")) {
                        onEvent()
                    }
                }
            }
        } else {
            object : FileObserver(dir.absolutePath, mask) {
                override fun onEvent(event: Int, path: String?) {
                    if (path != null && !path.startsWith(".")) {
                        onEvent()
                    }
                }
            }
        }
    }

    private class ServerScanCache(workers: LocalScanWorkers) {
        val pipeline = LocalFolderScanPipeline(workers)
        val lyrics = HashMap<String, SidecarLyricsEntry>()
    }

    internal data class ResolvedDirectoryCovers(
        val folderCoverUri: String?,
        val sidecarByBaseName: Map<String, String>,
    )

    companion object {
        private const val MAX_FILE_OBSERVERS = 64
        private const val WATCH_DEBOUNCE_MS = 1_200L

        /**
         * Resolves per-track sidecar images (matching a song's base filename) and folder-level
         * artwork (ranked by standard cover name, with optional non-sidecar fallback inside
         * dedicated subfolders). Pure-Kotlin for direct JVM unit testing.
         */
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

        /**
         * Derives a concise human-readable folder name from either a SAF tree URI, file path,
         * or multi-folder manifest.
         */
        fun extractFriendlyFolderName(folderUri: String): String =
            LocalFolderManifestCodec.extractFriendlyFolderName(folderUri)

        /**
         * Formats a folder URI or multi-folder manifest for compact display in Server Switcher / Settings rows.
         */
        fun formatFolderSubtitle(folderUri: String): String =
            LocalFolderManifestCodec.formatManifestSubtitle(folderUri)
    }
}
