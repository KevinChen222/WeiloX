package com.amplayer.navidrome.local

import java.net.URI
import java.util.Locale

/** Resolves references against scanned audio only. Relative paths are scoped to their watched root. */
class LocalAudioPathIndex(files: List<LocalAudioFileMetadata>) {
    // relativeKey can carry a synthetic prefix for collisions across watched roots.
    private val relative = files.groupBy { file ->
        file.sourceFolderUri to normalizePath("${file.relativeDir}/${file.displayName}".trimStart('/'))
    }
    private val relativeFolded = files.groupBy { file ->
        file.sourceFolderUri to normalizePath("${file.relativeDir}/${file.displayName}".trimStart('/'))
            ?.lowercase(Locale.ROOT)
    }
    private val byUri = files.groupBy { it.uriString }
    private val absolutePaths = files.mapNotNull { file ->
        localFilePath(file.uriString)?.let { it to file }
    }.groupBy({ it.first }, { it.second })

    fun match(reference: String, relativeDir: String, sourceFolderUri: String?): LocalAudioFileMetadata? {
        val path = reference.trim().replace('\\', '/')
        if (path.isEmpty() || path.startsWith("//")) return null
        if (path.startsWith("content://", ignoreCase = true)) return byUri[path]?.singleOrNull()
        if (path.startsWith('/') || path.startsWith("file:", ignoreCase = true)) {
            val absolute = localFilePath(path) ?: return null
            return absolutePaths[absolute]?.singleOrNull()
        }
        if (SCHEME.containsMatchIn(path)) return null
        val normalized = normalizePath(if (relativeDir.isEmpty()) path else "$relativeDir/$path") ?: return null
        val exact = relative[sourceFolderUri to normalized]
        if (exact != null) return exact.singleOrNull()
        return relativeFolded[sourceFolderUri to normalized.lowercase(Locale.ROOT)]?.singleOrNull()
    }

    internal companion object {
        private val SCHEME = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")

        fun absoluteSource(reference: String): String? {
            val path = reference.trim().replace('\\', '/')
            if (path.startsWith("content://", ignoreCase = true)) return path
            return localFilePath(path)
        }

        private fun localFilePath(uri: String): String? {
            val path = when {
                uri.startsWith('/') -> uri
                uri.startsWith("file:", ignoreCase = true) -> {
                    val parsed = runCatching { URI(uri) }.getOrNull() ?: return null
                    if (!parsed.authority.isNullOrEmpty() && !parsed.authority.equals("localhost", ignoreCase = true)) {
                        return null
                    }
                    parsed.path?.takeIf { it.startsWith('/') } ?: return null
                }
                else -> return null
            }
            if (path.startsWith("//")) return null
            return normalizePath(path)?.let { "/$it" }
        }

        private fun normalizePath(path: String): String? {
            val segments = ArrayDeque<String>()
            for (segment in path.replace('\\', '/').split('/')) {
                when (segment) {
                    "", "." -> Unit
                    ".." -> if (segments.removeLastOrNull() == null) return null
                    else -> segments.addLast(segment)
                }
            }
            return segments.joinToString("/")
        }
    }
}
