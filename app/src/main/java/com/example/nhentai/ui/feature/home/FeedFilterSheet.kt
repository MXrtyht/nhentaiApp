package com.example.nhentai.ui.feature.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.example.nhentai.R
import com.example.nhentai.domain.model.FeedFilter
import com.example.nhentai.domain.model.FeedLanguageOptions
import com.example.nhentai.domain.model.Language
import com.example.nhentai.domain.model.PageCondition
import com.example.nhentai.domain.model.PageOperator
import com.example.nhentai.domain.model.UploadedRange
import com.example.nhentai.domain.model.searchValue
import com.example.nhentai.ui.common.displayLabel
import com.example.nhentai.ui.common.feedLabel
import com.example.nhentai.ui.common.trackUserActivity

/**
 * The feed filter sheet.
 *
 * An editor over a *draft*: [onApply] is only called on dismissal, and the caller
 * decides whether the draft differs from what is already stored. Editing directly
 * against the committed filter would mean a request per tap against a budget that
 * allows ten a minute.
 *
 * Three of the four rows open a sub-screen; sort is a plain radio list because it
 * is five short options and a second screen for them would be a tap for nothing.
 *
 * # Why a popup and not a bottom sheet
 *
 * A bottom sheet drags the eye to the bottom of the screen and covers the content
 * it is filtering. This opens next to the funnel that produced it, anchored to the
 * button, so the feed stays visible underneath and the control the user just
 * pressed is still where they left it. It also keeps the panel short enough to skim
 * without scrolling on a tall phone.
 */
@Composable
fun FeedFilterSheet(
    initial: FeedFilter,
    onApply: (FeedFilter) -> Unit,
    onDismiss: () -> Unit,
) {
    var draft by remember { mutableStateOf(initial) }
    var screen by remember { mutableStateOf(FilterScreen.Root) }

    // Every path out of the popup -- tapping the scrim, the back gesture, "Done" --
    // runs through here, so the draft is always committed exactly once. Whether
    // that commit does anything is the caller's decision.
    fun close() {
        onApply(draft)
        onDismiss()
    }

    // Centred on the screen.
    //
    // It was anchored under the funnel, which put a tall panel in the corner and
    // pushed its lower half off the bottom on a phone -- the rows are short, but
    // five sort options plus three filters still ran past the fold. Centred, the
    // whole thing is visible at once and the panel reads as a compact menu rather
    // than as a second sheet.
    Popup(
        onDismissRequest = { close() },
        alignment = Alignment.Center,
        properties = PopupProperties(focusable = true),
    ) {
        // Faded in, and held visible at full opacity while it is on screen.
        //
        // A popup appears and disappears in one frame by default -- the system
        // allocates a window and draws it, so there is no transition to inherit.
        // Wrapping the panel in an `AnimatedVisibility` that starts hidden and is
        // flipped on the first composition gives it one, without delaying the
        // window itself.
        val visible = remember { MutableTransitionState(false) }
        visible.targetState = true

        AnimatedVisibility(
            visibleState = visible,
            enter = fadeIn(tween(FADE_IN_MILLIS)) +
                scaleIn(tween(FADE_IN_MILLIS), initialScale = 0.94f),
            exit = fadeOut(tween(FADE_OUT_MILLIS)),
        ) {
        FilterPanel(
            modifier = Modifier
                .padding(horizontal = 24.dp)
                .trackUserActivity(),
        ) {
        when (screen) {
            FilterScreen.Root -> FilterRoot(
                draft = draft,
                onOpen = { screen = it },
                onChange = { draft = it },
                onDone = { close() },
            )

            FilterScreen.Language -> LanguagePicker(
                selected = draft.languageTagId,
                onSelect = { language ->
                    draft = draft.copy(
                        languageTagId = language?.tagId,
                        languageValue = language?.searchValue(),
                        languageLabel = language?.displayName,
                    )
                },
                onBack = { screen = FilterScreen.Root },
            )

            FilterScreen.Pages -> PagesPicker(
                condition = draft.pages,
                onChange = { draft = draft.copy(pages = it) },
                onBack = { screen = FilterScreen.Root },
            )

            FilterScreen.Uploaded -> UploadedPicker(
                selected = draft.uploadedWithin,
                onSelect = { draft = draft.copy(uploadedWithin = it) },
                onBack = { screen = FilterScreen.Root },
            )
        }
        }
        }
    }
}

/**
 * The surface the panel is drawn on.
 *
 * A rounded, elevated card rather than a sheet: it floats next to the button that
 * opened it, so the shadow is what separates it from the artwork behind rather
 * than a scrim covering the whole screen.
 *
 * The width is capped because the popup is positioned by the system and would
 * otherwise stretch to the window on a tablet, leaving the rows absurdly wide.
 */
