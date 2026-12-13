package com.example.nhentai.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.FirstPage
import androidx.compose.material.icons.filled.LastPage
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.nhentai.R
import com.example.nhentai.ui.common.trackUserActivity
import com.example.nhentai.ui.navigation.shared.rememberSharedGalleryTransition

/**
 * Floating page navigator, shared by any screen that pages explicitly.
 *
 * Kept on screen at all times rather than appended to the end of the grid: a page
 * holds dozens of galleries, so reaching the bottom just to change page would mean
 * a lot of scrolling for a trivial action.
 *
 * Takes plain values rather than a screen's state object so Home and Search can
 * both use it without either owning the shape of the other's UI state.
 *
 * All four buttons stay visible and are disabled when not applicable, so the
 * control never changes width or shifts the page label around.
 */
@Composable
fun PageBar(
    currentPage: Int,
    totalPages: Int,
    isLoading: Boolean,
    onFirst: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onLast: () -> Unit,
    /**
     * Jumps to a page the user typed.
     *
     * The four buttons cover the common moves; typing covers the rest. Paging
     * through thousands of pages a handful at a time is not a real option, and
     * the page number is the only thing on screen that says where in the list the
     * user is.
     */
    onGoToPage: (Int) -> Unit,
    modifier: Modifier = Modifier,
    /**
     * Reports the bar's full vertical footprint, including its own bottom margin.
     *
     * The content needs this to reserve space so the last row is not hidden behind
     * the bar. Measuring beats a shared constant: a hard-coded height went stale
     * the moment a Material component's own metrics changed.
     */
    onHeightChanged: (Dp) -> Unit = {},
    /**
     * Space below the surface.
     *
     * Defaults to [PageBarDefaults.BottomMargin], so every list screen puts the bar
     * at the same height without stating it. Callers that genuinely need a
     * different gap can override it.
     */
    bottomMargin: Dp = PageBarDefaults.BottomMargin,
) {
    val density = LocalDensity.current
    val sharedTransition = rememberSharedGalleryTransition()

    // A page change in flight is not "can go anywhere": every button is disabled
    // until the new page arrives, which also stops a double tap spending two
    // requests on the same page.
    val canGoFirst = currentPage > 1 && !isLoading
    val canGoPrevious = currentPage > 1 && !isLoading
    val canGoNext = currentPage < totalPages && !isLoading
    val canGoLast = currentPage < totalPages && !isLoading

    Surface(
        modifier = modifier
            .padding(
                start = PageBarDefaults.HorizontalInset,
                end = PageBarDefaults.HorizontalInset,
                bottom = bottomMargin,
            )
            .onSizeChanged { size ->
                // `onSizeChanged` fires for the padded node, so the reported height
                // is the surface plus its margin — exactly what the content must skip.
                onHeightChanged(with(density) { size.height.toDp() })
            },
        shape = PageBarDefaults.Shape,
        color = MaterialTheme.colorScheme.surface.copy(alpha = PageBarDefaults.SurfaceAlpha),
        tonalElevation = PageBarDefaults.TonalElevation,
        shadowElevation = PageBarDefaults.ShadowElevation,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(PageBarDefaults.Height)
                .onGloballyPositioned { coordinates ->
                    sharedTransition.updatePageBarBounds(coordinates.boundsInRoot())
                }
                .padding(horizontal = PageBarDefaults.ContentPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            PageButton(
                icon = Icons.Filled.FirstPage,
                label = stringResource(R.string.pagebar_cd_first),
                enabled = canGoFirst,
                onClick = onFirst,
            )
            PageButton(
                icon = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                label = stringResource(R.string.pagebar_cd_previous),
                enabled = canGoPrevious,
                onClick = onPrevious,
            )

            PageIndicator(
                currentPage = currentPage,
                totalPages = totalPages,
                isLoading = isLoading,
                onGoToPage = onGoToPage,
            )

            PageButton(
                icon = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                label = stringResource(R.string.pagebar_cd_next),
                enabled = canGoNext,
                onClick = onNext,
            )
            PageButton(
                icon = Icons.Filled.LastPage,
                label = stringResource(R.string.pagebar_cd_last),
                enabled = canGoLast,
                onClick = onLast,
            )
        }
    }
}

@Composable
private fun PageIndicator(
    currentPage: Int,
    totalPages: Int,
    isLoading: Boolean,
    onGoToPage: (Int) -> Unit,
) {
    if (isLoading) {
        CircularProgressIndicator(
            modifier = Modifier.size(PageBarDefaults.IndicatorSpinnerSize),
            strokeWidth = PageBarDefaults.IndicatorSpinnerStroke,
        )
        return
    }

    var showDialog by remember { mutableStateOf(false) }

    val label = stringResource(R.string.pagebar_cd_page_of, currentPage, totalPages)

    Text(
        text = "$currentPage / $totalPages",
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.Medium,
        modifier = Modifier
            .clip(PageBarDefaults.LabelShape)
            .clickable { showDialog = true }
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(
                horizontal = PageBarDefaults.LabelHorizontalPadding,
                vertical = PageBarDefaults.LabelVerticalPadding,
            )
            .semantics { contentDescription = label },
    )

    if (showDialog) {
        GoToPageDialog(
            currentPage = currentPage,
            totalPages = totalPages,
            onDismiss = { showDialog = false },
            onConfirm = { page ->
                showDialog = false
                if (page != currentPage) onGoToPage(page)
            },
        )
    }
}

