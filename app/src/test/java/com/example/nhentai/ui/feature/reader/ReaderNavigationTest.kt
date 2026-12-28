package com.example.nhentai.ui.feature.reader

import com.example.nhentai.data.preferences.OverviewColumns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderNavigationTest {
    @Test fun defaultsAndCustomLevelsAreOrderedAndUnique() {
        assertEquals(listOf(4, 5, 8, 16), OverviewColumns.defaults)
        assertEquals(OverviewColumns.defaults, OverviewColumns.normalize(listOf(-1, 0, 1, 32)))
        assertEquals(listOf(2, 6, 9, 16), OverviewColumns.normalize(listOf(9, 6, 2, 6, 16)))
    }

    @Test fun pinchStepsThroughExactlyTheConfiguredLevels() {
        for (levels in listOf(OverviewColumns.defaults, listOf(2, 3, 10), listOf(7))) {
            var columns = 0
            for (next in levels) {
                columns = nextColumns(levels, columns, zoomIn = false)
                assertEquals(next, columns)
            }
            assertEquals(columns, nextColumns(levels, columns, zoomIn = false))
            for (next in levels.dropLast(1).reversed() + 0) {
                columns = nextColumns(levels, columns, zoomIn = true)
                assertEquals(next, columns)
            }
        }
    }

    @Test fun sliderReachesBothEndsAndClampsOvershoot() {
        assertEquals(0, pageAt(-.1f, 901))
        assertEquals(450, pageAt(.5f, 901))
        assertEquals(900, pageAt(1f, 901))
        assertEquals(900, pageAt(12f, 901))
        assertEquals(0, pageAt(.8f, 1))
    }

    @Test fun changingColumnsKeepsTheAnchorRowUnderTheFingers() {
        for (columns in 2..16) {
            val grid = GridGeometry(901, columns, 1500 / columns, 1800)
            val anchor = 386
            val pos = grid.anchored(anchor, 745f)
            val center = (anchor / columns + .5f) * grid.rowPx - grid.scroll(pos.first, pos.offset)
            assertEquals(745f, center, .51f)
        }
    }

    @Test fun scrollbarCanReachPartialFinalRowWithoutOverscrolling() {
        for (count in listOf(1, 3, 4, 5, 899, 900, 901, 20_000)) {
            for (columns in 2..16) {
                val grid = GridGeometry(count, columns, 1530 / columns, 1920)
                assertEquals(GridPosition(0, 0), grid.anchored(0, 1500f))
                assertEquals(GridPosition(0, 0), grid.position(-7L))
                val last = grid.position(Long.MAX_VALUE)
                assertTrue(last.first in 0 until count)
                assertEquals(grid.maxScroll, grid.scroll(last.first, last.offset))
                val end = if (grid.maxScroll > 0) 1f else 0f
                assertEquals(end, grid.fraction(last.first, last.offset), 0f)
                assertTrue(((count - 1) / columns + 1L) * grid.rowPx <= grid.maxScroll + grid.viewportPx)
            }
        }
    }
}
