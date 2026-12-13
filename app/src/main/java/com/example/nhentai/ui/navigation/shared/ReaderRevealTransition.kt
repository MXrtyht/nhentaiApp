package com.example.nhentai.ui.navigation.shared

import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.example.nhentai.ui.navigation.NavMotion
import com.example.nhentai.ui.navigation.ReaderMotion
import kotlin.math.hypot

/**
 * Geometry hand-off between the detail screen's Read floating action button and
 * the full-screen reader destination.
 *
 * When the user opens the reader from the Read FAB, this holder records that
 * button's root bounds so the reader can expand radially outward from the button
 * on enter and collapse back along the exact reverse path on pop. Opening the
 * reader from a preview page thumbnail clears this state so those entries keep
 * the standard destination transition instead.
 */
@Stable
class ReaderRevealTransition {

    /** Root bounds of the Read FAB at the moment it was tapped, or null when inactive. */
    var originBounds by mutableStateOf<Rect?>(null)
        private set

    val isActive: Boolean get() = originBounds != null

    /** Activates the radial reveal from [bounds] if valid. */
    fun begin(bounds: Rect?) {
        originBounds = bounds?.takeIf { it.width > 0f && it.height > 0f }
    }

    /** Clears the recorded button bounds once the reader transition has finished. */
    fun clear() {
        originBounds = null
    }
}

/**
 * Process-wide holder for [ReaderRevealTransition].
 *
 * Kept alongside [SharedGalleryTransitionHolder] as transient view state so both
 * `NavHost` transition lambdas and `DetailScreen` / `ReaderScreen` read the same
 * button geometry without threading parameters through view models.
 */
object ReaderRevealTransitionHolder {
    val instance: ReaderRevealTransition by lazy { ReaderRevealTransition() }
}

@Composable
fun rememberReaderRevealTransition(): ReaderRevealTransition =
    remember { ReaderRevealTransitionHolder.instance }

/**
 * Clips and scales the reader destination as a circle radiating from the Read
 * button's bounds on enter and collapsing back into it on pop.
 *
 * Driven directly by `AnimatedContentScope.transition` so forward navigation,
 * standard back pops, and Android predictive back gestures all follow the same
 * reversible radial path.
 */
fun Modifier.readerCircularReveal(
    transition: Transition<EnterExitState>,
    revealState: ReaderRevealTransition,
): Modifier = composed {
    val origin = revealState.originBounds ?: return@composed this

    // Clear the recorded bounds once the reader leaves the composition tree so a
    // subsequent navigation from another entry point does not reuse stale bounds.
    DisposableEffect(revealState) {
        onDispose {
            revealState.clear()
        }
    }

    val progress by transition.animateFloat(
        transitionSpec = {
            if (targetState == EnterExitState.Visible) {
                tween(
                    durationMillis = ReaderMotion.EXPAND,
                    easing = NavMotion.decelerate,
                )
            } else {
                tween(
                    durationMillis = ReaderMotion.COLLAPSE,
                    easing = FastOutSlowInEasing,
                )
            }
        },
        label = "readerCircularRevealProgress",
    ) { state ->
        when (state) {
            EnterExitState.PreEnter -> 0f
            EnterExitState.Visible -> 1f
            EnterExitState.PostExit -> 0f
        }
    }

    this.graphicsLayer {
        val p = progress.coerceIn(0f, 1f)
        if (p >= FULL_REVEAL_THRESHOLD) {
            clip = false
            alpha = 1f
            scaleX = 1f
            scaleY = 1f
            return@graphicsLayer
        }

        val isEntering = transition.targetState == EnterExitState.Visible
        alpha = if (isEntering) {
            (p / REVEAL_FADE_IN_END).coerceIn(0f, 1f)
        } else {
            (p / REVEAL_FADE_OUT_START).coerceIn(0f, 1f)
        }

        val scale = REVEAL_START_SCALE + (1f - REVEAL_START_SCALE) * p
        scaleX = scale
        scaleY = scale
        transformOrigin = if (size.width > 0f && size.height > 0f) {
            TransformOrigin(
                pivotFractionX = (origin.center.x / size.width).coerceIn(0f, 1f),
                pivotFractionY = (origin.center.y / size.height).coerceIn(0f, 1f),
            )
        } else {
            TransformOrigin.Center
        }

        // Instantiate with the current frame's progress so `ReusableGraphicsLayerScope`
        // sees a non-equal Shape value each frame and invalidates `Fields.Shape`.
        this.shape = CircularRevealShape(
            origin = origin,
            progress = p,
        )
        clip = true
    }
}

/**
 * Hardware-accelerated circular outline expanding from [origin]'s inscribed
 * circle to the farthest corner of the viewport.
 *
 * Kept as a `data class` parameterized by [progress] so Compose's graphics layer
 * detects value changes across animation frames and re-runs [createOutline].
 */
internal data class CircularRevealShape(
    private val origin: Rect,
    private val progress: Float,
) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val f = progress.coerceIn(0f, 1f)
        if (f >= FULL_REVEAL_THRESHOLD || size.width <= 0f || size.height <= 0f) {
            return Outline.Rectangle(Rect(Offset.Zero, size))
        }

        val center = origin.center
        val startRadius = minOf(origin.width, origin.height) / 2f
        val maxDx = maxOf(center.x, size.width - center.x)
        val maxDy = maxOf(center.y, size.height - center.y)
        val endRadius = hypot(maxDx, maxDy)
        val radius = startRadius + (endRadius - startRadius) * f

        return Outline.Rounded(
            RoundRect(
                rect = Rect(center = center, radius = radius),
                cornerRadius = CornerRadius(radius, radius),
            ),
        )
    }
}

private const val FULL_REVEAL_THRESHOLD = 0.999f
private const val REVEAL_START_SCALE = 0.94f
private const val REVEAL_FADE_IN_END = 0.16f
private const val REVEAL_FADE_OUT_START = 0.22f
