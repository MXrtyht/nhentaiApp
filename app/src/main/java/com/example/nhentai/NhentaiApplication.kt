package com.example.nhentai

import android.app.Application
import android.util.Log
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.decode.DataSource
import coil3.intercept.Interceptor
import coil3.request.SuccessResult
import coil3.memory.MemoryCache
import coil3.request.crossfade
import com.example.nhentai.data.preferences.StorageLimit
import com.example.nhentai.data.preferences.StoragePreferences
import com.example.nhentai.data.storage.DiskCacheBudgetResolver
import com.example.nhentai.di.AppStartup
import dagger.hilt.android.HiltAndroidApp
import okhttp3.OkHttpClient
import okhttp3.Dispatcher
import okio.Path.Companion.toOkioPath
import java.io.File
import javax.inject.Inject
import javax.inject.Named

/**
 * Application entry point.
 *
 * Implements [SingletonImageLoader.Factory] so Coil uses the media [OkHttpClient]
 * (sharing the base connection pool and carrying `User-Agent`, without API auth
 * credentials or per-path rate-limit tracking).
 */
@HiltAndroidApp
class NhentaiApplication :
    Application(),
    SingletonImageLoader.Factory,
    Configuration.Provider {

    @Inject
    @Named("mediaHttp")
    lateinit var mediaHttpClient: OkHttpClient

    @Inject
    lateinit var appStartup: AppStartup

    @Inject
    lateinit var storagePreferences: StoragePreferences

    /**
     * Builds the download workers with Hilt.
     *
     * `@HiltWorker` constructor injection only works if WorkManager is told to ask
     * Hilt for the instances; without this the workers are instantiated reflectively
     * and their injected dependencies are null at runtime.
     */
    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .setMinimumLoggingLevel(if (BuildConfig.DEBUG) android.util.Log.DEBUG else android.util.Log.WARN)
            .build()

    override fun onCreate() {
        super.onCreate()
        appStartup.initialize()
    }

    // Coil uses asynchronous calls. Share the media connection pool but keep the
    // thumbnail queue separate from API and download scheduling.
    private val imageHttpClient by lazy {
        mediaHttpClient.newBuilder()
            .dispatcher(Dispatcher().apply { maxRequestsPerHost = 16 })
            .build()
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components {
                add(Interceptor { chain ->
                    val result = chain.proceed()
                    if (result is SuccessResult && result.dataSource == DataSource.NETWORK) {
                        appStartup.imageCacheGrew()
                    }
                    result
                })
                add(
                    coil3.network.okhttp.OkHttpNetworkFetcherFactory(
                        callFactory = { imageHttpClient },
                    ),
                )
            }
            .memoryCache {
                MemoryCache.Builder()
                    .maxSizePercent(context, MEMORY_CACHE_FRACTION)
                    .build()
            }
            .diskCache {
                val cacheDirFile = DiskCacheBudgetResolver.cacheDir(this)
                DiskCache.Builder()
                    .directory(cacheDirFile.toOkioPath())
                    .maxSizeBytes(resolveDiskCacheMaxBytes(cacheDirFile))
                    .build()
            }
            .crossfade(true)
            .build()

    /**
     * Bounds Coil's LRU disk cache proportionally to the configured [StorageLimit]
     * (after subtracting existing downloaded bytes) while also respecting the
     * device partition's total capacity and remaining free space so it evicts
     * oldest entries smoothly instead of growing past the configured cap and
     * getting wiped all at once on cold start.
     *
     * Reads [StoragePreferences.cachedLimit] and [StoragePreferences.cachedDownloadedBytes]
     * from non-blocking snapshots and passes `existingCacheBytes = 0L` so cold-start
     * `ImageLoader` construction never blocks the main thread on DataStore I/O or
     * directory walks.
     */
    internal fun resolveDiskCacheMaxBytes(cacheDirFile: File): Long {
        val configuredLimit = runCatching {
            storagePreferences.cachedLimit()
        }.getOrDefault(StorageLimit.Default)

        val downloadedBytes = if (configuredLimit.isUnlimited) {
            0L
        } else {
            runCatching {
                storagePreferences.cachedDownloadedBytes()
            }.getOrDefault(0L)
        }

        val budget = DiskCacheBudgetResolver.resolve(
            configuredLimit = configuredLimit,
            downloadedBytes = downloadedBytes,
            cacheDirFile = cacheDirFile,
            existingCacheBytes = 0L,
        )
        Log.i(
            TAG,
            "DiskCache cap=${budget.effectiveMaxBytes / MIB} MiB " +
                "(source=${budget.constraintSource}, limit=${configuredLimit.label}, " +
                "downloaded=${downloadedBytes / MIB} MiB, budget=${budget.budgetCapBytes / MIB} MiB, " +
                "diskCap=${if (budget.totalSpaceCapBytes == Long.MAX_VALUE) "n/a" else "${budget.totalSpaceCapBytes / MIB} MiB"}, " +
                "freeCap=${if (budget.freeSpaceCapBytes == Long.MAX_VALUE) "n/a" else "${budget.freeSpaceCapBytes / MIB} MiB"})",
        )
        return budget.effectiveMaxBytes
    }

    /**
     * Scales the maximum disk cache ceiling proportionally for larger [StorageLimit]
     * tiers: small tiers (<= 1 GiB) can use up to 100% of their quota when no
     * downloads exist, while larger tiers (2 GiB..10 GiB) scale at 50% of the
     * configured quota (1 GiB..5 GiB) so downloads and cache share headroom evenly.
     */
    internal fun tierDiskCacheCeilingBytes(limitBytes: Long): Long =
        DiskCacheBudgetResolver.tierDiskCacheCeilingBytes(limitBytes)

    private companion object {
        const val TAG = "NhentaiApp"
        const val MIB = DiskCacheBudgetResolver.MIB

        /** Thumbnails dominate; 25% of the app heap is plenty and leaves room for the reader. */
        const val MEMORY_CACHE_FRACTION = 0.25
    }
}
