package com.example.nhentai.ui.feature.detail

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.TaskAlt
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.example.nhentai.R
import com.example.nhentai.domain.model.Gallery
import com.example.nhentai.domain.model.GalleryDetail
import com.example.nhentai.domain.model.GalleryPage
import com.example.nhentai.domain.model.Tag
import com.example.nhentai.ui.common.displayLabel
import com.example.nhentai.ui.component.BannerMessage
import com.example.nhentai.ui.component.BannerTone
import com.example.nhentai.ui.component.ErrorState
import com.example.nhentai.ui.component.LocalBannerQueue
import com.example.nhentai.ui.component.SkeletonBlock
import com.example.nhentai.ui.component.rememberSkeletonVisible
import com.example.nhentai.ui.feature.detail.components.TagChip
import com.example.nhentai.ui.navigation.shared.HeroCover
import com.example.nhentai.ui.navigation.shared.MAX_THUMBNAIL_PX
import com.example.nhentai.ui.navigation.shared.SharedGalleryTransition
import com.example.nhentai.ui.navigation.shared.rememberReaderRevealTransition
import com.example.nhentai.ui.navigation.shared.rememberSharedGalleryTransition
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Gallery detail screen.
 *
 * Layout: a large cover with the title and quick actions, followed by metadata,
 * the tag chip list, the reader entry point and a related-gallery strip.
 */
