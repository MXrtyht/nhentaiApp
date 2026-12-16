package com.example.nhentai.ui

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.nhentai.ui.common.LocalOnUserActivity
import com.example.nhentai.ui.common.LocalStatusBarScrimState
import com.example.nhentai.ui.common.StatusBarScrim
import com.example.nhentai.ui.common.StatusBarScrimState
import com.example.nhentai.ui.component.BannerQueueState
import com.example.nhentai.ui.component.LocalBannerQueue
import com.example.nhentai.ui.component.TopBannerHost
import com.example.nhentai.domain.search.toSearchQuery
import com.example.nhentai.ui.feature.detail.DetailRoute
import com.example.nhentai.ui.feature.downloads.DownloadsRoute
import com.example.nhentai.ui.feature.favorites.FavoritesRoute
import com.example.nhentai.ui.feature.imagesearch.ImageSearchRoute
import com.example.nhentai.ui.feature.search.SearchRoute
import com.example.nhentai.ui.feature.settings.SettingsApiKeysRoute
import com.example.nhentai.ui.feature.settings.SettingsRegisterRoute
import com.example.nhentai.ui.feature.settings.SettingsRoute
import com.example.nhentai.ui.feature.settings.SettingsSectionRoute
import com.example.nhentai.ui.feature.settings.SettingsSessionsRoute
import com.example.nhentai.ui.feature.settings.SettingsSignInRoute
import com.example.nhentai.ui.navigation.NavMotion
import com.example.nhentai.ui.feature.home.HomeRoute
import com.example.nhentai.ui.feature.reader.ReaderRoute
import com.example.nhentai.ui.navigation.BottomBar
import com.example.nhentai.ui.navigation.Destination
import com.example.nhentai.ui.navigation.SettingsSectionKey
import com.example.nhentai.ui.navigation.TopLevelDestination
import com.example.nhentai.ui.navigation.rememberChromeVisibility
import com.example.nhentai.ui.navigation.shared.SharedGalleryReturnOverlay
import com.example.nhentai.ui.navigation.shared.readerCircularReveal
import com.example.nhentai.ui.navigation.shared.rememberReaderRevealTransition
import com.example.nhentai.ui.navigation.shared.rememberSharedGalleryTransition
import com.example.nhentai.ui.navigation.DetailTransitions
import com.example.nhentai.ui.navigation.ReaderTransitions
import com.example.nhentai.ui.navigation.detailEnter
import com.example.nhentai.ui.navigation.detailExit
import com.example.nhentai.ui.navigation.detailPopEnter
import com.example.nhentai.ui.navigation.detailPopExit
import com.example.nhentai.ui.navigation.tabEnter
import com.example.nhentai.ui.navigation.tabExit
import com.example.nhentai.ui.navigation.underneathExit

/**
 * Root composable: bottom navigation + navigation graph.
 *
 * Transitions are declared per destination so pushing a detail scales and fades
 * over the list, while switching bottom-bar tabs only cross-fades.
 */
