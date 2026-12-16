package com.example.nhentai.ui.feature.imagesearch

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material.icons.outlined.ImageSearch
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.example.nhentai.R
import com.example.nhentai.domain.model.Gallery
import com.example.nhentai.ui.component.EmptyState
import com.example.nhentai.ui.component.ErrorState
import com.example.nhentai.ui.component.FloatingPill
import com.example.nhentai.ui.component.GalleryGridDefaults
import com.example.nhentai.ui.component.ImageSearchDialog
import com.example.nhentai.ui.component.RoundActionButton
import com.example.nhentai.ui.component.RoundActionDefaults
import com.example.nhentai.ui.component.gallerySkeletonItems
import com.example.nhentai.ui.feature.home.CardOverlayPill
import com.example.nhentai.ui.feature.home.GalleryCard
import com.example.nhentai.ui.navigation.ChromeVisibility
import com.example.nhentai.ui.navigation.rememberChromeVisibility

/**
 * Reverse image search results screen backed by soutubot.moe.
 *
 * Uses the same floating header + two-column [LazyVerticalGrid] pattern as
 * [com.example.nhentai.ui.feature.search.SearchScreen] so gallery cards and
 * shared-element transitions behave identically across the app.
 */
@Composable
fun ImageSearchRoute(
    onGalleryClick: (galleryId: Long, bounds: Rect, cover: Any, gallery: Gallery) -> Unit,
    modifier: Modifier = Modifier,
    chrome: ChromeVisibility = rememberChromeVisibility(),
    viewModel: ImageSearchViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val gridState = rememberSaveable(saver = LazyGridState.Saver) { LazyGridState() }
    var showImageSearchDialog by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(gridState) {
        chrome.attachScope(this)

        snapshotFlow { gridState.isScrollInProgress }.collect { inProgress ->
            if (!inProgress) {
                chrome.settle(atTop = !gridState.canScrollBackward)
            }
        }
    }

    var resetForUri by rememberSaveable { mutableStateOf(uiState.imageUri) }
    LaunchedEffect(uiState.imageUri) {
        if (resetForUri == uiState.imageUri) return@LaunchedEffect
        resetForUri = uiState.imageUri
        chrome.holdDuringProgrammaticScroll {
            gridState.scrollToItem(0)
        }
    }

    ImageSearchContent(
        uiState = uiState,
        gridState = gridState,
        onPickNewImage = { showImageSearchDialog = true },
        onRetry = viewModel::retry,
        onGalleryClick = onGalleryClick,
        chromeFraction = { chrome.fraction },
        nestedScrollConnection = chrome.nestedScrollConnection,
        modifier = modifier,
    )

    if (showImageSearchDialog) {
        ImageSearchDialog(
            onConfirm = { newUri ->
                showImageSearchDialog = false
                viewModel.searchNewImage(newUri.toString())
            },
            onDismiss = { showImageSearchDialog = false },
        )
    }
}

@Composable
private fun ImageSearchContent(
    uiState: ImageSearchUiState,
    gridState: LazyGridState,
    onPickNewImage: () -> Unit,
    onRetry: () -> Unit,
    onGalleryClick: (galleryId: Long, bounds: Rect, cover: Any, gallery: Gallery) -> Unit,
    chromeFraction: () -> Float,
    nestedScrollConnection: NestedScrollConnection,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val context = LocalContext.current
    var headerHeight by remember { mutableStateOf(RoundActionDefaults.ButtonSize + 8.dp) }
    val statusBarInset = with(density) {
        WindowInsets.statusBars.getTop(density).toDp()
    }
    val topInset = statusBarInset + headerHeight

    Box(modifier = modifier.fillMaxSize()) {
        when {
            uiState.error != null && uiState.matches.isEmpty() -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(top = topInset),
                    contentAlignment = Alignment.Center,
                ) {
                    if (uiState.isImageReadError) {
                        EmptyState(
                            icon = Icons.Outlined.BrokenImage,
                            title = stringResource(R.string.image_search_read_error_title),
                            description = uiState.error.message,
                            actionLabel = stringResource(R.string.image_search_pick_another),
                            onAction = onPickNewImage,
                        )
                    } else {
                        ErrorState(
                            error = uiState.error,
                            onRetry = onRetry,
                        )
                    }
                }
            }

            uiState.showEmptyResults -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(top = topInset),
                    contentAlignment = Alignment.Center,
                ) {
                    EmptyState(
                        icon = Icons.Outlined.SearchOff,
                        title = stringResource(R.string.image_search_no_results_title),
                        description = stringResource(R.string.image_search_no_results_desc),
                        actionLabel = stringResource(R.string.image_search_pick_another),
                        onAction = onPickNewImage,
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
                    contentPadding = PaddingValues(
                        start = GalleryGridDefaults.Spacing,
                        end = GalleryGridDefaults.Spacing,
                        top = topInset + 8.dp,
                        bottom = GalleryGridDefaults.Spacing,
                    ),
                    horizontalArrangement = Arrangement.spacedBy(GalleryGridDefaults.Spacing),
                    verticalArrangement = Arrangement.spacedBy(GalleryGridDefaults.Spacing),
                ) {
                    if (uiState.isLoading) {
                        gallerySkeletonItems()
                    } else {
                        items(
                            items = uiState.matches,
                            key = { match -> match.gallery.id },
                        ) { match ->
                            GalleryCard(
                                gallery = match.gallery,
                                onClick = { bounds, cover, gallery ->
                                    onGalleryClick(gallery.id, bounds, cover, gallery)
                                },
                                trailingBadges = {
                                    CardOverlayPill(text = match.similarityText)
                                },
                            )
                        }
                    }
                }
            }
        }

        // Floating top bar: query thumbnail + title pill on the left, and a round
        // button to pick another image on the right. Navigation relies on the
        // system back gesture; full-screen results do not draw a back button.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer {
                    val v = chromeFraction().coerceIn(0f, 1f)
                    val slide = (headerHeight + RoundActionDefaults.SlideOvershoot).toPx()
                    translationY = -slide * (1f - v)
                    alpha = v
                }
                .onSizeChanged { size ->
                    val measured = with(density) { size.height.toDp() } - statusBarInset
                    if (measured > 0.dp && measured != headerHeight) {
                        headerHeight = measured
                    }
                }
                .windowInsetsPadding(WindowInsets.statusBars)
                .padding(horizontal = 12.dp)
                .padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FloatingPill(
                modifier = Modifier
                    .weight(1f)
                    .height(RoundActionDefaults.ButtonSize),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(start = 12.dp, end = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (uiState.imageUri.isNotBlank()) {
                        val previewUri = remember(uiState.imageUri) { uiState.imageUri.toUri() }
                        val previewRequest = remember(context, previewUri) {
                            ImageRequest.Builder(context)
                                .data(previewUri)
                                .crossfade(true)
                                .build()
                        }
                        AsyncImage(
                            model = previewRequest,
                            contentDescription = stringResource(R.string.image_search_preview_cd),
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(32.dp)
                                .clip(RoundedCornerShape(8.dp)),
                        )
                    }

                    Text(
                        text = stringResource(R.string.image_search_results_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            RoundActionButton(
                icon = Icons.Outlined.ImageSearch,
                contentDescription = stringResource(R.string.image_search_pick_another),
                onClick = onPickNewImage,
            )
        }
    }
}
