package com.amplayer.navidrome.core.network

import com.amplayer.navidrome.core.model.ServerId
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal class CoverArtworkDiskStore(
    internal val directory: File,
    private val maxBytes: () -> Long,
) {
    internal val albumIndex = LinkedHashMap<String, AlbumEntry>(16, 0.75f, true)

    @Synchronized
    fun read(key: CoverArtworkKey): ByteArray? = readEntry(key)?.bytes

    @Synchronized
    fun readEntry(key: CoverArtworkKey): StoredArtwork? =
        readEntryFile(fileFor(key), fallbackServerId = key.serverId.value)

    @Synchronized
    fun readMeta(key: CoverArtworkKey): ArtworkValidationMeta? {
        val file = fileFor(key)
        if (!hasArtwork(file)) return null
        return readMetaRecord(metaFileFor(file))?.validation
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
        val stored = readEntryFile(directory.resolve(entry.artworkFile), fallbackServerId = album.serverId.value) ?: run {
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

    private fun readEntryFile(file: File, fallbackServerId: String? = null): StoredArtwork? {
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
            val existingRecord = readMetaRecord(metaFile)
            val sanitizedFallbackServer = sanitizeMetaHeader(fallbackServerId)
            val meta = if (existingRecord != null) {
                if (existingRecord.serverId == null && sanitizedFallbackServer != null) {
                    try {
                        writeMetaRecord(metaFile, existingRecord.copy(serverId = sanitizedFallbackServer))
                    } catch (_: IOException) {
                        // Keep serving bytes if serverId metadata backfill fails.
                    }
                }
                existingRecord.validation
            } else {
                val legacyValidatedAt = file.lastModified().coerceAtLeast(0L)
                ArtworkValidationMeta(validatedAtEpochMs = legacyValidatedAt).also { fallback ->
                    if (legacyValidatedAt > 0L) {
                        try {
                            writeMetaRecord(metaFile, DiskMetaRecord(fallback, sanitizedFallbackServer))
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
            val record = DiskMetaRecord(
                validation = ArtworkValidationMeta(
                    validatedAtEpochMs = validatedAtEpochMs,
                    etag = sanitizeMetaHeader(etag),
                    lastModified = sanitizeMetaHeader(lastModified),
                ),
                serverId = sanitizeMetaHeader(key.serverId.value),
            )
            try {
                writeMetaRecord(metaFileFor(file), record)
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
    ): Boolean = refreshValidationForFile(
        file = fileFor(key),
        validatedAt = validatedAt,
        etag = etag,
        lastModified = lastModified,
        fallbackServerId = key.serverId.value,
    )

    @Synchronized
    internal fun refreshValidationByFileName(
        artworkFileName: String,
        validatedAt: Long,
        etag: String? = null,
        lastModified: String? = null,
        fallbackServerId: String? = null,
    ): Boolean {
        if (!artworkFilename.matches(artworkFileName)) return false
        return refreshValidationForFile(
            file = directory.resolve(artworkFileName),
            validatedAt = validatedAt,
            etag = etag,
            lastModified = lastModified,
            fallbackServerId = fallbackServerId,
        )
    }

    private fun refreshValidationForFile(
        file: File,
        validatedAt: Long,
        etag: String?,
        lastModified: String?,
        fallbackServerId: String? = null,
    ): Boolean {
        if (!hasArtwork(file)) {
            deleteArtworkAndMeta(file)
            return false
        }
        val metaFile = metaFileFor(file)
        val existing = readMetaRecord(metaFile)
        val resolved = DiskMetaRecord(
            validation = ArtworkValidationMeta(
                validatedAtEpochMs = validatedAt,
                etag = sanitizeMetaHeader(etag) ?: existing?.validation?.etag,
                lastModified = sanitizeMetaHeader(lastModified) ?: existing?.validation?.lastModified,
            ),
            serverId = existing?.serverId ?: sanitizeMetaHeader(fallbackServerId),
        )
        return try {
            writeMetaRecord(metaFile, resolved)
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

    internal fun loadIndex(file: File): AlbumEntry? {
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

    internal fun readMetaRecord(metaFile: File): DiskMetaRecord? {
        if (!metaFile.isFile) return null
        val record = try {
            if (metaFile.length() in 1L..MAX_META_ENTRY_BYTES) {
                val lines = metaFile.readText().split('\n')
                val validatedAt = lines.getOrNull(0)?.trim()?.toLongOrNull()
                if (validatedAt != null && validatedAt > 0L) {
                    DiskMetaRecord(
                        validation = ArtworkValidationMeta(
                            validatedAtEpochMs = validatedAt,
                            etag = sanitizeMetaHeader(lines.getOrNull(1)),
                            lastModified = sanitizeMetaHeader(lines.getOrNull(2)),
                        ),
                        serverId = sanitizeMetaHeader(lines.getOrNull(3)),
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
        if (record == null) metaFile.delete()
        return record
    }

    private fun writeMetaRecord(metaFile: File, record: DiskMetaRecord): Boolean {
        if (!directory.isDirectory && !directory.mkdirs()) return false
        val payload = buildString {
            append(record.validation.validatedAtEpochMs)
            append('\n')
            append(record.validation.etag.orEmpty())
            append('\n')
            append(record.validation.lastModified.orEmpty())
            append('\n')
            append(record.serverId.orEmpty())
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
    fun usageByServer(): Map<ServerId, Long> = computeCoverDiskUsageByServer(this)

    @Synchronized
    fun clearForServer(serverId: ServerId): Long = clearCoverDiskForServer(this, serverId)

    @Synchronized
    fun trim(limitBytes: Long) = trimCoverDisk(this, limitBytes)

    internal fun fileNameFor(key: CoverArtworkKey): String = fileFor(key).name

    private fun deleteArtworkAndMeta(file: File) {
        delete(file)
        metaFileFor(file).delete()
    }

    internal fun delete(file: File): Boolean {
        albumIndex.remove(file.name)
        return file.delete()
    }

    internal fun isArtworkFileName(name: String): Boolean =
        artworkFilename.matches(name.removePrefix(ORIGINAL_PREFIX))

    private fun fileFor(key: CoverArtworkKey): File {
        val server = key.serverId.value
        // Album indexes accept bare hashes only. Keep the legacy thumbnail hashes unchanged.
        val identity = "${server.length}:$server:${key.canonicalCoverArtId}:${key.sizePx ?: "original"}"
        val prefix = if (key.isOriginal) ORIGINAL_PREFIX else ""
        return directory.resolve(prefix + coverArtworkHash(identity))
    }

    internal fun metaFileFor(artworkFile: File): File =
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

    internal data class AlbumEntry(val sizePx: Int, val artworkFile: String)

    companion object {
        internal const val MAX_MEMORY_ALBUM_ENTRIES = 256
        internal const val MAX_DISK_ALBUM_ENTRIES = 2048
        private const val MAX_ALBUM_ENTRY_BYTES = 75L
        private const val MAX_META_ENTRY_BYTES = 2048L
        private const val MAX_META_HEADER_CHARS = 512
        internal const val ORIGINAL_PREFIX = "original-"
        internal const val ALBUM_SUFFIX = ".album"
        internal const val ALIAS_ALBUM_SUFFIX = ".alias.album"
        internal const val META_SUFFIX = ".meta"
        private const val AMBIGUOUS_ALIAS = "!"
        internal val artworkFilename = Regex("[0-9a-f]{64}")
    }
}