@Composable
fun DetailRoute(
    onBack: () -> Unit,
    onReaderClick: (galleryId: Long, page: Int, offline: Boolean) -> Unit,
    onGalleryClick: (galleryId: Long) -> Unit,
    /** Opens a search for the tapped tag's own namespace and value. */
    onTagClick: (Tag) -> Unit,
    /** Opens a search for several tags at once, ANDed together. */
    onSearchTags: (String) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: DetailViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val transition = rememberSharedGalleryTransition()
    val readerTransition = rememberReaderRevealTransition()
    var readButtonBounds by remember { mutableStateOf<Rect?>(null) }
    val clipboard = LocalClipboardManager.current

    val hasVisibleCover = (uiState.detail != null || uiState.isLoading) &&
        (transition.targetBounds?.let { it.bottom > 0f } != false)
    val canReturnShared = hasVisibleCover &&
        transition.galleryId == viewModel.galleryId &&
        transition.originBounds != null &&
        transition.coverSource != null

    BackHandler(enabled = canReturnShared && !transition.returning) {
        transition.startCollapse()
        onBack()
    }

    // Do NOT clear the transition before popping. Clearing flips HeroCover's
    // `isShared` to false, which snaps the cover from its in-flight size straight
    // to the final size — a visible jolt right as the screen starts animating
    // away.
    //
    // When returning via the shared overlay, `startCollapse` clears the state
    // once the shrink finishes; otherwise clear only if this screen still owns
    // the active hand-off (so a related gallery popping does not wipe the
    // previous gallery's bounds).
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, viewModel.galleryId) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_DESTROY) {
                if (!transition.returning && transition.galleryId == viewModel.galleryId) {
                    transition.clear()
                }
                readerTransition.clear()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    // The app-wide queue rather than one owned by this screen. The detail screen's
    // own corners are spoken for -- the floating buttons sit bottom-right and the
    // cover runs to the top -- so a notice belongs on the shared host with every
    // other screen's.
    val banners = LocalBannerQueue.current

    val detailMessages = detailMessageTexts()
    LaunchedEffect(viewModel, detailMessages, banners) {
        viewModel.effects.collect { effect ->
            when (effect) {
                is DetailEffect.ShowMessage -> banners.show(
                    BannerMessage(
                        text = detailMessages[effect.message]
                            // `FromError` carries the server's own sentence rather
                            // than a resource key; it is the case this screen has
                            // nothing more specific to say about, so the raw
                            // message is the honest answer. Everything else is in
                            // the map.
                            ?: (effect.message as? DetailMessage.FromError)?.error?.message
                                .orEmpty(),
                        // Everything except a copy is a failure: favouriting or
                        // downloading was refused, or the request did not go
                        // through. A copy is the one thing that worked, and
                        // saying so in red would be a lie.
                        tone = if (effect.message is DetailMessage.TitleCopied) {
                            BannerTone.Success
                        } else {
                            BannerTone.Error
                        },
                    ),
                )
                is DetailEffect.OpenReader ->
                    onReaderClick(effect.galleryId, effect.page, effect.offline)

                is DetailEffect.OpenSearch -> onSearchTags(effect.query)
            }
        }
    }

    // Selection mode ends with the back gesture, before anything else gets it.
    //
    // Declared after the shared-element handler above, so it is the one registered
    // last and therefore the one that wins while selection is active -- which is
    // the behaviour the gesture needs: backing out of picking tags must not also
    // leave the screen.
    //
    // Disabled when nothing is selected, so the ordinary back path (collapse the
    // cover, pop) is untouched until the user has actually started picking.
    BackHandler(enabled = uiState.isSelectingTags && uiState.detail != null) {
        viewModel.clearTagSelection()
    }

    // Copying the title, including one drawn in a language the other is not.
    //
    // Whatever is on screen is what gets copied -- a copy that handed back the
    // English title while the Japanese one was showing would be a copy of
    // something the user is not looking at.
    val copyTitle = {
        val title = uiState.displayTitle
        if (title.isNotBlank()) {
            clipboard.setText(AnnotatedString(title))
            viewModel.onTitleCopied()
        }
    }

    // The remembered page is mirrored into the view model continuously, not read
    // once on resume.
    //
    // The reader writes the new position from its own scope as it is torn down, and
    // returning here resumes this screen at the same moment. A single read on
    // resume therefore races that write and usually loses, leaving the button
    // showing the position from the *previous* visit. Observing the store instead
    // means whichever order the two happen in, the label ends up correct.
    LifecycleResumeEffect(viewModel) {
        viewModel.observeReadingProgress()
        onPauseOrDispose { }
    }

    // What the Read button shows, worked out once for the button above.
    // Precedence: finished beats a page number beats the plain book.
    val readLabel = when {
        uiState.isFinished -> ReadLabel.Finished
        // `resumePage` in a local first: it is read off a delegated state object,
        // so a null check on the property does not smart-cast it a second time.
        uiState.resumePage != null -> ReadLabel.Resume(uiState.resumePage!!)
        else -> ReadLabel.Start
    }

    Scaffold(
        modifier = modifier,
        // No top app bar: back is done with the system gesture, and the title is
        // already shown on the cover below the image, so repeating it here was
        // redundant.
        floatingActionButton = {
            // Both actions use the same circular FloatingActionButton so the
            // column reads as one stack. Mixing ExtendedFloatingActionButton
            // with SmallFloatingActionButton produced two different diameters.
            //
            // `shape = CircleShape` on every one: Material 3's default FAB is a
            // rounded square (a 16dp squircle), which read as three mismatched
            // chips stacked in the corner rather than as a set of round
            // controls. The circle matches the app's other floating controls --
            // the round search and filter buttons on Home, and the page bar's
            // capsule.
            //
            // # No `if (detail != null)` around this
            //
            // There used to be one, and it defeated every animation inside it.
            // `AnimatedVisibility` runs its entrance when `visible` goes from
            // false to true -- but a child that is *first composed* already
            // visible is simply there. Wrapping the column in the same condition
            // that decides whether its buttons are visible meant the whole stack
            // arrived in one frame, at the moment the payload landed, and the
            // pops below never ran.
            //
            // Always composed, the column is empty while nothing is visible (an
            // `AnimatedVisibility` whose content is hidden measures at zero), so
            // the scaffold's slot reserves nothing until the buttons arrive.
            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Order, top to bottom: the multi-tag search, Read, Favourite,
                // Download.
                //
                // Read first because it is what the screen is for. The heart and
                // the download sit in that order for the same reason the stack is
                // ordered at all -- the more often a control is reached for, the
                // lower it goes.
                //
                // The search button is above every one of them, because it is the
                // only control here that appears and disappears: growing out of
                // the top moves nothing the user was already aiming at, where
                // inserting it in the middle would shift the buttons below it
                // under the finger.
                //
                // # The stagger
                //
                // Each entrance waits a little longer than the one above it, so
                // the stack assembles top-down instead of four circles appearing
                // as one block. The delays are 60ms apart, which keeps the whole
                // thing under a third of a second -- a stagger that has to be
                // waited out is worse than no stagger.
                AnimatedVisibility(
                    visible = uiState.isSelectingTags,
                    enter = popIn(style = FAB_ENTRY_SEARCH),
                    exit = popOut(),
                ) {
                    FloatingActionButton(
                        onClick = { viewModel.searchSelectedTags() },
                        shape = CircleShape,
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ) {
                        // Fixed slot, so the circle never resizes around its
                        // glyph -- see [FAB_CONTENT_SIZE].
                        Box(Modifier.size(FAB_CONTENT_SIZE), Alignment.Center) {
                            Icon(
                                imageVector = Icons.Filled.Search,
                                contentDescription = stringResource(R.string.detail_cd_search_tags),
                            )
                        }
                    }
                }

                AnimatedVisibility(
                    visible = uiState.hasPages,
                    enter = popIn(style = FAB_ENTRY_READ),
                    exit = popOut(),
                ) {
                    FloatingActionButton(
                        onClick = {
                            readerTransition.begin(readButtonBounds)
                            viewModel.openReader()
                        },
                        modifier = Modifier.onGloballyPositioned { coordinates ->
                            val bounds = coordinates.boundsInRoot()
                            if (bounds.width > 0f && bounds.height > 0f) {
                                readButtonBounds = bounds
                            }
                        },
                        shape = CircleShape,
                        containerColor = if (uiState.resumePage != null) {
                            MaterialTheme.colorScheme.secondaryContainer
                        } else {
                            FloatingActionButtonDefaults.containerColor
                        },
                    ) {
                        // The label answers "where will this take me": a page
                        // number to continue from, a check once the last page was
                        // reached, and the book icon for a first read.
                        //
                        // An `AnimatedContent` rather than a bare `when`, so the
                        // label pops when it changes -- reading a page and coming
                        // back swaps the book for a number, and finishing swaps
                        // that number for a check. Each of those is the button
                        // telling the user something happened, and a silent
                        // replacement is easy to miss on a control they are not
                        // looking at.
                        //
                        // The state picks *which* content to draw, never how big
                        // it is -- see [popBetween] and [FAB_CONTENT_SIZE].
                        Box(Modifier.size(FAB_CONTENT_SIZE), Alignment.Center) {
                            AnimatedContent(
                                targetState = readLabel,
                                transitionSpec = { popBetween() },
                                label = "readState",
                            ) { label ->
                                when (label) {
                                    ReadLabel.Finished -> Icon(
                                        imageVector = Icons.Filled.TaskAlt,
                                        contentDescription = stringResource(
                                            R.string.detail_cd_finished,
                                        ),
                                    )

                                    is ReadLabel.Resume -> Text(
                                        text = label.page.toString(),
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                    )

                                    ReadLabel.Start -> Icon(
                                        imageVector = Icons.Outlined.MenuBook,
                                        contentDescription = stringResource(
                                            R.string.detail_cd_read,
                                        ),
                                    )
                                }
                            }
                        }
                    }
                }

                // The heart sits directly under Read: favouriting is the action
                // this screen is used for second-most.
                AnimatedVisibility(
                    visible = uiState.detail != null,
                    enter = popIn(style = FAB_ENTRY_FAVORITE),
                    exit = popOut(),
                ) {
                    FloatingActionButton(
                        onClick = viewModel::toggleFavorite,
                        shape = CircleShape,
                    ) {
                        // The heart swaps filled/outlined with the favourite state,
                        // and the swap is a pop for the same reason the search
                        // button's arrival is: it is the only feedback that the tap
                        // did anything, and a cross-fade of two nearly identical
                        // glyphs is easy to miss.
                        //
                        // The spinner covers the icon instead of replacing it, so a
                        // toggle in flight does not make the button empty and then
                        // refill it. Both draw in the same fixed slot; see
                        // [FAB_CONTENT_SIZE].
                        Box(Modifier.size(FAB_CONTENT_SIZE), Alignment.Center) {
                            AnimatedContent(
                                targetState = uiState.isFavorited,
                                transitionSpec = { popBetween() },
                                label = "favoriteState",
                            ) { favorited ->
                                Icon(
                                    imageVector = if (favorited) {
                                        Icons.Filled.Favorite
                                    } else {
                                        Icons.Outlined.FavoriteBorder
                                    },
                                    contentDescription = if (favorited) {
                                        stringResource(R.string.detail_cd_unfavorite)
                                    } else {
                                        stringResource(R.string.detail_cd_favorite)
                                    },
                                )
                            }

                            if (uiState.isFavoriteUpdating) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .clip(CircleShape)
                                        .background(
                                            MaterialTheme.colorScheme.surface
                                                .copy(alpha = 0.7f),
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(24.dp),
                                        strokeWidth = 2.dp,
                                        color = LocalContentColor.current,
                                    )
                                }
                            }
                        }
                    }
                }

                // Saving for offline reading goes last: of the three it is the
                // one reached for least, so it sits furthest from the thumb's
                // resting place.
                AnimatedVisibility(
                    visible = uiState.hasPages,
                    enter = popIn(style = FAB_ENTRY_DOWNLOAD),
                    exit = popOut(),
                ) {
                    FloatingActionButton(
                        onClick = viewModel::download,
                        shape = CircleShape,
                        // Once every page is on disk there is nothing left to
                        // do, and a button that keeps looking actionable would
                        // just invite repeat taps.
                        containerColor = if (uiState.isDownloaded) {
                            MaterialTheme.colorScheme.secondaryContainer
                        } else {
                            FloatingActionButtonDefaults.containerColor
                        },
                    ) {
                        // Fixed slot; the icon and the spinner both draw in it.
                        // The icon swaps when the gallery becomes fully saved, so
                        // it pops the same way the favourite's does.
                        Box(Modifier.size(FAB_CONTENT_SIZE), Alignment.Center) {
                            AnimatedContent(
                                targetState = uiState.isDownloaded,
                                transitionSpec = { popBetween() },
                                label = "downloadState",
                            ) { downloaded ->
                                Icon(
                                    imageVector = if (downloaded) {
                                        Icons.Filled.DownloadDone
                                    } else {
                                        Icons.Outlined.Download
                                    },
                                    contentDescription = if (downloaded) {
                                        stringResource(R.string.detail_cd_downloaded)
                                    } else {
                                        stringResource(R.string.detail_cd_download)
                                    },
                                )
                            }

                            // Drawn over the icon rather than instead of it: the
                            // swap above is a state change, this is a request in
                            // flight, and replacing one with the other would make
                            // the icon disappear and come back around every
                            // download tap.
                            if (uiState.isDownloadStarting) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .clip(CircleShape)
                                        .background(
                                            MaterialTheme.colorScheme.surface
                                                .copy(alpha = 0.7f),
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(24.dp),
                                        strokeWidth = 2.dp,
                                        color = LocalContentColor.current,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
    ) { innerPadding ->
        when {
            uiState.isLoading && uiState.detail == null -> {
                DetailSkeleton(
                    transition = transition,
                    // The toggle's current value, so the title does not switch
                    // language the moment the real data lands.
                    showJapaneseTitle = uiState.showJapaneseTitle,
                )
            }

            uiState.error != null && uiState.detail == null -> {
                Box(
                    modifier = Modifier.fillMaxSize().padding(innerPadding),
                    contentAlignment = Alignment.Center,
                ) {
                    ErrorState(error = uiState.error!!, onRetry = viewModel::load)
                }
            }

            uiState.detail != null -> {
                DetailContent(
                    state = uiState,
                    transition = transition,
                    onToggleJapaneseTitle = viewModel::toggleJapaneseTitle,
                    onTagClick = onTagClick,
                    onGalleryClick = onGalleryClick,
                    onPageClick = { galleryId, page, offline ->
                        readerTransition.clear()
                        onReaderClick(galleryId, page, offline)
                    },
                    onTagLongClick = viewModel::toggleTagSelection,
                    onCopyTitle = copyTitle,
                    // The cover deliberately starts at the very top of the screen,
                    // under the (translucent) status bar. Only the floating actions
                    // need the inset, and they are positioned by the scaffold.
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}

/**
 * What the detail screen shows while its data is still on the way.
 *
 * The real cover on top of a skeleton of the content below it.
 *
 * # Why not a spinner
 *
 * A centred progress indicator is the one thing on this screen that has nothing
 * to do with a gallery: it appears at the middle of an empty page, announces
 * nothing about what is coming, and -- because the real content then lays itself
 * out around it -- makes the layout jump into place afterwards. It also competes
 * with the shared-element animation that is already running: the card is growing
 * into this screen at the very moment the spinner appears in the middle of it.
 *
 * # Why the cover is available at all
 *
 * The grid already decoded and cached this exact image, and the tap handed the
 * source over in [SharedGalleryTransition.coverSource]. Re-issuing that request
 * hits the memory cache, so there is no network wait and nothing to observe --
 * the cover is simply there, at the card's geometry, and [HeroCover] grows it into
 * the final box while the request for the gallery's own detail runs alongside.
 *
 * # Why there is a skeleton below it, when there used to be nothing
 *
 * This screen used to draw the cover and leave the rest blank, and the reasoning
 * was written down here: the content "arrives within the same moment in practice,
 * and a page of grey rectangles is a bigger visual event than the brief emptiness
 * it covers".
 *
 * That reasoning was about the good case and it was right about it. The premise
 * it rested on -- that the emptiness is brief -- is what fails: the detail payload
 * is one network request over `/galleries/{id}?include=...`, and on a slow or
 * lossy connection it can take seconds rather than a moment. For those seconds
 * the screen was a 4:3 cover filling the top half and a flat background under it,
 * which does not read as "loading" at all -- it reads as a page that finished
 * rendering wrong, because nothing on it suggested otherwise.
 *
 * The skeleton is therefore not decoration, it is the difference between "still
 * coming" and "broken". It draws the shape of [DetailContent] -- the metadata row,
 * a line of tag chips, the thumbnail strip -- at roughly their real sizes, so the
 * content that replaces it lands where the blocks already were.
 *
 * # Why it is delayed, and why it does not shimmer
 *
 * Both are about not making the good case worse.
 *
 * A skeleton that appears immediately would be visible on every fast load, and
 * then replaced a frame later: a flash of grey that is *more* distracting than
 * the emptiness it was meant to cover. `SKELETON_DELAY_MS` keeps it out of the way
 * whenever the data beats it, so a fast load shows the cover and then the content
 * with nothing in between, exactly as before.
 *
 * It is static rather than animated for the same reason a shimmer is popular in
 * the first place: a light sweeping across the blocks is a continuous motion event
 * that competes with the covering growing above it. The blocks are also
 * `surfaceVariant`, the same colour the cover sits on, so the loading state reads
 * as one surface rather than two treatments stacked.
 *
 * # The fallback
 *
 * Asked for without a cover -- a deep link, or a tap that carried none -- the
 * skeleton is drawn alone. That case is the one where an indicator matters most:
 * the screen has no other content at all.
 */
@Composable
private fun DetailSkeleton(
    transition: SharedGalleryTransition,
    /**
     * The language toggle's current value, so the title drawn here is the same one
     * the finished screen would show.
     *
     * Passed in rather than read here because it lives in [DetailUiState], and this
     * composable has no other reason to hold that state -- it exists precisely
     * because the state is still empty.
     */
    showJapaneseTitle: Boolean,
) {
    val galleryId = transition.galleryId
    val cover = transition.coverSource

    // Starts false on every entry into the loading state, so a retry after a
    // failure waits out the same delay rather than flashing a skeleton the user
    // has already seen. See [rememberSkeletonVisible] -- the delay itself is shared
    // with the gallery grid so the two screens take the same beat.
    val showBlocks = rememberSkeletonVisible()

    // Which of the two titles the card handed over to draw.
    //
    // Mirrors [DetailUiState.displayTitle] exactly, including its fallback: a
    // gallery with no alternate title shows the same one either way, so the switch
    // cannot make the title disappear.
    val title = transition.title?.let { primary ->
        if (showJapaneseTitle) {
            transition.japaneseTitle?.takeIf { it.isNotBlank() } ?: primary
        } else {
            primary
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Box(modifier = Modifier.fillMaxWidth()) {
            if (galleryId != null && cover != null) {
                HeroCover(
                    transition = transition,
                    galleryId = galleryId,
                    imageSource = cover,
                    contentDescription = null,
                    heightFraction = 4f / 3f,
                    expandedCorner = 0.dp,
                    collapsedCorner = 12.dp,
                )
            } else {
                // Reserves the same box the cover would have filled. Without it the
                // placeholders below would jump upward when the real cover arrives
                // -- and the cover is the one thing on this screen that is
                // guaranteed to come.
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(4f / 3f)
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                )
            }

            // The title, at the same place and in the same style [CoverSection]
            // draws it.
            //
            // This is not a placeholder block: the tap handed over the real title,
            // so this is the real one, on the real scrim. The alternative was to
            // leave the cover anonymous until the request returned, which reads as
            // a generic image rather than as *this* gallery already opening.
            //
            // No language toggle below it, unlike [CoverSection]. Whether that
            // toggle belongs there is decided by `canToggleJapanese`, which reads
            // the detail payload -- the one thing this screen does not have. Drawing
            // it speculatively would mean it appears and disappears around the
            // arrival of the data it depends on.
            //
            // The scrim is drawn whenever there is a title, and it is the scrim
            // that carries the cover from loading into loaded: [CoverSection] draws
            // it too, over the same box, so the two screens agree on the shape.
            if (title != null) {
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .graphicsLayer { alpha = if (transition.returning && transition.galleryId == galleryId) 0f else 1f }
                        .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.55f))
                        .padding(16.dp),
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = OnScrimPrimary,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        // The blocks sit in their own composable so that the delay is expressed
        // once: while it is pending this branch draws nothing, which is the old
        // behaviour and the right one for a load that is about to finish.
        if (showBlocks) {
            SkeletonBlocks()
        }
    }
}

/**
 * Placeholder shapes standing in for [DetailContent]'s sections.
 *
 * Sizes are borrowed from the real composables rather than invented, so the swap
 * is a fade-in of content rather than a reflow: [MetadataRow] is a 20dp-spaced row
 * of two-line items, the tag chips are [SkeletonChipHeight] tall, and the preview
 * strip is [PREVIEW_HEIGHT].
 *
 * Not in a scroll container. There is nothing to scroll to yet, and a scrollable
 * skeleton would swallow the drag a user makes out of impatience.
 */
@Composable
private fun SkeletonBlocks() {
    val block = MaterialTheme.colorScheme.surfaceVariant

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(SkeletonGap),
    ) {
        Spacer(Modifier.height(4.dp))

        // The metadata row: three label-over-value pairs, the shape of
        // MetadataRow without the counts.
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            repeat(3) { index ->
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SkeletonBlock(
                        width = SkeletonLabelWidth,
                        height = SkeletonLabelHeight,
                        color = block,
                    )
                    SkeletonBlock(
                        // Varied so the row does not read as three identical
                        // stamps; the real values differ in length too.
                        width = if (index == 0) SkeletonValueWidth else SkeletonValueWidth * 1.4f,
                        height = SkeletonValueHeight,
                        color = block,
                    )
                }
            }
        }

        // The tag section: a heading line and a wrapping run of chips, matching
        // TagSection's cap on how many it draws.
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SkeletonBlock(
                width = 96.dp,
                height = SkeletonValueHeight,
                color = block,
            )
            // Two rows: enough to describe a chip list without pretending to know
            // how many tags this gallery has.
            repeat(2) { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    repeat(if (row == 0) 4 else 3) {
                        SkeletonBlock(
                            width = SkeletonChipWidths.random(),
                            height = SkeletonChipHeight,
                            color = block,
                        )
                    }
                }
            }
        }

        // The preview strip: a heading with its counter, then cells at the real
        // PREVIEW_HEIGHT so nothing shifts when they arrive.
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SkeletonBlock(
                width = 120.dp,
                height = SkeletonValueHeight,
                color = block,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                repeat(3) {
                    SkeletonBlock(
                        width = PREVIEW_HEIGHT * 0.72f,
                        height = PREVIEW_HEIGHT,
                        color = block,
                        corner = 8.dp,
                    )
                }
            }
        }
    }
}

@Composable
private fun DetailContent(
    state: DetailUiState,
    transition: SharedGalleryTransition,
    onToggleJapaneseTitle: () -> Unit,
    onTagClick: (Tag) -> Unit,
    onGalleryClick: (Long) -> Unit,
    /** Opens the reader at a specific page, from the preview strip. */
    onPageClick: (galleryId: Long, page: Int, offline: Boolean) -> Unit,
    /** Adds or removes a tag from the multi-tag selection. */
    onTagLongClick: (Tag) -> Unit,
    /** Puts the title on the clipboard. */
    onCopyTitle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val detail = state.detail ?: return

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 96.dp),
    ) {
        CoverSection(
            detail = detail,
            displayTitle = state.displayTitle,
            canToggleJapanese = state.canToggleJapaneseTitle,
            onToggleJapaneseTitle = onToggleJapaneseTitle,
            onCopyTitle = onCopyTitle,
            transition = transition,
            coverFile = state.coverFile,
        )

        MetadataRow(detail = detail)

        if (detail.tags.isNotEmpty()) {
            TagSection(
                tags = detail.tags,
                selectedTagIds = state.selectedTagIds,
                onTagClick = onTagClick,
                onTagLongClick = onTagLongClick,
            )
        }

        if (detail.pages.isNotEmpty()) {
            PreviewSection(
                pages = detail.pages,
                // Built from disk for a downloaded gallery and from the CDN for a
                // streamed one. Resolved by the view model: which file backs a
                // page is the same question the reader answers, so the rule lives
                // in one place.
                pageFiles = state.pageFiles,
                onPageClick = { page -> onPageClick(detail.id, page.number, state.isOffline) },
            )
        }

        if (state.related.isNotEmpty()) {
            RelatedSection(related = state.related, onGalleryClick = onGalleryClick)
        }
    }
}

