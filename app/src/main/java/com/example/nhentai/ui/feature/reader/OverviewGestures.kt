package com.example.nhentai.ui.feature.reader

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntSize
import kotlin.math.abs

/** Only the two layouts and their scroll offsets are needed during a zoom. */
internal class GridReflow(
    val previous: GridGeometry,
    val oldScroll: Long,
    val newScroll: Long,
    val scale: Float,
    val pivot: Offset,
) {
    private val first = previous.firstPage(oldScroll)
    private val last = previous.lastPage(oldScroll)
    fun wasVisible(index: Int) = index in first..last

    fun origin(index: Int): Offset {
        val before = Offset(previous.centerX(index), previous.centerY(index, oldScroll))
        return pivot + (before - pivot) * scale
    }
}

internal class OverviewState(
    val list: LazyListState,
    val grid: LazyGridState,
    val denseRows: LazyListState,
) {
    var columns by mutableIntStateOf(0)
        private set
    val showing get() = columns > 0
    var lastColumns by mutableIntStateOf(4)
        private set
    var reflow by mutableStateOf<GridReflow?>(null)
        private set
    var focusIndex by mutableIntStateOf(0)
        private set
    var focus by mutableStateOf(Offset.Zero)
        private set
    var scale by mutableFloatStateOf(1f)
    var pan by mutableStateOf(Offset.Zero)
    var stretch by mutableFloatStateOf(1f)
    var entryScale by mutableFloatStateOf(1f)
        private set
    var exitScale by mutableFloatStateOf(1f)
        private set
    var pinching by mutableStateOf(false)
    var scrubbing by mutableStateOf(false)
    var viewport = IntSize.Zero
    var gridOrigin = Offset.Zero
    var geometry: ((Int) -> GridGeometry)? = null

    fun beginPinch(point: Offset) {
        focus = point
    }

    fun pivot(): TransformOrigin = TransformOrigin(
        (focus.x / viewport.width.coerceAtLeast(1)).coerceIn(0f, 1f),
        (focus.y / viewport.height.coerceAtLeast(1)).coerceIn(0f, 1f),
    )

    fun pageNear(point: Offset): Int {
        if (!showing) {
            return list.layoutInfo.visibleItemsInfo.minByOrNull {
                abs(point.y - (it.offset + it.size * .5f)) - it.size * .5f
            }?.index ?: list.firstVisibleItemIndex
        }
        val local = point - gridOrigin
        val layout = geometry?.invoke(lastColumns) ?: return focusIndex
        return layout.nearestPage(local.x, local.y, scroll(layout))
    }

    fun scroll(layout: GridGeometry): Long = if (layout.dense) {
        layout.scroll(layout.rowStart(denseRows.firstVisibleItemIndex), denseRows.firstVisibleItemScrollOffset)
    } else {
        layout.scroll(grid.firstVisibleItemIndex, grid.firstVisibleItemScrollOffset)
    }

    fun scrolling(layout: GridGeometry) =
        if (layout.dense) denseRows.isScrollInProgress else grid.isScrollInProgress

    fun seek(layout: GridGeometry, pos: GridPosition) {
        if (layout.dense) denseRows.requestScrollToItem(pos.first / layout.columns, pos.offset)
        else grid.requestScrollToItem(pos.first, pos.offset)
    }

    fun tileCenter(index: Int): Offset? {
        val layout = geometry?.invoke(lastColumns) ?: return null
        val top = scroll(layout)
        if (index !in layout.firstPage(top)..layout.lastPage(top)) return null
        return gridOrigin + Offset(layout.centerX(index), layout.centerY(index, top))
    }

    fun setLevel(level: Int, page: Int, point: Offset) {
        focus = point
        focusIndex = page
        val geometry = geometry ?: return
        val layout = geometry(level)
        val pos = layout.anchored(page, point.y - gridOrigin.y)
        if (!showing) {
            entryScale = stretch
            exitScale = 1f
        }
        reflow = if (showing) {
            val previous = geometry(lastColumns)
            GridReflow(previous, scroll(previous), layout.scroll(pos.first, pos.offset), stretch, point - gridOrigin)
        } else null
        lastColumns = level
        columns = level
        seek(layout, pos)
    }

    fun finishReflow() {
        reflow = null
    }

    fun jump(index: Int) {
        scale = 1f
        pan = Offset.Zero
        if (showing) {
            focusIndex = index
            tileCenter(index)?.let { focus = it }
        }
        list.requestScrollToItem(index)
        dismiss()
    }

    // The list stays mounted beneath the grid. Back needs no seek or progress update.
    fun dismiss() {
        entryScale = 1f
        exitScale = stretch
        columns = 0
        reflow = null
        stretch = 1f
        scrubbing = false
    }
}

/** One stable recognizer owns a pinch across both layouts, until all fingers lift. */
internal fun Modifier.readerGestures(nav: OverviewState, levels: List<Int>) = pointerInput(nav, levels) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        var captured = false
        var anchor = -1
        var anchorPoint = Offset.Zero
        val step = PinchStep(levels)
        var pendingPan = Offset.Zero
        var panning = false
        try {
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val fingers = event.changes.count { it.pressed }
                if (captured && fingers < 2) step.finish()
                if (step.locked) {
                    event.changes.forEach { it.consume() }
                    continue
                }
                if (fingers >= 2 && !nav.scrubbing) {
                    captured = true
                    nav.pinching = true
                }
                if (!captured && (nav.showing || nav.scale <= 1f)) continue
                if (captured && anchor < 0) {
                    // calculateCentroid excludes newly pressed pointers on the down event.
                    // For choosing the page we need both fingers, including the new one.
                    val pressed = event.changes.filter { it.pressed }
                    anchorPoint = (pressed[0].position + pressed[1].position) * .5f
                    nav.beginPinch(anchorPoint)
                    anchor = nav.pageNear(anchorPoint)
                }
                val centroid = event.calculateCentroid()
                if (centroid == Offset.Unspecified) continue
                val zoom = if (captured) event.calculateZoom() else 1f
                var gridZoom = zoom
                if (!nav.showing) {
                    pendingPan += event.calculatePan()
                    if (!captured && !panning && pendingPan.getDistance() < viewConfiguration.touchSlop) continue
                    panning = true
                    val old = nav.scale
                    val raw = old * zoom
                    val next = raw.coerceIn(1f, 3f)
                    val center = Offset(size.width / 2f, size.height / 2f)
                    val ratio = next / old
                    val pan = nav.pan * ratio + pendingPan + (centroid - center) * (1 - ratio)
                    val slack = center * (next - 1)
                    nav.pan = Offset(pan.x.coerceIn(-slack.x, slack.x), pan.y.coerceIn(-slack.y, slack.y))
                    nav.scale = next
                    gridZoom = raw
                }
                if (captured) {
                    val target = step.update(nav.columns, gridZoom, !nav.showing && nav.scale > 1f)
                    nav.stretch = step.stretch
                    if (target != null) {
                        if (target == 0) nav.jump(anchor) else nav.setLevel(target, anchor, anchorPoint)
                        nav.stretch = 1f
                        nav.pinching = false
                    }
                }
                pendingPan = Offset.Zero
                event.changes.forEach { it.consume() }
            } while (event.changes.any { it.pressed })
        } finally {
            nav.pinching = false
            nav.stretch = 1f
        }
    }
}
