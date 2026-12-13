package com.example.nhentai.ui.feature.favorites

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.nhentai.R
import com.example.nhentai.domain.model.Gallery
import com.example.nhentai.domain.search.QueryTerms
import com.example.nhentai.domain.search.SearchToken
import com.example.nhentai.ui.component.BannerMessage
import com.example.nhentai.ui.component.BannerTone
import com.example.nhentai.ui.component.EmptyState
import com.example.nhentai.ui.component.GalleryGridDefaults
import com.example.nhentai.ui.component.gallerySkeletonItems
import com.example.nhentai.ui.component.LocalBannerQueue
import com.example.nhentai.ui.component.PageBar
import com.example.nhentai.ui.component.PageBarDefaults
import com.example.nhentai.ui.component.PullToRefresh
import com.example.nhentai.ui.component.HeartSearchIcon
import com.example.nhentai.ui.component.QueryTermsRow
import com.example.nhentai.ui.component.RoundActionButton
import com.example.nhentai.ui.component.RoundActionDefaults
import com.example.nhentai.ui.component.SearchQueryDialog
import com.example.nhentai.ui.feature.home.GalleryCard
import com.example.nhentai.ui.feature.home.HomeChrome
import com.example.nhentai.ui.navigation.BottomBarHeight
import com.example.nhentai.ui.navigation.ChromeVisibility
import com.example.nhentai.ui.navigation.rememberChromeVisibility
import kotlinx.coroutines.launch

/**
 * Favourites: the signed-in account's saved galleries.
 *
 * Built from the same parts as Home -- two-column grid, explicit paging, a page
 * bar that rides with the bottom navigation -- because it is the same kind of
 * screen. The differences are the endpoint it reads, the two empty states, and the
 * absence of the Latest/Popular switch.
 */
