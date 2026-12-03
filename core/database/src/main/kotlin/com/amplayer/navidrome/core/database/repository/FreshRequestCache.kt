package com.amplayer.navidrome.core.database.repository

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Bounded success cache. A cancelled owner keeps its slot until it has unwound. */
internal class FreshRequestCache<K, V>(
    private val ttlMsProvider: () -> Long,
    private val maxEntries: Int = 64,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    constructor(
        ttlMs: Long,
        maxEntries: Int = 64,
        clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
    ) : this(
        ttlMsProvider = { ttlMs },
        maxEntries = maxEntries,
        clockMs = clockMs,
    )

    private data class Cached<V>(val value: V, val atMs: Long)
    private class Flight<V> {
        val result = CompletableDeferred<Result<V>?>()
        var invalidated = false
    }

    private val lock = Any()
    private val successes = LinkedHashMap<K, Cached<V>>(16, 0.75f, true)
    private val flights = mutableMapOf<K, Flight<V>>()

    fun peek(key: K): V? = synchronized(lock) {
        val ttl = ttlMsProvider()
        if (ttl <= 0L) return@synchronized null
        successes[key]?.takeIf { clockMs() - it.atMs in 0 until ttl }?.value
    }

    suspend fun load(key: K, force: Boolean = false, request: suspend () -> V): V =
        loadChecked(key, force) { request() }

    suspend fun loadChecked(key: K, force: Boolean = false, request: suspend (isCurrent: () -> Boolean) -> V): V {
        while (true) {
            currentCoroutineContext().ensureActive()
            val (flight, owner) = synchronized(lock) {
                flights[key]?.let { return@synchronized it to false }
                val ttl = ttlMsProvider()
                if (!force && ttl > 0L) {
                    successes[key]?.let { cached ->
                        if (clockMs() - cached.atMs in 0 until ttl) return cached.value
                    }
                }
                Flight<V>().also { flights[key] = it } to true
            }
            if (!owner) {
                val result = flight.result.await()
                if (result != null) return result.getOrThrow()
                continue
            }

            var result: Result<V>? = null
            try {
                val value = request { synchronized(lock) { !flight.invalidated } }
                currentCoroutineContext().ensureActive()
                result = Result.success(value)
                return value
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                result = Result.failure(e)
                throw e
            } finally {
                synchronized(lock) {
                    result?.takeIf { it.isSuccess && !flight.invalidated }?.let {
                        if (ttlMsProvider() > 0L) {
                            successes[key] = Cached(it.getOrThrow(), clockMs())
                            if (successes.size > maxEntries) successes.remove(successes.keys.first())
                        }
                    }
                    flights.remove(key)
                    flight.result.complete(if (flight.invalidated) null else result)
                }
            }
        }
    }

    /** Rejects snapshots that started before a queue drain while retaining the slot until cleanup. */
    fun invalidateInFlight(key: K) = synchronized(lock) {
        flights[key]?.let { flight ->
            successes.remove(key)
            flight.invalidated = true
        }
    }

    fun invalidate(matches: (K) -> Boolean) = synchronized(lock) {
        successes.keys.removeAll(matches)
        flights.forEach { (key, flight) -> if (matches(key)) flight.invalidated = true }
    }

    fun invalidateAll() = synchronized(lock) {
        successes.clear()
        flights.values.forEach { it.invalidated = true }
    }
}
