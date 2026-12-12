package com.amplayer.navidrome.core.subsonic

import android.content.ComponentCallbacks2
import com.amplayer.navidrome.core.model.ServerId

/** Stores one encoded payload per entry. Album lookups scan only the small, bounded hot set. */
internal class CoverArtworkMemoryStore {
    private data class EntryKey(val exact: CoverArtworkKey?, val albumOnly: CoverArtworkAlbumKey?)
    private data class Entry(val album: CoverArtworkAlbumKey?, val sizePx: Int, val artwork: EncodedCoverArtwork)

    private val entries = LinkedHashMap<EntryKey, Entry>(16, 0.75f, true)
    private val aliases = LinkedHashMap<CoverArtworkAlbumKey, CoverArtworkAlbumAlias>(16, 0.75f, true)
    private var bytes = 0

    @Synchronized
    fun read(key: CoverArtworkKey): EncodedCoverArtwork? = entries[EntryKey(key, null)]?.artwork

    @Synchronized
    fun readAlbum(album: CoverArtworkAlbumKey, minSizePx: Int): EncodedCoverArtwork? {
        val key = entries.asSequence()
            .filter { it.value.album == album && it.value.sizePx >= minSizePx }
            .maxByOrNull { it.value.sizePx }?.key ?: return null
        return entries[key]?.artwork
    }

    @Synchronized
    fun put(key: CoverArtworkKey, album: CoverArtworkAlbumKey?, artwork: EncodedCoverArtwork) {
        val entryKey = EntryKey(key, null)
        val previous = entries[entryKey]
        if (previous?.artwork === artwork && previous.album != null) return
        val sizePx = key.sizePx ?: 0
        put(entryKey, Entry(album.takeIf { sizePx > 0 }, sizePx, artwork))
    }

    @Synchronized
    fun putAlbum(album: CoverArtworkAlbumKey, sizePx: Int, artwork: EncodedCoverArtwork) {
        val key = EntryKey(null, album)
        if ((entries[key]?.sizePx ?: 0) <= sizePx) put(key, Entry(album, sizePx, artwork))
    }

    private fun put(key: EntryKey, entry: Entry) {
        if (entry.artwork.bytes.size !in 1..MAX_BYTES) {
            // An original refreshed from the network can outgrow the hot cache.
            bytes -= entries.remove(key)?.artwork?.bytes?.size ?: 0
            return
        }
        val hotEntry = entry.copy(artwork = EncodedCoverArtwork(
            entry.artwork.bytes, entry.artwork.mimeType, fromDisk = false, fromMemory = true,
        ))
        bytes += hotEntry.artwork.bytes.size - (entries.put(key, hotEntry)?.artwork?.bytes?.size ?: 0)
        while (entries.size > MAX_ENTRIES || bytes > MAX_BYTES) {
            bytes -= entries.remove(entries.keys.first())!!.artwork.bytes.size
        }
    }

    @Synchronized
    fun aliasFor(tags: CoverArtworkAlbumKey): CoverArtworkAlbumAlias? = aliases[tags]

    @Synchronized
    fun rememberAlias(tags: CoverArtworkAlbumKey, alias: CoverArtworkAlbumAlias) {
        aliases[tags] = mergeAlbumAliases(aliases[tags], alias) ?: alias
        if (aliases.size > MAX_ALIASES) aliases.remove(aliases.keys.first())
    }

    @Synchronized
    fun clearServer(serverId: ServerId) {
        val entryIterator = entries.entries.iterator()
        while (entryIterator.hasNext()) {
            val (key, value) = entryIterator.next()
            val matches = key.exact?.serverId == serverId ||
                key.albumOnly?.serverId == serverId ||
                value.album?.serverId == serverId
            if (matches) {
                bytes = (bytes - value.artwork.bytes.size).coerceAtLeast(0)
                entryIterator.remove()
            }
        }
        val aliasIterator = aliases.entries.iterator()
        while (aliasIterator.hasNext()) {
            val (tags, alias) = aliasIterator.next()
            val matches = tags.serverId == serverId ||
                (alias as? CoverArtworkAlbumAlias.Unique)?.album?.serverId == serverId
            if (matches) {
                aliasIterator.remove()
            }
        }
    }

    @Synchronized
    fun entryCount(): Int = entries.size

    @Synchronized
    fun usedBytes(): Int = bytes

    @Suppress("DEPRECATION")
    @Synchronized
    fun trimMemory(level: Int) {
        when {
            level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> clear()
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> trimToLimitsLocked(
                maxEntries = MAX_ENTRIES / 2,
                maxBytes = MAX_BYTES / 2,
                maxAliases = MAX_ALIASES / 2,
            )
        }
    }

    private fun trimToLimitsLocked(
        maxEntries: Int,
        maxBytes: Int,
        maxAliases: Int,
    ) {
        val entryIterator = entries.entries.iterator()
        while ((entries.size > maxEntries || bytes > maxBytes) && entryIterator.hasNext()) {
            val (_, value) = entryIterator.next()
            bytes = (bytes - value.artwork.bytes.size).coerceAtLeast(0)
            entryIterator.remove()
        }
        val aliasIterator = aliases.entries.iterator()
        while (aliases.size > maxAliases && aliasIterator.hasNext()) {
            aliasIterator.next()
            aliasIterator.remove()
        }
    }

    @Synchronized
    fun clear() {
        entries.clear()
        aliases.clear()
        bytes = 0
    }

    companion object {
        internal const val MAX_ENTRIES = 32
        internal const val MAX_BYTES = 8 * 1024 * 1024
        private const val MAX_ALIASES = 256
    }
}
