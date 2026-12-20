package com.amplayer.navidrome.core.pluginruntime.diagnostics

import com.amplayer.navidrome.core.source.PluginDiagnosticFailureSummary
import com.amplayer.navidrome.core.source.PluginDiagnosticLogEntry
import com.amplayer.navidrome.core.source.PluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginDiagnosticRedactor
import com.amplayer.navidrome.core.source.PluginLogCategory
import com.amplayer.navidrome.core.source.PluginLogLevel
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.inject.Singleton
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
private data class PersistedFailureSummaryEnvelope(
    val version: Int = 1,
    val summaries: Map<String, PluginDiagnosticFailureSummary> = emptyMap(),
)

/**
 * Thread-safe bounded ring-buffer [PluginDiagnosticLogger] with asynchronous serialized JSONL
 * persistence under `cacheDir/plugin_diagnostics/plugin_runtime.jsonl`.
 *
 * - Every message and detail is redacted via [PluginDiagnosticRedactor] before entering memory or
 *   touching disk.
 * - `log()` is strictly non-blocking (O(1) ring-buffer insert + background single-thread writer) so
 *   main-thread and playback hot paths never block on disk I/O.
 * - On-disk JSONL is rotated/compacted automatically whenever it exceeds [maxFileBytes] (~1 MiB).
 */
