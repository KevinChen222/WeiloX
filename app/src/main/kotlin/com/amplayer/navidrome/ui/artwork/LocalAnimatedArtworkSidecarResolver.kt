package com.amplayer.navidrome.ui.artwork

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.AnimatedArtworkSourceKind
import com.amplayer.navidrome.core.source.PluginAnimatedArtworkSpec
import java.io.File
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale

/** Parsed components of an Android SAF `content://` tree/document URI (pure JVM testable). */
internal data class SafDocumentUriParts(
    val authority: String,
    val treeDocumentId: String?,
    val documentId: String,
)

/** Minimal sibling document metadata returned by SAF `queryChildDocuments` or direct directory walk. */
internal data class SidecarChildEntry(
    val documentId: String,
    val displayName: String,
    val mimeType: String? = null,
    val sizeBytes: Long? = null,
    val isDirectory: Boolean = false,
)

/**
 * Resolves local album-directory animated cover sidecars (`animated_cover.mp4`,
 * `cover_animated.mp4`, `motion.mp4`, `cover.mp4`, `cover.mov`) across BOTH:
 * 1. Android SAF `content://` tree/document URIs (API 30+ scoped storage, zero `File.listFiles()`),
 * 2. Direct filesystem paths (`file://` or `/...`).
 */
internal object LocalAnimatedArtworkSidecarResolver {
    private const val MAX_CANDIDATE_URIS: Int = 4

    fun resolve(
        context: Context?,
        album: Album,
        songs: List<Song>,
    ): PluginAnimatedArtworkSpec? {
        val candidateUris = collectCandidateUris(album, songs)
        if (candidateUris.isEmpty()) return null

        val visitedSafParents = hashSetOf<String>()
        val visitedFileDirs = hashSetOf<File>()

        for (rawUri in candidateUris) {
            if (rawUri.startsWith("content://", ignoreCase = true)) {
                if (context == null) continue
                resolveSafSidecar(context, rawUri, visitedSafParents)?.let { return it }
            } else {
                val parentDir = extractLocalParentDir(rawUri) ?: continue
                if (!visitedFileDirs.add(parentDir)) continue
                resolveDirectFileSidecar(parentDir)?.let { return it }
            }
        }
        return null
    }

    /** Direct filesystem-only entry point for JVM tests and non-SAF `file://`/`/` paths. */
    fun resolveDirectFileOnly(album: Album, songs: List<Song>): PluginAnimatedArtworkSpec? =
        resolve(context = null, album = album, songs = songs)

    internal fun collectCandidateUris(album: Album, songs: List<Song>): List<String> {
        val uris = LinkedHashSet<String>()
        for (song in songs) {
            val raw = song.path?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            if (!isHttpUrl(raw)) {
                uris.add(raw)
                if (uris.size >= MAX_CANDIDATE_URIS) break
            }
        }
        if (album.serverId.isLocalFolderId) {
            val cover = album.coverArtId?.trim()?.takeIf { it.isNotEmpty() }
            if (cover != null && !isHttpUrl(cover)) {
                uris.add(cover)
            }
        }
        return uris.toList()
    }

    internal fun parseSafContentUri(rawUri: String): SafDocumentUriParts? {
        val trimmed = rawUri.trim()
        if (!trimmed.startsWith("content://", ignoreCase = true)) return null
        val withoutScheme = trimmed.substring("content://".length)
        val slashIdx = withoutScheme.indexOf('/')
        if (slashIdx <= 0) return null
        val authority = withoutScheme.substring(0, slashIdx)
        val pathOnly = withoutScheme.substring(slashIdx + 1).substringBefore('?').substringBefore('#')
        val segments = pathOnly.split('/').filter { it.isNotEmpty() }
        return when {
            segments.size >= 4 && segments[0] == "tree" && segments[2] == "document" -> {
                val treeId = decodeSegment(segments[1]) ?: return null
                val docId = decodeSegment(segments[3]) ?: return null
                SafDocumentUriParts(authority = authority, treeDocumentId = treeId, documentId = docId)
            }
            segments.size >= 2 && segments[0] == "document" -> {
                val docId = decodeSegment(segments[1]) ?: return null
                SafDocumentUriParts(authority = authority, treeDocumentId = null, documentId = docId)
            }
            segments.size >= 2 && segments[0] == "tree" -> {
                val treeId = decodeSegment(segments[1]) ?: return null
                SafDocumentUriParts(authority = authority, treeDocumentId = treeId, documentId = treeId)
            }
            else -> null
        }
    }

