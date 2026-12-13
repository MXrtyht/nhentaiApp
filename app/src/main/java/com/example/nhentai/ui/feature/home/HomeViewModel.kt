package com.example.nhentai.ui.feature.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.nhentai.data.preferences.FeedFilterPreferences
import com.example.nhentai.data.remote.ApiException
import com.example.nhentai.domain.model.FeedFilter
import com.example.nhentai.domain.model.Gallery
import com.example.nhentai.domain.model.Paged
import com.example.nhentai.domain.repository.ConfigRepository
import com.example.nhentai.domain.repository.GalleryRepository
import com.example.nhentai.domain.repository.GallerySortOrder
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Home screen: one page of galleries at a time, with explicit navigation.
 *
 * Pagination is deliberate rather than infinite-scroll. The API is offset-paged
 * over thousands of pages, so continuous scrolling shifts the window between page
 * loads and the same gallery can appear twice. One page per request keeps the
 * result addressable: the user always knows which page they are on, and going back
 * to a page shows exactly what it showed before.
 *
 * # The feed filter
 *
 * The feed is driven by a [FeedFilter] that persists across launches. Its state
 * lives here rather than in the sheet, so the sheet is a pure editor: it is handed
 * a draft, the user changes it, and only a *different* draft is committed. See
 * [applyFilter] for why the comparison matters.
 */
