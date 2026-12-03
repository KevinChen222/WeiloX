package com.amplayer.navidrome.ui.downloads

import com.amplayer.navidrome.core.database.DownloadStatus
import com.amplayer.navidrome.core.database.OfflineDownloadRecord
import com.amplayer.navidrome.core.model.ServerId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadsRowPresentationTest {

    private fun record(
        status: DownloadStatus,
        bytesDownloaded: Long = 1024L,
        totalBytes: Long = 2048L,
        errorMessage: String? = null,
    ) = OfflineDownloadRecord(
        serverId = ServerId("srv-1"),
        songId = "song-1",
        status = status,
        bytesDownloaded = bytesDownloaded,
        totalBytes = totalBytes,
        localFilePath = "/tmp/song-1.flac",
        format = "flac",
        maxBitRateKbps = 0,
        errorMessage = errorMessage,
    )

    @Test
    fun `resolves every DownloadStatus including PUBLISHING and DELETING failure retry`() {
        val publishing = resolveDownloadRowPresentation(record(DownloadStatus.PUBLISHING))
        assertEquals("正在保存", publishing.statusText)
        assertEquals(DownloadStatusTone.NEUTRAL, publishing.statusTone)
        assertEquals(DownloadPrimaryAction.NONE, publishing.primaryAction)
        assertEquals("删除", publishing.deleteLabel)
        assertFalse(publishing.showProgressBar)

        val deletingInFlight = resolveDownloadRowPresentation(record(DownloadStatus.DELETING))
        assertEquals("正在删除", deletingInFlight.statusText)
        assertEquals(DownloadStatusTone.NEUTRAL, deletingInFlight.statusTone)
        assertEquals(DownloadPrimaryAction.NONE, deletingInFlight.primaryAction)
        assertEquals("删除", deletingInFlight.deleteLabel)

        val deletingFailed = resolveDownloadRowPresentation(
            record(DownloadStatus.DELETING, errorMessage = "Unable to delete offline file"),
        )
        assertEquals("Unable to delete offline file", deletingFailed.statusText)
        assertEquals(DownloadStatusTone.DESTRUCTIVE, deletingFailed.statusTone)
        assertEquals(DownloadPrimaryAction.NONE, deletingFailed.primaryAction)
        assertEquals("重试删除", deletingFailed.deleteLabel)

        val downloading = resolveDownloadRowPresentation(record(DownloadStatus.DOWNLOADING, totalBytes = 4096L))
        assertEquals("下载中", downloading.statusText)
        assertEquals(DownloadPrimaryAction.PAUSE, downloading.primaryAction)
        assertTrue(downloading.showProgressBar)

        val completed = resolveDownloadRowPresentation(record(DownloadStatus.COMPLETED))
        assertEquals("已离线", completed.statusText)
        assertEquals(DownloadStatusTone.COMPLETED, completed.statusTone)
        assertEquals(DownloadPrimaryAction.NONE, completed.primaryAction)

        val failedDefault = resolveDownloadRowPresentation(record(DownloadStatus.FAILED, errorMessage = "   "))
        assertEquals("下载失败", failedDefault.statusText)
        assertEquals(DownloadPrimaryAction.RETRY_DOWNLOAD, failedDefault.primaryAction)
    }
}
