package com.huangguo.app.player.offline

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import com.huangguo.app.core.database.DownloadEpisodeDao
import com.huangguo.app.core.database.DownloadEpisodeEntity
import com.huangguo.app.core.util.suspendRunCatching
import com.huangguo.app.data.model.DownloadStatus
import com.huangguo.app.data.model.Drama
import com.huangguo.app.data.model.QualityPreference
import com.huangguo.app.data.repository.PlaybackRepository
import com.huangguo.app.player.pool.Media3Caches
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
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

private data class ActiveDownloadSnapshot(
    val id: String,
    val percent: Float,
    val bytesDownloaded: Long,
    val contentLength: Long
)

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
    private var progressPollingJob: Job? = null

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
        // Media3 DownloadManager listener & currentDownloads MUST be accessed on Main Looper.
        scope.launch(Dispatchers.Main.immediate) {
            suspendRunCatching {
                val dm = downloadManager
                dm.addListener(object : DownloadManager.Listener {
                    override fun onDownloadChanged(
                        downloadManager: DownloadManager,
                        download: Download,
                        finalException: Exception?
                    ) {
                        val id = download.request.id
                        val status = DownloadQueuePolicy.mapMedia3DownloadState(download.state)
                        val pct = if (download.percentDownloaded >= 0f) {
                            download.percentDownloaded.coerceIn(0f, 100f)
                        } else 0f
                        val err = if (status == DownloadStatus.FAILED) {
                            finalException?.message ?: "分片下载失败 (code=${download.failureReason})"
                        } else null

                        if (status == DownloadStatus.DOWNLOADING) {
                            ensureProgressPollingActive()
                        }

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
                            if (status == DownloadStatus.COMPLETED ||
                                status == DownloadStatus.FAILED ||
                                status == DownloadStatus.PAUSED
                            ) {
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

                    override fun onIdle(downloadManager: DownloadManager) {
                        stopProgressPolling()
                    }
                })

                reconcileOrphanedDownloads(dm)
            }
        }
    }

    /**
     * Reconciles Room rows stuck in DOWNLOADING after an abrupt process death against
     * Media3's currentDownloads so queue slots are never permanently leaked.
     */
    private suspend fun reconcileOrphanedDownloads(dm: DownloadManager) {
        val activeMap = withContext(Dispatchers.Main.immediate) {
            dm.currentDownloads.associateBy { it.request.id }
        }
        val persisted = withContext(Dispatchers.IO) { downloadDao.getAllOnce() }
        val now = System.currentTimeMillis()
        var hasActive = false
        for (entity in persisted) {
            if (entity.status == DownloadStatus.DOWNLOADING.value) {
                val live = activeMap[entity.id]
                if (live == null) {
                    // Check DownloadIndex for completed state, otherwise mark paused so user can resume
                    val indexed = withContext(Dispatchers.IO) {
                        runCatching { dm.downloadIndex.getDownload(entity.id) }.getOrNull()
                    }
                    val mapped = indexed?.let { DownloadQueuePolicy.mapMedia3DownloadState(it.state) }
                        ?: DownloadStatus.PAUSED
                    val targetStatus = if (mapped == DownloadStatus.DOWNLOADING) {
                        DownloadStatus.PAUSED
                    } else mapped
                    withContext(Dispatchers.IO) {
                        downloadDao.updateProgress(
                            id = entity.id,
                            status = targetStatus.value,
                            percent = indexed?.percentDownloaded?.coerceIn(0f, 100f) ?: entity.percent,
                            bytes = indexed?.bytesDownloaded ?: entity.bytesDownloaded,
                            total = indexed?.contentLength?.coerceAtLeast(0L) ?: entity.totalBytes,
                            error = if (targetStatus == DownloadStatus.PAUSED) "下载中断，点击继续" else entity.errorMessage,
                            updatedAt = now
                        )
                    }
                } else if (live.state == Download.STATE_DOWNLOADING) {
                    hasActive = true
                }
            }
        }
        if (hasActive) {
            ensureProgressPollingActive()
        }
    }

    private fun ensureProgressPollingActive() {
        if (progressPollingJob?.isActive == true) return
        progressPollingJob = scope.launch {
            while (isActive) {
                val snapshots = withContext(Dispatchers.Main.immediate) {
                    downloadManager.currentDownloads
                        .filter { it.state == Download.STATE_DOWNLOADING }
                        .map { dl ->
                            ActiveDownloadSnapshot(
                                id = dl.request.id,
                                percent = if (dl.percentDownloaded >= 0f) dl.percentDownloaded.coerceIn(0f, 100f) else 0f,
                                bytesDownloaded = dl.bytesDownloaded,
                                contentLength = dl.contentLength.coerceAtLeast(0L)
                            )
                        }
                }
                if (snapshots.isEmpty()) {
                    break
                }
                val now = System.currentTimeMillis()
                snapshots.forEach { snap ->
                    downloadDao.updateProgress(
                        id = snap.id,
                        status = DownloadStatus.DOWNLOADING.value,
                        percent = snap.percent,
                        bytes = snap.bytesDownloaded,
                        total = snap.contentLength,
                        error = null,
                        updatedAt = now
                    )
                }
                delay(1_000L)
            }
        }
    }

    private fun stopProgressPolling() {
        progressPollingJob?.cancel()
        progressPollingJob = null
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
            val existing = downloadDao.getById(id)
            runCatching {
                DownloadService.sendRemoveDownload(
                    context,
                    HuangguoDownloadService::class.java,
                    id,
                    false
                )
            }
            if (existing != null) {
                OfflineVideoExporter.deleteExportedFile(context, existing.dramaId, existing.episodeNumber)
            }
            downloadDao.deleteById(id)
            pumpQueue()
        }
    }

    suspend fun exportForExternalPlayer(entity: DownloadEpisodeEntity): Result<ExportedVideoResult> =
        withContext(Dispatchers.IO) {
            runCatching {
                val fallbackUrl = if (entity.streamUrl.isBlank()) {
                    runCatching {
                        downloadManager.downloadIndex.getDownload(entity.id)?.request?.uri?.toString()
                    }.getOrNull()
                } else null
                OfflineVideoExporter.exportEpisode(
                    context = context,
                    entity = entity,
                    fallbackStreamUrl = fallbackUrl
                )
            }
        }

    suspend fun getOfflineCacheBytes(): Long = withContext(Dispatchers.IO) {
        val cacheBytes = runCatching { Media3Caches.getOfflineCache(context).cacheSpace }.getOrDefault(0L)
        val exportedBytes = runCatching { OfflineVideoExporter.exportedDirSize(context) }.getOrDefault(0L)
        cacheBytes + exportedBytes
    }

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
        val all = downloadDao.getAllOnce()
        val batch = DownloadQueuePolicy.pickNextEligibleBatch(all)
        for (item in batch) {
            val freshTicket = suspendRunCatching {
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

            val isHls = Media3Caches.isHlsStream(streamUrl)
            val requestBuilder = DownloadRequest.Builder(item.id, Uri.parse(streamUrl))
            if (isHls) {
                requestBuilder.setMimeType(MimeTypes.APPLICATION_M3U8)
            } else {
                requestBuilder.setCustomCacheKey(Media3Caches.episodeCacheKey(item.dramaId, item.episodeNumber))
            }
            val request = requestBuilder.build()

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
                ensureProgressPollingActive()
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
