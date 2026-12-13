package com.example.nhentai.ui.feature.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.FilterAlt
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.nhentai.R
import com.example.nhentai.domain.model.Gallery
import com.example.nhentai.domain.repository.GallerySortOrder
import com.example.nhentai.domain.search.QueryTerms
import com.example.nhentai.domain.search.SearchToken
import com.example.nhentai.domain.search.SuggestionQuery
import com.example.nhentai.ui.common.searchLabel
import com.example.nhentai.ui.component.EmptyState
import com.example.nhentai.ui.component.gallerySkeletonItems
import com.example.nhentai.ui.component.FloatingPill
import com.example.nhentai.ui.component.GalleryGridDefaults
import com.example.nhentai.ui.component.RoundActionButton
import com.example.nhentai.ui.component.RoundActionDefaults
import com.example.nhentai.ui.component.PageBar
import com.example.nhentai.ui.component.PageBarDefaults
import com.example.nhentai.ui.component.QueryTermsRow
import com.example.nhentai.ui.feature.home.FeedFilterSheet
import com.example.nhentai.ui.feature.home.GalleryCard
import com.example.nhentai.ui.navigation.ChromeVisibility
import com.example.nhentai.ui.navigation.rememberChromeVisibility
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Search screen: query box, sort selector, results grid and a page bar.
 *
 * The header floats over the grid rather than occupying a slot above it. That is
 * what lets the results reach the top of the display when the chrome hides, and
 * what makes the space between the two pills show the artwork behind them instead
 * of a solid strip.
 *
 * # What makes that safe
 *
 * Fitting a floating header to a scrolling list is easy to get wrong, and the
 * obvious version is wrong in a way that only shows up under a finger. Putting
 * `padding(top = headerHeight * fraction)` on the grid's *parent* changes the
 * container's measured height every frame, and a scroll container that resizes
 * mid-drag moves its content out from under the touch -- the list appears to
 * outrun the finger. Reserving the same space through the grid's own
 * `contentPadding` does not participate in measurement at all, which is why Home
 * does it that way and why this does now too.
 */
