package com.huangguo.app.player.pool

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import okhttp3.OkHttpClient
import java.io.File

/**
 * Physically isolates permanent downloaded episodes (`NoOpCacheEvictor`) from
 * temporary 120MB streaming pre-cache (`LeastRecentlyUsedCacheEvictor`) so LRU
 * eviction never deletes user-downloaded episodes.
 */
@OptIn(UnstableApi::class)
object Media3Caches {
    private var dbProvider: StandaloneDatabaseProvider? = null
    private var offlineCache: SimpleCache? = null
    private var streamTempCache: SimpleCache? = null

    @Synchronized
    fun getDatabaseProvider(context: Context): StandaloneDatabaseProvider {
        return dbProvider ?: StandaloneDatabaseProvider(context.applicationContext).also {
            dbProvider = it
        }
    }

    @Synchronized
    fun getOfflineCache(context: Context): SimpleCache {
        return offlineCache ?: run {
            val dir = File(context.applicationContext.filesDir, "offline_media_cache").apply {
                if (!exists()) mkdirs()
            }
            SimpleCache(dir, NoOpCacheEvictor(), getDatabaseProvider(context)).also {
                offlineCache = it
            }
        }
    }

    @Synchronized
    fun getStreamTempCache(context: Context): SimpleCache {
        return streamTempCache ?: run {
            val dir = File(context.applicationContext.cacheDir, "stream_temp_cache").apply {
                if (!exists()) mkdirs()
            }
            SimpleCache(
                dir,
                LeastRecentlyUsedCacheEvictor(120L * 1024L * 1024L),
                getDatabaseProvider(context)
            ).also { streamTempCache = it }
        }
    }

    fun episodeCacheKey(dramaId: String, episodeNumber: Int): String =
        "hg_ep_${dramaId}_$episodeNumber"

    fun buildHttpDataSourceFactory(
        okHttpClient: OkHttpClient,
        headers: Map<String, String>
    ): OkHttpDataSource.Factory =
        OkHttpDataSource.Factory(okHttpClient).apply {
            if (headers.isNotEmpty()) {
                setDefaultRequestProperties(headers)
            }
        }

    /**
     * Read chain:
     * 1. Permanent offline cache (read-only)
     * 2. Temporary 120MB LRU streaming cache (read/write)
     * 3. Shared OkHttpDataSource network upstream
     */
    fun buildPlaybackDataSourceFactory(
        context: Context,
        okHttpClient: OkHttpClient,
        headers: Map<String, String>,
        bypassCache: Boolean = false
    ): DataSource.Factory {
        val httpFactory = buildHttpDataSourceFactory(okHttpClient, headers)
        if (bypassCache) return httpFactory

        val tempStreamFactory = CacheDataSource.Factory()
            .setCache(getStreamTempCache(context))
            .setUpstreamDataSourceFactory(httpFactory)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

        return CacheDataSource.Factory()
            .setCache(getOfflineCache(context))
            .setUpstreamDataSourceFactory(tempStreamFactory)
            .setCacheWriteDataSinkFactory(null) // Offline cache written strictly by DownloadService
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    fun buildMediaSource(
        context: Context,
        okHttpClient: OkHttpClient,
        streamUrl: String,
        headers: Map<String, String>,
        customCacheKey: String,
        bypassCache: Boolean = false
    ): MediaSource {
        val dsFactory = buildPlaybackDataSourceFactory(context, okHttpClient, headers, bypassCache)
        val mediaItem = MediaItem.Builder()
            .setUri(Uri.parse(streamUrl))
            .setCustomCacheKey(customCacheKey)
            .build()

        return if (streamUrl.contains(".m3u8", ignoreCase = true) ||
            streamUrl.contains("hls", ignoreCase = true)
        ) {
            HlsMediaSource.Factory(dsFactory)
                .setAllowChunklessPreparation(true)
                .createMediaSource(mediaItem)
        } else {
            ProgressiveMediaSource.Factory(dsFactory)
                .createMediaSource(mediaItem)
        }
    }
}
