package com.huangguo.app

import com.huangguo.app.core.database.DownloadEpisodeEntity
import com.huangguo.app.data.model.DownloadStatus
import com.huangguo.app.player.offline.DownloadQueuePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

import com.huangguo.app.player.offline.HlsPlaylistParser
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse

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

    @Test
    fun `hls parser resolves master playlist variants sorted by bandwidth`() {
        val master = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360
            low/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1280x720
            high/index.m3u8
        """.trimIndent()
        val parsed = HlsPlaylistParser.parse("https://cdn.example.com/vod/master.m3u8", master)
        assertTrue(parsed.isMaster)
        assertEquals(
            listOf(
                "https://cdn.example.com/vod/high/index.m3u8",
                "https://cdn.example.com/vod/low/index.m3u8"
            ),
            parsed.variantUris
        )
    }

    @Test
    fun `hls parser extracts aes-128 key, init map, byte ranges, and resolves relative segments`() {
        val media = """
            #EXTM3U
            #EXT-X-MEDIA-SEQUENCE:10
            #EXT-X-MAP:URI="init.mp4",BYTERANGE="720@0"
            #EXT-X-KEY:METHOD=AES-128,URI="/keys/k1.key",IV=0x0000000000000000000000000000000A
            #EXTINF:6.0,
            #EXT-X-BYTERANGE:1000@720
            seg1.m4s
            #EXTINF:6.0,
            #EXT-X-BYTERANGE:2000
            seg2.m4s
        """.trimIndent()
        val parsed = HlsPlaylistParser.parse("https://cdn.example.com/vod/720p/index.m3u8", media)
        assertFalse(parsed.isMaster)
        assertEquals("https://cdn.example.com/vod/720p/init.mp4", parsed.initMapUri)
        assertEquals(720L, parsed.initMapByteRange?.length)
        assertEquals(0L, parsed.initMapByteRange?.offset)
        assertEquals(2, parsed.segments.size)

        val s1 = parsed.segments[0]
        assertEquals("https://cdn.example.com/vod/720p/seg1.m4s", s1.uri)
        assertEquals(10L, s1.mediaSequence)
        assertEquals("AES-128", s1.key?.method)
        assertEquals("https://cdn.example.com/keys/k1.key", s1.key?.uri)
        assertEquals(1000L, s1.byteRange?.length)
        assertEquals(720L, s1.byteRange?.offset)

        val s2 = parsed.segments[1]
        assertEquals(11L, s2.mediaSequence)
        assertEquals(2000L, s2.byteRange?.length)
        assertEquals(1720L, s2.byteRange?.offset)

        val explicitIv = HlsPlaylistParser.buildIvBytes(s1.key?.ivHex, s1.mediaSequence)
        val seqIv = HlsPlaylistParser.buildIvBytes(null, 10L)
        assertArrayEquals(seqIv, explicitIv)
    }
}
