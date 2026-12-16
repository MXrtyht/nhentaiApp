package com.example.nhentai.ui.feature.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.FilterAlt
import androidx.compose.material.icons.outlined.ImageSearch
import androidx.compose.material.icons.outlined.WifiOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.nhentai.R
import com.example.nhentai.data.remote.ApiException
import com.example.nhentai.domain.model.Gallery
import com.example.nhentai.ui.component.BannerMessage
import com.example.nhentai.ui.component.BannerTone
import com.example.nhentai.ui.component.EmptyState
import com.example.nhentai.ui.component.ErrorState
import com.example.nhentai.ui.component.GalleryGridDefaults
import com.example.nhentai.ui.component.ImageSearchDialog
import com.example.nhentai.ui.component.gallerySkeletonItems
import com.example.nhentai.ui.component.PageBar
import com.example.nhentai.ui.component.PageBarDefaults
import com.example.nhentai.ui.component.PullToRefresh
import com.example.nhentai.ui.component.RoundActionButton
import com.example.nhentai.ui.component.RoundActionDefaults
import com.example.nhentai.ui.component.LocalBannerQueue
import com.example.nhentai.ui.component.SearchQueryDialog
import com.example.nhentai.ui.navigation.BottomBarHeight
import com.example.nhentai.ui.navigation.ChromeVisibility
import com.example.nhentai.ui.navigation.rememberChromeVisibility
import kotlinx.coroutines.launch

/**
 * Home screen: a two-column grid of galleries with explicit page navigation and a
 * filter sheet in the header.
 *
 * There is deliberately no top app bar and no infinite scrolling — the grid starts
 * under the status bar, and each page is fetched on demand so the user always
 * knows where they are in the catalogue.
 *
 * The header is two round buttons -- filter and search -- rather than a row of
 * sort chips. Sort used to be a Latest / Popular switch up here, and then a set of
 * chips; both competed for width with the search control on a phone, and the
 * chips ended up clipped at 27dp. Every part of the query now lives in
 * `FeedFilterSheet`, behind one button that says nothing about its own state, so
 * the header has a fixed width however much is filtered.
 */
