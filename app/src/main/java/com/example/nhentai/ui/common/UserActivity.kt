package com.example.nhentai.ui.common

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput

/**
 * Callback notified whenever the user interacts with or scrolls any window of
 * the app (including separate [androidx.compose.ui.window.Dialog] and
 * [androidx.compose.ui.window.Popup] windows), keeping the active high refresh
 * rate engaged until input and inertial scrolling settle.
 */
val LocalOnUserActivity = staticCompositionLocalOf<() -> Unit> { {} }

/**
 * Tracks whether an immersive reader destination is currently composed so the
 * host window can apply reader-specific refresh-rate scheduling (shorter idle
 * revert delay and adaptive idle drop even under global fixed high refresh rate).
 *
 * Uses a reference count rather than a raw boolean so overlapping enter/exit
 * transitions in `NavHost` (where an incoming `ReaderRoute` composes before an
 * outgoing one disposes) never drop the active reader claim prematurely.
 */
@Stable
class ReaderRefreshRateScope(
    private val onActiveChanged: (Boolean) -> Unit = {},
) {
    private var activeClaims: Int = 0

    val isReaderActive: Boolean
        get() = activeClaims > 0

    /**
     * Claims reader refresh-rate scheduling for as long as the caller remains composed.
     */
    @Composable
    fun ActiveWhileComposed() {
        DisposableEffect(this) {
            acquire()
            onDispose { release() }
        }
    }

    internal fun acquire() {
        val wasActive = activeClaims > 0
        activeClaims++
        if (!wasActive) {
            onActiveChanged(true)
        }
    }

    internal fun release() {
        if (activeClaims <= 0) {
            activeClaims = 0
            return
        }
        activeClaims--
        if (activeClaims == 0) {
            onActiveChanged(false)
        }
    }
}

/**
 * Root-provided reader refresh-rate scope. Set in [com.example.nhentai.MainActivity]
 * and claimed by [com.example.nhentai.ui.feature.reader.ReaderRoute].
 */
val LocalReaderRefreshRateScope = staticCompositionLocalOf { ReaderRefreshRateScope() }

/**
 * Forwards pointer gestures and nested scroll deltas (including inertial fling
 * frames) within this subtree to [onUserActivity] (defaulting to
 * [LocalOnUserActivity]) without consuming events.
 *
 * Separate Android windows created by `Dialog` and `Popup` do not route
 * touches through the host `Activity.dispatchTouchEvent`, so attaching this
 * modifier to dialog/popup roots keeps refresh-rate boosting active while the
 * user interacts with overlays.
 */
fun Modifier.trackUserActivity(
    onUserActivity: (() -> Unit)? = null,
): Modifier = composed {
    val callback = onUserActivity ?: LocalOnUserActivity.current

    val nestedScrollConnection = remember(callback) {
        object : NestedScrollConnection {
            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                if (consumed != Offset.Zero || available != Offset.Zero) {
                    callback()
                }
                return Offset.Zero
            }
        }
    }

    this
        .nestedScroll(nestedScrollConnection)
        .pointerInput(callback) {
            awaitEachGesture {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    callback()
                    if (event.changes.none { it.pressed }) break
                }
            }
        }
}
