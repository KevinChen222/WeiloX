package com.amplayer.navidrome.core.automation.plugins

import com.amplayer.navidrome.core.automation.plugins.AdbPluginInstallErrorCodes as Codes
import com.amplayer.navidrome.core.automation.plugins.AdbPluginInstallRedactor as Redactor
import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AdbPreAuthSessionController
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleGuard
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.automation.transport.AdbCallerGuard
import com.amplayer.navidrome.core.automation.transport.RequestIdValidationResult
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.PluginInstallOptions
import com.amplayer.navidrome.core.source.PluginInstallSecurityDelta
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginPreviewInfo
import java.util.Optional
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString

/**
 * Coordinates ADB plugin preview, content-unchanged short-circuiting, allowlisted auto-updates,
 * security-delta re-confirmation gating, and pipe-upload synchronization without any UI or Compose
 * dependency.
 */
@Singleton
class AdbPluginInstallCoordinator private constructor(
    private val pluginManager: PluginManager?,
    private val sessionManager: AdbAutomationSessionManager,
    private val preAuthSessionController: AdbPreAuthSessionController,
    private val lifecycleGuard: AutomationLifecycleGuard,
    private val clock: MonotonicClock,
    private val confirmationTimeoutMs: Long,
    private val resultTtlMs: Long,
) {
    @Inject
    constructor(
        optionalPluginManager: Optional<PluginManager>,
        sessionManager: AdbAutomationSessionManager,
        preAuthSessionController: AdbPreAuthSessionController,
        lifecycleGuard: AutomationLifecycleGuard,
        clock: MonotonicClock,
    ) : this(
        pluginManager = optionalPluginManager.orElse(null),
        sessionManager = sessionManager,
        preAuthSessionController = preAuthSessionController,
        lifecycleGuard = lifecycleGuard,
        clock = clock,
        confirmationTimeoutMs = DEFAULT_CONFIRMATION_TIMEOUT_MS,
        resultTtlMs = DEFAULT_RESULT_TTL_MS,
    )

    private val installMutex = Mutex()
    private val store = AdbPluginInstallRequestStore(clock = clock, resultTtlMs = resultTtlMs)

    val pendingConfirmation: StateFlow<PendingPluginInstallConfirmation?> = store.pendingConfirmation

    init {
        sessionManager.addRevocationListener { event ->
            clearAwaitingConfirmations(store.failAllPendingOnRevocation(event.reason))
        }
    }

    /**
     * Registers an incoming pipe upload before returning the pipe write end so concurrent
     * `/result` reads always wait on [PluginTransferRegistration.Accepted.uploadBarrier].
     */
    fun registerIncomingTransfer(requestId: String, previewOnly: Boolean): PluginTransferRegistration {
        clearAwaitingConfirmations(store.expireStaleConfirmations())
        validateAccess(requestId)?.let { return PluginTransferRegistration.Rejected(it) }
        return store.registerTransfer(requestId, previewOnly)
    }

    /**
     * Records a transport-level upload failure for a previously registered transfer and unblocks
     * any waiting `/result` readers.
     */
    fun reportUploadFailure(
        requestId: String,
        errorCode: String,
        failedStage: String = Codes.STAGE_UPLOAD,
        hint: String? = null,
    ): AdbPluginInstallResult {
        val result = Redactor.failedResult(requestId, errorCode, failedStage, hint)
        store.completeIfRegistered(requestId, result)
        return result
    }

    /**
     * Validates and processes uploaded plugin bytes (`.js` or `.zip`), either committing
     * immediately for preview/unchanged/allowlisted updates or pausing for explicit user consent.
     */
    suspend fun ingestUploadedBytes(
        requestId: String,
        bytes: ByteArray,
        previewOnly: Boolean,
    ): AdbPluginInstallResult {
        clearAwaitingConfirmations(store.expireStaleConfirmations())
        validateAccess(requestId)?.let { rejected ->
            store.completeIfRegistered(requestId, rejected)
            return rejected
        }
        val record = store.claimForIngestion(requestId, previewOnly)
            ?: return Redactor.failedResult(requestId, Codes.REQUEST_ID_CONFLICT, Codes.STAGE_VALIDATE, "Duplicate requestId")

        val outcome = runSuspendCatching {
            processClaimedUpload(record, bytes, previewOnly)
        }.fold(
            onSuccess = { it },
            onFailure = { err ->
                val failed = Redactor.failedResult(
                    requestId = requestId,
                    errorCode = Codes.PREVIEW_FAILED,
                    failedStage = Codes.STAGE_PREVIEW,
                    hint = err.message ?: err.javaClass.simpleName,
                )
                store.completeTerminal(record, failed)
                failed
            },
        )
        record.uploadBarrier.complete(Unit)
        return outcome
    }

    /**
     * Submits a user confirmation decision from the local confirmation dialog.
     */
    suspend fun submitConfirmationDecision(
        requestId: String,
        decision: PluginInstallConfirmationDecision,
    ): AdbPluginInstallResult {
        clearAwaitingConfirmations(store.expireStaleConfirmations())
        val (record, pendingEntry) = store.takePending(requestId)
        if (record == null) {
            return Redactor.failedResult(requestId, Codes.REQUEST_NOT_FOUND, Codes.STAGE_CONFIRMATION)
        }
        if (pendingEntry == null) {
            return record.terminalResult ?: Redactor.failedResult(requestId, Codes.REQUEST_EXPIRED, Codes.STAGE_CONFIRMATION)
        }

        try {
            if (clock.elapsedRealtimeMillis() >= pendingEntry.uiModel.expiresAtElapsedMs) {
                val expired = Redactor.expiredResult(requestId, pendingEntry.preview, pendingEntry.existing, pendingEntry.securityDelta)
                store.completeTerminal(record, expired)
                return expired
            }
            validateSessionAndScope(requestId)?.let { denied ->
                store.completeTerminal(record, denied)
                return denied
            }
            if (decision == PluginInstallConfirmationDecision.REJECT) {
                val rejected = Redactor.rejectedByUserResult(requestId, pendingEntry.preview, pendingEntry.existing, pendingEntry.securityDelta)
                store.completeTerminal(record, rejected)
                return rejected
            }
            return installMutex.withLock {
                commitInstallLocked(record, pendingEntry.preview, pendingEntry.existing, pendingEntry.securityDelta, decision)
            }
        } finally {
            lifecycleGuard.endAwaitingUserConfirmation(requestId)
        }
    }

    /**
     * Read-only result waiter for `/v1/install/<requestId>/result` and `/v1/preview/<requestId>/result`.
     * Never triggers or retries installation; returns `pending` while uploading/staging or
     * `confirmation_required` when awaiting user confirmation without cancelling either state.
     * Supports `timeoutMs = 0` (`?waitMs=0`) for immediate non-blocking status polling.
     */
    suspend fun awaitResultJson(requestId: String, timeoutMs: Long = DEFAULT_AWAIT_RESULT_TIMEOUT_MS): String =
        AutomationJson.encodeToString(awaitResult(requestId = requestId, timeoutMs = timeoutMs))

    /** Typed counterpart to [awaitResultJson]. */
    suspend fun awaitResult(requestId: String, timeoutMs: Long = DEFAULT_AWAIT_RESULT_TIMEOUT_MS): AdbPluginInstallResult {
        clearAwaitingConfirmations(store.expireStaleConfirmations())
        validateAccess(requestId)?.let { return it }

        val clampedTimeoutMs = timeoutMs.coerceIn(MIN_AWAIT_RESULT_TIMEOUT_MS, MAX_AWAIT_RESULT_TIMEOUT_MS)
        val (record, clearedOnInitialExpiry) = store.getOrExpireRecord(requestId)
        if (clearedOnInitialExpiry) lifecycleGuard.endAwaitingUserConfirmation(requestId)
        if (record == null) {
            return Redactor.failedResult(requestId, Codes.REQUEST_NOT_FOUND, Codes.STAGE_VALIDATE)
        }

        if (clampedTimeoutMs == 0L) {
            return snapshotRecord(record)
        }
        store.terminalResultOf(record)?.let { return it }

        val startMs = clock.elapsedRealtimeMillis()
        val uploadDone = withTimeoutOrNull(clampedTimeoutMs) {
            record.uploadBarrier.await()
            true
        }
        if (uploadDone == null) {
            clearAwaitingConfirmations(store.expireStaleConfirmations())
            return snapshotRecord(record)
        }
        store.terminalResultOf(record)?.let { return it }

        val remainingWaitMs = (clampedTimeoutMs - (clock.elapsedRealtimeMillis() - startMs).coerceAtLeast(0L)).coerceAtLeast(0L)
        val terminal = if (remainingWaitMs > 0L) {
            withTimeoutOrNull(remainingWaitMs) { record.terminalDeferred.await() }
        } else {
            store.terminalResultOf(record)
        }
        if (terminal != null) return terminal

        clearAwaitingConfirmations(store.expireStaleConfirmations())
        return snapshotRecord(record)
    }

    /** Redacted list of active in-flight uploads and confirmation-waiting requests (`GET /v1/install/pending`). */
    fun listPendingJson(): String = AutomationJson.encodeToString(listPending())

    /** Typed counterpart to [listPendingJson]. */
    fun listPending(): AdbPendingPluginInstallsResponse {
        clearAwaitingConfirmations(store.expireStaleConfirmations())
        val isForeground = lifecycleGuard.state.value.isForeground
        val denied = when {
            !sessionManager.isSessionActive() -> Codes.SESSION_INACTIVE
            !sessionManager.hasScope(AdbAutomationScope.PLUGIN_INSTALL) -> Codes.SCOPE_DENIED
            else -> null
        }
        if (denied != null) {
            return AdbPendingPluginInstallsResponse(
                ok = false, isForeground = isForeground, totalCount = 0,
                errorCode = denied, failedStage = Codes.STAGE_AUTH,
            )
        }
        val items = store.listActivePendingSnapshots(
            buildConfirmationItem = { record, pending -> buildPendingConfirmationItem(record, pending) },
            buildInFlightItem = { record -> buildInFlightPendingItem(record) },
        )
        return AdbPendingPluginInstallsResponse(ok = true, isForeground = isForeground, totalCount = items.size, items = items)
    }

    private suspend fun processClaimedUpload(
        record: PluginInstallRequestRecord,
        bytes: ByteArray,
        previewOnly: Boolean,
    ): AdbPluginInstallResult {
        val requestId = record.requestId
        Redactor.validatePayloadBytes(requestId, bytes)?.let { invalid ->
            store.completeTerminal(record, invalid)
            return invalid
        }
        val manager = pluginManager ?: run {
            val missing = Redactor.failedResult(requestId, Codes.PLUGIN_MANAGER_UNAVAILABLE, Codes.STAGE_PREVIEW)
            store.completeTerminal(record, missing)
            return missing
        }

        return installMutex.withLock {
            val preview = manager.previewPluginFromBytes(bytes = bytes, fileName = null, srcUrl = null).getOrElse { err ->
                val failed = Redactor.failedResult(requestId, Codes.PREVIEW_FAILED, Codes.STAGE_PREVIEW, err.message ?: err.javaClass.simpleName)
                store.completeTerminal(record, failed)
                return@withLock failed
            }
            val existing = AdbPluginInstallResultBuilder.findExistingForPreview(manager, preview)
            val delta = PluginInstallSecurityDelta.evaluate(existing, preview)

            if (previewOnly) {
                val validated = AdbPluginInstallResultBuilder.buildValidatedResult(requestId, preview, existing, delta)
                store.completeTerminal(record, validated)
                return@withLock validated
            }

            if (PluginInstallSecurityDelta.isContentUnchanged(existing, preview.sha256Digest)) {
                val unchanged = AdbPluginInstallResultBuilder.buildUnchangedResult(requestId, preview, existing, delta)
                store.completeTerminal(record, unchanged)
                return@withLock unchanged
            }

            val allowAutoUpdate = existing != null &&
                preAuthSessionController.isPluginAutoUpdatePreAuthorized(preview.pluginId) &&
                !delta.requiresReconfirmation
            if (allowAutoUpdate) {
                return@withLock commitInstallLocked(record, preview, existing, delta, decision = null)
            }

            val pendingEntry = PendingInstallEntry(
                uiModel = Redactor.buildPendingUiModel(
                    requestId = requestId,
                    preview = preview,
                    existing = existing,
                    delta = delta,
                    canPersistAutoUpdate = preAuthSessionController.sessionStatus().preAuthEffective,
                    nowMs = clock.elapsedRealtimeMillis(),
                    confirmationTimeoutMs = confirmationTimeoutMs,
                ),
                preview = preview,
                existing = existing,
                securityDelta = delta,
            )
            // Register awaiting confirmation before exposing the dialog so user tap is never interrupted.
            lifecycleGuard.beginAwaitingUserConfirmation(requestId)
            val enqueued = store.enqueuePendingIf(record, pendingEntry) {
                sessionManager.hasScope(AdbAutomationScope.PLUGIN_INSTALL)
            }
            if (!enqueued) {
                lifecycleGuard.endAwaitingUserConfirmation(requestId)
                val denied = Redactor.failedResult(requestId, Codes.SESSION_REVOKED, Codes.STAGE_CONFIRMATION)
                store.completeTerminal(record, denied)
                return@withLock denied
            }
            buildConfirmationRequiredResult(requestId, pendingEntry)
        }
    }

    private suspend fun commitInstallLocked(
        record: PluginInstallRequestRecord,
        preview: PluginPreviewInfo,
        existing: InstalledPlugin?,
        delta: PluginInstallSecurityDelta,
        decision: PluginInstallConfirmationDecision?,
    ): AdbPluginInstallResult {
        val requestId = record.requestId
        val manager = pluginManager ?: run {
            val missing = Redactor.failedResult(requestId, Codes.PLUGIN_MANAGER_UNAVAILABLE, Codes.STAGE_INSTALL)
            store.completeTerminal(record, missing)
            return missing
        }
        val installOptions = PluginInstallOptions(
            preserveExistingSrcUrl = true,
            autoCreateInstance = if (preview.supportsMultiInstance) false else null,
        )
        val outcome = manager.confirmInstallPlugin(preview, installOptions)
        return outcome.fold(
            onSuccess = { imported ->
                when (decision) {
                    PluginInstallConfirmationDecision.ALLOW_UPDATES_FOR_SESSION ->
                        sessionManager.setPluginDevAutoUpdateAllowed(preview.pluginId, true)
                    PluginInstallConfirmationDecision.ALLOW_UPDATES_PERSISTENT_PREAUTH -> {
                        sessionManager.setPluginDevAutoUpdateAllowed(preview.pluginId, true)
                        preAuthSessionController.addPreAuthorizedPluginId(preview.pluginId)
                    }
                    PluginInstallConfirmationDecision.INSTALL_ONCE,
                    PluginInstallConfirmationDecision.REJECT,
                    null,
                    -> Unit
                }
                lifecycleGuard.recordCommittedMutation(requestId)
                val result = AdbPluginInstallResultBuilder.buildCommittedResult(requestId, imported, preview, existing, delta)
                store.completeTerminal(record, result)
                result
            },
            onFailure = { err ->
                val failed = Redactor.failedResult(
                    requestId = requestId,
                    errorCode = Codes.INSTALL_FAILED,
                    failedStage = Codes.STAGE_INSTALL,
                    hint = err.message ?: err.javaClass.simpleName,
                    preview = preview,
                    existing = existing,
                    delta = delta,
                )
                store.completeTerminal(record, failed)
                failed
            },
        )
    }

    private fun validateAccess(requestId: String): AdbPluginInstallResult? {
        val idCheck = AdbCallerGuard.validateRequestId(requestId)
        if (idCheck is RequestIdValidationResult.Invalid) {
            return Redactor.failedResult(requestId, Codes.INVALID_REQUEST_ID, Codes.STAGE_VALIDATE, idCheck.reason)
        }
        return validateSessionAndScope(requestId)
    }

    private fun validateSessionAndScope(requestId: String): AdbPluginInstallResult? = when {
        !sessionManager.isSessionActive() -> Redactor.failedResult(requestId, Codes.SESSION_INACTIVE, Codes.STAGE_AUTH)
        !sessionManager.hasScope(AdbAutomationScope.PLUGIN_INSTALL) -> Redactor.failedResult(requestId, Codes.SCOPE_DENIED, Codes.STAGE_AUTH)
        else -> null
    }

    private fun clearAwaitingConfirmations(requestIds: List<String>) {
        for (id in requestIds) lifecycleGuard.endAwaitingUserConfirmation(id)
    }

    private fun snapshotRecord(record: PluginInstallRequestRecord): AdbPluginInstallResult {
        val (result, cleared) = store.snapshotCurrent(
            record = record,
            buildConfirmationResult = { pending -> buildConfirmationRequiredResult(record.requestId, pending) },
            buildPendingResult = { current ->
                AdbPluginInstallResultBuilder.buildPendingResult(
                    record = current,
                    nowMs = clock.elapsedRealtimeMillis(),
                    resultTtlMs = resultTtlMs,
                    lifecycle = lifecycleGuard.state.value,
                )
            },
        )
        if (cleared) lifecycleGuard.endAwaitingUserConfirmation(record.requestId)
        return result
    }

    private fun buildConfirmationRequiredResult(requestId: String, pending: PendingInstallEntry): AdbPluginInstallResult =
        AdbPluginInstallResultBuilder.buildConfirmationRequiredResult(
            requestId = requestId,
            pending = pending,
            nowMs = clock.elapsedRealtimeMillis(),
            lifecycle = lifecycleGuard.state.value,
        )

    private fun buildPendingConfirmationItem(
        record: PluginInstallRequestRecord,
        pending: PendingInstallEntry,
    ): AdbPendingPluginInstallItemDto = AdbPluginInstallResultBuilder.buildPendingConfirmationItem(
        record = record,
        pending = pending,
        nowMs = clock.elapsedRealtimeMillis(),
        lifecycle = lifecycleGuard.state.value,
    )

    private fun buildInFlightPendingItem(record: PluginInstallRequestRecord): AdbPendingPluginInstallItemDto =
        AdbPluginInstallResultBuilder.buildInFlightPendingItem(
            record = record,
            nowMs = clock.elapsedRealtimeMillis(),
            resultTtlMs = resultTtlMs,
            lifecycle = lifecycleGuard.state.value,
        )

    companion object {
        const val MAX_SINGLE_JS_BYTES: Int = 2 * 1024 * 1024
        const val MAX_ZIP_BYTES: Int = 4_456_448
        const val DEFAULT_AWAIT_RESULT_TIMEOUT_MS: Long = 30_000L
        const val MIN_AWAIT_RESULT_TIMEOUT_MS: Long = 0L
        const val MAX_AWAIT_RESULT_TIMEOUT_MS: Long = 30_000L
        const val DEFAULT_CONFIRMATION_TIMEOUT_MS: Long = 120_000L
        const val DEFAULT_RESULT_TTL_MS: Long = 15L * 60_000L

        fun createForTesting(
            pluginManager: PluginManager?,
            sessionManager: AdbAutomationSessionManager,
            preAuthSessionController: AdbPreAuthSessionController,
            lifecycleGuard: AutomationLifecycleGuard,
            clock: MonotonicClock,
            confirmationTimeoutMs: Long = DEFAULT_CONFIRMATION_TIMEOUT_MS,
            resultTtlMs: Long = DEFAULT_RESULT_TTL_MS,
        ): AdbPluginInstallCoordinator = AdbPluginInstallCoordinator(
            pluginManager, sessionManager, preAuthSessionController, lifecycleGuard, clock, confirmationTimeoutMs, resultTtlMs,
        )
    }
}
