package com.amplayer.navidrome.core.pluginruntime.diagnostics

import com.amplayer.navidrome.core.source.PluginDiagnosticLogEntry
import com.amplayer.navidrome.core.source.PluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginDiagnosticRedactor
import com.amplayer.navidrome.core.source.PluginDiagnosticTap
import com.amplayer.navidrome.core.source.PluginDiagnosticTapHandle
import com.amplayer.navidrome.core.source.PluginLogCategory
import com.amplayer.navidrome.core.source.PluginLogLevel
import com.amplayer.navidrome.core.source.WindowedPluginLogs
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Thread-safe coordinator tracking monotonic log sequence numbers, cumulative ring-buffer
 * evictions, isolated live [PluginDiagnosticTap] subscriptions, and monotonic-time window slicing.
 */
class PluginDiagnosticTapHub {

    private class TapRegistration(
        val tap: PluginDiagnosticTap,
    )

    private val seqGenerator = AtomicLong(0L)
    private val evictedCounter = AtomicLong(0L)
    private val taps = CopyOnWriteArrayList<TapRegistration>()

    val nextSeq: Long
        get() = seqGenerator.get() + 1L

    val evictedCount: Long
        get() = evictedCounter.get()

    val activeTapCount: Int
        get() = taps.size

    fun allocateSeq(): Long = seqGenerator.incrementAndGet()

    fun recordEvictions(count: Long): Long {
        if (count <= 0L) return evictedCounter.get()
        return evictedCounter.addAndGet(count)
    }

    fun registerTap(tap: PluginDiagnosticTap): PluginDiagnosticTapHandle {
        val registration = TapRegistration(tap)
        taps.add(registration)
        val closed = AtomicBoolean(false)
        return PluginDiagnosticTapHandle {
            if (closed.compareAndSet(false, true)) {
                taps.remove(registration)
            }
        }
    }

    fun dispatch(entry: PluginDiagnosticLogEntry) {
        if (taps.isEmpty()) return
        // Never invoke taps while holding store locks; isolate failures so logging never breaks.
        for (registration in taps) {
            try {
                registration.tap.onEntry(entry)
            } catch (_: Throwable) {
                // Intentionally isolated from diagnostic logging hot paths.
            }
        }
    }

    fun snapshotWindow(
        entries: List<PluginDiagnosticLogEntry>,
        sinceMonoNanos: Long,
        untilMonoNanos: Long? = null,
        limit: Int = PluginDiagnosticLogger.DEFAULT_WINDOW_SNAPSHOT_LIMIT,
        evictedCountSnapshot: Long = evictedCount,
    ): WindowedPluginLogs {
        if (limit <= 0 || (untilMonoNanos != null && untilMonoNanos < sinceMonoNanos)) {
            return WindowedPluginLogs(
                entries = emptyList(),
                evictedCount = evictedCountSnapshot,
                fromMonoNanos = sinceMonoNanos,
                toMonoNanos = untilMonoNanos,
            )
        }
        val matched = ArrayList<PluginDiagnosticLogEntry>(minOf(entries.size, limit))
        for (entry in entries) {
            val mono = entry.monotonicNanos ?: continue
            if (mono < sinceMonoNanos) continue
            if (untilMonoNanos != null && mono > untilMonoNanos) continue
            matched.add(entry)
            if (matched.size >= limit) break
        }
        return WindowedPluginLogs(
            entries = matched,
            evictedCount = evictedCountSnapshot,
            fromMonoNanos = sinceMonoNanos,
            toMonoNanos = untilMonoNanos ?: matched.lastOrNull()?.monotonicNanos,
        )
    }
}

/**
 * Forwards bounded JS `console.*` lines returned in `PluginJsEvalResult.consoleLogs` into
 * [PluginDiagnosticLogger] under [PluginLogCategory.JS_CONSOLE].
 */
internal object PluginDiagnosticConsoleForwarder {

    fun recordEvalConsoleLogs(
        logger: PluginDiagnosticLogger,
        pluginId: String?,
        contextLabel: String,
        consoleLogs: List<String>,
    ) {
        if (consoleLogs.isEmpty()) return
        val eventName = if (contextLabel.isBlank()) "console" else "console($contextLabel)"
        for (rawLine in consoleLogs) {
            if (rawLine.isBlank()) continue
            val (level, body) = parseLevelAndBody(rawLine)
            logger.log(
                level = level,
                category = PluginLogCategory.JS_CONSOLE,
                pluginId = pluginId,
                event = eventName,
                message = body,
            )
        }
    }

    internal fun parseLevelAndBody(rawLine: String): Pair<PluginLogLevel, String> {
        val trimmed = rawLine.trim()
        if (trimmed.length >= 3 && trimmed[1] == ':' && trimmed[2] == ' ') {
            val level = when (trimmed[0]) {
                'D', 'd' -> PluginLogLevel.DEBUG
                'I', 'i' -> PluginLogLevel.INFO
                'W', 'w' -> PluginLogLevel.WARN
                'E', 'e' -> PluginLogLevel.ERROR
                else -> null
            }
            if (level != null) {
                return level to trimmed.substring(3)
            }
        }
        return PluginLogLevel.INFO to trimmed
    }
}

internal object PluginDiagnosticLogStoreSupport {

    private const val FIELD_TRUNCATED_SUFFIX: String = "...[truncated]"

    fun sanitizeLogField(raw: String, maxChars: Int): String =
        capFieldWithMarker(
            PluginDiagnosticRedactor.redactText(raw)
                .replace('\r', ' ')
                .replace('\n', ' ')
                .trim(),
            maxChars,
        )

    fun sanitizeCorrelationField(raw: String?, maxChars: Int): String? =
        raw?.takeIf { it.isNotBlank() }
            ?.let { PluginDiagnosticRedactor.redactText(it).replace('\r', ' ').replace('\n', ' ').trim() }
            ?.takeIf { it.isNotEmpty() }
            ?.take(maxChars)

    fun isSubsetOf(
        candidateSubset: List<PluginDiagnosticLogEntry>,
        full: List<PluginDiagnosticLogEntry>,
    ): Boolean {
        if (candidateSubset.isEmpty() || candidateSubset.size > full.size) return false
        val fullSet = HashSet<PluginDiagnosticLogEntry>(full.size * 2).apply { addAll(full) }
        return candidateSubset.all { it in fullSet }
    }

    fun mergeDiskAndInMemory(
        diskEntries: List<PluginDiagnosticLogEntry>,
        inMemory: List<PluginDiagnosticLogEntry>,
    ): List<PluginDiagnosticLogEntry> {
        val combined = ArrayList<PluginDiagnosticLogEntry>(diskEntries.size + inMemory.size)
        val seen = HashSet<PluginDiagnosticLogEntry>((diskEntries.size + inMemory.size) * 2)
        for (entry in diskEntries) {
            if (seen.add(entry)) {
                combined.add(entry)
            }
        }
        for (entry in inMemory) {
            if (seen.add(entry)) {
                combined.add(entry)
            }
        }
        return combined
    }

    private fun capFieldWithMarker(raw: String, maxChars: Int): String =
        if (raw.length <= maxChars) {
            raw
        } else {
            raw.take((maxChars - FIELD_TRUNCATED_SUFFIX.length).coerceAtLeast(1)) + FIELD_TRUNCATED_SUFFIX
        }
}

