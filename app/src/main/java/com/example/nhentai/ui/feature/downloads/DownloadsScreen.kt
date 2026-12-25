package com.example.nhentai.ui.feature.downloads

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.nhentai.ui.common.trackUserActivity
import kotlinx.coroutines.launch
import com.example.nhentai.MainActivity
import com.example.nhentai.R
import com.example.nhentai.domain.model.Gallery
import com.example.nhentai.ui.common.formatBytes
import com.example.nhentai.ui.component.BannerMessage
import com.example.nhentai.ui.component.BannerTone
import com.example.nhentai.ui.component.EmptyState
import com.example.nhentai.ui.component.GalleryGridDefaults
import com.example.nhentai.ui.component.LocalBannerQueue
import com.example.nhentai.ui.component.PageBar
import com.example.nhentai.ui.component.PageBarDefaults
import com.example.nhentai.ui.component.PullToRefresh
import androidx.compose.ui.graphics.graphicsLayer
import com.example.nhentai.ui.feature.home.CardOverlayPill
import com.example.nhentai.ui.feature.home.GalleryCard
import com.example.nhentai.ui.navigation.BottomBarHeight
import com.example.nhentai.ui.navigation.ChromeVisibility
import com.example.nhentai.ui.navigation.rememberChromeVisibility
import kotlinx.coroutines.launch

/**
 * Downloads: the galleries saved for offline reading, and whatever is arriving.
 *
 * Built from the same parts as Favourites -- a two-column grid of [GalleryCard]s,
 * a badge in the top-right corner of each cover, and a scroll that drives the
 * bottom bar -- because it is the same kind of screen showing the same kind of
 * thing. The differences are where the list comes from (the filesystem, not an
 * endpoint) and that a card may be a download still in progress.
 *
 * It does have a page bar, and does page the list -- locally. An earlier note here
 * claimed the opposite, that a page bar over local data "would add chrome for
 * nothing", and the code has never agreed with it: the library is sliced in memory
 * by `DownloadsViewModel` and drawn through the same [PageBar] the server-backed
 * screens use, with `isLoading = false` because a page change is one slice of a
 * list already in hand.
 *
 * What the local paging is for is not the request -- there is none -- but a
 * collection that grows without bound: a few hundred saved galleries are tens of
 * thousands of pixels of grid, and composing all of it to scroll past the first
 * row is work nobody asked for. Slicing it also gives the screen the same
 * "where am I in this list" affordance as Home and Favourites, which is why the
 * bar is shared rather than dropped.
 */
@Composable
fun DownloadsRoute(
    onGalleryClick: (galleryId: Long, bounds: Rect, cover: Any, gallery: Gallery) -> Unit,
    modifier: Modifier = Modifier,
    chrome: ChromeVisibility = rememberChromeVisibility(),
    viewModel: DownloadsViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val gridState = rememberSaveable(saver = LazyGridState.Saver) { LazyGridState() }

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
    // Guarded exactly as on Favourites, and seeded with the starting page so that
    // opening the screen is a no-op rather than a reset of a list already at the
    // top.
    var resetForPage by rememberSaveable { mutableIntStateOf(uiState.currentPage) }

    LaunchedEffect(uiState.currentPage) {
        if (resetForPage == uiState.currentPage) return@LaunchedEffect
        resetForPage = uiState.currentPage
        chrome.holdDuringProgrammaticScroll {
            gridState.scrollToItem(0)
        }
    }

    // The app-wide queue rather than one owned by this screen, so a failed delete
    // looks exactly like a failed download reported from anywhere else, and shows
    // even if the user has already left this tab.
    val banners = LocalBannerQueue.current

    val downloadMessages = downloadsMessageTexts()
    LaunchedEffect(viewModel, downloadMessages, banners) {
        viewModel.effects.collect { effect ->
            when (effect) {
                is DownloadsEffect.ShowMessage -> banners.show(
                    BannerMessage(
                        text = downloadMessages.getValue(effect.message),
                        // Cancelling, resuming and deleting all failed to happen;
                        // that is the only thing this screen ever reports.
                        tone = BannerTone.Error,
                    ),
                )
            }
        }
    }

    Scaffold(
        topBar = { ArchivePicker() },
        modifier = modifier,
        // No automatic insets; see the note on FavoritesRoute -- the app's own
        // Scaffold already reserves the bottom bar, and applying the insets twice
        // made the bar look taller here than on Home.
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { innerPadding ->
        DownloadsContent(
            uiState = uiState,
            gridState = gridState,
            onGalleryClick = onGalleryClick,
            onCancel = viewModel::cancel,
            onDelete = viewModel::delete,
            onResume = viewModel::resume,
            onFirst = viewModel::goToFirstPage,
            onPrevious = viewModel::goToPreviousPage,
            onNext = viewModel::goToNextPage,
            onLast = viewModel::goToLastPage,
            onGoToPage = viewModel::goToPage,
            onRefresh = viewModel::refresh,
            chromeFraction = { chrome.fraction },
            nestedScrollConnection = chrome.nestedScrollConnection,
            modifier = Modifier.padding(innerPadding),
        )
    }
}

@Composable
private fun ArchivePicker() {
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            context.startActivity(
                Intent(context, MainActivity::class.java)
                    .setAction(Intent.ACTION_VIEW)
                    .setData(uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
            )
        }
    }

    Column(Modifier.fillMaxWidth().statusBarsPadding()) {
        TextButton(
            // Providers frequently identify CBZ as a generic binary file.
            onClick = { picker.launch(arrayOf("*/*")) },
            modifier = Modifier.align(Alignment.End),
        ) {
            Text(stringResource(R.string.archive_open))
        }
    }
}

