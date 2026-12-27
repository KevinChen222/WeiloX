package com.amplayer.navidrome.core.automation.plugins

import com.amplayer.navidrome.core.automation.plugins.AdbPluginInstallErrorCodes as Codes
import com.amplayer.navidrome.core.automation.plugins.AdbPluginInstallRedactor as Redactor
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.PluginInstallSecurityDelta
import com.amplayer.navidrome.core.source.PluginPreviewInfo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class PendingInstallEntry(
    val uiModel: PendingPluginInstallConfirmation,
    val preview: PluginPreviewInfo,
    val existing: InstalledPlugin?,
    val securityDelta: PluginInstallSecurityDelta,
)

internal class PluginInstallRequestRecord(
    val requestId: String,
    val previewOnly: Boolean,
    val createdAtElapsedMs: Long,
    var updatedAtElapsedMs: Long = createdAtElapsedMs,
    var uploadStarted: Boolean = false,
    var pending: PendingInstallEntry? = null,
    var terminalResult: AdbPluginInstallResult? = null,
    val uploadBarrier: CompletableDeferred<Unit> = CompletableDeferred(),
    val terminalDeferred: CompletableDeferred<AdbPluginInstallResult> = CompletableDeferred(),
)

/**
 * Thread-safe bounded store tracking in-flight pipe uploads, terminal results, TTL expiration,
 * and the FIFO queue of pending user confirmation dialogs.
 */
