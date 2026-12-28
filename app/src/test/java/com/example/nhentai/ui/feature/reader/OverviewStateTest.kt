package com.example.nhentai.ui.feature.reader

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.ui.geometry.Offset
import io.mockk.every
import org.junit.Assert.assertTrue
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class OverviewStateTest {
    private val list = mockk<LazyListState>(relaxed = true)
    private val grid = mockk<LazyGridState>(relaxed = true)
    private val rows = mockk<LazyListState>(relaxed = true)
    private val nav = OverviewState(list, grid, rows).apply {
        geometry = { columns -> GridGeometry(901, columns, 1200 / columns, 1920) }
    }

    @Test fun browsingAndBackingOutNeverSeekTheReadingList() {
        nav.scale = 2f
        nav.pan = Offset(10f, -20f)
        nav.setLevel(4, 125, Offset(350f, 700f))
        nav.dismiss()
        assertFalse(nav.showing)
        assertEquals(2f, nav.scale)
        assertEquals(Offset(10f, -20f), nav.pan)
        verify(exactly = 0) { list.requestScrollToItem(any(), any()) }
        verify(exactly = 1) { grid.requestScrollToItem(any(), any()) }
    }

    @Test fun transitionsStartAtTheLastPinchScaleInsteadOfSnappingBack() {
        val focus = Offset(350f, 700f)
        nav.stretch = .94f
        nav.setLevel(4, 125, focus)
        assertEquals(.94f, nav.entryScale, 0f)
        nav.setLevel(5, 125, focus)
        assertEquals(.94f, requireNotNull(nav.reflow).scale, 0f)
        nav.stretch = 1.06f
        nav.setLevel(4, 125, focus)
        assertEquals(1.06f, requireNotNull(nav.reflow).scale, 0f)
        nav.jump(125)
        assertEquals(1.06f, nav.exitScale, 0f)
        assertEquals(1f, nav.stretch, 0f)
        assertEquals(1f, nav.entryScale, 0f)
    }

    @Test fun selectingAPageExitsAndResetsDetailZoom() {
        nav.scale = 2f
        nav.pan = Offset(10f, -20f)
        nav.setLevel(4, 125, Offset(350f, 700f))
        nav.jump(699)
        assertFalse(nav.showing)
        assertEquals(1f, nav.scale)
        assertEquals(Offset.Zero, nav.pan)
        verify(exactly = 1) { list.requestScrollToItem(699, 0) }
    }

    @Test fun denseSeekConvertsPageToRowAndJumpConvertsBack() {
        nav.geometry = { columns -> GridGeometry(901, columns, 96, 384, 1080) }
        nav.setLevel(16, 899, Offset(100f, 300f))
        verify { rows.requestScrollToItem(53, 0) }
        every { rows.firstVisibleItemIndex } returns 53
        every { rows.firstVisibleItemScrollOffset } returns 0
        val point = Offset(303.75f, 336f)
        assertEquals(900, nav.pageNear(point))
        assertEquals(point, nav.tileCenter(900))
        nav.jump(900)
        verify { list.requestScrollToItem(900, 0) }
        assertEquals(point, nav.focus)
        assertFalse(nav.showing)
    }

    @Test fun crossingTheRendererBoundaryPreservesTheFocusedPage() {
        nav.geometry = { columns -> GridGeometry(901, columns, 1600 / columns, 1200, 1080) }
        val point = Offset(270f, 550f)
        nav.setLevel(8, 338, point)
        every { grid.firstVisibleItemIndex } returns 320
        every { grid.firstVisibleItemScrollOffset } returns 0
        nav.setLevel(16, 338, point)
        val reflow = requireNotNull(nav.reflow)
        assertTrue(reflow.wasVisible(338))
        assertEquals(Offset(337.5f, 500f), reflow.origin(338))
        verify { rows.requestScrollToItem(16, 0) }
        every { rows.firstVisibleItemIndex } returns 16
        every { rows.firstVisibleItemScrollOffset } returns 0
        assertEquals(338, nav.pageNear(requireNotNull(nav.tileCenter(338))))
        nav.setLevel(8, 338, point)
        assertTrue(requireNotNull(nav.reflow).wasVisible(338))
        verify(exactly = 2) { grid.requestScrollToItem(312, 150) }
        verify(exactly = 0) { list.requestScrollToItem(any(), any()) }
    }
}
