package com.example.nhentai.ui.navigation.shared

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.example.nhentai.ui.component.PageBarDefaults
import kotlin.math.roundToInt

/**
 * The cover image on the detail screen, animated from the tapped card's bounds.
 *
 * When [SharedGalleryTransition.isActive] names this gallery, the cover starts
 * life at the card's rectangle (position *and* size) and grows into the final
 * cover box, while the corner radius eases from card-like to square. That is
 * what makes the image read as "the card opened up" rather than a new screen
 * appearing.
 *
 * The layout height is reserved up front via [heightFraction], so the content
 * below never reflows while the animation runs.
 */
@Composable
fun HeroCover(
    transition: SharedGalleryTransition,
    galleryId: Long,
    /**
     * Whatever Coil should load: a downloaded [java.io.File] when the gallery is
     * on disk, otherwise the cover URL.
     *
     * Typed as `Any` rather than `String` so a local file can be passed without
     * converting it to a `file://` URI, which Coil would then have to parse back.
     */
    imageSource: Any,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    heightFraction: Float = 0.75f,
    expandedCorner: Dp = 0.dp,
    collapsedCorner: Dp = 12.dp,
) {
    val isShared = transition.galleryId == galleryId && transition.originBounds != null

    // Latch the fact that this screen *was* opened as a shared element. The
    // transition state is cleared when the destination leaves, which would flip
    // `isShared` to false mid-exit and make the cover snap between geometries.
    // Remembering it keeps the cover pinned at its final size for the whole
    // lifetime of the screen.
    //
    // This is a *local* latch and is expected to differ between the two covers
    // the detail screen draws (placeholder, then real). The animation itself is
    // not local -- see [SharedGalleryTransition.progress] for why.
    val startedShared = remember { isShared }

    BoxWithConstraints(
        modifier = modifier.fillMaxWidth(),
    ) {
        val containerWidth = constraints.maxWidth.toFloat()
        val finalHeight = containerWidth * heightFraction
        val finalRect = remember(containerWidth, finalHeight) {
            Rect(offset = Offset.Zero, size = Size(containerWidth, finalHeight))
        }

        // The animation is owned by the transition, not by this composable.
        //
        // It used to be `remember { Animatable(...) }` here, which meant each
        // composition of this composable owned its own copy. The detail screen
        // draws a cover while loading and a different one once the gallery
        // arrives; swapping branches destroyed the first `Animatable` and built a
        // second one from 0, so the cover visibly popped twice. Reading the
        // shared value instead makes whichever cover is on screen a window onto
        // one animation.
        //
        // A cover composed without a shared transition (deep link) has no origin
        // to start from, so it renders already expanded -- which is what the
        // local `Animatable(1f)` used to provide, now done by the reset below.
        val progress = transition.progress

        // Read only.
        //
        // This composable used to *drive* the animation from a `LaunchedEffect`,
        // which made the animation's lifetime the same as whichever cover was
        // composed. The detail screen replaces its placeholder with the real
        // cover the moment the gallery arrives, so that effect was cancelled
        // halfway and the cover froze at the card's rectangle -- most visible on a
        // gallery opened from the downloads tab, where the frozen thumbnail sat in
        // the corner of a full-width box.
        //
        // The run is now started by [SharedGalleryTransition.begin] and outlives
        // every composable that observes it. The only case left here is a cover
        // composed with no hand-off at all (a deep link), which belongs at its
        // final size immediately.
        LaunchedEffect(startedShared) {
            if (!startedShared && progress.value < 1f) progress.snapTo(1f)
        }

        // Once expanded the origin is irrelevant; falling back to finalRect keeps
        // the geometry stable even after the holder is cleared on exit.
        val matchesActive = transition.galleryId == galleryId && transition.originBounds != null
        val isReturningHere = transition.returning && transition.galleryId == galleryId
        val origin = if (matchesActive) transition.originBounds ?: finalRect else finalRect
        val density = LocalDensity.current
        val startCorner = if (matchesActive) collapsedCorner else expandedCorner

        // Reserve the final height so nothing below jumps while animating.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .size(
                    width = with(density) { containerWidth.toDp() },
                    height = with(density) { finalHeight.toDp() },
                )
                .onGloballyPositioned { coordinates ->
                    if (matchesActive && !transition.returning) {
                        transition.updateTargetBounds(coordinates.boundsInRoot())
                    }
                },
        ) {
            Box(
                modifier = Modifier
                    .layout { measurable, _ ->
                        val p = progress.value
                        val current = if (!matchesActive || p >= 1f) {
                            finalRect
                        } else {
                            lerpRect(origin, finalRect, p)
                        }
                        val width = current.width.roundToInt().coerceAtLeast(0)
                        val height = current.height.roundToInt().coerceAtLeast(0)
                        val placeable = measurable.measure(Constraints.fixed(width, height))
                        layout(width, height) {
                            placeable.placeRelative(
                                current.left.roundToInt(),
                                current.top.roundToInt(),
                            )
                        }
                    }
                    .graphicsLayer {
                        val currentFraction = if (matchesActive) progress.value.coerceIn(0f, 1f) else 1f
                        val expandAlpha = if (!matchesActive) {
                            1f
                        } else {
                            (currentFraction / EXPAND_FADE_END).coerceIn(0f, 1f)
                        }
                        alpha = if (isReturningHere) 0f else expandAlpha
                        shape = InterpolatedRoundedShape(
                            startCorner = startCorner,
                            endCorner = expandedCorner,
                            progress = currentFraction,
                        )
                        clip = true
                    }
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .semantics { this.contentDescription = contentDescription.orEmpty() },
            ) {
                // The same request the grid made, at the same decode bound.
                //
                // # Why this is bounded at all
                //
                // The grid and this screen used to disagree: the grid capped the
                // decode at [MAX_THUMBNAIL_PX] so twenty covers fit in the memory
                // cache, while this one asked for no bound and decoded at the
                // display width. Coil keys its caches on the whole request, size
                // included, so the card's bitmap could never satisfy this one --
                // the cover started blank and popped in, which is what read as
                // "the cover rendering again" every time a card was tapped.
                //
                // # Why the bound costs nothing
                //
                // The source is a 250x354 thumbnail, so the unbounded version was
                // never sharper -- it decoded 1216x1621 (about 8 MB) of pixel
                // content that did not exist in the file, and asked Coil to
                // interpolate 96% of it. Matching the grid's bound therefore
                // gives up nothing but the interpolation, while removing a decode
                // of an 8 MB bitmap *during* the opening animation and the second
                // copy of it in memory. The GPU still scales it up for display,
                // which costs no memory.
                //
                // # Why the source has to match the card's, not just the bound
                //
                // The card's request and this one have to agree on *both* the
                // source and the bound, because Coil keys its memory cache on
                // the whole request. The bound is shared through
                // [MAX_THUMBNAIL_PX]; the source is the caller's job, and
                // `DetailScreen.CoverSection` is where it is honoured -- it keeps
                // passing the source the card handed over, rather than switching
                // to the cover file once the download folder is scanned. That
                // switch was the actual flash: a URL and a file path are two
                // different keys, so the second one could not be served from the
                // bitmap the card had already decoded.
                //
                // With both matching there is exactly one load for the whole
                // transition, and it is a memory-cache hit, so the first frame
                // already has pixels. That is what this screen relies on.
                //
                // # Why `crossfade(true)` is still on
                //
                // The fade runs for *any* successful load, memory-cache hits
                // included -- so in principle it can only animate from nothing to
                // an image that was already there, which is precisely the wrong
                // thing on a screen that is supposed to appear instantly.
                //
                // It is kept anyway, deliberately, because the sequence above
                // means this composable never starts a load of its own: it is
                // handed the same request the card has already completed, so the
                // fade has nothing to animate and is not observable. Removing it
                // would be a no-op for the tap-to-detail path and would cost the
                // fade on the paths that *do* load here -- a deep link, or a cache
                // that was evicted under memory pressure.
                //
                // If this ever flickers again, check the caller's source before
                // touching this line: the failure mode of a mismatched key is a
                // blank frame followed by a fade, and the fix belongs in the
                // request, not in the transition.
                val context = LocalContext.current
                val imageRequest = remember(context, imageSource) {
                    ImageRequest.Builder(context)
                        .data(imageSource)
                        .size(MAX_THUMBNAIL_PX)
                        .crossfade(true)
                        .build()
                }
                AsyncImage(
                    model = imageRequest,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}

/**
 * Root-level overlay that shrinks the cover back to the tapped card on pop.
 *
 * Rendered above the navigation host so [com.example.nhentai.ui.navigation.DetailTransitions.sharedPopExit]
 * can fade the rest of the detail screen away while the cover stays opaque and
 * lands seamlessly on top of the grid card underneath.
 */
@Composable
fun SharedGalleryReturnOverlay(
    transition: SharedGalleryTransition,
    modifier: Modifier = Modifier,
) {
    if (!transition.returning) return
    val origin = transition.originBounds ?: return
    val cover = transition.coverSource ?: return

    val fullPath = remember { Path() }
    val pillPath = remember { Path() }
    val diffPath = remember { Path() }
    val clipCache = remember { ClipPathCache() }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val fallbackWidth = constraints.maxWidth.toFloat()
        val target = transition.targetBounds
            ?: Rect(offset = Offset.Zero, size = Size(fallbackWidth, fallbackWidth * (4f / 3f)))

        val density = LocalDensity.current
        val pageBar = transition.pageBarBounds
        val cornerRadiusPx = with(density) { (PageBarDefaults.Height / 2).toPx() }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawWithContent {
                    val fraction = transition.progress.value.coerceIn(0f, 1f)
                    val clipBar = pageBar?.takeIf { target.bottom <= it.top || fraction < 0.8f }
                    if (clipBar != null) {
                        if (clipCache.needsRebuild(size, clipBar, cornerRadiusPx)) {
                            fullPath.reset()
                            fullPath.addRect(Rect(0f, 0f, size.width, size.height))
                            pillPath.reset()
                            pillPath.addRoundRect(
                                RoundRect(
                                    rect = clipBar,
                                    cornerRadius = CornerRadius(cornerRadiusPx, cornerRadiusPx),
                                ),
                            )
                            diffPath.reset()
                            diffPath.op(fullPath, pillPath, PathOperation.Difference)
                            clipCache.update(size, clipBar, cornerRadiusPx)
                        }
                        clipPath(diffPath) {
                            this@drawWithContent.drawContent()
                        }
                    } else {
                        drawContent()
                    }
                },
        ) {
            Box(
                modifier = Modifier
                    .layout { measurable, _ ->
                        val fraction = transition.progress.value.coerceIn(0f, 1f)
                        val current = lerpRect(origin, target, fraction)
                        val width = current.width.roundToInt().coerceAtLeast(0)
                        val height = current.height.roundToInt().coerceAtLeast(0)
                        val placeable = measurable.measure(Constraints.fixed(width, height))
                        layout(width, height) {
                            placeable.placeRelative(
                                current.left.roundToInt(),
                                current.top.roundToInt(),
                            )
                        }
                    }
                    .graphicsLayer {
                        val fraction = transition.progress.value.coerceIn(0f, 1f)
                        alpha = (fraction / COLLAPSE_FADE_START).coerceIn(0f, 1f)
                        shape = InterpolatedRoundedShape(
                            startCorner = 12.dp,
                            endCorner = 0.dp,
                            progress = fraction,
                        )
                        clip = true
                    }
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            ) {
                val context = LocalContext.current
                val imageRequest = remember(context, cover) {
                    ImageRequest.Builder(context)
                        .data(cover)
                        .size(MAX_THUMBNAIL_PX)
                        .crossfade(false)
                        .build()
                }
                AsyncImage(
                    model = imageRequest,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}

private class ClipPathCache {
    private var size: Size = Size.Unspecified
    private var bar: Rect? = null
    private var radius: Float = -1f

    fun needsRebuild(size: Size, bar: Rect, radius: Float): Boolean =
        this.size != size || this.bar != bar || this.radius != radius

    fun update(size: Size, bar: Rect, radius: Float) {
        this.size = size
        this.bar = bar
        this.radius = radius
    }
}

/**
 * Rounded rectangle outline interpolating between [startCorner] and [endCorner].
 *
 * Kept as a `data class` parameterized by per-frame [progress] so Compose's
 * `ReusableGraphicsLayerScope` observes a non-equal `Shape` value on each
 * animation frame and invalidates `Fields.Shape` to re-run [createOutline].
 */
internal data class InterpolatedRoundedShape(
    private val startCorner: Dp,
    private val endCorner: Dp,
    private val progress: Float,
) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val f = progress.coerceIn(0f, 1f)
        val radiusPx = with(density) { lerpDp(startCorner, endCorner, f).toPx() }
        return if (radiusPx <= 0f) {
            Outline.Rectangle(Rect(Offset.Zero, size))
        } else {
            Outline.Rounded(
                RoundRect(Rect(Offset.Zero, size), CornerRadius(radiusPx, radiusPx)),
            )
        }
    }
}

private const val EXPAND_FADE_END = 0.2f
private const val COLLAPSE_FADE_START = 0.2f

// region geometry helpers

internal fun lerpRect(from: Rect, to: Rect, fraction: Float): Rect = Rect(
    left = from.left + (to.left - from.left) * fraction,
    top = from.top + (to.top - from.top) * fraction,
    right = from.right + (to.right - from.right) * fraction,
    bottom = from.bottom + (to.bottom - from.bottom) * fraction,
)

internal fun lerpDp(from: Dp, to: Dp, fraction: Float): Dp =
    Dp(from.value + (to.value - from.value) * fraction)

// endregion
