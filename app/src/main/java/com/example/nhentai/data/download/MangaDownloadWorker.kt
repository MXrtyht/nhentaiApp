package com.example.nhentai.data.download

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.example.nhentai.data.local.download.CURRENT_SCHEMA_VERSION
import com.example.nhentai.data.local.download.DownloadMeta
import com.example.nhentai.data.local.download.DownloadMetaStore
import com.example.nhentai.data.local.download.DownloadPageSize
import com.example.nhentai.data.local.download.DownloadPaths
import com.example.nhentai.data.local.download.DownloadTag
import com.example.nhentai.data.local.download.DownloadTitle
import com.example.nhentai.data.preferences.StoragePreferences
import com.example.nhentai.data.storage.StorageQuota
import com.example.nhentai.domain.model.GalleryPage
import com.example.nhentai.domain.repository.GalleryRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ConcurrentLinkedQueue
import com.example.nhentai.data.remote.interceptor.parseRetryAfterMillis
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Downloads one whole gallery.
 *
 * # Why the pages are fetched here rather than as separate work items
 *
 * One work item per page is the more resilient arrangement in principle -- a drop
 * in connectivity costs one page instead of the gallery. In practice WorkManager
 * runs as many workers as its executor allows, so a seventy-nine page gallery hit
 * the CDN as a fifty-way burst and started collecting `429`s, and the pages that
 * did land were then stuck behind a queue of retries.
 *
 * Keeping the loop here makes the concurrency something this class controls
 * directly. The trade is that an interrupted gallery restarts its *coordination*
 * on the next run -- but not its downloads: pages already on disk are skipped, so
 * the wasted work is one directory listing.
 */
