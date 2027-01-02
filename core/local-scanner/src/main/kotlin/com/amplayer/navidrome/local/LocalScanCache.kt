package com.amplayer.navidrome.local

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive

internal const val LOCAL_SCAN_PARALLELISM = 4

/** A fixed number of workers pull tasks on demand and write results in discovery order. */
internal class LocalScanWorkers(
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(LOCAL_SCAN_PARALLELISM),
) {
    suspend fun forEachIndex(size: Int, work: suspend (Int) -> Unit) = coroutineScope {
        if (size <= 0) return@coroutineScope
        val nextIndex = AtomicInteger()
        List(minOf(size, LOCAL_SCAN_PARALLELISM)) {
            async(dispatcher) {
                while (true) {
                    ensureActive()
                    val index = nextIndex.getAndIncrement()
                    if (index >= size) break
                    work(index)
                }
            }
        }.awaitAll()
    }
}

/**
 * Owned by one serialized scanner.
 *
 * Isolates unknown/zero-stamp inputs per file: valid-stamp entries remain cached and reusable
 * across rescans while only individual zero-stamp or changed files are re-read.
 */
internal class LocalScanCache<S : Any, V : Any> {
    internal data class Input<S>(val key: String, val stamp: S?)
    internal data class Batch<V>(
        val values: List<V?>,
        val reusable: Boolean,
        val parsedCount: Int = 0,
        val skippedCount: Int = 0,
        val removedCount: Int = 0,
        val parsedIndices: Set<Int> = emptySet(),
        val hasUnknownStamps: Boolean = false,
    )
    private data class Entry<S, V>(val stamp: S, val value: V)

    private var entries: Map<String, Entry<S, V>> = emptyMap()

    /** Seeds the in-memory cache from a persisted Room index snapshot (cold-start hydration). */
    fun hydrate(initial: Map<String, Pair<S, V>>) {
        entries = initial.mapValues { (_, pair) -> Entry(pair.first, pair.second) }
    }

    suspend fun refresh(
        inputs: List<Input<S>>,
        workers: LocalScanWorkers,
        bypassCache: Boolean = false,
        load: suspend (Int) -> V?,
    ): Batch<V> {
        val values = MutableList<V?>(inputs.size) { null }
        val misses = ArrayList<Int>()
        val previousKeys = entries.keys
        val currentKeys = HashSet<String>(inputs.size)
        var skippedCount = 0
        var hasUnknownStamps = false

        for ((index, input) in inputs.withIndex()) {
            currentKeys += input.key
            if (input.stamp == null) hasUnknownStamps = true
            val cached = if (bypassCache) null else entries[input.key]
            if (cached != null && input.stamp != null && cached.stamp == input.stamp) {
                values[index] = cached.value
                skippedCount++
            } else {
                misses += index
            }
        }

        workers.forEachIndex(misses.size) { missingIndex ->
            val index = misses[missingIndex]
            values[index] = load(index)
        }

        val removedCount = previousKeys.count { it !in currentKeys }

        // Commit after the workers finish. Cancelled scans cannot leave a partial cache behind.
        if (bypassCache || misses.isNotEmpty() || entries.size != inputs.size || removedCount > 0) {
            entries = buildMap(inputs.size) {
                for ((index, input) in inputs.withIndex()) {
                    val stamp = input.stamp ?: continue
                    val value = values[index] ?: continue
                    put(input.key, Entry(stamp, value))
                }
            }
        }
        val hasNullValues = values.any { it == null }
        return Batch(
            values = values,
            reusable = !hasUnknownStamps && !hasNullValues,
            parsedCount = misses.size,
            skippedCount = skippedCount,
            removedCount = removedCount,
            parsedIndices = misses.toHashSet(),
            hasUnknownStamps = hasUnknownStamps,
        )
    }
}

/** Zero timestamps or sizes from SAF may indicate unavailable metadata. */
internal data class LocalFileStamp(val sizeBytes: Long, val lastModifiedMs: Long) {
    fun takeIfKnown(): LocalFileStamp? = takeIf { sizeBytes > 0 && lastModifiedMs > 0 }
}
