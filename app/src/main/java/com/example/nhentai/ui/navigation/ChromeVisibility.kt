package com.example.nhentai.ui.navigation

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Tracks how visible the app chrome (bottom bar) should be, driven by scroll.
 *
 * Scrolling down hides the chrome so the artwork gets the whole screen; scrolling
 * up brings it back. The value is a plain `0f..1f` fraction rather than a boolean
 * so the bar can fade and slide continuously instead of popping.
 *
 * Receives exact pixel scroll deltas directly from scrollable containers via
 * [nestedScrollConnection] (keeping this class independent of any particular
 * list implementation without relying on index-based delta estimates) and
 * settles cleanly to shown or hidden via [settle] once scrolling stops.
 */
@Stable
class ChromeVisibility {

    /** 1f = fully shown, 0f = fully hidden. */
    var fraction by mutableFloatStateOf(1f)
        private set

    /** Set once composition starts; without it [onScroll] cannot animate. */
    private var scope: CoroutineScope? = null

    private var animation: Job? = null

    /**
     * True while a scroll the app initiated (not the user) is in flight.
     *
     * Restoring a list to the top after a page change is still a scroll, and the
     * list reports it like any other: without this flag the chrome would slide out
     * as the grid jumped back up and then animate in again, so every page change
     * made the controls blink.
     */
    private var suppressScroll = false

    /**
     * Runs [block] with scroll reporting muted, then puts the chrome back exactly
     * where it was.
     *
     * The state is captured *before* the block runs, because the block may move the
     * list and would otherwise leave the chrome at whatever the suppressed scroll
     * left behind.
     */
    suspend fun holdDuringProgrammaticScroll(block: suspend () -> Unit) {
        val previous = fraction
        suppressScroll = true
        animation?.cancel()
        fraction = previous
        try {
            block()
            // The list reports a programmatic jump on a later frame than the one
            // `block()` returns on: `scrollToItem` only schedules the move, and
            // `snapshotFlow` delivers it after the layout pass. Releasing the lock
            // here would therefore leave the very scroll this guards against still
            // in flight, and it would be treated as a user scroll -- which is
            // exactly the "chrome reappears on every page change" bug.
            //
            // So the lock is held for a couple of frames past the call instead of
            // being released immediately. Two frames is enough for the move and
            // its resulting state emission to land; it is imperceptible, because
            // the chrome is not supposed to move during this window anyway.
            repeat(POST_SCROLL_FRAMES) { withFrameNanos { } }
        } finally {
            suppressScroll = false
            // Snap, not animate: the user did not ask to see a transition, and any
            // movement here would be the blink this exists to prevent.
            fraction = previous
        }
    }

    /**
     * Connects directly to a scrollable container (such as `LazyVerticalGrid`)
     * via `Modifier.nestedScroll` so [onScroll] receives exact pixel deltas
     * rather than index-based estimates that spike across row boundaries.
     */
    val nestedScrollConnection: NestedScrollConnection = object : NestedScrollConnection {
        override fun onPostScroll(
            consumed: Offset,
            available: Offset,
            source: NestedScrollSource,
        ): Offset {
            if (consumed.y != 0f) {
                onScroll(-consumed.y)
            }
            return Offset.Zero
        }
    }

    /**
     * Feeds a continuous scroll delta in pixels, updating [fraction] directly in
     * proportion to [TRAVEL_PX] with no threshold accumulator gate.
     */
    fun onScroll(deltaPx: Float) {
        if (suppressScroll) return
        if (deltaPx == 0f) return

        // Directly mapped to the scroll distance, not gated behind a threshold.
        //
        // The previous accumulator waited for ~48 px of travel before moving at
        // all, so the response felt detached from the gesture. Here the chrome
        // tracks the finger: scrolling down reduces `fraction` in proportion to
        // how far the list moved, and scrolling up restores it. The list still
        // drives the value, but the motion is continuous.
        val delta = deltaPx / TRAVEL_PX
        val next = (fraction - delta).coerceIn(0f, 1f)
        if (next == fraction) return

        animation?.cancel()
        fraction = next
    }

    /**
     * Drives [fraction] toward [target] over [SCROLL_ANIMATION_MS].
     *
     * Previously this assigned the value directly, so the bar and the tab row
     * vanished in a single frame — that is what read as "the tab just disappears"
     * rather than sliding away. Animating here means every consumer of [fraction]
     * (bottom bar height, tab offset, pager position) moves together and smoothly
     * without each one needing its own animation.
     */
    private fun animateTo(target: Float) {
        if (fraction == target && animation?.isActive != true) return

        animation?.cancel()

        val currentScope = scope
        if (currentScope == null) {
            // Called before composition attached a scope; snap so the state is at
            // least consistent.
            fraction = target
            return
        }

        animation = currentScope.launch {
            animate(
                initialValue = fraction,
                targetValue = target,
                animationSpec = tween(SCROLL_ANIMATION_MS, easing = FastOutSlowInEasing),
            ) { value, _ -> fraction = value }
        }
    }

    /** Attaches a coroutine scope so [onScroll] can animate. */
    fun attachScope(scope: CoroutineScope) {
        this.scope = scope
    }

    fun hide() {
        animateTo(0f)
    }

    fun show() {
        animateTo(1f)
    }

    /**
     * Snaps the chrome cleanly to shown or hidden once a drag/fling finishes,
     * so bars never stay half-clipped mid-screen. Always reveals at the top.
     */
    fun settle(atTop: Boolean = false) {
        if (suppressScroll) return
        if (atTop || fraction >= 0.5f) show() else hide()
    }

    /**
     * Puts the chrome fully on screen with no animation.
     *
     * For a screen that has just been navigated to: it inherits whatever the
     * previous screen left behind, and animating from that inherited value would
     * show a transition the user did not cause.
     */
    fun reset() {
        animation?.cancel()
        fraction = 1f
    }

    private companion object {
        /**
         * Scroll distance, in pixels, that fully hides or reveals the chrome.
         *
         * ~180 px is about one thumbnail row, so a deliberate flick moves the
         * controls out of the way while a small nudge barely shifts them.
         */
        const val TRAVEL_PX = 180f

        /**
         * How long the chrome takes to slide away or come back.
         *
         * 200 ms was short enough that the transition read as an instant
         * disappearance — the eye never saw the movement, only the result. 280 ms
         * is still snappy but long enough to register as motion.
         */
        const val SCROLL_ANIMATION_MS = 280

        /**
         * Frames to keep the scroll lock held after a programmatic move.
         *
         * One frame is where the move is applied; the second is where the list's
         * state change is observed and reported. Releasing sooner lets that report
         * through and the chrome reacts to a scroll the user never made.
         */
        const val POST_SCROLL_FRAMES = 2
    }
}

@Composable
fun rememberChromeVisibility(): ChromeVisibility = remember { ChromeVisibility() }

/** Height the bottom bar occupies when fully shown. */
val BottomBarHeight = 80.dp
