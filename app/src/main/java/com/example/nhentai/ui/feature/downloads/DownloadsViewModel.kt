package com.example.nhentai.ui.feature.downloads

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.nhentai.domain.model.DownloadProgress
import com.example.nhentai.domain.model.DownloadedGallery
import com.example.nhentai.domain.repository.DownloadRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * One cell of the downloads grid.
 *
 * Both a finished download and one in flight are drawn by the same card with the
 * same badge in the same corner, so the grid merges the two sources into a single
 * shape rather than switching on type inside the item composable. What the screen
 * needs from either is the same: a cover, a title, a page count, and whether the
 * gallery can be opened.
 */
data class DownloadEntry(
    val galleryId: Long,
    val title: String,
    /**
     * The gallery's first page on disk, drawn as the cover.
     *
     * Local by design: a downloaded gallery is meant to be browsable with no
     * connection, and a cover fetched over the network would leave every card
     * blank offline. Null while no page has landed yet.
     */
    val coverFile: java.io.File? = null,
    /**
     * Network cover, used only while [coverFile] does not exist yet.
     *
     * A download in flight has nothing on disk for its first page for a few
     * seconds, and a card with no image at all during that time looks broken.
     */
    val thumbnailUrl: String = "",
    /** Pages on disk. Equals [pageCount] once the download has finished. */
    val downloadedPages: Int,
    /** Total pages, or 0 while the coordinator has not reported it yet. */
    val pageCount: Int,
    /** Bytes on disk, or 0 while the download is still in flight. */
    val totalBytes: Long = 0,
    /** True while a coordinator is actually running for this gallery. */
    val isRunning: Boolean = false,
) {
    /** True when every page is present and the gallery can be read offline. */
    val isDownloaded: Boolean get() = pageCount > 0 && downloadedPages >= pageCount

    /**
     * True for a gallery that was interrupted and can be picked up again.
     *
     * These are the folders a dropped connection leaves behind: pages on disk, a
     * metadata file that does not claim completeness, and no worker running.
     * Without a card for them the pages would occupy space with no way to finish
     * or remove them.
     *
     * [pageCount] may be zero here. A folder rescued from an interrupted run that
     * never reached the API can only report how many pages it has, not how many it
     * needs -- the card shows a preparing state and still offers to resume, which
     * is the important part.
     */
    val isResumable: Boolean
        get() = !isRunning && !isDownloaded && (pageCount > 0 || downloadedPages > 0)

    /** True once a denominator exists, so progress can be drawn as a ring. */
    val isCountKnown: Boolean get() = pageCount > 0

    /** 0f..1f. */
    val fraction: Float
        get() = if (pageCount > 0) {
            (downloadedPages.toFloat() / pageCount).coerceIn(0f, 1f)
        } else {
            0f
        }
}

/**
 * Everything the downloads screen shows.
 *
 * Paged locally rather than by the server: the whole list is already on disk, but
 * a grid drawn from hundreds of folders allocates covers for all of them at once.
 * Paging keeps the same layout and the same page bar as Home and Favourites while
 * only composing what fits on the current page.
 */
data class DownloadsUiState(
    /** Every entry, in display order, before paging. */
    val allEntries: List<DownloadEntry> = emptyList(),
    val currentPage: Int = 1,
    /**
     * Total bytes across saved galleries currently on disk, summed from the loaded
     * entries. Settings computes its own quota measurement via
     * [DownloadRepository.diskUsageSummary].
     */
    val totalBytes: Long = 0,
    /**
     * True while a pull-to-refresh is in flight.
     *
     * Since the saved list no longer expires, this gesture is the only thing that
     * re-reads the folders on demand -- so the indicator is the user's only
     * confirmation that the pull did anything at all.
     */
    val isRefreshing: Boolean = false,
) {
    val totalPages: Int
        get() = if (allEntries.isEmpty()) 1 else (allEntries.size + PAGE_SIZE - 1) / PAGE_SIZE

    /** The slice the grid draws. */
    val entries: List<DownloadEntry>
        get() {
            val page = currentPage.coerceIn(1, totalPages)
            val from = (page - 1) * PAGE_SIZE
            return allEntries.drop(from).take(PAGE_SIZE)
        }

    val isEmpty: Boolean get() = allEntries.isEmpty()


    companion object {
        /** Cards per page: two columns, ten rows. */
        const val PAGE_SIZE = 20
    }
}

