package com.example.nhentai.ui.feature.reader

import java.util.BitSet

internal data class ThumbnailWindow(
    val first: Int, val last: Int, val motion: Movement, val forward: Boolean, val focus: Int,
)

/**
 * Only unclaimed pages have a set bit. Overlap keeps its exact pending/in-flight/completed
 * status, even when scrolling changes direction. No per-window list, sort or hash set.
 */
internal class ThumbnailQueue(private val columns: Int, private val count: Int) {
    private val pending = BitSet(count)
    private var start = 0
    private var end = 0 // exclusive, including optional prefetch
    private var window = ThumbnailWindow(0, -1, Movement.Paused, true, -1)

    fun update(next: ThumbnailWindow) {
        val extra = if (next.motion == Movement.Idle && next.last >= next.first) columns else 0
        val left = if (next.forward) next.first else (next.first - extra).coerceAtLeast(0)
        val right = (next.last + 1 + if (next.forward) extra else 0).coerceAtMost(count)
        if (left >= end || right <= start) {
            pending.clear(start, end)
            pending.set(left, right)
        } else {
            if (left < start) pending.set(left, start)
            if (left > start) pending.clear(start, left)
            if (right > end) pending.set(end, right)
            if (right < end) pending.clear(right, end)
        }
        start = left
        end = right
        window = next
    }

    fun contains(index: Int) = index in start until end

    fun retry(index: Int) {
        if (contains(index)) pending.set(index)
    }

    /** Claim the next index. Direction and priority changes never invalidate completed work. */
    fun poll(): Int {
        val (first, last, motion, forward, focus) = window
        if (motion == Movement.Paused || pending.isEmpty) return -1
        val index = when {
            focus in first..last && pending[focus] -> focus
            motion != Movement.Idle -> if (forward) pending.previousSetBit(last) else pending.nextSetBit(first)
            else -> {
                val middle = (first + last) ushr 1
                val left = pending.previousSetBit(middle)
                val right = pending.nextSetBit(middle)
                when {
                    left < first -> right.takeIf { it >= 0 } ?: left
                    right < 0 || right > last -> left
                    right - middle <= middle - left -> right
                    else -> left
                }
            }
        }
        if (index >= 0) pending.clear(index)
        return index
    }
}