@Composable
private fun CoverSection(
    detail: GalleryDetail,
    displayTitle: String,
    canToggleJapanese: Boolean,
    onToggleJapaneseTitle: () -> Unit,
    /** Puts [displayTitle] on the clipboard, from a long press on it. */
    onCopyTitle: () -> Unit,
    transition: SharedGalleryTransition,
    /** The first page on disk, preferred over the CDN cover when present. */
    coverFile: java.io.File?,
) {
    Box(modifier = Modifier.fillMaxWidth()) {
        // The cover animates from the tapped card's bounds when arriving from the
        // list, so the image reads as having opened up rather than appeared.
        //
        // A downloaded gallery is drawn from its first page on disk. That is the
        // same file the downloads grid used for its card, so the image does not
        // change between tapping a card and landing here, and it is the only
        // source guaranteed to exist when the screen was opened offline.
        //
        // # Why the shared source wins while the hand-off is live
        //
        // [coverFile] does not arrive with the detail. It is filled in later by
        // `DetailViewModel.loadLocalCoverIfPresent`, which scans the download
        // folder off the main thread, so for a *downloaded* gallery this
        // composable is drawn with two different sources a frame or two apart:
        //
        //   T0  detail arrives      -> coverFile == null -> detail.coverUrl
        //   T1  folder scan returns -> coverFile != null -> File
        //
        // Those are two different cache keys to Coil -- a URL string and a file
        // path -- so T1 cannot be served from the bitmap the grid already decoded
        // for T0. The cover goes back through loading state, which is the flash
        // this screen is meant to have none of.
        //
        // Preferring the source the tapped card handed over keeps T0 and T1 on the
        // same request for as long as the shared-element animation is running:
        // the card drew either this same File or this same URL, at the same decode
        // bound, so it is already in the memory cache and nothing is loaded again.
        //
        // The switch to [coverFile] is deferred rather than dropped: it happens
        // when the hand-off stops naming this gallery -- a deep link, a cold
        // start on this route, or the frame after the destination has left -- and
        // falls back to the usual preference order. It is *not* switched back at
        // the end of the animation: for the ordinary case the two sources agree
        // (a downloaded gallery's card drew the same `File`), so switching would
        // be a no-op for the cost of a recomposition, and where they disagree the
        // card's copy is already decoded and is the better of the two to keep on
        // screen.
        HeroCover(
            transition = transition,
            galleryId = detail.id,
            imageSource = sharedCoverFor(transition, detail) ?: coverFile ?: detail.coverUrl,
            contentDescription = displayTitle,
            heightFraction = 4f / 3f,
            expandedCorner = 0.dp,
            collapsedCorner = 12.dp,
        )

        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .graphicsLayer { alpha = if (transition.returning && transition.galleryId == detail.id) 0f else 1f }
                .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.55f))
                .padding(16.dp),
        ) {
            // Fixed light colours instead of theme colours: the text always sits
            // on a dark scrim over arbitrary artwork. `inverseOnSurface` resolved
            // to a dark grey in light mode, which made the title unreadable.
            Text(
                text = displayTitle,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = OnScrimPrimary,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                // Tapping toggles between Japanese and English titles when both are
                // available; long-pressing copies the currently displayed title
                // directly without showing selection handles or a floating toolbar
                // over the cover artwork.
                modifier = Modifier.combinedClickable(
                    onClick = { if (canToggleJapanese) onToggleJapaneseTitle() },
                    onLongClick = onCopyTitle,
                ),
            )
        }
    }
}

