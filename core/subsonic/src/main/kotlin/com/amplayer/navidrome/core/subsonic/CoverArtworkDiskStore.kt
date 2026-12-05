package com.amplayer.navidrome.core.subsonic

import android.content.Context
import android.content.SharedPreferences
import com.amplayer.navidrome.core.model.CacheRuntimePolicy
import com.amplayer.navidrome.core.model.OtherCacheQuotaAllocation
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Storage and quota shared by the remote artwork loader and the cache settings screen. */
object CoverArtworkStorage {
    const val DIRECTORY_NAME = "am_cover_cache"
    const val PREFS_NAME = "am_image_cache_prefs"
    const val OTHER_CACHE_QUOTA_KEY = "other_cache_quota_mb"
    const val QUOTA_KEY = "image_cache_quota_mb"
    const val DEFAULT_QUOTA_MB = OtherCacheQuotaAllocation.DEFAULT_LIMIT_MB
    const val MIN_QUOTA_MB = OtherCacheQuotaAllocation.MIN_LIMIT_MB
    const val MAX_QUOTA_MB = OtherCacheQuotaAllocation.MAX_LIMIT_MB
    const val BYTES_PER_MB = OtherCacheQuotaAllocation.BYTES_PER_MB

    fun clampQuotaMb(quotaMb: Int): Int = OtherCacheQuotaAllocation.clampLimitMb(quotaMb)

    fun readQuotaMb(context: Context): Int = readQuotaMb(
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
    )

    internal fun readQuotaMb(prefs: SharedPreferences): Int {
        val raw = when {
            prefs.contains(OTHER_CACHE_QUOTA_KEY) -> prefs.getInt(OTHER_CACHE_QUOTA_KEY, DEFAULT_QUOTA_MB)
            prefs.contains(QUOTA_KEY) -> prefs.getInt(QUOTA_KEY, DEFAULT_QUOTA_MB)
            else -> DEFAULT_QUOTA_MB
        }
        return clampQuotaMb(raw)
    }

    fun persistQuotaMb(context: Context, limitMb: Int): Int = persistQuotaMb(
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
        limitMb,
    )

    internal fun persistQuotaMb(prefs: SharedPreferences, limitMb: Int): Int {
        val clamped = clampQuotaMb(limitMb)
        prefs.edit()
            .putInt(OTHER_CACHE_QUOTA_KEY, clamped)
            .putInt(QUOTA_KEY, clamped)
            .apply()
        CacheRuntimePolicy.otherCacheLimitMb = clamped
        return clamped
    }

    // Local preview thumbnails stay bounded separately from remote server cover artwork.
    fun coilQuotaBytes(quotaMb: Int): Long =
        OtherCacheQuotaAllocation.forLimitMb(quotaMb).localPreviewBytes

    // Remote cover artwork receives 70% of the configured "Other Cache" quota.
    fun remoteQuotaBytes(quotaMb: Int): Long =
        OtherCacheQuotaAllocation.forLimitMb(quotaMb).remoteArtworkBytes

    internal fun remoteDirectory(context: Context): File =
        context.cacheDir.resolve("${DIRECTORY_NAME}_remote_v1")
}

internal data class ArtworkValidationMeta(
    val validatedAtEpochMs: Long,
    val etag: String? = null,
    val lastModified: String? = null,
)

