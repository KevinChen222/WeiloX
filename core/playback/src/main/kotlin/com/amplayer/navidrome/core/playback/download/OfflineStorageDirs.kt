package com.amplayer.navidrome.core.playback.download

import android.content.Context
import com.amplayer.navidrome.core.model.ServerId
import java.io.File

/**
 * Enforces strict physical directory isolation between permanent offline downloads
 * (`filesDir/offline_downloads/`) and ephemeral stream-while-listening `SimpleCache`
 * (`cacheDir/audio_stream_cache/`) (M6.3).
 */
class OfflineStorageDirs(
    val offlineDownloadsDir: File,
    val streamCacheDir: File,
) {
    init {
        require(offlineDownloadsDir.canonicalPath != streamCacheDir.canonicalPath) {
            "offlineDownloadsDir and streamCacheDir must be physically isolated"
        }
    }

    fun ensureDirectoriesExist() {
        if (!offlineDownloadsDir.exists()) offlineDownloadsDir.mkdirs()
        if (!streamCacheDir.exists()) streamCacheDir.mkdirs()
    }

    /**
     * Resolves the deterministic permanent target file path for a downloaded track.
     */
    fun targetFileFor(
        serverId: ServerId,
        songId: String,
        extension: String,
    ): File {
        val safeServer = sanitizeSegment(serverId.value)
        val safeSong = sanitizeSegment(songId)
        val safeExt = sanitizeSegment(extension.ifBlank { "audio" })
        val serverDir = File(offlineDownloadsDir, safeServer)
        if (!serverDir.exists()) serverDir.mkdirs()
        return File(serverDir, "$safeSong.$safeExt")
    }

    fun tempPartFileFor(targetFile: File): File =
        File(targetFile.parentFile, "${targetFile.name}.part")

    companion object {
        const val OFFLINE_DOWNLOADS_DIR_NAME: String = "offline_downloads"
        const val STREAM_CACHE_DIR_NAME: String = "audio_stream_cache"

        fun fromContext(context: Context): OfflineStorageDirs {
            val app = context.applicationContext
            return OfflineStorageDirs(
                offlineDownloadsDir = File(app.filesDir, OFFLINE_DOWNLOADS_DIR_NAME),
                streamCacheDir = File(app.cacheDir, STREAM_CACHE_DIR_NAME),
            )
        }

        private fun sanitizeSegment(raw: String): String =
            raw.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "item" }
    }
}
