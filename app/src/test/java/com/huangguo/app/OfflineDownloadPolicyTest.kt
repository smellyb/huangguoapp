package com.huangguo.app

import com.huangguo.app.core.database.DownloadEpisodeEntity
import com.huangguo.app.data.model.DownloadStatus
import com.huangguo.app.player.offline.DownloadQueuePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineDownloadPolicyTest {
    private fun entity(ep: Int, status: DownloadStatus, createdAt: Long = ep.toLong()) =
        DownloadEpisodeEntity(
            id = "10:$ep",
            dramaId = "10",
            episodeNumber = ep,
            episodeTitle = "第 $ep 集",
            dramaTitle = "测试短剧",
            dramaPosterUrl = "",
            streamUrl = "",
            status = status.value,
            percent = 0f,
            bytesDownloaded = 0L,
            totalBytes = 0L,
            createdAt = createdAt,
            updatedAt = createdAt
        )

    @Test
    fun `pickNextEligibleBatch enforces max concurrent cap and FIFO order`() {
        val items = listOf(
            entity(1, DownloadStatus.DOWNLOADING, 1),
            entity(4, DownloadStatus.QUEUED, 40),
            entity(2, DownloadStatus.QUEUED, 20),
            entity(3, DownloadStatus.QUEUED, 30)
        )
        val batch = DownloadQueuePolicy.pickNextEligibleBatch(items, maxConcurrent = 2)
        assertEquals(1, batch.size)
        assertEquals(2, batch[0].episodeNumber)
    }

    @Test
    fun `pickNextEligibleBatch returns empty when all slots busy`() {
        val items = listOf(
            entity(1, DownloadStatus.DOWNLOADING, 1),
            entity(2, DownloadStatus.DOWNLOADING, 2),
            entity(3, DownloadStatus.QUEUED, 3)
        )
        assertTrue(DownloadQueuePolicy.pickNextEligibleBatch(items, maxConcurrent = 2).isEmpty())
    }
}
