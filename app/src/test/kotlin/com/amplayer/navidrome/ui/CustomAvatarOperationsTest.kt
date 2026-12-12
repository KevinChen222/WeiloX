package com.amplayer.navidrome.ui

import com.amplayer.navidrome.data.InvalidAvatar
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
import org.junit.Assert.assertTrue
import org.junit.Test

class CustomAvatarOperationsTest {
    @Test
    fun `import and reset are mutually exclusive through persistence`() = runBlocking {
        val operations = CustomAvatarOperations(this)
        val save = CompletableDeferred<Unit>()
        operations.run(AvatarOperation.IMPORT) { save.await() }
        var reset = false
        operations.run(AvatarOperation.RESET) { reset = true }
        assertFalse(reset)
        assertEquals(AvatarOperation.IMPORT, operations.state.value.busy)
        save.complete(Unit)
        val applied = withTimeout(2000) { operations.state.first { it.busy == null } }
        assertEquals("Custom avatar applied", applied.message)
        operations.run(AvatarOperation.RESET) { reset = true }
        assertTrue(reset)
        assertEquals("Default avatar restored", operations.state.value.message)
    }

    @Test
    fun `failure enables retry and cancellation clears busy state`() = runBlocking {
        val job = Job(coroutineContext[Job])
        val operations = CustomAvatarOperations(CoroutineScope(coroutineContext + job))
        operations.run(AvatarOperation.IMPORT) { throw InvalidAvatar("图片损坏") }
        assertEquals(AvatarOperationState(message = "图片损坏", isError = true), operations.state.value)
        operations.run(AvatarOperation.RESET) { awaitCancellation() }
        assertEquals(AvatarOperation.RESET, operations.state.value.busy)
        job.cancelAndJoin()
        assertEquals(AvatarOperationState(), operations.state.value)
    }
}