@Singleton
class PluginDiagnosticLogStore(
    private val storageFile: File? = null,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val maxFileBytes: Long = DEFAULT_MAX_FILE_BYTES,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val asyncPersistence: Boolean = true,
) : PluginDiagnosticLogger {

    init {
        require(maxEntries > 0) { "maxEntries must be positive" }
        require(maxFileBytes > 0L) { "maxFileBytes must be positive" }
    }

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val lock = Any()
    private val entries = ArrayDeque<PluginDiagnosticLogEntry>(minOf(maxEntries, 256))
    private val latestFailuresByScope = LinkedHashMap<String, PluginDiagnosticFailureSummary>()
    private var loadedFromDisk: Boolean = storageFile == null
    private val failureSummaryFile: File? = storageFile?.parentFile?.let { File(it, FAILURE_SUMMARY_FILE_NAME) }

    private val ioExecutor: ExecutorService? = if (storageFile != null && asyncPersistence) {
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "weilox-plugin-diag-log").apply {
                isDaemon = true
                priority = Thread.MIN_PRIORITY
            }
        }
    } else {
        null
    }

    override fun log(
        level: PluginLogLevel,
        category: PluginLogCategory,
        pluginId: String?,
        event: String,
        message: String,
        detail: String?,
    ) {
        val normalizedPluginId = pluginId?.trim()?.takeIf { it.isNotEmpty() }
        val safeEvent = event.trim().ifEmpty { "event" }.take(MAX_EVENT_CHARS)
        val safeMessage = capFieldWithMarker(
            PluginDiagnosticRedactor.redactText(message)
                .replace('\r', ' ')
                .replace('\n', ' ')
                .trim(),
            MAX_FIELD_CHARS,
        )
        val safeDetail = detail
            ?.takeIf { it.isNotBlank() }
            ?.let { raw ->
                capFieldWithMarker(
                    PluginDiagnosticRedactor.redactText(raw)
                        .replace('\r', ' ')
                        .replace('\n', ' ')
                        .trim(),
                    MAX_FIELD_CHARS,
                )
            }
            ?.takeIf { it.isNotEmpty() }

        val entry = PluginDiagnosticLogEntry(
            timestampEpochMs = clockMs(),
            level = level,
            category = category,
            pluginId = normalizedPluginId,
            event = safeEvent,
            message = safeMessage,
            detail = safeDetail,
        )

        synchronized(lock) {
            while (entries.size >= maxEntries) {
                entries.removeFirst()
            }
            entries.addLast(entry)
        }

        if (storageFile != null) {
            scheduleIo {
                appendEntryToDisk(entry)
            }
        }
    }

    override fun snapshot(
        pluginId: String?,
        limit: Int,
    ): List<PluginDiagnosticLogEntry> {
        ensureLoadedFromDisk()
        val effectiveLimit = limit.coerceIn(1, maxEntries)
        val normalizedPluginId = pluginId?.trim()?.takeIf { it.isNotEmpty() }
        return synchronized(lock) {
            val matched = if (normalizedPluginId == null) {
                entries.toList()
            } else {
                entries.filter { it.pluginId == normalizedPluginId }
            }
            if (matched.size <= effectiveLimit) {
                matched
            } else {
                matched.subList(matched.size - effectiveLimit, matched.size)
            }
        }
    }

    override fun entryCount(pluginId: String?): Int {
        ensureLoadedFromDisk()
        val normalizedPluginId = pluginId?.trim()?.takeIf { it.isNotEmpty() }
        return synchronized(lock) {
            if (normalizedPluginId == null) {
                entries.size
            } else {
                entries.count { it.pluginId == normalizedPluginId }
            }
        }
    }

    override fun recordFailureSummary(summary: PluginDiagnosticFailureSummary) {
        val safe = summary.sanitized()
        val scopeKey = safe.pluginId ?: GLOBAL_FAILURE_SCOPE_KEY
        val snapshot: Map<String, PluginDiagnosticFailureSummary>
        val shouldMergeDisk: Boolean
        synchronized(lock) {
            latestFailuresByScope.remove(scopeKey)
            latestFailuresByScope[scopeKey] = safe
            trimFailureSummaries(latestFailuresByScope)
            snapshot = LinkedHashMap(latestFailuresByScope)
            shouldMergeDisk = !loadedFromDisk
        }
        if (failureSummaryFile != null) {
            scheduleIo {
                rewriteFailureSummariesToDisk(snapshot, mergeExistingOnDisk = shouldMergeDisk)
            }
        }
    }

    override fun latestFailureSummary(pluginId: String?): PluginDiagnosticFailureSummary? {
        ensureLoadedFromDisk()
        val normalizedPluginId = pluginId?.trim()?.takeIf { it.isNotEmpty() }
        return synchronized(lock) {
            if (normalizedPluginId != null) {
                latestFailuresByScope[normalizedPluginId]
            } else {
                latestFailuresByScope.values.maxByOrNull { it.timestampEpochMs }
            }
        }
    }

    override fun clear(pluginId: String?) {
        ensureLoadedFromDisk()
        val normalizedPluginId = pluginId?.trim()?.takeIf { it.isNotEmpty() }
        val remainingSnapshot: List<PluginDiagnosticLogEntry>
        val remainingFailures: Map<String, PluginDiagnosticFailureSummary>
        synchronized(lock) {
            if (normalizedPluginId == null) {
                entries.clear()
                latestFailuresByScope.clear()
                remainingSnapshot = emptyList()
                remainingFailures = emptyMap()
            } else {
                entries.removeAll { it.pluginId == normalizedPluginId }
                latestFailuresByScope.remove(normalizedPluginId)
                remainingSnapshot = entries.toList()
                remainingFailures = LinkedHashMap(latestFailuresByScope)
            }
        }
        if (storageFile != null) {
            scheduleIo {
                rewriteDiskSnapshot(remainingSnapshot)
                rewriteFailureSummariesToDisk(remainingFailures, mergeExistingOnDisk = false)
            }
        }
    }

    internal fun flushPendingIo(timeoutMs: Long = 5_000L) {
        val executor = ioExecutor ?: return
        val latch = CountDownLatch(1)
        runCatching {
            executor.execute { latch.countDown() }
            latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        }
    }

    private fun ensureLoadedFromDisk() {
        val file = storageFile ?: return
        val needsLoad = synchronized(lock) { !loadedFromDisk }
        if (!needsLoad) return

        // Drain any pending writes before hydrating so disk and memory stay consistent.
        flushPendingIo(timeoutMs = 2_000L)
        val diskEntries = readEntriesFromDisk(file)
        val diskFailures = failureSummaryFile?.let(::readFailureSummariesFromDisk).orEmpty()
        synchronized(lock) {
            if (loadedFromDisk) return
            loadedFromDisk = true
            if (diskFailures.isNotEmpty()) {
                for ((scopeKey, diskSummary) in diskFailures) {
                    val existing = latestFailuresByScope[scopeKey]
                    if (existing == null || diskSummary.timestampEpochMs > existing.timestampEpochMs) {
                        latestFailuresByScope[scopeKey] = diskSummary.sanitized()
                    }
                }
                trimFailureSummaries(latestFailuresByScope)
            }
            if (diskEntries.isEmpty()) return
            val inMemory = entries.toList()
            // If disk was compacted by maxFileBytes before first read, diskEntries may already be
            // a strict suffix of inMemory; keep inMemory as-is to avoid duplicate/reordered lines.
            if (isSuffixOf(candidateSuffix = diskEntries, full = inMemory)) return
            entries.clear()
            // Keep historical disk entries first, then any entries logged before lazy hydration,
            // deduplicating overlapping tail entries written before the first read.
            val combined = ArrayList<PluginDiagnosticLogEntry>(diskEntries.size + inMemory.size)
            combined.addAll(diskEntries)
            if (inMemory.isNotEmpty()) {
                val overlap = findTailOverlapCount(diskEntries, inMemory)
                for (i in overlap until inMemory.size) {
                    combined.add(inMemory[i])
                }
            }
            val startIdx = (combined.size - maxEntries).coerceAtLeast(0)
            for (i in startIdx until combined.size) {
                entries.addLast(combined[i])
            }
        }
    }

    private fun isSuffixOf(
        candidateSuffix: List<PluginDiagnosticLogEntry>,
        full: List<PluginDiagnosticLogEntry>,
    ): Boolean {
        if (candidateSuffix.isEmpty() || candidateSuffix.size > full.size) return false
        val offset = full.size - candidateSuffix.size
        for (i in candidateSuffix.indices) {
            if (full[offset + i] != candidateSuffix[i]) return false
        }
        return true
    }

    private fun findTailOverlapCount(
        diskEntries: List<PluginDiagnosticLogEntry>,
        inMemory: List<PluginDiagnosticLogEntry>,
    ): Int {
        val maxCheck = minOf(diskEntries.size, inMemory.size)
        for (len in maxCheck downTo 1) {
            var matches = true
            val diskStart = diskEntries.size - len
            for (i in 0 until len) {
                if (diskEntries[diskStart + i] != inMemory[i]) {
                    matches = false
                    break
                }
            }
            if (matches) return len
        }
        return 0
    }

    private fun readEntriesFromDisk(file: File): List<PluginDiagnosticLogEntry> {
        if (!file.isFile || file.length() <= 0L) return emptyList()
        val parsed = ArrayDeque<PluginDiagnosticLogEntry>(minOf(maxEntries, 256))
        runCatching {
            file.bufferedReader(Charsets.UTF_8).useLines { lines ->
                lines.forEach { rawLine ->
                    val trimmed = rawLine.trim()
                    if (trimmed.isNotEmpty()) {
                        runCatching {
                            json.decodeFromString(PluginDiagnosticLogEntry.serializer(), trimmed)
                        }.getOrNull()?.let { entry ->
                            while (parsed.size >= maxEntries) {
                                parsed.removeFirst()
                            }
                            parsed.addLast(entry)
                        }
                    }
                }
            }
        }
        return parsed.toList()
    }

    private fun appendEntryToDisk(entry: PluginDiagnosticLogEntry) {
        val file = storageFile ?: return
        runCatching {
            file.parentFile?.mkdirs()
            val serializedLine = json.encodeToString(PluginDiagnosticLogEntry.serializer(), entry) + "\n"
            FileOutputStream(file, true).use { out ->
                out.write(serializedLine.toByteArray(Charsets.UTF_8))
            }
            if (file.length() > maxFileBytes) {
                // Before lazy hydration, in-memory entries only hold post-restart logs; read from
                // disk so compaction preserves pre-restart history while trimming oldest-first.
                val snapshot = if (synchronized(lock) { loadedFromDisk }) {
                    synchronized(lock) { entries.toList() }
                } else {
                    readEntriesFromDisk(file)
                }
                rewriteDiskSnapshot(snapshot, targetMaxBytes = compactionTargetBytes())
            }
        }
    }

    private fun compactionTargetBytes(): Long =
        ((maxFileBytes * COMPACTION_TARGET_NUMERATOR) / COMPACTION_TARGET_DENOMINATOR)
            .coerceIn(1L, maxFileBytes)

    private fun rewriteDiskSnapshot(
        snapshot: List<PluginDiagnosticLogEntry>,
        targetMaxBytes: Long = maxFileBytes,
    ) {
        val file = storageFile ?: return
        runCatching {
            if (snapshot.isEmpty()) {
                if (file.exists()) {
                    file.delete()
                }
                return
            }
            val parent = file.parentFile
            parent?.mkdirs()
            val tempFile = File(parent, "${file.name}.tmp")
            val encodedLines = snapshot.map { entry ->
                json.encodeToString(PluginDiagnosticLogEntry.serializer(), entry) + "\n"
            }
            // Trim oldest entries if serialized snapshot still exceeds targetMaxBytes.
            val effectiveTargetBytes = targetMaxBytes.coerceIn(1L, maxFileBytes)
            var totalBytes = 0L
            var keepFromIndex = encodedLines.size
            for (i in encodedLines.lastIndex downTo 0) {
                val lineBytes = encodedLines[i].toByteArray(Charsets.UTF_8).size.toLong()
                if (totalBytes + lineBytes > effectiveTargetBytes && keepFromIndex < encodedLines.size) {
                    break
                }
                totalBytes += lineBytes
                keepFromIndex = i
            }
            FileOutputStream(tempFile, false).use { out ->
                for (i in keepFromIndex until encodedLines.size) {
                    out.write(encodedLines[i].toByteArray(Charsets.UTF_8))
                }
            }
            if (!tempFile.renameTo(file)) {
                tempFile.copyTo(file, overwrite = true)
                tempFile.delete()
            }
        }
    }

    private fun trimFailureSummaries(map: MutableMap<String, PluginDiagnosticFailureSummary>) {
        while (map.size > MAX_FAILURE_SCOPES) {
            val oldestKey = map.entries
                .minByOrNull { it.value.timestampEpochMs }
                ?.key ?: break
            map.remove(oldestKey)
        }
    }

    private fun readFailureSummariesFromDisk(file: File): Map<String, PluginDiagnosticFailureSummary> {
        if (!file.isFile || file.length() <= 0L) return emptyMap()
        return runCatching {
            val raw = file.readText(Charsets.UTF_8)
            json.decodeFromString(PersistedFailureSummaryEnvelope.serializer(), raw).summaries
        }.getOrDefault(emptyMap())
    }

    private fun rewriteFailureSummariesToDisk(
        snapshot: Map<String, PluginDiagnosticFailureSummary>,
        mergeExistingOnDisk: Boolean,
    ) {
        val file = failureSummaryFile ?: return
        runCatching {
            val effective = if (mergeExistingOnDisk) {
                val merged = LinkedHashMap<String, PluginDiagnosticFailureSummary>()
                for ((scopeKey, diskSummary) in readFailureSummariesFromDisk(file)) {
                    merged[scopeKey] = diskSummary.sanitized()
                }
                for ((scopeKey, liveSummary) in snapshot) {
                    merged[scopeKey] = liveSummary
                }
                trimFailureSummaries(merged)
                merged
            } else {
                snapshot
            }
            if (effective.isEmpty()) {
                if (file.exists()) {
                    file.delete()
                }
                return
            }
            val parent = file.parentFile
            parent?.mkdirs()
            val tempFile = File(parent, "${file.name}.tmp")
            val serialized = json.encodeToString(
                PersistedFailureSummaryEnvelope.serializer(),
                PersistedFailureSummaryEnvelope(summaries = effective),
            )
            FileOutputStream(tempFile, false).use { out ->
                out.write(serialized.toByteArray(Charsets.UTF_8))
            }
            if (!tempFile.renameTo(file)) {
                tempFile.copyTo(file, overwrite = true)
                tempFile.delete()
            }
        }
    }

    private fun capFieldWithMarker(raw: String, maxChars: Int): String =
        if (raw.length <= maxChars) {
            raw
        } else {
            raw.take((maxChars - FIELD_TRUNCATED_SUFFIX.length).coerceAtLeast(1)) + FIELD_TRUNCATED_SUFFIX
        }

    private fun scheduleIo(task: () -> Unit) {
        val executor = ioExecutor
        if (executor != null) {
            runCatching { executor.execute(task) }
        } else {
            task()
        }
    }

    companion object {
        const val DIAGNOSTICS_DIR_NAME: String = "plugin_diagnostics"
        const val LOG_FILE_NAME: String = "plugin_runtime.jsonl"
        const val FAILURE_SUMMARY_FILE_NAME: String = "latest_failures.json"
        const val DEFAULT_MAX_ENTRIES: Int = 1_500
        const val DEFAULT_MAX_FILE_BYTES: Long = 1024L * 1024L // 1 MiB
        private const val COMPACTION_TARGET_NUMERATOR: Long = 7L
        private const val COMPACTION_TARGET_DENOMINATOR: Long = 8L // Compact to 87.5% (~896 KiB) to avoid per-entry rewrite thrashing
        private const val GLOBAL_FAILURE_SCOPE_KEY: String = "__global__"
        private const val MAX_FAILURE_SCOPES: Int = 16
        private const val MAX_EVENT_CHARS: Int = 96
        private const val MAX_FIELD_CHARS: Int = 1_024
        private const val FIELD_TRUNCATED_SUFFIX: String = "...[truncated]"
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
