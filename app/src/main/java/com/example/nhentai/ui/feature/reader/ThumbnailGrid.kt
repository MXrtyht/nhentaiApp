package com.example.nhentai.ui.feature.reader

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import kotlin.math.abs
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

internal enum class Movement { Idle, Slow, Fast, Paused }

internal fun concurrency(columns: Int, local: Boolean, motion: Movement): Int {
    if (motion == Movement.Paused) return 0
    if (motion == Movement.Fast) return if (local) 0 else 2
    if (local) return if (motion == Movement.Slow) 1 else 2
    val max = when {
        columns <= 4 -> 6
        columns <= 8 -> 10
        else -> 16
    }
    return if (motion == Movement.Slow) max / 2 else max
}

internal data class ThumbnailWindow(
    val first: Int, val last: Int, val motion: Movement, val forward: Boolean, val focus: Int,
) {
    fun priority(columns: Int, count: Int): List<Int> {
        if (motion == Movement.Paused || first > last) return emptyList()
        val order = ArrayList<Int>()
        val middle = (first + last) / 2
        if (focus in first..last) order.add(focus)
        fun add(index: Int) {
            if (index in first..last && index != focus) order.add(index)
        }
        if (motion == Movement.Idle) {
            add(middle)
            for (i in 1..(last - middle)) {
                add(middle + i)
                add(middle - i)
            }
            // At most one row ahead. Do not speculate until all visible work is queued.
            for (i in 1..columns) {
                val next = if (forward) last + i else first - i
                if (next in 0 until count) order.add(next)
            }
        } else {
            for (i in first..last) add(if (forward) last - (i - first) else i)
        }
        return order
    }
}

/** One visible-window queue per grid. Cells subscribe only to their own image updates. */
internal class ThumbnailGrid(
    private val loader: ThumbnailLoader,
    private val pages: List<ReaderPage>,
    private val size: Int,
) {
    private val subscribers = mutableMapOf<Int, (Thumbnail) -> Unit>()

    @Composable
    fun Cell(index: Int, dim: Boolean) {
        val result = remember(this, index) { mutableStateOf(loader.cached(pages[index], size)) }
        DisposableEffect(this, index) {
            subscribers[index] = { value ->
                if ((result.value?.size ?: 0) < value.size) result.value = value
            }
            // Cover completion between composing and attaching a cell.
            loader.cached(pages[index], size)?.let { subscribers[index]?.invoke(it) }
            onDispose { subscribers.remove(index) }
        }
        result.value?.let { ThumbnailImage(it.image, dim) }
    }

    suspend fun run(nav: OverviewState, layout: GridGeometry, progress: State<Float>) = coroutineScope {
        val local = pages.first().isLocal
        val grid = nav.grid
        val updates = Channel<Pair<Int, Thumbnail>>(24)
        val windows = Channel<ThumbnailWindow>(Channel.CONFLATED)
        val wake = Channel<Unit>(Channel.CONFLATED)
        launch {
            while (true) {
                val first = updates.receive()
                withFrameNanos { }
                subscribers[first.first]?.invoke(first.second)
                for (i in 1..11) {
                    val (index, result) = updates.tryReceive().getOrNull() ?: break
                    subscribers[index]?.invoke(result)
                }
            }
        }
        launch {
            var previous = 0L
            var time = 0L
            var forward = true
            var fastUntil = 0L
            var lastWindow: ThumbnailWindow? = null
            snapshotFlow {
                val visible = grid.layoutInfo.visibleItemsInfo
                val offset = layout.scroll(grid.firstVisibleItemIndex, grid.firstVisibleItemScrollOffset)
                val paused = !nav.showing || nav.scrubbing || nav.reflow != null ||
                    (local && progress.value < 1f)
                Viewport(
                    visible.firstOrNull()?.index ?: 0, visible.lastOrNull()?.index ?: -1,
                    offset, grid.isScrollInProgress, paused, nav.focusIndex,
                )
            }.collect { view ->
                val now = SystemClock.uptimeMillis()
                val delta = view.offset - previous
                if (view.moving && delta != 0L) {
                    forward = delta > 0
                    if (time > 0 && abs(delta) * 1000 > layout.viewportPx * (now - time).coerceIn(8, 64) * 2L) {
                        fastUntil = now + 90
                    }
                }
                previous = view.offset
                time = now
                val motion = when {
                    view.paused -> Movement.Paused
                    !view.moving -> Movement.Idle
                    now < fastUntil -> Movement.Fast
                    else -> Movement.Slow
                }
                val window = ThumbnailWindow(view.first, view.last, motion, forward, view.focus)
                if (window != lastWindow) {
                    lastWindow = window
                    windows.trySend(window)
                    wake.trySend(Unit)
                }
            }
        }

        val running = mutableMapOf<Int, Job>()
        val completed = mutableSetOf<Int>()
        var queue = emptyList<Int>().iterator()
        var slots = 0
        for (signal in wake) {
            val next = windows.tryReceive().getOrNull()
            if (next != null) {
                slots = concurrency(layout.columns, local, next.motion)
                val ordered = if (slots == 0) emptyList() else next.priority(layout.columns, pages.size)
                val wanted = ordered.toHashSet()
                completed.retainAll(wanted)
                running.keys.toList().forEach { index ->
                    if (index !in wanted) running.remove(index)?.cancel()
                }
                queue = ordered.iterator()
            }
            while (running.size < slots && queue.hasNext()) {
                val index = queue.next()
                if (index in running || index in completed) continue
                val page = pages[index]
                val cached = loader.cached(page, size)
                if (cached != null && cached.size >= size) {
                    subscribers[index]?.invoke(cached)
                    completed.add(index)
                    continue
                }
                val job = launch(start = CoroutineStart.LAZY) {
                    try {
                        loader.load(page, size) { updates.send(index to it) }
                        completed.add(index)
                    } finally {
                        if (running[index] === coroutineContext[Job]) running.remove(index)
                        wake.trySend(Unit)
                    }
                }
                running[index] = job
                job.start()
            }
        }
    }

    private data class Viewport(
        val first: Int, val last: Int, val offset: Long, val moving: Boolean, val paused: Boolean, val focus: Int,
    )
}

@Composable
internal fun rememberThumbnails(
    loader: ThumbnailLoader,
    pages: List<ReaderPage>,
    size: Int,
    nav: OverviewState,
    layout: GridGeometry,
    progress: State<Float>,
): ThumbnailGrid {
    val grid = remember(loader, pages, size) { ThumbnailGrid(loader, pages, size) }
    LaunchedEffect(grid, nav, layout) { grid.run(nav, layout, progress) }
    return grid
}