/**
 * The cover the tapped card handed over, while its animation still owns the frame.
 *
 * Returns null whenever the hand-off does not name *this* gallery -- a deep link, a
 * cold start on the detail route, or the frame after the destination has left -- so
 * callers can fall back to their own preference order.
 *
 * Deliberately does not care whether the animation has finished; it keys off the
 * hand-off being *active*, which lasts until [SharedGalleryTransition.clear] runs as
 * this screen is disposed. Holding the card's source for the whole life of the
 * screen is harmless -- it is the same gallery, and for a streamed gallery it is
 * literally the same URL -- and it avoids a second swap at the end of the
 * animation for the common case where both sources agree anyway.
 */
private fun sharedCoverFor(
    transition: SharedGalleryTransition,
    detail: GalleryDetail,
): Any? =
    transition.coverSource?.takeIf {
        transition.galleryId == detail.id && transition.originBounds != null
    }

/**
 * Horizontal strip of page thumbnails.
 *
 * Tapping a thumbnail opens the reader at that page, which saves a scroll-to-start
 * after previewing page 20.
 *
 * # Where the images come from
 *
 * A downloaded gallery draws its thumbnails from the page files themselves; a
 * streamed one uses the thumbnail URLs the API returned. [pageFiles] decides
 * which, and it is resolved by the same rule the reader uses -- so what the strip
 * shows and what opening it shows cannot disagree.
 *
 * The offline thumbnails are full pages rather than thumbnails, decoded down to
 * the cell's height. That costs more per image than a CDN thumbnail would, but it
 * is a local file read with no network wait, and the strip composes only what is
 * on screen.
 *
 * # Only the first [PREVIEW_LIMIT] pages
 *
 * The strip is a preview, not a contact sheet. It used to draw every page in the
 * gallery, which for a long one meant one thumbnail request per page queued on
 * entry, all competing with the cover the user was actually waiting for. Two dozen
 * is more than anyone swipes through before opening the gallery, and the header
 * keeps showing the real page count so nothing is hidden -- the number above the
 * strip describes the gallery, not the cells below it.
 *
 * # Sizing
 *
 * Each cell is a fixed [PREVIEW_HEIGHT] tall and takes its width from the page's
 * own aspect ratio, so portrait and spread pages both look right and the strip
 * never leaves gaps. Decoding is capped at [PREVIEW_DECODE_PX] for the same reason
 * the grid cards cap theirs -- the source thumbnails are small, and asking for more
 * only allocates pixels that do not exist.
 */
