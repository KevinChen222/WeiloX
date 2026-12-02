package com.amplayer.navidrome.core.subsonic

import android.content.Context
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** Storage and quota shared by the remote artwork loader and the image-cache settings screen. */
object CoverArtworkStorage {
    const val DIRECTORY_NAME = "am_cover_cache"
    const val PREFS_NAME = "am_image_cache_prefs"
    const val QUOTA_KEY = "image_cache_quota_mb"
    const val DEFAULT_QUOTA_MB = 256
    const val MIN_QUOTA_MB = 64
    const val MAX_QUOTA_MB = 2048
    const val BYTES_PER_MB = 1024L * 1024L

    fun clampQuotaMb(quotaMb: Int): Int = quotaMb.coerceIn(MIN_QUOTA_MB, MAX_QUOTA_MB)

    fun readQuotaMb(context: Context): Int = clampQuotaMb(
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getInt(QUOTA_KEY, DEFAULT_QUOTA_MB),
    )

    // The remaining quarter holds local artwork and generic URLs in Coil's disk cache.
    fun coilQuotaBytes(quotaMb: Int): Long = clampQuotaMb(quotaMb) * BYTES_PER_MB / 4

    internal fun remoteQuotaBytes(quotaMb: Int): Long =
        clampQuotaMb(quotaMb) * BYTES_PER_MB - coilQuotaBytes(quotaMb)

    internal fun remoteDirectory(context: Context): File =
        context.cacheDir.resolve("${DIRECTORY_NAME}_remote_v1")
}

internal class CoverArtworkDiskStore(
    private val directory: File,
    private val maxBytes: () -> Long,
) {
    @Synchronized
    fun read(key: CoverArtworkKey): ByteArray? {
        val file = fileFor(key)
        if (!file.isFile) return null
        if (file.length() !in 1L..CoverArtworkCache.MAX_RESPONSE_BYTES.toLong()) {
            file.delete()
            return null
        }
        return try {
            file.readBytes().takeIf { it.isNotEmpty() }?.also { file.setLastModified(System.currentTimeMillis()) }
        } catch (_: IOException) {
            null
        }
    }

    @Synchronized
    fun write(key: CoverArtworkKey, bytes: ByteArray) {
        if (bytes.isEmpty() || bytes.size.toLong() > maxBytes()) return
        if (!directory.isDirectory && !directory.mkdirs()) return
        val temp = File.createTempFile("cover-", ".tmp", directory)
        try {
            temp.writeBytes(bytes)
            if (temp.renameTo(fileFor(key))) trim(maxBytes())
        } finally {
            temp.delete()
        }
    }

    fun usedBytes(): Long = directory.listFiles()?.sumOf { if (it.isFile) it.length() else 0L } ?: 0L

    @Synchronized
    fun trim(limitBytes: Long) {
        val files = directory.listFiles()?.filter { it.isFile }.orEmpty()
        var used = files.sumOf { it.length() }
        if (used <= limitBytes && limitBytes != 0L) return
        for (file in files.sortedBy { it.lastModified() }) {
            val length = file.length()
            if (file.delete()) used -= length
            if (limitBytes > 0L && used <= limitBytes) break
        }
    }

    private fun fileFor(key: CoverArtworkKey): File {
        val server = key.serverId.value
        val identity = "${server.length}:$server:${key.coverArtId}:${key.sizePx}"
        val hash = MessageDigest.getInstance("SHA-256").digest(identity.encodeToByteArray())
            .joinToString("") { "%02x".format(it) }
        return directory.resolve(hash)
    }
}
