package com.huangguo.app.player.offline

import android.app.Notification
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.annotation.OptIn
import androidx.media3.common.util.NotificationUtil
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadNotificationHelper
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.Scheduler
import com.huangguo.app.HuangguoApplication
import com.huangguo.app.R
import com.huangguo.app.player.pool.Media3Caches
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

@OptIn(UnstableApi::class)
object DownloadEngine {
    const val CHANNEL_ID = "huangguo_downloads"
    const val FOREGROUND_NOTIFICATION_ID = 3001
    const val STOP_REASON_USER_PAUSED = 1

    private const val MAX_URL_HEADER_ENTRIES = 32
    private val hostHeaders = ConcurrentHashMap<String, Map<String, String>>()
    private val urlHeadersLock = Any()
    private val urlHeaders = object : LinkedHashMap<String, Map<String, String>>(MAX_URL_HEADER_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Map<String, String>>?): Boolean =
            size > MAX_URL_HEADER_ENTRIES
    }
    @Volatile
    private var downloadManager: DownloadManager? = null
    @Volatile
    private var notificationHelper: DownloadNotificationHelper? = null

    fun registerHeadersForUrl(streamUrl: String, headers: Map<String, String>) {
        if (headers.isEmpty()) return
        val host = runCatching { java.net.URI(streamUrl).host }.getOrNull().orEmpty()
        if (host.isNotBlank()) {
            hostHeaders[host] = headers
        }
        synchronized(urlHeadersLock) {
            urlHeaders[streamUrl] = headers
        }
    }

    private fun lookupHeaders(fullUrl: String, host: String): Map<String, String>? {
        val exact = synchronized(urlHeadersLock) { urlHeaders[fullUrl] }
        return exact ?: hostHeaders[host]
    }

    private fun buildDownloadOkHttpClient(baseClient: OkHttpClient): OkHttpClient {
        val headerInterceptor = Interceptor { chain ->
            val req = chain.request()
            val extra = lookupHeaders(req.url.toString(), req.url.host)
            if (extra.isNullOrEmpty()) {
                chain.proceed(req)
            } else {
                val builder = req.newBuilder()
                extra.forEach { (k, v) -> builder.header(k, v) }
                chain.proceed(builder.build())
            }
        }
        return baseClient.newBuilder()
            .addInterceptor(headerInterceptor)
            .build()
    }

    @Synchronized
    fun getDownloadManager(context: Context, okHttpClient: OkHttpClient): DownloadManager {
        return downloadManager ?: run {
            val appCtx = context.applicationContext
            val dlHttpClient = buildDownloadOkHttpClient(okHttpClient)
            val upstreamFactory = Media3Caches.buildHttpDataSourceFactory(dlHttpClient, emptyMap())
            DownloadManager(
                appCtx,
                Media3Caches.getDatabaseProvider(appCtx),
                Media3Caches.getOfflineCache(appCtx),
                upstreamFactory,
                Executors.newFixedThreadPool(3)
            ).apply {
                maxParallelDownloads = 2
                downloadManager = this
            }
        }
    }

    @Synchronized
    fun getNotificationHelper(context: Context): DownloadNotificationHelper {
        return notificationHelper ?: DownloadNotificationHelper(
            context.applicationContext,
            CHANNEL_ID
        ).also { notificationHelper = it }
    }
}

@OptIn(UnstableApi::class)
class HuangguoDownloadService : DownloadService(
    DownloadEngine.FOREGROUND_NOTIFICATION_ID,
    DEFAULT_FOREGROUND_NOTIFICATION_UPDATE_INTERVAL,
    DownloadEngine.CHANNEL_ID,
    R.string.download_channel_name,
    0
) {
    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationUtil.createNotificationChannel(
                this,
                DownloadEngine.CHANNEL_ID,
                R.string.download_channel_name,
                R.string.download_channel_desc,
                NotificationUtil.IMPORTANCE_LOW
            )
        }
    }

    override fun getDownloadManager(): DownloadManager {
        val app = applicationContext as HuangguoApplication
        return DownloadEngine.getDownloadManager(this, app.container.okHttpClient)
    }

    override fun getScheduler(): Scheduler? = null

    override fun getForegroundNotification(
        downloads: MutableList<Download>,
        notMetRequirements: Int
    ): Notification {
        return DownloadEngine.getNotificationHelper(this).buildProgressNotification(
            this,
            android.R.drawable.stat_sys_download,
            null,
            null,
            downloads,
            notMetRequirements
        )
    }
}