@Composable
fun SearchRoute(
    onGalleryClick: (galleryId: Long, bounds: Rect, cover: Any, gallery: Gallery) -> Unit,
    modifier: Modifier = Modifier,
    chrome: ChromeVisibility = rememberChromeVisibility(),
    viewModel: SearchViewModel = hiltViewModel(),
    suggestions: SearchSuggestionsViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    // Survives leaving the composition, so returning from a gallery lands where the
    // list was left rather than at the top.
    val gridState = rememberSaveable(saver = LazyGridState.Saver) { LazyGridState() }

    // Local, like the query dialog's: transient UI state with no meaning beyond
    // the screen.
    var showFilterSheet by rememberSaveable { mutableStateOf(false) }

    // Pixel scroll deltas come from `chrome.nestedScrollConnection` attached to the
    // grid; this effect attaches the animation scope and settles the chrome once
    // scrolling stops.
    LaunchedEffect(gridState) {
        chrome.attachScope(this)

        snapshotFlow { gridState.isScrollInProgress }.collect { inProgress ->
            if (!inProgress) {
                chrome.settle(atTop = !gridState.canScrollBackward)
            }
        }
    }

    // A new result set starts at the top, without moving the chrome: a
    // programmatic jump is still a scroll and would otherwise slide it out.
    //
    // Guarded so returning from a gallery does not undo the restored scroll
    // position. A `LaunchedEffect` restarts when this composable re-enters the
    // composition -- which is exactly what happens on the way back -- and although
    // neither key had changed, the reset ran anyway.
    // Seeded with the state starts at, not a sentinel: see the same note on Home.
    // Keyed on `activeTypedQuery`, not `activeQuery`: the latter carries the
    // funnel's terms, so it changes when the funnel changes even if the text in
    // the box did not -- and this effect is only meant to fire for a genuine new
    // result set. The seed has to match the key, or the very first pass is treated
    // as a new query.
    var resetForQuery by rememberSaveable { mutableStateOf(uiState.activeTypedQuery) }
    var resetForActiveQuery by rememberSaveable { mutableStateOf(uiState.activeQuery) }
    var resetForSort by rememberSaveable { mutableStateOf(uiState.activeSort) }

    LaunchedEffect(uiState.activeTypedQuery, uiState.activeSort, uiState.activeQuery) {
        // `activeQuery` is included because changing the funnel also starts a new
        // result set -- the grid must not stay scrolled to where page 3 of the
        // previous query happened to be. It is checked separately from the typed
        // text so a funnel change alone still resets, without the typed-text guard
        // above swallowing it.
        val typedChanged = resetForQuery != uiState.activeTypedQuery
        val activeChanged = resetForActiveQuery != uiState.activeQuery
        val sortChanged = resetForSort != uiState.activeSort
        if (!typedChanged && !activeChanged && !sortChanged) return@LaunchedEffect

        resetForQuery = uiState.activeTypedQuery
        resetForActiveQuery = uiState.activeQuery
        resetForSort = uiState.activeSort

        chrome.holdDuringProgrammaticScroll {
            gridState.scrollToItem(0)
        }
    }

    SearchContent(
        uiState = uiState,
        onQueryChange = viewModel::onQueryChange,
        onSubmit = {
            // Ask first, then collapse. A malformed query is rejected inside the view
            // model's `submit` without bumping the counter and without loading, so
            // the box has to stay open for the user to fix the term -- which is why
            // the collapse lives in SearchContent, keyed on the counter, rather than
            // here where it would run regardless of whether a search started.
            viewModel.submit()
            // A suggestion panel under a query that has just been sent is an answer
            // to a question already answered.
            suggestions.clear()
        },
        onSortChange = viewModel::onSortChange,
        onFilterClick = { showFilterSheet = true },
        onExampleClick = viewModel::applyExample,
        onClear = viewModel::clear,
        onFirst = viewModel::goToFirstPage,
        onPrevious = viewModel::goToPreviousPage,
        onNext = viewModel::goToNextPage,
        onLast = viewModel::goToLastPage,
        onGoToPage = viewModel::goToPage,
        onRetry = viewModel::retry,
        onGalleryClick = onGalleryClick,
        gridState = gridState,
        chromeFraction = { chrome.fraction },
        nestedScrollConnection = chrome.nestedScrollConnection,
        suggestions = suggestions,
        onRemoveTerm = { token ->
            // The typed query, not the composed one: the capsule's range was measured
            // in what the user wrote, and cutting a span out of a string that also
            // carries the funnel's inherited terms would remove the wrong characters.
            val next = QueryTerms.without(uiState.activeTypedQuery, token.range)
            viewModel.removeTerm(next)
        },
        modifier = modifier,
    )

    if (showFilterSheet) {
        FeedFilterSheet(
            initial = uiState.filter,
            onApply = viewModel::applyFilter,
            onDismiss = { showFilterSheet = false },
        )
    }
}