@Composable
private fun PreviewSection(
    pages: List<GalleryPage>,
    /** Page number to the file backing it; empty when streaming. */
    pageFiles: Map<Int, java.io.File>,
    onPageClick: (GalleryPage) -> Unit,
) {
    Column(modifier = Modifier.padding(vertical = 8.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.detail_section_pages),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
            )
            Text(
                // The gallery's own page count, not the number of cells below:
                // a 180-page gallery shows 24 thumbnails and must still say 180.
                text = pages.size.toString(),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Only the first [PREVIEW_LIMIT] pages are drawn.
            //
            // The strip is a preview, not a contact sheet: past a couple of dozen
            // cells it is wider than anyone will swipe, and every one of them is an
            // image decode measured against the detail screen's whole scroll cost.
            // A 200-page gallery would otherwise queue 200 thumbnail requests on
            // entry, competing with the cover the user is actually looking at.
            //
            // Nothing is lost by stopping: the reader is one tap away and the page
            // counter in the header still carries the real total.
            items(
                items = pages.take(PREVIEW_LIMIT),
                key = { page -> page.number },
            ) { page ->
                PageThumbnail(
                    page = page,
                    // The file wins whenever there is one: this strip and the
                    // reader resolve a page the same way, so a page previewed here
                    // is the image that opens.
                    image = pageFiles[page.number] ?: page.thumbnailUrl,
                    onClick = { onPageClick(page) },
                )
            }
        }

        // Says why the strip stops, and only when it actually did.
        //
        // Without this the row simply ends, which reads as the gallery having
        // fewer pages than the count in the header claims -- the two numbers look
        // like they disagree. The note is shown only for galleries longer than the
        // cap: "only the first 24 pages are previewed" under a 9-page gallery would
        // invent a limitation that is not in effect.
        if (pages.size > PREVIEW_LIMIT) {
            Text(
                text = pluralStringResource(
                    R.plurals.detail_preview_limit,
                    PREVIEW_LIMIT,
                    PREVIEW_LIMIT,
                ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
            )
        }
    }
}

