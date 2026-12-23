package com.amplayer.navidrome.core.automation.agent

import com.amplayer.navidrome.core.automation.di.MutationLedgerFile
import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString

/**
 * Minimal sanitized persisted transaction record stored in `adb_mutation_ledger.json`.
 * Never stores cookies, bearer tokens, plugin `userVariables`, raw account identifiers,
 * or `sourcePayloadJson`.
 */
@Serializable
data class AgentMutationLedgerRecord(
    val requestId: String,
    val tool: String,
    val argsFingerprint: String,
    val serverId: String,
    val accountRefHash: String,
    val createdPlaylistId: String? = null,
    val playlistName: String? = null,
    val addedSongIds: List<String> = emptyList(),
    val skippedSongIds: List<String> = emptyList(),
    val removedSongIds: List<String> = emptyList(),
    val failedSongIds: List<String> = emptyList(),
    val unverifiedSongIds: List<String> = emptyList(),
    val mutationStatus: AgentPlaylistMutationStatus,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
) {
    fun toToolResultDto(
        overrideStatus: AgentPlaylistMutationStatus = mutationStatus,
        overrideErrorCode: String? = null,
        overrideMessage: String? = null,
        budgetUsed: AgentBudgetUsageDto? = null,
        navigationStatus: AgentPostWriteNavigationStatus? = null,
    ): AgentToolResultDto {
        val effectiveOk = overrideStatus.isCommittedSuccess
        val effectiveErrorCode = overrideErrorCode ?: when (overrideStatus) {
            AgentPlaylistMutationStatus.CREATED,
            AgentPlaylistMutationStatus.COMPLETED,
            AgentPlaylistMutationStatus.ALREADY_COMPLETED,
            -> null
            AgentPlaylistMutationStatus.PARTIAL -> AgentToolErrorCodes.PARTIAL_FAILURE
            AgentPlaylistMutationStatus.UNVERIFIED -> AgentToolErrorCodes.UNVERIFIED_MUTATION
            AgentPlaylistMutationStatus.RATE_LIMITED -> AgentToolErrorCodes.RATE_LIMITED
            AgentPlaylistMutationStatus.REQUIRES_VERIFICATION -> AgentToolErrorCodes.REQUIRES_VERIFICATION
            AgentPlaylistMutationStatus.ACCOUNT_CHANGED -> AgentToolErrorCodes.ACCOUNT_CHANGED
            AgentPlaylistMutationStatus.FAILED -> AutomationErrorCodes.EXECUTION_FAILED
        }
        return AgentToolResultDto(
            requestId = requestId,
            tool = tool,
            ok = effectiveOk,
            mutationStatus = overrideStatus,
            navigationStatus = navigationStatus,
            serverId = serverId,
            playlistId = createdPlaylistId,
            name = playlistName,
            addedSongIds = addedSongIds,
            skippedSongIds = skippedSongIds,
            removedSongIds = removedSongIds,
            failedSongIds = failedSongIds,
            unverifiedSongIds = unverifiedSongIds,
            budgetUsed = budgetUsed,
            errorCode = effectiveErrorCode,
            message = overrideMessage,
        )
    }
}

@Serializable
private data class AgentMutationLedgerFileDto(
    val schemaVersion: Int = SCHEMA_VERSION,
    val records: List<AgentMutationLedgerRecord> = emptyList(),
) {
    companion object {
        const val SCHEMA_VERSION: Int = 1
    }
}

/**
 * Outcome of inspecting or beginning a persisted write transaction for a `requestId`.
 */
sealed interface LedgerTransactionDecision {
    data class Proceed(val record: AgentMutationLedgerRecord) : LedgerTransactionDecision
    data class AlreadyCompleted(val record: AgentMutationLedgerRecord) : LedgerTransactionDecision
    data class Unverified(val record: AgentMutationLedgerRecord) : LedgerTransactionDecision
    data class PartialPreserved(val record: AgentMutationLedgerRecord) : LedgerTransactionDecision
    data class Conflict(val existing: AgentMutationLedgerRecord) : LedgerTransactionDecision
}

/**
 * Short-term atomic file-backed ledger (`context.noBackupFilesDir/adb_mutation_ledger.json`)
 * surviving process death for 15 minutes so retried playlist writes never duplicate creation
 * and interrupted writes surface as `unverified` while preserving known playlist IDs.
 */
