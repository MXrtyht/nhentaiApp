package com.example.nhentai.ui.feature.reader

import kotlin.math.roundToInt

/** Indexes are zero based throughout. Page labels are converted only at the UI boundary. */
internal fun pageAt(fraction: Float, count: Int): Int =
    (fraction.coerceIn(0f, 1f) * (count - 1).coerceAtLeast(0)).roundToInt()

internal data class GridPosition(val first: Int, val offset: Int)

/** Equal-height rows let us jump directly without measuring intervening thumbnails. */
internal data class GridGeometry(
    val count: Int,
    val columns: Int,
    val rowPx: Int,
    val viewportPx: Int,
    val widthPx: Int = columns * rowPx,
    val rtl: Boolean = false,
) {
    val dense get() = columns >= 9
    val cellWidth = widthPx.toFloat() / columns
    val rows = (count + columns - 1) / columns
    val maxScroll = (rows.toLong() * rowPx - viewportPx).coerceAtLeast(0L)

    fun rowStart(row: Int) = row * columns
    fun rowEnd(row: Int) = minOf(count, rowStart(row + 1)) - 1
    fun firstPage(scroll: Long) = rowStart((scroll / rowPx).toInt())
    fun lastPage(scroll: Long) = rowEnd(((scroll + viewportPx - 1) / rowPx).toInt())

    fun centerX(index: Int): Float {
        val x = (index % columns + .5f) * cellWidth
        return if (rtl) widthPx - x else x
    }

    fun centerY(index: Int, scroll: Long) = ((index / columns).toLong() * rowPx - scroll) + rowPx * .5f

    fun pageAtX(row: Int, x: Float, nearest: Boolean = false): Int? {
        if (row !in 0 until rows || (!nearest && (x < 0 || x >= widthPx))) return null
        val col = (x / cellWidth).toInt().coerceIn(0, columns - 1)
        val index = rowStart(row) + if (rtl) columns - 1 - col else col
        return if (nearest) index.coerceAtMost(count - 1) else index.takeIf { it < count }
    }

    fun nearestPage(x: Float, y: Float, scroll: Long): Int {
        val row = ((scroll + y) / rowPx).toInt().coerceIn(0, rows - 1)
        return requireNotNull(pageAtX(row, x, nearest = true))
    }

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

/** One instance per touch sequence, from first down to last up, across both layouts. */
internal class PinchStep(private val levels: List<Int>) {
    private var ratio = 1f
    var locked = false
        private set
    var stretch = 1f
        private set

    fun finish() {
        locked = true
    }

    // In the reader, only the part of the pinch below normal page size counts.
    fun update(columns: Int, zoom: Float, readerZoomed: Boolean = false): Int? {
        if (locked || !zoom.isFinite() || zoom <= 0f) return null
        val densest = columns >= levels.last()
        ratio = when {
            readerZoomed -> 1f
            columns == 0 -> (ratio * zoom).coerceAtMost(1f)
            else -> ratio * zoom
        }
        // At the last level there is no smaller grid to preview or bounce back from.
        stretch = ratio.coerceIn(if (densest) 1f else .94f, 1.06f)
        val target = when {
            ratio <= .78f && !densest -> nextColumns(levels, columns, zoomIn = false)
            ratio >= 1.28f && columns > 0 -> nextColumns(levels, columns, zoomIn = true)
            else -> return null
        }
        finish()
        return target
    }
}