@HiltWorker
class MangaDownloadWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val galleryRepository: GalleryRepository,
    private val paths: DownloadPaths,
    private val metaStore: DownloadMetaStore,
    private val reachability: ServerReachability,
    private val storagePreferences: StoragePreferences,
    private val storageQuota: StorageQuota,
    /**
     * Wakes the downloads screen's progress poller when this run ends.
     *
     * Carries no message: the outcome is visible on the card itself once the run
     * stops. Reported through this rather than WorkManager's own `output` because
     * nothing observes `output` -- the screen reads the filesystem, not the work
     * record.
     */
    private val events: DownloadEvents,
) : CoroutineWorker(context, params) {

    /**
     * Last time progress was written to WorkManager, in `System.nanoTime` terms.
     *
     * Guarded by its own lock because [downloadAll] publishes from as many
     * coroutines as the semaphore allows at once. Zero means "nothing written
     * yet", which lets the very first page through immediately.
     */
    private var lastProgressWriteNanos = 0L
    private val progressLock = Any()

    /**
     * True when at least [PROGRESS_INTERVAL_MS] has passed since the last write.
     *
     * A plain rate limit rather than a debounce: the caller publishes when this
     * says so and moves on, so no page is ever held waiting for a window to close,
     * and the counter it reports is always the live one.
     */
    private fun shouldPublishProgress(): Boolean = synchronized(progressLock) {
        val now = System.nanoTime()
        val elapsedMs = (now - lastProgressWriteNanos) / 1_000_000
        if (lastProgressWriteNanos != 0L && elapsedMs < PROGRESS_INTERVAL_MS) return false

        lastProgressWriteNanos = now
        true
    }

    /** Cached: the client keeps its pool and proxy setup. */
    private val downloadClient by lazy { reachability.downloadClient() }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val galleryId = inputData.getLong(KEY_GALLERY_ID, 0L)
        if (galleryId == 0L) return@withContext Result.failure()

        // Check the route before asking for anything.
        //
        // The gallery request itself goes through the app's shared client, which
        // allows 30 seconds per attempt -- right for something the user is waiting
        // on, but it means a dead route costs half a minute just to discover the
        // obvious. A quick probe against the same host with a short timeout answers
        // that in a couple of seconds, and when it fails there is no point starting
        // a download whose every request would fail the same way.
        if (!reachability.isReachable()) {
            Log.w(TAG, "server unreachable, not starting gallery $galleryId")
            // Pages from an earlier run may already be here. Without a record they
            // are invisible to the downloads screen -- occupied space with no way
            // to finish or remove it -- so one is written from what the folder
            // alone can say.
            ensureDescribable(galleryId)
            events.emit(DownloadEvent.Failed(galleryId, unreachable = true))
            pruneWorkIfDue()
            return@withContext Result.failure()
        }

        val detail = galleryRepository.getGalleryDetail(galleryId).getOrElse { error ->
            Log.w(TAG, "could not load gallery $galleryId", error)

            // The same distinction that governs the page loop applies here, and it
            // matters even more: this is the *first* request, so a dead route fails
            // it before any page is ever attempted. Retrying would cost the full
            // 30-second API timeout on every attempt, five times over, to learn what
            // is already known -- the server cannot be reached. Stopping here leaves
            // the gallery queued as resumable and returns control to the user, who
            // is the only one who can fix the connection.
            if (error.isConnectivityFailure()) {
                Log.w(TAG, "server unreachable, not retrying gallery $galleryId")
                ensureDescribable(galleryId)
                events.emit(DownloadEvent.Failed(galleryId, unreachable = true))
                pruneWorkIfDue()
                return@withContext Result.failure()
            }
            // Only a final failure is announced. A `retry` will run again, and
            // telling the user it broke while it is still being retried would be
            // reporting a decision nobody has made yet.
            val givingUp = runAttemptCount + 1 >= MAX_ATTEMPTS
            events.emit(
                DownloadEvent.Failed(galleryId, unreachable = false).takeIf { givingUp },
            )
            if (givingUp) pruneWorkIfDue()
            return@withContext retryOrFail()
        }

        // Deduplicate page numbers and reject empty page lists so malformed API
        // payloads neither double-count progress nor mark 0-page folders complete.
        val uniquePages = detail.pages.distinctBy { it.number }
        if (uniquePages.isEmpty()) {
            Log.w(TAG, "gallery $galleryId returned 0 pages, refusing to mark complete")
            ensureDescribable(galleryId)
            events.emit(DownloadEvent.Failed(galleryId, unreachable = false))
            pruneWorkIfDue()
            return@withContext Result.failure()
        }

        val totalPages = uniquePages.size
        val pageSizes = buildMap {
            for (page in uniquePages) {
                if (page.width > 0 && page.height > 0) {
                    put(page.number, DownloadPageSize(page.width, page.height))
                }
            }
        }
        val uniquePageNumbers = uniquePages.mapTo(HashSet(totalPages)) { it.number }

        // Work out what is still missing before publishing anything.
        //
        // The order matters. `setProgress` replaces the whole `Data`, so an update
        // that omitted the page count would *erase* it -- and a caller reading the
        // work info in that window would see no progress and fall back to walking
        // the folder. Counting first means the first update already carries the
        // real figure, including the pages an earlier run left behind.
        val onDisk = paths.existingPages(galleryId)
        val validPageNumbers = HashSet<Int>(onDisk.size)
        var presentPageBytes = 0L
        for ((pageNumber, file) in onDisk) {
            val len = file.length()
            if (len > 0L && pageNumber in uniquePageNumbers) {
                validPageNumbers.add(pageNumber)
                presentPageBytes += len
            }
        }
        val missing = uniquePages.filterNot { it.number in validPageNumbers }

        // Publish what the gallery is before fetching anything.
        //
        // The metadata file is only written once every page is in, so until then
        // the downloads screen has no way to know how long the bar should be --
        // it would sit on an indeterminate spinner for the whole transfer. The
        // page count, the title and how much is already on disk are all known at
        // this point, so they are reported through the work info.
        if (events.hasActiveObservers) {
            setProgress(
                progressData(
                    galleryId = galleryId,
                    pageCount = totalPages,
                    downloadedPages = validPageNumbers.size,
                    title = detail.prettyTitle,
                    thumbnailUrl = detail.thumbnailUrl,
                ),
            )
        }

        // Record the gallery *before* downloading any of it.
        //
        // This is the change that stops a half-finished gallery from vanishing.
        // Until the metadata existed only in the completion path, a run that ended
        // anywhere else -- a cancelled coroutine, a killed process, an early return
        // on a dead route -- left pages on disk that nothing could describe, so the
        // downloads screen showed nothing and the bytes could not be resumed or
        // deleted. Writing a partial record here means every page that lands from
        // now on already has a gallery attached to it.
        writeMeta(
            galleryId = galleryId,
            detail = detail,
            pageSizes = pageSizes,
            totalPages = totalPages,
            complete = false,
            presentPages = validPageNumbers.size,
            totalBytes = presentPageBytes,
        )

        Log.d(TAG, "gallery $galleryId: $totalPages pages, ${missing.size} to fetch")

        val outcome = downloadAll(
            galleryId = galleryId,
            pages = missing,
            totalPages = totalPages,
            initialPresentPages = validPageNumbers.size,
            initialPageBytes = presentPageBytes,
            title = detail.prettyTitle,
            thumbnailUrl = detail.thumbnailUrl,
        )

        // Every page present: write the metadata that makes the folder readable.
        if (outcome.failedPages.isEmpty()) {
            writeMeta(
                galleryId = galleryId,
                detail = detail,
                pageSizes = pageSizes,
                totalPages = totalPages,
                complete = true,
                presentPages = totalPages,
                totalBytes = outcome.totalPageBytes,
            )
            storageQuota.refreshAfterDownload()
            Log.d(TAG, "gallery $galleryId complete")
            // The one outcome the user cannot learn any other way: they are very
            // likely not on the downloads screen by the time this lands.
            events.emit(DownloadEvent.Completed(galleryId))
            pruneWorkIfDue()
            Result.success()
        } else {
            Log.w(
                TAG,
                "gallery $galleryId: ${outcome.failedPages.size} pages failed" +
                    if (outcome.unreachable) " (server unreachable, stopped early)" else "",
            )
            // Record the partial download before giving up on this run.
            //
            // Without this a gallery that was interrupted -- by a dropped
            // connection, by the system killing the worker, by the retry budget
            // running out -- leaves a folder of images and nothing else. The
            // downloads screen reads its list from the metadata, so those pages
            // would be invisible: megabytes on disk with no way to resume or
            // delete them. Writing a partial record makes the folder describable.
            writeMeta(
                galleryId = galleryId,
                detail = detail,
                pageSizes = pageSizes,
                totalPages = totalPages,
                complete = false,
                presentPages = outcome.completedPages,
                totalBytes = outcome.totalPageBytes,
            )

            if (outcome.unreachable) {
                // The server could not be reached at all. Retrying would be
                // pointless: WorkManager's network constraint only says "there is
                // a connection", and a route that drops anywhere past the radio
                // satisfies it while nothing can actually be fetched. Burning the
                // retry budget on that would also squander the allowance meant for
                // a genuine blip, and every attempt costs minutes of failing
                // requests. The download stops here and waits to be resumed by
                // hand from the downloads screen.
                Log.w(TAG, "gallery $galleryId: giving up until the server is reachable")
                events.emit(DownloadEvent.Failed(galleryId, unreachable = true))
                pruneWorkIfDue()
                Result.failure()
            } else {
                // Some pages failing is worth another run: the ones that succeeded
                // are skipped next time, so a retry only costs the stragglers.
                //
                // `Result.Failure` is internal to WorkManager, so the decision is
                // made on the same condition `retryOrFail` uses rather than by
                // inspecting the returned value.
                val givingUp = runAttemptCount + 1 >= MAX_ATTEMPTS
                // Announced only when this run is the last one; see the note in
                // the detail-loading path above.
                events.emit(
                    DownloadEvent.Failed(galleryId, unreachable = false).takeIf { givingUp },
                )
                if (givingUp) {
                    pruneWorkIfDue()
                    Result.failure()
                } else {
                    Result.retry()
                }
            }
        }
    }

    /**
     * Gives the folder a metadata file if it has pages but no record.
     *
     * The only thing that can go wrong from here is a page folder nobody can see,
     * so the check is deliberately narrow: metadata already present means an
     * earlier run described the gallery, and nothing here could say more than it
     * did. No pages means there is nothing to describe.
     *
     * What gets written is the minimum the downloads screen needs to draw a
     * resumable card: the id, and how many pages are there. The page *count* is
     * left at zero because it is only known from the API, and a zero count is what
     * makes the card show a preparing state rather than a wrong progress bar.
     */
    private suspend fun ensureDescribable(galleryId: Long) {
        if (paths.metaFile(galleryId).exists()) return

        val present = paths.existingPages(galleryId).count { it.value.length() > 0 }
        if (present == 0) return

        Log.d(TAG, "describing orphaned folder $galleryId ($present pages)")
        metaStore.write(
            DownloadMeta(
                schemaVersion = CURRENT_SCHEMA_VERSION,
                galleryId = galleryId,
                // Neither is recoverable without the API. The downloads screen
                // treats a blank media id as "no cover" and a zero page count as
                // "not started", which is exactly right for a folder whose
                // gallery was never fetched.
                mediaId = "",
                title = DownloadTitle(
                    english = "Gallery $galleryId",
                    japanese = null,
                    pretty = "Gallery $galleryId",
                ),
                pageCount = 0,
                downloadedPages = present,
                totalBytes = paths.galleryBytes(galleryId),
                completedAtEpochSeconds = 0,
            ),
        )
    }

    /**
     * Fetches [pages], at most [MAX_CONCURRENT_PAGES] at a time.
     *
     * # Why it can stop early
     *
     * When the server cannot be reached at all, every single page fails, and
     * without a guard the whole list is walked before anything notices. On a long
     * gallery that is hundreds of requests, each retried three times with a
     * backoff between, spent waiting on a route that does not exist.
     *
     * So consecutive failures are counted, and once [UNREACHABLE_THRESHOLD] in a
     * row have failed the rest are abandoned. The count resets on any success, so
     * a slow or flaky connection is not mistaken for a dead one -- only a run of
     * failures with nothing succeeding in between trips it.
     *
     * @return what could be fetched, and whether the run was cut short.
     */
    private suspend fun downloadAll(
        galleryId: Long,
        pages: List<GalleryPage>,
        totalPages: Int,
        initialPresentPages: Int,
        initialPageBytes: Long,
        title: String,
        thumbnailUrl: String,
    ): DownloadOutcome = runDownloadAll(
        pages = pages,
        initialPresentPages = initialPresentPages,
        initialPageBytes = initialPageBytes,
        unreachableThreshold = UNREACHABLE_THRESHOLD,
        maxConcurrentPages = MAX_CONCURRENT_PAGES,
        isStopped = { isStopped },
        acquireRate = { rate.acquire() },
        withPermit = { block -> permits.withPermit { block() } },
        fetchPage = { page -> fetchWithRetry(galleryId, page) },
        onProgress = { done ->
            // Rate-limited, not per page.
            //
            // `setProgress` writes to WorkManager's own database, and the downloads
            // screen only polls it every 500ms -- so a write per page is both more
            // I/O than the reader can use and a burst on the DB while a gallery is
            // arriving at two hundred pages a minute. Two pages finishing inside one
            // window collapse into one write, which is exactly the resolution the
            // ring is drawn at.
            //
            // The last page still gets through: the window is measured from the
            // previous write, so the count never lags more than one window behind,
            // and the completion path publishes the final figure regardless.
            if (events.hasActiveObservers && shouldPublishProgress()) {
                setProgress(
                    progressData(
                        galleryId = galleryId,
                        pageCount = totalPages,
                        downloadedPages = done,
                        title = title,
                        thumbnailUrl = thumbnailUrl,
                    ),
                )
            }
        },
    )

    /**
     * Fetches one page, retrying a few times before giving up.
     *
     * The retry lives here rather than in WorkManager because a single bad page
     * should not fail the whole gallery, and WorkManager's backoff applies per work
     * item -- which would mean restarting every page.
     *
     * @return the byte length written on success (`0L` if already present), or `-1L`
     *   when every attempt failed.
     */
    private suspend fun fetchWithRetry(galleryId: Long, page: GalleryPage): Long {
        val target = paths.pageFile(galleryId, page)
        if (target.exists() && target.length() > 0) return 0L

        repeat(PAGE_ATTEMPTS) { attempt ->
            try {
                target.parentFile?.mkdirs()
                val temp = File(target.parentFile, "${target.name}.part")
                val writtenBytes: Long
                try {
                    download(page.imageUrl, temp)

                    // The download can take a second, and the gallery may have been
                    // deleted during it. Without this check the rename would put a
                    // page back into a folder the user just removed -- and since
                    // `mkdirs` above recreated that folder, the result is a stray
                    // directory holding one or two pages and no metadata.
                    if (isStopped) throw Cancelled()

                    writtenBytes = commitDownloadedFile(temp, target)
                } finally {
                    if (temp.exists()) temp.delete()
                }
                return writtenBytes
            } catch (e: HttpStatusException) {
                Log.d(TAG, "page ${page.number} attempt $attempt failed: ${e.message}")
                val delayMs = downloadRetryDelayMs(
                    error = e,
                    attempt = attempt,
                    baseBackoffMs = BACKOFF_MS,
                    rateLimitBackoffMs = RATE_LIMIT_BACKOFF_MS,
                    maxRetryAfterMs = MAX_RETRY_AFTER_MS,
                ) ?: return -1L
                if (attempt < PAGE_ATTEMPTS - 1) {
                    if (isStopped) throw Cancelled()
                    delay(delayMs)
                    if (isStopped) throw Cancelled()
                }
            } catch (e: IOException) {
                // Non-HTTP I/O failures do not carry a status code or Retry-After header.
                Log.d(TAG, "page ${page.number} attempt $attempt failed: ${e.message}")

                // A connection that never opened will not open on a second try.
                // Return immediately without burning the remaining page retries so
                // the caller's consecutive-failure count reaches its threshold in
                // seconds; the retry loop below handles non-connectivity IOExceptions
                // (transient stream errors or local file I/O failures).
                if (e.isConnectivityFailure()) return -1L

                // Transient non-connectivity I/O failures back off linearly before retrying.
                // HTTP 429/5xx are handled above in catch (e: HttpStatusException).
                if (attempt < PAGE_ATTEMPTS - 1) {
                    if (isStopped) throw Cancelled()
                    delay(BACKOFF_MS * (attempt + 1))
                    if (isStopped) throw Cancelled()
                }
            }
        }
        return -1L
    }

    private fun download(url: String, destination: File) {
        val request = Request.Builder().url(url).build()
        // `downloadClient`, not the app's shared client: the shared one waits 30
        // seconds for a connection, which is right for an API call that the user is
        // waiting on but wrong for a page image. A batch of pages on a route that
        // has gone away would spend half an hour discovering that, whereas with a
        // short connect timeout the whole gallery gives up in seconds.
        downloadClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw HttpStatusException(code = response.code, retryAfterMs = parseRetryAfterMillis(response.header("Retry-After")), message = "HTTP ${response.code} for $url")
            val body = response.body
            writeValidatedStream(
                input = body.byteStream(),
                destination = destination,
                contentLength = body.contentLength(),
                url = url,
            )
        }
    }

    /**
     * Writes the gallery's metadata using already-tracked page counts and byte totals
     * so writing metadata never requires re-walking the gallery directory.
     */
    private suspend fun writeMeta(
        galleryId: Long,
        detail: com.example.nhentai.domain.model.GalleryDetail,
        pageSizes: Map<Int, DownloadPageSize>,
        totalPages: Int,
        complete: Boolean,
        presentPages: Int,
        totalBytes: Long,
    ) {
        val meta = DownloadMeta(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            pageSizes = pageSizes,
            galleryId = galleryId,
            mediaId = detail.mediaId,
            title = DownloadTitle(
                english = detail.title,
                japanese = detail.japaneseTitle,
                pretty = detail.prettyTitle,
            ),
            uploadDateEpochSeconds = detail.uploadDateEpochSeconds,
            favoriteCount = detail.favoriteCount,
            pageCount = totalPages,
            downloadedPages = if (complete) totalPages else presentPages,
            totalBytes = totalBytes,
            // Zero marks a gallery that was never finished; the downloads screen
            // uses that to sort finished work above work in progress.
            completedAtEpochSeconds = if (complete) System.currentTimeMillis() / 1000 else 0L,
            tags = detail.tags.map { tag ->
                DownloadTag(
                    id = tag.id,
                    type = tag.type.apiValue,
                    name = tag.name,
                    slug = tag.slug,
                )
            },
        )
        metaStore.write(meta)
    }

    /** Prunes finished WorkManager records on terminal outcomes, throttled to once a day. */
    private fun pruneWorkIfDue() {
        if (storagePreferences.shouldPruneWork()) {
            runCatching { WorkManager.getInstance(applicationContext).pruneWork() }
        }
    }

    /** Gives up after [MAX_ATTEMPTS] runs, otherwise asks WorkManager for another. */
    private fun retryOrFail(): Result =
        if (runAttemptCount + 1 >= MAX_ATTEMPTS) Result.failure() else Result.retry()

    companion object {
        const val KEY_GALLERY_ID = "gallery_id"

        /**
         * Progress keys published about the gallery being downloaded.
         *
         * [PROGRESS_DOWNLOADED_PAGES] is the one the downloads screen reads its
         * progress ring from. It is published as pages land rather than counted
         * from the filesystem by the repository, which used to walk the folder
         * twice a second per running download to get the same number.
         *
         * [KEY_GALLERY_ID] rides along on every update because WorkManager keeps
         * one `Data` object per request: a later `setProgress` replaces the whole
         * thing, so anything the reader needs must be in every call.
         */
        const val PROGRESS_PAGE_COUNT = "progress_page_count"
        const val PROGRESS_DOWNLOADED_PAGES = "progress_downloaded_pages"
        const val PROGRESS_TITLE = "progress_title"
        const val PROGRESS_THUMBNAIL = "progress_thumbnail"

        /**
         * Builds one progress update.
         *
         * A single function rather than `workDataOf` at each call site, because
         * every update has to carry the *complete* set of keys: WorkManager stores
         * one `Data` per request and replaces it wholesale, so an update that
         * omitted the title would erase it and the card would lose its name
         * halfway through the download.
         *
         * Null means "not known in this update", which is only true for the first
         * one (no pages yet) and the per-page ones (title already published).
         */
        fun progressData(
            galleryId: Long,
            pageCount: Int,
            downloadedPages: Int?,
            title: String?,
            thumbnailUrl: String?,
        ): androidx.work.Data = workDataOf(
            KEY_GALLERY_ID to galleryId,
            PROGRESS_PAGE_COUNT to pageCount,
            *(buildList {
                downloadedPages?.let { add(PROGRESS_DOWNLOADED_PAGES to it) }
                title?.let { add(PROGRESS_TITLE to it) }
                thumbnailUrl?.let { add(PROGRESS_THUMBNAIL to it) }
            }.toTypedArray()),
        )

        /**
         * Pages fetching at once.
         *
         * Two rather than three, and there are two limits pointing the same way.
         *
         * The CDN: three slots on a fast connection produced `429`s -- the burst
         * read as scraping -- and the cost of being throttled, a quarter of an hour
         * of nothing, dwarfs the extra half-minute a lower limit costs.
         *
         * The pipe: every byte of this traffic crosses a proxy the app does not
         * control. A burst a direct connection would shrug off leaves it queueing,
         * then slow, then gone, and the pages in flight fail with it. Which of the
         * two trips first is not visible from here and does not matter -- the limit
         * has to satisfy whichever is stricter.
         */
        private const val MAX_CONCURRENT_PAGES = 2

        /**
         * Requests issued per second, averaged.
         *
         * This, not the slot count, is the number that matters -- and it is the one
         * value that satisfies both limits at once. Two slots on a fast connection
         * would still issue ten requests a second, which is as true of what the
         * proxy has to forward as of what the CDN has to answer.
         *
         * Two per second is roughly the pace of someone paging through a gallery by
         * hand: slow enough not to look like scraping, and gentle enough that a
         * modest proxy keeps up.
         */
        private const val REQUESTS_PER_SECOND = 2

        /**
         * Shared across all concurrent gallery workers in this process so starting
         * multiple gallery downloads at once does not multiply CDN/proxy load.
         */
        private val permits = Semaphore(MAX_CONCURRENT_PAGES)

        /** Process-wide request pacing shared across concurrent gallery workers. */
        private val rate = TokenBucket(REQUESTS_PER_SECOND)

        /**
         * Consecutive page failures that mean the server cannot be reached.
         *
         * High enough that a handful of individually broken pages do not trip it,
         * low enough that a dead route is noticed within seconds rather than after
         * every page in the gallery has been tried and retried.
         *
         * This is the only mechanism that notices a route dying *mid-transfer*.
         * WorkManager's network constraint cannot: it reports that an interface is
         * up, which stays true when a proxy drops or an uplink goes away behind it.
         * Without this counter a gallery would walk its whole page list, three
         * attempts and a backoff each, before anything concluded that nothing was
         * getting through.
         *
         * The count is consecutive on purpose. A route that is merely flaky
         * succeeds often enough to reset it, and should not be abandoned.
         */
        private const val UNREACHABLE_THRESHOLD = 5

        /** Attempts per page before it is reported as failed. */
        private const val PAGE_ATTEMPTS = 3

        /** Wait before retrying an ordinary failure. Multiplied by the attempt. */
        private const val BACKOFF_MS = 1_000L

        /** Wait before retrying after a `429`, which asks for more patience. */
        private const val RATE_LIMIT_BACKOFF_MS = 3_000L

        /** Upper cap on a server-supplied `Retry-After` delay before giving up on a page. */
        private const val MAX_RETRY_AFTER_MS = 60_000L

        /**
         * Shortest gap between two progress writes to WorkManager.
         *
         * Matched to the downloads screen's poll interval: writing faster produces
         * updates that are never drawn, and every one of them is a database write
         * while pages are still arriving.
         */
        private const val PROGRESS_INTERVAL_MS = 500L

        /**
         * Attempts before the coordinator stops retrying.
         *
         * Configured with a 10-second exponential backoff base
         * (`DownloadRepositoryImpl.RETRY_BACKOFF_SECONDS`), so the waits between
         * five attempts are 10s, 20s, 40s and 80s -- two and a half minutes in
         * total.
         *
         * Once this budget is spent the gallery is left as a partial download in
         * the downloads screen, where resume replaces the exhausted request
         * instead of being ignored by it.
         */
        const val MAX_ATTEMPTS = 5

        private const val TAG = "MangaDownload"
    }
}

