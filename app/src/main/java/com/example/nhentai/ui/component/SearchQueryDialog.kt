package com.example.nhentai.ui.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.nhentai.R
import com.example.nhentai.domain.search.SearchQueryParser
import com.example.nhentai.domain.search.SuggestionQuery
import com.example.nhentai.ui.common.trackUserActivity
import com.example.nhentai.ui.feature.search.SearchField
import com.example.nhentai.ui.feature.search.SearchHintBlock
import com.example.nhentai.ui.feature.search.SearchSuggestionsPanel
import com.example.nhentai.ui.feature.search.SearchSuggestionsViewModel
import com.example.nhentai.ui.feature.search.messageFor

/**
 * The query editor, as a dialog.
 *
 * Shared by Home, the search screen and Favourites rather than written three times:
 * all three are asking the same question ("what do you want to search for?"), and
 * three copies would drift.
 *
 * It stays a dialog in every place for the same reason. In the header of a screen
 * full of results, a permanent text field competes with the content and leaves too
 * little width for the sort chips; on Home there is no header at all, and a dialog
 * puts the query somewhere the user can see it without the feed rearranging itself.
 *
 * Everything typed stays local. Nothing reaches the caller until [onConfirm], so
 * whatever is behind the dialog does not rearrange itself halfway through a word.
 *
 * # Why this dialog has a suggestions view model
 *
 * Because it is where suggestions matter most: a dialog is opened *to write a
 * query*, usually one whose tag name the user only half remembers. The panel is
 * therefore drawn here as well as on the search screen, from the same view model
 * class and the same network call -- see [SearchSuggestionsViewModel] for the
 * debounce and cache that make it affordable.
 */
@Composable
fun SearchQueryDialog(
    /** The query to start from -- usually the one the visible results belong to. */
    initial: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
    suggestions: SearchSuggestionsViewModel = hiltViewModel(),
) {
    // Local copy so the dialog owns its own caret, selection and highlighting.
    var value by remember(initial) {
        mutableStateOf(TextFieldValue(initial, TextRange(initial.length)))
    }

    // Parsed here rather than read from a view model, because no view model is told
    // about this text until it is confirmed.
    val parsed = remember(value.text) { SearchQueryParser.parse(value.text) }
    val errorText = parsed.errors.firstOrNull()?.let { messageFor(it) }

    val suggestionState by suggestions.uiState.collectAsStateWithLifecycle()

    // The caret starts at the end of the seeded text, so the panel has something to
    // resolve against before the first tap.
    var caret by remember(initial) { mutableIntStateOf(initial.length) }

    // Resolved on every caret move and every edit. A fragment that yields nothing --
    // an empty box, `pages:1`, a one-letter prefix -- clears the panel through the
    // view model rather than leaving the previous word's list up.
    LaunchedEffect(value.text, caret) {
        suggestions.onPrefixChanged(SuggestionQuery.resolve(value.text, caret))
    }

    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    // Tapping a hint appends to what is already there rather than replacing it, so
    // the examples stay useful partway through a query.
    val appendHint: (String) -> Unit = { example ->
        val current = value.text
        val next = when {
            current.isBlank() -> example
            current.endsWith(" ") -> current + example
            else -> "$current $example"
        }
        value = TextFieldValue(next, TextRange(next.length))
        caret = next.length
    }

    AlertDialog(
        onDismissRequest = {
            suggestions.clear()
            onDismiss()
        },
        modifier = Modifier.trackUserActivity(),
        title = { Text(stringResource(R.string.search_dialog_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SearchField(
                    value = value,
                    onValueChange = { value = it },
                    tokens = parsed.tokens,
                    onClear = {
                        value = TextFieldValue("")
                        caret = 0
                    },
                    onSearch = {
                        suggestions.clear()
                        onConfirm(value.text.trim())
                    },
                    modifier = Modifier.fillMaxWidth(),
                    fieldModifier = Modifier.focusRequester(focusRequester),
                    onCaretChanged = { caret = it },
                )

                // The same complaint the search screen shows under its field, in the
                // one place it can be acted on while the term is still in front of
                // the user.
                errorText?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                // The same block the search screen uses, in the same place: its shape
                // never changes, only what it holds. An empty box shows the syntax
                // help; a word being typed swaps the heading, the sentence and the
                // chips for the tag list.
                //
                // A `Dialog` has less room than the screen does, so fewer rows are
                // drawn -- four tags, then the two title fields.
                // Switching while the request is in flight, not once it lands: the
                // placeholder chips exist to be shown then, and waiting for the
                // answer would leave the examples up through the debounce and swap
                // them at the same moment the real chips arrived.
                val hasSuggestions = suggestionState.isLoading ||
                    suggestionState.items.isNotEmpty()
                SearchHintBlock(
                    title = if (hasSuggestions) {
                        stringResource(R.string.search_suggest_title)
                    } else {
                        null
                    },
                    description = if (hasSuggestions) {
                        stringResource(R.string.search_suggest_desc)
                    } else {
                        stringResource(R.string.search_syntax_desc)
                    },
                    onExampleClick = if (hasSuggestions) null else appendHint,
                    suggestions = if (hasSuggestions) {
                        {
                            SearchSuggestionsPanel(
                                items = suggestionState.items,
                                isLoading = suggestionState.isLoading,
                                maxRows = DIALOG_ROWS,
                                onPick = { tag ->
                                    SuggestionQuery.apply(value.text, caret, tag)
                                        ?.let { applied ->
                                            value = TextFieldValue(
                                                applied.text,
                                                TextRange(applied.caret),
                                            )
                                            caret = applied.caret
                                        }
                                },
                                onPickSpecial = { keyword ->
                                    val applied = SuggestionQuery.applyKeyword(
                                        value.text,
                                        caret,
                                        keyword,
                                    )
                                    value = TextFieldValue(
                                        applied.text,
                                        TextRange(applied.caret),
                                    )
                                    caret = applied.caret
                                },
                            )
                        }
                    } else {
                        null
                    },
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    suggestions.clear()
                    onConfirm(value.text.trim())
                },
                // A query the parser cannot read is not worth sending: the server
                // would return nothing and the empty result would read as "no
                // matches" rather than "the term is wrong".
                enabled = value.text.isNotBlank() && errorText == null,
            ) { Text(stringResource(R.string.search_dialog_confirm)) }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    suggestions.clear()
                    onDismiss()
                },
            ) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )
}

/**
 * Tags the dialog's panel draws.
 *
 * Fewer than the search screen's six, because the dialog also has to hold the query
 * box, the error line, the two field rows, the examples and the buttons. A dialog
 * that tall would cover the results it is meant to query.
 */
private const val DIALOG_ROWS = 4