@Singleton
class AgentMutationLedgerStore private constructor(
    private val storageFile: File,
    private val wallClockMs: () -> Long,
    private val ttlMs: Long,
    private val maxEntries: Int,
) {
    @Inject
    constructor(
        @MutationLedgerFile storageFile: File,
    ) : this(
        storageFile = storageFile,
        wallClockMs = { System.currentTimeMillis() },
        ttlMs = DEFAULT_TTL_MS,
        maxEntries = DEFAULT_MAX_ENTRIES,
    )

    private val lock = Any()
    private val records = LinkedHashMap<String, AgentMutationLedgerRecord>()

    init {
        loadFromDiskLocked()
    }

    /**
     * Checks an existing `requestId` against [argsFingerprint] without mutating disk state.
     * Returns `null` when no live record exists for [requestId].
     */
    fun inspect(requestId: String, argsFingerprint: String): LedgerTransactionDecision? = synchronized(lock) {
        val now = wallClockMs()
        if (evictExpiredLocked(now)) {
            persistAtomicallyLocked()
        }
        val existing = records[requestId] ?: return@synchronized null
        classifyExisting(existing, argsFingerprint)
    }

    /**
     * Begins a write transaction by atomically persisting an `unverified` entry before remote I/O.
     * Reuses or rejects existing records deterministically by comparing [argsFingerprint].
     */
    fun beginTransaction(
        requestId: String,
        tool: String,
        argsFingerprint: String,
        serverId: String,
        accountRef: String,
        initialPlaylistId: String? = null,
        playlistName: String? = null,
    ): LedgerTransactionDecision = synchronized(lock) {
        val now = wallClockMs()
        evictExpiredLocked(now)
        records[requestId]?.let { existing ->
            return@synchronized classifyExisting(existing, argsFingerprint)
        }
        trimCapacityLocked()
        // Persist as unverified before invoking remote network I/O so an abrupt process kill
        // forces recovery inspection instead of blind duplicate playlist creation.
        val created = AgentMutationLedgerRecord(
            requestId = requestId,
            tool = tool,
            argsFingerprint = argsFingerprint,
            serverId = serverId,
            accountRefHash = hashAccountRef(accountRef),
            createdPlaylistId = initialPlaylistId?.trim()?.takeIf { it.isNotEmpty() },
            playlistName = playlistName?.trim()?.takeIf { it.isNotEmpty() },
            mutationStatus = AgentPlaylistMutationStatus.UNVERIFIED,
            createdAtEpochMs = now,
            updatedAtEpochMs = now,
        )
        records[requestId] = created
        persistAtomicallyLocked()
        LedgerTransactionDecision.Proceed(created)
    }

    /**
     * Updates an existing ledger transaction with terminal or partial mutation details,
     * preserving any previously recorded `createdPlaylistId`.
     */
    fun completeTransaction(
        requestId: String,
        mutationStatus: AgentPlaylistMutationStatus,
        createdPlaylistId: String? = null,
        playlistName: String? = null,
        addedSongIds: List<String> = emptyList(),
        skippedSongIds: List<String> = emptyList(),
        removedSongIds: List<String> = emptyList(),
        failedSongIds: List<String> = emptyList(),
        unverifiedSongIds: List<String> = emptyList(),
    ): AgentMutationLedgerRecord? = synchronized(lock) {
        val now = wallClockMs()
        evictExpiredLocked(now)
        val existing = records[requestId] ?: return@synchronized null
        val updated = existing.copy(
            createdPlaylistId = createdPlaylistId?.trim()?.takeIf { it.isNotEmpty() }
                ?: existing.createdPlaylistId,
            playlistName = playlistName?.trim()?.takeIf { it.isNotEmpty() }
                ?: existing.playlistName,
            addedSongIds = addedSongIds.distinct(),
            skippedSongIds = skippedSongIds.distinct(),
            removedSongIds = removedSongIds.distinct(),
            failedSongIds = failedSongIds.distinct(),
            unverifiedSongIds = unverifiedSongIds.distinct(),
            mutationStatus = mutationStatus,
            updatedAtEpochMs = now,
        )
        records[requestId] = updated
        persistAtomicallyLocked()
        updated
    }

    /**
     * Local-only lookup used by `/v1/result/<requestId>` (zero network traffic, safe during cooldown).
     */
    fun findRecord(requestId: String): AgentMutationLedgerRecord? = synchronized(lock) {
        val now = wallClockMs()
        if (evictExpiredLocked(now)) {
            persistAtomicallyLocked()
        }
        records[requestId]
    }

    fun listRecords(): List<AgentMutationLedgerRecord> = synchronized(lock) {
        val now = wallClockMs()
        if (evictExpiredLocked(now)) {
            persistAtomicallyLocked()
        }
        records.values.toList()
    }

    private fun classifyExisting(
        existing: AgentMutationLedgerRecord,
        argsFingerprint: String,
    ): LedgerTransactionDecision {
        if (existing.argsFingerprint != argsFingerprint) {
            return LedgerTransactionDecision.Conflict(existing)
        }
        return when (existing.mutationStatus) {
            AgentPlaylistMutationStatus.CREATED,
            AgentPlaylistMutationStatus.COMPLETED,
            AgentPlaylistMutationStatus.ALREADY_COMPLETED,
            -> LedgerTransactionDecision.AlreadyCompleted(existing)
            AgentPlaylistMutationStatus.PARTIAL -> LedgerTransactionDecision.PartialPreserved(existing)
            AgentPlaylistMutationStatus.UNVERIFIED,
            AgentPlaylistMutationStatus.RATE_LIMITED,
            AgentPlaylistMutationStatus.REQUIRES_VERIFICATION,
            AgentPlaylistMutationStatus.ACCOUNT_CHANGED,
            AgentPlaylistMutationStatus.FAILED,
            -> LedgerTransactionDecision.Unverified(existing)
        }
    }

    private fun loadFromDiskLocked() {
        if (!storageFile.isFile) return
        val loaded = try {
            val raw = storageFile.readText(Charsets.UTF_8)
            if (raw.isBlank()) {
                emptyList()
            } else {
                AutomationJson.decodeFromString<AgentMutationLedgerFileDto>(raw).records
            }
        } catch (_: IOException) {
            // Corrupt or unreadable ledger file must not crash host startup.
            emptyList()
        } catch (_: SerializationException) {
            emptyList()
        } catch (_: IllegalArgumentException) {
            emptyList()
        }
        val now = wallClockMs()
        var evictedAny = false
        for (record in loaded) {
            if (isExpired(record, now)) {
                evictedAny = true
                continue
            }
            records[record.requestId] = record
        }
        if (evictedAny) {
            persistAtomicallyLocked()
        }
    }

    private fun evictExpiredLocked(now: Long): Boolean {
        var evicted = false
        val iterator = records.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (isExpired(entry.value, now)) {
                iterator.remove()
                evicted = true
            }
        }
        return evicted
    }

    private fun isExpired(record: AgentMutationLedgerRecord, now: Long): Boolean =
        now - record.updatedAtEpochMs >= ttlMs

    private fun trimCapacityLocked() {
        val iterator = records.entries.iterator()
        while (records.size >= maxEntries && iterator.hasNext()) {
            iterator.next()
            iterator.remove()
        }
    }

    private fun persistAtomicallyLocked() {
        val parentDir = storageFile.parentFile
        if (parentDir != null && !parentDir.exists()) {
            parentDir.mkdirs()
        }
        val tempFile = File(parentDir, "${storageFile.name}.tmp")
        val payload = AutomationJson.encodeToString(
            AgentMutationLedgerFileDto(records = records.values.toList()),
        ).toByteArray(Charsets.UTF_8)
        FileOutputStream(tempFile).use { output ->
            output.write(payload)
            output.flush()
            output.fd.sync()
        }
        try {
            Files.move(
                tempFile.toPath(),
                storageFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(
                tempFile.toPath(),
                storageFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
        }
    }

    companion object {
        const val FILE_NAME: String = "adb_mutation_ledger.json"
        const val DEFAULT_TTL_MS: Long = 15L * 60_000L
        const val DEFAULT_MAX_ENTRIES: Int = 128
        private const val ACCOUNT_HASH_HEX_LENGTH: Int = 16
        private val HEX_DIGITS: CharArray = "0123456789abcdef".toCharArray()

        fun computeArgsFingerprint(
            tool: String,
            serverId: String,
            accountRef: String,
            normalizedArgs: Map<String, String>,
        ): String {
            val builder = StringBuilder()
            builder.append("tool=").append(tool.trim()).append('\n')
            builder.append("serverId=").append(serverId.trim()).append('\n')
            builder.append("accountRef=").append(accountRef.trim()).append('\n')
            for (key in normalizedArgs.keys.sorted()) {
                builder.append(key).append('=').append(normalizedArgs[key].orEmpty().trim()).append('\n')
            }
            return sha256Hex(builder.toString())
        }

        fun hashAccountRef(accountRef: String): String =
            sha256Hex(accountRef.trim()).take(ACCOUNT_HASH_HEX_LENGTH)

        fun sha256Hex(input: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
            val chars = CharArray(digest.size * 2)
            for (i in digest.indices) {
                val value = digest[i].toInt() and 0xFF
                chars[i * 2] = HEX_DIGITS[value ushr 4]
                chars[i * 2 + 1] = HEX_DIGITS[value and 0x0F]
            }
            return String(chars)
        }

        fun createForTesting(
            storageFile: File,
            wallClockMs: () -> Long = { System.currentTimeMillis() },
            ttlMs: Long = DEFAULT_TTL_MS,
            maxEntries: Int = DEFAULT_MAX_ENTRIES,
        ): AgentMutationLedgerStore = AgentMutationLedgerStore(
            storageFile = storageFile,
            wallClockMs = wallClockMs,
            ttlMs = ttlMs,
            maxEntries = maxEntries,
        )
    }
}
