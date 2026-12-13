package com.example.nhentai.ui.navigation.shared

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class RevealShapeTest {

    private val density = Density(density = 2f, fontScale = 1f)
    private val viewport = Size(width = 1080f, height = 2400f)

    @Test
    fun `CircularRevealShape changes equality across progress frames and expands outline radius`() {
        val origin = Rect(left = 880f, top = 2160f, right = 1024f, bottom = 2304f)
        val frame0 = CircularRevealShape(origin = origin, progress = 0f)
        val frameMid = CircularRevealShape(origin = origin, progress = 0.5f)
        val frameEnd = CircularRevealShape(origin = origin, progress = 1f)

        // Compose's ReusableGraphicsLayerScope skips createOutline when shape == previousShape.
        assertNotEquals(frame0, frameMid)
        assertNotEquals(frameMid, frameEnd)
        assertEquals(frameMid, CircularRevealShape(origin = origin, progress = 0.5f))

        val outline0 = frame0.createOutline(viewport, LayoutDirection.Ltr, density) as Outline.Rounded
        val outlineMid = frameMid.createOutline(viewport, LayoutDirection.Ltr, density) as Outline.Rounded
        val outlineEnd = frameEnd.createOutline(viewport, LayoutDirection.Ltr, density)

        val expectedStartRadius = minOf(origin.width, origin.height) / 2f
        val expectedEndRadius = hypot(origin.center.x, origin.center.y)
        val expectedMidRadius = expectedStartRadius + (expectedEndRadius - expectedStartRadius) * 0.5f

        assertEquals(expectedStartRadius, outline0.roundRect.topLeftCornerRadius.x, 0.01f)
        assertEquals(expectedMidRadius, outlineMid.roundRect.topLeftCornerRadius.x, 0.01f)
        assertTrue(outlineMid.roundRect.width > outline0.roundRect.width)
        assertTrue(outlineEnd is Outline.Rectangle)
    }

    @Test
    fun `InterpolatedRoundedShape changes equality across frames and interpolates corner radius`() {
        val frameStart = InterpolatedRoundedShape(startCorner = 12.dp, endCorner = 0.dp, progress = 0f)
        val frameMid = InterpolatedRoundedShape(startCorner = 12.dp, endCorner = 0.dp, progress = 0.5f)
        val frameEnd = InterpolatedRoundedShape(startCorner = 12.dp, endCorner = 0.dp, progress = 1f)

        assertNotEquals(frameStart, frameMid)
        assertNotEquals(frameMid, frameEnd)

        val cardSize = Size(width = 300f, height = 420f)
        val outlineStart = frameStart.createOutline(cardSize, LayoutDirection.Ltr, density) as Outline.Rounded
        val outlineMid = frameMid.createOutline(cardSize, LayoutDirection.Ltr, density) as Outline.Rounded
        val outlineEnd = frameEnd.createOutline(cardSize, LayoutDirection.Ltr, density)

        // With density = 2f: 12.dp -> 24px, 6.dp -> 12px, 0.dp -> 0px (Rectangle)
        assertEquals(24f, outlineStart.roundRect.topLeftCornerRadius.x, 0.01f)
        assertEquals(12f, outlineMid.roundRect.topLeftCornerRadius.x, 0.01f)
        assertTrue(outlineEnd is Outline.Rectangle)
    }
}