    /**
     * Derives the parent directory SAF document ID from a child file's [documentId], clamped so it
     * never escapes above the granted [treeDocumentId].
     */
    internal fun deriveSafParentDocumentId(documentId: String, treeDocumentId: String?): String? {
        val cleanDoc = documentId.trim().trimEnd('/')
        if (cleanDoc.isEmpty()) return null
        val cleanTree = treeDocumentId?.trim()?.trimEnd('/')
        if (cleanTree != null && cleanDoc == cleanTree) return cleanTree

        val colonIdx = cleanDoc.indexOf(':')
        val lastSlash = cleanDoc.lastIndexOf('/')
        val candidateParent = when {
            lastSlash > colonIdx -> cleanDoc.substring(0, lastSlash)
            colonIdx >= 0 && colonIdx < cleanDoc.length - 1 -> cleanDoc.substring(0, colonIdx + 1)
            else -> return cleanTree
        }
        if (cleanTree != null && cleanTree.isNotEmpty()) {
            val withinTree = candidateParent == cleanTree ||
                candidateParent.startsWith("$cleanTree/") ||
                (cleanTree.endsWith(':') && candidateParent.startsWith(cleanTree))
            if (!withinTree) return cleanTree
        }
        return candidateParent
    }

    internal fun buildSafTreeUriString(authority: String, treeDocumentId: String): String =
        "content://$authority/tree/${encodeSegment(treeDocumentId)}"

    internal fun buildSafDocumentUriString(
        authority: String,
        treeDocumentId: String,
        childDocumentId: String,
    ): String = "content://$authority/tree/${encodeSegment(treeDocumentId)}/document/${encodeSegment(childDocumentId)}"

    internal fun selectBestSidecarEntry(entries: List<SidecarChildEntry>): SidecarChildEntry? {
        if (entries.isEmpty()) return null
        val byLowerName = HashMap<String, SidecarChildEntry>(entries.size)
        for (entry in entries) {
            if (entry.isDirectory) continue
            if (entry.sizeBytes != null && entry.sizeBytes == 0L) continue
            val lower = entry.displayName.trim().lowercase(Locale.ROOT)
            if (lower.isNotEmpty() && lower !in byLowerName) {
                byLowerName[lower] = entry
            }
        }
        for (priorityName in PluginAnimatedArtworkSpec.LOCAL_SIDECAR_FILENAMES) {
            val match = byLowerName[priorityName] ?: continue
            return match
        }
        return null
    }

    internal fun resolveSidecarMimeType(displayName: String, cursorMimeType: String?): String? {
        val normalizedCursor = cursorMimeType?.trim()?.lowercase(Locale.ROOT)
        if (normalizedCursor != null && normalizedCursor.startsWith("video/")) {
            return normalizedCursor
        }
        return PluginAnimatedArtworkSpec.inferMimeTypeFromUrl(displayName)
    }

    internal fun extractLocalParentDir(rawPath: String?): File? {
        val trimmed = rawPath?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (isHttpUrl(trimmed) || trimmed.startsWith("content://", ignoreCase = true)) return null
        val file = if (trimmed.startsWith("file://", ignoreCase = true)) {
            try {
                File(URI(trimmed))
            } catch (_: Exception) {
                return null
            }
        } else if (trimmed.startsWith("/")) {
            File(trimmed)
        } else {
            return null
        }
        return if (file.isDirectory) file else file.parentFile
    }

    private fun resolveDirectFileSidecar(dir: File): PluginAnimatedArtworkSpec? {
        if (!dir.isDirectory || !dir.canRead()) return null
        val children = dir.listFiles() ?: return null
        val entries = children.map { child ->
            SidecarChildEntry(
                documentId = child.name,
                displayName = child.name,
                sizeBytes = if (child.isFile) child.length() else 0L,
                isDirectory = child.isDirectory,
            )
        }
        val match = selectBestSidecarEntry(entries) ?: return null
        val matchedFile = File(dir, match.documentId)
        return PluginAnimatedArtworkSpec(
            squareVideoUrl = matchedFile.toURI().toString(),
            mimeType = resolveSidecarMimeType(match.displayName, null),
            cacheControl = "no-store",
            sourceKind = AnimatedArtworkSourceKind.LOCAL_SIDECAR,
        )
    }