@Composable
private fun PageThumbnail(
    page: GalleryPage,
    image: Any,
    onClick: () -> Unit,
) {
    // Clamped so an unusually tall page does not stretch the whole strip, and so
    // the width stays sensible for spread pages.
    val ratio = page.heightToWidthRatio.coerceIn(0.5f, 2.0f)

    val context = LocalContext.current
    val imageRequest = remember(context, image) {
        ImageRequest.Builder(context)
            .data(image)
            .size(PREVIEW_DECODE_PX)
            .crossfade(true)
            .build()
    }

    Box(
        modifier = Modifier
            .height(PREVIEW_HEIGHT)
            .width(PREVIEW_HEIGHT / ratio)
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClick = onClick),
    ) {
        AsyncImage(
            model = imageRequest,
            contentDescription = stringResource(R.string.detail_cd_page_number, page.number),
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )

        // Page number, so the strip is usable for jumping to a specific page.
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(4.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(Color(0xCC000000))
                .padding(horizontal = 4.dp, vertical = 1.dp),
        ) {
            Text(
                text = page.number.toString(),
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFFFFFFFF),
            )
        }
    }
}

/**
 * How many pages the strip draws.
 *
 * Two dozen fits roughly one screen-and-a-half of swiping at [PREVIEW_HEIGHT],
 * which is as far as anyone previews before opening the gallery. The cap exists
 * because the cost is per-cell and paid on entry: each cell is an image decode, and
 * a long gallery would otherwise request one per page before the cover had even
 * settled.
 */
private const val PREVIEW_LIMIT = 24

/**
 * Height of a preview cell; the strip's height therefore never shifts.
 *
 * At 150dp a portrait page is about 106dp wide, so two and a half cells share a
 * phone screen -- large enough to recognise a page, which is the only thing this
 * strip is for. It was 96dp, where a cell was too small to tell one page from the
 * next and the strip read as a row of coloured slivers.
 */
private val PREVIEW_HEIGHT = 150.dp

/**
 * Decode bound for preview thumbnails, matching the grid cards' reasoning.
 *
 * Raised with the cell height: a 150dp cell on a 3x display is ~450px, and asking
 * Coil for less than that would upscale a bitmap that was correctly downsampled
 * for the old 96dp cell. The bound is the widest a cell gets -- a spread page --
 * so a portrait page still decodes at the same size it draws.
 */
private const val PREVIEW_DECODE_PX = 480