/**
 * Moves a fully downloaded [temp] file into [target]. When `renameTo` fails
 * (for example across filesystems), falls back to `copyTo` and removes any
 * partial [target] on failure before cleaning up [temp].
 */
internal fun commitDownloadedFile(
    temp: File,
    target: File,
    rename: (from: File, to: File) -> Boolean = { from, to -> from.renameTo(to) },
    copy: (from: File, to: File) -> File = { from, to -> from.copyTo(to, overwrite = true) },
): Long {
    if (rename(temp, target)) {
        return target.length()
    }
    val expectedBytes = temp.length()
    try {
        copy(temp, target)
        val actualBytes = target.length()
        if (actualBytes != expectedBytes) {
            if (target.exists()) target.delete()
            throw IOException(
                "Incomplete copy to ${target.name}: expected $expectedBytes bytes, got $actualBytes",
            )
        }
        return actualBytes
    } catch (e: IOException) {
        if (target.exists()) target.delete()
        throw e
    } finally {
        if (temp.exists()) temp.delete()
    }
}

/**
 * Streams an HTTP response body into [destination], rejecting empty or truncated
 * payloads and deleting any partial file before rethrowing.
 */
internal fun writeValidatedStream(
    input: InputStream,
    destination: File,
    contentLength: Long,
    url: String,
): Long {
    val written = try {
        destination.outputStream().use { out -> input.copyTo(out) }
    } catch (e: IOException) {
        if (destination.exists()) destination.delete()
        throw e
    }
    if (written <= 0L) {
        if (destination.exists()) destination.delete()
        throw IOException("Empty response body for $url")
    }
    if (contentLength > 0L && written != contentLength) {
        if (destination.exists()) destination.delete()
        throw IOException(
            "Incomplete response body for $url: expected $contentLength bytes, got $written",
        )
    }
    return written
}

