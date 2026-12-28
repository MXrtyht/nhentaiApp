package com.example.nhentai.ui.feature.reader

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.Canvas as RowCanvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidColorFilter
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import coil3.BitmapImage
import coil3.Image
import com.example.nhentai.R

/** One draw invalidation per changed row. No per-page layout, image painter or effect. */
private class RowImages(val first: Int, count: Int) : ThumbnailSink {
    val images = arrayOfNulls<Thumbnail>(count)
    var revision by mutableIntStateOf(0)
        private set

    override fun ready(index: Int, size: Int) = (images[index - first]?.size ?: 0) >= size

    override fun show(index: Int, image: Thumbnail) {
        if (ready(index, image.size)) return
        images[index - first] = image
        revision++
    }
}

@Composable
internal fun DenseOverview(
    state: ReaderUiState,
    nav: OverviewState,
    layout: GridGeometry,
    cells: ThumbnailGrid,
    reflow: GridReflow?,
    morph: State<Float>,
    modifier: Modifier,
) {
    val density = LocalDensity.current
    val height = with(density) { layout.rowPx.toDp() }
    val accent = MaterialTheme.colorScheme.primary.toArgb()
    val onAccent = MaterialTheme.colorScheme.onPrimary.toArgb()
    val accessible = accessibilityEnabled()
    val renderer = remember(layout, density, accent, onAccent, state.dimEnabled) {
        RowRenderer(layout, density.density, accent, onAccent, state.dimEnabled)
    }
    LazyColumn(state = nav.denseRows, modifier = modifier) {
        items(layout.rows) { row ->
            val first = layout.rowStart(row)
            val last = layout.rowEnd(row)
            val data = remember(cells, first, last) { RowImages(first, last - first + 1) }
            val labels = remember(state.pages, first, last) {
                Array(last - first + 1) { state.pages[first + it].number.toString() }
            }
            DisposableEffect(cells, data) {
                for (index in first..last) cells.attach(index, data)
                onDispose { for (index in first..last) cells.detach(index, data) }
            }
            Box(
                Modifier.fillMaxWidth().height(height).pointerInput(row, layout, nav) {
                    detectTapGestures { point ->
                        layout.pageAtX(row, point.x)?.let { nav.jump(it) }
                    }
                },
            ) {
                RowCanvas(Modifier.fillMaxSize()) {
                    // Reading state in draw keeps incoming thumbnails out of composition and measure.
                    data.revision
                    renderer.draw(
                        drawContext.canvas.nativeCanvas, data, labels, state.currentIndex, reflow,
                        if (reflow == null) 1f else morph.value,
                    )
                }
                if (accessible) PageSemantics(state, first, last, layout.columns, nav)
            }
        }
    }
}

/** Provide individual focus targets only when accessibility services are active. */
@Composable
private fun accessibilityEnabled(): Boolean {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(AccessibilityManager::class.java) }
    var enabled by remember(manager) { mutableStateOf(manager?.isEnabled == true) }
    DisposableEffect(manager) {
        val listener = AccessibilityManager.AccessibilityStateChangeListener { enabled = it }
        manager?.addAccessibilityStateChangeListener(listener)
        onDispose { manager?.removeAccessibilityStateChangeListener(listener) }
    }
    return enabled
}

@Composable
private fun PageSemantics(state: ReaderUiState, first: Int, last: Int, columns: Int, nav: OverviewState) {
    Row(Modifier.fillMaxSize()) {
        for (index in first..last) {
            val label = stringResource(R.string.reader_cd_page_number, state.pages[index].number)
            Spacer(
                Modifier.weight(1f).fillMaxHeight().semantics {
                    contentDescription = label
                    selected = index == state.currentIndex
                    onClick { nav.jump(index); true }
                },
            )
        }
        val empty = columns - (last - first + 1)
        if (empty > 0) Spacer(Modifier.weight(empty.toFloat()))
    }
}

/** Reuse drawing objects across rows without copying or retaining any page bitmap. */
private class RowRenderer(
    private val layout: GridGeometry,
    private val dp: Float,
    private val accent: Int,
    private val onAccent: Int,
    private val dim: Boolean,
) {
    private val imagePaint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        if (dim) colorFilter = DimColorFilter.asAndroidColorFilter()
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val border = Paint().apply {
        style = Paint.Style.STROKE
        strokeWidth = 2 * dp
        color = accent
    }
    private val texts = Array(5) { i ->
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = minOf(8 * dp, (layout.cellWidth - 2f) / ((i + 1) * .65f)).coerceAtLeast(4f)
        }
    }
    private val dst = RectF()
    private val halfWidth = ((layout.cellWidth - dp) * .5f).coerceAtLeast(.5f)
    private val halfHeight = ((layout.rowPx - dp) * .5f).coerceAtLeast(.5f)

    fun draw(
        canvas: Canvas,
        data: RowImages,
        labels: Array<String>,
        current: Int,
        reflow: GridReflow?,
        progress: Float,
    ) {
        val y = layout.rowPx * .5f
        for (column in labels.indices) {
            val index = data.first + column
            val x = layout.centerX(index)
            val image = data.images[column]?.image
            if (reflow == null) {
                tile(canvas, image, x, y, labels[column], index == current)
            } else {
                val saved = canvas.save()
                val t = 1f - progress
                if (reflow.wasVisible(index)) {
                    val start = reflow.origin(index)
                    canvas.translate((start.x - x) * t, (start.y - layout.centerY(index, reflow.newScroll)) * t)
                    val scale = 1f + (reflow.previous.cellWidth * reflow.scale / layout.cellWidth - 1f) * t
                    canvas.scale(scale, scale, x, y)
                } else {
                    canvas.scale(progress, progress, x, y)
                }
                tile(canvas, image, x, y, labels[column], index == current)
                canvas.restoreToCount(saved)
            }
        }
    }

    private fun tile(canvas: Canvas, image: Image?, x: Float, y: Float, digits: String, current: Boolean) {
        val bottom = y + halfHeight
        fill.color = 0xFF232328.toInt()
        canvas.drawRect(x - halfWidth, y - halfHeight, x + halfWidth, bottom, fill)
        if (image != null && image.width > 0 && image.height > 0) {
            val factor = minOf(halfWidth / image.width, halfHeight / image.height)
            val w = image.width * factor
            val h = image.height * factor
            dst.set(x - w, y - h, x + w, y + h)
            if (image is BitmapImage) {
                canvas.drawBitmap(image.bitmap, null, dst, imagePaint)
            } else {
                val saved = canvas.save()
                canvas.translate(dst.left, dst.top)
                canvas.scale(factor * 2, factor * 2)
                image.draw(canvas)
                canvas.restoreToCount(saved)
                if (dim) {
                    fill.color = 0x73000000
                    canvas.drawRect(dst, fill)
                }
            }
        }
        if (current) {
            val inset = border.strokeWidth * .5f
            canvas.drawRect(x - halfWidth + inset, y - halfHeight + inset, x + halfWidth - inset, bottom - inset, border)
        }
        val text = texts[(digits.length - 1).coerceAtMost(texts.lastIndex)]
        val pad = text.measureText(digits) * .5f + dp
        val h = text.descent() - text.ascent() + dp
        fill.color = if (current) accent else 0xC5000000.toInt()
        canvas.drawRoundRect(x - pad, bottom - h, x + pad, bottom, h * .5f, h * .5f, fill)
        text.color = if (current) onAccent else -1
        canvas.drawText(digits, x, bottom - text.descent() - .5f * dp, text)
    }
}
