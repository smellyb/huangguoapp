package com.huangguo.app.player.offline

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import com.huangguo.app.core.database.DownloadEpisodeDao
import com.huangguo.app.core.database.DownloadEpisodeEntity
import com.huangguo.app.data.model.DownloadStatus
import com.huangguo.app.data.model.Drama
import com.huangguo.app.data.model.QualityPreference
import com.huangguo.app.data.repository.PlaybackRepository
import com.huangguo.app.player.pool.Media3Caches
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient

/**
 * Pure Kotlin queue scheduling policy verified in unit tests.
 */
object DownloadQueuePolicy {
    const val MAX_CONCURRENT_SUBMISSIONS = 2

    fun pickNextEligibleBatch(
        entities: List<DownloadEpisodeEntity>,
        maxConcurrent: Int = MAX_CONCURRENT_SUBMISSIONS
    ): List<DownloadEpisodeEntity> {
        val activeCount = entities.count { it.status == DownloadStatus.DOWNLOADING.value }
        val slotsLeft = (maxConcurrent - activeCount).coerceAtLeast(0)
        if (slotsLeft == 0) return emptyList()
        return entities
            .filter { it.status == DownloadStatus.QUEUED.value }
            .sortedBy { it.createdAt }
            .take(slotsLeft)
    }

    fun mapMedia3DownloadState(state: Int): DownloadStatus = when (state) {
        Download.STATE_COMPLETED -> DownloadStatus.COMPLETED
        Download.STATE_STOPPED -> DownloadStatus.PAUSED
        Download.STATE_FAILED -> DownloadStatus.FAILED
        Download.STATE_QUEUED -> DownloadStatus.QUEUED
        Download.STATE_DOWNLOADING, Download.STATE_RESTARTING -> DownloadStatus.DOWNLOADING
        else -> DownloadStatus.FAILED
    }
}

