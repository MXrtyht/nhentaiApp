package com.example.nhentai.ui.feature.reader

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.ui.geometry.Offset
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class OverviewStateTest {
    private val list = mockk<LazyListState>(relaxed = true)
    private val grid = mockk<LazyGridState>(relaxed = true)
    private val nav = OverviewState(list, grid).apply {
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
        every { grid.layoutInfo.visibleItemsInfo } returns emptyList()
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
        every { grid.layoutInfo.visibleItemsInfo } returns emptyList()
        nav.scale = 2f
        nav.pan = Offset(10f, -20f)
        nav.setLevel(4, 125, Offset(350f, 700f))
        nav.jump(699)
        assertFalse(nav.showing)
        assertEquals(1f, nav.scale)
        assertEquals(Offset.Zero, nav.pan)
        verify(exactly = 1) { list.requestScrollToItem(699, 0) }
    }
}
