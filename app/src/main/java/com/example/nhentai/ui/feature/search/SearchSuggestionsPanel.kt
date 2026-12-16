package com.example.nhentai.ui.feature.search

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.nhentai.R
import com.example.nhentai.domain.model.Tag
import com.example.nhentai.domain.model.TagKind
import com.example.nhentai.domain.search.toSearchQuery
import com.example.nhentai.ui.common.displayLabel
import com.example.nhentai.ui.component.SkeletonBlock
import com.example.nhentai.ui.component.rememberSkeletonVisible
import java.util.Locale

/**
 * The suggestions, drawn as the same chips the syntax examples use.
 *
 * # Why chips and not rows
 *
 * The block under the query box already holds a run of chips -- six examples, three
 * to a line, each with a monospace term over a smaller label. A list of rows there
 * was a second visual language in the same block: the thing changed shape the moment
 * a word was typed, which is exactly the jump that merging the two was meant to
 * remove.
 *
 * So a suggestion is a chip: the term it inserts on the first line, and what kind of
 * thing it is on the second. `artist:jack` / Artist. Both lines come from the same
 * `Tag` the server returned -- the term through [Tag.toSearchQuery], the label
 * through `TagKind.displayLabel`.
 *
 * The second line carries the gallery count as well, after a middle dot:
 * `标签 · 14.6k`. It is what separates `jack` the artist from `jack` the character
 * from `jack to nicholson` the group when three chips of the same word sit side by
 * side, and it is the same number the site puts there. Written as text rather than
 * a badge because the chip has two lines and a third element would need a third.
 *
 * # How many
 *
 * As many as the request returned, capped by [maxRows]: the chip run grows and
 * shrinks with the answer rather than padding itself out to a fixed count. The two
 * title chips are always appended, because they are not suggestions -- they are
 * fields with nothing to complete, so there is never a request that could return
 * them.
 */
@Composable
fun SearchSuggestionsPanel(
    items: List<Tag>,
    /** True while the debounced request is in flight; draws placeholder chips. */
    isLoading: Boolean,
    onPick: (Tag) -> Unit,
    onPickSpecial: (keyword: String) -> Unit,
    /**
     * Tag chips drawn, before the two title chips.
     *
     * Six on the search screen, four in a dialog, which also has to fit the query
     * box, the error line and the buttons. A smaller number than the request's
     * `limit` simply means the tail is not drawn.
     */
    modifier: Modifier = Modifier,
    maxRows: Int = MAX_ROWS,
) {
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Placeholders while the debounced request is in flight, in place of the tag
        // chips only -- the two field chips below are always real, because they need
        // no server and would otherwise blink in after the request.
        //
        // Delayed by the shared `SKELETON_DELAY_MS`, so a suggestion that arrives
        // inside 200ms shows no placeholders at all. The same beat the gallery grid
        // and the detail screen take: three skeletons on one app that appeared at
        // different speeds would read as three apps.
        val showPlaceholders = isLoading && rememberSkeletonVisible() && items.isEmpty()

        if (showPlaceholders) {
            SuggestionChipPlaceholders()
        } else {
            items.take(maxRows.coerceAtLeast(0)).forEach { tag ->
                SuggestionChip(
                    // What the chip inserts: the same string `SuggestionQuery.apply`
                    // would write, so the chip says what it does rather than
                    // paraphrasing it.
                    term = tag.toSearchQuery(),
                    kind = tag.type.takeIf { it != TagKind.UNKNOWN }?.displayLabel()
                        ?: stringResource(R.string.tag_kind_other),
                    count = tag.count,
                    description = stringResource(R.string.search_cd_use_suggestion),
                    onClick = { onPick(tag) },
                )
            }
        }

        // The two title fields. Not tags, so they carry a keyword rather than a
        // term -- `title:"` with its quote left open, ready to be typed into -- and
        // no count, because a field is not a thing with galleries behind it.
        SuggestionChip(
            term = SPECIAL_TITLE,
            kind = stringResource(R.string.search_special_title),
            count = null,
            description = stringResource(R.string.search_special_title),
            onClick = { onPickSpecial(SPECIAL_TITLE) },
        )
        SuggestionChip(
            term = SPECIAL_JTITLE,
            kind = stringResource(R.string.search_special_jtitle),
            count = null,
            description = stringResource(R.string.search_special_jtitle),
            onClick = { onPickSpecial(SPECIAL_JTITLE) },
        )
    }
}

/**
 * Placeholder chips, in the shape the real ones take.
 *
 * Two blocks per chip -- the term and the label under it -- at the same 12dp/6dp
 * padding and the same rounded corner, so the swap when the answer lands is a
 * replacement rather than a reflow. Three of them, which is what a phone fits on a
 * line and therefore what the eye expects the run to look like.
 *
 * Their widths are deliberately staggered: three identical blocks read as a table of
 * holes, where three slightly different ones read as chips whose text has not arrived.
 * The same reason the detail screen's tag skeleton varies its chip widths.
 */