@Composable
private fun FilterPanel(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Surface(
        modifier = modifier.widthIn(max = PANEL_MAX_WIDTH),
        shape = RoundedCornerShape(PANEL_CORNER),
        color = MaterialTheme.colorScheme.surfaceContainer,
        tonalElevation = 3.dp,
        shadowElevation = 12.dp,
        content = content,
    )
}

/**
 * Cap on the panel's width.
 *
 * Narrower than the 360dp it started at: the widest text is "Past 6 months" and
 * the sort labels, so the extra width was empty space that made the panel look
 * heavier than its contents. The screen margins are what stop it from spanning a
 * tablet.
 */
private val PANEL_MAX_WIDTH = 300.dp

private val PANEL_CORNER = 20.dp

/**
 * How long the panel takes to fade in and out.
 *
 * Short enough that opening the filter still feels instant -- the panel is in the
 * way of the content the user is filtering, so a slow reveal would be a delay
 * rather than a flourish. 140ms is about where a fade registers as intentional
 * without being watched.
 */
private const val FADE_IN_MILLIS = 140
private const val FADE_OUT_MILLIS = 100

/** Which panel the sheet is showing. */
private enum class FilterScreen { Root, Language, Pages, Uploaded }

// region root

@Composable
private fun FilterRoot(
    draft: FeedFilter,
    onOpen: (FilterScreen) -> Unit,
    onChange: (FeedFilter) -> Unit,
    onDone: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 8.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = ROW_INSET, end = 4.dp, top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.filter_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onDone) { Text(stringResource(R.string.action_done)) }
        }

        // Each row shows its current value on the right, so the sheet can be read
        // without opening anything: what is set is what the feed is doing.
        FilterRow(
            icon = Icons.Outlined.Language,
            title = stringResource(R.string.filter_language),
            value = draft.languageLabel ?: stringResource(R.string.value_any),
            onClick = { onOpen(FilterScreen.Language) },
        )

        FilterRow(
            icon = Icons.Outlined.Description,
            title = stringResource(R.string.filter_pages),
            value = draft.pages?.label ?: stringResource(R.string.value_any),
            onClick = { onOpen(FilterScreen.Pages) },
        )

        FilterRow(
            icon = Icons.Outlined.CalendarMonth,
            title = stringResource(R.string.filter_uploaded),
            value = draft.uploadedWithin?.displayLabel() ?: stringResource(R.string.value_any_time),
            onClick = { onOpen(FilterScreen.Uploaded) },
        )

        SectionLabel(stringResource(R.string.filter_sort_section))

        // Radio list rather than a sub-screen: five options, all short, and
        // seeing which one is active without opening anything is the point of a
        // sort control. Selecting one applies immediately -- sort is not a
        // draft the way the filters are, because there is exactly one and its
        // effect is obvious.
        FeedSortOptions.forEach { order ->
            val selected = draft.sort == order
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onChange(draft.copy(sort = order)) }
                    // 8dp rather than 12: five of these stacked is where the
                    // panel got its height from, and the radio dots already
                    // give the eye a per-row boundary.
                    .padding(horizontal = ROW_INSET, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Schedule,
                    contentDescription = null,
                    tint = if (selected) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = order.feedLabel(),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    modifier = Modifier.weight(1f),
                )
                // Shrunk to 20dp: the default RadioButton reserves a 48dp
                // touch target that the whole row already provides, so it was
                // pure vertical bulk. `LocalMinimumInteractiveComponentSize`
                // cannot be set for just this one element, hence the explicit
                // size.
                RadioButton(
                    selected = selected,
                    onClick = { onChange(draft.copy(sort = order)) },
                    modifier = Modifier.size(20.dp),
                )
            }
        }

        HorizontalDivider(modifier = Modifier.padding(top = 4.dp))

        TextButton(
            onClick = {
                // Clears every narrowing filter but keeps the sort: "reset" means
                // "stop filtering", not "forget how I like the list ordered".
                //
                // Still true now that the unfiltered feed honours the sort -- an
                // empty filter with `date` is the plain newest-first listing, and
                // that is where the old behavior landed too.
                onChange(FeedFilter(sort = draft.sort))
            },
            modifier = Modifier.padding(start = 8.dp, bottom = 4.dp),
        ) {
            Text(stringResource(R.string.filter_reset), color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = ROW_INSET, top = 10.dp, bottom = 2.dp),
    )
}

/** Left and right inset inside the panel, shared by every row type. */
private val ROW_INSET = 16.dp

@Composable
private fun FilterRow(
    icon: ImageVector,
    title: String,
    value: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = ROW_INSET, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
        Text(title, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
        )
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
    }
}

// endregion

// region sub-screens

