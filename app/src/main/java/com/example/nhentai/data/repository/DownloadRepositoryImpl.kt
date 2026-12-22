package com.example.nhentai.data.repository

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkQuery
import androidx.work.workDataOf
import com.example.nhentai.data.download.DownloadEvent
import com.example.nhentai.data.download.DownloadEvents
import com.example.nhentai.data.download.MangaDownloadWorker
import com.example.nhentai.data.download.ServerReachability
import com.example.nhentai.data.download.galleryBytes
import com.example.nhentai.data.local.download.DownloadMeta
import com.example.nhentai.data.local.download.DownloadMetaStore
import com.example.nhentai.data.local.download.DownloadPaths
import com.example.nhentai.data.local.download.DownloadTitle
import com.example.nhentai.data.local.download.deleteGallery
import com.example.nhentai.data.local.download.diskUsageSummaryBlocking
import com.example.nhentai.data.local.download.totalDownloadedBytes
import com.example.nhentai.data.preferences.ReadingProgressStore
import com.example.nhentai.data.preferences.StoragePreferences
import com.example.nhentai.data.storage.QuotaCheck
import com.example.nhentai.data.storage.StorageQuota
import com.example.nhentai.domain.model.DownloadProgress
import com.example.nhentai.domain.model.DownloadedGallery
import com.example.nhentai.domain.model.DownloadedTag
import com.example.nhentai.domain.model.TagKind
import com.example.nhentai.domain.repository.DownloadRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Default [DownloadRepository].
 *
 * Enqueues a single [MangaDownloadWorker] per gallery, surfaces active progress
 * from WorkManager's published progress `Data` (falling back to the filesystem
 * only before the worker's first update), and reads saved/resumable galleries
 * from disk on subscription and change signals.
 */
