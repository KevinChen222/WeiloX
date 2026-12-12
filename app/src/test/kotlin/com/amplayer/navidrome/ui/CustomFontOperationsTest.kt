package com.amplayer.navidrome.ui

import com.amplayer.navidrome.data.CustomFontImportResult
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CustomFontOperationsTest {
    @Test
    fun `import stays busy through persistence and discards overlapping requests`() = runBlocking {
        val allowSave = CompletableDeferred<Unit>()
        val operations = CustomFontOperations(this)
        var duplicateStarted = false
        var resetStarted = false

        try {
            operations.importFont {
                allowSave.await()
                importedFont
            }
            operations.importFont {
                duplicateStarted = true
                importedFont
            }
            operations.reset { resetStarted = true }

            assertEquals(CustomFontOperation.IMPORT, operations.state.value.busy)
            assertNull(operations.state.value.feedback)
            assertFalse(duplicateStarted)
            assertFalse(resetStarted)
        } finally {
            allowSave.complete(Unit)
        }
        assertEquals(CustomFontFeedback("Font applied: New Font"), operations.awaitIdle().feedback)

        operations.reset { resetStarted = true }
        assertEquals(CustomFontFeedback("System default font restored"), operations.awaitIdle().feedback)
        assertTrue(resetStarted)
    }

    @Test
    fun `rejected font keeps the validation message`() = runBlocking {
        val operations = CustomFontOperations(this)
        operations.importFont { CustomFontImportResult.Failure("Corrupt font file") }

        assertEquals(CustomFontFeedback("Corrupt font file", isError = true), operations.awaitIdle().feedback)
    }

    @Test
    fun `failed preference writes show errors and permit a successful retry`() = runBlocking {
        val operations = CustomFontOperations(this)
        operations.importFont { throw IOException("write failed") }
        assertEquals(
            CustomFontFeedback("Unable to apply font. Please try again.", isError = true),
            operations.awaitIdle().feedback,
        )

        operations.reset { throw IOException("write failed") }
        assertEquals(
            CustomFontFeedback("Unable to restore default font. Please try again.", isError = true),
            operations.awaitIdle().feedback,
        )

        operations.importFont { importedFont }
        assertEquals(CustomFontFeedback("Font applied: New Font"), operations.awaitIdle().feedback)
    }

    @Test
    fun `cancellation resets busy state without publishing a failure`() = runBlocking {
        val operationJob = Job(coroutineContext[Job])
        val operations = CustomFontOperations(CoroutineScope(coroutineContext + operationJob))

        operations.importFont { awaitCancellation() }
        assertEquals(CustomFontOperation.IMPORT, operations.state.value.busy)
        operationJob.cancelAndJoin()

        assertEquals(CustomFontOperationState(), operations.awaitIdle())
    }

    private suspend fun CustomFontOperations.awaitIdle() = withTimeout(2_000L) {
        state.first { it.busy == null }
    }

    private val importedFont = CustomFontImportResult.Success("/fonts/new.ttf", "New Font")
}