@HiltViewModel
class DownloadsViewModel @Inject constructor(
    private val downloadRepository: DownloadRepository,
) : ViewModel() {

    private val _effects = Channel<DownloadsEffect>(Channel.BUFFERED)
    val effects: Flow<DownloadsEffect> = _effects.receiveAsFlow()

    /**
     * The page the user is on.
     *
     * Held separately from the list because the list changes underneath it -- a
     * download finishing re-sorts the entries -- and the pagination must not jump
     * the user to a different page when that happens.
     */
    private val requestedPage = MutableStateFlow(1)

    /**
     * Galleries on disk.
     *
     * Subscribed separately from the progress feed, with no expiry at all, because
     * the two have wildly different restart costs. Resubscribing to this one
     * re-walks every gallery folder -- listing every directory, counting every
     * page file and parsing every `.meta.json`; resubscribing to the progress feed
     * only restarts a poll of WorkManager's own queue.
     *
     * # Why nothing expires it any more
     *
     * This used to keep a 30-second grace period, chosen so a short trip to
     * another tab did not throw the list away. That was a compromise, not a fix:
     * the scan it was protecting against still happened every time the user came
     * back after longer than that, which on this screen is the common case -- you
     * leave Downloads, read a gallery, come back minutes later.
     *
     * So the list is read once and then held. Nothing rescans it on return, on a
     * timer, or because the tab was re-selected.
     *
     * # What keeps it current instead
     *
     * Everything this app writes to those folders already announces itself: the
     * repository emits a change signal after a download finishes, a delete, or a
     * cancellation, and the flow re-reads on that signal. The only case a signal
     * cannot cover is a folder changed by something *outside* the app, and that is
     * what pull-to-refresh is for -- [refresh] is the one manual way to force a
     * re-read.
     *
     * `SharingStarted.Lazily` rather than `Eagerly`: the first scan should still
     * wait until the screen is actually shown once, so a cold start that never
     * opens this tab pays nothing. What changes is the stop behaviour -- `Lazily`
     * keeps the subscription alive once started, where `WhileSubscribed` tears it
     * down.
     */
    private val savedGalleries: StateFlow<List<DownloadedGallery>> =
        downloadRepository.downloadedGalleries()
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.Lazily,
                initialValue = emptyList(),
            )

    /**
     * Galleries being downloaded right now.
     *
     * The short timeout is deliberate: this feed polls WorkManager twice a second,
     * so leaving it warm after the user has gone is pure waste.
     */
    private val runningDownloads: StateFlow<List<DownloadProgress>> =
        downloadRepository.activeDownloads()
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(RUNNING_STOP_TIMEOUT_MS),
                initialValue = emptyList(),
            )

    /**
     * Whether a pull-to-refresh is running.
     *
     * A separate source rather than a field on a mutable state object, because
     * [uiState] is derived by `combine` and has nothing to mutate. Folding it in
     * here keeps one state object for the screen while leaving the two expensive
     * feeds untouched by a gesture.
     */
    private val refreshing = MutableStateFlow(false)

    /**
     * The screen's state, assembled from the sources that answer its questions: the
     * work queue for what is running, the filesystem for what is saved, and a flag
     * for whether the user has asked for a re-read. The first two are projected
     * onto [DownloadEntry] so the grid can draw them with one card.
     */
    val uiState: StateFlow<DownloadsUiState> = combine(
        runningDownloads,
        savedGalleries,
        requestedPage,
        refreshing,
    ) { active, completed, page, isRefreshing ->
        val activeIds = active.mapTo(HashSet()) { it.galleryId }

        val all =
            // Running downloads first: those are the ones being watched.
            active.map { it.toEntry() } +
                // Then whatever is on disk -- finished galleries and the resumable
                // ones a dropped connection left behind. A gallery that is both on
                // disk and running is skipped, since its progress row already says
                // everything the card would.
                completed
                    .filterNot { it.galleryId in activeIds }
                    .map { it.toEntry() }

        val totalPages = if (all.isEmpty()) 1 else (all.size + PAGE_SIZE - 1) / PAGE_SIZE

        DownloadsUiState(
            allEntries = all,
            // Clamped here so a page that no longer exists after a deletion falls
            // back to the last real one instead of showing an empty grid.
            currentPage = page.coerceIn(1, totalPages),
            totalBytes = completed.sumOf { it.totalBytes },
            isRefreshing = isRefreshing,
        )
    }.stateIn(
        scope = viewModelScope,
        // Dropping this stops the combination, which unsubscribes from both feeds
        // above -- but only the *progress* feed pays for that, since it restarts a
        // poll. [savedGalleries] is `Lazily` and keeps running, so coming back does
        // not re-walk the folders; it resumes from the list it already had and
        // redraws instantly.
        started = SharingStarted.WhileSubscribed(UI_STOP_TIMEOUT_MS),
        initialValue = DownloadsUiState(),
    )

    fun goToNextPage() = goTo(requestedPage.value + 1)
    fun goToPreviousPage() = goTo(requestedPage.value - 1)
    fun goToFirstPage() = goTo(1)
    fun goToLastPage() = goTo(uiState.value.totalPages)

    /** Jumps to a page the user typed. Range-checked here as well as by the bar. */
    fun goToPage(page: Int) = goTo(page)

    private fun goTo(page: Int) {
        val total = uiState.value.totalPages
        requestedPage.value = page.coerceIn(1, total)
    }

    /**
     * Pull-to-refresh: re-reads the download folders.
     *
     * This is now the *only* way the saved list is re-read on demand. Since
     * [savedGalleries] no longer expires, nothing rescans the folders when the tab
     * is reopened -- see the note there. Everything this app writes announces
     * itself through the repository's change signal, so the one thing left for a
     * manual refresh is a folder changed by something outside the app.
     */
    fun refresh() {
        if (refreshing.value) return

        viewModelScope.launch {
            refreshing.value = true

            // The re-read is asynchronous: `refreshDownloads` emits a change signal
            // and the scan happens on `Dispatchers.IO` inside the repository's own
            // flow, so the call returns before any file has been touched. The
            // indicator is therefore held for a short fixed window instead of
            // being tied to the response -- there is no completion to await, and a
            // spinner that vanished instantly would report a refresh that had not
            // happened yet.
            downloadRepository.refreshDownloads()
            delay(REFRESH_INDICATOR_MS)

            refreshing.value = false
        }
    }

    fun cancel(galleryId: Long) {
        viewModelScope.launch {
            downloadRepository.cancel(galleryId).onFailure { error ->
                _effects.send(DownloadsEffect.ShowMessage(DownloadsMessage.CancelFailed))
            }
        }
    }

    /**
     * Picks an interrupted download back up.
     *
     * The pages already on disk are not re-fetched: the worker lists the folder
     * first and only asks for what is missing, so this is the same call as a fresh
     * download.
     *
     * Passing `restart = true` is the one thing that differs. A resumable card is by
     * definition a download that stopped, and the request behind it may still be
     * registered with WorkManager in a state that will never run again -- ENQUEUED
     * but never scheduled, which is what happens when the process is killed
     * mid-transfer and JobScheduler loses interest. Tapping play on such a card has
     * to replace that request, or the tap does nothing at all.
     *
     * A card with no work record behind it (the folder was left by an older build,
     * or the queue was pruned) is not affected either way: there is nothing to
     * replace.
     */
    fun resume(galleryId: Long) {
        viewModelScope.launch {
            downloadRepository.download(galleryId, restart = true).onFailure { error ->
                _effects.send(DownloadsEffect.ShowMessage(DownloadsMessage.ResumeFailed))
            }
        }
    }

    fun delete(galleryId: Long) {
        viewModelScope.launch {
            downloadRepository.delete(galleryId).onFailure { error ->
                _effects.send(DownloadsEffect.ShowMessage(DownloadsMessage.DeleteFailed))
            }
            // A deletion can empty the last page; step back so the grid is never
            // blank after removing the only card on it.
            stepBackIfPageEmptied()
        }
    }

    private fun stepBackIfPageEmptied() {
        val total = uiState.value.totalPages
        if (requestedPage.value > total) requestedPage.value = total
    }

    private companion object {
        /**
         * How long the combined screen state is kept after the screen goes away.
         *
         * Long enough to survive a rotation, a short trip to another tab, or a
         * permission dialog. It governs the *combination* only: the on-disk list
         * behind it is `Lazily` and never stops, so this expiring does not cause a
         * rescan -- only the WorkManager poll restarts.
         */
        const val UI_STOP_TIMEOUT_MS = 30_000L

        /**
         * Grace period for the progress feed.
         *
         * Short, because this one polls WorkManager twice a second while it is
         * alive. A rotation is covered; leaving the screen is not.
         */
        const val RUNNING_STOP_TIMEOUT_MS = 2_000L

        /**
         * How long the refresh indicator stays up after a pull.
         *
         * The re-read cannot be awaited -- the repository's signal only schedules
         * a scan on its own flow -- so this is a deliberate fixed window rather
         * than a completion callback. Long enough to read as "something happened"
         * and to cover a typical scan of a few dozen galleries, short enough not to
         * hold the gesture open.
         */
        const val REFRESH_INDICATOR_MS = 350L

        const val PAGE_SIZE = DownloadsUiState.PAGE_SIZE
    }
}