internal class CoverArtworkDiskStore(
    private val directory: File,
    private val maxBytes: () -> Long,
) {
    private val albumIndex = LinkedHashMap<String, AlbumEntry>(16, 0.75f, true)

    @Synchronized
    fun read(key: CoverArtworkKey): ByteArray? = readEntry(key)?.bytes

    @Synchronized
    fun readEntry(key: CoverArtworkKey): StoredArtwork? = readEntryFile(fileFor(key))

    @Synchronized
    fun readMeta(key: CoverArtworkKey): ArtworkValidationMeta? {
        val file = fileFor(key)
        if (!hasArtwork(file)) return null
        return readMetaFile(metaFileFor(file))
            ?: ArtworkValidationMeta(validatedAtEpochMs = file.lastModified().coerceAtLeast(0L))
    }

    @Synchronized
    fun readAlbum(album: CoverArtworkAlbumKey, minSizePx: Int): AlbumArtwork? =
        readAlbumEntry(album, minSizePx)

    @Synchronized
    fun readAlbumEntry(album: CoverArtworkAlbumKey, minSizePx: Int): AlbumArtwork? {
        val indexFile = indexFileFor(album)
        val entry = loadIndex(indexFile) ?: return null
        if (entry.sizePx < minSizePx) return null
        val stored = readEntryFile(directory.resolve(entry.artworkFile)) ?: run {
            delete(indexFile)
            return null
        }
        indexFile.setLastModified(System.currentTimeMillis())
        return AlbumArtwork(
            sizePx = entry.sizePx,
            bytes = stored.bytes,
            validatedAtEpochMs = stored.validatedAtEpochMs,
            etag = stored.etag,
            lastModified = stored.lastModified,
            artworkFileName = entry.artworkFile,
        )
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

    private fun readEntryFile(file: File): StoredArtwork? {
        if (!file.isFile) {
            metaFileFor(file).delete()
            return null
        }
        if (!hasArtwork(file)) {
            deleteArtworkAndMeta(file)
            return null
        }
        return try {
            val bytes = file.readBytes().takeIf { it.isNotEmpty() } ?: return null
            val metaFile = metaFileFor(file)
            val existingMeta = readMetaFile(metaFile)
            val meta = if (existingMeta != null) {
                existingMeta
            } else {
                val legacyValidatedAt = file.lastModified().coerceAtLeast(0L)
                ArtworkValidationMeta(validatedAtEpochMs = legacyValidatedAt).also { fallback ->
                    if (legacyValidatedAt > 0L) {
                        try {
                            writeMetaFile(metaFile, fallback)
                        } catch (_: IOException) {
                            // Legacy file without .meta still serves bytes if backfill fails.
                        }
                    }
                }
            }
            // Refresh only the artwork file mtime for LRU; validatedAtEpochMs stays untouched.
            file.setLastModified(System.currentTimeMillis())
            StoredArtwork(
                bytes = bytes,
                validatedAtEpochMs = meta.validatedAtEpochMs,
                etag = meta.etag,
                lastModified = meta.lastModified,
            )
        } catch (_: IOException) {
            null
        }
    }

    @Synchronized
    fun write(
        key: CoverArtworkKey,
        bytes: ByteArray,
        album: CoverArtworkAlbumKey? = null,
        validatedAtEpochMs: Long = System.currentTimeMillis(),
        etag: String? = null,
        lastModified: String? = null,
        replaceSameSizeAlbum: Boolean = false,
    ) {
        val limit = maxBytes()
        val file = fileFor(key)
        if (bytes.size !in 1..maxArtworkBytes(file) || bytes.size.toLong() > limit) return
        if (!directory.isDirectory && !directory.mkdirs()) return
        if (writeAtomically(file, bytes)) {
            val meta = ArtworkValidationMeta(
                validatedAtEpochMs = validatedAtEpochMs,
                etag = sanitizeMetaHeader(etag),
                lastModified = sanitizeMetaHeader(lastModified),
            )
            try {
                writeMetaFile(metaFileFor(file), meta)
            } catch (_: IOException) {
                // Keep artwork payload even if companion metadata write fails.
            }
            val sizePx = key.sizePx
            if (sizePx != null && album != null) rememberFile(file, sizePx, album, replaceSameSize = replaceSameSizeAlbum)
            trim(limit)
        }
    }

    @Synchronized
    fun refreshValidation(
        key: CoverArtworkKey,
        validatedAt: Long,
        etag: String? = null,
        lastModified: String? = null,
    ): Boolean = refreshValidationForFile(fileFor(key), validatedAt, etag, lastModified)

    @Synchronized
    internal fun refreshValidationByFileName(
        artworkFileName: String,
        validatedAt: Long,
        etag: String? = null,
        lastModified: String? = null,
    ): Boolean {
        if (!artworkFilename.matches(artworkFileName)) return false
        return refreshValidationForFile(directory.resolve(artworkFileName), validatedAt, etag, lastModified)
    }

    private fun refreshValidationForFile(
        file: File,
        validatedAt: Long,
        etag: String?,
        lastModified: String?,
    ): Boolean {
        if (!hasArtwork(file)) {
            deleteArtworkAndMeta(file)
            return false
        }
        val metaFile = metaFileFor(file)
        val existing = readMetaFile(metaFile)
        val resolved = ArtworkValidationMeta(
            validatedAtEpochMs = validatedAt,
            etag = sanitizeMetaHeader(etag) ?: existing?.etag,
            lastModified = sanitizeMetaHeader(lastModified) ?: existing?.lastModified,
        )
        return try {
            writeMetaFile(metaFile, resolved)
        } catch (_: IOException) {
            false
        }
    }

    @Synchronized
    fun remember(key: CoverArtworkKey, album: CoverArtworkAlbumKey) {
        val sizePx = key.sizePx ?: return
        val file = fileFor(key)
        if (!file.isFile) return
        if (rememberFile(file, sizePx, album)) trim(maxBytes())
    }

    private fun rememberFile(
        file: File,
        sizePx: Int,
        album: CoverArtworkAlbumKey,
        replaceSameSize: Boolean = false,
    ): Boolean {
        val indexFile = indexFileFor(album)
        val previous = loadIndex(indexFile)
        if (previous != null && hasArtwork(directory.resolve(previous.artworkFile))) {
            if (previous.artworkFile == file.name && previous.sizePx == sizePx) {
                indexFile.setLastModified(System.currentTimeMillis())
                return false
            }
            if (previous.sizePx > sizePx || (!replaceSameSize && previous.sizePx == sizePx)) {
                return false
            }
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

    private fun readMetaFile(metaFile: File): ArtworkValidationMeta? {
        if (!metaFile.isFile) return null
        val meta = try {
            if (metaFile.length() in 1L..MAX_META_ENTRY_BYTES) {
                val lines = metaFile.readText().split('\n')
                val validatedAt = lines.getOrNull(0)?.trim()?.toLongOrNull()
                if (validatedAt != null && validatedAt > 0L) {
                    ArtworkValidationMeta(
                        validatedAtEpochMs = validatedAt,
                        etag = sanitizeMetaHeader(lines.getOrNull(1)),
                        lastModified = sanitizeMetaHeader(lines.getOrNull(2)),
                    )
                } else {
                    null
                }
            } else {
                null
            }
        } catch (_: IOException) {
            null
        }
        if (meta == null) metaFile.delete()
        return meta
    }

    private fun writeMetaFile(metaFile: File, meta: ArtworkValidationMeta): Boolean {
        if (!directory.isDirectory && !directory.mkdirs()) return false
        val payload = buildString {
            append(meta.validatedAtEpochMs)
            append('\n')
            append(meta.etag.orEmpty())
            append('\n')
            append(meta.lastModified.orEmpty())
        }
        return writeAtomically(metaFile, payload.encodeToByteArray())
    }

    private fun writeAtomically(file: File, bytes: ByteArray): Boolean {
        val temp = File.createTempFile("cover-", ".tmp", directory)
        try {
            temp.writeBytes(bytes)
            if (temp.renameTo(file)) return true
            return try {
                Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
                true
            } catch (_: IOException) {
                false
            }
        } finally {
            temp.delete()
        }
    }

    fun usedBytes(): Long = directory.listFiles()?.sumOf { if (it.isFile) it.length() else 0L } ?: 0L

    @Synchronized
    fun trim(limitBytes: Long) {
        val allFiles = directory.listFiles()?.filter { it.isFile }.orEmpty()
        if (limitBytes <= 0L) {
            albumIndex.clear()
            for (file in allFiles) {
                delete(file)
            }
            return
        }

        val existingNames = allFiles.mapTo(HashSet(allFiles.size)) { it.name }
        val remaining = mutableListOf<File>()
        for (file in allFiles) {
            if (file.name.endsWith(META_SUFFIX)) {
                val parentName = file.name.removeSuffix(META_SUFFIX)
                if (parentName !in existingNames) {
                    file.delete()
                    continue
                }
            }
            remaining.add(file)
        }

        var albumCount = remaining.count { it.name.endsWith(ALBUM_SUFFIX) }
        var used = remaining.sumOf { it.length() }
        if (used <= limitBytes && albumCount <= MAX_DISK_ALBUM_ENTRIES) return

        // .meta sidecars follow their parent artwork lifecycle rather than being evicted independently.
        val evictable = remaining
            .filterNot { it.name.endsWith(META_SUFFIX) }
            .sortedBy { it.lastModified() }

        for (file in evictable) {
            val isIndex = file.name.endsWith(ALBUM_SUFFIX)
            if (used <= limitBytes && (!isIndex || albumCount <= MAX_DISK_ALBUM_ENTRIES)) continue
            val length = file.length()
            if (delete(file)) {
                used -= length
                if (isIndex) albumCount--
                if (artworkFilename.matches(file.name.removePrefix(ORIGINAL_PREFIX))) {
                    val meta = metaFileFor(file)
                    if (meta.isFile) {
                        val metaLength = meta.length()
                        if (meta.delete()) {
                            used -= metaLength
                        }
                    }
                }
            }
            if (used <= limitBytes && albumCount <= MAX_DISK_ALBUM_ENTRIES) break
        }
    }

    internal fun fileNameFor(key: CoverArtworkKey): String = fileFor(key).name

    private fun deleteArtworkAndMeta(file: File) {
        delete(file)
        metaFileFor(file).delete()
    }

    private fun delete(file: File): Boolean {
        albumIndex.remove(file.name)
        return file.delete()
    }

    private fun fileFor(key: CoverArtworkKey): File {
        val server = key.serverId.value
        // Album indexes accept bare hashes only. Keep the legacy thumbnail hashes unchanged.
        val identity = "${server.length}:$server:${key.coverArtId}:${key.sizePx ?: "original"}"
        val prefix = if (key.isOriginal) ORIGINAL_PREFIX else ""
        return directory.resolve(prefix + coverArtworkHash(identity))
    }

    private fun metaFileFor(artworkFile: File): File =
        directory.resolve("${artworkFile.name}$META_SUFFIX")

    private fun indexFileFor(album: CoverArtworkAlbumKey): File = directory.resolve("${album.hash}$ALBUM_SUFFIX")

    private fun aliasFileFor(tags: CoverArtworkAlbumKey): File = directory.resolve("${tags.hash}.alias$ALBUM_SUFFIX")

    private fun hasArtwork(file: File): Boolean =
        file.isFile && file.length() in 1L..maxArtworkBytes(file).toLong()

    private fun maxArtworkBytes(file: File): Int = if (file.name.startsWith(ORIGINAL_PREFIX)) {
        CoverArtworkCache.MAX_ORIGINAL_RESPONSE_BYTES
    } else {
        CoverArtworkCache.MAX_RESPONSE_BYTES
    }

    private fun sanitizeMetaHeader(raw: String?): String? {
        if (raw == null) return null
        val cleaned = raw.replace('\r', ' ').replace('\n', ' ').trim()
        if (cleaned.isEmpty()) return null
        return cleaned.take(MAX_META_HEADER_CHARS)
    }

    data class StoredArtwork(
        val bytes: ByteArray,
        val validatedAtEpochMs: Long,
        val etag: String? = null,
        val lastModified: String? = null,
    )

    data class AlbumArtwork(
        val sizePx: Int,
        val bytes: ByteArray,
        val validatedAtEpochMs: Long = 0L,
        val etag: String? = null,
        val lastModified: String? = null,
        val artworkFileName: String? = null,
    )

    private data class AlbumEntry(val sizePx: Int, val artworkFile: String)

    companion object {
        internal const val MAX_MEMORY_ALBUM_ENTRIES = 256
        internal const val MAX_DISK_ALBUM_ENTRIES = 2048
        private const val MAX_ALBUM_ENTRY_BYTES = 75L
        private const val MAX_META_ENTRY_BYTES = 2048L
        private const val MAX_META_HEADER_CHARS = 512
        private const val ORIGINAL_PREFIX = "original-"
        private const val ALBUM_SUFFIX = ".album"
        internal const val META_SUFFIX = ".meta"
        private const val AMBIGUOUS_ALIAS = "!"
        private val artworkFilename = Regex("[0-9a-f]{64}")
    }
}
