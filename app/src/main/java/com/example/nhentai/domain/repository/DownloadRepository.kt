package com.example.nhentai.domain.repository

import com.example.nhentai.domain.model.DownloadProgress
import com.example.nhentai.domain.model.DownloadedGallery
import kotlinx.coroutines.flow.Flow

/**
 * Downloads, and the galleries already on disk.
 *
 * Two sources answer different questions and neither can answer the other's:
 * "what is downloaded" comes from the filesystem, because the files are what make
 * a gallery readable offline; "what is downloading" comes from WorkManager,
 * because only it knows what is queued.
 */
interface DownloadRepository {

    /** Every gallery on disk, most recently downloaded first. */
    fun downloadedGalleries(): Flow<List<DownloadedGallery>>

    /**
     * Galleries queued or in progress, with progress read from WorkManager's
     * published progress data (falling back to disk before the first update).
     *
     * Empty when nothing is running. Re-emits as lifecycle events arrive and
     * while active workers are transferring pages, staying completely idle when
     * no download is running.
     */
    fun activeDownloads(): Flow<List<DownloadProgress>>

    /**
     * Queues a gallery for download.
     *
     * Returns success once the work is queued, not when it has finished. A gallery
     * that is already complete is a no-op rather than an error.
     *
     * Fails when the server cannot be reached at all. That check happens *before*
     * queueing, so the caller learns immediately that nothing was started, instead
     * of finding out from a notification about a worker that ran and gave up. It is
     * also what keeps a device behind a dead proxy from burning through the
     * retry budget.
     *
     * @param restart true to replace any existing request for this gallery instead
     *   of leaving it alone. This is what makes a resumable card's play button work
     *   when the previous request is wedged -- see `DownloadRepositoryImpl.download`
     *   for why "leave it alone" is not enough on its own.
     */
    suspend fun download(galleryId: Long, restart: Boolean = false): Result<Unit>

    /** Stops a running download and removes whatever pages have landed. */
    suspend fun cancel(galleryId: Long): Result<Unit>

    /** Deletes a finished download from disk. */
    suspend fun delete(galleryId: Long): Result<Unit>

    /**
     * Deletes every download at once.
     *
     * Used by the storage section to free space in one step. Reading progress goes
     * with each folder, for the same reason it does on a single delete.
     */
    suspend fun deleteAll(): Result<Unit>

    /** How many galleries are on disk, for the storage summary. */
    suspend fun downloadedGalleriesCount(): Int

    /** True when [galleryId] is fully downloaded and readable offline. */
    suspend fun isDownloaded(galleryId: Long): Boolean

    /**
     * Re-reads the download folders for [downloadedGalleries].
     *
     * The list refreshes itself whenever this app writes, deletes or finishes
     * something, so a manual refresh is only needed when something outside the app
     * touched the folders.
     */
    suspend fun refreshDownloads()

    /** Total bytes occupied by everything downloaded. */
    suspend fun totalBytes(): Long

    /**
     * Single-pass disk summary of downloaded galleries and total bytes,
     * avoiding redundant directory walks when both figures are needed together.
     */
    suspend fun diskUsageSummary(): Pair<Long, Int> = totalBytes() to downloadedGalleriesCount()
}
