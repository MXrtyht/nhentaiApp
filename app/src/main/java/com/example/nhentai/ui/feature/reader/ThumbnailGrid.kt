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

internal interface ThumbnailSink {
    fun show(index: Int, image: Thumbnail)
    fun ready(index: Int, size: Int): Boolean
}

/** Each dense row shares a single sink. Only the ordinary grid has one composition per cell. */
internal class ThumbnailGrid(
    private val loader: ThumbnailLoader,
    private val pages: List<ReaderPage>,
    private val size: Int,
) {
    private val subscribers = arrayOfNulls<ThumbnailSink>(pages.size)

    fun attach(index: Int, sink: ThumbnailSink) {
        subscribers[index] = sink
        loader.cached(pages[index], size)?.let { sink.show(index, it) }
    }

    fun detach(index: Int, sink: ThumbnailSink) {
        if (subscribers[index] === sink) subscribers[index] = null
    }

    @Composable
    fun Cell(index: Int, dim: Boolean) {
        val result = remember(this, index) { mutableStateOf<Thumbnail?>(null) }
        DisposableEffect(this, index) {
            val sink = object : ThumbnailSink {
                override fun ready(index: Int, size: Int) = (result.value?.size ?: 0) >= size
                override fun show(index: Int, image: Thumbnail) {
                    if (!ready(index, image.size)) result.value = image
                }
            }
            attach(index, sink)
            onDispose { detach(index, sink) }
        }
        result.value?.let { ThumbnailImage(it.image, dim) }
    }

    suspend fun run(nav: OverviewState, layout: GridGeometry, progress: State<Float>) = coroutineScope {
        val local = pages.first().isLocal
        val updates = Channel<Pair<Int, Thumbnail>>(24)
        var latest: ThumbnailWindow? = null
        val wake = Channel<Unit>(Channel.CONFLATED)
        launch {
            while (true) {
                val first = updates.receive()
                withFrameNanos { }
                subscribers[first.first]?.show(first.first, first.second)
                for (i in 1..11) {
                    val (index, result) = updates.tryReceive().getOrNull() ?: break
                    subscribers[index]?.show(index, result)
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
                val offset = nav.scroll(layout)
                val paused = !nav.showing || nav.scrubbing || nav.reflow != null ||
                    (local && progress.value < 1f)
                Viewport(offset, nav.scrolling(layout), paused, nav.focusIndex)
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
                val first = layout.firstPage(view.offset)
                val last = layout.lastPage(view.offset)
                val previousWindow = lastWindow
                if (previousWindow == null || previousWindow.first != first || previousWindow.last != last ||
                    previousWindow.motion != motion || previousWindow.forward != forward ||
                    previousWindow.focus != view.focus
                ) {
                    lastWindow = ThumbnailWindow(first, last, motion, forward, view.focus)
                    latest = lastWindow
                    wake.trySend(Unit)
                }
            }
        }

        val running = mutableMapOf<Int, Job>()
        val queue = ThumbnailQueue(layout.columns, pages.size)
        var slots = 0
        for (signal in wake) {
            val next = latest
            if (next != null) {
                latest = null
                slots = concurrency(layout.columns, local, next.motion)
                queue.update(next)
                // This scan is bounded by in-flight requests (at most 16), not the viewport.
                if (running.isNotEmpty()) {
                    val iterator = running.entries.iterator()
                    while (iterator.hasNext()) {
                        val (index, job) = iterator.next()
                        if (slots == 0 || !queue.contains(index)) {
                            iterator.remove()
                            queue.retry(index)
                            job.cancel()
                        }
                    }
                }
            }
            while (running.size < slots) {
                val index = queue.poll()
                if (index < 0) break
                val sink = subscribers[index]
                if (sink?.ready(index, size) == true) continue
                val page = pages[index]
                val cached = loader.cached(page, size)
                if (cached != null && cached.size >= size) {
                    sink?.show(index, cached)
                    continue
                }
                val job = launch(start = CoroutineStart.LAZY) {
                    try {
                        loader.load(page, size) { updates.send(index to it) }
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
        val offset: Long, val moving: Boolean, val paused: Boolean, val focus: Int,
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