internal class HttpStatusException(
    val code: Int,
    val retryAfterMs: Long? = null,
    override val message: String = "HTTP $code",
) : IOException(message)

/**
 * Computes the retry delay for an HTTP status failure, or null when the page
 * should not be retried (non-429 4xx responses, or a `Retry-After` exceeding
 * [maxRetryAfterMs]).
 */
internal fun downloadRetryDelayMs(
    error: HttpStatusException,
    attempt: Int,
    baseBackoffMs: Long,
    rateLimitBackoffMs: Long,
    maxRetryAfterMs: Long,
): Long? = when {
    error.code == 429 -> {
        val retryAfter = error.retryAfterMs
        when {
            retryAfter == null -> rateLimitBackoffMs
            retryAfter > maxRetryAfterMs -> null
            else -> retryAfter.coerceAtLeast(0L)
        }
    }
    error.code in 500..599 -> baseBackoffMs * (attempt + 1)
    else -> null
}

/** Bytes on disk for one gallery, used when writing the metadata. */
fun DownloadPaths.galleryBytes(galleryId: Long): Long {
    val dir: File = galleryDir(galleryId)
    if (!dir.exists()) return 0L
    return dir.walkTopDown()
        .filter { it.isFile && !isTransientFile(it) }
        .sumOf { it.length() }
}

