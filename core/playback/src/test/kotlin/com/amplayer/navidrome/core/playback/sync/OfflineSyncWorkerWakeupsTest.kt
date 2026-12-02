package com.amplayer.navidrome.core.playback.sync

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OfflineSyncWorkerWakeupsTest {
    @Test
    fun burstAddsOneWaitingPassAndRunningPassStillGetsATrailingWakeup() = runTest {
        val wakeups = CoalescedSyncWakeups()
        val appended = CompletableDeferred<Unit>()
        val finishAppend = CompletableDeferred<Unit>()
        var waiting = false
        var appendCount = 0
        suspend fun schedule() {
            wakeups.enqueue(hasWaitingWork = { waiting }) {
                appendCount++
                appended.complete(Unit)
                finishAppend.await()
                waiting = true
            }
        }

        repeat(50) { launch { schedule() } }
        appended.await()
        runCurrent()
        assertEquals(1, appendCount)
        finishAppend.complete(Unit)
        runCurrent()
        assertEquals(1, appendCount)

        // The waiting pass has started and may have already made its final queue read.
        waiting = false
        repeat(50) { launch { schedule() } }
        runCurrent()
        assertEquals(2, appendCount)
    }
}
