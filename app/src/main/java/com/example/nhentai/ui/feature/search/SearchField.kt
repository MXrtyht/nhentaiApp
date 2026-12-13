package com.example.nhentai.ui.feature.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.example.nhentai.R
import com.example.nhentai.domain.search.SearchToken
import com.example.nhentai.domain.search.SearchTokenKind
import com.example.nhentai.domain.search.TokenValidity
import com.example.nhentai.ui.component.FloatingPill

/**
 * The query input.
 *
 * Built on [BasicTextField] rather than a Material text field because the content
 * has to be an [AnnotatedString]: each token is coloured by what it means, which a
 * plain string field cannot express. Material's field would also add label and
 * container chrome this screen does not want.
 */
@Composable
fun SearchField(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    tokens: List<SearchToken>,
    modifier: Modifier = Modifier,
    onClear: () -> Unit,
    /**
     * Runs the query. Bound to the keyboard's search action.
     *
     * The search field is the only way to start a search, and it does not search as
     * you type -- so it has to offer an explicit submit, or the query would sit there
     * unexecuted with no visible way to run it.
     */
    onSearch: () -> Unit = {},
    /**
     * Modifiers that must land on the *text field itself*, not on the pill.
     *
     * A `focusRequester` and `onFocusChanged` only work on the node that can take
     * focus, which is the `BasicTextField` -- not the `Surface` wrapped around it.
     * Applying them to [modifier] instead silently does nothing: the request goes to a
     * node that cannot receive focus, so the keyboard never comes up and the screen
     * never learns it has the caret.
     */
    fieldModifier: Modifier = Modifier,
    /**
     * Reports the caret moving, for the suggestion panel.
     *
     * A callback rather than a key on the caller's side: the caret is only known
     * here, and it moves on every tap as well as every edit -- a panel that only
     * updated on edits would keep pointing at the previous word after the user
     * moved the caret back into it.
     */
    onCaretChanged: ((Int) -> Unit)? = null,
) {
    val colours = searchTokenColours()
    val highlightTransformation = remember(tokens, colours) {
        SearchHighlightTransformation(tokens, colours)
    }

    FloatingPill(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Filled.Search,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            BasicTextField(
                value = value,
                onValueChange = { newValue ->
                    onValueChange(newValue)
                    onCaretChanged?.invoke(newValue.selection.end)
                },
                modifier = Modifier
                    .weight(1f)
                    // Vertical padding only, and modest: it sets the pill's height,
                    // so it is the one number that decides how round the capsule
                    // looks.
                    .padding(horizontal = 12.dp, vertical = 12.dp)
                    // Focus modifiers go here, on the node that can actually hold
                    // the caret.
                    .then(fieldModifier),
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(
                    color = MaterialTheme.colorScheme.onSurface,
                ),
                // The caret, in the accent.
                //
                // `BasicTextField` defaults this to `SolidColor(Color.Black)` -- a
                // fixed black, not a theme role -- so the caret stayed black under
                // every accent and, in the dark theme, sat on a near-black surface
                // at roughly the contrast of a smudge. The selection handles already
                // follow `LocalTextSelectionColors`, which is derived from the
                // accent, so the caret was also the one part of the field that
                // disagreed with the rest of itself.
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(
                    imeAction = ImeAction.Search,
                    keyboardType = KeyboardType.Text,
                ),
                keyboardActions = KeyboardActions(
                    onSearch = {
                        onSearch()
                        // Dismissing the keyboard and dropping focus happen in the
                        // caller, keyed on the search having *actually run*. Doing
                        // it here would close the keyboard even when the query was
                        // rejected for being malformed -- leaving the user looking at
                        // results that were not refreshed, with no keyboard to fix
                        // the term in.
                    },
                ),
                decorationBox = { inner ->
                    if (value.text.isEmpty()) {
                        Text(
                            stringResource(R.string.search_placeholder),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                    inner()
                },
                visualTransformation = highlightTransformation,
            )

            // One trailing affordance, never two.
            //
            // The clear button used to sit here while a collapsed-state close button
            // sat just outside the pill, so a non-empty query showed two identical X
            // marks side by side with no way to tell which did what. There is no
            // collapsed state any more, and the close button went with it -- this is
            // the only X in the row.
            if (value.text.isNotEmpty()) {
                IconButton(onClick = onClear) {
                    Icon(
                        Icons.Filled.Clear,
                        contentDescription = stringResource(R.string.search_cd_clear),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** Colours assigned to each token kind. */
data class SearchTokenColours(
    val keyword: Color,
    val phrase: Color,
    val filter: Color,
    val numeric: Color,
    val date: Color,
    val negated: Color,
    val invalid: Color,
)

@Composable
fun searchTokenColours(): SearchTokenColours {
    val scheme = MaterialTheme.colorScheme
    return remember(scheme) {
        SearchTokenColours(
            keyword = scheme.onSurface,
            phrase = scheme.primary,
            filter = scheme.tertiary,
            // Numeric and date both come from the server as comparisons, so they share
            // a hue; keeping them distinct from filter tokens is what matters.
            numeric = scheme.secondary,
            date = scheme.secondary,
            negated = scheme.error,
            invalid = scheme.error,
        )
    }
}

/**
 * Colour for one token.
 *
 * Negation wins over the token's own kind: a `-artist:foo` is primarily something
 * being excluded, and colouring it as a normal filter would hide that.
 *
 * Invalid tokens are always red and underlined, which is a stronger signal than
 * colour alone -- it survives colour blindness and greyscale screenshots.
 */
fun colourFor(token: SearchToken, colours: SearchTokenColours): SpanStyle {
    if (token.validity is TokenValidity.Invalid) {
        return SpanStyle(color = colours.invalid, textDecoration = TextDecoration.Underline)
    }
    val base = when (token.kind) {
        SearchTokenKind.Keyword -> colours.keyword
        SearchTokenKind.Phrase -> colours.phrase
        SearchTokenKind.Filter -> colours.filter
        SearchTokenKind.NumericFilter -> colours.numeric
        SearchTokenKind.DateFilter -> colours.date
    }
    return if (token.negated) SpanStyle(color = colours.negated) else SpanStyle(color = base)
}

/**
 * Human-readable explanation of a syntax problem.
 *
 * `@Composable` because the wording is a resource: the parser is pure and stays
 * pure, and the message is built where the locale is known. The parser's own
 * [com.example.nhentai.domain.search.TokenError] cases are the vocabulary; this is
 * the only place that turns them into words.
 */
@Composable
fun messageFor(error: com.example.nhentai.domain.search.TokenError): String = stringResource(
    when (error) {
        com.example.nhentai.domain.search.TokenError.UnclosedQuote ->
            R.string.search_err_unclosed_quote
        com.example.nhentai.domain.search.TokenError.EmptyPhrase -> R.string.search_err_empty_phrase
        com.example.nhentai.domain.search.TokenError.MissingValue ->
            R.string.search_err_missing_value
        com.example.nhentai.domain.search.TokenError.NotANumber -> R.string.search_err_not_a_number
        com.example.nhentai.domain.search.TokenError.BadDateUnit ->
            R.string.search_err_bad_date_unit
    },
)

/**
 * Example queries shown while the field is empty.
 *
 * Each demonstrates a different part of the grammar, so someone who has never
 * read the documentation can discover the language by tapping.
 */
val SearchExamples: List<Pair<String, String>> = listOf(
    "artist:" to "artist:foo",
    "\"phrase\"" to "\"big breasts\"",
    "pages:>10" to "pages:>10",
    "favorites:" to "favorites:>=100",
    "uploaded:" to "uploaded:<7d",
    "exclude" to "-word",
)

/**
 * Example chips.
 *
 * Tapping appends rather than replaces, so a hint is still useful partway through
 * a query.
 */
@Composable
fun SearchExampleChips(
    onExampleClick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SearchExamples.forEach { (label, example) ->
            Surface(
                onClick = { onExampleClick(example) },
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.surfaceVariant,
            ) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                    Text(
                        example,
                        style = MaterialTheme.typography.labelMedium,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        label,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/**
 * The panel under the query box: a heading, a one-line explanation and either the
 * syntax examples or the tags being offered.
 *
 * One block, two sets of contents. The heading and the sentence stay put and only
 * what is under them changes, because the alternative -- two different blocks
 * swapping places on the first keystroke -- made the text under the field jump: the
 * paragraph vanished exactly when a half-written query got confusing, and what
 * replaced it was a different shape.
 *
 * This is the shape that was always here. An earlier revision of the suggestion
 * feature replaced it with a card of rows, and a card is not what this screen wants:
 * the help was a paragraph of text with chips under it, sitting on the page rather
 * than floating over it, and it still is.
 */
@Composable
fun SearchHintBlock(
    /** The one line above the list, e.g. "Tap a tag to add it to the query." */
    description: String,
    modifier: Modifier = Modifier,
    /**
     * A heading override. Null keeps "Search syntax"; a suggestion list passes
     * "Suggestions" so the block says what it is currently showing.
     */
    title: String? = null,
    /**
     * The syntax examples. Null while a suggestion list is being shown -- those rows
     * are the contents in that state, not an addition to it.
     */
    onExampleClick: ((String) -> Unit)? = null,
    /** Rows standing in for the examples, when there is something to suggest. */
    suggestions: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = title ?: stringResource(R.string.search_syntax_title),
            style = MaterialTheme.typography.titleSmall,
        )
        Text(
            text = description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (onExampleClick != null) {
            SearchExampleChips(onExampleClick = onExampleClick)
        }
        suggestions?.invoke()
    }
}

/** Builds the coloured text for a query. Extracted so it can be unit-tested. */
fun buildHighlightedQuery(
    text: String,
    tokens: List<SearchToken>,
    colours: SearchTokenColours,
): AnnotatedString = buildAnnotatedString {
    append(text)
    tokens.forEach { token ->
        // Guard against a stale token list outliving an edit: applying a range past
        // the end would throw.
        if (token.range.first < 0 || token.range.last >= text.length) return@forEach
        addStyle(colourFor(token, colours), token.range.first, token.range.last + 1)
    }
}

/** Wraps [buildHighlightedQuery] in the transformation the text field needs. */
private class SearchHighlightTransformation(
    private val tokens: List<SearchToken>,
    private val colours: SearchTokenColours,
) : VisualTransformation {

    override fun filter(text: AnnotatedString): TransformedText {
        val highlighted = buildHighlightedQuery(text.text, tokens, colours)
        return TransformedText(highlighted, OffsetMapping.Identity)
    }
}