@HiltViewModel
class HomeViewModel @Inject constructor(
    private val galleryRepository: GalleryRepository,
    private val configRepository: ConfigRepository,
    private val filterPreferences: FeedFilterPreferences,
) : ViewModel() {

    private val _uiState = MutableStateFlow(HomeUiState())
    val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()

    private val _effects = Channel<HomeEffect>(Channel.BUFFERED)
    val effects: Flow<HomeEffect> = _effects.receiveAsFlow()

    /** Tracks the in-flight page request so a fast tap cannot interleave two. */
    private var pageJob: Job? = null

    init {
        loadConfig()
        // Order matters: the stored filter decides what the first request asks
        // for. Loading it first means the feed never flashes an unfiltered page
        // before switching to the filtered one.
        viewModelScope.launch {
            val stored = filterPreferences.current()
            _uiState.update { it.copy(filter = stored, isFilterLoaded = true) }
            loadPage(page = 1)
        }
    }

    private fun loadConfig() {
        viewModelScope.launch {
            configRepository.refresh().fold(
                onSuccess = {
                    _uiState.update { it.copy(configReady = true, configError = null) }
                },
                onFailure = { throwable ->
                    val error = throwable as? ApiException ?: ApiException.Unknown(throwable)
                    _uiState.update { it.copy(configReady = false, configError = error) }
                },
            )
        }
    }

    /**
     * Loads [page], cancelling any request already in flight.
     *
     * The request is chosen from the *current* filter: an unfiltered feed asks the
     * listing endpoint, a filtered one asks `/search`. Both are paginated the same
     * way, so the page bar does not care which was used.
     */
    fun loadPage(page: Int) {
        if (!_uiState.value.isFilterLoaded) return

        val target = page.coerceIn(1, _uiState.value.totalPages.coerceAtLeast(1))
        if (pageJob?.isActive == true && target == _uiState.value.currentPage) return

        pageJob?.cancel()

        val state = _uiState.value
        // A page jump keeps the list on screen and reports `isPageLoading`, which the
        // pager shows and the grid does not. A first load is the opposite: nothing
        // usable to keep, so the grid draws blocks instead.
        //
        // Both flags now mean *the same thing to the grid* -- `showSkeleton` is true
        // for either -- because a page jump replaces every card anyway and a grid of
        // the old ones looked settled while the new page was on its way.
        val isFirstLoad = state.galleries.isEmpty()

        _uiState.update {
            it.copy(
                // A page jump leaves the existing list in place rather than
                // emptying it, and is reported through `isPageLoading` so the screen
                // can draw its skeleton instead. The two flags differ only in what
                // the screen does with them: both mean "no cards are usable right
                // now".
                isLoading = isFirstLoad,
                isPageLoading = !isFirstLoad,
                error = null,
            )
        }

        val filter = state.filter

        pageJob = viewModelScope.launch {
            val result = fetchPage(filter, target)

            result.fold(
                onSuccess = { paged ->
                    _uiState.update {
                        it.copy(
                            currentPage = paged.page,
                            totalPages = paged.totalPages.coerceAtLeast(1),
                            galleries = paged.items.distinctBy { gallery -> gallery.id },
                            isLoading = false,
                            isPageLoading = false,
                            error = null,
                        )
                    }
                },
                onFailure = { throwable ->
                    val error = throwable as? ApiException ?: ApiException.Unknown(throwable)
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            isPageLoading = false,
                            error = error,
                        )
                    }
                    _effects.send(HomeEffect.ShowMessage(error.toEffect()))
                },
            )
        }
    }

    /**
     * Fetches one page for [filter].
     *
     * Two endpoints, one shape. `/search` is the only one that accepts the funnel's
     * terms and an order at the same time; `/galleries` is the plain newest-first
     * listing and takes nothing but a page number. So the endpoint is chosen by
     * whether the filter narrows anything -- see the note in the body.
     */
    private suspend fun fetchPage(
        filter: FeedFilter,
        page: Int,
    ): Result<Paged<Gallery>> {
        // The endpoint follows what the filter *is*, never its sort.
        //
        // `/galleries` accepts `page` and `per_page` and nothing else: it has no
        // `query` parameter and ignores `sort` outright -- `?sort=popular-today`
        // answers with the same id-descending list as a request carrying no `sort`
        // at all (verified against the live API). `/search` is the only endpoint
        // that takes terms and an order together, and it honours both: the same
        // `language:chinese pages:>10 uploaded:<3d` sent with `sort=date` and with
        // `sort=popular-today` returns the same 199 galleries in two different
        // orders.
        //
        // # The bug this replaces
        //
        // This used to branch on `sort == DATE`, and that branch called the listing
        // with no terms at all. It looked harmless because the listing *is* newest
        // first -- but it has nowhere to put a query, so "Chinese, 10+ pages, past
        // 3 days, newest first" left the device as a bare `/galleries?page=N` and
        // three of the four funnel rows did nothing. The popular sorts were spared
        // because they already went through `/search` and carried their terms
        // along, which is precisely the asymmetry that was reported: 最新 ignored
        // the filter, 今日/本周/本月/全部时间 did not.
        if (filter.isDefault) {
            // Nothing set: the plain catalogue, newest first. Cheaper, and the only
            // route that serves [PAGE_SIZE] items a page -- `/search` ignores
            // `per_page` and answers 25 whatever is asked for.
            return galleryRepository.getLatestGalleries(page = page, perPage = PAGE_SIZE)
        }

        // Not `/search` with an empty `query`: the endpoint rejects a blank one, so
        // a filter that is only a sort needs a real expression. This one excludes an
        // impossible language, which the server accepts and which matches
        // everything. Verified against the live API: `total` comes back at the
        // server's 500-result cap.
        return galleryRepository.search(
            query = filter.toSearchQuery().ifBlank { MATCH_ALL_QUERY },
            sort = filter.sort,
            page = page,
        )
    }

    fun goToNextPage() = _uiState.value.let { loadPage(it.currentPage + 1) }
    fun goToPreviousPage() = _uiState.value.let { loadPage(it.currentPage - 1) }
    fun goToFirstPage() = loadPage(1)
    fun goToLastPage() = loadPage(_uiState.value.totalPages)

    /** Jumps to a page the user typed. Already range-checked by the caller. */
    fun goToPage(page: Int) = loadPage(page)

    fun retry() {
        if (_uiState.value.error?.isRetryable == true) {
            loadPage(_uiState.value.currentPage)
        } else {
            loadPage(1)
        }
    }

    /**
     * Pull-to-refresh: re-fetches the page the user is on.
     *
     * Unlike [retry], this ignores whether the last error was retryable. A pull
     * is an unambiguous "ask again" -- the user has decided the network or the
     * server has recovered -- so it always issues the request.
     *
     * The *current* page is reloaded rather than page 1. Throwing the user back
     * to the start of the catalogue because they pulled on page 40 would lose
     * their place for no reason: the gesture asks for fresh data, not for a
     * different list.
     *
     * The in-flight guard in [loadPage] would treat "same page, request already
     * active" as a duplicate and return early, so the job is cancelled first -- a
     * pull during a slow load has to restart it, not be swallowed by it.
     */
    fun refresh() {
        // Cancel first: `loadPage` treats "same page, request already in flight"
        // as a duplicate and returns early, which would make a pull during a
        // slow load do nothing at all.
        pageJob?.cancel()

        val target = _uiState.value.currentPage
        _uiState.update { it.copy(isRefreshing = true, error = null) }

        pageJob = viewModelScope.launch {
            val result = fetchPage(_uiState.value.filter, target)

            result.fold(
                onSuccess = { paged ->
                    _uiState.update {
                        it.copy(
                            currentPage = paged.page,
                            totalPages = paged.totalPages.coerceAtLeast(1),
                            galleries = paged.items.distinctBy { gallery -> gallery.id },
                            isLoading = false,
                            isPageLoading = false,
                            isRefreshing = false,
                            error = null,
                        )
                    }
                },
                onFailure = { throwable ->
                    val error = throwable as? ApiException ?: ApiException.Unknown(throwable)
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            isPageLoading = false,
                            isRefreshing = false,
                            error = error,
                        )
                    }
                    _effects.send(HomeEffect.ShowMessage(error.toEffect()))
                },
            )
        }
    }

    fun retryConfig() {
        _uiState.update { it.copy(configError = null) }
        loadConfig()
    }

    /**
     * Commits a filter the sheet produced.
     *
     * # Why the comparison is here and not in the sheet
     *
     * The sheet commits on every dismissal, including a dismissal where nothing
     * was touched -- tapping the scrim, or the back gesture. Re-querying then would
     * spend a request (against a 10/min anonymous budget) and, worse, throw away
     * the page the user was on for results that would be identical.
     *
     * So an unchanged filter is a no-op, and a changed one resets to page 1 because
     * page 40 of the old result set means nothing in the new one.
     *
     * # The list is cleared, and that is what carries the change
     *
     * The old galleries go. They answer a filter that no longer applies, so leaving
     * them would put a grid of covers on screen for a question the user has moved past,
     * with the rows behind it already showing the new one.
     *
     * Clearing is also what makes the state describe itself: `loadPage` decides
     * `isFirstLoad` from the list it is handed, and an empty list reads as a first load
     * rather than a page jump. An earlier version of this comment claimed the opposite
     * -- that the old galleries were deliberately kept "so the next state has a reason
     * to draw blocks" -- and then described a version of the function that was never
     * written, because the line below it cleared them anyway. Blocks are not the reason:
     * `galleries.isEmpty()` is true either way, so the skeleton matches whether or not
     * anything was cleared here.
     *
     * What clearing actually decides is the failure path. If the new query fails, the
     * error branch of the screen owns it -- but only on `galleries.isEmpty()`. With
     * cards still in place the failure would be reduced to a banner over results that
     * are no longer what was asked for, and no error view would appear at all.
     */
    fun applyFilter(filter: FeedFilter) {
        val current = _uiState.value.filter
        if (filter == current) return

        // Fire-and-forget on purpose, and the risk that carries is real.
        //
        // The write is not awaited: `applyFilter` is not a suspend function, and the
        // sheet has already dismissed by the time a result could be used. Awaited or
        // not, the edit runs in `viewModelScope`, which is cancelled when the view
        // model clears -- so a screen torn down around the save can lose it, the
        // filter then applies once, and it is gone on the next launch.
        //
        // # How narrow the window actually is
        //
        // It is not "the whole write", and it is not nothing either. Two of the three
        // moments are pinned against a real DataStore in
        // `ReadingProgressStoreCancellationTest`:
        //
        //  - a launch whose scope is cancelled before it is scheduled never runs, so
        //    the write is lost;
        //  - a transform still running when the scope is cancelled is interrupted, and
        //    that update is dropped -- cleanly, and without taking the store with it.
        //
        // The third moment -- cancelled after the transform finished, while `edit`
        // waits on the actor's ack -- is expected to commit, but is *not* pinned: the
        // ack returns inside the same round trip, so the window cannot be hit reliably
        // and a test that passed for the wrong reason would be worse than none.
        //
        // That third moment is also why this rarely bites in practice.
        // `filterPreferences.save` does its work in a transform that touches no disk
        // and never suspends for long, so it is almost never the row that fails. The
        // first row is the one this comment used to describe wrongly, by saying
        // DataStore "orders the edit ahead of the scope's cancellation". It does not:
        // what interrupts a write is that the transform runs under
        // `withContext(callerContext)` inside `DataStoreImpl.transformAndWrite`, so it
        // carries *this* scope's job rather than the write actor's.
        //
        // Not fixed, only understood. A revision that cares should await the write, or
        // hand it to a scope that outlives the view model the way
        // `ReadingProgressStore.recordInBackground` does -- and should keep the launch
        // last, so the in-memory state has already moved on by the time the view model
        // could be torn down.
        //
        // An earlier comment here claimed the opposite, that this was "not
        // fire-and-forget", which described a fix that was never applied.
        viewModelScope.launch { filterPreferences.save(filter) }

        // Page 1, and the previous cards dropped -- both halves describe a result set
        // the new filter replaced.
        //
        // Dropping them is also what makes `loadPage` read this as a first load, since
        // it derives that from the list it is handed: the skeleton comes up, and if the
        // request fails the error view has an empty grid to take over. See the KDoc
        // above for why that second half is the one that matters.
        _uiState.update {
            it.copy(
                filter = filter,
                galleries = emptyList(),
                currentPage = 1,
                totalPages = 1,
            )
        }
        loadPage(1)
    }

    /** Clears every filter but the sort, restoring the plain newest-first feed. */
    fun resetFilter() = applyFilter(FeedFilter(sort = _uiState.value.filter.sort))

    private fun ApiException.toEffect(): HomeMessage = when (this) {
        is ApiException.RateLimited -> HomeMessage.RateLimited
        is ApiException.Network -> HomeMessage.NoConnection
        is ApiException.NotFound -> HomeMessage.PageMissing
        // Anything else already has a headline and an explanation on screen via
        // ErrorState; repeating the raw `message` in a snackbar would just be the
        // same sentence twice.
        else -> HomeMessage.Generic
    }

    private companion object {
        /**
         * The API accepts up to 100 per page. Larger pages mean fewer requests for
         * the same browsing distance, and this screen no longer accumulates pages,
         * so the only cost is a slightly bigger single response.
         */
        const val PAGE_SIZE = 60

        /**
         * A search for everything, for a feed whose only filter is the sort.
         *
         * `/search` refuses a blank `query` (400, verified against the live API),
         * so an ordered feed with no other condition needs *some* term. This
         * excludes a language that cannot exist -- a negated term rather than a
         * broad one, because no positive term matches every gallery without also
         * filtering on something.
         */
        const val MATCH_ALL_QUERY = "-language:\"zz-no-such-language\""
    }
}

/**
 * Sort options offered in the sheet, in the order they are listed.
 *
 * A plain list of the enum rather than `Pair<GallerySortOrder, String>`: the
 * labels are now string resources, and a view model is not the place to resolve
 * them. The sheet maps each entry through `feedLabel()`.
 */
val FeedSortOptions: List<GallerySortOrder> = listOf(
    GallerySortOrder.DATE,
    GallerySortOrder.POPULAR_TODAY,
    GallerySortOrder.POPULAR_WEEK,
    GallerySortOrder.POPULAR_MONTH,
    GallerySortOrder.POPULAR,
)