@Composable
fun NhentaiApp(
    navController: NavHostController = rememberNavController(),
    onUserActivity: () -> Unit = {},
) {
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = backStackEntry?.destination
    val sharedTransition = rememberSharedGalleryTransition()
    val readerTransition = rememberReaderRevealTransition()
    // Drives the bottom bar's fade-out while scrolling the content.
    val chrome = rememberChromeVisibility()

    // The one place a transient message can appear.
    //
    // Every notice in the app -- downloads, session expiry, favourites, settings,
    // the reader -- is routed here rather than to a snackbar. Two reasons: the
    // bottom of the screen already carries the page bar, the navigation bar and,
    // on a detail screen, the floating buttons, so a snackbar was landing on
    // controls the user was about to press; and one host is the only way the
    // notices can share a shape and an animation rather than each screen
    // assembling its own.
    //
    // Created here so it outlives every destination. A host owned by a screen
    // would take the queue with it when that screen left, dropping anything
    // still waiting.
    val bannerQueue = remember { BannerQueueState() }

    // Owned here, written by whichever destination hides the system bars.
    //
    // Created at the root because the scrim it controls is the destination's
    // *sibling*, not its child: a value provided inside the reader's route would
    // never reach the scrim drawn beside it.
    val scrimState = remember { StatusBarScrimState() }

    // Shown above every destination so a session ending is reported wherever the
    // user happens to be, rather than only inside Settings.
    val sessionEventsViewModel: SessionEventViewModel = hiltViewModel()
    SessionEventHost(
        events = sessionEventsViewModel.events,
        queue = bannerQueue,
    )

    // Announces the *end* of a download wherever the user happens to be.
    //
    // A download outlives every screen, so this has to be subscribed once at the
    // root rather than per screen: a per-screen collector would miss the event on
    // the screen the user was not looking at, or show it twice when two screens
    // were subscribed.
    val downloadEventHolder: DownloadEventHolder = hiltViewModel()
    DownloadEventHost(
        events = downloadEventHolder.events,
        queue = bannerQueue,
        onOpenDownloads = {
            // The completion notice offers "View", and the only sensible place
            // to view a finished download is the tab that lists them. Switching
            // tabs rather than pushing a screen keeps back doing what it always
            // does.
            chrome.reset()
            navController.navigateToTopLevel(TopLevelDestination.DOWNLOADS)
        },
    )


    // The bottom bar is hidden on immersive destinations such as the reader.
    val showBottomBar = currentDestination?.hierarchy?.any { dest ->
        TopLevelDestination.entries.any { it.destination.route == dest.route }
    } ?: true

    val activityNestedScrollConnection = remember(onUserActivity) {
        object : NestedScrollConnection {
            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                if (consumed != Offset.Zero || available != Offset.Zero) {
                    onUserActivity()
                }
                return Offset.Zero
            }
        }
    }

    // Provided above the navigation graph so every screen and every section frame
    // reaches the same queue without a parameter threaded through all of them.
    //
    // The scrim state rides along: the reader submits a claim on it, and the scrim
    // drawn below reads the result -- see [StatusBarScrimState].
    CompositionLocalProvider(
        LocalBannerQueue provides bannerQueue,
        LocalStatusBarScrimState provides scrimState,
        LocalOnUserActivity provides onUserActivity,
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .nestedScroll(activityNestedScrollConnection),
            ) {
        NavHost(
            navController = navController,
            startDestination = Destination.Home.route,
            modifier = Modifier.fillMaxSize(),
        ) {
            topLevelDestination(Destination.Home.route) {
                HomeRoute(
                    onGalleryClick = { galleryId, bounds, cover, gallery ->
                        // Record the tapped card's geometry before navigating so the
                        // detail cover can grow out of exactly that rectangle, the
                        // cover it was drawing so that rectangle has an image in it
                        // before the detail's own data arrives, and the title it was
                        // showing so the screen is named from the first frame.
                        sharedTransition.begin(
                            galleryId,
                            bounds,
                            cover,
                            gallery.title,
                            gallery.japaneseTitle,
                        )
                        navController.navigate(Destination.GalleryDetail.createRoute(galleryId))
                    },
                    // The button at the top of Home opens a dialog for typing the
                    // query; the results live on the search screen, which is the
                    // only place with sort, paging and syntax feedback. Pushed
                    // rather than switched to a tab so back returns to the feed.
                    onSearch = { query ->
                        navController.navigate(Destination.SearchQuery.createRoute(query))
                    },
                    onImageSearch = { imageUri ->
                        navController.navigate(Destination.ImageSearch.createRoute(imageUri)) {
                            launchSingleTop = true
                        }
                    },
                    chrome = chrome,
                )
            }

            topLevelDestination(Destination.Downloads.route) {
                DownloadsRoute(
                    // Opening a downloaded gallery goes to detail, not straight
                    // into the reader: the cover grows out of the tapped card, and
                    // there is somewhere to land if the user meant to inspect it
                    // first.
                    onGalleryClick = { galleryId, bounds, cover, gallery ->
                        // `japaneseTitle` is always null on this route: the downloads
                        // tab builds its `Gallery` from the metadata file, which
                        // stores one title. That is the correct value to pass rather
                        // than a missing one -- the detail screen would have shown
                        // this same title for a gallery with no alternate.
                        sharedTransition.begin(
                            galleryId,
                            bounds,
                            cover,
                            gallery.title,
                            gallery.japaneseTitle,
                        )
                        navController.navigate(
                            Destination.GalleryDetail.createRoute(galleryId, offline = true),
                        )
                    },
                    chrome = chrome,
                )
            }

            // Search results, from the pill on Home or from a tag on a gallery.
            //
            // A pushed destination rather than a tab so back returns to whatever
            // started the search. It has its own ChromeVisibility because the bottom
            // bar is not shown here -- this is a screen above the tabs, like detail.
            composable(
                route = Destination.SearchQuery.route,
                arguments = listOf(
                    navArgument(Destination.SearchQuery.ARG_QUERY) {
                        type = NavType.StringType
                    },
                ),
                // A cross-fade rather than the horizontal push the other pushed
                // screens use.
                //
                // A search opened with a query in hand is a *result set* being
                // pushed, not a form arriving: its first frame is the grid skeleton,
                // and the thing underneath is the feed those results belong to. Sliding
                // it in from the right moved an opaque page over the feed for 220ms,
                // which is what made the transition read as a screen appearing rather
                // than as an answer replacing a question. Fading it keeps the
                // destination invisible until it is drawn, and 180ms is short enough
                // that it does not become a pause before the results.
                enterTransition = { fadeIn(animationSpec = tween(180)) },
                exitTransition = { accountSubExit() },
                popEnterTransition = { accountSubPopEnter() },
                popExitTransition = { accountSubPopExit() },
            ) {
                SearchRoute(
                    onGalleryClick = { galleryId, bounds, cover, gallery ->
                        sharedTransition.begin(
                            galleryId,
                            bounds,
                            cover,
                            gallery.title,
                            gallery.japaneseTitle,
                        )
                        navController.navigate(Destination.GalleryDetail.createRoute(galleryId))
                    },
                )
            }

            composable(
                route = Destination.ImageSearch.route,
                arguments = listOf(
                    navArgument(Destination.ImageSearch.ARG_IMAGE_URI) {
                        type = NavType.StringType
                    },
                ),
                enterTransition = { fadeIn(animationSpec = tween(180)) },
                exitTransition = { accountSubExit() },
                popEnterTransition = { accountSubPopEnter() },
                popExitTransition = { accountSubPopExit() },
            ) {
                ImageSearchRoute(
                    onGalleryClick = { galleryId, bounds, cover, gallery ->
                        sharedTransition.begin(
                            galleryId,
                            bounds,
                            cover,
                            gallery.title,
                            gallery.japaneseTitle,
                        )
                        navController.navigate(Destination.GalleryDetail.createRoute(galleryId))
                    },
                )
            }
            topLevelDestination(Destination.Favorites.route) {
                FavoritesRoute(
                    onGalleryClick = { galleryId, bounds, cover, gallery ->
                        sharedTransition.begin(
                            galleryId,
                            bounds,
                            cover,
                            gallery.title,
                            gallery.japaneseTitle,
                        )
                        navController.navigate(Destination.GalleryDetail.createRoute(galleryId))
                    },
                    // Signing in lives in Settings, not on this screen: the account
                    // flow is one implementation and should not be duplicated.
                    onSignInClick = {
                        navController.navigate(Destination.SettingsSignIn.route)
                    },
                    chrome = chrome,
                )
            }

            topLevelDestination(Destination.Settings.route) {
                SettingsRoute(
                    // Settings itself shows only the list of sections; each one's
                    // contents live behind a push.
                    onSectionClick = { section ->
                        navController.navigate(
                            Destination.SettingsSectionDetail.createRoute(section),
                        )
                    },
                    chrome = chrome,
                )
            }

            // A section of Settings, pushed from the list above.
            //
            // An ordinary horizontal push, matching the account screens: this is a
            // stack of settings pages, not artwork growing out of a thumbnail, so it
            // gets the plain treatment rather than the gallery's scale and fade.
            composable(
                route = Destination.SettingsSectionDetail.route,
                arguments = listOf(
                    navArgument(Destination.SettingsSectionDetail.ARG_SECTION) {
                        type = NavType.StringType
                    },
                ),
                enterTransition = { accountSubEnter() },
                exitTransition = { accountSubExit() },
                popEnterTransition = { accountSubPopEnter() },
                popExitTransition = { accountSubPopExit() },
            ) { entry ->
                // Decoded leniently: an unknown name falls back to the first
                // section rather than throwing, so a stale route from a restored
                // back stack cannot take the app down.
                val raw = entry.arguments?.getString(
                    Destination.SettingsSectionDetail.ARG_SECTION,
                )
                val section = SettingsSectionKey.entries
                    .firstOrNull { it.name == raw }
                    ?: SettingsSectionKey.ACCOUNT

                SettingsSectionRoute(
                    section = section,
                    onSignInClick = { navController.navigate(Destination.SettingsSignIn.route) },
                    onRegisterClick = { navController.navigate(Destination.SettingsRegister.route) },
                    onSessionsClick = { navController.navigate(Destination.SettingsSessions.route) },
                    onApiKeysClick = { navController.navigate(Destination.SettingsApiKeys.route) },
                    chrome = chrome,
                )
            }

            // Account sub-screens.
            //
            // Real destinations rather than a `when` inside Settings so the system
            // back gesture unwinds them one level at a time: sign-in -> settings ->
            // whatever was before. A single composable swapping its own content
            // would make back leave Settings entirely.
            //
            // All four share Settings' transition treatment, which is a plain
            // horizontal push rather than the gallery's scale/fade: these are a
            // stack of ordinary screens, not artwork growing out of a thumbnail.
            composable(
                route = Destination.SettingsSignIn.route,
                enterTransition = { accountSubEnter() },
                exitTransition = { accountSubExit() },
                popEnterTransition = { accountSubPopEnter() },
                popExitTransition = { accountSubPopExit() },
            ) {
                SettingsSignInRoute(onSignedIn = { navController.popBackStack() })
            }

            composable(
                route = Destination.SettingsRegister.route,
                enterTransition = { accountSubEnter() },
                exitTransition = { accountSubExit() },
                popEnterTransition = { accountSubPopEnter() },
                popExitTransition = { accountSubPopExit() },
            ) {
                SettingsRegisterRoute(onRegistered = { navController.popBackStack() })
            }

            composable(
                route = Destination.SettingsSessions.route,
                enterTransition = { accountSubEnter() },
                exitTransition = { accountSubExit() },
                popEnterTransition = { accountSubPopEnter() },
                popExitTransition = { accountSubPopExit() },
            ) {
                SettingsSessionsRoute()
            }

            composable(
                route = Destination.SettingsApiKeys.route,
                enterTransition = { accountSubEnter() },
                exitTransition = { accountSubExit() },
                popEnterTransition = { accountSubPopEnter() },
                popExitTransition = { accountSubPopExit() },
            ) {
                SettingsApiKeysRoute()
            }

            composable(
                route = Destination.GalleryDetail.route,
                arguments = listOf(
                    navArgument(Destination.GalleryDetail.ARG_GALLERY_ID) {
                        type = NavType.LongType
                    },
                    navArgument(Destination.GalleryDetail.ARG_OFFLINE) {
                        type = NavType.BoolType
                        // False for the routes that arrive from browsing, which
                        // never pass it.
                        defaultValue = false
                    },
                ),
                enterTransition = {
                    if (sharedTransition.galleryId != null && sharedTransition.originBounds != null) {
                        DetailTransitions.sharedEnter()
                    } else {
                        detailEnter()
                    }
                },
                exitTransition = {
                    if (targetState.destination.route?.startsWith(READER_PREFIX) == true && readerTransition.isActive) {
                        ReaderTransitions.underneathExit()
                    } else {
                        detailExit()
                    }
                },
                popEnterTransition = {
                    if (initialState.destination.route?.startsWith(READER_PREFIX) == true && readerTransition.isActive) {
                        ReaderTransitions.underneathPopEnter()
                    } else {
                        detailPopEnter()
                    }
                },
                popExitTransition = {
                    if (sharedTransition.returning) {
                        DetailTransitions.sharedPopExit()
                    } else {
                        detailPopExit()
                    }
                },
            ) {
                DetailRoute(
                    onBack = { navController.popBackStack() },
                    onReaderClick = { galleryId, page, offline ->
                        navController.navigate(
                            Destination.Reader.createRoute(galleryId, page, offline),
                        )
                    },
                    onGalleryClick = { galleryId ->
                        navController.navigate(Destination.GalleryDetail.createRoute(galleryId))
                    },
                    onTagClick = { tag ->
                        // Pushed, not switched to the Search tab: back has to
                        // return to this gallery.
                        navController.navigate(
                            Destination.SearchQuery.createRoute(tag.toSearchQuery()),
                        )
                    },
                    // The same destination as a single tag, with several terms:
                    // the query is built from the picked tags and ANDed, so the
                    // search screen needs no notion of "a tag set" at all.
                    onSearchTags = { query ->
                        navController.navigate(
                            Destination.SearchQuery.createRoute(query),
                        )
                    },
                )
            }

            composable(
                route = Destination.Reader.route,
                arguments = listOf(
                    navArgument(Destination.Reader.ARG_GALLERY_ID) {
                        type = NavType.LongType
                    },
                    navArgument(Destination.Reader.ARG_PAGE) {
                        type = NavType.IntType
                        defaultValue = 1
                    },
                    navArgument(Destination.Reader.ARG_OFFLINE) {
                        type = NavType.BoolType
                        defaultValue = false
                    },
                ),
                enterTransition = {
                    if (readerTransition.isActive) {
                        ReaderTransitions.revealEnter()
                    } else {
                        detailEnter()
                    }
                },
                exitTransition = { detailExit() },
                popEnterTransition = { detailPopEnter() },
                popExitTransition = {
                    if (readerTransition.isActive) {
                        ReaderTransitions.revealPopExit()
                    } else {
                        detailPopExit()
                    }
                },
            ) {
                ReaderRoute(
                    modifier = Modifier.readerCircularReveal(
                        transition = transition,
                        revealState = readerTransition,
                    ),
                )
            }
        }

        if (showBottomBar) {
            BottomBar(
                currentDestination = currentDestination,
                visibilityProvider = { chrome.fraction },
                onSelect = { target ->
                    chrome.reset()
                    navController.navigateToTopLevel(target)
                },
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }

        SharedGalleryReturnOverlay(transition = sharedTransition)

        // Drawn above the navigation graph so it tints whatever content is
        // scrolled underneath the status bar. Relies on Compose rather than
        // SystemBarStyle, which several OEM skins ignore.
        //
        // Dimmed away when the destination under it has hidden the system bars --
        // the reader in immersive mode. The scrim exists to keep the clock
        // readable; a full-screen page has no clock, so a 45% black band across the
        // artwork is only a smear.
        //
        // It stays composed and ramps its alpha rather than being unmounted, so it
        // leaves over the same beat as the system bars instead of blinking out a
        // frame ahead of them. The destination submits this claim through
        // [StatusBarScrimState]; see the note there for why the flag travels
        // upwards rather than being read from the reader's view model.
        StatusBarScrim(
            visible = scrimState.visible,
            modifier = Modifier.align(Alignment.TopCenter),
        )

        // Single app-wide overlay host for [bannerQueue], stacked above the
        // navigation graph so every destination shares one sequential banner queue.
        // `Banner` handles status-bar insets internally.
        TopBannerHost(
            queue = bannerQueue,
            modifier = Modifier.align(Alignment.TopCenter),
        )

            }
        }
    }
}