@Composable
fun FavoritesRoute(
    onGalleryClick: (galleryId: Long, bounds: Rect, cover: Any, gallery: Gallery) -> Unit,
    onSignInClick: () -> Unit,
    modifier: Modifier = Modifier,
    chrome: ChromeVisibility = rememberChromeVisibility(),
    viewModel: FavoritesViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val gridState = rememberSaveable(saver = LazyGridState.Saver) { LazyGridState() }

    // Transient UI state, local rather than in the view model: a rotation closing
    // the dialog is better than restoring one over a list that has since reloaded.
    //
    // It is a dialog rather than a permanent field for the same reason as on Home:
    // a text box in the header would compete with the grid for width, and the query
    // is written once and read afterwards, not continuously.
    var showSearchDialog by rememberSaveable { mutableStateOf(false) }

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

    // A new page starts at the top of the grid.
    //
    // Guarded so returning from a gallery does not undo the restored scroll
    // position, and seeded with the starting page so opening the screen is a no-op
    // rather than a reset of a list that is already at the top.
    var resetForPage by rememberSaveable { mutableStateOf(uiState.currentPage) }

    LaunchedEffect(uiState.currentPage) {
        if (resetForPage == uiState.currentPage) return@LaunchedEffect
        resetForPage = uiState.currentPage
        chrome.holdDuringProgrammaticScroll {
            gridState.scrollToItem(0)
        }
    }

    // The app-wide queue rather than one owned by this screen: a notice about a
    // favourite belongs to the same stream as a download finishing or a sign-out.
    val banners = LocalBannerQueue.current

    val favoriteMessages = favoriteMessageTexts()
    // The rate-limited notice embeds the server's own `Retry-After`, which is only
    // known per event, so it cannot be precomputed into the map above. A context
    // pinned to the current configuration is built here instead; that context's
    // Resources then resolve in the selected language.
    val configuration = LocalConfiguration.current
    val baseContext = LocalContext.current
    LaunchedEffect(viewModel, favoriteMessages, configuration, banners) {
        val resources = baseContext.createConfigurationContext(configuration).resources
        viewModel.effects.collect { effect ->
            when (effect) {
                is FavoritesEffect.ShowMessage -> banners.show(
                    BannerMessage(
                        text = when (val message = effect.message) {
                            is FavoritesMessage.RateLimited -> resources.getString(
                                R.string.favorites_err_rate_limited,
                                message.seconds,
                            )
                            else -> favoriteMessages[message].orEmpty()
                        },
                        // Every case here is a failure -- being rate-limited is a
                        // refusal, not an informational notice -- so none of them
                        // should read as something that merely happened.
                        tone = BannerTone.Error,
                    ),
                )
            }
        }
    }

    Scaffold(
        modifier = modifier,
        // No automatic insets.
        //
        // The app's Scaffold already reserves the bottom bar and the system
        // navigation area in `innerPadding`, and passes that down through the
        // NavHost's padding. Letting this one apply the window insets again counted
        // the navigation bar twice, which is what made the bar look taller here
        // than on Home.
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { innerPadding ->
        FavoritesContent(
            uiState = uiState,
            gridState = gridState,
            onSignInClick = onSignInClick,
            onGalleryClick = onGalleryClick,
            onToggle = viewModel::toggleFavorite,
            onFirst = viewModel::goToFirstPage,
            onPrevious = viewModel::goToPreviousPage,
            onNext = viewModel::goToNextPage,
            onLast = viewModel::goToLastPage,
            onGoToPage = viewModel::goToPage,
            onRefresh = viewModel::refresh,
            onRetry = viewModel::retry,
            onSearchClick = { showSearchDialog = true },
            onClearSearch = { viewModel.setQuery("") },
            // Removing a capsule is a query edit, exactly like confirming the dialog:
            // it narrows this list and nothing else. The feed's filter is Home's, and
            // rewriting it from here would change what the feed shows next time for a
            // deletion the user made on a different screen.
            onRemoveTerm = { token ->
                // The typed query, not a composed one: the capsule's range was
                // measured in the string the user wrote, so cutting a span out of
                // anything else would remove the wrong characters.
                viewModel.setQuery(QueryTerms.without(uiState.query, token.range))
            },
            // The search button rides with the bottom bar: one fraction, one
            // animation, the same as on Home.
            chromeFraction = { chrome.fraction },
            nestedScrollConnection = chrome.nestedScrollConnection,
            modifier = Modifier.padding(bottom = innerPadding.calculateBottomPadding()),
        )
    }

    if (showSearchDialog) {
        SearchQueryDialog(
            // Seeded with whatever is currently narrowing the list, so reopening
            // the dialog shows the query in force rather than an empty box that
            // would make the filtered grid below look like a bug.
            initial = uiState.query,
            onConfirm = { query ->
                showSearchDialog = false
                // Stays on this screen. Unlike Home, there is nowhere further to
                // push: the whole point here is to find something that is already
                // saved, and the results belong in the list the button sits over.
                viewModel.setQuery(query)
            },
            onDismiss = { showSearchDialog = false },
        )
    }
}

@Composable
private fun FavoritesContent(
    uiState: FavoritesUiState,
    gridState: LazyGridState,
    onSignInClick: () -> Unit,
    onGalleryClick: (galleryId: Long, bounds: Rect, cover: Any, gallery: Gallery) -> Unit,
    onToggle: (Long) -> Unit,
    onFirst: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onLast: () -> Unit,
    onGoToPage: (Int) -> Unit,
    /** Pull-to-refresh: re-fetches the page the list is showing. */
    onRefresh: () -> Unit,
    onRetry: () -> Unit,
    /** Opens the query dialog. */
    onSearchClick: () -> Unit,
    /** Drops the active query and returns to the unfiltered favourites. */
    onClearSearch: () -> Unit,
    /** Drops one term from the running query and re-runs the list. */
    onRemoveTerm: (SearchToken) -> Unit,
    /** 1f = shown, 0f = scrolled away. Shared with the bottom bar. */
    chromeFraction: () -> Float = { 1f },
    nestedScrollConnection: NestedScrollConnection = object : NestedScrollConnection {},
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    var pagerHeight by remember { mutableStateOf(PageBarDefaults.EstimatedHeight) }

    // Status-bar height in dp, read once per composition rather than applied as an
    // inset modifier: the value is needed as a *number* to combine with the pager's
    // height, and `windowInsetsPadding` cannot be mixed into a PaddingValues.
    val statusBarInset = with(density) {
        androidx.compose.foundation.layout.WindowInsets.statusBars.getTop(density).toDp()
    }

    // Same geometry as Home's button row, read from the same object rather than
    // copied: a circle 48dp on one screen and 52dp on another reads as two
    // different controls.

    // Measured, not assumed: the control row reports how far down its lower edge
    // lands and the grid reserves exactly that, so the first card cannot end up
    // under it.
    //
    // The row measures itself rather than letting the round button do it, which is
    // what it did while the button was the only control here. The capsules are
    // exactly as tall as the button, so the two agree today -- but the row is what
    // the grid has to clear, and asking the shortest thing in it would under-reserve
    // the first time anything measured taller (a wrapped two-line term, say).
    var rowHeight by remember {
        mutableStateOf(RoundActionDefaults.ButtonSize + HomeChrome.TopOverlap)
    }

    // The terms the list is currently narrowed by.
    //
    // Read from the running query rather than from what a dialog holds: this screen
    // has no separate editing state, so the query in the view model *is* the one the
    // results belong to. Empty when nothing is being searched, which is what hides
    // the capsule row entirely.
    val removable = remember(uiState.query) { QueryTerms.of(uiState.query) }

    // Hoisted out of the LazyVerticalGrid so the loading skeleton, which is now
    // drawn by that same grid, still reads it from one place.
    //
    // Copying this expression into the skeleton instead of hoisting it is how the
    // two would drift apart: `pagerHeight` is measured, so it changes as the pager
    // lays itself out, and a skeleton with a stale figure would shift the whole
    // page at the moment the favourites land.
    val favoritesContentPadding = PaddingValues(
        start = FAVORITES_GRID_SPACING,
        end = FAVORITES_GRID_SPACING,
        // Room for the round search button in the corner.
        //
        // The status-bar inset on its own was right while this screen had no
        // floating control; keeping it now would put the first row of covers under
        // the button. [buttonHeight] already contains the inset and the gap beneath
        // it -- the button reports its full offset from the top of the content -- so
        // adding it here as well would reserve it twice.
        top = maxOf(statusBarInset + HomeChrome.TopOverlap, rowHeight),
        // Reserve the bottom bar and the pager's measured footprint so the last
        // row scrolls clear of both.
        bottom = BottomBarHeight + pagerHeight + 12.dp,
    )

    Box(modifier = modifier.fillMaxSize()) {
        when {
            // Signed out is not "no favourites" -- one is fixable by signing in, the
            // other is not, and showing the wrong one either hides a way forward or
            // is noise.
            !uiState.isSignedIn -> {
                Box(
                    Modifier.fillMaxSize().statusBarsPadding(),
                    contentAlignment = Alignment.Center,
                ) {
                    EmptyState(
                        icon = Icons.Outlined.Lock,
                        title = stringResource(R.string.favorites_signed_out_title),
                        description = stringResource(R.string.favorites_signed_out_desc),
                    )
                }
                FilledTonalButton(
                    onClick = onSignInClick,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = BottomBarHeight + 32.dp),
                ) {
                    Text(stringResource(R.string.action_sign_in))
                }
            }

            uiState.error != null && uiState.galleries.isEmpty() -> {
                Box(
                    Modifier.fillMaxSize().statusBarsPadding(),
                    contentAlignment = Alignment.Center,
                ) {
                    EmptyState(
                        icon = Icons.Outlined.FavoriteBorder,
                        title = stringResource(R.string.favorites_error_title),
                        description = uiState.error.message,
                        actionLabel = stringResource(R.string.action_retry),
                        onAction = onRetry,
                    )
                }
            }

            // An empty list means one of two very different things once this
            // screen can be narrowed, and only one of them is fixed by saving
            // something.
            //
            // Without the split, searching for a favourite that does not exist
            // shows "No favorites yet -- tap the heart on a gallery", which is
            // advice for a problem the user does not have.
            uiState.isEmpty && uiState.hasQuery -> {
                Box(
                    Modifier.fillMaxSize().statusBarsPadding(),
                    contentAlignment = Alignment.Center,
                ) {
                    EmptyState(
                        icon = Icons.Outlined.SearchOff,
                        title = stringResource(R.string.favorites_no_match_title),
                        description = stringResource(
                            R.string.favorites_no_match_desc,
                            uiState.query,
                        ),
                        // The way out is the way back: drop the filter and the
                        // whole list returns. Clearing through the query store
                        // rather than locally is what makes that a reload.
                        actionLabel = stringResource(R.string.favorites_no_match_action),
                        onAction = onClearSearch,
                    )
                }
            }

            uiState.isEmpty -> {
                Box(
                    Modifier.fillMaxSize().statusBarsPadding(),
                    contentAlignment = Alignment.Center,
                ) {
                    EmptyState(
                        icon = Icons.Outlined.FavoriteBorder,
                        title = stringResource(R.string.favorites_empty_title),
                        description = stringResource(R.string.favorites_empty_desc),
                    )
                }
            }

            else -> {
                // Only the populated grid is wrapped. The other branches are
                // centred messages with their own way forward -- a sign-in button,
                // a retry button -- and a pull over one of those would either
                // fight the centred content for the gesture or offer a second,
                // invisible way to do what the button already says.
                PullToRefresh(
                    isRefreshing = uiState.isRefreshing,
                    onRefresh = onRefresh,
                ) {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(GalleryGridDefaults.COLUMNS),
                        state = gridState,
                        modifier = Modifier
                            .fillMaxSize()
                            .nestedScroll(nestedScrollConnection),
                        // Read from one place so the skeleton, which is drawn by
                        // this same grid, cannot drift from it.
                        contentPadding = favoritesContentPadding,
                        horizontalArrangement = Arrangement.spacedBy(FAVORITES_GRID_SPACING),
                        verticalArrangement = Arrangement.spacedBy(FAVORITES_GRID_SPACING),
                    ) {
                        // The skeleton is drawn by this grid rather than by a
                        // branch above it.
                        //
                        // Selecting between two `when` branches would mean two
                        // different `LazyVerticalGrid` instances, so the swap would
                        // destroy one grid and build the other -- and a freshly
                        // built lazy grid measures at nothing for its first frame,
                        // which reads as the page sliding up and dropping back when
                        // the favourites arrive.
                        val showSkeleton = uiState.isLoading || uiState.isPageLoading

                        if (showSkeleton) {
                            // Blocks where the cards will be, instead of a spinner
                            // on an empty screen.
                            gallerySkeletonItems()
                        } else {
                            items(uiState.galleries, key = { it.id }) { gallery ->
                                FavoriteCard(
                                    gallery = gallery,
                                    isUpdating = gallery.id in uiState.updatingIds,
                                    onClick = { bounds, cover, gallery ->
                                        onGalleryClick(gallery.id, bounds, cover, gallery)
                                    },
                                    onToggle = { onToggle(gallery.id) },
                                )
                            }
                        }
                    }
                }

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

        // The floating controls: the running query, then the search entry point.
        //
        // Drawn outside the `when` above and over every branch, deliberately. The
        // query is a property of the list, and the state where it is most needed is
        // the one where a search matched nothing -- the user has to be able to
        // widen or correct it. Inside the populated branch it would vanish exactly
        // when it was the only thing left to do.
        //
        // They ride with the bottom bar through [chromeFraction], like Home's row:
        // the same fraction drives the same slide, so the controls on both screens
        // behave as one system rather than as two that happen to animate.
        //
        // Not shown while signed out. There is nothing to search, and a button that
        // opens a dialog whose results can never appear is worse than no button; the
        // sign-in prompt below is the way forward there.
        //
        // # Why a Row, and why the capsules live in it
        //
        // The capsules are useless anywhere but here. They name the terms the list is
        // narrowed by, so a row of them below the button -- a second band of header
        // over a screen that is already mostly header -- would describe the search
        // from a distance. Sharing the band means the width is spent on the terms,
        // and the row appears only when there are terms to show.

        // `end = GRID_SPACING` lines the row up with the cards: the grid keeps a
        // 12dp margin, and without the same margin here the controls sat further
        // right than every cover below them.
        //
        // The status-bar inset and the gap above the row are applied *here*, and the
        // button below is given `topOffset = 0`: it used to place itself, but now it
        // is a child of a row that already sits at the right depth, and passing the
        // inset again pushed it a second inset further down than the capsules beside
        // it.
        //
        // Height is measured off the row rather than off the button. The two agree
        // today -- a capsule is exactly as tall as the button -- but the row is what
        // the grid has to clear, and the button would under-reserve the first time
        // anything in here measured taller.
        //
        // # The two children sit at opposite ends
        //
        // The capsules take the left, the button the right, whatever the query length.
        // `weight(1f)` on the capsules and no weight on the button is what does it: a
        // row containing any weighted child is forced to full width, and the weighted
        // child absorbs whatever the fixed ones leave, so the button lands at the row's
        // end. The earlier `weight(1f, fill = false)` let the capsules shrink to their
        // content, which left the leftover space trailing *after* them and pulled the
        // button in against the capsules instead of holding it at the edge.
        //
        // # The slide is on the row, not on the button
        //
        // Both children are one control group, so both move together: the whole row
        // travels up and fades out as the list is scrolled down, and back down as it is
        // scrolled up. Before this only `RoundActionButton` animated its own contents
        // from its `visibility` argument, so the capsules sat still while the button
        // slid out from beside them.
        //
        // `RoundActionButton` is therefore given `visibility = 1f` and does no sliding
        // of its own -- otherwise the two transforms would compose and the button would
        // travel twice as far as the capsules over the same gesture.
        Row(
            modifier = Modifier
                .align(Alignment.TopEnd)
                // Full width, so the row's two ends are the screen edges minus the
                // margin -- which is what lets the button sit on the right at all.
                .fillMaxWidth()
                .padding(end = FAVORITES_GRID_SPACING)
                .padding(top = statusBarInset + HomeChrome.TopOverlap)
                // The same travel and the same fade the buttons use on every other
                // screen: out past its own lower edge so nothing is left hanging under
                // the status bar, and driven by the fraction the scroll already
                // produces rather than by an animation of its own.
                .graphicsLayer {
                    val chrome = chromeFraction().coerceIn(0f, 1f)
                    val slide = (RoundActionDefaults.ButtonSize + RoundActionDefaults.SlideOvershoot).toPx()
                    translationY = -slide * (1f - chrome)
                    alpha = chrome
                }
                .onSizeChanged { size ->
                    val height = with(density) { size.height.toDp() } +
                        statusBarInset + HomeChrome.TopOverlap
                    if (height != rowHeight) rowHeight = height
                },
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // The running query, on the left. It only takes a weighted slot when there
            // is something to show, and that `if` is a fix rather than tidying: a
            // weighted slot is allocated even when the composable inside it draws
            // nothing, so with no query the empty capsule slot took the whole width and
            // pushed the button to the row's *start*. Measured on device, the button
            // landed at x=28 instead of x=1006.
            //
            // With a query: the capsules take the space the button leaves and scroll
            // internally, so a long query costs a swipe rather than a control.
            // Without one: a flexible spacer does the same job, and `fill = false` on it
            // is irrelevant because it draws nothing.
            if (removable.isNotEmpty()) {
                QueryTermsRow(
                    tokens = removable,
                    onRemove = onRemoveTerm,
                    // `fill = false` so a single short term does not stretch its capsule
                    // across the whole row.
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(Modifier.width(QUERY_BUTTON_GAP))
            } else {
                Spacer(Modifier.weight(1f))
            }

            // Heart with a lens cut out of it, rather than Home's plain magnifier.
            //
            // This screen's search is not a general one: it looks through what is
            // already saved, which is what the heart in the glyph says and what a
            // bare magnifier -- identical to the button on Home -- cannot. See
            // [HeartSearchIcon] for why it is drawn rather than imported.
            RoundActionButton(
                contentDescription = stringResource(R.string.nav_search),
                onClick = onSearchClick,
                // The row slides and fades, not this button: see the note above. A
                // second transform here would compose with the row's and send the
                // button twice as far as the capsules beside it.
                visibility = { 1f },
                // The row has already placed the button and applied the gap, so it
                // is given no offset of its own.
                topOffset = 0.dp,
                // No `onHeightChanged`: the row measures itself. Letting the button
                // report as well made two writers race over one value, and the loser
                // was whichever recomposed second -- which showed up as the grid's
                // top padding flickering between the row's height and the button's.
                // A dot rather than nothing at all: the button looks identical to
                // Home's otherwise, and this is the only hint that the grid below
                // it is currently narrowed.
                showBadge = uiState.hasQuery,
            ) { tint ->
                HeartSearchIcon(
                    // Carried by `RoundActionButton`'s clickable node, which merges
                    // its descendants' semantics; repeating it here would give the
                    // button two descriptions.
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(RoundActionDefaults.IconSize),
                )
            }
        }
    }
}

/**
 * A gallery card with a favourite toggle.
 *
 * The heart is drawn over the cover rather than beside the title, so it lands on
 * the same spot on every card regardless of how long the title is.
 *
 * Tapping it toggles rather than removes. The card stays put either way -- see
 * [FavoritesViewModel.toggleFavorite] for why.
 */
@Composable
private fun FavoriteCard(
    gallery: Gallery,
    isUpdating: Boolean,
    onClick: (Rect, Any, Gallery) -> Unit,
    onToggle: () -> Unit,
) {
    Box {
        GalleryCard(gallery = gallery, onClick = onClick)

        FilledIconButton(
            onClick = onToggle,
            enabled = !isUpdating,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(6.dp)
                .size(32.dp),
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                contentColor = MaterialTheme.colorScheme.primary,
            ),
        ) {
            when {
                isUpdating -> CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                )

                // Filled means saved, outlined means not. The card is still here
                // because the user may have tapped by mistake and a second tap puts
                // it back.
                gallery.isFavorited -> Icon(
                    Icons.Filled.Favorite,
                    contentDescription = stringResource(R.string.favorites_cd_unfavorite),
                    modifier = Modifier.size(18.dp),
                )

                else -> Icon(
                    Icons.Outlined.FavoriteBorder,
                    contentDescription = stringResource(R.string.favorites_cd_favorite),
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

/**
 * Side margin of the grid, and therefore of the search button above it.
 *
 * One name for both because they have to match: a button whose right edge did not
 * line up with the covers below it read as a layout slip rather than as a control.
 * Matches Home's `GRID_SPACING` value.
 */
private val FAVORITES_GRID_SPACING = GalleryGridDefaults.Spacing

/**
 * Gap between the capsule row and the search button.
 *
 * Smaller than the 10dp that separates Home's two buttons. A capsule already ends in
 * an X and carries its own padding, so at button distance the two read as a single
 * crowded control; 8dp keeps them separate without implying they belong together.
 */
private val QUERY_BUTTON_GAP = 8.dp

/**
 * The failure notices, as text.
 *
 * The rate-limited case is not in the map: it embeds the server's own
 * `Retry-After`, which is only known per failure, so it is resolved at the call
 * site below.
 */
@Composable
private fun favoriteMessageTexts(): Map<FavoritesMessage, String> = mapOf(
    FavoritesMessage.SessionEnded to stringResource(R.string.favorites_err_session_ended),
    FavoritesMessage.Network to stringResource(R.string.favorites_err_network),
    FavoritesMessage.Server to stringResource(R.string.favorites_err_server),
    FavoritesMessage.Generic to stringResource(R.string.err_title_unknown),
)