internal class AdbPluginInstallRequestStore(
    private val clock: MonotonicClock,
    private val resultTtlMs: Long,
    private val maxRecords: Int = DEFAULT_MAX_RECORDS,
) {
    private val lock = Any()
    private val records = LinkedHashMap<String, PluginInstallRequestRecord>()
    private val pendingQueue = ArrayDeque<String>()

    private val _pendingConfirmation = MutableStateFlow<PendingPluginInstallConfirmation?>(null)
    val pendingConfirmation: StateFlow<PendingPluginInstallConfirmation?> = _pendingConfirmation.asStateFlow()

    fun registerTransfer(requestId: String, previewOnly: Boolean): PluginTransferRegistration = synchronized(lock) {
        val now = clock.elapsedRealtimeMillis()
        val existing = records[requestId]
        if (existing != null && !isRecordExpiredLocked(existing, now)) {
            return@synchronized PluginTransferRegistration.Rejected(
                Redactor.failedResult(requestId, Codes.REQUEST_ID_CONFLICT, Codes.STAGE_VALIDATE, "Duplicate requestId"),
            )
        }
        if (existing != null) records.remove(requestId)
        evictIfNeededLocked(now)
        val created = PluginInstallRequestRecord(requestId, previewOnly, createdAtElapsedMs = now)
        records[requestId] = created
        PluginTransferRegistration.Accepted(requestId = requestId, uploadBarrier = created.uploadBarrier)
    }

    fun claimForIngestion(requestId: String, previewOnly: Boolean): PluginInstallRequestRecord? = synchronized(lock) {
        val now = clock.elapsedRealtimeMillis()
        val existing = records[requestId]
        if (existing != null && !isRecordExpiredLocked(existing, now)) {
            if (existing.uploadStarted) return@synchronized null
            existing.uploadStarted = true
            existing.updatedAtElapsedMs = now
            return@synchronized existing
        }
        if (existing != null) records.remove(requestId)
        evictIfNeededLocked(now)
        PluginInstallRequestRecord(requestId, previewOnly, createdAtElapsedMs = now, uploadStarted = true)
            .also { records[requestId] = it }
    }

    fun getOrExpireRecord(requestId: String): Pair<PluginInstallRequestRecord?, Boolean> = synchronized(lock) {
        val existing = records[requestId] ?: return@synchronized (null to false)
        if (isRecordExpiredLocked(existing, clock.elapsedRealtimeMillis())) {
            val hadPending = expireRecordLocked(existing)
            existing to hadPending
        } else {
            existing to false
        }
    }

    fun enqueuePendingIf(
        record: PluginInstallRequestRecord,
        entry: PendingInstallEntry,
        predicate: () -> Boolean,
    ): Boolean = synchronized(lock) {
        if (!predicate()) return@synchronized false
        record.pending = entry
        record.updatedAtElapsedMs = clock.elapsedRealtimeMillis()
        pendingQueue.addLast(record.requestId)
        publishPendingHeadLocked()
        true
    }

    fun takePending(requestId: String): Pair<PluginInstallRequestRecord?, PendingInstallEntry?> = synchronized(lock) {
        val record = records[requestId]
        val entry = record?.pending
        if (record == null || entry == null) return@synchronized (record to null)
        record.pending = null
        pendingQueue.remove(requestId)
        publishPendingHeadLocked()
        record to entry
    }

    fun terminalResultOf(record: PluginInstallRequestRecord): AdbPluginInstallResult? = synchronized(lock) {
        record.terminalResult
    }

    fun snapshotCurrent(
        record: PluginInstallRequestRecord,
        buildConfirmationResult: (PendingInstallEntry) -> AdbPluginInstallResult,
        buildPendingResult: (PluginInstallRequestRecord) -> AdbPluginInstallResult,
    ): Pair<AdbPluginInstallResult, Boolean> = synchronized(lock) {
        record.terminalResult?.let { return@synchronized (it to false) }
        val now = clock.elapsedRealtimeMillis()
        if (isRecordExpiredLocked(record, now)) {
            val hadPending = expireRecordLocked(record)
            val result = record.terminalResult ?: Redactor.expiredResult(record.requestId)
            return@synchronized (result to hadPending)
        }
        val pending = record.pending
        if (pending != null) {
            if (now >= pending.uiModel.expiresAtElapsedMs) {
                val hadPending = expireRecordLocked(record)
                val result = record.terminalResult ?: Redactor.expiredResult(
                    record.requestId,
                    pending.preview,
                    pending.existing,
                    pending.securityDelta,
                )
                return@synchronized (result to hadPending)
            }
            return@synchronized (buildConfirmationResult(pending) to false)
        }
        buildPendingResult(record) to false
    }

    fun listActivePendingSnapshots(
        buildConfirmationItem: (PluginInstallRequestRecord, PendingInstallEntry) -> AdbPendingPluginInstallItemDto,
        buildInFlightItem: (PluginInstallRequestRecord) -> AdbPendingPluginInstallItemDto,
    ): List<AdbPendingPluginInstallItemDto> = synchronized(lock) {
        val now = clock.elapsedRealtimeMillis()
        val active = ArrayList<AdbPendingPluginInstallItemDto>()
        for (record in records.values) {
            if (record.terminalResult != null || isRecordExpiredLocked(record, now)) continue
            val pending = record.pending
            if (pending != null) {
                if (now >= pending.uiModel.expiresAtElapsedMs) continue
                active += buildConfirmationItem(record, pending)
            } else {
                active += buildInFlightItem(record)
            }
        }
        active
    }

    fun completeIfRegistered(requestId: String, result: AdbPluginInstallResult) {
        synchronized(lock) {
            val record = records[requestId] ?: return
            if (record.terminalResult == null) {
                completeTerminalLocked(record, result, clock.elapsedRealtimeMillis())
            }
        }
    }

    fun completeTerminal(record: PluginInstallRequestRecord, result: AdbPluginInstallResult) {
        synchronized(lock) {
            completeTerminalLocked(record, result, clock.elapsedRealtimeMillis())
        }
    }

    fun failAllPendingOnRevocation(reason: String): List<String> = synchronized(lock) {
        val now = clock.elapsedRealtimeMillis()
        val affected = ArrayList<String>()
        while (pendingQueue.isNotEmpty()) {
            val id = pendingQueue.removeFirst()
            affected += id
            val record = records[id] ?: continue
            val pending = record.pending
            record.pending = null
            if (record.terminalResult == null) {
                completeTerminalLocked(
                    record,
                    Redactor.failedResult(
                        requestId = id,
                        errorCode = Codes.SESSION_REVOKED,
                        failedStage = Codes.STAGE_CONFIRMATION,
                        hint = reason,
                        preview = pending?.preview,
                        existing = pending?.existing,
                        delta = pending?.securityDelta,
                    ),
                    now,
                )
            }
        }
        publishPendingHeadLocked()
        affected
    }

    fun expireStaleConfirmations(): List<String> = synchronized(lock) {
        val now = clock.elapsedRealtimeMillis()
        val expiredIds = ArrayList<String>()
        val iterator = pendingQueue.iterator()
        while (iterator.hasNext()) {
            val id = iterator.next()
            val record = records[id]
            val pending = record?.pending
            if (record == null || pending == null) {
                iterator.remove()
                continue
            }
            if (now >= pending.uiModel.expiresAtElapsedMs || isRecordExpiredLocked(record, now)) {
                iterator.remove()
                record.pending = null
                expiredIds += id
                if (record.terminalResult == null) {
                    completeTerminalLocked(
                        record,
                        Redactor.expiredResult(id, pending.preview, pending.existing, pending.securityDelta),
                        now,
                    )
                }
            }
        }
        if (expiredIds.isNotEmpty()) publishPendingHeadLocked()
        expiredIds
    }

    private fun completeTerminalLocked(
        record: PluginInstallRequestRecord,
        result: AdbPluginInstallResult,
        nowMs: Long,
    ) {
        record.terminalResult = result
        record.updatedAtElapsedMs = nowMs
        record.uploadBarrier.complete(Unit)
        record.terminalDeferred.complete(result)
    }

    private fun expireRecordLocked(record: PluginInstallRequestRecord): Boolean {
        val pending = record.pending
        val hadPending = pending != null
        if (pending != null) {
            record.pending = null
            pendingQueue.remove(record.requestId)
            publishPendingHeadLocked()
        }
        val expired = Redactor.expiredResult(
            record.requestId,
            pending?.preview,
            pending?.existing,
            pending?.securityDelta,
        )
        completeTerminalLocked(record, expired, clock.elapsedRealtimeMillis())
        return hadPending
    }

    private fun isRecordExpiredLocked(record: PluginInstallRequestRecord, nowMs: Long): Boolean =
        nowMs - record.createdAtElapsedMs >= resultTtlMs

    private fun evictIfNeededLocked(nowMs: Long) {
        if (records.size < maxRecords) return
        val iterator = records.entries.iterator()
        while (iterator.hasNext() && records.size >= maxRecords) {
            val entry = iterator.next().value
            if (entry.pending == null && (entry.terminalResult != null || isRecordExpiredLocked(entry, nowMs))) {
                iterator.remove()
            }
        }
    }

    private fun publishPendingHeadLocked() {
        while (pendingQueue.isNotEmpty()) {
            val headPending = records[pendingQueue.first()]?.pending
            if (headPending != null) {
                _pendingConfirmation.value = headPending.uiModel
                return
            }
            pendingQueue.removeFirst()
        }
        _pendingConfirmation.value = null
    }

    companion object {
        private const val DEFAULT_MAX_RECORDS: Int = 128
    }
}
