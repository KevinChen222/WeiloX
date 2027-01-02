package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.local.LocalFolderScanSummary

/**
 * Deduplicates back-to-back automatic local folder scans (e.g. cold-start session attach
 * immediately followed by `ON_RESUME` / `onAppForegrounded`) per [ServerId].
 *
 * Manual user-triggered rescans bypass the cooldown window via [beginManual], while still
 * marking the server in-flight so concurrent lifecycle foreground events are suppressed.
 */
internal class LocalScanDedupeGate(
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val windowMs: Long = DEFAULT_DEDUPE_WINDOW_MS,
) {
    private data class Entry(
        var inFlightCount: Int = 0,
        var lastCompletedAtMs: Long? = null,
    )

    private val lock = Any()
    private val entries = HashMap<ServerId, Entry>()

    /**
     * Returns `true` and marks an automatic incremental scan in-flight if no scan for [serverId]
     * is currently running and no scan finished within [windowMs]. Otherwise returns `false`.
     */
    fun tryBeginIncremental(serverId: ServerId): Boolean = synchronized(lock) {
        val entry = entries.getOrPut(serverId) { Entry() }
        if (entry.inFlightCount > 0) return@synchronized false
        val last = entry.lastCompletedAtMs
        if (last != null) {
            val elapsed = clockMs() - last
            if (elapsed in 0L until windowMs) return@synchronized false
        }
        entry.inFlightCount++
        true
    }

    /** Always admits an explicit user-triggered rescan while tracking in-flight state. */
    fun beginManual(serverId: ServerId) {
        synchronized(lock) {
            val entry = entries.getOrPut(serverId) { Entry() }
            entry.inFlightCount++
        }
    }

    /** Marks a scan finished and updates the completion timestamp for dedupe tracking. */
    fun finish(serverId: ServerId, recordCompletion: Boolean = true) {
        synchronized(lock) {
            val entry = entries[serverId] ?: return@synchronized
            entry.inFlightCount = (entry.inFlightCount - 1).coerceAtLeast(0)
            if (recordCompletion) {
                entry.lastCompletedAtMs = clockMs()
            }
        }
    }

    fun reset(serverId: ServerId? = null) {
        synchronized(lock) {
            if (serverId == null) entries.clear() else entries.remove(serverId)
        }
    }

    companion object {
        const val DEFAULT_DEDUPE_WINDOW_MS: Long = 3_000L
    }
}

/**
 * Snapshot of the latest local folder scan telemetry exposed via Automation `/v1/state`.
 */
internal data class LocalScanTelemetrySnapshot(
    val mode: String = MODE_NONE,
    val durationMs: Long = 0L,
    val parsedFiles: Int = 0,
    val skippedFiles: Int = 0,
    val removedFiles: Int = 0,
) {
    companion object {
        const val MODE_NONE: String = "none"
    }
}

/**
 * Process-wide holder for the latest completed local library scan telemetry.
 */
internal object LocalScanTelemetryStore {
    @Volatile
    private var latest: LocalScanTelemetrySnapshot = LocalScanTelemetrySnapshot()

    fun snapshot(): LocalScanTelemetrySnapshot = latest

    fun record(summary: LocalFolderScanSummary) {
        latest = LocalScanTelemetrySnapshot(
            mode = summary.mode.wireName,
            durationMs = summary.durationMs.coerceAtLeast(0L),
            parsedFiles = summary.parsedFiles.coerceAtLeast(0),
            skippedFiles = summary.skippedFiles.coerceAtLeast(0),
            removedFiles = summary.removedFiles.coerceAtLeast(0),
        )
    }

    fun resetForTesting() {
        latest = LocalScanTelemetrySnapshot()
    }
}