/**
 * A bottom-bar destination.
 *
 * Tab switches cross-fade instead of sliding, because the tabs are siblings
 * rather than a hierarchy. When a detail screen sits on top, the tab below uses
 * the sliding "underneath" treatment so the push reads as a layer.
 */
private fun androidx.navigation.NavGraphBuilder.topLevelDestination(
    route: String,
    content: @Composable () -> Unit,
) {
    composable(
        route = route,
        enterTransition = {
            // Coming back from a detail screen: the list is being revealed from
            // underneath, so fades in without sliding.
            // Coming from another tab: plain cross-fade, no movement.
            tabEnter
        },
        exitTransition = {
            // Only slide when a *pushed* screen is covering this one, so the push
            // reads as a new layer arriving on top. Switching tabs must not slide:
            // both tabs are siblings, and moving one out of the way implies a
            // hierarchy that does not exist there.
            if (isCoveredByDetail()) underneathExit() else tabExit
        },
        popEnterTransition = { tabEnter },
        // Left upward (popped back to a tab) must be a plain fade too. Using the
        // sliding treatment here is what made "go to Home from any tab" show the
        // previous tab sliding off to the left.
        popExitTransition = { tabExit },
        content = { content() },
    )
}

/** True when a detail route is being pushed on top of this destination. */
private fun AnimatedContentTransitionScope<NavBackStackEntry>.isCoveredByDetail(): Boolean {
    val target = targetState.destination.route
    return target != null && (target.startsWith(DETAIL_PREFIX) || target.startsWith(READER_PREFIX))
}

