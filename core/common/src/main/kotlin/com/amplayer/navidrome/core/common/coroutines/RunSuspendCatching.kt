package com.amplayer.navidrome.core.common.coroutines

import kotlinx.coroutines.CancellationException

/**
 * Executes [block] and encapsulates its outcome in a [Result], rethrowing [CancellationException]
 * so structured coroutine cancellation is never swallowed.
 */
inline fun <R> runSuspendCatching(block: () -> R): Result<R> = try {
    Result.success(block())
} catch (ce: CancellationException) {
    throw ce
} catch (t: Throwable) {
    Result.failure(t)
}