@OptIn(UnstableApi::class)
class OfflineDownloadCoordinator(
    private val context: Context,
    private val okHttpClient: OkHttpClient,
    private val downloadDao: DownloadEpisodeDao,
    private val playbackRepository: PlaybackRepository
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pumpMutex = Mutex()
    private val downloadManager: DownloadManager by lazy {
        DownloadEngine.getDownloadManager(context, okHttpClient)
    }

    @Volatile
    private var currentApiBase: String = ""
    @Volatile
    private var currentQuality: QualityPreference = QualityPreference.AUTO

    init {
        attachListenerAndRecover()
    }

    fun updateSettings(apiBaseUrl: String, quality: QualityPreference) {
        currentApiBase = apiBaseUrl
        currentQuality = quality
    }

    private fun attachListenerAndRecover() {
        downloadManager.addListener(object : DownloadManager.Listener {
            override fun onDownloadChanged(
                downloadManager: DownloadManager,
                download: Download,
                finalException: Exception?
            ) {
                val id = download.request.id
                val status = DownloadQueuePolicy.mapMedia3DownloadState(download.state)
                val pct = if (download.percentDownloaded >= 0f) download.percentDownloaded.coerceIn(0f, 100f) else 0f
                val err = if (status == DownloadStatus.FAILED) {
                    finalException?.message ?: "分片下载失败 (code=${download.failureReason})"
                } else null

                scope.launch {
                    downloadDao.updateProgress(
                        id = id,
                        status = status.value,
                        percent = pct,
                        bytes = download.bytesDownloaded,
                        total = download.contentLength.coerceAtLeast(0L),
                        error = err,
                        updatedAt = System.currentTimeMillis()
                    )
                    if (status == DownloadStatus.COMPLETED || status == DownloadStatus.FAILED || status == DownloadStatus.PAUSED) {
                        pumpQueue()
                    }
                }
            }

            override fun onDownloadRemoved(downloadManager: DownloadManager, download: Download) {
                scope.launch {
                    downloadDao.deleteById(download.request.id)
                    pumpQueue()
                }
            }
        })

        // Live progress polling while downloads are actively transferring
        scope.launch {
            while (isActive) {
                val activeList = downloadManager.currentDownloads
                    .filter { it.state == Download.STATE_DOWNLOADING }
                if (activeList.isNotEmpty()) {
                    val now = System.currentTimeMillis()
                    activeList.forEach { dl ->
                        val pct = if (dl.percentDownloaded >= 0f) dl.percentDownloaded.coerceIn(0f, 100f) else 0f
                        downloadDao.updateProgress(
                            id = dl.request.id,
                            status = DownloadStatus.DOWNLOADING.value,
                            percent = pct,
                            bytes = dl.bytesDownloaded,
                            total = dl.contentLength.coerceAtLeast(0L),
                            error = null,
                            updatedAt = now
                        )
                    }
                }
                delay(1_000L)
            }
        }
    }

    fun enqueueEpisode(drama: Drama, episodeNumber: Int, apiBaseUrl: String, quality: QualityPreference) {
        updateSettings(apiBaseUrl, quality)
        scope.launch {
            insertIfMissing(drama, episodeNumber)
            pumpQueue()
        }
    }

    fun enqueueAllEpisodes(drama: Drama, apiBaseUrl: String, quality: QualityPreference) {
        updateSettings(apiBaseUrl, quality)
        scope.launch {
            drama.episodes.forEach { ep ->
                insertIfMissing(drama, ep.number)
            }
            pumpQueue()
        }
    }

    fun pauseDownload(id: String) {
        scope.launch {
            runCatching {
                DownloadService.sendSetStopReason(
                    context,
                    HuangguoDownloadService::class.java,
                    id,
                    DownloadEngine.STOP_REASON_USER_PAUSED,
                    false
                )
            }
            val cur = downloadDao.getById(id) ?: return@launch
            downloadDao.upsert(cur.copy(status = DownloadStatus.PAUSED.value, updatedAt = System.currentTimeMillis()))
            pumpQueue()
        }
    }

    fun resumeDownload(id: String, apiBaseUrl: String, quality: QualityPreference) {
        updateSettings(apiBaseUrl, quality)
        scope.launch {
            val cur = downloadDao.getById(id) ?: return@launch
            downloadDao.upsert(
                cur.copy(
                    status = DownloadStatus.QUEUED.value,
                    errorMessage = null,
                    updatedAt = System.currentTimeMillis()
                )
            )
            pumpQueue()
        }
    }

    fun removeDownload(id: String) {
        scope.launch {
            runCatching {
                DownloadService.sendRemoveDownload(
                    context,
                    HuangguoDownloadService::class.java,
                    id,
                    false
                )
            }
            downloadDao.deleteById(id)
            pumpQueue()
        }
    }

    fun getOfflineCacheBytes(): Long = Media3Caches.getOfflineCache(context).cacheSpace

    private suspend fun insertIfMissing(drama: Drama, episodeNumber: Int) {
        val id = "${drama.id}:$episodeNumber"
        val existing = downloadDao.getById(id)
        if (existing != null && (existing.status == DownloadStatus.COMPLETED.value ||
                existing.status == DownloadStatus.DOWNLOADING.value ||
                existing.status == DownloadStatus.QUEUED.value)
        ) {
            return
        }
        val epTitle = drama.episodes.firstOrNull { it.number == episodeNumber }?.title ?: "第 $episodeNumber 集"
        val now = System.currentTimeMillis()
        downloadDao.upsert(
            DownloadEpisodeEntity(
                id = id,
                dramaId = drama.id,
                episodeNumber = episodeNumber,
                episodeTitle = epTitle,
                dramaTitle = drama.title,
                dramaPosterUrl = drama.posterUrl,
                streamUrl = "",
                status = DownloadStatus.QUEUED.value,
                percent = existing?.percent ?: 0f,
                bytesDownloaded = existing?.bytesDownloaded ?: 0L,
                totalBytes = existing?.totalBytes ?: 0L,
                errorMessage = null,
                createdAt = existing?.createdAt ?: now,
                updatedAt = now
            )
        )
    }

    /**
     * Resolves a fresh signed playback URL **just-in-time** immediately before handing each episode
     * to Media3 DownloadService, preventing batch queue token expiration (HTTP 403).
     */
    private suspend fun pumpQueue() = pumpMutex.withLock {
        val all = downloadDao.observeAll().first()
        val batch = DownloadQueuePolicy.pickNextEligibleBatch(all)
        for (item in batch) {
            val freshTicket = runCatching {
                playbackRepository.fetchEpisodePlayback(
                    baseUrl = currentApiBase,
                    dramaId = item.dramaId,
                    episodeNumber = item.episodeNumber,
                    forceRefresh = true
                )
            }.getOrNull()

            if (freshTicket == null || freshTicket.streamUrl.isBlank()) {
                downloadDao.updateProgress(
                    id = item.id,
                    status = DownloadStatus.FAILED.value,
                    percent = item.percent,
                    bytes = item.bytesDownloaded,
                    total = item.totalBytes,
                    error = "获取播放流鉴权失败，请检查网络后重试",
                    updatedAt = System.currentTimeMillis()
                )
                continue
            }

            val streamUrl = freshTicket.resolveUrlForQuality(currentQuality)
            DownloadEngine.registerHeadersForUrl(streamUrl, freshTicket.toHeaders())

            val customKey = Media3Caches.episodeCacheKey(item.dramaId, item.episodeNumber)
            val request = DownloadRequest.Builder(item.id, Uri.parse(streamUrl))
                .setCustomCacheKey(customKey)
                .build()

            downloadDao.upsert(
                item.copy(
                    streamUrl = streamUrl,
                    status = DownloadStatus.DOWNLOADING.value,
                    errorMessage = null,
                    updatedAt = System.currentTimeMillis()
                )
            )
            runCatching {
                DownloadService.sendAddDownload(
                    context,
                    HuangguoDownloadService::class.java,
                    request,
                    false
                )
            }.onFailure { err ->
                downloadDao.updateProgress(
                    id = item.id,
                    status = DownloadStatus.FAILED.value,
                    percent = item.percent,
                    bytes = item.bytesDownloaded,
                    total = item.totalBytes,
                    error = err.message ?: "启动下载服务失败",
                    updatedAt = System.currentTimeMillis()
                )
            }
        }
    }
}