    private fun resolveSafSidecar(
        context: Context,
        rawUri: String,
        visitedSafParents: MutableSet<String>,
    ): PluginAnimatedArtworkSpec? {
        val parts = parseSafContentUri(rawUri) ?: return null
        val treeDocId = parts.treeDocumentId
            ?: findMatchingPersistedTreeDocId(context, parts.authority, parts.documentId)
            ?: return null
        val treeUri = DocumentsContract.buildTreeDocumentUri(parts.authority, treeDocId)
        val parentCandidates = linkedSetOf<String>()
        deriveSafParentDocumentId(parts.documentId, treeDocId)?.let { parentCandidates.add(it) }
        if (parentCandidates.isEmpty() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            findParentViaDocumentPath(context, rawUri)?.let { parentCandidates.add(it) }
        }

        for (parentDocId in parentCandidates) {
            val visitKey = "${parts.authority}|$treeDocId|$parentDocId"
            if (!visitedSafParents.add(visitKey)) continue
            val children = querySafChildDocuments(context, treeUri, parentDocId)
            val match = selectBestSidecarEntry(children) ?: continue
            val playableUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, match.documentId).toString()
            return PluginAnimatedArtworkSpec(
                squareVideoUrl = playableUri,
                mimeType = resolveSidecarMimeType(match.displayName, match.mimeType),
                cacheControl = "no-store",
                sourceKind = AnimatedArtworkSourceKind.LOCAL_SIDECAR,
            )
        }
        return null
    }

    private fun findMatchingPersistedTreeDocId(
        context: Context,
        authority: String,
        documentId: String,
    ): String? {
        val resolver = context.contentResolver
        var bestTreeId: String? = null
        val perms = try {
            resolver.persistedUriPermissions
        } catch (_: Exception) {
            return null
        }
        for (perm in perms) {
            if (!perm.isReadPermission) continue
            val permUri = perm.uri ?: continue
            if (permUri.authority != authority) continue
            val permParts = parseSafContentUri(permUri.toString()) ?: continue
            val candidateTreeId = permParts.treeDocumentId ?: continue
            val isAncestor = documentId == candidateTreeId ||
                documentId.startsWith("$candidateTreeId/") ||
                (candidateTreeId.endsWith(':') && documentId.startsWith(candidateTreeId))
            if (isAncestor && (bestTreeId == null || candidateTreeId.length > bestTreeId.length)) {
                bestTreeId = candidateTreeId
            }
        }
        return bestTreeId
    }

    private fun findParentViaDocumentPath(context: Context, rawUri: String): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return null
        return try {
            val path = DocumentsContract.findDocumentPath(context.contentResolver, Uri.parse(rawUri))?.path
            if (path != null && path.size >= 2) path[path.size - 2] else null
        } catch (_: Exception) {
            null
        }
    }

    private fun querySafChildDocuments(
        context: Context,
        treeUri: Uri,
        parentDocId: String,
    ): List<SidecarChildEntry> {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
        )
        val cursor = try {
            context.contentResolver.query(childrenUri, projection, null, null, null)
        } catch (_: Exception) {
            null
        } ?: return emptyList()

        val result = ArrayList<SidecarChildEntry>()
        cursor.use { c ->
            val idIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val mimeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
            val sizeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
            if (idIdx < 0 || nameIdx < 0) return emptyList()
            while (c.moveToNext()) {
                val docId = c.getString(idIdx)?.takeIf { it.isNotBlank() } ?: continue
                val displayName = c.getString(nameIdx)?.takeIf { it.isNotBlank() } ?: continue
                val mimeType = if (mimeIdx >= 0 && !c.isNull(mimeIdx)) c.getString(mimeIdx) else null
                val sizeBytes = if (sizeIdx >= 0 && !c.isNull(sizeIdx)) c.getLong(sizeIdx) else null
                val isDir = mimeType == DocumentsContract.Document.MIME_TYPE_DIR
                result.add(SidecarChildEntry(docId, displayName, mimeType, sizeBytes, isDir))
            }
        }
        return result
    }

    private fun isHttpUrl(raw: String): Boolean =
        raw.startsWith("http://", ignoreCase = true) || raw.startsWith("https://", ignoreCase = true)

    private fun decodeSegment(segment: String): String? = try {
        URLDecoder.decode(segment, Charsets.UTF_8.name()).takeIf { it.isNotBlank() }
    } catch (_: Exception) {
        null
    }

    private fun encodeSegment(value: String): String =
        URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")
}
