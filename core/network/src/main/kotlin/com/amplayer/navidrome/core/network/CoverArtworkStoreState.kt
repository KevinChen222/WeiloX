package com.amplayer.navidrome.core.network

import com.amplayer.navidrome.core.model.ServerId
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class CoverLoadPolicy(
    val readDisk: Boolean,
    val writeDisk: Boolean,
    val allowNetwork: Boolean,
    val readMemory: Boolean,
    val writeMemory: Boolean,
    val generation: Long,
)

internal data class CoverCachedHit(
    val artwork: EncodedCoverArtwork,
    val targetKey: CoverArtworkKey,
    val fetchCoverArtId: String,
    val writeAlbum: CoverArtworkAlbumKey?,
    val refreshAlbum: CoverArtworkAlbumKey?,
    val explicitTags: CoverArtworkAlbumKey?,
    val meta: ArtworkValidationMeta,
    val backingFileName: String? = null,
)

internal data class CoverAlbumFlightKey(val album: CoverArtworkAlbumKey, val policy: CoverLoadPolicy)

internal data class CoverFlightKey(
    val key: CoverArtworkKey,
    val policy: CoverLoadPolicy,
    val group: CoverAlbumFlightKey?,
    val inferredAlbum: CoverArtworkAlbumKey?,
)

/**
 * Coordinates synchronized memory + disk + validation-metadata state for [CoverArtworkCache].
 */