@Composable
private fun DownloadsContent(
    uiState: DownloadsUiState,
    gridState: LazyGridState,
    onGalleryClick: (galleryId: Long, bounds: Rect, cover: Any, gallery: Gallery) -> Unit,
    onCancel: (Long) -> Unit,
    onDelete: (Long) -> Unit,
    onResume: (Long) -> Unit,
    onFirst: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onLast: () -> Unit,
    onGoToPage: (Int) -> Unit,
    /** Pull-to-refresh: re-reads the download folders from disk. */
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    chromeFraction: () -> Float = { 1f },
    nestedScrollConnection: NestedScrollConnection = object : NestedScrollConnection {},
) {
    // The gallery the user has asked to delete, held until they confirm.
    //
    // Kept here rather than inside the card: the dialog outlives the card's
    // composition (the grid may scroll it away), and a dialog owned by a scrolled
    // item would disappear with it.
    var pendingDelete by remember { mutableStateOf<DownloadEntry?>(null) }

    pendingDelete?.let { entry ->
        DeleteDownloadDialog(
            entry = entry,
            onConfirm = {
                onDelete(entry.galleryId)
                pendingDelete = null
            },
            onDismiss = { pendingDelete = null },
        )
    }

    // The bar's measured height, so the grid can leave room for it without a
    // hard-coded offset.
    var pagerHeight by remember { mutableStateOf(PageBarDefaults.EstimatedHeight) }

    Box(modifier = modifier.fillMaxSize()) {
        // Wraps the empty state as well as the grid, unlike Favourites.
        //
        // Since the saved list no longer rescans when the tab is reopened, this
        // gesture is the *only* way to pick up a folder changed by something
        // outside the app. Leaving the empty state out would mean the one screen
        // where a newly appeared gallery most needs to be found is also the one
        // that cannot be pulled.
        PullToRefresh(
            isRefreshing = uiState.isRefreshing,
            onRefresh = onRefresh,
        ) {
            if (uiState.isEmpty) {
                Box(
                    Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    EmptyState(
                        icon = Icons.Outlined.Download,
                        title = stringResource(R.string.downloads_empty_title),
                        description = stringResource(R.string.downloads_empty_desc),
                    )
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(GalleryGridDefaults.COLUMNS),
                    state = gridState,
                    modifier = Modifier
                        .fillMaxSize()
                        .nestedScroll(nestedScrollConnection),
                    contentPadding = PaddingValues(
                        start = GalleryGridDefaults.Spacing,
                        end = GalleryGridDefaults.Spacing,
                        top = GalleryGridDefaults.Spacing,
                        // Reserve the bottom bar and pager's measured footprint so
                        // the last row is not hidden behind either.
                        bottom = BottomBarHeight + pagerHeight + GalleryGridDefaults.Spacing,
                    ),
                    horizontalArrangement = Arrangement.spacedBy(GalleryGridDefaults.Spacing),
                    verticalArrangement = Arrangement.spacedBy(GalleryGridDefaults.Spacing),
                ) {
                    items(uiState.entries, key = { it.galleryId }) { entry ->
                        DownloadCard(
                            entry = entry,
                            onClick = { bounds, cover, gallery ->
                                onGalleryClick(entry.galleryId, bounds, cover, gallery)
                            },
                            onCancel = { onCancel(entry.galleryId) },
                            onResume = { onResume(entry.galleryId) },
                            onRequestDelete = { pendingDelete = it },
                        )
                    }
                }

                PageBar(
                    currentPage = uiState.currentPage,
                    totalPages = uiState.totalPages,
                    // Nothing is being fetched from anywhere; a page change is one
                    // slice of an in-memory list and is instant.
                    isLoading = false,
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
    }
}

/**
 * One grid cell: a cover, a title, and a state badge in the corner.
 *
 * The body is the same [GalleryCard] the rest of the app uses, so a saved gallery
 * looks exactly like it did while browsing. What differs is the badge: a gallery
 * already on disk is marked as downloaded, while one still arriving shows how far
 * it has got.
 */
@Composable
private fun DownloadCard(
    entry: DownloadEntry,
    onClick: (Rect, Any, Gallery) -> Unit,
    onCancel: () -> Unit,
    onResume: () -> Unit,
    onRequestDelete: (DownloadEntry) -> Unit,
) {
    Box {
        GalleryCard(
            gallery = entry.asGallery(),
            // The first saved page as the cover. It is the only image that is
            // certainly there once a download has started, which is the point of
            // this screen.
            coverFile = entry.coverFile,
            // Only a complete gallery can be opened: pushing the reader onto a
            // folder with pages still missing would show a half-empty book. An
            // incomplete card's badge is its cancel button, so that tap is routed
            // there instead of doing nothing.
            onClick = { bounds, cover, gallery ->
                if (entry.isDownloaded) onClick(bounds, cover, gallery)
            },
            // Deleting is a long press on the card itself, for every state --
            // finished, in flight, or interrupted. The corner badge belongs to
            // whatever the card is doing right now (resume, cancel), and deleting
            // is not that.
            onLongClick = { onRequestDelete(entry) },
            // Space taken on disk, beside the page count. Both figures describe
            // the same gallery, so they belong in the same corner rather than one
            // of them being banished to the caption.
            //
            // Only for a finished download. A gallery still arriving has a size
            // that grows every second, so the number says nothing useful -- and
            // computing it meant walking the folder on every poll. The page ring
            // beside it already reports how far the transfer has got.
            trailingBadges = {
                if (entry.isDownloaded && entry.totalBytes > 0) {
                    CardOverlayPill(text = formatBytes(entry.totalBytes))
                }
            },
        )

        when {
            entry.isDownloaded -> {
                DownloadedBadge(
                    modifier = Modifier.align(Alignment.TopEnd).padding(BADGE_INSET),
                )
            }

            entry.isResumable -> {
                // An interrupted download. The badge offers to pick it up again,
                // because that is the only thing this card can do that the others
                // cannot -- the pages are already there, only the rest is missing.
                ResumableBadge(
                    fraction = entry.fraction,
                    onClick = onResume,
                    modifier = Modifier.align(Alignment.TopEnd).padding(BADGE_INSET),
                )
            }

            else -> {
                DownloadingBadge(
                    fraction = entry.fraction,
                    isCountKnown = entry.isCountKnown,
                    onClick = onCancel,
                    modifier = Modifier.align(Alignment.TopEnd).padding(BADGE_INSET),
                )
            }
        }
    }
}

/**
 * Confirms before a download is thrown away.
 *
 * There is no undo here, unlike a favourite: the pages took real time and real
 * bandwidth to fetch, and getting them back means downloading the gallery again.
 * The size is shown because "free up space" is the reason most people delete,
 * and the number is the only thing that says whether it is worth it.
 */
@Composable
private fun DeleteDownloadDialog(
    entry: DownloadEntry,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.trackUserActivity(),
        title = { Text(stringResource(R.string.dialog_delete_download_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    entry.title,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    // Two resources joined with the separator already inside the
                    // second one: the size clause is optional because it is only
                    // known for a finished download, and a trailing " · " with
                    // nothing after it would be worse than omitting the clause.
                    text = pluralStringResource(
                    R.plurals.dialog_delete_download_pages,
                    entry.pageCount,
                    entry.pageCount,
                ) +
                        if (entry.totalBytes > 0) {
                            stringResource(
                                R.string.dialog_delete_download_bytes_freed,
                                formatBytes(entry.totalBytes),
                            )
                        } else {
                            ""
                        },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    stringResource(R.string.dialog_delete_download_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(
                    text = stringResource(R.string.action_delete),
                    color = MaterialTheme.colorScheme.error,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

/**
 * Corner badge for a download that was interrupted.
 *
 * A play arrow over the partial ring: the ring says how much is already saved, the
 * arrow says the rest can still be fetched. Tapping resumes from where it stopped --
 * the worker skips pages already on disk, so nothing is downloaded twice.
 *
 * Deleting one of these is deliberately harder than tapping here: the section is on
 * the card body itself, and this corner belongs to the action the user is most
 * likely to want.
 */
@Composable
private fun ResumableBadge(
    fraction: Float,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val animated by animateFloatAsState(
        targetValue = fraction.coerceIn(0f, 1f),
        label = "resume-progress",
    )

    Box(
        modifier = modifier.size(BADGE_SIZE),
        contentAlignment = Alignment.Center,
    ) {
        CircularProgressIndicator(
            progress = { animated },
            modifier = Modifier.size(BADGE_SIZE),
            strokeWidth = 3.dp,
            // Muted, not the primary colour an active download uses: this is an
            // invitation to continue, not work in progress.
            color = MaterialTheme.colorScheme.secondary,
            trackColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.6f),
        )

        FilledIconButton(
            onClick = onClick,
            modifier = Modifier.size(BADGE_SIZE),
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                contentColor = MaterialTheme.colorScheme.secondary,
            ),
        ) {
            Icon(
                Icons.Filled.PlayArrow,
                contentDescription = stringResource(R.string.downloads_cd_resume),
                modifier = Modifier.size(BADGE_ICON_SIZE),
            )
        }
    }
}

/**
 * Corner badge for a gallery that is fully on disk.
 *
 * A done-arrow, and nothing more: it reports state and has no action. Deleting is a
 * long press on the card, the same gesture as on the other two states, so the badge
 * never has to mean something different depending on how far a download got.
 */
@Composable
private fun DownloadedBadge(
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .size(BADGE_SIZE)
            .clip(RoundedCornerShape(BADGE_SIZE / 2))
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.85f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            Icons.Filled.DownloadDone,
            contentDescription = stringResource(R.string.downloads_cd_downloaded),
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(BADGE_ICON_SIZE),
        )
    }
}

/**
 * Corner badge for a download in flight.
 *
 * A determinate ring once the coordinator has published a page count, and an
 * indeterminate spinner before that -- the gallery's detail has not been fetched
 * yet, so there is no denominator to draw a ring against. The page figure is
 * drawn as a number when it is known, since a ring on a small card is not precise
 * enough to tell 20% from 30%.
 *
 * Sits in the same corner as [DownloadedBadge] so the card does not shift when
 * the download finishes.
 */
@Composable
private fun DownloadingBadge(
    fraction: Float,
    isCountKnown: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Animated so consecutive page arrivals read as continuous motion rather
    // than a ring that jumps.
    val animated by animateFloatAsState(
        targetValue = fraction.coerceIn(0f, 1f),
        label = "download-progress",
    )

    Box(
        modifier = modifier.size(BADGE_SIZE),
        contentAlignment = Alignment.Center,
    ) {
        if (isCountKnown) {
            CircularProgressIndicator(
                progress = { animated },
                modifier = Modifier.size(BADGE_SIZE),
                strokeWidth = 3.dp,
                trackColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.6f),
            )
        } else {
            CircularProgressIndicator(
                modifier = Modifier.size(BADGE_SIZE),
                strokeWidth = 3.dp,
                trackColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.6f),
            )
        }

        // The whole badge is the cancel target rather than only the ring, whose
        // stroke is far too thin to aim at on a grid cell.
        FilledIconButton(
            onClick = onClick,
            modifier = Modifier.size(BADGE_SIZE),
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            ),
        ) {
            Icon(
                Icons.Filled.Close,
                contentDescription = stringResource(R.string.downloads_cd_cancel),
                modifier = Modifier.size(BADGE_ICON_SIZE),
            )
        }
    }
}

/**
 * Adapts one entry to the plain [Gallery] a [GalleryCard] draws.
 *
 * The card knows about galleries, not downloads, so an entry is projected onto
 * the same shape. The corner page pill the card normally draws is what shows the
 * page count here, which is why a downloading entry reports its current count
 * instead of its target.
 */
private fun DownloadEntry.asGallery(): Gallery = Gallery(
    id = galleryId,
    title = title,
    japaneseTitle = null,
    thumbnailUrl = thumbnailUrl,
    thumbnailWidth = 250,
    thumbnailHeight = 350,
    pageCount = downloadedPages,
    favoriteCount = 0,
    tagIds = emptyList(),
    isBlacklisted = false,
)

/**
 * The failure notices, as text.
 *
 * Resolved in one pass so a notice arriving mid-rebuild comes out in a single
 * language.
 */
@Composable
private fun downloadsMessageTexts(): Map<DownloadsMessage, String> = mapOf(
    DownloadsMessage.CancelFailed to stringResource(R.string.downloads_err_cancel),
    DownloadsMessage.ResumeFailed to stringResource(R.string.downloads_err_resume),
    DownloadsMessage.DeleteFailed to stringResource(R.string.downloads_err_delete),
)

private val BADGE_SIZE = 30.dp
private val BADGE_INSET = 6.dp
private val BADGE_ICON_SIZE = 16.dp