private const val DETAIL_PREFIX = "gallery/"
private const val READER_PREFIX = "reader/"

/**
 * Pushing an account sub-screen.
 *
 * A short horizontal push, matching what a stack of ordinary settings pages does
 * elsewhere in Android. It deliberately does not use the gallery's scale/fade: that
 * treatment exists to make a cover grow out of a thumbnail, which means nothing here.
 *
 * Plain functions rather than `AnimatedContentTransitionScope` extensions: the scope
 * is never read, and pretending to be an extension suggests these compute from the
 * back stack when they are fixed. `NavHost` accepts a `() -> EnterTransition` in the
 * same slot.
 */
private fun accountSubEnter(): EnterTransition =
    slideInHorizontally(
        initialOffsetX = { fullWidth -> fullWidth / 6 },
        animationSpec = tween(220, easing = NavMotion.decelerate),
    ) + fadeIn(animationSpec = tween(220))

private fun accountSubExit(): ExitTransition =
    fadeOut(animationSpec = tween(160, easing = NavMotion.accelerate))

private fun accountSubPopEnter(): EnterTransition =
    fadeIn(animationSpec = tween(200, easing = NavMotion.decelerate))

private fun accountSubPopExit(): ExitTransition =
    slideOutHorizontally(
        targetOffsetX = { fullWidth -> fullWidth / 6 },
        animationSpec = tween(200, easing = NavMotion.accelerate),
    ) + fadeOut(animationSpec = tween(200))

/**
 * Navigates between top level destinations while keeping a single copy of each
 * destination on the back stack and preserving state.
 */
private fun NavHostController.navigateToTopLevel(target: TopLevelDestination) {
    navigate(target.destination.route) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}