@Singleton
class DownloadRepositoryImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val paths: DownloadPaths,
    private val metaStore: DownloadMetaStore,
    private val images: ImageUrlBuilderProvider,
    private val reachability: ServerReachability,
    private val readingProgress: ReadingProgressStore,
    private val storagePreferences: StoragePreferences,
    private val storageQuota: StorageQuota,
    /** Wakes the progress poller; the worker reports its own end. */
    private val events: DownloadEvents,
) : DownloadRepository {

    private val workManager: WorkManager get() = WorkManager.getInstance(context)

    /**
     * Fires when the contents of the download folders change.
     *
     * A conflating broadcast rather than a state: a listener only needs to know
     * that "something changed", and firing twice for two pages in the same instant
     * should cost one re-read, not two. `extraBufferCapacity` lets a signal emitted
     * while nothing is listening be delivered to the next subscriber instead of
     * being dropped.
     */
    private val changes = MutableSharedFlow<Unit>(
        extraBufferCapacity = 8,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /**
     * Every gallery on disk, finished ones first and then whatever is resumable.
     *
     * # Why this is driven by a signal rather than by a scan
     *
     * The list used to be read once, when the screen subscribed. That produced the
     * most confusing bug in this feature: a gallery downloaded while the screen was
     * open appeared to vanish the moment it finished. The gallery is only readable
     * once its metadata is written, which happens at the very end, so the one read
     * had happened before there was anything to read -- and nothing was going to
     * read again.
     *
     * A ticker would fix it, but it would scan every gallery folder on a schedule
     * whether anything changed or not. Instead the list is read once on subscription
     * and then re-read only when something says it changed ([changes]). Nothing here
     * scans on a timer: a dormant screen costs nothing, and the one gap a timer
     * would have covered -- folders touched by something outside this app -- is what
     * the refresh button is for.
     */
    @OptIn(kotlinx.coroutines.FlowPreview::class)
    override fun downloadedGalleries(): Flow<List<DownloadedGallery>> =
        // Emit the initial snapshot directly before `debounce` rather than seeding
        // `changes`: the first read has to happen immediately so a screen opening
        // does not wait 150ms and render an empty frame first.
        flow {
            emit(snapshotOnDisk())
            emitAll(changes.debounce(SIGNAL_DEBOUNCE_MS).map { snapshotOnDisk() })
        }
            // A change signal fires for a page landing as well as for a gallery
            // finishing; without this the grid would rebuild on every page.
            .distinctUntilChanged()
            .flowOn(Dispatchers.IO)

    /**
     * Reads the download folders.
     *
     * Driven by the folders themselves, not by the metadata files. A gallery whose
     * run was interrupted can end up with pages and no record of them, and reading
     * through the metadata would make those pages invisible: space taken up with no
     * way to finish or remove them, which is the one outcome worth avoiding here.
     * Listing the folders means every byte on disk has a card.
     */
    private fun snapshotOnDisk(): List<DownloadedGallery> {
        val root = paths.root
        val folders = root.listFiles().orEmpty().filter { it.isDirectory }

        return folders
            .mapNotNull { dir ->
                val galleryId = dir.name.toLongOrNull() ?: return@mapNotNull null

                // Fast path for completed galleries: trust persisted `.meta.json`
                // counts/size (matching `diskUsageSummaryBlocking`) and only pick
                // the lowest page filename for the cover without stat()ing every page.
                val meta = metaStore.readNow(galleryId)
                if (meta != null && meta.completedAtEpochSeconds > 0L && meta.totalBytes > 0L) {
                    val cover = firstPageFileByName(dir) ?: return@mapNotNull null
                    return@mapNotNull meta.toDomain(cover, meta.downloadedPages)
                }

                val pagesMap = paths.existingPages(galleryId)
                var onDisk = 0
                var cover: File? = null
                var lowestCoverPage = Int.MAX_VALUE
                var folderBytes = 0L

                for ((pageNumber, file) in pagesMap) {
                    val length = file.length()
                    if (length > 0L) {
                        onDisk++
                        folderBytes += length
                        if (pageNumber < lowestCoverPage) {
                            lowestCoverPage = pageNumber
                            cover = file
                        }
                    }
                }
                if (onDisk == 0) return@mapNotNull null

                if (meta != null) {
                    meta.toDomain(cover, onDisk)
                } else {
                    val metaLength = paths.metaFile(galleryId)
                        .takeIf { it.isFile }
                        ?.length()
                        ?: 0L
                    orphanedGallery(galleryId, onDisk, cover, folderBytes + metaLength)
                }
            }
            .sortedWith(
                // Finished galleries first, then those still in progress, each
                // group newest first. A partial download has no completion time, so
                // ordering purely by that would scatter it unpredictably.
                compareByDescending<DownloadedGallery> { it.isComplete }
                    .thenByDescending { it.completedAt },
            )
    }

    /**
     * A gallery assembled from its folder alone.
     *
     * Represents pages left behind by a run that never wrote a record. The page
     * count is reported as zero because the real one only exists in the API
     * response, and inventing one would draw a progress bar against a made-up
     * total. The downloads screen treats zero as "not known yet", which is the
     * honest reading and still offers to resume.
     */
    private fun orphanedGallery(
        galleryId: Long,
        pagesOnDisk: Int,
        coverFile: File?,
        totalBytes: Long,
    ): DownloadedGallery =
        DownloadedGallery(
            galleryId = galleryId,
            mediaId = "",
            title = "Gallery $galleryId",
            pageCount = 0,
            downloadedPages = pagesOnDisk,
            // Counted in the same directory scan: there is no metadata to read a
            // size from, and the folder is the only source anyway.
            totalBytes = totalBytes,
            completedAt = 0,
            tags = emptyList(),
            coverFile = coverFile,
        )

    /**
     * Signals that what is on disk has changed.
     *
     * Emitted by this repository after it writes or deletes something, and by the
     * worker when it finishes a gallery -- including a partial one.
     */
    fun notifyDiskChanged() {
        changes.tryEmit(Unit)
    }

    /**
     * Forces the next read of [downloadedGalleries] to come from disk.
     *
     * Used by the manual refresh. Everything this app writes already announces
     * itself, so the only reason to ask for a re-read is that something *else*
     * touched the folders.
     */
    override suspend fun refreshDownloads() {
        notifyDiskChanged()
    }

    /**
     * Galleries being downloaded, re-emitted as their pages land.
     *
     * # Why this asks WorkManager rather than remembering what it queued
     *
     * The set of running downloads used to be a field that [download] added to
     * and removed from. That broke in the most ordinary way possible: the caller
     * of [download] is a view model, leaving the screen cancels its scope, and
     * the coroutine's `finally` then removed the id -- while the worker, which is
     * what actually does the fetching, carried on downloading happily into the
     * background. The screen then reported "no downloads" for a gallery that was
     * half on disk.
     *
     * WorkManager outlives every view model, so it is asked instead. It already
     * knows which galleries are queued, and the coordinator has published the page
     * count, so no separate bookkeeping is needed.
     *
     * # When it looks
     *
     * Only when something could have changed the answer, and it is told so by
     * `DownloadEvents.lifecycle`: a download started, finished, failed or was
     * cancelled. WorkManager cannot push any of that here -- it has no callback
     * for "this work item changed state" -- so the signal has to come from
     * whoever queues and finishes the work, which is this class and the worker.
     *
     * # Why not a timer
     *
     * It used to tick: 500ms while something was running, 1s when nothing was.
     * The running case earns its interval, because the ring on the card is meant
     * to track the transfer. The idle case never did. A tick is a
     * `getWorkInfosByTag` query over WorkManager's own database, and it returns
     * *every* record carrying [DOWNLOAD_TAG] -- completed and failed ones are only
     * pruned after ninety days -- so a device with a few dozen past downloads paid
     * for all of them, once a second, for as long as the grid was on screen and
     * nothing was happening at all.
     *
     * With the signal the flow does nothing whatsoever while idle. It is not a
     * shorter timer, it is no timer: a screen that is open with nothing running
     * costs nothing until a download is queued, at which point [download] emits
     * `Started` and this wakes once.
     */
    override fun activeDownloads(): Flow<List<DownloadProgress>> = channelFlow {
        events.registerObserver()
        try {
            // Kept local to this collection rather than as a field: two collectors
            // would otherwise share the set and each would see the other's transitions.
            var lastRunningIds = emptySet<Long>()

            // Conflated: a burst of events should collapse into one reload, and the
            // reload always reads the current state anyway.
            val reloads = Channel<Unit>(Channel.CONFLATED)

            // The first answer has to arrive without waiting for an event: a screen
            // that opened while a download was already running must not show an empty
            // grid until the next page lands.
            reloads.trySend(Unit)

            launch {
                events.lifecycle.collect { reloads.send(Unit) }
            }

            // The heartbeat runs only while something is actually transferring.
            //
            // It cannot simply run always and check: `hasRunningDownloads` is itself a
            // tag query, so a fixed tick would cost the very query it exists to avoid,
            // only to decide not to reload. Instead the ticker is started by a reload
            // that found work in progress and cancelled by one that found none, so an
            // idle screen issues no queries at all.
            var heartbeat: Job? = null
            var heartbeatIntervalMs = 0L

            // `for (ignored in reloads)` would warn about an unused binding; the
            // channel carries no value, only the fact that a reload is due.
            while (true) {
                reloads.receive()
                val running = runningCoordinatorIds()
                val runningIds = running.mapTo(HashSet()) { it.galleryId }

                // A gallery that has stopped running has either finished or given up;
                // either way it now has metadata to read. This is checked here rather
                // than by remembering the previous tick, because there are no ticks.
                if (lastRunningIds.any { it !in runningIds }) {
                    notifyDiskChanged()
                }
                lastRunningIds = runningIds

                send(running.mapNotNull { entry -> progressFor(entry.galleryId, entry.info) })

                // Start, tune, or stop the ticker to match what was just found.
                if (runningIds.isEmpty()) {
                    heartbeat?.cancel()
                    heartbeat = null
                    heartbeatIntervalMs = 0L
                } else {
                    val desiredIntervalMs = if (running.any { it.state == WorkInfo.State.RUNNING }) {
                        POLL_INTERVAL_MS
                    } else {
                        QUEUED_POLL_INTERVAL_MS
                    }
                    if (heartbeat?.isActive != true || heartbeatIntervalMs != desiredIntervalMs) {
                        heartbeat?.cancel()
                        heartbeatIntervalMs = desiredIntervalMs
                        heartbeat = launch {
                            while (true) {
                                delay(desiredIntervalMs)
                                reloads.send(Unit)
                            }
                        }
                    }
                }
            }
        } finally {
            events.unregisterObserver()
        }
    }
        // Reloads happen for every lifecycle event and every tick while something
        // runs; most of them find the same numbers. Passing those through would
        // rebuild the grid for no reason, which on a list of covers is visible as
        // flicker.
        .distinctUntilChanged()
        .flowOn(Dispatchers.IO)

    override suspend fun download(galleryId: Long, restart: Boolean): Result<Unit> =
        withContext(Dispatchers.IO) {
        if (isCompleteOnDisk(galleryId)) {
            return@withContext Result.success(Unit)
        }

        // Short-circuit duplicate requests when a coordinator is already active
        // so double-taps do not re-probe reachability, clear Coil's cache via
        // quota checks, or emit duplicate Started notices.
        if (!restart && isCoordinatorActive(galleryId)) {
            return@withContext Result.success(Unit)
        }

        // Check the route before queueing anything.
        //
        // Queueing first and letting the worker discover an unreachable server
        // would mean the caller gets `success` for something that is about to
        // fail, and the failure would surface minutes later somewhere the user is
        // not looking. Probing here costs a few seconds in the bad case, nothing
        // noticeable in the good one, and lets this return a real error.
        if (!reachability.isReachable()) {
            Log.w(TAG, "not queueing $galleryId: server unreachable")
            // `SocketTimeoutException`, not a plain `IOException`.
            //
            // The UI decides how to word this from the *exception type*; see
            // `Throwable.toDownloadMessage` in DetailViewModel. A bare
            // `IOException` matches none of the four connectivity subtypes it
            // looks for, so this path -- the one that exists precisely to say
            // "cannot reach the server" -- was the one case that fell through to
            // the generic "could not start the download" wording.
            //
            // The alternative, widening the UI's `when` to catch any `IOException`,
            // was rejected: it would make a serialisation fault or a full disk read
            // as a network problem. The narrowing there is deliberate, so the
            // exception thrown here has to fit it.
            //
            // `SocketTimeoutException` is the honest one of the four: the probe gave
            // up waiting on a route that answered nothing.
            return@withContext Result.failure(
                SocketTimeoutException("Server unreachable \u2014 check your connection or proxy"),
            )
        }

        // Refuse rather than start something that cannot fit.
        //
        // `storageQuota.check()` may first clear Coil's image cache -- the only
        // cache it is allowed to drop without permission -- and then reports
        // whether the download still cannot fit. If it still cannot, only the user
        // can fix it by deleting downloads or raising the limit.
        val quota = storageQuota.check()
        if (quota is QuotaCheck.Exceeded) {
            Log.w(TAG, "not queueing $galleryId: storage limit reached")
            // Same reasoning as the probe above: the type is what the UI reads.
            // `IllegalStateException` is not one of the connectivity failures, so
            // the detail screen maps it to its generic "could not start download"
            // notice rather than repeating this English sentence.
            return@withContext Result.failure(
                IOException(
                    "Storage limit reached \u2014 delete a download or raise the limit",
                ),
            )
        }

        val pauseOnLowBattery = storagePreferences.currentPauseDownloadsOnLowBattery()
        val request = OneTimeWorkRequestBuilder<MangaDownloadWorker>()
            .setInputData(workDataOf(MangaDownloadWorker.KEY_GALLERY_ID to galleryId))
            .addTag(DOWNLOAD_TAG)
            .addTag("$GALLERY_TAG_PREFIX$galleryId")
            .setBackoffCriteria(
                BackoffPolicy.EXPONENTIAL,
                RETRY_BACKOFF_SECONDS,
                TimeUnit.SECONDS,
            )
            .setConstraints(
                Constraints.Builder()
                    // Deliberately not `UNMETERED`: a download is something the user
                    // asked for, so it should run on whatever connection they are
                    // on. Background prefetch is the one that watches the data plan.
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .setRequiresBatteryNotLow(pauseOnLowBattery)
                    .build(),
            )
            // One gallery, one download at a time; a second tap while it is running
            // should not queue a duplicate coordinator.
            .build()

        runCatching {
            // `ExistingWorkPolicy.KEEP` -- the right default -- silently ignores
            // the new request when one already exists, preventing a second tap
            // on a running download from queueing a duplicate coordinator.
            //
            // When `restart` is true (e.g. a download stuck in ENQUEUED or being
            // explicitly resumed), `ExistingWorkPolicy.REPLACE` atomically cancels
            // and replaces any existing work record in a single database step,
            // avoiding the race between an async `cancelUniqueWork` and a
            // subsequent `KEEP` enqueue. Already-downloaded pages on disk are
            // preserved and skipped by the replacement worker.
            workManager
                .beginUniqueWork(
                    coordinatorName(galleryId),
                    if (restart) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
                    request,
                )
                .enqueue()

            // Signals here rather than from the worker: this is the moment the
            // card should appear, and the worker may not start for minutes if the
            // network constraint is unmet.
            //
            // The banner goes up now for the same reason. A download queued behind
            // an unmet network constraint has no other acknowledgement -- the card
            // is on a screen the user may have already left.
            events.emit(DownloadEvent.Started(galleryId))
        }.onFailure { Log.w(TAG, "could not queue $galleryId", it) }
    }

    /**
     * Stops a running download, then removes what it wrote.
     *
     * The ordering matters and so does the wait: `cancelUniqueWork` only *signals*
     * the worker, which may be mid-request. Deleting the folder immediately would
     * let that in-flight page finish and `mkdirs` the directory back into
     * existence, leaving a stray folder holding one or two pages. Awaiting the
     * cancellation drains that window, so the folder is gone when this returns.
     *
     * The await is bounded: a worker stuck in a blocked network call cannot hold
     * the deletion forever, and the leftover-page case is merely untidy, not
     * harmful.
     */
    private suspend fun cancelAndAwait(galleryId: Long) {
        val operation = workManager.cancelUniqueWork(coordinatorName(galleryId))
        withContext(Dispatchers.IO) {
            runCatching {
                operation.result.get(CANCEL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            }
        }
    }

    override suspend fun cancel(galleryId: Long): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            cancelAndAwait(galleryId)
            // Remove the pages too: a cancelled download that leaves half a folder
            // behind would be resumed by the next attempt, which is not what the
            // user asked for.
            if (!paths.deleteGallery(galleryId)) {
                Log.w(TAG, "could not delete gallery $galleryId after cancel")
            }
            notifyDiskChanged()
            // Announced so a queued "started" notice does not stand as the last
            // word on a download the user stopped. Worded as something that
            // happened rather than as a fault -- see [DownloadEvent.Cancelled].
            events.emit(DownloadEvent.Cancelled(galleryId))
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    override suspend fun delete(galleryId: Long): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            cancelAndAwait(galleryId)
            if (!paths.deleteGallery(galleryId)) error("could not delete gallery $galleryId")
            // The remembered page goes with the folder: it describes a gallery that
            // is no longer there, and would otherwise be applied to a fresh download
            // of the same id, reopening it on a page the user never read.
            readingProgress.forget(galleryId)
            // Announce it rather than waiting for the heartbeat: the card should
            // leave the grid as the finger lifts.
            notifyDiskChanged()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    override suspend fun isDownloaded(galleryId: Long): Boolean = withContext(Dispatchers.IO) {
        isCompleteOnDisk(galleryId)
    }

    /**
     * Deletes every download.
     *
     * Cancels both on-disk galleries and any active WorkManager coordinators
     * (including `ENQUEUED` ones that have not created a folder yet), removes
     * folders, and forgets reading progress in a single DataStore transaction.
     */
    override suspend fun deleteAll(): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val diskIds = paths.root.listFiles()
                .orEmpty()
                .filter { it.isDirectory }
                .mapNotNull { it.name.toLongOrNull() }
            val activeIds = runningCoordinatorIds().map { it.galleryId }
            val allIds = LinkedHashSet<Long>(diskIds.size + activeIds.size).apply {
                addAll(diskIds)
                addAll(activeIds)
            }

            allIds.forEach { id -> cancelAndAwait(id) }
            diskIds.forEach { id ->
                if (!paths.deleteGallery(id)) {
                    Log.w(TAG, "could not delete gallery $id during deleteAll")
                }
            }
            readingProgress.forgetAll(allIds)

            notifyDiskChanged()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    /** Single-metric count when callers only need how many galleries exist on disk. */
    override suspend fun downloadedGalleriesCount(): Int = withContext(Dispatchers.IO) {
        paths.diskUsageSummaryBlocking(metaStore).second
    }

    /** Single-metric size query; use [diskUsageSummary] when both size and count are needed. */
    override suspend fun totalBytes(): Long = paths.totalDownloadedBytes(metaStore)

    /** Computes total downloaded bytes and gallery count in a single directory pass. */
    override suspend fun diskUsageSummary(): Pair<Long, Int> = withContext(Dispatchers.IO) {
        paths.diskUsageSummaryBlocking(metaStore)
    }

    /**
     * True when every page of [galleryId] is on disk.
     *
     * Counted from the folder rather than trusted from the metadata. The metadata
     * says what was true when it was written; the folder says what is true now, and
     * only the folder decides whether the gallery can be read offline. Reading the
     * count from the file meant a gallery whose pages had gone missing -- or whose
     * metadata claimed a completed download that was interrupted mid-write -- was
     * reported as done and could never be repaired.
     */
    private suspend fun isCompleteOnDisk(galleryId: Long): Boolean {
        val meta = metaStore.read(galleryId) ?: return false
        if (meta.pageCount <= 0) return false
        val onDisk = paths.existingPages(galleryId).count { it.value.length() > 0 }
        return onDisk >= meta.pageCount
    }

    /**
     * Progress for one gallery, or null when it is neither running nor on disk.
     *
     * Progress is counted from the filesystem, but everything *descriptive* --
     * title, page count, cover -- prefers what the coordinator reported, falling
     * back to the metadata file. That ordering matters while a download is in
     * flight: the metadata file does not exist yet, so without the coordinator's
     * report there would be no title and no denominator.
     */
    private fun progressFor(galleryId: Long, coordinator: CoordinatorInfo?): DownloadProgress? {
        val dir = paths.galleryDir(galleryId)

        // Neither a folder nor a queued coordinator means this gallery is not
        // downloading -- it is either finished (and therefore in the saved list)
        // or never started.
        if (!dir.exists() && coordinator == null) return null

        // A running coordinator publishes title, thumbnail and page count in its
        // first progress update. Once those are present, reading and decoding the
        // .meta.json file on every 500ms tick is redundant; keep it only as the
        // fallback for the window before that first update, or when a field was
        // not published.
        val meta = if (
            coordinator == null ||
            coordinator.title == null ||
            coordinator.thumbnailUrl == null
        ) {
            metaStore.readNow(galleryId)
        } else {
            null
        }

        // The page count comes from the coordinator, which published it after
        // fetching the gallery's detail; the filesystem is only consulted when
        // there is no coordinator to ask.
        //
        // This used to walk the folder on every poll -- twice a second, per running
        // download -- to count the pages that had landed. The worker already knows
        // that number (it is the pages it has finished) and now publishes it, so
        // the read here is a field lookup instead of a directory scan.
        //
        // The fallback covers the window between queueing a gallery and the worker
        // publishing its first progress update -- about a second, during which the
        // folder may already hold pages from an earlier run.
        val onDisk = coordinator?.downloadedPages
            ?: if (dir.exists()) {
                paths.existingPages(galleryId).count { it.value.length() > 0 }
            } else {
                0
            }

        return DownloadProgress(
            galleryId = galleryId,
            title = coordinator?.title
                ?: meta?.title?.pretty
                ?: "Gallery $galleryId",
            downloadedPages = onDisk,
            pageCount = coordinator?.pageCount ?: meta?.pageCount ?: 0,
            thumbnailUrl = coordinator?.thumbnailUrl
                ?: meta?.let { coverUrlFor(it.mediaId) }
                .orEmpty(),
            // Deliberately zero.
            //
            // The card used to show how many bytes had landed so far, which meant
            // summing every page file on every poll. The number was also not worth
            // having: it grows the whole time the gallery is arriving, so it never
            // reads as "this is how big this is" -- the page ring beside it already
            // answers "how far along". A size is shown once the download finishes,
            // where it is a fact rather than a moving target, and by then it comes
            // from the metadata instead of the filesystem.
            totalBytes = 0,
        )
    }

    /**
     * Every gallery with a coordinator that has not finished, and what it reported.
     *
     * WorkManager is the only component that knows this: a download outlives both
     * the screen that started it and the process that queued it.
     *
     * Coordinators are found by tag rather than by remembering what was queued.
     * Every request is tagged [DOWNLOAD_TAG] when it is enqueued, so this can ask
     * for all of them at once -- WorkManager has no way to enumerate unique-work
     * names, and reconstructing the set in memory is what broke before.
     */
    private fun firstPageFileByName(dir: File): File? {
        val files = dir.listFiles() ?: return null
        var lowestNumber = Int.MAX_VALUE
        var best: File? = null
        for (file in files) {
            if (!file.isFile || file.name.startsWith(".") || paths.isTransientFile(file)) continue
            val number = file.nameWithoutExtension.toIntOrNull() ?: continue
            if (number < lowestNumber) {
                lowestNumber = number
                best = file
            }
        }
        return best
    }

    private fun isCoordinatorActive(galleryId: Long): Boolean =
        runCatching {
            workManager.getWorkInfosForUniqueWork(coordinatorName(galleryId))
                .get()
                .any { !it.state.isFinished }
        }.getOrDefault(false)

    private fun runningCoordinatorIds(): List<ActiveCoordinator> {
        val query = WorkQuery.Builder
            .fromTags(listOf(DOWNLOAD_TAG))
            .addStates(ACTIVE_WORK_STATES)
            .build()
        val infos = runCatching {
            workManager.getWorkInfos(query).get()
        }.getOrNull().orEmpty()

        return infos.mapNotNull { info ->
            if (info.state.isFinished) return@mapNotNull null

            // The id is in the progress while the worker runs, and in the tag as
            // soon as it is queued -- a card has to appear the moment the user taps
            // download, not once the coordinator has fetched the gallery.
            val galleryId = info.progress.getLong(MangaDownloadWorker.KEY_GALLERY_ID, 0L)
                .takeIf { it != 0L }
                ?: info.tags.firstNotNullOfOrNull { tag ->
                    tag.takeIf { it.startsWith(GALLERY_TAG_PREFIX) }
                        ?.removePrefix(GALLERY_TAG_PREFIX)
                        ?.toLongOrNull()
                }
                ?: return@mapNotNull null

            ActiveCoordinator(galleryId, info.state, readCoordinatorInfo(info))
        }
    }

    /**
     * What a running coordinator has published about its gallery.
     *
     * Read from the work info rather than kept in memory so it survives the
     * process being recreated with the queue intact; a page count held in a field
     * would be lost exactly when it is most needed.
     */
    private fun readCoordinatorInfo(workInfo: WorkInfo): CoordinatorInfo? {
        val progress = workInfo.progress
        val pageCount = progress.getInt(MangaDownloadWorker.PROGRESS_PAGE_COUNT, 0)
        if (pageCount <= 0) return null

        return CoordinatorInfo(
            pageCount = pageCount,
            // Null rather than zero when absent: zero is a real answer (nothing
            // landed yet) and has to be distinguishable from "not published".
            downloadedPages = progress
                .getInt(MangaDownloadWorker.PROGRESS_DOWNLOADED_PAGES, NOT_PUBLISHED)
                .takeIf { it != NOT_PUBLISHED },
            title = progress.getString(MangaDownloadWorker.PROGRESS_TITLE)
                ?.takeIf { it.isNotBlank() },
            thumbnailUrl = progress.getString(MangaDownloadWorker.PROGRESS_THUMBNAIL)
                ?.takeIf { it.isNotBlank() },
        )
    }

    /**
     * Cover URL rebuilt from a stored media id.
     *
     * The metadata file holds the id, not the URL, so the host can be resolved
     * against the current CDN config each time the list is drawn.
     */
    private fun coverUrlFor(mediaId: String): String {
        if (mediaId.isBlank()) return ""
        return runCatching {
            images.current().coverUrl(mediaId, "galleries/$mediaId/cover.webp")
        }.getOrDefault("")
    }

    private data class ActiveCoordinator(
        val galleryId: Long,
        val state: WorkInfo.State,
        val info: CoordinatorInfo?,
    )

    /** What a running coordinator knows about its gallery. */
    private data class CoordinatorInfo(
        val pageCount: Int,
        /**
         * Pages the worker has completed, or null when it has not said yet.
         *
         * Distinct from zero: the first update (right after the detail is
         * fetched) has a page count but no progress, and falling back to the
         * filesystem for that one tick is correct.
         */
        val downloadedPages: Int?,
        val title: String?,
        val thumbnailUrl: String?,
    )

    private companion object {
        const val TAG = "Downloads"

        /**
         * Sentinel for "the worker has not published a page count yet".
         *
         * Any negative value works; `Data.getInt` requires *some* default.
         */
        const val NOT_PUBLISHED = -1

        /**
         * How often WorkManager is polled while a download is running.
         *
         * Only the work queue is polled now, not the gallery folder: the worker
         * publishes its page count as pages land, so a tick is a `getWorkInfosByTag`
         * call rather than a directory scan. The interval is kept short because the
         * ring on the card should track the transfer, and the call is cheap.
         */
        const val POLL_INTERVAL_MS = 500L
        const val QUEUED_POLL_INTERVAL_MS = 2_000L

        val ACTIVE_WORK_STATES = listOf(
            WorkInfo.State.ENQUEUED,
            WorkInfo.State.RUNNING,
            WorkInfo.State.BLOCKED,
        )

        /**
         * How long to wait for a cancelled worker to actually stop.
         *
         * A worker blocked in a network call cannot observe the cancellation until
         * that call returns, so waiting indefinitely would hang a delete behind a
         * request that may have a 20-second read timeout. Long enough to drain the
         * usual case, short enough not to feel stuck.
         */
        const val CANCEL_TIMEOUT_SECONDS = 5L

        /**
         * Initial backoff before WorkManager retries a partial gallery run.
         *
         * Set to WorkManager's 10-second minimum (`WorkRequest.MIN_BACKOFF_MILLIS`)
         * with exponential backoff so transient page failures recover quickly
         * (10s, 20s, 40s, 80s -- 2.5 minutes total across [MangaDownloadWorker.MAX_ATTEMPTS]
         * runs) while still giving CDN rate limits time to cool down.
         */
        const val RETRY_BACKOFF_SECONDS = 10L

        /**
         * How long the change signals are allowed to settle before a re-read.
         *
         * Several downloads finishing at once -- or a gallery's last page landing
         * and its metadata being written in the same breath -- produce a burst of
         * signals. Each one would otherwise cost a full walk of every gallery
         * folder, and only the last result would ever be seen.
         *
         * Short enough to stay imperceptible: nothing the user does should appear
         * to wait for it.
         */
        const val SIGNAL_DEBOUNCE_MS = 150L

        fun coordinatorName(galleryId: Long) = "download-gallery-$galleryId"

        /**
         * Tag carried by every coordinator request.
         *
         * WorkManager cannot list unique-work names, so a shared tag is how the
         * progress flow finds every running download at once.
         */
        const val DOWNLOAD_TAG = "gallery-download"

        /**
         * Per-gallery tag, `gallery-id-701654`.
         *
         * Carries the id so a request that has been queued but not yet started --
         * and therefore has no progress yet -- can still be attributed to a
         * gallery. Without it a card would only appear once the coordinator had
         * fetched the gallery, which is a second of nothing after the tap.
         */
        const val GALLERY_TAG_PREFIX = "gallery-id-"
    }
}

private fun DownloadMeta.toDomain(
    coverFile: File?,
    pagesOnDisk: Int,
): DownloadedGallery = DownloadedGallery(
    galleryId = galleryId,
    mediaId = mediaId,
    title = title.pretty,
    pageCount = pageCount,
    downloadedPages = pagesOnDisk,
    totalBytes = totalBytes,
    completedAt = completedAtEpochSeconds,
    coverFile = coverFile,
    tags = tags.map { tag ->
        DownloadedTag(
            id = tag.id,
            type = TagKind.fromApi(tag.type),
            name = tag.name,
            slug = tag.slug,
        )
    },
)
