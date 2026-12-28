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
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.dp
import coil3.SingletonImageLoader
import coil3.compose.asPainter
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.size.Scale
import com.example.nhentai.R
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

// A dense grid may fit hundreds of cells. Do not enqueue hundreds of reads or decodes at once.
private val thumbnailSlots = Semaphore(4)
// A ZIP thumbnail requires decompressing a full source page. Leave decoder capacity
// for the selected page when returning to the reader.
private val archiveThumbnailSlots = Semaphore(2)

@Composable
internal fun PageThumbnail(
    page: ReaderPage,
    widthPx: Int,
    dim: Boolean,
    paused: Boolean = false,
    preview: Boolean = false,
) {
    val context = LocalContext.current
    val source = page.thumbnailUrl ?: page.source
    var image by remember(source) { mutableStateOf<Painter?>(null) }
    var loadedWidth by remember(source) { mutableStateOf(0) }
    LaunchedEffect(source, widthPx, paused, preview) {
        if (paused || loadedWidth >= widthPx) return@LaunchedEffect
        // Let a rapid fling pass without enqueuing transient rows.
        delay(if (preview) 100L else 55L)
        val request = ImageRequest.Builder(context)
            .data(source)
            .size(widthPx, widthPx * 3 / 2)
            .scale(Scale.FIT)
            .apply {
                if (source is ComicArchive.Page) {
                    fetcherFactory(archiveFetcher)
                    memoryCacheKey("${source.cacheKey}:thumb:$widthPx")
                }
            }.build()
        val slots = if (source is ComicArchive.Page) archiveThumbnailSlots else thumbnailSlots
        val result = slots.withPermit { SingletonImageLoader.get(context).execute(request) }
        if (result is SuccessResult) {
            image = result.image.asPainter(context)
            loadedWidth = widthPx
        }
    }
    image?.let {
        Image(
            painter = it,
            contentDescription = null,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Fit,
            colorFilter = if (dim) DimColorFilter else null,
        )
    }
}

@Composable
internal fun ReaderControls(
    state: ReaderUiState,
    onOverview: () -> Unit,
    onSeek: (Int) -> Unit,
) {
    val currentSeek by rememberUpdatedState(onSeek)
    var preview by remember { mutableStateOf<Int?>(null) }
    val count = state.pageCount
    val shown = preview ?: state.currentIndex
    val fraction = shown.toFloat() / (count - 1).coerceAtLeast(1)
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
                Modifier.clip(CircleShape).clickable(onClickLabel = action, onClick = onOverview)
                    .padding(horizontal = 12.dp).height(48.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(state.pageLabel, color = Color.White, style = MaterialTheme.typography.labelLarge)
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
                PageThumbnail(
                    state.pages[index],
                    with(LocalDensity.current) { width.roundToPx().coerceIn(64, 512) },
                    state.dimEnabled,
                    preview = true,
                )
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