@Composable
private fun SearchContent(
    uiState: SearchUiState,
    onQueryChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onSortChange: (GallerySortOrder) -> Unit,
    onFilterClick: () -> Unit,
    onExampleClick: (String) -> Unit,
    onClear: () -> Unit,
    onFirst: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onLast: () -> Unit,
    onGoToPage: (Int) -> Unit,
    onRetry: () -> Unit,
    onGalleryClick: (galleryId: Long, bounds: Rect, cover: Any, gallery: Gallery) -> Unit,
    gridState: LazyGridState,
    chromeFraction: () -> Float,
    nestedScrollConnection: NestedScrollConnection,
    suggestions: SearchSuggestionsViewModel,
    /**
     * Drops one term from the running query and re-runs it.
     *
     * Resolved here rather than in the view model because the deletion is a string
     * operation on the *typed* query, which only this screen holds -- the view model
     * has no business knowing where in the source string a token sat.
     */
    onRemoveTerm: (SearchToken) -> Unit,
    modifier: Modifier = Modifier,
) {
    // The field owns cursor and selection; the text also lives in the ViewModel so
    // highlighting and the request can never disagree with what is shown.
    var fieldValue by remember(uiState.query) {
        mutableStateOf(TextFieldValue(uiState.query, TextRange(uiState.query.length)))
    }

    val density = LocalDensity.current
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current

    // Where the caret sits in `fieldValue`, for the suggestion panel.
    //
    // Tracked here rather than read off `fieldValue` inside the effect below: a
    // caret move is not an edit, so it does not change `fieldValue.text` and would
    // not retrigger a `LaunchedEffect` keyed only on the text -- the panel would keep
    // describing the previous word after the user tapped back into an earlier one.
    var caret by remember(uiState.query) { mutableIntStateOf(uiState.query.length) }

    val suggestionState by suggestions.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(uiState.query, suggestions) {
        snapshotFlow { fieldValue.text to caret }
            .distinctUntilChanged()
            .collect { (text, cursor) ->
                suggestions.onPrefixChanged(SuggestionQuery.resolve(text, cursor))
            }
    }

    // Whether the screen is in its no-results state, where the field owns the row.
    //
    // Once a search has run the header belongs to the results -- chips and a round
    // button -- and changing the query happens through that button's dialog. Before
    // any search there is nothing to show but the field itself, so it keeps the row
    // and the user lands ready to type (see the focus effect below).
    //
    // Cleared on submit so the chips and the button come back the moment there are
    // results to look at.
    // Seeded false when the route already carries a query. Such a screen is not a
    // visitor arriving at an empty search box -- the search has been asked for
    // already -- so the header belongs to the results from the first frame. Leaving
    // it true drew a full-width empty field for the length of the push animation and
    // then collapsed it.
    var boxOpen by remember {
        mutableStateOf(uiState.activeQuery.isEmpty() && !uiState.hasSearched)
    }

    // Whether the search dialog is up.
    //
    // Once results are on screen the header belongs to the results -- chips and a
    // button -- and asking for a different query is an interruption of that, not a
    // permanent editor squeezed into the corner. A dialog says so: it takes the
    // whole width for typing and then gets out of the way again.
    var showSearchDialog by remember { mutableStateOf(false) }

    // Watches the submit counter and collapses the box when it moves.
    //
    // Seeded with the current value so the first composition is a no-op: the effect
    // fires once on entry with no previous value to compare against, and without
    // this it would collapse the box that `LaunchedEffect(Unit)` below is about to
    // focus.
    var seenSubmits by remember { mutableIntStateOf(uiState.submitCount) }

    LaunchedEffect(uiState.submitCount) {
        if (uiState.submitCount == seenSubmits) return@LaunchedEffect
        seenSubmits = uiState.submitCount
        // A search actually ran, so the box has served its purpose: collapse to the
        // round button, drop the caret and put the keyboard away. A rejected query
        // never reaches here -- the view model does not bump the counter for it --
        // so the user keeps the field and the keyboard to fix the term in.
        boxOpen = false
        focusRequester.freeFocus()
        keyboard?.hide()
    }

    // Opening the screen with no results yet is the same act as tapping the search
    // icon on Home: the user asked to search, so they should land with the caret in
    // the field and the keyboard up, not on a round button they have to tap again.
    //
    // `LaunchedEffect(Unit)` rather than keyed on state: this is a one-shot for the
    // first composition of the destination. Returning from a gallery re-enters the
    // composition, but by then `hasSearched` is true and nothing happens.
    // A route that already carries a query is excluded: that search has been asked
    // for, the field is showing its results, and pulling the keyboard up over them
    // would undo the thing the user just did on the previous screen.
    LaunchedEffect(Unit) {
        if (!uiState.hasSearched && uiState.activeQuery.isEmpty()) {
            focusRequester.requestFocus()
        }
    }

    // Measured, not assumed -- the same lesson Home's pill taught.
    //
    // This is the height of the header *below the status bar*: the inset is
    // subtracted at the point of measurement below, because the Column that is
    // measured applies `windowInsetsPadding(statusBars)` itself and so reports a
    // height that already includes it. Adding the inset again at the call site (see
    // `topInset` further down) is what made this screen's first row of cards start
    // 156px lower than the feed's.
    var headerHeight by remember { mutableStateOf(0.dp) }
    var pagerHeight by remember { mutableStateOf(PageBarDefaults.EstimatedHeight) }

    // The strip the header sits below. Reserved inside the grid, never applied to
    // an ancestor, so it does not affect the scroll container's measurement.
    val statusBarInset = with(density) {
        WindowInsets.statusBars.getTop(density).toDp()
    }

    // No navigation-bar inset is read here. This screen is a destination inside
    // NhentaiApp's NavHost, whose `modifier` already subtracts the bottom-bar
    // padding, so the gesture bar is accounted for one level up. Reading
    // `navigationBars` here as well would subtract it twice and float the page bar
    // above the navigation area.

    // Sorting only means something once there are results to order.
    val showSortRow = uiState.hasSearched && !uiState.hasSyntaxError

    // Writing takes the whole row.
    //
    // A field sharing a phone width with five chips is too narrow to see a query in,
    // and while it has unsubmitted text the chips are not what the user is reaching
    // for. So the field fills the row while it is being written into, and the chips
    // come back the moment a search runs.
    //
    // Two cases count as writing:
    //  - there is text that has not been submitted yet; and
    //  - nothing has been searched on this screen at all, which is where the user
    //    lands after tapping Home's search icon and where an empty field still has
    //    to be the full width of the row.
    //
    // Deliberately *not* `fieldFocused || ...`. Focus is a fragile signal: a
    // `freeFocus()` that does not take (the field was already detached, or an IME
    // held it) leaves it stuck true, and then the chips and the page bar stay gone
    // for good -- which is exactly the bug this replaces. The two conditions above
    // are facts about the query, and they cannot get stuck.
    val editing = uiState.isEditing || (boxOpen && !uiState.hasSearched)

    Box(modifier = modifier.fillMaxSize()) {
        // Content fills the whole screen and starts at y=0. The header's space is
        // reserved inside the grid rather than above it, which is what keeps the
        // top of the screen showing artwork once the chrome has gone.
        Results(
            uiState = uiState,
            gridState = gridState,
            onExampleClick = onExampleClick,
            onRetry = onRetry,
            onGalleryClick = onGalleryClick,
            // Constant, not scaled by the header's visibility: reserving *less*
            // space while the header is hidden would shift every card up and then
            // back down again as it returns, which is the double movement Home's
            // note about `maxOf` avoids.
            topInset = statusBarInset + headerHeight,
            bottomInset = pagerHeight,
            // The header draws the hint block while the field is being written into,
            // so the copy down here has to stand aside or the help appears twice.
            showHint = !editing,
            nestedScrollConnection = nestedScrollConnection,
        )

        // Header, floating. Never removed from composition: an early return would
        // make it pop rather than slide.
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer {
                    val v = (if (editing) 1f else chromeFraction()).coerceIn(0f, 1f)
                    val headerSlide = (headerHeight + RoundActionDefaults.SlideOvershoot).toPx()
                    translationY = -headerSlide * (1f - v)
                    alpha = v
                }
                .onSizeChanged { size ->
                    // The column carries the status-bar padding, so the measurement
                    // already includes it. Subtracting it here is what keeps
                    // `headerHeight` a pure "how much header" number, which is all
                    // the grid wants -- it adds the inset itself.
                    val measured = with(density) { size.height.toDp() } - statusBarInset
                    if (measured != headerHeight) headerHeight = measured
                }
                .windowInsetsPadding(WindowInsets.statusBars)
                // No vertical padding at the bottom.
                //
                // The row already stands off the status bar by the window inset, and
                // the grid reserves exactly this column's height below the inset. A
                // bottom pad here was therefore space reserved twice -- and the row of
                // cards started visibly lower than the feed's, which is the thing this
                // whole pair of numbers exists to line up.
                .padding(horizontal = 12.dp)
                .padding(top = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            // One row, and only ever one of the two controls in it.
            //
            //  - An unsubmitted query is being written: the field takes the whole
            //    row. Sharing it with the chips is what produced three squeezed
            //    chips of 27dp each with their labels clipped -- a phone width
            //    cannot hold five 120dp chips and a text field at once, so one of
            //    them has to win, and while typing it is the field.
            //  - Otherwise (results shown): the chips take the row and the round
            //    button sits at its right edge, exactly as on Home. Changing the
            //    query then happens through that button's dialog, not inline.
            //
            // The sort row is not rendered at all while editing rather than merely
            // hidden, so it cannot steal width from the field.
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (editing) {
                    SearchField(
                        value = fieldValue,
                        onValueChange = { newValue ->
                            fieldValue = newValue
                            onQueryChange(newValue.text)
                        },
                        tokens = uiState.parsed.tokens,
                        onClear = {
                            fieldValue = TextFieldValue("")
                            caret = 0
                            onClear()
                            suggestions.clear()
                        },
                        onSearch = onSubmit,
                        modifier = Modifier.fillMaxWidth(),
                        // Focus modifiers go into the field itself; see the note on
                        // `fieldModifier` in SearchField.
                        fieldModifier = Modifier.focusRequester(focusRequester),
                        onCaretChanged = { caret = it },
                    )
                } else {
                    // The sort chips and the funnel are mutually exclusive, and the
                    // setting decides which one this row carries.
                    //
                    // With the funnel on it *is* the sort control -- its panel has
                    // the same five options Home offers -- so showing the chips as
                    // well would put two controls on one value, and touching either
                    // would leave the other describing a sort the results are not
                    // using. With the funnel off there is no other way to ask for
                    // anything, so the chips come back and the row behaves exactly
                    // as it did before the funnel existed.
                    val removable = if (!editing && uiState.hasSearched) {
                        QueryTerms.of(uiState.activeTypedQuery)
                    } else {
                        emptyList()
                    }
                    val showSortChips = !uiState.showFilter && showSortRow

                    if (showSortChips) {
                        SortChipRow(
                            selected = uiState.sort,
                            onSelect = onSortChange,
                            // Shares the flexible space with the capsules rather
                            // than taking it all: both scroll internally, so a
                            // narrower share costs a swipe rather than a control.
                            // The capsules are given the larger share because they
                            // describe *this* search, where the chips are one
                            // setting.
                            modifier = Modifier.weight(if (removable.isEmpty()) 1f else 0.8f),
                        )
                        Spacer(Modifier.width(6.dp))
                    }

                    // The running query, in the space the buttons leave.
                    //
                    // `activeTypedQuery`, not `query`: the capsules have to describe
                    // the search that produced what is on screen, and the field is
                    // allowed to hold something else while it is being edited.
                    if (removable.isNotEmpty()) {
                        QueryTermsRow(
                            tokens = removable,
                            onRemove = onRemoveTerm,
                            modifier = Modifier.weight(if (showSortChips) 1.2f else 1f),
                        )
                        Spacer(Modifier.width(6.dp))
                    } else if (!showSortChips) {
                        Spacer(Modifier.weight(1f))
                    }

                    // The funnel sits to the left of the query button, mirroring
                    // Home's row: the same component, the same size and the same
                    // badge. The order matters for the same reason it does there --
                    // the control that narrows what is already showing sits nearer
                    // the content, and the one that replaces the search entirely
                    // sits at the edge.
                    //
                    // Hidden while the query is being written: the field needs the
                    // whole width.
                    if (uiState.showFilter) {
                        RoundActionButton(
                            icon = Icons.Outlined.FilterAlt,
                            contentDescription = stringResource(R.string.search_filter_cd),
                            onClick = onFilterClick,
                            // A dot rather than a count, matching Home: what
                            // matters is that the results are narrowed at all.
                            showBadge = uiState.filter.activeCount > 0,
                        )
                        Spacer(Modifier.width(8.dp))
                    }

                    RoundActionButton(
                        icon = Icons.Filled.Search,
                        contentDescription = stringResource(R.string.search_cd_expand),
                        onClick = { showSearchDialog = true },
                    )
                }
            }

            // The hint block, which is where the examples have always lived.
            //
            // Its shape does not change. Only its *contents* do: an empty box shows
            // the syntax help, and a word being typed swaps the heading, the sentence
            // and the example chips for the tag list, in the same place at the same
            // size. That is the whole reason this is one block rather than a help
            // paragraph and a separate card -- a card appearing over the page was a
            // different shape arriving at the first keystroke.
            if (editing) {
                // The block switches over as soon as there is something to ask for,
                // not as soon as something has come back: the switch is what the
                // request is *for*, and waiting for the answer would leave the
                // examples up through the debounce and then swap them at the same
                // moment the chips landed.
                val hasSuggestions = suggestionState.isLoading ||
                    suggestionState.items.isNotEmpty()
                SearchHintBlock(
                    title = if (hasSuggestions) {
                        stringResource(R.string.search_suggest_title)
                    } else {
                        null
                    },
                    description = if (hasSuggestions) {
                        stringResource(R.string.search_suggest_desc)
                    } else {
                        stringResource(R.string.search_syntax_desc)
                    },
                    // Examples and the tag list are alternatives, not companions: the
                    // block has one set of contents, and which one depends on whether
                    // the field has something the server can answer.
                    onExampleClick = if (hasSuggestions) null else onExampleClick,
                    suggestions = if (hasSuggestions) {
                        {
                            SearchSuggestionsPanel(
                                items = suggestionState.items,
                                isLoading = suggestionState.isLoading,
                                onPick = { tag ->
                                    SuggestionQuery.apply(fieldValue.text, caret, tag)
                                        ?.let { applied ->
                                            fieldValue = TextFieldValue(
                                                applied.text,
                                                TextRange(applied.caret),
                                            )
                                            caret = applied.caret
                                            onQueryChange(applied.text)
                                        }
                                },
                                onPickSpecial = { keyword ->
                                    val applied = SuggestionQuery.applyKeyword(
                                        fieldValue.text,
                                        caret,
                                        keyword,
                                    )
                                    fieldValue = TextFieldValue(
                                        applied.text,
                                        TextRange(applied.caret),
                                    )
                                    caret = applied.caret
                                    onQueryChange(applied.text)
                                },
                            )
                        }
                    } else {
                        null
                    },
                )
            }

            // The underline in the field says "something here is wrong"; this says
            // what. Colour alone would not survive greyscale.
            //
            // Always shown, because the field is always shown: there is no state in
            // which the complaint could refer to something off screen.
            uiState.parsed.errors.firstOrNull()?.let { error ->
                Text(
                    messageFor(error),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 8.dp),
                )
            }
        }

        // Page bar, anchored to the bottom of the content area.
        //
        // Not conditional on `editing`: while the user types, the results below are
        // the previous search, and those are still what the bar pages through. It
        // was gated on `editing` once, which made the bar vanish for the whole time
        // the field had focus -- so a search that left the caret in the field lost
        // its pager entirely.
        if (uiState.galleries.isNotEmpty() && !uiState.hasSyntaxError) {
            PageBar(
                currentPage = uiState.currentPage,
                totalPages = uiState.totalPages,
                isLoading = uiState.isPageLoading,
                onFirst = onFirst,
                onPrevious = onPrevious,
                onNext = onNext,
                onLast = onLast,
                onGoToPage = onGoToPage,
                onHeightChanged = { pagerHeight = it },
                modifier = Modifier.align(Alignment.BottomCenter),

            )
        }

        // The search dialog, for changing the query once results are on screen.
        if (showSearchDialog) {
            com.example.nhentai.ui.component.SearchQueryDialog(
                initial = uiState.query,
                onConfirm = { query ->
                    showSearchDialog = false
                    // Typing happens inside the dialog, against its own copy -- so the
                    // header never sees a half-written query and never flips into its
                    // full-width editing layout behind the dialog. Only the
                    // confirmed text is handed to the view model, and the field is
                    // left holding exactly that.
                    fieldValue = TextFieldValue(query)
                    onQueryChange(query)
                    onSubmit()
                },
                onDismiss = { showSearchDialog = false },
            )
        }
    }
}

