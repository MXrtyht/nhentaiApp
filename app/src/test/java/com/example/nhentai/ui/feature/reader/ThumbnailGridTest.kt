package com.example.nhentai.ui.feature.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThumbnailGridTest {
    @Test fun networkSlotsScaleWithDensityAndPauseDuringScrubbing() {
        assertEquals(listOf(6, 10, 10, 16), listOf(4, 5, 8, 16).map { concurrency(it, false, Movement.Idle) })
        for (local in listOf(false, true)) assertEquals(0, concurrency(16, local, Movement.Paused))
        assertEquals(2, concurrency(16, false, Movement.Fast))
        assertEquals(0, concurrency(16, true, Movement.Fast))
        assertEquals(1, concurrency(16, true, Movement.Slow))
        assertEquals(2, concurrency(16, true, Movement.Idle))
    }

    @Test fun focusThenCenterAndOnlyOneRowOfSpeculation() {
        val view = ThumbnailWindow(120, 159, Movement.Idle, true, 124)
        val order = view.priority(8, 900)
        assertEquals(listOf(124, 139, 140, 138), order.take(4))
        assertEquals((120..159).toSet(), order.take(40).toSet())
        assertEquals((160..167).toList(), order.drop(40))
        assertEquals((119 downTo 112).toList(), view.copy(forward = false).priority(8, 900).drop(40))
        assertEquals(120, view.copy(focus = 0, motion = Movement.Slow, forward = false).priority(8, 900).first())
        assertEquals(159, view.copy(focus = 0, motion = Movement.Slow).priority(8, 900).first())
    }

    @Test fun neverQueuesInvalidOrDuplicateCellsAtEitherEdge() {
        for (n in listOf(1, 4, 901, 20_000)) {
            for (forward in listOf(false, true)) {
                for (first in listOf(0, (n - 368).coerceAtLeast(0))) {
                    val last = minOf(n - 1, first + 367)
                    val q = ThumbnailWindow(first, last, Movement.Idle, forward, 0).priority(16, n)
                    assertTrue(q.all { it in 0 until n })
                    assertEquals(q.size, q.distinct().size)
                    assertEquals((first..last).toSet(), q.take(last - first + 1).toSet())
                }
            }
        }
    }

    @Test fun tiersAreSharedAcrossLayouts() {
        assertEquals(128, thumbnailSize(67))
        assertEquals(128, thumbnailSize(128))
        assertEquals(320, thumbnailSize(216))
        assertEquals(320, thumbnailSize(270))
    }
}
