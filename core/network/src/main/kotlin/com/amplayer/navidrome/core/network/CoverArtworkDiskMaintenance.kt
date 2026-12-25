package com.amplayer.navidrome.core.network

import com.amplayer.navidrome.core.model.ServerId
import java.io.File
import java.io.IOException

/**
 * Scans companion `.meta` files and `.album` index files to compute disk usage grouped by
 * owning [ServerId]. Legacy files lacking a recorded `serverId` are excluded until
 * read/backfilled so they are never misattributed to an unrelated source.
 */
internal fun computeCoverDiskUsageByServer(store: CoverArtworkDiskStore): Map<ServerId, Long> {
    val allFiles = store.directory.listFiles()?.filter { it.isFile }.orEmpty()
    if (allFiles.isEmpty()) return emptyMap()

    val artworkOwnerByName = HashMap<String, ServerId>()
    val totals = LinkedHashMap<ServerId, Long>()

    for (file in allFiles) {
        if (!store.isArtworkFileName(file.name)) continue
        val metaFile = store.metaFileFor(file)
        val ownerRaw = store.readMetaRecord(metaFile)?.serverId ?: continue
        val owner = ServerId(ownerRaw)
        artworkOwnerByName[file.name] = owner
        val bytes = file.length() + (if (metaFile.isFile) metaFile.length() else 0L)
        if (bytes > 0L) {
            totals[owner] = (totals[owner] ?: 0L) + bytes
        }
    }

    for (file in allFiles) {
        if (!file.name.endsWith(CoverArtworkDiskStore.ALBUM_SUFFIX) ||
            file.name.endsWith(CoverArtworkDiskStore.ALIAS_ALBUM_SUFFIX)
        ) {
            continue
        }
        val entry = store.loadIndex(file) ?: continue
        val owner = artworkOwnerByName[entry.artworkFile] ?: continue
        val bytes = file.length()
        if (bytes > 0L) {
            totals[owner] = (totals[owner] ?: 0L) + bytes
        }
    }

    return totals.filterValues { it > 0L }
}

/**
 * Removes only cached artwork, companion `.meta`, `.album`, and `.alias.album` files owned by
 * [serverId], leaving all other sources untouched. Returns total freed bytes.
 */
internal fun clearCoverDiskForServer(store: CoverArtworkDiskStore, serverId: ServerId): Long {
    val allFiles = store.directory.listFiles()?.filter { it.isFile }.orEmpty()
    if (allFiles.isEmpty()) return 0L

    val target = serverId.value
    var freedBytes = 0L
    val deletedArtworkNames = HashSet<String>()

    for (file in allFiles) {
        if (!store.isArtworkFileName(file.name)) continue
        val metaFile = store.metaFileFor(file)
        val owner = store.readMetaRecord(metaFile)?.serverId ?: continue
        if (owner != target) continue

        val artworkLen = file.length()
        if (store.delete(file)) {
            freedBytes += artworkLen
            deletedArtworkNames.add(file.name)
        }
        if (metaFile.isFile) {
            val metaLen = metaFile.length()
            if (metaFile.delete()) {
                freedBytes += metaLen
            }
        }
    }

    if (deletedArtworkNames.isEmpty()) return freedBytes

    val deletedAlbumHashes = HashSet<String>()
    for (file in allFiles) {
        if (!file.name.endsWith(CoverArtworkDiskStore.ALBUM_SUFFIX) ||
            file.name.endsWith(CoverArtworkDiskStore.ALIAS_ALBUM_SUFFIX)
        ) {
            continue
        }
        val entry = store.loadIndex(file) ?: continue
        if (entry.artworkFile in deletedArtworkNames) {
            val len = file.length()
            if (store.delete(file)) {
                freedBytes += len
                deletedAlbumHashes.add(file.name.removeSuffix(CoverArtworkDiskStore.ALBUM_SUFFIX))
            }
        }
    }

    if (deletedAlbumHashes.isNotEmpty()) {
        for (file in allFiles) {
            if (!file.name.endsWith(CoverArtworkDiskStore.ALIAS_ALBUM_SUFFIX)) continue
            val targetHash = try {
                if (file.length() in 1L..64L) file.readText() else null
            } catch (_: IOException) {
                null
            }
            if (targetHash != null && targetHash in deletedAlbumHashes) {
                val len = file.length()
                if (store.delete(file)) {
                    freedBytes += len
                }
            }
        }
    }

    return freedBytes
}

internal fun trimCoverDisk(store: CoverArtworkDiskStore, limitBytes: Long) {
    val allFiles = store.directory.listFiles()?.filter { it.isFile }.orEmpty()
    if (limitBytes <= 0L) {
        store.albumIndex.clear()
        for (file in allFiles) {
            store.delete(file)
        }
        return
    }

    val existingNames = allFiles.mapTo(HashSet(allFiles.size)) { it.name }
    val remaining = mutableListOf<File>()
    for (file in allFiles) {
        if (file.name.endsWith(CoverArtworkDiskStore.META_SUFFIX)) {
            val parentName = file.name.removeSuffix(CoverArtworkDiskStore.META_SUFFIX)
            if (parentName !in existingNames) {
                file.delete()
                continue
            }
        }
        remaining.add(file)
    }

    var albumCount = remaining.count { it.name.endsWith(CoverArtworkDiskStore.ALBUM_SUFFIX) }
    var used = remaining.sumOf { it.length() }
    if (used <= limitBytes && albumCount <= CoverArtworkDiskStore.MAX_DISK_ALBUM_ENTRIES) return

    // .meta sidecars follow their parent artwork lifecycle rather than being evicted independently.
    val evictable = remaining
        .filterNot { it.name.endsWith(CoverArtworkDiskStore.META_SUFFIX) }
        .sortedBy { it.lastModified() }

    for (file in evictable) {
        val isIndex = file.name.endsWith(CoverArtworkDiskStore.ALBUM_SUFFIX)
        if (used <= limitBytes && (!isIndex || albumCount <= CoverArtworkDiskStore.MAX_DISK_ALBUM_ENTRIES)) continue
        val length = file.length()
        if (store.delete(file)) {
            used -= length
            if (isIndex) albumCount--
            if (CoverArtworkDiskStore.artworkFilename.matches(file.name.removePrefix(CoverArtworkDiskStore.ORIGINAL_PREFIX))) {
                val meta = store.metaFileFor(file)
                if (meta.isFile) {
                    val metaLength = meta.length()
                    if (meta.delete()) {
                        used -= metaLength
                    }
                }
            }
        }
        if (used <= limitBytes && albumCount <= CoverArtworkDiskStore.MAX_DISK_ALBUM_ENTRIES) break
    }
}
