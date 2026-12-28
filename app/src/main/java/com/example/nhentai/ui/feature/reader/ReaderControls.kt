package com.example.nhentai.ui.feature.reader

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import coil3.compose.asPainter
import com.example.nhentai.R
import kotlinx.coroutines.delay

@Composable
internal fun ThumbnailImage(image: coil3.Image, dim: Boolean) {
    val context = LocalContext.current
    Image(
        painter = remember(image, context) { image.asPainter(context) },
        contentDescription = null,
        modifier = Modifier.fillMaxSize(),
        contentScale = ContentScale.Fit,
        colorFilter = if (dim) DimColorFilter else null,
    )
}

@Composable
private fun SeekThumbnail(loader: ThumbnailLoader, page: ReaderPage, dim: Boolean) {
    var result by remember(page) { mutableStateOf(loader.cached(page, LARGE_THUMB)) }
    LaunchedEffect(page, loader) {
        if (result?.size == LARGE_THUMB) return@LaunchedEffect
        delay(75)
        loader.load(page, LARGE_THUMB) { result = it }
    }
    result?.let { ThumbnailImage(it.image, dim) }
}

@Composable
internal fun ReaderControls(
    thumbnails: ThumbnailLoader,
    state: ReaderUiState,
    onOverview: () -> Unit,
    onSeek: (Int) -> Unit,
) {
    val currentSeek by rememberUpdatedState(onSeek)
    var preview by remember { mutableStateOf<Int?>(null) }
    val count = state.pageCount
    val shown = preview ?: state.currentIndex
    val fraction = shown.toFloat() / (count - 1).coerceAtLeast(1)
    val labelStyle = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum")
    val measurer = rememberTextMeasurer()
    val labelPixels = remember(count, labelStyle, measurer) {
        val digits = count.toString().length
        ('0'..'9').maxOf { digit ->
            measurer.measure("${digit.toString().repeat(digits)} / $count", labelStyle, softWrap = false).size.width
        }
    }
    val labelWidth = with(LocalDensity.current) { labelPixels.toDp() } + 26.dp
    val action = stringResource(R.string.reader_open_overview)
    val seek = stringResource(R.string.reader_seek)
    val accent = MaterialTheme.colorScheme.primaryContainer
    BoxWithConstraints(
        Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Row(
            Modifier.clip(CircleShape).background(Color(0xE01B1B20)).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (count > 1) {
                Spacer(Modifier.size(8.dp))
                Canvas(
                    Modifier.weight(1f).height(48.dp)
                        .progressSemantics(shown + 1f, 1f..count.toFloat())
                        .semantics {
                            contentDescription = seek
                            setProgress {
                                currentSeek(pageAt((it - 1f) / (count - 1), count))
                                true
                            }
                        }
                        .pointerInput(count) {
                            val pad = 9.dp.toPx()
                            awaitEachGesture {
                                val down = awaitFirstDown()
                                down.consume()
                                val track = (size.width - 2 * pad).coerceAtLeast(1f)
                                fun index(x: Float) = pageAt((x - pad) / track, count)
                                preview = index(down.position.x)
                                try {
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                        if (change.isConsumed || event.changes.size > 1) break
                                        change.consume()
                                        preview = index(change.position.x)
                                        if (!change.pressed) {
                                            currentSeek(index(change.position.x))
                                            break
                                        }
                                    }
                                } finally {
                                    preview = null
                                }
                            }
                        },
                ) {
                    val pad = 9.dp.toPx()
                    val start = Offset(pad, center.y)
                    val end = Offset(size.width - pad, center.y)
                    val point = Offset(pad + (end.x - pad) * fraction, center.y)
                    drawLine(Color.White.copy(alpha = .28f), start, end, 3.dp.toPx(), StrokeCap.Round)
                    drawLine(accent, start, point, 3.dp.toPx(), StrokeCap.Round)
                    drawCircle(Color.White, (if (preview == null) 6.dp else 8.dp).toPx(), point)
                }
            }
            Box(
                Modifier.width(labelWidth).clip(CircleShape).clickable(onClickLabel = action, onClick = onOverview)
                    .padding(horizontal = 12.dp).height(48.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text("${shown + 1} / $count", color = Color.White, style = labelStyle, maxLines = 1, softWrap = false)
            }
        }
        preview?.let { index ->
            val width = minOf(maxWidth, 108.dp)
            val height = minOf(maxHeight * .55f, 158.dp)
            Box(
                Modifier.align(Alignment.BottomStart)
                    .offset(x = (maxWidth - width) * fraction, y = (-58).dp)
                    .size(width, height).clip(RoundedCornerShape(12.dp))
                    .background(Color(0xF5212125)).padding(4.dp),
            ) {
                SeekThumbnail(thumbnails, state.pages[index], state.dimEnabled)
                Text(
                    "${index + 1} / $count",
                    Modifier.align(Alignment.BottomCenter).clip(CircleShape).background(Color(0xDB000000))
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                    color = Color.White, style = MaterialTheme.typography.labelMedium,
                )
            }
        }
    }
}
