package com.example.nhentai.data.storage

import android.content.Context
import android.util.Log
import coil3.SingletonImageLoader
import com.example.nhentai.data.local.download.DownloadMetaStore
import com.example.nhentai.data.local.download.DownloadPaths
import com.example.nhentai.data.local.download.totalDownloadedBytes
import com.example.nhentai.data.preferences.StorageLimit
import com.example.nhentai.data.preferences.StoragePreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/** How much space the app occupies, split by what can be done about it. */
data class StorageUsage(
    /** Bytes of downloaded galleries. Deleting these costs the user real content. */
    val downloadsBytes: Long,
    /** Bytes of Coil's image cache. Deleting this costs nothing but a re-fetch. */
    val imageCacheBytes: Long,
    val thumbnailBytes: Long = 0,
) {
    val totalBytes: Long get() = downloadsBytes + imageCacheBytes + thumbnailBytes
}

/**
 * What happened when the quota was checked.
 *
 * Reported rather than thrown so the caller can decide how loud to be: exceeding
 * the limit on startup is a warning, while exceeding it on a download request is a
 * refusal, and both are ordinary outcomes.
 */
sealed interface QuotaCheck {

    /** Within the limit; the download may proceed. */
    data class Allowed(val usage: StorageUsage, val limit: StorageLimit) : QuotaCheck

    /**
     * The limit was exceeded and the image cache was cleared to make room.
     *
     * Reported so the UI can say so: silently deleting a few hundred megabytes
     * would leave the user wondering why their covers reload slowly.
     */
    data class FreedCache(
        val usageBefore: StorageUsage,
        val usageAfter: StorageUsage,
        val limit: StorageLimit,
    ) : QuotaCheck

    /**
     * Still over the limit after clearing the cache, so nothing was started.
     *
     * The only thing left to delete is the user's own downloads, which the app
     * never removes on its own.
     */
    data class Exceeded(val usage: StorageUsage, val limit: StorageLimit) : QuotaCheck {
        /** Bytes that would have to be freed for the limit to be met. */
        val overByBytes: Long get() = (usage.totalBytes - limit.bytes).coerceAtLeast(0)
    }
}

/**
 * Enforces [StoragePreferences.limit].
 *
 * # What the limit covers
 *
 * The image cache and the downloaded galleries. Both are large, both are the app's
 * own doing, and neither is a few kilobytes of irreplaceable state -- so counting
 * them together gives one number the user can act on.
 *
 * # Why clearing the cache comes first
 *
 * Of the two, only the cache is free to lose: the pages come back on the next
 * visit, and nothing the user chose is lost. Downloads are the opposite -- someone
 * spent minutes fetching them -- so they are never removed to satisfy a limit,
 * only reported as the thing standing in the way.
 */
@Singleton
class StorageQuota @Inject constructor(
    @ApplicationContext private val context: Context,
    private val paths: DownloadPaths,
    private val preferences: StoragePreferences,
    private val metaStore: DownloadMetaStore? = null,
    private val thumbnails: ArchiveThumbnailCache = ArchiveThumbnailCache(context, preferences),
) {

    /**
     * Current usage, measured from disk. Uses persisted `.meta.json` byte totals for
     * completed galleries to avoid per-page `stat()` calls on FUSE storage, and refreshes
     * [StoragePreferences.updateCachedDownloadedBytes] for future cold starts.
     */
    suspend fun measure(): StorageUsage = withContext(Dispatchers.IO) {
        val downloaded = paths.totalDownloadedBytes(metaStore)
        preferences.updateCachedDownloadedBytes(downloaded)
        StorageUsage(
            downloadsBytes = downloaded,
            imageCacheBytes = imageCacheBytes(),
            thumbnailBytes = thumbnails.size(),
        )
    }

    /**
     * Checks the quota, clearing the image cache if that is enough to fit.
     *
     * Called before a download is queued and once on startup. In both cases the
     * user has expressed no wish to delete anything, so the only thing removed is
     * the cache.
     */
    suspend fun check(): QuotaCheck = withContext(Dispatchers.IO) {
        val limit = preferences.currentLimit()
        val initial = measure()
        val before = if (initial.thumbnailBytes > 0L) {
            thumbnails.trim()
            initial.copy(thumbnailBytes = thumbnails.size())
        } else initial

        if (limit.isUnlimited || before.totalBytes <= limit.bytes) {
            if (initial != before) return@withContext QuotaCheck.FreedCache(initial, before, limit)
            return@withContext QuotaCheck.Allowed(before, limit)
        }

        // Clearing the cache cannot bring usage back within the limit when downloads
        // alone already exceed it; avoid wiping thumbnails only to return Exceeded.
        if (before.downloadsBytes > limit.bytes) {
            return@withContext QuotaCheck.Exceeded(before, limit)
        }

        // Over the limit, and the cache is the only part that is free to lose.
        if (before.imageCacheBytes > 0) {
            Log.i(
                TAG,
                "over ${limit.label} (${before.totalBytes} bytes); clearing image cache",
            )
            clearImageCache()

            // Clearing Coil's caches cannot change the download tree. Re-measuring
            // it here walked every gallery twice on each quota check (at startup
            // and on every download request); reuse the download total and refresh
            // only the O(1) cache journal size.
            val after = before.copy(imageCacheBytes = imageCacheBytes())
            if (after.totalBytes <= limit.bytes) {
                return@withContext QuotaCheck.FreedCache(initial, after, limit)
            }
            return@withContext QuotaCheck.Exceeded(after, limit)
        }

        QuotaCheck.Exceeded(before, limit)
    }

    suspend fun trimThumbnails() = thumbnails.trim()

    suspend fun refreshAfterDownload() {
        if (thumbnails.size() > 0L) {
            measure()
            thumbnails.trim()
        }
    }

    /** Drops both of Coil's caches; the disk one is what the size is about. */
    suspend fun clearImageCache() = withContext(Dispatchers.IO) {
        val loader = SingletonImageLoader.get(context)
        loader.memoryCache?.clear()
        loader.diskCache?.clear()
    }

    /**
     * Bytes held by Coil's disk cache.
     *
     * Read from the journal Coil maintains, which makes this O(1) where walking the
     * cache directory would be thousands of `stat`s.
     */
    private fun imageCacheBytes(): Long =
        SingletonImageLoader.get(context).diskCache?.size ?: 0L

    private companion object {
        const val TAG = "StorageQuota"
    }
}