/** A download in flight. Every page it claims is on disk already. */
private fun DownloadProgress.toEntry(): DownloadEntry = DownloadEntry(
    galleryId = galleryId,
    title = title,
    // The network cover, because a coordinator that has only just started has
    // nothing on disk yet -- see the field's note.
    thumbnailUrl = thumbnailUrl,
    downloadedPages = downloadedPages,
    pageCount = pageCount,
    // Not carried over: a size that grows while the transfer runs is not a size
    // the user can do anything with, and computing it meant walking the folder on
    // every poll. See the note on `progressFor` in the repository.
    totalBytes = 0,
    isRunning = true,
)

/**
 * A gallery with a metadata file.
 *
 * Normally that means finished, but a partial record is written when a download is
 * interrupted, so this may also describe a gallery that can be resumed. Whether it
 * is complete is derived from the page counts rather than assumed.
 */
private fun DownloadedGallery.toEntry(): DownloadEntry = DownloadEntry(
    galleryId = galleryId,
    title = title,
    coverFile = coverFile,
    downloadedPages = downloadedPages,
    pageCount = pageCount,
    totalBytes = totalBytes,
    isRunning = false,
)

sealed interface DownloadsEffect {
    data class ShowMessage(val message: DownloadsMessage) : DownloadsEffect
}

/**
 * The failures the downloads screen reports in a snackbar.
 *
 * Cases, not sentences: resolving them to text is the screen's job, so the wording
 * follows the selected language. The underlying message is deliberately dropped --
 * these three all say "the operation did not happen", and a stack-shaped
 * transport detail would not help anyone decide what to do next.
 */
enum class DownloadsMessage {
    CancelFailed,
    ResumeFailed,
    DeleteFailed,
}
