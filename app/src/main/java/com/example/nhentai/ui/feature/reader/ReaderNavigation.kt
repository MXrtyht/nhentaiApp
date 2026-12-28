package com.example.nhentai.ui.feature.reader

import kotlin.math.roundToInt

/** Indexes are zero based throughout. Page labels are converted only at the UI boundary. */
internal fun pageAt(fraction: Float, count: Int): Int =
    (fraction.coerceIn(0f, 1f) * (count - 1).coerceAtLeast(0)).roundToInt()

internal data class GridPosition(val first: Int, val offset: Int)

/** Equal-height rows let us jump directly without measuring intervening thumbnails. */
internal data class GridGeometry(val count: Int, val columns: Int, val rowPx: Int, val viewportPx: Int) {
    private val rows = (count + columns - 1) / columns
    val maxScroll = (rows.toLong() * rowPx - viewportPx).coerceAtLeast(0L)

    fun scroll(first: Int, offset: Int) =
        ((first / columns).toLong() * rowPx + offset).coerceIn(0L, maxScroll)

    fun fraction(first: Int, offset: Int): Float =
        if (maxScroll == 0L) 0f else scroll(first, offset).toFloat() / maxScroll

    fun position(pixels: Long): GridPosition {
        val top = pixels.coerceIn(0L, maxScroll)
        return GridPosition((top / rowPx).toInt() * columns, (top % rowPx).toInt())
    }

    fun anchored(index: Int, focusY: Float): GridPosition =
        position((index / columns).toLong() * rowPx + (rowPx / 2f - focusY).roundToInt())
}

/** Zoom in moves toward the full-page reader (0), zoom out toward denser grids. */
internal fun nextColumns(levels: List<Int>, current: Int, zoomIn: Boolean): Int {
    if (zoomIn) return levels.lastOrNull { it < current } ?: 0
    return levels.firstOrNull { it > current } ?: current
}