/**
 * The grid, or whatever stands in for it.
 *
 * Both insets are applied through the scroll container's own padding, never
 * through a modifier on an ancestor. That distinction is the whole reason this
 * screen scrolls smoothly: `contentPadding` is part of the layout the container
 * computes, whereas padding on the parent changes the container's own size.
 */
@Composable
private fun Results(
    uiState: SearchUiState,
    gridState: LazyGridState,
    onExampleClick: (String) -> Unit,
    onRetry: () -> Unit,
    onGalleryClick: (galleryId: Long, bounds: Rect, cover: Any, gallery: Gallery) -> Unit,
    topInset: Dp,
    bottomInset: Dp,
    /**
     * False while the query is being written, when the header carries the hint block
     * itself and a second copy here would say everything twice.
     */
    showHint: Boolean,
    nestedScrollConnection: NestedScrollConnection = object : NestedScrollConnection {},
) {
    when {
        uiState.isEmptyQuery -> {
            if (!showHint) return
            SearchHintBlock(
                description = stringResource(R.string.search_syntax_desc),
                onExampleClick = onExampleClick,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = topInset)
                    .padding(horizontal = 20.dp, vertical = 8.dp),
            )
        }

        uiState.hasSyntaxError -> {
            CentredMessage(stringResource(R.string.search_fix_term), topInset)
        }

        uiState.error != null && uiState.galleries.isEmpty() -> {
            Box(
                Modifier.fillMaxSize().padding(top = topInset, bottom = bottomInset),
                contentAlignment = Alignment.Center,
            ) {
                EmptyState(
                    icon = Icons.Outlined.SearchOff,
                    title = stringResource(R.string.search_failed_title),
                    // The raw exception message: it is whatever the server said,
                    // and ErrorState's own phrasing is not what this screen is
                    // showing -- this is a search-specific empty state with a
                    // retry button, not a generic failure view.
                    description = uiState.error.message,
                    actionLabel = stringResource(R.string.action_retry),
                    onAction = onRetry,
                )
            }
        }

        uiState.showEmptyResults -> {
            Box(
                Modifier.fillMaxSize().padding(top = topInset, bottom = bottomInset),
                contentAlignment = Alignment.Center,
            ) {
                EmptyState(
                    icon = Icons.Outlined.SearchOff,
                    title = stringResource(R.string.search_no_results_title),
                    description = stringResource(
                        R.string.search_no_results_desc,
                        uiState.activeQuery,
                    ),
                )
            }
        }

        else -> {
            LazyVerticalGrid(
                columns = GridCells.Fixed(GalleryGridDefaults.COLUMNS),
                state = gridState,
                modifier = Modifier
                    .fillMaxSize()
                    .nestedScroll(nestedScrollConnection),
                // The same numbers as the feed's grid, from one place. These were
                // literals here and literals there; two sets of the same three values
                // is exactly the pair that drifts.
                contentPadding = PaddingValues(
                    start = GalleryGridDefaults.Spacing,
                    end = GalleryGridDefaults.Spacing,
                    top = topInset,
                    bottom = bottomInset + GalleryGridDefaults.Spacing,
                ),
                horizontalArrangement = Arrangement.spacedBy(GalleryGridDefaults.Spacing),
                verticalArrangement = Arrangement.spacedBy(GalleryGridDefaults.Spacing),
            ) {
                // The skeleton is drawn by this grid rather than by a branch above
                // it.
                //
                // Selecting between two `when` branches would mean two different
                // `LazyVerticalGrid` instances, so the swap would destroy one grid
                // and build the other -- and a freshly built lazy grid measures at
                // nothing for its first frame, which reads as the page sliding up
                // and dropping back when the results arrive.
                val showSkeleton = uiState.isLoading || uiState.isPageLoading

                if (showSkeleton) {
                    // Blocks where the cards will be rather than a spinner in the
                    // middle of an empty screen.
                    gallerySkeletonItems()
                } else {
                    items(uiState.galleries, key = { it.id }) { gallery ->
                        GalleryCard(
                            gallery = gallery,
                            onClick = { bounds, cover, gallery ->
                                onGalleryClick(gallery.id, bounds, cover, gallery)
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CentredMessage(text: String, topInset: Dp) {
    Box(
        Modifier.fillMaxSize().padding(top = topInset),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * Sort selector, as one chip per option.
 *
 * The options used to share a single full-width pill, each one a bare
 * `TextButton` with an underline under the selected label. Five words inside one
 * capsule read as a container that happened to have text in it rather than as a
 * row of choices -- and the capsule itself spanned the whole screen for no reason
 * beyond "that is how wide the row was".
 *
 * Each option now carries its own pill, so the *shape* says "this is one option"
 * and the selection is a filled surface rather than a typographic hint. The labels
 * stay abbreviated (`searchLabel()`): five chips still have to fit a phone width
 * before the row starts scrolling.
 */
@Composable
private fun SortChipRow(
    selected: GallerySortOrder,
    onSelect: (GallerySortOrder) -> Unit,
    modifier: Modifier = Modifier,
) {
    // The five options, in order. Labels come from `searchLabel()`, which is the
    // abbreviated form: the row has five chips across and "This week" does not
    // fit where "Week" does.
    val options = listOf(
        GallerySortOrder.DATE,
        GallerySortOrder.POPULAR_TODAY,
        GallerySortOrder.POPULAR_WEEK,
        GallerySortOrder.POPULAR_MONTH,
        GallerySortOrder.POPULAR,
    )

    LazyRow(
        modifier = modifier,
        // Vertical padding leaves room for the chips' drop shadows, which a
        // scroll container would otherwise clip along its own bounds. Horizontal
        // padding does the same at the two ends of the row.
        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {        items(options.size) { index ->
            val option = options[index]
            val isSelected = option == selected

            FloatingPill(
                // The selected chip is *filled*, not merely bolder: at a glance a
                // row of translucent pills with one slightly heavier label is easy
                // to misread, and the whole point of a selection control is that
                // it can be read without comparing five labels.
                color = if (isSelected) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surface.copy(alpha = 0.94f)
                },
            ) {
                TextButton(
                    onClick = { onSelect(option) },
                    colors = androidx.compose.material3.ButtonDefaults.textButtonColors(
                        contentColor = if (isSelected) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    ),
                    // Tighter than the old shared pill's padding: the chip now
                    // provides the frame, so the button only needs to inset the
                    // label from it.
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    Text(
                        option.searchLabel(),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
