package com.amplayer.navidrome.core.automation.transport

import android.os.ParcelFileDescriptor
import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Outcome of validating an IPC caller's process isolation state and UID.
 */
sealed interface CallerValidationResult {
    data class Allowed(val callingUid: Int) : CallerValidationResult
    data class Denied(val errorCode: String, val reason: String) : CallerValidationResult
}

/**
 * Outcome of validating an automation `requestId`.
 */
sealed interface RequestIdValidationResult {
    data class Valid(val requestId: String) : RequestIdValidationResult
    data class Invalid(val errorCode: String, val reason: String) : RequestIdValidationResult
}

/**
 * Guards debug automation IPC transport against isolated sandbox processes, unauthorized UIDs,
 * malformed request IDs, and synchronous pipe-buffer deadlocks.
 */
object AdbCallerGuard {

    const val ROOT_UID: Int = 0
    const val SHELL_UID: Int = 2000
    const val FIRST_APPLICATION_UID: Int = 10_000
    const val FIRST_ISOLATED_UID: Int = 99_000
    const val LAST_ISOLATED_UID: Int = 99_999
    const val PER_USER_RANGE: Int = 100_000

    private val REQUEST_ID_REGEX: Regex = Regex("^[A-Za-z0-9._-]{1,64}$")

    fun validateCaller(
        isIsolated: Boolean,
        callingUid: Int,
        allowedOwnUid: Int? = null,
    ): CallerValidationResult {
        if (isIsolated) {
            return CallerValidationResult.Denied(
                errorCode = AutomationErrorCodes.CALLER_DENIED,
                reason = "Isolated process is forbidden from accessing automation IPC",
            )
        }
        if (callingUid < 0) {
            return CallerValidationResult.Denied(
                errorCode = AutomationErrorCodes.CALLER_DENIED,
                reason = "Invalid negative calling UID: $callingUid",
            )
        }
        val appId = callingUid % PER_USER_RANGE
        if (appId in FIRST_ISOLATED_UID..LAST_ISOLATED_UID) {
            return CallerValidationResult.Denied(
                errorCode = AutomationErrorCodes.CALLER_DENIED,
                reason = "Isolated UID $callingUid is forbidden from accessing automation IPC",
            )
        }
        // Binder.getCallingUid() identifies only the local Linux UID, never a specific paired PC;
        // restrict default callers strictly to adb shell (UID 2000) and reject root (UID 0).
        val isShell = appId == SHELL_UID
        val isAllowedSelf = allowedOwnUid != null &&
            allowedOwnUid >= FIRST_APPLICATION_UID &&
            callingUid == allowedOwnUid
        if (isShell || isAllowedSelf) {
            return CallerValidationResult.Allowed(callingUid)
        }
        return CallerValidationResult.Denied(
            errorCode = AutomationErrorCodes.CALLER_DENIED,
            reason = "Caller UID $callingUid is not permitted; only adb shell (UID $SHELL_UID) may connect",
        )
    }

    fun validateRequestId(requestId: String?): RequestIdValidationResult {
        if (requestId.isNullOrEmpty()) {
            return RequestIdValidationResult.Invalid(
                errorCode = AutomationErrorCodes.INVALID_REQUEST_ID,
                reason = "requestId must not be null or empty",
            )
        }
        if (requestId == "." || requestId == "..") {
            return RequestIdValidationResult.Invalid(
                errorCode = AutomationErrorCodes.INVALID_REQUEST_ID,
                reason = "requestId must not be a relative path segment",
            )
        }
        if (!REQUEST_ID_REGEX.matches(requestId)) {
            return RequestIdValidationResult.Invalid(
                errorCode = AutomationErrorCodes.INVALID_REQUEST_ID,
                reason = "requestId must match ^[A-Za-z0-9._-]{1,64}$",
            )
        }
        return RequestIdValidationResult.Valid(requestId)
    }

    fun isValidRequestId(requestId: String?): Boolean =
        validateRequestId(requestId) is RequestIdValidationResult.Valid

    /**
     * Streams a UTF-8 [payload] asynchronously through a [ParcelFileDescriptor.createPipe] pair
     * on [ioDispatcher] so payloads exceeding the kernel pipe buffer never deadlock the binder thread.
     */
    fun openUtf8ReadPipe(
        payload: String,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        coroutineScope: CoroutineScope? = null,
        pipeFactory: () -> Array<ParcelFileDescriptor> = { ParcelFileDescriptor.createPipe() },
        streamWriter: (ParcelFileDescriptor, ByteArray) -> Unit = ::writeUtf8ToPipe,
    ): ParcelFileDescriptor {
        val pipe = pipeFactory()
        require(pipe.size == 2) { "Expected a 2-element ParcelFileDescriptor pipe pair" }
        val readEnd = pipe[0]
        val writeEnd = pipe[1]
        val utf8Bytes = payload.toByteArray(Charsets.UTF_8)
        val writerScope = coroutineScope ?: CoroutineScope(SupervisorJob() + ioDispatcher)

        writerScope.launch(ioDispatcher) {
            runSuspendCatching {
                streamWriter(writeEnd, utf8Bytes)
            }.onFailure {
                closeQuietly(writeEnd)
            }
        }
        return readEnd
    }

    private fun writeUtf8ToPipe(writeEnd: ParcelFileDescriptor, utf8Bytes: ByteArray) {
        ParcelFileDescriptor.AutoCloseOutputStream(writeEnd).use { output ->
            output.write(utf8Bytes)
            output.flush()
        }
    }

    private fun closeQuietly(pfd: ParcelFileDescriptor) {
        try {
            pfd.close()
        } catch (_: IOException) {
            // Peer closed the read side before the writer finished draining.
        }
    }
}
