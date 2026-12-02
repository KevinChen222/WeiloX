package com.amplayer.navidrome.core.subsonic

import android.content.Context
import java.io.File
import java.io.IOException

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
    private val albumIndex = LinkedHashMap<String, AlbumEntry>(16, 0.75f, true)

    @Synchronized
    fun read(key: CoverArtworkKey): ByteArray? = readFile(fileFor(key))

    @Synchronized
    fun readAlbum(album: CoverArtworkAlbumKey, minSizePx: Int): AlbumArtwork? {
        val indexFile = indexFileFor(album)
        val entry = loadIndex(indexFile) ?: return null
        if (entry.sizePx < minSizePx) return null
        val bytes = readFile(directory.resolve(entry.artworkFile)) ?: run {
            delete(indexFile)
            return null
        }
        indexFile.setLastModified(System.currentTimeMillis())
        return AlbumArtwork(entry.sizePx, bytes)
    }

    @Synchronized
    fun readAlias(tags: CoverArtworkAlbumKey): CoverArtworkAlbumAlias? {
        val file = aliasFileFor(tags)
        return try {
            if (file.length() !in 1L..64L) return null
            val value = file.readText()
            val entry = when {
                value == AMBIGUOUS_ALIAS -> CoverArtworkAlbumAlias.Ambiguous
                artworkFilename.matches(value) -> CoverArtworkAlbumAlias.Unique(CoverArtworkAlbumKey(tags.serverId, value))
                else -> null
            }
            if (entry != null) file.setLastModified(System.currentTimeMillis())
            entry
        } catch (_: IOException) {
            null
        }
    }

    @Synchronized
    fun rememberAlias(tags: CoverArtworkAlbumKey, album: CoverArtworkAlbumKey) {
        val target = loadIndex(indexFileFor(album)) ?: return
        if (!hasArtwork(directory.resolve(target.artworkFile))) return
        val previous = readAlias(tags)
        val next = mergeAlbumAliases(previous, CoverArtworkAlbumAlias.Unique(album))
        if (next == previous) return
        val value = if (next is CoverArtworkAlbumAlias.Unique) next.album.hash else AMBIGUOUS_ALIAS
        try {
            if (writeAtomically(aliasFileFor(tags), value.encodeToByteArray())) trim(maxBytes())
        } catch (_: IOException) {
            // Metadata is opportunistic and may be discarded by the cache volume.
        }
    }

    private fun readFile(file: File): ByteArray? {
        if (!file.isFile) return null
        if (!hasArtwork(file)) {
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
    fun write(key: CoverArtworkKey, bytes: ByteArray, album: CoverArtworkAlbumKey? = null) {
        val limit = maxBytes()
        if (bytes.size !in 1..CoverArtworkCache.MAX_RESPONSE_BYTES || bytes.size.toLong() > limit) return
        if (!directory.isDirectory && !directory.mkdirs()) return
        val file = fileFor(key)
        if (writeAtomically(file, bytes)) {
            if (album != null) rememberFile(file, key.sizePx, album)
            trim(limit)
        }
    }

    @Synchronized
    fun remember(key: CoverArtworkKey, album: CoverArtworkAlbumKey) {
        val file = fileFor(key)
        if (!file.isFile) return
        if (rememberFile(file, key.sizePx, album)) trim(maxBytes())
    }

    private fun rememberFile(file: File, sizePx: Int, album: CoverArtworkAlbumKey): Boolean {
        val indexFile = indexFileFor(album)
        val previous = loadIndex(indexFile)
        if (previous != null && previous.sizePx >= sizePx && hasArtwork(directory.resolve(previous.artworkFile))) {
            if (previous.artworkFile == file.name) indexFile.setLastModified(System.currentTimeMillis())
            return false
        }
        val entry = AlbumEntry(sizePx, file.name)
        return try {
            writeAtomically(indexFile, "$sizePx ${file.name}".encodeToByteArray()).also { written ->
                if (written) cacheIndex(indexFile.name, entry)
            }
        } catch (_: IOException) {
            false
        }
    }

    private fun loadIndex(file: File): AlbumEntry? {
        albumIndex[file.name]?.let { return it }
        if (!file.isFile) return null
        val entry = try {
            if (file.length() in 66L..MAX_ALBUM_ENTRY_BYTES) {
                val payload = file.readText()
                val name = payload.substringAfter(' ', missingDelimiterValue = "")
                val size = payload.substringBefore(' ').toIntOrNull()
                if (size != null && size > 0 && artworkFilename.matches(name)) AlbumEntry(size, name) else null
            } else null
        } catch (_: IOException) {
            null
        }
        if (entry != null) cacheIndex(file.name, entry) else delete(file)
        return entry
    }

    private fun cacheIndex(name: String, entry: AlbumEntry) {
        albumIndex[name] = entry
        if (albumIndex.size > MAX_MEMORY_ALBUM_ENTRIES) albumIndex.remove(albumIndex.keys.first())
    }

    private fun writeAtomically(file: File, bytes: ByteArray): Boolean {
        val temp = File.createTempFile("cover-", ".tmp", directory)
        try {
            temp.writeBytes(bytes)
            return temp.renameTo(file)
        } finally {
            temp.delete()
        }
    }

    fun usedBytes(): Long = directory.listFiles()?.sumOf { if (it.isFile) it.length() else 0L } ?: 0L

    @Synchronized
    fun trim(limitBytes: Long) {
        val files = directory.listFiles()?.filter { it.isFile }.orEmpty()
        var albumCount = files.count { it.name.endsWith(ALBUM_SUFFIX) }
        var used = files.sumOf { it.length() }
        if (limitBytes <= 0) albumIndex.clear()
        if (limitBytes > 0 && used <= limitBytes && albumCount <= MAX_DISK_ALBUM_ENTRIES) return
        for (file in files.sortedBy { it.lastModified() }) {
            val isIndex = file.name.endsWith(ALBUM_SUFFIX)
            if (limitBytes > 0 && used <= limitBytes && (!isIndex || albumCount <= MAX_DISK_ALBUM_ENTRIES)) continue
            val length = file.length()
            if (delete(file)) {
                used -= length
                if (isIndex) albumCount--
            }
            if (limitBytes > 0 && used <= limitBytes && albumCount <= MAX_DISK_ALBUM_ENTRIES) break
        }
    }

    private fun delete(file: File): Boolean {
        albumIndex.remove(file.name)
        return file.delete()
    }

    private fun fileFor(key: CoverArtworkKey): File {
        val server = key.serverId.value
        val identity = "${server.length}:$server:${key.coverArtId}:${key.sizePx}"
        return directory.resolve(coverArtworkHash(identity))
    }

    private fun indexFileFor(album: CoverArtworkAlbumKey): File = directory.resolve("${album.hash}$ALBUM_SUFFIX")

    private fun aliasFileFor(tags: CoverArtworkAlbumKey): File = directory.resolve("${tags.hash}.alias$ALBUM_SUFFIX")

    private fun hasArtwork(file: File): Boolean =
        file.isFile && file.length() in 1L..CoverArtworkCache.MAX_RESPONSE_BYTES.toLong()

    data class AlbumArtwork(val sizePx: Int, val bytes: ByteArray)

    private data class AlbumEntry(val sizePx: Int, val artworkFile: String)

    companion object {
        internal const val MAX_MEMORY_ALBUM_ENTRIES = 256
        internal const val MAX_DISK_ALBUM_ENTRIES = 2048
        private const val MAX_ALBUM_ENTRY_BYTES = 75L
        private const val ALBUM_SUFFIX = ".album"
        private const val AMBIGUOUS_ALIAS = "!"
        private val artworkFilename = Regex("[0-9a-f]{64}")
    }
}
