package com.example.nhentai.ui.feature.reader

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridItemInfo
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

internal class GridReflow(
    val previous: Map<Int, LazyGridItemInfo>,
    val first: GridPosition,
    val scale: Float,
)

internal class OverviewState(val list: LazyListState, val grid: LazyGridState) {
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
        return grid.layoutInfo.visibleItemsInfo.minByOrNull {
            val dx = local.x - it.offset.x - it.size.width * .5f
            val dy = local.y - it.offset.y - it.size.height * .5f
            dx * dx + dy * dy
        }?.index ?: grid.firstVisibleItemIndex
    }

    fun setLevel(level: Int, page: Int, point: Offset) {
        focus = point
        focusIndex = page
        val pos = geometry?.invoke(level)?.anchored(page, point.y - gridOrigin.y) ?: return
        reflow = if (showing) {
            GridReflow(grid.layoutInfo.visibleItemsInfo.associateBy { it.index }, pos, stretch)
        } else null
        lastColumns = level
        columns = level
        grid.requestScrollToItem(pos.first, pos.offset)
    }

    fun finishReflow() {
        reflow = null
    }

    fun jump(index: Int) {
        scale = 1f
        pan = Offset.Zero
        if (showing) {
            focusIndex = index
            grid.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }?.let {
                focus = gridOrigin + Offset(it.offset.x + it.size.width / 2f, it.offset.y + it.size.height / 2f)
            }
        }
        list.requestScrollToItem(index)
        dismiss()
    }

    // The list stays mounted beneath the grid. Back needs no seek or progress update.
    fun dismiss() {
        columns = 0
        reflow = null
        stretch = 1f
        scrubbing = false
    }
}

/** One stable recognizer owns a pinch across both layouts, including multiple level changes. */
internal fun Modifier.readerGestures(nav: OverviewState, levels: List<Int>) = pointerInput(nav, levels) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        var captured = false
        var anchor = -1
        var anchorPoint = Offset.Zero
        var accumulated = 1f
        var pendingPan = Offset.Zero
        var panning = false
        var exited = false
        try {
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val fingers = event.changes.count { it.pressed }
                if (fingers >= 2 && !nav.scrubbing && !exited) {
                    captured = true
                    nav.pinching = true
                }
                if (exited || (captured && fingers < 2)) {
                    event.changes.forEach { it.consume() }
                    continue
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
                    if (captured) {
                        accumulated = if (next > 1f) 1f else (accumulated * raw).coerceAtMost(1f)
                        nav.stretch = accumulated.coerceIn(.8f, 1f)
                        if (accumulated <= .78f) {
                            nav.setLevel(levels.first(), anchor, anchorPoint)
                            accumulated = 1f
                            nav.stretch = 1f
                        }
                    }
                } else if (captured) {
                    accumulated = (accumulated * zoom).coerceIn(.65f, 1.5f)
                    nav.stretch = accumulated.coerceIn(.85f, 1.18f)
                    if (accumulated >= 1.28f || accumulated <= .78f) {
                        val level = nextColumns(levels, nav.columns, accumulated > 1f)
                        if (level == 0) {
                            nav.jump(anchor)
                            exited = true
                        } else if (level != nav.columns) {
                            nav.setLevel(level, anchor, anchorPoint)
                        }
                        accumulated = 1f
                        nav.stretch = 1f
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
