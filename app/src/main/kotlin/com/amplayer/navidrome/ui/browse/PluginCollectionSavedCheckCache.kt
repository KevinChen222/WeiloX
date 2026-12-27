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
    private val failureCooldownMs: Long = DEFAULT_FAILURE_COOLDOWN_MS,
) {
    private data class SavedCheckEntry(
        val saved: Boolean,
        val checkedAtMs: Long,
    )

    private sealed interface LookupOutcome {
        data class Fresh(val saved: Boolean) : LookupOutcome
        data object FailureCooldown : LookupOutcome
        data class Join(val deferred: CompletableDeferred<Boolean?>) : LookupOutcome
        data class Start(val deferred: CompletableDeferred<Boolean?>) : LookupOutcome
    }

    private val lock = Any()
    private val entries = LinkedHashMap<SavedCheckKey, SavedCheckEntry>(64, 0.75f, true)
    private val failedAtMs = LinkedHashMap<SavedCheckKey, Long>(64, 0.75f, true)
    private val inFlight = mutableMapOf<SavedCheckKey, CompletableDeferred<Boolean?>>()

    fun getFresh(key: SavedCheckKey, ttlMs: Long): Boolean? = synchronized(lock) {
        getFreshLocked(key, ttlMs)
    }

    suspend fun checkOrJoin(
        key: SavedCheckKey,
        ttlMs: Long,
        fetcher: suspend () -> Boolean?,
    ): Boolean? {
        val outcome = synchronized(lock) {
            val fresh = getFreshLocked(key, ttlMs)
            when {
                fresh != null -> LookupOutcome.Fresh(fresh)
                isFailureCoolingDownLocked(key, ttlMs) -> LookupOutcome.FailureCooldown
                else -> {
                    val active = inFlight[key]
                    if (active != null && active.isActive) {
                        LookupOutcome.Join(active)
                    } else {
                        val created = CompletableDeferred<Boolean?>()
                        inFlight[key] = created
                        LookupOutcome.Start(created)
                    }
                }
            }
        }
        val deferred = when (outcome) {
            is LookupOutcome.Fresh -> return outcome.saved
            LookupOutcome.FailureCooldown -> return null
            is LookupOutcome.Join -> return outcome.deferred.await()
            is LookupOutcome.Start -> outcome.deferred
        }

        return try {
            val result = fetcher()
            synchronized(lock) {
                if (inFlight[key] === deferred) {
                    inFlight.remove(key)
                    if (result != null && ttlMs > 0L) {
                        failedAtMs.remove(key)
                        entries[key] = SavedCheckEntry(saved = result, checkedAtMs = clockMs())
                        if (entries.size > maxEntries) {
                            entries.remove(entries.keys.first())
                        }
                    } else if (result == null && ttlMs > 0L && failureCooldownMs > 0L) {
                        recordFailureLocked(key)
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
                    if (ttlMs > 0L && failureCooldownMs > 0L) {
                        recordFailureLocked(key)
                    }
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
            val failIter = failedAtMs.keys.iterator()
            while (failIter.hasNext()) {
                val key = failIter.next()
                if (key.serverId == serverId && key.type == type && key.entityId == entityId) {
                    failIter.remove()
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

    fun invalidateByServer(serverId: ServerId) {
        synchronized(lock) {
            entries.keys.removeAll { it.serverId == serverId }
            failedAtMs.keys.removeAll { it.serverId == serverId }
            inFlight.keys.removeAll { it.serverId == serverId }
        }
    }

    fun clear() {
        synchronized(lock) {
            entries.clear()
            failedAtMs.clear()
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

    private fun isFailureCoolingDownLocked(key: SavedCheckKey, ttlMs: Long): Boolean {
        val effectiveTtlMs = minOf(ttlMs, failureCooldownMs)
        if (effectiveTtlMs <= 0L) return false
        val failedAt = failedAtMs[key] ?: return false
        val ageMs = clockMs() - failedAt
        return if (ageMs in 0L until effectiveTtlMs) {
            true
        } else {
            failedAtMs.remove(key)
            false
        }
    }

    private fun recordFailureLocked(key: SavedCheckKey) {
        failedAtMs[key] = clockMs()
        if (failedAtMs.size > maxEntries) {
            failedAtMs.remove(failedAtMs.keys.first())
        }
    }

    companion object {
        const val DEFAULT_FAILURE_COOLDOWN_MS = 20_000L
    }
}
