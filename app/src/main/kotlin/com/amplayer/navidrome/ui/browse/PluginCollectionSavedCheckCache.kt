package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.PluginCollectionType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred

internal data class SavedCheckKey(
    val serverId: ServerId,
    val authRevision: Long,
    val type: PluginCollectionType,
    val entityId: String,
)

/**
 * Bounded in-memory TTL + single-flight deduplication cache for plugin `checkCollectionSaved` /
 * `checkPodcastSubscribed` probes, scoped by `(serverId, authRevision, type, entityId)`.
 */
internal class PluginCollectionSavedCheckCache(
    private val maxEntries: Int = 128,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private data class SavedCheckEntry(
        val saved: Boolean,
        val checkedAtMs: Long,
    )

    private val lock = Any()
    private val entries = LinkedHashMap<SavedCheckKey, SavedCheckEntry>(64, 0.75f, true)
    private val inFlight = mutableMapOf<SavedCheckKey, CompletableDeferred<Boolean?>>()

    fun getFresh(key: SavedCheckKey, ttlMs: Long): Boolean? = synchronized(lock) {
        getFreshLocked(key, ttlMs)
    }

    suspend fun checkOrJoin(
        key: SavedCheckKey,
        ttlMs: Long,
        fetcher: suspend () -> Boolean?,
    ): Boolean? {
        val (freshValue, existingFlight, ownDeferred) = synchronized(lock) {
            val fresh = getFreshLocked(key, ttlMs)
            if (fresh != null) {
                Triple(fresh, null, null)
            } else {
                val active = inFlight[key]
                if (active != null && active.isActive) {
                    Triple(null, active, null)
                } else {
                    val created = CompletableDeferred<Boolean?>()
                    inFlight[key] = created
                    Triple(null, null, created)
                }
            }
        }
        if (freshValue != null) return freshValue
        if (existingFlight != null) return existingFlight.await()

        val deferred = ownDeferred!!
        return try {
            val result = fetcher()
            synchronized(lock) {
                if (inFlight[key] === deferred) {
                    inFlight.remove(key)
                    if (result != null && ttlMs > 0L) {
                        entries[key] = SavedCheckEntry(saved = result, checkedAtMs = clockMs())
                        if (entries.size > maxEntries) {
                            entries.remove(entries.keys.first())
                        }
                    }
                }
            }
            deferred.complete(result)
            result
        } catch (c: CancellationException) {
            synchronized(lock) {
                if (inFlight[key] === deferred) {
                    inFlight.remove(key)
                }
            }
            deferred.cancel(c)
            throw c
        } catch (t: Throwable) {
            synchronized(lock) {
                if (inFlight[key] === deferred) {
                    inFlight.remove(key)
                }
            }
            deferred.complete(null)
            throw t
        }
    }

    fun invalidate(serverId: ServerId, type: PluginCollectionType, entityId: String) {
        synchronized(lock) {
            val entryIter = entries.keys.iterator()
            while (entryIter.hasNext()) {
                val key = entryIter.next()
                if (key.serverId == serverId && key.type == type && key.entityId == entityId) {
                    entryIter.remove()
                }
            }
            val flightIter = inFlight.keys.iterator()
            while (flightIter.hasNext()) {
                val key = flightIter.next()
                if (key.serverId == serverId && key.type == type && key.entityId == entityId) {
                    flightIter.remove()
                }
            }
        }
    }

    fun clear() {
        synchronized(lock) {
            entries.clear()
            inFlight.clear()
        }
    }

    private fun getFreshLocked(key: SavedCheckKey, ttlMs: Long): Boolean? {
        if (ttlMs <= 0L) return null
        val entry = entries[key] ?: return null
        val ageMs = clockMs() - entry.checkedAtMs
        return if (ageMs in 0L until ttlMs) {
            entry.saved
        } else {
            entries.remove(key)
            null
        }
    }
}