/**
 * Gap between the skeleton's sections, matching the real spacing closely enough
 * that the content does not jump when it replaces the blocks.
 */
private val SkeletonGap = 20.dp

private val SkeletonLabelWidth = 40.dp
private val SkeletonLabelHeight = 10.dp
private val SkeletonValueWidth = 48.dp
private val SkeletonValueHeight = 14.dp
private val SkeletonChipHeight = 28.dp

/**
 * Chip widths for the skeleton's tag rows.
 *
 * Varied because real tags are: a fixed width draws a row of identical stamps that
 * reads as a table rather than as tags. Random rather than cycled because there is
 * nothing to be consistent with -- the skeleton is never compared against itself
 * across recompositions, and a fixed sequence would just be a different stamp.
 */
private val SkeletonChipWidths = listOf(56.dp, 72.dp, 64.dp, 88.dp, 60.dp, 76.dp, 68.dp)

@Composable
private fun MetadataRow(detail: GalleryDetail) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        MetadataItem(
            label = stringResource(R.string.detail_meta_pages),
            value = detail.pageCount.toString(),
        )
        MetadataItem(
            label = stringResource(R.string.detail_meta_favorites),
            value = formatCount(detail.favoriteCount),
        )
        MetadataItem(
            label = stringResource(R.string.detail_meta_uploaded),
            value = formatDate(detail.uploadDateEpochSeconds),
        )
        if (detail.scanlator.isNotBlank()) {
            MetadataItem(
                label = stringResource(R.string.detail_meta_scanlator),
                value = detail.scanlator,
            )
        }
    }
}