/**
 * Asks for a page number and validates it before handing it back.
 *
 * Typed input is the one place a page can be outside the list, so the range is
 * enforced here: the dialog refuses to submit rather than letting the caller
 * receive a number it has to remember to clamp.
 */
@Composable
private fun GoToPageDialog(
    currentPage: Int,
    totalPages: Int,
    onDismiss: () -> Unit,
    onConfirm: (Int) -> Unit,
) {
    var text by remember { mutableStateOf(currentPage.toString()) }

    val parsed = text.toIntOrNull()
    val isInRange = parsed != null && parsed in 1..totalPages

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.trackUserActivity(),
        title = { Text(stringResource(R.string.dialog_go_to_page_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { input ->
                        // Digits only: a page number cannot contain anything else,
                        // and filtering here keeps the error message about the
                        // range rather than about the characters.
                        text = input.filter { it.isDigit() }.take(MAX_PAGE_DIGITS)
                    },
                    singleLine = true,
                    label = { Text(stringResource(R.string.field_page)) },
                    supportingText = {
                        Text(stringResource(R.string.pagebar_range, totalPages))
                    },
                    isError = text.isNotEmpty() && !isInRange,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Number,
                        imeAction = ImeAction.Done,
                    ),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { parsed?.let(onConfirm) },
                enabled = isInRange,
            ) {
                Text(stringResource(R.string.action_go))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

/**
 * Cap on typed digits.
 *
 * Comfortably more than any real page count, and it stops a long press-and-hold
 * on a key from producing a number that overflows when parsed.
 */
private const val MAX_PAGE_DIGITS = 7

@Composable
private fun PageButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        colors = IconButtonDefaults.iconButtonColors(
            contentColor = MaterialTheme.colorScheme.onSurface,
            disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(
                alpha = PageBarDefaults.DisabledContentAlpha,
            ),
        ),
    ) {
        Icon(imageVector = icon, contentDescription = label)
    }
}

/**
 * Shared measurements for [PageBar].
 *
 * One place for everything the bar's geometry depends on, so a screen that
 * reserves space for it and the bar itself cannot drift apart. A constant copied
 * into each screen is exactly how the bar ended up a few pixels higher on one tab
 * than another.
 */
object PageBarDefaults {

    /** Height of the bar's content row. */
    val Height: Dp = 56.dp

    /**
     * Corner radius of the capsule.
     *
     * Derived from [Height] rather than stated separately: half the height is what
     * makes the ends perfect semicircles, and two independent constants would drift
     * the moment one of them changed.
     */
    val Shape = RoundedCornerShape(Height / 2)

    /** Gap between the bar and the screen edge, left and right. */
    val HorizontalInset: Dp = 16.dp

    /** Padding inside the capsule, before the first and after the last button. */
    val ContentPadding: Dp = 8.dp

    /**
     * Gap between the bar and whatever is below it.
     *
     * The value the screens were tuned to; it puts the bar just above the gesture
     * handle once the bottom navigation has slid away.
     */
    val BottomMargin: Dp = 14.5.dp

    /**
     * Height the bar occupies before it has been measured.
     *
     * Only a seed for `remember`: the real height arrives from `onSizeChanged` on
     * the first layout pass. It exists so the content reserves roughly the right
     * amount on that first frame instead of jumping once the measurement lands.
     */
    val EstimatedHeight: Dp = 68.dp

    /** Diameter of the spinner shown in place of the page label. */
    val IndicatorSpinnerSize: Dp = 20.dp

    /** Stroke width of that spinner. */
    val IndicatorSpinnerStroke: Dp = 2.dp

    /** Corner radius of the label's own little background. */
    val LabelShape = RoundedCornerShape(8.dp)

    /** Padding around the page label. */
    val LabelHorizontalPadding: Dp = 12.dp
    val LabelVerticalPadding: Dp = 6.dp

    /**
     * Opacity of the bar's surface.
     *
     * Nearly opaque rather than solid: a hint of the artwork behind keeps the bar
     * feeling attached to the page instead of pasted on.
     */
    const val SurfaceAlpha: Float = 0.94f

    /** Elevation and shadow of the bar, matching the other floating pills. */
    val TonalElevation: Dp = 3.dp
    val ShadowElevation: Dp = 6.dp

    /** Opacity applied to a disabled page button. */
    const val DisabledContentAlpha: Float = 0.38f
}