/**
 * True when a request never got an answer because the route was not there.
 *
 * These are the failures a missing route produces -- no radio, no upstream, a proxy
 * that stopped listening. The app cannot tell those apart, and the cause does not
 * change what to do, so they are one case here. They are worth distinguishing from
 * a *response*, though: a refused connection or an unresolvable host will not fix
 * itself between two attempts a second apart, so retrying wastes time that the
 * caller could spend noticing the whole server is unreachable.
 *
 * An HTTP status is *not* one of these -- the server answered, so it is reachable,
 * and a 5xx or a 429 deserves the ordinary retry with backoff.
 *
 * Takes [Throwable] rather than [IOException] because the repository hands
 * failures back wrapped in an `ApiException.Network`.
 */
internal fun Throwable.isConnectivityFailure(): Boolean = when (this) {
    is java.net.UnknownHostException,
    is java.net.ConnectException,
    is java.net.NoRouteToHostException,
    is java.net.SocketTimeoutException,
    is java.net.SocketException,
    is javax.net.ssl.SSLException,
    -> true

    // The transport layer wraps the cause, and the repository wraps that again.
    is com.example.nhentai.data.remote.ApiException.Network ->
        cause?.isConnectivityFailure() ?: true

    else -> cause?.let { it != this && it.isConnectivityFailure() } ?: false
}

