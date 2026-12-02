package com.amplayer.navidrome.local

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal class LocalFolderDiscovery(private val context: Context) {
    suspend fun enumerate(
        configuredFolders: List<LocalFolderEntry>,
        parseCue: Boolean,
    ): DiscoveredFolder {
        val combinedAudio = mutableListOf<DiscoveredAudioFile>()
        val combinedSidecars = HashMap<String, SidecarLyricsEntry>()
        val librarySidecars = LinkedHashMap<String, LocalLibrarySidecar>()
        val seenAudioUris = HashSet<String>()
        val usedRelativeKeys = HashSet<String>()
        val statsOut = ArrayList<LocalFolderStats>(configuredFolders.size)
        val now = System.currentTimeMillis()

        for (folder in configuredFolders) {
            currentCoroutineContext().ensureActive()
            val subtitlePath = LocalFolderManifestCodec.formatSingleFolderPath(folder.uri)
            if (!folder.enabled) {
                statsOut += LocalFolderStats(
                    uri = folder.uri,
                    displayName = folder.displayName,
                    subtitlePath = subtitlePath,
                    enabled = false,
                    songCount = 0,
                    status = LocalFolderScanStatus.DISABLED,
                )
                continue
            }

            val folderAudio = mutableListOf<DiscoveredAudioFile>()
            val folderSidecars = HashMap<String, SidecarLyricsEntry>()
            val folderLibrarySidecars = mutableListOf<LocalLibrarySidecar>()
            val accessible = enumerateSingleFolder(
                folder = folder,
                audioOut = folderAudio,
                sidecarsOut = folderSidecars,
                librarySidecarsOut = folderLibrarySidecars,
                parseCue = parseCue,
            )

            if (!accessible) {
                statsOut += LocalFolderStats(
                    uri = folder.uri,
                    displayName = folder.displayName,
                    subtitlePath = subtitlePath,
                    enabled = true,
                    songCount = 0,
                    status = LocalFolderScanStatus.UNAVAILABLE,
                    lastScannedAtEpochMs = now,
                )
                continue
            }

            var addedCount = 0
            val folderPrefix by lazy { LocalAudioTagParser.stableId("dir", folder.uri) }
            for (item in folderAudio.sortedWith(compareBy({ it.relativeKey }, { it.uriString }))) {
                if (!seenAudioUris.add(item.uriString)) continue
                val uniqueRelKey = if (usedRelativeKeys.add(item.relativeKey)) {
                    item.relativeKey
                } else {
                    "$folderPrefix/${item.relativeKey}".also { usedRelativeKeys.add(it) }
                }
                combinedAudio += item.copy(relativeKey = uniqueRelKey)
                folderSidecars[item.uriString]?.let { combinedSidecars[item.uriString] = it }
                addedCount++
            }
            for (sidecar in folderLibrarySidecars) {
                librarySidecars.putIfAbsent(sidecar.uri, sidecar)
            }

            statsOut += LocalFolderStats(
                uri = folder.uri,
                displayName = folder.displayName,
                subtitlePath = subtitlePath,
                enabled = true,
                songCount = addedCount,
                status = LocalFolderScanStatus.READY,
                lastScannedAtEpochMs = now,
            )
        }

        return DiscoveredFolder(
            audioFiles = combinedAudio,
            sidecarLyricsByAudioUri = combinedSidecars,
            librarySidecars = librarySidecars.values.sortedBy { it.uri },
            folderStats = statsOut,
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
            val treeUri = runCatching { Uri.parse(trimmed) }.getOrNull() ?: return false
            val rootDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
                ?: return false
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
            )
        } else {
            val rootDir = resolveDirectFile(trimmed)
            if (rootDir != null && rootDir.exists() && rootDir.isDirectory && rootDir.canRead()) {
                walkFileTree(
                    sourceFolderUri = trimmed,
                    dir = rootDir,
                    relativeDir = "",
                    depth = 0,
                    audioOut = audioOut,
                    sidecarsOut = sidecarsOut,
                    librarySidecarsOut = librarySidecarsOut,
                    parseCue = parseCue,
                )
                true
            } else {
                false
            }
        }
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
        if (depth > MAX_SCAN_DEPTH) return true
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
        val dirLyrics = HashMap<String, SidecarLyricsEntry>()
        val dirImages = mutableListOf<Pair<String, String>>()

        val cursor = try {
            context.contentResolver.query(childrenUri, projection, null, null, null)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        } ?: return false

        cursor.use { c ->
            val idIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val mimeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
            val sizeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
            val modIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)

            while (c.moveToNext()) {
                scanContext.ensureActive()
                val docId = if (idIdx >= 0) c.getString(idIdx) else continue
                val displayName = if (nameIdx >= 0) c.getString(nameIdx).orEmpty() else continue
                if (displayName.isBlank() || displayName.startsWith(".")) continue
                val mimeType = if (mimeIdx >= 0) c.getString(mimeIdx) else null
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
                            if (libraryKind != LocalLibrarySidecarKind.CUE || parseCue) {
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
        }

        val audioBaseNames = dirAudio.map {
            LocalAudioTagParser.stripAudioExtension(it.displayName).lowercase()
        }.toHashSet()
        val resolvedCovers = LocalFolderLibraryManager.resolveDirectoryCovers(
            images = dirImages,
            audioBaseNames = audioBaseNames,
            allowFallbackNonStandardCover = relativeDir.isNotEmpty(),
        )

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
            walkSafTree(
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
            )
        }
        return true
    }

    private suspend fun walkFileTree(
        sourceFolderUri: String,
        dir: File,
        relativeDir: String,
        depth: Int,
        audioOut: MutableList<DiscoveredAudioFile>,
        sidecarsOut: MutableMap<String, SidecarLyricsEntry>,
        librarySidecarsOut: MutableList<LocalLibrarySidecar>,
        parseCue: Boolean,
    ) {
        val scanContext = currentCoroutineContext()
        scanContext.ensureActive()
        if (depth > MAX_SCAN_DEPTH) return
        val children = dir.listFiles() ?: return
        val subdirs = mutableListOf<File>()
        val dirAudio = mutableListOf<File>()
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
                        if (libraryKind != LocalLibrarySidecarKind.CUE || parseCue) {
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
            }
        }

        val audioBaseNames = dirAudio.map {
            LocalAudioTagParser.stripAudioExtension(it.name).lowercase()
        }.toHashSet()
        val resolvedCovers = LocalFolderLibraryManager.resolveDirectoryCovers(
            images = dirImages,
            audioBaseNames = audioBaseNames,
            allowFallbackNonStandardCover = relativeDir.isNotEmpty(),
        )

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
            walkFileTree(sourceFolderUri, sub, nextRel, depth + 1, audioOut, sidecarsOut, librarySidecarsOut, parseCue)
        }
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
        val folderStats: List<LocalFolderStats>,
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
