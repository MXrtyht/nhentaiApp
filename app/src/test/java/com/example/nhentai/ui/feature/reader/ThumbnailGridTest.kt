package com.example.nhentai.ui.feature.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThumbnailGridTest {
    private fun ThumbnailQueue.drain() = generateSequence { poll().takeIf { it >= 0 } }.toList()

    private fun ThumbnailWindow.priority(columns: Int, count: Int) =
        ThumbnailQueue(columns, count).also { it.update(this) }.drain()

    @Test fun oneRowScrollOnlyIntroducesSixteenNewRequests() {
        val queue = ThumbnailQueue(16, 901)
        val start = ThumbnailWindow(0, 367, Movement.Slow, true, 142)
        queue.update(start)
        assertEquals(368, queue.drain().size)
        queue.update(start.copy(first = 16, last = 383))
        assertEquals((383 downTo 368).toList(), queue.drain())
        queue.update(start.copy(first = 16, last = 383, forward = false))
        assertEquals(-1, queue.poll())
        queue.update(start.copy(forward = false))
        assertEquals((0..15).toList(), queue.drain())
    }

    @Test fun partialWorkSurvivesOverlapAndCancelledWorkCanRetry() {
        val q = ThumbnailQueue(16, 901)
        val initial = ThumbnailWindow(0, 367, Movement.Slow, true, 52)
        q.update(initial)
        assertEquals(52, q.poll())
        assertEquals(367, q.poll())
        q.update(initial.copy(first = 16, last = 383, motion = Movement.Paused))
        q.retry(367)
        q.retry(5)
        assertEquals(-1, q.poll())
        q.update(initial.copy(first = 16, last = 383, forward = false))
        assertEquals((16..383).filter { it != 52 }, q.drain())
        q.update(ThumbnailWindow(896, 900, Movement.Idle, true, 900))
        assertEquals(listOf(900, 898, 899, 897, 896), q.drain())
    }

    @Test fun rangeChangesDoNotLoseOrDuplicatePendingWork() {
        val random = kotlin.random.Random(123)
        val queue = ThumbnailQueue(16, 901)
        val completed = mutableSetOf<Int>()
        repeat(1200) {
            val first = random.nextInt(57) * 16
            val last = minOf(first + random.nextInt(1, 25) * 16 - 1, 900)
            val motion = Movement.entries.random(random)
            val forward = random.nextBoolean()
            val window = ThumbnailWindow(first, last, motion, forward, random.nextInt(901))
            val extra = if (motion == Movement.Idle) 16 else 0
            val wanted = if (forward) first..minOf(last + extra, 900) else maxOf(0, first - extra)..last
            completed.retainAll(wanted.toSet())
            queue.update(window)
            if (motion == Movement.Paused) assertEquals(-1, queue.poll())
            else {
                for (i in 0..random.nextInt(500)) {
                    val next = queue.poll()
                    if (next < 0) {
                        assertEquals(wanted.count(), completed.size)
                        break
                    }
                    assertTrue(next in wanted)
                    assertTrue(completed.add(next))
                }
            }
        }
    }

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
