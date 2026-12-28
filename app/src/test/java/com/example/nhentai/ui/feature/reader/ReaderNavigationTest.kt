package com.example.nhentai.ui.feature.reader

import com.example.nhentai.data.preferences.OverviewColumns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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

    @Test fun onePinchCommitsOnlyOneStepEvenIfItReverses() {
        val levels = OverviewColumns.defaults
        for ((from, to) in (listOf(0) + levels).zipWithNext()) {
            val inward = PinchStep(levels)
            assertEquals(to, inward.update(from, .25f))
            assertTrue(inward.locked)
            assertNull(inward.update(to, .4f))
            assertNull(inward.update(to, 4f))
            val outward = PinchStep(levels)
            assertEquals(from, outward.update(to, 4f))
            assertNull(outward.update(from, 4f))
            assertNull(outward.update(from, .25f))
        }
    }

    @Test fun noShrinkOrReboundAtTheLastConfiguredLevel() {
        for (levels in listOf(OverviewColumns.defaults, listOf(3, 6), listOf(7))) {
            val pinch = PinchStep(levels)
            repeat(30) {
                assertNull(pinch.update(levels.last(), .95f))
                assertEquals(1f, pinch.stretch, 0f)
            }
        }
    }

    @Test fun liftingOneFingerEndsThePinchEvenBeforeThreshold() {
        val pinch = PinchStep(OverviewColumns.defaults)
        assertNull(pinch.update(5, .85f))
        assertEquals(.94f, pinch.stretch, 0f)
        pinch.finish()
        assertNull(pinch.update(5, .8f))
        assertEquals(8, PinchStep(OverviewColumns.defaults).update(5, .75f))
    }

    @Test fun onlyExcessPinchAfterDetailZoomAccumulates() {
        val pinch = PinchStep(OverviewColumns.defaults)
        assertNull(pinch.update(0, 1.5f, readerZoomed = true))
        assertEquals(1f, pinch.stretch, 0f)
        assertNull(pinch.update(0, .9f))
        assertNull(pinch.update(0, .9f))
        assertEquals(4, pinch.update(0, .9f))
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

    @Test fun denseHitTestingWorksAcrossWidthsAndPartialRows() {
        for (columns in 9..16) for (rtl in listOf(true, false)) {
            val geometry = GridGeometry(901, columns, 97, 1601, 1073, rtl)
            assertTrue(geometry.dense)
            for (index in 0..900) {
                val row = index / columns
                val x = geometry.centerX(index)
                assertEquals(index, geometry.pageAtX(row, x))
                val scroll = geometry.scroll(index, 0)
                assertEquals(index, geometry.nearestPage(x, geometry.centerY(index, scroll), scroll))
            }
            assertNull(geometry.pageAtX(0, 1073f))
            assertNull(geometry.pageAtX(geometry.rows, 0f))
            if (901 % columns != 0) {
                val emptyX = geometry.centerX(901)
                assertNull(geometry.pageAtX(geometry.rows - 1, emptyX))
                assertEquals(900, geometry.pageAtX(geometry.rows - 1, emptyX, nearest = true))
            }
        }
    }

    @Test fun visiblePageRangeExcludesRowsExactlyOutsideTheViewport() {
        val geometry = GridGeometry(901, 16, 96, 96 * 23, 1080)
        assertEquals(0, geometry.firstPage(0))
        assertEquals(367, geometry.lastPage(0))
        assertEquals(383, geometry.lastPage(1))
        assertEquals(16, geometry.firstPage(96))
        assertEquals(383, geometry.lastPage(96))
        assertEquals(900, geometry.lastPage(geometry.maxScroll))
        assertEquals(4, GridGeometry(5, 16, 96, 2000).lastPage(0))
        assertTrue(!GridGeometry(901, 8, 100, 2000).dense)
    }
}