@Composable
fun HomeRoute(
    onGalleryClick: (galleryId: Long, bounds: Rect, cover: Any, gallery: Gallery) -> Unit,
    /**
     * Opens the search screen for a query typed in the dialog.
     *
     * It takes the text rather than being a bare navigation callback because the
     * dialog is a text editor: the whole point of opening it is to come out with a
     * query, and the caller is the one that knows where results live.
     */
    onSearch: (String) -> Unit,
    modifier: Modifier = Modifier,
    onImageSearch: (String) -> Unit = {},
    chrome: ChromeVisibility = rememberChromeVisibility(),
    viewModel: HomeViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    // Whether the filter sheet is open. Local to the route: it is transient UI
    // state with no meaning beyond this screen, and keeping it out of the view
    // model means a rotation simply dismisses it rather than restoring a sheet
    // over a grid that has since been reloaded.
    var showFilterSheet by rememberSaveable { mutableStateOf(false) }

    // Whether the search dialog is up.
    //
    // Held here rather than in HomeContent so it is a sibling of the grid instead of
    // a child of it: a dialog nested inside a layout is still positioned by that
    // layout. Local rather than in the view model because it is transient UI state
    // with no meaning beyond the screen -- a rotation closing it is better than
    // restoring a dialog over a feed that has since been reloaded.
    var showSearchDialog by rememberSaveable { mutableStateOf(false) }
    var showImageSearchDialog by rememberSaveable { mutableStateOf(false) }

    // Survives leaving the composition.
    //
    // `rememberLazyGridState` is destroyed when this screen leaves the composition,
    // which happens on every navigation to a detail screen. Coming back therefore
    // built a brand new state and the grid snapped to the top -- the position the
    // user had scrolled to was lost. `rememberSaveable` keeps it across that
    // round trip, so returning to the list lands where it was left.
    val gridState = rememberSaveable(saver = LazyGridState.Saver) { LazyGridState() }



    // Hide the bottom bar and the tab row while scrolling so the artwork gets the
    // full screen. The scope is handed to ChromeVisibility so it can animate the
    // transition instead of snapping between states; actual scroll deltas arrive
    // via [ChromeVisibility.nestedScrollConnection] attached to the grid.
    LaunchedEffect(gridState) {
        chrome.attachScope(this)

        snapshotFlow { gridState.isScrollInProgress }.collect { inProgress ->
            if (!inProgress) {
                chrome.settle(atTop = !gridState.canScrollBackward)
            }
        }
    }

    // A new page starts at the top of the grid.
    //
    // `scrollToItem(0)` is itself a scroll, and the scroll observer above would
    // report it: the chrome would slide out as the grid jumped back to the top and
    // then animate back in, which reads as the tab row and bottom bar blinking on
    // every page change. The grid is also told not to drive the chrome while this
    // reset happens, and the chrome is set -- not animated -- to match the state
    // the user was already in.
    // What the grid was last reset for.
    //
    // Without this, returning from a detail screen re-ran the reset: a
    // `LaunchedEffect` restarts whenever this composable re-enters the composition,
    // and although `currentPage` had not changed, the call still happened and undid
    // the restored scroll position. Recording the page makes the first pass after a
    // return a no-op.
    //
    // Seeded with the page the state starts at, not a sentinel: a sentinel made the
    // first pass differ from it, so opening the screen reset an already-top list and
    // held the scroll lock for two frames doing it.
    var resetForPage by rememberSaveable { mutableIntStateOf(uiState.currentPage) }

    LaunchedEffect(uiState.currentPage) {
        if (resetForPage == uiState.currentPage) return@LaunchedEffect
        resetForPage = uiState.currentPage

        // Keeps whatever the user currently had: shown stays shown, hidden stays
        // hidden. Forcing it visible would contradict the requirement that a page
        // change must not alter chrome state either way.
        chrome.holdDuringProgrammaticScroll {
            gridState.scrollToItem(0)
        }
    }

    // The app-wide queue rather than one owned by this screen, so a notice raised
    // here reads the same as one raised anywhere else -- and so it still shows if
    // the user has already navigated on. Every case this screen can report is a
    // failure, hence the error tone.
    val banners = LocalBannerQueue.current

    val homeMessages = homeMessageTexts()
    LaunchedEffect(viewModel, homeMessages, banners) {
        viewModel.effects.collect { effect ->
            when (effect) {
                is HomeEffect.ShowMessage -> banners.show(
                    BannerMessage(
                        text = homeMessages.getValue(effect.message),
                        tone = BannerTone.Error,
                    ),
                )
            }
        }
    }

    @Suppress("UnusedMaterial3ScaffoldPaddingParameter")
    Scaffold(
        modifier = modifier,
        // No automatic insets.
        //
        // The app's Scaffold already reserves the bottom bar and the system
        // navigation area in `innerPadding`, and passes that down through the
        // NavHost's padding. Applying the window insets here as well would count
        // the navigation bar twice.
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { _ ->
        // The padding is discarded, not forgotten: `contentWindowInsets` above is
        // zeroed and the padding's only real content would be the bottom-bar
        // height, which the NavHost in NhentaiApp already applies. The grid
        // reserves the pager's footprint through its own contentPadding.
        HomeContent(
            uiState = uiState,
            onSearchClick = { showSearchDialog = true },
            onImageSearchClick = { showImageSearchDialog = true },
            onGalleryClick = onGalleryClick,
            onRefresh = viewModel::refresh,
            onRetry = {
                viewModel.retry()
                viewModel.retryConfig()
            },
            onFirst = viewModel::goToFirstPage,
            onPrevious = viewModel::goToPreviousPage,
            onNext = viewModel::goToNextPage,
            onLast = viewModel::goToLastPage,
            onGoToPage = viewModel::goToPage,
            gridState = gridState,
            // The buttons ride with the bottom bar: one fraction, one animation,
            // all of them out of the way while reading and all back on the way up.
            chromeFraction = { chrome.fraction },
            nestedScrollConnection = chrome.nestedScrollConnection,
            onFilterClick = { showFilterSheet = true },
        )

        if (showFilterSheet) {
            FeedFilterSheet(
                initial = uiState.filter,
                // The view model decides whether this changed anything; an
                // untouched draft is a no-op rather than a reload.
                onApply = viewModel::applyFilter,
                onDismiss = { showFilterSheet = false },
            )
        }

        if (showSearchDialog) {
            SearchQueryDialog(
                // Seeded with the feed's own filter as a query, so the dialog opens
                // on the search that matches what is on screen instead of an empty
                // box -- the two are the same query expressed two ways.
                initial = "",
                onConfirm = { query ->
                    showSearchDialog = false
                    // Results belong on the search screen: it is the only place with
                    // sort, paging and syntax feedback, and the feed has none of
                    // those. Pushed rather than switched to a tab so back returns
                    // here.
                    onSearch(query)
                },
                onDismiss = { showSearchDialog = false },
            )
        }

        if (showImageSearchDialog) {
            ImageSearchDialog(
                onConfirm = { uri ->
                    showImageSearchDialog = false
                    onImageSearch(uri.toString())
                },
                onDismiss = { showImageSearchDialog = false },
            )
        }
    }
}

@Composable
private fun HomeContent(
    uiState: HomeUiState,
    /** Opens the search dialog. */
    onSearchClick: () -> Unit,
    /** Opens the reverse image search dialog. */
    onImageSearchClick: () -> Unit,
    onGalleryClick: (galleryId: Long, bounds: Rect, cover: Any, gallery: Gallery) -> Unit,
    /** Pull-to-refresh: re-fetches the page the feed is showing. */
    onRefresh: () -> Unit,
    onRetry: () -> Unit,
    onFirst: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onLast: () -> Unit,
    onGoToPage: (Int) -> Unit,
    modifier: Modifier = Modifier,
    gridState: LazyGridState = rememberLazyGridState(),
    /** 1f = shown, 0f = scrolled away. Shared with the bottom bar. */
    chromeFraction: () -> Float = { 1f },
    nestedScrollConnection: NestedScrollConnection = object : NestedScrollConnection {},
    onFilterClick: () -> Unit = {},
) {
    // Status-bar height in dp, read once per composition instead of applying an
    // inset modifier: the value is needed as a *number* to combine with the pill
    // height, and `windowInsetsPadding` cannot be mixed into a PaddingValues.
    val statusBarInset = with(LocalDensity.current) {
        WindowInsets.statusBars.getTop(this).toDp()
    }

    // Measured, not assumed: the search button reports how far down its lower edge
    // lands, and the grid reserves exactly that. Seeded with the status-bar inset
    // plus the button's own offset rather than 0, so the first frame does not
    // reserve nothing and then jump once the real height arrives.
    // The same "air under the status bar" the buttons had, so they do not start
    // flush against the scrim's lower edge and read as one block with it.
    //
    // Read rather than applied through `windowInsetsPadding`: the offset is also
    // handed to each button as a number, because a modifier cannot be combined
    // with a translated child.
    val topOffset = statusBarInset + PILL_TOP_OVERLAP

    var pillHeight by remember { mutableStateOf(RoundActionDefaults.ButtonSize + PILL_TOP_OVERLAP) }

    // Same treatment for the pager: measured instead of assumed.
    //
    // Seeded with a rough value rather than 0 so the first frame reserves roughly
    // the right space. Starting at 0 caused a visible jump once `onSizeChanged`
    // reported the real height one frame later.
    var pagerHeight by remember { mutableStateOf(PageBarDefaults.EstimatedHeight) }

    // Hoisted out of the LazyVerticalGrid so the loading skeleton, which is now
    // drawn by that same grid, still reads it from one place.
    //
    // It used to be written inline in the grid's `contentPadding`, and the skeleton
    // was a separate composable that needed the same value. Copying the expression
    // into the skeleton instead of hoisting it is precisely how the two would drift
    // apart the first time one of the measured heights changed.
    val gridContentPadding = PaddingValues(
        start = GRID_SPACING,
        end = GRID_SPACING,
        // The status-bar inset is always kept so no gallery lands under the clock.
        // [pillHeight] already contains the status-bar inset and the gap under it
        // -- the search button reports its full offset from the top of the content
        // -- so adding the inset here as well would reserve it twice.
        top = maxOf(statusBarInset + PILL_TOP_OVERLAP, pillHeight),
        // Reserve the bottom bar and the pager's measured footprint so the last
        // row scrolls clear of both; constant so the grid never resizes on scroll.
        bottom = BottomBarHeight + pagerHeight + 12.dp,
    )

    Box(modifier = modifier.fillMaxSize()) {
    // Wraps every state, not just the populated grid, so an empty feed or a failed
    // request can be pulled as well -- those are exactly the cases where the user
    // most wants to try again, and the retry button alone leaves the gesture doing
    // nothing on the screen that needs it most.
    //
    // Disabled while the first load is still in flight: there is nothing to
    // refresh over an initial spinner, and letting the gesture fire there would
    // issue a second request for a page that has not arrived yet.
    PullToRefresh(
        isRefreshing = uiState.isRefreshing,
        onRefresh = onRefresh,
        enabled = !(uiState.isLoading && uiState.galleries.isEmpty()),
    ) {
    when {
        uiState.error != null && uiState.galleries.isEmpty() -> {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                ErrorState(error = uiState.error, onRetry = onRetry)
            }
        }

        // The skeleton, on exactly the states where the grid's `showSkeleton` below
        // would draw it -- and this branch has to come first, or the skeleton never
        // appears at all.
        //
        // A request in flight has no galleries: on a cold start the list is empty,
        // and a filter change or a page jump clears it too. Both used to match the
        // "empty" branch below, which drew an empty-state message over a request
        // that was still running and returned for good without ever reaching the
        // grid -- so the blocks the grid was ready to draw were unreachable. Worse,
        // that message is advice: "widen the filter" is a lie while the answer is
        // still on its way.
        (uiState.isLoading && uiState.galleries.isEmpty()) || uiState.isPageLoading -> {
            // Same shape as the grid path: one `LazyVerticalGrid`, cells only.
            LazyVerticalGrid(
                columns = GridCells.Fixed(GalleryGridDefaults.COLUMNS),
                state = gridState,
                modifier = Modifier
                    .fillMaxSize()
                    .nestedScroll(nestedScrollConnection),
                contentPadding = gridContentPadding,
                horizontalArrangement = Arrangement.spacedBy(GRID_SPACING),
                verticalArrangement = Arrangement.spacedBy(GRID_SPACING),
            ) {
                gallerySkeletonItems()
            }
        }

        uiState.galleries.isEmpty() -> {
            // A filter that matched nothing is not "nothing came back": the two
            // need different advice, and only one of them is fixed by refreshing.
            // Refresh here would re-issue the same query with the same lack of
            // results, which looks broken.
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (uiState.hasActiveFilter) {
                    EmptyState(
                        icon = Icons.Outlined.FilterAlt,
                        title = stringResource(R.string.home_empty_filter_title),
                        description = stringResource(R.string.home_empty_filter_desc),
                        actionLabel = stringResource(R.string.home_empty_filter_action),
                        onAction = onFilterClick,
                    )
                } else {
                    EmptyState(
                        icon = Icons.Outlined.WifiOff,
                        title = stringResource(R.string.home_empty_title),
                        description = stringResource(R.string.home_empty_desc),
                        actionLabel = stringResource(R.string.home_empty_action),
                        onAction = onRetry,
                    )
                }
            }
        }

        else -> {
            LazyVerticalGrid(
                columns = GridCells.Fixed(GalleryGridDefaults.COLUMNS),
                state = gridState,
                modifier = Modifier
                    .fillMaxSize()
                    .nestedScroll(nestedScrollConnection),
                // Hoisted above so the loading skeleton reserves the same space;
                // see `gridContentPadding`.
                contentPadding = gridContentPadding,
                horizontalArrangement = Arrangement.spacedBy(GRID_SPACING),
                verticalArrangement = Arrangement.spacedBy(GRID_SPACING),
            ) {
                uiState.configError?.let { configError ->
                    item(key = "config-error", span = { GridItemSpan(maxLineSpan) }) {
                        ConfigErrorBanner(
                            error = configError,
                            onRetry = onRetry,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                // The skeleton is drawn by this grid rather than by a branch above
                // it.
                //
                // Selecting between two `when` branches would mean two different
                // `LazyVerticalGrid` instances -- one in each branch -- so the swap
                // would destroy one grid and build the other. A freshly built lazy
                // grid measures at nothing for its first frame, which showed up as
                // the whole page sliding up and dropping back at the moment the data
                // arrived. One grid that only changes what it holds has nothing to
                // re-measure.
                //
                // The condition mirrors the branch this used to be: a first load
                // (`isLoading` with nothing to show yet) or a page jump. Both mean
                // the cards on screen are not the ones that should be tappable.
                val showSkeleton =
                    (uiState.isLoading && uiState.galleries.isEmpty()) ||
                        uiState.isPageLoading

                if (showSkeleton) {
                    // Blocks where the cards will be, rather than a spinner in the
                    // middle of nothing.
                    gallerySkeletonItems()
                } else {
                    // No loading row here.
                    //
                    // `PageBar` already shows a spinner while a page is in flight,
                    // and it is the control the user just pressed -- the feedback
                    // belongs there. A second indicator at the top of the grid also
                    // landed directly under the status bar, so half of it was
                    // clipped by the system inset and it read as a glitch rather
                    // than progress.
                    items(
                        items = uiState.galleries,
                        key = { gallery -> gallery.id },
                    ) { gallery ->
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

            // Top chrome: image search on the left, filter and search on the right.
            //
            // The image-search button's left edge lines up with the first column of
            // cards below; the filter and search buttons keep the top-right corner.
            // All three stay pinned above the grid and slide with [chromeFraction].
            //
            // `start`/`end = GRID_SPACING` is what lines the buttons up with the
            // cards: the grid keeps a 12dp margin on both sides.
            RoundActionButton(
                icon = Icons.Outlined.ImageSearch,
                contentDescription = stringResource(R.string.home_image_search_cd),
                onClick = onImageSearchClick,
                visibility = chromeFraction,
                topOffset = topOffset,
                onHeightChanged = { pillHeight = it },
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(start = GRID_SPACING),
            )

            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(end = GRID_SPACING),
                horizontalArrangement = Arrangement.spacedBy(BUTTON_GAP),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RoundActionButton(
                    icon = Icons.Outlined.FilterAlt,
                    contentDescription = stringResource(R.string.home_filter_cd),
                    onClick = onFilterClick,
                    visibility = chromeFraction,
                    topOffset = topOffset,
                    // A dot rather than a count: what matters at a glance is that
                    // the feed is narrowed at all, and a number would invite the
                    // question of what it counts.
                    showBadge = uiState.hasActiveFilter,
                )

                RoundActionButton(
                    icon = Icons.Filled.Search,
                    contentDescription = stringResource(R.string.nav_search),
                    onClick = onSearchClick,
                    visibility = chromeFraction,
                    topOffset = topOffset,
                )
            }

            // The pager sits directly on top of the bottom navigation bar.
            //
            // It follows the bar down as the bar hides, which frees the lower
            // part of the screen for content while keeping the controls reachable
            // in one tap either way.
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
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .graphicsLayer {
                        translationY = -BottomBarHeight.toPx() * chromeFraction().coerceIn(0f, 1f)
                    },
            )
    }
}

/**
 * Edge spacing of the gallery grid.
 *
 * Used for the grid's content padding and its item spacing, and for the search
 * pill above it, so the pill's edges are flush with the cards below rather than a
 * couple of dozen pixels wider.
 */
private val GRID_SPACING = GalleryGridDefaults.Spacing

/**
 * Air between the status bar and the button row, and the button diameter.
 *
 * Both live in [HomeChrome] because the filter popup positions itself against
 * this row and must not keep a second copy of the numbers.
 */
private val PILL_TOP_OVERLAP: Dp get() = HomeChrome.TopOverlap
private val BUTTON_GAP: Dp get() = HomeChrome.ButtonGap

/**
 * The failure notices, as text.
 *
 * Resolved in one pass so a notice that arrives mid-rebuild still comes out in a
 * single language, rather than half the old one and half the new.
 */
@Composable
private fun homeMessageTexts(): Map<HomeMessage, String> = mapOf(
    HomeMessage.RateLimited to stringResource(R.string.err_rate_limited_short),
    HomeMessage.NoConnection to stringResource(R.string.err_no_connection),
    HomeMessage.PageMissing to stringResource(R.string.err_page_missing),
    // ErrorState above already says what went wrong in full; the banner only
    // repeats that something did.
    HomeMessage.Generic to stringResource(R.string.err_title_unknown),
)

@Composable
private fun ConfigErrorBanner(
    error: ApiException,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    androidx.compose.material3.Card(
        modifier = modifier,
        colors = androidx.compose.material3.CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        ),
    ) {
        androidx.compose.foundation.layout.Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.home_config_fallback, error.message),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
            androidx.compose.material3.TextButton(onClick = onRetry) {
                Text(stringResource(R.string.home_config_retry))
            }
        }
    }
}




