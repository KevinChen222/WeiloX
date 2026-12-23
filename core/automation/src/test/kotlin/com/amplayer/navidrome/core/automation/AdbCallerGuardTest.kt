package com.amplayer.navidrome.core.automation

import android.os.ParcelFileDescriptor
import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.transport.AdbCallerGuard
import com.amplayer.navidrome.core.automation.transport.CallerValidationResult
import com.amplayer.navidrome.core.automation.transport.RequestIdValidationResult
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AdbCallerGuardTest {

    @Test
    fun `validateCaller permits adb shell uid 2000 only by default and rejects root uid 0 and app uid 10000`() {
        assertTrue(AdbCallerGuard.validateCaller(isIsolated = false, callingUid = AdbCallerGuard.SHELL_UID) is CallerValidationResult.Allowed)
        assertTrue(AdbCallerGuard.validateCaller(isIsolated = false, callingUid = 102_000) is CallerValidationResult.Allowed)

        // Root UID (0) and third-party application UID (10000+) must both be rejected by default.
        val rootDenied = AdbCallerGuard.validateCaller(isIsolated = false, callingUid = AdbCallerGuard.ROOT_UID)
        assertTrue(rootDenied is CallerValidationResult.Denied)
        assertEquals(AutomationErrorCodes.CALLER_DENIED, (rootDenied as CallerValidationResult.Denied).errorCode)

        val appUidDenied = AdbCallerGuard.validateCaller(isIsolated = false, callingUid = AdbCallerGuard.FIRST_APPLICATION_UID)
        assertTrue(appUidDenied is CallerValidationResult.Denied)
        assertEquals(AutomationErrorCodes.CALLER_DENIED, (appUidDenied as CallerValidationResult.Denied).errorCode)

        // Isolated process must always be rejected regardless of UID.
        val isolatedShell = AdbCallerGuard.validateCaller(isIsolated = true, callingUid = AdbCallerGuard.SHELL_UID)
        assertTrue(isolatedShell is CallerValidationResult.Denied)
        assertEquals(AutomationErrorCodes.CALLER_DENIED, (isolatedShell as CallerValidationResult.Denied).errorCode)

        val isolatedRoot = AdbCallerGuard.validateCaller(isIsolated = true, callingUid = AdbCallerGuard.ROOT_UID)
        assertTrue(isolatedRoot is CallerValidationResult.Denied)

        // Isolated UID range, system UID, third-party app UID, and negative UID must be rejected.
        assertTrue(AdbCallerGuard.validateCaller(isIsolated = false, callingUid = 99_001) is CallerValidationResult.Denied)
        assertTrue(AdbCallerGuard.validateCaller(isIsolated = false, callingUid = 1_000) is CallerValidationResult.Denied)
        assertTrue(AdbCallerGuard.validateCaller(isIsolated = false, callingUid = 10_123) is CallerValidationResult.Denied)
        assertTrue(AdbCallerGuard.validateCaller(isIsolated = false, callingUid = -1) is CallerValidationResult.Denied)
        assertTrue(AdbCallerGuard.validateCaller(isIsolated = false, callingUid = 100_000) is CallerValidationResult.Denied)

        // Explicit allowedOwnUid permits same-app instrumentation caller when non-isolated.
        assertTrue(
            AdbCallerGuard.validateCaller(
                isIsolated = false,
                callingUid = 10_234,
                allowedOwnUid = 10_234,
            ) is CallerValidationResult.Allowed,
        )
        assertTrue(
            AdbCallerGuard.validateCaller(
                isIsolated = false,
                callingUid = 10_235,
                allowedOwnUid = 10_234,
            ) is CallerValidationResult.Denied,
        )
    }

    @Test
    fun `validateRequestId enforces strict regex and length bounds`() {
        assertTrue(AdbCallerGuard.validateRequestId("a") is RequestIdValidationResult.Valid)
        assertTrue(AdbCallerGuard.validateRequestId("req_01.AZ-99") is RequestIdValidationResult.Valid)
        assertTrue(AdbCallerGuard.isValidRequestId("x".repeat(64)))

        val invalidSamples = listOf(
            null,
            "",
            " ",
            ".",
            "..",
            "../etc",
            "req/1",
            "req 1",
            "req?a=1",
            "req#frag",
            "x".repeat(65),
        )
        for (sample in invalidSamples) {
            val result = AdbCallerGuard.validateRequestId(sample)
            assertTrue("Expected '$sample' to be invalid", result is RequestIdValidationResult.Invalid)
            assertEquals(
                AutomationErrorCodes.INVALID_REQUEST_ID,
                (result as RequestIdValidationResult.Invalid).errorCode,
            )
            assertFalse(AdbCallerGuard.isValidRequestId(sample))
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `openUtf8ReadPipe streams utf8 payload asynchronously on io dispatcher and returns read descriptor`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fakeRead = object : ParcelFileDescriptor(null) {}
        val fakeWrite = object : ParcelFileDescriptor(null) {}
        val capturedBytes = AtomicReference<ByteArray>()
        val capturedWriteEnd = AtomicReference<ParcelFileDescriptor>()

        val payload = "{\"ok\":true,\"note\":\"caf\\u00e9\"}"
        val returnedReadEnd = AdbCallerGuard.openUtf8ReadPipe(
            payload = payload,
            ioDispatcher = dispatcher,
            coroutineScope = this,
            pipeFactory = { arrayOf(fakeRead, fakeWrite) },
            streamWriter = { writeEnd, bytes ->
                capturedWriteEnd.set(writeEnd)
                capturedBytes.set(bytes)
            },
        )

        assertSame(fakeRead, returnedReadEnd)
        advanceUntilIdle()
        assertSame(fakeWrite, capturedWriteEnd.get())
        assertArrayEquals(payload.toByteArray(Charsets.UTF_8), capturedBytes.get())
    }
}
