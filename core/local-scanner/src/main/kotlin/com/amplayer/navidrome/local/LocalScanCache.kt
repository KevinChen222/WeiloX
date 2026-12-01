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

/** Owned by one serialized scanner. A null stamp or load result is retried on the next scan. */
internal class LocalScanCache<S : Any, V : Any> {
    internal data class Input<S>(val key: String, val stamp: S?)
    internal data class Batch<V>(val values: List<V?>, val reusable: Boolean)
    private data class Entry<S, V>(val stamp: S, val value: V)

    private var entries: Map<String, Entry<S, V>> = emptyMap()

    suspend fun refresh(
        inputs: List<Input<S>>,
        workers: LocalScanWorkers,
        load: suspend (Int) -> V?,
    ): Batch<V> {
        val values = MutableList<V?>(inputs.size) { null }
        val misses = ArrayList<Int>()
        for ((index, input) in inputs.withIndex()) {
            val cached = entries[input.key]
            if (cached != null && cached.stamp == input.stamp) {
                values[index] = cached.value
            } else {
                misses += index
            }
        }

        workers.forEachIndex(misses.size) { missingIndex ->
            val index = misses[missingIndex]
            values[index] = load(index)
        }

        // Commit after the workers finish. Cancelled scans cannot leave a partial cache behind.
        if (misses.isNotEmpty() || entries.size != inputs.size) {
            entries = buildMap(inputs.size) {
                for ((index, input) in inputs.withIndex()) {
                    val stamp = input.stamp ?: continue
                    val value = values[index] ?: continue
                    put(input.key, Entry(stamp, value))
                }
            }
        }
        return Batch(values, reusable = entries.size == inputs.size)
    }
}

/** Zero timestamps or sizes from SAF may indicate unavailable metadata. */
internal data class LocalFileStamp(val sizeBytes: Long, val lastModifiedMs: Long) {
    fun takeIfKnown(): LocalFileStamp? = takeIf { sizeBytes > 0 && lastModifiedMs > 0 }
}
