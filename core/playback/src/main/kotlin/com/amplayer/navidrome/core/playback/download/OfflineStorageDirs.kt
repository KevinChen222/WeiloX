package com.amplayer.navidrome.core.playback.download

import android.content.Context
import com.amplayer.navidrome.core.model.ServerId
import java.io.File
import java.security.MessageDigest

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
        val safeExt = sanitizeExtension(extension)
        val serverDir = serverDir(serverId)
        if (!serverDir.exists()) serverDir.mkdirs()
        return File(serverDir, "${idDigest(songId)}.$safeExt")
    }

    internal fun findCompletedTarget(serverId: ServerId, songId: String): File? {
        val prefix = "${idDigest(songId)}."
        return serverDir(serverId).listFiles()?.firstOrNull { file ->
            file.name.startsWith(prefix) && EXTENSION.matches(file.name.removePrefix(prefix)) &&
                file.extension != "part" && file.isFile && file.length() > 0L
        }
    }

    private fun serverDir(serverId: ServerId): File =
        File(File(offlineDownloadsDir, ".by-id"), idDigest(serverId.value))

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

        private val EXTENSION = Regex("[A-Za-z0-9_-]{1,32}")

        private fun sanitizeExtension(raw: String): String =
            raw.takeIf { EXTENSION.matches(it) && !it.equals("part", ignoreCase = true) } ?: "audio"

        private fun idDigest(raw: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
            // Include the original UTF-16 code units so even malformed input stays distinguishable.
            for (char in raw) {
                digest.update((char.code ushr 8).toByte())
                digest.update(char.code.toByte())
            }
            return digest.digest().toHexString()
        }
    }
}