@Composable
private fun SuggestionChipPlaceholders() {
    val block = MaterialTheme.colorScheme.surfaceVariant

    PLACEHOLDER_CHIP_WIDTHS.forEach { width ->
        Column(
            modifier = Modifier
                .clip(RoundedCornerShape(CHIP_CORNER))
                .background(block.copy(alpha = PLACEHOLDER_FILL))
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            SkeletonBlock(
                width = width,
                height = PLACEHOLDER_TERM_HEIGHT,
                color = block,
                corner = 3.dp,
            )
            SkeletonBlock(
                width = width * PLACEHOLDER_LABEL_RATIO,
                height = PLACEHOLDER_LABEL_HEIGHT,
                color = block,
                corner = 3.dp,
            )
        }
    }
}

/**
 * One chip, in the shape `SearchExampleChips` draws.
 *
 * Deliberately a copy of that composable's body rather than a shared helper: the two
 * are content for the same block and have to stay visually identical, but they insert
 * different things and take their text from different places. A helper taking four
 * strings would be the same code with the meaning moved into the call sites.
 */
@Composable
private fun SuggestionChip(
    /** First line: the exact text tapping this chip puts in the box. */
    term: String,
    /** Second line: what kind of thing it is, or which field it opens. */
    kind: String,
    /** Galleries carrying it, or null for the field chips. */
    count: Int?,
    /** Announced instead of the two lines read separately. */
    description: String,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.semantics { contentDescription = "$description: $term" },
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
            Text(
                text = term,
                style = MaterialTheme.typography.labelMedium,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                // A long tag name would otherwise stretch its chip past the screen
                // and push the run onto lines of one chip each. Ellipsised rather than
                // wrapped: the chip is a hint, and the whole term is in the box the
                // moment it is tapped.
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = CHIP_MAX_TERM_WIDTH),
            )
            Text(
                // One `Text` rather than two, so it stays a second line and does not
                // wrap into a third: the count belongs to the row, not to the chip's
                // width.
                text = if (count == null || count <= 0) {
                    kind
                } else {
                    "$kind · ${formatCount(count)}"
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Gallery count, abbreviated the way the site writes it.
 *
 * Thousands as `14.6k`, millions as `1.2M` -- a raw `14588` on a chip is four digits
 * of noise where two of magnitude say the same thing.
 */
private fun formatCount(count: Int): String = when {
    count >= 1_000_000 -> String.format(Locale.US, "%.1fM", count / 1_000_000f)
    count >= 1_000 -> String.format(Locale.US, "%.1fk", count / 1_000f)
    else -> count.toString()
}

/** Chips the run draws by default, before the two title chips. */
private const val MAX_ROWS = 6

/**
 * Corner of a placeholder chip.
 *
 * Matches `MaterialTheme.shapes.small`, which is what a real chip takes. Written as a
 * constant rather than read from the theme because [SuggestionChipPlaceholders] draws
 * its own container -- a `Surface` with no content would collapse to nothing.
 */
private val CHIP_CORNER = 8.dp

/**
 * How solid the placeholder's container is.
 *
 * Lighter than a real chip's `surfaceVariant`, because the blocks drawn on top of it
 * are that same colour: an opaque container would make them disappear into it.
 */
private const val PLACEHOLDER_FILL = 0.5f

/**
 * Widths of the three placeholder chips.
 *
 * Staggered rather than equal: three identical blocks read as a table of holes, where
 * three different ones read as chips whose text has not arrived yet.
 */
private val PLACEHOLDER_CHIP_WIDTHS = listOf(56.dp, 72.dp, 48.dp)

/** A real chip's first line is `labelMedium`, about 11sp tall; blocked slightly under. */
private val PLACEHOLDER_TERM_HEIGHT = 11.dp

/** A real chip's second line is `labelSmall`, about 9sp tall. */
private val PLACEHOLDER_LABEL_HEIGHT = 9.dp

/** The label line is shorter than the term line on almost every real chip. */
private const val PLACEHOLDER_LABEL_RATIO = 0.6f

/**
 * Widest a chip's term may be before it is ellipsised.
 *
 * Two of these plus the 8dp gap fit a phone, so the run keeps three-across rhythm
 * for ordinary names instead of collapsing to one chip per line as soon as a tag
 * happens to be called `jack to nicholson`.
 */
private val CHIP_MAX_TERM_WIDTH = 160.dp

/**
 * `title:` — searches the English title text.
 *
 * The trailing quote opens a phrase, which is the only way to search a title with a
 * space in it. Left unclosed on purpose: the caret lands after it and the user types
 * the rest, and the parser's "missing closing quote" underline is the reminder to
 * close it.
 */
const val SPECIAL_TITLE = "title:\""

/** `jtitle:` — the same, against the Japanese title. */
const val SPECIAL_JTITLE = "jtitle:\""
