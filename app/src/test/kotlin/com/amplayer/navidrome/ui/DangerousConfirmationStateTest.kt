package com.amplayer.navidrome.ui

import com.amplayer.navidrome.local.LocalFolderScanStatus
import com.amplayer.navidrome.local.LocalFolderStats
import com.amplayer.navidrome.ui.local.ConfirmedLocalFolderRemoval
import com.amplayer.navidrome.ui.local.LocalFolderChange
import com.amplayer.navidrome.ui.local.pendingChangeForConfirmedRemoval
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DangerousConfirmationStateTest {

    @Test
    fun confirmationActionGuardAllowsStrictlyOneConfirmAcrossRapidCalls() {
        val guard = ConfirmationActionGuard()
        assertFalse(guard.isCommitted)
        assertTrue(guard.tryConfirm(isVisible = true, isSubmitting = false))
        assertTrue(guard.isCommitted)
        assertFalse(guard.tryConfirm(isVisible = true, isSubmitting = false))
        assertFalse(guard.tryDismiss(isVisible = true))
    }

    @Test
    fun confirmationActionGuardRejectsSubmittingWithoutConsumingGuard() {
        val guard = ConfirmationActionGuard()
        assertFalse(guard.tryConfirm(isVisible = true, isSubmitting = true))
        assertFalse(guard.isCommitted)

        // Dismiss still works while submitting, or confirm works once submitting clears.
        assertTrue(guard.tryConfirm(isVisible = true, isSubmitting = false))
        assertTrue(guard.isCommitted)
        assertFalse(guard.tryConfirm(isVisible = true, isSubmitting = false))
    }

    @Test
    fun confirmationActionGuardRejectsInvisibleAndLocksOutConfirmAfterDismiss() {
        val guard = ConfirmationActionGuard()
        assertFalse(guard.tryConfirm(isVisible = false, isSubmitting = false))
        assertFalse(guard.tryDismiss(isVisible = false))
        assertFalse(guard.isCommitted)

        assertTrue(guard.tryDismiss(isVisible = true))
        assertTrue(guard.isCommitted)
        assertFalse(guard.tryConfirm(isVisible = true, isSubmitting = false))
        assertFalse(guard.tryDismiss(isVisible = true))
    }

    @Test
    fun confirmationActionGuardIsThreadSafeUnderConcurrentConfirmAttempts() {
        val guard = ConfirmationActionGuard()
        val threads = 8
        val start = CountDownLatch(1)
        val done = CountDownLatch(threads)
        val winners = AtomicInteger(0)
        val pool = Executors.newFixedThreadPool(threads)
        try {
            repeat(threads) {
                pool.execute {
                    start.await()
                    if (guard.tryConfirm(isVisible = true, isSubmitting = false)) {
                        winners.incrementAndGet()
                    }
                    done.countDown()
                }
            }
            start.countDown()
            done.await()
            assertEquals(1, winners.get())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun confirmedLocalFolderRemovalOnlyStartsPendingAfterFreshConfirmation() {
        val folderA = LocalFolderStats(
            uri = "content://folders/a",
            displayName = "Folder A",
            subtitlePath = "Music/A",
            enabled = true,
            status = LocalFolderScanStatus.READY,
        )
        val folderB = folderA.copy(uri = "content://folders/b", displayName = "Folder B")
        val folders = listOf(folderA, folderB)

        // Before confirmation: null removal never starts pending/5s timeout.
        assertNull(pendingChangeForConfirmedRemoval(null, lastHandledRequestId = 0L, folders = folders))

        // Fresh confirmed removal when folder still present starts pending removal tracking.
        val confirmed = ConfirmedLocalFolderRemoval(uri = folderA.uri, requestId = 1L)
        assertEquals(
            LocalFolderChange(folderA.uri, null),
            pendingChangeForConfirmedRemoval(confirmed, lastHandledRequestId = 0L, folders = folders),
        )

        // Replaying the same requestId (e.g. after recomposition or re-adding folderA) returns null.
        assertNull(pendingChangeForConfirmedRemoval(confirmed, lastHandledRequestId = 1L, folders = folders))

        // If folderA was already removed before effect ran, returns null (no spurious pending flash).
        assertNull(
            pendingChangeForConfirmedRemoval(
                ConfirmedLocalFolderRemoval(uri = folderA.uri, requestId = 2L),
                lastHandledRequestId = 1L,
                folders = listOf(folderB),
            ),
        )
    }

    @Test
    fun serverConfirmationTextFactoryPopulatesLiteralFieldsCleanly() {
        val confirmation = ServerConfirmation.text(
            title = "清空全部离线下载？",
            body = "仅删除本机离线文件，不会影响服务器上的原始文件。",
            actionLabel = "确认清空",
            cancelLabel = "取消",
        )
        assertEquals("清空全部离线下载？", confirmation.titleText)
        assertEquals("仅删除本机离线文件，不会影响服务器上的原始文件。", confirmation.bodyText)
        assertEquals("确认清空", confirmation.actionText)
        assertEquals("取消", confirmation.cancelText)
    }
}