/** A back arrow plus the sub-screen's title, shared by all three pickers. */
@Composable
private fun PickerHeader(title: String, onBack: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 4.dp, end = ROW_INSET, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                contentDescription = stringResource(R.string.action_back),
            )
        }
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun LanguagePicker(
    selected: Long?,
    onSelect: (Language?) -> Unit,
    onBack: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
        PickerHeader(stringResource(R.string.filter_language), onBack)

        // "Any" first and always present: choosing a language must be undoable
        // without leaving the sheet.
        ChoiceRow(
            label = stringResource(R.string.filter_any_language),
            selected = selected == null,
        ) { onSelect(null) }

        FeedLanguageOptions.forEach { language ->
            val flag = language.flag
            val label = if (flag != null) "$flag  ${language.displayLabel()}" else language.displayLabel()
            ChoiceRow(label = label, selected = selected == language.tagId) {
                onSelect(language)
            }
        }
    }
}

@Composable
private fun UploadedPicker(
    selected: UploadedRange?,
    onSelect: (UploadedRange?) -> Unit,
    onBack: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
        PickerHeader(stringResource(R.string.filter_uploaded), onBack)

        ChoiceRow(
            label = stringResource(R.string.value_any_time),
            selected = selected == null,
        ) { onSelect(null) }

        UploadedRange.entries.forEach { range ->
            ChoiceRow(label = range.displayLabel(), selected = selected == range) {
                onSelect(range)
            }
        }
    }
}

/**
 * Page-count picker.
 *
 * The operator and the value are separate so the row can read `> 20` rather than
 * offering a fixed ladder: page counts people care about are all over the range,
 * and a list of presets would miss most of them.
 *
 * The result is edited continuously, but an incomplete condition is filtered out
 * before it becomes part of a query -- see [PageCondition.isComplete].
 */
@Composable
private fun PagesPicker(
    condition: PageCondition?,
    onChange: (PageCondition?) -> Unit,
    onBack: () -> Unit,
) {
    var operator by remember { mutableStateOf(condition?.operator ?: PageOperator.GreaterThan) }
    var value by remember { mutableStateOf(condition?.value?.toString().orEmpty()) }
    var min by remember { mutableStateOf(condition?.min?.toString().orEmpty()) }
    var max by remember { mutableStateOf(condition?.max?.toString().orEmpty()) }

    fun emit() {
        val next = PageCondition(
            operator = operator,
            value = value.toIntOrNull(),
            min = min.toIntOrNull(),
            max = max.toIntOrNull(),
        )
        onChange(next.takeIf { it.isComplete })
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 24.dp),
    ) {
        PickerHeader(stringResource(R.string.filter_pages), onBack)

        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PageOperator.entries.forEach { option ->
                FilterChip(
                    selected = operator == option,
                    onClick = {
                        operator = option
                        emit()
                    },
                    label = { Text(option.displayLabel()) },
                )
            }
        }

        if (operator == PageOperator.Range) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                NumberField(
                    value = min,
                    onValueChange = {
                        min = it
                        emit()
                    },
                    label = stringResource(R.string.filter_pages_from),
                    modifier = Modifier.weight(1f),
                )
                NumberField(
                    value = max,
                    onValueChange = {
                        max = it
                        emit()
                    },
                    label = stringResource(R.string.filter_pages_to),
                    modifier = Modifier.weight(1f),
                )
            }
        } else {
            NumberField(
                value = value,
                onValueChange = {
                    value = it
                    emit()
                },
                label = stringResource(R.string.filter_pages),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }

        TextButton(
            onClick = {
                value = ""
                min = ""
                max = ""
                onChange(null)
            },
            modifier = Modifier.padding(horizontal = 8.dp),
        ) {
            Text(stringResource(R.string.action_clear), color = MaterialTheme.colorScheme.error)
        }
    }
}

/** Digits only: a page count cannot contain anything else. */
@Composable
private fun NumberField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
) {
    OutlinedTextField(
        value = value,
        // Filtered here rather than validated afterwards, so the keyboard cannot
        // put the field into a state the parser would reject.
        onValueChange = { input -> onValueChange(input.filter { it.isDigit() }.take(MAX_DIGITS)) },
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Number,
            imeAction = ImeAction.Done,
        ),
        modifier = modifier,
    )
}

/**
 * Cap on typed digits.
 *
 * Comfortably more than any real page count, and it stops a long press-and-hold
 * from producing a number that overflows when parsed.
 */
private const val MAX_DIGITS = 5

// endregion

/** A single-select row with a radio dot. */
@Composable
private fun ChoiceRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            // Matches the sort rows: 8dp of breathing room plus the dot's 20dp is
            // a 36dp row, which is compact without the dots colliding.
            .padding(horizontal = ROW_INSET, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            modifier = Modifier.weight(1f),
        )
        RadioButton(
            selected = selected,
            onClick = onClick,
            modifier = Modifier.size(20.dp),
        )
    }
}

/** Confirmation for "Reset filters", offered from the funnel's long press. */
@Composable
fun ResetFilterDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.trackUserActivity(),
        title = { Text(stringResource(R.string.dialog_clear_filters_title)) },
        text = { Text(stringResource(R.string.dialog_clear_filters_body)) },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(stringResource(R.string.action_clear)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}
