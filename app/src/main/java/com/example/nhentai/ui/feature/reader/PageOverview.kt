package com.example.nhentai.ui.feature.reader

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.nhentai.R
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlinx.coroutines.delay

@Composable
internal fun PageOverview(state: ReaderUiState, nav: OverviewState, progress: State<Float>, thumbnails: ThumbnailLoader) {
    val insets = WindowInsets.safeDrawing
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val top = insets.getTop(density)
    val bottom = insets.getBottom(density)
    val side = maxOf(insets.getLeft(density, direction), insets.getRight(density, direction)) +
        with(density) { 5.dp.roundToPx() }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val width = (constraints.maxWidth - 2 * side).coerceAtLeast(1)
        val height = (constraints.maxHeight - top - bottom).coerceAtLeast(1)
        val count = state.pageCount
        fun geometry(columns: Int) = GridGeometry(
            count, columns, (width * 1.42f / columns).roundToInt().coerceAtLeast(1), height,
            width, direction == LayoutDirection.Rtl,
        )
        SideEffect {
            nav.gridOrigin = Offset(side.toFloat(), top.toFloat())
            nav.geometry = ::geometry
        }
        val mounted by remember { derivedStateOf { nav.showing || progress.value > 0f } }
        if (!mounted) return@BoxWithConstraints
        val columns = nav.lastColumns
        val layout = geometry(columns)
        val rowHeight = with(density) { layout.rowPx.toDp() }
        val thumbWidth = (width / columns).coerceIn(32, 768)
        val cells = rememberThumbnails(thumbnails, state.pages, thumbnailSize(thumbWidth), nav, layout, progress)
        val reflow = nav.reflow
        val morph = remember(reflow) { Animatable(0f) }
        LaunchedEffect(reflow) {
            if (reflow != null) {
                morph.animateTo(1f, tween(185))
                nav.finishReflow()
            }
        }
        var hint by remember { mutableStateOf(true) }
        LaunchedEffect(columns, nav.pinching) {
            hint = true
            if (!nav.pinching) {
                delay(850)
                hint = false
            }
        }
        Box(
            Modifier.fillMaxSize()
                .graphicsLayer { alpha = progress.value }
                .background(Color(0xFF101013))
                .padding(
                    start = with(density) { side.toDp() }, end = with(density) { side.toDp() },
                    top = with(density) { top.toDp() }, bottom = with(density) { bottom.toDp() },
                ),
        ) {
            val content = Modifier.fillMaxSize().graphicsLayer {
                transformOrigin = nav.pivot()
                val base = if (nav.showing) nav.stretch else nav.exitScale
                val zoom = base + (1f - progress.value) * (1.32f - base)
                scaleX = zoom
                scaleY = zoom
            }
            if (layout.dense) {
                DenseOverview(state, nav, layout, cells, reflow, morph.asState(), content)
            } else {
                LazyVerticalGrid(columns = GridCells.Fixed(columns), state = nav.grid, modifier = content) {
                    items(count, key = { state.pages[it].number }) { index ->
                        val page = state.pages[index]
                        val current = index == state.currentIndex
                        val shape = RoundedCornerShape(5.dp)
                        val label = stringResource(R.string.reader_cd_page_number, page.number)
                        val color = MaterialTheme.colorScheme.primary
                        val digits = page.number.toString()
                        Box(
                            Modifier
                                .then(
                                    if (reflow == null) Modifier else Modifier.graphicsLayer {
                                        val t = 1f - morph.value
                                        if (!reflow.wasVisible(index)) {
                                            alpha = 1f - t
                                        } else {
                                            val start = reflow.origin(index)
                                            translationX = (start.x - layout.centerX(index)) * t
                                            translationY = (start.y - layout.centerY(index, reflow.newScroll)) * t
                                            scaleX = 1f + (reflow.previous.cellWidth * reflow.scale / size.width - 1f) * t
                                            scaleY = scaleX
                                        }
                                    },
                                )
                                .height(rowHeight).padding(2.dp)
                                .clip(shape)
                                .background(Color(0xFF232328))
                                .then(if (current) Modifier.border(2.dp, color, shape) else Modifier)
                                .semantics {
                                    contentDescription = label
                                    selected = current
                                }
                                .clickable { nav.jump(index) },
                        ) {
                            cells.Cell(index, state.dimEnabled)
                            val font = minOf(
                                11f, (thumbWidth - 4 * density.density) / (digits.length * .65f * density.density),
                            ).coerceAtLeast(4f)
                            Text(
                                digits,
                                modifier = Modifier.align(Alignment.BottomCenter)
                                    .background(if (current) color else Color(0xC5000000), CircleShape)
                                    .padding(horizontal = 4.dp, vertical = 1.dp),
                                color = if (current) MaterialTheme.colorScheme.onPrimary else Color.White,
                                fontSize = (font / density.fontScale).sp,
                                lineHeight = ((font + 1) / density.fontScale).sp,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
            if (hint && !nav.scrubbing) {
                Text(
                    stringResource(R.string.reader_columns, columns),
                    Modifier.align(Alignment.TopCenter).padding(top = 12.dp)
                        .background(Color(0xE6000000), CircleShape).padding(horizontal = 16.dp, vertical = 7.dp),
                    style = MaterialTheme.typography.labelLarge, color = Color.White,
                )
            }
            if (layout.maxScroll > 0) {
                FastScroll(nav, layout, Modifier.align(Alignment.CenterEnd))
            }
        }
    }
}

@Composable
private fun FastScroll(nav: OverviewState, layout: GridGeometry, modifier: Modifier) {
    val scrolling = nav.scrolling(layout)
    var visible by remember { mutableStateOf(true) }
    LaunchedEffect(scrolling, nav.scrubbing) {
        visible = true
        if (!scrolling && !nav.scrubbing) {
            delay(1600)
            visible = false
        }
    }
    val opacity by animateFloatAsState(if (visible) 1f else 0f, tween(160), label = "rail")
    val thumbPx = with(LocalDensity.current) { 48.dp.roundToPx() }.coerceAtMost(layout.viewportPx)
    val travel = (layout.viewportPx - thumbPx).coerceAtLeast(1)
    fun fraction() = nav.scroll(layout).toFloat() / layout.maxScroll
    fun seek(value: Float) {
        val p = layout.position((value.coerceIn(0f, 1f) * layout.maxScroll).roundToLong())
        nav.seek(layout, p)
    }
    val label = stringResource(R.string.reader_fast_scroll)
    // Only the thumb owns pointer input. Invisible or unused parts of the rail must
    // not intercept clicks in the last column, particularly at 16 columns.
    if (visible || opacity > 0f) {
        Box(
            modifier.offset { IntOffset(0, ((fraction() - .5f) * travel).roundToInt()) }
                .width(32.dp).height(48.dp)
                .graphicsLayer { alpha = opacity }
                .semantics {
                    contentDescription = label
                    setProgress { seek(it); true }
                }
                .pointerInput(layout, travel) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        down.consume()
                        var cursor = fraction() * travel
                        nav.scrubbing = true
                        try {
                            while (true) {
                                val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                if (change.isConsumed) break
                                cursor = (cursor + change.position.y - change.previousPosition.y)
                                    .coerceIn(0f, travel.toFloat())
                                change.consume()
                                seek(cursor / travel)
                                if (!change.pressed) break
                            }
                        } finally {
                            nav.scrubbing = false
                        }
                    }
                },
        ) {
            Box(
                Modifier.align(Alignment.CenterEnd)
                    .width(if (nav.scrubbing) 10.dp else 6.dp).height(48.dp)
                    .background(
                        if (nav.scrubbing) MaterialTheme.colorScheme.primary else Color.White.copy(.8f),
                        CircleShape,
                    )
                    .border(1.dp, Color.Black.copy(.25f), CircleShape),
            )
        }
    }
    if (nav.scrubbing) {
        val top = nav.scroll(layout)
        if (layout.count > 0) {
            Text(
                stringResource(
                    R.string.reader_visible_range, layout.firstPage(top) + 1,
                    layout.lastPage(top) + 1, layout.count,
                ),
                modifier.offset { IntOffset(0, ((fraction() - .5f) * travel).roundToInt()) }
                    .padding(end = 28.dp).background(Color(0xF0202025), CircleShape)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                style = MaterialTheme.typography.labelLarge,
                color = Color.White,
            )
        }
    }
}
