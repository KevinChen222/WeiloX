package com.amplayer.navidrome.util

import kotlinx.coroutines.CancellationException

/**
 * Executes [block] and wraps the result in a [Result], always rethrowing
 * [CancellationException] so structured concurrency cancellation is never swallowed.
 */
internal inline fun <T> runCatchingCancellable(block: () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        Result.failure(t)
    }

/**
 * Walks the causal chain starting from `this` and returns the first throwable
 * matching [T], or `null` if none is found. Bounded to guard against cyclic chains.
 */
internal inline fun <reified T : Throwable> Throwable.findCause(): T? {
    var current: Throwable? = this
    var depth = 0
    while (current != null && depth++ < 32) {
        if (current is T) return current
        current = current.cause
    }
    return null
}