internal class CoverArtworkStoreState(
    private val disk: CoverArtworkDiskStore?,
) {
    private data class AlbumValidationMeta(
        val sizePx: Int,
        val meta: ArtworkValidationMeta,
        val backingFileName: String? = null,
    )

    private val storageLock = Any()
    private val memory = CoverArtworkMemoryStore()
    private val exactMeta = LinkedHashMap<CoverArtworkKey, ArtworkValidationMeta>(32, 0.75f, true)
    private val albumMeta = LinkedHashMap<CoverArtworkAlbumKey, AlbumValidationMeta>(32, 0.75f, true)

    @Volatile
    var storageGeneration: Long = 0L
        private set

    suspend fun resolveAlias(tags: CoverArtworkAlbumKey, policy: CoverLoadPolicy): CoverArtworkAlbumAlias? {
        if (!policy.readDisk || disk == null) return memory.aliasFor(tags)
        return withContext(Dispatchers.IO) {
            synchronized(storageLock) {
                val known = memory.aliasFor(tags)
                val alias = mergeAlbumAliases(known, disk.readAlias(tags))
                if (alias != null && alias != known && policy.writeMemory && policy.generation == storageGeneration) {
                    memory.rememberAlias(tags, alias)
                }
                alias
            }
        }
    }

    fun readCached(
        request: CoverFlightKey,
        explicitTags: CoverArtworkAlbumKey?,
        fetchCoverArtId: String,
    ): CoverCachedHit? {
        val key = request.key
        val policy = request.policy
        val primary = request.group?.album
        val album = request.inferredAlbum ?: primary
        readExactMemory(key, primary, explicitTags, policy, fetchCoverArtId)?.let { return it }
        val sizePx = key.sizePx ?: return readExactDisk(key, album = null, explicitTags = null, policy = policy, fetchCoverArtId = fetchCoverArtId)
        if (policy.readMemory && album != null) {
            val hit = synchronized(storageLock) {
                val artwork = memory.readAlbum(album, sizePx) ?: return@synchronized null
                val metaEntry = albumMeta[album]?.takeIf { it.sizePx >= sizePx }
                val meta = metaEntry?.meta ?: ArtworkValidationMeta(0L)
                CoverCachedHit(
                    artwork = artwork,
                    targetKey = key,
                    fetchCoverArtId = fetchCoverArtId,
                    writeAlbum = primary,
                    refreshAlbum = album,
                    explicitTags = explicitTags,
                    meta = meta,
                    backingFileName = metaEntry?.backingFileName,
                )
            }
            if (hit != null) {
                if (explicitTags != null) rememberAlbum(album, explicitTags, policy.copy(writeDisk = false))
                return hit
            }
        }
        if (!policy.readDisk) return null
        readExactDisk(key, primary, explicitTags, policy, fetchCoverArtId)?.let { return it }
        if (album == null) return null
        val diskHit = disk?.readAlbumEntry(album, sizePx) ?: return null
        val artwork = EncodedCoverArtwork(diskHit.bytes, null, fromDisk = true)
        val meta = ArtworkValidationMeta(
            validatedAtEpochMs = diskHit.validatedAtEpochMs,
            etag = diskHit.etag,
            lastModified = diskHit.lastModified,
        )
        rememberAlbum(
            album = album,
            explicitTags = explicitTags,
            policy = policy,
            sizePx = diskHit.sizePx,
            artwork = artwork,
            meta = meta,
            backingFileName = diskHit.artworkFileName,
        )
        return CoverCachedHit(
            artwork = artwork,
            targetKey = key,
            fetchCoverArtId = fetchCoverArtId,
            writeAlbum = primary,
            refreshAlbum = album,
            explicitTags = explicitTags,
            meta = meta,
            backingFileName = diskHit.artworkFileName,
        )
    }

    fun readExactMemory(
        key: CoverArtworkKey,
        album: CoverArtworkAlbumKey?,
        explicitTags: CoverArtworkAlbumKey?,
        policy: CoverLoadPolicy,
        fetchCoverArtId: String,
    ): CoverCachedHit? {
        if (!policy.readMemory) return null
        val pair = synchronized(storageLock) {
            val artwork = memory.read(key) ?: return@synchronized null
            val meta = exactMeta[key]
                ?: (if (policy.readDisk) disk?.readMeta(key) else null)
                ?: ArtworkValidationMeta(0L)
            artwork to meta
        } ?: return null
        val (artwork, meta) = pair
        if (album != null) {
            rememberExact(key, album, explicitTags, policy.copy(writeDisk = false), artwork, meta, writePayload = false)
        }
        return CoverCachedHit(
            artwork = artwork,
            targetKey = key,
            fetchCoverArtId = fetchCoverArtId,
            writeAlbum = album,
            refreshAlbum = album,
            explicitTags = explicitTags,
            meta = meta,
            backingFileName = disk?.fileNameFor(key),
        )
    }

    fun readExactDisk(
        key: CoverArtworkKey,
        album: CoverArtworkAlbumKey?,
        explicitTags: CoverArtworkAlbumKey?,
        policy: CoverLoadPolicy,
        fetchCoverArtId: String,
    ): CoverCachedHit? {
        if (!policy.readDisk) return null
        val stored = disk?.readEntry(key) ?: return null
        val artwork = EncodedCoverArtwork(stored.bytes, null, fromDisk = true)
        val meta = ArtworkValidationMeta(
            validatedAtEpochMs = stored.validatedAtEpochMs,
            etag = stored.etag,
            lastModified = stored.lastModified,
        )
        rememberExact(
            key = key,
            album = album,
            explicitTags = explicitTags,
            policy = policy,
            artwork = artwork,
            meta = meta,
            writePayload = false,
        )
        return CoverCachedHit(
            artwork = artwork,
            targetKey = key,
            fetchCoverArtId = fetchCoverArtId,
            writeAlbum = album,
            refreshAlbum = album,
            explicitTags = explicitTags,
            meta = meta,
            backingFileName = disk.fileNameFor(key),
        )
    }

    fun rememberExact(
        key: CoverArtworkKey,
        album: CoverArtworkAlbumKey?,
        explicitTags: CoverArtworkAlbumKey?,
        policy: CoverLoadPolicy,
        artwork: EncodedCoverArtwork,
        meta: ArtworkValidationMeta,
        writePayload: Boolean,
    ) {
        if (!policy.writeMemory && !policy.writeDisk) return
        synchronized(storageLock) {
            if (policy.generation != storageGeneration) return
            if (policy.writeMemory) {
                memory.put(key, album, artwork)
                putExactMetaLocked(key, meta)
                val sizePx = key.sizePx
                if (sizePx != null && album != null) {
                    putAlbumMetaLocked(
                        album = album,
                        sizePx = sizePx,
                        meta = meta,
                        backingFileName = disk?.fileNameFor(key),
                        replaceSameSize = writePayload,
                    )
                }
            }
            if (policy.writeDisk) {
                try {
                    if (writePayload) {
                        disk?.write(
                            key = key,
                            bytes = artwork.bytes,
                            album = album,
                            validatedAtEpochMs = meta.validatedAtEpochMs,
                            etag = meta.etag,
                            lastModified = meta.lastModified,
                            replaceSameSizeAlbum = true,
                        )
                    } else if (album != null) {
                        disk?.remember(key, album)
                    }
                } catch (_: IOException) {
                    // A full or unavailable cache volume does not invalidate a successful download.
                }
            }
            if (album != null) rememberAlias(album, explicitTags, policy)
        }
    }

    fun applyNotModified(
        hit: CoverCachedHit,
        policy: CoverLoadPolicy,
        updatedMeta: ArtworkValidationMeta,
    ) {
        val key = hit.targetKey
        val sizePx = key.sizePx
        synchronized(storageLock) {
            if (policy.generation != storageGeneration) return
            if (policy.writeMemory) {
                putExactMetaLocked(key, updatedMeta)
                if (sizePx != null && hit.refreshAlbum != null) {
                    refreshAlbumMetaLocked(hit.refreshAlbum, sizePx, updatedMeta, hit.backingFileName)
                }
            }
            if (policy.writeDisk) {
                try {
                    val refreshedExact = disk?.refreshValidation(
                        key = key,
                        validatedAt = updatedMeta.validatedAtEpochMs,
                        etag = updatedMeta.etag,
                        lastModified = updatedMeta.lastModified,
                    ) ?: false
                    if (!refreshedExact && hit.backingFileName != null) {
                        disk?.refreshValidationByFileName(
                            artworkFileName = hit.backingFileName,
                            validatedAt = updatedMeta.validatedAtEpochMs,
                            etag = updatedMeta.etag,
                            lastModified = updatedMeta.lastModified,
                            fallbackServerId = key.serverId.value,
                        )
                    }
                } catch (_: IOException) {
                    // Metadata refresh failure leaves existing cached bytes intact.
                }
            }
        }
    }

    fun applyRevalidatedSuccess(
        hit: CoverCachedHit,
        policy: CoverLoadPolicy,
        artwork: EncodedCoverArtwork,
        updatedMeta: ArtworkValidationMeta,
    ): Boolean {
        val key = hit.targetKey
        val sizePx = key.sizePx
        synchronized(storageLock) {
            if (policy.generation != storageGeneration) return false
            if (policy.writeMemory) {
                memory.put(key, hit.writeAlbum, artwork)
                putExactMetaLocked(key, updatedMeta)
                if (sizePx != null && hit.writeAlbum != null) {
                    memory.putAlbum(hit.writeAlbum, sizePx, artwork)
                    putAlbumMetaLocked(
                        album = hit.writeAlbum,
                        sizePx = sizePx,
                        meta = updatedMeta,
                        backingFileName = disk?.fileNameFor(key),
                        replaceSameSize = true,
                    )
                }
            }
            if (policy.writeDisk) {
                try {
                    disk?.write(
                        key = key,
                        bytes = artwork.bytes,
                        album = hit.writeAlbum,
                        validatedAtEpochMs = updatedMeta.validatedAtEpochMs,
                        etag = updatedMeta.etag,
                        lastModified = updatedMeta.lastModified,
                        replaceSameSizeAlbum = true,
                    )
                } catch (_: IOException) {
                    // Keep existing cached bytes if disk volume cannot accept the replacement.
                }
            }
            if (hit.writeAlbum != null) rememberAlias(hit.writeAlbum, hit.explicitTags, policy)
            return true
        }
    }

    fun diskUsedBytes(): Long = disk?.usedBytes() ?: 0L

    fun getUsageByServer(): Map<ServerId, Long> = synchronized(storageLock) {
        disk?.usageByServer().orEmpty()
    }

    fun clearForServer(serverId: ServerId): Long = synchronized(storageLock) {
        storageGeneration++
        memory.clearServer(serverId)
        exactMeta.keys.removeIf { it.serverId == serverId }
        albumMeta.keys.removeIf { it.serverId == serverId }
        disk?.clearForServer(serverId) ?: 0L
    }

    fun trimDisk(quotaMb: Int) {
        disk?.trim(CoverArtworkStorage.remoteQuotaBytes(quotaMb))
    }

    fun clearDisk() = synchronized(storageLock) {
        storageGeneration++
        memory.clear()
        exactMeta.clear()
        albumMeta.clear()
        disk?.trim(0L)
    }

    fun trimMemory(level: Int) = synchronized(storageLock) {
        memory.trimMemory(level)
    }

    fun memoryEntryCountForTest(): Int = synchronized(storageLock) { memory.entryCount() }

    fun memoryBytesForTest(): Int = synchronized(storageLock) { memory.usedBytes() }

    private fun rememberAlbum(
        album: CoverArtworkAlbumKey,
        explicitTags: CoverArtworkAlbumKey?,
        policy: CoverLoadPolicy,
        sizePx: Int = 0,
        artwork: EncodedCoverArtwork? = null,
        meta: ArtworkValidationMeta? = null,
        backingFileName: String? = null,
    ) {
        if (!policy.writeMemory && !policy.writeDisk) return
        synchronized(storageLock) {
            if (policy.generation != storageGeneration) return
            if (policy.writeMemory && artwork != null) {
                memory.putAlbum(album, sizePx, artwork)
                if (meta != null) {
                    putAlbumMetaLocked(
                        album = album,
                        sizePx = sizePx,
                        meta = meta,
                        backingFileName = backingFileName,
                        replaceSameSize = false,
                    )
                }
            }
            rememberAlias(album, explicitTags, policy)
        }
    }

    private fun rememberAlias(album: CoverArtworkAlbumKey, explicitTags: CoverArtworkAlbumKey?, policy: CoverLoadPolicy) {
        if (explicitTags == null) return
        if (policy.writeMemory) memory.rememberAlias(explicitTags, CoverArtworkAlbumAlias.Unique(album))
        if (policy.writeDisk) disk?.rememberAlias(explicitTags, album)
    }

    private fun putExactMetaLocked(key: CoverArtworkKey, meta: ArtworkValidationMeta) {
        exactMeta[key] = meta
        if (exactMeta.size > MAX_META_ENTRIES) exactMeta.remove(exactMeta.keys.first())
    }

    private fun putAlbumMetaLocked(
        album: CoverArtworkAlbumKey,
        sizePx: Int,
        meta: ArtworkValidationMeta,
        backingFileName: String?,
        replaceSameSize: Boolean,
    ) {
        val previous = albumMeta[album]
        if (previous != null) {
            if (previous.sizePx > sizePx) return
            if (!replaceSameSize && previous.sizePx == sizePx && previous.meta.validatedAtEpochMs > 0L) return
        }
        albumMeta[album] = AlbumValidationMeta(sizePx, meta, backingFileName)
        if (albumMeta.size > MAX_META_ENTRIES) albumMeta.remove(albumMeta.keys.first())
    }

    private fun refreshAlbumMetaLocked(
        album: CoverArtworkAlbumKey,
        minSizePx: Int,
        meta: ArtworkValidationMeta,
        backingFileName: String?,
    ) {
        val previous = albumMeta[album]
        val effectiveSize = maxOf(previous?.sizePx ?: 0, minSizePx)
        albumMeta[album] = AlbumValidationMeta(
            sizePx = effectiveSize,
            meta = meta,
            backingFileName = backingFileName ?: previous?.backingFileName,
        )
        if (albumMeta.size > MAX_META_ENTRIES) albumMeta.remove(albumMeta.keys.first())
    }

    private companion object {
        const val MAX_META_ENTRIES = 256
    }
}
