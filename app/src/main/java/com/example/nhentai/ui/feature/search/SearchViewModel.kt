package com.example.nhentai.ui.feature.search

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.nhentai.data.preferences.FeedFilterPreferences
import com.example.nhentai.data.preferences.ReaderPreferences
import com.example.nhentai.data.remote.ApiException
import com.example.nhentai.domain.model.FeedFilter
import com.example.nhentai.domain.repository.GalleryRepository
import com.example.nhentai.domain.repository.GallerySortOrder
import com.example.nhentai.domain.search.QueryComposer
import com.example.nhentai.domain.search.SearchQueryParser
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Drives the search screen.
 *
 * Typing never becomes a request. `/search` allows ten a minute anonymously, so an
 * automatic search per pause would exhaust the budget before a query was finished,
 * and results would land for half-typed words. A search is therefore run only by
 * [submit], from the keyboard's search action.
 *
 * Results are paged explicitly rather than through Paging 3. The endpoint is
 * offset-paged, so an endless list would shift the window between requests and
 * duplicate entries -- and a page bar needs a page count, which Paging does not
 * model.
 */
@HiltViewModel
class SearchViewModel @Inject constructor(
    private val galleryRepository: GalleryRepository,
    readerPreferences: ReaderPreferences,
    private val filterPreferences: FeedFilterPreferences,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    /**
     * The query this screen was opened with, read from the route.
     *
     * Read in the constructor rather than inside the `init` coroutine, and that is
     * what decides what the first frame looks like. `SavedStateHandle` is populated
     * before the view model is built, so the value is available synchronously; the
     * `init` read had two DataStore suspensions in front of it
     * (`readerPreferences.settings.first()`, then `filterPreferences.current()`),
     * during which the screen was already composed and drawn.
     *
     * Those frames were composed from default state -- empty query, `hasSearched =
     * false` -- so the header drew its full-width empty field and the grid area drew
     * the syntax help instead of results. Pushed from Home, where the query has
     * already been typed, that read as a search box appearing and then rearranging
     * itself into the answer. Seeding the state below from this value removes the
     * empty frame entirely: the first thing drawn is the skeleton.
     */
    private val routeQuery: String = SearchRouteArgs.query(savedStateHandle)

    private val _uiState = MutableStateFlow(SearchUiState.seededFrom(routeQuery))
    val uiState: StateFlow<SearchUiState> = _uiState.asStateFlow()

    init {
        // Read the stored setting and inherited filter once before updating state or
        // issuing the initial route query, so `_uiState` transitions from the seeded
        // skeleton directly to the hydrated state in a single emission rather than
        // three separate updates across parallel collectors.
        viewModelScope.launch {
            val settings = readerPreferences.settings.first()
            val inherited = filterPreferences.current()
            _uiState.update {
                val effectiveFilter = if (it.filterEditedHere) it.filter else inherited
                it.copy(
                    showFilter = settings.showSearchFilter,
                    inheritedFilter = inherited,
                    filter = effectiveFilter,
                    sort = if (settings.showSearchFilter) effectiveFilter.sort else it.sort,
                )
            }

            // The text is already in the state (see [routeQuery]); what is left is
            // the request. Check the live state rather than [routeQuery] because the
            // user may have cleared or removed terms while DataStore was loading.
            // A malformed query is left un-sent, matching what `submit` does -- the
            // field keeps it, with its complaint, for the user to fix.
            val current = _uiState.value
            val pendingQuery = current.activeTypedQuery.trim()
            if (pendingQuery.isNotBlank() && current.parsed.isValid) {
                val activeFilter = if (current.showFilter) current.filter else FeedFilter()
                val expectedSort = if (current.showFilter) activeFilter.sort else current.sort
                val expectedQuery = if (activeFilter.hasQueryTerms) {
                    QueryComposer.compose(
                        typed = pendingQuery,
                        filter = activeFilter,
                        parsed = current.parsed,
                    )
                } else {
                    pendingQuery
                }
                if (loadJob == null ||
                    current.activeQuery != expectedQuery ||
                    current.activeSort != expectedSort
                ) {
                    load(page = 1, query = pendingQuery, sort = current.sort)
                }
            }

            // Continue mirroring subsequent changes made in Settings or on Home.
            readerPreferences.settings
                .map { it.showSearchFilter }
                .distinctUntilChanged()
                .onEach { showFilter ->
                    _uiState.update { it.copy(showFilter = showFilter) }
                }
                .launchIn(this)

            filterPreferences.filter
                .distinctUntilChanged()
                .onEach { filter ->
                    _uiState.update {
                        it.copy(
                            inheritedFilter = filter,
                            // Follows the feed until the user edits the panel on this
                            // screen. After that the panels diverge on purpose -- the
                            // edit narrows *this search* -- and an inherited change
                            // must not quietly overwrite it mid-query.
                            filter = if (it.filterEditedHere) it.filter else filter,
                        )
                    }
                }
                .launchIn(this)
        }
    }

    /** The in-flight page load, cancelled when the query changes under it. */
    private var loadJob: Job? = null

    /**
     * Called on every keystroke.
     *
     * Parsing happens immediately -- highlighting and the error message must track
     * typing -- but nothing is requested. A search is only run by [submit], which
     * the field calls from the keyboard's search action.
     *
     * This used to debounce into an automatic search. That spent a request on every
     * pause in typing, which the anonymous `/search` budget (ten a minute) cannot
     * afford, and it meant the user could not finish a multi-word query -- results
     * for `big` would land, then for `big breasts`, each one replacing the last. A
     * search is a thing the user asks for, so it now takes an explicit ask.
     */
    fun onQueryChange(raw: String) {
        val parsed = SearchQueryParser.parse(raw)
        _uiState.update { it.copy(query = raw, parsed = parsed) }

        // Clearing the field is a deliberate act; drop straight back to the syntax
        // hints rather than leaving stale results behind.
        if (raw.isBlank()) {
            loadJob?.cancel()
            _uiState.update {
                it.copy(
                    activeQuery = "",
                    // Both, or `isEditing` compares a blank field against a stale
                    // typed query and the syntax hints stay hidden.
                    activeTypedQuery = "",
                    galleries = emptyList(),
                    currentPage = 1,
                    totalPages = 1,
                    isLoading = false,
                    isPageLoading = false,
                    error = null,
                    hasSearched = false,
                )
            }
            return
        }

        // A malformed query is not sent: it would return nothing and the user
        // would read that as "no matches" rather than "the term is wrong". The
        // screen hides the previous results while `hasSyntaxError` is true; they
        // stay in state so fixing the text without submitting does not flash an
        // empty grid, and the next valid submit replaces them.
        if (!parsed.isValid) {
            loadJob?.cancel()
            _uiState.update { it.copy(isLoading = false, isPageLoading = false) }
        }
    }

    /**
     * Runs the query currently in the field.
     *
     * Safe to call repeatedly from the keyboard's search action: an unchanged query
     * that already has results is ignored rather than re-requested, and a malformed
     * one is never sent.
     */
    fun submit() {
        val state = _uiState.value
        val query = state.query.trim()
        if (query.isBlank()) return
        if (!state.parsed.isValid) return

        // Retyping the same query must not spend another request. A failed search
        // is retried though -- the user pressed search again because it did not
        // work, so "already searched for" is not a reason to do nothing.
        //
        // Compared against [SearchUiState.activeTypedQuery], not `activeQuery`: the
        // latter carries the funnel's terms, so a plain retype of the same text
        // would never match it and every submit would spend a request.
        if (query == state.activeTypedQuery && state.galleries.isNotEmpty()) return

        load(page = 1, query = query, sort = state.sort)

        // Bumped even when the load above short-circuits into an error, so the
        // screen collapses the field on every submit rather than only on the ones
        // that produced results.
        _uiState.update { it.copy(submitCount = it.submitCount + 1) }
    }

    fun onSortChange(sort: GallerySortOrder) {
        if (sort == _uiState.value.sort) return
        _uiState.update { it.copy(sort = sort) }

        val current = _uiState.value
        // Changing the order only makes sense once there is a query to reorder.
        //
        // [activeTypedQuery], not [activeQuery]: the latter already has the
        // panel's terms folded in, and re-composing it would carry them in as if
        // the user had typed them -- which would then suppress the panel and pin
        // the old filter even after it was changed.
        if (current.activeTypedQuery.isNotBlank()) {
            load(page = 1, query = current.activeTypedQuery, sort = sort)
        }
    }

    /**
     * Commits a filter the panel produced.
     *
     * An unchanged filter is a no-op, for the same reason as on Home: the panel
     * commits on every dismissal, including one where nothing was touched, and
     * re-querying then would spend a request against a budget of ten a minute and
     * throw away the page the user was on for identical results.
     *
     * A changed filter restarts at page 1 -- page 40 of the old result set means
     * nothing in the new one.
     *
     * Nothing happens before a first search: there is no query to narrow, and
     * issuing one would search for the panel's terms alone, which is not what the
     * funnel over an empty screen looks like it does.
     *
     * # Not written back
     *
     * The panel here edits *this search*, not the feed. [FeedFilterPreferences] is
     * deliberately untouched: the funnel is inherited from Home, not owned by this
     * screen, and a search for one narrow thing is not a request to narrow the
     * whole feed from now on. Leaving the screen discards the edit with the view
     * model, so coming back starts from the feed's conditions again.
     */
    fun applyFilter(filter: FeedFilter) {
        if (filter == _uiState.value.filter) return
        _uiState.update { it.copy(filter = filter, filterEditedHere = true) }

        val state = _uiState.value
        if (state.activeTypedQuery.isBlank()) return

        load(page = 1, query = state.activeTypedQuery, sort = filter.sort)

        // Collapses the field, matching a submit: the funnel is a way of asking a
        // question too, and leaving the box open would suggest it is still being
        // edited.
        _uiState.update { it.copy(submitCount = it.submitCount + 1) }
    }

    fun goToFirstPage() = goToPage(1)
    fun goToPreviousPage() = goToPage(_uiState.value.currentPage - 1)
    fun goToNextPage() = goToPage(_uiState.value.currentPage + 1)
    fun goToLastPage() = goToPage(_uiState.value.totalPages)

    /**
     * Jumps to [page], ignoring out-of-range and duplicate requests.
     *
     * Public as well as used by the four navigation buttons: the page label is
     * tappable and can carry any number the user typed, so that path needs the same
     * guard.
     */
    fun goToPage(page: Int) {
        val state = _uiState.value
        if (state.isPageLoading || page < 1 || page > state.totalPages) return
        if (page == state.currentPage) return
        if (state.activeTypedQuery.isBlank()) return
        load(page = page, query = state.activeTypedQuery, sort = state.sort)
    }

    /** Retries whatever failed last. */
    fun retry() {
        val state = _uiState.value
        if (state.activeTypedQuery.isBlank()) return
        load(page = state.currentPage, query = state.activeTypedQuery, sort = state.sort)
    }

    /**
     * Replaces the running query with [next] after a term was deleted.
     *
     * `next` arrives already cut -- the screen owns the source string and the token
     * ranges, so the arithmetic lives where the text does. What happens here is the
     * transition: the box and the results both have to agree with the deletion, and
     * the search has to run again.
     *
     * # Three writes, one state
     *
     * [query] is set as well as [activeTypedQuery]. The capsules describe
     * [activeTypedQuery], and leaving the *field* holding the term that was just
     * deleted would reopen the dialog on a query the results no longer match -- the
     * same disagreement `onQueryChange` exists to prevent.
     *
     * An emptied query goes back to the syntax help rather than searching for
     * nothing: `/search` refuses a blank query with a 400, and "no terms left" is not
     * a search, it is the state this screen starts in.
     *
     * # No submit counter
     *
     * The counter is what tells the screen "a search ran, collapse the field". Here
     * the field is already collapsed -- the capsules are only drawn in that state --
     * so bumping it would collapse a box that is not open and, worse, would count as
     * a submit for anything else that watches it.
     */
    fun removeTerm(next: String) {
        val trimmed = next.trim()
        val parsed = SearchQueryParser.parse(trimmed)

        _uiState.update {
            val filter = if (it.showFilter) it.filter else FeedFilter()
            val effective = if (trimmed.isEmpty() || !parsed.isValid) {
                trimmed
            } else if (filter.hasQueryTerms) {
                QueryComposer.compose(typed = trimmed, filter = filter, parsed = parsed)
            } else {
                trimmed
            }
            it.copy(
                query = trimmed,
                parsed = parsed,
                activeTypedQuery = trimmed,
                activeQuery = effective,
            )
        }

        if (trimmed.isEmpty() || !parsed.isValid) {
            // Nothing left to run. The grid drops back to the syntax help, which is
            // also where the user would land after clearing the field by hand.
            loadJob?.cancel()
            _uiState.update {
                it.copy(
                    galleries = emptyList(),
                    currentPage = 1,
                    totalPages = 1,
                    isLoading = false,
                    isPageLoading = false,
                    hasSearched = false,
                    error = null,
                )
            }
            return
        }

        load(page = 1, query = trimmed, sort = _uiState.value.sort)
    }
    /** Applies one of the syntax hints, appending to whatever is already there. */
    fun applyExample(example: String) {
        val current = _uiState.value.query
        val next = when {
            current.isBlank() -> example
            current.endsWith(" ") -> current + example
            else -> "$current $example"
        }
        onQueryChange(next)
    }

    fun clear() = onQueryChange("")

    /**
     * Fetches one page.
     *
     * Cancels any request still in flight so a slow answer for an abandoned query
     * cannot land on top of the current one -- which would show results that do
     * not match the text in the field.
     */
    private fun load(page: Int, query: String, sort: GallerySortOrder) {
        loadJob?.cancel()

        val state = _uiState.value

        // With the setting off, the search is an ordinary one: no inherited terms
        // and no inherited sort. Feeding the filter in anyway would mean results
        // silently narrowed by a condition no control on this screen admits to --
        // the panel is hidden in that mode, so there would be nothing to point at.
        //
        // The panel's conditions are folded in here, at the one place every request
        // passes through, rather than at each caller. A merge applied at `submit`
        // alone would be missing from a page jump, a retry and a sort change -- all
        // of which re-send "the current query" and would therefore silently drop
        // the filter after the first page.
        val filter = if (state.showFilter) state.filter else FeedFilter()

        // The sort follows the same switch, from the same source. While the funnel
        // is on it *is* the sort control -- this screen has no chips of its own in
        // that mode -- so reading the panel's value here is what makes changing the
        // order from the panel take effect.
        val effectiveSort = if (state.showFilter) filter.sort else sort

        val effective = if (filter.hasQueryTerms) {
            QueryComposer.compose(
                typed = query,
                filter = filter,
                parsed = SearchQueryParser.parse(query),
            )
        } else {
            query
        }

        // Distinguishes the first load of a query from a page jump: the first has
        // nothing to show and wants a spinner, the second keeps the old page
        // visible and only spins in the page bar.
        val isPageJump = _uiState.value.galleries.isNotEmpty() && page != 1
        _uiState.update {
            it.copy(
                isLoading = !isPageJump,
                isPageLoading = isPageJump,
                error = null,
                activeQuery = effective,
                activeTypedQuery = query,
                activeSort = effectiveSort,
            )
        }

        loadJob = viewModelScope.launch {
            galleryRepository.search(query = effective, sort = effectiveSort, page = page).fold(
                onSuccess = { paged ->
                    _uiState.update {
                        it.copy(
                            galleries = paged.items,
                            currentPage = page,
                            totalPages = paged.totalPages.coerceAtLeast(1),
                            isLoading = false,
                            isPageLoading = false,
                            hasSearched = true,
                            error = null,
                        )
                    }
                },
                onFailure = { error ->
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            isPageLoading = false,
                            hasSearched = true,
                            error = error as? ApiException ?: ApiException.Unknown(error),
                        )
                    }
                },
            )
        }
    }

}

/**
 * Reads the query out of the navigation arguments, if this instance was opened
 * with one.
 *
 * Kept out of the constructor body: the tab destination has no such argument, so
 * the lookup has to tolerate its absence rather than assert it.
 */
private object SearchRouteArgs {
    fun query(handle: SavedStateHandle): String {
        val raw = handle.get<String>(com.example.nhentai.ui.navigation.Destination.SearchQuery.ARG_QUERY)
        return com.example.nhentai.ui.navigation.Destination.SearchQuery.decode(raw)
    }
}