private const val DOWNLOAD_LOG_TAG = "MangaDownload"

/**
 * Thrown to stop the run when the request has been cancelled.
 *
 * Distinct from [ServerUnreachable]: this propagates out of `doWork` as a
 * cancellation rather than being swallowed, and nothing is written on the way
 * out -- the folder is being removed by whoever cancelled.
 */
private class Cancelled : Exception()

/** Thrown to cancel the remaining pages once the server is known to be down. */
private class ServerUnreachable : Exception()

/** What a run managed to fetch, and whether it was cut short. */
internal data class DownloadOutcome(
    val failedPages: List<Int>,
    /** True when the run was abandoned because nothing could be reached. */
    val unreachable: Boolean,
    /** Total valid pages present on disk after this run (prior + newly downloaded). */
    val completedPages: Int,
    /** Total bytes across all valid page files on disk for this gallery. */
    val totalPageBytes: Long,
)

/**
 * Executes the bounded worker pool for [pages], aborting remaining work once
 * [unreachableThreshold] consecutive failures occur. Uses a monotonic
 * [AtomicBoolean] so a late in-flight success resetting `consecutiveFailures`
 * cannot clear the unreachable abort flag.
 */
internal suspend fun runDownloadAll(
    pages: List<GalleryPage>,
    initialPresentPages: Int,
    initialPageBytes: Long,
    unreachableThreshold: Int,
    maxConcurrentPages: Int,
    isStopped: () -> Boolean,
    acquireRate: suspend () -> Unit,
    withPermit: suspend (block: suspend () -> Unit) -> Unit,
    fetchPage: suspend (GalleryPage) -> Long,
    onProgress: suspend (completedPages: Int) -> Unit = {},
): DownloadOutcome {
    val failed = ConcurrentLinkedQueue<Int>()
    val abortedAsUnreachable = AtomicBoolean(false)
    val consecutiveFailures = AtomicInteger(0)

    // How many pages and bytes are on disk, tracked in memory as the run proceeds
    // so writing metadata at completion or failure does not re-walk the directory.
    val completed = AtomicInteger(initialPresentPages)
    val downloadedBytes = AtomicLong(initialPageBytes)

    val queue = Channel<GalleryPage>(capacity = Channel.UNLIMITED)
    pages.forEach { queue.trySend(it) }
    queue.close()

    try {
        coroutineScope {
            // A fixed worker pool instead of one coroutine per page: a 700-page
            // gallery used to create 700 suspended coroutines before the first
            // page was requested. The process-wide permits still bound actual
            // page downloads to maxConcurrentPages across every worker.
            val workerCount = minOf(maxConcurrentPages, pages.size)
            repeat(workerCount) {
                launch {
                    for (page in queue) {
                        if (isStopped()) throw Cancelled()

                        // Rate first, then acquire a concurrency slot: waiting
                        // for the token bucket while holding a permit would
                        // waste one of the process-wide download slots.
                        acquireRate()
                        if (isStopped()) throw Cancelled()

                        withPermit {
                            // Checked again after taking the semaphore: the
                            // wait can be long on a busy run, and a cancelled
                            // download must not still issue the request.
                            if (isStopped()) throw Cancelled()

                            val writtenBytes = fetchPage(page)
                            if (writtenBytes < 0L) {
                                failed += page.number
                                val streak = consecutiveFailures.incrementAndGet()
                                Log.d(
                                    DOWNLOAD_LOG_TAG,
                                    "page ${page.number} failed ($streak in a row)",
                                )
                                if (streak >= unreachableThreshold) {
                                    abortedAsUnreachable.set(true)
                                    Log.w(
                                        DOWNLOAD_LOG_TAG,
                                        "$streak consecutive failures — server looks " +
                                            "unreachable, abandoning the remaining pages",
                                    )
                                    throw ServerUnreachable()
                                }
                            } else if (writtenBytes > 0L) {
                                // Anything that worked proves the route is alive.
                                consecutiveFailures.set(0)
                                downloadedBytes.addAndGet(writtenBytes)

                                // Publish the running count for the downloads
                                // screen. Two coroutines can finish at once (the
                                // semaphore allows it), so the increment is atomic
                                // and the value read back is whatever the last one
                                // left -- monotonic, never a step backwards.
                                val done = completed.incrementAndGet()
                                onProgress(done)
                            }
                        }
                    }
                }
            }
        }
    } catch (_: ServerUnreachable) {
        // Expected: the guard fired and cancelled the remaining work. The
        // pages that were in flight are simply part of the missing set.
    } catch (_: Cancelled) {
        // Expected: the request was cancelled. This one rethrows rather than
        // being swallowed -- `doWork` has to know not to write anything.
        throw kotlinx.coroutines.CancellationException("download cancelled")
    }

    return DownloadOutcome(
        failedPages = failed.toList(),
        unreachable = abortedAsUnreachable.get(),
        completedPages = completed.get(),
        totalPageBytes = downloadedBytes.get(),
    )
}
