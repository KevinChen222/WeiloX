package com.amplayer.navidrome.core.playback.cache

import androidx.media3.common.C
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.AudioQualityTier
import java.net.URI
import java.util.Locale

/**
 * Thread-safe, strictly in-memory prefetch cache scoped to a single next-track key
 * `(serverId, songId, qualityTier)` for adaptive (`HLS` / `DASH`) and DRM plugin streams.
 *
 * Guarantees:
 * - Zero disk I/O (`SimpleCache` and files are never touched).
 * - Hard RAM budget capped at [maxTotalBytes] (default 4 MiB).
 * - Single-track scoping: writing entries for a new track immediately drops any previous track.
 * - Per-entry expiry capped at [maxTtlMs] (default 180s), pruned lazily on read/write.
 * - Supports both full-resource entries and multiple `#EXT-X-BYTERANGE` slices under the same URL.
 */
class InMemoryAdaptivePrefetchCache(
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val maxTotalBytes: Long = DEFAULT_MAX_TOTAL_BYTES,
    private val maxTtlMs: Long = DEFAULT_MAX_TTL_MS,
) {
    data class TrackKey(
        val serverId: ServerId,
        val songId: String,
        val qualityTier: AudioQualityTier,
    )

    data class CachedSegmentEntry(
        val bytes: ByteArray,
        val rangeStart: Long = 0L,
        val isCompleteEntity: Boolean = true,
        val contentType: String? = null,
        val expiresAtMs: Long,
    ) {
        val rangeEndExclusive: Long
            get() = rangeStart + bytes.size.toLong()
    }

    data class PrefetchReadResult(
        val bytes: ByteArray,
        val offset: Int,
        val length: Int,
        val contentType: String? = null,
    ) {
        fun copySlice(): ByteArray = bytes.copyOfRange(offset, offset + length)
    }

    private val lock = Any()
    private var activeTrackKey: TrackKey? = null
    private val entriesByUrl = LinkedHashMap<String, MutableList<CachedSegmentEntry>>()
    private var totalBytes: Long = 0L

    /**
     * Stores [entry] for [trackKey] and [url] if it fits within [maxTotalBytes] and is unexpired.
     * Switching to a different [trackKey] immediately evicts all entries for the previous track.
     *
     * @return `true` if stored, `false` if rejected (empty, expired, invalid range, or over budget).
     */
    fun put(
        trackKey: TrackKey,
        url: String,
        entry: CachedSegmentEntry,
    ): Boolean {
        if (entry.bytes.isEmpty() || entry.rangeStart < 0L) return false
        val normalizedUrl = normalizeUrl(url) ?: return false
        val now = nowMs()
        val cappedExpiry = minOf(entry.expiresAtMs, now + maxTtlMs.coerceAtLeast(1_000L))
        if (cappedExpiry <= now) return false
        val effectiveEntry = if (cappedExpiry == entry.expiresAtMs) {
            entry
        } else {
            entry.copy(expiresAtMs = cappedExpiry)
        }

        synchronized(lock) {
            if (activeTrackKey != trackKey) {
                clearLocked()
                activeTrackKey = trackKey
            } else {
                pruneExpiredLocked(now)
            }

            val existingList = entriesByUrl[normalizedUrl]
            var reclaimedBytes = 0L
            if (existingList != null) {
                if (effectiveEntry.isCompleteEntity) {
                    reclaimedBytes = existingList.sumOf { it.bytes.size.toLong() }
                } else {
                    for (existing in existingList) {
                        if (!existing.isCompleteEntity &&
                            existing.rangeStart == effectiveEntry.rangeStart &&
                            existing.bytes.size == effectiveEntry.bytes.size
                        ) {
                            reclaimedBytes += existing.bytes.size.toLong()
                        }
                    }
                }
            }

            val projectedTotal = totalBytes - reclaimedBytes + effectiveEntry.bytes.size.toLong()
            if (projectedTotal > maxTotalBytes) {
                return false
            }

            val targetList = existingList ?: mutableListOf<CachedSegmentEntry>().also {
                entriesByUrl[normalizedUrl] = it
            }
            if (effectiveEntry.isCompleteEntity) {
                targetList.forEach { totalBytes -= it.bytes.size.toLong() }
                targetList.clear()
            } else {
                val iterator = targetList.iterator()
                while (iterator.hasNext()) {
                    val existing = iterator.next()
                    if (!existing.isCompleteEntity &&
                        existing.rangeStart == effectiveEntry.rangeStart &&
                        existing.bytes.size == effectiveEntry.bytes.size
                    ) {
                        totalBytes -= existing.bytes.size.toLong()
                        iterator.remove()
                    }
                }
            }
            targetList.add(effectiveEntry)
            totalBytes += effectiveEntry.bytes.size.toLong()
            return true
        }
    }

    /**
     * Looks up a cached in-memory byte slice matching `(serverId, songId, uri, position, length)`.
     * Returns `null` on miss, track mismatch, expired entry, or uncovered range.
     */
    fun read(
        serverId: ServerId,
        songId: String,
        uri: String,
        position: Long = 0L,
        length: Long = C.LENGTH_UNSET.toLong(),
        qualityTier: AudioQualityTier? = null,
    ): PrefetchReadResult? {
        if (position < 0L) return null
        if (length != C.LENGTH_UNSET.toLong() && length <= 0L) return null
        val normalizedUrl = normalizeUrl(uri) ?: return null
        val now = nowMs()

        synchronized(lock) {
            val active = activeTrackKey ?: return null
            if (active.serverId != serverId || active.songId != songId) return null
            if (qualityTier != null && active.qualityTier != qualityTier) return null

            val list = entriesByUrl[normalizedUrl] ?: return null
            val iterator = list.iterator()
            var matched: PrefetchReadResult? = null
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (now >= entry.expiresAtMs) {
                    totalBytes -= entry.bytes.size.toLong()
                    iterator.remove()
                    continue
                }
                if (matched == null) {
                    matched = matchSlice(entry, position, length)
                }
            }
            if (list.isEmpty()) {
                entriesByUrl.remove(normalizedUrl)
            }
            if (entriesByUrl.isEmpty()) {
                activeTrackKey = null
                totalBytes = 0L
            }
            return matched
        }
    }

    fun hasEntriesFor(
        serverId: ServerId,
        songId: String,
        qualityTier: AudioQualityTier,
    ): Boolean {
        val now = nowMs()
        synchronized(lock) {
            val active = activeTrackKey ?: return false
            if (active != TrackKey(serverId, songId, qualityTier)) return false
            pruneExpiredLocked(now)
            return entriesByUrl.isNotEmpty()
        }
    }

    fun currentTotalBytes(): Long = synchronized(lock) {
        pruneExpiredLocked(nowMs())
        totalBytes
    }

    fun entryCount(): Int = synchronized(lock) {
        pruneExpiredLocked(nowMs())
        entriesByUrl.values.sumOf { it.size }
    }

    fun remainingBudgetBytes(trackKey: TrackKey): Long = synchronized(lock) {
        val now = nowMs()
        if (activeTrackKey != trackKey) {
            maxTotalBytes
        } else {
            pruneExpiredLocked(now)
            (maxTotalBytes - totalBytes).coerceAtLeast(0L)
        }
    }

    fun invalidateServer(serverId: ServerId? = null) {
        synchronized(lock) {
            if (serverId == null || activeTrackKey?.serverId == serverId) {
                clearLocked()
            }
        }
    }

    fun invalidateSong(serverId: ServerId, songId: String) {
        synchronized(lock) {
            val active = activeTrackKey
            if (active != null && active.serverId == serverId && active.songId == songId) {
                clearLocked()
            }
        }
    }

    fun clear() {
        synchronized(lock) {
            clearLocked()
        }
    }

    private fun clearLocked() {
        entriesByUrl.clear()
        totalBytes = 0L
        activeTrackKey = null
    }

    private fun pruneExpiredLocked(now: Long) {
        val urlIterator = entriesByUrl.entries.iterator()
        while (urlIterator.hasNext()) {
            val entryList = urlIterator.next().value
            val itemIterator = entryList.iterator()
            while (itemIterator.hasNext()) {
                val item = itemIterator.next()
                if (now >= item.expiresAtMs) {
                    totalBytes -= item.bytes.size.toLong()
                    itemIterator.remove()
                }
            }
            if (entryList.isEmpty()) {
                urlIterator.remove()
            }
        }
        if (totalBytes < 0L) totalBytes = 0L
        if (entriesByUrl.isEmpty()) {
            activeTrackKey = null
            totalBytes = 0L
        }
    }

    private fun matchSlice(
        entry: CachedSegmentEntry,
        position: Long,
        length: Long,
    ): PrefetchReadResult? {
        val start = entry.rangeStart
        val end = entry.rangeEndExclusive
        if (position < start || position >= end) return null

        val sliceOffsetLong = position - start
        if (sliceOffsetLong > Int.MAX_VALUE) return null
        val sliceOffset = sliceOffsetLong.toInt()

        return if (length == C.LENGTH_UNSET.toLong()) {
            if (!entry.isCompleteEntity) return null
            val available = (end - position).toInt()
            if (available <= 0) return null
            PrefetchReadResult(
                bytes = entry.bytes,
                offset = sliceOffset,
                length = available,
                contentType = entry.contentType,
            )
        } else {
            val endRequested = position + length
            if (endRequested < position) return null // overflow guard
            if (entry.isCompleteEntity) {
                val available = minOf(length, end - position).toInt()
                if (available <= 0) return null
                PrefetchReadResult(
                    bytes = entry.bytes,
                    offset = sliceOffset,
                    length = available,
                    contentType = entry.contentType,
                )
            } else {
                if (endRequested > end) return null
                PrefetchReadResult(
                    bytes = entry.bytes,
                    offset = sliceOffset,
                    length = length.toInt(),
                    contentType = entry.contentType,
                )
            }
        }
    }

    companion object {
        const val DEFAULT_MAX_TOTAL_BYTES: Long = 4L * 1024L * 1024L // 4 MiB
        const val DEFAULT_MAX_TTL_MS: Long = 180_000L // 180 seconds

        /**
         * Normalizes scheme/host casing, strips URL fragments, and strips default ports (`:80` /
         * `:443`) while preserving raw path and query bytes verbatim (signed URLs are query-exact).
         */
        internal fun normalizeUrl(rawUrl: String): String? {
            val trimmed = rawUrl.trim()
            if (trimmed.isEmpty()) return null
            val withoutFragment = trimmed.substringBefore('#')
            return runCatching {
                val parsed = URI(withoutFragment)
                val scheme = parsed.scheme?.lowercase(Locale.ROOT) ?: return@runCatching withoutFragment
                val host = parsed.host?.lowercase(Locale.ROOT) ?: return@runCatching withoutFragment
                val port = parsed.port
                val portSuffix = when {
                    port <= 0 -> ""
                    scheme == "http" && port == 80 -> ""
                    scheme == "https" && port == 443 -> ""
                    else -> ":$port"
                }
                val rawPath = parsed.rawPath.orEmpty()
                val rawQuery = parsed.rawQuery
                buildString(withoutFragment.length) {
                    append(scheme)
                    append("://")
                    append(host)
                    append(portSuffix)
                    append(rawPath)
                    if (rawQuery != null) {
                        append('?')
                        append(rawQuery)
                    }
                }
            }.getOrDefault(withoutFragment)
        }
    }
}
