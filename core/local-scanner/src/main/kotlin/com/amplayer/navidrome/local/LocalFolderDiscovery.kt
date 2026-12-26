package com.amplayer.navidrome.local

import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Environment
import android.system.Os
import android.provider.DocumentsContract
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal class LocalFolderDiscovery(private val query: (Uri, Array<String>) -> Cursor?) {
    constructor(context: Context) : this({ uri, projection ->
        context.contentResolver.query(uri, projection, null, null, null)
    })
    suspend fun enumerate(
        folder: LocalFolderEntry,
        parseCue: Boolean,
    ): DiscoveredFolder? {
        val audio = mutableListOf<DiscoveredAudioFile>()
        val lyrics = HashMap<String, SidecarLyricsEntry>()
        val sidecars = mutableListOf<LocalLibrarySidecar>()
        val complete = try {
            enumerateSingleFolder(folder, audio, lyrics, sidecars, parseCue)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            false
        }
        if (!complete) return null
        return DiscoveredFolder(
            audioFiles = audio.distinctBy { it.uriString }
                .sortedWith(compareBy({ it.relativeKey }, { it.uriString }))
                .map { it.copy(relativeKey = "${folder.rootId}/${it.relativeKey}") },
            sidecarLyricsByAudioUri = lyrics,
            librarySidecars = sidecars.distinctBy { it.uri }.sortedBy { it.uri }
                .map { it.copy(rootId = folder.rootId) },
        )
    }

    private suspend fun enumerateSingleFolder(
        folder: LocalFolderEntry,
        audioOut: MutableList<DiscoveredAudioFile>,
        sidecarsOut: MutableMap<String, SidecarLyricsEntry>,
        librarySidecarsOut: MutableList<LocalLibrarySidecar>,
        parseCue: Boolean,
    ): Boolean {
        val trimmed = folder.uri.trim()
        return if (trimmed.startsWith("content://")) {
            val treeUri = runSuspendCatching { Uri.parse(trimmed) }.getOrNull() ?: return false
            val rootDocId = runSuspendCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
                ?: return false
            if (!safRootExists(treeUri, rootDocId)) return false
            val rootName = folder.displayName.ifBlank {
                LocalFolderManifestCodec.extractFriendlyFolderName(trimmed)
            }
            walkSafTree(
                sourceFolderUri = trimmed,
                treeUri = treeUri,
                parentDocId = rootDocId,
                relativeDir = "",
                parentFolderName = rootName,
                depth = 0,
                audioOut = audioOut,
                sidecarsOut = sidecarsOut,
                librarySidecarsOut = librarySidecarsOut,
                parseCue = parseCue,
            ) && safRootExists(treeUri, rootDocId)
        } else {
            val rootDir = resolveDirectFile(trimmed) ?: return false
            if (directRootAvailable(rootDir)) {
                val before = Os.stat(rootDir.path)
                walkFileTree(
                    sourceFolderUri = trimmed,
                    dir = rootDir,
                    relativeDir = "",
                    depth = 0,
                    audioOut = audioOut,
                    sidecarsOut = sidecarsOut,
                    librarySidecarsOut = librarySidecarsOut,
                    parseCue = parseCue,
                ) && directRootAvailable(rootDir) && Os.stat(rootDir.path).let {
                    it.st_dev == before.st_dev && it.st_ino == before.st_ino
                }
            } else {
                false
            }
        }
    }

    private fun safRootExists(treeUri: Uri, docId: String): Boolean {
        val rootUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
        val mimeColumn = DocumentsContract.Document.COLUMN_MIME_TYPE
        return query(rootUri, arrayOf(mimeColumn))?.use {
            it.moveToFirst() && !it.hasIncompleteResults() &&
                it.getString(0) == DocumentsContract.Document.MIME_TYPE_DIR
        } == true
    }

    private fun directRootAvailable(dir: File): Boolean {
        if (!dir.isDirectory || !dir.canRead()) return false
        val path = dir.canonicalPath
        val underExternalStorage = path.startsWith("/storage/") || path.startsWith("/mnt/media_rw/") ||
            dir.absolutePath.startsWith("/sdcard/")
        if (!underExternalStorage) return true
        return Environment.getExternalStorageState(dir) in setOf(Environment.MEDIA_MOUNTED, Environment.MEDIA_MOUNTED_READ_ONLY)
    }

    private suspend fun walkSafTree(
        sourceFolderUri: String,
        treeUri: Uri,
        parentDocId: String,
        relativeDir: String,
        parentFolderName: String,
        depth: Int,
        audioOut: MutableList<DiscoveredAudioFile>,
        sidecarsOut: MutableMap<String, SidecarLyricsEntry>,
        librarySidecarsOut: MutableList<LocalLibrarySidecar>,
        parseCue: Boolean,
    ): Boolean {
        val scanContext = currentCoroutineContext()
        scanContext.ensureActive()
        if (depth > MAX_SCAN_DEPTH) return true // The scanner intentionally indexes only this depth.
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )

        val subdirs = mutableListOf<Pair<String, String>>()
        val dirAudio = mutableListOf<RawSafEntry>()
        val dirSacdSidecars = mutableListOf<LocalLibrarySidecar>()
        val dirLyrics = HashMap<String, SidecarLyricsEntry>()
        val dirImages = mutableListOf<Pair<String, String>>()

        val cursor = try {
            query(childrenUri, projection)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        } ?: return false

        cursor.use { c ->
            val idIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val mimeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
            if (idIdx < 0 || nameIdx < 0 || mimeIdx < 0 || c.hasIncompleteResults()) return false
            val sizeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
            val modIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)

            while (c.moveToNext()) {
                scanContext.ensureActive()
                val docId = c.getString(idIdx)?.takeIf(String::isNotBlank) ?: return false
                val displayName = c.getString(nameIdx)?.takeIf(String::isNotBlank) ?: return false
                if (displayName.startsWith(".")) continue
                val mimeType = c.getString(mimeIdx)?.takeIf(String::isNotBlank) ?: return false
                val size = if (sizeIdx >= 0 && !c.isNull(sizeIdx)) c.getLong(sizeIdx) else 0L
                val lastMod = if (modIdx >= 0 && !c.isNull(modIdx)) c.getLong(modIdx) else 0L

                if (mimeType == DocumentsContract.Document.MIME_TYPE_DIR) {
                    subdirs += docId to displayName
                } else {
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId).toString()
                    val ext = displayName.substringAfterLast('.', "").lowercase()
                    val libraryKind = LocalLibrarySidecarKind.fromExtension(ext)
                    when {
                        libraryKind != null -> {
                            if (libraryKind == LocalLibrarySidecarKind.SACD_ISO) {
                                dirSacdSidecars += LocalLibrarySidecar(
                                    docUri, displayName, relativeDir, sourceFolderUri, libraryKind, LocalFileStamp(size, lastMod),
                                    parentFolderName = parentFolderName,
                                )
                            } else if (libraryKind != LocalLibrarySidecarKind.CUE || parseCue) {
                                librarySidecarsOut += LocalLibrarySidecar(
                                    docUri, displayName, relativeDir, sourceFolderUri, libraryKind, LocalFileStamp(size, lastMod),
                                )
                            }
                        }
                        LocalAudioTagParser.isSupportedImageFile(displayName) -> {
                            dirImages += displayName to docUri
                        }
                        isSidecarLyricsExtension(ext) -> {
                            val base = LocalAudioTagParser.stripAudioExtension(displayName).lowercase()
                            val existing = dirLyrics[base]
                            if (existing == null || sidecarLyricsPriority(ext) < sidecarLyricsPriority(existing.uriString)) {
                                dirLyrics[base] = SidecarLyricsEntry(docUri, size, lastMod)
                            }
                        }
                        LocalAudioTagParser.isSupportedAudioFile(displayName, mimeType) -> {
                            dirAudio += RawSafEntry(docUri, displayName, mimeType, size, lastMod)
                        }
                    }
                }
            }
            if (c.hasIncompleteResults()) return false
        }

        val audioBaseNames = (dirAudio.map { it.displayName } + dirSacdSidecars.map { it.displayName }).map {
            LocalAudioTagParser.stripAudioExtension(it).lowercase()
        }.toHashSet()
        val resolvedCovers = LocalFolderLibraryManager.resolveDirectoryCovers(
            images = dirImages,
            audioBaseNames = audioBaseNames,
            allowFallbackNonStandardCover = relativeDir.isNotEmpty(),
        )

        for (sacd in dirSacdSidecars) {
            val base = LocalAudioTagParser.stripAudioExtension(sacd.displayName).lowercase()
            librarySidecarsOut += sacd.copy(
                folderCoverUri = resolvedCovers.folderCoverUri,
                sidecarCoverUri = resolvedCovers.sidecarByBaseName[base],
            )
        }

        for (item in dirAudio) {
            val relKey = if (relativeDir.isEmpty()) item.displayName else "$relativeDir/${item.displayName}"
            val base = LocalAudioTagParser.stripAudioExtension(item.displayName).lowercase()
            audioOut += DiscoveredAudioFile(
                uriString = item.uriString,
                relativeKey = relKey,
                relativeDir = relativeDir,
                displayName = item.displayName,
                parentFolderName = parentFolderName,
                mimeType = item.mimeType,
                sizeBytes = item.sizeBytes,
                lastModifiedMs = item.lastModifiedMs,
                folderCoverUri = resolvedCovers.folderCoverUri,
                sidecarCoverUri = resolvedCovers.sidecarByBaseName[base],
                sourceFolderUri = sourceFolderUri,
            )
            dirLyrics[base]?.let { sidecarsOut[item.uriString] = it }
        }

        for ((subDocId, subName) in subdirs) {
            val nextRel = if (relativeDir.isEmpty()) subName else "$relativeDir/$subName"
            if (!walkSafTree(
                sourceFolderUri = sourceFolderUri,
                treeUri = treeUri,
                parentDocId = subDocId,
                relativeDir = nextRel,
                parentFolderName = subName,
                depth = depth + 1,
                audioOut = audioOut,
                sidecarsOut = sidecarsOut,
                librarySidecarsOut = librarySidecarsOut,
                parseCue = parseCue,
            )) return false
        }
        return true
    }

    private fun android.database.Cursor.hasIncompleteResults(): Boolean =
        extras.getBoolean(DocumentsContract.EXTRA_LOADING) || extras.containsKey(DocumentsContract.EXTRA_ERROR)

    private suspend fun walkFileTree(
        sourceFolderUri: String,
        dir: File,
        relativeDir: String,
        depth: Int,
        audioOut: MutableList<DiscoveredAudioFile>,
        sidecarsOut: MutableMap<String, SidecarLyricsEntry>,
        librarySidecarsOut: MutableList<LocalLibrarySidecar>,
        parseCue: Boolean,
    ): Boolean {
        val scanContext = currentCoroutineContext()
        scanContext.ensureActive()
        if (depth > MAX_SCAN_DEPTH) return true
        val children = dir.listFiles() ?: return false
        val subdirs = mutableListOf<File>()
        val dirAudio = mutableListOf<File>()
        val dirSacdSidecars = mutableListOf<LocalLibrarySidecar>()
        val dirLyrics = HashMap<String, SidecarLyricsEntry>()
        val dirImages = mutableListOf<Pair<String, String>>()

        for (child in children) {
            scanContext.ensureActive()
            val name = child.name
            if (name.startsWith(".")) continue
            if (child.isDirectory) {
                subdirs += child
            } else if (child.isFile) {
                val ext = name.substringAfterLast('.', "").lowercase()
                val libraryKind = LocalLibrarySidecarKind.fromExtension(ext)
                when {
                    libraryKind != null -> {
                        if (libraryKind == LocalLibrarySidecarKind.SACD_ISO) {
                            dirSacdSidecars += LocalLibrarySidecar(
                                Uri.fromFile(child).toString(), name, relativeDir, sourceFolderUri,
                                libraryKind, LocalFileStamp(child.length(), child.lastModified()),
                                parentFolderName = dir.name,
                            )
                        } else if (libraryKind != LocalLibrarySidecarKind.CUE || parseCue) {
                            librarySidecarsOut += LocalLibrarySidecar(
                                Uri.fromFile(child).toString(), name, relativeDir, sourceFolderUri,
                                libraryKind, LocalFileStamp(child.length(), child.lastModified()),
                            )
                        }
                    }
                    LocalAudioTagParser.isSupportedImageFile(name) -> {
                        dirImages += name to Uri.fromFile(child).toString()
                    }
                    isSidecarLyricsExtension(ext) -> {
                        val base = LocalAudioTagParser.stripAudioExtension(name).lowercase()
                        val existing = dirLyrics[base]
                        if (existing == null || sidecarLyricsPriority(ext) < sidecarLyricsPriority(existing.uriString)) {
                            dirLyrics[base] = SidecarLyricsEntry(
                                Uri.fromFile(child).toString(), child.length(), child.lastModified(),
                            )
                        }
                    }
                    LocalAudioTagParser.isSupportedAudioFile(name) -> {
                        dirAudio += child
                    }
                }
            } else if (!child.exists()) {
                return false
            }
        }

        val audioBaseNames = (dirAudio.map { it.name } + dirSacdSidecars.map { it.displayName }).map {
            LocalAudioTagParser.stripAudioExtension(it).lowercase()
        }.toHashSet()
        val resolvedCovers = LocalFolderLibraryManager.resolveDirectoryCovers(
            images = dirImages,
            audioBaseNames = audioBaseNames,
            allowFallbackNonStandardCover = relativeDir.isNotEmpty(),
        )

        for (sacd in dirSacdSidecars) {
            val base = LocalAudioTagParser.stripAudioExtension(sacd.displayName).lowercase()
            librarySidecarsOut += sacd.copy(
                folderCoverUri = resolvedCovers.folderCoverUri,
                sidecarCoverUri = resolvedCovers.sidecarByBaseName[base],
            )
        }

        for (file in dirAudio) {
            val fileUri = Uri.fromFile(file).toString()
            val relKey = if (relativeDir.isEmpty()) file.name else "$relativeDir/${file.name}"
            val base = LocalAudioTagParser.stripAudioExtension(file.name).lowercase()
            audioOut += DiscoveredAudioFile(
                uriString = fileUri,
                relativeKey = relKey,
                relativeDir = relativeDir,
                displayName = file.name,
                parentFolderName = dir.name,
                mimeType = guessMimeType(file.name),
                sizeBytes = file.length(),
                lastModifiedMs = file.lastModified(),
                folderCoverUri = resolvedCovers.folderCoverUri,
                sidecarCoverUri = resolvedCovers.sidecarByBaseName[base],
                sourceFolderUri = sourceFolderUri,
            )
            dirLyrics[base]?.let { sidecarsOut[fileUri] = it }
        }

        for (sub in subdirs) {
            val nextRel = if (relativeDir.isEmpty()) sub.name else "$relativeDir/${sub.name}"
            if (!walkFileTree(sourceFolderUri, sub, nextRel, depth + 1, audioOut, sidecarsOut, librarySidecarsOut, parseCue)) {
                return false
            }
        }
        return dir.isDirectory && dir.canRead()
    }

    private fun guessMimeType(filename: String): String? = when (filename.substringAfterLast('.', "").lowercase()) {
        "flac" -> "audio/flac"
        "mp3" -> "audio/mpeg"
        "m4a", "mp4", "m4b" -> "audio/mp4"
        "alac" -> "audio/alac"
        "aac" -> "audio/aac"
        "ogg", "oga" -> "audio/ogg"
        "opus" -> "audio/opus"
        "wav", "wave" -> "audio/wav"
        "aif", "aiff" -> "audio/aiff"
        "ape" -> "audio/x-ape"
        "wv" -> "audio/x-wavpack"
        "dsf" -> "audio/dsf"
        "dff" -> "audio/dff"
        "eac3", "ec3" -> "audio/eac3"
        "eac3joc" -> "audio/eac3-joc"
        "ac4" -> "audio/ac4"
        "ac4ims" -> "audio/ac4; codecs=ac-4.02.02"
        "ac4ajoc" -> "audio/ac4; codecs=ac-4.02.01"
        else -> null
    }

    private data class RawSafEntry(
        val uriString: String,
        val displayName: String,
        val mimeType: String?,
        val sizeBytes: Long,
        val lastModifiedMs: Long,
    )

    data class DiscoveredFolder(
        val audioFiles: List<DiscoveredAudioFile>,
        val sidecarLyricsByAudioUri: Map<String, SidecarLyricsEntry>,
        val librarySidecars: List<LocalLibrarySidecar>,
    )

    private fun isSidecarLyricsExtension(ext: String): Boolean =
        ext == "ttml" || ext == "elrc" || ext == "lrc" || ext == "srt"

    private fun sidecarLyricsPriority(extOrUri: String): Int {
        val ext = extOrUri.substringAfterLast('.', extOrUri).lowercase()
        return when (ext) {
            "ttml" -> 0
            "elrc" -> 1
            "lrc" -> 2
            "srt" -> 3
            else -> 10
        }
    }

    private companion object {
        const val MAX_SCAN_DEPTH = 6
    }
}
