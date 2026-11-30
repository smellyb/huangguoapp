package com.huangguo.app

import android.app.Application
import androidx.room.Room
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import com.huangguo.app.core.crypto.Dx150EdgeCrypto
import com.huangguo.app.core.crypto.ImageDecryptInterceptor
import com.huangguo.app.core.database.HuangguoDatabase
import com.huangguo.app.core.datastore.SettingsStore
import com.huangguo.app.core.network.ApiClient
import com.huangguo.app.core.network.PublishLinesClient
import com.huangguo.app.data.repository.CatalogRepository
import com.huangguo.app.data.repository.LibraryRepository
import com.huangguo.app.data.repository.PlaybackRepository
import com.huangguo.app.data.repository.UpdateRepository
import com.huangguo.app.player.offline.OfflineDownloadCoordinator
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okio.Path.Companion.toOkioPath
import java.util.concurrent.TimeUnit

class AppContainer(val application: Application) {
    val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    val okHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    val imageOkHttpClient: OkHttpClient by lazy {
        okHttpClient.newBuilder()
            .addInterceptor(ImageDecryptInterceptor())
            .build()
    }

    val apiClient: ApiClient by lazy { ApiClient(okHttpClient, json) }
    val edgeCrypto: Dx150EdgeCrypto by lazy { Dx150EdgeCrypto(okHttpClient, json) }
    val publishLinesClient: PublishLinesClient by lazy { PublishLinesClient(okHttpClient) }

    val database: HuangguoDatabase by lazy {
        Room.databaseBuilder(
            application,
            HuangguoDatabase::class.java,
            "huangguo_native_v3.db"
        ).fallbackToDestructiveMigration(dropAllTables = true).build()
    }

    val settingsStore: SettingsStore by lazy { SettingsStore(application, json) }

    val catalogRepository: CatalogRepository by lazy {
        CatalogRepository(application, apiClient)
    }

    val playbackRepository: PlaybackRepository by lazy {
        PlaybackRepository(apiClient, edgeCrypto)
    }

    val libraryRepository: LibraryRepository by lazy {
        LibraryRepository(database, json)
    }

    val updateRepository: UpdateRepository by lazy {
        UpdateRepository(apiClient)
    }

    val downloadCoordinator: OfflineDownloadCoordinator by lazy {
        OfflineDownloadCoordinator(
            context = application,
            okHttpClient = okHttpClient,
            downloadDao = database.downloadEpisodeDao(),
            playbackRepository = playbackRepository
        )
    }
}

class HuangguoApplication : Application(), SingletonImageLoader.Factory {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components {
                add(OkHttpNetworkFetcherFactory(callFactory = { container.imageOkHttpClient }))
            }
            .memoryCache {
                MemoryCache.Builder()
                    .maxSizePercent(context, 0.25)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("coil_cover_cache").toOkioPath())
                    .maxSizeBytes(150L * 1024 * 1024)
                    .build()
            }
            .build()
}