@Composable
private fun MetadataItem(label: String, value: String) {
    Column {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Tags, grouped by kind.
 *
 * One long horizontal strip hides the structure: on a gallery with sixty tags the
 * artist is somewhere in the middle and the language is unreachable without
 * scrolling past everything else. Grouping by kind and giving each group its own
 * wrapping row means the two or three tags someone actually looks for are visible
 * without any scrolling at all.
 *
 * Groups are ordered by how much they narrow down a gallery -- who made it, what
 * it parodies, who is in it -- with the free-form tags last, because those are the
 * numerous ones and the least useful as a starting point.
 */
@Composable
private fun TagSection(
    tags: List<Tag>,
    selectedTagIds: Set<Long>,
    onTagClick: (Tag) -> Unit,
    onTagLongClick: (Tag) -> Unit,
) {
    val grouped = remember(tags) {
        tags
            .groupBy { it.type }
            .toList()
            .sortedBy { (kind, _) -> kind.displayOrder }
            .map { (kind, groupTags) -> kind to groupTags.sortedBy { it.name } }
    }

    Column(modifier = Modifier.padding(vertical = 8.dp)) {
        grouped.forEach { (kind, sortedTags) ->
            TagGroup(
                label = kind.displayLabel(),
                tags = sortedTags,
                selectedTagIds = selectedTagIds,
                onTagClick = onTagClick,
                onTagLongClick = onTagLongClick,
            )
        }
    }
}

/** One labelled group of tags, wrapping onto as many lines as it needs. */
@Composable
private fun TagGroup(
    label: String,
    tags: List<Tag>,
    selectedTagIds: Set<Long>,
    onTagClick: (Tag) -> Unit,
    onTagLongClick: (Tag) -> Unit,
) {
    Column(modifier = Modifier.padding(bottom = 10.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            tags.forEach { tag ->
                TagChip(
                    tag = tag,
                    onClick = { onTagClick(tag) },
                    selected = tag.id in selectedTagIds,
                    // Every chip offers the long press, not only the ones already
                    // selected: the gesture is how selection *starts*, so gating
                    // it on the selection would make it unreachable.
                    onLongClick = { onTagLongClick(tag) },
                )
            }
        }
    }
}

@Composable
private fun RelatedSection(
    related: List<Gallery>,
    onGalleryClick: (Long) -> Unit,
) {
    Column(modifier = Modifier.padding(vertical = 8.dp)) {
        Text(
            text = stringResource(R.string.detail_section_related),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(items = related, key = { it.id }) { gallery ->
                RelatedCard(gallery = gallery, onClick = { onGalleryClick(gallery.id) })
            }
        }
    }
}

@Composable
private fun RelatedCard(
    gallery: Gallery,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val imageRequest = remember(context, gallery.thumbnailUrl) {
        ImageRequest.Builder(context)
            .data(gallery.thumbnailUrl)
            .size(MAX_THUMBNAIL_PX)
            .crossfade(true)
            .build()
    }
    Column(
        modifier = Modifier
            .size(width = 120.dp, height = 200.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
    ) {
        AsyncImage(
            model = imageRequest,
            contentDescription = gallery.title,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxWidth()
                .height(160.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
        )
        Text(
            text = gallery.title,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}

/**
 * What the Read button is showing.
 *
 * A value rather than three independent booleans read inside the composable, for
 * the same reason [DetailUiState.resumePage] and [DetailUiState.isFinished] are
 * two fields with an order between them: exactly one of these is true at a time,
 * and "finished" beats "has a page" because the last page *is* a page the user
 * reached. Naming the case makes that precedence explicit and gives the
 * `AnimatedContent` above a single thing to diff, so the cross-state pop fires
 * only when the label genuinely changes.
 */
private sealed interface ReadLabel {
    /** Never opened: the book icon. */
    data object Start : ReadLabel

    /** A remembered page number. */
    data class Resume(val page: Int) : ReadLabel

    /** The last page was reached: the check. */
    data object Finished : ReadLabel
}

/** Text colour for content drawn over the cover's dark scrim. */
private val OnScrimPrimary = Color(0xFFFFFFFF)

/**
 * Entrance shared by every floating button glyph: grows out of its own centre.
 *
 * `TransformOrigin.Center` is the default, but it is the whole point here and is
 * written out rather than left implicit -- the search button first shipped with a
 * bottom-right origin, which read as the pill unfolding from the stack instead of
 * the control appearing, and dragged everything drawn in it off-centre while it
 * grew.
 *
 * A pop rather than a cross-fade: these are round controls carrying a single
 * glyph, and growing around the glyph is what makes it read as the button itself
 * arriving.
 */
private fun popIn(style: PopStyle = PopStyle.None): EnterTransition =
    scaleIn(
        animationSpec = tween(
            durationMillis = POP_MILLIS,
            delayMillis = style.delayMillis,
        ),
        initialScale = POP_START_SCALE,
        transformOrigin = TransformOrigin.Center,
    ) + fadeIn(
        animationSpec = tween(
            durationMillis = POP_MILLIS,
            delayMillis = style.delayMillis,
        ),
    )

/**
 * How late a button's entrance starts, in milliseconds.
 *
 * A value class rather than a bare `Long` so the call site reads as "this button
 * waits", and so the constants below can be the only places a number appears.
 */
@JvmInline
private value class PopStyle(val delayMillis: Int) {
    companion object {
        val None = PopStyle(0)
    }
}

/**
 * The floating stack's entrance delays, top to bottom.
 *
 * 60ms apart: the whole sequence is over in about 360ms, which reads as the stack
 * assembling rather than as four circles blinking in at once. Anything longer and
 * the last button is late enough that a fast tap can beat it there.
 *
 * The search button has no delay of its own -- it is the one control that appears
 * mid-session, on a long press, and making *that* wait would feel like lag. Its
 * zero is therefore the *same* value the favourite gets on arrival, which is
 * intended: they are never on screen together at the moment of entering.
 */
private val FAB_ENTRY_SEARCH = PopStyle.None
private val FAB_ENTRY_READ = PopStyle(60)
private val FAB_ENTRY_FAVORITE = PopStyle(120)
private val FAB_ENTRY_DOWNLOAD = PopStyle(180)

/** The reverse of [popIn], from the same centre. */
private fun popOut(): ExitTransition =
    scaleOut(
        animationSpec = tween(durationMillis = POP_MILLIS),
        targetScale = POP_START_SCALE,
        transformOrigin = TransformOrigin.Center,
    )

/**
 * The transition used by the floating buttons' own contents.
 *
 * [popIn] and [popOut] on their own are not enough here, and the difference is the
 * whole reason this exists.
 *
 * `AnimatedContent` defaults its `SizeTransform` to non-null, so it **animates its
 * measured size** towards whatever the incoming content needs. Inside a
 * `FloatingActionButton` that is a bug with two symptoms, both of which were
 * reported against this screen:
 *
 *  - The button resized itself around a glyph. A `FloatingActionButton`'s box is
 *    laid out from that measured size, so mid-swap it was neither 56dp nor its
 *    final size; the arrangement shifted and -- because the FAB is gap-positioned
 *    from the edge of the scaffold -- the whole stack jumped sideways for the
 *    length of the transition. Nothing was off-centre at rest and everything was
 *    off-centre at the moment of the tap, which is exactly what was seen.
 *  - The buttons looked like they had no animation at all. Two 24dp glyphs differ
 *    by a few pixels of measured width, so the scale and the fade ran at almost
 *    the same size: a scale from 0.4 to 1 *between two nearly equal boxes* is
 *    hard to see, and the fade covers what is left. Fixing the box is what makes
 *    the pop visible, not adding more of it.
 *
 * `SizeTransform(clip = false)` drops the size animation and lets both children
 * draw at their own size for the overlap. The slot is fixed separately -- see
 * [FAB_CONTENT_SIZE] -- so the *box* never changes either, which is what a
 * circular button requires: its content is centred, and centring is only stable
 * when the size it centres in is a constant.
 */
private fun popBetween(): ContentTransform {
    val pop = popIn() togetherWith popOut()
    // The size animation is the one that has to go -- see the note above.
    return ContentTransform(
        targetContentEnter = pop.targetContentEnter,
        initialContentExit = pop.initialContentExit,
        sizeTransform = SizeTransform(clip = false),
    )
}

/**
 * The fixed size of every floating button's content.
 *
 * A `FloatingActionButton` sizes its box to its content when the content is not
 * given one, and its content here is a glyph that changes shape and width: a
 * 24dp icon, a two-digit page number at `titleMedium`, a check mark, a spinner.
 * Left to themselves those measure differently, so the button grew and shrank
 * around them.
 *
 * 56dp is the FAB's own standard container diameter, so the slot is exactly the
 * circle it sits in and every one of these renders centred in it.
 */
private val FAB_CONTENT_SIZE = 56.dp

/** How long a glyph takes to pop in or out. */
private const val POP_MILLIS = 180

/** Where a pop starts and ends: small enough to read as "growing", not as a dot. */
private const val POP_START_SCALE = 0.4f

private fun formatCount(count: Int): String = when {
    count >= 1_000_000 -> String.format(Locale.US, "%.1fM", count / 1_000_000f)
    count >= 1_000 -> String.format(Locale.US, "%.1fk", count / 1_000f)
    else -> count.toString()
}

/** Formats the upload timestamp as `yyyy-MM-dd` under the active composition locale. */
@Composable
private fun formatDate(epochSeconds: Long): String {
    if (epochSeconds <= 0) return "—"
    val locale = LocalConfiguration.current.locales[0]
    return remember(epochSeconds, locale) {
        SimpleDateFormat("yyyy-MM-dd", locale).format(Date(epochSeconds * 1000))
    }
}

/**
 * The notices this screen can show, as text.
 *
 * Resolved as a whole map during composition so a notice arriving mid-rebuild
 * still comes out in one language. [DetailMessage.FromError] is not in the map: it
 * carries its own sentence, which is server-authored and not translateable -- see
 * the note on that case.
 */
@Composable
private fun detailMessageTexts(): Map<DetailMessage, String> = mapOf(
    DetailMessage.SignInRequired to stringResource(R.string.detail_err_sign_in_required),
    DetailMessage.FavoriteUnauthorized to
        stringResource(R.string.detail_err_favorite_unauthorized),
    DetailMessage.FavoriteRateLimited to
        stringResource(R.string.detail_err_favorite_rate_limited),
    DetailMessage.FavoriteGeneric to stringResource(R.string.detail_err_favorite_generic),
    DetailMessage.DownloadUnreachable to stringResource(R.string.detail_err_download_unreachable),
    DetailMessage.DownloadGeneric to stringResource(R.string.detail_err_download_generic),
)
